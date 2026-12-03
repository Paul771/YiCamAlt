// FILE: TalkbackLinkPort.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Narrow port for half-duplex outgoing talk-back audio over the active CameraLink.
//   SCOPE: isLive, startTalk, sendAudio, stopTalk.
//   DEPENDS: none
//   LINKS: M-LIVE-SESSION, M-UI-LIVEVIEW, M-STREAM-CORE
//   ROLE: TYPES
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.live

// START_MODULE_MAP
//   TalkbackLinkPort - narrow talk-back port over the active live link.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-01 Task 2: created TalkbackLinkPort for Phase 12 talk-back.
// END_CHANGE_SUMMARY

interface TalkbackLinkPort {
    fun isLive(): Boolean
    fun startTalk(): Boolean
    fun sendAudio(adtsFrame: ByteArray, timestampMs: Int): Boolean
    fun stopTalk(): Boolean
}
