// FILE: RtpDepacketizerTest.kt
// VERSION: 0.3.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM golden tests for the TCP-interleaved RTP reader + H.264 AU aggregator + AAC->ADTS rebuilder
//     (RTSP-02, plan 13-01 Task 3).
//   SCOPE: $-framing across chunk splits, single-NAL/STAP-A/FU-A to Annex-B AUs, AAC-hbr ADTS rebuild,
//     RTCP drop counter, reset() pending discard, oversized-pending cap (T-13-01); plan 13-07 adds the
//     deterministic fuzz chunk-boundary suite over a golden multi-shape stream (seeded Random, byte-at-a-time,
//     adversarial mid-$ / mid-CRLFCRLF splits) plus current-marker-rule semantics pins; plan 13-08 re-pins the
//     AU-boundary test to ts-change close + same-ts accumulation and adds the AAC sizelength=16 golden pin.
//   DEPENDS: RtpDepacketizer (com.yicamalt.rtsp)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

// START_MODULE_MAP
//   RtpDepacketizerTest - golden tests + 13-07 fuzz suite (START_BLOCK_FUZZ_CHUNK_BOUNDARY) re-pinned by
//     13-08 to the ts-change close rule; aac-hbr sl=16 golden pin; local byte-array packet builders.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.3.0 - GSD plan 13-08 Task 1 (RED): marker-rule pin RE-PINNED to the GAP-1 fix contract —
//     same-ts packets accumulate, AU closes on marker OR ts change, abandon survives only for same-ts FU-A
//     restarts and incomplete chains crossing ts boundaries; new AAC sl=16/il=3 golden test (lab fmtp shape).
//   PREVIOUS: v0.2.0 - GSD plan 13-07 Task 3: seeded fuzz split suite locking feed()'s chunk-boundary
//     invariance; explicit CURRENT marker-only emit-rule pin (single-NAL same-ts groups ABANDON — the GAP-1
//     aggregation defect 13-08 fixes; this suite is where the new ts-grouping rule gets re-pinned either way).
//   PREVIOUS: v0.1.0 - GSD plan 13-01 Task 3 (RED): failing tests written before RtpDepacketizer exists.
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

    // Plan 13-08 Task 1 (payload-parsing arm — 13-07 surprise #5): LAB fmtp shape sizelength=16 /
    // indexlength=3 → AU-headers-length 24 bits (one header left-aligned into 3 bytes). The old loop bound
    // `bitPos - headerStart < headersBits` rejected the first header outright (19+24 > 24) → dropped, zero
    // emits. Correct RFC 3640 iteration: walk ceil((sizeLength+indexLength)/8) bytes per header until the
    // declared headers region is consumed.
    @Test
    fun `aac-hbr sizelength 16 lab shape rebuilds adts frames`() {
        val labAudio = AudioTrack(97, 44100, 2, byteArrayOf(0x13, 0x90.toByte()), 16, 3, 44100, "a")
        val d = RtpDepacketizer(video = videoTrack, audio = labAudio, rtcpChannels = setOf(1))
        val aus = ArrayList<AudioAu>()
        d.onAudioAu = { aus += it }
        d.feed(interleaved(2, RtpTestFixtures.aacHbrRaw(1, 5000L, auSize = 12)))
        assertEquals(1, aus.size, "sl=16/il=3 single-AU packet must emit — ${d.stats()}")
        val adts = aus[0].adts
        assertEquals(19, adts.size) // 7-byte ADTS + 12-byte AU
        assertEquals(0xFF.toByte(), adts[0]); assertEquals(0xF1.toByte(), adts[1])
        // config=1390 → objectType 2 (AAC-LC), freqIdx 4 (44100), chanCfg 2 (stereo).
        val frameLength = ((adts[3].toInt() and 0x03) shl 13) or ((adts[4].toInt() and 0xFF) shl 5) or
            ((adts[5].toInt() and 0xF8) shr 3)
        assertEquals(19, frameLength)
        assertEquals(0L, d.stats().dropped, "no drops on a well-formed sl=16 packet — ${d.stats()}")
        // Two AU headers in the 48-bit region: sizes 8 and 12, each 19-bit value (size<<3 | index)
        // LEFT-ALIGNED into its 24-bit header slot — same encoding as RtpTestFixtures.aacHbrRaw.
        val h1 = ((8 shl 3) or 0) shl 5
        val h2 = ((12 shl 3) or 0) shl 5
        val hdr = byteArrayOf(0x00, 0x30.toByte()) + // AU-headers-length = 48 bits
            byteArrayOf((h1 shr 16).toByte(), (h1 shr 8).toByte(), h1.toByte()) +
            byteArrayOf((h2 shr 16).toByte(), (h2 shr 8).toByte(), h2.toByte())
        val two = rtp(97, 2, 5100L, true, hdr + ByteArray(8) { 1 } + ByteArray(12) { 2 })
        val d2 = RtpDepacketizer(video = videoTrack, audio = labAudio, rtcpChannels = setOf(1))
        val aus2 = ArrayList<AudioAu>()
        d2.onAudioAu = { aus2 += it }
        d2.feed(interleaved(2, two))
        assertEquals(2, aus2.size, "two sl=16 headers must split into two AudioAus — ${d2.stats()}")
        assertEquals(15, aus2[0].adts.size)
        assertEquals(19, aus2[1].adts.size)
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

    // START_BLOCK_FUZZ_CHUNK_BOUNDARY
    // ═══ Plan 13-07 Task 3: deterministic fuzz over feed()'s chunk boundaries ═══
    // Golden stream: >=30 interleaved frames mixing single-NAL marker-less runs (NO_MARKER starvation shape),
    // [SPS,PPS,IDR] marker groups, STAP-A, FU-A chains, one embedded RTSP ASCII response, one RTCP-channel
    // frame. Fed through FRESH depacketizer instances under seeded pseudo-random splits (sizes 1..8192),
    // byte-at-a-time, mid-$-prefix and mid-CRLFCRLF splits. INVARIANT across all splits: identical
    // concatenated VideoAu/AudioAu payloads and identical stats counters as the whole-buffer feed.
    private fun goldenStream(): ByteArray {
        val parts = ArrayList<ByteArray>()
        var seq = 0
        var ts = 1000L
        // (a) NO_MARKER single-NAL P-run: 6 packets, no markers anywhere — starvation shape (RED-pinned
        //     end-to-end in RtspClientTest; here it just has to behave identically across splits).
        repeat(6) { parts += interleaved(0, rtp(96, seq++, ts, false, byteArrayOf(0x41.toByte(), it.toByte()))) }
        ts += 3000
        // (b) [SPS(no),PPS(no),IDR(mark)] marker group x3.
        repeat(3) {
            parts += interleaved(0, rtp(96, seq++, ts, false, byteArrayOf(0x67.toByte(), 1, 2)))
            parts += interleaved(0, rtp(96, seq++, ts, false, byteArrayOf(0x68.toByte(), 3)))
            parts += interleaved(0, rtp(96, seq++, ts, true, byteArrayOf(0x65.toByte(), 4, 5)))
            ts += 3000
        }
        // (c) STAP-A aggregate x2.
        repeat(2) { seed ->
            val n1 = byteArrayOf(0x67.toByte(), seed.toByte(), 2)
            val n2 = byteArrayOf(0x68.toByte(), seed.toByte())
            val n3 = byteArrayOf(0x65.toByte(), seed.toByte(), 5, 6)
            val body = byteArrayOf(0x78.toByte()) +
                byteArrayOf((n1.size shr 8).toByte(), n1.size.toByte()) + n1 +
                byteArrayOf((n2.size shr 8).toByte(), n2.size.toByte()) + n2 +
                byteArrayOf((n3.size shr 8).toByte(), n3.size.toByte()) + n3
            parts += interleaved(0, rtp(96, seq++, ts, true, body))
            ts += 3000
        }
        // (d) FU-A chain x2 (S/M/E same ts).
        repeat(2) { seed ->
            parts += interleaved(0, rtp(96, seq++, ts, false, byteArrayOf(0x7C.toByte(), 0x85.toByte(), seed.toByte(), 2, 3)))
            parts += interleaved(0, rtp(96, seq++, ts, false, byteArrayOf(0x7C.toByte(), 0x05.toByte(), 4, 5)))
            parts += interleaved(0, rtp(96, seq++, ts, true, byteArrayOf(0x7C.toByte(), 0x25.toByte(), 6)))
            ts += 3000
        }
        // (e) embedded RTSP ASCII response mid-stream (control flush path).
        parts += "RTSP/1.0 200 OK\r\nCSeq: 7\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
        // (f) audio on channel 2 (AAC-hbr sl=13 shape — the proven-emitting builder).
        parts += interleaved(2, rtp(97, seq++, 4000L, true, byteArrayOf(0x00, 0x10, 0x00, 0x50.toByte()) + ByteArray(10) { (it + 1).toByte() }))
        parts += interleaved(2, rtp(97, seq++, 4100L, true, byteArrayOf(0x00, 0x10, 0x00, 0x50.toByte()) + ByteArray(10) { (it + 2).toByte() }))
        // (g) RTCP-channel frame (must be dropped identically everywhere).
        parts += interleaved(1, rtp(96, seq++, 5000L, false, byteArrayOf(0x01, 0x02, 0x03)))
        // (h) trailing single-NAL with marker so every split ends inside a completed boundary region.
        parts += interleaved(0, rtp(96, seq, ts, true, byteArrayOf(0x65.toByte(), 9)))
        return parts.fold(ByteArray(0)) { acc, b -> acc + b }
    }

    private class FeedOutcome(val videoHexes: List<String>, val audioHexes: List<String>, val controlCount: Int, val stats: DepacketizerStats)

    private fun runFeed(chunks: List<ByteArray>): FeedOutcome {
        val d = depacketizer(rtcpChannels = setOf(1))
        val videos = ArrayList<VideoAu>()
        val audios = ArrayList<AudioAu>()
        var controls = 0
        d.onVideoAu = { videos += it }
        d.onAudioAu = { audios += it }
        d.onControl = { controls++ }
        chunks.forEach { d.feed(it, 0, it.size) }
        return FeedOutcome(
            videos.map { it.annexB.joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) } },
            audios.map { it.adts.joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) } },
            controls,
            d.stats(),
        )
    }

    @Test
    fun `fuzz seeded random splits preserve AU framing invariants`() {
        val stream = goldenStream()
        assertTrue(stream.size > 30 * 12, "golden stream too small: ${stream.size}")
        val baseline = runFeed(listOf(stream))
        val rnd = Random(20261206L) // fixed seed — deterministic reruns required (no wall-clock seeds)
        var offset = 0
        var caseIdx = 0
        while (offset < stream.size) {
            val size = minOf(rnd.nextInt(1, 8193), stream.size - offset)
            offset += size
            caseIdx++
        }
        // Re-walk with the SAME seed producing the identical split sequence, compare against baseline.
        repeat(3) { pass ->
            val r2 = Random(20261206L + pass)
            val chunks = ArrayList<ByteArray>()
            var off = 0
            while (off < stream.size) {
                val size = minOf(r2.nextInt(1, 8193), stream.size - off)
                chunks += stream.copyOfRange(off, off + size)
                off += size
            }
            val out = runFeed(chunks)
            assertEquals(baseline.videoHexes, out.videoHexes, "video AUs diverge on pass $pass (${chunks.size} chunks)")
            assertEquals(baseline.audioHexes, out.audioHexes, "audio AUs diverge on pass $pass")
            assertEquals(baseline.controlCount, out.controlCount, "control count diverges on pass $pass")
            assertEquals(baseline.stats, out.stats, "stats diverge on pass $pass")
        }
        assertTrue(caseIdx >= 1)
    }

    @Test
    fun `byte at a time feed matches whole-buffer feed`() {
        val stream = goldenStream()
        val baseline = runFeed(listOf(stream))
        val out = runFeed(stream.map { byteArrayOf(it) })
        assertEquals(baseline.videoHexes, out.videoHexes)
        assertEquals(baseline.audioHexes, out.audioHexes)
        assertEquals(baseline.controlCount, out.controlCount)
        assertEquals(baseline.stats, out.stats)
    }

    @Test
    fun `split between dollar marker and channel byte still frames`() {
        val p = rtp(96, 1, 1000L, true, byteArrayOf(0x65, 4, 5))
        val frame = interleaved(0, p)
        val d = depacketizer()
        val videos = ArrayList<VideoAu>()
        d.onVideoAu = { videos += it }
        // Split exactly between '$' and the channel byte.
        d.feed(frame.copyOfRange(0, 1))
        d.feed(frame.copyOfRange(1, 2))
        d.feed(frame.copyOfRange(2, frame.size))
        assertEquals(1, videos.size)
        assertEquals(0L, d.stats().dropped)
    }

    @Test
    fun `split between length bytes and at last payload byte still frames`() {
        val p = rtp(96, 2, 2000L, true, byteArrayOf(0x65, 7, 8, 9))
        val frame = interleaved(0, p)
        // After LEN_HI (3 bytes consumed): channel read, waiting LEN_LO.
        val d1 = depacketizer(); val v1 = ArrayList<VideoAu>(); d1.onVideoAu = { v1 += it }
        d1.feed(frame.copyOfRange(0, 3)); d1.feed(frame.copyOfRange(3, frame.size))
        assertEquals(1, v1.size, "LEN_HI/LEN_LO split broke framing")
        // At the LAST payload byte: everything except final byte, then the final byte.
        val d2 = depacketizer(); val v2 = ArrayList<VideoAu>(); d2.onVideoAu = { v2 += it }
        d2.feed(frame.copyOfRange(0, frame.size - 1)); d2.feed(frame.copyOfRange(frame.size - 1, frame.size))
        assertEquals(1, v2.size, "final-byte split broke framing")
        assertEquals(0L, d1.stats().dropped + d2.stats().dropped)
    }

    @Test
    fun `split of CRLFCRLF across two feeds fires control exactly once`() {
        val resp = "RTSP/1.0 200 OK\r\nCSeq: 9\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
        val d = depacketizer()
        var controls = 0
        d.onControl = { controls++ }
        // Cut INSIDE the final CRLFCRLF pair: ...CSeq: 9\r\n + \r\n.
        d.feed(resp.copyOfRange(0, resp.size - 2))
        assertEquals(0, controls, "control fired before CRLFCRLF completed")
        d.feed(resp.copyOfRange(resp.size - 2, resp.size))
        assertEquals(1, controls, "completed CRLFCRLF must fire control exactly once")
        // And a mid-header split (inside "OK") — still exactly one more flush after completion.
        val d2 = depacketizer(); var c2 = 0; d2.onControl = { c2++ }
        d2.feed(resp.copyOfRange(0, 8)); d2.feed(resp.copyOfRange(8, resp.size))
        assertEquals(1, c2)
    }

    // RE-PINNED AU-boundary semantics (plan 13-08 Task 1 — GAP-1 fix, 13-07 routing signal):
    // an access unit closes on the RTP MARKER bit OR when the payload TIMESTAMP changes while an AU is open
    // (same-ts packets ACCUMULATE into one AU); abandonment survives ONLY for same-ts restarts (a fresh
    // FU-A S over an open chain of the same ts) and incomplete chains crossing a ts boundary — truncated AUs
    // are still never emitted. The old marker-only pin (13-07) recorded the starvation contract this plan
    // deliberately replaces; the client-level matrix pins in RtspClientTest START_BLOCK_GAP1_MATRIX carry
    // the end-to-end version of the same re-pin.
    @Test
    fun `ts-change close rule - markerless run emits per ts group and same-ts group accumulates`() {
        val d = depacketizer()
        val videos = ArrayList<VideoAu>()
        d.onVideoAu = { videos += it }
        // Marker-less run split across two timestamp groups: each group emits exactly once, at the first
        // packet of the NEXT group (or never for the still-open tail — no synthetic flush exists).
        repeat(3) { d.feed(interleaved(0, rtp(96, it + 1, 1000L, false, byteArrayOf(0x41.toByte(), it.toByte())))) }
        assertEquals(0, videos.size, "open ts group must not emit before its boundary")
        repeat(3) { d.feed(interleaved(0, rtp(96, it + 4, 4000L, false, byteArrayOf(0x41.toByte(), it.toByte()))) ) }
        assertEquals(1, videos.size, "ts change must close the previous AU")
        assertEquals(listOf(1, 1, 1), videos[0].nalTypes.toList(), "same-ts packets accumulate into one AU")
        assertEquals(1000L, videos[0].rtpTimestamp, "closed AU keeps its own ts")
        assertEquals(0L, d.stats().pendingResets, "ts-boundary closure is not an abandon — ${d.stats()}")
        // Same-ts [SPS,PPS,IDR(mark)] group: ONE accumulated AU with all three NALs (was [5]-only pre-fix).
        val d2 = depacketizer(); val v2 = ArrayList<VideoAu>(); d2.onVideoAu = { v2 += it }
        d2.feed(interleaved(0, rtp(96, 1, 1000L, false, byteArrayOf(0x67, 1, 2))))
        d2.feed(interleaved(0, rtp(96, 2, 1000L, false, byteArrayOf(0x68, 3))))
        d2.feed(interleaved(0, rtp(96, 3, 1000L, true, byteArrayOf(0x65, 4, 5))))
        assertEquals(1, v2.size, "marker closes the accumulated group")
        assertEquals(listOf(7, 8, 5), v2[0].nalTypes.toList(), "SPS/PPS attach to the AU they precede")
        assertTrue(v2[0].isKeyFrame)
        // Truncation safety: a fresh FU-A S over an open chain of the SAME ts abandons (pendingResets counts);
        // an incomplete chain crossing a ts boundary abandons too — never a partial AU emitted.
        val fuS = byteArrayOf(0x7C.toByte(), 0x85.toByte(), 1, 2, 3)
        val d3 = depacketizer(); val v3 = ArrayList<VideoAu>(); d3.onVideoAu = { v3 += it }
        d3.feed(interleaved(0, rtp(96, 1, 500L, false, fuS)))
        d3.feed(interleaved(0, rtp(96, 2, 500L, false, fuS))) // same-ts restart -> abandon
        d3.feed(interleaved(0, rtp(96, 3, 500L, true, byteArrayOf(0x7C.toByte(), 0x25.toByte(), 9))))
        assertEquals(1, v3.size, "the restarted chain completes and emits")
        assertEquals(500L, v3[0].rtpTimestamp)
        assertEquals(1L, d3.stats().pendingResets, "same-ts restart must count as pendingReset — ${d3.stats()}")
        val d4 = depacketizer(); val v4 = ArrayList<VideoAu>(); d4.onVideoAu = { v4 += it }
        d4.feed(interleaved(0, rtp(96, 1, 500L, false, fuS)))
        d4.feed(interleaved(0, rtp(96, 2, 900L, false, byteArrayOf(0x41.toByte(), 7)))) // mid-chain ts change
        d4.feed(interleaved(0, rtp(96, 3, 900L, true, byteArrayOf(0x41.toByte(), 8))))
        assertEquals(1, v4.size, "incomplete chain must NOT emit; only the following complete AU does")
        // The successor group accumulates its two same-ts packets ([1,1]); the abandoned FU-A fragment stays out.
        assertEquals(listOf(1, 1), v4[0].nalTypes.toList())
        assertEquals(1L, d4.stats().pendingResets, "abandoned incomplete chain counts — ${d4.stats()}")
    }
    // END_BLOCK_FUZZ_CHUNK_BOUNDARY
}
