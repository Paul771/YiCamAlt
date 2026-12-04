// FILE: RtpDepacketizerTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM golden tests for the TCP-interleaved RTP reader + H.264 AU aggregator + AAC->ADTS rebuilder
//     (RTSP-02, plan 13-01 Task 3).
//   SCOPE: $-framing across chunk splits, single-NAL/STAP-A/FU-A to Annex-B AUs, AAC-hbr ADTS rebuild,
//     RTCP drop counter, reset() pending discard, oversized-pending cap (T-13-01).
//   DEPENDS: RtpDepacketizer (com.yicamalt.rtsp)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   RtpDepacketizerTest - test class with byte-array RTP packet builders (local helpers).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-01 Task 3 (RED): failing tests written before RtpDepacketizer exists.
// END_CHANGE_SUMMARY

class RtpDepacketizerTest {

    // START_BLOCK_HELPERS
    private fun rtp(pt: Int, seq: Int, ts: Long, marker: Boolean, payload: ByteArray): ByteArray {
        val head = byteArrayOf(
            0x80.toByte(), // V=2, P=0, CC=0
            ((if (marker) 0x80 else 0) or (pt and 0x7F)).toByte(),
            (seq shr 8).toByte(), seq.toByte(),
            (ts shr 24).toByte(), (ts shr 16).toByte(), (ts shr 8).toByte(), ts.toByte(),
            0x12, 0x34, 0x56, 0x78, // fixed SYNTH SSRC
        )
        return head + payload
    }

    private fun interleaved(channel: Int, packet: ByteArray): ByteArray {
        val len = packet.size
        // 0x24 is the '$' interleaved-frame marker byte (RFC 2326 §10.12).
        return byteArrayOf(0x24, channel.toByte(), (len shr 8).toByte(), len.toByte()) + packet
    }

    private val videoTrack = VideoTrack(96, 1, emptyList(), 90000, "v")
    private val audioTrack = AudioTrack(97, 16000, 1, byteArrayOf(0x14, 0x08), 13, 3, 16000, "a")

    private fun depacketizer(rtcpChannels: Set<Int> = setOf(1)) =
        RtpDepacketizer(video = videoTrack, audio = audioTrack, rtcpChannels = rtcpChannels)
    // END_BLOCK_HELPERS

    @Test
    fun `interleaved framing survives arbitrary chunk splits and routes control separately`() {
        val rtpPackets = ArrayList<Pair<Int, ByteArray>>()
        val control = StringBuilder()
        val d = depacketizer()
        d.onRtp = { ch, pkt -> rtpPackets += ch to pkt }
        d.onControl = { control.append(String(it)) }

        val p1 = rtp(96, 1, 1000L, false, byteArrayOf(0x67, 1, 2, 3))
        val p2 = rtp(96, 2, 2000L, true, byteArrayOf(0x41, 4, 5))
        val stream = interleaved(0, p1) + "RTSP/1.0 200 OK\r\nCSeq: 3\r\n\r\n".toByteArray() + interleaved(0, p2)
        // Feed one byte at a time — the state machine must reassemble every frame exactly.
        for (b in stream) d.feed(byteArrayOf(b), 0, 1)

        assertEquals(2, rtpPackets.size)
        assertEquals(0, rtpPackets[0].first)
        assertTrue(rtpPackets[0].second.contentEquals(p1))
        assertTrue(rtpPackets[1].second.contentEquals(p2))
        assertTrue(control.toString().startsWith("RTSP/1.0 200 OK"))
    }

    @Test
    fun `single NAL packets become start-coded AUs with keyframe flags`() {
        val aus = ArrayList<VideoAu>()
        val d = depacketizer()
        d.onVideoAu = { aus += it }
        // feed() with an explicit range covering only part of the frame must not emit anything yet.
        val full = interleaved(0, rtp(96, 1, 100L, true, byteArrayOf(0x67, 9, 9)))
        d.feed(full, 0, full.size - 2)
        assertEquals(0, aus.size, "partial frame must not emit")
        // Complete the frame plus a second one on a fresh instance for clean assertions:
        val aus2 = ArrayList<VideoAu>()
        val d2 = depacketizer()
        d2.onVideoAu = { aus2 += it }
        d2.feed(interleaved(0, rtp(96, 1, 100L, true, byteArrayOf(0x67, 9, 9))))
        d2.feed(interleaved(0, rtp(96, 2, 200L, true, byteArrayOf(0x65, 1, 2, 3))))
        assertEquals(2, aus2.size)
        assertTrue(aus2[0].annexB.toList() == (byteArrayOf(0, 0, 0, 1) + byteArrayOf(0x67, 9, 9)).toList())
        assertEquals(false, aus2[0].isKeyFrame)
        assertEquals(listOf(7), aus2[0].nalTypes.toList())
        assertEquals(true, aus2[1].isKeyFrame)
        assertEquals(200L, aus2[1].rtpTimestamp)
    }

    @Test
    fun `stap-a aggregate becomes one multi-nal AU`() {
        val nal1 = byteArrayOf(0x67, 1, 2) // SPS
        val nal2 = byteArrayOf(0x68, 3) // PPS
        val nal3 = byteArrayOf(0x65, 4, 5, 6) // IDR
        val body = byteArrayOf(0x78.toByte()) + // STAP-A type 24 (NRI=3)
            byteArrayOf((nal1.size shr 8).toByte(), nal1.size.toByte()) + nal1 +
            byteArrayOf((nal2.size shr 8).toByte(), nal2.size.toByte()) + nal2 +
            byteArrayOf((nal3.size shr 8).toByte(), nal3.size.toByte()) + nal3
        val aus = ArrayList<VideoAu>()
        val d = depacketizer()
        d.onVideoAu = { aus += it }
        d.feed(interleaved(0, rtp(96, 7, 900L, true, body)))
        assertEquals(1, aus.size)
        val expected = byteArrayOf(0, 0, 0, 1) + nal1 + byteArrayOf(0, 0, 0, 1) + nal2 + byteArrayOf(0, 0, 0, 1) + nal3
        assertTrue(aus[0].annexB.toList() == expected.toList())
        assertTrue(aus[0].isKeyFrame)
        assertEquals(listOf(7, 8, 5), aus[0].nalTypes.toList())
    }

    @Test
    fun `fu-a fragments reassemble and boundary rules hold`() {
        val d = depacketizer()
        val aus = ArrayList<VideoAu>()
        d.onVideoAu = { aus += it }
        // FU indicator: F=0 NRI=3 (0x60) type 28; FU header S/E bits, nal_type 5.
        val fuS = byteArrayOf(0x7C.toByte(), 0x85.toByte(), 1, 2, 3) // S=1,E=0 type=5
        val fuM = byteArrayOf(0x7C.toByte(), 0x05.toByte(), 4, 5) // S=0,E=0
        val fuE = byteArrayOf(0x7C.toByte(), 0x25.toByte(), 6) // S=0,E=1
        d.feed(interleaved(0, rtp(96, 10, 500L, false, fuS)))
        assertEquals(0, aus.size, "partial AU must not emit")
        d.feed(interleaved(0, rtp(96, 11, 500L, false, fuM)))
        d.feed(interleaved(0, rtp(96, 12, 500L, true, fuE)))
        assertEquals(1, aus.size)
        // Reconstructed header byte: (fuIndicator and 0xE0) or (fuHeader and 0x1F) = 0x60 | 0x05 = 0x65.
        val expected = byteArrayOf(0, 0, 0, 1, 0x65.toByte(), 1, 2, 3, 4, 5, 6)
        assertTrue(aus[0].annexB.toList() == expected.toList())
        assertTrue(aus[0].isKeyFrame)

        // New S before E abandons the pending AU (counted as pendingReset).
        val d2 = depacketizer()
        val aus2 = ArrayList<VideoAu>()
        d2.onVideoAu = { aus2 += it }
        d2.feed(interleaved(0, rtp(96, 20, 600L, false, fuS)))
        d2.feed(interleaved(0, rtp(96, 21, 700L, false, fuS))) // new S mid-AU
        d2.feed(interleaved(0, rtp(96, 22, 700L, true, fuE)))
        assertEquals(1, aus2.size)
        assertEquals(700L, aus2[0].rtpTimestamp)
        assertEquals(1L, d2.stats().pendingResets)
    }

    @Test
    fun `aac-hbr packet rebuilds complete adts frames`() {
        val aus = ArrayList<AudioAu>()
        val d = depacketizer()
        d.onAudioAu = { aus += it }
        // One AU of 10 bytes; AU-headers-length=16 bits: size=10<<3 | index=0 => 0x0050.
        val auBlock = ByteArray(10) { (it + 1).toByte() }
        val payload = byteArrayOf(0x00, 0x10, 0x00, 0x50.toByte()) + auBlock
        d.feed(interleaved(2, rtp(97, 3, 3000L, true, payload)))
        assertEquals(1, aus.size)
        val adts = aus[0].adts
        assertEquals(17, adts.size)
        assertEquals(0xFF.toByte(), adts[0]); assertEquals(0xF1.toByte(), adts[1])
        // profile from config 0x14: objectType=2 (AAC-LC) -> profile field = objectType-1 = 1;
        // 16 kHz -> freqIdx 8 (table index); mono -> channel cfg 1.
        // ADTS byte 2 layout: [profile(2)=01][freqIdx(4)=1000][private(1)=0][chanCfg bit2(1)=0] = 0x60.
        assertEquals(0x60.toByte(), adts[2])
        // frameLength = 7 + 10 = 17: bits spread over bytes 3..5.
        val frameLength = ((adts[3].toInt() and 0x03) shl 13) or ((adts[4].toInt() and 0xFF) shl 5) or
            ((adts[5].toInt() and 0xF8) shr 3)
        assertEquals(17, frameLength)
        // Payload round-trips after the 7-byte header.
        assertTrue(adts.copyOfRange(7, 17).toList() == auBlock.toList())

        // Two-AU packet splits into two AudioAus.
        val d2 = depacketizer()
        val aus2 = ArrayList<AudioAu>()
        d2.onAudioAu = { aus2 += it }
        val blockA = ByteArray(8) { 1 }
        val blockB = ByteArray(12) { 2 }
        val hdrLen = 32 // two 16-bit headers
        val h1 = ((blockA.size shl 3) or 0) // 13-bit size + 3-bit index
        val h2 = ((blockB.size shl 3) or 0)
        val p2 = byteArrayOf(
            (hdrLen shr 8).toByte(), hdrLen.toByte(),
            (h1 shr 8).toByte(), h1.toByte(),
            (h2 shr 8).toByte(), h2.toByte(),
        ) + blockA + blockB
        d2.feed(interleaved(2, rtp(97, 4, 3100L, true, p2)))
        assertEquals(2, aus2.size)
        assertEquals(15, aus2[0].adts.size) // 7 + 8
        assertEquals(19, aus2[1].adts.size) // 7 + 12
    }

    @Test
    fun `rtcp channel packets are dropped with a counter`() {
        val d = depacketizer(rtcpChannels = setOf(1))
        val rtps = ArrayList<Int>()
        d.onRtp = { ch, _ -> rtps += ch }
        d.feed(interleaved(1, rtp(96, 1, 100L, false, byteArrayOf(1, 2, 3))))
        d.feed(interleaved(0, rtp(96, 2, 100L, false, byteArrayOf(0x41, 1))))
        assertEquals(listOf(0), rtps)
        assertEquals(1L, d.stats().rtcpDropped)
    }

    @Test
    fun `reset discards pending AU and counts it as dropped`() {
        val d = depacketizer()
        val aus = ArrayList<VideoAu>()
        d.onVideoAu = { aus += it }
        val fuS = byteArrayOf(0x7C.toByte(), 0x85.toByte(), 1, 2, 3)
        d.feed(interleaved(0, rtp(96, 1, 100L, false, fuS)))
        d.reset()
        // Completing fragment after reset must NOT emit the abandoned AU.
        d.feed(interleaved(0, rtp(96, 2, 100L, true, byteArrayOf(0x7C.toByte(), 0x25.toByte(), 9))))
        assertEquals(0, aus.size)
        assertTrue(d.stats().dropped >= 1L)
    }

    @Test
    fun `oversized pending buffer is abandoned not expanded`() {
        // T-13-01: cap ~1 MiB. Feed FU-A fragments past the cap; the AU must be abandoned with counters.
        val d = depacketizer()
        val aus = ArrayList<VideoAu>()
        d.onVideoAu = { aus += it }
        // 60 KiB fragments: each RTP packet stays within the 16-bit interleaved length field, and 18 of
        // them push the pending AU past the 1 MiB cap.
        val big = ByteArray(60 * 1024) { 7 }
        var seq = 0
        d.feed(interleaved(0, rtp(96, seq++, 100L, false, byteArrayOf(0x7C.toByte(), 0x85.toByte()) + big)))
        repeat(20) { d.feed(interleaved(0, rtp(96, seq++, 100L, false, byteArrayOf(0x7C.toByte(), 0x05.toByte()) + big))) }
        d.feed(interleaved(0, rtp(96, seq, 100L, true, byteArrayOf(0x7C.toByte(), 0x25.toByte()) + big)))
        assertEquals(0, aus.size)
        assertTrue(d.stats().pendingResets >= 1L)
    }
}
