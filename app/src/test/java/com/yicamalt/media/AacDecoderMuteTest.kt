// FILE: AacDecoderMuteTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify AacDecoder.setMuted(true/false) updates AudioTrack volume (0f/1f) on the audio thread
//     without tearing down AudioTrack/MediaCodec, and applies muted volume when AudioTrack is created later.
//   SCOPE: 3 JVM unit tests using mockk AudioTrack + inline audioPoster + RedactionScanner.
//   DEPENDS: M-MEDIA-AUDIO (AacDecoder, LiveAudioOutput)
//   LINKS: M-MEDIA-AUDIO, V-M-MEDIA-AUDIO
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.media.AudioTrack
import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import com.yicamalt.ui.live.AacDecoderOutput
import com.yicamalt.ui.live.LiveAudioOutput
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   AacDecoderMuteTest - unit tests for AacDecoder.setMuted and LiveAudioOutput.setMuted non-teardown mute.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-02 Task 2: created AacDecoderMuteTest.
// END_CHANGE_SUMMARY

class AacDecoderMuteTest {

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

    @Test
    fun `setMuted toggles track volume between 0f and 1f on audio thread without releasing`() {
        val volumes = mutableListOf<Float>()
        val posted = mutableListOf<() -> Unit>()
        val track = mockk<AudioTrack>(relaxed = true)
        val decoder = AacDecoder(
            trackVolumeSetter = { _, vol -> volumes += vol },
            audioPoster = { block ->
                posted += block
                block()
                true
            },
        )
        decoder.attachTrackForTest(track)

        decoder.setMuted(true)
        decoder.setMuted(false)

        assertEquals(listOf(0f, 1f), volumes)
        assertEquals(2, posted.size)
        assertFalse(decoder.isReleasedForTest())
        assertTrue(recorder.bufferText().contains("[Media][audio][BLOCK_AUDIO_MUTE]"))
    }

    @Test
    fun `setMuted before AudioTrack creation applies 0f as soon as AudioTrack is attached`() {
        val volumes = mutableListOf<Float>()
        val track = mockk<AudioTrack>(relaxed = true)
        val decoder = AacDecoder(
            trackVolumeSetter = { _, vol -> volumes += vol },
            audioPoster = { block ->
                block()
                true
            },
        )

        decoder.setMuted(true)
        assertTrue(volumes.isEmpty())

        decoder.attachTrackForTest(track)
        assertEquals(listOf(0f), volumes)
    }

    @Test
    fun `LiveAudioOutput and AacDecoderOutput delegate setMuted to AacDecoder`() {
        val volumes = mutableListOf<Float>()
        val track = mockk<AudioTrack>(relaxed = true)
        val decoder = AacDecoder(
            trackVolumeSetter = { _, vol -> volumes += vol },
            audioPoster = { block ->
                block()
                true
            },
        )
        decoder.attachTrackForTest(track)
        val output: LiveAudioOutput = AacDecoderOutput(decoder)

        output.setMuted(true)
        output.setMuted(false)

        assertEquals(listOf(0f, 1f), volumes)
    }
}
