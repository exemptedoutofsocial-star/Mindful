package com.mindful.android.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.helpers.AlarmTasksSchedulingHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.utils.Utils

/**
 * Detects manual date/time/timezone changes to flag potential clock-tampering
 * and reschedule critical alarms (midnight reset & morning planner).
 */
class TimeChangeReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "Mindful.TimeChangeReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            -> {
                Log.w(TAG, "onReceive: System clock/timezone changed (${intent.action})")
                // Ordinary midnight DATE_CHANGED is not evidence of clock tampering.
                // A timezone change can move local-time restriction windows even without wall-clock drift.
                val autoTimeOn = SharedPrefsHelper.isAutoTimeEnabled(context)
                if (intent.action == Intent.ACTION_TIME_CHANGED ||
                    intent.action == Intent.ACTION_TIMEZONE_CHANGED ||
                    !autoTimeOn
                ) {
                    SharedPrefsHelper.setClockSkewDetected(context, true)
                } else {
                    SharedPrefsHelper.isTimeTampered(context)
                }
                // Reschedule midnight reset and morning planner alarms
                AlarmTasksSchedulingHelper.scheduleMidnightResetTask(context, false)
                AlarmTasksSchedulingHelper.scheduleMorningPlannerIfEnabled(context)
                AlarmTasksSchedulingHelper.scheduleFixedStudySchedules(context)
                // The current app may now be outside its chat/active-period window.
                // Re-evaluate immediately instead of waiting for the old deadline.
                if (Utils.isServiceRunning(context, MindfulTrackerService::class.java)) {
                    val connection = SafeServiceConnection(context.applicationContext, MindfulTrackerService::class.java)
                    connection.setOnConnectedCallback { tracker ->
                        try {
                            tracker.refreshStudyConfig()
                        } finally {
                            connection.unBindService()
                        }
                    }
                    connection.bindService()
                }
            }
        }
    }
}
