// FILE: EventPollScheduler.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Manage the periodic WorkManager job for background event polling and expose its WorkInfo state.
//   SCOPE: ensureScheduled() (15-min PeriodicWorkRequest with NetworkType.CONNECTED, KEEP), cancel(),
//     observeWorkInfo() Flow, and Hilt binding for PollSchedulerPort consumed by AuthRepository.logout().
//   DEPENDS: M-PUSH (EventPollWorker), M-AUTH (PollSchedulerPort)
//   LINKS: M-PUSH, M-AUTH, V-M-PUSH, NOTF-02, T-09-02
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.push

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.yicamalt.auth.PollSchedulerPort
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   EventPollScheduler - @Singleton WorkManager scheduler: ensureScheduled(), cancel(), observeWorkInfo().
//   PushModule - Hilt @Module binding EventPollScheduler -> PollSchedulerPort.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-01 (NOTF-02): created WorkManager 2.9.1 periodic poll scheduler.
// END_CHANGE_SUMMARY

@Singleton
class EventPollScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
) : PollSchedulerPort {

    // START_CONTRACT: ensureScheduled
    //   PURPOSE: Enqueue the 15-minute periodic event poll worker if not already scheduled.
    //   INPUTS: { none }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: calls WorkManager.enqueueUniquePeriodicWork with KEEP policy
    //   LINKS: EventPollWorker, NOTF-02
    // END_CONTRACT: ensureScheduled
    fun ensureScheduled() {
        // START_BLOCK_SCHEDULE_POLL
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<EventPollWorker>(
            POLL_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        )
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
        Timber.d("[Push][schedule][BLOCK_SCHEDULE_POLL] action=ensureScheduled intervalMin=%d", POLL_INTERVAL_MINUTES)
        // END_BLOCK_SCHEDULE_POLL
    }

    // START_CONTRACT: cancel
    //   PURPOSE: Cancel any scheduled periodic event poll work (on logout or notifications disabled).
    //   INPUTS: { none }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: calls WorkManager.cancelUniqueWork
    //   LINKS: AuthRepository.logout, T-09-02
    // END_CONTRACT: cancel
    override fun cancel() {
        // START_BLOCK_CANCEL_POLL
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        Timber.d("[Push][schedule][BLOCK_CANCEL_POLL] action=cancel")
        // END_BLOCK_CANCEL_POLL
    }

    /** Observe WorkManager state for the unique polling job. */
    fun observeWorkInfo(): Flow<List<WorkInfo>> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME)

    companion object {
        const val UNIQUE_WORK_NAME = "yicamalt_event_poll"
        const val POLL_INTERVAL_MINUTES = 15L
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PushModule {
    @Binds
    @Singleton
    abstract fun bindPollSchedulerPort(impl: EventPollScheduler): PollSchedulerPort
}
