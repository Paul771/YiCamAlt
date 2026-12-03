// FILE: TalkbackAudioEngineTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify TalkbackAudioEngine lifecycle, ADTS wrapping, BUFFER_FLAG_CODEC_CONFIG skip,
//     idempotent stop/release, and deterministic resource cleanup on capture/encoder errors.
//   SCOPE: 4 JVM unit tests using fake TalkbackPoster, TalkbackCaptureSession, and TalkbackEncoderSession.
//   DEPENDS: M-MEDIA-AUDIO (TalkbackAudioEngine), M-STREAM-CORE (TalkbackCodec)
//   LINKS: M-MEDIA-AUDIO, V-M-MEDIA-AUDIO
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.media.MediaCodec
import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue

// START_MODULE_MAP
//   FakeTalkbackPoster - manual/immediate task queue fake for media-talkback HandlerThread.
//   FakeCaptureSession - scripted PCM chunk producer with stop/release counters.
//   FakeEncoderSession - scripted AAC frame/config-buffer emitter with stop/release counters.
//   TalkbackAudioEngineTest - 4 unit tests + RedactionScanner log hygiene check.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-02 Task 1: created TalkbackAudioEngineTest.
// END_CHANGE_SUMMARY

class TalkbackAudioEngineTest {

    private val recorder = TraceRecorder()
    private val scanner = RedactionScanner()

    @BeforeEach
    fun setUp() {
        recorder.plant()
    }

    @AfterEach
    fun tearDown() {
        scanner.assertClean(recorder.bufferText())
        recorder.unplant()
        recorder.reset()
    }

    private class FakeTalkbackPoster : TalkbackPoster {
        val queue = ConcurrentLinkedQueue<() -> Unit>()
        var postedCount = 0
        var quitCalled = false
        var closed = false

        override fun post(block: () -> Unit): Boolean {
            if (closed) return false
            postedCount++
            queue.add(block)
            return true
        }

        override fun isCurrentThread(): Boolean = true

        override fun quit() {
            quitCalled = true
            closed = true
        }

        fun drainAll() {
            while (true) {
                val task = queue.poll() ?: break
                task()
            }
        }
    }

    private class FakeCaptureSession(
        private val maxReads: Int = 3,
        private val throwOnStart: Boolean = false,
        private val readResultOverride: Int? = null,
    ) : TalkbackCaptureSession {
        var startCalls = 0
        var stopCalls = 0
        var releaseCalls = 0
        private var reads = 0

        override fun start() {
            startCalls++
            if (throwOnStart) throw IllegalStateException("mic busy")
        }

        override fun read(buf: ByteArray, size: Int): Int {
            readResultOverride?.let { return it }
            if (reads >= maxReads) return -1
            reads++
            buf.fill(0x11, 0, size)
            return size
        }

        override fun stop() {
            stopCalls++
        }

        override fun release() {
            releaseCalls++
        }
    }

    private class FakeEncoderSession(
        private val emitConfigFirst: Boolean = false,
        private val throwOnStart: Boolean = false,
    ) : TalkbackEncoderSession {
        var startCalls = 0
        var stopCalls = 0
        var releaseCalls = 0
        var encodeCalls = 0

        override fun start() {
            startCalls++
            if (throwOnStart) throw IllegalStateException("encoder unavailable")
        }

        override fun encode(
            pcm: ByteArray,
            size: Int,
            ptsUs: Long,
            onFrame: (rawAac: ByteArray, isConfig: Boolean, ptsUs: Long) -> Unit,
        ) {
            encodeCalls++
            if (emitConfigFirst && encodeCalls == 1) {
                onFrame(byteArrayOf(0x14, 0x08), true, 0L)
            }
            onFrame(byteArrayOf(0x21, 0x10, 0x04, 0x60), false, ptsUs)
        }

        override fun stop() {
            stopCalls++
        }

        override fun release() {
            releaseCalls++
        }
    }

    @Test
    fun `start captures PCM and emits ADTS frames with monotonic timestamps`() {
        val poster = FakeTalkbackPoster()
        val capture = FakeCaptureSession(maxReads = 3)
        val encoder = FakeEncoderSession()
        val emitted = mutableListOf<Pair<ByteArray, Int>>()
        lateinit var engine: TalkbackAudioEngine
        engine = TalkbackAudioEngine(
            onAdtsFrame = { frame, ts ->
                emitted += frame to ts
                if (emitted.size >= 3) engine.stop()
            },
            posterFactory = { poster },
            captureFactory = { capture },
            encoderFactory = { encoder },
        )

        engine.start()
        assertTrue(poster.postedCount >= 1)
        poster.drainAll()

        assertEquals(1, capture.startCalls)
        assertEquals(1, encoder.startCalls)
        assertEquals(3, emitted.size)
        for ((index, pair) in emitted.withIndex()) {
            val (adts, ts) = pair
            // 7-byte ADTS header + 4-byte raw AAC payload
            assertEquals(11, adts.size)
            assertEquals(0xFF.toByte(), adts[0])
            assertEquals(0xF1.toByte(), adts[1])
            if (index > 0) {
                assertTrue(ts > emitted[index - 1].second, "timestamp must increase monotonically")
            }
        }
        assertTrue(capture.stopCalls >= 1)
        assertTrue(capture.releaseCalls >= 1)
        assertTrue(encoder.stopCalls >= 1)
        assertTrue(encoder.releaseCalls >= 1)
        assertEquals(TalkbackEngineState.Idle, engine.state.value)
        assertTrue(recorder.bufferText().contains("[Media][talkback][BLOCK_TALKBACK_START]"))
    }

    @Test
    fun `BUFFER_FLAG_CODEC_CONFIG buffers are skipped and never emitted`() {
        val poster = FakeTalkbackPoster()
        val capture = FakeCaptureSession(maxReads = 1)
        val encoder = FakeEncoderSession(emitConfigFirst = true)
        val emitted = mutableListOf<ByteArray>()
        lateinit var engine: TalkbackAudioEngine
        engine = TalkbackAudioEngine(
            onAdtsFrame = { frame, _ ->
                emitted += frame
                engine.stop()
            },
            posterFactory = { poster },
            captureFactory = { capture },
            encoderFactory = { encoder },
        )

        engine.start()
        poster.drainAll()

        assertEquals(1, emitted.size)
        // Must be the 4-byte audio access unit + 7-byte ADTS header, not the 2-byte csd-0 config
        assertEquals(11, emitted[0].size)
        assertEquals(0x21.toByte(), emitted[0][7])
    }

    @Test
    fun `stop is idempotent, prevents further emissions, and release quits poster`() {
        val poster = FakeTalkbackPoster()
        val capture = FakeCaptureSession(maxReads = 10)
        val encoder = FakeEncoderSession()
        val emitted = mutableListOf<ByteArray>()
        lateinit var engine: TalkbackAudioEngine
        engine = TalkbackAudioEngine(
            onAdtsFrame = { frame, _ ->
                emitted += frame
                if (emitted.size == 2) {
                    engine.stop()
                    engine.stop() // idempotent second call
                }
            },
            posterFactory = { poster },
            captureFactory = { capture },
            encoderFactory = { encoder },
        )

        engine.start()
        poster.drainAll()

        assertEquals(2, emitted.size)
        assertEquals(1, capture.releaseCalls)
        assertEquals(1, encoder.releaseCalls)
        assertFalse(poster.quitCalled)

        engine.release()
        engine.release() // idempotent
        assertTrue(poster.quitCalled)
        assertEquals(1, capture.releaseCalls)
        assertEquals(1, encoder.releaseCalls)
        assertEquals(TalkbackEngineState.Idle, engine.state.value)
    }

    @Test
    fun `init or read failure transitions to Failed and releases capture and encoder`() {
        // Case 1: encoder start fails after capture start succeeded -> capture must still be released
        val poster1 = FakeTalkbackPoster()
        val capture1 = FakeCaptureSession()
        val encoder1 = FakeEncoderSession(throwOnStart = true)
        val engine1 = TalkbackAudioEngine(
            onAdtsFrame = { _, _ -> },
            posterFactory = { poster1 },
            captureFactory = { capture1 },
            encoderFactory = { encoder1 },
        )

        engine1.start()
        poster1.drainAll()

        assertTrue(engine1.state.value is TalkbackEngineState.Failed)
        assertEquals(1, capture1.stopCalls)
        assertEquals(1, capture1.releaseCalls)
        assertEquals(1, encoder1.stopCalls)
        assertEquals(1, encoder1.releaseCalls)

        // Case 2: capture read returns error -> transitions to Failed and releases resources
        val poster2 = FakeTalkbackPoster()
        val capture2 = FakeCaptureSession(readResultOverride = -3)
        val encoder2 = FakeEncoderSession()
        val engine2 = TalkbackAudioEngine(
            onAdtsFrame = { _, _ -> },
            posterFactory = { poster2 },
            captureFactory = { capture2 },
            encoderFactory = { encoder2 },
        )

        engine2.start()
        poster2.drainAll()

        assertTrue(engine2.state.value is TalkbackEngineState.Failed)
        assertEquals(1, capture2.releaseCalls)
        assertEquals(1, encoder2.releaseCalls)
        assertTrue(recorder.bufferText().contains("[Media][talkback][BLOCK_TALKBACK_FAIL]"))
    }
}
