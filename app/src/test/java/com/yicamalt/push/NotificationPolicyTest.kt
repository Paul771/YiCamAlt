// FILE: NotificationPolicyTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify QuietHours, NotificationPolicy, SettingsStore quiet-hours/per-camera persistence,
//     and EventPollWorker watermark advancement when events are suppressed.
//   SCOPE: pure JVM tests for QuietHours/NotificationPolicy/SettingsStore + Robolectric EventPollWorker
//     suppression watermark test.
//   DEPENDS: M-PUSH (NotificationPolicy, QuietHours, EventPollWorker), M-CONFIG (InMemorySettingsStore),
//     M-LOCAL-DB (EventDao), TestInfrastructure (InMemoryRoom)
//   LINKS: V-M-PUSH, NOTF-03, T-09-06
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.push

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.yicamalt.auth.AuthMethod
import com.yicamalt.auth.AuthSession
import com.yicamalt.auth.SessionSource
import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.CameraListPort
import com.yicamalt.config.InMemorySettingsStore
import com.yicamalt.database.EventEntity
import com.yicamalt.database.YiDatabase
import com.yicamalt.event.AlertSyncService
import com.yicamalt.event.SyncResult
import com.yicamalt.test.InMemoryRoom
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.LocalTime

// START_MODULE_MAP
//   NotificationPolicyTest - unit & Robolectric tests for QuietHours, NotificationPolicy, and EventPollWorker watermark.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-02 (NOTF-03): created NotificationPolicy and QuietHours test suite.
// END_CHANGE_SUMMARY

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class NotificationPolicyTest {

    private lateinit var context: Application
    private lateinit var db: YiDatabase
    private lateinit var settings: InMemorySettingsStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build(),
        )
        db = InMemoryRoom.build()
        settings = InMemorySettingsStore()
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun eventRow(key: String, timeMs: Long, deviceId: String): EventEntity =
        EventEntity(
            eventKey = key,
            deviceId = deviceId,
            timeMs = timeMs,
            type = 1,
            subType = 0,
            fileType = "image",
            hasClip = false,
            playTimeS = 0,
            thumbPath = null,
            cachedAt = timeMs,
        )

    @Test
    fun quietHours_handlesEqualSameDayAndOvernightWrap() {
        // Equal start == end -> never quiet
        assertFalse(QuietHours.isQuiet(nowMinutes = 12 * 60, startMinutes = 12 * 60, endMinutes = 12 * 60))

        // Same-day range: 09:00..17:00
        val startDay = 9 * 60
        val endDay = 17 * 60
        assertFalse(QuietHours.isQuiet(8 * 60 + 59, startDay, endDay))
        assertTrue(QuietHours.isQuiet(9 * 60, startDay, endDay))
        assertTrue(QuietHours.isQuiet(16 * 60 + 59, startDay, endDay))
        assertFalse(QuietHours.isQuiet(17 * 60, startDay, endDay))

        // Overnight wrap: 23:00..07:00
        val startNight = 23 * 60
        val endNight = 7 * 60
        assertTrue(QuietHours.isQuiet(23 * 60 + 30, startNight, endNight))
        assertTrue(QuietHours.isQuiet(6 * 60 + 59, startNight, endNight))
        assertFalse(QuietHours.isQuiet(7 * 60, startNight, endNight))
        assertFalse(QuietHours.isQuiet(22 * 60 + 59, startNight, endNight))
    }

    @Test
    fun filter_suppressesAllWhenGlobalDisabledOrQuietActive() {
        val events = listOf(eventRow("e1", 1_000L, "cam-1"))

        settings.setNotificationsEnabled(false)
        val globalSuppressed = NotificationPolicy.filter(events, settings, nowMinutes = 12 * 60)
        assertTrue(globalSuppressed.events.isEmpty())
        assertTrue(globalSuppressed.suppressedGlobal)

        settings.setNotificationsEnabled(true)
        settings.setQuietHoursEnabled(true)
        settings.setQuietHours(23 * 60, 7 * 60)
        val quietSuppressed = NotificationPolicy.filter(events, settings, nowMinutes = 23 * 60 + 30)
        assertTrue(quietSuppressed.events.isEmpty())
        assertTrue(quietSuppressed.suppressedQuiet)
    }

    @Test
    fun filter_excludesDisabledCamerasAndKeepsEnabledOnes() {
        val events = listOf(
            eventRow("e1", 1_000L, "cam-1"),
            eventRow("e2", 2_000L, "cam-2"),
            eventRow("e3", 3_000L, "cam-1"),
        )
        settings.setCameraNotificationEnabled("cam-1", false)

        val result = NotificationPolicy.filter(events, settings, nowMinutes = 12 * 60)

        assertEquals(listOf("e2"), result.events.map { it.eventKey })
        assertEquals(2, result.suppressedCameraCount)
        assertFalse(result.suppressedGlobal)
        assertFalse(result.suppressedQuiet)
    }

    @Test
    fun settingsStore_clampsQuietHoursToValidDayRange() {
        settings.setQuietHours(-50, 2000)
        assertEquals(0, settings.getQuietStartMinutes())
        assertEquals(1439, settings.getQuietEndMinutes())
    }

    @Test
    fun eventPollWorker_advancesWatermarkEvenWhenSuppressedByQuietHoursOrCameraToggle() = runBlocking {
        val watermark = 1_700_000_000_000L
        settings.setLastNotifiedMs(watermark)

        // Suppress via both quiet hours (window around current time) and disabled camera
        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        settings.setQuietHoursEnabled(true)
        settings.setQuietHours(now, (now + 60) % 1440)
        settings.setCameraNotificationEnabled("dev-1", false)

        val newEventTime = watermark + 10_000L
        val alertSyncService = mockk<AlertSyncService>(relaxed = true)
        coEvery { alertSyncService.refresh() } coAnswers {
            db.eventDao().upsertAll(listOf(eventRow("suppressed-1", newEventTime, "dev-1")))
            SyncResult.Fetched(newCount = 1, pages = 1, capped = false)
        }
        val sessionSource = object : SessionSource {
            override fun currentSession() = AuthSession("tok", "ref", Long.MAX_VALUE, "u1", AuthMethod.PASSWORD)
        }
        val cameraListPort = object : CameraListPort {
            override suspend fun getCameraList(): List<CameraInfo> = emptyList()
            override suspend fun cachedCameras(): List<CameraInfo> = emptyList()
        }
        val notifier = EventNotifier(context, cameraListPort)
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker = EventPollWorker(
                appContext = appContext,
                params = workerParameters,
                sessionSource = sessionSource,
                alertSyncService = alertSyncService,
                eventDao = db.eventDao(),
                settingsStore = settings,
                eventNotifier = notifier,
            )
        }
        val worker = TestListenableWorkerBuilder<EventPollWorker>(context)
            .setWorkerFactory(factory)
            .build()

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(newEventTime, settings.getLastNotifiedMs())
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(0, Shadows.shadowOf(nm).allNotifications.size)
    }
}
