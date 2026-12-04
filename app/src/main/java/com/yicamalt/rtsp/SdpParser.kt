// FILE: SdpParser.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Turn a DESCRIBE SDP body into an RtspMediaPlan (video/audio track descriptors) for the in-house
//     RTSP client (RTSP-02).
//   SCOPE: session-level a=control capture, first-video-track selection (H264 only), sprop-parameter-sets ->
//     Annex-B csd, packetization-mode, MPEG4-GENERIC AAC-hbr fmtp (config/SizeLength/IndexLength), typed
//     Unsupported/Failed results. No networking; resolution of relative control tokens happens in RtspClient (13-02).
//   DEPENDS: RtspTypes (RtspError.UnsupportedCodec / Protocol), stream/NalUtils.START_CODE (shared constant)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, T-13-03
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   POLICY (orchestrator decision 5): when several m=video lines exist, the FIRST H264-capable one wins; the
//     rest are counted in ignoredVideoTracks (value-free count for logging only).
//   SCOPE LINE (orchestrator decision 2): v1 = H.264 + AAC-hbr only. H.265 (h265/H265/x-smpTEvc-h265), MJPEG
//     video => SdpResult.Unsupported(UnsupportedCodec); MP4A-LATM audio => Unsupported (explicit refusal per
//     RESEARCH Q3#5 — D-05 probe must show a clear reason); PCMU and other unknown audio encodings => plan.audio
//     stays null with a value-free ignore log — live keeps working without sound rather than failing.
//   TOTALITY (T-13-03): parse() never throws — hostile/malformed SDP returns Failed(Protocol(...)).
//   LOG CONVENTION: [Rtsp][sdp][BLOCK_PARSE_SDP] value-free lines only (payload types, counts, booleans).
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import java.util.Base64
import java.util.Locale

// START_MODULE_MAP
//   SdpResult - sealed: Ok(plan, ignoredVideoTracks) | Unsupported(error) | Failed(error).
//   RtspMediaPlan - video: VideoTrack, audio: AudioTrack?.
//   VideoTrack - payloadType, packetizationMode, singleNalOnly, csd (start-coded), clockRate, control.
//   AudioTrack - payloadType, sampleRateHz, channels, config (AudioSpecificConfig bytes), sizeLength,
//     indexLength, clockRate, control.
//   SdpParser - object: parse(sdp): SdpResult.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-01 Task 2 (GREEN): golden fixtures pass. Absent packetization-mode is
//     treated as mode 1 (tolerant default per RESEARCH Q3#3 — most cameras omit it while sending STAP-A/FU-A).
// END_CHANGE_SUMMARY

sealed interface SdpResult {
    data class Ok(val plan: RtspMediaPlan, val ignoredVideoTracks: Int) : SdpResult
    data class Unsupported(val error: RtspError.UnsupportedCodec) : SdpResult
    data class Failed(val error: RtspError.Protocol) : SdpResult
}

class VideoTrack(
    val payloadType: Int,
    val packetizationMode: Int, // 0 = single NAL only; 1 = single + STAP-A + FU-A
    val csd: List<ByteArray>, // sprop-parameter-sets decoded, each prefixed with NalUtils-style start code
    val clockRate: Int,
    val control: String, // raw token from a=control (absolute URL or relative; resolved by RtspClient)
) {
    val singleNalOnly: Boolean get() = packetizationMode == 0
    override fun toString() = "VideoTrack(pt=$payloadType, mode=$packetizationMode, csd=${csd.size}, clk=$clockRate)"
}

class AudioTrack(
    val payloadType: Int,
    val sampleRateHz: Int,
    val channels: Int,
    val config: ByteArray, // raw AudioSpecificConfig from fmtp config= hex
    val sizeLength: Int,
    val indexLength: Int,
    val clockRate: Int,
    val control: String,
) {
    override fun toString() =
        "AudioTrack(pt=$payloadType, rate=$sampleRateHz, ch=$channels, sl=$sizeLength, il=$indexLength)"
}

class RtspMediaPlan(val video: VideoTrack, val audio: AudioTrack?) {
    override fun toString() = "RtspMediaPlan(video=${video.payloadType}, audio=${audio?.payloadType})"
}

object SdpParser {

    private val H264_NAMES = setOf("H264")
    private val H265_NAMES = setOf("H265", "X-SMPTEVC-H265", "HEVC")
    private val NON_VIDEO_NAMES = setOf("JPEG", "MJPEG", "MPV")

    // START_CONTRACT: parse
    //   PURPOSE: Parse an SDP body into a media plan.
    //   INPUTS: { sdp: String - DESCRIBE response body }
    //   OUTPUTS: { SdpResult - Ok / Unsupported(UnsupportedCodec) / Failed(Protocol); never throws }
    //   SIDE_EFFECTS: none
    //   LINKS: M-RTSP-CORE, fn-parseMediaSections
    // END_CONTRACT: parse
    fun parse(sdp: String): SdpResult {
        // START_BLOCK_PARSE_SDP
        return try {
            parseMediaSections(sdp)
        } catch (e: Exception) {
            // Totality guard (T-13-03): unexpected shapes degrade to a typed protocol error, never a crash.
            SdpResult.Failed(RtspError.Protocol("sdp_parse_${e.javaClass.simpleName}"))
        }
        // END_BLOCK_PARSE_SDP
    }

    private fun parseMediaSections(sdp: String): SdpResult {
        // START_BLOCK_SELECT_TRACKS
        if (sdp.isBlank()) return SdpResult.Failed(RtspError.Protocol("sdp_empty"))
        val lines = sdp.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("b=") }
        var sessionControl = ""
        // Media sections: (type, m-line attrs, attribute list). SDP uses "m=<media> <port> <proto> <fmt...>"
        // and "a=<attr>"; the type letter is at index 0 of each line.
        data class Section(val type: String, val payloads: List<Int>, val attrs: MutableList<String>)
        val sections = ArrayList<Section>()
        var current: Section? = null
        for (line in lines) {
            when {
                line.startsWith("a=control:") && current == null ->
                    sessionControl = line.substringAfter(":")
                line.startsWith("m=") -> {
                    val parts = line.split(' ').filter { it.isNotEmpty() }
                    // parts[0] is the whole "m=<media>" token: media type inside it, then port, proto, fmt...
                    val type = parts.getOrElse(0) { "" }.removePrefix("m=")
                    // port/proto occupy indices 1..2 ("0" "RTP/AVP"); payload list starts at index 3.
                    val payloads = parts.drop(3).mapNotNull { it.toIntOrNull() }
                    current = Section(type, payloads, ArrayList())
                    sections += current
                }
                line.startsWith("a=") && current != null -> current.attrs += line.substring(2)
            }
        }
        val videoSections = sections.filter { it.type == "video" }
        if (videoSections.isEmpty()) return SdpResult.Failed(RtspError.Protocol("sdp_no_video"))
        // First video section that has an H264 rtpmap among its payload types wins (decision 5).
        var firstVideoSeen: Pair<Section, Int>? = null // section + representative pt for unsupported reporting
        var chosen: Triple<Section, Int, RtpMap>? = null
        var ignored = 0
        for (sec in videoSections) {
            val h264Pt = sec.payloads.firstOrNull { pt ->
                rtpmap(sec.attrs, pt)?.name in H264_NAMES
            }
            if (h264Pt == null) {
                // Report the first advertised payload of the FIRST non-H264 video line (decision 2).
                if (firstVideoSeen == null) {
                    val rep = sec.payloads.firstOrNull() ?: continue
                    firstVideoSeen = sec to rep
                }
                continue
            }
            if (chosen == null) chosen = Triple(sec, h264Pt, rtpmap(sec.attrs, h264Pt)!!) else ignored++
        }
        if (chosen == null) {
            // Video exists but no H264. A payload with NO rtpmap at all is a malformed descriptor -> Failed;
            // a named non-H264 codec (H265/MJPEG/...) -> Unsupported with its advertised name.
            val (sec, rep) = firstVideoSeen ?: return SdpResult.Failed(RtspError.Protocol("sdp_no_video_payload"))
            val map = rtpmap(sec.attrs, rep) ?: return SdpResult.Failed(RtspError.Protocol("sdp_missing_rtpmap"))
            return SdpResult.Unsupported(
                RtspError.UnsupportedCodec(rep, displayCodecName(map.name, map.raw))
            )
        }
        // END_BLOCK_SELECT_TRACKS

        // START_BLOCK_BUILD_VIDEO_TRACK
        val (vSec, vPt, vMap) = chosen
        val fmtp = attrValue(vSec.attrs, "fmtp", vPt)
        val mode = intParam(fmtp, "packetization-mode") ?: 1 // tolerant default documented in contract
        val csd = spropToCsd(kvParam(fmtp, "sprop-parameter-sets"))
        val vControl = attrValue(vSec.attrs, "control", null) ?: sessionControl
        if (vControl.isBlank()) return SdpResult.Failed(RtspError.Protocol("sdp_missing_control"))
        val video = VideoTrack(
            payloadType = vPt,
            packetizationMode = mode.coerceIn(0, 1),
            csd = csd,
            clockRate = vMap.clockRate,
            control = vControl,
        )
        // END_BLOCK_BUILD_VIDEO_TRACK

        // START_BLOCK_BUILD_AUDIO_TRACK
        var audio: AudioTrack? = null
        val aSec = sections.firstOrNull { it.type == "audio" }
        if (aSec != null) {
            val aPt = aSec.payloads.firstOrNull { pt -> rtpmap(aSec.attrs, pt)?.name == "MPEG4-GENERIC" }
            val aMap = aPt?.let { rtpmap(aSec.attrs, it) }
            if (aPt != null && aMap != null) {
                val aFmtp = attrValue(aSec.attrs, "fmtp", aPt)
                val modeStr = kvParam(aFmtp, "mode")?.uppercase(Locale.ROOT)
                if (modeStr == "AAC-HBR") {
                    val config = hexToBytes(kvParam(aFmtp, "config") ?: "")
                    audio = AudioTrack(
                        payloadType = aPt,
                        sampleRateHz = aMap.clockRate, // MPEG4-GENERIC rtpmap clock field IS the sample rate (RFC 3640)
                        channels = aMap.params.getOrNull(0)?.toIntOrNull() ?: 1,
                        config = config,
                        sizeLength = intParam(aFmtp, "sizelength") ?: 13,
                        indexLength = intParam(aFmtp, "indexlength") ?: 3,
                        clockRate = aMap.clockRate,
                        control = attrValue(aSec.attrs, "control", null) ?: sessionControl,
                    )
                }
            }
            if (audio == null) {
                // MP4A-LATM is an explicitly unsupported encoding in v1 (RESEARCH Q3#5): refuse with a typed
                // error so D-05 probe shows a clear reason. Other shapes (PCMU, no rtpmap) are ignored —
                // live keeps working without sound rather than failing. Value-free log either way.
                val repPt = aSec.payloads.firstOrNull()
                val enc = repPt?.let { rtpmap(aSec.attrs, it)?.name ?: "PT$it" } ?: "NONE"
                if (enc == "MP4A-LATM") {
                    return SdpResult.Unsupported(
                        RtspError.UnsupportedCodec(repPt ?: 0, displayCodecName(enc, null))
                    )
                }
                Timber.sdp("audio=ignored encoding=$enc")
            }
        }
        // END_BLOCK_BUILD_AUDIO_TRACK

        return SdpResult.Ok(RtspMediaPlan(video, audio), ignored)
    }

    private data class RtpMap(val name: String, val clockRate: Int, val params: List<String>, val raw: String)

    private fun rtpmap(attrs: List<String>, pt: Int): RtpMap? {
        // "a=rtpmap:<pt> <encoding>/<clock>[/<params...>]" — attrs stored without the leading "a=".
        val line = attrs.firstOrNull { it.startsWith("rtpmap:$pt ") } ?: return null
        val spec = line.substringAfter(' ')
        val slashParts = spec.split('/')
        val name = slashParts.getOrElse(0) { "" }.uppercase(Locale.ROOT)
        // "MPEG4-GENERIC/16000/1": slash[1] is the clock/sample-rate field, slash[2] the channel count.
        val clock = slashParts.getOrNull(1)?.toIntOrNull() ?: 0
        // MPEG4-GENERIC/16000/1 -> clockRate=16000, params=[1]. RTSP cameras commonly put the SAMPLE RATE in
        // the first slash field; RFC 3640 says the rtpmap clock for mpeg4-generic is the sampling frequency.
        return RtpMap(name, clock, slashParts.drop(2), spec)
    }

    // fmtp:<pt> <params...> or a plain attribute like control:<token>. With pt != null, match that payload's
    // line and return everything after "<key>:<pt> ". With pt == null, first line starting with "key:".
    private fun attrValue(attrs: List<String>, key: String, pt: Int?): String? {
        if (pt == null) {
            val line = attrs.firstOrNull { it.startsWith("$key:") } ?: return null
            return line.substringAfter(':')
        }
        val prefix = "$key:$pt"
        val line = attrs.firstOrNull { it.startsWith(prefix) } ?: return null
        var rest = line.substring(prefix.length)
        // Strip exactly one separating space (fmtp value is space-separated from the payload number).
        if (rest.startsWith(" ")) rest = rest.substring(1)
        return rest.trim()
    }

    private fun kvParam(fmtp: String?, key: String): String? {
        fmtp ?: return null
        return fmtp.split(';').asSequence()
            .map { it.trim() }
            .firstOrNull { it.substringBefore('=').trim().equals(key, ignoreCase = true) }
            ?.substringAfter('=')?.trim()
    }

    private fun intParam(fmtp: String?, key: String): Int? = kvParam(fmtp, key)?.toIntOrNull()

    // sprop-parameter-sets=<b64>,<b64>[,...] -> Annex-B-prefixed NAL list (4-byte start code, NalUtils shape).
    private fun spropToCsd(sprop: String?): List<ByteArray> {
        if (sprop.isNullOrEmpty()) return emptyList()
        return sprop.split(',').mapNotNull { part ->
            try {
                val nal = Base64.getDecoder().decode(part.trim())
                if (nal.isEmpty()) null else byteArrayOf(0, 0, 0, 1) + nal
            } catch (e: IllegalArgumentException) {
                null // malformed base64 segment: skip, decoder falls back to in-band SPS/PPS
            }
        }
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { !it.isWhitespace() }
        if (clean.length % 2 != 0) return ByteArray(0)
        return clean.chunked(2).map { it.toIntOrNull(16)?.toByte() ?: 0 }.toByteArray()
    }

    private fun displayCodecName(normalized: String, raw: String?): String {
        // Preserve the SDP's own casing for known families (H265 vs h265 both reported as H265 text below).
        val rawName = raw?.substringBefore('/')?.trim() ?: normalized
        return when {
            normalized in H265_NAMES -> "H265"
            normalized in NON_VIDEO_NAMES || normalized.contains("MJPEG") -> "MJPEG"
            normalized == "MP4A-LATM" -> "aac-latm"
            else -> rawName
        }
    }
}

// START_BLOCK_LOGGING
// Tiny indirection so the parser stays android-free AND silent on plain JVM runs: no Timber dependency in
// this module (the repo rule is value-free structured logs; here even that is optional at unit level).
private object Timber {
    fun sdp(message: String) {
        // Deliberately no-op sink; RtspClient (13-02) wires real logging at the integration seam.
        // Contract invariant: `message` must stay value-free (encoding names, counts, payload types only).
    }
}
// END_BLOCK_LOGGING
