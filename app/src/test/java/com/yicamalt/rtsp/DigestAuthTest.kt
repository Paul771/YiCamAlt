// FILE: DigestAuthTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM unit tests for the RTSP digest/basic Authorization builder (RTSP-02, plan 13-01 Task 1).
//   SCOPE: RFC 7616 §3.9.1 published vectors + RFC 2617 legacy vector, qop-less form, SHA-256, stale retry
//     signal, challenge preference parsing, Basic fallback.
//   DEPENDS: DigestAuth (com.yicamalt.rtsp)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   DigestAuthTest - test class; fixtures are SYNTH domains per RedactionScanner conventions.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-01 Task 1 (RED): failing tests written before DigestAuth exists.
//     INVARIANT: fixture values are the published RFC vectors (public data), never real camera material.
// END_CHANGE_SUMMARY

class DigestAuthTest {

    // START_BLOCK_FIXTURES
    // RFC 2617 §3.5 legacy example (MD5, both qop forms verified against it).
    private val rfc2617Challenge =
        "Digest realm=\"testrealm@host.com\", qop=\"auth\", " +
            "nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", " +
            "opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""

    // RFC 7616 §3.9.1 published example (password "Circle of Life" — one space, lower-case o, per the RFC text).
    private val rfc7616Md5Challenge =
        "Digest realm=\"http-auth@example.org\", qop=\"auth\", algorithm=MD5, " +
            "nonce=\"7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v\", " +
            "opaque=\"FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS\""
    private val rfc7616Sha256Challenge =
        "Digest realm=\"http-auth@example.org\", qop=\"auth\", algorithm=SHA-256, " +
            "nonce=\"7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v\", " +
            "opaque=\"FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS\""
    private const val CNONCE_7616 = "f2/wE4q74E6zIJEtWaHKaf5wv/H5QzzpXusqGemxURZJ"
    // END_BLOCK_FIXTURES

    @Test
    fun `rfc 7616 md5 vector produces published response and full header`() {
        val c = DigestAuth.parseChallenge(rfc7616Md5Challenge)!!
        assertEquals("MD5", c.algorithm)
        val header = DigestAuth.buildAuthorization(
            challenge = c, method = "GET", requestUri = "/dir/index.html",
            username = "Mufasa", password = "Circle of Life",
            cnonceHex = CNONCE_7616, nc = 1,
        )
        assertTrue(header.startsWith("Digest "))
        assertTrue(header.contains("username=\"Mufasa\""))
        assertTrue(header.contains("realm=\"http-auth@example.org\""))
        assertTrue(header.contains("uri=\"/dir/index.html\""))
        assertTrue(header.contains("nonce=\"7ypf/xlj9XXwfDPEoM4URrv/xwf94BcCAzFZH4GiTo0v\""))
        assertTrue(header.contains("nc=00000001"))
        assertTrue(header.contains("cnonce=\"$CNONCE_7616\""))
        assertTrue(header.contains("qop=auth"))
        assertTrue(header.contains("response=\"8ca523f5e9506fed4657c9700eebdbec\""))
        assertTrue(header.contains("opaque=\"FQhe/qaU925kfnzjCev0ciny7QMkPqMAFRtzCUYo5tdS\""))
    }

    @Test
    fun `rfc 7616 sha-256 vector produces published 64-hex response`() {
        val c = DigestAuth.parseChallenge(rfc7616Sha256Challenge)!!
        assertEquals("SHA-256", c.algorithm)
        val header = DigestAuth.buildAuthorization(
            challenge = c, method = "GET", requestUri = "/dir/index.html",
            username = "Mufasa", password = "Circle of Life",
            cnonceHex = CNONCE_7616, nc = 1,
        )
        assertTrue(
            header.contains("response=\"753927fa0e85d155564e2e272a28d1802ca10daf4496794697cf8db5856cb6c1\""),
            "SHA-256 published vector missing",
        )
    }

    @Test
    fun `legacy rfc 2617 vector works in both qop and qop-less forms`() {
        val c = DigestAuth.parseChallenge(rfc2617Challenge)!!
        val withQop = DigestAuth.buildAuthorization(
            challenge = c, method = "GET", requestUri = "/dir/index.html",
            username = "Mufasa", password = "Circle Of Life",
            cnonceHex = "0a4f113b", nc = 1,
        )
        assertTrue(withQop.contains("response=\"6629fae49393a05397450978507c4ef1\""))

        val qopLess = DigestAuth.parseChallenge(
            "Digest realm=\"testrealm@host.com\", nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\""
        )!!
        assertTrue(qopLess.qop.isNullOrEmpty())
        val legacy = DigestAuth.buildAuthorization(
            challenge = qopLess, method = "GET", requestUri = "/dir/index.html",
            username = "Mufasa", password = "Circle Of Life",
            cnonceHex = "0a4f113b", nc = 1,
        )
        assertTrue(legacy.contains("response=\"670fd8c2df070c60b045671b8b24ff02\""))
        assertFalse(legacy.contains("qop="))
    }

    @Test
    fun `parseChallenge tolerates quoted commas bare tokens and rejects other schemes`() {
        val c = DigestAuth.parseChallenge(
            "Digest realm=\"a,b\", nonce=dcd98b7102dd2f0e8b11d0f600bfb0c093, domain=\"x y\", stale=true"
        )!!
        assertEquals("a,b", c.realm)
        assertEquals("dcd98b7102dd2f0e8b11d0f600bfb0c093", c.nonce)
        assertTrue(c.stale)
        assertNull(DigestAuth.parseChallenge("Basic realm=\"cam\""))
        assertNull(DigestAuth.parseChallenge("Bearer token=abc"))
        assertNull(DigestAuth.parseChallenge(""))
    }

    @Test
    fun `multiple challenges prefer strongest scheme`() {
        val best = DigestAuth.bestChallenge(listOf(rfc2617Challenge, rfc7616Sha256Challenge, "Basic realm=\"x\""))!!
        assertEquals("SHA-256", best.algorithm)
        val md5Only = DigestAuth.bestChallenge(listOf(rfc7616Md5Challenge, "Basic realm=\"x\""))!!
        assertEquals("MD5", md5Only.algorithm)
        // qop=auth preferred over a qop-less variant of the same algorithm.
        val qopPref = DigestAuth.bestChallenge(
            listOf(
                "Digest realm=\"r\", nonce=\"n1\", algorithm=MD5",
                "Digest realm=\"r\", nonce=\"n2\", algorithm=MD5, qop=\"auth\"",
            )
        )!!
        assertEquals("n2", qopPref.nonce)
        assertNull(DigestAuth.bestChallenge(listOf("Basic realm=\"x\"")))
    }

    @Test
    fun `stale challenge signals retry without wrong-password classification`() {
        val previous = DigestAuth.parseChallenge(rfc2617Challenge)!!
        val stale = DigestAuth.parseChallenge(
            "Digest realm=\"testrealm@host.com\", qop=\"auth\", nonce=\"freshnonce1234567890ab\", stale=TRUE"
        )!!
        assertTrue(stale.stale)
        assertTrue(DigestAuth.shouldRetry(stale, previous))
        val freshButWrongRealm = DigestAuth.parseChallenge(
            "Digest realm=\"other\", qop=\"auth\", nonce=\"freshnonce1234567890ab\""
        )!!
        assertFalse(DigestAuth.shouldRetry(freshButWrongRealm, previous))
    }

    @Test
    fun `basic authorization encodes credentials and rejects empty ones`() {
        assertEquals("Basic " + java.util.Base64.getEncoder().encodeToString("user:pass".toByteArray()),
            DigestAuth.basicAuthorization("user", "pass"))
        assertNull(DigestAuth.basicAuthorization(null, null))
        assertNull(DigestAuth.basicAuthorization("", ""))
    }
}
