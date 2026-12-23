package com.mindful.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.VpnService
import android.os.SystemClock
import androidx.activity.result.ActivityResultLauncher
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.cancelBedtimeRoutineTasks
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.cancelNotificationBatchTask
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.scheduleBedtimeRoutineTasks
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.scheduleMorningPlannerIfEnabled
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.scheduleNotificationBatchTask
import com.mindful.android.helpers.device.AnkiHelper
import com.mindful.android.helpers.device.DeviceAppsHelper.getDeviceAppInfos
import com.mindful.android.helpers.device.NewActivitiesLaunchHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.device.PermissionsHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.helpers.usages.AppsUsageHelper.getAppsUsageForInterval
import com.mindful.android.models.AppRestriction
import com.mindful.android.models.BedtimeSchedule
import com.mindful.android.models.FocusSession
import com.mindful.android.models.Notification
import com.mindful.android.models.NotificationSettings
import com.mindful.android.models.RestrictionGroup
import com.mindful.android.models.StudyConfig
import com.mindful.android.services.notification.MindfulNotificationListenerService
import com.mindful.android.services.timer.EmergencyPauseService
import com.mindful.android.services.timer.FocusSessionService
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.services.vpn.MindfulVpnService
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils
import com.mindful.android.utils.JsonUtils
import com.mindful.android.utils.Utils
import com.mindful.android.widgets.DailyTodoWidgetProvider
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import java.util.Locale

class FgMethodCallHandler(
    private val context: Context,
    private val activity: Activity? = null,
    private val vpnPermLauncher: ActivityResultLauncher<Intent>? = null,
) : MethodCallHandler {

    private val focusServiceConn =
        SafeServiceConnection(
            context = context,
            serviceClass = FocusSessionService::class.java
        )

    private val trackerServiceConn =
        SafeServiceConnection(
            context = context,
            serviceClass = MindfulTrackerService::class.java
        )

    private val vpnServiceConn =
        SafeServiceConnection(
            context = context,
            serviceClass = MindfulVpnService::class.java
        )

    private val notificationServiceConn =
        SafeServiceConnection(
            context = context,
            serviceClass = MindfulNotificationListenerService::class.java
        )


    init {
        // Bind to Services if they are already running
        trackerServiceConn.bindService()
        vpnServiceConn.bindService()
        notificationServiceConn.bindService()
        focusServiceConn.bindService()
    }


    fun dispose() {
        // Unbind all services
        trackerServiceConn.unBindService()
        vpnServiceConn.unBindService()
        notificationServiceConn.unBindService()
        focusServiceConn.unBindService()
    }

    private fun updateLocale(languageCode: String) {
        if (languageCode.isNotEmpty()) {
            val newLocale = Locale(languageCode)
            Locale.setDefault(newLocale)
            val config = Configuration()
            config.setLocale(newLocale)
            context.resources.updateConfiguration(config, context.resources.displayMetrics)
        }
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            // ==============================================================================================================
            // ====================================== SYSTEM =================================================================
            // ==============================================================================================================

            "updateLocale" -> {
                updateLocale(call.arguments() ?: "en")
                result.success(true)
            }

            "updateExcludedApps" -> {
                SharedPrefsHelper.getSetExcludedApps(context, call.arguments() ?: "")
                result.success(true)
            }

            "getDeviceInfo" -> {
                result.success(AppUtils.getDeviceInfoMap(context))
            }

            "getDeviceAppsInfo" -> {
                getDeviceAppInfos(
                    context = context,
                    onSuccess = { data -> result.success(data) }
                )
            }

            "getAppsUsageForInterval" -> {
                getAppsUsageForInterval(
                    context = context,
                    startMsEpoch = call.argument("startDateTime"),
                    endMsEpoch = call.argument("endDateTime"),
                    onSuccess = { data -> result.success(data) }
                )
            }

            "getAppsLaunchCount" -> {
                result.success(
                    trackerServiceConn.service?.getRestrictionManager?.getAppsLaunchCount
                        ?: mapOf<String, Int>()
                )
            }

            "getShortsScreenTimeMs" -> {
                result.success(SharedPrefsHelper.getSetShortsScreenTimeMs(context, null))
            }

            "getNativeCrashLogs" -> {
                result.success(SharedPrefsHelper.getCrashLogsArrayJsonString(context))
            }

            "clearNativeCrashLogs" -> {
                SharedPrefsHelper.clearCrashLogs(context)
                result.success(true)
            }

            // ==============================================================================================================
            // ====================================== SERVICES =================================================================
            // ==============================================================================================================

            "updateAppRestrictions" -> {
                val appRestrictions = JsonUtils.parseAppRestrictionsMap(
                    call.arguments() ?: ""
                )
                updateTrackerServiceRestrictions(appRestrictions, null)
                result.success(true)
            }

            "updateRestrictionsGroups" -> {
                val restrictionGroups = JsonUtils.parseRestrictionGroupsMap(
                    call.arguments() ?: ""
                )
                updateTrackerServiceRestrictions(null, restrictionGroups)
                result.success(true)
            }

            "updateInternetBlockedApps" -> {
                val blockedApps =
                    JsonUtils.parseStringSet(call.arguments() ?: "")
                if (vpnServiceConn.isActive) {
                    vpnServiceConn.service?.updateBlockedApps(blockedApps)
                } else if (blockedApps.isNotEmpty() && getAndAskVpnPermission(false)) {
                    vpnServiceConn.setOnConnectedCallback { service ->
                        service.updateBlockedApps(
                            blockedApps
                        )
                    }
                    vpnServiceConn.startAndBind()
                }
                result.success(true)
            }

            "updateWellBeingSettings" -> {
                // NOTE: Only updating shared prefs because accessibility service have onSharedPrefsChange listener registered which will eventually reload needed data
                SharedPrefsHelper.getSetWellBeingSettings(
                    context,
                    call.arguments() ?: ""
                )
                result.success(true)
            }

            "updateBedtimeSchedule" -> {
                val jsonBedtimeSettings = call.arguments() ?: ""
                val bedtimeSettings = BedtimeSchedule.fromJson(jsonBedtimeSettings)
                if (bedtimeSettings.isScheduleOn) {
                    scheduleBedtimeRoutineTasks(context, jsonBedtimeSettings)
                } else {
                    cancelBedtimeRoutineTasks(context)
                    if (bedtimeSettings.shouldStartDnd) {
                        NotificationHelper.toggleDnd(context, DndWakeLock.BEDTIME_MODE, false)
                    }
                }
                result.success(true)
            }

            "activeEmergencyPause" -> {
                if (!Utils.isServiceRunning(context, EmergencyPauseService::class.java)
                    && Utils.isServiceRunning(context, MindfulTrackerService::class.java)
                ) {
                    context.startService(
                        Intent(context, EmergencyPauseService::class.java).setAction(
                            ServiceBinder.ACTION_START_MINDFUL_SERVICE
                        )
                    )
                    result.success(true)
                } else {
                    result.success(false)
                }
            }

            "updateFocusSession" -> {
                val focusSession = FocusSession.fromJson(call.arguments() ?: "")
                if (focusServiceConn.isActive) {
                    focusServiceConn.service?.updateFocusSession(focusSession)
                } else {
                    focusServiceConn.setOnConnectedCallback { service: FocusSessionService ->
                        service.startFocusSession(
                            focusSession
                        )
                    }
                    focusServiceConn.startAndBind()
                }
                result.success(true)
            }

            "giveUpOrFinishFocusSession" -> {
                if (focusServiceConn.isActive) {
                    focusServiceConn.service?.giveUpOrStopFocusSession(call.arguments() ?: false)
                    focusServiceConn.unBindService()
                }
                result.success(true)
            }

            "updateNotificationSettings" -> {
                val settingsJson = call.arguments() ?: ""
                val settings = NotificationSettings.fromJson(settingsJson)

                /// Update service
                if (notificationServiceConn.isActive) {
                    notificationServiceConn.service?.updateNotificationSettings(settings)
                } else if (settings.batchedApps.isNotEmpty() || settings.storeNonBatchedToo) {
                    notificationServiceConn.setOnConnectedCallback { service: MindfulNotificationListenerService ->
                        service.updateNotificationSettings(settings)
                    }
                    notificationServiceConn.bindService()
                }

                /// Schedule batches
                if (settings.schedules.isNotEmpty()) {
                    scheduleNotificationBatchTask(context, settingsJson)
                } else {
                    cancelNotificationBatchTask(context)
                }

                result.success(true)
            }

            // ==============================================================================================================
            // ===================================== PERMISSIONS ============================================================
            // ==============================================================================================================

            "getAndAskAccessibilityPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskAccessibilityPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskAdminPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskAdminPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskUsageAccessPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskUsageAccessPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskIgnoreBatteryOptimizationPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskIgnoreBatteryOptimizationPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskDisplayOverlayPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskDisplayOverlayPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskExactAlarmPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskExactAlarmPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskNotificationPermission" -> {
                result.success(
                    activity?.let {
                        return@let PermissionsHelper.getAndAskNotificationPermission(
                            it,
                            call.arguments() ?: false
                        )
                    } ?: false
                )
            }

            "getAndAskDndPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskDndPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskNotificationAccessPermission" -> {
                result.success(
                    PermissionsHelper.getAndAskNotificationAccessPermission(
                        context,
                        call.arguments() ?: false
                    )
                )
            }

            "getAndAskVpnPermission" -> {
                result.success(getAndAskVpnPermission(call.arguments() ?: false))
            }

            // ==============================================================================================================
            // ====================================== UTILS =================================================================
            // ==============================================================================================================

            "disableDeviceAdmin" -> {
                if (!SharedPrefsHelper.isUninstallWindowAllowedNow(context) ||
                    SharedPrefsHelper.isInvincibleModeRestrictingNow(context)
                ) {
                    result.success(false)
                    return
                }
                NewActivitiesLaunchHelper.disableDeviceAdmin(context)
                result.success(true)
            }

            "promptForQuickTile" -> {
                NewActivitiesLaunchHelper.promptForQuickFocusTile(context, result)
            }

            "openAppWithPackage" -> {
                NewActivitiesLaunchHelper.openAppWithPackage(
                    context,
                    call.arguments() ?: ""
                )
                result.success(true)
            }

            "openAppWithNotificationThread" -> {
                val notification = Notification.fromJson(call.arguments() ?: "")
                NewActivitiesLaunchHelper.openAppWithNotificationThread(
                    context = context,
                    notification = notification,
                    pendingIntent = notificationServiceConn.service?.getPendingIntentForKey(
                        notification.key
                    ),
                )
                result.success(true)
            }

            "openAppSettingsForPackage" -> {
                NewActivitiesLaunchHelper.openSettingsForPackage(
                    context,
                    call.arguments() ?: ""
                )
                result.success(true)
            }

            "openDeviceDndSettings" -> {
                NewActivitiesLaunchHelper.openDeviceDndSettings(context)
                result.success(true)
            }

            "openAutoStartSettings" -> {
                result.success(NewActivitiesLaunchHelper.openAutoStartSettings(context))
            }

            "restartApp" -> {
                activity?.let {
                    NewActivitiesLaunchHelper.restartMindful(it)
                }
                result.success(true)
            }

            "launchUrl" -> {
                NewActivitiesLaunchHelper.launchUrl(context, call.arguments() ?: "")
                result.success(true)
            }

            "parseHostFromUrl" -> {
                result.success(Utils.parseHostNameFromUrl(call.arguments() ?: "") ?: "")
            }

            // ==============================================================================================================
            // ============================== STUDY FEATURES (PRO) ==========================================================
            // ==============================================================================================================

            "getEmergencyPassesLeft" -> {
                result.success(
                    SharedPrefsHelper.getEmergencyPassesLeft(context, DateTimeUtils.todayDateKey())
                )
            }

            "isClockSkewDetected" -> {
                result.success(SharedPrefsHelper.isTimeTampered(context))
            }

            "isAutoTimeEnabled" -> {
                result.success(SharedPrefsHelper.isAutoTimeEnabled(context))
            }

            "isInvincibleModeRestrictingNow" -> {
                result.success(SharedPrefsHelper.isInvincibleModeRestrictingNow(context))
            }

            "isUninstallWindowAllowedNow" -> {
                result.success(SharedPrefsHelper.isUninstallWindowAllowedNow(context))
            }

            "updateUninstallWindowTod" -> {
                val tod = call.arguments<Int>() ?: 0
                SharedPrefsHelper.setUninstallWindowTod(context, tod)
                result.success(true)
            }

            "getStudyConfigJson" -> {
                result.success(SharedPrefsHelper.getSetStudyConfigJson(context, null))
            }

            "updateStudyConfigJson" -> {
                val json = call.arguments<String>() ?: "{}"
                val prev = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val cfg = StudyConfig.fromJson(json)
                if (SharedPrefsHelper.isInvincibleModeRestrictingNow(context)) {
                    val isWeakening =
                        (prev.youtubeStudyEnabled && !cfg.youtubeStudyEnabled) ||
                        (prev.chromeStudyAllowlistEnabled && !cfg.chromeStudyAllowlistEnabled) ||
                        (prev.chromeBlockUnreadableUrl && !cfg.chromeBlockUnreadableUrl) ||
                        (prev.instagramDirectOnlyEnabled && !cfg.instagramDirectOnlyEnabled) ||
                        (prev.scheduledChatEnabled && !cfg.scheduledChatEnabled) ||
                        (prev.morningPlannerEnabled && !cfg.morningPlannerEnabled) ||
                        (prev.morningAnkiMandatory && !cfg.morningAnkiMandatory)
                    if (isWeakening) {
                        result.success(false)
                        return
                    }
                }
                SharedPrefsHelper.getSetStudyConfigJson(context, json)
                scheduleMorningPlannerIfEnabled(context)
                if (trackerServiceConn.isActive) {
                    trackerServiceConn.service?.getRestrictionManager?.refreshStudyConfig()
                } else if (cfg.scheduledChatEnabled || cfg.morningAnkiMandatory) {
                    trackerServiceConn.setOnConnectedCallback { service ->
                        service.getRestrictionManager.refreshStudyConfig()
                    }
                    trackerServiceConn.startAndBind()
                }
                result.success(true)
            }

            "getPomodoroStateJson" -> {
                result.success(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
            }

            "savePomodoroStateJson" -> {
                SharedPrefsHelper.getSetPomodoroStateJson(context, call.arguments<String>() ?: "{}")
                result.success(true)
            }

            "setPomodoroBreak" -> {
                val onBreak = call.arguments<Boolean>() ?: false
                focusServiceConn.service?.setPomodoroBreak(onBreak)
                result.success(true)
            }

            "startOfflineLearningLockout" -> {
                val durationMinutes = call.argument<Int>("durationMinutes") ?: 30
                val allowlist = JsonUtils.parseStringSet(
                    call.argument<String>("allowlistJson") ?: "[]"
                )
                val durationMs = durationMinutes.coerceAtLeast(1) * 60_000L
                val endWall = System.currentTimeMillis() + durationMs
                val endElapsed = SystemClock.elapsedRealtime() + durationMs
                SharedPrefsHelper.setOfflineLearningLockout(context, endWall, endElapsed, allowlist)
                // Auto-enable DND during Offline Learning to block distracting notifications
                val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                if (cfg.offlineLearningAutoDnd) {
                    NotificationHelper.toggleDnd(context, DndWakeLock.FOCUS_MODE, true)
                }
                if (trackerServiceConn.isActive) {
                    trackerServiceConn.service?.getRestrictionManager?.refreshStudyConfig()
                    trackerServiceConn.service?.getLaunchTrackingManager?.reInvokeLastLaunchEvent()
                } else {
                    trackerServiceConn.setOnConnectedCallback { service ->
                        service.getRestrictionManager.refreshStudyConfig()
                    }
                    trackerServiceConn.startAndBind()
                }
                result.success(mapOf("endWallMs" to endWall, "endElapsedMs" to endElapsed))
            }

            "stopOfflineLearningLockout" -> {
                if (SharedPrefsHelper.isInvincibleModeRestrictingNow(context)) {
                    result.success(false)
                    return
                }
                SharedPrefsHelper.clearOfflineLearningLockout(context)
                NotificationHelper.toggleDnd(context, DndWakeLock.FOCUS_MODE, false)
                trackerServiceConn.service?.let { tracker ->
                    tracker.getRestrictionManager.refreshStudyConfig()
                    tracker.getLaunchTrackingManager.reInvokeLastLaunchEvent()
                }
                result.success(true)
            }

            "getOfflineLearningStatus" -> {
                val endElapsed = SharedPrefsHelper.getOfflineLearningEndElapsedMs(context)
                val endWall = SharedPrefsHelper.getOfflineLearningEndWallMs(context)
                val remainingMs = when {
                    endElapsed > 0L -> (endElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    endWall > 0L -> (endWall - System.currentTimeMillis()).coerceAtLeast(0L)
                    else -> 0L
                }
                if (remainingMs == 0L && (endElapsed > 0L || endWall > 0L)) {
                    SharedPrefsHelper.clearOfflineLearningLockout(context)
                }
                result.success(
                    mapOf(
                        "isActive" to (remainingMs > 0L),
                        "remainingSeconds" to (remainingMs / 1000L).toInt(),
                        "allowlist" to SharedPrefsHelper.getOfflineLearningAllowlist(context).toList(),
                    )
                )
            }

            "getAnkiStatus" -> {
                result.success(AnkiHelper.getStatus(context).toMap())
            }

            "getAnkiDueCount" -> {
                val deckId = (call.argument<Number>("deckId"))?.toLong() ?: -1L
                val deckName = call.argument<String>("deckName") ?: ""
                val due = AnkiHelper.getDueCountForDeck(context, deckId, deckName)
                SharedPrefsHelper.getSetAnkiLastDueCount(context, due)
                if (due == 0) {
                    SharedPrefsHelper.getSetAnkiUnlockedDateKey(
                        context,
                        DateTimeUtils.todayDateKey()
                    )
                    SharedPrefsHelper.setMorningAnkiLockActive(context, false)
                    trackerServiceConn.service?.getRestrictionManager?.refreshStudyConfig()
                }
                result.success(due)
            }

            "openAnkiDeck" -> {
                val deckId = (call.arguments<Number>())?.toLong() ?: -1L
                result.success(AnkiHelper.openAnkiDeck(context, deckId))
            }

            "requestAnkiPermission" -> {
                result.success(activity?.let { AnkiHelper.requestAnkiPermission(it) } ?: false)
            }

            "getStudyVariantStatuses" -> {
                result.success(
                    HashMap(com.mindful.android.services.accessibility.StudyContentManager.variantSupportStatus)
                )
            }

            "setMorningAnkiLockActive" -> {
                val active = call.arguments<Boolean>() ?: false
                if (!active && SharedPrefsHelper.isInvincibleModeRestrictingNow(context)) {
                    result.success(false)
                    return
                }
                SharedPrefsHelper.setMorningAnkiLockActive(context, active)
                if (active) {
                    if (trackerServiceConn.isActive) {
                        trackerServiceConn.service?.getRestrictionManager?.refreshStudyConfig()
                    } else {
                        trackerServiceConn.setOnConnectedCallback { service ->
                            service.getRestrictionManager.refreshStudyConfig()
                        }
                        trackerServiceConn.startAndBind()
                    }
                } else {
                    trackerServiceConn.service?.getRestrictionManager?.refreshStudyConfig()
                }
                result.success(true)
            }

            "updateInvincibleModeState" -> {
                val isOn = call.argument<Boolean>("isOn") ?: false
                val windowStartTod = call.argument<Int>("windowStartTod") ?: 0
                SharedPrefsHelper.setInvincibleMode(context, isOn, windowStartTod)
                result.success(true)
            }

            "isMorningAnkiLockActive" -> {
                result.success(SharedPrefsHelper.isMorningAnkiLockActive(context))
            }

            "getDailyTodosJson" -> {
                result.success(SharedPrefsHelper.getSetDailyTodosJson(context, null))
            }

            "saveDailyTodosJson" -> {
                SharedPrefsHelper.getSetDailyTodosJson(context, call.arguments<String>() ?: "[]")
                DailyTodoWidgetProvider.refreshAll(context)
                result.success(true)
            }

            else -> result.notImplemented()
        }
    }


    /**
     * Updates app and group restrictions in the tracker service.
     * If the service is connected, sends updates directly; otherwise,
     * sets a callback to update once the connection is established and starts the service.
     *
     * @param appRestrictions   a map of app package names to their respective restrictions,
     * or null if only group restrictions are being updated.
     * @param restrictionGroups a map of restriction group IDs to their respective restrictions,
     * or null if only app-specific restrictions are being updated.
     */
    private fun updateTrackerServiceRestrictions(
        appRestrictions: HashMap<String, AppRestriction>?,
        restrictionGroups: HashMap<Int, RestrictionGroup>?,
    ) {
        if (trackerServiceConn.isActive) {
            trackerServiceConn.service?.getRestrictionManager?.updateRestrictions(
                appRestrictions,
                restrictionGroups
            )
        } else if (appRestrictions?.isNotEmpty() == true || restrictionGroups?.isNotEmpty() == true) {
            trackerServiceConn.setOnConnectedCallback { service ->
                service.getRestrictionManager.updateRestrictions(
                    appRestrictions,
                    restrictionGroups
                )
            }
            trackerServiceConn.startAndBind()
        }
    }

    /**
     * Checks if the Create VPN permission is granted and optionally asks for it if not granted.
     *
     * @param askPermissionToo Whether to prompt the user to enable Create VPN permission if not granted.
     * @return True if Create VPN permission is granted, false otherwise.
     */
    private fun getAndAskVpnPermission(askPermissionToo: Boolean): Boolean {
        val intent = VpnService.prepare(context)
        if (askPermissionToo && intent != null) {
            vpnPermLauncher?.launch(intent)
        }
        return intent == null
    }

}