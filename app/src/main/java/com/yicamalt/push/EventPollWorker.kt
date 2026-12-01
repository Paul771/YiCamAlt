// FILE: EventPollWorker.kt
// VERSION: 0.2.0
// START_MODULE_CONTRACT
//   PURPOSE: Periodic WorkManager worker that refreshes cloud alerts, queries new events since watermark,
//     applies NotificationPolicy, and triggers local notifications via EventNotifier.
//   SCOPE: @HiltWorker EventPollWorker.doWork() with session/toggle guards, first-run watermark init,
//     AlertSyncService.refresh(), EventDao.since(), watermark advancement (even when suppressed),
//     NotificationPolicy.filter(), and value-free Timber logs.
//   DEPENDS: M-AUTH (SessionSource), M-EVENT (AlertSyncService), M-LOCAL-DB (EventDao),
//     M-CONFIG (SettingsStore), M-PUSH (EventNotifier, NotificationPolicy)
//   LINKS: M-PUSH, V-M-PUSH, NOTF-02, NOTF-03, T-09-01, T-09-02
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.push

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.yicamalt.auth.SessionSource
import com.yicamalt.config.SettingsStore
import com.yicamalt.database.EventDao
import com.yicamalt.event.AlertSyncService
import com.yicamalt.event.SyncResult
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import timber.log.Timber
import java.time.LocalTime

// START_MODULE_MAP
//   EventPollWorker - @HiltWorker CoroutineWorker polling AlertSyncService.refresh() and notifying on new events.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.2.0 - Phase 09-02 (NOTF-03): wired NotificationPolicy.filter() while always advancing watermark.
//   PREV_CHANGE: v0.1.0 - Phase 09-01 (NOTF-02): created WorkManager CoroutineWorker for local event polling.
// END_CHANGE_SUMMARY

@HiltWorker
class EventPollWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val sessionSource: SessionSource,
    private val alertSyncService: AlertSyncService,
    private val eventDao: EventDao,
    private val settingsStore: SettingsStore,
    private val eventNotifier: EventNotifier,
) : CoroutineWorker(appContext, params) {

    // START_CONTRACT: doWork
    //   PURPOSE: Execute one background alert poll cycle and post local notifications for new events.
    //   INPUTS: { none - dependencies injected via HiltWorkerFactory }
    //   OUTPUTS: { ListenableWorker.Result - success() or retry() on transient Offline with no new events }
    //   SIDE_EFFECTS: updates SettingsStore watermark & last poll status, syncs Room via AlertSyncService,
    //     posts notification via EventNotifier, logs [Push][poll][BLOCK_POLL_EVENTS]
    //   LINKS: AlertSyncService.refresh, EventDao.since, EventNotifier.notify
    // END_CONTRACT: doWork
    override suspend fun doWork(): Result {
        // START_BLOCK_POLL_EVENTS
        val nowMs = System.currentTimeMillis()
        if (sessionSource.currentSession() == null) {
            settingsStore.setLastPollStatus(nowMs, RESULT_NO_SESSION)
            Timber.d("[Push][poll][BLOCK_POLL_EVENTS] status=%s", RESULT_NO_SESSION)
            return Result.success()
        }
        if (!settingsStore.isNotificationsEnabled()) {
            settingsStore.setLastPollStatus(nowMs, RESULT_DISABLED)
            Timber.d("[Push][poll][BLOCK_POLL_EVENTS] status=%s", RESULT_DISABLED)
            return Result.success()
        }

        val watermarkMs = settingsStore.getLastNotifiedMs()
        if (watermarkMs == null) {
            val initialWatermark = maxOf(nowMs, eventDao.newestTime() ?: 0L)
            settingsStore.setLastNotifiedMs(initialWatermark)
            settingsStore.setLastPollStatus(nowMs, RESULT_WATERMARK_INIT)
            Timber.d("[Push][poll][BLOCK_POLL_EVENTS] status=%s", RESULT_WATERMARK_INIT)
            return Result.success()
        }

        val syncResult = alertSyncService.refresh()
        val newEvents = eventDao.since(watermarkMs)
        val nowMinutes = LocalTime.now().let { it.hour * 60 + it.minute }
        val policyResult = if (newEvents.isNotEmpty()) {
            val nextWatermark = maxOf(watermarkMs, newEvents.maxOf { it.timeMs })
            settingsStore.setLastNotifiedMs(nextWatermark)
            NotificationPolicy.filter(newEvents, settingsStore, nowMinutes).also { filtered ->
                if (filtered.events.isNotEmpty()) {
                    eventNotifier.notify(filtered.events)
                }
            }
        } else {
            PolicyResult(emptyList())
        }

        val resultCode = when (syncResult) {
            is SyncResult.Fetched -> RESULT_FETCHED
            is SyncResult.TooEarly -> RESULT_TOO_EARLY
            SyncResult.InProgress -> RESULT_IN_PROGRESS
            SyncResult.NoSession -> RESULT_NO_SESSION
            SyncResult.Unauthorized -> RESULT_UNAUTHORIZED
            SyncResult.Offline -> RESULT_OFFLINE
            is SyncResult.Failed -> RESULT_FAILED
        }
        settingsStore.setLastPollStatus(System.currentTimeMillis(), resultCode)
        Timber.d(
            "[Push][poll][BLOCK_POLL_EVENTS] sync=%s newEvents=%d notifyEvents=%d suppressedQuiet=%s suppressedCameras=%d",
            resultCode,
            newEvents.size,
            policyResult.events.size,
            policyResult.suppressedQuiet,
            policyResult.suppressedCameraCount,
        )

        return if (syncResult is SyncResult.Offline && newEvents.isEmpty()) {
            Result.retry()
        } else {
            Result.success()
        }
        // END_BLOCK_POLL_EVENTS
    }

    companion object {
        const val RESULT_NO_SESSION = "no_session"
        const val RESULT_DISABLED = "disabled"
        const val RESULT_WATERMARK_INIT = "watermark_init"
        const val RESULT_FETCHED = "fetched"
        const val RESULT_TOO_EARLY = "too_early"
        const val RESULT_IN_PROGRESS = "in_progress"
        const val RESULT_UNAUTHORIZED = "unauthorized"
        const val RESULT_OFFLINE = "offline"
        const val RESULT_FAILED = "failed"
    }
}
