// FILE: DeviceCapsProbeTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM unit tests for DeviceCapsProbe hardware instance budgeting and fallback policy.
//   SCOPE: null / <= 0 fallback (2, forceSd=true), 1 (1, forceSd=false), 2, 3, >= 4 cap (4, forceSd=true),
//     exception safety, and value-free log verification.
//   DEPENDS: M-GRID-CAPS (DeviceCapsProbe, GridCaps, CodecCapsSource), TraceRecorder, RedactionScanner
//   LINKS: V-M-GRID-CAPS, M-GRID-CAPS
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.media

import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import timber.log.Timber

// START_MODULE_MAP
//   DeviceCapsProbeTest - deterministic JVM tests for GridCaps mapping, clamping, and fallback.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 10-01 Task 1: unit tests for DeviceCapsProbe.
// END_CHANGE_SUMMARY

class DeviceCapsProbeTest {

    private lateinit var traces: TraceRecorder

    @BeforeEach
    fun setUp() {
        traces = TraceRecorder()
        traces.plant()
    }

    @AfterEach
    fun tearDown() {
        traces.unplant()
    }

    @Test
    fun `null or non-positive instances fall back to 2 tiles with forceSd`() {
        assertEquals(GridCaps(2, true, "fallback"), DeviceCapsProbe { null }.probe())
        assertEquals(GridCaps(2, true, "fallback"), DeviceCapsProbe { 0 }.probe())
        assertEquals(GridCaps(2, true, "fallback"), DeviceCapsProbe { -3 }.probe())
    }

    @Test
    fun `single hardware instance allows 1 tile without forcing SD`() {
        assertEquals(GridCaps(1, false, "hw-1"), DeviceCapsProbe { 1 }.probe())
    }

    @Test
    fun `two and three hardware instances map 1-to-1 with forceSd`() {
        assertEquals(GridCaps(2, true, "hw-2"), DeviceCapsProbe { 2 }.probe())
        assertEquals(GridCaps(3, true, "hw-3"), DeviceCapsProbe { 3 }.probe())
    }

    @Test
    fun `four or more hardware instances cap at 4 tiles with forceSd`() {
        assertEquals(GridCaps(4, true, "hw-capped-4"), DeviceCapsProbe { 4 }.probe())
        assertEquals(GridCaps(4, true, "hw-capped-4"), DeviceCapsProbe { 8 }.probe())
        assertEquals(GridCaps(4, true, "hw-capped-4"), DeviceCapsProbe { 16 }.probe())
    }

    @Test
    fun `source throwing exception falls back cleanly and logs value-free`() {
        val probe = DeviceCapsProbe { error("codec query failed") }
        val caps = probe.probe()
        assertEquals(GridCaps(2, true, "fallback"), caps)
        val logs = traces.bufferText()
        assertEquals(true, logs.contains("[Grid][caps][BLOCK_PROBE_CAPS] maxTiles=2 forceSd=true reason=fallback"))
        RedactionScanner().assertClean(logs)
    }
}
