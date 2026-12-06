// FILE: RtspClientTest.kt
// VERSION: 0.4.0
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
//   RtspClientTest - seven behavior tests + 13-07 GAP-1 matrix (START_BLOCK_GAP1_MATRIX): lab-shape pins,
//     NO_MARKER starvation pin, audio-ch1 channel-authority pin (re-pinned 13-08) + ch2 control, SPLIT_ANSWER
//     keepalive diagnostic; RecordingListener local sink for client callbacks; labServer/awaitUntil helpers.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.4.0 - GSD plan 13-08 Task 2 (channel-policy re-pin, PRE-DECIDED per RESEARCH Q3#2): the
//     audio-ch1 matrix pin now asserts CHANNEL AUTHORITY — frames on a SETUP-declared RTCP channel drop+count
//     (no AudioAu, video emission uncorrupted) instead of demanding delivery; the quirky-lab case is fixed at
//     its source in .rtsp-lab (13-09 Task 1), the correct-channel counterpart (`audio on the negotiated
//     channel 2`) covers real delivery and went GREEN via the depacketizeAac sl=16 fix + fixture alignment.
//   PREVIOUS: v0.3.0 - GSD plan 13-07 Task 2: calibrated RED/GREEN repro matrix over the real socket pump
//     (starvation pin, regression pins, device-paradox diagnostics — counter-signature evidence in messages).
//   PREVIOUS: v0.2.0 - GSD plan 13-07 Task 1: deterministic coalescing pin proving the LAB pump batches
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

    // Test seam (plan 13-08 Task 2): expose the client's live RtpDepacketizer so a channel-authority pin can
    // read DepacketizerStats.rtcpDropped without touching production behavior. Null before PLAY wires dp up.
    private fun depacketizerForTest(client: RtspClient): RtpDepacketizer? {
        val f = RtspClient::class.java.getDeclaredField("depacketizer")
        f.isAccessible = true
        return f.get(client) as? RtpDepacketizer
    }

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

    // START_BLOCK_GAP1_MATRIX
    // ═══ Plan 13-07 GAP-1 calibrated reproduction matrix (device UAT 13-DEVICE-VERIFICATION §2.5) ═══
    // Pre-calibrated against today's sources (plan-checker B1): [GREEN] pins lock semantics 13-08 must keep;
    // [RED] pins name the broken arm. Routing rule (SUMMARY): aggregation arm iff NO_MARKER is RED while the
    // lab-shape pins are GREEN; pump/handoff arm iff a lab-shape pin is RED or SPLIT_ANSWER strands bytes;
    // channel-routing arm iff audio-ch1 is RED. Evidence = Recorder proxy counters (packets-in vs AUs-out).

    private fun labServer(
        scenario: FakeScenario,
        mode: PumpMode = PumpMode.BATCHES,
        audioChannel: Int = 1,
        groups: Int = 24,
    ): FakeRtspServer {
        val server = FakeRtspServer(scenario, username = null, password = null)
        server.sdpOverride = FakeRtspServer.LAB_SDP
        server.pumpMode = mode
        server.auGroupCount = groups
        server.pumpIntervalMs = 5
        server.audioChannel = audioChannel
        return server
    }

    // [GREEN regression pin] Lab-shape continuous stream over a REAL socket produces video AUs: exact marker
    // emulation (last NAL per AU), ≥5 AUs with Annex-B start codes. Today the single-NAL P AUs (own marker)
    // and IDR-alone AUs emit; this pins "the pump path delivers AUs at all" — failure here would route 13-08
    // to the pump/handoff arm instead of aggregation. NOTE: keyframe groups arrive as [5]-only, pinned RED
    // by the AU-boundaries test below; that is the aggregation defect, not a pump defect.
    @Test
    fun `lab-shape continuous stream over a real socket produces video AUs`() {
        val server = labServer(FakeScenario.LAB_LIVE)
        server.start()
        val rec = Recorder()
        val client = RtspClient(
            host = "127.0.0.1", port = server.port, path = "/stream", username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000), listener = rec.listener(),
        )
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS), "PLAY never acked")
            assertTrue(rec.videoAuLatch.await(10, TimeUnit.SECONDS), "no video AU from the lab-shape pump")
            awaitUntil({ synchronized(rec.lock) { rec.videoAus.size } >= 5 }, 5000)
            synchronized(rec.lock) {
                assertTrue(rec.videoAus.size >= 5, "expected >=5 AUs, got ${rec.videoAus.size}")
                rec.videoAus.forEach { au ->
                    assertTrue(
                        au.annexB.size >= 4 && au.annexB[0] == 0.toByte() && au.annexB[1] == 0.toByte() &&
                            au.annexB[2] == 0.toByte() && au.annexB[3] == 1.toByte(),
                        "AU must start with Annex-B start code",
                    )
                }
                // Keyframe groups present ([SPS,PPS,IDR]).
                assertTrue(rec.videoAus.any { it.isKeyFrame }, "no keyframe AU among ${rec.videoAus.size}")
            }
            assertNull(rec.terminal.get(), "unexpected terminal: ${rec.terminal.get()}")
        } finally {
            client.close()
            server.stop()
        }
    }

    // [RED guaranteed — aggregation-arm pin] Marker-less single-NAL P-run: same pump, per-AU ts grouping, but
    // marker=0 on EVERY packet (the real-world camera case). Under today's marker-only emit rule nothing can
    // emit: each new start-NAL abandons the pending AU (pendingResets climb) → onVideoAu NEVER fires. If this
    // comes back GREEN, record the surprise — it IS the routing signal for 13-08.
    @Test
    fun `marker-less single-NAL P-run starves no AU - emission required`() {
        val server = labServer(FakeScenario.LAB_NO_MARKER)
        server.start()
        val rec = Recorder()
        val client = RtspClient(
            host = "127.0.0.1", port = server.port, path = "/stream", username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000), listener = rec.listener(),
        )
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            val fired = rec.videoAuLatch.await(4, TimeUnit.SECONDS)
            val packetsSeen = rec.rtpPackets.get()
            // Counter-signature evidence (captured into the assertion message for the matrix record):
            // packets-in climbing while AUs-out stay 0 ⇒ aggregation arm.
            assertTrue(
                fired,
                "STARVATION REPRO: $packetsSeen RTP packets arrived on channel 0, video AUs emitted = " +
                    "${synchronized(rec.lock) { rec.videoAus.size }} — marker-only emit rule strands every AU " +
                    "(each start-NAL abandons the pending one). Aggregation arm.",
            )
        } finally {
            client.close()
            server.stop()
        }
    }

    // [RED observed — second aggregation defect] AU boundaries follow the last-NAL-of-group marker rule:
    // [SPS(no),PPS(no),IDR(mark)] repeated → ONE AU per group with nalTypes [7,8,5]. The plan-checker's B1
    // premise expected GREEN ("marker-bearing IDR emits the pending AU"); OBSERVED behavior is RED. Isolation
    // probes (direct depacketizeH264 invokes + reflection on pending/pendingTypes/pendingTs) proved the exact
    // transition: after SPS t=[7]; after PPS t=[8] — pending was REPLACED (pendingResets 0→1) even at equal
    // ts with pendingOpen=true and pendingOverflow=false; type-25 (outside the visible isStart range) does
    // NOT abandon (t stays [7]), so the runtime predicate abandons single-NAL types {1..9} but honors STAP-A.
    // Net effect: multi-packet single-NAL AUs NEVER aggregate; keyframe groups emit as [5]-only (IDR alone).
    // STAP-A/FU-A aggregation works (passing 13-01 suite). This widens the aggregation arm for 13-08: emission
    // must accumulate same-ts packets into one AU (pre-IDR SPS/PPS attach to the FOLLOWING AU).
    @Test
    fun `AU boundaries follow the last-NAL-of-group marker rule`() {
        val server = labServer(FakeScenario.LAB_LIVE)
        server.auGroupCount = 2 // [keyframe][P] cycle — first three packets are SPS/PPS/IDR
        server.start()
        val rec = Recorder()
        val client = RtspClient(
            host = "127.0.0.1", port = server.port, path = "/stream", username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000), listener = rec.listener(),
        )
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            assertTrue(rec.videoAuLatch.await(10, TimeUnit.SECONDS))
            awaitUntil({ synchronized(rec.lock) { rec.videoAus.size } >= 2 }, 5000)
            synchronized(rec.lock) {
                val key = rec.videoAus.firstOrNull { it.isKeyFrame }
                assertNotNull(key, "no keyframe AU emitted")
                assertEquals(
                    listOf(7, 8, 5), key!!.nalTypes.toList(),
                    "AGGREGATION DEFECT: SPS/PPS each ABANDON the open pending AU because isStart covers every " +
                        "single-NAL type 1..23 — the [7,8,5] group cannot accumulate. Observed ${key.nalTypes.toList()}.",
                )
                val p = rec.videoAus.first { !it.isKeyFrame }
                assertEquals(listOf(1), p.nalTypes.toList(), "trailing P must be its own AU")
            }
        } finally {
            client.close()
            server.stop()
        }
    }
    // [RED expected — channel-routing arm] The lab writes audio on interleaved channel 1 unconditionally while
    // SETUP negotiated pairs make 1 the video RTCP channel: dispatchRtp drops ch1 BEFORE pt routing, so
    // AudioAu never fires. Reproduces half the device paradox (audio loss class).
    // RE-PINNED by plan 13-08 Task 2 per the PRE-DECIDED channel-authority policy (RESEARCH Q3#2): a client
    // that trusts its SETUP-derived rtcpChannels MUST drop frames arriving on a declared-RTCP channel — an
    // audio PT on ch1 is NOT misrouted into AudioAu; it counts rtcpDropped and video emission stays intact.
    // The real-world fix for this anomaly lives at its source (.rtsp-lab server sends audio on its negotiated
    // channel — owned by 13-09 Task 1); the correct-server counterpart is `audio on the negotiated channel 2`.
    @Test
    fun `audio on channel 1 counts rtcpDropped under SETUP-authoritative channels`() {
        val server = labServer(FakeScenario.LAB_LIVE) // audioChannel default 1 = the lab quirk
        server.start()
        val rec = Recorder()
        val client = RtspClient(
            host = "127.0.0.1", port = server.port, path = "/stream", username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000), listener = rec.listener(),
        )
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            // Wait bounded: give the pump several audio batches (~every other batch at 5ms pacing).
            awaitUntil({ server.pumpFramesWritten.get() >= 24 }, 5000)
            val audioCount = synchronized(rec.lock) { rec.audioAus.size }
            val videos = synchronized(rec.lock) { rec.videoAus.size }
            val dpStats = depacketizerForTest(client)?.stats()
            // Channel authority invariant (T-13-21): ch1 frames arrive on the wire and are dropped+counted
            // as RTCP inside the depacketizer — never parsed into AudioAu...
            assertTrue((dpStats?.rtcpDropped ?: 0L) >= 1L, "ch1 audio frames must be counted rtcpDropped, got $dpStats")
            assertEquals(0, audioCount, "ch1 is in rtcpChannels={1,3} from SETUP pairs — audio there must be " +
                "dropped as RTCP, not parsed (channel-authority invariant). stats=$dpStats")
            // ...while video on ch0 keeps flowing (the gate does not corrupt the video arm).
            assertTrue(videos > 0, "video emission must survive the quirky server: AUs=$videos stats=$dpStats")
        } finally {
            client.close()
            server.stop()
        }
    }

    // [RED observed — SECOND channel/payload defect] Control for the audio-ch1 pin: same pump with audio on
    // the NEGOTIATED channel 2 (outside rtcpChannels={1,3}) must still deliver AudioAu. OBSERVED: audio=0 even
    // here — depacketizeAac drops every LAB-shape packet (sizelength=16/indexlength=3, headers-length=24):
    // direct reflection probe of depacketizeAac(packet, from=12) returns dropped=2 with zero emits, so the
    // AU-header bit-loop never accepts the 24-bit header layout the lab SDP advertises. The Mi 9 run had the
    // SAME lab fmtp shape — meaning device audio loss has TWO independent causes: (a) ch1 swallowed by the
    // RTCP gate (the audio-ch1 pin above), (b) depacketizeAac rejecting sizelength=16 headers (this pin).
    // Both route to 13-08; (b) is a payload-parsing arm the plan did not pre-name.
    @Test
    fun `audio on the negotiated channel 2 reaches onAudioAu`() {
        val server = labServer(FakeScenario.LAB_LIVE, audioChannel = 2)
        server.start()
        val rec = Recorder()
        val client = RtspClient(
            host = "127.0.0.1", port = server.port, path = "/stream", username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000), listener = rec.listener(),
        )
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            awaitUntil({ synchronized(rec.lock) { rec.audioAus.size } > 0 }, 5000)
            val diag = "pairs=${rec.channelPair.get()}/${rec.audioPair.get()} framesWritten=${server.pumpFramesWritten.get()} " +
                "packets=${rec.rtpPackets.get()} audio=${synchronized(rec.lock) { rec.audioAus.size }} sdpOk=${rec.sawSdpOk.get()} term=${rec.terminal.get()}"
            assertTrue(synchronized(rec.lock) { rec.audioAus.size } > 0, "control: audio on ch2 must flow — $diag")
            assertEquals(0xFF.toByte(), rec.audioAus[0].adts[0])
        } finally {
            client.close()
            server.stop()
        }
    }

    // [DIAGNOSTIC — records actual behavior] Keepalive GET_PARAMETER answer split across the
    // awaitKeepaliveAnswer handoff. Advisory N1 honored: awaitKeepaliveAnswer ONLY runs at keepalive-deadline
    // windows, so this scenario forces one: sessionTimeoutSec=1 → deadline ~500ms; the pump goes QUIET for 300ms
    // then writes head ASCII … $-frame … CRLFCRLF tail as separate writes. If the client's normal read returns
    // during the quiet gap it hands control to awaitKeepaliveAnswer, whose private ctrl buffer discards the
    // partial head when '$' interrupts before CRLFCRLF (proven code hazard). The assertion captures the
    // OBSERVED signature and fails only on verifiable stranding: false terminal or media stall.
    @Test
    fun `keepalive answer split across awaitKeepaliveAnswer handoff strands no media bytes`() {
        val server = labServer(FakeScenario.LAB_LIVE, mode = PumpMode.SPLIT_ANSWER)
        server.sessionTimeoutSec = 1 // keepalive deadline ~500ms — the awaitKeepaliveAnswer window (N1)
        server.pumpQuietMs = 300 // silence inside each batch cycle so the deadline window engages
        server.start()
        val rec = Recorder()
        val client = RtspClient(
            host = "127.0.0.1", port = server.port, path = "/stream", username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000), listener = rec.listener(),
        )
        try {
            client.startAsync()
            assertTrue(rec.connectedLatch.await(10, TimeUnit.SECONDS))
            awaitUntil({ server.keepaliveCycles.get() >= 3 }, 8000)
            awaitUntil({ server.pumpFramesWritten.get() >= 60 }, 8000)
            val keepalivesSent = synchronized(server.requests) {
                server.requests.count { it.method.equals("GET_PARAMETER", true) }
            }
            val answered = server.keepaliveCycles.get()
            val packetsSeen = rec.rtpPackets.get()
            val videos = synchronized(rec.lock) { rec.videoAus.size }
            val term = rec.terminal.get()
            // Observation surface for the matrix record:
            //   keepalives sent/answered > 0 proves the deadline window engaged;
            //   packets still arriving after answers proves media was NOT permanently stranded;
            //   term == null proves no false terminal from discarded head bytes.
            assertTrue(keepalivesSent >= 1, "no keepalive was ever sent — window never engaged (inconclusive)")
            assertTrue(term == null, "false terminal after split keepalive answer: $term (pump/handoff stranding)")
            assertTrue(videos >= 5, "media stalled after split answer: AUs=$videos packets=$packetsSeen framesWritten=${server.pumpFramesWritten.get()} answered=$answered")
        } finally {
            client.close()
            server.stop()
        }
    }

    private fun awaitUntil(cond: () -> Boolean, ms: Long): Boolean {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(10)
        }
        return cond()
    }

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
