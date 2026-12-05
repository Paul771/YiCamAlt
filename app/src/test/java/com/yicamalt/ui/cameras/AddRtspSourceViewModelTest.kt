// FILE: AddRtspSourceViewModelTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Behavior contract of the probe-gated add/edit RTSP form (plan 13-04 Task 2, D-01..D-05, D-14,
//     T-13-10): URL parsing/redaction, auto-naming, probe-before-save with typed failures and NOTHING-saved
//     guarantees, edit keep-secret semantics, delete pairing, double-tap guard, cleartext warning flag.
//   SCOPE: JVM-only; fake RtspProbe seam recording invocation order; real RtspSourcesRepository over an
//     in-memory DAO + InMemoryRtspCredentialStore (DB coverage already proven in 13-03). Synthetic hosts only.
//   DEPENDS: M-UI-CAMERALIST (AddRtspSourceViewModel), M-RTSP-SOURCES, M-RTSP-CORE (RtspProbe/RtspError)
//   LINKS: V-M-RTSP-SOURCES, plan 13-04 Task 2 behaviors 1..5
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.ui.cameras

import com.yicamalt.rtsp.InMemoryRtspCredentialStore
import com.yicamalt.rtsp.ProbeErrorText
import com.yicamalt.rtsp.RtspConfig
import com.yicamalt.rtsp.RtspError
import com.yicamalt.rtsp.RtspProbe
import com.yicamalt.rtsp.RtspSourceDao
import com.yicamalt.rtsp.RtspSourceEntity
import com.yicamalt.rtsp.RtspSourcesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

// START_MODULE_MAP
//   FakeProbe - RtspProbe subclass: scripted outcome + call counter + optional gate (in-flight control).
//   FakeDao / Fixture - in-memory repository pair over the test dispatcher.
//   behavior suites 1..5 - parse/redaction, autoName, probe gate + nothing-saved, edit/delete, guards.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 2 (RED): five behavior suites written before the VM exists.
// END_CHANGE_SUMMARY

private const val SYNTH_HOST = "synth-cam.example.test"
private const val SYNTH_PASS = "SynthPass1"

@OptIn(ExperimentalCoroutinesApi::class)
class AddRtspSourceViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @BeforeEach fun setUp() { Dispatchers.setMain(dispatcher) }
    @AfterEach fun tearDown() { Dispatchers.resetMain() }

    /** Records WHEN the probe ran relative to store writes; returns a scripted error or blocks on [gate]. */
    private class FakeProbe(var outcome: RtspError? = null) :
        RtspProbe(RtspConfig(connectTimeoutMs = 50, readTimeoutMs = 50)) {
        val calls = AtomicInteger(0)
        var lastArgs: List<String?> = emptyList()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun check(
            scheme: String, host: String, port: Int, path: String, username: String?, password: String?,
        ): RtspError? {
            calls.incrementAndGet()
            lastArgs = listOf(scheme, host, "$port", path, username, password)
            gate?.await()
            return outcome
        }
    }

    private class FakeDao : RtspSourceDao {
        val rows = LinkedHashMap<String, RtspSourceEntity>()
        val writes = AtomicInteger(0)
        override fun observeAll() = MutableStateFlow(rows.values.toList())
        override suspend fun getById(id: String) = rows[id]
        override suspend fun insert(entity: RtspSourceEntity) { writes.incrementAndGet(); rows[entity.id] = entity }
        override suspend fun update(entity: RtspSourceEntity) { writes.incrementAndGet(); rows[entity.id] = entity }
        override suspend fun deleteById(id: String) { writes.incrementAndGet(); rows.remove(id) }
    }

    private inner class Fixture(probeOutcome: RtspError? = null) {
        val dao = FakeDao()
        val store = InMemoryRtspCredentialStore()
        val repo = RtspSourcesRepository(dao, store, dispatcher)
        val probe = FakeProbe(probeOutcome)

        fun vm(): AddRtspSourceViewModel = AddRtspSourceViewModel(
            repo, probe, store,
            object : AddRtspSourceViewModel.AddRtspEnvironment() {
                override val io get() = dispatcher
            },
        )
    }

    // START_BLOCK_BEHAVIOR1_PARSE
    @Test
    fun `pasted URL with userinfo moves credentials into fields and keeps a clean display url`() = runTest(dispatcher) {
        val fx = Fixture()
        val vm = fx.vm()
        vm.setUrl("rtsp://admin:sekr3t@$SYNTH_HOST:8554/live/ch0")
        advanceUntilIdle()
        val st = vm.state.value
        assertEquals("admin", st.username)
        assertEquals("sekr3t", st.password)
        assertNotNull(st.parsed)
        assertEquals(SYNTH_HOST, st.parsed!!.host)
        assertEquals(8554, st.parsed!!.port)
        // The displayed/normalized URL carries NO userinfo (D-03/T-13-10).
        assertEquals("rtsp://$SYNTH_HOST:8554/live/ch0", st.displayUrl)
        assertFalse(st.url.contains("sekr3t"))
        assertFalse(st.toString().contains("sekr3t"))
        assertTrue(st.showCleartextWarning) // rtsp:// scheme (D-14)
    }

    @Test
    fun `malformed urls set BadUrl and disable probing`() = runTest(dispatcher) {
        val fx = Fixture()
        val vm = fx.vm()
        for (bad in listOf("http://x", "rtsp://", "not a url")) {
            vm.setUrl(bad)
            advanceUntilIdle()
            val st = vm.state.value
            assertTrue(st.fieldErrors.contains(FieldError.BAD_URL), "$bad -> ${st.fieldErrors}")
            assertNull(st.parsed)
            assertFalse(st.isValid)
        }
        vm.save()
        advanceUntilIdle()
        assertEquals(0, fx.probe.calls.get(), "probe must not run for invalid input")
        assertEquals(0, fx.dao.writes.get())
    }
    // END_BLOCK_BEHAVIOR1_PARSE

    // START_BLOCK_BEHAVIOR2_AUTONAME
    @Test
    fun `empty name auto-generates host token or RTSP N`() = runTest(dispatcher) {
        val fx = Fixture()
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        advanceUntilIdle()
        assertEquals("synth-cam", vm.state.value.autoName(existingCount = 0))
        vm.setUrl("rtsp://example.org/live")
        advanceUntilIdle()
        assertEquals("example", vm.state.value.autoName(existingCount = 0))
        // No parsed host at all -> «RTSP N» driven by the existing source count.
        assertEquals("RTSP 3", AddRtspFormState().autoName(existingCount = 2))
    }

    @Test
    fun `save with empty name persists the generated host token`() = runTest(dispatcher) {
        val fx = Fixture()
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        val row = fx.dao.rows.values.single()
        assertEquals("synth-cam", row.name)
    }
    // END_BLOCK_BEHAVIOR2_AUTONAME

    // START_BLOCK_BEHAVIOR3_PROBE_GATE
    @Test
    fun `save probes BEFORE writing and persists row plus secret on pass`() = runTest(dispatcher) {
        val fx = Fixture(probeOutcome = null)
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live/ch0")
        vm.setUsername("admin")
        vm.setPassword(SYNTH_PASS)
        vm.setName("Front Door")
        advanceUntilIdle()
        assertEquals(0, fx.dao.writes.get(), "setUrl alone never writes")
        vm.save()
        advanceUntilIdle()
        assertEquals(1, fx.probe.calls.get(), "probe must run exactly once before any write")
        assertEquals(listOf("rtsp", SYNTH_HOST, "554", "/live/ch0", "admin", SYNTH_PASS), fx.probe.lastArgs)
        assertEquals(1, fx.dao.rows.size)
        val row = fx.dao.rows.values.first()
        assertEquals("Front Door", row.name)
        assertEquals(SYNTH_PASS, fx.store.getPassword(row.id))
        assertFalse(vm.state.value.probing)
        assertNull(vm.state.value.probeError)
    }

    @Test
    fun `probe Unreachable shows host error and saves NOTHING`() = runTest(dispatcher) {
        val fx = Fixture(RtspError.Unreachable("rtsp:*", "Connect refused"))
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        vm.setPassword(SYNTH_PASS)
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertEquals(ProbeErrorText.Unreachable, vm.state.value.probeError)
        assertEquals(0, fx.dao.writes.get(), "nothing may be persisted when the probe fails")
        assertTrue(fx.store.storedIds.isEmpty(), "no secret may be stored when the probe fails")
    }

    @Test
    fun `probe Unauthorized maps to credential error and saves NOTHING`() = runTest(dispatcher) {
        val fx = Fixture(RtspError.Unauthorized)
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        assertEquals(ProbeErrorText.Unauthorized, vm.state.value.probeError)
        assertEquals(0, fx.dao.writes.get())
    }

    @Test
    fun `probe UnsupportedCodec carries the codec name and saves NOTHING`() = runTest(dispatcher) {
        val fx = Fixture(RtspError.UnsupportedCodec(96, "H265"))
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        val err = vm.state.value.probeError
        assertTrue(err is ProbeErrorText.UnsupportedCodec && err.codecName == "H265", "$err")
        assertEquals(0, fx.dao.writes.get())
    }

    @Test
    fun `every RtspError variant maps to a ProbeErrorText`() {
        val variants: List<RtspError> = listOf(
            RtspError.Unreachable("rtsp:*", "x"),
            RtspError.Unauthorized,
            RtspError.BadUrl(com.yicamalt.rtsp.BadUrlReason.MALFORMED),
            RtspError.UnsupportedCodec(26, "JPEG"),
            RtspError.Timeout,
            RtspError.SessionExpired,
            RtspError.Protocol("options_500"),
        )
        val texts = variants.map(::rtspProbeErrorToText)
        assertEquals(
            listOf<ProbeErrorText>(
                ProbeErrorText.Unreachable, ProbeErrorText.Unauthorized, ProbeErrorText.BadUrl,
                ProbeErrorText.UnsupportedCodec("JPEG"), ProbeErrorText.Timeout,
                ProbeErrorText.Protocol, ProbeErrorText.Protocol,
            ),
            texts,
        )
    }
    // END_BLOCK_BEHAVIOR3_PROBE_GATE

    // START_BLOCK_BEHAVIOR4_EDIT_DELETE
    @Test
    fun `edit mode prefills and blank password keeps the stored secret`() = runTest(dispatcher) {
        val fx = Fixture()
        val existing = fx.repo.add(name = "Old", url = "rtsp://$SYNTH_HOST/old", username = "admin", password = SYNTH_PASS)!!
        advanceUntilIdle()
        val vm = fx.vm()
        vm.startEdit(existing)
        val st = vm.state.value
        assertEquals(existing.id, st.editId)
        assertEquals("rtsp://$SYNTH_HOST/old", st.url)
        // Username starts blank too: the display URL carries no userinfo (D-03) and blank = keep at the store.
        assertEquals("", st.username)
        assertEquals("", st.password, "password starts blank = keep")
        vm.save()
        advanceUntilIdle()
        assertEquals(1, fx.probe.calls.get())
        assertEquals(SYNTH_PASS, fx.store.getPassword(existing.id), "stored secret must survive a blank-field save")
        assertEquals("Old", fx.dao.rows.getValue(existing.id).name)
    }

    @Test
    fun `delete wipes row and secret through the repository`() = runTest(dispatcher) {
        val fx = Fixture()
        val src = fx.repo.add(name = "X", url = "rtsp://$SYNTH_HOST/x", username = null, password = SYNTH_PASS)!!
        advanceUntilIdle()
        val vm = fx.vm()
        vm.delete(src.id)
        advanceUntilIdle()
        assertNull(fx.dao.rows[src.id])
        assertNull(fx.store.getPassword(src.id))
        assertTrue(fx.dao.writes.get() >= 1)
    }
    // END_BLOCK_BEHAVIOR4_EDIT_DELETE

    // START_BLOCK_BEHAVIOR5_GUARDS
    @Test
    fun `double tap while probing runs exactly one probe`() = runTest(dispatcher) {
        val fx = Fixture()
        val gate = CompletableDeferred<Unit>()
        fx.probe.gate = gate
        val vm = fx.vm()
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        advanceUntilIdle()
        vm.save()
        runCurrent() // launch the save coroutine; it parks inside probe.check on the gate
        assertTrue(vm.state.value.probing)
        vm.save()
        vm.save()
        assertEquals(1, fx.probe.calls.get(), "in-flight guard must collapse the triple tap into one probe")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, fx.probe.calls.get())
        assertEquals(1, fx.dao.rows.size)
    }

    @Test
    fun `cleartext warning flag is true iff scheme rtsp`() = runTest(dispatcher) {
        val fx = Fixture()
        val vm = fx.vm()
        vm.setUrl("rtsps://$SYNTH_HOST/live")
        advanceUntilIdle()
        assertFalse(vm.state.value.showCleartextWarning)
        vm.setUrl("rtsp://$SYNTH_HOST/live")
        advanceUntilIdle()
        assertTrue(vm.state.value.showCleartextWarning)
    }
    // END_BLOCK_BEHAVIOR5_GUARDS
}
