package com.mindful.android.receivers.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.utils.Utils

/** Elapsed-time backup for the live tracker timer, including while the screen is asleep. */
class OfflineLearningExpiryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_EXPIRE) return
        // A previously queued alarm must not end a newly started lockout.
        if (SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L) {
            schedule(context)
            return
        }
        finish(context)
        if (Utils.isServiceRunning(context, MindfulTrackerService::class.java)) {
            // ReceiverRestrictedContext cannot bind a service. Refresh the live
            // tracker even when the expiry alarm woke a sleeping device.
            val connection = SafeServiceConnection(context.applicationContext, MindfulTrackerService::class.java)
            connection.setOnConnectedCallback { service ->
                try {
                    service.refreshStudyConfig()
                } finally {
                    connection.unBindService()
                }
            }
            connection.bindService()
        }
    }

    companion object {
        private const val ACTION_EXPIRE = "com.mindful.android.action.offlineLearningExpire"

        private fun pendingIntent(context: Context) = PendingIntent.getBroadcast(
            context,
            105,
            Intent(context, OfflineLearningExpiryReceiver::class.java).setAction(ACTION_EXPIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        fun schedule(context: Context) {
            val remaining = SharedPrefsHelper.getOfflineLearningRemainingMs(context)
            if (remaining <= 0L) {
                finish(context)
                return
            }
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val deadline = SystemClock.elapsedRealtime() + remaining
            val pending = pendingIntent(context)
            try {
                if (Build.VERSION.SDK_INT < 31 || alarm.canScheduleExactAlarms()) {
                    alarm.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pending)
                } else {
                    alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pending)
                }
            } catch (e: SecurityException) {
                android.util.Log.w("Mindful.OfflineExpiry", "Exact alarm unavailable; using inexact alarm", e)
                alarm.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, deadline, pending)
            }
        }

        fun finish(context: Context) {
            SharedPrefsHelper.clearOfflineLearningLockout(context)
            SharedPrefsHelper.clearOfflineEmergencyPause(context)
            val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pending = pendingIntent(context)
            alarm.cancel(pending)
            pending.cancel()
            NotificationHelper.toggleDnd(context, DndWakeLock.OFFLINE_LEARNING, false)
            runCatching { com.mindful.android.widgets.DailyTodoWidgetProvider.refreshAll(context) }
        }
    }
}
