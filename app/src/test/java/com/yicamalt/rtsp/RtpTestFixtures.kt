// FILE: RtpTestFixtures.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Shared synthetic RTP/interleaved byte builders for plan 13-02 JVM tests (patterns established in
//     plan 13-01's RtpDepacketizerTest, extracted so RtspClientTest and RtspCameraLinkTest reuse them).
//   SCOPE: rtp() packet builder, interleaved() $-frame wrapper, h264 IDR AU fixture, aac ADTS-bearing AU fixture.
//   DEPENDS: none
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

// START_MODULE_MAP
//   RtpTestFixtures - object: rtp(pt, seq, ts, marker, payload), interleaved(channel, packet),
//     idrVideoPacket(seq, ts), aacAudioPacket(seq, ts).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-02 Task 1 (RED): extracted from the 13-01 depacketizer helper shape.
// END_CHANGE_SUMMARY

object RtpTestFixtures {

    fun rtp(pt: Int, seq: Int, ts: Long, marker: Boolean, payload: ByteArray): ByteArray {
        val head = byteArrayOf(
            0x80.toByte(), // V=2, P=0, CC=0
            ((if (marker) 0x80 else 0) or (pt and 0x7F)).toByte(),
            (seq shr 8).toByte(), seq.toByte(),
            (ts shr 24).toByte(), (ts shr 16).toByte(), (ts shr 8).toByte(), ts.toByte(),
            0x12, 0x34, 0x56, 0x78, // fixed SYNTH SSRC
        )
        return head + payload
    }

    fun interleaved(channel: Int, packet: ByteArray): ByteArray {
        val len = packet.size
        return byteArrayOf(0x24, channel.toByte(), (len shr 8).toByte(), len.toByte()) + packet
    }

    // One single-NAL IDR access unit (NAL header 0x65 = type 5 with NRI=3) on video PT 96.
    fun idrVideoPacket(seq: Int, ts: Long): ByteArray =
        rtp(96, seq, ts, true, byteArrayOf(0x65.toByte()) + ByteArray(16) { (it + 1).toByte() })

    // One AAC-hbr packet carrying a single 10-byte AU on audio PT 97 (headers-length 16 bits, size=10<<3).
    fun aacAudioPacket(seq: Int, ts: Long): ByteArray =
        rtp(97, seq, ts, true, byteArrayOf(0x00, 0x10, 0x00, 0x50.toByte()) + ByteArray(10) { (it + 1).toByte() })
}
