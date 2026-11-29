// FILE: Mp4RecorderTest.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Executable contract for the recording engine (REC-02, Pitfall 1): tap -> recorder -> MuxerSink seam
//     on one shared clock with per-file re-baseline, never-blocking emitter, guarded stop, one file per generation.
//   SCOPE: end-to-end tap wiring and track-open ordering, cross-track arrival offset, video-only file with late
//     audio dropped, queue-overflow never-blocks, tap passivity; REC-02: split re-baseline, identity self-split,
//     concurrent stop+release idempotence, stop-crash tolerance.
//   DEPENDS: M-MEDIA-RECORD (Mp4Recorder, MuxerSink, RecordingTap), M-STREAM-CORE (DecodableFrame, AacConfig)
//   LINKS: V-M-MEDIA-RECORD
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.media

import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.AacFrameSink
import com.yicamalt.stream.DecodableFrame
import com.yicamalt.stream.DecodableFrameSink
import com.yicamalt.stream.VideoCodec
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// START_MODULE_MAP
//   TestMuxerSink - fake MuxerSink recording every seam call as ordered Event values; close result scriptable.
//   TestPoster - RecorderPoster seam with one background JDK thread (FIFO); occupy blocks the worker on a latch,
//     awaitIdle gives determinism (FIFO: when the no-op completes, every earlier task completed).
//   frame(...) - synthetic H.264 DecodableFrame (SPS+PPS+IDR / P slice, Annex-B, csd attached).
//   Mp4RecorderTest - recorder engine scenarios; all android.media classes stay behind the MuxerSink seam.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 08-01 Task 2 (REC-02): split re-baseline, identity self-split, concurrent
//     stop+release idempotence, stop-crash tolerance scenarios.
//   PREVIOUS: v0.1.0 - GSD plan 08-01 Task 1: end-to-end shared clock, video-only file, never-blocks emitter,
//     tap passivity.
// END_CHANGE_SUMMARY

class Mp4RecorderTest {

    // START_BLOCK_TEST_MUXER_SINK
    private class TestMuxerSink : MuxerSink {
        sealed interface Event {
            data class VideoOpen(val mime: String, val csd: List<ByteArray>, val width: Int, val height: Int) : Event
            data class AudioOpen(val mime: String, val csd0: ByteArray, val sampleRate: Int, val channels: Int) : Event
            data class VideoWrite(val track: Int, val sample: ByteArray, val ptsUs: Long, val keyFrame: Boolean) : Event
            data class AudioWrite(val track: Int, val sample: ByteArray, val ptsUs: Long) : Event
            data class Close(val why: String) : Event
        }

        val events = mutableListOf<Event>()
        var closeResult: MuxerCloseResult = MuxerCloseResult.Stopped

        override fun openVideoTrack(mime: String, csd: List<ByteArray>, width: Int, height: Int): Int {
            events += Event.VideoOpen(mime, csd, width, height)
            return 0
        }

        override fun openAudioTrack(mime: String, csd0: ByteArray, sampleRate: Int, channels: Int): Int {
            events += Event.AudioOpen(mime, csd0, sampleRate, channels)
            return 1
        }

        override fun writeVideo(track: Int, sample: ByteArray, ptsUs: Long, keyFrame: Boolean) {
            events += Event.VideoWrite(track, sample, ptsUs, keyFrame)
        }

        override fun writeAudio(track: Int, sample: ByteArray, ptsUs: Long) {
            events += Event.AudioWrite(track, sample, ptsUs)
        }

        override fun close(why: String): MuxerCloseResult {
            events += Event.Close(why)
            return closeResult
        }

        val closes: List<Event.Close> get() = events.filterIsInstance<Event.Close>()
        val videoOpens: List<Event.VideoOpen> get() = events.filterIsInstance<Event.VideoOpen>()
        val audioOpens: List<Event.AudioOpen> get() = events.filterIsInstance<Event.AudioOpen>()
        val videoWrites: List<Event.VideoWrite> get() = events.filterIsInstance<Event.VideoWrite>()
        val audioWrites: List<Event.AudioWrite> get() = events.filterIsInstance<Event.AudioWrite>()
    }
    // END_BLOCK_TEST_MUXER_SINK

    // START_BLOCK_TEST_POSTER
    // Worker seam for JVM tests: one background JDK thread, FIFO, posts never block the caller.
    private class TestPoster : RecorderPoster {
        private val tasks = LinkedBlockingQueue<Runnable>()
        @Volatile private var stopped = false
        private val worker = Thread {
            while (!stopped) {
                val task = tasks.poll(20, TimeUnit.MILLISECONDS) ?: continue
                runCatching { task.run() }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun post(task: () -> Unit): Boolean {
            if (stopped) return false
            tasks.put(Runnable { task() })
            return true
        }

        override fun quit() {
            stopped = true
            worker.interrupt()
            worker.join(1000)
        }

        // Determinism helper: when the no-op completes, every earlier task has completed (FIFO order).
        fun awaitIdle() {
            val latch = CountDownLatch(1)
            if (!post { latch.countDown() }) throw IllegalStateException("poster stopped")
            if (!latch.await(5, TimeUnit.SECONDS)) throw IllegalStateException("worker stuck")
        }
    }
    // END_BLOCK_TEST_POSTER

    private class CollectingSink : DecodableFrameSink {
        val frames = mutableListOf<DecodableFrame>()
        override fun onFrame(frame: DecodableFrame) { frames += frame }
        override fun onUnsupportedCodec(codecId: Int) {}
    }

    private class CollectingAudio : AacFrameSink {
        val frames = mutableListOf<Pair<AacConfig, ByteArray>>()
        override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) { frames += config to frame }
    }

    // Synthetic Annex-B units (FramePipelineTest / LiveFakes builder shapes, copied locally).
    private val sc4 = byteArrayOf(0, 0, 0, 1)

    private fun nal(vararg header: Int, size: Int): ByteArray =
        ByteArray(size) { i -> if (i < header.size) header[i].toByte() else (0x21 + i % 90).toByte() }

    private val sps = nal(0x67, 0x4D, 0x00, 0x28, size = 20)
    private val pps = nal(0x68, 0xCE, 0x3C, 0x80, size = 4)
    private val idr = nal(0x65, 0x88, 0x84, size = 60)
    private val pSlice = nal(0x41, 0x9A, size = 30)

    private fun annexB(vararg nals: ByteArray) = nals.fold(ByteArray(0)) { acc, n -> acc + sc4 + n }

    private val i264AnnexB = annexB(sps, pps, idr)
    private val p264AnnexB = annexB(pSlice)
    private val csd264 = listOf(sc4 + sps, sc4 + pps)

    private val aacCsd0 = byteArrayOf(0x12, 0x08)
    private val aacConfig = AacConfig(objectType = 2, sampleRate = 16000, channels = 1, csd0 = aacCsd0)
    private val aacPayload = ByteArray(32) { (it * 3 + 1).toByte() }

    private fun frame(
        key: Boolean,
        width: Int = 1280,
        height: Int = 720,
        csd: List<ByteArray> = csd264,
        payload: ByteArray = if (key) i264AnnexB else p264AnnexB,
    ) = DecodableFrame(VideoCodec.H264, key, payload, csd, ptsUs = 0, width = width, height = height)

    private var nowNs = 0L
    private val poster = TestPoster()
    private val sink = TestMuxerSink()
    private val recorder = Mp4Recorder(nanoTime = { nowNs }, poster = poster)
    private val innerVideo = CollectingSink()
    private val innerAudio = CollectingAudio()
    private val videoTap = RecordingVideoTap(innerVideo, recorder)
    private val audioTap = RecordingAudioTap(innerAudio, recorder)

    @AfterEach
    fun tearDown() {
        recorder.release()
        poster.quit()
    }

    @Test
    fun `end to end tap to muxer seam stamps on one shared clock and re-baselines per file`() {
        recorder.start(sink, audioEnabled = true)
        poster.awaitIdle()

        // Deterministic file-open: hold the worker while every sample is queued, so the pump sees the audio
        // frames already queued at the moment the video track opens (the D-01/D-02 decision input).
        val release = CountDownLatch(1)
        poster.post { release.await(10, TimeUnit.SECONDS) }

        nowNs = 100_000_000L // first video I-frame at T = 100 ms
        videoTap.onFrame(frame(key = true))
        nowNs = 150_000_000L
        videoTap.onFrame(frame(key = false))
        nowNs = 200_000_000L
        videoTap.onFrame(frame(key = false))
        nowNs = 400_000_000L // first AAC frame at T = 400 ms: true arrival gap after the video start is 300 ms
        audioTap.onAacFrame(aacConfig, aacPayload, ptsUs = 7L)

        assertEquals(3, innerVideo.frames.size)
        assertEquals(1, innerAudio.frames.size)

        release.countDown()
        poster.awaitIdle()

        val stop = recorder.stop()
        assertTrue(stop is RecorderStopResult.Closed)
        assertTrue((stop as RecorderStopResult.Closed).close is MuxerCloseResult.Stopped)

        // Track-open ordering: video csd opens the track (before any write), audio track only from pre-queued frames.
        val videoOpen = sink.videoOpens.single()
        assertEquals("video/avc", videoOpen.mime)
        assertEquals(2, videoOpen.csd.size)
        assertArrayEquals(csd264[0], videoOpen.csd[0])
        assertArrayEquals(csd264[1], videoOpen.csd[1])
        assertEquals(1280, videoOpen.width)
        assertEquals(720, videoOpen.height)

        val audioOpen = sink.audioOpens.single()
        assertEquals("audio/mp4a-latm", audioOpen.mime)
        assertArrayEquals(aacCsd0, audioOpen.csd0)
        assertEquals(16000, audioOpen.sampleRate)
        assertEquals(1, audioOpen.channels)

        // Shared-clock stamping: per-file baseline 0 on the first written sample; the first audio sample's pts
        // equals the true arrival gap (one shared time base per file, NOT 0 on both tracks); monotonic per track.
        val vw = sink.videoWrites
        assertEquals(listOf(0L, 50_000L, 100_000L), vw.map { it.ptsUs })
        assertEquals(listOf(true, false, false), vw.map { it.keyFrame })
        val aw = sink.audioWrites
        assertEquals(1, aw.size)
        assertEquals(300_000L, aw[0].ptsUs)

        // Event order: tracks open before any write; one close with the stop reason.
        assertEquals(0, sink.events.indexOf(sink.videoOpens[0]))
        assertTrue(sink.events.indexOf(sink.audioOpens[0]) < sink.events.indexOf(sink.videoWrites[0]))
        assertEquals(1, sink.closes.size)
        assertEquals("stop", sink.closes[0].why)

        val stats = recorder.stats()
        assertEquals(3, stats.videoSamples)
        assertEquals(1, stats.audioSamples)
        assertEquals(1, stats.filesClosed)
        assertEquals(0, stats.filesFailed)
    }

    @Test
    fun `file opens video only when no audio was queued and late audio is counted dropped`() {
        recorder.start(sink, audioEnabled = true)
        poster.awaitIdle()

        // Open the file deterministically with an EMPTY audio queue, then push audio after the muxer start
        // decision has been made (D-02): the file stays video-only, the late frame is a counted drop.
        val release = CountDownLatch(1)
        poster.post { release.await(10, TimeUnit.SECONDS) }
        nowNs = 100_000_000L
        videoTap.onFrame(frame(key = true))
        release.countDown()
        poster.awaitIdle()

        nowNs = 500_000_000L // audio arrives AFTER the file's muxer start decision (D-02)
        audioTap.onAacFrame(aacConfig, aacPayload, ptsUs = 1L)

        val stop = recorder.stop()
        assertTrue(stop is RecorderStopResult.Closed)

        assertTrue(sink.audioOpens.isEmpty())
        assertEquals(1, sink.videoWrites.size)
        assertEquals(0, sink.audioWrites.size)
        assertTrue(recorder.stats().dropped >= 1)
        assertEquals(0, recorder.stats().audioSamples)
    }

    @Test
    fun `emitter never blocks when the queue is full and the consumer is blocked on a latch`() {
        val occupied = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Occupy the worker so nothing is consumed: the bounded queue must absorb everything on its own.
        poster.post {
            occupied.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        assertTrue(occupied.await(5, TimeUnit.SECONDS))

        recorder.start(sink, audioEnabled = false)
        val startedAt = System.nanoTime()
        repeat(96 + 16) { videoTap.onFrame(frame(key = false)) }
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertTrue(elapsedMs < 5_000, "emitter blocked for ${elapsedMs}ms")
        assertTrue(recorder.stats().dropped > 0, "expected queue-overflow drops")

        release.countDown()
        poster.awaitIdle()
        // P-frames only: no file was ever opened, so nothing was written.
        assertEquals(0, recorder.stats().videoSamples)
        assertEquals(0, sink.videoWrites.size)
    }

    @Test
    fun `taps forward unconditionally and feed the recorder only while active`() {
        // Recorder inactive: forwarding only, nothing enqueued.
        videoTap.onFrame(frame(key = true))
        audioTap.onAacFrame(aacConfig, aacPayload, ptsUs = 1L)
        assertEquals(1, innerVideo.frames.size)
        assertEquals(1, innerAudio.frames.size)
        assertEquals(0, recorder.stats().videoSamples)
        assertNotNull(audioTap.audioSeenAtMs)

        recorder.start(sink, audioEnabled = true)
        poster.awaitIdle()

        // Deterministic: queue video + audio while the worker is held, so the file opens with both tracks.
        val release = CountDownLatch(1)
        poster.post { release.await(10, TimeUnit.SECONDS) }
        nowNs = 100_000_000L
        videoTap.onFrame(frame(key = true))
        audioTap.onAacFrame(aacConfig, aacPayload, ptsUs = 2L)
        release.countDown()
        poster.awaitIdle()

        val stop = recorder.stop()
        assertTrue(stop is RecorderStopResult.Closed)
        assertTrue(recorder.stats().videoSamples >= 1)
        assertTrue(recorder.stats().audioSamples >= 1)
    }

    // START_BLOCK_REC02_TESTS
    // Deterministic helper: hold the worker while samples are queued, then let one pump see them in push order.
    private fun withWorkerBlocked(push: () -> Unit) {
        val release = CountDownLatch(1)
        poster.post { release.await(10, TimeUnit.SECONDS) }
        push()
        release.countDown()
        poster.awaitIdle()
    }

    @Test
    fun `split mid stream closes the file once and the next file re-baselines on its first key frame`() {
        recorder.start(sink, audioEnabled = false)
        poster.awaitIdle()
        withWorkerBlocked {
            nowNs = 100_000_000L
            videoTap.onFrame(frame(key = true))
            nowNs = 150_000_000L
            videoTap.onFrame(frame(key = false))
        }

        // REC-02: split closes the open file exactly once; the coordinator supplies the NEXT file's sink with a
        // follow-up start() (the same fake instance here - one MuxerSink per file is a production-sink contract).
        recorder.split("manual")
        recorder.start(sink, audioEnabled = false)
        poster.awaitIdle()
        withWorkerBlocked {
            nowNs = 300_000_000L
            videoTap.onFrame(frame(key = true))
            nowNs = 350_000_000L
            videoTap.onFrame(frame(key = false))
        }

        val stop = recorder.stop()
        assertTrue(stop is RecorderStopResult.Closed)

        assertEquals(2, sink.closes.size)
        assertEquals("manual", sink.closes[0].why)
        assertEquals("stop", sink.closes[1].why)

        val vw = sink.videoWrites
        assertEquals(4, vw.size)
        assertEquals(0L, vw[0].ptsUs) // first file baseline
        assertEquals(50_000L, vw[1].ptsUs)
        assertTrue(vw[2].keyFrame)
        assertEquals(0L, vw[2].ptsUs) // second file's first written sample is the key frame re-baselined to 0
        assertEquals(50_000L, vw[3].ptsUs)
        assertEquals(1, recorder.stats().splits)
        assertEquals(2, recorder.stats().filesClosed)
    }

    @Test
    fun `identity change closes the file before the new format is written`() = runBlocking {
        val selfSplits = mutableListOf<RecorderSelfSplit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { recorder.selfSplits.collect { selfSplits += it } }
        recorder.start(sink, audioEnabled = false)
        poster.awaitIdle()
        withWorkerBlocked {
            nowNs = 100_000_000L
            videoTap.onFrame(frame(key = true))
            nowNs = 150_000_000L
            videoTap.onFrame(frame(key = false))
        }

        // A key frame of a different stream identity without any external split signal: the recorder self-splits
        // with reason=format-change BEFORE the new format is written (REC-02 defense in depth).
        val hdSps = nal(0x67, 0x64, size = 24)
        val hdPps = nal(0x68, size = 6)
        val hdPayload = annexB(hdSps, hdPps, idr)
        val hdCsd = listOf(sc4 + hdSps, sc4 + hdPps)
        withWorkerBlocked {
            nowNs = 300_000_000L
            videoTap.onFrame(frame(key = true, width = 1920, height = 1080, csd = hdCsd, payload = hdPayload))
        }

        val stop = recorder.stop()
        assertTrue(stop is RecorderStopResult.NotOpen)
        yield()
        job.cancel()

        assertEquals(1, sink.closes.size)
        assertEquals("format-change", sink.closes[0].why)
        // No sample of the new format entered the old track: only the two SD samples were ever written.
        assertEquals(2, sink.videoWrites.size)
        assertTrue(sink.videoWrites.none { it.sample.contentEquals(hdPayload) })
        assertTrue(sink.videoWrites.none { it.ptsUs < 0L })
        assertEquals(1, recorder.stats().filesClosed)
        assertEquals(0, recorder.stats().filesFailed)
        assertEquals(listOf(RecorderSelfSplit(RecorderSelfSplit.REASON_FORMAT_CHANGE, MuxerCloseResult.Stopped)), selfSplits)
    }

    @Test
    fun `concurrent stop and release close the open file exactly once`() {
        recorder.start(sink, audioEnabled = false)
        poster.awaitIdle()
        withWorkerBlocked {
            nowNs = 100_000_000L
            videoTap.onFrame(frame(key = true))
        }

        // REC-02 concurrency criterion (flagged spec-less edge, authored here, device-closed in plan 08-05):
        // stop() and release() from two threads simultaneously - no exception, at most one sink.close per file.
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val t1 = Thread { runCatching { recorder.stop() }.onFailure { failure.compareAndSet(null, it) } }
        val t2 = Thread { runCatching { recorder.release() }.onFailure { failure.compareAndSet(null, it) } }
        t1.start()
        t2.start()
        t1.join(5000)
        t2.join(5000)

        assertEquals(null, failure.get())
        assertEquals(1, sink.closes.size)
        assertEquals(false, recorder.stats().active)
    }

    @Test
    fun `stop returns a failure result instead of throwing when the sink close fails`() {
        sink.closeResult = MuxerCloseResult.StopFailed("IllegalStateException")
        recorder.start(sink, audioEnabled = false)
        poster.awaitIdle()
        withWorkerBlocked {
            nowNs = 100_000_000L
            videoTap.onFrame(frame(key = true))
        }

        val stop = recorder.stop()
        val closed = stop as RecorderStopResult.Closed
        val failed = closed.close as MuxerCloseResult.StopFailed
        assertEquals("IllegalStateException", failed.errorClass)
        assertEquals(1, sink.closes.size)
        assertEquals(1, recorder.stats().filesFailed)
        assertEquals(false, recorder.stats().active)
    }
    // END_BLOCK_REC02_TESTS
}
