// FILE: RtspCredentialStore.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Only persistence path for RTSP source passwords: EncryptedSharedPreferences in a DEDICATED prefs
//     file yicamalt_rtsp (T-13-07, D-04). Mirrors the EncryptedP2pCredentialStore Keystore setup exactly — new
//     file name, per-key API only.
//   SCOPE: RtspCredentialStore contract (putPassword / getPassword / removePassword / clear), the production
//     encrypted store, an in-memory store for JVM tests. Nothing here touches Room.
//   THE TRAP THIS FILE EXISTS TO AVOID (RESEARCH Q5#5): EncryptedP2pCredentialStore.replaceAll() runs
//     edit().clear() over the WHOLE yicamalt_p2p file on every cloud refresh — writing RTSP secrets through
//     that store would erase them with each refresh. Hence a separate file AND a per-key write API: no put or
//     remove path may ever call editor.clear() (only the explicit user-facing clear() does).
//   DEPENDS: none (Android Keystore via androidx.security)
//   LINKS: M-RTSP-SOURCES, V-M-RTSP-SOURCES, T-13-07, plan 13-03 Task 2
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspCredentialStore - putPassword(id, pass?) / getPassword(id) / removePassword(id) / clear().
//   InMemoryRtspCredentialStore - process-memory implementation (JVM tests, previews).
//   EncryptedRtspCredentialStore - production store over encrypted prefs file yicamalt_rtsp, key prefix rtsp:.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-03 Task 2: created. Logs are count-only ([Rtsp][creds][BLOCK_PUT_CREDS]);
//     ids and values never appear in a log line. Keystore behavior itself is device-verified (Phase 1 precedent).
// END_CHANGE_SUMMARY

interface RtspCredentialStore {
    /** Store one source's password; null removes it (per-key semantics, never a bulk rewrite). */
    fun putPassword(id: String, password: String?)

    fun getPassword(id: String): String?

    fun removePassword(id: String)

    /** Explicit full wipe (user-initiated reset only). Cloud refresh NEVER calls this. */
    fun clear()
}

/** Process-memory store for JVM tests. Atomic map swap mirrors the P2P in-memory twin. */
class InMemoryRtspCredentialStore : RtspCredentialStore {

    @Volatile
    private var byId: Map<String, String> = emptyMap()

    /** Test visibility into stored keys (count/emptiness assertions; values stay readable only via getPassword). */
    val storedIds: Set<String> get() = byId.keys.toSet()

    override fun putPassword(id: String, password: String?) {
        byId = if (password == null) byId - id else byId + (id to password)
    }

    override fun getPassword(id: String): String? = byId[id]

    override fun removePassword(id: String) {
        byId = byId - id
    }

    override fun clear() {
        byId = emptyMap()
    }
}

@Singleton
class EncryptedRtspCredentialStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : RtspCredentialStore {

    // START_BLOCK_INIT_RTSP_PREFS
    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        // Same schemes as EncryptedP2pCredentialStore (lines 137-151 of P2pCredentialStore.kt), dedicated file.
        EncryptedSharedPreferences.create(
            context, PREFS_FILE, masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
    // END_BLOCK_INIT_RTSP_PREFS

    override fun putPassword(id: String, password: String?) {
        // START_BLOCK_PUT_CREDS
        // Per-key editor write ONLY. No editor.clear() here by construction (the replaceAll trap, T-13-07).
        val editor = prefs.edit()
        if (password == null) editor.remove(KEY_PREFIX + id) else editor.putString(KEY_PREFIX + id, password)
        val stored = editor.commit()
        if (stored) {
            Timber.d("[Rtsp][creds][BLOCK_PUT_CREDS] op=${if (password == null) "remove" else "put"} ok=true")
        } else {
            Timber.w("[Rtsp][creds][BLOCK_PUT_CREDS] op=put ok=false code=RTSP_STORE_FAILED")
        }
        // END_BLOCK_PUT_CREDS
    }

    override fun getPassword(id: String): String? = prefs.getString(KEY_PREFIX + id, null)

    override fun removePassword(id: String) = putPassword(id, null)

    @Synchronized
    override fun clear() {
        prefs.edit().clear().commit()
    }

    internal companion object {
        /** Structural gate target (test scenario_3): the isolated file name (RESEARCH Q5#5). */
        const val PREFS_FILE = "yicamalt_rtsp"
        const val KEY_PREFIX = "rtsp:"
    }
}
