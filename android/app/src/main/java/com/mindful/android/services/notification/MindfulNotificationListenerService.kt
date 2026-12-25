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
package com.mindful.android.services.notification

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.IBinder
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.generics.SmartCacheBox
import com.mindful.android.helpers.storage.DriftDbHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.Notification
import com.mindful.android.models.NotificationSettings
import com.mindful.android.utils.executors.Throttler
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors


class MindfulNotificationListenerService : NotificationListenerService() {
    companion object {
        private const val TAG = "Mindful.MindfulNotificationService"
    }

    private val binder = ServiceBinder(this@MindfulNotificationListenerService)
    private val executorService: ExecutorService = Executors.newFixedThreadPool(4)

    private val pendingNotifications: MutableList<Notification> = mutableListOf()
    private val cachedPendingIntents: SmartCacheBox<String, PendingIntent> = SmartCacheBox(
        maxSize = 100,
        maxAgeMs = 24 * 60 * 60 * 1000L // 24 hours
    )

    private val throttler: Throttler = Throttler(5 * 1000L) // Every 5 seconds
    private var settings: NotificationSettings = NotificationSettings()
    private var isListenerActive = false

    /**
     *  Returns the pending intent for the provided key if found, otherwise null
     */
    fun getPendingIntentForKey(key: String): PendingIntent? = cachedPendingIntents.get(key)


    override fun onListenerConnected() {
        isListenerActive = true
        com.mindful.android.services.accessibility.YoutubeChannelEngine.mediaSessionReady = true
        com.mindful.android.services.accessibility.MindfulAccessibilityService.onNotificationListenerConnected()
        Log.d(TAG, "onListenerConnected: Notifications listener CONNECTED")
        super.onListenerConnected()
    }

    override fun onListenerDisconnected() {
        isListenerActive = false
        com.mindful.android.services.accessibility.YoutubeChannelEngine.mediaSessionReady = false
        Log.d(TAG, "onListenerConnected: Notifications listener DIS-CONNECTED")

        super.onListenerDisconnected()
        // Try to rebind again
        runCatching {
            val listener = ComponentName(this, MindfulNotificationListenerService::class.java)
            requestRebind(listener)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isListenerActive) return
        val packageName = sbn.packageName
        try {
            // Lightweight media-notification fallback for YouTube Study Mode (ongoing notifications!)
            if (packageName.contains("youtube", ignoreCase = true) &&
                sbn.notification.extras?.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) == true
            ) {
                inspectYoutubeMediaNotification(sbn)
            }

            // If from mindful or not clearable or group summery
            val isGroupSummary =
                sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0
            if (packageName == this.packageName || !sbn.isClearable || isGroupSummary || sbn.isOngoing) return

            // Dismiss notification if it is from batched apps OR blocked by active focus/offline notification blocking
            val isFromBatchedApp = settings.batchedApps.contains(packageName)
            val blockedBySession = !isFromBatchedApp && shouldBlockDuringActiveSession(sbn)
            if (isFromBatchedApp || blockedBySession) {
                cancelNotification(sbn.key)
                Log.d(
                    TAG,
                    if (blockedBySession) "onNotificationPosted: Blocked during active study/focus session ($packageName)"
                    else "onNotificationPosted: Distracting notification dismissed",
                )
            }

            // Process only if keeping history or it is from batched app
            if (settings.storeNonBatchedToo || isFromBatchedApp) {
                executorService.submit {
                    processNotificationInBg(
                        sbn,
                        isFromBatchedApp
                    )
                }
            }
        } catch (e: Exception) {
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
            Log.e(TAG, "onNotificationPosted: Something went wrong for package: $packageName", e)
        }
        super.onNotificationPosted(sbn)
    }


    fun updateNotificationSettings(settings: NotificationSettings) {
        this.settings = settings
        Log.d(
            TAG,
            "updateNotificationSettings: Notification settings updated successfully: $settings"
        )
    }

    private fun processNotificationInBg(sbn: StatusBarNotification, isFromBatchedApp: Boolean) {
        try {
            Log.d(TAG, "processNotificationInBg: Processing notification")

            // Create notification and cache
            val notification = Notification.fromSbn(sbn).copy(isRead = !isFromBatchedApp)
            if (notification.title.isEmpty() || notification.content.isEmpty()) return

            sbn.notification.contentIntent?.let { cachedPendingIntents.put(notification.key, it) }
            pendingNotifications.add(notification)

            // Insert notifications to db if the difference between last insertion is more than 1 minute
            throttler.submit { insertNotificationsToDb() }
        } catch (e: Exception) {
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
            Log.e(TAG, "processNotificationInBg: Failed to process notification", e)
        }
    }

    private fun insertNotificationsToDb() {
        if (pendingNotifications.isEmpty()) return
        val isSuccess = DriftDbHelper.insertNotifications(this, pendingNotifications)

        // Clear list if inserted successfully
        if (isSuccess) pendingNotifications.clear()
    }


    override fun onBind(intent: Intent): IBinder? {
        return if (intent.action == ServiceBinder.ACTION_BIND_TO_MINDFUL) binder
        else super.onBind(intent)
    }

    private fun inspectYoutubeMediaNotification(sbn: StatusBarNotification) {
        runCatching {
            val extras = sbn.notification.extras ?: return
            val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)
                ?.toString()?.trim().orEmpty()
            val text = extras.getCharSequence(android.app.Notification.EXTRA_TEXT)
                ?.toString()?.trim().orEmpty()
            val subText = extras.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)
                ?.toString()?.trim().orEmpty()
            if (title.isEmpty() && text.isEmpty()) return

            val lowerTitle = title.lowercase()
            if (lowerTitle == "advertisement" || lowerTitle == "ad" || lowerTitle == "youtube") return

            val cfg = com.mindful.android.models.StudyConfig.fromJson(
                SharedPrefsHelper.getSetStudyConfigJson(this, null)
            )
            if (!cfg.youtubeStudyEnabled) return

            val channelRaw = text.ifBlank { subText }
                .substringBefore(" • ")
                .substringBefore(" · ")
                .trim()
            val handles = LinkedHashSet<String>()
            val names = LinkedHashSet<String>()
            if (channelRaw.startsWith("@")) {
                handles.add(com.mindful.android.models.StudyConfig.normalizeHandle(channelRaw))
            } else if (channelRaw.length >= 2 && !channelRaw.equals("YouTube", true)) {
                names.add(channelRaw)
            }
            if (handles.isEmpty() && names.isEmpty() && title.length < 4) return

            val identity = com.mindful.android.services.accessibility.YoutubeChannelEngine.ChannelIdentity(
                handles = handles,
                channelNames = names,
                videoTitle = title,
                source = "MediaNotification",
            )
            val verdict = com.mindful.android.services.accessibility.YoutubeChannelEngine.evaluateChannel(identity, cfg)
            // Do not overwrite fresher MediaSession telemetry when already available for this video
            val engine = com.mindful.android.services.accessibility.YoutubeChannelEngine
            if (engine.lastVideoTitle != title || engine.lastSource.isBlank() || engine.lastSource == "MediaNotification") {
                engine.updateTelemetry(identity, verdict)
            }
        }
    }

    private fun shouldBlockDuringActiveSession(sbn: StatusBarNotification): Boolean {
        val pkg = sbn.packageName ?: return false
        val category = sbn.notification.category
        if (category == android.app.Notification.CATEGORY_CALL ||
            category == android.app.Notification.CATEGORY_ALARM ||
            category == android.app.Notification.CATEGORY_TRANSPORT ||
            category == android.app.Notification.CATEGORY_NAVIGATION ||
            sbn.notification.extras?.containsKey(android.app.Notification.EXTRA_MEDIA_SESSION) == true
        ) {
            return false
        }
        val lowerPkg = pkg.lowercase()
        if (lowerPkg == "android" ||
            lowerPkg.contains("systemui") ||
            lowerPkg.contains("dialer") ||
            lowerPkg.contains("telecom") ||
            lowerPkg.contains("clock") ||
            lowerPkg.contains("spotify")
        ) {
            return false
        }

        val cfg = com.mindful.android.models.StudyConfig.fromJson(
            SharedPrefsHelper.getSetStudyConfigJson(this, null)
        )
        if (!cfg.blockNotificationShadeInFocus &&
            !cfg.blockNotificationShadeInPomodoro &&
            !cfg.blockNotificationShadeInOffline
        ) {
            return false
        }

        val offlineActive = SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L
        if (offlineActive && cfg.blockNotificationShadeInOffline) {
            val allowlist = SharedPrefsHelper.getOfflineLearningAllowlist(this)
            return pkg !in allowlist
        }

        if (!SharedPrefsHelper.isFocusSessionActive(this)) return false
        val pomo = com.mindful.android.models.PomodoroState
            .fromJson(SharedPrefsHelper.getSetPomodoroStateJson(this, null))
            ?.reconcile(System.currentTimeMillis())
        if (pomo?.phase == "breakTime") return false
        val pomodoroWorkActive = pomo?.phase == "work"
        val enabled = if (pomodoroWorkActive) {
            cfg.blockNotificationShadeInPomodoro
        } else {
            cfg.blockNotificationShadeInFocus
        }
        return enabled
    }

    override fun onDestroy() {
        insertNotificationsToDb()
        executorService.shutdown()
        Log.d(TAG, "onDestroy: Notifications listener DESTROYED")
        super.onDestroy()
    }
}