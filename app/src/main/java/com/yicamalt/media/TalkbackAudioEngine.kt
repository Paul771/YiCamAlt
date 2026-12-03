// FILE: TalkbackAudioEngine.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Capture 16 kHz mono PCM_16BIT microphone audio via AudioRecord and encode AAC-LC 32 kbps ADTS frames
//     on a dedicated HandlerThread("media-talkback") for half-duplex talk-back.
//   SCOPE: TalkbackEngineState, TalkbackPoster / HandlerTalkbackPoster, TalkbackCaptureSession /
//     AndroidTalkbackCaptureSession, TalkbackEncoderSession / AndroidTalkbackEncoderSession, TalkbackAudioEngine.
//   THREADS: ThreadingAddendum binding — HandlerThread("media-talkback") exclusively owns AudioRecord and MediaCodec
//     lifecycle (start/read/encode/stop/release). @Volatile active and released flags coordinate off-thread stop/release
//     without blocking P2P reader or media-decoder/media-audio threads.
//   DEPENDS: M-STREAM-CORE (TalkbackCodec), android.media.AudioRecord, android.media.MediaCodec, android.os.HandlerThread
//   LINKS: M-MEDIA-AUDIO, V-M-MEDIA-AUDIO, M-STREAM-CORE
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.yicamalt.stream.TalkbackCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// START_MODULE_MAP
//   TalkbackEngineState - Idle | Active | Failed(reason).
//   TalkbackPoster - serial worker seam for media-talkback HandlerThread.
//   HandlerTalkbackPoster - production TalkbackPoster owning HandlerThread("media-talkback").
//   TalkbackCaptureSession - PCM capture seam for JVM tests.
//   AndroidTalkbackCaptureSession - production AudioRecord (16 kHz mono PCM_16BIT) capture session.
//   TalkbackEncoderSession - AAC-LC encoder seam for JVM tests.
//   AndroidTalkbackEncoderSession - production MediaCodec (audio/mp4a-latm, AAC-LC 32 kbps) encoder session.
//   TalkbackAudioEngine - start/stop/release engine emitting 7-byte ADTS-wrapped frames on media-talkback thread.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-02 Task 1: created TalkbackAudioEngine on media-talkback HandlerThread.
//     INVARIANT: zero audio bytes or camera identifiers logged; AudioRecord and MediaCodec are always released
//     via runCatching on stop or error so the microphone privacy indicator never stays active.
// END_CHANGE_SUMMARY

sealed interface TalkbackEngineState {
    object Idle : TalkbackEngineState
    object Active : TalkbackEngineState
    data class Failed(val reason: String) : TalkbackEngineState
}

interface TalkbackPoster {
    fun post(block: () -> Unit): Boolean
    fun isCurrentThread(): Boolean = false
    fun quit()
}

class HandlerTalkbackPoster : TalkbackPoster {
    private val lock = Any()
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var closed = false

    override fun post(block: () -> Unit): Boolean {
        val h = synchronized(lock) {
            if (closed) return false
            handler ?: HandlerThread("media-talkback").let { t ->
                t.start()
                thread = t
                Handler(t.looper).also { handler = it }
            }
        }
        return h.post(block)
    }

    override fun isCurrentThread(): Boolean = synchronized(lock) {
        val t = thread ?: return false
        Looper.myLooper() == t.looper
    }

    override fun quit() {
        val t: HandlerThread?
        synchronized(lock) {
            if (closed) return
            closed = true
            t = thread
            thread = null
            handler = null
        }
        runCatching { t?.quitSafely() }
    }
}

interface TalkbackCaptureSession {
    fun start()
    fun read(buf: ByteArray, size: Int): Int
    fun stop()
    fun release()
}

class AndroidTalkbackCaptureSession : TalkbackCaptureSession {
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun start() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val bufBytes = maxOf(minBuf, 4096)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufBytes,
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            throw IllegalStateException("AudioRecord uninitialized")
        }
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
            throw IllegalStateException("AudioRecord not recording")
        }
        record = rec
    }

    override fun read(buf: ByteArray, size: Int): Int {
        val rec = record ?: return -1
        return rec.read(buf, 0, size)
    }

    override fun stop() {
        runCatching { record?.stop() }
    }

    override fun release() {
        val rec = record ?: return
        record = null
        runCatching { rec.release() }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}

interface TalkbackEncoderSession {
    fun start()
    fun encode(
        pcm: ByteArray,
        size: Int,
        ptsUs: Long,
        onFrame: (rawAac: ByteArray, isConfig: Boolean, ptsUs: Long) -> Unit,
    )
    fun stop()
    fun release()
}

class AndroidTalkbackEncoderSession : TalkbackEncoderSession {
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()

    override fun start() {
        val format = MediaFormat.createAudioFormat(MIME_AAC, SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE_BPS)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
        }
        val c = MediaCodec.createEncoderByType(MIME_AAC)
        try {
            c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
        } catch (e: Exception) {
            runCatching { c.release() }
            throw e
        }
    }

    override fun encode(
        pcm: ByteArray,
        size: Int,
        ptsUs: Long,
        onFrame: (rawAac: ByteArray, isConfig: Boolean, ptsUs: Long) -> Unit,
    ) {
        val c = codec ?: return
        val inIdx = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (inIdx >= 0) {
            val inBuf = c.getInputBuffer(inIdx)
            if (inBuf != null) {
                inBuf.clear()
                val toCopy = minOf(size, inBuf.remaining())
                inBuf.put(pcm, 0, toCopy)
                c.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
            } else {
                c.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
            }
        }
        while (true) {
            val outIdx = c.dequeueOutputBuffer(info, 0L)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> continue
                outIdx >= 0 -> {
                    if (info.size > 0) {
                        val outBuf = c.getOutputBuffer(outIdx)
                        if (outBuf != null) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val raw = ByteArray(info.size)
                            outBuf.get(raw)
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            onFrame(raw, isConfig, info.presentationTimeUs)
                        }
                    }
                    c.releaseOutputBuffer(outIdx, false)
                }
                else -> break
            }
        }
    }

    override fun stop() {
        runCatching { codec?.stop() }
    }

    override fun release() {
        val c = codec ?: return
        codec = null
        runCatching { c.release() }
    }

    private companion object {
        const val MIME_AAC = "audio/mp4a-latm"
        const val SAMPLE_RATE = 16_000
        const val BITRATE_BPS = 32_000
        const val INPUT_TIMEOUT_US = 10_000L
    }
}

class TalkbackAudioEngine(
    private val onAdtsFrame: (adtsFrame: ByteArray, timestampMs: Int) -> Unit,
    private val posterFactory: () -> TalkbackPoster = { HandlerTalkbackPoster() },
    private val captureFactory: () -> TalkbackCaptureSession = { AndroidTalkbackCaptureSession() },
    private val encoderFactory: () -> TalkbackEncoderSession = { AndroidTalkbackEncoderSession() },
) {
    private val _state = MutableStateFlow<TalkbackEngineState>(TalkbackEngineState.Idle)
    val state: StateFlow<TalkbackEngineState> = _state.asStateFlow()

    private val lock = Any()
    private var poster: TalkbackPoster? = null
    private var captureSession: TalkbackCaptureSession? = null
    private var encoderSession: TalkbackEncoderSession? = null
    @Volatile private var active = false
    @Volatile private var released = false

    // START_CONTRACT: start
    //   PURPOSE: Idempotently start 16 kHz mono PCM capture and AAC-LC encoding on the media-talkback thread.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: lazily creates TalkbackPoster, starts capture + encoder on worker, emits ADTS frames.
    //   LINKS: M-MEDIA-AUDIO, M-STREAM-CORE
    // END_CONTRACT: start
    fun start() {
        // START_BLOCK_TALKBACK_START
        val p: TalkbackPoster
        synchronized(lock) {
            if (released || active) return
            active = true
            p = poster ?: posterFactory().also { poster = it }
        }
        val posted = p.post { runCaptureLoop() }
        if (!posted) {
            synchronized(lock) { active = false }
            if (!released) {
                _state.value = TalkbackEngineState.Failed("poster-closed")
                Timber.w("[Media][talkback][BLOCK_TALKBACK_FAIL] reason=poster-closed framesOut=0")
            }
        }
        // END_BLOCK_TALKBACK_START
    }

    // START_CONTRACT: stop
    //   PURPOSE: Idempotently stop capture/encoding and release AudioRecord + MediaCodec on media-talkback thread.
    //   INPUTS: none
    //   OUTPUTS: { Unit - waits up to 500 ms for off-thread cleanup }
    //   SIDE_EFFECTS: clears active flag, stops and releases capture/encoder, resets Active state to Idle.
    //   LINKS: M-MEDIA-AUDIO
    // END_CONTRACT: stop
    fun stop() {
        // START_BLOCK_TALKBACK_STOP
        val p: TalkbackPoster?
        synchronized(lock) {
            active = false
            p = poster
        }
        if (p != null) {
            if (p.isCurrentThread()) {
                cleanupSessions()
            } else {
                val latch = CountDownLatch(1)
                val posted = p.post {
                    try {
                        cleanupSessions()
                    } finally {
                        latch.countDown()
                    }
                }
                if (posted) {
                    latch.await(STOP_WAIT_MS, TimeUnit.MILLISECONDS)
                } else {
                    cleanupSessions()
                }
            }
        } else {
            cleanupSessions()
        }
        if (_state.value is TalkbackEngineState.Active) {
            _state.value = TalkbackEngineState.Idle
        }
        // END_BLOCK_TALKBACK_STOP
    }

    // START_CONTRACT: release
    //   PURPOSE: Stop talk-back capture/encoding and quit the media-talkback HandlerThread (idempotent).
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: invokes stop() and quits TalkbackPoster.
    //   LINKS: M-MEDIA-AUDIO
    // END_CONTRACT: release
    fun release() {
        // START_BLOCK_TALKBACK_RELEASE
        val p: TalkbackPoster?
        synchronized(lock) {
            if (released) return
            released = true
            p = poster
        }
        stop()
        p?.quit()
        synchronized(lock) { poster = null }
        // END_BLOCK_TALKBACK_RELEASE
    }

    private fun runCaptureLoop() {
        // START_BLOCK_TALKBACK_LOOP
        if (!active || released) return
        var framesOut = 0
        var totalSamples = 0L
        val pcmBuf = ByteArray(CHUNK_BYTES)
        try {
            val capture = captureFactory()
            val encoder = encoderFactory()
            synchronized(lock) {
                captureSession = capture
                encoderSession = encoder
            }
            capture.start()
            encoder.start()
            if (!active || released) return
            _state.value = TalkbackEngineState.Active
            Timber.i("[Media][talkback][BLOCK_TALKBACK_START] rate=%d bitrate=%d", SAMPLE_RATE, BITRATE_BPS)
            while (active && !released) {
                val read = capture.read(pcmBuf, CHUNK_BYTES)
                if (read < 0) {
                    if (!active || released) break
                    throw IllegalStateException("capture-read-$read")
                }
                if (read == 0) continue
                val ptsUs = totalSamples * 1_000_000L / SAMPLE_RATE
                totalSamples += read / 2
                encoder.encode(pcmBuf, read, ptsUs) { rawAac, isConfig, outPtsUs ->
                    if (isConfig || !active || released) return@encode
                    val adts = TalkbackCodec.wrapAdts(rawAac)
                    val tsMs = (outPtsUs / 1_000L).toInt()
                    framesOut++
                    onAdtsFrame(adts, tsMs)
                }
            }
        } catch (e: Exception) {
            if (active && !released) {
                val reason = e.javaClass.simpleName
                _state.value = TalkbackEngineState.Failed(reason)
                Timber.w("[Media][talkback][BLOCK_TALKBACK_FAIL] reason=%s framesOut=%d", reason, framesOut)
            }
        } finally {
            synchronized(lock) { active = false }
            cleanupSessions()
            if (_state.value is TalkbackEngineState.Active) {
                _state.value = TalkbackEngineState.Idle
            }
            Timber.i(
                "[Media][talkback][BLOCK_TALKBACK_STOP] framesOut=%d state=%s",
                framesOut,
                _state.value.javaClass.simpleName,
            )
        }
        // END_BLOCK_TALKBACK_LOOP
    }

    private fun cleanupSessions() {
        val capture: TalkbackCaptureSession?
        val encoder: TalkbackEncoderSession?
        synchronized(lock) {
            capture = captureSession
            encoder = encoderSession
            captureSession = null
            encoderSession = null
        }
        runCatching { capture?.stop() }
        runCatching { capture?.release() }
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
    }

    private companion object {
        const val SAMPLE_RATE = 16_000
        const val BITRATE_BPS = 32_000
        const val CHUNK_BYTES = 2048
        const val STOP_WAIT_MS = 500L
    }
}
