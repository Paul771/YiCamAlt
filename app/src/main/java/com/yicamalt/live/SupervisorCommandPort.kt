// FILE: SupervisorCommandPort.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: CommandLinkPort over LiveSessionSupervisor: dispatches camera control IOCTRLs to whichever link is Live now.
//   SCOPE: pure delegation (transport, bigEndian, ioCtrlReplies, isLive, sendIoCtrl, nextUseCount). No state, no logging.
//   DEPENDS: M-LIVE-SESSION (LiveSessionSupervisor), CommandLinkPort, M-STREAM-CORE, camera (TransportType)
//   LINKS: M-LIVE-SESSION, V-M-LIVE-SESSION, M-CAMERA-CMD
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.live

import com.yicamalt.camera.TransportType
import com.yicamalt.stream.LinkIoCtrlReply
import kotlinx.coroutines.flow.Flow

// START_MODULE_MAP
//   SupervisorCommandPort - CommandLinkPort delegating to LiveSessionSupervisor.liveLinkOrNull().
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-02 Task 1: created SupervisorCommandPort mirroring SupervisorArchivePort.
// END_CHANGE_SUMMARY

class SupervisorCommandPort internal constructor(
    private val supervisor: LiveSessionSupervisor,
    override val transport: TransportType,
) : CommandLinkPort {
    override val bigEndian: Boolean get() = transport == TransportType.TNP
    override val ioCtrlReplies: Flow<LinkIoCtrlReply> get() = supervisor.ioCtrlReplies
    override fun isLive(): Boolean = supervisor.liveLinkOrNull() != null
    override fun sendIoCtrl(type: Int, payload: ByteArray): Boolean =
        supervisor.liveLinkOrNull()?.sendIoCtrl(type, payload) ?: false
    override fun nextUseCount(): Int? = supervisor.liveLinkOrNull()?.nextUseCount()
}
