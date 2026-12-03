// FILE: CameraLink.kt
// VERSION: 0.5.0
// START_MODULE_CONTRACT
//   PURPOSE: Transport-neutral port for one live P2P session to one camera (TNP now, TUTK conditionally).
//   SCOPE: CameraLink / CameraLinkFactory / P2pCredentialsSource ports and the LinkState, LinkInfo, LinkMode,
//     LinkError, LinkErrorKind, LinkOptions, LinkCapabilities values they expose; Phase 4 archive members (generic
//     IOCTRL send / replies, link-wide useCount, payload byte order, stream mode); Phase 12 talk-back defaults.
//   DEPENDS: M-P2P-CREDS (P2pCredentials, TransportType)
//   LINKS: M-STREAM-CORE, V-M-STREAM-CORE, M-TNP-LINK, M-TUTK-LINK
//   ROLE: TYPES
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.stream

import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

// START_MODULE_MAP
//   LinkMode - P2P | RELAY | TCP_RELAY | SDEV_RELAY | LAN | UNKNOWN (TNP bMode 0..3; TUTK mode 2 = LAN).
//   LinkInfo - transport, mode, lan flag, connect time; value-free.
//   LinkErrorKind - failure classes shown to the user (OFFLINE, CREDENTIALS, BUSY, KICKED, ...).
//   LinkError - kind + vendor/app code (0 when none).
//   LinkState - Idle | Connecting | Connected | Streaming | Failed (terminal) | Closed (terminal).
//   LinkOptions - per-press options (forceRelay).
//   LinkCapabilities - resolutionSwitch (null = unknown, false = 4881 unsupported); UNKNOWN shared constant flow.
//   CameraLink - one session: deviceId, state flow, start(sink), close(reason); default members setAudioSink(sink),
//     requestResolution(resolution) -> useCount?, capabilities flow; Phase 4 defaults sendIoCtrl(type, payload) -> Boolean,
//     ioCtrlReplies flow, nextUseCount() -> Int?, transportBigEndian, setStreamMode(mode); Phase 12 defaults
//     startTalk(), sendTalkAudio(adtsFrame, timestampMs), stopTalk().
//   CameraLinkFactory - open(credentials, options); one session per camera.
//   P2pCredentialsSource - credentialsFor(deviceId) -> P2pCredentials?; refreshCredentials(deviceId) (suspend, one
//     cloud refresh then the stored value; default = credentialsFor).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.5.0 - GSD plan 12-01 Task 2: Phase 12 talk-back port defaults (startTalk, sendTalkAudio, stopTalk).
//   PREVIOUS: v0.4.0 - GSD plan 04-00: Phase 4 archive port members with default bodies (sendIoCtrl, ioCtrlReplies,
//     nextUseCount, transportBigEndian, setStreamMode). INVARIANT kept: links never retry or reconnect.
//   PREVIOUS: v0.3.0 - GSD plan 03-00: Phase 3 port members with default bodies so existing links and test fakes
//     compile unchanged: setAudioSink, requestResolution, capabilities; LinkCapabilities value. Closed reason set gains
//     stall and network-change. INVARIANT kept: links never retry or reconnect.
//   PREVIOUS: v0.2.0 - Phase 2 review MED-4: P2pCredentialsSource.refreshCredentials, used by the single automatic
//     retry after WRONG_PASSWORD (vendor re-fetches the password before reconnecting). Links themselves still never
//     retry or reconnect; Failed / Closed stay terminal for a link.
//   PREVIOUS: v0.1.0 - GSD plan 02-00: contract-first port types for Phase 2. Doc comments use // only (no block comments).
//     INVARIANTS: no automatic reconnect (Failed / Closed are terminal); one session per camera; close() is
//     idempotent and bounded (~2 s).
// END_CHANGE_SUMMARY

// TNP bMode 0..3 map to P2P, RELAY, TCP_RELAY, SDEV_RELAY; TUTK mode 2 maps to LAN.
enum class LinkMode { P2P, RELAY, TCP_RELAY, SDEV_RELAY, LAN, UNKNOWN }

data class LinkInfo(val transport: TransportType, val mode: LinkMode, val lan: Boolean, val connectMs: Int)

enum class LinkErrorKind {
    NATIVE_UNAVAILABLE, NO_CREDENTIALS, UNSUPPORTED_TRANSPORT, ALREADY_OPEN, OFFLINE, CREDENTIALS,
    NETWORK, BUSY, WRONG_PASSWORD, REMOTE_CLOSED, KICKED, TIMEOUT, PROTOCOL, INTERNAL,
}

// [code] is the vendor or app code (e.g. -3006), 0 when none.
data class LinkError(val kind: LinkErrorKind, val code: Int)

sealed interface LinkState {
    object Idle : LinkState
    object Connecting : LinkState

    // Session up, startup burst not yet answered.
    data class Connected(val info: LinkInfo) : LinkState

    // First video unit received.
    data class Streaming(val info: LinkInfo, val authOk: Boolean) : LinkState

    // Terminal for this link; the link never retries (one retry on WRONG_PASSWORD may open a NEW link above it).
    data class Failed(val error: LinkError) : LinkState

    // Terminal; reason in {user, kicked, screen-left, background, error, timeout, stall, network-change}. error and
    // timeout normally end in Failed; the set is shared with the BLOCK_CLOSE log reason.
    data class Closed(val reason: String) : LinkState
}

data class LinkOptions(val forceRelay: Boolean = false)

// resolutionSwitch: null = unknown, false = the camera marked 4881 unsupported (TNP abilityRet == 1).
data class LinkCapabilities(val resolutionSwitch: Boolean? = null) {
    companion object {
        val UNKNOWN: StateFlow<LinkCapabilities> = MutableStateFlow(LinkCapabilities())
    }
}

interface CameraLink {
    val deviceId: String
    val state: StateFlow<LinkState>

    // Non-blocking: spawns the connect thread; units go to [sink] from reader threads. Second call is ignored.
    fun start(sink: VideoUnitSink)

    // Idempotent, callable from any thread, never blocks longer than ~2 s (abort + bounded join).
    fun close(reason: String = "user")

    // Call before start(). Audio units go to [sink] from a link thread; null (default) = audio discarded.
    fun setAudioSink(sink: AudioUnitSink?) {}

    // Non-blocking: queues IOCTRL 4881 [resolution, ++useCount] on the link writer thread. Returns the useCount sent,
    // or null when the link cannot send now (not connected, closing) or does not support it (default).
    fun requestResolution(resolution: Int): Int? = null

    val capabilities: StateFlow<LinkCapabilities> get() = LinkCapabilities.UNKNOWN

    // Non-blocking: queues one IOCTRL on the link writer. false when not connected, before the start command/burst, or closing.
    fun sendIoCtrl(type: Int, payload: ByteArray): Boolean = false

    // Replies the link does not consume (not 4882 / 9033); TNP only with authResult 0. Hot flow, no replay.
    val ioCtrlReplies: SharedFlow<LinkIoCtrlReply> get() = LinkIoCtrlReply.NONE

    // Next value of the ONE link-wide useCount (low byte goes on the wire); null when the link cannot send now.
    fun nextUseCount(): Int? = null

    // Byte order of IOCTRL payloads: TNP big-endian, TUTK little-endian.
    val transportBigEndian: Boolean get() = true

    // Informs the link what is streaming (TUTK suspends its -20012 limit outside LIVE). Default: ignored.
    fun setStreamMode(mode: StreamMode) {}

    // Half-duplex talk-back: startTalk sends 848, sendTalkAudio sends ADTS frame, stopTalk sends 849.
    fun startTalk(): Boolean = false

    fun sendTalkAudio(adtsFrame: ByteArray, timestampMs: Int): Boolean = false

    fun stopTalk(): Boolean = false
}

interface CameraLinkFactory {
    // One session per camera: when a link for credentials.deviceId is open, returns a link already in Failed(ALREADY_OPEN).
    fun open(credentials: P2pCredentials, options: LinkOptions): CameraLink
}

fun interface P2pCredentialsSource {
    fun credentialsFor(deviceId: String): P2pCredentials?

    // One cloud refresh of the camera's P2P data, then the stored value (null when unknown). Never throws for
    // network or server errors: the stored value is returned instead. Default: no refresh.
    suspend fun refreshCredentials(deviceId: String): P2pCredentials? = credentialsFor(deviceId)
}
