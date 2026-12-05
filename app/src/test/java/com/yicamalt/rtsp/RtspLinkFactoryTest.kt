// FILE: RtspLinkFactoryTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Executable contract for RtspLinkFactory (plan 13-04 Task 1): typed refusals, the one-session-per-
//     deviceId registry (ALREADY_OPEN like TnpLinkFactory, Pitfall 5), registry release via the link's onClosed,
//     and RtspCredentialsSource routing (rtsp: prefix local / plain uid delegate / refresh never networks).
//   SCOPE: JVM only; real RtspSourcesRepository over a fake DAO + InMemoryRtspCredentialStore; links are created
//     but NEVER started (no sockets); CameraRegistry seam counted through its own port interface.
//   DEPENDS: M-RTSP-LINK (RtspLinkFactory), M-RTSP-SOURCES (repository/store), M-CAMERA-LIST (CameraRegistry as
//     P2pCredentialsSource delegate), TestInfrastructure
//   LINKS: V-M-RTSP-LINK, V-M-RTSP-SOURCES, plan 13-04 Task 1, RESEARCH Q6
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import com.yicamalt.camera.CameraRegistry
import com.yicamalt.camera.InMemoryP2pCredentialStore
import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import com.yicamalt.camera.YiCloudDeviceApi
import com.yicamalt.stream.LinkErrorKind
import com.yicamalt.stream.LinkOptions
import com.yicamalt.stream.LinkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import retrofit2.Retrofit
import java.util.concurrent.atomic.AtomicInteger

// START_MODULE_MAP
//   Fixture - in-memory store + scripted repository over a fake DAO; fresh RtspLinkFactory per test.
//   FakeDao - RtspSourceDao double backed by a map (observeAll unused here).
//   CountingDelegate - P2pCredentialsSource stand-in for CameraRegistry counting every call.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 1: created. Registry-release test drives the link's onClosed hook
//     directly (the link is never started, so no thread/socket joins are involved).
// END_CHANGE_SUMMARY

private const val SYNTH_HOST = "synth-cam.example.test"
private const val SYNTH_PASS = "SynthPass1"

class RtspLinkFactoryTest {

    private class FakeDao : RtspSourceDao {
        val rows = LinkedHashMap<String, RtspSourceEntity>()
        override fun observeAll() = MutableStateFlow(rows.values.toList())
        override suspend fun getById(id: String) = rows[id]
        override suspend fun insert(entity: RtspSourceEntity) { rows[entity.id] = entity }
        override suspend fun update(entity: RtspSourceEntity) { rows[entity.id] = entity }
        override suspend fun deleteById(id: String) { rows.remove(id) }
    }

    private class Fixture {
        val dao = FakeDao()
        val store = InMemoryRtspCredentialStore()
        val repo = RtspSourcesRepository(dao, store, kotlinx.coroutines.Dispatchers.Unconfined)
        val factory = RtspLinkFactory(repo)

        /** Seed one source; returns its "rtsp:<uuid>" deviceId. */
        fun seed(password: String? = SYNTH_PASS): String {
            val src = runBlocking {
                repo.add(name = "Front", url = "rtsp://$SYNTH_HOST/live/ch0", username = "admin", password = password)
            }!!
            return src.deviceId
        }
    }

    private fun rtspCreds(deviceId: String) = P2pCredentials(
        deviceId = deviceId,
        p2pId = "",
        transport = TransportType.RTSP,
        password = SYNTH_PASS,
        initString = null,
        licenseKey = null,
        p2pEncrypt = false,
        wakeup = false,
        needsPincode = false,
        transportVerified = true,
    )

    // START_BLOCK_FACTORY_TESTS
    @Test
    fun `second open of the same deviceId refuses ALREADY_OPEN while the first stays registered`() {
        val fx = Fixture()
        val deviceId = fx.seed()
        val first = fx.factory.open(rtspCreds(deviceId), LinkOptions())
        assertEquals(LinkState.Idle, first.state.value)
        val second = fx.factory.open(rtspCreds(deviceId), LinkOptions())
        val failed = second.state.value
        assertTrue(failed is LinkState.Failed && failed.error.kind == LinkErrorKind.ALREADY_OPEN, "$failed")
        // A third open is refused the same way: proves the FIRST link still occupies the slot.
        val third = fx.factory.open(rtspCreds(deviceId), LinkOptions())
        val failed3 = third.state.value
        assertTrue(failed3 is LinkState.Failed && failed3.error.kind == LinkErrorKind.ALREADY_OPEN, "$failed3")
    }

    @Test
    fun `closing the link releases the registry slot for a new session`() {
        val fx = Fixture()
        val deviceId = fx.seed()
        val first = fx.factory.open(rtspCreds(deviceId), LinkOptions())
        first.close("user")
        val reopened = fx.factory.open(rtspCreds(deviceId), LinkOptions())
        assertEquals(LinkState.Idle, reopened.state.value)
        assertTrue(reopened !== first)
    }

    @Test
    fun `unknown rtsp id refuses NO_CREDENTIALS`() {
        val fx = Fixture()
        val link = fx.factory.open(rtspCreds("rtsp:synth-no-such-id"), LinkOptions())
        val failed = link.state.value
        assertTrue(failed is LinkState.Failed && failed.error.kind == LinkErrorKind.NO_CREDENTIALS, "$failed")
    }

    @Test
    fun `non-RTSP transport refuses UNSUPPORTED_TRANSPORT`() {
        val fx = Fixture()
        val creds = rtspCreds(fx.seed()).copy(transport = TransportType.TUTK)
        val link = fx.factory.open(creds, LinkOptions())
        val failed = link.state.value
        assertTrue(failed is LinkState.Failed && failed.error.kind == LinkErrorKind.UNSUPPORTED_TRANSPORT, "$failed")
    }

    @Test
    fun `deviceId without the rtsp prefix refuses NO_CREDENTIALS even when marked RTSP`() {
        val fx = Fixture()
        val link = fx.factory.open(rtspCreds("plain-cloud-uid"), LinkOptions())
        val failed = link.state.value
        assertTrue(failed is LinkState.Failed && failed.error.kind == LinkErrorKind.NO_CREDENTIALS, "$failed")
    }

    @Test
    fun `anonymous source (null password) opens an idle link`() {
        val fx = Fixture()
        val deviceId = fx.seed(password = null)
        val link = fx.factory.open(rtspCreds(deviceId).copy(password = null), LinkOptions())
        assertEquals(LinkState.Idle, link.state.value)
    }
    // END_BLOCK_FACTORY_TESTS

    // START_BLOCK_CREDENTIALS_SOURCE_TESTS
    /**
     * Stand-in for the CameraRegistry delegate: subclasses CameraRegistry with inert fakes (the pattern proven
     * in RtspPersistenceTest) and counts calls, so "refresh on an rtsp id never networks" is testable.
     */
    private class CountingDelegate : CameraRegistry(
        Retrofit.Builder().baseUrl("http://127.0.0.1:1/").client(okhttp3.OkHttpClient()).build()
            .create(YiCloudDeviceApi::class.java),
        NoopCameraDao(),
        object : com.yicamalt.auth.SessionSource {
            override fun currentSession(): com.yicamalt.auth.AuthSession? = null
        },
        InMemoryP2pCredentialStore(),
        com.yicamalt.test.FakeEventCache().cleaner,
    ) {
        val refreshCalls = AtomicInteger(0)
        override suspend fun refreshCredentials(deviceId: String): P2pCredentials? {
            refreshCalls.incrementAndGet()
            return super.refreshCredentials(deviceId)
        }

        override fun credentialsFor(deviceId: String): P2pCredentials? {
            if (deviceId == CLOUD_UID) return cloudCreds
            return super.credentialsFor(deviceId)
        }

        companion object {
            const val CLOUD_UID = "yi-uid-1"
            val cloudCreds = P2pCredentials(
                deviceId = CLOUD_UID, p2pId = CLOUD_UID, transport = TransportType.TUTK,
                password = "x", initString = null, licenseKey = null,
                p2pEncrypt = false, wakeup = false, needsPincode = false,
            )
        }
    }

    private class NoopCameraDao : com.yicamalt.database.CameraDao() {
        @Synchronized override fun getAll() = emptyList<com.yicamalt.database.CameraEntity>()
        @Synchronized override fun getById(deviceId: String): com.yicamalt.database.CameraEntity? = null
        @Synchronized override fun deleteAll() = Unit
        @Synchronized override fun count() = 0
        @Synchronized override fun insertCameraRaw(entity: com.yicamalt.database.CameraEntity) = Unit
    }

    @Test
    fun `rtsp deviceId resolves locally with the RTSP credential shape`() {
        val fx = Fixture()
        val deviceId = fx.seed()
        val source = RtspCredentialsSource(CountingDelegate(), fx.repo)
        val creds = source.credentialsFor(deviceId)!!
        assertEquals(TransportType.RTSP, creds.transport)
        assertEquals(deviceId, creds.deviceId)
        assertEquals(SYNTH_PASS, creds.password)
        assertEquals("", creds.p2pId)
        assertEquals(false, creds.p2pEncrypt)
        assertEquals(true, creds.transportVerified)
        assertEquals(false, creds.ptzSupported)
    }

    @Test
    fun `plain uid delegates to the registry unchanged`() {
        val fx = Fixture()
        val delegate = CountingDelegate()
        val source = RtspCredentialsSource(delegate, fx.repo)
        val creds = source.credentialsFor(CountingDelegate.CLOUD_UID)
        assertEquals(CountingDelegate.cloudCreds, creds)
    }

    @Test
    fun `refreshCredentials on an rtsp id never touches the delegate (no cloud call)`() {
        val fx = Fixture()
        val deviceId = fx.seed()
        val delegate = CountingDelegate()
        val source = RtspCredentialsSource(delegate, fx.repo)
        val refreshed = runBlocking { source.refreshCredentials(deviceId) }
        assertNotNull(refreshed)
        assertEquals(TransportType.RTSP, refreshed!!.transport)
        assertEquals(0, delegate.refreshCalls.get())
    }

    @Test
    fun `refreshCredentials on a plain uid delegates`() {
        val fx = Fixture()
        val delegate = CountingDelegate()
        val source = RtspCredentialsSource(delegate, fx.repo)
        runBlocking { source.refreshCredentials(CountingDelegate.CLOUD_UID) }
        assertEquals(1, delegate.refreshCalls.get())
    }

    @Test
    fun `unknown rtsp id resolves to null`() {
        val fx = Fixture()
        val source = RtspCredentialsSource(CountingDelegate(), fx.repo)
        assertNull(source.credentialsFor("rtsp:nope"))
    }
    // END_BLOCK_CREDENTIALS_SOURCE_TESTS
}
