// FILE: FakeRtspServer.kt
// VERSION: 0.3.0
// START_MODULE_CONTRACT
//   PURPOSE: Loopback scriptable RTSP/1.0 server for JVM tests of RtspClient (plan 13-02 tracer).
//   SCOPE: ServerSocket on 127.0.0.1:0; speaks line-based RTSP with digest/basic challenges, serves a fixture
//     SDP, replies SETUP with the requested interleaved pair, injects $-framed RTP after PLAY, supports scripted
//     silent sockets / mid-stream drops / keepalive-454 variants; records method+CSeq+headers per request.
//     Plan 13-07 adds continuous LAB-LIKE streaming modes: a paced writer thread emitting $-frames exactly like
//     .rtsp-lab/rtsp_lab_server.py pump() (marker EXACT or starvation NONE), audio-on-channel-1 quirk replay,
//     half-frame split writes, and mixed/split keepalive-answer segments over the media stream.
//   DEPENDS: RtpTestFixtures (shared builders), DigestAuth (server-side response computation)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, T-13-04, T-13-05
//   ROLE: TEST
//   MAP_MODE: LOCALS
//   REDACTION NOTE: binds loopback only — 127.x addresses are RedactionScanner-exempt (documented pitfall in
//     13-RESEARCH Pitfall 2); no real hosts or credentials ever appear in logs (value-free lines only).
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// START_MODULE_MAP
//   FakeScenario - NORMAL | NO_AUTH | SILENT_AFTER_PLAY | KEEPALIVE_454 | DESCRIBE_404 | DROP_MID_STREAM |
//     STALE_ONCE | LAB_LIVE | LAB_NO_MARKER (13-07 continuous-pump scenarios).
//   PumpMode - BATCHES (default lab pacing) | SPLIT_FRAMES (half-frame writes) | MIXED_SEGMENT (keepalive answer
//     appended inside a $ batch) | SPLIT_ANSWER (ASCII answer straddled by a $ frame: head … $frame … CRLFCRLF).
//   RecordedRequest - one parsed client request (method, cseq, headers lowercased, body).
//   FakeRtspServer - class: start(), port, requests, connectionCount, awaitTeardown(ms), awaitConnection(ms),
//     stop(), setStreamBytes(); 13-07 knobs: sdpOverride, pumpMode, auGroupCount, pumpIntervalMs, audioChannel,
//     markerMode, keepaliveCseq, lastWriteSize, pumpFramesWritten/pumpBatchesWritten.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.3.0 - GSD plan 13-08 Task 2: audioChannel knob documented as the correct-vs-quirky
//     scenario switch for the channel-authority pair (quirky default ch1 mirrors the lab capture; tests pass
//     audioChannel = negotiated ch2 for the correct-server shape — mirroring what 13-09 fixes in
//     .rtsp-lab/rtsp_lab_server.py). No behavior change; knobs identical to v0.2.0.
//   PREVIOUS: v0.2.0 - GSD plan 13-07 Task 1: LAB_LIVE / LAB_NO_MARKER scenarios + daemon pump thread
//     faithful to the lab capture (per-AU ts grouping, marker policy, audio channel quirk, split writes,
//     keepalive-answer interleaving modes). NORMAL keeps its one-shot streamBytes behavior untouched.
//   PREVIOUS: v0.1.0 - GSD plan 13-02 Task 1 (RED): created as the test harness for RtspClient handshake/framing.
// END_CHANGE_SUMMARY

enum class FakeScenario {
    NORMAL, NO_AUTH, SILENT_AFTER_PLAY, KEEPALIVE_454, DESCRIBE_404, DROP_MID_STREAM, STALE_ONCE,
    // Continuous paced pump streaming the exact lab packetization (marker on last NAL per AU).
    LAB_LIVE,
    // Same pump but marker=0 on EVERY packet — the guaranteed-starvation shape under today's emit rule.
    LAB_NO_MARKER,
}

// Writer-thread segment shapes for the 13-07 device-paradox diagnostics.
enum class PumpMode { BATCHES, SPLIT_FRAMES, MIXED_SEGMENT, SPLIT_ANSWER }

class RecordedRequest(
    val method: String,
    val uri: String,
    val cseq: Int?,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    override fun toString() = "RecordedRequest(method=$method, cseq=$cseq)"
}

class FakeRtspServer(
    private val scenario: FakeScenario = FakeScenario.NORMAL,
    val realm: String = "SYNTH-REALM",
    val username: String? = "synthuser",
    val password: String? = "synthpass",
    var sdp: String = DEFAULT_SDP,
    var sessionTimeoutSec: Int = 60,
    // Injected after the PLAY response: raw octets ($-frames and/or control text).
    var streamBytes: ByteArray = ByteArray(0),
    var advertiseGetParameter: Boolean = true,
) {

    companion object {
        const val NONCE_A = "SYNTHNONCEAAAA"
        const val NONCE_B = "SYNTHNONCEBBBB"
        const val CNONCE = "deadbeef"

        // H.265-only SDP: SdpParser refuses with UnsupportedCodec (Task 2 error-mapping fixture).
        val HEVC_SDP: String = listOf(
            "v=0",
            "o=- 0 0 IN IP4 127.0.0.1",
            "s=SYNTH",
            "c=IN IP4 0.0.0.0",
            "t=0 0",
            "a=control:*",
            "m=video 0 RTP/AVP 96",
            "a=rtpmap:96 H265/90000",
            "a=control:trackID=0",
        ).joinToString("\r\n") + "\r\n"

        val DEFAULT_SDP: String = listOf(
            "v=0",
            "o=- 0 0 IN IP4 127.0.0.1",
            "s=SYNTH",
            "c=IN IP4 0.0.0.0",
            "t=0 0",
            "a=control:*",
            "m=video 0 RTP/AVP 96",
            "a=rtpmap:96 H264/90000",
            "a=fmtp:96 packetization-mode=1;sprop-parameter-sets=Z0LAKtoSF6gA,aM48gA==",
            "a=control:trackID=0",
            "m=audio 0 RTP/AVP 97",
            "a=rtpmap:97 MPEG4-GENERIC/16000/1",
            "a=fmtp:97 profile-level-id=1;mode=AAC-hbr;sizelength=13;indexlength=3;indexdeltalength=3;config=1408",
            "a=control:trackID=1",
        ).joinToString("\r\n") + "\r\n"

        fun md5Hex(s: String): String =
            java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") {
                "%02x".format(it.toInt() and 0xFF)
            }

        // LAB SDP (13-07): mirrors .rtsp-lab/test.sdp — 44100/stereo AAC, sizelength=16, config=1390, no sprop.
        val LAB_SDP: String = listOf(
            "v=0",
            "o=- 0 0 IN IP4 127.0.0.1",
            "s=SYNTH-LAB",
            "c=IN IP4 0.0.0.0",
            "t=0 0",
            "a=control:*",
            "m=video 0 RTP/AVP 96",
            "a=rtpmap:96 H264/90000",
            "a=fmtp:96 packetization-mode=1",
            "a=control:trackID=0",
            "m=audio 0 RTP/AVP 97",
            "a=rtpmap:97 MPEG4-GENERIC/44100/2",
            "a=fmtp:97 profile-level-id=1;mode=AAC-hbr;sizelength=16;indexlength=3;indexdeltalength=3;config=1390",
            "a=control:trackID=1",
        ).joinToString("\r\n") + "\r\n"
    }

    val requests: MutableList<RecordedRequest> = Collections.synchronizedList(ArrayList())
    private val server: ServerSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port: Int = server.localPort
    private val threads = ArrayList<Thread>()
    private val teardownLatch = CountDownLatch(1)
    private val connectionLatch = CountDownLatch(1)
    @Volatile private var running = true
    @Volatile private var playDone = false
    @Volatile var connectionCount = 0
        private set
    // True while the accept thread is parked inside server.accept() (see awaitIdleAcceptor).
    private val acceptorParked = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var lastPublicHeader: String? = null
        private set

    // Answer exactly the first keepalive after PLAY with 454 (KEEPALIVE_454 scenario), then stay quiet.
    @Volatile var failFirstKeepalive = true

    // START_BLOCK_LAB_PUMP_KNOBS
    // Plan 13-07 streaming-mode knobs (all SYNTH, loopback-only).
    /** When set, DESCRIBE serves this instead of DEFAULT_SDP (tests pass FakeRtspServer.LAB_SDP). */
    var sdpOverride: String? = null
    /** Segment shape of the LAB_* writer thread. */
    var pumpMode: PumpMode = PumpMode.BATCHES
    /** Video AU groups per repetition cycle of the pump (each cycle emits groupCount AUs). */
    var auGroupCount: Int = 24
    /** Sleep between pump batches; tests compress to 5-10ms (lab real pacing is 66ms). */
    var pumpIntervalMs: Long = 8L
    /** SPLIT_ANSWER only: silence before each answer so the client's read times out at the keepalive deadline
     *  and awaitKeepaliveAnswer engages (advisory N1 — the window is otherwise unreachable while media flows). */
    var pumpQuietMs: Long = 0L
    /** Count of keepalive answers embedded into segments so far (diagnostic evidence). */
    val keepaliveCycles = AtomicInteger(0)
    /** Interleaved channel audio frames go on. Scenario pair switch (13-08): default 1 = the lab quirk
     *  (audio collides with video RTCP ch); tests pass 2 for the correct negotiated-channel server shape. */
    var audioChannel: Int = 1
    /** Marker policy; normally derived from the scenario (LAB_LIVE=EXACT, LAB_NO_MARKER=NONE). */
    var markerMode: LabMarkerMode = LabMarkerMode.EXACT
    /** CSeq stamped into keepalive answers for MIXED_SEGMENT / SPLIT_ANSWER. -1 = auto: the pump answers the
     *  most recent GET_PARAMETER/OPTIONS request seen by this connection's handler (device-faithful timing). */
    @Volatile var keepaliveCseq: Int = -1
    /** Bytes of the most recent write() — coalescing evidence for the deterministic read test. */
    @Volatile var lastWriteSize: Int = 0
        private set
    val pumpFramesWritten = AtomicInteger(0)
    val pumpBatchesWritten = AtomicInteger(0)
    /** Total $-frame bytes the pump has written (feedBytes lower bound for the coalescing pin). */
    val pumpMediaBytes = java.util.concurrent.atomic.AtomicLong(0)
    // END_BLOCK_LAB_PUMP_KNOBS

    val baseUrl: String get() = "rtsp://127.0.0.1:$port/stream"

    fun start() {
        val t = Thread({ acceptLoop() }, "fake-rtsp-accept").apply { isDaemon = true }
        threads += t
        t.start()
        // Ensure the acceptor is blocked in accept() before the first connect attempt — on this machine a
        // pending-backlog SYN can fail with BindException if accepted too early (probe: 4ms).
        awaitIdleAcceptor(2000)
    }

    // Test seam: block until the acceptor is parked in accept(). Used by tests that must observe connection #1
    // ending before opening #2 (a pending-backlog SYN on this machine can otherwise fail spuriously).
    fun awaitIdleAcceptor(ms: Long) {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (acceptorParked.get()) return
            runCatching { Thread.sleep(5) }
        }
    }

    // Pump-mode helper for RtspClientTest: park a raw loopback client socket at FakeRtspServer's port and wait
    // until the request reader has consumed it, so the next connect cannot hit a pending-backlog SYN. The probe
    // authenticates (digest) so OPTIONS gets 200 and the handler loops back to readRequest — its connection
    // never sends PLAY, so no media frames reach it. Reading the "RTSP/1.0" prefix proves accept+parse done.
    fun awaitPendingConnectionDrained(timeoutMs: Long = 3000): Boolean {
        val probe = try {
            Socket().apply {
                connect(InetSocketAddress("127.0.0.1", port), timeoutMs.toInt().coerceAtMost(1000))
                getOutputStream().apply {
                    write("OPTIONS rtsp://127.0.0.1:$port/stream RTSP/1.0\r\nCSeq: 900\r\n\r\n".toByteArray())
                    flush()
                }
            }
        } catch (e: Exception) {
            return false
        }
        var drained = false
        try {
            probe.soTimeout = timeoutMs.toInt().coerceAtMost(3000)
            val inp = probe.getInputStream()
            val outp = probe.getOutputStream()
            // Read the first answer line; if it is a 401 challenge, replay authenticated once.
            val first = readProbeLine(inp) ?: return false.also { runCatching { probe.close() } }
            if (first.contains("401")) {
                val auth = Regex("nonce=\"([^\"]*)\"").find(first)?.groupValues?.get(1) ?: NONCE_A
                val ha1 = md5Hex("$username:$realm:$password")
                val ha2 = md5Hex("OPTIONS:rtsp://127.0.0.1:$port/stream")
                val nc = "00000001"
                val resp = md5Hex("$ha1:$auth:$nc:$CNONCE:auth:$ha2")
                outp.write(
                    ("OPTIONS rtsp://127.0.0.1:$port/stream RTSP/1.0\r\nCSeq: 901\r\nAuthorization: Digest username=\"$username\", realm=\"$realm\", " +
                        "nonce=\"$auth\", uri=\"rtsp://127.0.0.1:$port/stream\", qop=auth, nc=$nc, cnonce=\"$CNONCE\", response=\"$resp\"\r\n\r\n")
                        .toByteArray(),
                )
                outp.flush()
            }
            val second = readProbeLine(inp)
            drained = second != null
        } catch (e: Exception) {
            // Timeout / reset: treat as not drained.
        }
        runCatching { probe.close() }
        awaitIdleAcceptor(timeoutMs)
        return drained
    }

    private fun readProbeLine(inp: java.io.InputStream): String? {
        val sb = StringBuilder()
        try {
            while (true) {
                val b = inp.read()
                if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                sb.append(b.toChar())
                if (sb.endsWith("\r\n\r\n")) return sb.toString()
                if (sb.length > 8192) return sb.toString()
            }
        } catch (e: Exception) {
            return if (sb.isEmpty()) null else sb.toString()
        }
    }

    fun awaitTeardown(ms: Long): Boolean = teardownLatch.await(ms, TimeUnit.MILLISECONDS)

    fun awaitConnection(ms: Long): Boolean = connectionLatch.await(ms, TimeUnit.MILLISECONDS)

    fun stop() {
        running = false
        runCatching { server.close() }
        threads.forEach { it.interrupt() }
    }

    private fun acceptLoop() {
        while (running) {
            acceptorParked.set(true)
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                return
            }
            acceptorParked.set(false)
            connectionCount++
            connectionLatch.countDown()
            val t = Thread({ handle(socket) }, "fake-rtsp-conn").apply { isDaemon = true }
            threads += t
            t.start()
        }
    }

    // START_BLOCK_REQUEST_LOOP
    private fun handle(socket: Socket) {
        var connAuthedLocal = false
        var connStaleIssued = false
        try {
            socket.tcpNoDelay = true
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            var streaming = false
            var droppedOnce = false
            // Last keepalive CSeq seen on this connection — the LAB_* pump embeds the answer INSIDE its media
            // batches (MIXED_SEGMENT / SPLIT_ANSWER), which is what the device stream actually did: the client's
            // own readResponse byte-loop never sees a bare ASCII answer racing with $-frames.
            var lastKeepaliveCseq = -1
            while (running && !socket.isClosed) {
                if (scenario == FakeScenario.DROP_MID_STREAM && streaming && !droppedOnce) {
                    // Simulate the camera vanishing mid-session without TEARDOWN.
                    droppedOnce = true
                    runCatching { socket.close() }
                    return
                }
                val raw = readRequest(input) ?: return
                val first = String(raw, Charsets.ISO_8859_1)
                val headLine = first.substringBefore("\r\n")
                val method = headLine.substringBefore(' ')
                val uri = headLine.substringAfter(' ').substringBefore(' ')
                val headerText = first.substringAfter("\r\n")
                val headerPart = headerText.substringBefore("\r\n\r\n")
                val headers = LinkedHashMap<String, String>()
                headerPart.split("\r\n").forEach { line ->
                    val idx = line.indexOf(':')
                    if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
                val cseq = headers["cseq"]?.toIntOrNull()
                headers["_method"] = method.uppercase()
                // Per-connection auth state: a shared flag would leak authentication from one connection to the
                // next (13-02 diagnosis trap).
                val authOkNow = needsAuth() && accepts(headers, method)
                if (authOkNow) connAuthedLocal = true
                synchronized(requests) { requests += RecordedRequest(method, uri, cseq, headers, ByteArray(0)) }
                if (method.equals("TEARDOWN", ignoreCase = true)) teardownLatch.countDown()
                if (scenario == FakeScenario.SILENT_AFTER_PLAY && streaming) continue // never answer again
                val isKeepaliveAfterPlay = playDone &&
                    (method.equals("GET_PARAMETER", true) || method.equals("OPTIONS", true))
                // Capture BEFORE responding: the LAB pump answers keepalives inside its own media segments, and
                // the client may fire the next deadline while this handler is still in readRequest — a supplier
                // updated after respond() would lose that CSeq forever.
                if (isKeepaliveAfterPlay && cseq != null) lastKeepaliveCseq = cseq
                if (scenario == FakeScenario.LAB_LIVE || scenario == FakeScenario.LAB_NO_MARKER) {
                    // LAB mode answers post-PLAY keepalives ONLY through the media pump (mixed/split segments),
                    // never as a standalone response — faithful to the device race and required by SPLIT_ANSWER.
                    val answeredInline = isKeepaliveAfterPlay &&
                        (pumpMode == PumpMode.MIXED_SEGMENT || pumpMode == PumpMode.SPLIT_ANSWER)
                    respond(output, method, uri, headers, cseq, false, connAuthedLocal, connStaleIssued) { connStaleIssued = it }
                    output.flush()
                    if (!answeredInline) { /* handshake OPTIONS answered inline above; nothing else */ }
                } else {
                    respond(output, method, uri, headers, cseq, isKeepaliveAfterPlay, connAuthedLocal, connStaleIssued) { connStaleIssued = it }
                    output.flush()
                }
                if (method.equals("PLAY", ignoreCase = true)) {
                    streaming = true
                    playDone = true
                    if (streamBytes.isNotEmpty()) {
                        output.write(streamBytes)
                        output.flush()
                    }
                    if (scenario == FakeScenario.LAB_LIVE || scenario == FakeScenario.LAB_NO_MARKER) {
                        startLabPump(output, socket) { if (keepaliveCseq >= 0) keepaliveCseq else lastKeepaliveCseq }
                    }
                    if (scenario == FakeScenario.SILENT_AFTER_PLAY) {
                        // Keep the socket open but silent: close() must still finish bounded.
                        continue
                    }
                }
            }
        } catch (e: Exception) {
            // The socket died mid-script (client close / scripted drop): normal end of this connection.
        } finally {
            runCatching { socket.close() }
        }
    }

    // START_BLOCK_LAB_PUMP
    // Continuous writer thread started after PLAY for LAB_* scenarios. Mirrors .rtsp-lab/rtsp_lab_server.py
    // pump(): single NAL per packet, marker policy from markerMode (EXACT = last NAL of each AU; NONE = the
    // starvation shape), ts += 6000 per AU, audio every other batch on `audioChannel` (the lab quirk = ch 1).
    // BATCHES writes whole frame-groups per flush so a client 8192-byte read returns MULTIPLE $-frames;
    // SPLIT_FRAMES writes one frame in halves with a flush between to force reads straddling frame boundaries;
    // MIXED_SEGMENT appends a keepalive answer INSIDE a media segment; SPLIT_ANSWER writes the ASCII head, then
    // a $-frame, then the CRLFCRLF tail as separate writes — the awaitKeepaliveAnswer private-ctrl hazard.
    private fun startLabPump(output: java.io.OutputStream, socket: Socket, cseqSupplier: () -> Int = { keepaliveCseq }) {
        val mode = if (scenario == FakeScenario.LAB_NO_MARKER) LabMarkerMode.NONE else markerMode
        val groups = RtpTestFixtures.labAuGroups(auGroupCount.coerceAtLeast(4))
        val t = Thread({
            var seqV = 0
            var tsV = 0L
            var seqA = 0
            var tsA = 0L
            var cycle = 0
            fun nextVideoBatch(groupSubset: List<List<ByteArray>> = groups): List<ByteArray> {
                // labVideoFrames already wraps each packet in its own $-frame (one NAL per packet — the lab
                // shape). Do NOT double-wrap.
                val frames = RtpTestFixtures.labVideoFrames(groupSubset, mode, seqV, tsV)
                seqV = (seqV + groupSubset.sumOf { it.size }) and 0xFFFF
                tsV += 6000L * groupSubset.size
                pumpFramesWritten.addAndGet(frames.size)
                return frames
            }
            try {
                while (running && !socket.isClosed) {
                    when (pumpMode) {
                        PumpMode.BATCHES -> {
                            val batch = ArrayList(nextVideoBatch())
                            if (cycle % 2 == 0) {
                                batch += RtpTestFixtures.interleaved(audioChannel, RtpTestFixtures.aacHbrRaw(seqA, tsA))
                                seqA++; tsA += 1024
                            }
                            writeBatch(output, batch)
                        }
                        PumpMode.SPLIT_FRAMES -> {
                            for (f in nextVideoBatch()) {
                                if (!running || socket.isClosed) return@Thread
                                writeRaw(output, f.copyOfRange(0, f.size / 2))
                                writeRaw(output, f.copyOfRange(f.size / 2, f.size))
                            }
                            if (cycle % 2 == 0) {
                                writeRaw(output, RtpTestFixtures.interleaved(audioChannel, RtpTestFixtures.aacHbrRaw(seqA, tsA)))
                                seqA++; tsA += 1024
                            }
                            pumpBatchesWritten.incrementAndGet()
                        }
                        PumpMode.MIXED_SEGMENT -> {
                            val seg = ByteArrayOutputStream()
                            val frames = nextVideoBatch()
                            frames.take(2).forEach { seg.write(it) }
                            val kaCseq = cseqSupplier()
                            if (kaCseq >= 0 && kaCseq != lastAnsweredCseq.get()) { seg.write(RtpTestFixtures.keepaliveAnswer(kaCseq)); markKeepaliveAnswered(kaCseq); keepaliveCycles.incrementAndGet() }
                            frames.drop(2).forEach { seg.write(it) }
                            writeRaw(output, seg.toByteArray())
                            pumpBatchesWritten.incrementAndGet()
                        }
                        PumpMode.SPLIT_ANSWER -> {
                            val kaCseq = cseqSupplier()
                            if (kaCseq >= 0 && kaCseq != lastAnsweredCseq.get()) {
                                // Hazard replay: quiet window (client read times out at the keepalive deadline
                                // → awaitKeepaliveAnswer engages), then partial ASCII head … $-frame … tail.
                                if (pumpQuietMs > 0) runCatching { Thread.sleep(pumpQuietMs) }
                                val ans = RtpTestFixtures.keepaliveAnswer(kaCseq)
                                val split = "RTSP/1.0 200 OK\r\n".length
                                writeRaw(output, ans.copyOfRange(0, split))
                                val oneFrame = nextVideoBatch(listOf(groups[cycle % groups.size]))
                                writeRaw(output, oneFrame[0])
                                writeRaw(output, ans.copyOfRange(split, ans.size))
                                markKeepaliveAnswered(kaCseq)
                                keepaliveCycles.incrementAndGet()
                            } else {
                                writeBatch(output, ArrayList(nextVideoBatch()))
                            }
                        }
                    }
                    cycle++
                    runCatching { Thread.sleep(pumpIntervalMs) }
                }
            } catch (e: Exception) {
                // Client closed mid-stream: normal pump death.
            }
        }, "fake-rtsp-pump").apply { isDaemon = true }
        threads += t
        t.start()
    }

    // Pump-mode helper: tests read this to learn a keepalive was answered inside a media segment.
    private var lastAnsweredCseq = AtomicInteger(-1)
    fun awaitKeepaliveAnswered(cseq: Int, ms: Long): Boolean {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (lastAnsweredCseq.get() == cseq) return true
            runCatching { Thread.sleep(5) }
        }
        return false
    }
    private fun markKeepaliveAnswered(cseq: Int) { lastAnsweredCseq.set(cseq) }

    private fun writeBatch(output: java.io.OutputStream, frames: List<ByteArray>) {
        val seg = ByteArrayOutputStream()
        frames.forEach { seg.write(it) }
        writeRaw(output, seg.toByteArray())
        pumpBatchesWritten.incrementAndGet()
    }

    private fun writeRaw(output: java.io.OutputStream, bytes: ByteArray) {
        output.write(bytes)
        output.flush()
        lastWriteSize = bytes.size
        pumpMediaBytes.addAndGet(bytes.size.toLong())
    }
    // END_BLOCK_LAB_PUMP

    private fun readRequest(input: java.io.InputStream): ByteArray? {
        val buf = ByteArrayOutputStream(256)
        var sawDoubleCrLf = false
        var contentLength = 0
        var headerEnd = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toByteArray()
            buf.write(b)
            val bytes = buf.toByteArray()
            if (!sawDoubleCrLf && bytes.size >= 4) {
                val n = bytes.size
                if (bytes[n - 4] == 13.toByte() && bytes[n - 3] == 10.toByte() &&
                    bytes[n - 2] == 13.toByte() && bytes[n - 1] == 10.toByte()
                ) {
                    sawDoubleCrLf = true
                    headerEnd = n
                    val text = String(bytes, 0, n, Charsets.ISO_8859_1).lowercase()
                    contentLength = Regex("content-length:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                }
            }
            if (sawDoubleCrLf && buf.size() >= headerEnd + contentLength) return buf.toByteArray()
        }
    }
    // END_BLOCK_REQUEST_LOOP

    // START_BLOCK_RESPONSES
    private fun respond(output: java.io.OutputStream, method: String, uri: String, headers: Map<String, String>, cseq: Int?, keepaliveAfterPlay: Boolean = false, connAuthedLocal: Boolean = false, connStaleIssued: Boolean = false, onStaleIssued: (Boolean) -> Unit = {}) {
        val authorized = connAuthedLocal || !needsAuth() || accepts(headers, method)
        if (demandsChallenge(method, connAuthedLocal) && !authorized) {
            challengeAndReject(output, method, uri, headers, cseq, connStaleIssued, onStaleIssued)
            return
        }
        if (keepaliveAfterPlay && scenario == FakeScenario.KEEPALIVE_454 && failFirstKeepalive) {
            failFirstKeepalive = false
            output.write("RTSP/1.0 454 Session Not Found\r\nCSeq: ${cseq ?: 0}\r\n\r\n".toByteArray())
            return
        }
        when (method.uppercase()) {
            "OPTIONS" -> {
                val public = buildString {
                    append("RTSP/1.0 200 OK\r\nCSeq: ${cseq ?: 0}\r\n")
                    if (advertiseGetParameter) append("Public: OPTIONS, DESCRIBE, SETUP, PLAY, GET_PARAMETER, TEARDOWN\r\n")
                    else append("Public: OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN\r\n")
                    append("Session: SYNTHSESSION\r\n\r\n")
                }
                lastPublicHeader = public
                output.write(public.toByteArray())
            }
            "DESCRIBE" -> {
                if (scenario == FakeScenario.DESCRIBE_404) {
                    output.write("RTSP/1.0 404 Not Found\r\nCSeq: ${cseq ?: 0}\r\n\r\n".toByteArray())
                    return
                }
                val body = (sdpOverride ?: sdp).toByteArray()
                val resp = "RTSP/1.0 200 OK\r\nCSeq: ${cseq ?: 0}\r\nContent-Type: application/sdp\r\nContent-Length: ${body.size}\r\n\r\n"
                output.write(resp.toByteArray() + body)
            }
            "SETUP" -> {
                val transport = headers["transport"].orEmpty()
                val inter = Regex("interleaved=(\\d+)-(\\d+)").find(transport)
                val c0 = inter?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val c1 = inter?.groupValues?.get(2)?.toIntOrNull() ?: 1
                val resp = "RTSP/1.0 200 OK\r\nCSeq: ${cseq ?: 0}\r\n" +
                    "Transport: RTP/AVP/TCP;unicast;interleaved=$c0-$c1\r\n" +
                    "Session: SYNTHSESSION;timeout=$sessionTimeoutSec\r\n\r\n"
                output.write(resp.toByteArray())
            }
            "PLAY" -> {
                val resp = "RTSP/1.0 200 OK\r\nCSeq: ${cseq ?: 0}\r\nRTP-Info: url=$baseUrl/trackID=0;seq=1\r\nSession: SYNTHSESSION\r\n\r\n"
                output.write(resp.toByteArray())
            }
            "GET_PARAMETER", "SET_PARAMETER", "TEARDOWN" -> {
                output.write("RTSP/1.0 200 OK\r\nCSeq: ${cseq ?: 0}\r\nSession: SYNTHSESSION\r\n\r\n".toByteArray())
            }
            else -> output.write("RTSP/1.0 501 Not Implemented\r\nCSeq: ${cseq ?: 0}\r\n\r\n".toByteArray())
        }
    }

    private fun needsAuth(): Boolean = scenario != FakeScenario.NO_AUTH && username != null

    // The OPTIONS handshake is never challenged (RFC 2326 practice): only media-session methods demand auth.
    private fun demandsChallenge(method: String, connAuthed: Boolean = false): Boolean =
        needsAuth() && !connAuthed && !method.equals("OPTIONS", ignoreCase = true)

    private fun challengeAndReject(output: java.io.OutputStream, method: String, uri: String, headers: Map<String, String>, cseq: Int?, connStaleIssued: Boolean, onStaleIssued: (Boolean) -> Unit) {
        // A challenge must never repeat the nonce the client already answered: that reads as exhausted creds.
        // NORMAL (wrong-password tests) issues a fresh nonce on the second 401; STALE_ONCE flags stale=true.
        val useNonce = if (scenario == FakeScenario.STALE_ONCE && connStaleIssued) NONCE_B else NONCE_A
        val staleFlag = if (scenario == FakeScenario.STALE_ONCE && connStaleIssued) ", stale=true" else ""
        if (scenario == FakeScenario.STALE_ONCE) onStaleIssued(true)
        val challenge = "Digest realm=\"$realm\", nonce=\"$useNonce\", qop=\"auth\", algorithm=MD5$staleFlag"
        output.write(
            ("RTSP/1.0 401 Unauthorized\r\nCSeq: ${cseq ?: 0}\r\nWWW-Authenticate: $challenge\r\n\r\n").toByteArray(),
        )
    }

    private fun accepts(headers: Map<String, String>, method: String): Boolean {
        val auth = headers["authorization"] ?: return false
        if (auth.startsWith("Basic", ignoreCase = true)) {
            val expected = java.util.Base64.getEncoder().encodeToString("$username:$password".toByteArray())
            return auth.substring(6).trim() == expected
        }
        val nonce = Regex("nonce=\"([^\"]*)\"").find(auth)?.groupValues?.get(1) ?: return false
        val uriField = Regex("uri=\"([^\"]*)\"").find(auth)?.groupValues?.get(1) ?: return false
        val nc = Regex("nc=([0-9a-fA-F]{8})").find(auth)?.groupValues?.get(1)
        val cnonce = Regex("cnonce=\"([^\"]*)\"").find(auth)?.groupValues?.get(1)
        val response = Regex("response=\"([^\"]*)\"").find(auth)?.groupValues?.get(1) ?: return false
        val ha1 = md5Hex("$username:$realm:$password")
        val ha2 = md5Hex("${headers["_method"] ?: method}:$uriField")
        val expected = if (nc != null && cnonce != null) {
            md5Hex("$ha1:$nonce:$nc:$cnonce:auth:$ha2")
        } else {
            md5Hex("$ha1:$nonce:$ha2")
        }
        return response == expected
    }
    // END_BLOCK_RESPONSES
}

private fun md5Hex(s: String) = FakeRtspServer.md5Hex(s)
