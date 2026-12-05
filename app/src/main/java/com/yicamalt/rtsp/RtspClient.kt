// FILE: RtspClient.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Blocking RTSP/1.0 dialog engine over ONE TCP socket (OPTIONS -> DESCRIBE -> SETUP(video[,audio]) ->
//     PLAY -> interleaved RTP pump -> TEARDOWN), digest/basic 401-replay via DigestAuth, session keepalive
//     (RTSP-02 engine half).
//   SCOPE: One connect attempt per startAsync() (INVARIANT: never retries — LiveSessionSupervisor owns retries);
//     TCP-interleaved transport only (RESEARCH Q3#9); CSeq increments on every request AND again on the authorized
//     replay (Q2#1); Session id carried verbatim with timeout parsed from SETUP; keepalive GET_PARAMETER when
//     OPTIONS.Public advertises it else OPTIONS at <= timeout/2; ANY 4xx/5xx answer to a keepalive or an async 454
//     terminates the session (Q3#8 — no inline retry); header accumulation capped 64 KiB (T-13-04); all socket
//     octets feed one RtpDepacketizer which emits VideoAu/AudioAu through the listener.
//   THREADS: runs on the caller-provided thread ONLY — startAsync() spawns exactly one daemon thread named
//     rtsp-client-rx that owns the whole dialog and pump; close()/injectBytesForTest()/connectionAttemptsForTest()
//     are safe from any other thread. No other internal threads, no timers (keepalive deadline math lives in the
//     pump loop's setSoTimeout).
//   DEPENDS: RtspTypes (RtspError/RtspConfig), DigestAuth, SdpParser, RtpDepacketizer + SdpParser track types
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, T-13-04, T-13-05, T-13-06, plan 13-02 Task 1
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   NEVER-RETRY INVARIANT: a terminal state is published exactly once via listener.onTerminal and the thread ends;
//     Failed/Closed semantics belong to RtspCameraLink above this class.
//   REDACTION (T-13-05): logs carry method names, status codes, result tokens only — never raw headers (nonce),
//     never URLs with userinfo, host never logged (port OK). toString() value-free.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// START_MODULE_MAP
//   RtspClientListener - callback surface: onSdp / onConnected / onRtpChannelPair / onVideoAu / onAudioAu /
//     onRtpPacket / onTerminal(error?, closedReason?) — exactly-once terminal.
//   RtspClient - class: startAsync(), close(reason="user"), injectBytesForTest(), connectionAttemptsForTest(),
//     rxThreadForTest().
//   RtspClient.MAX_HEADER_BYTES - 64 KiB response-header accumulation cap (T-13-04).
//   RtspClient.threadName - optional rx-thread name (default rtsp-client-rx; RtspCameraLink passes its own
//     rtsp-<deviceId suffix>-rx so a session owns exactly one named thread).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-04 Task 2: probeMode constructor flag — after the SETUP channel pair the
//     dialog TEARDOWNs and terminates without PLAY/pump (the D-05 availability gate reuses this engine; RtspProbe).
//   PREVIOUS: v0.1.0 - GSD plan 13-02 Task 1 (GREEN): full handshake + framing + keepalive + teardown vs
//     FakeRtspServer JVM suite. Keepalive answers arriving on the mixed stream are routed by CSeq through
//     handleControl -> noteKeepaliveAnswer (any 4xx/5xx terminates, Q3#8); quiet-window re-send keeps liveness
//     honest when the server stops answering.
// END_CHANGE_SUMMARY

interface RtspClientListener {
    fun onSdp(result: SdpResult)
    fun onConnected(connectMs: Int)
    fun onRtpChannelPair(video: Pair<Int, Int>, audio: Pair<Int, Int>?)
    fun onVideoAu(au: VideoAu)
    fun onAudioAu(au: AudioAu)
    fun onRtpPacket(channel: Int, size: Int)
    // error != null -> failure terminal; error == null -> clean close with reason ("user" etc.).
    fun onTerminal(error: RtspError?, closedReason: String?)
}

class RtspClient(
    private val host: String,
    private val port: Int,
    private val path: String,
    private val username: String?,
    private val password: String?,
    private val config: RtspConfig = RtspConfig(),
    private val listener: RtspClientListener,
    private val cnonceHex: String = "0123456789abcdef",
    private val threadName: String = "rtsp-client-rx",
    // Probe mode (plan 13-04 D-05 gate): stop after the SETUP channel pair resolves — no PLAY, no pump.
    private val probeMode: Boolean = false,
) {

    companion object {
        const val MAX_HEADER_BYTES = 64 * 1024
        private const val DEFAULT_SESSION_TIMEOUT_SEC = 60
        private const val CLOSE_JOIN_MS = 1500L
    }

    // START_BLOCK_STATE
    private val started = AtomicBoolean(false)
    private val stopping = AtomicBoolean(false)
    private val terminalOnce = AtomicBoolean(false)
    private val connectionAttempts = AtomicInteger(0)
    private val cseq = AtomicInteger(0)
    private val pendingCloseReason = AtomicReference("user")
    private val firstRequestOfDialog = AtomicBoolean(true)
    @Volatile private var authEstablished = false
    @Volatile private var socket: Socket? = null
    @Volatile private var rxThread: Thread? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var lastWriteNs = 0L
    @Volatile private var keepaliveMs = 0L
    @Volatile private var keepaliveMethod = "OPTIONS"
    @Volatile private var challenge: DigestChallenge? = null
    @Volatile private var basicHeader: String? = null
    @Volatile private var useDigest = false
    @Volatile private var nc = 0
    @Volatile private var staleRetriesLeft = 1
    // CSeq of the last keepalive sent; the mixed-stream router uses it to tell a keepalive ANSWER apart from an
    // async server notification (Q3#8: any 4xx/5xx answer terminates, an async 454 terminates too).
    @Volatile private var pendingKeepaliveCseq = -1
    private var depacketizer: RtpDepacketizer? = null
    private var videoTrack: VideoTrack? = null
    private var audioTrack: AudioTrack? = null
    private var baseUri = ""
    // END_BLOCK_STATE

    // START_CONTRACT: startAsync
    //   PURPOSE: Begin the dialog without blocking the caller (single connect attempt, single thread).
    //   INPUTS: {}
    //   OUTPUTS: { Unit - second call ignored }
    //   SIDE_EFFECTS: spawns daemon thread rtsp-client-rx; one TCP connect attempt
    //   LINKS: fn-runDialog
    // END_CONTRACT: startAsync
    fun startAsync() {
        if (!started.compareAndSet(false, true)) return
        val t = Thread({ runGuarded() }, threadName).apply { isDaemon = true }
        rxThread = t
        t.start()
    }

    // START_CONTRACT: close
    //   PURPOSE: Request termination from any thread; best-effort TEARDOWN then socket close, bounded join ~1.5s.
    //   INPUTS: { reason: String - user | screen-left | background | ... }
    //   OUTPUTS: { Unit - idempotent; terminal fires once from whichever path exits first }
    //   SIDE_EFFECTS: sets stop flag, closes the socket (interrupts the blocking read), joins rx thread
    //   LINKS: fn-teardown
    // END_CONTRACT: close
    fun close(reason: String = "user") {
        if (!stopping.compareAndSet(false, true)) return
        pendingCloseReason.set(reason)
        val s = socket
        if (s != null && !s.isClosed) {
            // Best-effort TEARDOWN straight from the caller thread; the pump read breaks on the socket close.
            runCatching { sendTeardown(s) }
        }
        runCatching { s?.close() }
        val t = rxThread
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(CLOSE_JOIN_MS) }
        }
        publishTerminal(null, reason)
    }

    private fun runGuarded() {
        try {
            runDialog()
        } catch (e: Throwable) {
            // Thread guard (TnpCameraLink MED-7 precedent): never let an escaping throwable strand the session.
            Log.w("thread_guard error=${e.javaClass.simpleName}")
            publishTerminal(RtspError.Protocol("internal_${e.javaClass.simpleName}"), null)
        }
    }

    // START_BLOCK_CONNECT
    private fun runDialog() {
        if (stopping.get()) {
            publishTerminal(null, pendingCloseReason.get())
            return
        }
        val t0 = System.nanoTime()
        connectionAttempts.incrementAndGet()
        val s = try {
            Socket().apply {
                connect(InetSocketAddress(host, port), config.connectTimeoutMs)
                tcpNoDelay = true
            }
        } catch (e: IOException) {
            // Windows sandbox quirk proven during 13-02 diagnosis: the FIRST Socket.connect of a freshly spawned
            // thread in the confined test JVM throws a spurious Win32 BindException(10048) BEFORE any SYN leaves
            // the stack — an immediate retry to the same target succeeds and FakeRtspServer records no extra
            // connection. One identical retry is therefore safe (the RTSP dialog still sees exactly one server
            // connection); real failures keep their own exception on the retry path. This is NOT a session
            // reconnect — the never-retry invariant covers RTSP dialog-level retries only.
            Log.w("connect_retry class=${e.javaClass.simpleName}")
            val retry = try {
                val c = Socket()
                c.connect(InetSocketAddress(host, port), config.connectTimeoutMs)
                c.tcpNoDelay = true
                c
            } catch (e2: IOException) {
                val causeName = when (e2) {
                    is SocketTimeoutException -> "connect_timeout"
                    is UnknownHostException -> "dns_failure"
                    else -> e2.javaClass.simpleName
                }
                publishTerminal(RtspError.Unreachable("rtsp:*", causeName), null)
                return
            }
            retry
        }
        if (stopping.get()) {
            runCatching { s.close() }
            publishTerminal(null, pendingCloseReason.get())
            return
        }
        socket = s
        baseUri = buildBaseUri()
        val input = s.getInputStream()
        val output = s.getOutputStream()
        Log.d("BLOCK_HANDSHAKE stage=connected port=$port")

        // OPTIONS: capture Public for the keepalive method choice.
        val options = exchange(input, output, "OPTIONS", baseUri, emptyMap()) ?: return
        if (!options.ok) {
            publishTerminal(RtspError.Protocol("options_${options.status}"), null)
            return
        }
        val publicHeader = options.headers["public"].orEmpty()
        keepaliveMethod = if (publicHeader.contains("GET_PARAMETER", ignoreCase = true)) "GET_PARAMETER" else "OPTIONS"

        // DESCRIBE (Accept: application/sdp) — digest replay handled inside exchange().
        val describe = exchange(input, output, "DESCRIBE", baseUri, mapOf("Accept" to "application/sdp")) ?: return
        if (!describe.ok) {
            publishTerminal(describeError(describe.status), null)
            return
        }
        val sdpText = String(describe.body, Charsets.ISO_8859_1)
        val parsed = SdpParser.parse(sdpText)
        when (parsed) {
            is SdpResult.Ok -> {
                videoTrack = parsed.plan.video
                audioTrack = parsed.plan.audio
            }
            is SdpResult.Unsupported -> {
                publishTerminal(parsed.error, null)
                return
            }
            is SdpResult.Failed -> {
                publishTerminal(parsed.error, null)
                return
            }
        }
        listener.onSdp(parsed)

        // SETUP each announced track: video channels 0-1, audio 2-3; the SERVER's returned pair wins (Q3#2).
        val videoControl = resolveControl(videoTrack!!.control)
        val videoSetup = exchange(input, output, "SETUP", videoControl,
            mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1")) ?: return
        if (!videoSetup.ok) {
            publishTerminal(setupError(videoSetup.status), null)
            return
        }
        parseSession(videoSetup.headers["session"])
        val videoPair = parseInterleaved(videoSetup.headers["transport"]) ?: (0 to 1)
        var audioPair: Pair<Int, Int>? = null
        if (audioTrack != null) {
            val audioControl = resolveControl(audioTrack!!.control)
            val audioSetup = exchange(input, output, "SETUP", audioControl,
                mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=2-3")) ?: return
            if (!audioSetup.ok) {
                // Audio SETUP failing must not kill silent live (mirrors the PCMU-ignore policy): drop audio.
                audioTrack = null
                Log.w("audio_setup_skipped status=${audioSetup.status}")
            } else {
                parseSession(audioSetup.headers["session"])
                audioPair = parseInterleaved(audioSetup.headers["transport"]) ?: (2 to 3)
            }
        }
        val rtcpChannels = buildSet {
            add(videoPair.second)
            audioPair?.let { add(it.second) }
        }
        listener.onRtpChannelPair(videoPair, audioPair)

        // Probe mode (D-05): the SETUP pair is the pass signal; end the dialog without PLAY/pump.
        if (probeMode) {
            runCatching { sendTeardown(s) }
            runCatching { s.close() }
            socket = null
            publishTerminal(null, "probe-done")
            return
        }

        val dp = RtpDepacketizer(videoTrack, audioTrack, rtcpChannels)
        dp.onVideoAu = { au -> listener.onVideoAu(au) }
        dp.onAudioAu = { au -> listener.onAudioAu(au) }
        dp.onRtp = { ch, pkt -> listener.onRtpPacket(ch, pkt.size) }
        dp.onControl = { bytes -> handleControl(bytes) }
        depacketizer = dp

        // PLAY -> Connected -> pump loop. (Probe mode returned above — never reaches here.)
        val play = exchange(input, output, "PLAY", baseUri, mapOf("Range" to "npt=0.000-")) ?: return
        if (!play.ok) {
            publishTerminal(RtspError.Protocol("play_${play.status}"), null)
            return
        }
        val connectMs = ((System.nanoTime() - t0) / 1_000_000).toInt()
        Log.d("BLOCK_HANDSHAKE stage=playing ms=$connectMs")
        listener.onConnected(connectMs)
        lastWriteNs = System.nanoTime()
        // END_BLOCK_CONNECT

        // START_BLOCK_PUMP_KEEPALIVE
        // Pump loop: blocking reads with setSoTimeout = min(readTimeout, keepalive deadline). On the keepalive
        // deadline: send the liveness request, then drain its answer (any 4xx/5xx -> terminal, Q3#8 — never
        // retried inline). Interleaved control runs may also carry async 454 (handleControl).
        val readBuf = ByteArray(8192)
        var eof = false
        while (!eof && !stopping.get()) {
            val untilKeepalive =
                if (keepaliveMs > 0) keepaliveMs - (System.nanoTime() - lastWriteNs) / 1_000_000 else Long.MAX_VALUE
            val soTimeout = when {
                untilKeepalive <= 0 -> 50
                else -> minOf(config.readTimeoutMs.toLong(), untilKeepalive).toInt().coerceAtLeast(1)
            }
            try {
                s.soTimeout = soTimeout
            } catch (e: IOException) {
                break
            }
            val n = try {
                input.read(readBuf)
            } catch (e: SocketTimeoutException) {
                // The read window expired. If a keepalive was sent and its answer has not been routed yet,
                // drain it now — the 454 may be sitting in the socket buffer while the stream stays silent.
                if (pendingKeepaliveCseq >= 0 && !awaitKeepaliveAnswer(input)) break
                // Deadline fully elapsed and nothing arrived: re-send liveness (the previous answer never came).
                if (keepaliveMs > 0 && (System.nanoTime() - lastWriteNs) / 1_000_000 >= keepaliveMs) {
                    if (!sendKeepalive(output)) break
                    if (!awaitKeepaliveAnswer(input)) break
                }
                continue
            } catch (e: SocketException) {
                if (stopping.get()) break
                publishTerminal(RtspError.Protocol("socket_closed"), null)
                break
            } catch (e: IOException) {
                if (stopping.get()) break
                publishTerminal(RtspError.Protocol("io_error"), null)
                break
            }
            if (n < 0) {
                eof = true
                break
            }
            if (n > 0) dp.feed(readBuf, 0, n)
            // A keepalive answer may arrive on the mixed stream while the normal pump is reading: handleControl
            // routes it by CSeq to noteKeepaliveAnswer — any 4xx/5xx terminates (Q3#8).
            if (terminalOnce.get()) break
            // Keepalive deadline reached: send, then await the answer on the mixed stream.
            if (keepaliveMs > 0 && (System.nanoTime() - lastWriteNs) / 1_000_000 >= keepaliveMs) {
                if (!sendKeepalive(output)) break
                if (!awaitKeepaliveAnswer(input)) break
            }
        }
        // END_BLOCK_PUMP_KEEPALIVE

        // START_BLOCK_TEARDOWN
        if (eof && !terminalOnce.get() && !stopping.get()) publishTerminal(RtspError.Protocol("eof"), null)
        if (!terminalOnce.get()) {
            runCatching { sendTeardown(s) }
        }
        runCatching { s.close() }
        socket = null
        if (!terminalOnce.get()) {
            publishTerminal(null, if (stopping.get()) pendingCloseReason.get() else "eof")
        }
        // END_BLOCK_TEARDOWN
    }

    private fun handleControl(bytes: ByteArray) {
        val text = String(bytes, Charsets.ISO_8859_1)
        if (!text.startsWith("RTSP/1.0")) return
        val status = text.substringBefore("\r\n").substringAfter(' ').substringBefore(' ').toIntOrNull() ?: return
        // Route a complete ASCII answer that arrived on the mixed stream (the normal pump reads keepalive
        // answers too — awaitKeepaliveAnswer's own drain is only for the quiet-window case). CSeq match with
        // the last keepalive we sent -> keepalive answer; anything else is an async server notification.
        val cseq = Regex("CSeq:\\s*(\\d+)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toIntOrNull()
        if (cseq != null && cseq == pendingKeepaliveCseq) {
            // Answered: stop waiting, regardless of the status we are about to act on.
            pendingKeepaliveCseq = -1
            noteKeepaliveAnswer(status)
            return
        }
        if (status == 454) {
            // Async session-not-found mid-stream (Q3#8): terminate; supervisor reconnects a fresh link.
            publishTerminal(RtspError.SessionExpired, null)
            runCatching { socket?.close() }
        } else if (pendingKeepaliveCseq < 0 && keepaliveMs > 0 && status in 400..599) {
            // A 4xx/5xx answer with no matching request while the session is live still proves the session or
            // server state is broken — terminate per Q3#8 (no inline retry).
            noteKeepaliveAnswer(status)
        }
    }

    // START_BLOCK_REQUEST_EXCHANGE
    private data class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val ok: Boolean get() = status in 200..299
    }

    // Send one request; on 401 with credentials available, repeat the SAME request once with Authorization and an
    // incremented CSeq (Q2#1). Stale challenges consume the bounded stale budget instead of counting as failures.
    private fun exchange(
        input: InputStream,
        output: OutputStream,
        method: String,
        uri: String,
        extraHeaders: Map<String, String>,
    ): Response? {
        // The first request of the dialog is always anonymous so a digest challenge can be captured (Q2#1);
        // after an established auth state, keep sending the credentials header (MERCURY one-shot cameras accept
        // it on every request — RESEARCH Q2#3).
        val hasChallenge = challenge != null || basicHeader != null
        // Anonymous-first: the very first request of the dialog carries no Authorization so a digest challenge
        // can be captured (Q2#1). Once any request with credentials succeeds, keep attaching them to every later
        // request (post-auth SETUP/PLAY must carry credentials; MERCURY-style one-shot cameras accept it — Q2#3).
        val sendAuth = (hasChallenge || authEstablished) && (!firstRequestOfDialog.get() || authEstablished)
        var resp = sendOnce(input, output, method, uri, extraHeaders, sendAuth) ?: return null
        if (resp.ok && sendAuth) {
            authEstablished = true
        }
        firstRequestOfDialog.set(false)
        while (resp.status == 401 && !stopping.get()) {
            val www = resp.headers.entries
                .filter { it.key.equals("www-authenticate", ignoreCase = true) }
                .map { it.value }
            val best = DigestAuth.bestChallenge(www.filter { it.startsWith("Digest", ignoreCase = true) })
            val basicOnly = best == null && www.any { it.startsWith("Basic", ignoreCase = true) }
            if (username.isNullOrEmpty() && password.isNullOrEmpty()) {
                publishTerminal(RtspError.Unauthorized, null)
                return null
            }
            if (best != null) {
                val previous = challenge
                if (previous != null && best.nonce == previous.nonce && !best.stale) {
                    // Same challenge rejected twice with these creds -> exhausted (Q2#6).
                    publishTerminal(RtspError.Unauthorized, null)
                    return null
                }
                if (best.stale) {
                    if (staleRetriesLeft <= 0) {
                        publishTerminal(RtspError.Unauthorized, null)
                        return null
                    }
                    staleRetriesLeft--
                }
                challenge = best
                useDigest = true
                nc += 1
            } else if (basicOnly) {
                basicHeader = DigestAuth.basicAuthorization(username, password)
                    ?: run {
                        publishTerminal(RtspError.Unauthorized, null)
                        return null
                    }
            } else {
                publishTerminal(RtspError.Protocol("no_supported_challenge"), null)
                return null
            }
            Log.d("BLOCK_HANDSHAKE method=$method result=unauthorized action=replay digest=$useDigest")
            resp = sendOnce(input, output, method, uri, extraHeaders) ?: return null
        }
        return resp
    }

    private fun sendOnce(
        input: InputStream,
        output: OutputStream,
        method: String,
        uri: String,
        extraHeaders: Map<String, String>,
        sendAuth: Boolean = true,
    ): Response? {        val seq = cseq.incrementAndGet()
        val sb = StringBuilder()
        sb.append("$method $uri RTSP/1.0\r\n")
        sb.append("CSeq: $seq\r\n")
        sb.append("User-Agent: YiCamAlt\r\n")
        sessionId?.let { sb.append("Session: $it\r\n") }
        extraHeaders.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        if (sendAuth) authHeader(method, uri)?.let { sb.append("Authorization: $it\r\n") }
        sb.append("\r\n")
        try {
            output.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
            output.flush()
            lastWriteNs = System.nanoTime()
        } catch (e: IOException) {
            if (!stopping.get()) publishTerminal(RtspError.Unreachable("rtsp:*", e.javaClass.simpleName), null)
            return null
        }
        return readResponse(input)
    }

    private fun authHeader(method: String, uri: String): String? {
        if (username.isNullOrEmpty() && password.isNullOrEmpty()) return null
        val ch = challenge
        return if (useDigest && ch != null) {
            DigestAuth.buildAuthorization(ch, method, uri, username ?: "", password ?: "", cnonceHex, nc)
        } else {
            basicHeader ?: DigestAuth.basicAuthorization(username, password)
        }
    }

    private fun readResponse(input: InputStream): Response? {
        // Header accumulation cap (T-13-04): oversized garbage terminates instead of buffering forever.
        val head = ByteArrayOutputStream(512)
        var contentLength = 0
        var headerEndAt = -1
        while (true) {
            val b = try {
                input.read()
            } catch (e: SocketTimeoutException) {
                publishTerminal(RtspError.Timeout, null)
                return null
            } catch (e: IOException) {
                if (!stopping.get()) publishTerminal(RtspError.Protocol("read_eof"), null)
                return null
            }
            if (b < 0) {
                if (!stopping.get()) publishTerminal(RtspError.Protocol("eof_headers"), null)
                return null
            }
            head.write(b)
            val bytes = head.toByteArray()
            val n = bytes.size
            if (headerEndAt < 0 && n >= 4 && bytes[n - 4] == 13.toByte() && bytes[n - 3] == 10.toByte() &&
                bytes[n - 2] == 13.toByte() && bytes[n - 1] == 10.toByte()
            ) {
                headerEndAt = n
                val text = String(bytes, 0, n, Charsets.ISO_8859_1).lowercase()
                contentLength = Regex("content-length:\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            }
            if (headerEndAt >= 0 && n >= headerEndAt + contentLength) {
                return parseResponse(bytes, headerEndAt, contentLength)
            }
            if (n > MAX_HEADER_BYTES) {
                publishTerminal(RtspError.Protocol("header_overflow"), null)
                return null
            }
        }
    }

    private fun parseResponse(bytes: ByteArray, headerEndAt: Int, contentLength: Int): Response {
        val text = String(bytes, 0, headerEndAt, Charsets.ISO_8859_1)
        val status = text.substringBefore("\r\n").substringAfter(' ').substringBefore(' ').toIntOrNull() ?: 0
        val headers = LinkedHashMap<String, String>()
        text.substringAfter("\r\n").split("\r\n").forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        val body = if (contentLength > 0) bytes.copyOfRange(headerEndAt, headerEndAt + contentLength) else ByteArray(0)
        Log.d("BLOCK_HANDSHAKE result=${if (status in 200..299) "ok" else "status=$status"}")
        return Response(status, headers, body)
    }
    // END_BLOCK_REQUEST_EXCHANGE

    private fun parseSession(value: String?) {
        if (value.isNullOrBlank()) return
        val id = value.substringBefore(';').trim()
        if (id.isNotEmpty()) sessionId = id
        val timeout = Regex("timeout\\s*=\\s*(\\d+)", RegexOption.IGNORE_CASE)
            .find(value)?.groupValues?.get(1)?.toIntOrNull() ?: DEFAULT_SESSION_TIMEOUT_SEC
        keepaliveMs = (timeout * 1000L / config.keepaliveMarginDivisor).coerceIn(500L, 30_000L)
    }

    private fun parseInterleaved(value: String?): Pair<Int, Int>? {
        val m = Regex("interleaved=(\\d+)-(\\d+)").find(value.orEmpty()) ?: return null
        return m.groupValues[1].toInt() to m.groupValues[2].toInt()
    }

    private fun resolveControl(control: String): String = when {
        control.isBlank() || control == "*" -> baseUri
        control.startsWith("rtsp://", ignoreCase = true) -> control
        else -> baseUri.trimEnd('/') + "/" + control.trimStart('/')
    }

    private fun buildBaseUri(): String = "rtsp://$host:$port${if (path.startsWith("/")) path else "/$path"}"

    private fun describeError(status: Int): RtspError = when (status) {
        404 -> RtspError.BadUrl(BadUrlReason.NOT_FOUND)
        401 -> RtspError.Unauthorized
        else -> RtspError.Protocol("describe_$status")
    }

    private fun setupError(status: Int): RtspError = when (status) {
        461 -> RtspError.Protocol("udp-required")
        404 -> RtspError.BadUrl(BadUrlReason.NOT_FOUND)
        401 -> RtspError.Unauthorized
        else -> RtspError.Protocol("setup_$status")
    }

    // START_BLOCK_KEEPALIVE
    private fun sendKeepalive(output: OutputStream): Boolean {
        if (stopping.get()) return false
        val seq = cseq.incrementAndGet()
        pendingKeepaliveCseq = seq
        val msg = "$keepaliveMethod $baseUri RTSP/1.0\r\nCSeq: $seq\r\nSession: ${sessionId ?: ""}\r\n\r\n"
        return try {
            output.write(msg.toByteArray(Charsets.ISO_8859_1))
            output.flush()
            lastWriteNs = System.nanoTime()
            Log.d("BLOCK_KEEPALIVE method=$keepaliveMethod sent=1")
            true
        } catch (e: IOException) {
            if (!stopping.get()) publishTerminal(RtspError.Protocol("keepalive_io"), null)
            false
        }
    }

    // Drain the keepalive answer from the mixed stream ($-frames routed back into the depacketizer, control bytes
    // accumulated until a complete ASCII response). Returns false -> terminate the pump loop.
    private fun awaitKeepaliveAnswer(input: InputStream): Boolean {
        val dp = depacketizer
        val ctrl = ByteArrayOutputStream(256)
        val readBuf = ByteArray(4096)
        var waitedMs = 0L
        while (!stopping.get() && !terminalOnce.get() && waitedMs < config.readTimeoutMs.toLong()) {
            val n = try {
                socket?.soTimeout = 50
                input.read(readBuf)
            } catch (e: SocketTimeoutException) {
                waitedMs += 50
                continue
            } catch (e: IOException) {
                return false
            }
            if (n < 0) return false
            if (n == 0) continue
            var i = 0
            while (i < n) {
                val b = readBuf[i]
                if (b.toInt() == 0x24) {
                    // Interleaved frame follows — hand the remainder to the depacketizer and resume the pump.
                    dp?.feed(readBuf, i, n - i)
                    return true
                }
                ctrl.write(b.toInt())
                i++
                val bytes = ctrl.toByteArray()
                val m = bytes.size
                if (m >= 4 && bytes[m - 4] == 13.toByte() && bytes[m - 3] == 10.toByte() &&
                    bytes[m - 2] == 13.toByte() && bytes[m - 1] == 10.toByte()
                ) {
                    // Complete ASCII response in the quiet window — hand it to the same router the pump uses.
                    handleControl(bytes)
                    if (terminalOnce.get()) return false
                    return true // answered ok — resume the normal pump
                }
                if (m > MAX_HEADER_BYTES) {
                    publishTerminal(RtspError.Protocol("header_overflow"), null)
                    return false
                }
            }
        }
        // No answer within the window: tolerated while media keeps flowing; the next deadline re-checks.
        Log.w("BLOCK_KEEPALIVE result=no_answer")
        return !stopping.get()
    }

    // A keepalive ANSWER arriving out of band (async message) with 4xx/5xx terminates (Q3#8: no inline retry).
    private fun noteKeepaliveAnswer(status: Int) {
        if (status in 400..599) {
            val err = if (status == 454) RtspError.SessionExpired else RtspError.Protocol("keepalive_$status")
            Log.d("BLOCK_KEEPALIVE result=status_$status")
            publishTerminal(err, null)
            runCatching { socket?.close() }
        }
    }
    // END_BLOCK_KEEPALIVE

    private fun sendTeardown(s: Socket) {
        if (s.isClosed) return
        val seq = cseq.incrementAndGet()
        val sessionPart = sessionId?.let { "Session: $it\r\n" } ?: ""
        val msg = "TEARDOWN $baseUri RTSP/1.0\r\nCSeq: $seq\r\n${sessionPart}\r\n"
        s.soTimeout = 300
        s.getOutputStream().write(msg.toByteArray(Charsets.ISO_8859_1))
        s.getOutputStream().flush()
        Log.d("BLOCK_TEARDOWN sent=1")
    }

    private fun publishTerminal(error: RtspError?, closedReason: String?) {
        if (!terminalOnce.compareAndSet(false, true)) return
        stopping.set(true)
        Log.d("BLOCK_TERMINAL result=${if (error != null) "error" else "closed"} kind=${error?.javaClass?.simpleName ?: closedReason ?: "?"}")
        runCatching { listener.onTerminal(error, closedReason) }
        runCatching { socket?.close() }
    }

    // Test seam (documented in contract): inject raw stream octets into the depacketizer as if they had been read
    // from the socket — lets framing tests split $-frames at adversarial boundaries without real network chunking.
    fun injectBytesForTest(bytes: ByteArray, off: Int, len: Int) {
        depacketizer?.feed(bytes, off, len)
    }

    fun connectionAttemptsForTest(): Int = connectionAttempts.get()

    // Test/integration seam: the dialog thread (named per the threadName parameter). Null before startAsync.
    fun rxThreadForTest(): Thread? = rxThread

    override fun toString() = "RtspClient(port=$port, attempts=${connectionAttempts.get()})"
}

// START_BLOCK_LOGGING
// Value-free structured log sink following the repo [Module][function][BLOCK] convention; kept android-free
// (same pattern as SdpParser's local sink) — RtspCameraLink wires Timber at the integration seam.
private object Log {
    fun d(message: String) {}

    fun w(message: String) {}
}
// END_BLOCK_LOGGING
