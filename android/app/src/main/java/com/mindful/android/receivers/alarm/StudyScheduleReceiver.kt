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

        fun autoOfflineRemainingSeconds(window: StudyScheduleWindow, nowMs: Long = System.currentTimeMillis()): Int {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
            val calDow = cal.get(java.util.Calendar.DAY_OF_WEEK)
            val isoDay = if (calDow == java.util.Calendar.SUNDAY) 7 else calDow - 1
            val prevIsoDay = if (isoDay == 1) 7 else isoDay - 1
            val minuteOfDay = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
            val elapsed = window.elapsedMinutesSinceStartAt(isoDay, prevIsoDay, minuteOfDay)
            if (elapsed < 0) return -1
            val secsElapsed = elapsed * 60 + cal.get(java.util.Calendar.SECOND)
            return ((StudyScheduleWindow.AUTO_OFFLINE_DELAY_MINUTES * 60) - secsElapsed).coerceAtLeast(0)
        }

        private fun startOfflineVaultForWindow(
            context: Context,
            cfg: StudyConfig,
            window: StudyScheduleWindow,
            remainingMins: Int,
            launchUi: Boolean,
        ) {
            val durationMs = remainingMins.coerceIn(1, 720) * 60_000L
            val endWall = System.currentTimeMillis() + durationMs
            val endElapsed = android.os.SystemClock.elapsedRealtime() + durationMs
            SharedPrefsHelper.clearOfflineEmergencyPause(context)
            SharedPrefsHelper.setOfflineLearningLockout(
                context = context,
                endWallMs = endWall,
                endElapsedMs = endElapsed,
                allowlist = cfg.offlineLearningAllowlist - AppConstants.PLAY_STORE_PACKAGE,
                durationMinutes = remainingMins.coerceIn(1, 720),
                subject = cfg.activeSubjectTag,
            )
            if (cfg.offlineLearningAutoDnd) {
                NotificationHelper.toggleDnd(
                    context,
                    com.mindful.android.enums.DndWakeLock.OFFLINE_LEARNING,
                    true,
                )
            }
            OfflineLearningExpiryReceiver.schedule(context)
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    context,
                    Intent(context, com.mindful.android.services.tracking.MindfulTrackerService::class.java)
                        .setAction(com.mindful.android.generics.ServiceBinder.ACTION_START_MINDFUL_SERVICE),
                )
            }.onFailure { Log.w(TAG, "Could not start tracker for auto-offline fallback", it) }
            postNotification(
                context,
                title = "Auto-started Offline Vault: ${window.label}",
                body = "No mode chosen after ${StudyScheduleWindow.AUTO_OFFLINE_DELAY_MINUTES} min. Locked until ${formatTod(window.endTod)} ($remainingMins min left).",
                deepLink = "com.mindful.android://open/study?tab=1",
            )
            if (launchUi) {
                AppUtils.launchActivitySafely(
                    context,
                    com.mindful.android.BlackoutLauncherActivity.createIntent(
                        context,
                        com.mindful.android.BlackoutLauncherActivity.MODE_OFFLINE,
                    ),
                )
            }
        }

        /**
         * Shows the Online/Offline (+ Pomodoro) selection notification & screen if a mandatory
         * window is active or starting within [StudyScheduleWindow.PRE_NOTIFY_MINUTES] minutes.
         * Automatically falls back to **Offline Vault** if no response is given within 10 minutes.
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
                val fallbackSecs = autoOfflineRemainingSeconds(window, nowMs)
                if (fallbackSecs == 0) {
                    startOfflineVaultForWindow(context, cfg, window, remainingMins, launchUi)
                    return true
                }
                val minsToAuto = ((fallbackSecs + 59) / 60).coerceAtLeast(1)
                val styleLabel = if (window.usePomodoro) "Online Pomodoro" else "Online Focus"
                postNotification(
                    context,
                    title = "Mandatory Study Block: ${window.label}",
                    body = "Choose $styleLabel or Offline Vault (auto-starts Offline in ${minsToAuto}m).",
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
