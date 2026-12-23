package com.mindful.android.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.mindful.android.helpers.AlarmTasksSchedulingHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper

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
                // Flag clock skew whenever time/date/timezone is manually changed (or auto-time is disabled)
                val autoTimeOn = SharedPrefsHelper.isAutoTimeEnabled(context)
                if (intent.action == Intent.ACTION_TIME_CHANGED ||
                    intent.action == Intent.ACTION_DATE_CHANGED ||
                    !autoTimeOn
                ) {
                    SharedPrefsHelper.setClockSkewDetected(context, true)
                }
                // Reschedule midnight reset and morning planner alarms
                AlarmTasksSchedulingHelper.scheduleMidnightResetTask(context, false)
                AlarmTasksSchedulingHelper.scheduleMorningPlannerIfEnabled(context)
            }
        }
    }
}
