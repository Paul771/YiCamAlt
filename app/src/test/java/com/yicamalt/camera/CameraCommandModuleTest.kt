// FILE: CameraCommandModuleTest.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify M-CAMERA-CMD: PTZ normalization, offline/unsupported/disconnected gating, P2P IOCTRL dispatch payloads, and log redaction.
//   SCOPE: success + failure scenarios for V-M-CAMERA-CMD over CommandLinkPort; trace marker + RedactionScanner assertions.
//   DEPENDS: M-CAMERA-CMD, M-LIVE-SESSION (CommandLinkPort), TestInfrastructure
//   LINKS: V-M-CAMERA-CMD
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.camera

import com.yicamalt.database.CameraDao
import com.yicamalt.database.CameraEntity
import com.yicamalt.live.CommandLinkPort
import com.yicamalt.stream.LinkIoCtrlReply
import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   CmdDaoFake - in-memory CameraDao fake mirroring Room REPLACE-on-PK.
//   FakeCommandPort - CommandLinkPort fake capturing sent IOCTRL (type, payload) frames.
//   CameraCommandModuleTest - unit tests for CameraCommandService over P2P CommandLinkPort.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - GSD plan 11-02 (CTRL-06): migrated from deleted FakeTransport/CommandPayload to FakeCommandPort (CommandLinkPort).
// END_CHANGE_SUMMARY

/** In-memory CameraDao fake mirroring Room REPLACE-on-PK. */
private class CmdDaoFake : CameraDao() {
    val stored = mutableListOf<CameraEntity>()
    override fun getAll(): List<CameraEntity> = stored.toList()
    override fun getById(deviceId: String): CameraEntity? = stored.find { it.device_id == deviceId }
    override fun deleteAll() { stored.clear() }
    override fun count(): Int = stored.size
    override fun insertCameraRaw(entity: CameraEntity) {
        stored.removeAll { it.device_id == entity.device_id }
        stored += entity
    }
}

/** Captures IOCTRL frames instead of hitting a live P2P link. */
private class FakeCommandPort(
    override val transport: TransportType = TransportType.TNP,
) : CommandLinkPort {
    val sent = mutableListOf<Pair<Int, ByteArray>>()
    var live = true
    var ack = true
    override val bigEndian: Boolean get() = transport == TransportType.TNP
    override val ioCtrlReplies: Flow<LinkIoCtrlReply> = emptyFlow()
    override fun isLive(): Boolean = live
    override fun sendIoCtrl(type: Int, payload: ByteArray): Boolean {
        sent += type to payload
        return ack
    }
    override fun nextUseCount(): Int? = 1
}

class CameraCommandModuleTest {

    private val recorder = TraceRecorder()
    private val dao = CmdDaoFake()
    private val port = FakeCommandPort(TransportType.TNP)
    private lateinit var service: CameraCommandService

    @BeforeEach fun setUp() {
        recorder.plant()
        service = CameraCommandService(dao, port)
        dao.insertCamera(CameraEntity("dome-1", "Living Room", "YI_DOME", true, null, 0, 0, ptz_supported = true))
        dao.insertCamera(CameraEntity("bulb-1", "Hall", "YI_BULB", true, null, 0, 0, ptz_supported = false))
        dao.insertCamera(CameraEntity("off-1", "Yard", "YI_DOME", false, null, 0, 0, ptz_supported = true))
    }

    @AfterEach fun tearDown() { recorder.unplant() }

    @Test
    fun `scenario_1 PTZ command encoded as TNP IOCTRL 16402 and delivered`() {
        runBlocking { service.sendPTZ("dome-1", 1f, 0f) }
        assertEquals(1, port.sent.size)
        val (type, payload) = port.sent.first()
        assertEquals(CameraControlCodec.IOCTRL_PTZ_MOVE, type)
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x00), // RIGHT = 4 (BE)
            payload,
        )
        recorder.assertMarkerAppeared("BLOCK_VALIDATE_COMMAND")
        recorder.assertMarkerAppeared("BLOCK_SEND_COMMAND")
    }

    @Test
    fun `scenario_1b zero joystick yields PTZ stop 16403`() {
        runBlocking { service.sendPTZ("dome-1", 0f, 0f) }
        val (type, payload) = port.sent.first()
        assertEquals(CameraControlCodec.IOCTRL_PTZ_STOP, type)
        assertArrayEquals(ByteArray(4), payload)
    }

    @Test
    fun `scenario_2 IR and Status LED toggle delivered via IOCTRL`() {
        runBlocking {
            service.toggleIR("dome-1", true)
            service.setStatusLed("dome-1", false)
        }
        assertEquals(2, port.sent.size)
        assertEquals(CameraControlCodec.IOCTRL_SET_IR_MODE, port.sent[0].first)
        assertEquals(CameraControlCodec.IOCTRL_SET_STATUS_LED, port.sent[1].first)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x01), port.sent[1].second)
    }

    @Test
    fun `scenario_3 PTZ on non-ptz model is rejected before send`() {
        assertThrows(CameraCommandError.UnsupportedModel::class.java) {
            runBlocking { service.sendPTZ("bulb-1", 0.5f, 0.5f) }
        }
        assertTrue(port.sent.isEmpty(), "no IOCTRL call must happen for unsupported model")
    }

    @Test
    fun `scenario_4 command to offline camera is rejected`() {
        assertThrows(CameraCommandError.CameraOffline::class.java) {
            runBlocking { service.toggleIR("off-1", true) }
        }
        assertTrue(port.sent.isEmpty())
    }

    @Test
    fun `scenario_5 port rejection maps to SendFailed and unsupported op maps to Unsupported`() {
        port.ack = false
        assertThrows(CameraCommandError.SendFailed::class.java) {
            runBlocking { service.setStatusLed("dome-1", true) }
        }
        assertThrows(CameraCommandError.Unsupported::class.java) {
            runBlocking { service.capturePhoto("dome-1") }
        }
    }

    @Test
    fun `scenario_6 unknown device maps to UnsupportedModel and disconnected port maps to NotConnected`() {
        assertThrows(CameraCommandError.UnsupportedModel::class.java) {
            runBlocking { service.setIrMode("ghost-1", IrMode.AUTO) }
        }
        port.live = false
        assertThrows(CameraCommandError.NotConnected::class.java) {
            runBlocking { service.setIrMode("dome-1", IrMode.AUTO) }
        }
    }

    @Test
    fun `pure normalizer clamps to 90 degrees`() {
        val (pan, tilt) = PtzNormalizer.panTilt(3f, -3f)
        assertEquals(90, pan)
        assertEquals(-90, tilt)
    }

    @Test
    fun `redaction no device names or serials leak into command logs`() {
        val serial = "9876543210123"
        dao.insertCamera(CameraEntity(serial, "Garage", "YI_DOME", true, null, 0, 0, ptz_supported = true))
        runBlocking {
            service.sendPTZ("dome-1", 1f, 1f)
            service.sendPTZ(serial, 0.5f, 0.5f)
            service.toggleIR(serial, true)
        }
        recorder.assertMarkerAppeared("BLOCK_VALIDATE_COMMAND")
        recorder.assertMarkerAppeared("BLOCK_SEND_COMMAND")
        RedactionScanner().assertClean(recorder.bufferText(), extraLiterals = listOf("Living Room", "Garage", serial))
    }
}
