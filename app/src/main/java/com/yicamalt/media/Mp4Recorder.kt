// FILE: Mp4Recorder.kt
// VERSION: 0.3.2
// START_MODULE_CONTRACT
//   PURPOSE: Record the live Annex-B video + AAC audio stream into MP4 files (REC-02) behind a MediaMuxer seam:
//     one file per generation, one shared arrival clock with per-file re-baseline, the emitting thread never blocks.
//   SCOPE: MuxerSink seam + MediaMuxerSink production implementation (one MediaMuxer + ParcelFileDescriptor per
//     instance), Mp4Recorder (bounded drop-oldest queues, dedicated "media-recorder" worker, start / onVideoFrame /
//     onAudioFrame / split / stop / stats / release), MuxerCloseResult, RecorderStopResult, RecorderStats.
//     One MuxerSink per FILE: split / format-change / write-error close the current file; the next file requires
//     the coordinator (plan 08-03) to supply a fresh sink with a follow-up start() call (a MuxerSink instance owns
//     exactly one MediaMuxer + descriptor). Frames arriving while no file can open are counted dropped, never an
//     error. The audioEnabled decision is per file (D-01/D-02): start() carries it for the first file, and the
//     coordinator supplies the decision captured at split time for the next file via split(reason, audioEnabled);
//     a post-split file can gain an audio track only from frames queued before its video-track opening.
//   THREADS (Pitfall 9 isolation): callers only copy samples into the bounded queues and post to the worker -
//     onVideoFrame / onAudioFrame / split / stop / release never block on muxer work and never throw across the
//     module boundary. All muxer / track / pts / file-identity state is touched only on the "media-recorder"
//     worker thread. @Volatile (cross-thread): active, released, started, drainScheduled, HandlerRecorderPoster
//     quitOnce and the poster handle. android.os.HandlerThread / Handler are confined to HandlerRecorderPoster;
//     JVM tests inject a thread-free RecorderPoster ("android classes only via seams").
//   DEPENDS: M-STREAM-CORE (DecodableFrame, AacConfig), NalUtils (Annex-B / AVCC feeding, plan 08-01 Task 3),
//     android.media.MediaMuxer / MediaFormat / MediaCodec constants (MediaMuxerSink only), Timber
//   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD (module registered in plan 08-05)
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.DecodableFrame
import com.yicamalt.stream.NalUtils
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import timber.log.Timber
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// START_MODULE_MAP
//   MuxerSink - pure Android-free seam: openVideoTrack(mime, csd, w, h) / openAudioTrack(mime, csd0, rate, ch) /
//     writeVideo(track, sample, ptsUs, keyFrame) / writeAudio(track, sample, ptsUs) / close(why): MuxerCloseResult.
//   MuxerCloseResult - Stopped | StopFailed(errorClass); close() never throws (Pitfall 2: a stop crash on a partial
//     file is expected).
//   MediaMuxerSink - production MuxerSink: one MediaMuxer + descriptor per instance; MediaFormat built internally
//     (csd-0/csd-1 keys from the normalized Annex-B list), muxer created at the first track open, started lazily at
//     the first write, per-track monotonic guard, runCatching stop -> release -> descriptor close.
//   RecorderStopResult - NotOpen | Closed(close) | TimedOut returned by Mp4Recorder.stop(); Closed(StopFailed)
//     surfaces the muxer failure class of an aborted file; TimedOut warns the coordinator not to delete bytes on
//     disk when a long HD moov flush exceeded STOP_WAIT_MS.
//   RecorderSelfSplit - autonomous close event (reason, close) emitted on selfSplits when format-change or
//     write-error closes the open file without an external split()/stop() call.
//   RecorderStats - value-free counters: active, filesClosed, filesFailed, videoSamples, audioSamples, dropped, splits.
//   RecorderPoster - worker seam: post(task) onto ONE serial worker, quit() releases it (idempotent).
//   HandlerRecorderPoster - production RecorderPoster: lazily starts the named HandlerThread per the VideoDecoder
//     ensureThread shape.
//   Mp4Recorder - the recording engine (class contract on the class). REC-02 lifecycle: split(reason, audioEnabled)
//     closes the open file exactly once on the worker and is a counted no-op without one; a key frame whose
//     (mime, size, csd) identity differs from the open file's SELF-SPLITS with reason=format-change before the new
//     format is written; write failures map to close(why=write-error); stop() / split() / release() are race-safe
//     under concurrent invocation (worker-confined file state + @Volatile flags) and close at most one file.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.3.2 - device stop-timeout fix: raise STOP_WAIT_MS from 1 s to 10 s (HD 1080p MediaMuxer
//     stop()/moov flush took 1023 ms on Mi 9 and triggered a false NotOpen -> store.abort deletion) and distinguish
//     TimedOut from NotOpen so a slow muxer close never deletes a valid recording.
//   PREVIOUS: v0.3.1 - device drill 3 fix (REC-02): emit selfSplits (RecorderSelfSplit) when the recorder closes a
//     file autonomously on format-change (HD<->SD) or write-error, so RecordingCoordinator finalizes the completed
//     file and re-arms a fresh sink instead of leaving it IS_PENDING and aborting on user-stop.
//   PREVIOUS: v0.3.0 - GSD plan 08-01 Task 3: single feedAvcc feeding-format constant (Annex-B default,
//     NalUtils.toAvcc fallback branch) applied when a sample is handed to the sink on the media-recorder thread;
//     csd entries normalized through NalUtils.toAnnexB before openVideoTrack. The plan 08-05 device probe may flip
//     the constant; nothing else changes.
//   PREVIOUS: v0.2.0 - GSD plan 08-01 Task 2 (REC-02): split semantics, one file per generation, failure
//     tolerance and concurrency idempotence JVM-proven (split / identity self-split / concurrent stop+release /
//     stop-crash tolerance). INVARIANT: split / stop / release close at most one file and never throw.
//   PREVIOUS: v0.1.0 - GSD plan 08-01 Task 1: created (REC-02 engine, Pitfall 1 never-blocks emitter, ARCHITECTURE F1
//     one shared arrival clock with per-file re-baseline, D-01/D-02 audio-track discipline). INVARIANT: logs carry
//     reasons, counts, booleans, mime names and sizes only - never frame bytes, URI, path or camera name.
//     INVARIANT: onVideoFrame / onAudioFrame / split / stop / release never throw and never block on muxer work.
// END_CHANGE_SUMMARY

// START_CONTRACT: MuxerSink
//   PURPOSE: Android-free file-writing seam so JVM tests never load MediaMuxer ("android classes only via seams").
//   INPUTS: openVideoTrack { mime, csd: List<ByteArray> - Annex-B parameter sets, width, height }
//     openAudioTrack { mime, csd0, sampleRate, channels } / writeVideo { track, sample, ptsUs, keyFrame } /
//     writeAudio { track, sample, ptsUs } / close { why: String - reason for the finalization log }
//   OUTPUTS: { Int - track index from open*Track; MuxerCloseResult from close }
//   SIDE_EFFECTS: implementations own exactly one MP4 file per instance; close() finalizes it once, never throws
//     and is idempotent (a second close returns Stopped). After close() the instance is finished - the recorder
//     requests a fresh sink per file.
//   THREADS: all methods are called from the recorder's media-recorder worker only.
//   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD
// END_CONTRACT: MuxerSink
interface MuxerSink {
    fun openVideoTrack(mime: String, csd: List<ByteArray>, width: Int, height: Int): Int
    fun openAudioTrack(mime: String, csd0: ByteArray, sampleRate: Int, channels: Int): Int
    fun writeVideo(track: Int, sample: ByteArray, ptsUs: Long, keyFrame: Boolean)
    fun writeAudio(track: Int, sample: ByteArray, ptsUs: Long)
    fun close(why: String): MuxerCloseResult
}

sealed interface MuxerCloseResult {
    object Stopped : MuxerCloseResult
    data class StopFailed(val errorClass: String) : MuxerCloseResult
}

// START_CONTRACT: MediaMuxerSink
//   PURPOSE: Production MuxerSink: write the recording into one MP4 file via MediaMuxer on the caller-supplied
//     ParcelFileDescriptor. Compiled and JVM-compiled here; runtime behavior is device-verified in plan 08-05
//     (JVM tests substitute a fake MuxerSink - "android classes only via seams").
//   INPUTS: { descriptor: ParcelFileDescriptor - write-side file descriptor of the target file; ownership passes
//     to the sink (closed after muxer release) }
//   OUTPUTS: { MediaMuxerSink }
//   SIDE_EFFECTS: MediaMuxer created lazily at the first track open; muxer start deferred to the first write
//     (the recorder opens all tracks before any write per its file-start discipline, so no track is added after
//     start); runCatching stop (a stop crash on a partial file is expected, Pitfall 2); close() never throws and
//     is idempotent (a second close returns Stopped). csd-0/csd-1 keys come from the normalized Annex-B csd list.
//   THREADS: all methods must be called from ONE thread (the recorder's media-recorder worker owns it).
//   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD
// END_CONTRACT: MediaMuxerSink
class MediaMuxerSink(private val descriptor: ParcelFileDescriptor) : MuxerSink {

    private var muxer: MediaMuxer? = null
    private var started = false
    private var trackCount = 0
    private val lastPts = HashMap<Int, Long>()

    // START_BLOCK_MUXER_OPEN_TRACK
    override fun openVideoTrack(mime: String, csd: List<ByteArray>, width: Int, height: Int): Int {
        val format = MediaFormat.createVideoFormat(mime, width, height)
        csd.take(2).forEachIndexed { i, bytes -> format.setByteBuffer("csd-$i", ByteBuffer.wrap(bytes)) }
        return openTrack(format)
    }

    override fun openAudioTrack(mime: String, csd0: ByteArray, sampleRate: Int, channels: Int): Int {
        val format = MediaFormat.createAudioFormat(mime, sampleRate, channels)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0))
        return openTrack(format)
    }

    private fun openTrack(format: MediaFormat): Int {
        val m = muxer ?: MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            .also { muxer = it }
        val index = m.addTrack(format)
        trackCount += 1
        return index
    }
    // END_BLOCK_MUXER_OPEN_TRACK

    // START_BLOCK_MUXER_WRITE
    override fun writeVideo(track: Int, sample: ByteArray, ptsUs: Long, keyFrame: Boolean) {
        write(track, sample, ptsUs, if (keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
    }

    override fun writeAudio(track: Int, sample: ByteArray, ptsUs: Long) {
        write(track, sample, ptsUs, 0)
    }

    private fun write(track: Int, sample: ByteArray, ptsUs: Long, flags: Int) {
        val m = muxer ?: return
        if (!started) {
            m.start()
            started = true
        }
        // Per-track monotonic guard (Pitfall 2: MPEG4Writer rejects out-of-order presentation times).
        val last = lastPts[track]
        val pts = if (last != null && ptsUs <= last) last + 1 else ptsUs
        lastPts[track] = pts
        val info = MediaCodec.BufferInfo()
        info.set(0, sample.size, pts, flags)
        m.writeSampleData(track, ByteBuffer.wrap(sample), info)
    }
    // END_BLOCK_MUXER_WRITE

    // START_BLOCK_MUXER_CLOSE
    override fun close(why: String): MuxerCloseResult {
        val m = muxer ?: return MuxerCloseResult.Stopped
        muxer = null
        val wasStarted = started
        started = false
        val result = if (wasStarted) {
            runCatching { m.stop() }.fold(
                onSuccess = { MuxerCloseResult.Stopped },
                onFailure = { e -> MuxerCloseResult.StopFailed(e.javaClass.simpleName) },
            )
        } else {
            MuxerCloseResult.Stopped
        }
        runCatching { m.release() }
        runCatching { descriptor.close() }
        Timber.i(
            "[Media][recorder][MediaMuxerSink] why=%s tracks=%d result=%s",
            why, trackCount, result.javaClass.simpleName,
        )
        return result
    }
    // END_BLOCK_MUXER_CLOSE
}

sealed interface RecorderStopResult {
    // No file was open at stop (nothing recorded, or an earlier split / failure already closed it).
    object NotOpen : RecorderStopResult
    data class Closed(val close: MuxerCloseResult) : RecorderStopResult
    // Worker post succeeded, but flushing/stopping MediaMuxer exceeded STOP_WAIT_MS; do NOT abort the row.
    object TimedOut : RecorderStopResult
}

data class RecorderSelfSplit(val reason: String, val close: MuxerCloseResult) {
    companion object {
        const val REASON_FORMAT_CHANGE = "format-change"
        const val REASON_WRITE_ERROR = "write-error"
    }
}

// Value-free counters snapshot for the coordinator / debug rows (Pitfall 1: dropped frames are stats, never resets).
data class RecorderStats(
    val active: Boolean,
    val filesClosed: Long,
    val filesFailed: Long,
    val videoSamples: Long,
    val audioSamples: Long,
    val dropped: Long,
    val splits: Long,
)

// START_CONTRACT: RecorderPoster
//   PURPOSE: Worker seam for Mp4Recorder: post tasks onto ONE serial worker; quit() releases the worker.
//   INPUTS: { task: () -> Unit }
//   OUTPUTS: { Boolean - false when the worker is gone and the post was refused }
//   SIDE_EFFECTS: implementations own their threading; tasks posted before quit() run before quit()'s effects.
//   LINKS: M-MEDIA-RECORD
// END_CONTRACT: RecorderPoster
interface RecorderPoster {
    fun post(task: () -> Unit): Boolean
    fun quit()
}

// START_CONTRACT: HandlerRecorderPoster
//   PURPOSE: Production RecorderPoster: one lazily created named HandlerThread ("media-recorder"), exactly the
//     VideoDecoder.ensureThread shape. quit() is idempotent and refuses later posts (no thread resurrection).
//   INPUTS: { name: String - HandlerThread name }
//   OUTPUTS: { HandlerRecorderPoster }
//   SIDE_EFFECTS: starts the HandlerThread on the first post; quitSafely + null-out on quit().
//   LINKS: M-MEDIA-RECORD, M-MEDIA-RENDER (thread pattern)
// END_CONTRACT: HandlerRecorderPoster
class HandlerRecorderPoster(private val name: String) : RecorderPoster {

    private val threadLock = Any()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var quitOnce = false

    private fun ensure(): Handler = synchronized(threadLock) {
        handler ?: HandlerThread(name).let { t ->
            t.start()
            thread = t
            Handler(t.looper).also { handler = it }
        }
    }

    override fun post(task: () -> Unit): Boolean {
        if (quitOnce) return false
        return try {
            ensure().post(task)
        } catch (e: Exception) {
            Timber.w("[Media][recorder][poster] result=post-failed error=%s", e.javaClass.simpleName)
            false
        }
    }

    override fun quit() {
        synchronized(threadLock) {
            quitOnce = true
            thread?.quitSafely()
            thread = null
            handler = null
        }
    }
}

// START_CONTRACT: Mp4Recorder
//   PURPOSE: The recording engine: bounded copy-then-return hand-off from the pipeline taps to a dedicated
//     "media-recorder" worker that drives a MuxerSink (REC-02). One shared arrival clock stamps every sample at
//     enqueue time; per file the earliest stamped arrival is the pts baseline, so the cross-track offset inside
//     the file equals the true arrival gap (ARCHITECTURE F1 Risks - one time base per file).
//   INPUTS: { nanoTime: () -> Long - injectable monotonic stamp clock (FramePipeline / AudioPipeline pattern);
//     poster: RecorderPoster - worker seam (HandlerRecorderPoster in production) }
//   OUTPUTS: { Mp4Recorder }
//   SIDE_EFFECTS: owns the "media-recorder" worker thread (lazily via the poster); file lifecycle on the worker.
//     start(sink, audioEnabled) arms the recorder and installs the FIRST file's sink (posts to the worker, so it
//     is also the way the coordinator supplies the sink for the NEXT file after a split). stop() is idempotent and
//     flush-then-closes the open file exactly once, returning RecorderStopResult. release() is the permanent
//     teardown (VideoDecoder.release shape) and quits the worker. split() and stop() racing release() close at
//     most one file and never throw (file state is worker-confined).
//     Feeding-format decision (plan 08-05 device probe): the single feedAvcc constant chooses Annex-B (default)
//     vs NalUtils.toAvcc for video samples; csd entries are always normalized through NalUtils.toAnnexB before
//     openVideoTrack. Nothing else changes when the probe flips the constant.
//     The ptsUs argument of onAudioFrame and DecodableFrame.ptsUs seen by onVideoFrame are diagnostic-only -
//     media timing is stamped by the recorder's own clock (the two pipelines' pts origins differ).
//   LINKS: M-MEDIA-RECORD, M-STREAM-CORE, V-M-MEDIA-RECORD
// END_CONTRACT: Mp4Recorder
class Mp4Recorder(
    private val nanoTime: () -> Long = System::nanoTime,
    private val poster: RecorderPoster = HandlerRecorderPoster(THREAD_NAME),
) {

    // Cross-thread flags (see the module THREADS contract).
    @Volatile var active: Boolean = false
        private set
    @Volatile private var released = false
    @Volatile private var started = false
    @Volatile private var drainScheduled = false

    private val _selfSplits = MutableSharedFlow<RecorderSelfSplit>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    // Autonomous file closes (format-change, write-error) emitted from the media-recorder worker without blocking.
    val selfSplits: SharedFlow<RecorderSelfSplit> = _selfSplits.asSharedFlow()

    // Feeding-format device-probe switch (plan 08-01 Task 3; flipped only by the plan 08-05 probe): false feeds
    // Annex-B samples as-is (the FramePipeline emission shape), true routes video samples through
    // NalUtils.toAvcc. csd entries are always normalized through NalUtils.toAnnexB before openVideoTrack.
    // Nothing else changes when the probe flips this single constant.
    private val feedAvcc = false

    private val videoQueue = SampleQueue<VideoSample>(QUEUE_CAPACITY)
    private val audioQueue = SampleQueue<AudioSample>(QUEUE_CAPACITY)

    private val filesClosed = AtomicLong()
    private val filesFailed = AtomicLong()
    private val videoSamples = AtomicLong()
    private val audioSamples = AtomicLong()
    private val skipped = AtomicLong()
    private val splits = AtomicLong()

    // Recorder-worker state (touched only on the media-recorder worker thread).
    private var sessionSink: MuxerSink? = null
    private var fileAudioEnabled = false
    private var fileOpen = false
    private var fileVideoTrack: Int? = null
    private var fileAudioTrack: Int? = null
    private var fileStartNs = 0L
    private var fileMime: String? = null
    private var fileWidth = 0
    private var fileHeight = 0
    private var fileCsd: List<ByteArray> = emptyList()
    private var fileVideoLogged = false
    private var fileAudioLogged = false
    private var lastCloseResult: MuxerCloseResult? = null

    // START_CONTRACT: start
    //   PURPOSE: Arm the recorder and install the file sink (first file, or the NEXT file's sink after a split).
    //   INPUTS: { sink: MuxerSink - owns exactly one MP4 file; audioEnabled: Boolean - per-file audio decision }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: active=true immediately; the sink install posts to the worker (FIFO-safe with a pending
    //     split close); frames pushed before the install are queued and written once the file opens.
    //   LINKS: M-MEDIA-RECORD
    // END_CONTRACT: start
    fun start(sink: MuxerSink, audioEnabled: Boolean) {
        if (released) return
        active = true
        started = true
        poster.post {
            sessionSink = sink
            fileAudioEnabled = audioEnabled
            Timber.d("[Media][recorder][BLOCK_RECORDER_START] event=armed audio=%b", audioEnabled)
        }
    }

    // START_CONTRACT: onVideoFrame
    //   PURPOSE: Accept one video sample from the recording tap (Pitfall 1: copy, queue, return - never block).
    //   INPUTS: { frame: DecodableFrame - Annex-B access unit; frame.ptsUs is diagnostic-only }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: deep-copies the frame onto the caller thread, offers drop-oldest into the 96-entry video
    //     queue (overflow -> BLOCK_RECORDER_DROP), schedules a pump. Never throws.
    //   LINKS: M-MEDIA-RECORD, M-STREAM-CORE
    // END_CONTRACT: onVideoFrame
    fun onVideoFrame(frame: DecodableFrame) {
        if (!active || released) return
        val copy = DecodableFrame(
            frame.codec,
            frame.isKeyFrame,
            frame.annexB.copyOf(),
            frame.csd.map { it.copyOf() },
            frame.ptsUs,
            frame.width,
            frame.height,
        )
        if (videoQueue.offer(VideoSample(copy, nanoTime()))) {
            Timber.d("[Media][recorder][BLOCK_RECORDER_DROP] reason=queue-overflow track=video")
        }
        schedulePump()
    }

    // START_CONTRACT: onAudioFrame
    //   PURPOSE: Accept one raw AAC access unit + csd-0 config from the recording tap (D-01 input shape).
    //   INPUTS: { config: AacConfig - carries csd0 for the audio track; frame: ByteArray - AAC AU without ADTS;
    //     ptsUs: Long - diagnostic-only, media timing is stamped by the recorder clock }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: copies the frame, offers drop-oldest into the 96-entry audio queue (overflow ->
    //     BLOCK_RECORDER_DROP), schedules a pump. Never throws.
    //   LINKS: M-MEDIA-RECORD, M-STREAM-CORE
    // END_CONTRACT: onAudioFrame
    fun onAudioFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) {
        if (!active || released) return
        if (audioQueue.offer(AudioSample(config, frame.copyOf(), nanoTime()))) {
            Timber.d("[Media][recorder][BLOCK_RECORDER_DROP] reason=queue-overflow track=audio")
        }
        schedulePump()
    }

    // START_CONTRACT: split
    //   PURPOSE: Close the current file (REC-02: one file per generation) and carry the NEXT file's audio decision.
    //   INPUTS: { reason: String - value-free reason for the log; audioEnabled: Boolean? - null keeps the current
    //     decision, otherwise the per-file audio decision captured at split time (coordinator supplies in 08-03) }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: posts to the worker; an open file is closed exactly once (runCatching semantics inside the
    //     seam); per-file pts baseline and track state are cleared. No open file -> counted no-op. The next file
    //     begins only when the coordinator supplies a fresh sink and the next key frame with non-empty csd arrives.
    //   LINKS: M-MEDIA-RECORD, M-LIVE-RECORD (plan 08-03)
    // END_CONTRACT: split
    fun split(reason: String, audioEnabled: Boolean? = null) {
        if (released || !active) return
        splits.incrementAndGet()
        Timber.d("[Media][recorder][BLOCK_RECORDER_SPLIT] event=request reason=%s audio=%s", reason, audioEnabled?.toString() ?: "keep")
        poster.post {
            if (audioEnabled != null) fileAudioEnabled = audioEnabled
            closeFile(reason, ANCHOR_SPLIT)
        }
    }

    // START_CONTRACT: stop
    //   PURPOSE: End the recording: flush the queues, close the open file exactly once, report the outcome.
    //   INPUTS: none
    //   OUTPUTS: { RecorderStopResult - Closed(close) when a file was finalized (StopFailed surfaces the muxer
    //     failure, Pitfall 2); NotOpen when no file was open; TimedOut if muxer flush exceeded STOP_WAIT_MS }
    //   SIDE_EFFECTS: active=false immediately (taps stop enqueueing); a bounded-wait flush+close runs on the
    //     worker. Idempotent: repeated / concurrent stop() closes at most one file and never throws.
    //   LINKS: M-MEDIA-RECORD, M-LIVE-RECORD
    // END_CONTRACT: stop
    fun stop(): RecorderStopResult {
        if (released || !started) return RecorderStopResult.NotOpen
        active = false
        val holder = arrayOfNulls<MuxerCloseResult>(1)
        val latch = CountDownLatch(1)
        val posted = poster.post {
            runCatching {
                pump()
                if (fileOpen) {
                    closeFile("stop", ANCHOR_STOP)
                    holder[0] = lastCloseResult
                }
            }
            latch.countDown()
        }
        if (!posted) {
            Timber.w("[Media][recorder][BLOCK_RECORDER_STOP] result=not-posted")
            return RecorderStopResult.NotOpen
        }
        if (!latch.await(STOP_WAIT_MS, TimeUnit.MILLISECONDS)) {
            Timber.w("[Media][recorder][BLOCK_RECORDER_STOP] result=timeout waitMs=%d", STOP_WAIT_MS)
            return RecorderStopResult.TimedOut
        }
        val result = holder[0]
        Timber.i(
            "[Media][recorder][BLOCK_RECORDER_STOP] result=%s video=%d audio=%d",
            result?.javaClass?.simpleName ?: "NotOpen", videoSamples.get(), audioSamples.get(),
        )
        return if (result != null) RecorderStopResult.Closed(result) else RecorderStopResult.NotOpen
    }

    // START_CONTRACT: stats
    //   PURPOSE: Value-free counters snapshot for the coordinator / debug rows (Pitfall 1 readout).
    //   INPUTS: none
    //   OUTPUTS: { RecorderStats }
    //   SIDE_EFFECTS: none
    //   LINKS: M-MEDIA-RECORD
    // END_CONTRACT: stats
    fun stats(): RecorderStats = RecorderStats(
        active = active,
        filesClosed = filesClosed.get(),
        filesFailed = filesFailed.get(),
        videoSamples = videoSamples.get(),
        audioSamples = audioSamples.get(),
        dropped = videoQueue.dropped + audioQueue.dropped + skipped.get(),
        splits = splits.get(),
    )

    // START_CONTRACT: release
    //   PURPOSE: Permanent teardown (VideoDecoder.release shape): flush, close any open file, clear the queues,
    //     quit the worker. The recorder cannot be started again.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: released=true; bounded-wait flush+close on the worker; poster.quit(). Idempotent; racing
    //     stop() closes at most one file; never throws.
    //   LINKS: M-MEDIA-RECORD, M-MEDIA-RENDER (teardown pattern)
    // END_CONTRACT: release
    fun release() {
        if (released) return
        released = true
        active = false
        val latch = CountDownLatch(1)
        val posted = poster.post {
            runCatching {
                pump()
                closeFile("release", ANCHOR_STOP)
            }
            latch.countDown()
        }
        if (posted) latch.await(RELEASE_WAIT_MS, TimeUnit.MILLISECONDS)
        videoQueue.clear()
        audioQueue.clear()
        poster.quit()
        Timber.d("[Media][recorder][BLOCK_RECORDER_STOP] event=released video=%d audio=%d", videoSamples.get(), audioSamples.get())
    }

    // START_BLOCK_RECORDER_PUMP
    // Worker thread: drain the bounded queues. Sample writes and file state happen here only.
    // Before the file opens, only VIDEO is drained (the audio frames stay queued for the file-start
    // audio-track decision, D-01/D-02). Once a file is open, entries interleave by arrival stamp so
    // per-track chronology holds and neither track starves the other.
    private fun pump() {
        while (true) {
            if (!fileOpen) {
                val video = videoQueue.poll() ?: return
                handleVideo(video)
                continue
            }
            val video = videoQueue.peek()
            val audio = audioQueue.peek()
            if (video == null && audio == null) return
            if (audio != null && (video == null || audio.stampNs < video.stampNs)) {
                handleAudio(audioQueue.poll()!!)
            } else {
                handleVideo(videoQueue.poll()!!)
            }
        }
    }
    // END_BLOCK_RECORDER_PUMP

    // START_BLOCK_RECORDER_SAMPLE
    private fun handleVideo(entry: VideoSample) {
        val frame = entry.frame
        // REC-02 defense in depth: a key frame whose stream identity differs from the open file's closes the file
        // BEFORE the new format is written, so HD<->SD never mixes formats even without an external split signal.
        if (fileOpen && frame.isKeyFrame && identityChanged(frame)) {
            splits.incrementAndGet()
            closeFile(RecorderSelfSplit.REASON_FORMAT_CHANGE, ANCHOR_SPLIT, notifySelfSplit = true)
        }
        if (!fileOpen) {
            if (sessionSink == null) {
                skip("no-sink")
                return
            }
            if (!frame.isKeyFrame || frame.csd.isEmpty()) {
                skip("wait-key")
                return
            }
            if (!openFile(frame, entry.stampNs)) return
        }
        writeVideo(entry)
    }

    private fun handleAudio(entry: AudioSample) {
        val track = fileAudioTrack
        if (track == null) {
            // D-02: MediaMuxer takes no tracks after start - late audio is a counted drop, never an error.
            skip("audio-no-track")
            return
        }
        val sink = sessionSink ?: return
        val ptsUs = ptsFor(entry.stampNs)
        val first = !fileAudioLogged
        runCatching { sink.writeAudio(track, entry.bytes, ptsUs) }
            .onSuccess {
                audioSamples.incrementAndGet()
                if (first) {
                    fileAudioLogged = true
                    Timber.d("[Media][recorder][BLOCK_RECORDER_SAMPLE] track=audio first=%d", ptsUs)
                }
            }
            .onFailure { onWriteFailure(it) }
    }

    private fun writeVideo(entry: VideoSample) {
        val track = fileVideoTrack ?: return
        val sink = sessionSink ?: return
        val ptsUs = ptsFor(entry.stampNs)
        val first = !fileVideoLogged
        // Feeding format: Annex-B as-is by default, or the toAvcc fallback behind the single probe constant.
        val sample = if (feedAvcc) NalUtils.toAvcc(entry.frame.annexB) else entry.frame.annexB
        runCatching { sink.writeVideo(track, sample, ptsUs, entry.frame.isKeyFrame) }
            .onSuccess {
                videoSamples.incrementAndGet()
                if (first) {
                    fileVideoLogged = true
                    Timber.d(
                        "[Media][recorder][BLOCK_RECORDER_SAMPLE] track=video key=%b first=%d",
                        entry.frame.isKeyFrame, ptsUs,
                    )
                }
            }
            .onFailure { onWriteFailure(it) }
    }

    // A write failure (disk full surfaces here too) is a counted log + terminal file state, never a rethrow.
    private fun onWriteFailure(e: Throwable) {
        skipped.incrementAndGet()
        Timber.w("[Media][recorder][BLOCK_RECORDER_DROP] reason=write-error error=%s", e.javaClass.simpleName)
        closeFile(RecorderSelfSplit.REASON_WRITE_ERROR, ANCHOR_SPLIT, notifySelfSplit = true)
    }

    private fun skip(reason: String) {
        skipped.incrementAndGet()
        Timber.d("[Media][recorder][BLOCK_RECORDER_DROP] reason=%s", reason)
    }
    // END_BLOCK_RECORDER_SAMPLE

    // START_BLOCK_RECORDER_OPEN_FILE
    // File-start discipline (Pitfall 2 + D-01/D-02): the video track opens from the first key frame with
    // non-empty csd; the audio track opens ONLY from frames already queued at that moment; the per-file pts
    // baseline is the earliest stamped arrival among the two tracks' first samples.
    private fun openFile(frame: DecodableFrame, videoStampNs: Long): Boolean {
        val sink = sessionSink ?: return false
        // csd entries are always normalized to Annex-B before openVideoTrack (idempotent for Annex-B input).
        val normalizedCsd = frame.csd.map { NalUtils.toAnnexB(it) }
        val videoTrack = runCatching { sink.openVideoTrack(frame.codec.mime, normalizedCsd, frame.width, frame.height) }
            .getOrElse { e ->
                skipped.incrementAndGet()
                Timber.w("[Media][recorder][BLOCK_RECORDER_START] result=open-video-failed error=%s", e.javaClass.simpleName)
                return false
            }
        var audioTrack: Int? = null
        var audioStampNs = Long.MAX_VALUE
        if (fileAudioEnabled) {
            val firstAudio = audioQueue.peek()
            if (firstAudio != null) {
                audioTrack = runCatching {
                    sink.openAudioTrack(
                        AAC_MIME,
                        firstAudio.config.csd0.copyOf(),
                        firstAudio.config.sampleRate,
                        firstAudio.config.channels,
                    )
                }.getOrElse { e ->
                    Timber.w("[Media][recorder][BLOCK_RECORDER_START] result=open-audio-failed error=%s", e.javaClass.simpleName)
                    null
                }
                if (audioTrack != null) audioStampNs = firstAudio.stampNs
            }
        }
        fileVideoTrack = videoTrack
        fileAudioTrack = audioTrack
        fileStartNs = minOf(videoStampNs, audioStampNs)
        fileMime = frame.codec.mime
        fileWidth = frame.width
        fileHeight = frame.height
        fileCsd = normalizedCsd
        fileOpen = true
        fileVideoLogged = false
        fileAudioLogged = false
        Timber.i(
            "[Media][recorder][BLOCK_RECORDER_START] event=file-open mime=%s audio=%b size=%dx%d csd=%d",
            frame.codec.mime, audioTrack != null, frame.width, frame.height, frame.csd.size,
        )
        return true
    }
    // END_BLOCK_RECORDER_OPEN_FILE

    // Mirrors VideoDecoder.formatChanged: mime, frame size and csd content on a key frame. The incoming csd is
    // normalized to Annex-B first, matching what openFile stored in fileCsd.
    private fun identityChanged(frame: DecodableFrame): Boolean {
        if (frame.codec.mime != fileMime) return true
        if (frame.width > 0 && frame.height > 0 && (frame.width != fileWidth || frame.height != fileHeight)) return true
        val csd = frame.csd.map { NalUtils.toAnnexB(it) }
        if (csd.isEmpty() || fileCsd.isEmpty()) return false
        if (csd.size != fileCsd.size) return true
        for (i in csd.indices) {
            if (!csd[i].contentEquals(fileCsd[i])) return true
        }
        return false
    }

    // START_BLOCK_RECORDER_CLOSE_FILE
    private fun closeFile(reason: String, anchor: String, notifySelfSplit: Boolean = false) {
        if (!fileOpen) return
        fileOpen = false
        fileVideoTrack = null
        fileAudioTrack = null
        fileStartNs = 0L
        fileMime = null
        fileWidth = 0
        fileHeight = 0
        fileCsd = emptyList()
        fileVideoLogged = false
        fileAudioLogged = false
        lastCloseResult = null
        val sink = sessionSink ?: return
        sessionSink = null
        val result = runCatching { sink.close(reason) }
            .getOrElse { e -> MuxerCloseResult.StopFailed(e.javaClass.simpleName) }
        lastCloseResult = result
        when (result) {
            is MuxerCloseResult.Stopped -> filesClosed.incrementAndGet()
            is MuxerCloseResult.StopFailed -> {
                filesFailed.incrementAndGet()
                filesClosed.incrementAndGet()
            }
        }
        if (notifySelfSplit) {
            _selfSplits.tryEmit(RecorderSelfSplit(reason, result))
        }
        if (anchor == ANCHOR_STOP) {
            Timber.w(
                "[Media][recorder][BLOCK_RECORDER_STOP] reason=%s result=%s video=%d audio=%d",
                reason, result.javaClass.simpleName, videoSamples.get(), audioSamples.get(),
            )
        } else {
            Timber.w(
                "[Media][recorder][BLOCK_RECORDER_SPLIT] reason=%s result=%s video=%d audio=%d",
                reason, result.javaClass.simpleName, videoSamples.get(), audioSamples.get(),
            )
        }
    }
    // END_BLOCK_RECORDER_CLOSE_FILE

    private fun ptsFor(stampNs: Long): Long = maxOf(0L, (stampNs - fileStartNs) / 1000)

    private fun schedulePump() {
        if (drainScheduled) return
        drainScheduled = true
        poster.post {
            drainScheduled = false
            pump()
        }
    }

    // Copy-then-return queue entries: all sample bytes are recorder-owned deep copies made on the caller thread.
    private class VideoSample(val frame: DecodableFrame, val stampNs: Long)
    private class AudioSample(val config: AacConfig, val bytes: ByteArray, val stampNs: Long)

    // START_BLOCK_RECORDER_QUEUE
    // Bounded drop-oldest queue (AudioFrameQueue shape): the producer never blocks; overflow drops the oldest.
    private class SampleQueue<T : Any>(private val capacity: Int) {
        private val items = ArrayDeque<T>(capacity)
        private var droppedCount = 0L

        @Synchronized
        fun offer(item: T): Boolean {
            var droppedOne = false
            while (items.size >= capacity) {
                items.removeFirst()
                droppedCount += 1
                droppedOne = true
            }
            items.addLast(item)
            return droppedOne
        }

        @Synchronized
        fun poll(): T? = items.removeFirstOrNull()

        @Synchronized
        fun peek(): T? = items.firstOrNull()

        @Synchronized
        fun clear() {
            items.clear()
        }

        val dropped: Long
            @Synchronized get() = droppedCount
    }
    // END_BLOCK_RECORDER_QUEUE

    private companion object {
        const val THREAD_NAME = "media-recorder"
        const val AAC_MIME = "audio/mp4a-latm"
        const val QUEUE_CAPACITY = 96
        // HD 1080p MediaMuxer.stop()/moov flush on flash took >1 s on Mi 9; keep stop wait generous on io while
        // keeping teardown release() short.
        const val STOP_WAIT_MS = 10_000L
        const val RELEASE_WAIT_MS = 2_000L
        const val ANCHOR_SPLIT = "split"
        const val ANCHOR_STOP = "stop"
    }
}
