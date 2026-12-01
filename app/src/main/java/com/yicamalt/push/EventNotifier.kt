// FILE: EventNotifier.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Render local event notifications via NotificationManagerCompat with value-free PendingIntent.
//   SCOPE: idempotent NotificationChannel creation, API 33+ POST_NOTIFICATIONS & enabled checks, camera label
//     resolution via CameraListPort, value-free PendingIntent to MainActivity, count-only Timber logging.
//   DEPENDS: M-CAMERA-LIST (CameraListPort), M-LOCAL-DB (EventEntity)
//   LINKS: M-PUSH, V-M-PUSH, NOTF-02
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.push

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.yicamalt.MainActivity
import com.yicamalt.R
import com.yicamalt.camera.CameraListPort
import com.yicamalt.database.EventEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   EventNotifier - @Singleton; ensureChannel(), notify(events) with permission guard & value-free PendingIntent.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-01 (NOTF-02): created local notification renderer for polled events.
// END_CHANGE_SUMMARY

@Singleton
class EventNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cameraListPort: CameraListPort,
) {

    // START_CONTRACT: ensureChannel
    //   PURPOSE: Idempotently create the local events notification channel.
    //   INPUTS: { none }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: registers NotificationChannel CHANNEL_ID with NotificationManager
    //   LINKS: NOTF-02
    // END_CONTRACT: ensureChannel
    fun ensureChannel() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = CHANNEL_DESCRIPTION
        }
        manager.createNotificationChannel(channel)
    }

    // START_CONTRACT: notify
    //   PURPOSE: Post a local notification summarizing newly polled events if permissions allow.
    //   INPUTS: { events: List<EventEntity> - newly arrived events since watermark }
    //   OUTPUTS: { Boolean - true if NotificationManagerCompat.notify() was called }
    //   SIDE_EFFECTS: creates channel, posts notification, logs value-free BLOCK_SHOW_NOTIFICATION
    //   LINKS: NOTF-02, T-09-01
    // END_CONTRACT: notify
    @SuppressLint("MissingPermission")
    suspend fun notify(events: List<EventEntity>): Boolean {
        // START_BLOCK_SHOW_NOTIFICATION
        if (events.isEmpty()) {
            Timber.d("[Push][notify][BLOCK_SHOW_NOTIFICATION] count=0 posted=false reason=empty")
            return false
        }
        if (!canPostNotifications()) {
            Timber.d("[Push][notify][BLOCK_SHOW_NOTIFICATION] count=%d posted=false reason=permission_or_disabled", events.size)
            return false
        }

        ensureChannel()

        val labels = runCatching { cameraListPort.cachedCameras() }
            .getOrDefault(emptyList())
            .associate { it.deviceId to it.name.ifBlank { DEFAULT_CAMERA_LABEL } }

        val distinctDevices = events.map { it.deviceId }.distinct()
        val title = if (distinctDevices.size == 1) {
            labels[distinctDevices.first()] ?: DEFAULT_CAMERA_LABEL
        } else {
            APP_TITLE
        }
        val body = if (events.size == 1) {
            "Новое событие движения"
        } else {
            "Новых событий: ${events.size}"
        }

        // Value-free PendingIntent (T-09-01 / SEC-01 / SEC-04): no deviceId or eventKey in extras.
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_TAB, TAB_EVENTS)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE_OPEN_EVENTS,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        Timber.d("[Push][notify][BLOCK_SHOW_NOTIFICATION] count=%d posted=true reason=ok", events.size)
        return true
        // END_BLOCK_SHOW_NOTIFICATION
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    companion object {
        const val CHANNEL_ID = "yicamalt_events"
        private const val CHANNEL_NAME = "События камер"
        private const val CHANNEL_DESCRIPTION = "Локальные уведомления о новых событиях камер"
        private const val APP_TITLE = "YiCamAlt"
        private const val DEFAULT_CAMERA_LABEL = "Камера"
        private const val EXTRA_OPEN_TAB = "open_tab"
        private const val TAB_EVENTS = "events"
        private const val REQUEST_CODE_OPEN_EVENTS = 9001
        const val NOTIFICATION_ID = 9001
    }
}
