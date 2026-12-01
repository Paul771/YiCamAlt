// FILE: SettingsViewModelTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify SettingsViewModel notification preferences, per-camera toggles, quiet hours,
//     and WorkManager polling status observation.
//   SCOPE: pure JVM JUnit5 unit tests with InMemorySettingsStore and mocked EventPollScheduler.
//   DEPENDS: M-UI-SETTINGS (SettingsViewModel), M-CONFIG (InMemorySettingsStore), M-PUSH (EventPollScheduler)
//   LINKS: V-M-UI-SETTINGS, NOTF-03, NOTF-05
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.ui.settings

import androidx.work.WorkInfo
import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.CameraListPort
import com.yicamalt.config.ConfigModule
import com.yicamalt.config.InMemorySettingsStore
import com.yicamalt.debug.AlertProbe
import com.yicamalt.debug.EndpointProbe
import com.yicamalt.network.HttpClientModule
import com.yicamalt.p2p.NativeLibs
import com.yicamalt.p2p.PpppRuntime
import com.yicamalt.push.EventPollScheduler
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.UUID

// START_MODULE_MAP
//   SettingsViewModelTest - JVM unit tests for SettingsViewModel notification controls & polling status.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-02 (NOTF-03, NOTF-05): created SettingsViewModelTest.
// END_CHANGE_SUMMARY

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var settingsStore: InMemorySettingsStore
    private lateinit var workInfoFlow: MutableStateFlow<List<WorkInfo>>
    private lateinit var scheduler: EventPollScheduler
    private var cameras: List<CameraInfo> = listOf(
        CameraInfo("cam-1", "Прихожая", "Y20", online = true, streamUrl = null),
        CameraInfo("cam-2", "Гостиная", "Y21", online = true, streamUrl = null),
    )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        settingsStore = InMemorySettingsStore()
        workInfoFlow = MutableStateFlow(emptyList())
        scheduler = mockk(relaxed = true)
        every { scheduler.observeWorkInfo() } returns workInfoFlow
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createVm(): SettingsViewModel {
        val cameraPort = object : CameraListPort {
            override suspend fun getCameraList(): List<CameraInfo> = cameras
            override suspend fun cachedCameras(): List<CameraInfo> = cameras
        }
        return SettingsViewModel(
            config = ConfigModule(settingsStore),
            httpClient = mockk<HttpClientModule>(relaxed = true),
            endpointProbe = mockk<EndpointProbe>(relaxed = true),
            nativeLibs = mockk<NativeLibs>(relaxed = true),
            ppppRuntime = mockk<PpppRuntime>(relaxed = true),
            alertProbe = mockk<AlertProbe>(relaxed = true),
            settingsStore = settingsStore,
            cameraListPort = cameraPort,
            eventPollScheduler = scheduler,
        )
    }

    @Test
    fun globalToggle_updatesSettingsAndCallsScheduler() = runTest {
        val vm = createVm()
        advanceUntilIdle()
        assertTrue(vm.notificationState.value.notificationsEnabled)

        vm.setNotificationsEnabled(false)
        assertFalse(settingsStore.isNotificationsEnabled())
        assertFalse(vm.notificationState.value.notificationsEnabled)
        verify(exactly = 1) { scheduler.cancel() }

        vm.setNotificationsEnabled(true)
        assertTrue(settingsStore.isNotificationsEnabled())
        assertTrue(vm.notificationState.value.notificationsEnabled)
        verify(exactly = 1) { scheduler.ensureScheduled() }
    }

    @Test
    fun perCameraToggle_updatesDisabledSetAndUiState() = runTest {
        val vm = createVm()
        advanceUntilIdle()
        assertEquals(2, vm.notificationState.value.cameras.size)
        assertTrue(vm.notificationState.value.cameras.all { it.enabled })

        vm.setCameraNotificationEnabled("cam-1", false)
        assertEquals(setOf("cam-1"), settingsStore.getDisabledNotificationCameras())
        assertFalse(vm.notificationState.value.cameras.first { it.deviceId == "cam-1" }.enabled)
        assertTrue(vm.notificationState.value.cameras.first { it.deviceId == "cam-2" }.enabled)

        vm.setCameraNotificationEnabled("cam-1", true)
        assertTrue(settingsStore.getDisabledNotificationCameras().isEmpty())
        assertTrue(vm.notificationState.value.cameras.first { it.deviceId == "cam-1" }.enabled)
    }

    @Test
    fun quietHours_updatesEnabledAndStartEndMinutes() = runTest {
        val vm = createVm()
        advanceUntilIdle()
        assertFalse(vm.notificationState.value.quietHoursEnabled)

        vm.setQuietHoursEnabled(true)
        vm.setQuietStart(22, 30)
        vm.setQuietEnd(6, 45)

        assertTrue(settingsStore.isQuietHoursEnabled())
        assertEquals(22 * 60 + 30, settingsStore.getQuietStartMinutes())
        assertEquals(6 * 60 + 45, settingsStore.getQuietEndMinutes())
        assertTrue(vm.notificationState.value.quietHoursEnabled)
        assertEquals(22 * 60 + 30, vm.notificationState.value.quietStartMin)
        assertEquals(6 * 60 + 45, vm.notificationState.value.quietEndMin)
    }

    @Test
    fun pollingStatus_observesWorkInfoAndHandlesEmptyCamerasWhenSignedOut() = runTest {
        cameras = emptyList()
        settingsStore.setLastPollStatus(1_700_000_000_000L, "fetched")
        val workInfo = mockk<WorkInfo>(relaxed = true)
        every { workInfo.id } returns UUID.randomUUID()
        every { workInfo.state } returns WorkInfo.State.ENQUEUED

        val vm = createVm()
        workInfoFlow.value = listOf(workInfo)
        advanceUntilIdle()

        val state = vm.notificationState.value
        assertTrue(state.cameras.isEmpty())
        assertEquals(WorkInfo.State.ENQUEUED, state.workerState)
        assertEquals(1_700_000_000_000L, state.lastPollMs)
        assertEquals("fetched", state.lastPollResult)
    }

    @Test
    fun miuiOnboardingDone_defaultsFalseAndPersistsTrue() = runTest {
        val vm = createVm()
        advanceUntilIdle()
        assertFalse(vm.miuiOnboardingDone.value)
        assertFalse(settingsStore.isMiuiOnboardingDone())

        vm.markMiuiOnboardingDone()
        assertTrue(vm.miuiOnboardingDone.value)
        assertTrue(settingsStore.isMiuiOnboardingDone())
    }
}
