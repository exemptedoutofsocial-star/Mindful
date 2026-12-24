package com.mindful.android.receivers.alarm

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mindful.android.AppConstants
import com.mindful.android.R
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.helpers.AlarmTasksSchedulingHelper
import com.mindful.android.helpers.device.AnkiHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.StudyConfig
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils

/**
 * Triggers the opt-in Morning Planner prompt and, when mandatory Anki is enabled
 * with an accessible deck that has due cards, activates the strict device lock.
 */
class MorningPlannerReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "Mindful.MorningPlannerReceiver"
        const val ACTION_MORNING_PLANNER = "com.mindful.android.action.morningPlanner"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_MORNING_PLANNER) return
        val pending = goAsync()
        val appContext = context.applicationContext
        // A third-party ContentProvider may block. Never query it on the receiver main thread.
        Thread {
            try {
                runPlanner(appContext)
            } catch (e: Exception) {
                Log.e(TAG, "Morning Planner failed", e)
            } finally {
                try {
                    AlarmTasksSchedulingHelper.scheduleMorningPlannerIfEnabled(appContext)
                } finally {
                    pending.finish()
                }
            }
        }.start()
    }

    private fun runPlanner(context: Context) {
        val configJson = SharedPrefsHelper.getSetStudyConfigJson(context, null)
        val generation = SharedPrefsHelper.getMorningAnkiLockGeneration(context)
        val studyConfig = StudyConfig.fromJson(configJson)
        if (!studyConfig.morningPlannerEnabled) return

        Log.d(TAG, "onReceive: Triggering Morning Planner prompt")
        val todayKey = DateTimeUtils.todayDateKey()
        var body = "Start your day by reviewing today's study plan and tasks."

        if (studyConfig.morningAnkiMandatory &&
            SharedPrefsHelper.getSetAnkiUnlockedDateKey(context, null) != todayKey
        ) {
            val hasDeckConfigured =
                studyConfig.morningAnkiDeckId > 0 || studyConfig.morningAnkiDeckName.isNotBlank()
            if (!hasDeckConfigured) {
                body = "Morning Anki is enabled, but no deck is selected. Tap to configure."
            } else {
                val due = AnkiHelper.getDueCountForDeck(
                    context,
                    studyConfig.morningAnkiDeckId,
                    studyConfig.morningAnkiDeckName,
                )
                // Disabling/changing the gate during a pending database query wins.
                if (!SharedPrefsHelper.applyScheduledMorningAnkiDueCount(
                        context, generation, configJson, due, todayKey
                    )) return
                if (due > 0) {
                    body = "Complete your Anki deck ($due due cards) to unlock your device."
                    val conn = SafeServiceConnection(context, MindfulTrackerService::class.java)
                    conn.setOnConnectedCallback { service ->
                        service.refreshStudyConfig()
                        conn.unBindService()
                    }
                    conn.startAndBind()
                } else if (due == 0) {
                    body = "Your Anki deck is already done today!"
                } else {
                    // AnkiDroid unavailable or permission missing -> prompt setup instead of soft-locking
                    body = "Open Morning Planner to grant AnkiDroid access or set up your deck."
                }
            }
        }

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(
            AppConstants.MORNING_PLANNER_NOTIFICATION_ID,
            NotificationCompat.Builder(context, NotificationHelper.FOCUS_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mindful_notification)
                .setContentTitle("Morning Planner")
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(
                    AppUtils.getPendingIntentForMindfulUri(
                        context,
                        "com.mindful.android://open/study?tab=3",
                    )
                )
                .build()
        )

    }
}
