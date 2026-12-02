// FILE: CommandLinkPort.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Narrow port for in-session camera command IOCTRL dispatch over the active CameraLink.
//   SCOPE: transport endianness, liveness check, sendIoCtrl, ioCtrlReplies flow, nextUseCount.
//   DEPENDS: M-STREAM-CORE (LinkIoCtrlReply), camera (TransportType)
//   LINKS: M-LIVE-SESSION, M-CAMERA-CMD, M-UI-LIVEVIEW
//   ROLE: TYPES
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.live

import com.yicamalt.camera.TransportType
import com.yicamalt.stream.LinkIoCtrlReply
import kotlinx.coroutines.flow.Flow

// START_MODULE_MAP
//   CommandLinkPort - narrow command-channel port over the active live link.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-02 Task 1: created CommandLinkPort mirroring ArchiveLinkPort.
// END_CHANGE_SUMMARY

interface CommandLinkPort {
    val transport: TransportType
    val bigEndian: Boolean
    val ioCtrlReplies: Flow<LinkIoCtrlReply>
    fun isLive(): Boolean
    fun sendIoCtrl(type: Int, payload: ByteArray): Boolean
    fun nextUseCount(): Int?
}
