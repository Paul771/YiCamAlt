// FILE: LiveViewModel.kt
// VERSION: 0.8.0
// START_MODULE_CONTRACT
//   PURPOSE: Screen state of the live view over LiveSessionSupervisor (M-UI-LIVEVIEW view model).
//   SCOPE: badge mapping (D-04), auto-connect on open, sound (D-05, D-07), HD/SD (D-06, D-07), snapshot, debug line,
//     lifecycle stop / resume (D-10), decoder / audio outputs behind injectable ports; Phase 4 archive state and
//     actions over ArchiveCoordinator (SD-01..SD-05, D-01..D-07); Phase 8 recording over RecordingCoordinator
//     (REC-01/REC-02: toggle, REC_* texts, RecordingSaved event, D-02..D-05 wiring); Phase 11 PTZ/IR/LED controls;
//     Phase 12 half-duplex Push-to-Talk (TB-01, TB-02) over TalkbackLinkPort + TalkbackAudioEngine.
//   DEPENDS: M-LIVE-SESSION, M-SD-ARCHIVE (via ArchiveCoordinator), M-LIVE-RECORD, M-MEDIA-RECORD (RecordingStore /
//     Mp4Recorder / taps), M-MEDIA-RENDER, M-MEDIA-AUDIO, M-MEDIA-TALKBACK, M-MEDIA-SNAPSHOT, M-P2P-CREDS, M-STREAM-CORE
//   LINKS: M-UI-LIVEVIEW, V-M-UI-LIVEVIEW
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.live

import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yicamalt.archive.SdTime
import com.yicamalt.camera.CameraControlCodec
import com.yicamalt.camera.IrMode
import com.yicamalt.camera.PtzDirection
import com.yicamalt.camera.TransportType
import com.yicamalt.live.CommandLinkPort
import com.yicamalt.live.DefaultMediaSession
import com.yicamalt.live.ErrorClass
import com.yicamalt.live.LiveSessionSupervisor
import com.yicamalt.live.MediaSessionFactory
import com.yicamalt.live.NetworkMonitor
import com.yicamalt.live.Quality
import com.yicamalt.live.QualityState
import com.yicamalt.live.RecordingCoordinator
import com.yicamalt.live.RecordingErrorKind
import com.yicamalt.live.RecordingState
import com.yicamalt.live.SupervisorState
import com.yicamalt.live.TalkbackLinkPort
import com.yicamalt.media.AacDecoder
import com.yicamalt.media.AudioOutStatus
import com.yicamalt.media.DecoderStatus
import com.yicamalt.media.Mp4Recorder
import com.yicamalt.media.RecordingAudioTap
import com.yicamalt.media.RecordingStore
import com.yicamalt.media.RecordingVideoTap
import com.yicamalt.media.SnapshotResult
import com.yicamalt.media.SnapshotStore
import com.yicamalt.media.TalkbackAudioEngine
import com.yicamalt.media.VideoDecoder
import com.yicamalt.media.VideoSize
import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.AacFrameSink
import com.yicamalt.stream.CameraLinkFactory
import com.yicamalt.stream.DecodableFrame
import com.yicamalt.stream.DecodableFrameSink
import com.yicamalt.stream.LinkError
import com.yicamalt.stream.LinkErrorKind
import com.yicamalt.stream.LinkMode
import com.yicamalt.stream.LinkState
import com.yicamalt.stream.P2pCredentialsSource
import com.yicamalt.stream.VideoCodec
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject

// START_MODULE_MAP
//   LiveVideoOutput - video decoder port (status, videoSize, resetEvents, surface attach / detach, release).
//   LiveAudioOutput - AAC output port (status, release).
//   LiveEnvironment - injectable io dispatcher, clock, wall clock, display zone (the only systemDefault read) and
//     output factories; Phase 8: recorder()/videoTap()/audioTap() recording factories and freeBytes() - the D-05
//     probe, fail-closed (0) when StatFs fails (fakes override all of them).
//   BadgeTone / LiveBadge / badgeFor - SupervisorState -> badge (D-04).
//   LiveViewUi - value-free screen snapshot; Phase 8 adds recActive / recSeconds (REC dot + counter, D-07).
//   LiveEvent - one-shot messages (Toast), the D-08 RecordingSaved(text, uri) open intent (uri is UI-only and
//     never logged, T-8-06), and EditSourceRequested(deviceId) — the 13-05 D-11 RTSP repair affordance.
//   LiveViewTexts - Russian badge, snapshot, recording (REC_*) and RTSP refusal (RTSP_*) texts.
//   LiveViewModel - open / closeScreen / onStop / onStart / connect / retry / toggleMute / toggleQuality /
//     toggleRecording (D-01..D-05 wiring) / toggleDebug / attachSurface / detachSurface / saveSnapshot;
//     onPtzDrag / onPtzRelease / setIrMode / setStatusLed (Phase 11 CTRL-03..CTRL-05);
//     startTalk / stopTalk / onTalkPermissionResult / dismissTalkPermissionError (Phase 12 TB-01, TB-02);
//     archive StateFlow + archiveSeek / archiveTogglePause / archiveGoLive / archiveRetry / archiveOpenDays /
//     archiveCloseDays / archiveSelectDay; openAt (event -> SD jump, EVT-04).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.8.0 - GSD plan 13-05 Task 1 (RTSP-02/RTSP-04, D-11/D-12): isRtsp derived from credentials
//     transport in open(); talkVisible hidden for RTSP; setIrMode/setStatusLed answer RTSP attempts with the
//     RTSP_SETTINGS_UNSUPPORTED toast (commandPort defaults stay inert); LiveEvent.EditSourceRequested fired once
//     per AuthFailed transition edge for RTSP only (BLOCK_RTSP_AUTH_EDGE); messageFor reuses linkErrorMessage so
//     AuthFailed/Exhausted/Fatal all carry the RTSP hints (auth / URL 404 / codec).
//   PREVIOUS: v0.7.0 - GSD plan 12-03 Task 1 (TB-01, TB-02): added talkbackEngine() in LiveEnvironment,
//     talkVisible/holdingTalk/talkPermissionDenied in LiveViewUi, half-duplex startTalk/stopTalk (mutes downlink
//     without AudioTrack teardown and restores only if unmuted before talk), onTalkPermissionResult,
//     dismissTalkPermissionError, and guaranteed stopTalk() in onStop/closeScreen/onCleared.
//   PREVIOUS: v0.6.0 - GSD plan 11-02 (CTRL-03..CTRL-05): wired CommandLinkPort per open(), throttled onPtzDrag,
//     guaranteed onPtzRelease() (also on onStop/closeScreen), ptzSupported/irMode/statusLedEnabled/settingsBusy in
//     LiveViewUi, setIrMode/setStatusLed dispatch, and 817/4898/4877 reply sync with value-free [LiveView][ctrl] logs.
//   PREVIOUS: v0.5.0 - GSD plan 08-03 Task 2: recording wired end-to-end at the ViewModel layer (REC-01/REC-02).
//     A RecordingStore is constructor-injected like SnapshotStore; per open(): recorder + passive taps from
//     LiveEnvironment decorate the session sinks (DefaultMediaSession call site: video tap inner = the decoder
//     output, audio tap inner = the AudioSwitch; the pipeline/session are untouched), one RecordingCoordinator in
//     the per-open scope beside ArchiveCoordinator, bound to v.resetEvents (REC-02 split) and sup.state (D-03
//     auto-stop). toggleRecording guards on the same rendering condition as saveSnapshot (REC_NOT_READY)
//     and maps state failures to REC_STORAGE (DISK) / REC_FAILED toasts; finalize success -> RecordingSaved with
//     the ui-only uri, never logged. closeScreen closes the coordinator before sup.stop (D-03 screen-left);
//     onStop leaves the coordinator untouched (D-03: backgrounding does not stop a recording - the session stop
//     flows through the supervisor state machine). recActive / recSeconds ride the coordinator state and the
//     existing 1 s TICK refresh loop.
//   PREVIOUS: v0.4.0 - GSD plan 05-05: openAt(targetMs) forwards the event -> SD jump to ArchiveCoordinator.openAt
//     (action open-at); a hidden archive answers with Toast «Архив SD на этой камере недоступен»; no-op without a
//     coordinator. The event time is never logged.
//   PREVIOUS: v0.3.0 - GSD plan 04-06: archive state + actions (D-01..D-07). One ArchiveCoordinator per open,
//     over sup.archivePort(transport, p2pEncrypt), in the per-open scope; forceMute = mute + release audio (D-05);
//     onStop pauses archive playback as Paused(BACKGROUND) before the background stop; closeScreen closes the
//     coordinator; the quality button is hidden while in the archive.
//   EARLIER: v0.2.0 - GSD plan 03-10 GREEN. One supervisor + one video output + one per-open scope per open();
//     re-open of the same camera while a supervisor exists only updates the title (rotation / recomposition keeps the
//     session), another camera closes the screen first. INVARIANTS: muted on every open and after onStop (D-05); the
//     session factory reads the current muted value, so a reconnect after unmute keeps sound on; the VM-owned
//     AudioSwitch forwards AAC frames to the current audio output (null while muted); onStart / onStop / toggle*
//     are no-ops while there is no supervisor; VideoDecoder.resetEvents re-arm the current session's pipeline.
//     LiveViewUi, its toString, the debug line and logs carry no device id, DID or password.
//   PREVIOUS: v0.1.0 - GSD plan 03-10 RED: types and signatures; behaviour stubs.
// END_CHANGE_SUMMARY

interface LiveVideoOutput : DecodableFrameSink {
    val status: StateFlow<DecoderStatus>
    val videoSize: StateFlow<VideoSize?>
    val resetEvents: SharedFlow<Unit>
    fun attachSurface(surface: Surface)
    fun detachSurface()
    fun release()
}

interface LiveAudioOutput : AacFrameSink {
    val status: StateFlow<AudioOutStatus>
    fun setMuted(muted: Boolean) {}
    fun release()
}

internal class VideoDecoderOutput(private val decoder: VideoDecoder) : LiveVideoOutput {
    override val status: StateFlow<DecoderStatus> get() = decoder.status
    override val videoSize: StateFlow<VideoSize?> get() = decoder.videoSize
    override val resetEvents: SharedFlow<Unit> get() = decoder.resetEvents
    override fun attachSurface(surface: Surface) = decoder.attachSurface(surface)
    override fun detachSurface() = decoder.detachSurface()
    override fun release() = decoder.release()
    override fun onFrame(frame: DecodableFrame) = decoder.onFrame(frame)
    override fun onUnsupportedCodec(codecId: Int) = decoder.onUnsupportedCodec(codecId)
}

internal class AacDecoderOutput(private val decoder: AacDecoder) : LiveAudioOutput {
    override val status: StateFlow<AudioOutStatus> get() = decoder.status
    override fun setMuted(muted: Boolean) = decoder.setMuted(muted)
    override fun release() = decoder.release()
    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) = decoder.onAacFrame(config, frame, ptsUs)
}

open class LiveEnvironment @Inject constructor() {
    open val io: CoroutineDispatcher get() = Dispatchers.IO
    open fun now(): Long = SystemClock.elapsedRealtime()
    open fun video(): LiveVideoOutput = VideoDecoderOutput(VideoDecoder())
    open fun audio(): LiveAudioOutput = AacDecoderOutput(AacDecoder())
    open fun wallNow(): Long = System.currentTimeMillis()
    open fun zone(): ZoneId = ZoneId.systemDefault()

    // Recording factories (REC-01/REC-02): fakes override all of them. freeBytes is the D-05 probe read at call
    // time from the recordings volume; a StatFs failure reports 0 so the disk pre-flight refuses (fail-closed).
    open fun recorder(): Mp4Recorder = Mp4Recorder()
    open fun videoTap(recorder: Mp4Recorder): RecordingVideoTap = RecordingVideoTap(null, recorder)
    open fun audioTap(recorder: Mp4Recorder): RecordingAudioTap = RecordingAudioTap(null, recorder)
    open fun freeBytes(): Long =
        runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes }
            .getOrDefault(0L)
    open fun talkbackEngine(onAdtsFrame: (ByteArray, Int) -> Unit): TalkbackAudioEngine =
        TalkbackAudioEngine(onAdtsFrame)
}

enum class BadgeTone { NEUTRAL, GOOD, WARN, ERROR }

data class LiveBadge(val text: String, val tone: BadgeTone)

data class LiveViewUi(
    val title: String,
    val badge: LiveBadge,
    val showRetry: Boolean,
    val showConnect: Boolean,
    val message: String?,
    val soundVisible: Boolean,
    val muted: Boolean,
    val qualityVisible: Boolean,
    val qualityLabel: String?,
    val qualityPending: Boolean,
    val debugExpanded: Boolean,
    val debugLine: String,
    val videoAspect: Float?,
    val videoWidth: Int?,
    val videoHeight: Int?,
    val videoRendering: Boolean,
    // REC indicator (D-07): active flag + duration seconds derived from the coordinator's startedAtMs on the
    // existing 1 s TICK refresh loop - no new timers.
    val recActive: Boolean,
    val recSeconds: Int,
    // Phase 11 camera control (CTRL-03..CTRL-05)
    val isLive: Boolean = false,
    val ptzSupported: Boolean = false,
    val irMode: IrMode = IrMode.AUTO,
    val statusLedEnabled: Boolean = true,
    val settingsBusy: Boolean = false,
    // Phase 12 half-duplex Push-to-Talk (TB-01, TB-02)
    val talkVisible: Boolean = false,
    val holdingTalk: Boolean = false,
    val talkPermissionDenied: Boolean = false,
)

sealed interface LiveEvent {
    data class Toast(val text: String) : LiveEvent

    // D-08: saved recording toast + open intent. The uri is UI-intent-only (plan 08-04) and NEVER logged (T-8-06).
    data class RecordingSaved(val text: String, val uri: Uri) : LiveEvent

    // D-11 (plan 13-05): an RTSP source hit AuthFailed — the screen routes to the edit-source dialog. Carries only
    // the internal "rtsp:<uuid>" deviceId; no URL, no credentials (T-13-14). Never emitted for cloud cameras.
    data class EditSourceRequested(val deviceId: String) : LiveEvent
}

object LiveViewTexts {
    const val DEFAULT_TITLE = "Камера"
    const val CONNECTING = "Подключение…"
    const val OFFLINE = "Офлайн"
    const val NO_LINK = "Нет связи"
    const val AUTH = "Ошибка пароля"
    const val BUSY = "Камера занята"
    const val ERROR = "Ошибка"
    const val NOT_CONNECTED = "Не подключено"
    const val SNAPSHOT_SAVED = "Снимок сохранён в галерею"
    const val SNAPSHOT_NOT_READY = "Нет кадра для снимка"
    const val SNAPSHOT_DENIED = "Нет разрешения на запись в галерею"
    const val SNAPSHOT_FAILED = "Не удалось сохранить снимок"
    const val REC_SAVED = "Запись сохранена"
    const val REC_NOT_READY = "Нет видео для записи"
    const val REC_FAILED = "Не удалось записать"
    const val REC_STORAGE = "Недостаточно места для записи"
    // Phase 13 RTSP refusals (D-11/D-12): actionable hints, no URLs or secrets in any of them (T-13-14/T-13-15).
    const val RTSP_AUTH_HINT = "Проверьте логин/пароль источника"
    const val RTSP_URL_HINT = "Проверьте URL источника (камера не нашла путь)"
    const val RTSP_CODEC_HINT = "Поток использует неподдерживаемый кодек (H.265/MJPEG). v1: H.264 + AAC."
    const val RTSP_SETTINGS_UNSUPPORTED = "Настройки камеры недоступны для RTSP-источника"
    // D-12 defensive copy: the archive panel is already HIDDEN for RTSP via ArchiveSupport (SdTypes transports
    // unchanged), so openAt answers HIDDEN and ArchiveTexts.UNSUPPORTED shows; this constant documents the
    // Yi-only archive guarantee for any future direct affordance.
    const val RTSP_ARCHIVE_UNSUPPORTED = "Архив доступен только для камер Yi"
    fun retry(n: Int) = "Повтор ($n/5)"
}

// START_CONTRACT: badgeFor
//   PURPOSE: Connection badge for one supervisor state (D-04).
//   INPUTS: { state: SupervisorState }
//   OUTPUTS: { LiveBadge - text + tone }
//   SIDE_EFFECTS: none
//   LINKS: M-UI-LIVEVIEW, M-LIVE-SESSION
// END_CONTRACT: badgeFor
fun badgeFor(state: SupervisorState): LiveBadge = when (state) {
    SupervisorState.Idle, is SupervisorState.Stopped -> LiveBadge(LiveViewTexts.NOT_CONNECTED, BadgeTone.NEUTRAL)
    is SupervisorState.Connecting -> attemptBadge(state.attempt)
    // A password refresh or a kick pause is not a network retry: shown as a plain (re)connect.
    is SupervisorState.Waiting ->
        if (state.cause == ErrorClass.WRONG_PASSWORD || state.cause == ErrorClass.KICK) {
            LiveBadge(LiveViewTexts.CONNECTING, BadgeTone.NEUTRAL)
        } else {
            attemptBadge(state.nextAttempt)
        }
    is SupervisorState.Live -> LiveBadge(modeText(state.info.mode, state.info.lan), BadgeTone.GOOD)
    SupervisorState.NoNetwork -> LiveBadge(LiveViewTexts.OFFLINE, BadgeTone.ERROR)
    is SupervisorState.Exhausted ->
        LiveBadge(
            if (state.lastError?.kind == LinkErrorKind.OFFLINE) LiveViewTexts.OFFLINE else LiveViewTexts.NO_LINK,
            BadgeTone.ERROR,
        )
    SupervisorState.AuthFailed -> LiveBadge(LiveViewTexts.AUTH, BadgeTone.ERROR)
    SupervisorState.Kicked -> LiveBadge(LiveViewTexts.BUSY, BadgeTone.ERROR)
    is SupervisorState.Fatal -> LiveBadge(LiveViewTexts.ERROR, BadgeTone.ERROR)
}

private fun attemptBadge(attempt: Int): LiveBadge =
    if (attempt <= 1) LiveBadge(LiveViewTexts.CONNECTING, BadgeTone.NEUTRAL) else LiveBadge(LiveViewTexts.retry(attempt), BadgeTone.WARN)

private fun modeText(mode: LinkMode, lan: Boolean): String = when {
    lan || mode == LinkMode.LAN -> "LAN"
    mode == LinkMode.P2P -> "P2P"
    mode == LinkMode.RELAY || mode == LinkMode.TCP_RELAY || mode == LinkMode.SDEV_RELAY -> "Relay"
    else -> "P2P?"
}

// Forwards AAC frames (reader thread) to the current audio output; null target while muted.
private class AudioSwitch : AacFrameSink {
    @Volatile var target: LiveAudioOutput? = null
    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) {
        target?.onAacFrame(config, frame, ptsUs)
    }
}

@HiltViewModel
class LiveViewModel @Inject constructor(
    private val credentials: P2pCredentialsSource,
    private val factory: CameraLinkFactory,
    private val network: NetworkMonitor,
    private val snapshots: SnapshotStore,
    private val recordings: RecordingStore,
    private val env: LiveEnvironment,
) : ViewModel() {

    private val _ui = MutableStateFlow(initialUi(LiveViewTexts.DEFAULT_TITLE))
    val ui: StateFlow<LiveViewUi> = _ui.asStateFlow()
    private val _archive = MutableStateFlow(initialArchive())
    val archive: StateFlow<ArchiveUi> = _archive.asStateFlow()
    private var coordinator: ArchiveCoordinator? = null
    // One recording coordinator per open, in the per-open scope, beside the archive one (D-03 session-scope rule).
    private var recCoordinator: RecordingCoordinator? = null
    private val _events = MutableSharedFlow<LiveEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<LiveEvent> = _events.asSharedFlow()

    // Main-thread state (except the @Volatile fields, also read by the session factory / reader threads).
    private val audioSwitch = AudioSwitch()
    private var deviceId: String? = null
    private var title = LiveViewTexts.DEFAULT_TITLE
    private var transport: TransportType? = null
    // Plan 13-05 (D-11/D-12): true while the screen is bound to an RTSP source (transport==RTSP from the
    // credentials port). Gates talk visibility, the settings-sheet refusal and the AuthFailed edit affordance.
    private var isRtsp = false
    private var wasAuthFailed = false
    private var supervisor: LiveSessionSupervisor? = null
    private var openScope: CoroutineScope? = null
    private var video: LiveVideoOutput? = null
    private var surface: Surface? = null
    @Volatile private var muted = true
    @Volatile private var current: DefaultMediaSession? = null
    private var debugExpanded = false
    private var streamingAtMs: Long? = null
    private var soundSeen = false
    private var lastBadgeText: String? = null
    private var commandPort: CommandLinkPort? = null
    private var ptzSupported = false
    private var irMode = IrMode.AUTO
    private var statusLedEnabled = true
    private var settingsBusy = false
    private var ptzActiveDirection = PtzDirection.STOP
    private var ptzLastSentAtMs = Long.MIN_VALUE / 2
    private var ptzPendingDirection: PtzDirection? = null
    private var ptzThrottleJob: Job? = null
    private var talkbackPort: TalkbackLinkPort? = null
    private var talkEngine: TalkbackAudioEngine? = null
    private var holdingTalk = false
    private var talkPermissionDenied = false
    private var wasUnmutedBeforeTalk = false

    // START_CONTRACT: open
    //   PURPOSE: Bind the screen to one camera and connect at once (auto-connect, D-04). For RTSP sources
    //     (transport==RTSP from the credentials port) the capability refusals of D-12 apply: talk hidden, IR/LED
    //     attempts toast-refused, PTZ default-false; AuthFailed additionally emits EditSourceRequested (D-11).
    //   INPUTS: { deviceId: String - cloud uid or "rtsp:<id>", never logged or shown; title: String - user-visible
    //     camera name }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: new video output, per-open scope, LiveSessionSupervisor.start(); same camera while open = title
    //     only; another camera = closeScreen() first; BLOCK_OPEN_LIVE log
    //   LINKS: M-LIVE-SESSION, LiveSessionSupervisor.start, RtspCredentialsSource (transport routing)
    // END_CONTRACT: open
    fun open(deviceId: String, title: String, ptzSupported: Boolean? = null) {
        // START_BLOCK_OPEN_LIVE
        this.title = title
        if (supervisor != null && this.deviceId == deviceId) {
            if (ptzSupported != null) this.ptzSupported = ptzSupported
            refresh()
            return
        }
        if (supervisor != null) closeScreen()
        this.deviceId = deviceId
        val c = credentials.credentialsFor(deviceId)
        this.ptzSupported = ptzSupported ?: (c?.ptzSupported ?: false)
        this.irMode = IrMode.AUTO
        this.statusLedEnabled = true
        this.settingsBusy = false
        transport = c?.transport
        // RTSP gating (13-05): derived from the credentials port, never from the deviceId string shape.
        isRtsp = c?.transport == TransportType.RTSP
        wasAuthFailed = false
        muted = true
        audioSwitch.target = null
        current = null
        streamingAtMs = null
        soundSeen = false
        val v = env.video()
        video = v
        surface?.let { v.attachSurface(it) }
        // REC taps (REC-01/REC-02): passive tees decorate the session sinks - a tap forwards first (the decode /
        // playback path is unchanged) and feeds the recorder only while it is active (08-01 tap contract).
        val rec = env.recorder()
        val vTap = env.videoTap(rec)
        vTap.inner = v
        val aTap = env.audioTap(rec)
        aTap.inner = audioSwitch
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext.job))
        openScope = scope
        val sessions = MediaSessionFactory { creds ->
            DefaultMediaSession(creds, vTap, aTap, muted = this.muted).also { current = it }
        }
        val sup = LiveSessionSupervisor(deviceId, credentials, factory, sessions, network, scope, env.io, env::now)
        supervisor = sup
        val port = sup.commandPort(c?.transport ?: TransportType.UNKNOWN)
        commandPort = port
        talkbackPort = sup.talkbackPort(c?.transport ?: TransportType.UNKNOWN)
        holdingTalk = false
        talkPermissionDenied = false
        wasUnmutedBeforeTalk = false
        ptzActiveDirection = PtzDirection.STOP
        ptzLastSentAtMs = Long.MIN_VALUE / 2
        ptzPendingDirection = null
        ptzThrottleJob = null
        val coord = ArchiveCoordinator(
            sup.archivePort(c?.transport ?: TransportType.UNKNOWN, c?.p2pEncrypt ?: false),
            c?.transport, scope, env::now, env::wallNow, env.zone(),
            forceMute = {
                muteAndReleaseAudio()
                refresh()
            },
        )
        coordinator = coord
        _archive.value = coord.ui.value
        val recCoord = RecordingCoordinator(
            recordings,
            rec,
            vTap,
            aTap,
            scope,
            env.io,
            env::freeBytes,
            env::now,
            onSaved = { uri ->
                // D-08: saved-recording toast + open intent. Only the uri travels; it is never logged (T-8-06).
                _events.tryEmit(LiveEvent.RecordingSaved(LiveViewTexts.REC_SAVED, uri))
            },
        )
        recCoord.bindSignals(v.resetEvents, sup.state)
        recCoordinator = recCoord
        Timber.d("[LiveView][vm][BLOCK_OPEN_LIVE] transport=%s hasCreds=%b", c?.transport?.name ?: "-", c != null)
        scope.launch { sup.state.collect { onSupervisorState(it) } }
        scope.launch { sup.qualityState.collect { refresh() } }
        scope.launch { sup.currentLinkState.collect { refresh() } }
        scope.launch { port.ioCtrlReplies.collect { onCommandReply(it.type, it.payload, port.bigEndian) } }
        scope.launch { v.status.collect { refresh() } }
        scope.launch { v.videoSize.collect { refresh() } }
        scope.launch { v.resetEvents.collect { current?.resetPipeline() } }
        scope.launch { recCoord.state.collect { onRecordingState(it) } }
        scope.launch {
            while (true) {
                delay(TICK_MS)
                refresh()
            }
        }
        scope.launch {
            coord.ui.collect {
                _archive.value = it
                refresh()
            }
        }
        sup.start()
        coord.start()
        _archive.value = coord.ui.value
        refresh()
        // END_BLOCK_OPEN_LIVE
    }

    private fun onSupervisorState(s: SupervisorState) {
        if (s is SupervisorState.Live) {
            if (streamingAtMs == null) streamingAtMs = env.now()
        } else {
            streamingAtMs = null
        }
        // START_BLOCK_RTSP_AUTH_EDGE
        // D-11: entering AuthFailed on an RTSP source surfaces the repair affordance exactly once per transition
        // edge. The event carries only the internal deviceId (T-13-14); cloud cameras have no edit flow and never
        // receive it.
        val auth = s is SupervisorState.AuthFailed
        if (auth && !wasAuthFailed && isRtsp) {
            val id = deviceId
            if (id != null) {
                Timber.d("[LiveView][vm][BLOCK_RTSP_AUTH_EDGE] result=edit-source")
                _events.tryEmit(LiveEvent.EditSourceRequested(id))
            }
        }
        wasAuthFailed = auth
        // END_BLOCK_RTSP_AUTH_EDGE
        refresh()
    }

    // Maps a coordinator state transition onto UI: failure kinds become REC_* toasts (D-05 DISK probe -> REC_STORAGE),
    // every transition refreshes recActive / recSeconds. The saved event comes from the coordinator's onSaved.
    private fun onRecordingState(s: RecordingState) {
        if (s is RecordingState.Failed) {
            val text = if (s.kind == RecordingErrorKind.DISK) LiveViewTexts.REC_STORAGE else LiveViewTexts.REC_FAILED
            Timber.d("[LiveView][vm][BLOCK_REC_START] result=failed kind=%s", s.kind.name)
            _events.tryEmit(LiveEvent.Toast(text))
        }
        refresh()
    }

    // START_CONTRACT: closeScreen
    //   PURPOSE: The user left the screen: stop the session, free the decoders; idempotent.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: supervisor.stop("screen-left"), audio + video outputs released, per-open scope cancelled;
    //     BLOCK_LIFECYCLE log
    //   LINKS: LiveSessionSupervisor.stop
    // END_CONTRACT: closeScreen
    fun closeScreen() {
        // START_BLOCK_LIFECYCLE
        val sup = supervisor ?: run {
            stopTalk()
            return
        }
        Timber.d("[LiveView][vm][BLOCK_LIFECYCLE] event=screen-left")
        stopTalk()
        if (ptzActiveDirection != PtzDirection.STOP) onPtzRelease()
        ptzThrottleJob?.cancel()
        ptzThrottleJob = null
        commandPort = null
        talkbackPort = null
        supervisor = null
        // D-03 screen-left: the coordinator auto-stops + finalizes; its teardown survives the scope cancellation
        // below (close() is ordered before sup.stop per the plan's BLOCK_LIFECYCLE shape).
        recCoordinator?.close()
        recCoordinator = null
        coordinator?.close()
        coordinator = null
        sup.stop(REASON_SCREEN_LEFT)
        muteAndReleaseAudio()
        current = null
        openScope?.cancel()
        openScope = null
        video?.release()
        video = null
        streamingAtMs = null
        _archive.value = initialArchive()
        refresh()
        // END_BLOCK_LIFECYCLE
    }

    override fun onCleared() {
        stopTalk()
        closeScreen()
        super.onCleared()
    }

    // START_CONTRACT: onStop
    //   PURPOSE: App went to background (D-10, LIVE-10): mute, free the audio output, stop the session now.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: supervisor.stop("background"); no-op before open / after closeScreen; BLOCK_LIFECYCLE log
    //   LINKS: LiveSessionSupervisor.stop, ResumePolicy
    // END_CONTRACT: onStop
    fun onStop() {
        val sup = supervisor ?: run {
            stopTalk()
            return
        }
        Timber.d("[LiveView][vm][BLOCK_LIFECYCLE] event=background")
        stopTalk()
        if (ptzActiveDirection != PtzDirection.STOP) onPtzRelease()
        muteAndReleaseAudio()
        coordinator?.onBackground()
        sup.stop(REASON_BACKGROUND)
        refresh()
    }

    // START_CONTRACT: onStart
    //   PURPOSE: Back in foreground: resume within the window (D-10), otherwise "Подключить" stays.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: supervisor.onForeground(); no-op before open / after closeScreen; BLOCK_LIFECYCLE log
    //   LINKS: LiveSessionSupervisor.onForeground
    // END_CONTRACT: onStart
    fun onStart() {
        val sup = supervisor ?: return
        val resumed = sup.onForeground()
        Timber.d("[LiveView][vm][BLOCK_LIFECYCLE] event=foreground resumed=%b", resumed)
        refresh()
    }

    fun connect() {
        supervisor?.start() ?: return
        refresh()
    }

    fun retry() {
        supervisor?.retry() ?: return
        refresh()
    }

    // START_CONTRACT: toggleMute
    //   PURPOSE: Local sound toggle (D-05): unmute creates the AAC output, mute releases it.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: env.audio() / LiveAudioOutput.release(); current session mute gate; BLOCK_TOGGLE_AUDIO log;
    //     no-op before open / after closeScreen
    //   LINKS: M-MEDIA-AUDIO, DefaultMediaSession.setMuted
    // END_CONTRACT: toggleMute
    fun toggleMute() {
        // START_BLOCK_TOGGLE_AUDIO
        if (supervisor == null) return
        if (muted) {
            muted = false
            if (audioSwitch.target == null) audioSwitch.target = env.audio()
            current?.setMuted(false)
        } else {
            muteAndReleaseAudio()
        }
        Timber.d("[LiveView][vm][BLOCK_TOGGLE_AUDIO] muted=%b", muted)
        refresh()
        // END_BLOCK_TOGGLE_AUDIO
    }

    private fun muteAndReleaseAudio() {
        muted = true
        current?.setMuted(true)
        val out = audioSwitch.target
        audioSwitch.target = null
        out?.release()
    }

    // START_CONTRACT: startTalk
    //   PURPOSE: Start half-duplex Push-to-Talk (TB-01): mute downlink without tearing down AudioTrack, send
    //     SPEAKERSTART via TalkbackLinkPort, and start TalkbackAudioEngine.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: mutes DefaultMediaSession + LiveAudioOutput, starts TalkbackLinkPort + TalkbackAudioEngine,
    //     sets holdingTalk = true, logs BLOCK_TALK_START.
    //   LINKS: TalkbackLinkPort, TalkbackAudioEngine, M-UI-LIVEVIEW, T-12-06
    // END_CONTRACT: startTalk
    fun startTalk() {
        // START_BLOCK_TALK_START
        val isLive = supervisor?.state?.value is SupervisorState.Live
        val port = talkbackPort
        if (!isLive || holdingTalk || port?.isLive() != true) return
        val unmutedBefore = !muted
        wasUnmutedBeforeTalk = unmutedBefore
        if (unmutedBefore) {
            current?.setMuted(true)
            audioSwitch.target?.setMuted(true)
        }
        if (!port.startTalk()) {
            if (unmutedBefore && !muted) {
                audioSwitch.target?.setMuted(false)
                current?.setMuted(false)
            }
            wasUnmutedBeforeTalk = false
            return
        }
        val engine = env.talkbackEngine { frame, ts ->
            talkbackPort?.sendAudio(frame, ts)
        }
        talkEngine = engine
        holdingTalk = true
        talkPermissionDenied = false
        engine.start()
        Timber.d("[LiveView][talk][BLOCK_TALK_START] downlinkMuted=%b", unmutedBefore)
        refresh()
        // END_BLOCK_TALK_START
    }

    // START_CONTRACT: stopTalk
    //   PURPOSE: Idempotently stop Push-to-Talk (TB-01): stop/release TalkbackAudioEngine, send SPEAKERSTOP via
    //     TalkbackLinkPort, and restore downlink audio only if it was unmuted before startTalk().
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: stops/releases TalkbackAudioEngine, calls TalkbackLinkPort.stopTalk(), restores downlink
    //     mute state if applicable, logs BLOCK_TALK_STOP.
    //   LINKS: TalkbackLinkPort, TalkbackAudioEngine, M-UI-LIVEVIEW, T-12-06
    // END_CONTRACT: stopTalk
    fun stopTalk() {
        // START_BLOCK_TALK_STOP
        val engine = talkEngine
        val wasHolding = holdingTalk
        if (!wasHolding && engine == null) return
        talkEngine = null
        holdingTalk = false
        engine?.stop()
        engine?.release()
        if (wasHolding) {
            talkbackPort?.stopTalk()
        }
        val restoreUnmute = wasUnmutedBeforeTalk && !muted
        wasUnmutedBeforeTalk = false
        if (restoreUnmute) {
            audioSwitch.target?.setMuted(false)
            current?.setMuted(false)
        }
        Timber.d("[LiveView][talk][BLOCK_TALK_STOP] restoredAudio=%b", restoreUnmute)
        refresh()
        // END_BLOCK_TALK_STOP
    }

    // START_CONTRACT: onTalkPermissionResult
    //   PURPOSE: Record RECORD_AUDIO runtime permission outcome (TB-02) without auto-starting AudioRecord.
    //   INPUTS: { granted: Boolean }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates talkPermissionDenied and refreshes UI; logs BLOCK_TALK_PERM.
    //   LINKS: M-UI-LIVEVIEW, T-12-07
    // END_CONTRACT: onTalkPermissionResult
    fun onTalkPermissionResult(granted: Boolean) {
        // START_BLOCK_TALK_PERM
        talkPermissionDenied = !granted
        Timber.d("[LiveView][talk][BLOCK_TALK_PERM] granted=%b", granted)
        refresh()
        // END_BLOCK_TALK_PERM
    }

    fun dismissTalkPermissionError() {
        if (!talkPermissionDenied) return
        talkPermissionDenied = false
        refresh()
    }

    // START_CONTRACT: onPtzDrag
    //   PURPOSE: Pan/tilt the camera from normalized joystick (dx, dy) in [-1, 1], throttled to PTZ_THROTTLE_MS
    //     or immediate on direction-bucket change so txQueue is never flooded (T-11-05).
    //   INPUTS: { dx: Float - horizontal [-1..1]; dy: Float - vertical [-1..1] (+up, -down) }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: sends IOCTRL 16402 (or 16403 on deadzone) via CommandLinkPort; value-free BLOCK_PTZ_MOVE log
    //   LINKS: CameraControlCodec, CommandLinkPort, T-11-05
    // END_CONTRACT: onPtzDrag
    fun onPtzDrag(dx: Float, dy: Float) {
        // START_BLOCK_PTZ_MOVE
        if (!ptzSupported) return
        val port = commandPort ?: return
        if (!port.isLive()) return
        val dir = CameraControlCodec.directionFromJoystick(dx, dy)
        if (dir == PtzDirection.STOP) {
            if (ptzActiveDirection != PtzDirection.STOP) onPtzRelease()
            return
        }
        val nowMs = env.now()
        val elapsed = nowMs - ptzLastSentAtMs
        if (dir != ptzActiveDirection || elapsed >= PTZ_THROTTLE_MS) {
            ptzThrottleJob?.cancel()
            ptzThrottleJob = null
            ptzPendingDirection = null
            sendPtzMove(port, dir, nowMs)
        } else {
            ptzPendingDirection = dir
            if (ptzThrottleJob == null) {
                val waitMs = (PTZ_THROTTLE_MS - elapsed).coerceAtLeast(1L)
                ptzThrottleJob = openScope?.launch {
                    delay(waitMs)
                    ptzThrottleJob = null
                    val pending = ptzPendingDirection ?: return@launch
                    ptzPendingDirection = null
                    val activePort = commandPort ?: return@launch
                    if (ptzSupported && activePort.isLive()) {
                        sendPtzMove(activePort, pending, env.now())
                    }
                }
            }
        }
        // END_BLOCK_PTZ_MOVE
    }

    private fun sendPtzMove(port: CommandLinkPort, dir: PtzDirection, nowMs: Long) {
        val frame = CameraControlCodec.ptzMove(dir, port.bigEndian)
        val ok = port.sendIoCtrl(frame.type, frame.payload)
        ptzActiveDirection = dir
        ptzLastSentAtMs = nowMs
        Timber.d("[LiveView][ctrl][BLOCK_PTZ_MOVE] dir=%s sent=%b", dir.name, ok)
    }

    // START_CONTRACT: onPtzRelease
    //   PURPOSE: Immediately stop PTZ movement outside the drag throttle; cancels any pending throttle job.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: cancels ptzThrottleJob; sends IOCTRL 16403 via CommandLinkPort; value-free BLOCK_PTZ_STOP log
    //   LINKS: CameraControlCodec, CommandLinkPort, T-11-05
    // END_CONTRACT: onPtzRelease
    fun onPtzRelease() {
        // START_BLOCK_PTZ_STOP
        ptzThrottleJob?.cancel()
        ptzThrottleJob = null
        ptzPendingDirection = null
        ptzActiveDirection = PtzDirection.STOP
        if (!ptzSupported) return
        val port = commandPort ?: return
        if (!port.isLive()) return
        val frame = CameraControlCodec.ptzStop()
        val ok = port.sendIoCtrl(frame.type, frame.payload)
        Timber.d("[LiveView][ctrl][BLOCK_PTZ_STOP] sent=%b", ok)
        // END_BLOCK_PTZ_STOP
    }

    // START_CONTRACT: setIrMode
    //   PURPOSE: Switch 3-state IR night-vision mode (AUTO / ON / OFF) via IOCTRL 4897 (CTRL-04).
    //   INPUTS: { mode: IrMode }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates irMode/settingsBusy and dispatches IOCTRL 4897; value-free BLOCK_SET_IR_MODE log
    //   LINKS: CameraControlCodec, CommandLinkPort
    // END_CONTRACT: setIrMode
    fun setIrMode(mode: IrMode) {
        // START_BLOCK_SET_IR_MODE
        // D-12 (13-05): vendor IOCTRLs do not exist over RTSP — toast-on-attempt instead of a silent no-op.
        if (isRtsp) {
            Timber.d("[LiveView][ctrl][BLOCK_SET_IR_MODE] result=rtsp-refusal")
            _events.tryEmit(LiveEvent.Toast(LiveViewTexts.RTSP_SETTINGS_UNSUPPORTED))
            return
        }
        val port = commandPort ?: return
        if (!port.isLive()) return
        val frame = CameraControlCodec.setIrMode(mode, port.bigEndian)
        settingsBusy = true
        val ok = port.sendIoCtrl(frame.type, frame.payload)
        if (ok) {
            irMode = mode
        } else {
            settingsBusy = false
        }
        Timber.d("[LiveView][ctrl][BLOCK_SET_IR_MODE] mode=%s sent=%b", mode.name, ok)
        refresh()
        // END_BLOCK_SET_IR_MODE
    }

    // START_CONTRACT: setStatusLed
    //   PURPOSE: Toggle front camera status LED via IOCTRL 4869 (CTRL-05).
    //   INPUTS: { enabled: Boolean - true = ON (0), false = OFF (1) }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates statusLedEnabled/settingsBusy and dispatches IOCTRL 4869; value-free BLOCK_SET_STATUS_LED log
    //   LINKS: CameraControlCodec, CommandLinkPort
    // END_CONTRACT: setStatusLed
    fun setStatusLed(enabled: Boolean) {
        // START_BLOCK_SET_STATUS_LED
        // D-12 (13-05): same RTSP refusal as setIrMode — honest disabled state, never a broken screen.
        if (isRtsp) {
            Timber.d("[LiveView][ctrl][BLOCK_SET_STATUS_LED] result=rtsp-refusal")
            _events.tryEmit(LiveEvent.Toast(LiveViewTexts.RTSP_SETTINGS_UNSUPPORTED))
            return
        }
        val port = commandPort ?: return
        if (!port.isLive()) return
        val frame = CameraControlCodec.setStatusLed(enabled, port.bigEndian)
        settingsBusy = true
        val ok = port.sendIoCtrl(frame.type, frame.payload)
        if (ok) {
            statusLedEnabled = enabled
        } else {
            settingsBusy = false
        }
        Timber.d("[LiveView][ctrl][BLOCK_SET_STATUS_LED] enabled=%b sent=%b", enabled, ok)
        refresh()
        // END_BLOCK_SET_STATUS_LED
    }

    private fun onCommandReply(type: Int, payload: ByteArray, bigEndian: Boolean) {
        when (type) {
            CameraControlCodec.IOCTRL_DEVINFO_RESP -> {
                val ctrl = CameraControlCodec.parseDevInfoControlState(payload) ?: return
                ctrl.irMode?.let { irMode = it }
                ctrl.statusLedEnabled?.let { statusLedEnabled = it }
                Timber.d(
                    "[LiveView][ctrl][BLOCK_SYNC_DEVINFO] ir=%s led=%s",
                    ctrl.irMode?.name ?: "-",
                    ctrl.statusLedEnabled?.toString() ?: "-",
                )
                refresh()
            }
            CameraControlCodec.IOCTRL_SET_IR_MODE_RESP,
            CameraControlCodec.IOCTRL_SET_STATUS_LED_RESP -> {
                val ok = CameraControlCodec.parseAckSuccess(payload, bigEndian)
                if (payload.size >= 52) {
                    CameraControlCodec.parseDevInfoControlState(payload)?.let { ctrl ->
                        ctrl.irMode?.let { irMode = it }
                        ctrl.statusLedEnabled?.let { statusLedEnabled = it }
                    }
                }
                settingsBusy = false
                Timber.d("[LiveView][ctrl][BLOCK_CTRL_ACK] ioType=%d ok=%b", type, ok)
                refresh()
            }
        }
    }

    // START_CONTRACT: toggleQuality
    //   PURPOSE: Ask for the other quality in the same session (D-06, D-07).
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: supervisor.setQuality; BLOCK_QUALITY_SWITCH log; no-op before open / after closeScreen
    //   LINKS: LiveSessionSupervisor.setQuality
    // END_CONTRACT: toggleQuality
    fun toggleQuality() {
        // START_BLOCK_QUALITY_SWITCH
        val sup = supervisor ?: return
        val target = if (sup.qualityState.value.observed == Quality.HD) Quality.SD else Quality.HD
        Timber.d("[LiveView][vm][BLOCK_QUALITY_SWITCH] target=%s", target.name)
        sup.setQuality(target)
        refresh()
        // END_BLOCK_QUALITY_SWITCH
    }

    // START_CONTRACT: toggleRecording
    //   PURPOSE: REC button (D-01/D-05 over the plan's app-layer wiring): start when idle, user stop while
    //     recording. Auto-stops come from the coordinator (D-03/D-04), never from here.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: RecordingCoordinator.start / stop(userRequested = true); LiveEvent.Toast(REC_NOT_READY)
    //     when the video is not rendering (same guard as saveSnapshot); BLOCK_REC_START / BLOCK_REC_STOP logs;
    //     no-op before open / after closeScreen.
    //   LINKS: M-LIVE-RECORD, V-M-UI-LIVEVIEW
    // END_CONTRACT: toggleRecording
    fun toggleRecording() {
        // START_BLOCK_REC_TOGGLE
        val rec = recCoordinator ?: return
        when (rec.state.value) {
            is RecordingState.Recording, is RecordingState.Saving -> {
                Timber.d("[LiveView][vm][BLOCK_REC_STOP] event=user-stop")
                rec.stop(userRequested = true)
            }
            else -> {
                val rendering = video?.status?.value is DecoderStatus.Rendering
                if (!rendering) {
                    Timber.d("[LiveView][vm][BLOCK_REC_START] result=not-ready")
                    _events.tryEmit(LiveEvent.Toast(LiveViewTexts.REC_NOT_READY))
                    return
                }
                Timber.d("[LiveView][vm][BLOCK_REC_START] event=user-start")
                rec.start()
            }
        }
        // END_BLOCK_REC_TOGGLE
    }

    // START_CONTRACT: archiveSeek
    //   PURPOSE: Archive actions of the camera screen (D-01): seek, pause / continue, live, retry, days dialog, day.
    //   INPUTS: { ms: Long - timeline instant (archiveSeek); day: LocalDate (archiveSelectDay) }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: ArchiveCoordinator call; archive state + screen refresh; BLOCK_ARCHIVE_ACTION log; no-op without
    //     an open screen
    //   LINKS: ArchiveCoordinator
    // END_CONTRACT: archiveSeek
    fun archiveSeek(ms: Long) = archiveAction("seek") { it.seek(ms) }
    fun archiveTogglePause() = archiveAction("toggle-pause") { it.togglePause() }
    fun archiveGoLive() = archiveAction("live") { it.goLive() }
    fun archiveRetry() = archiveAction("retry") { it.retry() }
    fun archiveOpenDays() = archiveAction("open-days") { it.openDays() }
    fun archiveCloseDays() = archiveAction("close-days") { it.closeDays() }
    fun archiveSelectDay(day: LocalDate) = archiveAction("select-day") { it.selectDay(day) }

    // START_CONTRACT: openAt
    //   PURPOSE: Event -> SD jump (EVT-04): open the archive at an absolute moment once the index is known.
    //   INPUTS: { targetMs: Long - event time, epoch ms; never logged }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: ArchiveCoordinator.openAt; LiveEvent.Toast(«Архив SD на этой камере недоступен») when the archive
    //     is hidden; no-op without an open screen; BLOCK_ARCHIVE_ACTION log
    //   LINKS: ArchiveCoordinator.openAt, BLOCK_ARCHIVE_OPEN_AT
    // END_CONTRACT: openAt
    fun openAt(targetMs: Long) = archiveAction("open-at") { c ->
        if (c.openAt(targetMs) == OpenAtResult.HIDDEN) _events.tryEmit(LiveEvent.Toast(ArchiveTexts.UNSUPPORTED))
    }

    private inline fun archiveAction(name: String, block: (ArchiveCoordinator) -> Unit) {
        // START_BLOCK_ARCHIVE_ACTION
        val c = coordinator ?: return
        Timber.d("[LiveView][vm][BLOCK_ARCHIVE_ACTION] action=%s", name)
        block(c)
        _archive.value = c.ui.value
        refresh()
        // END_BLOCK_ARCHIVE_ACTION
    }

    private fun initialArchive(): ArchiveUi {
        val zone = env.zone()
        val today = SdTime.localDate(env.wallNow(), zone)
        val bounds = SdTime.dayBounds(today, zone)
        return ArchiveUi.initial(today, bounds.first, bounds.last + 1)
    }

    fun toggleDebug() {
        debugExpanded = !debugExpanded
        refresh()
    }

    fun attachSurface(surface: Surface) {
        this.surface = surface
        video?.attachSurface(surface)
    }

    fun detachSurface() {
        surface = null
        video?.detachSurface()
    }

    // START_CONTRACT: saveSnapshot
    //   PURPOSE: Save the current frame (LIVE-08); every outcome becomes a short Toast.
    //   INPUTS: { bitmap: Bitmap? - frame grabbed by the screen; null when nothing is shown }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: SnapshotStore.save on env.io (only while rendering and bitmap != null); LiveEvent.Toast;
    //     BLOCK_SNAPSHOT log
    //   LINKS: M-MEDIA-SNAPSHOT, SnapshotStore.save
    // END_CONTRACT: saveSnapshot
    fun saveSnapshot(bitmap: Bitmap?) {
        // START_BLOCK_SNAPSHOT
        val rendering = video?.status?.value is DecoderStatus.Rendering
        if (bitmap == null || !rendering) {
            Timber.d("[LiveView][vm][BLOCK_SNAPSHOT] result=not-ready")
            _events.tryEmit(LiveEvent.Toast(LiveViewTexts.SNAPSHOT_NOT_READY))
            return
        }
        viewModelScope.launch {
            val r = withContext(env.io) { snapshots.save(bitmap) }
            val (name, text) = when (r) {
                SnapshotResult.Saved -> "saved" to LiveViewTexts.SNAPSHOT_SAVED
                SnapshotResult.NotReady -> "not-ready" to LiveViewTexts.SNAPSHOT_NOT_READY
                SnapshotResult.PermissionDenied -> "permission-denied" to LiveViewTexts.SNAPSHOT_DENIED
                is SnapshotResult.WriteFailed -> "write-failed" to LiveViewTexts.SNAPSHOT_FAILED
            }
            Timber.d("[LiveView][vm][BLOCK_SNAPSHOT] result=%s", name)
            _events.tryEmit(LiveEvent.Toast(text))
        }
        // END_BLOCK_SNAPSHOT
    }

    // START_BLOCK_REFRESH
    private fun refresh() {
        val sup = supervisor
        val state = sup?.state?.value ?: SupervisorState.Idle
        val quality = sup?.qualityState?.value ?: QualityState()
        val v = video
        val decoder = v?.status?.value ?: DecoderStatus.Idle
        val size = v?.videoSize?.value
        val session = current
        val live = state is SupervisorState.Live

        // START_BLOCK_BADGE
        val badge = badgeFor(state)
        if (badge.text != lastBadgeText) {
            lastBadgeText = badge.text
            Timber.d("[LiveView][vm][BLOCK_BADGE] state=%s tone=%s", stateName(state), badge.tone.name)
        }
        // END_BLOCK_BADGE

        val availability = if (live && session != null) session.audioAvailability(streamingAtMs, env.now()) else null
        if (availability == true) soundSeen = true
        val decoderProblem = when (decoder) {
            is DecoderStatus.NoDecoder, is DecoderStatus.Unsupported, is DecoderStatus.Failed -> decoder.userText()
            else -> null
        }
        val recState = recCoordinator?.state?.value
        val recSeconds = recState?.let { s ->
            if (s is RecordingState.Recording) {
                ((env.now() - s.startedAtMs).coerceAtLeast(0L) / 1_000L).toInt()
            } else {
                0
            }
        } ?: 0
        _ui.value = LiveViewUi(
            title = title,
            badge = badge,
            showRetry = state is SupervisorState.Exhausted || state is SupervisorState.AuthFailed ||
                state is SupervisorState.Kicked || state is SupervisorState.Fatal,
            showConnect = state is SupervisorState.Idle || state is SupervisorState.Stopped,
            message = messageFor(state) ?: if (live) decoderProblem else null,
            soundVisible = live && soundSeen,
            muted = muted,
            qualityVisible = live && quality.switchSupported && quality.observed != null && !_archive.value.inArchive,
            qualityLabel = quality.observed?.name,
            qualityPending = quality.pending != null,
            debugExpanded = debugExpanded,
            debugLine = debugLine(sup, decoder, session),
            videoAspect = size?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() },
            videoWidth = size?.width,
            videoHeight = size?.height,
            videoRendering = decoder is DecoderStatus.Rendering,
            recActive = recState is RecordingState.Recording,
            recSeconds = recSeconds,
            isLive = live,
            ptzSupported = ptzSupported,
            irMode = irMode,
            statusLedEnabled = statusLedEnabled,
            settingsBusy = settingsBusy,
            // D-12 (13-05): talk-back is hidden for RTSP — the link has no backchannel in v1 (RTSP-TB-01 deferred).
            talkVisible = live && !isRtsp && !_archive.value.inArchive,
            holdingTalk = holdingTalk,
            talkPermissionDenied = talkPermissionDenied,
        )
    }

    private fun messageFor(state: SupervisorState): String? = when (state) {
        is SupervisorState.Fatal -> linkErrorMessage(state.error, transport)
        SupervisorState.AuthFailed -> linkErrorMessage(LinkError(LinkErrorKind.WRONG_PASSWORD, 0), transport)
        SupervisorState.Kicked -> LiveProbeTexts.KICKED
        is SupervisorState.Exhausted -> state.lastError?.let { linkErrorMessage(it, transport) }
        else -> null
    }

    // Value-free like LiveProbeViewModel.statusLine: names, counters and booleans only.
    private fun debugLine(sup: LiveSessionSupervisor?, decoder: DecoderStatus, session: DefaultMediaSession?): String {
        val link = sup?.currentLinkState?.value ?: LinkState.Idle
        val info = when (link) {
            is LinkState.Connected -> link.info
            is LinkState.Streaming -> link.info
            else -> null
        }
        val ready = when (decoder) {
            is DecoderStatus.Ready -> decoder
            is DecoderStatus.Rendering -> decoder.ready
            else -> null
        }
        val codec = ready?.let { r -> VideoCodec.entries.firstOrNull { it.mime == r.mime }?.name } ?: "-"
        val fps = (decoder as? DecoderStatus.Rendering)?.fps?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "-"
        val auth = when {
            link is LinkState.Streaming -> if (link.authOk) "ok" else "pending"
            link is LinkState.Failed && link.error.kind == LinkErrorKind.WRONG_PASSWORD -> "fail"
            else -> "-"
        }
        val stats = session?.pipelineStats()
        val audio = when {
            muted -> "muted"
            else -> when (audioSwitch.target?.status?.value) {
                is AudioOutStatus.Playing -> "playing"
                is AudioOutStatus.Failed -> "failed"
                AudioOutStatus.Idle -> "idle"
                null -> "-"
            }
        }
        val audioUnits = session?.audioStats()?.unitsIn ?: 0
        val error = (link as? LinkState.Failed)?.error?.let {
            if (it.code != 0) codeName(it.code, transport) else it.kind.name
        } ?: "-"
        return "link=${linkName(link)} transport=${transport?.name ?: "-"} mode=${info?.mode?.name ?: "-"} " +
            "lan=${info?.lan?.let(::yesNo) ?: "-"} codec=$codec decoder=${ready?.name ?: "-"} " +
            "hw=${ready?.hw?.let(::yesNo) ?: "-"} fps=$fps frames=${stats?.emitted ?: 0} " +
            "keyFrames=${stats?.keyFrames ?: 0} decryptOk=${stats?.decryptOk?.let(::yesNo) ?: "-"} auth=$auth " +
            "audio=$audio audioUnits=$audioUnits error=$error"
    }
    // END_BLOCK_REFRESH

    private fun linkName(s: LinkState): String = when (s) {
        LinkState.Idle -> "IDLE"
        LinkState.Connecting -> "CONNECTING"
        is LinkState.Connected -> "CONNECTED"
        is LinkState.Streaming -> "STREAMING"
        is LinkState.Failed -> "FAILED"
        is LinkState.Closed -> "CLOSED"
    }

    private fun stateName(s: SupervisorState): String = s::class.simpleName ?: "-"

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"

    private fun initialUi(title: String) = LiveViewUi(
        title = title,
        badge = badgeFor(SupervisorState.Idle),
        showRetry = false,
        showConnect = true,
        message = null,
        soundVisible = false,
        muted = true,
        qualityVisible = false,
        qualityLabel = null,
        qualityPending = false,
        debugExpanded = false,
        debugLine = "",
        videoAspect = null,
        videoWidth = null,
        videoHeight = null,
        videoRendering = false,
        recActive = false,
        recSeconds = 0,
    )

    companion object {
        private const val TICK_MS = 1_000L
        private const val PTZ_THROTTLE_MS = 120L
        private const val REASON_BACKGROUND = "background"
        private const val REASON_SCREEN_LEFT = "screen-left"
    }
}
