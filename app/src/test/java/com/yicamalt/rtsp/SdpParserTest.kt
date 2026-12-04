// FILE: SdpParserTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM golden-fixture tests for the RTSP SDP -> RtspMediaPlan parser (RTSP-02, plan 13-01 Task 2).
//   SCOPE: canonical H.264+AAC fixture, no-sprop tolerance, mode 0/1, multi-video first-track policy,
//     unsupported codec refusal (H265/MJPEG/aac-latm), malformed input totality, SizeLength variants.
//   DEPENDS: SdpParser (com.yicamalt.rtsp)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   SdpParserTest - test class; SDP fixtures use SYNTH hosts (loopback/synth domains only, RedactionScanner-safe).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-01 Task 2 (RED): failing tests written before SdpParser exists.
// END_CHANGE_SUMMARY

class SdpParserTest {

    // START_BLOCK_FIXTURES
    private val canonicalSdp = """
        v=0
        o=- 0 0 IN IP4 127.0.0.1
        s=SynthCam
        c=IN IP4 0.0.0.0
        t=0 0
        a=control:rtsp://synth.invalid/live
        m=video 0 RTP/AVP 96
        a=rtpmap:96 H264/90000
        a=fmtp:96 packetization-mode=1;profile-level-id=4d001f;sprop-parameter-sets=Z0LAAAWEBQgL,w4M8
        a=control:trackID=1
        m=audio 0 RTP/AVP 97
        a=rtpmap:97 MPEG4-GENERIC/16000/1
        a=fmtp:97 profile-level-id=1;mode=AAC-hbr;sizelength=13;indexlength=3;indexdeltalength=3;config=1408
        a=control:trackID=2
    """.trimIndent()

    // base64 of the two fixture NALs used below: Z0LAAAWEBQgL -> SPS-ish, w4M8 -> PPS-ish
    private val spsBytes = java.util.Base64.getDecoder().decode("Z0LAAAWEBQgL")
    private val ppsBytes = java.util.Base64.getDecoder().decode("w4M8")
    // END_BLOCK_FIXTURES

    @Test
    fun `canonical h264 plus aac sdp yields full media plan`() {
        val r = SdpParser.parse(canonicalSdp) as? SdpResult.Ok
        assertNotNull(r, "expected Ok, got $r")
        val v = r!!.plan.video
        assertEquals(96, v.payloadType)
        assertEquals(1, v.packetizationMode)
        assertEquals(90000, v.clockRate)
        assertEquals("trackID=1", v.control)
        assertEquals(2, v.csd.size)
        // csd entries carry the 4-byte Annex-B start code prefix (NalUtils.START_CODE).
        assertTrue(v.csd[0].toList() == (byteArrayOf(0, 0, 0, 1) + spsBytes).toList())
        assertTrue(v.csd[1].toList() == (byteArrayOf(0, 0, 0, 1) + ppsBytes).toList())
        val a = r.plan.audio!!
        assertEquals(97, a.payloadType)
        assertEquals(16000, a.sampleRateHz)
        assertEquals(1, a.channels)
        assertTrue(a.config.toList() == byteArrayOf(0x14, 0x08.toByte()).toList())
        assertEquals(13, a.sizeLength)
        assertEquals(3, a.indexLength)
        assertEquals("trackID=2", a.control)
        assertEquals(0, r.ignoredVideoTracks)
    }

    @Test
    fun `missing sprop yields empty csd and absent packetization-mode defaults to one`() {
        val sdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 profile-level-id=640c1f
            a=control:video
        """.trimIndent()
        val r = SdpParser.parse(sdp) as? SdpResult.Ok
        assertNotNull(r, "expected Ok, got $r")
        assertTrue(r!!.plan.video.csd.isEmpty())
        assertEquals(1, r.plan.video.packetizationMode) // tolerant default, documented in contract
        assertNull(r.plan.audio)
    }

    @Test
    fun `packetization mode zero marks single-nal-only`() {
        val sdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=fmtp:96 packetization-mode=0
            a=control:video
        """.trimIndent()
        val r = SdpParser.parse(sdp) as? SdpResult.Ok
        assertNotNull(r)
        assertEquals(0, r!!.plan.video.packetizationMode)
        assertTrue(r.plan.video.singleNalOnly)
    }

    @Test
    fun `first video track wins and the rest are counted ignored`() {
        val sdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:main
            m=video 0 RTP/AVP 98
            a=rtpmap:98 H264/90000
            a=control:sub
        """.trimIndent()
        val r = SdpParser.parse(sdp) as? SdpResult.Ok
        assertNotNull(r)
        assertEquals(96, r!!.plan.video.payloadType)
        assertEquals("main", r.plan.video.control)
        assertEquals(1, r.ignoredVideoTracks)
    }

    @Test
    fun `unsupported codecs surface typed errors not crashes`() {
        val h265 = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H265/90000
            a=control:video
        """.trimIndent()
        val u = SdpParser.parse(h265) as? SdpResult.Unsupported
        assertNotNull(u, "expected Unsupported for H265, got ${SdpParser.parse(h265)}")
        assertEquals(96, u!!.error.payloadType)
        assertEquals("H265", u.error.encodingName)

        val mjpeg = """
            v=0
            m=video 0 RTP/AVP 26
            a=rtpmap:26 JPEG/90000
            a=control:video
        """.trimIndent()
        assertTrue(SdpParser.parse(mjpeg) is SdpResult.Unsupported)

        // Video OK but audio is aac-latm: the plan refuses (v1 scope = H.264 + AAC-hbr; D-05 probe must show a
        // clear unsupported reason rather than silently dropping sound — RESEARCH Q3#5 / T-13-03).
        val latm = canonicalSdp.replace("MPEG4-GENERIC/16000/1", "MP4A-LATM/90000")
        val u2 = SdpParser.parse(latm) as? SdpResult.Unsupported
        assertNotNull(u2, "expected Unsupported for aac-latm audio, got ${SdpParser.parse(latm)}")
        assertEquals(97, u2!!.error.payloadType)
        assertEquals("aac-latm", u2.error.encodingName)

        // PCMU audio alongside H264 video: legacy G.711 is ignored (audio=null), live keeps working silent.
        val pcmu = canonicalSdp.replace("MPEG4-GENERIC/16000/1", "PCMU/8000").replace("mode=AAC-hbr;", "")
        val r = SdpParser.parse(pcmu) as? SdpResult.Ok
        assertNotNull(r, "expected Ok with PCMU audio ignored, got ${SdpParser.parse(pcmu)}")
        assertNull(r!!.plan.audio)
    }

    @Test
    fun `malformed sdp returns Failed never throws`() {
        assertTrue(SdpParser.parse("") is SdpResult.Failed)
        assertTrue(SdpParser.parse("v=0\nnot an sdp at all\n") is SdpResult.Failed)
        // video line without any rtpmap for its payload type
        val noRtpmap = "v=0\nm=video 0 RTP/AVP 96\na=control:video"
        assertTrue(SdpParser.parse(noRtpmap) is SdpResult.Failed)
    }

    @Test
    fun `non-default sizelength and indexlength are honored`() {
        val sdp = """
            v=0
            m=video 0 RTP/AVP 96
            a=rtpmap:96 H264/90000
            a=control:video
            m=audio 0 RTP/AVP 97
            a=rtpmap:97 MPEG4-GENERIC/44100/2
            a=fmtp:97 mode=AAC-hbr;sizelength=15;indexlength=2;indexdeltalength=2;config=1210
            a=control:audio
        """.trimIndent()
        val r = SdpParser.parse(sdp) as? SdpResult.Ok
        assertNotNull(r)
        assertEquals(15, r!!.plan.audio!!.sizeLength)
        assertEquals(2, r.plan.audio!!.indexLength)
        assertEquals(44100, r.plan.audio!!.sampleRateHz)
        assertEquals(2, r.plan.audio!!.channels)
    }
}
