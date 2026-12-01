// FILE: EventPollWorkerTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify EventPollWorker, EventPollScheduler, EventNotifier, and EventDao.since() end-to-end
//     under Robolectric + WorkManagerTestInitHelper + InMemoryRoom.
//   SCOPE: signed-out no-op, first-run watermark init without historical spam, new-event notification &
//     watermark advance, EventNotifier channel/value-free PendingIntent, WorkManager 15-min scheduling & cancel.
//   DEPENDS: M-PUSH (EventPollWorker, EventPollScheduler, EventNotifier), M-LOCAL-DB (EventDao),
//     M-CONFIG (InMemorySettingsStore), TestInfrastructure (InMemoryRoom, TraceRecorder)
//   LINKS: V-M-PUSH, NOTF-02, T-09-01, T-09-02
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
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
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
import com.yicamalt.test.TraceRecorder
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

// START_MODULE_MAP
//   EventPollWorkerTest - Robolectric tests for EventPollWorker, EventPollScheduler, EventNotifier, EventDao.since().
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-01 (NOTF-02): created end-to-end Robolectric tests for local polling & notify.
// END_CHANGE_SUMMARY

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class EventPollWorkerTest {

    private lateinit var context: Application
    private lateinit var db: YiDatabase
    private lateinit var settings: InMemorySettingsStore
    private lateinit var alertSyncService: AlertSyncService
    private lateinit var cameraListPort: CameraListPort
    private lateinit var notifier: EventNotifier
    private val trace = TraceRecorder()

    private var currentSession: AuthSession? = AuthSession(
        accessToken = "tok",
        refreshToken = "ref",
        expiresAt = Long.MAX_VALUE,
        userId = "u1",
        authMethod = AuthMethod.PASSWORD,
    )
    private val sessionSource = object : SessionSource {
        override fun currentSession(): AuthSession? = currentSession
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().build(),
        )
        db = InMemoryRoom.build()
        settings = InMemorySettingsStore()
        alertSyncService = mockk(relaxed = true)
        cameraListPort = object : CameraListPort {
            override suspend fun getCameraList(): List<CameraInfo> = cachedCameras()
            override suspend fun cachedCameras(): List<CameraInfo> = listOf(
                CameraInfo(deviceId = "dev-1", name = "Коридор", model = "Y20", online = true, streamUrl = null),
            )
        }
        notifier = EventNotifier(context, cameraListPort)
        Shadows.shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        trace.unplant()
        trace.reset()
        trace.plant()
    }

    @After
    fun tearDown() {
        db.close()
        trace.unplant()
    }

    private fun buildWorker(): EventPollWorker {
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
        return TestListenableWorkerBuilder<EventPollWorker>(context)
            .setWorkerFactory(factory)
            .build()
    }

    private fun eventRow(key: String, timeMs: Long, deviceId: String = "dev-1"): EventEntity =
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
    fun signedOutWorker_returnsSuccessWithoutSyncing() = runBlocking {
        currentSession = null

        val result = buildWorker().doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { alertSyncService.refresh() }
        assertEquals(EventPollWorker.RESULT_NO_SESSION, settings.getLastPollResult())
    }

    @Test
    fun firstRunWatermarkInit_suppressesHistoricalEvents() = runBlocking {
        db.eventDao().upsertAll(listOf(eventRow("old-1", 1_700_000_000_000L)))
        assertNull(settings.getLastNotifiedMs())

        val result = buildWorker().doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertNotNull(settings.getLastNotifiedMs())
        assertEquals(EventPollWorker.RESULT_WATERMARK_INIT, settings.getLastPollResult())
        coVerify(exactly = 0) { alertSyncService.refresh() }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        assertEquals(0, Shadows.shadowOf(nm).allNotifications.size)
    }

    @Test
    fun newEventsAfterWatermark_triggerNotificationAndAdvanceWatermark() = runBlocking {
        val watermark = 1_700_000_000_000L
        settings.setLastNotifiedMs(watermark)
        db.eventDao().upsertAll(listOf(eventRow("old-1", watermark - 1000L)))

        val newEventTime = watermark + 5_000L
        coEvery { alertSyncService.refresh() } coAnswers {
            db.eventDao().upsertAll(listOf(eventRow("new-1", newEventTime)))
            SyncResult.Fetched(newCount = 1, pages = 1, capped = false)
        }

        val result = buildWorker().doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(newEventTime, settings.getLastNotifiedMs())
        assertEquals(EventPollWorker.RESULT_FETCHED, settings.getLastPollResult())

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val posted = Shadows.shadowOf(nm).allNotifications
        assertEquals(1, posted.size)
        val notification = posted.first()
        assertEquals(EventNotifier.CHANNEL_ID, notification.channelId)
        val pendingIntent = notification.contentIntent
        assertNotNull(pendingIntent)
        val savedIntent = Shadows.shadowOf(pendingIntent).savedIntent
        assertEquals("events", savedIntent.getStringExtra("open_tab"))
        assertFalse(savedIntent.hasExtra("deviceId"))
        assertFalse(savedIntent.hasExtra("eventKey"))
        trace.assertMarkerAppeared("BLOCK_SHOW_NOTIFICATION")
        trace.assertMarkerAppeared("BLOCK_POLL_EVENTS")
    }

    @Test
    fun scheduler_enqueuesPeriodicWorkWithNetworkConnected_andCancelCancelsIt() {
        val scheduler = EventPollScheduler(context)
        val wm = WorkManager.getInstance(context)

        scheduler.ensureScheduled()

        val infos = wm.getWorkInfosForUniqueWork(EventPollScheduler.UNIQUE_WORK_NAME).get()
        assertEquals(1, infos.size)
        val info = infos.first()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        assertEquals(TimeUnit.MINUTES.toMillis(15), info.periodicityInfo?.repeatIntervalMillis)

        scheduler.cancel()

        val afterCancel = wm.getWorkInfosForUniqueWork(EventPollScheduler.UNIQUE_WORK_NAME).get()
        assertTrue(afterCancel.isEmpty() || afterCancel.all { it.state == WorkInfo.State.CANCELLED })
    }
}
