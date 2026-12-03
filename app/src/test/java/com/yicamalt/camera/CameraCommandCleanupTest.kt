// FILE: CameraCommandCleanupTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify CTRL-06 cloud command deletion, DeviceRecordParser ptzSupported extraction, and CameraCommandService P2P routing.
//   SCOPE: Classpath absence of deleted YiCloudCommandApi/CommandTransportRetrofit/CommandPayload,
//     DeviceRecordParser move_control + model fallback, and TUTK LE / disconnected routing in CameraCommandService.
//   DEPENDS: CameraControlCodec, CameraCommandService, DeviceRecordParser, CommandLinkPort
//   LINKS: V-M-CAMERA-CMD, CTRL-03, CTRL-06
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.camera

import com.yicamalt.database.CameraDao
import com.yicamalt.database.CameraEntity
import com.yicamalt.live.CommandLinkPort
import com.yicamalt.stream.LinkIoCtrlReply
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// START_MODULE_MAP
//   CleanupDaoFake - minimal CameraDao fake for CameraCommandCleanupTest.
//   CleanupCommandPort - CommandLinkPort fake for TNP/TUTK routing checks.
//   CameraCommandCleanupTest - CTRL-06 + ptzSupported parser + P2P routing tests.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-02 Task 3: CTRL-06 deletion verification and DeviceRecordParser ptzSupported tests.
// END_CHANGE_SUMMARY

private class CleanupDaoFake : CameraDao() {
    private val rows = mutableMapOf<String, CameraEntity>()
    override fun getAll(): List<CameraEntity> = rows.values.toList()
    override fun getById(deviceId: String): CameraEntity? = rows[deviceId]
    override fun deleteAll() = rows.clear()
    override fun count(): Int = rows.size
    override fun insertCameraRaw(entity: CameraEntity) { rows[entity.device_id] = entity }
}

private class CleanupCommandPort(
    override val transport: TransportType,
    var live: Boolean = true,
) : CommandLinkPort {
    val sent = mutableListOf<Pair<Int, ByteArray>>()
    override val bigEndian: Boolean get() = transport == TransportType.TNP
    override val ioCtrlReplies: Flow<LinkIoCtrlReply> = emptyFlow()
    override fun isLive(): Boolean = live
    override fun sendIoCtrl(type: Int, payload: ByteArray): Boolean {
        sent += type to payload
        return true
    }
    override fun nextUseCount(): Int? = 1
}

class CameraCommandCleanupTest {

    @Test
    fun `CTRL-06 deleted cloud command stub classes are absent from classpath`() {
        val deletedClasses = listOf(
            "com.yicamalt.camera.YiCloudCommandApi",
            "com.yicamalt.camera.CommandTransport",
            "com.yicamalt.camera.CommandTransportRetrofit",
            "com.yicamalt.camera.CommandPayload",
            "com.yicamalt.camera.CommandEnvelope",
        )
        for (name in deletedClasses) {
            val present = runCatching { Class.forName(name) }.isSuccess
            assertFalse(present, "$name must be deleted per CTRL-06")
        }
    }

    @Test
    fun `DeviceRecordParser extracts ptzSupported from move_control or falls back to model`() {
        val json = Json.parseToJsonElement(
            """
            [
              {"uid": "cam-explicit-true", "name": "FixedModelButFlagTrue", "model": "Y21", "online": 1, "move_control": 1},
              {"uid": "cam-explicit-false", "name": "DomeNameButFlagFalse", "model": "YI_DOME", "online": 1, "move_control": 0},
              {"uid": "cam-fallback-dome", "name": "Dome", "model": "YI_DOME_1080", "online": 1},
              {"uid": "cam-fallback-fixed", "name": "Home", "model": "YI_HOME_1080", "online": 1},
              {"uid": "cam-numeric-dome", "name": "Bedroom", "model": "5", "online": 1},
              {"uid": "cam-numeric-fixed", "name": "Hall", "model": "1", "online": 1}
            ]
            """.trimIndent(),
        )
        val records = DeviceRecordParser.parse(json, shared = false).associateBy { it.cloudUid }
        assertTrue(records.getValue("cam-explicit-true").ptzSupported)
        assertFalse(records.getValue("cam-explicit-false").ptzSupported)
        assertTrue(records.getValue("cam-fallback-dome").ptzSupported)
        assertFalse(records.getValue("cam-fallback-fixed").ptzSupported)
        assertTrue(records.getValue("cam-numeric-dome").ptzSupported)
        assertFalse(records.getValue("cam-numeric-fixed").ptzSupported)
    }

    @Test
    fun `CameraCommandService dispatches TUTK little-endian IOCTRLs and throws NotConnected when disconnected`() {
        val dao = CleanupDaoFake()
        dao.insertCamera(CameraEntity("tutk-1", "Dome", "Y21", true, null, 0, 0, transport = "TUTK", ptz_supported = true))
        val port = CleanupCommandPort(TransportType.TUTK, live = true)
        val service = CameraCommandService(dao, port)

        runBlocking {
            service.sendPTZ("tutk-1", 0f, 1f) // UP = 1 (LE)
            service.stopPTZ("tutk-1")
            service.setIrMode("tutk-1", IrMode.OFF)
            service.setStatusLed("tutk-1", true)
        }
        assertEquals(4, port.sent.size)
        assertEquals(16402, port.sent[0].first)
        assertArrayEquals(byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00), port.sent[0].second)
        assertEquals(16403, port.sent[1].first)
        assertEquals(4897, port.sent[2].first)
        assertArrayEquals(byteArrayOf(0x02, 0x00, 0x00, 0x00), port.sent[2].second.copyOfRange(0, 4))
        assertEquals(4869, port.sent[3].first)
        assertArrayEquals(byteArrayOf(0x00, 0x00, 0x00, 0x00), port.sent[3].second)

        port.live = false
        assertThrows(CameraCommandError.NotConnected::class.java) {
            runBlocking { service.setStatusLed("tutk-1", false) }
        }
    }
}
