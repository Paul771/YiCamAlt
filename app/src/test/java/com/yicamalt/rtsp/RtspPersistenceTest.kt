// FILE: RtspPersistenceTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM proof (RTSP-03, D-04/D-09) that RTSP sources + secrets survive every cloud wipe: repository CRUD
//     over the separate Room DB, per-key encrypted-prefs semantics, and the real CameraRegistry logout wipe
//     (clearSignedOutData) running while an RTSP row exists in a second database.
//   SCOPE: Robolectric + in-memory RtspSourceDatabase; InMemoryRtspCredentialStore for behavior; structural
//     assertions on EncryptedRtspCredentialStore (prefs file name constant, no bulk clear on write paths).
//     Keystore itself is device-verified (Phase 1 precedent, plan note). Synthetic hosts only (SYNTH domains —
//     RedactionScanner IPv4 rule).
//   DEPENDS: M-RTSP-SOURCES (entity/dao/db/store/repo), M-CAMERA-LIST (CameraRegistry wipe path), TestInfrastructure
//   LINKS: V-M-RTSP-SOURCES, T-13-07, T-13-08, T-13-09, plan 13-03 Task 2
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.yicamalt.auth.AuthSession
import com.yicamalt.auth.SessionSource
import com.yicamalt.camera.CameraRegistry
import com.yicamalt.camera.InMemoryP2pCredentialStore
import com.yicamalt.camera.P2pCredentials
import com.yicamalt.camera.TransportType
import com.yicamalt.camera.YiCloudDeviceApi
import com.yicamalt.database.CameraDao
import com.yicamalt.database.CameraEntity
import com.yicamalt.test.RedactionScanner
import com.yicamalt.test.TraceRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import java.io.File

// START_MODULE_MAP
//   RtspPersistenceTest - scenario_1..scenario_5 (CRUD+no-secret-columns, update/delete pairing, p2p replaceAll
//     survival, real logout-wipe survival, duplicate URLs allowed).
//   buildRtspRoom() - fresh in-memory RtspSourceDatabase (main-thread queries allowed, same harness shape as
//     InMemoryRoom.build() for YiDatabase).
//   SYNTH_HOST / SYNTH_PASS - redaction-safe fixture values.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-03 Task 2: created. JUnit4 (org.junit) + RobolectricTestRunner deliberately:
//     the project's Jupiter engine has no Robolectric sandbox, Room/Context tests ride the vintage engine here —
//     same shape as YiDatabaseTest. Manual Robolectric bridging from @BeforeEach was tried and abandoned.
// END_CHANGE_SUMMARY

/** Fresh in-memory RTSP database (the second DB file never shares state with YiDatabase). */
internal fun buildRtspRoom(): RtspSourceDatabase {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    return Room.inMemoryDatabaseBuilder(ctx, RtspSourceDatabase::class.java)
        .allowMainThreadQueries()
        .build()
}

/** In-memory CameraDao fake for the logout-wipe scenario (mirrors CameraRegistryModuleTest.FakeCameraDao). */
private class FakeWipeCameraDao : CameraDao() {
    private val stored = mutableListOf<CameraEntity>()
    @Synchronized override fun getAll(): List<CameraEntity> = stored.toList()
    @Synchronized override fun getById(deviceId: String): CameraEntity? = stored.find { it.device_id == deviceId }
    @Synchronized override fun deleteAll() { stored.clear() }
    @Synchronized override fun count(): Int = stored.size
    @Synchronized override fun insertCameraRaw(entity: CameraEntity) {
        stored.removeAll { it.device_id == entity.device_id }
        stored += entity
    }
    fun seed(deviceId: String) {
        insertCameraRaw(CameraEntity(deviceId, "Yi Cam", "YI_HOME", true, null, 1L, 2L))
    }
}

/** Signed-out session source: clearSignedOutData must not depend on it, purgeIfSignedOut would wipe. */
private class NoSessionForWipe : SessionSource {
    override fun currentSession(): AuthSession? = null
}

private const val SYNTH_HOST = "synth-cam.example.test"
private const val SYNTH_PASS = "SynthPass1"

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class RtspPersistenceTest {

    private lateinit var db: RtspSourceDatabase
    private lateinit var repo: RtspSourcesRepository
    private val creds = InMemoryRtspCredentialStore()
    private val recorder = TraceRecorder()
    private val redaction = RedactionScanner()

    @Before fun setUp() {
        recorder.plant()
        db = buildRtspRoom()
        repo = RtspSourcesRepository(db.rtspSourceDao(), creds, Dispatchers.Unconfined)
    }

    @After fun tearDown() {
        db.close()
        recorder.unplant()
    }

    // START_BLOCK_S1_CRUD_NO_SECRET
    @Test
    fun `scenario_1 add stores row and secret, room columns hold no password`() = runBlocking {
        val src = repo.add(
            name = "Front Door", url = "rtsp://$SYNTH_HOST:554/live/ch0",
            username = "admin", password = SYNTH_PASS,
        )!!
        val rows = db.rtspSourceDao().observeAll().first()
        assertEquals(1, rows.size)
        assertEquals(src.id, rows[0].id)
        assertEquals(SYNTH_PASS, creds.getPassword(src.id))
        // Raw column list assertion: rtsp_sources has NO password-shaped column (D-04/SEC-04).
        val columns = mutableListOf<String>()
        db.openHelper.writableDatabase.query("PRAGMA table_info(rtsp_sources)").use { c ->
            val idx = c.getColumnIndex("name")
            while (c.moveToNext()) columns += c.getString(idx)
        }
        assertEquals(
            listOf("createdAtMs", "host", "id", "name", "path", "port", "scheme", "updatedAtMs", "username"),
            columns.sorted(),
        )
        // toString is flag-only; the raw value never appears in it or in any captured log line.
        assertTrue(rows[0].toString().contains("host=██"))
        assertNotEquals(-1, rows[0].toString().indexOf("██"))
        redaction.assertClean(recorder.bufferText(), extraLiterals = listOf(SYNTH_PASS))
        // deviceId convention consumed by plans 13-04/13-05.
        assertEquals("rtsp:${src.id}", src.deviceId)
        // Display URL carries no userinfo (D-03); the default port is normalized away.
        assertEquals("rtsp://$SYNTH_HOST/live/ch0", src.url)
        // credentialsFor helper (source-of-truth merge in 13-05).
        val pair = repo.credentialsFor(src.deviceId)
        assertEquals(src.id, pair?.first?.id)
        assertEquals(SYNTH_PASS, pair?.second)
    }
    // END_BLOCK_S1_CRUD_NO_SECRET

    // START_BLOCK_S2_UPDATE_DELETE
    @Test
    fun `scenario_2 update rewrites entity and secret, delete removes both`() = runBlocking {
        val src = repo.add(name = "Old", url = "rtsp://$SYNTH_HOST/old", username = null, password = SYNTH_PASS)!!
        val updated = repo.update(id = src.id, name = "New", url = "rtsp://$SYNTH_HOST/new", username = "u2", password = null)!!
        assertEquals("New", updated.name)
        assertEquals("rtsp://$SYNTH_HOST/new", updated.url)
        // password=null on update KEEPS the existing secret (documented semantics).
        assertEquals(SYNTH_PASS, creds.getPassword(src.id))
        // password="" CLEARS it.
        repo.update(id = src.id, name = "New", url = "rtsp://$SYNTH_HOST/new", username = "u2", password = "")
        assertNull(creds.getPassword(src.id))
        repo.delete(src.id)
        assertNull(db.rtspSourceDao().getById(src.id))
        assertNull(creds.getPassword(src.id))
    }
    // END_BLOCK_S2_UPDATE_DELETE

    // START_BLOCK_S3_REFRESH_SURVIVAL
    @Test
    fun `scenario_3 cloud refresh replaceAll of the shared p2p store cannot touch rtsp secrets`() = runBlocking {
        val src = repo.add(name = "Yard", url = "rtsp://$SYNTH_HOST/yard", username = null, password = SYNTH_PASS)!!
        // The RESEARCH Q5 trap: every cloud refresh calls replaceAll on the P2P store (empty list clears it whole).
        val p2p = InMemoryP2pCredentialStore()
        p2p.replaceAll(listOf(P2pCredentials("yi-cam", "yi-cam", TransportType.TUTK, "x", null, null, false, false, false)))
        p2p.replaceAll(emptyList())
        // Separate prefs-file instance => rtsp secret unaffected.
        assertEquals(SYNTH_PASS, creds.getPassword(src.id))
        // Structural half: the production store writes per-key into its OWN file, never via a bulk editor.clear()
        // inside putPassword (T-13-07). File-name constant visible to tests.
        assertEquals("yicamalt_rtsp", EncryptedRtspCredentialStore.PREFS_FILE)
        val source = readMainSource("RtspCredentialStore.kt")
        val putPath = source.substringAfter("override fun putPassword").substringBefore("override fun getPassword")
        assertTrue(!putPath.contains(".clear()")) // putPassword path must not bulk-clear the prefs file
    }
    // END_BLOCK_S3_REFRESH_SURVIVAL

    // START_BLOCK_S4_LOGOUT_SURVIVAL
    @Test
    fun `scenario_4 real CameraRegistry logout wipe leaves rtsp row and secrets untouched`() = runBlocking {
        val src = repo.add(name = "Garage", url = "rtsp://$SYNTH_HOST/garage", username = "admin", password = SYNTH_PASS)!!
        // Real registry wired to fakes exactly like CameraRegistryModuleTest (MockWebServer unused here: the wipe
        // path needs no network).
        val api = Retrofit.Builder()
            .baseUrl("http://127.0.0.1:1/")
            .client(OkHttpClient())
            .build()
            .create(YiCloudDeviceApi::class.java)
        val dao = FakeWipeCameraDao()
        val p2p = InMemoryP2pCredentialStore()
        p2p.replaceAll(listOf(P2pCredentials("yi-cam", "yi-cam", TransportType.TUTK, "x", null, null, false, false, false)))
        val events = com.yicamalt.test.FakeEventCache()
        val registry = CameraRegistry(api, dao, NoSessionForWipe(), p2p, events.cleaner)
        dao.seed("yi-cam")
        // THE logout wipe: cameraDao wipe + credentialStore.clear() + event cache wipe.
        registry.clearSignedOutData()
        assertEquals(0, dao.count())
        assertNull(p2p.get("yi-cam"))
        // RTSP side untouched: row present in the separate DB, secret still readable.
        assertTrue(db.rtspSourceDao().getById(src.id) != null)
        assertEquals(SYNTH_PASS, creds.getPassword(src.id))
    }
    // END_BLOCK_S4_LOGOUT_SURVIVAL

    // START_BLOCK_S5_DUPLICATES
    @Test
    fun `scenario_5 identical urls may be added twice with distinct ids (D-08)`() = runBlocking {
        val a = repo.add(name = "A", url = "rtsp://$SYNTH_HOST/same", username = null, password = null)!!
        val b = repo.add(name = "B", url = "rtsp://$SYNTH_HOST/same", username = null, password = null)!!
        assertNotEquals(a.id, b.id)
        assertEquals(2, db.rtspSourceDao().observeAll().first().size)
        assertEquals(listOf(a.id, b.id), db.rtspSourceDao().observeAll().first().map { it.id })
    }
    // END_BLOCK_S5_DUPLICATES

    /** Read a main-source file from the Gradle module dir (structural grep gates run as code). */
    private fun readMainSource(name: String): String {
        val f = File("src/main/java/com/yicamalt/rtsp/$name")
        check(f.isFile) { "expected $f (cwd=${File("").absolutePath})" }
        return f.readText()
    }
}
