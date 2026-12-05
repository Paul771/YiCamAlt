// FILE: RtspSourcesRepository.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: CRUD facade over the RTSP persistence pair — user-owned row in RtspSourceDatabase (separate file,
//     never wiped by cloud code) + password in RtspCredentialStore (encrypted prefs yicamalt_rtsp). The single
//     entry point plans 13-04/13-05 use to add/edit/delete/list sources and to resolve credentials by deviceId.
//   SCOPE: URL parsing (userinfo extracted per D-03), display-URL building WITHOUT userinfo, entity+secret
//     pairing on add/update/delete, list() as a Flow, credentialsFor(deviceId) helper. No network, no probe
//     (D-05 probe lives in the 13-04 add-flow VM before calling add()).
//   DEPENDS: M-RTSP-SOURCES (RtspSourceDao, RtspCredentialStore), camera/TransportType not referenced here
//   LINKS: M-RTSP-SOURCES, V-M-RTSP-SOURCES, D-02..D-09, T-13-07..T-13-09, plan 13-03 Task 2
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.TransportType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspSource - domain value (id/name/url-without-userinfo/scheme/host/port/path/username/deviceId), flag-only toString.
//   RtspUrlParts - parse outcome of one rtsp URL (scheme/host/port/path/username/password).
//   parseRtspUrl(url, fallbackUser, fallbackPass) - tolerant parser; null when unusable (BadUrl shape).
//   buildDisplayUrl(scheme, host, port, path) - scheme://host[:port]path without userinfo (D-03).
//   RtspSourcesRepository - list / add / update / delete / credentialsFor over dao + store.
//   RtspSource.toCameraInfo() - shared UI mapping (13-05; camera list + grid merge through one truth).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-05 Task 2: test-seam constructors (nullable dao/store fields + no-arg) so
//     GridViewModelTest injects an open-class flow-double without Room/prefs (13-04 precedent); the real @Inject
//     binding is unchanged. Shared RtspSource.toCameraInfo() mapper extracted here (grid + list reuse).
//   PREVIOUS: v0.1.1 - GSD plan 13-04 Task 3: class/list/delete made `open` — CameraListViewModelTest injects
//     a flow-double (JVM-only, no Room; DB survival stays proven by RtspPersistenceTest).
//   PREVIOUS: v0.1.0 - GSD plan 13-03 Task 2: created. Ordering invariant: writes put the ROW first, then the
//     SECRET ("atomically enough", secret last); delete removes the row then the secret. update password
//     semantics: null = KEEP existing, "" = CLEAR (documented in the contract below).
// END_CHANGE_SUMMARY

/** Domain view of one RTSP source. url is the reconstructed DISPLAY form — never carries userinfo (D-03). */
data class RtspSource(
    val id: String,
    val name: String,
    val url: String,
    val scheme: String,
    val host: String,
    val port: Int,
    val path: String,
    val username: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    /** Device identity convention consumed by plans 13-04/13-05 (credentials routing, live open). */
    val deviceId: String get() = "rtsp:$id"

    // T-13-09: flag-only — host never printed raw (IPv4 redaction rule).
    override fun toString(): String =
        "RtspSource(id=$id, name=$name, scheme=$scheme, host=██, port=$port, hasUsername=${username != null})"
}

/** Structured parts of one parsed rtsp URL, including any userinfo found (moved out of the URL per D-03). */
data class RtspUrlParts(
    val scheme: String,
    val host: String,
    val port: Int,
    val path: String,
    val username: String?,
    val password: String?,
) {
    override fun toString(): String =
        "RtspUrlParts(scheme=$scheme, host=██, port=$port, hasUser=${username != null}, hasPass=${password != null})"
}

// START_CONTRACT: parseRtspUrl
//   PURPOSE: Split an rtsp[s]://[user[:pass]@]host[:port][/path] URL into structured parts; credentials found
//     inline are returned separately so they can go to the encrypted store, never to Room or the display URL.
//   INPUTS: { url: String - raw input from the add form; fallbackUser/fallbackPass: String? - values typed in
//     the separate login/password fields, used when the URL carries no userinfo }
//   OUTPUTS: { RtspUrlParts? - null when the scheme is not rtsp/rtsps, host is blank, or port is not 1..65535 }
//   SIDE_EFFECTS: none; never logs (the input may contain a password)
//   LINKS: D-02, D-03, plan 13-04 (form feeds both URL and separate fields)
// END_CONTRACT: parseRtspUrl
fun parseRtspUrl(url: String, fallbackUser: String? = null, fallbackPass: String? = null): RtspUrlParts? {
    // START_BLOCK_PARSE_URL
    val schemeMatch = Regex("(?i)^(rtsps?)://").find(url.trim()) ?: return null
    val scheme = schemeMatch.value.substringBefore("://").lowercase()
    var rest = url.trim().substring(schemeMatch.range.last + 1)
    var username: String? = null
    var password: String? = null
    // Userinfo: everything before the first '@' that precedes the first '/'.
    val slash = rest.indexOf('/')
    val authorityEnd = if (slash < 0) rest.length else slash
    val at = rest.lastIndexOf('@', authorityEnd - 1)
    if (at >= 0) {
        val userinfo = rest.substring(0, at)
        rest = rest.substring(at + 1)
        val colon = userinfo.indexOf(':')
        if (colon < 0) {
            username = userinfo.decodePercent().ifBlank { null }
        } else {
            username = userinfo.substring(0, colon).decodePercent().ifBlank { null }
            password = userinfo.substring(colon + 1).decodePercent()
        }
    }
    val authority = rest.substringBefore('/', "")
    val path = "/" + rest.substringAfter('/', "")
    // IPv6 literals ([::1]) keep their brackets; only a trailing :port splits off (last colon after last bracket).
    val closeBracket = authority.lastIndexOf(']')
    val colon = authority.lastIndexOf(':')
    val hostPart: String
    val portPart: String?
    if (colon > closeBracket) {
        hostPart = authority.substring(0, colon)
        portPart = authority.substring(colon + 1)
    } else {
        hostPart = authority
        portPart = null
    }
    val defaultPort = if (scheme == "rtsps") 322 else 554
    val host = hostPart.ifBlank { return null }
    val port = portPart?.toIntOrNull()?.takeIf { it in 1..65535 } ?: if (portPart != null) return null else defaultPort
    if (username == null && !fallbackUser.isNullOrBlank()) username = fallbackUser
    if (password == null && !fallbackPass.isNullOrEmpty()) password = fallbackPass
    return RtspUrlParts(scheme, host, port, path, username, password)
    // END_BLOCK_PARSE_URL
}

private fun String.decodePercent(): String =
    runCatching { java.net.URLDecoder.decode(this, "UTF-8") }.getOrDefault(this)

// START_CONTRACT: buildDisplayUrl
//   PURPOSE: Reconstruct the safe display URL from stored parts (no userinfo, no password — D-03/T-13-09).
//   INPUTS: { scheme, host, port, path }
//   OUTPUTS: { String - scheme://host[:port]path; the default port for the scheme is omitted }
//   SIDE_EFFECTS: none
//   LINKS: RtspSource.url consumers (camera list badge rows, edit form prefill)
// END_CONTRACT: buildDisplayUrl
fun buildDisplayUrl(scheme: String, host: String, port: Int, path: String): String {
    val defaultPort = if (scheme == "rtsps") 322 else 554
    val portPart = if (port == defaultPort) "" else ":$port"
    return "$scheme://$host$portPart$path"
}

// START_CONTRACT: toCameraInfo
//   PURPOSE: Shared domain -> UI mapping of one RTSP source (plan 13-05 Task 2 extraction; CameraListViewModel
//     and GridViewModel both merge through this single truth).
//   INPUTS: { src: RtspSource }
//   OUTPUTS: { CameraInfo - deviceId "rtsp:<uuid>", model "RTSP", transport RTSP, online neutral true
//     (unknown until stream — RTSP-OFFLINE-01 deferred), ptzSupported false (D-12) }
//   SIDE_EFFECTS: none
//   LINKS: M-CAMERA-LIST (CameraInfo), plan 13-04 merge, plan 13-05 grid merge
// END_CONTRACT: toCameraInfo
fun RtspSource.toCameraInfo(): CameraInfo = CameraInfo(
    deviceId = deviceId, // "rtsp:<uuid>" — resolves via RtspCredentialsSource
    name = name,
    model = "RTSP",
    // Unknown until the stream opens (no offline alerting this phase — deferred RTSP-OFFLINE-01); neutral.
    online = true,
    streamUrl = url, // display URL without userinfo (D-03)
    transport = TransportType.RTSP,
    ptzSupported = false,
)

@Singleton
open class RtspSourcesRepository @Inject constructor(
    private val dao: RtspSourceDao?,
    private val store: RtspCredentialStore?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    // Test-seam constructors (13-05 GridViewModelTest precedent — open-class flow-double without Room/prefs):
    // the real bindings always go through the two-arg @Inject constructor above.
    internal constructor(dao: RtspSourceDao, store: RtspCredentialStore) : this(dao as RtspSourceDao?, store, Dispatchers.IO)
    internal constructor() : this(null, null, Dispatchers.IO)

    private fun requireDao(): RtspSourceDao = checkNotNull(dao) { "RtspSourceDao not bound" }
    private fun requireStore(): RtspCredentialStore = checkNotNull(store) { "RtspCredentialStore not bound" }

    // START_CONTRACT: list
    //   PURPOSE: All RTSP sources as domain values, creation order (merged camera list keeps it).
    //   INPUTS: { none }
    //   OUTPUTS: { Flow<List<RtspSource>> - reads the SECOND database only; survives every cloud refresh (D-09) }
    //   SIDE_EFFECTS: none
    //   LINKS: M-UI-CAMERALIST (plan 13-04 merge)
    // END_CONTRACT: list
    open fun list(): Flow<List<RtspSource>> = requireDao().observeAll().map { rows -> rows.map(::toDomain) }

    // START_CONTRACT: add
    //   PURPOSE: Persist one source: row first, then the secret (key_links ordering).
    //   INPUTS: { name: String; url: String - raw form input, may carry userinfo (parsed out, D-03);
    //     username / password: String? - separate form fields (fallbacks when the URL has no userinfo) }
    //   OUTPUTS: { RtspSource? - null when the URL is unusable (caller shows BadUrl, nothing is written) }
    //   SIDE_EFFECTS: one Room insert into rtsp_sources + one per-key encrypted-prefs write; count-only log
    //   LINKS: D-02, D-04, D-05 (probe happens BEFORE this call in the add VM), T-13-07
    // END_CONTRACT: add
    suspend fun add(name: String, url: String, username: String?, password: String?): RtspSource? {
        val parts = parseRtspUrl(url, username, password) ?: run {
            Timber.w("[Rtsp][repo][BLOCK_ADD_SOURCE] result=bad-url")
            return null
        }
        return withContext(io) {
            val now = System.currentTimeMillis()
            val id = UUID.randomUUID().toString()
            requireDao().insert(
                RtspSourceEntity(
                    id = id, name = name, scheme = parts.scheme, host = parts.host, port = parts.port,
                    path = parts.path.ifEmpty { "/" }, username = parts.username,
                    createdAtMs = now, updatedAtMs = now,
                ),
            )
            requireStore().putPassword(id, parts.password)
            Timber.d("[Rtsp][repo][BLOCK_ADD_SOURCE] result=ok scheme=${parts.scheme} port=${parts.port}")
            RtspSource(
                id = id, name = name, url = buildDisplayUrl(parts.scheme, parts.host, parts.port, parts.path.ifEmpty { "/" }),
                scheme = parts.scheme, host = parts.host, port = parts.port, path = parts.path.ifEmpty { "/" },
                username = parts.username, createdAtMs = now, updatedAtMs = now,
            )
        }
    }

    // START_CONTRACT: update
    //   PURPOSE: Rewrite entity + secret of one source (edit flow, D-07).
    //   INPUTS: { id; name; url; username; password: String? - SEMANTICS: null = KEEP the existing secret,
    //     "" (blank) = CLEAR it, non-blank = replace }
    //   OUTPUTS: { RtspSource? - null when the id is unknown or the URL is unusable (nothing rewritten) }
    //   SIDE_EFFECTS: one Room update + at most one per-key prefs write (only when password param is non-null);
    //     count-only log
    //   LINKS: D-07, T-13-07
    // END_CONTRACT: update
    suspend fun update(id: String, name: String, url: String, username: String?, password: String?): RtspSource? {
        val parts = parseRtspUrl(url, username, password?.takeIf { it.isNotEmpty() }) ?: return null
        return withContext(io) {
            val existing = requireDao().getById(id) ?: return@withContext null
            val updated = existing.copy(
                name = name, scheme = parts.scheme, host = parts.host, port = parts.port,
                path = parts.path.ifEmpty { "/" }, username = parts.username,
                updatedAtMs = System.currentTimeMillis(),
            )
            requireDao().update(updated)
            // Secret LAST; null means keep, "" means clear (putPassword(null) removes the key).
            if (password != null) requireStore().putPassword(id, password.ifEmpty { null })
            Timber.d("[Rtsp][repo][BLOCK_UPDATE_SOURCE] result=ok changedHost=${existing.host != parts.host}")
            toDomain(updated)
        }
    }

    // START_CONTRACT: delete
    //   PURPOSE: Remove a source completely: row AND secret (D-07 long-press delete).
    //   INPUTS: { id: String }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: one Room delete + one per-key prefs remove; count-only log
    //   LINKS: D-07
    // END_CONTRACT: delete
    open suspend fun delete(id: String) = withContext(io) {
        requireDao().deleteById(id)
        requireStore().removePassword(id)
        Timber.d("[Rtsp][repo][BLOCK_DELETE_SOURCE] result=ok")
    }

    // START_CONTRACT: credentialsFor
    //   PURPOSE: Resolve the (source, password) pair behind a "rtsp:<uuid>" deviceId for the credentials port
    //     merge in plan 13-05 (supervisor/grid read credentials ONLY through P2pCredentialsSource).
    //   INPUTS: { deviceId: String - must start with the "rtsp:" prefix }
    //   OUTPUTS: { Pair<RtspSource, String?>? - null for foreign deviceIds or unknown ids; second element is
    //     the decrypted password or null when none was stored }
    //   SIDE_EFFECTS: none (reads Room + encrypted prefs)
    //   LINKS: M-STREAM-CORE (P2pCredentialsSource composition in 13-05), RESEARCH Q6 credentials routing
    // END_CONTRACT: credentialsFor
    suspend fun credentialsFor(deviceId: String): Pair<RtspSource, String?>? {
        if (!deviceId.startsWith(DEVICE_ID_PREFIX)) return null
        val id = deviceId.removePrefix(DEVICE_ID_PREFIX)
        return withContext(io) {
            val row = requireDao().getById(id) ?: return@withContext null
            toDomain(row) to requireStore().getPassword(id)
        }
    }

    internal companion object {
        const val DEVICE_ID_PREFIX = "rtsp:"
    }

    internal fun toDomain(e: RtspSourceEntity): RtspSource = RtspSource(
        id = e.id, name = e.name,
        url = buildDisplayUrl(e.scheme, e.host, e.port, e.path),
        scheme = e.scheme, host = e.host, port = e.port, path = e.path,
        username = e.username, createdAtMs = e.createdAtMs, updatedAtMs = e.updatedAtMs,
    )
}
