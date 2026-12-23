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
        val studyConfig = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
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
                SharedPrefsHelper.getSetAnkiLastDueCount(context, due)
                if (due > 0) {
                    SharedPrefsHelper.setMorningAnkiLockActive(context, true)
                    body = "Complete your Anki deck ($due due cards) to unlock your device."
                    val conn = SafeServiceConnection(context, MindfulTrackerService::class.java)
                    conn.setOnConnectedCallback { service ->
                        service.getRestrictionManager.refreshStudyConfig()
                        conn.unBindService()
                    }
                    conn.startAndBind()
                } else if (due == 0) {
                    SharedPrefsHelper.getSetAnkiUnlockedDateKey(context, todayKey)
                    SharedPrefsHelper.setMorningAnkiLockActive(context, false)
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

        // Reschedule for tomorrow
        AlarmTasksSchedulingHelper.scheduleMorningPlannerIfEnabled(context)
    }
}
