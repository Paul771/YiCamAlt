// FILE: CameraCommandService.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Validate + dispatch camera commands (PTZ/IR/Status LED) exclusively over in-session P2P IOCTRL (CommandLinkPort).
//   SCOPE: model-support and online checks against the camera cache, active CommandLinkPort liveness check,
//     CameraControlCodec encoding, and typed errors (UnsupportedModel, CameraOffline, NotConnected, Unsupported, SendFailed, Timeout).
//     Emits value-free BLOCK_VALIDATE_COMMAND / BLOCK_SEND_COMMAND markers.
//   DEPENDS: M-CAMERA-CMD (CameraControlCodec), M-CAMERA-LIST (CameraDao), M-LIVE-SESSION (CommandLinkPort)
//   LINKS: M-CAMERA-CMD, M-CAMERA-LIST, M-LIVE-SESSION
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.camera

import com.yicamalt.database.CameraDao
import com.yicamalt.live.CommandLinkPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   CameraCommandService - facade validating + dispatching P2P IOCTRL camera commands via CommandLinkPort.
//   CameraCommandError - typed errors (UnsupportedModel, CameraOffline, NotConnected, Unsupported, SendFailed, Timeout).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 11-02 (CTRL-06): deleted CommandTransport / CommandTransportRetrofit (provisional cloud control endpoint);
//     refactored to dispatch PTZ/IR/Status LED via CommandLinkPort + CameraControlCodec, returning NotConnected/Unsupported when appropriate.
//   PREVIOUS: v0.1.1 - SEC-01: command logs carry cmd/pan/tilt only, never device id.
// END_CHANGE_SUMMARY

sealed class CameraCommandError(message: String) : Error(message) {
    object UnsupportedModel : CameraCommandError("CMD_UNSUPPORTED_MODEL: command not supported by this camera")
    object CameraOffline : CameraCommandError("CMD_CAMERA_OFFLINE: camera is not online")
    object NotConnected : CameraCommandError("CMD_NOT_CONNECTED: no active live P2P session for this camera")
    object Unsupported : CameraCommandError("CMD_UNSUPPORTED: command not supported over P2P IOCTRL")
    object SendFailed : CameraCommandError("CMD_SEND_FAILED: P2P IOCTRL send failed")
    object Timeout : CameraCommandError("CMD_TIMEOUT: no acknowledgement within budget")
}

@Singleton
class CameraCommandService private constructor(
    private val cameraDao: CameraDao,
    private val portProvider: (String) -> CommandLinkPort?,
) {
    @Inject
    constructor(cameraDao: CameraDao) : this(cameraDao, { null })

    internal constructor(
        cameraDao: CameraDao,
        port: CommandLinkPort?,
    ) : this(cameraDao, { port })

    internal constructor(
        cameraDao: CameraDao,
        ports: (String) -> CommandLinkPort?,
        @Suppress("UNUSED_PARAMETER") marker: Unit = Unit,
    ) : this(cameraDao, ports)

    /** Send a PTZ rotation. joystickDx/Dy in [-1, 1]. */
    suspend fun sendPTZ(deviceId: String, joystickDx: Float, joystickDy: Float) =
        dispatchIoCtrl(deviceId, CameraCommandType.PTZ) { bigEndian ->
            CameraControlCodec.ptzFromJoystick(joystickDx, joystickDy, bigEndian)
        }

    /** Immediately stop PTZ movement. */
    suspend fun stopPTZ(deviceId: String) =
        dispatchIoCtrl(deviceId, CameraCommandType.PTZ) {
            CameraControlCodec.ptzStop()
        }

    /** Set 3-state IR night vision mode (AUTO / ON / OFF). */
    suspend fun setIrMode(deviceId: String, mode: IrMode) =
        dispatchIoCtrl(deviceId, CameraCommandType.IR) { bigEndian ->
            CameraControlCodec.setIrMode(mode, bigEndian)
        }

    suspend fun toggleIR(deviceId: String, on: Boolean) =
        setIrMode(deviceId, if (on) IrMode.ON else IrMode.OFF)

    /** Toggle the camera front status LED (true = ON, false = OFF). */
    suspend fun setStatusLed(deviceId: String, enabled: Boolean) =
        dispatchIoCtrl(deviceId, CameraCommandType.STATUS_LED) { bigEndian ->
            CameraControlCodec.setStatusLed(enabled, bigEndian)
        }

    suspend fun toggleSound(deviceId: String, on: Boolean): Unit =
        throw CameraCommandError.Unsupported

    suspend fun capturePhoto(deviceId: String): Unit =
        throw CameraCommandError.Unsupported

    suspend fun setRecordingMode(deviceId: String, on: Boolean): Unit =
        throw CameraCommandError.Unsupported

    private suspend fun dispatchIoCtrl(
        deviceId: String,
        type: CameraCommandType,
        encode: (bigEndian: Boolean) -> IoCtrlFrame,
    ) = withContext(Dispatchers.IO) {
        // START_BLOCK_VALIDATE_COMMAND
        Timber.d("[CameraCmd][dispatch][BLOCK_VALIDATE_COMMAND] cmd=%s", type.name)
        val camera = cameraDao.getById(deviceId) ?: throw CameraCommandError.UnsupportedModel
        if (!camera.online) throw CameraCommandError.CameraOffline
        if (type == CameraCommandType.PTZ && !camera.ptz_supported && !DeviceRecordParser.supportsPtzModel(camera.model)) {
            throw CameraCommandError.UnsupportedModel
        }
        val port = portProvider(deviceId)?.takeIf { it.isLive() }
            ?: throw CameraCommandError.NotConnected
        // END_BLOCK_VALIDATE_COMMAND

        // START_BLOCK_SEND_COMMAND
        val frame = encode(port.bigEndian)
        val acked = port.sendIoCtrl(frame.type, frame.payload)
        Timber.d("[CameraCmd][dispatch][BLOCK_SEND_COMMAND] cmd=%s ioType=%d sent=%b", type.name, frame.type, acked)
        // END_BLOCK_SEND_COMMAND
        if (!acked) throw CameraCommandError.SendFailed
    }
}
