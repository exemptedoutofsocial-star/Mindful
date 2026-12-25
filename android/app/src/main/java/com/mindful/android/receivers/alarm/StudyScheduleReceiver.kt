package com.mindful.android.receivers.alarm

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mindful.android.AppConstants
import com.mindful.android.BlackoutLauncherActivity
import com.mindful.android.R
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.helpers.AlarmTasksSchedulingHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.StudyConfig
import com.mindful.android.models.StudyScheduleWindow
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.utils.AppUtils

/**
 * Triggers a fixed mandatory Study Schedule window:
 * - `offline`: launches Mindful's normal Offline Learning lockout (with normal emergency pause).
 * - `focus`: opens Mindful directly to auto-start the normal Focus session (logged in DB with
 *   normal distracting apps, DND, breaks, emergencies, and Active Session screen).
 */
class StudyScheduleReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "Mindful.StudyScheduleReceiver"
        const val ACTION_TRIGGER_STUDY_SCHEDULE = "com.mindful.android.action.triggerStudySchedule"

        fun formatTod(tod: Int): String {
            val h = (tod / 60).coerceIn(0, 23).toString().padStart(2, '0')
            val m = (tod % 60).coerceIn(0, 59).toString().padStart(2, '0')
            return "$h:$m"
        }

        /** Ensures the active mandatory window has its corresponding normal session started. */
        fun enforceActiveWindow(context: Context, launchUi: Boolean = true): Boolean {
            val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
            val activePair = cfg.activeStudyScheduleAt(System.currentTimeMillis()) ?: return false
            val (window, remainingMins) = activePair
            if (remainingMins < 1) return false

            val offlineActive = SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L
            val focusActive = SharedPrefsHelper.isFocusSessionActive(context)
            if (offlineActive || focusActive) return false

            return if (window.mode == StudyScheduleWindow.MODE_OFFLINE) {
                val durationMs = remainingMins.coerceIn(1, 720) * 60_000L
                val endWall = System.currentTimeMillis() + durationMs
                val endElapsed = android.os.SystemClock.elapsedRealtime() + durationMs
                SharedPrefsHelper.clearOfflineEmergencyPause(context)
                SharedPrefsHelper.setOfflineLearningLockout(
                    context = context,
                    endWallMs = endWall,
                    endElapsedMs = endElapsed,
                    allowlist = cfg.offlineLearningAllowlist,
                    durationMinutes = remainingMins.coerceIn(1, 720),
                    subject = cfg.activeSubjectTag,
                )
                if (cfg.offlineLearningAutoDnd) {
                    NotificationHelper.toggleDnd(context, DndWakeLock.OFFLINE_LEARNING, true)
                }
                OfflineLearningExpiryReceiver.schedule(context)
                runCatching {
                    androidx.core.content.ContextCompat.startForegroundService(
                        context,
                        Intent(context, MindfulTrackerService::class.java)
                            .setAction(ServiceBinder.ACTION_START_MINDFUL_SERVICE),
                    )
                }.onFailure { Log.w(TAG, "Could not start tracker for scheduled offline mode", it) }
                postNotification(
                    context,
                    title = "Mandatory Offline Study: ${window.label}",
                    body = "Active until ${formatTod(window.endTod)} ($remainingMins min left).",
                    deepLink = "com.mindful.android://open/study?tab=1",
                )
                if (launchUi) {
                    AppUtils.launchActivitySafely(
                        context,
                        BlackoutLauncherActivity.createIntent(context, BlackoutLauncherActivity.MODE_OFFLINE),
                    )
                }
                true
            } else {
                // Online Focus mode: notify & open Mindful so Flutter starts the EXACT normal Focus session
                postNotification(
                    context,
                    title = "Mandatory Focus Block: ${window.label}",
                    body = "Tap to continue your scheduled focus session until ${formatTod(window.endTod)}.",
                    deepLink = "com.mindful.android://open/home?startScheduledFocus=1",
                )
                if (launchUi) {
                    val launchIntent = Intent(
                        Intent.ACTION_VIEW,
                        android.net.Uri.parse("com.mindful.android://open/home?startScheduledFocus=1"),
                    ).apply {
                        setPackage(context.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    AppUtils.launchActivitySafely(context, launchIntent)
                }
                true
            }
        }

        private fun postNotification(
            context: Context,
            title: String,
            body: String,
            deepLink: String,
        ) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(
                    AppConstants.STUDY_SCHEDULE_NOTIFICATION_ID,
                    NotificationCompat.Builder(context, NotificationHelper.FOCUS_CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_mindful_notification)
                        .setContentTitle(title)
                        .setContentText(body)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setCategory(NotificationCompat.CATEGORY_ALARM)
                        .setAutoCancel(true)
                        .setContentIntent(AppUtils.getPendingIntentForMindfulUri(context, deepLink))
                        .build(),
                )
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TRIGGER_STUDY_SCHEDULE) return
        val appContext = context.applicationContext
        try {
            enforceActiveWindow(appContext, launchUi = true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enforce study schedule", e)
        } finally {
            AlarmTasksSchedulingHelper.scheduleFixedStudySchedules(appContext)
        }
    }
}
