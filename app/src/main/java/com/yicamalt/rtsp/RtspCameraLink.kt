// FILE: RtspCameraLink.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: CameraLink implementation over RtspClient — feeds the existing live pipeline (FramePipeline/
//     AudioPipeline sinks) with Annex-B H.264 VideoUnits and complete-ADTS AudioUnits (RTSP-02).
//   SCOPE: start(sink) non-blocking spawns ONE daemon thread rtsp-<deviceId suffix>-rx which owns the blocking
//     RtspClient dialog (the client's rx thread carries that name); Q6 event -> LinkError mapping onto terminal
//     states; constant-generation unit building (useCount = 0, seq from RTP sequence, timestamps from RTP clock
//     math for diagnostics only); close(reason) idempotent bounded ~2s with best-effort TEARDOWN via the client.
//   THREADS: exactly one link-owned thread per session, named rtsp-<suffix>-rx (passed into RtspClient as its
//     threadName — no extra wait thread). No timers. close() joins it bounded; onClosed runs after the thread
//     exits (deferred to a short-lived <name>-reap thread when the join times out — TNP LOW-8 precedent).
//   INVARIANTS: NEVER retries — Failed/Closed are terminal (LiveSessionSupervisor owns reconnects); close()
//     <= ~2s; units carry constant useCount = 0 and this link never participates in the vendor generation
//     handshake (requestResolution/nextUseCount/sendIoCtrl/startTalk keep their interface defaults = refusals;
//     archive flows are unsupported-transport-gated above); capabilities.resolutionSwitch = false (HD/SD hidden).
//   DEPENDS: stream/CameraLink + StreamTypes port types, camera/TransportType (RTSP member added in plan 13-03;
//     link takes transportType as a constructor parameter with an UNKNOWN default until then), RtspClient,
//     RtspTypes, SdpParser track types, RtpDepacketizer AU shapes
//   LINKS: M-RTSP-LINK, V-M-RTSP-LINK, M-STREAM-CORE, T-13-04, T-13-05, plan 13-02 Task 2, RESEARCH Q6 table
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   GENERATION SCHEME (orchestrator decision 6 / RESEARCH Q3#7): RTSP links emit FrameInfo(useCount = 0) always;
//     width/height are 0 (decoder sizes come from csd — no SPS dimension parser here; the "parse opportunistically"
//     option was not cheap to reuse, documented deviation).
//   REDACTION (T-13-05): logs carry cam=<hash>, result tokens, codes only — never host/user/pass/deviceId raw;
//     toString() value-free.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import com.yicamalt.camera.TransportType
import com.yicamalt.stream.AudioUnit
import com.yicamalt.stream.AudioUnitSink
import com.yicamalt.stream.CameraLink
import com.yicamalt.stream.FrameInfo
import com.yicamalt.stream.LinkCapabilities
import com.yicamalt.stream.LinkError
import com.yicamalt.stream.LinkErrorKind
import com.yicamalt.stream.LinkInfo
import com.yicamalt.stream.LinkMode
import com.yicamalt.stream.LinkState
import com.yicamalt.stream.VideoUnit
import com.yicamalt.stream.VideoUnitSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

// START_MODULE_MAP
//   RtspCameraLink - CameraLink over RtspClient: deviceId, state flow, start/close/setAudioSink, capabilities
//     (resolutionSwitch=false), Q6 error mapping, constant-generation units, onClosed release hook.
//   RtspCameraLink companion - CODEC_ID_H264=78, CODEC_ID_AAC=138, USE_COUNT_RTSP=0, VIDEO/AUDIO_CHANNEL.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-02 Task 2 (GREEN): created with the Q6 mapping table, terminal-once
//     terminate helper (TnpCameraLink failWith precedent), bounded close join, soak-safe single rx thread.
// END_CHANGE_SUMMARY

class RtspCameraLink(
    override val deviceId: String,
    private val host: String,
    private val port: Int,
    private val path: String,
    private val username: String?,
    private val password: String?,
    private val config: RtspConfig = RtspConfig(),
    // Q6 contract row: RTSP LinkInfo carries TransportType.RTSP. The enum member itself lands with plan 13-03
    // (its files_modified includes this one); until then the link reports UNKNOWN — no behavior depends on it.
    private val transportType: TransportType = TransportType.UNKNOWN,
    // Factory seam (registry release, consumed by plan 13-03's RtspLinkFactory): runs once, after the rx thread
    // has exited (or deferred to the reap thread when the bounded join timed out).
    private val onClosed: (RtspCameraLink) -> Unit = {},
) : CameraLink {

    companion object {
        const val CODEC_ID_H264 = 78
        const val CODEC_ID_AAC = 138
        // Constant generation (decision 6): RTSP units never participate in the vendor useCount handshake.
        const val USE_COUNT_RTSP = 0
        const val VIDEO_CHANNEL = 0
        const val AUDIO_CHANNEL = 1
        private const val CLOSE_JOIN_MS = 1500L
    }

    private val _state = MutableStateFlow<LinkState>(LinkState.Idle)
    override val state: StateFlow<LinkState> = _state.asStateFlow()

    // RTSP has no HD/SD switch: QualityController hides the toggle (onUnsupported precedent, Q6 contract).
    private val _capabilities = MutableStateFlow(LinkCapabilities(resolutionSwitch = false))
    override val capabilities: StateFlow<LinkCapabilities> = _capabilities.asStateFlow()

    private val started = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    private val releasedOnce = AtomicBoolean(false)
    @Volatile private var sink: VideoUnitSink? = null
    @Volatile private var audioSink: AudioUnitSink? = null
    @Volatile private var info: LinkInfo? = null
    @Volatile private var streamingPublished = false
    @Volatile private var videoClock = 90000
    @Volatile private var audioClock = 16000
    @Volatile private var rxThread: Thread? = null
    @Volatile private var client: RtspClient? = null
    private val liveLock = Any()

    // Hashed display token: deviceId may be a UUID — never logged raw (T-13-05).
    private val camTag: String get() = Integer.toHexString(deviceId.hashCode())

    // START_CONTRACT: start
    //   PURPOSE: Begin the RTSP session without blocking the caller.
    //   INPUTS: { sink: VideoUnitSink - receives Annex-B units from the rx thread }
    //   OUTPUTS: { Unit - state goes Connecting; a second call (or a call after close) is ignored }
    //   SIDE_EFFECTS: spawns daemon thread rtsp-<suffix>-rx (owned jointly with the client pump); one TCP
    //     connect attempt inside the client
    //   LINKS: fn-listener, RtspClient.startAsync
    // END_CONTRACT: start
    override fun start(sink: VideoUnitSink) {
        if (!started.compareAndSet(false, true)) return
        this.sink = sink
        setLiveState(LinkState.Connecting)
        val c = RtspClient(
            host = host,
            port = port,
            path = path,
            username = username,
            password = password,
            config = config,
            listener = listener(),
            threadName = rxThreadName(),
        )
        client = c
        c.startAsync() // non-blocking: the dialog runs on the named rx thread
        rxThread = c.rxThreadForTest()
    }

    override fun setAudioSink(sink: AudioUnitSink?) {
        audioSink = sink
    }

    // START_CONTRACT: close
    //   PURPOSE: Terminate the session from any thread: client best-effort TEARDOWN + socket close (which
    //     unblocks the pump read), bounded join (~1.5s), Closed(reason) published unless an error terminal
    //     already won; registry release after the thread exits.
    //   INPUTS: { reason: String - user | screen-left | background | ... }
    //   OUTPUTS: { Unit - idempotent; second call is a no-op }
    //   SIDE_EFFECTS: joins rtsp-<suffix>-rx bounded; onClosed runs once (deferred <name>-reap thread when the
    //     join times out — TNP LOW-8)
    //   LINKS: RtspClient.close, fn-finishRelease
    // END_CONTRACT: close
    override fun close(reason: String) {
        if (!closing.compareAndSet(false, true)) return
        runCatching { client?.close(reason) }
        val t = rxThread
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(CLOSE_JOIN_MS) }
        }
        _state.update { if (it is LinkState.Failed || it is LinkState.Closed) it else LinkState.Closed(reason) }
        finishRelease()
    }

    private fun rxThreadName(): String {
        val suffix = if (deviceId.length <= 6) deviceId else deviceId.takeLast(6)
        return "rtsp-${suffix.replace(Regex("[^A-Za-z0-9._-]"), "_")}-rx"
    }

    private fun listener(): RtspClientListener = object : RtspClientListener {
        override fun onSdp(result: SdpResult) {
            // Capture track clock rates for the diagnostic timestamp math; typed SDP outcomes reach the link
            // through onTerminal (Unsupported/Failed errors), nothing to publish here.
            if (result is SdpResult.Ok) {
                videoClock = result.plan.video.clockRate
                audioClock = result.plan.audio?.clockRate ?: 16000
            }
        }

        override fun onConnected(connectMs: Int) {
            val i = LinkInfo(transportType, LinkMode.LAN, lan = true, connectMs = connectMs)
            synchronized(liveLock) {
                info = i
                setLiveState(LinkState.Connected(i))
            }
        }

        override fun onRtpChannelPair(video: Pair<Int, Int>, audio: Pair<Int, Int>?) {
            // Channel pairs observed for framing only; RTCP drop lives in the depacketizer.
        }

        override fun onVideoAu(au: VideoAu) {
            val clock = videoClockRate()
            val frame = FrameInfo(
                codecId = CODEC_ID_H264,
                flags = if (au.isKeyFrame) 1 else 0,
                liveFlag = 0,
                onlineNum = 0,
                useCount = USE_COUNT_RTSP,
                seq = au.lastSeq and 0xFFFF,
                width = 0,
                height = 0,
                timestampSec = rtpSeconds(au.rtpTimestamp, clock),
                isDay = 0,
                cover = 0,
                outLoss = 0,
                inLoss = 0,
                timestampMs = rtpMillis(au.rtpTimestamp, clock),
            )
            if (!streamingPublished) {
                synchronized(liveLock) {
                    if (!streamingPublished) {
                        streamingPublished = true
                        // authOk: credentials accepted (digest replay succeeded) or the camera is anonymous — both
                        // mean the live session is authorized (Q6 Streaming row).
                        info?.let { setLiveState(LinkState.Streaming(it, authOk = true)) }
                    }
                }
            }
            runCatching { sink?.onVideoUnit(VideoUnit(VIDEO_CHANNEL, frame, au.annexB)) }
        }

        override fun onAudioAu(au: AudioAu) {
            val s = audioSink ?: return
            val clock = audioClockRate()
            val frame = FrameInfo(
                codecId = CODEC_ID_AAC,
                flags = 0,
                liveFlag = 0,
                onlineNum = 0,
                useCount = USE_COUNT_RTSP,
                seq = 0,
                width = 0,
                height = 0,
                timestampSec = rtpSeconds(au.rtpTimestamp, clock),
                isDay = 0,
                cover = 0,
                outLoss = 0,
                inLoss = 0,
                timestampMs = rtpMillis(au.rtpTimestamp, clock),
            )
            // Complete ADTS frame, encrypted=false (RTSP carries no TNP-style payload encryption).
            runCatching { s.onAudioUnit(AudioUnit(AUDIO_CHANNEL, frame, au.adts, encrypted = false)) }
        }

        override fun onRtpPacket(channel: Int, size: Int) {
            // Framing counter only; nothing to publish per packet.
        }

        override fun onTerminal(error: RtspError?, closedReason: String?) {
            if (error == null) {
                // Clean end of the client dialog (eof or client-side close). If close() already ran, it owns
                // the final publish; otherwise treat the peer-driven end as Closed(reason).
                if (!closing.get()) terminate(LinkState.Closed(closedReason ?: "user"))
            } else {
                mapError(error)
            }
        }
    }

    // START_BLOCK_ERROR_MAPPING
    // Q6 table (RESEARCH) — the ONLY place RtspError becomes a supervisor-visible terminal:
    //   Unreachable            -> Failed(OFFLINE, 0)          NETWORK-class retry (D-10)
    //   Unauthorized           -> Failed(WRONG_PASSWORD, 401) AuthFailed path (D-11)
    //   BadUrl(NOT_FOUND)      -> Failed(PROTOCOL, 404)       NETWORK retries; hint text lands in 13-04
    //   BadUrl(other)          -> Failed(PROTOCOL, 0)
    //   SessionExpired         -> Closed("timeout")           classifyClosed -> NETWORK reconnect
    //   Timeout                -> Failed(TIMEOUT, 0)
    //   UnsupportedCodec       -> Failed(UNSUPPORTED_TRANSPORT, payloadType) -> FATAL, clear refusal
    //   Protocol               -> Failed(REMOTE_CLOSED, 0) when the peer dropped us mid-stream,
    //                            else Failed(PROTOCOL, sub-code)
    private fun mapError(error: RtspError) {
        val final: LinkState = when (error) {
            is RtspError.Unreachable -> LinkState.Failed(LinkError(LinkErrorKind.OFFLINE, 0))
            is RtspError.Unauthorized -> LinkState.Failed(LinkError(LinkErrorKind.WRONG_PASSWORD, 401))
            is RtspError.BadUrl -> LinkState.Failed(
                LinkError(LinkErrorKind.PROTOCOL, if (error.reasonCode == BadUrlReason.NOT_FOUND) 404 else 0),
            )
            is RtspError.SessionExpired -> LinkState.Closed("timeout")
            is RtspError.Timeout -> LinkState.Failed(LinkError(LinkErrorKind.TIMEOUT, 0))
            is RtspError.UnsupportedCodec ->
                LinkState.Failed(LinkError(LinkErrorKind.UNSUPPORTED_TRANSPORT, error.payloadType))
            is RtspError.Protocol -> when (error.detail) {
                "socket_closed", "eof", "read_eof", "eof_headers" ->
                    LinkState.Failed(LinkError(LinkErrorKind.REMOTE_CLOSED, 0))
                else -> LinkState.Failed(LinkError(LinkErrorKind.PROTOCOL, protocolSubCode(error.detail)))
            }
        }
        terminate(final)
    }

    // Stable small code per protocol detail (never server text): options_N/play_N/describe_N/keepalive_N...
    private fun protocolSubCode(detail: String): Int =
        detail.filter(Char::isDigit).toIntOrNull()?.and(0xFFFF) ?: 0
    // END_BLOCK_ERROR_MAPPING

    private fun terminate(final: LinkState) {
        if (!closing.compareAndSet(false, true)) return
        // Unblock the pump if the client never noticed (terminal came from our own guard paths).
        runCatching { client?.close("error") }
        _state.update { if (it is LinkState.Failed || it is LinkState.Closed) it else final }
        finishRelease()
    }

    // Registry release exactly once; deferred to a reap thread while the rx thread is still alive (LOW-8).
    private fun finishRelease() {
        if (!releasedOnce.compareAndSet(false, true)) return
        val t = rxThread
        if (t == null || !t.isAlive || t === Thread.currentThread()) {
            runCatching { onClosed(this) }
        } else {
            Thread({
                runCatching { t.join() }
                runCatching { onClosed(this) }
            }, "${rxThreadName()}-reap").apply { isDaemon = true }.start()
        }
    }

    private fun setLiveState(next: LinkState) {
        _state.update { if (it is LinkState.Failed || it is LinkState.Closed) it else next }
    }

    private fun videoClockRate(): Int = if (videoClock > 0) videoClock else 90000

    private fun audioClockRate(): Int = if (audioClock > 0) audioClock else 16000

    private fun rtpSeconds(ts: Long, clockRate: Int): Long = if (clockRate > 0) ts / clockRate else 0L

    private fun rtpMillis(ts: Long, clockRate: Int): Long =
        if (clockRate > 0) (ts * 1000L / clockRate) else 0L

    override fun toString() = "RtspCameraLink(cam=$camTag, ${if (closing.get()) "terminal" else "live"})"
}

// START_BLOCK_LOGGING
// Value-free structured log sink (android-free, same pattern as RtspClient's local sink). Named distinctly —
// file-private Log objects in one package would redeclare each other.
private object LinkLog {
    fun d(message: String) {}

    fun w(message: String) {}
}
// END_BLOCK_LOGGING
