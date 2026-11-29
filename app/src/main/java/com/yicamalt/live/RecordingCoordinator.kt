// FILE: RecordingCoordinator.kt
// VERSION: 0.1.2
// START_MODULE_CONTRACT
//   PURPOSE: Session-scoped lifecycle port over the live supervisor (REC-01 app layer, D-03): one recording per
//     open live screen — instant start (D-02), disk pre-flight (D-05), one file per generation (REC-02 reset
//     splits), auto-stop + finalize when the supervisor leaves Live or the screen closes (D-03), and never losing
//     an already recorded file on any auto-stop (D-04). Role analog: SupervisorArchivePort.
//   SCOPE: RecordingState / RecordingErrorKind; RecordingCoordinator: bindSignals, start, stop, stopAndAwait,
//     close; per-file orchestration (store.open -> MediaMuxerSink + recorder.start; recorder.stop ->
//     store.finalize / store.abort). The session-side tap decoration and the UI/live wiring live in
//     LiveViewModel (plan 08-03 Task 2); the coordinator owns neither the tap inner targets (pass-through sinks;
//     recording activation is the recorder's active flag) nor the engine's internal file state.
//   THREADS (Pitfall 9 isolation): the signal collectors launched by bindSignals run on the per-open [scope]
//     (the VM main dispatcher). EVERY stateful orchestration (begin/teardown, free-bytes probe, store and
//     recorder calls) is launched onto the coordinator's own [worker] scope on the io dispatcher and serialized
//     by a Mutex gate — so a close() racing the per-open scope cancellation still finalizes (supervisor closer
//     precedent). recorder.* and store.* never block and never throw across their module boundaries (their own
//     contracts); stopAndAwait runs on the caller but callers should await it off the main thread (a bounded
//     engine stop wait lives inside recorder.stop). @Volatile: closed, signaled, supervisorState; every other
//     bookkeeping field (target) is touched only inside the gate.
//   D-02 NOTE (audio decision): audioEnabled for a file = audioTap.audioSeenAtMs != null (an AAC frame exists in
//     the stream). Once a frame was seen, availability is known-true for every later file: the AUDIO_PROBE_MS
//     window (D-02) governs only the availability-UNKNOWN period before the first frame, which the null rule
//     already covers. A stale timestamp can never open a stale audio track: Mp4Recorder opens the audio track
//     only from frames already queued at the video-track opening (D-01).
//   DEPENDS: M-MEDIA-RECORD (Mp4Recorder, MuxerSink/MediaMuxerSink, RecordingStore, RecordingSpec, taps),
//     M-LIVE-SESSION (SupervisorState), kotlinx.coroutines, Timber, android.net.Uri (saved-recording open intent)
//   LINKS: M-LIVE-RECORD, V-M-LIVE-RECORD (module registered in plan 08-05), M-UI-LIVEVIEW
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.live

import android.net.Uri
import com.yicamalt.media.MediaMuxerSink
import com.yicamalt.media.Mp4Recorder
import com.yicamalt.media.MuxerCloseResult
import com.yicamalt.media.RecorderSelfSplit
import com.yicamalt.media.RecorderStopResult
import com.yicamalt.media.RecordingFinalResult
import com.yicamalt.media.RecordingOpenResult
import com.yicamalt.media.RecordingSpec
import com.yicamalt.media.RecordingStore
import com.yicamalt.media.RecordingTarget
import com.yicamalt.media.RecordingAudioTap
import com.yicamalt.media.RecordingVideoTap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

// START_MODULE_MAP
//   RecordingState - Idle | Recording(startedAtMs) | Saving | Failed(kind): the UI recording state (ARCHITECTURE
//     Pattern 2: recording state lives on the coordinator, not the store).
//   RecordingErrorKind - NOT_READY | DISK | STORE | MUXER | INTERNAL (kind-enum, CameraLink LinkError precedent;
//     no exceptions cross module boundaries).
//   RecordingCoordinator - bindSignals(resetEvents, supervisorState), start, stop(userRequested), stopAndAwait,
//     close, state (StateFlow). Class contract on the class.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.2 - handle RecorderStopResult.TimedOut without calling store.abort (preserves bytes on disk
//     if a slow muxer close ever exceeds STOP_WAIT_MS).
//   PREVIOUS: v0.1.1 - device drill 3 fix (REC-02): subscribe to recorder.selfSplits (format-change HD<->SD,
//     write-error) so autonomous closes finalize the completed file and re-arm the next sink instead of aborting
//     File 1 on stop(); harden beginFile/teardownOnce sessionEnded guard against late re-arms.
//   PREVIOUS: v0.1.0 - GSD plan 08-03 Task 1: created. INVARIANTS: every finalize success calls onSaved
//     (including D-04 auto-stops); value-free logs ([LiveView][record][BLOCK_REC_*]) never carry a URI, path,
//     file name or camera name (T-8-06); no exception crosses the coordinator boundary (orchestration bodies are
//     wrapped -> Failed(INTERNAL)); teardown order is recorder.stop (tap passivity flips with it) -> store.
//     finalize on a clean close / store.abort on StopFailed or NotOpen -> Idle or Failed.
// END_CHANGE_SUMMARY

sealed interface RecordingState {
    object Idle : RecordingState {
        override fun toString() = "Idle"
    }

    data class Recording(val startedAtMs: Long) : RecordingState

    object Saving : RecordingState {
        override fun toString() = "Saving"
    }

    data class Failed(val kind: RecordingErrorKind) : RecordingState
}

enum class RecordingErrorKind { NOT_READY, DISK, STORE, MUXER, INTERNAL }

// START_CONTRACT: RecordingCoordinator
//   PURPOSE: Drive the recording engine + store for ONE live screen: D-02 instant start (audio decided per file,
//     never waiting), D-05 disk pre-flight, REC-02 one file per generation (resetEvents -> split + re-arm with a
//     fresh target/sink), D-03 auto-stop + finalize on supervisor transitions out of Live in the plan's trigger
//     set (Waiting / Exhausted / AuthFailed / Kicked / Fatal / Stopped) and on close(), D-04 never losing an
//     already recorded file on any auto-stop.
//   INPUTS: { store: RecordingStore - the two-phase persistence port; recorder: Mp4Recorder - the engine;
//     videoTap / audioTap: RecordingVideoTap / RecordingAudioTap - the session-side tees wired by the VM (their
//     inner targets are the pass-through sinks and stay untouched: activation is the recorder's active flag);
//     scope: CoroutineScope - the per-open VM scope hosting the signal collectors; io: CoroutineDispatcher for
//     everything stateful; freeBytes: () -> Long - the D-05 probe (fail-closed: 0 on probe failure);
//     nowMs: () -> Long - the injected clock for the startedAtMs counter base; onSaved: (Uri) -> Unit - the D-08
//     saved-recording open intent, invoked from EVERY finalize success including auto-stops }
//   OUTPUTS: { RecordingCoordinator }
//   SIDE_EFFECTS: store/recorder orchestration on the worker scope; RecordingState transitions; value-free logs.
//     Failure mapping: NotReady -> NOT_READY; PermissionDenied / StoreFailed -> STORE; engine StopFailed -> MUXER;
//     disk pre-flight -> DISK; unexpected orchestration failure -> INTERNAL (with a defensive store.abort).
//     A finalize failure (FinalizeFailed) never aborts the row: the bytes are already on disk and deleting the
//     row would lose a completed recording (D-04) — device-verified in plan 08-05.
//   LINKS: M-LIVE-RECORD, M-MEDIA-RECORD, M-UI-LIVEVIEW, V-M-LIVE-RECORD
// END_CONTRACT: RecordingCoordinator
class RecordingCoordinator(
    private val store: RecordingStore,
    private val recorder: Mp4Recorder,
    private val videoTap: RecordingVideoTap,
    private val audioTap: RecordingAudioTap,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val freeBytes: () -> Long,
    private val nowMs: () -> Long,
    private val onSaved: (Uri) -> Unit = {},
) {

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    // Orchestration scope: survives the per-open scope cancellation (supervisor closer precedent) so that a
    // close() racing closeScreen's scope.cancel() still completes the finalization (D-04 / T-8-05).
    private val worker = CoroutineScope(SupervisorJob() + io)
    private val gate = Mutex()
    @Volatile private var closed: Boolean = false
    @Volatile private var signaled: Boolean = false
    @Volatile private var supervisorState: StateFlow<SupervisorState>? = null
    // The open store target; mutated only inside the gate (begin/teardown/reset). @Volatile covers the one
    // defensive read outside the gate: the close()/onInternalFailure cleanup path after a failed teardown.
    @Volatile private var target: RecordingTarget? = null
    // Set by any teardown that actually ended a recording: the REC-02 re-arm must never resurrect the recording
    // after a user stop / auto-stop (a Live supervisor alone would).
    @Volatile private var sessionEnded: Boolean = false

    // START_CONTRACT: bindSignals
    //   PURPOSE: Wire the two session-scoped signals after open() construction (VM passes the flow references):
    //     REC-02 resetEvents -> split + re-arm, D-03 supervisor state -> auto-stop. Idempotent (first call wins).
    //   INPUTS: { resetEvents: SharedFlow<Unit> - the same flow the VM already collects;
    //     supervisorState: StateFlow<SupervisorState> - the live session state machine }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: two collectors launched in [scope] (per the plan: session-scoped signals, per-open scope);
    //     the actions they trigger run on the worker scope. Auto-stop triggers are exactly the out-of-Live states
    //     enumerated by the plan ((Waiting | Exhausted | AuthFailed | Kicked | Fatal | Stopped)) + close();
    //     Connecting / NoNetwork / Idle are never stop triggers (no coordinator lifecycle hooks beyond session
    //     state — fullscreen/backgrounding produce no stop here).
    //   LINKS: M-LIVE-RECORD, M-LIVE-SESSION
    // END_CONTRACT: bindSignals
    fun bindSignals(resetEvents: SharedFlow<Unit>, supervisorState: StateFlow<SupervisorState>) {
        // START_BLOCK_REC_SIGNALS
        if (signaled) return
        signaled = true
        this.supervisorState = supervisorState
        scope.launch {
            // REC-02: a decoder reset closes exactly the current file; the next file re-arms with a fresh
            // target/sink and a re-evaluated audio decision (D-02 per file).
            resetEvents.collect { onDecoderReset() }
        }
        scope.launch {
            // REC-02: autonomous engine closes (format-change HD<->SD, write-error) finalize cleanly and re-arm.
            recorder.selfSplits.collect { event -> onSelfSplit(event) }
        }
        scope.launch {
            supervisorState.collect { s ->
                when (s) {
                    is SupervisorState.Waiting,
                    SupervisorState.AuthFailed,
                    SupervisorState.Kicked,
                    is SupervisorState.Exhausted,
                    is SupervisorState.Fatal,
                    is SupervisorState.Stopped,
                    -> stop(userRequested = false)
                    else -> Unit
                }
            }
        }
        // END_BLOCK_REC_SIGNALS
    }

    // START_CONTRACT: start
    //   PURPOSE: Start recording NOW (D-02 instant start): pre-flight, store target, sink install, engine arm.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: state transitions + BLOCK_REC_START / BLOCK_REC_FAIL logs; no-op while Recording / Saving /
    //     closed. Never waits on audio (D-02); audioEnabled is decided from audioSeenAtMs at file start only.
    //   LINKS: M-LIVE-RECORD, M-MEDIA-RECORD
    // END_CONTRACT: start
    fun start() {
        if (closed) return
        sessionEnded = false
        worker.launch {
            runCatching { beginFile(fromUser = true) }
                .onFailure { e -> onInternalFailure(e) }
        }
    }

    // START_CONTRACT: stop
    //   PURPOSE: End the recording; the store target is finalized on a clean engine stop and aborted otherwise
    //     (D-04: a recorded file is never lost; an unrouted pending row is never left behind).
    //   INPUTS: { userRequested: Boolean - true for the REC toggle stop; false for every auto-stop (D-03/D-04) }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: ordered teardown on the worker scope (T-8-05): the taps' feed gate flips inactive inside
    //     recorder.stop() (active=false) -> store.finalize on Closed(Stopped) / store.abort on StopFailed or
    //     NotOpen -> Idle or Failed. Idempotent; no-op without an active recording.
    //   LINKS: M-LIVE-RECORD, M-LIVE-SESSION
    // END_CONTRACT: stop
    fun stop(userRequested: Boolean) {
        if (closed) return
        worker.launch {
            runCatching { teardownOnce(userRequested) }
                .onFailure { e -> onInternalFailure(e) }
        }
    }

    // START_CONTRACT: stopAndAwait
    //   PURPOSE: Awaitable variant of stop(userRequested = true) for coroutine callers (tests / VM callers off the
    //     main thread): runs the same ordered teardown in the caller's coroutine.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: as stop(); re-invocation after a completed teardown is a no-op.
    //   LINKS: M-LIVE-RECORD
    // END_CONTRACT: stopAndAwait
    suspend fun stopAndAwait() {
        runCatching { teardownOnce(userRequested = true) }
            .onFailure { e -> onInternalFailure(e) }
    }

    // START_CONTRACT: close
    //   PURPOSE: Idempotent final teardown for screen-left / camera change (D-03): auto-stop + finalize, then the
    //     coordinator is unusable. The finalize runs on the worker scope and survives the per-open scope
    //     cancellation that closeScreen performs right after this call (supervisor closer precedent).
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: closed=true (every later entry point is a no-op); session-scoped collectors are cancelled
    //     by the VM closing [scope].
    //   LINKS: M-LIVE-RECORD, M-UI-LIVEVIEW
    // END_CONTRACT: close
    fun close() {
        if (closed) return
        closed = true
        worker.launch {
            runCatching { teardownOnce(userRequested = false) }
                .onFailure { e ->
                    // D-04: even a failing teardown must try to remove the open row without leaving a partial file.
                    Timber.w("[LiveView][record][BLOCK_REC_FAIL] result=teardown error=%s", e.javaClass.simpleName)
                    val t = target
                    target = null
                    if (t != null) runCatching { store.abort(t) }
                    _state.value = RecordingState.Failed(RecordingErrorKind.INTERNAL)
                }
        }
    }

    // BEGIN: one-file orchestration (gate-held)

    // START_BLOCK_REC_START
    private suspend fun beginFile(fromUser: Boolean) {
        gate.withLock {
            if (!fromUser && (closed || sessionEnded || _state.value !is RecordingState.Recording)) return@withLock
            // Busy = an open store target (or a teardown in progress). Recording state alone is NOT busy: it is
            // session-level and stays Recording between files, which is exactly when the REC-02 re-arm must open.
            if (target != null || _state.value is RecordingState.Saving) return@withLock
            val audioEnabled = audioDecision()   // D-02: decided per file, never waited for
            val free = withContext(io) { freeBytes() }
            if (RecordingSpec.needsPreFlight(free)) {
                if (fromUser) {
                    _state.value = RecordingState.Failed(RecordingErrorKind.DISK)
                    Timber.w("[LiveView][record][BLOCK_REC_FAIL] kind=%s", RecordingErrorKind.DISK.name)
                }
                return@withLock
            }
            if (fromUser) {
                val sup = supervisorState?.value
                if (sup == null || sup !is SupervisorState.Live) {
                    // NOT_READY: there is no live session to record from (D-02 not-ready precedent).
                    _state.value = RecordingState.Failed(RecordingErrorKind.NOT_READY)
                    Timber.w("[LiveView][record][BLOCK_REC_START] result=not-ready")
                    return@withLock
                }
            }
            val opened = store.open()
            val t = when (opened) {
                is RecordingOpenResult.Opened -> opened.target
                RecordingOpenResult.NotReady -> {
                    // NotReady stays store-declared-only (plan 08-02); the coordinator decides upstream.
                    refusable(fromUser, RecordingErrorKind.NOT_READY)
                    return@withLock
                }
                is RecordingOpenResult.PermissionDenied -> {
                    refusable(fromUser, RecordingErrorKind.STORE)
                    return@withLock
                }
                is RecordingOpenResult.StoreFailed -> {
                    refusable(fromUser, RecordingErrorKind.STORE)
                    return@withLock
                }
            }
            // One MuxerSink per file (plan 08-01): this sink owns exactly the just-opened MP4 descriptor.
            recorder.start(MediaMuxerSink(t.descriptor), audioEnabled)
            target = t
            val startedAt = nowMs()
            _state.value = RecordingState.Recording(startedAt)
            Timber.i("[LiveView][record][BLOCK_REC_START] event=armed audio=%b", audioEnabled)
        }
    }

    private fun refusable(fromUser: Boolean, kind: RecordingErrorKind) {
        if (fromUser) {
            _state.value = RecordingState.Failed(kind)
            Timber.w("[LiveView][record][BLOCK_REC_FAIL] kind=%s", kind.name)
        } else {
            // A silent re-arm cannot start a file → the recording for this screen is over (state back to Idle).
            _state.value = RecordingState.Idle
        }
    }
    // END_BLOCK_REC_START

    // START_BLOCK_REC_AUTO_STOP
    private suspend fun teardownOnce(userRequested: Boolean) {
        gate.withLock {
            when (_state.value) {
                is RecordingState.Recording, is RecordingState.Saving -> Unit
                else -> return@withLock
            }
            _state.value = RecordingState.Saving
            val t = target
            if (t == null) {
                _state.value = RecordingState.Idle
                return@withLock
            }
            if (!userRequested) {
                Timber.w(
                    "[LiveView][record][BLOCK_REC_AUTO_STOP] reason=%s",
                    if (closed) "close" else "session",
                )
            }
            // Order per plan (T-8-05): the taps' feed gate flips inactive inside recorder.stop() (active=false),
            // then the engine flushes+closes its open file, then the store target is routed.
            when (val result = recorder.stop()) {
                is RecorderStopResult.Closed -> when (result.close) {
                    is MuxerCloseResult.Stopped -> {
                        val finalResult = store.finalize(t)
                        when (finalResult) {
                            is RecordingFinalResult.Saved -> {
                                _state.value = RecordingState.Idle
                                Timber.i("[LiveView][record][BLOCK_REC_SAVED] event=saved")
                                runCatching { onSaved(t.uri) }   // never throws across the boundary (D-08 intent)
                            }
                            is RecordingFinalResult.FinalizeFailed -> {
                                // Bytes are on disk; deleting the row would lose a completed recording (D-04).
                                _state.value = RecordingState.Failed(RecordingErrorKind.STORE)
                                Timber.w("[LiveView][record][BLOCK_REC_FAIL] kind=%s result=finalize", RecordingErrorKind.STORE.name)
                            }
                        }
                    }
                    is MuxerCloseResult.StopFailed -> {
                        store.abort(t)
                        _state.value = RecordingState.Failed(RecordingErrorKind.MUXER)
                        Timber.w("[LiveView][record][BLOCK_REC_FAIL] kind=%s", RecordingErrorKind.MUXER.name)
                    }
                }
                RecorderStopResult.NotOpen -> {
                    // Nothing was written for this target (stop before the first key frame): the pending row
                    // carries no file - remove it so no orphan row survives (T-8-05).
                    store.abort(t)
                    _state.value = RecordingState.Idle
                    Timber.i("[LiveView][record][BLOCK_REC_AUTO_STOP] event=no-file")
                }
                RecorderStopResult.TimedOut -> {
                    // Worker is still finishing a slow muxer close: never delete bytes from disk (D-04).
                    _state.value = RecordingState.Failed(RecordingErrorKind.MUXER)
                    Timber.w("[LiveView][record][BLOCK_REC_FAIL] kind=%s result=stop-timeout", RecordingErrorKind.MUXER.name)
                }
            }
            target = null
            sessionEnded = true
        }
    }
    // END_BLOCK_REC_AUTO_STOP

    // START_BLOCK_REC_SPLIT
    private suspend fun onDecoderReset() {
        if (closed) return
        gate.withLock {
            val t = target ?: return@withLock
            val before = recorder.stats()
            val audio = audioDecision()   // D-02 re-evaluated for the NEXT file
            Timber.d("[LiveView][record][BLOCK_REC_SPLIT] event=request reason=%s audio=%b", REASON_RESET, audio)
            recorder.split(REASON_RESET, audio)
            // The split closes the open file exactly once on the recorder worker without a result value (REC-02).
            // RecorderStats are the completion signal: a real close lands within milliseconds in production.
            val settled = withTimeoutOrNull(RESET_CLOSE_WAIT_MS) {
                while (
                    recorder.stats().filesClosed + recorder.stats().filesFailed <=
                    before.filesClosed + before.filesFailed
                ) {
                    delay(RESET_POLL_MS)
                }
                true
            } ?: false
            val after = recorder.stats()
            val failedClose = settled && after.filesFailed > before.filesFailed
            when {
                !settled -> {
                    // No file was open for this generation: nothing was written - remove the pending row.
                    store.abort(t)
                    Timber.i("[LiveView][record][BLOCK_REC_SPLIT] result=no-file reason=%s", REASON_RESET)
                }
                failedClose -> settleSplitTarget(t, MuxerCloseResult.StopFailed("SplitFailed"), REASON_RESET)
                else -> settleSplitTarget(t, MuxerCloseResult.Stopped, REASON_RESET)
            }
            target = null
        }
        rearmIfRecording()
    }

    private suspend fun onSelfSplit(event: RecorderSelfSplit) {
        if (closed) return
        var rearm = false
        gate.withLock {
            val t = target ?: return@withLock
            Timber.d("[LiveView][record][BLOCK_REC_SPLIT] event=self reason=%s", event.reason)
            settleSplitTarget(t, event.close, event.reason)
            target = null
            if (event.reason == RecorderSelfSplit.REASON_WRITE_ERROR) {
                sessionEnded = true
                _state.value = RecordingState.Failed(RecordingErrorKind.MUXER)
            } else {
                rearm = !closed && !sessionEnded && _state.value is RecordingState.Recording
            }
        }
        if (rearm) rearmIfRecording()
    }

    private suspend fun settleSplitTarget(t: RecordingTarget, close: MuxerCloseResult, reason: String) {
        when (close) {
            is MuxerCloseResult.Stopped -> {
                val finalResult = store.finalize(t)
                if (finalResult is RecordingFinalResult.Saved) {
                    Timber.i("[LiveView][record][BLOCK_REC_SAVED] event=saved")
                    runCatching { onSaved(t.uri) }
                } else {
                    // A failed visibility flip keeps the row (D-04); the next generation still starts.
                    Timber.w("[LiveView][record][BLOCK_REC_FAIL] result=finalize reason=%s", reason)
                }
            }
            is MuxerCloseResult.StopFailed -> {
                store.abort(t)
                Timber.w("[LiveView][record][BLOCK_REC_FAIL] result=split-close-failed reason=%s", reason)
            }
        }
    }

    private suspend fun rearmIfRecording() {
        // Re-arm OUTSIDE the gate (Mutex is not reentrant): beginFile re-checks everything under the gate.
        if (!closed && !sessionEnded && _state.value is RecordingState.Recording) {
            runCatching { beginFile(fromUser = false) }
                .onFailure { e -> onInternalFailure(e) }
        }
    }
    // END_BLOCK_REC_SPLIT

    private fun audioDecision(): Boolean {
        // D-01/D-02: an AAC frame exists in the stream -> the file gets an audio track (the recorder opens the
        // track only from frames already queued at the video-track opening, so a stale timestamp is harmless).
        return audioTap.audioSeenAtMs != null
    }

    private fun onInternalFailure(e: Throwable) {
        Timber.w("[LiveView][record][BLOCK_REC_FAIL] kind=%s error=%s", RecordingErrorKind.INTERNAL.name, e.javaClass.simpleName)
        val t = target
        target = null
        sessionEnded = true
        _state.value = RecordingState.Failed(RecordingErrorKind.INTERNAL)
        if (t != null) worker.launch { runCatching { store.abort(t) } }
    }

    private companion object {
        const val REASON_RESET = "decoder-reset"
        const val RESET_CLOSE_WAIT_MS = 1_000L
        const val RESET_POLL_MS = 20L
    }
}
