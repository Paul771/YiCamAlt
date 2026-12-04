// FILE: DigestAuth.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: WWW-Authenticate challenge parsing and Digest/Basic Authorization header building for the
//     in-house RTSP client (RFC 7616 over the RFC 2617 profile, RTSP-02).
//   SCOPE: parseChallenge / bestChallenge / buildAuthorization (MD5, MD5-sess, SHA-256, SHA-256-sess;
//     qop=auth and qop-less legacy forms) / shouldRetry (stale signal) / basicAuthorization. No networking,
//     no state beyond a pure function set — the caller (RtspClient, plan 13-02) owns nonce/nc bookkeeping.
//   DEPENDS: RtspTypes (none used directly), JDK MessageDigest only — android-free by contract.
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, T-13-02
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   REDACTION INVARIANT (T-13-02): this module NEVER logs raw WWW-Authenticate headers, nonces, or
//     Authorization values (nonce runs are >=10 digits and password= kv shapes trip test/RedactionScanner).
//     Log lines from callers must be value-free: result=ok|unauthorized algorithm=... qop=... tokens only.
//   CREDENTIAL INVARIANT (D-03): credentials arrive as separate username/password fields, never embedded in
//     requestUri. Blank-or-null both -> caller skips the header entirely (anonymous cameras).
//   RETRY SEMANTICS: shouldRetry(challenge, previous) == true only when challenge.stale (fresh nonce, same
//     realm): retry WITHOUT wrong-password classification. A second 401 with stale=false after one authorized
//     retry is credential-exhausted -> Unauthorized. The nc counter/exhaustion loop lives in RtspClient;
//     this object stays stateless so the counter semantics stay testable at call sites.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

// START_MODULE_MAP
//   DigestChallenge - parsed challenge fields (realm, nonce, opaque, stale, algorithm, qop); toString value-free.
//   DigestAuth - object: parseChallenge(header), bestChallenge(headers), shouldRetry(next, previous),
//     buildAuthorization(challenge, method, requestUri, username, password, cnonceHex, nc), basicAuthorization.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-01 Task 1 (GREEN): RFC 7616 §3.9.1 + RFC 2617 vectors pass.
//     uri= selection follows RESEARCH Q2#2: HA2 and the sent uri use the request URI (the practical camera
//     convention); both forms exercised in tests via fixed inputs.
// END_CHANGE_SUMMARY

// One parsed Digest challenge. Value-free toString: nonce/opaque are secret-shaped material (T-13-02).
data class DigestChallenge(
    val realm: String?,
    val nonce: String,
    val opaque: String?,
    val stale: Boolean,
    val algorithm: String, // normalized upper: MD5 | MD5-SESS | SHA-256 | SHA-256-SESS
    val qop: Set<String>, // e.g. {"auth","auth-int"}; empty = qop-less legacy form
) {
    override fun toString() = "DigestChallenge(algorithm=$algorithm, qop=${qop.size}, stale=$stale)"
}

object DigestAuth {

    private val SUPPORTED = listOf("SHA-256", "SHA-256-SESS", "MD5", "MD5-SESS")

    // START_CONTRACT: parseChallenge
    //   PURPOSE: Parse one WWW-Authenticate header value into a DigestChallenge.
    //   INPUTS: { header: String - e.g. 'Digest realm="x", nonce="y", qop="auth"' }
    //   OUTPUTS: { DigestChallenge? - null when not a Digest scheme, nonce missing, or algorithm unsupported }
    //   SIDE_EFFECTS: none
    //   LINKS: fn-bestChallenge
    // END_CONTRACT: parseChallenge
    fun parseChallenge(header: String): DigestChallenge? {
        // START_BLOCK_PARSE_CHALLENGE
        val trimmed = header.trim()
        if (!trimmed.startsWith("digest", ignoreCase = true)) return null
        val params = parseParams(trimmed.substring(6)) ?: return null
        val nonce = params["nonce"] ?: return null
        val algorithmRaw = (params["algorithm"] ?: "MD5").uppercase(Locale.ROOT)
        if (algorithmRaw !in SUPPORTED) return null // unknown algorithm -> ignore challenge per RFC 7616 §3.3
        val qop = (params["qop"] ?: "").split(',', ' ')
            .map { it.trim() }.filter { it.isNotEmpty() }.toCollection(LinkedHashSet())
        return DigestChallenge(
            realm = params["realm"],
            nonce = nonce,
            opaque = params["opaque"],
            stale = params["stale"].equals("true", ignoreCase = true),
            algorithm = algorithmRaw,
            qop = qop,
        )
        // END_BLOCK_PARSE_CHALLENGE
    }

    // START_CONTRACT: bestChallenge
    //   PURPOSE: Pick the strongest supported challenge from multiple WWW-Authenticate lines.
    //   INPUTS: { headers: List<String> - raw header values }
    //   OUTPUTS: { DigestChallenge? - preference SHA-256 > MD5, qop=auth > qop-less; null when none usable }
    //   SIDE_EFFECTS: none
    //   LINKS: fn-parseChallenge
    // END_CONTRACT: bestChallenge
    fun bestChallenge(headers: List<String>): DigestChallenge? {
        // START_BLOCK_PICK_BEST_CHALLENGE
        val parsed = headers.mapNotNull(::parseChallenge)
        return parsed.maxWithOrNull(
            compareBy({ SUPPORTED.indexOf(it.algorithm) * -1 }, { if ("auth" in it.qop) 1 else 0 })
        )
        // END_BLOCK_PICK_BEST_CHALLENGE
    }

    // START_CONTRACT: shouldRetry
    //   PURPOSE: Stale-nonce retry signal: repeat the request with the fresh nonce WITHOUT treating it as a
    //     wrong-password failure (RESEARCH Q2#3).
    //   INPUTS: { challenge: DigestChallenge - new 401 challenge; previous: DigestChallenge? - last used }
    //   OUTPUTS: { Boolean - true only when challenge.stale && same realm && nonce changed }
    //   SIDE_EFFECTS: none
    //   LINKS: fn-parseChallenge
    // END_CONTRACT: shouldRetry
    fun shouldRetry(challenge: DigestChallenge, previous: DigestChallenge?): Boolean =
        challenge.stale && previous != null && challenge.nonce != previous.nonce && challenge.realm == previous.realm

    // START_CONTRACT: buildAuthorization
    //   PURPOSE: Build the Digest Authorization header for one request.
    //   INPUTS: { challenge, method ("DESCRIBE"...), requestUri (no credentials, D-03), username, password,
    //     cnonceHex (client-chosen; injected for deterministic tests), nc (1-based nonce count) }
    //   OUTPUTS: { String - 'Digest username=..., realm=..., nonce=..., uri=..., response=...' with qop/nc/cnonce
    //     present only for qop=auth; opaque passed through when the challenge carried it }
    //   SIDE_EFFECTS: none
    //   LINKS: fn-parseChallenge, M-RTSP-CORE
    // END_CONTRACT: buildAuthorization
    fun buildAuthorization(
        challenge: DigestChallenge,
        method: String,
        requestUri: String,
        username: String,
        password: String,
        cnonceHex: String,
        nc: Int,
    ): String {
        // START_BLOCK_BUILD_DIGEST_RESPONSE
        val sess = challenge.algorithm.endsWith("-SESS")
        val baseAlgo = challenge.algorithm.removeSuffix("-SESS")
        val algoName = if (baseAlgo == "SHA-256") "SHA-256" else "MD5"
        val digest = MessageDigest.getInstance(algoName)
        fun h(s: String): ByteArray {
            val d = digest.clone() as MessageDigest
            d.update(s.toByteArray(Charsets.UTF_8))
            return d.digest()
        }
        fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

        val ha1Plain = h("$username:${challenge.realm ?: ""}:$password")
        val ha1 = if (!sess) ha1Plain else h("${hex(ha1Plain)}:${challenge.nonce}:$cnonceHex")
        val ha2 = h("$method:$requestUri")

        val useQop = "auth" in challenge.qop
        val response = if (useQop) {
            val ncStr = "%08x".format(nc)
            hex(h("${hex(ha1)}:${challenge.nonce}:$ncStr:$cnonceHex:auth:${hex(ha2)}"))
        } else {
            hex(h("${hex(ha1)}:${challenge.nonce}:${hex(ha2)}"))
        }
        // END_BLOCK_BUILD_DIGEST_RESPONSE

        // START_BLOCK_ASSEMBLE_HEADER
        val parts = mutableListOf(
            "Digest username=\"${escape(username)}\"",
            "realm=\"${escape(challenge.realm ?: "")}\"",
            "nonce=\"${escape(challenge.nonce)}\"",
            "uri=\"${escape(requestUri)}\"",
            "algorithm=${if (baseAlgo == "SHA-256") "SHA-256" else "MD5"}${if (sess) "-sess" else ""}",
        )
        if (useQop) {
            parts += "qop=auth"
            parts += "nc=%08x".format(nc)
            parts += "cnonce=\"${escape(cnonceHex)}\""
        }
        parts += "response=\"$response\""
        challenge.opaque?.let { parts += "opaque=\"${escape(it)}\"" }
        return parts.joinToString(", ")
        // END_BLOCK_ASSEMBLE_HEADER
    }

    // START_CONTRACT: basicAuthorization
    //   PURPOSE: Basic fallback header (some old cameras announce only Basic, RESEARCH Q2#4).
    //   INPUTS: { username: String?, password: String? }
    //   OUTPUTS: { String? - "Basic base64(user:pass)", null when both blank/absent (caller sends anonymous) }
    //   SIDE_EFFECTS: none
    //   LINKS: T-13-02 (value never logged)
    // END_CONTRACT: basicAuthorization
    fun basicAuthorization(username: String?, password: String?): String? {
        if (username.isNullOrEmpty() && password.isNullOrEmpty()) return null
        val raw = "${username ?: ""}:${password ?: ""}"
        return "Basic " + Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    // Parameter list parser: key=value with quoted-string or bare-token values; quoted commas survive.
    // Returns null on unparseable junk (never throws — hostile input path, T-13-03 sibling rule).
    private fun parseParams(s: String): Map<String, String>? {
        // START_BLOCK_PARSE_PARAMS
        val out = LinkedHashMap<String, String>()
        var i = 0
        while (i < s.length) {
            while (i < s.length && (s[i] == ',' || s[i].isWhitespace())) i++
            val keyStart = i
            while (i < s.length && s[i] != '=') i++
            if (i >= s.length) break
            val key = s.substring(keyStart, i).trim().lowercase(Locale.ROOT)
            i++ // skip '='
            while (i < s.length && s[i].isWhitespace()) i++
            val value: String
            if (i < s.length && s[i] == '"') {
                i++
                val sb = StringBuilder()
                while (i < s.length && s[i] != '"') {
                    if (s[i] == '\\' && i + 1 < s.length) { sb.append(s[i + 1]); i += 2 } else { sb.append(s[i]); i++ }
                }
                if (i >= s.length) return null // unterminated quote
                i++ // skip closing quote
                value = sb.toString()
            } else {
                val valStart = i
                while (i < s.length && s[i] != ',') i++
                value = s.substring(valStart, i).trim()
            }
            if (key.isNotEmpty()) out[key] = value
        }
        return out
        // END_BLOCK_PARSE_PARAMS
    }

    private fun escape(v: String): String = v.replace("\\", "\\\\").replace("\"", "\\\"")
}
