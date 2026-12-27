/*
 *
 *  *
 *  *  * Copyright (c) 2024 Mindful (https://github.com/akaMrNagar/Mindful)
 *  *  * Author : Pawan Nagar (https://github.com/akaMrNagar)
 *  *  *
 *  *  * This source code is licensed under the GPL-2.0 license license found in the
 *  *  * LICENSE file in the root directory of this source tree.
 *  *
 *
 */
package com.mindful.android.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.mindful.android.helpers.AlarmTasksSchedulingHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.services.timer.FocusSessionService
import com.mindful.android.workers.FlutterBgExecutionWorker
import com.mindful.android.workers.FlutterBgExecutionWorker.Companion.FLUTTER_TASK_ID

/**
 * BroadcastReceiver that listens for device boot and package replacement events
 * to restart required services and reschedule any pending alarms.
 */
class DeviceBootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "Mindful.DeviceBootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> {
                Log.d(
                    TAG,
                    "onReceive: Device reboot broadcast received, initializing necessary services and tasks."
                )

                try {
                    // Register channels before starting foreground services
                    NotificationHelper.registerNotificationChannels(context.applicationContext)

                    // Reschedule midnight reset task, morning planner, and fixed study schedules
                    AlarmTasksSchedulingHelper.scheduleMidnightResetTask(context, false)
                    AlarmTasksSchedulingHelper.scheduleMorningPlannerIfEnabled(context)
                    AlarmTasksSchedulingHelper.scheduleFixedStudySchedules(context)
                    val savedFocus = FocusSessionService.savedSession(context)
                    if (savedFocus == null && (SharedPrefsHelper.isFocusSessionActive(context) ||
                            SharedPrefsHelper.getSetPomodoroFocusSessionJson(context).isNotBlank())) {
                        FocusSessionService.clearSavedSession(context)
                    }
                    com.mindful.android.receivers.alarm.StudyScheduleReceiver.enforceActiveWindow(
                        context,
                        launchUi = true,
                    )

                    val studyCfg = com.mindful.android.models.StudyConfig.fromJson(
                        SharedPrefsHelper.getSetStudyConfigJson(context, null)
                    )
                    val offlineActive = SharedPrefsHelper.getOfflineLearningEndWallMs(context) > 0L &&
                        SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L
                    val focusActive = savedFocus != null

                    if (offlineActive) {
                        val remaining = SharedPrefsHelper.getOfflineLearningRemainingMs(context)
                        SharedPrefsHelper.setOfflineLearningLockout(
                            context,
                            SharedPrefsHelper.getOfflineLearningEndWallMs(context),
                            android.os.SystemClock.elapsedRealtime() + remaining,
                            SharedPrefsHelper.getOfflineLearningAllowlist(context),
                        )
                        runCatching {
                            androidx.core.content.ContextCompat.startForegroundService(
                                context,
                                Intent(context, com.mindful.android.services.tracking.MindfulTrackerService::class.java)
                                    .setAction(com.mindful.android.generics.ServiceBinder.ACTION_START_MINDFUL_SERVICE)
                            )
                        }.onFailure { Log.w(TAG, "Could not restart Offline Learning tracker", it) }
                        com.mindful.android.receivers.alarm.OfflineLearningExpiryReceiver.schedule(context)
                        if (studyCfg.autostartOnBoot) {
                            val launcherIntent = com.mindful.android.BlackoutLauncherActivity.createIntent(
                                context,
                                com.mindful.android.BlackoutLauncherActivity.MODE_OFFLINE
                            )
                            com.mindful.android.utils.AppUtils.launchActivitySafely(context, launcherIntent)
                        }
                    } else if (SharedPrefsHelper.getOfflineLearningEndWallMs(context) > 0L) {
                        com.mindful.android.receivers.alarm.OfflineLearningExpiryReceiver.schedule(context)
                    } else if (focusActive && studyCfg.autostartOnBoot) {
                        runCatching {
                            androidx.core.content.ContextCompat.startForegroundService(
                                context,
                                Intent(context, FocusSessionService::class.java)
                                    .setAction(FocusSessionService.ACTION_RESTORE)
                            )
                        }.onFailure { Log.w(TAG, "Could not restart Focus session service", it) }
                        val cycle = com.mindful.android.models.PomodoroState.fromJson(
                            SharedPrefsHelper.getSetPomodoroStateJson(context, null)
                        )
                        val onBreak = savedFocus != null && cycle != null && cycle.matchesFocusSession(savedFocus) &&
                            cycle.reconcile(System.currentTimeMillis()).phase == "breakTime"
                        if (studyCfg.focusBlackoutLauncherEnabled && !onBreak) {
                            val launcherIntent = com.mindful.android.BlackoutLauncherActivity.createIntent(
                                context,
                                com.mindful.android.BlackoutLauncherActivity.MODE_FOCUS
                            )
                            com.mindful.android.utils.AppUtils.launchActivitySafely(context, launcherIntent)
                        }
                    }

                    // Queue a one-time work request to execute BootWorker tasks when autostart is enabled
                    // or when a lock/session must be recovered.
                    if (studyCfg.autostartOnBoot || offlineActive || focusActive) {
                        WorkManager.getInstance(context).enqueueUniqueWork(
                            TAG, ExistingWorkPolicy.KEEP,
                            OneTimeWorkRequest
                                .Builder(FlutterBgExecutionWorker::class.java)
                                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                                .setInputData(
                                    Data.Builder().putString(FLUTTER_TASK_ID, "onBootOrAppUpdate")
                                        .build()
                                ).build()
                        )
                    }
                } catch (e: Exception) {
                    SharedPrefsHelper.insertCrashLogToPrefs(context, e)
                    Log.e(TAG, "onReceive: Something went wrong!", e)
                }
            }
        }
    }
}
