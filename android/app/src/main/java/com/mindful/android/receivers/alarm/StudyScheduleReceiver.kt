package com.mindful.android.receivers.alarm

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mindful.android.AppConstants
import com.mindful.android.R
import com.mindful.android.helpers.AlarmTasksSchedulingHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.StudyConfig
import com.mindful.android.models.StudyScheduleWindow
import com.mindful.android.utils.AppUtils

/**
 * Fires before and at the start of a fixed mandatory Study Schedule window:
 * - 5 minutes before start: posts a heads-up notification and opens the confirmation screen
 *   so the user can choose **Online** (Normal Focus or Pomodoro) or **Offline Vault** first.
 * - During the active window (if no session has started yet): posts a high-priority notification
 *   and opens the mandatory selection screen until the user starts either Online or Offline.
 */
class StudyScheduleReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "Mindful.StudyScheduleReceiver"
        const val ACTION_TRIGGER_STUDY_SCHEDULE = "com.mindful.android.action.triggerStudySchedule"
        private const val PROMPT_DEEP_LINK = "com.mindful.android://open/mandatorySchedulePrompt"

        @Volatile
        private var lastUpcomingNotifiedKey: String = ""

        fun formatTod(tod: Int): String {
            val h = (tod / 60).coerceIn(0, 23).toString().padStart(2, '0')
            val m = (tod % 60).coerceIn(0, 59).toString().padStart(2, '0')
            return "$h:$m"
        }

        private fun openPromptScreen(context: Context) {
            val launchIntent = Intent(
                Intent.ACTION_VIEW,
                android.net.Uri.parse(PROMPT_DEEP_LINK),
            ).apply {
                setPackage(context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            AppUtils.launchActivitySafely(context, launchIntent)
        }

        /**
         * Shows the Online/Offline (+ Pomodoro) selection notification & screen if a mandatory
         * window is active or starting within [StudyScheduleWindow.PRE_NOTIFY_MINUTES] minutes.
         */
        fun enforceActiveWindow(
            context: Context,
            launchUi: Boolean = true,
            includeUpcoming: Boolean = false,
        ): Boolean {
            val nowMs = System.currentTimeMillis()
            val offlineActive = SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L
            val focusActive = SharedPrefsHelper.isFocusSessionActive(context)
            if (offlineActive || focusActive) return false

            val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
            val activePair = cfg.activeStudyScheduleAt(nowMs)
            if (activePair != null) {
                val (window, remainingMins) = activePair
                if (remainingMins < 1) return false
                val styleLabel = if (window.usePomodoro) "Online Pomodoro" else "Online Focus"
                postNotification(
                    context,
                    title = "Mandatory Study Block: ${window.label}",
                    body = "Choose $styleLabel or Offline Vault to start ($remainingMins min left until ${formatTod(window.endTod)}).",
                    deepLink = PROMPT_DEEP_LINK,
                )
                if (launchUi) {
                    openPromptScreen(context)
                }
                return true
            }

            if (!includeUpcoming) return false
            val upcomingPair = cfg.upcomingStudyScheduleAt(nowMs) ?: return false
            val (window, minsUntil) = upcomingPair
            val dayBucket = nowMs / 3_600_000L
            val dedupeKey = "${window.id}:${window.startTod}:$dayBucket"
            if (lastUpcomingNotifiedKey == dedupeKey) return false
            lastUpcomingNotifiedKey = dedupeKey

            val styleLabel = if (window.usePomodoro) "Online Pomodoro" else "Online Focus"
            postNotification(
                context,
                title = "Starts in $minsUntil min: ${window.label}",
                body = "Tap to choose $styleLabel or Offline Vault before ${formatTod(window.startTod)}.",
                deepLink = PROMPT_DEEP_LINK,
            )
            if (launchUi) {
                openPromptScreen(context)
            }
            return true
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
            enforceActiveWindow(appContext, launchUi = true, includeUpcoming = true)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle study schedule confirmation", e)
        } finally {
            AlarmTasksSchedulingHelper.scheduleFixedStudySchedules(appContext)
        }
    }
}
