// FILE: RecordingStoreTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Executable contract for the MP4 recording storage rules (REC-01 storage basis, plan 08-02).
//   SCOPE: file name format (fixed name, redaction), per-API target (scoped path + IS_PENDING vs legacy
//     permission), disk pre-flight boundary. Pure JUnit 5 - no android.media / MediaStore / Uri class loads.
//   DEPENDS: M-MEDIA-RECORD (RecordingSpec)
//   LINKS: V-M-MEDIA-RECORD
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.media

import java.time.LocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   RecordingStoreTest - one test per behaviour bullet of plan 08-02 Task 1.
//   scoped / legacy - expected RecordingSpec.Target values.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 08-02 Task 1: recording spec vectors.
// END_CHANGE_SUMMARY

class RecordingStoreTest {

    private val scoped = RecordingSpec.Target(relativePath = "Movies/YiCamAlt", usePending = true, needsLegacyPermission = false)
    private val legacy = RecordingSpec.Target(relativePath = null, usePending = false, needsLegacyPermission = true)

    @Test
    fun `file name is local time with zero padding and mp4 extension`() {
        assertEquals("YiCamAlt_20261022_090507.mp4", RecordingSpec.fileName(LocalDateTime.of(2026, 10, 22, 9, 5, 7)))
    }

    @Test
    fun `file name never carries camera data - only the fixed prefix and digits vary`() {
        val a = RecordingSpec.fileName(LocalDateTime.of(2026, 1, 2, 3, 4, 5))
        val b = RecordingSpec.fileName(LocalDateTime.of(2026, 12, 31, 23, 59, 59))
        assertTrue(a.matches(Regex("YiCamAlt_\\d{8}_\\d{6}\\.mp4")), a)
        assertTrue(b.matches(Regex("YiCamAlt_\\d{8}_\\d{6}\\.mp4")), b)
    }

    @Test
    fun `api 29 and later use the scoped relative path with IS_PENDING`() {
        assertEquals(scoped, RecordingSpec.target(29))
        assertEquals(scoped, RecordingSpec.target(34))
    }

    @Test
    fun `api 26 to 28 need the legacy write permission and no relative path`() {
        assertEquals(legacy, RecordingSpec.target(28))
        assertEquals(legacy, RecordingSpec.target(26))
    }

    @Test
    fun `disk pre flight fires below the free-bytes floor only`() {
        val floor = RecordingSpec.MIN_FREE_BYTES
        assertTrue(RecordingSpec.needsPreFlight(floor - 1))
        assertTrue(!RecordingSpec.needsPreFlight(floor))
        assertTrue(!RecordingSpec.needsPreFlight(floor + 1))
    }

    @Test
    fun `mime, path and pre-flight floor are fixed`() {
        assertEquals("video/mp4", RecordingSpec.MIME)
        assertEquals("Movies/YiCamAlt", RecordingSpec.RELATIVE_PATH)
        assertEquals(50L * 1024 * 1024, RecordingSpec.MIN_FREE_BYTES)
    }
}
