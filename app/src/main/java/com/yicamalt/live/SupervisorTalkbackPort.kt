// FILE: SupervisorTalkbackPort.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: TalkbackLinkPort over LiveSessionSupervisor: delegates half-duplex talk-back to the active live link.
//   SCOPE: pure delegation (isLive, startTalk, sendAudio, stopTalk) to LiveSessionSupervisor.liveLinkOrNull().
//   DEPENDS: M-LIVE-SESSION (LiveSessionSupervisor), TalkbackLinkPort, camera (TransportType)
//   LINKS: M-LIVE-SESSION, V-M-LIVE-SESSION
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.live

import com.yicamalt.camera.TransportType

// START_MODULE_MAP
//   SupervisorTalkbackPort - TalkbackLinkPort delegating to LiveSessionSupervisor.liveLinkOrNull().
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-01 Task 2: created SupervisorTalkbackPort mirroring SupervisorCommandPort.
// END_CHANGE_SUMMARY

class SupervisorTalkbackPort internal constructor(
    private val supervisor: LiveSessionSupervisor,
    val transport: TransportType,
) : TalkbackLinkPort {
    override fun isLive(): Boolean = supervisor.liveLinkOrNull() != null
    override fun startTalk(): Boolean = supervisor.liveLinkOrNull()?.startTalk() ?: false
    override fun sendAudio(adtsFrame: ByteArray, timestampMs: Int): Boolean =
        supervisor.liveLinkOrNull()?.sendTalkAudio(adtsFrame, timestampMs) ?: false
    override fun stopTalk(): Boolean = supervisor.liveLinkOrNull()?.stopTalk() ?: false
}
