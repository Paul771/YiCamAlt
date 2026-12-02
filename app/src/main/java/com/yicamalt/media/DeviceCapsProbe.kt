// FILE: DeviceCapsProbe.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Probe hardware H.264 decoder concurrency via MediaCodecList and compute conservative GridCaps for 2x2 grid.
//   SCOPE: CodecCapsSource port, AndroidCodecCapsSource (MediaCodecList + API 29+ hardware check), DeviceCapsProbe.probe,
//     and Hilt DeviceCapsModule binding.
//   DEPENDS: android.media (MediaCodecList, MediaCodecInfo, MediaFormat), DecoderCatalog, javax.inject, dagger.hilt
//   LINKS: M-GRID-CAPS, V-M-GRID-CAPS, M-MEDIA-RENDER
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   GridCaps - maxTiles (1..4), forceSd (true when >= 2 tiles), reason (value-free policy tag).
//   CodecCapsSource - port returning hardware maxSupportedInstances for a mime type (null on failure/unknown).
//   AndroidCodecCapsSource - MediaCodecList implementation checking hardware acceleration and maxSupportedInstances.
//   DeviceCapsProbe - maps CodecCapsSource output to GridCaps with fallback=2 on null/<=0 and cap at 4.
//   DeviceCapsModule - Hilt @Binds CodecCapsSource -> AndroidCodecCapsSource.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 10-01 Task 1: created DeviceCapsProbe, GridCaps, CodecCapsSource,
//     AndroidCodecCapsSource, and DeviceCapsModule for GRID-02 hardware decoder budgeting.
// END_CHANGE_SUMMARY

data class GridCaps(
    val maxTiles: Int,
    val forceSd: Boolean,
    val reason: String,
)

fun interface CodecCapsSource {
    fun maxHardwareInstances(mime: String): Int?
}

class AndroidCodecCapsSource @Inject constructor() : CodecCapsSource {
    override fun maxHardwareInstances(mime: String): Int? = runCatching {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val name = list.findDecoderForFormat(MediaFormat.createVideoFormat(mime, 1920, 1080))
            ?: return@runCatching null
        val info = list.codecInfos.firstOrNull { it.name == name } ?: return@runCatching null
        val hardware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated
        } else {
            !name.startsWith("OMX.google.") && !name.startsWith("c2.android.")
        }
        if (!hardware) return@runCatching 1
        info.getCapabilitiesForType(mime).maxSupportedInstances
    }.getOrNull()
}

@Singleton
class DeviceCapsProbe @Inject constructor(
    private val source: CodecCapsSource,
) {
    // START_CONTRACT: probe
    //   PURPOSE: Query hardware decoder instance budget for [mime] and map to conservative GridCaps (1..4).
    //   INPUTS: { mime: String - video mime type, default DecoderCatalog.AVC }
    //   OUTPUTS: { GridCaps - maxTiles in 1..4, forceSd true for >= 2 tiles, value-free reason }
    //   SIDE_EFFECTS: logs [Grid][caps][BLOCK_PROBE_CAPS]
    //   LINKS: M-GRID-CAPS, DecoderCatalog
    // END_CONTRACT: probe
    fun probe(mime: String = DecoderCatalog.AVC): GridCaps {
        // START_BLOCK_PROBE_CAPS
        val raw = runCatching { source.maxHardwareInstances(mime) }.getOrNull()
        val caps = when {
            raw == null || raw <= 0 -> GridCaps(maxTiles = 2, forceSd = true, reason = "fallback")
            raw == 1 -> GridCaps(maxTiles = 1, forceSd = false, reason = "hw-1")
            raw == 2 -> GridCaps(maxTiles = 2, forceSd = true, reason = "hw-2")
            raw == 3 -> GridCaps(maxTiles = 3, forceSd = true, reason = "hw-3")
            else -> GridCaps(maxTiles = 4, forceSd = true, reason = "hw-capped-4")
        }
        Timber.d(
            "[Grid][caps][BLOCK_PROBE_CAPS] maxTiles=%d forceSd=%b reason=%s",
            caps.maxTiles,
            caps.forceSd,
            caps.reason,
        )
        return caps
        // END_BLOCK_PROBE_CAPS
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class DeviceCapsModule {
    @Binds
    abstract fun bindCodecCapsSource(impl: AndroidCodecCapsSource): CodecCapsSource
}
