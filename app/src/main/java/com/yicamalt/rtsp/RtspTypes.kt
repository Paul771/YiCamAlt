// FILE: RtspTypes.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Shared error vocabulary and client configuration for the in-house RTSP protocol core (RTSP-02).
//   SCOPE: sealed RtspError hierarchy (seven variants), BadUrlReason enum, RtspConfig defaults. No parsing or IO here.
//   DEPENDS: none (pure JDK/Kotlin; android-free by contract)
//   LINKS: M-RTSP-CORE, V-M-RTSP-CORE, plan 13-02 RtspClient/RtspCameraLink map these onto LinkErrorKind
//     (Unauthorized -> WRONG_PASSWORD, Unreachable/Timeout -> NETWORK/OFFLINE, Protocol -> PROTOCOL)
//   ROLE: TYPES
//   MAP_MODE: EXPORTS
//   REDACTION INVARIANT (T-13-02): every toString() is value-free. Unreachable carries only a redaction-safe
//     token (scheme+port style, never host strings that look like user:pass, never IPv4 literals); no variant
//     ever carries credentials, nonces, or full URLs. Tests use SYNTH hosts per test/RedactionScanner conventions.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

// START_MODULE_MAP
//   RtspError - sealed interface: Unreachable | Unauthorized | BadUrl | UnsupportedCodec | Protocol |
//     SessionExpired | Timeout (value-free toString each).
//   BadUrlReason - MALFORMED | NON_RTSP_SCHEME | EMPTY_HOST.
//   RtspConfig - connect/read timeouts + keepalive margin divisor (defaults per 13-RESEARCH Q3#8).
//   ProbeErrorText - sealed form tokens: Unreachable | Unauthorized | BadUrl | UnsupportedCodec(name) | Timeout | Protocol.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 13-04 Task 2: ProbeErrorText added (form-facing probe vocabulary).
//   PREVIOUS: v0.1.0 - GSD plan 13-01 Task 1: created with the seven error variants fixed by the plan
//     (orchestrator decision 2: v1 = H.264+AAC only, hence UnsupportedCodec covers H.265/MJPEG/aac-latm).
// END_CHANGE_SUMMARY

enum class BadUrlReason { MALFORMED, NON_RTSP_SCHEME, EMPTY_HOST, NOT_FOUND }

sealed interface RtspError {

    // DNS failure / connect refused / socket timeout before any RTSP response. hostRedacted is a
    // scheme+port-style token only (e.g. "rtsp:*"); never a raw host or userinfo (RedactionScanner rule).
    data class Unreachable(val hostRedacted: String?, val causeName: String) : RtspError {
        override fun toString() = "RtspError.Unreachable(host=$hostRedacted, cause=$causeName)"
    }

    // Digest/Basic authentication exhausted (401 after the repeat attempt) -> supervisor WRONG_PASSWORD path.
    object Unauthorized : RtspError {
        override fun toString() = "RtspError.Unauthorized"
    }

    data class BadUrl(val reasonCode: BadUrlReason) : RtspError {
        override fun toString() = "RtspError.BadUrl(reason=$reasonCode)"
    }

    // SDP advertised only codecs outside the v1 scope (H.264 + AAC-hbr): H.265, MJPEG, aac-latm...
    data class UnsupportedCodec(val payloadType: Int, val encodingName: String) : RtspError {
        override fun toString() = "RtspError.UnsupportedCodec(pt=$payloadType, name=$encodingName)"
    }

    // Malformed RTSP responses, missing a=control, SETUP 461 UDP-required etc. detail carries no server text.
    data class Protocol(val detail: String) : RtspError {
        override fun toString() = "RtspError.Protocol(detail=$detail)"
    }

    // 454 Session Not Found: the session died mid-stream; caller reconnects a fresh link.
    object SessionExpired : RtspError {
        override fun toString() = "RtspError.SessionExpired"
    }

    // No response within the configured deadline.
    object Timeout : RtspError {
        override fun toString() = "RtspError.Timeout"
    }
}

data class RtspConfig(
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 10000,
    // Keepalive interval = session timeout / this divisor (RFC practice: <= timeout/2).
    val keepaliveMarginDivisor: Int = 2,
)

// START_CONTRACT: ProbeErrorText
//   PURPOSE: Form-facing probe outcome tokens for the D-05 gate (plan 13-04 Task 2 acceptance: covers every
//     RtspError variant incl. UnsupportedCodec with its codec name). Russian display strings live in the screen
//     layer; this enum is the machine-readable vocabulary the VM exposes.
//   INPUTS: n/a
//   OUTPUTS: n/a
//   SIDE_EFFECTS: none
//   LINKS: ui/cameras/AddRtspSourceViewModel.rtspProbeErrorToText, rtsp/RtspProbe
// END_CONTRACT: ProbeErrorText
sealed interface ProbeErrorText {
    data object Unreachable : ProbeErrorText
    data object Unauthorized : ProbeErrorText
    data object BadUrl : ProbeErrorText
    data class UnsupportedCodec(val codecName: String) : ProbeErrorText
    data object Timeout : ProbeErrorText
    data object Protocol : ProbeErrorText
}
