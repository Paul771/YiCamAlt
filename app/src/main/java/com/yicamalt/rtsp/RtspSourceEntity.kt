// FILE: RtspSourceEntity.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Room row for ONE user-owned RTSP source (name + structured URL parts). First user-data table in the
//     project — lives in RtspSourceDatabase (separate file yicamalt_rtsp.db), never in the YiDatabase cache.
//   SCOPE: id (UUID PK), name, scheme, host, port, path, username, createdAtMs, updatedAtMs. NO password column
//     (D-04 / SEC-04): the secret lives only in RtspCredentialStore (encrypted prefs yicamalt_rtsp).
//   DEPENDS: none (pure Room annotations)
//   LINKS: M-RTSP-SOURCES, V-M-RTSP-SOURCES, plan 13-03 Task 1, D-04, D-09
//   ROLE: DATA
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import androidx.room.Entity
import androidx.room.PrimaryKey

// START_MODULE_MAP
//   RtspSourceEntity - rtsp_sources row keyed by a UUID string id; toString() is flag-only (host redacted).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-03 Task 1: created.
//     INVARIANT (D-04/SEC-04): no field named password/pass/token may ever be added here — the credential's only
//     durable home is RtspCredentialStore. INVARIANT (T-13-09): toString() prints host as ██ and never a raw IP
//     or userinfo (RedactionScanner IPv4 rule); scheme/port are safe shape information.
//     rtsps:// is a reserved scheme value but out of scope this phase (plan text).
// END_CHANGE_SUMMARY

@Entity(tableName = "rtsp_sources")
data class RtspSourceEntity(
    /** Stable UUID; also the deviceId convention "rtsp:<id>" consumed by plans 13-04/13-05. */
    @PrimaryKey val id: String,
    val name: String,
    /** "rtsp" today; "rtsps" reserved (out of scope). */
    val scheme: String,
    val host: String,
    val port: Int = 554,
    /** Leading slash kept verbatim; empty path normalizes to "/" at the repository boundary. */
    val path: String,
    val username: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    // T-13-09: flag-only rendering — host never printed (IPv4 redaction rule), username presence only.
    override fun toString(): String =
        "RtspSourceEntity(id=$id, name=$name, scheme=$scheme, host=██, port=$port, path=$path, " +
            "hasUsername=${username != null})"
}
