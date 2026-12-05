// FILE: RtspLinkFactory.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: CameraLinkFactory for TransportType.RTSP — credential/URL resolution from the RTSP stores and a
//     one-session-per-deviceId registry mirroring TnpLinkFactory (RESEARCH Q6 factory/dispatch, Pitfall 5).
//   SCOPE: open(credentials, options) -> RtspCameraLink or a link already Failed with a typed refusal; registry
//     keyed by credentials.deviceId ("rtsp:<uuid>"), released by the link's onClosed after its threads exit
//     (LOW-8 precedent). No process init, no timers of its own. open() is `open` so JVM tests subclass it as a
//     dispatch seam (TransportLinkFactoryTest).
//   THREADS: creates no thread itself — each RtspCameraLink owns exactly one rtsp-<deviceId suffix>-rx daemon
//     thread when started (contract in RtspCameraLink.kt); the registry map is a ConcurrentHashMap.
//   DEPENDS: M-RTSP-SOURCES (RtspSourcesRepository + RtspCredentialStore resolve host/path/user/pass),
//     M-RTSP-LINK (RtspCameraLink), M-STREAM-CORE (CameraLink port), M-P2P-CREDS (TransportType.RTSP),
//     p2p/tnp FailedLink (the shared already-Failed link shape)
//   LINKS: M-RTSP-LINK, V-M-RTSP-LINK, plan 13-04 Task 1, RESEARCH Q6, D-10
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   REDACTION (T-13-05): logs carry cam=<hash>, result tokens only — never host/user/pass/url.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import com.yicamalt.p2p.tnp.FailedLink
import com.yicamalt.stream.CameraLink
import com.yicamalt.stream.CameraLinkFactory
import com.yicamalt.stream.LinkError
import com.yicamalt.stream.LinkErrorKind
import com.yicamalt.stream.LinkOptions
import kotlinx.coroutines.runBlocking
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspLinkFactory - @Singleton CameraLinkFactory for RTSP; open() applies the checks of its contract in order.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 1: created. One session per camera enforced via compute()-swap
//     (ALREADY_OPEN refusal like TnpLinkFactory); URL parts come from the stored source row, the password from
//     the encrypted store — the P2pCredentials password field is only a fallback so an anonymous source (null
//     password) still opens (D-02 allows empty credentials).
// END_CHANGE_SUMMARY

@Singleton
open class RtspLinkFactory @Inject constructor(
    private val repo: RtspSourcesRepository,
    private val config: RtspConfig = RtspConfig(),
) : CameraLinkFactory {

    private val registry = ConcurrentHashMap<String, RtspCameraLink>()

    // START_CONTRACT: open
    //   PURPOSE: Create the one RTSP session object for a source, or a typed refusal.
    //   INPUTS: { credentials: P2pCredentials - deviceId "rtsp:<uuid>"; options: LinkOptions }
    //   OUTPUTS: { CameraLink - checks in order:
    //     1. transport != RTSP -> Failed(UNSUPPORTED_TRANSPORT, 0)
    //     2. deviceId without the "rtsp:" prefix -> Failed(NO_CREDENTIALS, 0)
    //     3. unknown source id (row missing) -> Failed(NO_CREDENTIALS, 0)
    //     4. a link for credentials.deviceId still open -> Failed(ALREADY_OPEN, 0)
    //     5. else a new idle RtspCameraLink (start(sink); always close it) }
    //   SIDE_EFFECTS: step 3 reads Room + encrypted prefs once (blocking, off the hot path — callers open links
    //     from the supervisor on the io dispatcher); one BLOCK_OPEN_LINK log line per call, value-free.
    //   LINKS: M-RTSP-LINK, RtspSourcesRepository.credentialsFor, TnpLinkFactory.open (shape precedent)
    // END_CONTRACT: open
    open override fun open(credentials: P2pCredentials, options: LinkOptions): CameraLink {
        // START_BLOCK_OPEN_LINK
        if (credentials.transport != TransportType.RTSP) {
            return refuse(credentials, LinkError(LinkErrorKind.UNSUPPORTED_TRANSPORT, 0))
        }
        if (!credentials.deviceId.startsWith(RtspSourcesRepository.DEVICE_ID_PREFIX)) {
            return refuse(credentials, LinkError(LinkErrorKind.NO_CREDENTIALS, 0))
        }
        val pair = runCatching { runBlocking { repo.credentialsFor(credentials.deviceId) } }.getOrNull()
        if (pair == null) {
            return refuse(credentials, LinkError(LinkErrorKind.NO_CREDENTIALS, 0))
        }
        val (source, storedPassword) = pair
        // Store wins; the credentials-carried password is a fallback (anonymous sources keep working).
        val password = storedPassword ?: credentials.password
        var created: RtspCameraLink? = null
        registry.compute(credentials.deviceId) { _, existing ->
            existing ?: RtspCameraLink(
                deviceId = credentials.deviceId,
                host = source.host,
                port = source.port,
                path = source.path,
                username = source.username,
                password = password,
                config = config,
                transportType = TransportType.RTSP,
                onClosed = { link -> registry.remove(link.deviceId, link) },
            ).also { created = it }
        }
        val link = created ?: return refuse(credentials, LinkError(LinkErrorKind.ALREADY_OPEN, 0))
        Timber.d("[Rtsp][factory][BLOCK_OPEN_LINK] cam=%s transport=RTSP result=started", camTag(credentials.deviceId))
        return link
        // END_BLOCK_OPEN_LINK
    }

    private fun refuse(credentials: P2pCredentials, error: LinkError): CameraLink {
        Timber.d(
            "[Rtsp][factory][BLOCK_OPEN_LINK] cam=%s transport=%s result=%s",
            camTag(credentials.deviceId), credentials.transport, error.kind.name,
        )
        return FailedLink(credentials.deviceId, error)
    }

    // Hashed display token — deviceId is a UUID, never logged raw (T-13-05).
    private fun camTag(deviceId: String): String = Integer.toHexString(deviceId.hashCode())
}
