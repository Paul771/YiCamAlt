// FILE: FakeRtspServer.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Loopback scriptable RTSP/1.0 server for JVM tests of RtspClient (plan 13-02 tracer).
//   SCOPE: ServerSocket on 127.0.0.1:0; speaks line-based RTSP with digest/basic challenges, serves a fixture
//     SDP, replies SETUP with the requested interleaved pair, injects $-framed RTP after PLAY, supports scripted
//     silent sockets / mid-stream drops / keepalive-454 variants; records method+CSeq+headers per request.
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
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// START_MODULE_MAP
//   FakeScenario - NORMAL | NO_AUTH | SILENT_AFTER_PLAY | KEEPALIVE_454 | DESCRIBE_404 | DROP_MID_STREAM | STALE_ONCE.
//   RecordedRequest - one parsed client request (method, cseq, headers lowercased, body).
//   FakeRtspServer - class: start(), port, requests, connectionCount, awaitTeardown(ms), awaitConnection(ms),
//     stop(), setStreamBytes().
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-02 Task 1 (RED): created as the test harness for RtspClient handshake/framing.
// END_CHANGE_SUMMARY

enum class FakeScenario { NORMAL, NO_AUTH, SILENT_AFTER_PLAY, KEEPALIVE_454, DESCRIBE_404, DROP_MID_STREAM, STALE_ONCE }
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
                respond(output, method, uri, headers, cseq, isKeepaliveAfterPlay, connAuthedLocal, connStaleIssued) { connStaleIssued = it }
                output.flush()
                if (method.equals("PLAY", ignoreCase = true)) {
                    streaming = true
                    playDone = true
                    if (streamBytes.isNotEmpty()) {
                        output.write(streamBytes)
                        output.flush()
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
                val body = sdp.toByteArray()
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
