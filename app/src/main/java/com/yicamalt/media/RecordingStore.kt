// FILE: RecordingStore.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Two-phase MediaStore persistence for MP4 recordings (REC-01 storage basis): open a pending
//     Movies/YiCamAlt video row and hand its write descriptor to the coordinator, flip IS_PENDING at
//     finalize, delete the row on abort/failure — a failed recording never leaves a partial or orphan row (D-04).
//   SCOPE: pure storage rules (RecordingSpec: naming, per-API target, disk pre-flight), the two-phase
//     RecordingStore port (open / finalize / abort), RecordingTarget (the muxer write handle), named
//     open/finalize outcomes, the MediaStore implementation and the Hilt binding.
//     Divergence from SnapshotSaver (documented by design): the muxer writes through the descriptor
//     directly — no app-side output stream — so byte counting lives with the sink/recorder stats;
//     deliberately NO CountingOutputStream in this module.
//   DEPENDS: Android MediaStore / ContentResolver / ParcelFileDescriptor, kotlinx.coroutines, Timber,
//     Hilt (dagger) for the RecordingStore binding
//   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD, M-MEDIA-SNAPSHOT (structural analog: SnapshotSaver.kt)
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

// START_MODULE_MAP
//   RecordingSpec - RELATIVE_PATH, MIME, MIN_FREE_BYTES, Target, fileName(time), target(sdkInt), needsPreFlight(freeBytes)
//   RecordingTarget - open recording handle: MediaStore uri + write descriptor (MediaMuxerSink input) + wall start time
//   RecordingOpenResult - Opened(target) | NotReady | PermissionDenied | StoreFailed(errorClass)
//   RecordingFinalResult - Saved | FinalizeFailed(errorClass)
//   RecordingStore - port: suspend open() / finalize(target) / abort(target)
//   MediaStoreRecordingStore - two-phase MediaStore implementation; deletes the row on a failed open and in abort
//   RecordingModule - Hilt @Binds RecordingStore -> MediaStoreRecordingStore
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 08-02 Task 2: MediaStoreRecordingStore two-phase impl + RecordingModule Hilt binding.
//     Log never carries URI, path, file or camera name (exception class names only — SnapshotSaver rule).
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

class MediaStoreRecordingStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : RecordingStore {

    // START_CONTRACT: open
    //   PURPOSE: Insert a pending Movies/YiCamAlt video row and open its write descriptor for the muxer.
    //   INPUTS: {}
    //   OUTPUTS: { RecordingOpenResult - Opened(target) carries the uri + descriptor MediaMuxerSink consumes;
    //     PermissionDenied behind the API 26-28 legacy write gate; StoreFailed(class) when the insert or the
    //     descriptor open fails }
    //   SIDE_EFFECTS: MediaStore insert + openFileDescriptor on Dispatchers.IO; a failed insert or open
    //     deletes the row (delete-row-on-failure); one value-free log line
    //   LINKS: M-MEDIA-RECORD, V-M-MEDIA-RECORD
    // END_CONTRACT: open
    override suspend fun open(): RecordingOpenResult = withContext(Dispatchers.IO) {
        val sdk = Build.VERSION.SDK_INT
        val result = try {
            // START_BLOCK_REC_OPEN
            val t = RecordingSpec.target(sdk)
            if (t.needsLegacyPermission &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                RecordingOpenResult.PermissionDenied
            } else {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, RecordingSpec.fileName(LocalDateTime.now()))
                    put(MediaStore.Video.Media.MIME_TYPE, RecordingSpec.MIME)
                    if (t.relativePath != null) {
                        put(MediaStore.Video.Media.RELATIVE_PATH, t.relativePath)
                        if (t.usePending) put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                }
                var insertError: String? = null
                val uri: Uri? = try {
                    resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                } catch (e: Exception) {
                    insertError = e.javaClass.simpleName
                    null
                }
                if (uri == null) {
                    RecordingOpenResult.StoreFailed(insertError ?: "insert")
                } else {
                    try {
                        val pfd = resolver.openFileDescriptor(uri, "rw")
                            ?: throw java.io.IOException("no descriptor")
                        RecordingOpenResult.Opened(
                            RecordingTarget(uri, pfd, System.currentTimeMillis()),
                        )
                    } catch (e: Exception) {
                        runCatching { resolver.delete(uri, null, null) }
                        RecordingOpenResult.StoreFailed(e.javaClass.simpleName)
                    }
                }
            }
            // END_BLOCK_REC_OPEN
        } catch (e: Exception) {
            RecordingOpenResult.StoreFailed(e.javaClass.simpleName)
        }
        Timber.i("[Media][recstore][BLOCK_REC_OPEN] result=%s sdk=%d", openName(result), sdk)
        result
    }

    // START_CONTRACT: finalize
    //   PURPOSE: Flip IS_PENDING to 0 so the finished MP4 becomes gallery-visible; a no-op success on
    //     26-28 where the IS_PENDING column does not exist. NEVER closes the descriptor — its ownership
    //     stays with MuxerSink.close() (plan 08-01); finalize only flips visibility.
    //   INPUTS: { target: RecordingTarget - the target returned by open() }
    //   OUTPUTS: { RecordingFinalResult - Saved | FinalizeFailed(errorClass) }
    //   SIDE_EFFECTS: MediaStore update on Dispatchers.IO; one value-free log line
    //   LINKS: M-MEDIA-RECORD
    // END_CONTRACT: finalize
    override suspend fun finalize(target: RecordingTarget): RecordingFinalResult = withContext(Dispatchers.IO) {
        // START_BLOCK_REC_FINALIZE
        val usePending = RecordingSpec.target(Build.VERSION.SDK_INT).usePending
        val result: RecordingFinalResult = if (!usePending) {
            RecordingFinalResult.Saved
        } else {
            try {
                context.contentResolver.update(
                    target.uri,
                    ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) },
                    null,
                    null,
                )
                RecordingFinalResult.Saved
            } catch (e: Exception) {
                RecordingFinalResult.FinalizeFailed(e.javaClass.simpleName)
            }
        }
        // END_BLOCK_REC_FINALIZE
        Timber.i("[Media][recstore][BLOCK_REC_FINALIZE] result=%s", finalName(result))
        result
    }

    // START_CONTRACT: abort
    //   PURPOSE: Remove a failed recording without a trace: close the descriptor defensively (idempotent —
    //     MuxerSink.close() may already have closed it) and delete the MediaStore row.
    //   INPUTS: { target: RecordingTarget - the target returned by open() }
    //   OUTPUTS: {}
    //   SIDE_EFFECTS: ParcelFileDescriptor close + MediaStore delete on Dispatchers.IO; one value-free log line
    //   LINKS: M-MEDIA-RECORD
    // END_CONTRACT: abort
    override suspend fun abort(target: RecordingTarget) = withContext(Dispatchers.IO) {
        // START_BLOCK_REC_ABORT
        runCatching { target.descriptor.close() }
        val rowDeleted = runCatching { context.contentResolver.delete(target.uri, null, null) != 0 }
            .getOrDefault(false)
        // END_BLOCK_REC_ABORT
        Timber.i("[Media][recstore][BLOCK_REC_ABORT] rowDeleted=%b", rowDeleted)
    }

    private fun openName(r: RecordingOpenResult): String = when (r) {
        is RecordingOpenResult.Opened -> "Opened"
        RecordingOpenResult.NotReady -> "NotReady"
        RecordingOpenResult.PermissionDenied -> "PermissionDenied"
        is RecordingOpenResult.StoreFailed -> "StoreFailed(" + r.errorClass + ")"
    }

    private fun finalName(r: RecordingFinalResult): String = when (r) {
        RecordingFinalResult.Saved -> "Saved"
        is RecordingFinalResult.FinalizeFailed -> "FinalizeFailed(" + r.errorClass + ")"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RecordingModule {

    @Binds
    @Singleton
    abstract fun bindRecordingStore(impl: MediaStoreRecordingStore): RecordingStore
}
