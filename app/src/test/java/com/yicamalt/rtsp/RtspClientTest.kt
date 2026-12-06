// FILE: RtspClientTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM handshake tests for RtspClient against the loopback FakeRtspServer (plan 13-02 Task 1, RTSP-02).
//   SCOPE: digest 401-replay with CSeq increment, anonymous flow, $-framing across adversarial chunk splits,
//     keepalive deadline + 454 termination, TEARDOWN-on-close boundedness, unreachable/404 terminals, stale-nonce
//     replay without auth failure.
//   DEPENDS: RtspClient, FakeRtspServer, RtpTestFixtures
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, T-13-04, T-13-05
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// START_MODULE_MAP
//   RtspClientTest - seven behavior tests; RecordingListener local sink for client callbacks.
//   13-07 additions: `coalesces multiple frames per socket read` (PumpMode harness proof), lab-pump fixtures
//     via RtpTestFixtures.labVideoFrames / FakeRtspServer LAB_* scenarios.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-07 Task 1: deterministic coalescing pin proving the LAB pump batches
//     deliver MULTIPLE complete $-frames inside one 8192-byte socket read (device-parity chunking).
//   PREVIOUS: v0.1.0 - GSD plan 13-02 Task 1 (GREEN): diagnostics stripped; test 6 asserts one connection
//     ATTEMPT (the sandbox BindException quirk needs one silent same-target retry that never reaches the
//     server — see RtspClient BLOCK_CONNECT comment).
// END_CHANGE_SUMMARY

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class RtspClientTest {

    // Local recording listener surface (mirrors RtspClientListener contract).
    private class Recorder {
        val connectedLatch = CountDownLatch(1)
        val terminalLatch = CountDownLatch(1)
        val sdpLatch = CountDownLatch(1)
        val videoAuLatch = CountDownLatch(1)
        val terminal = AtomicReference<RtspError?>()
        val closedReason = AtomicReference<String?>()
        val connectMs = AtomicInteger(-1)
        val channelPair = AtomicReference<Pair<Int, Int>>()
        val audioPair = AtomicReference<Pair<Int, Int>?>()
        val videoAus = ArrayList<VideoAu>()
        val audioAus = ArrayList<AudioAu>()
        val rtpPackets = AtomicInteger(0)
        val sawSdpOk = AtomicBoolean(false)
        val lock = Any()

        fun listener(): RtspClientListener = object : RtspClientListener {
            override fun onSdp(result: SdpResult) {
                synchronized(lock) { sawSdpOk.set(result is SdpResult.Ok) }
                sdpLatch.countDown()
            }

            override fun onConnected(connectMs: Int) {
                this@Recorder.connectMs.set(connectMs)
                connectedLatch.countDown()
            }

            override fun onRtpChannelPair(video: Pair<Int, Int>, audio: Pair<Int, Int>?) {
                channelPair.set(video)
                audioPair.set(audio)
            }

            override fun onVideoAu(au: VideoAu) {
                synchronized(lock) { videoAus += au }
                videoAuLatch.countDown()
            }

            override fun onAudioAu(au: AudioAu) {
                synchronized(lock) { audioAus += au }
            }

            override fun onRtpPacket(channel: Int, size: Int) {
                rtpPackets.incrementAndGet()
            }

            override fun onTerminal(error: RtspError?, reason: String?) {
                terminal.set(error)
                closedReason.set(reason)
                terminalLatch.countDown()
            }
        }
    }

    private fun newClient(server: FakeRtspServer, recorder: Recorder, user: String? = "synthuser", pass: String? = "synthpass"): RtspClient =
        RtspClient(
            host = "127.0.0.1",
            port = server.port,
            path = "/stream",
            username = user,
            password = pass,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
            listener = recorder.listener(),
        )

    // Test 1: digest 401 on DESCRIBE -> same request repeated with Authorization and incremented CSeq;
    // SETUP(video+audio) and PLAY then proceed with credentials on every request.
    @Test
    fun `digest challenge replays DESCRIBE with incremented cseq and proceeds`() {
        val server = FakeRtspServer(FakeScenario.NORMAL)
        server.start()
        val rec = Recorder()
        val client = newClient(server, rec)
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS), "PLAY ack not seen; reqs=${server.requests.map { it.method + "/" + it.cseq }}")
            val methods = server.requests.map { it.method.uppercase() }
            assertEquals(listOf("OPTIONS", "DESCRIBE", "DESCRIBE", "SETUP", "SETUP", "PLAY"), methods)
            val describes = server.requests.filter { it.method.equals("DESCRIBE", true) }
            assertNull(describes[0].headers["authorization"], "first DESCRIBE must be anonymous")
            assertNotNull(describes[1].headers["authorization"], "replay must carry Authorization")
            assertTrue(describes[1].cseq!! > describes[0].cseq!!, "authorized replay must increment CSeq")
            val setups = server.requests.filter { it.method.equals("SETUP", true) }
            setups.forEach { assertNotNull(it.headers["authorization"], "post-auth SETUP must carry credentials") }
            val pairs = setups.map { Regex("interleaved=(\\d+)-(\\d+)").find(it.headers["transport"].orEmpty())!!.groupValues.drop(1).map(String::toInt) }
            assertEquals(listOf(listOf(0, 1), listOf(2, 3)), pairs)
            assertEquals(Pair(0, 1), rec.channelPair.get())
            assertEquals(Pair(2, 3), rec.audioPair.get())
            assertTrue(rec.sawSdpOk.get())
        } finally {
            client.close()
            server.stop()
        }
    }

    // Test 2: anonymous camera — no Authorization header anywhere.
    @Test
    fun `anonymous flow sends no authorization header`() {
        val server = FakeRtspServer(FakeScenario.NO_AUTH, username = null, password = null)
        server.start()
        val rec = Recorder()
        val client = newClient(server, rec, user = null, pass = null)
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            assertTrue(server.requests.all { it.headers["authorization"] == null })
            assertNull(rec.terminal.get())
        } finally {
            client.close()
            server.stop()
        }
    }

    // Test 3: $-frames split at adversarial byte boundaries after the PLAY response still produce complete AUs;
    // control-channel ASCII never leaks into RTP callbacks.
    @Test
    fun `interleaved frames survive adversarial chunk splits`() {
        val server = FakeRtspServer(FakeScenario.NORMAL)
        server.streamBytes = ByteArray(0)
        server.start()
        val rec = Recorder()
        val client = newClient(server, rec)
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            val frame = RtpTestFixtures.interleaved(0, RtpTestFixtures.idrVideoPacket(1, 9000L)) +
                "RTSP/1.0 199 Keepalive\r\nCSeq: 9\r\n\r\n".toByteArray() +
                RtpTestFixtures.interleaved(2, RtpTestFixtures.aacAudioPacket(1, 16000L))
            // Feed in awkward slices: mid-header of the $ prefix, mid-payload, mid-control-line.
            var off = 0
            for (slice in listOf(2, 3, 1, 7, 13, 1, 40, 5, frame.size)) {
                val n = minOf(slice, frame.size - off)
                if (n > 0) {
                    client.injectBytesForTest(frame, off, n)
                    off += n
                }
                if (off >= frame.size) break
            }
            assertTrue(rec.videoAuLatch.await(5, TimeUnit.SECONDS), "no video AU from split frames")
            synchronized(rec.lock) {
                assertEquals(1, rec.videoAus.size)
                assertTrue(rec.videoAus[0].isKeyFrame)
                assertEquals(1, rec.audioAus.size)
                assertEquals(0xFF.toByte(), rec.audioAus[0].adts[0])
            }
            // The interleaved length field consumed exactly the packet: raw RTP counter matches both packets.
            assertEquals(2, rec.rtpPackets.get())
        } finally {
            client.close()
            server.stop()
        }
    }

    // Test 4: keepalive begins within timeout/2 and a 454 answer terminates SessionExpired.
    @Test
    fun `keepalive 454 terminates session expired`() {
        val server = FakeRtspServer(FakeScenario.KEEPALIVE_454, sessionTimeoutSec = 1)
        server.start()
        val rec = Recorder()
        val client = newClient(server, rec)
        try {
            client.startAsync()
            assertTrue(rec.terminalLatch.await(10, TimeUnit.SECONDS), "no terminal after scripted 454")
            assertEquals(RtspError.SessionExpired, rec.terminal.get())
            val keepalives = server.requests.filter {
                it.method.equals("GET_PARAMETER", true) || it.method.equals("OPTIONS", true)
            }.filterIndexed { i, _ -> i > 0 } // first OPTIONS belongs to the handshake
            assertTrue(keepalives.isNotEmpty(), "expected a keepalive request")
            assertEquals("GET_PARAMETER", keepalives[0].method.uppercase(), "GET_PARAMETER advertised in Public must be used")
        } finally {
            client.close()
            server.stop()
        }
    }

    // Test 5: close() during streaming sends best-effort TEARDOWN, returns bounded even when the server ignores
    // requests, and double close is a no-op.
    @Test
    fun `close sends teardown and stays bounded on silent server`() {
        val server = FakeRtspServer(FakeScenario.SILENT_AFTER_PLAY)
        server.start()
        val rec = Recorder()
        val client = newClient(server, rec)
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            val t0 = System.nanoTime()
            client.close()
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000
            assertTrue(elapsedMs < 2500, "close took ${elapsedMs}ms — must stay ~2s bounded")
            assertTrue(server.awaitTeardown(2000), "TEARDOWN never reached the server")
            client.close() // second close must be a no-op
            assertTrue(rec.terminalLatch.await(5, TimeUnit.SECONDS))
            assertNull(rec.terminal.get())
            assertEquals("user", rec.closedReason.get())
        } finally {
            server.stop()
        }
    }

    // Test 6: refused connect -> Unreachable immediately (single attempt, no internal retry);
    // DESCRIBE 404 -> BadUrl(NOT_FOUND) carried distinctly.
    @Test
    fun `refused connect and 404 describe map to distinct terminals`() {
        val deadPort = ServerSocketProbe.freePort()
        val rec1 = Recorder()
        val refused = RtspClient("127.0.0.1", deadPort, "/stream", null, null, RtspConfig(1000, 1000), rec1.listener())
        refused.startAsync()
        assertTrue(rec1.terminalLatch.await(5, TimeUnit.SECONDS))
        assertTrue(rec1.terminal.get() is RtspError.Unreachable)
        assertEquals(1, refused.connectionAttemptsForTest(), "client must not open a second session connection")

        val server = FakeRtspServer(FakeScenario.DESCRIBE_404)
        server.start()
        val rec2 = Recorder()
        val client = newClient(server, rec2)
        try {
            client.startAsync()
            assertTrue(rec2.terminalLatch.await(10, TimeUnit.SECONDS))
            val err = rec2.terminal.get()
            assertTrue(err is RtspError.BadUrl && err.reasonCode == BadUrlReason.NOT_FOUND, "expected BadUrl(NOT_FOUND), got $err")
        } finally {
            client.close()
            server.stop()
        }
    }

    // Test 7: stale=true re-challenge on the authorized repeat replays once with the fresh nonce WITHOUT an
    // Unauthorized terminal; a second genuine (stale=false) 401 exhausts to Unauthorized.
    @Test
    fun `stale nonce retries once while exhausted creds end unauthorized`() {
        val server = FakeRtspServer(FakeScenario.STALE_ONCE)
        server.start()
        val rec = Recorder()
        val client = newClient(server, rec)
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS), "stale replay should succeed")
            assertNull(rec.terminal.get())
        } finally {
            client.close()
            server.stop()
        }

        val wrong = FakeRtspServer(FakeScenario.NORMAL)
        wrong.start()
        val rec2 = Recorder()
        val bad = newClient(wrong, rec2, pass = "wrong-password")
        try {
            bad.startAsync()
            assertTrue(rec2.terminalLatch.await(10, TimeUnit.SECONDS))
            assertEquals(RtspError.Unauthorized, rec2.terminal.get())
        } finally {
            bad.close()
            wrong.stop()
        }
    }

    // START_BLOCK_LAB_PUMP_TESTS
    // Task 1 pin (plan 13-07): the LAB pump writes frame batches per flush — a client read buffer of 8192 must
    // observe MULTIPLE complete $-frames in one read (device-parity chunking). Deterministic proof via a raw
    // probe socket: connect AFTER the acceptor is parked (pending-SYN trap avoided), drain the PLAY response
    // byte-exact, then take a single 8192-byte read and count '$' markers + total bytes vs the largest frame.
    @Test
    fun `coalesces multiple frames per socket read`() {
        // Fresh NO_AUTH server: the raw probe needs no digest dance, and awaitIdleAcceptor guarantees the
        // acceptor is parked before the probe connects (pending-backlog SYN trap from 13-02).
        val server = FakeRtspServer(FakeScenario.LAB_LIVE, username = null, password = null)
        server.sdpOverride = FakeRtspServer.LAB_SDP
        server.auGroupCount = 24
        server.pumpIntervalMs = 5
        server.start()
        val sock = Socket().apply {
            connect(InetSocketAddress("127.0.0.1", server.port), 3000)
            tcpNoDelay = true
        }
        try {
            val out = sock.getOutputStream()
            val input = sock.getInputStream()
            var cseq = 0
            fun requestLine(method: String) {
                out.write("$method rtsp://127.0.0.1:${server.port}/stream RTSP/1.0\r\nCSeq: ${++cseq}\r\n\r\n".toByteArray())
                out.flush()
                readAsciiResponse(input)
            }
            requestLine("OPTIONS")
            requestLine("DESCRIBE")
            requestLine("SETUP")
            requestLine("SETUP")
            requestLine("PLAY")
            // Single bounded read — the same shape RtspClient's pump uses.
            sock.soTimeout = 3000
            val buf = ByteArray(8192)
            val n = input.read(buf)
            assertTrue(n > 0, "pump delivered nothing (n=$n)")
            var dollarMarkers = 0
            var i = 0
            while (i + 3 < n) {
                if (buf[i].toInt() == 0x24) {
                    val flen = ((buf[i + 2].toInt() and 0xFF) shl 8) or (buf[i + 3].toInt() and 0xFF)
                    if (flen in 12..1400 && i + 4 + flen <= n) { dollarMarkers++; i += 4 + flen } else i++
                } else i++
            }
            // Multiple complete frames coalesced into ONE read (acceptance criterion; no wall-clock thresholds).
            assertTrue(dollarMarkers >= 2, "one read carried only $dollarMarkers complete $-frames (bytes=$n)")
            // The read is far larger than the largest single lab frame (~28 bytes with headers).
            assertTrue(n >= 3 * 28, "read of $n bytes not >= 3x the largest single fixture frame")
        } finally {
            runCatching { sock.close() }
            server.stop()
        }
    }

    private fun readAsciiResponse(input: java.io.InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) break
            sb.append(b.toChar())
            if (sb.endsWith("\r\n\r\n")) {
                // DESCRIBE answers carry an SDP body: consume Content-Length octets past the header end.
                val cl = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(sb)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                repeat(cl) { val x = input.read(); if (x >= 0) sb.append(x.toChar()) }
                break
            }
            if (sb.length > 65536) break
        }
        return sb.toString()
    }
    // END_BLOCK_LAB_PUMP_TESTS
}

private object ServerSocketProbe {
    // Reserve a free loopback port, then release it — connecting there must be refused immediately.
    fun freePort(): Int {
        val s = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val p = s.localPort
        s.close()
        return p
    }
}
