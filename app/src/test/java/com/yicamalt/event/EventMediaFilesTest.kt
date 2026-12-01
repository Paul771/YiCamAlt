// FILE: EventMediaFilesTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify DEBT-01: EventMediaFiles.wipeAll() returns Boolean validating both thumbsRoot and clipsRoot
//     deletion, logs [EventMedia][wipe][BLOCK_WIPE_ALL] on failure, and EventCacheCleaner.wipeAll() reports
//     files=failed when wipeAll() returns false.
//   SCOPE: V-M-EVENT-PLAYBACK wipeAll verification and EventCacheCleaner failure reporting.
//   DEPENDS: M-EVENT-PLAYBACK (EventMediaFiles), M-EVENT (EventCacheCleaner), TestInfrastructure (TraceRecorder)
//   LINKS: V-M-EVENT-PLAYBACK, DEBT-01
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.event

import com.yicamalt.database.AppMetaDao
import com.yicamalt.database.EventDao
import com.yicamalt.test.TraceRecorder
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.RandomAccessFile
import java.time.ZoneOffset

// START_MODULE_MAP
//   EventMediaFilesTest - clean wipe returns true; locked file wipe returns false + BLOCK_WIPE_ALL;
//     EventCacheCleaner logs files=failed when EventMediaFiles.wipeAll() returns false.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-01 (DEBT-01): created RED tests for EventMediaFiles.wipeAll() Boolean return.
// END_CHANGE_SUMMARY

class EventMediaFilesTest {

    @TempDir
    lateinit var tempDir: File

    private val trace = TraceRecorder()

    @BeforeEach
    fun setUp() {
        trace.unplant()
        trace.reset()
        trace.plant()
    }

    @AfterEach
    fun tearDown() {
        trace.unplant()
    }

    @Test
    fun wipeAll_returnsTrue_whenBothRootsDeleteCleanly() {
        val filesDir = File(tempDir, "files").apply { mkdirs() }
        val cacheDir = File(tempDir, "cache").apply { mkdirs() }
        val files = EventMediaFiles(filesDir, cacheDir) { ZoneOffset.UTC }

        val thumbRel = files.thumbRelPath("evt-1", 1_700_000_000_000L)
        val thumbFile = files.thumbFile(thumbRel)!!
        assertTrue(files.writeAtomic(thumbFile, byteArrayOf(1, 2, 3)))
        val clipFile = files.clipFile("evt-1")
        assertTrue(files.writeAtomic(clipFile, byteArrayOf(4, 5, 6)))

        val result = files.wipeAll()

        assertTrue(result)
        assertFalse(File(filesDir, "event_thumbs").exists())
        assertFalse(File(cacheDir, "event_clips").exists())
    }

    @Test
    fun wipeAll_returnsFalseAndLogsBlockWipeAll_whenDeletionFails() {
        val filesDir = File(tempDir, "files").apply { mkdirs() }
        val cacheDir = File(tempDir, "cache").apply { mkdirs() }
        val files = EventMediaFiles(filesDir, cacheDir) { ZoneOffset.UTC }

        val thumbRel = files.thumbRelPath("evt-2", 1_700_000_000_000L)
        val thumbFile = files.thumbFile(thumbRel)!!
        assertTrue(files.writeAtomic(thumbFile, byteArrayOf(1, 2, 3)))
        val clipFile = files.clipFile("evt-2")
        assertTrue(files.writeAtomic(clipFile, byteArrayOf(4, 5, 6)))

        val result = RandomAccessFile(thumbFile, "rw").use {
            files.wipeAll()
        }

        assertFalse(result)
        trace.assertMarkerAppeared("BLOCK_WIPE_ALL")
        val marker = trace.all().first { it.message.contains("[BLOCK_WIPE_ALL]") }
        assertEquals("false", marker.fields["wiped"])
        assertEquals("false", marker.fields["thumbsOk"])
        assertEquals("true", marker.fields["clipsOk"])
        assertFalse(marker.message.contains(tempDir.absolutePath))
    }

    @Test
    fun eventCacheCleaner_wipeAll_logsFilesFailed_whenFilesWipeAllReturnsFalse() {
        val eventDao = mockk<EventDao>(relaxed = true)
        val appMetaDao = mockk<AppMetaDao>(relaxed = true)
        val media = MediaRefStore()
        val files = mockk<EventMediaFiles>()
        every { files.wipeAll() } returns false

        val cleaner = EventCacheCleaner(eventDao, appMetaDao, media, files)
        cleaner.wipeAll()

        trace.assertMarkerAppeared("BLOCK_WIPE_FILES")
        val marker = trace.all().first { it.message.contains("[BLOCK_WIPE_FILES]") }
        assertEquals("ok", marker.fields["rows"])
        assertEquals("failed", marker.fields["files"])
    }
}
