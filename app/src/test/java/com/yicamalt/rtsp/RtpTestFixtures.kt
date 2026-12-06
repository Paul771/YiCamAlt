// FILE: RtpTestFixtures.kt
// VERSION: 0.3.0
// START_MODULE_CONTRACT
//   PURPOSE: Shared synthetic RTP/interleaved byte builders for plan 13-02 JVM tests (patterns established in
//     plan 13-01's RtpDepacketizerTest, extracted so RtspClientTest and RtspCameraLinkTest reuse them).
//   SCOPE: rtp() packet builder, interleaved() $-frame wrapper, h264 IDR AU fixture, aac ADTS-bearing AU fixture;
//     plan 13-07 adds the LAB-LIVE group builders mirroring .rtsp-lab/rtsp_lab_server.py pump(): single NAL per
//     packet, marker only on the last NAL of each AU (or nowhere = NO_MARKER starvation shape), AAC-hbr packets
//     honoring sizelength=16/indexlength=3 headers.
//   DEPENDS: none
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

// START_MODULE_MAP
//   RtpTestFixtures - object: rtp(pt, seq, ts, marker, payload), interleaved(channel, packet),
//     idrVideoPacket(seq, ts), aacAudioPacket(seq, ts);
//     13-07 additions: nalSps/nalPps/nalIdr/nalP(nalByte,...) NAL constants,
//     labAuGroups(groupCount, includeP) ([SPS,PPS,IDR]/[P] groups), labVideoFrames(groups, markerMode, seq/ts
//     cursors) -> list of channel-0 $-frames with per-AU ts advance like the lab pump,
//     aacHbrPacket(seq, ts, auSize) (sizelength=16 header), keepaliveAnswer(cseq) ASCII.
//   LabMarkerMode - EXACT (marker on last NAL of each AU) | NONE (starvation shape, no markers anywhere).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.3.0 - GSD plan 13-08 Task 1 (GREEN): aacHbrRaw header value LEFT-ALIGNED into the 24-bit
//     AU-headers region (RFC 3640 — the old right-aligned encoding decoded size=0 under any parser, which is
//     why the ch2 control stayed RED even after the depacketizeAac loop fix). SYNTH payloads only.
//   PREVIOUS: v0.2.0 - GSD plan 13-07 Task 1: lab-faithful builders added (pump() wire shape mirrored from
//     .rtsp-lab/rtsp_lab_server.py — one NAL per packet, marker_needed = len(au)-1, ts += 6000 per AU, audio
//     AAC-hbr sizeLength=16). SYNTH payloads only.
//   PREVIOUS: v0.1.0 - GSD plan 13-02 Task 1 (RED): extracted from the 13-01 depacketizer helper shape.
// END_CHANGE_SUMMARY

// Marker placement policy for the lab-shape video pump (plan 13-07 calibration).
enum class LabMarkerMode { EXACT, NONE }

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

    // START_BLOCK_LAB_BUILDERS
    // Plan 13-07: builders mirroring .rtsp-lab/rtsp_lab_server.py pump() exactly.
    // NAL header bytes: 0x67 SPS, 0x68 PPS, 0x65 IDR (type 5), 0x41 non-IDR slice (type 1, P-run).
    val NAL_SPS = byteArrayOf(0x67.toByte(), 0x11, 0x22, 0x33)
    val NAL_PPS = byteArrayOf(0x68.toByte(), 0x44, 0x55)
    fun nalIdr(seed: Int) = byteArrayOf(0x65.toByte()) + ByteArray(24) { (it + seed).toByte() }
    fun nalP(seed: Int) = byteArrayOf(0x41.toByte()) + ByteArray(12) { (it xor seed).toByte() }

    // The lab groups NALs into AUs as [SPS,PPS,IDR] for keyframes plus trailing single-NAL P AUs; index parity
    // reproduces the capture layout (even group = keyframe, odd = one P AU). Bodies are SYNTH bytes.
    fun labAuGroups(groupCount: Int): List<List<ByteArray>> = (0 until groupCount).map { g ->
        if (g % 2 == 0) listOf(NAL_SPS, NAL_PPS, nalIdr(g)) else listOf(nalP(g))
    }

    // Channel-0 $-frames for `groups`, one NAL per RTP packet, marker EXACT (last NAL of each AU only — the
    // verified lab shape that EMITS today) or NONE (starvation shape: no marker bit anywhere). Timestamps advance
    // once per AU (ts += 6000 at 90 kHz = 15 fps), seq monotonic across packets — pump() semantics. Every
    // packet of one AU shares its timestamp (the depacketizer stamps pendingTs from the FIRST packet; a mid-AU
    // ts change would make the next start-NAL abandon it — the lab never does that).
    fun labVideoFrames(
        groups: List<List<ByteArray>>,
        markerMode: LabMarkerMode,
        seqStart: Int = 0,
        tsStart: Long = 0L,
    ): List<ByteArray> =
        labVideoPackets(groups, markerMode, seqStart, tsStart).map { interleaved(0, it) }

    fun labVideoPackets(
        groups: List<List<ByteArray>>,
        markerMode: LabMarkerMode,
        seqStart: Int = 0,
        tsStart: Long = 0L,
    ): List<ByteArray> {
        val packets = ArrayList<ByteArray>()
        var seq = seqStart
        var ts = tsStart
        for (au in groups) {
            val markerNeeded = au.size - 1
            val auTs = ts
            au.forEachIndexed { j, nal ->
                val marker = markerMode == LabMarkerMode.EXACT && j == markerNeeded
                packets += rtp(96, seq and 0xFFFF, auTs, marker, nal)
                seq++
            }
            ts += 6000L
        }
        return packets
    }

    // AAC-hbr raw packet (no $ wrapper) in the LAB fmtp shape: sizelength=16, indexlength=3 → the 19-bit AU
    // header = size(16 bits) | index(3 bits), LEFT-ALIGNED into headers-length = 24 bits (MSB-first across
    // three bytes after the 2-byte headers-length field 0x0018). depacketizeAac bitAt()s from absolute bit
    // offset (from+2)*8. pt=97. (13-08 fix: the old encoding wrote the value right-aligned — size decoded 0.)
    fun aacHbrRaw(seq: Int, ts: Long, auSize: Int = 12): ByteArray {
        val hdrBits = ((auSize shl 3) or 0) shl (24 - 19) // 19-bit value left-aligned into the 24-bit region
        val header = byteArrayOf(
            0x00, 0x18, // AU-headers-length = 24 bits
            (hdrBits shr 16).toByte(), (hdrBits shr 8).toByte(), hdrBits.toByte(),
        )
        return rtp(97, seq, ts, true, header + ByteArray(auSize) { (it + 3).toByte() })
    }

    // Audio packet in the LAB fmtp shape: sizelength=16, indexlength=3 → 19-bit AU header left-aligned into
    // headers-length = 24 bits (the parser consumes ceil((sizeLength+indexLength)/8) bytes per header). pt=97.
    fun aacHbrPacket(seq: Int, ts: Long, auSize: Int = 12): ByteArray = aacHbrRaw(seq, ts, auSize)

    // ASCII keepalive answer used by the mixed/split segment pumps (CSeq matches what the client sent).
    fun keepaliveAnswer(cseq: Int): ByteArray =
        "RTSP/1.0 200 OK\r\nCSeq: $cseq\r\nSession: SYNTHSESSION\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
    // END_BLOCK_LAB_BUILDERS
}
