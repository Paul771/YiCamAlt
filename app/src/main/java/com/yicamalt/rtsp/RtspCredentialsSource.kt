// FILE: RtspCredentialsSource.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: The P2pCredentialsSource the app binds: composes CameraRegistry (cloud cameras) with the RTSP
//     stores so every consumer (LiveViewModel / GridCoordinator / LiveSessionSupervisor / probes) resolves both
//     camera classes through one port (RESEARCH Q6 credentials routing).
//   SCOPE: credentialsFor(deviceId) — "rtsp:"-prefixed ids resolve locally from RtspSourcesRepository +
//     RtspCredentialStore; everything else delegates to CameraRegistry. refreshCredentials(deviceId) — an RTSP
//     id NEVER touches the network (local store is the source of truth); others delegate to the registry's
//     cloud refresh. No other behavior.
//   DEPENDS: M-CAMERA-LIST (CameraRegistry), M-RTSP-SOURCES (repository + credential store), M-P2P-CREDS,
//     M-STREAM-CORE (implements P2pCredentialsSource)
//   LINKS: M-STREAM-CORE, V-M-RTSP-SOURCES, plan 13-04 Task 1, D-04, D-09, T-13-13
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   REDACTION (T-13-05): the returned P2pCredentials has a flag-only toString(); nothing here logs values.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import com.yicamalt.stream.P2pCredentialsSource
import kotlinx.coroutines.runBlocking
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspCredentialsSource - @Singleton P2pCredentialsSource: rtsp:<id> local resolution, all else -> CameraRegistry.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 1: created. P2pCredentials for an RTSP source carries p2pId="",
//     transport=RTSP, password from the encrypted store (null = anonymous camera), initString/licenseKey null,
//     p2pEncrypt=false so DefaultMediaSession skips decryption (fail-open verified in 13-RESEARCH Q6 — snapshot/
//     rec/grid work for free, D-13). refreshCredentials runs the SUSPEND repository read via runBlocking on the
//     caller's thread — callers already invoke it off Main (supervisor io dispatcher); no cloud call ever.
// END_CHANGE_SUMMARY

@Singleton
class RtspCredentialsSource @Inject constructor(
    // Concrete delegate on purpose: binding the port to this class while requesting the port itself would be a
    // Dagger delegation cycle. Tests construct it with a CameraRegistry over fakes (RtspPersistenceTest pattern).
    private val registry: com.yicamalt.camera.CameraRegistry,
    private val repo: RtspSourcesRepository,
) : P2pCredentialsSource {

    // START_CONTRACT: credentialsFor
    //   PURPOSE: Resolve credentials for any deviceId: RTSP rows locally, cloud rows via the registry.
    //   INPUTS: { deviceId: String - cloud uid or "rtsp:<uuid>" }
    //   OUTPUTS: { P2pCredentials? - null when unknown in either store }
    //   SIDE_EFFECTS: reads Room + encrypted prefs for rtsp ids (blocking, called off Main); registry path unchanged
    //   LINKS: CameraRegistry.credentialsFor, RtspSourcesRepository.credentialsFor
    // END_CONTRACT: credentialsFor
    override fun credentialsFor(deviceId: String): P2pCredentials? {
        // START_BLOCK_ROUTE_CREDENTIALS
        if (!deviceId.startsWith(RtspSourcesRepository.DEVICE_ID_PREFIX)) return registry.credentialsFor(deviceId)
        val pair = runCatching { runBlocking { repo.credentialsFor(deviceId) } }.getOrNull() ?: return null
        val password = pair.second
        return P2pCredentials(
            deviceId = deviceId,
            p2pId = "",
            transport = TransportType.RTSP,
            password = password,
            initString = null,
            licenseKey = null,
            p2pEncrypt = false,
            wakeup = false,
            needsPincode = false,
            transportVerified = true,
            ptzSupported = false,
        )
        // END_BLOCK_ROUTE_CREDENTIALS
    }

    // START_CONTRACT: refreshCredentials
    //   PURPOSE: WRONG_PASSWORD auto-retry hook: RTSP ids re-read the LOCAL store (there is no cloud data to
    //     refresh); foreign ids keep the registry's one-cloud-refresh semantics.
    //   INPUTS: { deviceId: String }
    //   OUTPUTS: { P2pCredentials? - same as credentialsFor for rtsp ids }
    //   SIDE_EFFECTS: NONE network-wise for rtsp ids (tested invariant, T-13-13); registry delegation otherwise
    //   LINKS: CameraRegistry.refreshCredentials
    // END_CONTRACT: refreshCredentials
    override suspend fun refreshCredentials(deviceId: String): P2pCredentials? {
        if (!deviceId.startsWith(RtspSourcesRepository.DEVICE_ID_PREFIX)) return registry.refreshCredentials(deviceId)
        return credentialsFor(deviceId)
    }
}
