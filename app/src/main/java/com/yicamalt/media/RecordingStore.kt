// FILE: RecordingStore.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Two-phase MediaStore persistence for MP4 recordings (REC-01 storage basis): open a pending
//     Movies/YiCamAlt video row and hand its write descriptor to the coordinator, flip IS_PENDING at
//     finalize, delete the row on abort/failure — a failed recording never leaves a partial or orphan row (D-04).
//   SCOPE: pure storage rules (RecordingSpec: naming, per-API target, disk pre-flight), the two-phase
//     RecordingStore port (open / finalize / abort), RecordingTarget (the muxer write handle) and named
//     open/finalize outcomes. The MediaStore implementation and the Hilt binding land in plan 08-02 Task 2.
//     Divergence from SnapshotSaver (documented by design): the muxer writes through the descriptor
//     directly — no app-side output stream — so byte counting lives with the sink/recorder stats;
//     deliberately NO CountingOutputStream in this module.
//   DEPENDS: Android MediaStore / ContentResolver / ParcelFileDescriptor, kotlinx.coroutines, Timber
//   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD, M-MEDIA-SNAPSHOT (structural analog: SnapshotSaver.kt)
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.net.Uri
import android.os.ParcelFileDescriptor
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// START_MODULE_MAP
//   RecordingSpec - RELATIVE_PATH, MIME, MIN_FREE_BYTES, Target, fileName(time), target(sdkInt), needsPreFlight(freeBytes)
//   RecordingTarget - open recording handle: MediaStore uri + write descriptor (MediaMuxerSink input) + wall start time
//   RecordingOpenResult - Opened(target) | NotReady | PermissionDenied | StoreFailed(errorClass)
//   RecordingFinalResult - Saved | FinalizeFailed(errorClass)
//   RecordingStore - port: suspend open() / finalize(target) / abort(target)
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 08-02 Task 1: RecordingSpec + two-phase port. Log never carries URI, path, file or camera name.
// END_CHANGE_SUMMARY

sealed interface RecordingOpenResult {
    data class Opened(val target: RecordingTarget) : RecordingOpenResult
    object NotReady : RecordingOpenResult
    object PermissionDenied : RecordingOpenResult
    data class StoreFailed(val errorClass: String) : RecordingOpenResult
}

sealed interface RecordingFinalResult {
    object Saved : RecordingFinalResult
    data class FinalizeFailed(val errorClass: String) : RecordingFinalResult
}

object RecordingSpec {
    const val RELATIVE_PATH = "Movies/YiCamAlt"
    const val MIME = "video/mp4"
    const val MIN_FREE_BYTES = 50L * 1024 * 1024
    private const val SCOPED_STORAGE_SDK = 29

    private val NAME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)

    data class Target(val relativePath: String?, val usePending: Boolean, val needsLegacyPermission: Boolean)

    // START_CONTRACT: fileName
    //   PURPOSE: Gallery display name for a recording started at local time [time].
    //   INPUTS: { time: LocalDateTime - local wall-clock time of recording start }
    //   OUTPUTS: { String - "YiCamAlt_yyyyMMdd_HHmmss.mp4", never camera name or id (redaction rule) }
    //   SIDE_EFFECTS: none
    //   LINKS: M-MEDIA-RECORD
    // END_CONTRACT: fileName
    fun fileName(time: LocalDateTime): String = "YiCamAlt_" + NAME_FORMAT.format(time) + ".mp4"

    // START_CONTRACT: target
    //   PURPOSE: Per-API storage target: scoped path + IS_PENDING on 29+, legacy permission on 26-28
    //     (same gate the snapshot permission flow already handles).
    //   INPUTS: { sdkInt: Int - Build.VERSION.SDK_INT }
    //   OUTPUTS: { Target }
    //   SIDE_EFFECTS: none
    //   LINKS: M-MEDIA-RECORD
    // END_CONTRACT: target
    fun target(sdkInt: Int): Target {
        // START_BLOCK_TARGET_RULE
        return if (sdkInt >= SCOPED_STORAGE_SDK) {
            Target(relativePath = RELATIVE_PATH, usePending = true, needsLegacyPermission = false)
        } else {
            Target(relativePath = null, usePending = false, needsLegacyPermission = true)
        }
        // END_BLOCK_TARGET_RULE
    }

    // START_CONTRACT: needsPreFlight
    //   PURPOSE: D-05 disk pre-flight rule: recordings have no duration limit, so a near-full disk is the
    //     only guard — refuse to start a recording below MIN_FREE_BYTES free.
    //   INPUTS: { freeBytes: Long - free bytes on the recordings volume }
    //   OUTPUTS: { Boolean - true when the recording must not start }
    //   SIDE_EFFECTS: none
    //   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD
    // END_CONTRACT: needsPreFlight
    fun needsPreFlight(freeBytes: Long): Boolean {
        // START_BLOCK_PRE_FLIGHT_RULE
        return freeBytes < MIN_FREE_BYTES
        // END_BLOCK_PRE_FLIGHT_RULE
    }
}

class RecordingTarget(
    val uri: Uri,
    val descriptor: ParcelFileDescriptor,
    val wallStartedMs: Long,
)

interface RecordingStore {
    suspend fun open(): RecordingOpenResult

    suspend fun finalize(target: RecordingTarget): RecordingFinalResult

    suspend fun abort(target: RecordingTarget)
}
