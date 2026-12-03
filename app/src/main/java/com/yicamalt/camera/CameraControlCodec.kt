// FILE: CameraControlCodec.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Byte-order-aware TNP (big-endian) and TUTK (little-endian) IOCTRL builders and reply parsers for PTZ, IR night vision, and Status LED.
//   SCOPE: IrMode, PtzDirection, IoCtrlFrame, DevInfoControlState, directionFromJoystick (clamped [-1, 1] with deadzone),
//     ptzMove (16402), ptzStop (16403), setIrMode (4897), setStatusLed (4869), devInfoRequest (816),
//     parseDevInfoControlState (817 offsets 10 & 49), parseAckSuccess (4898/4877). Pure functions, no I/O, no logging.
//   DEPENDS: none
//   LINKS: M-CAMERA-CMD, V-M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.camera

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

// START_MODULE_MAP
//   IrMode - 3-state IR night-vision mode (AUTO=1, OFF=2, ON=3).
//   PtzDirection - discrete 8-way PTZ direction + STOP matching com.xiaoyi.camera.sdk.PanDirection.
//   IoCtrlFrame - (type, payload) wire frame ready for CommandLinkPort.sendIoCtrl.
//   DevInfoControlState - parsed IR mode (offset 10) and Status LED state (offset 49) from IOCTRL 817.
//   CameraControlCodec - pure TNP BE / TUTK LE builders and parsers per 11-CAPTURE-FINDINGS.md.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-02 Task 1: created byte-exact TNP BE / TUTK LE codec from 11-CAPTURE-FINDINGS.md.
// END_CHANGE_SUMMARY

enum class IrMode(val wireValue: Int) {
    AUTO(1),
    OFF(2),
    ON(3),
    ;

    companion object {
        fun fromWire(value: Int): IrMode? = entries.firstOrNull { it.wireValue == value }
    }
}

enum class PtzDirection(val wireValue: Int) {
    STOP(0),
    UP(1),
    DOWN(2),
    LEFT(3),
    RIGHT(4),
    UP_LEFT(5),
    DOWN_LEFT(6),
    UP_RIGHT(7),
    DOWN_RIGHT(8),
}

data class IoCtrlFrame(
    val type: Int,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is IoCtrlFrame) return false
        return type == other.type && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = 31 * type + payload.contentHashCode()
}

data class DevInfoControlState(
    val irMode: IrMode?,
    val statusLedEnabled: Boolean?,
)

object CameraControlCodec {

    const val IOCTRL_PTZ_MOVE = 16402        // 0x4012 IOTYPE_USER_PTZ_DIRECTION_CTRL
    const val IOCTRL_PTZ_STOP = 16403        // 0x4013 IOTYPE_USER_PTZ_CTRL_STOP
    const val IOCTRL_SET_IR_MODE = 4897      // 0x1321 IOTYPE_USER_IPCAM_SET_DAYNIGHT_MODE
    const val IOCTRL_SET_IR_MODE_RESP = 4898 // 0x1322 IOTYPE_USER_IPCAM_SET_DAYNIGHT_MODE_RESP
    const val IOCTRL_SET_STATUS_LED = 4869   // 0x1305 IOTYPE_USER_IPCAM_CLOSE_LIGHT_REQ
    const val IOCTRL_SET_STATUS_LED_RESP = 4877 // 0x130d IOTYPE_USER_IPCAM_CLOSE_LIGHT_RESP
    const val IOCTRL_DEVINFO_REQ = 816       // 0x0330 IOTYPE_USER_IPCAM_DEVINFO_REQ
    const val IOCTRL_DEVINFO_RESP = 817      // 0x0331 IOTYPE_USER_IPCAM_DEVINFO_RESP

    const val PTZ_DEADZONE = 0.2f

    private const val PTZ_MOVE_SIZE = 8
    private const val PTZ_STOP_SIZE = 4
    private const val IR_MODE_SIZE = 32
    private const val STATUS_LED_SIZE = 4
    private const val DEVINFO_REQ_SIZE = 4
    private const val DEVINFO_IR_OFFSET = 10
    private const val DEVINFO_LED_OFFSET = 49

    // START_CONTRACT: directionFromJoystick
    //   PURPOSE: Map normalized joystick (dx, dy) in [-1, 1] (+dx = right, +dy = up) to 8-way PtzDirection or STOP.
    //   INPUTS: { dx: Float - horizontal axis; dy: Float - vertical axis (+up, -down) }
    //   OUTPUTS: { PtzDirection - STOP inside deadzone or on NaN, else nearest 45-degree sector }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD, T-11-04
    // END_CONTRACT: directionFromJoystick
    fun directionFromJoystick(dx: Float, dy: Float): PtzDirection {
        // START_BLOCK_JOYSTICK_MAP
        if (dx.isNaN() || dy.isNaN()) return PtzDirection.STOP
        val cx = dx.coerceIn(-1f, 1f)
        val cy = dy.coerceIn(-1f, 1f)
        if (hypot(cx, cy) < PTZ_DEADZONE) return PtzDirection.STOP
        val deg = atan2(cy, cx) * (180.0 / PI)
        return when {
            deg >= -22.5 && deg < 22.5 -> PtzDirection.RIGHT
            deg >= 22.5 && deg < 67.5 -> PtzDirection.UP_RIGHT
            deg >= 67.5 && deg < 112.5 -> PtzDirection.UP
            deg >= 112.5 && deg < 157.5 -> PtzDirection.UP_LEFT
            deg >= 157.5 || deg < -157.5 -> PtzDirection.LEFT
            deg >= -157.5 && deg < -112.5 -> PtzDirection.DOWN_LEFT
            deg >= -112.5 && deg < -67.5 -> PtzDirection.DOWN
            else -> PtzDirection.DOWN_RIGHT
        }
        // END_BLOCK_JOYSTICK_MAP
    }

    // START_CONTRACT: ptzMove
    //   PURPOSE: Encode 8-byte SMsgAVIoctrlPTZDireCTRL (16402) or 4-byte PTZ stop (16403) when direction is STOP.
    //   INPUTS: { direction: PtzDirection; bigEndian: Boolean - true for TNP, false for TUTK; speed: Int = 0 }
    //   OUTPUTS: { IoCtrlFrame }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
    // END_CONTRACT: ptzMove
    fun ptzMove(direction: PtzDirection, bigEndian: Boolean, speed: Int = 0): IoCtrlFrame {
        // START_BLOCK_ENCODE_PTZ_MOVE
        if (direction == PtzDirection.STOP) return ptzStop()
        val buf = ByteBuffer.allocate(PTZ_MOVE_SIZE).order(order(bigEndian))
        buf.putInt(direction.wireValue)
        buf.putInt(speed)
        return IoCtrlFrame(IOCTRL_PTZ_MOVE, buf.array())
        // END_BLOCK_ENCODE_PTZ_MOVE
    }

    fun ptzFromJoystick(dx: Float, dy: Float, bigEndian: Boolean, speed: Int = 0): IoCtrlFrame =
        ptzMove(directionFromJoystick(dx, dy), bigEndian, speed)

    // START_CONTRACT: ptzStop
    //   PURPOSE: Encode 4-zero-byte IOTYPE_USER_PTZ_CTRL_STOP (16403).
    //   INPUTS: none
    //   OUTPUTS: { IoCtrlFrame }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
    // END_CONTRACT: ptzStop
    fun ptzStop(): IoCtrlFrame = IoCtrlFrame(IOCTRL_PTZ_STOP, ByteArray(PTZ_STOP_SIZE))

    // START_CONTRACT: setIrMode
    //   PURPOSE: Encode 32-byte SMsAVIoctrlDayNightMode (4897): mode (1=AUTO, 2=OFF, 3=ON), epoch day2night/night2day, 12B zero tail.
    //   INPUTS: { mode: IrMode; bigEndian: Boolean - true for TNP, false for TUTK }
    //   OUTPUTS: { IoCtrlFrame }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
    // END_CONTRACT: setIrMode
    fun setIrMode(mode: IrMode, bigEndian: Boolean): IoCtrlFrame {
        // START_BLOCK_ENCODE_IR_MODE
        val buf = ByteBuffer.allocate(IR_MODE_SIZE).order(order(bigEndian))
        buf.putInt(mode.wireValue)
        putEpochTimeDay(buf) // day2night (0L GMT -> 1970-01-01 00:00:00, wday=4)
        putEpochTimeDay(buf) // night2day (0L GMT)
        return IoCtrlFrame(IOCTRL_SET_IR_MODE, buf.array())
        // END_BLOCK_ENCODE_IR_MODE
    }

    // START_CONTRACT: setStatusLed
    //   PURPOSE: Encode 4-byte SMsgAVIoctrlDeviceSwitchReq (4869): 0 = LED ON, 1 = LED OFF.
    //   INPUTS: { enabled: Boolean; bigEndian: Boolean - true for TNP, false for TUTK }
    //   OUTPUTS: { IoCtrlFrame }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
    // END_CONTRACT: setStatusLed
    fun setStatusLed(enabled: Boolean, bigEndian: Boolean): IoCtrlFrame {
        // START_BLOCK_ENCODE_STATUS_LED
        val buf = ByteBuffer.allocate(STATUS_LED_SIZE).order(order(bigEndian))
        buf.putInt(if (enabled) 0 else 1)
        return IoCtrlFrame(IOCTRL_SET_STATUS_LED, buf.array())
        // END_BLOCK_ENCODE_STATUS_LED
    }

    fun devInfoRequest(): IoCtrlFrame = IoCtrlFrame(IOCTRL_DEVINFO_REQ, ByteArray(DEVINFO_REQ_SIZE))

    // START_CONTRACT: parseDevInfoControlState
    //   PURPOSE: Extract day_night_mode (byte [10]) and close_light (byte [49]) from IOCTRL 817 payload.
    //   INPUTS: { payload: ByteArray }
    //   OUTPUTS: { DevInfoControlState? - null when payload <= 10 bytes }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
    // END_CONTRACT: parseDevInfoControlState
    fun parseDevInfoControlState(payload: ByteArray): DevInfoControlState? {
        // START_BLOCK_PARSE_DEVINFO_CTRL
        if (payload.size <= DEVINFO_IR_OFFSET) return null
        val irMode = IrMode.fromWire(payload[DEVINFO_IR_OFFSET].toInt() and 0xFF)
        val ledEnabled = if (payload.size > DEVINFO_LED_OFFSET) {
            (payload[DEVINFO_LED_OFFSET].toInt() and 0xFF) != 1
        } else {
            null
        }
        return DevInfoControlState(irMode = irMode, statusLedEnabled = ledEnabled)
        // END_BLOCK_PARSE_DEVINFO_CTRL
    }

    // START_CONTRACT: parseAckSuccess
    //   PURPOSE: Parse ch0 IOCTRL reply (4898 / 4877): 4-byte 0 status or >=52B SMsgAVIoctrlDeviceInfoResp (TNP 344B).
    //   INPUTS: { payload: ByteArray; bigEndian: Boolean }
    //   OUTPUTS: { Boolean }
    //   SIDE_EFFECTS: none
    //   LINKS: M-CAMERA-CMD
    // END_CONTRACT: parseAckSuccess
    fun parseAckSuccess(payload: ByteArray, bigEndian: Boolean): Boolean {
        if (payload.size >= 52 && parseDevInfoControlState(payload) != null) return true
        if (payload.size < 4) return false
        return ByteBuffer.wrap(payload).order(order(bigEndian)).getInt(0) == 0
    }

    private fun order(bigEndian: Boolean): ByteOrder =
        if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN

    private fun putEpochTimeDay(buf: ByteBuffer) {
        buf.putShort(1970)
        buf.put(1) // month
        buf.put(1) // day
        buf.put(4) // wday (Thursday)
        buf.put(0) // hour
        buf.put(0) // minute
        buf.put(0) // second
    }
}
