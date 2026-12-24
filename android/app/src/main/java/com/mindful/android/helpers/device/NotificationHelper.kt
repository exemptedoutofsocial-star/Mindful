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
package com.mindful.android.helpers.device

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service.NOTIFICATION_SERVICE
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import com.mindful.android.R
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.utils.AppUtils

/**
 * NotificationHelper provides utility methods for managing notification channels and permissions
 * in an Android application.
 * It includes functionalities to register notification channels and request notification permissions.
 */
object NotificationHelper {
    private const val TAG = "Mindful.NotificationHelper"

    // Notification channel IDs
    const val CRITICAL_CHANNEL_ID: String = "mindful.notification.channel.CRITICAL"
    const val FOCUS_CHANNEL_ID: String = "mindful.notification.channel.FOCUS"
    const val BEDTIME_CHANNEL_ID: String = "mindful.notification.channel.BEDTIME"
    const val NOTIFICATION_BATCHING_CHANNEL_ID: String =
        "mindful.notification.channel.NOTIFICATION_BATCHING"
    private const val SERVICE_CHANNEL_ID: String =
        "mindful.notification.channel.SERVICE"
    const val USAGE_REMINDERS_CHANNEL_ID: String = "mindful.notification.channel.USAGE_REMINDERS"

    /**
     * Registers notification channels for the application. This method creates and registers
     * channels for important and other notifications, specifying their importance and descriptions.
     *
     * @param context The application context used to access system services.
     */
    fun registerNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Create channels
            val criticalChannel = NotificationChannel(
                CRITICAL_CHANNEL_ID,
                "Critical Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description =
                    "These notifications include crucial updates regarding the essential system operations to ensure Mindful runs smoothly."
            }

            val focusChannel = NotificationChannel(
                FOCUS_CHANNEL_ID,
                "Focus Sessions",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description =
                    "These notifications include updates regarding focus sessions to help you stay on track."
            }

            val bedtimeChannel = NotificationChannel(
                BEDTIME_CHANNEL_ID,
                "Bedtime Routine",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description =
                    "These notifications include updates regarding bedtime routine to help you get a peaceful sleep."
            }

            val notificationBatchingChannel = NotificationChannel(
                NOTIFICATION_BATCHING_CHANNEL_ID,
                "Notification Batch",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description =
                    "These notifications include summaries or all batched notifications from your scheduled notification batches."
            }

            val serviceChannel = NotificationChannel(
                SERVICE_CHANNEL_ID,
                "Running Services",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description =
                    "These are non-critical notifications. They can be disabled but are included to comply with Android requirements."
            }

            val usageRemindersChannel = NotificationChannel(
                USAGE_REMINDERS_CHANNEL_ID,
                "Usage Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                enableVibration(true)
                description =
                    "These notifications include usage reminders for timed apps."
            }

            // Register channels
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannels(
                listOf(
                    criticalChannel,
                    focusChannel,
                    bedtimeChannel,
                    notificationBatchingChannel,
                    serviceChannel,
                    usageRemindersChannel
                )
            )
        }
    }

    /**
     * Builds and returns a notification for a foreground service with the specified content.
     *
     * @param context The application context used to access system services.
     * @param content The content text of the notification.
     * @return A Notification object representing the foreground service notification.
     */
    fun buildFgServiceNotification(context: Context, content: String?): Notification {
        return NotificationCompat.Builder(context, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mindful_notification)
            .setOngoing(true)
            .setAutoCancel(true)
            .setContentTitle(context.getString(R.string.service_running_notification_title))
            .setContentIntent(AppUtils.getPendingIntentForMindfulUri(context))
            .setContentText(content)
            .build()
    }

    /**
     * Displays a notification that prompts the user to enable overlay permission.
     */
    fun pushAskOverlayPermissionNotification(
        context: Context,
    ) {
        val notificationManager =
            context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val permissionIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)

        permissionIntent.setData("package:${context.packageName}".toUri())
        val pendingIntent = PendingIntent.getActivity(
            context.applicationContext,
            0,
            permissionIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val msg = context.getString(R.string.overlay_permission_denied_notification_info)
        notificationManager.notify(
            301,
            NotificationCompat.Builder(
                context,
                CRITICAL_CHANNEL_ID
            )
                .setSmallIcon(R.drawable.ic_mindful_notification)
                .setAutoCancel(true)
                .setContentTitle(context.getString(R.string.overlay_permission_denied_notification_title))
                .setContentText(msg)
                .setContentIntent(pendingIntent)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .addAction(
                    0, // No icon = text-only button
                    "Allow",
                    pendingIntent
                )
                .build()
        )
    }

    /**
     * Toggles the Do Not Disturb (DND) mode on or off based on the provided flag.
     *
     * @param context     The application context used to access system services.
     * @param featureLock     The feature which is requesting to toggle dnd.
     * @param shouldStart If true, enables DND mode; if false, disables it.
     */
    @Synchronized
    fun toggleDnd(
        context: Context,
        featureLock: DndWakeLock,
        shouldStart: Boolean,
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val claims = SharedPrefsHelper.getDndClaims(context)
        val owned = SharedPrefsHelper.getSetDndChangedByMindful(context)
        if (!shouldStart && featureLock !in claims) return
        if (shouldStart && featureLock in claims) return
        // Ending one feature must not clear DND while another feature still requests it.
        if (!shouldStart && claims.size > 1) {
            SharedPrefsHelper.setDndClaims(context, claims - featureLock, owned)
            return
        }
        if (!shouldStart && !owned) {
            SharedPrefsHelper.setDndClaims(context, emptySet(), false)
            return
        }
        if (!notificationManager.isNotificationPolicyAccessGranted) {
            Log.w(TAG, "toggleDnd: Special Do Not Disturb access is not granted")
            return
        }
        try {
            if (shouldStart) {
                val enable = notificationManager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
                if (enable) {
                    notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                } else if (!owned) {
                    Log.d(TAG, "toggleDnd: Existing DND preserved")
                }
                SharedPrefsHelper.setDndClaims(context, claims + featureLock, owned || enable)
                Log.d(TAG, "toggleDnd: DND requested by $featureLock")
            } else {
                // Preserve a manually changed filter on Android versions with global DND.
                // API 35+ (target 35) releases this app's own automatic rule.
                if (owned &&
                    (notificationManager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
                        android.os.Build.VERSION.SDK_INT >= 35)
                ) {
                    notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                }
                SharedPrefsHelper.setDndClaims(context, emptySet(), false)
                Log.d(TAG, "toggleDnd: DND mode stopped by $featureLock")
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "toggleDnd: Android denied DND modification", e)
        }
    }


}
