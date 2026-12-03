// FILE: CameraControlCodecTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify byte-exact TNP (big-endian) and TUTK (little-endian) IOCTRL encoding and reply parsing in CameraControlCodec.
//   SCOPE: PTZ move (16402) / stop (16403) / joystick clamping & deadzone, IR mode (4897), Status LED (4869),
//     DevInfo (817 offsets 10 & 49), and ack parsing (4898/4877).
//   DEPENDS: CameraControlCodec
//   LINKS: V-M-CAMERA-CMD, 11-CAPTURE-FINDINGS.md
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.camera

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   CameraControlCodecTest - byte-exact TNP BE & TUTK LE tests for PTZ, IR, LED, and 817 readback.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-02 Task 1: byte-exact codec tests matching 11-CAPTURE-FINDINGS.md.
// END_CHANGE_SUMMARY

class CameraControlCodecTest {

    @Test
    fun `ptz move TNP big-endian encodes 8 bytes with direction and speed 0`() {
        val frame = CameraControlCodec.ptzMove(PtzDirection.UP_LEFT, bigEndian = true)
        assertEquals(16402, frame.type)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x05, 0x00, 0x00, 0x00, 0x00),
            frame.payload,
        )
    }

    @Test
    fun `ptz move TUTK little-endian encodes 8 bytes with direction and speed 0`() {
        val frame = CameraControlCodec.ptzMove(PtzDirection.DOWN_RIGHT, bigEndian = false)
        assertEquals(16402, frame.type)
        assertArrayEquals(
            byteArrayOf(0x08, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            frame.payload,
        )
    }

    @Test
    fun `ptz stop encodes 4 zero bytes with type 16403`() {
        val frame = CameraControlCodec.ptzStop()
        assertEquals(16403, frame.type)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x00), frame.payload)
        assertEquals(frame, CameraControlCodec.ptzMove(PtzDirection.STOP, bigEndian = true))
        assertEquals(frame, CameraControlCodec.ptzMove(PtzDirection.STOP, bigEndian = false))
    }

    @Test
    fun `joystick direction clamps out-of-range inputs and maps deadzone and NaN to STOP`() {
        assertEquals(PtzDirection.STOP, CameraControlCodec.directionFromJoystick(0.05f, -0.05f))
        assertEquals(PtzDirection.STOP, CameraControlCodec.directionFromJoystick(Float.NaN, 0.5f))
        assertEquals(PtzDirection.RIGHT, CameraControlCodec.directionFromJoystick(5f, 0f))
        assertEquals(PtzDirection.LEFT, CameraControlCodec.directionFromJoystick(-5f, 0f))
        assertEquals(PtzDirection.UP, CameraControlCodec.directionFromJoystick(0f, 3f))
        assertEquals(PtzDirection.DOWN, CameraControlCodec.directionFromJoystick(0f, -3f))
        assertEquals(PtzDirection.UP_RIGHT, CameraControlCodec.directionFromJoystick(0.8f, 0.8f))
        assertEquals(PtzDirection.UP_LEFT, CameraControlCodec.directionFromJoystick(-0.8f, 0.8f))
        assertEquals(PtzDirection.DOWN_LEFT, CameraControlCodec.directionFromJoystick(-0.8f, -0.8f))
        assertEquals(PtzDirection.DOWN_RIGHT, CameraControlCodec.directionFromJoystick(0.8f, -0.8f))
    }

    @Test
    fun `ir mode TNP big-endian encodes 32 bytes with 1970 epoch STimeDay`() {
        val frame = CameraControlCodec.setIrMode(IrMode.ON, bigEndian = true)
        assertEquals(4897, frame.type)
        assertEquals(32, frame.payload.size)
        // [0..3] = 3 (BE)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x03), frame.payload.copyOfRange(0, 4))
        // [4..11] = STimeDay(1970=0x07B2 BE, month=1, day=1, wday=4, 0, 0, 0)
        assertArrayEquals(
            byteArrayOf(0x07, 0xB2.toByte(), 0x01, 0x01, 0x04, 0x00, 0x00, 0x00),
            frame.payload.copyOfRange(4, 12),
        )
        // [12..19] = same epoch STimeDay
        assertArrayEquals(
            byteArrayOf(0x07, 0xB2.toByte(), 0x01, 0x01, 0x04, 0x00, 0x00, 0x00),
            frame.payload.copyOfRange(12, 20),
        )
        // [20..31] = 12 zero bytes
        assertArrayEquals(ByteArray(12), frame.payload.copyOfRange(20, 32))
    }

    @Test
    fun `ir mode TUTK little-endian encodes 32 bytes with LE mode and year`() {
        val frame = CameraControlCodec.setIrMode(IrMode.OFF, bigEndian = false)
        assertEquals(4897, frame.type)
        assertEquals(32, frame.payload.size)
        assertArrayEquals(byteArrayOf(0x02, 0x00, 0x00, 0x00), frame.payload.copyOfRange(0, 4))
        assertArrayEquals(
            byteArrayOf(0xB2.toByte(), 0x07, 0x01, 0x01, 0x04, 0x00, 0x00, 0x00),
            frame.payload.copyOfRange(4, 12),
        )
    }

    @Test
    fun `status led encodes 0 for ON and 1 for OFF in transport byte order`() {
        val tnpOn = CameraControlCodec.setStatusLed(enabled = true, bigEndian = true)
        assertEquals(4869, tnpOn.type)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x00), tnpOn.payload)

        val tnpOff = CameraControlCodec.setStatusLed(enabled = false, bigEndian = true)
        assertEquals(4869, tnpOff.type)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x01), tnpOff.payload)

        val tutkOff = CameraControlCodec.setStatusLed(enabled = false, bigEndian = false)
        assertEquals(4869, tutkOff.type)
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x00, 0x00), tutkOff.payload)
    }

    @Test
    fun `parseDevInfoControlState reads day_night_mode at 10 and close_light at 49`() {
        assertNull(CameraControlCodec.parseDevInfoControlState(ByteArray(10)))

        val payload = ByteArray(56)
        payload[10] = 3 // ON
        payload[49] = 1 // close_light == 1 -> LED OFF
        val stateOff = CameraControlCodec.parseDevInfoControlState(payload)!!
        assertEquals(IrMode.ON, stateOff.irMode)
        assertEquals(false, stateOff.statusLedEnabled)

        payload[10] = 1 // AUTO
        payload[49] = 0 // close_light != 1 -> LED ON
        val stateOn = CameraControlCodec.parseDevInfoControlState(payload)!!
        assertEquals(IrMode.AUTO, stateOn.irMode)
        assertEquals(true, stateOn.statusLedEnabled)
    }

    @Test
    fun `parseAckSuccess handles BE and LE 4-byte replies and 344-byte DeviceInfoResp`() {
        assertTrue(CameraControlCodec.parseAckSuccess(byteArrayOf(0, 0, 0, 0), bigEndian = true))
        assertFalse(CameraControlCodec.parseAckSuccess(byteArrayOf(0, 0, 0, 1), bigEndian = true))
        assertFalse(CameraControlCodec.parseAckSuccess(byteArrayOf(1, 0, 0, 0), bigEndian = false))
        assertFalse(CameraControlCodec.parseAckSuccess(byteArrayOf(0, 0), bigEndian = true))

        val tnpDeviceInfoResp = ByteArray(344).apply {
            this[3] = 2 // hardware_version = 2 (non-zero BE)
            this[10] = 2 // day_night_mode = OFF
            this[49] = 1 // close_light = LED OFF
        }
        assertTrue(CameraControlCodec.parseAckSuccess(tnpDeviceInfoResp, bigEndian = true))
    }
}
