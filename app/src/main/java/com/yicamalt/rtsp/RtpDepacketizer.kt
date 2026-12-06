// FILE: RtpDepacketizer.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Consume TCP-interleaved octets (RFC 2326 §10.12) and turn RTP payloads into complete Annex-B
//     H.264 access units and ADTS AAC frames for the live pipeline (RTSP-02).
//   SCOPE: InterleavedFramer state machine ($ + channel + BE length, control bytes routed separately);
//     RTP header parse; H.264 single-NAL / STAP-A(24) / FU-A(28) -> VideoAu (AU closes on marker OR payload
//     ts change — same-ts packets accumulate into one AU with forward-attach of pre-IDR SPS/PPS; abandon
//     only for same-ts FU-A restarts and incomplete chains crossing ts — plan 13-08 GAP-1 fix); AAC-hbr
//     AU-headers (byte-aligned RFC 3640 iteration, any sizelength/indexlength incl. the lab sl=16/il=3
//     shape) -> AudioAu
//     with regenerated ADTS header; RTCP-channel drop; reset() for reconnect. No sockets — the caller
//     (RtspClient, plan 13-02) pumps bytes from its reader thread.
//   DEPENDS: SdpParser (VideoTrack/AudioTrack descriptors), RtspTypes
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, T-13-01, T-13-02
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   SINK CONTRACT: VideoAu.annexB is exactly what plan 13-02 wraps into VideoUnit(payload, FrameInfo(codecId=78,
//     flags bit0 = key)); AudioAu.adts is a COMPLETE ADTS frame (AudioPipeline v0.1.2 KEY_IS_ADTS=1 shape).
//   BOUNDS (T-13-01): pending FU-A buffer capped at PENDING_CAP_BYTES (1 MiB); over-cap abandons the AU,
//     counts pendingResets, never grows unbounded.
//   LOG CONVENTION: [Rtsp][rtp][BLOCK_*] value-free only (counts, payload types, booleans — no bytes, no
//     timestamps-as-long-digit-runs in emitted log strings; RedactionScanner invariant).
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import java.io.ByteArrayOutputStream

// START_MODULE_MAP
//   VideoAu - one Annex-B access unit (annexB, isKeyFrame, rtpTimestamp, lastSeq, nalTypes); value-free toString.
//   AudioAu - one complete ADTS frame (adts, rtpTimestamp); value-free toString.
//   DepacketizerStats - fed/framesIn/videoOut/audioOut/dropped/pendingResets/rtcpDropped counters.
//   RtpDepacketizer - class: feed(bytes[, off, len]), onRtp/onControl/onVideoAu/onAudioAu callbacks,
//     reset(), stats().
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-08 Task 1 (GAP-1 fix, 13-07 routing signal): depacketizeH264 AU rule
//     widened from marker-only close to marker OR payload-ts-change close — same-ts single-NAL packets now
//     ACCUMULATE into one AU (pre-IDR SPS/PPS attach forward); abandon survives only for same-ts start
//     restarts and incomplete FU-A chains crossing a ts boundary (fuChainOpen flag; never-emit-truncated
//     invariant + pendingResets counting kept). depacketizeAac rewritten to byte-aligned RFC 3640 header
//     iteration so sizelength=16/indexlength=3 (headers-length 24) emits instead of dropping every packet
//     (13-07 pin #5). PENDING_CAP (T-13-01) untouched.
//   PREVIOUS: v0.1.0 - GSD plan 13-01 Task 3 (GREEN): all six behavior suites pass.
//     AU boundary rule per RESEARCH Q3#3: marker bit OR a new start-NAL/S-fragment ends an AU.
// END_CHANGE_SUMMARY

class VideoAu(val annexB: ByteArray, val isKeyFrame: Boolean, val rtpTimestamp: Long, val lastSeq: Int, val nalTypes: IntArray) {
    override fun toString() = "VideoAu(key=$isKeyFrame, nals=${nalTypes.size}, bytes=${annexB.size})"
}

class AudioAu(val adts: ByteArray, val rtpTimestamp: Long) {
    override fun toString() = "AudioAu(bytes=${adts.size})"
}

data class DepacketizerStats(
    val fedBytes: Long,
    val rtpPacketsIn: Long,
    val videoOut: Long,
    val audioOut: Long,
    val dropped: Long,
    val pendingResets: Long,
    val rtcpDropped: Long,
)

class RtpDepacketizer(
    private val video: VideoTrack?,
    private val audio: AudioTrack?,
    // Odd members of the interleaved channel pairs carry RTCP (RESEARCH Q3#2); caller may override from SETUP.
    private val rtcpChannels: Set<Int> = setOf(1, 3),
) {

    var onRtp: ((channel: Int, packet: ByteArray) -> Unit)? = null
    var onControl: ((ByteArray) -> Unit)? = null
    var onVideoAu: ((VideoAu) -> Unit)? = null
    var onAudioAu: ((AudioAu) -> Unit)? = null

    // START_BLOCK_FRAMING
    private enum class State { WAIT_MARKER, CHANNEL, LEN_HI, LEN_LO, PAYLOAD, CONTROL }

    private var state = State.WAIT_MARKER
    private var curChannel = 0
    private var curLen = 0
    private var payload = ByteArray(0)
    private var filled = 0
    private val controlBuf = ByteArrayOutputStream(64)
    // END_BLOCK_FRAMING

    private var fedBytes = 0L
    private var rtpPacketsIn = 0L
    private var videoOut = 0L
    private var audioOut = 0L
    private var dropped = 0L
    private var pendingResets = 0L
    private var rtcpDropped = 0L

    // H.264 pending AU accumulation (FU-A fragments and multi-packet AUs before marker).
    private val pending = ByteArrayOutputStream(64 * 1024)
    private val pendingTypes = ArrayList<Int>()
    private var pendingTs = -1L
    private var pendingSeq = -1
    private var pendingOverflow = false
    private var pendingOpen = false // an AU is in flight but its boundary (marker / ts change) has not arrived yet
    private var fuChainOpen = false // an FU-A chain started but its E bit has not arrived (truncation guard)

    companion object {
        const val PENDING_CAP_BYTES = 1024 * 1024
        private val ADTS_FREQ_INDEX = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
    // START_CONTRACT: feed
    //   PURPOSE: Pump arbitrary-size chunks of the socket stream through the framer.
    //   INPUTS: { bytes, off, len - octets as read; any split point allowed }
    //   OUTPUTS: { Unit - completed RTP packets / control runs reach the callbacks }
    //   SIDE_EFFECTS: advances internal framing state
    //   LINKS: fn-reset
    // END_CONTRACT: feed
    fun feed(bytes: ByteArray, off: Int = 0, len: Int = bytes.size - off) {
        // START_BLOCK_FEED_PUMP
        fedBytes += len
        var i = off
        val end = off + len
        while (i < end) {
            when (state) {
                State.WAIT_MARKER -> if (bytes[i].toInt() == 0x24) { state = State.CHANNEL } else { collectControl(bytes[i]) }
                State.CHANNEL -> { curChannel = bytes[i].toInt() and 0xFF; state = State.LEN_HI }
                State.LEN_HI -> { curLen = (bytes[i].toInt() and 0xFF) shl 8; state = State.LEN_LO }
                State.LEN_LO -> {
                    curLen = curLen or (bytes[i].toInt() and 0xFF)
                    payload = ByteArray(curLen)
                    filled = 0
                    state = if (curLen == 0) flushEmptyLength() else State.PAYLOAD
                }
                State.PAYLOAD -> {
                    val take = minOf(curLen - filled, end - i)
                    System.arraycopy(bytes, i, payload, filled, take)
                    filled += take
                    i += take
                    if (filled >= curLen) { dispatchRtp(curChannel, payload); state = State.WAIT_MARKER }
                    continue
                }
                State.CONTROL -> { /* control collection happens inline in WAIT_MARKER */ }
            }
            i++
        }
        // END_BLOCK_FEED_PUMP
    }

    private fun flushEmptyLength(): State {
        // Zero-length frame is malformed; count and resync.
        dropped++
        return State.WAIT_MARKER
    }

    private fun collectControl(b: Byte) {
        controlBuf.write(b.toInt())
        // Flush on CRLFCRLF (end of an RTSP response) so the client can parse it promptly.
        val s = controlBuf.toByteArray()
        if (s.size >= 4 && s[s.size - 4] == 13.toByte() && s[s.size - 3] == 10.toByte() &&
            s[s.size - 2] == 13.toByte() && s[s.size - 1] == 10.toByte()
        ) {
            onControl?.invoke(s)
            controlBuf.reset()
        }
    }

    private fun dispatchRtp(channel: Int, packet: ByteArray) {
        // START_BLOCK_RTP_HEADER
        if (channel in rtcpChannels) {
            rtcpDropped++
            return
        }
        rtpPacketsIn++
        onRtp?.invoke(channel, packet)
        if (packet.size < 12) { dropped++; return }
        val first = packet[0].toInt() and 0xFF
        if ((first shr 6) != 2) { dropped++; return } // V must be 2
        val marker = (packet[1].toInt() and 0x80) != 0
        val pt = packet[1].toInt() and 0x7F
        val seq = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val ts = ((packet[4].toLong() and 0xFF) shl 24) or ((packet[5].toLong() and 0xFF) shl 16) or
            ((packet[6].toLong() and 0xFF) shl 8) or (packet[7].toLong() and 0xFF)
        var csrcCount = first and 0x0F
        var pos = 12 + csrcCount * 4
        if (pos > packet.size) { dropped++; return }
        if ((first and 0x10) != 0) { // extension
            if (pos + 4 > packet.size) { dropped++; return }
            val extLen = ((packet[pos + 2].toInt() and 0xFF) shl 8) or (packet[pos + 3].toInt() and 0xFF)
            pos += 4 + extLen * 4
            if (pos > packet.size) { dropped++; return }
        }
        val payloadStart = pos
        // END_BLOCK_RTP_HEADER

        when (pt) {
            video?.payloadType -> depacketizeH264(packet, payloadStart, marker, seq, ts)
            audio?.payloadType -> depacketizeAac(packet, payloadStart)
            else -> dropped++
        }
    }

    // START_BLOCK_H264_AGGREGATION
    private fun depacketizeH264(packet: ByteArray, from: Int, marker: Boolean, seq: Int, ts: Long) {
        if (from >= packet.size) { dropped++; return }
        val b0 = packet[from].toInt() and 0xFF
        val nalType = b0 and 0x1F

        fun appendNal(header: Int, bodyFrom: Int, bodyLen: Int) {
            if (!pendingOverflow) {
                pending.write(byteArrayOf(0, 0, 0, 1, header.toByte()))
                pending.write(packet, bodyFrom, bodyLen)
                pendingOpen = true
                if (pending.size() > PENDING_CAP_BYTES) {
                    // T-13-01: abandon this AU instead of growing unbounded.
                    pendingOverflow = true
                    pending.reset()
                    pendingTypes.clear()
                    pendingOpen = false
                    fuChainOpen = false
                    pendingResets++
                    dropped++
                }
            }
        }

        fun appendNal(header: Int, bodyFrom: Int) = appendNal(header, bodyFrom, packet.size - bodyFrom)

        fun emit() {
            if (pendingOverflow || pending.size() == 0) { pending.reset(); pendingTypes.clear(); pendingOpen = false; fuChainOpen = false; return }
            val annexB = pending.toByteArray()
            val types = pendingTypes.toIntArray()
            val key = types.any { it == 5 }
            onVideoAu?.invoke(VideoAu(annexB, key, pendingTs, pendingSeq, types))
            videoOut++
            pending.reset()
            pendingTypes.clear()
            pendingOpen = false
            fuChainOpen = false
        }

        fun abandon() {
            dropped++
            pendingResets++
            pending.reset()
            pendingTypes.clear()
            pendingOverflow = false
            pendingOpen = false
            fuChainOpen = false
        }

        // Boundary rule (GAP-1 fix, plan 13-08; supersedes RESEARCH Q3#3 marker-only close): an AU closes on
        // the RTP marker bit OR when the payload timestamp changes — same-ts packets ACCUMULATE into one AU
        // (pre-IDR SPS/PPS attach forward to the following AU). A ts change with an INCOMPLETE FU-A chain
        // abandons instead (never emit a truncated unit); start-NAL abandonment survives ONLY for a fresh
        // FU-A S over an open same-ts chain (genuine fragmentation restart) — ordinary same-ts start NALs
        // like SPS->PPS now append. pendingResets counts every abandon.
        val fuStart = nalType == 28 && packet.getOrElse(from + 1) { 0 }.toInt().let { it and 0x80 != 0 }
        val isStart = nalType in 1..23 || nalType == 24 || fuStart
        if (isStart && pendingOpen && ts != pendingTs) {
            if (fuChainOpen) abandon() else emit()
        } else if (fuStart && pendingOpen && fuChainOpen && ts == pendingTs) {
            abandon() // same-ts FU-A restart over an incomplete chain: superseded, never emitted truncated
        }
        if (!pendingOpen) { pendingTs = ts; pendingSeq = seq }

        when {
            nalType in 1..23 -> {
                appendNal(b0, from + 1)
                pendingTypes.add(nalType)
            }
            nalType == 24 -> { // STAP-A: 16-bit length-prefixed NALs
                var p = from + 1
                while (p + 2 <= packet.size) {
                    val nlen = ((packet[p].toInt() and 0xFF) shl 8) or (packet[p + 1].toInt() and 0xFF)
                    p += 2
                    if (nlen <= 0 || p + nlen > packet.size) break
                    if (!pendingOverflow) {
                        pending.write(byteArrayOf(0, 0, 0, 1))
                        pending.write(packet, p, nlen)
                        pendingTypes.add(packet[p].toInt() and 0x1F)
                        pendingOpen = true
                        if (pending.size() > PENDING_CAP_BYTES) {
                            pendingOverflow = true; pending.reset(); pendingTypes.clear(); pendingOpen = false; fuChainOpen = false; pendingResets++; dropped++
                        }
                    }
                    p += nlen
                }
            }
            nalType == 28 -> { // FU-A
                if (from + 2 >= packet.size) { dropped++; return }
                val fu = packet[from + 1].toInt() and 0xFF
                val s = fu and 0x80 != 0
                val e = fu and 0x40 != 0
                val innerType = fu and 0x1F
                if (s) {
                    // The isStart guard above already closed/abandoned any open AU; begin a fresh one here.
                    pendingTs = ts; pendingSeq = seq
                    fuChainOpen = true
                    appendNal((b0 and 0xE0) or innerType, from + 2, packet.size - from - 2)
                    pendingTypes.add(innerType)
                } else if (pendingOpen && pending.size() > 0 && !pendingOverflow) {
                    // Continuation: raw fragment bytes after the two FU header bytes.
                    pending.write(packet, from + 2, packet.size - from - 2)
                    if (pending.size() > PENDING_CAP_BYTES) {
                        pendingOverflow = true; pending.reset(); pendingTypes.clear(); pendingOpen = false; pendingResets++; dropped++
                    }
                } else {
                    dropped++ // fragment without its start
                }
                if (e) {
                    if (!pendingOverflow && pendingOpen && pending.size() > 0) emit()
                    fuChainOpen = false
                }
            }
            else -> dropped++ // STAP-B/MTAP/FU-B etc out of v1 scope
        }
        if (marker && !pendingOverflow && pendingOpen && pending.size() > 0) emit()
        pendingSeq = seq
    }
    // END_BLOCK_H264_AGGREGATION

    // START_BLOCK_AAC_ADTS
    private fun depacketizeAac(packet: ByteArray, from: Int) {
        val track = audio ?: run { dropped++; return }
        if (from + 2 > packet.size) { dropped++; return }
        val headersBits = ((packet[from].toInt() and 0xFF) shl 8) or (packet[from + 1].toInt() and 0xFF)
        val headersEnd = from + 2 + headersBits / 8
        val totalBits = packet.size * 8
        if (headersEnd > packet.size) { dropped++; return }
        val sizeBits = track.sizeLength
        val indexBits = track.indexLength
        // RFC 3640 §2.11.1: AU headers are BYTE-ALIGNED octets inside the declared AU-headers-length region
        // (size then index, MSB-first; trailing bits zero). The old bit-walking loop bound compared the bit
        // cursor against headersBits WITHOUT the header's own width — sl=16/il=3 (a 19-bit field in a 24-bit
        // region) rejected its first header outright (GAP-1 audio defect, 13-07 pin #5).
        val headerBytes = (sizeBits + indexBits + 7) / 8
        var hp = from + 2
        var dataPos = headersEnd
        var emittedAny = false
        while (hp + headerBytes <= headersEnd && dataPos < packet.size) {
            var auSize = 0
            for (k in 0 until sizeBits) {
                val bit = hp * 8 + k
                if (bit >= totalBits) { auSize = -1; break }
                auSize = (auSize shl 1) or bitAt(packet, bit)
            }
            if (auSize < 0) break
            hp += headerBytes
            if (auSize <= 0 || dataPos + auSize > packet.size) { dropped++; break }
            val ts = ((packet[4].toLong() and 0xFF) shl 24) or ((packet[5].toLong() and 0xFF) shl 16) or
                ((packet[6].toLong() and 0xFF) shl 8) or (packet[7].toLong() and 0xFF)
            onAudioAu?.invoke(AudioAu(buildAdts(track, auSize, packet, dataPos), ts))
            audioOut++
            emittedAny = true
            dataPos += auSize
        }
        if (!emittedAny) dropped++
    }

    private fun bitAt(b: ByteArray, bit: Int): Int = (b[bit / 8].toInt() shr (7 - bit % 8)) and 1

    // Regenerate the 7-byte ADTS header (profile/freq/channel derived from the AudioSpecificConfig bytes when
    // present, else fmtp values) and wrap the AU block — downstream eats complete ADTS frames.
    private fun buildAdts(track: AudioTrack, auLen: Int, au: ByteArray, auOff: Int): ByteArray {
        var objectType = 2 // AAC-LC default
        var sampleRate = track.sampleRateHz
        var channels = track.channels
        if (track.config.size >= 2) {
            val o = (track.config[0].toInt() shr 3) and 0x1F
            if (o in 1..31) objectType = o
            val freqIdx = ((track.config[0].toInt() and 0x07) shl 1) or (track.config[1].toInt() shr 7)
            if (freqIdx in ADTS_FREQ_INDEX.indices && ADTS_FREQ_INDEX[freqIdx] > 0) sampleRate = ADTS_FREQ_INDEX[freqIdx]
            val chCfg = (track.config[1].toInt() shr 3) and 0x0F
            if (chCfg in 1..7) channels = chCfg
        }
        val freqIdx = ADTS_FREQ_INDEX.indexOf(sampleRate).coerceAtLeast(0)
        val frameLen = 7 + auLen
        val h = ByteArray(7)
        h[0] = 0xFF.toByte()
        h[1] = 0xF1.toByte() // MPEG-4, Layer 0, no CRC
        // ADTS layout: [profile(2)][freqIdx(4)][private(1)][chanCfg top bit(1)] | [chanCfg low 2][frameLen 11...]
        h[2] = ((((objectType - 1) and 0x03) shl 6) or ((freqIdx and 0x0F) shl 2) or ((channels shr 2) and 0x01)).toByte()
        h[3] = ((((channels and 0x03) shl 6) or (frameLen shr 13 and 0x3F)).toByte())
        h[4] = ((frameLen shr 5) and 0xFF).toByte()
        h[5] = ((frameLen and 0x1F) shl 3).toByte()
        h[6] = 0xFC.toByte()
        return h + au.copyOfRange(auOff, auOff + auLen)
    }
    // END_BLOCK_AAC_ADTS

    // START_CONTRACT: reset
    //   PURPOSE: Drop all pending AU state (reconnect boundary, RESEARCH Q3#10). Safe mid-stream.
    //   INPUTS: {}
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: pending buffers cleared; an in-flight partial AU counts as dropped
    //   LINKS: fn-feed
    // END_CONTRACT: reset
    fun reset() {
        // START_BLOCK_RESET_PENDING
        if (pendingOpen) dropped++
        pending.reset()
        pendingTypes.clear()
        pendingTs = -1L
        pendingSeq = -1
        pendingOverflow = false
        pendingOpen = false
        fuChainOpen = false
        state = State.WAIT_MARKER
        controlBuf.reset()
        // END_BLOCK_RESET_PENDING
    }

    fun stats() = DepacketizerStats(fedBytes, rtpPacketsIn, videoOut, audioOut, dropped, pendingResets, rtcpDropped)
}
