package com.mindful.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.VpnService
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import androidx.activity.result.ActivityResultLauncher
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.cancelBedtimeRoutineTasks
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.cancelNotificationBatchTask
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.scheduleBedtimeRoutineTasks
import com.mindful.android.helpers.AlarmTasksSchedulingHelper.scheduleFixedStudySchedules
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
import com.mindful.android.models.PomodoroState
import com.mindful.android.models.RestrictionGroup
import com.mindful.android.models.StudyConfig
import com.mindful.android.receivers.alarm.OfflineLearningExpiryReceiver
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
import com.mindful.android.helpers.device.GoogleCalendarHelper
import java.util.Locale
import java.util.concurrent.Executors

class FgMethodCallHandler(
    private val context: Context,
    private val activity: Activity? = null,
    private val vpnPermLauncher: ActivityResultLauncher<Intent>? = null,
) : MethodCallHandler {
    private val ankiWorker = Executors.newSingleThreadExecutor()
    private val calendarWorker = Executors.newSingleThreadExecutor()
    private var pendingAnkiPermission: MethodChannel.Result? = null
    private var pendingCalendarPermission: MethodChannel.Result? = null
    private val youtubeWorker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var disposed = false
    private var ankiGateGeneration = 0L

    private fun queryCalendar(result: MethodChannel.Result, query: (Context) -> Any?) {
        if (disposed) {
            result.success(null)
            return
        }
        val app = context.applicationContext
        calendarWorker.execute {
            val value = runCatching { query(app) }
                .onFailure { android.util.Log.w("Mindful.Calendar", "Provider unavailable", it) }
                .getOrNull()
            mainHandler.post { if (!disposed) result.success(value) }
        }
    }

    fun onAnkiPermissionResult() {
        val result = pendingAnkiPermission ?: return
        pendingAnkiPermission = null
        // This channel reports whether Android opened the request. Flutter
        // reads the actual grant and deck status after this callback.
        result.success(true)
    }

    fun onCalendarPermissionResult() {
        val result = pendingCalendarPermission ?: return
        pendingCalendarPermission = null
        result.success(GoogleCalendarHelper.hasPermission(context))
    }

    private fun <T> queryAnki(result: MethodChannel.Result, query: () -> T, deliver: (T) -> Unit) {
        if (disposed) {
            result.error("ANKI_UNAVAILABLE", "Mindful activity is no longer active", null)
            return
        }
        ankiWorker.execute {
            val value = runCatching(query)
            mainHandler.post {
                if (disposed) return@post
                value.fold(deliver) { error -> result.error("ANKI_UNAVAILABLE", error.message, null) }
            }
        }
    }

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
    private var latestAppRestrictions: HashMap<String, AppRestriction>? = null
    private var latestRestrictionGroups: HashMap<Int, RestrictionGroup>? = null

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
        // Study refreshes must not replace a pending app/group update during binding.
        trackerServiceConn.setOnConnectedCallback { service ->
            if (latestAppRestrictions != null || latestRestrictionGroups != null) {
                service.refreshStudyConfig(checkIdle = false)
                service.updateRestrictions(latestAppRestrictions, latestRestrictionGroups)
            } else {
                service.refreshStudyConfig()
            }
        }
        trackerServiceConn.bindService()
        vpnServiceConn.bindService()
        notificationServiceConn.bindService()
        focusServiceConn.bindService()
    }


    fun dispose() {
        disposed = true
        pendingAnkiPermission?.success(false)
        pendingAnkiPermission = null
        pendingCalendarPermission?.success(false)
        pendingCalendarPermission = null
        calendarWorker.shutdownNow()
        ankiWorker.shutdownNow()
        youtubeWorker.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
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
                if (SharedPrefsHelper.isInvincibleModeRestrictingNow(context) ||
                    SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L ||
                    SharedPrefsHelper.isMorningAnkiLockActive(context) ||
                    SharedPrefsHelper.getEmergencyPassesLeft(context, DateTimeUtils.todayDateKey()) <= 0
                ) {
                    result.success(false)
                    return
                }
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
                if (!focusServiceConn.isActive &&
                    SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L
                ) {
                    result.success(false)
                    return
                }
                if (focusServiceConn.isActive) {
                    result.success(focusServiceConn.service?.updateFocusSession(focusSession) == true)
                    return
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
                val successful = call.argument<Boolean>("successful") ?: false
                val requestedSession = FocusSession(
                    startTimeMsEpoch = call.argument<Number>("start")?.toLong() ?: 0L,
                    durationSecs = call.argument<Number>("duration")?.toInt() ?: 0,
                )
                val pomodoro = PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
                val effective = pomodoro?.reconcile(System.currentTimeMillis())
                val studyCfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val activeMandatory = studyCfg.activeStudyScheduleAt(System.currentTimeMillis())
                val sameSession = !SharedPrefsHelper.isFocusSessionActive(context) ||
                    (SharedPrefsHelper.getFocusSessionStartWallMs(context) == requestedSession.startTimeMsEpoch &&
                        SharedPrefsHelper.getFocusSessionDurationSecs(context) == requestedSession.durationSecs)
                val finite = requestedSession.durationSecs > 0
                val completed = successful && finite && !requestedSession.canResumeAt(System.currentTimeMillis())
                val stopRestricted = activeMandatory != null ||
                    (SharedPrefsHelper.isInvincibleModeRestrictingNow(context) &&
                        (finite || effective?.isRunning == true))
                if (!sameSession || requestedSession.startTimeMsEpoch <= 0L ||
                    (successful && finite && !completed) || (stopRestricted && !completed)
                ) {
                    result.success(false)
                    return
                }
                val linkedSession = runCatching {
                    FocusSession.fromJson(SharedPrefsHelper.getSetPomodoroFocusSessionJson(context))
                }.getOrNull()
                // A stop may arrive before the service has finished binding.
                if (effective != null && effective.matchesFocusSession(linkedSession ?: requestedSession)) {
                    // A Focus-screen stop must not leave an orphaned Study Hub timer.
                    val finished = if (effective.isRunning) effective.copy(phase = "idle", phaseEndEpochMs = 0L) else effective
                    SharedPrefsHelper.getSetPomodoroStateJson(context, finished.toJson())
                }
                val service = focusServiceConn.service
                if (service != null) service.giveUpOrStopFocusSession(successful)
                else {
                    context.stopService(Intent(context, FocusSessionService::class.java))
                    // A killed service cannot run onDestroy to release its focus claim.
                    FocusSessionService.clearSavedSession(context)
                    trackerServiceConn.service?.let { tracker ->
                        tracker.getRestrictionManager.updateFocusedApps(null)
                        tracker.getLaunchTrackingManager.reInvokeLastLaunchEvent()
                    }
                }
                // Cancel a pending bind too, otherwise a stopped session may start afterwards.
                focusServiceConn.unBindService()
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
                val ask = call.arguments<Boolean>() ?: false
                if (ask && !SharedPrefsHelper.isAutoTimeEnabled(context)) {
                    result.success(PermissionsHelper.getAndAskAdminPermission(context, false))
                    return
                }
                result.success(
                    PermissionsHelper.getAndAskAdminPermission(
                        context,
                        ask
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

            "getParentalPolicyState" -> {
                result.success(mapOf(
                    "isOn" to SharedPrefsHelper.isInvincibleModeOn(context).takeIf {
                        SharedPrefsHelper.hasStoredInvincibleMode(context)
                    },
                    "invincibleWindowTod" to SharedPrefsHelper.getInvincibleWindowTod(context).takeIf {
                        SharedPrefsHelper.hasStoredInvincibleMode(context)
                    },
                    "uninstallWindowTod" to SharedPrefsHelper.getUninstallWindowTod(context).takeIf {
                        SharedPrefsHelper.hasStoredUninstallWindow(context)
                    },
                ))
            }

            "updateUninstallWindowTod" -> {
                val tod = call.arguments<Int>()
                val changing = SharedPrefsHelper.hasStoredUninstallWindow(context) &&
                    tod != SharedPrefsHelper.getUninstallWindowTod(context)
                if (tod == null || tod !in 0..1439 || (changing &&
                        (SharedPrefsHelper.isTimeTampered(context) ||
                            SharedPrefsHelper.isInvincibleModeRestrictingNow(context) ||
                            (PermissionsHelper.getAndAskAdminPermission(context, false) &&
                                !SharedPrefsHelper.isUninstallWindowAllowedNow(context))))) {
                    result.success(false)
                    return
                }
                SharedPrefsHelper.setUninstallWindowTod(context, tod)
                result.success(true)
            }

            "getStudyConfigJson" -> {
                result.success(SharedPrefsHelper.getSetStudyConfigJson(context, null))
            }

            "updateStudyConfigJson" -> {
                val json = call.arguments<String>()
                if (json == null || runCatching { org.json.JSONObject(json) }.isFailure) {
                    result.success(false)
                    return
                }
                val prev = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val cfg = StudyConfig.fromJson(json)
                if (SharedPrefsHelper.isInvincibleModeRestrictingNow(context) && cfg.weakens(prev)) {
                    result.success(false)
                    return
                }
                SharedPrefsHelper.getSetStudyConfigJson(context, json)
                if (!cfg.youtubeStudyEnabled || !cfg.canUseYoutubeStudyShortcut) {
                    SharedPrefsHelper.getSetYoutubeStudyBypassDateKey(context, "")
                }
                if (cfg.topThreeTodosOnly != prev.topThreeTodosOnly) {
                    DailyTodoWidgetProvider.refreshAll(context)
                }
                if (SharedPrefsHelper.getOfflineLearningRemainingMs(context) <= 0L) {
                    SharedPrefsHelper.setOfflineLearningAllowlist(context, cfg.offlineLearningAllowlist)
                }
                if (!cfg.morningPlannerEnabled || !cfg.morningAnkiMandatory) {
                    SharedPrefsHelper.setMorningAnkiLockActive(context, false)
                }
                if (SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L &&
                    cfg.offlineLearningAutoDnd != prev.offlineLearningAutoDnd
                ) {
                    NotificationHelper.toggleDnd(context, DndWakeLock.OFFLINE_LEARNING, cfg.offlineLearningAutoDnd)
                }
                scheduleMorningPlannerIfEnabled(context)
                scheduleFixedStudySchedules(context)
                if (cfg.needsChatTracking || cfg.morningAnkiMandatory) {
                    trackerServiceConn.startAndBind()
                } else {
                    trackerServiceConn.service?.refreshStudyConfig()
                }
                result.success(true)
            }

            "getPomodoroStateJson" -> {
                result.success(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
            }

            "savePomodoroStateJson" -> {
                val json = call.arguments<String>() ?: ""
                val previous = PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
                val next = PomodoroState.fromJson(json)
                val effective = previous?.reconcile(System.currentTimeMillis())
                val arbitraryTransition = previous?.isRunning == true && next != previous && next != effective
                val starting = next?.isRunning == true && previous?.isRunning != true
                val incompatibleSession = starting && (SharedPrefsHelper.isFocusSessionActive(context) ||
                    SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L)
                val protectedStop = arbitraryTransition && (SharedPrefsHelper.isInvincibleModeRestrictingNow(context) ||
                    StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                        .activeStudyScheduleAt(System.currentTimeMillis()) != null)
                if (next == null || incompatibleSession || protectedStop ||
                    (arbitraryTransition && next.phase != "idle") ||
                    (previous != null && previous.phase == "idle" && previous.cycleStartEpochMs > 0L &&
                        next.isRunning && next.cycleStartEpochMs <= previous.cycleStartEpochMs)) {
                    result.success(false)
                    return
                }
                SharedPrefsHelper.getSetPomodoroStateJson(context, json)
                result.success(true)
            }

            "setPomodoroBreak" -> {
                val onBreak = call.arguments<Boolean>() ?: false
                val current = PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
                    ?.reconcile(System.currentTimeMillis())
                if (onBreak && current?.phase != "breakTime") {
                    result.success(false)
                    return
                }
                focusServiceConn.service?.setPomodoroBreak(onBreak)
                result.success(true)
            }

            "startOfflineLearningLockout" -> {
                // Enforce mutual exclusivity: do not start Offline Mode while online Focus/Pomodoro is active
                if (SharedPrefsHelper.isFocusSessionActive(context)) {
                    result.success(mapOf("error" to "FOCUS_ACTIVE"))
                    return
                }
                // An active lockout cannot be replaced with a shorter duration or wider allowlist.
                if (SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L) {
                    result.success(mapOf(
                        "endWallMs" to SharedPrefsHelper.getOfflineLearningEndWallMs(context),
                        "endElapsedMs" to SharedPrefsHelper.getOfflineLearningEndElapsedMs(context),
                    ))
                    return
                }
                val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val nowMs = System.currentTimeMillis()
                val scheduleStart = call.argument<Number>("scheduleStartMs")?.toLong()
                val scheduled = scheduleStart?.let { cfg.promptOccurrence(nowMs) }
                if (scheduleStart != null && (scheduled == null || scheduled.startMs != scheduleStart ||
                        scheduled.window.id != call.argument<String>("scheduleId") || scheduled.endMs <= nowMs)
                ) {
                    result.success(mapOf("error" to "SCHEDULE_CHANGED"))
                    return
                }
                val allowlist = scheduled?.let { cfg.offlineLearningAllowlist }
                    ?: JsonUtils.parseStringSet(call.argument<String>("allowlistJson") ?: "[]")
                if (SharedPrefsHelper.isInvincibleModeRestrictingNow(context) &&
                    !cfg.offlineLearningAllowlist.containsAll(allowlist)
                ) {
                    result.success(mapOf("error" to "INVINCIBLE"))
                    return
                }
                val chosenSubject = if (scheduled != null) cfg.activeSubjectTag else
                    call.argument<String>("subject")?.trim()?.takeIf { it.isNotEmpty() } ?: cfg.activeSubjectTag
                val requestedMinutes = (call.argument<Int>("durationMinutes") ?: 30).coerceIn(1, 720)
                val endWall = scheduled?.endMs ?: (nowMs + requestedMinutes * 60_000L)
                val durationMs = endWall - nowMs
                val endElapsed = SystemClock.elapsedRealtime() + durationMs
                SharedPrefsHelper.clearOfflineEmergencyPause(context)
                SharedPrefsHelper.setOfflineLearningLockout(
                    context = context,
                    endWallMs = endWall,
                    endElapsedMs = endElapsed,
                    allowlist = allowlist - AppConstants.PLAY_STORE_PACKAGE,
                    durationMinutes = ((durationMs + 59_999L) / 60_000L).toInt(),
                    subject = chosenSubject,
                )
                // Auto-enable DND during Offline Learning to block distracting notifications
                if (cfg.offlineLearningAutoDnd) {
                    NotificationHelper.toggleDnd(context, DndWakeLock.OFFLINE_LEARNING, true)
                }
                OfflineLearningExpiryReceiver.schedule(context)
                trackerServiceConn.startAndBind()
                val launcherIntent = BlackoutLauncherActivity.createIntent(
                    context,
                    BlackoutLauncherActivity.MODE_OFFLINE
                )
                val target = activity
                if (target != null) {
                    runCatching { target.startActivity(launcherIntent) }
                        .onFailure { AppUtils.launchActivitySafely(context, launcherIntent) }
                } else {
                    AppUtils.launchActivitySafely(context, launcherIntent)
                }
                result.success(mapOf("endWallMs" to endWall, "endElapsedMs" to endElapsed))
            }

            "stopOfflineLearningLockout" -> {
                val studyCfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val activeMandatory = studyCfg.activeStudyScheduleAt(System.currentTimeMillis())
                if (activeMandatory != null || SharedPrefsHelper.isInvincibleModeRestrictingNow(context)) {
                    result.success(false)
                    return
                }
                OfflineLearningExpiryReceiver.finish(context)
                trackerServiceConn.service?.refreshStudyConfig()
                result.success(true)
            }

            "getOfflineLearningStatus" -> {
                val endElapsed = SharedPrefsHelper.getOfflineLearningEndElapsedMs(context)
                val endWall = SharedPrefsHelper.getOfflineLearningEndWallMs(context)
                val remainingMs = SharedPrefsHelper.getOfflineLearningRemainingMs(context)
                if (remainingMs == 0L && (endElapsed > 0L || endWall > 0L)) {
                    OfflineLearningExpiryReceiver.finish(context)
                    trackerServiceConn.service?.refreshStudyConfig()
                }
                result.success(
                    mapOf(
                        "isActive" to (remainingMs > 0L),
                        "remainingSeconds" to ((remainingMs + 999L) / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        "allowlist" to SharedPrefsHelper.getOfflineLearningAllowlist(context).toList(),
                    )
                )
            }

            "getAnkiStatus" -> {
                queryAnki(result, { AnkiHelper.getStatus(context.applicationContext).toMap() }) {
                    result.success(it)
                }
            }

            "getAnkiDueCount" -> {
                val deckId = (call.argument<Number>("deckId"))?.toLong() ?: -1L
                val deckName = call.argument<String>("deckName") ?: ""
                val configJson = SharedPrefsHelper.getSetStudyConfigJson(context, null)
                val generation = SharedPrefsHelper.getMorningAnkiLockGeneration(context)
                val cfg = StudyConfig.fromJson(configJson)
                queryAnki(result, { AnkiHelper.getDueCountForDeck(context.applicationContext, deckId, deckName) }) { due ->
                    val isConfiguredDeck = if (cfg.morningAnkiDeckId > 0) deckId == cfg.morningAnkiDeckId
                        else deckId <= 0 && cfg.morningAnkiDeckName.isNotBlank() && deckName.equals(cfg.morningAnkiDeckName, true)
                    if (isConfiguredDeck && SharedPrefsHelper.applyMorningAnkiDueCount(
                            context, generation, configJson, due, DateTimeUtils.todayDateKey()
                        )) {
                        trackerServiceConn.service?.refreshStudyConfig()
                    }
                    result.success(due)
                }
            }

            "openAnkiDeck" -> {
                val deckId = (call.arguments<Number>())?.toLong() ?: -1L
                result.success(AnkiHelper.openAnkiDeck(context, deckId))
            }

            "requestAnkiPermission" -> {
                if (disposed || activity == null || pendingAnkiPermission != null ||
                    pendingCalendarPermission != null
                ) {
                    result.success(false)
                    return
                }
                pendingAnkiPermission = result
                val launch = AnkiHelper.requestAnkiPermission(activity)
                if (launch != AnkiHelper.PermissionLaunch.DIALOG && pendingAnkiPermission != null) {
                    pendingAnkiPermission = null
                    result.success(launch != AnkiHelper.PermissionLaunch.FAILED)
                }
            }

            "getStudyVariantStatuses" -> {
                // Instagram Edits is not a Direct-message client.
                val statuses = HashMap(com.mindful.android.services.accessibility.StudyContentManager.variantSupportStatus)
                if (runCatching { context.packageManager.getPackageInfo(AppConstants.INSTAGRAM_BASEL_PACKAGE, 0) }.isSuccess) {
                    statuses[AppConstants.INSTAGRAM_BASEL_PACKAGE] = "unsupported_variant"
                }
                result.success(
                    statuses
                )
            }

            "setMorningAnkiLockActive" -> {
                val active = call.arguments<Boolean>() ?: false
                if (!active && SharedPrefsHelper.isInvincibleModeRestrictingNow(context)) {
                    result.success(false)
                    return
                }
                val generation = ++ankiGateGeneration
                if (active) {
                    val configJson = SharedPrefsHelper.getSetStudyConfigJson(context, null)
                    val nativeGeneration = SharedPrefsHelper.getMorningAnkiLockGeneration(context)
                    val cfg = StudyConfig.fromJson(configJson)
                    if (!cfg.morningPlannerEnabled || !cfg.morningAnkiMandatory) {
                        result.success(false)
                        return
                    }
                    queryAnki(result, { AnkiHelper.getDueCountForDeck(context.applicationContext, cfg.morningAnkiDeckId, cfg.morningAnkiDeckName) }) { due ->
                        // A pending provider result must not lock a different or disabled deck.
                        if (generation != ankiGateGeneration || due <= 0 ||
                            !SharedPrefsHelper.applyScheduledMorningAnkiDueCount(
                                context, nativeGeneration, configJson, due, DateTimeUtils.todayDateKey()
                            )) {
                            result.success(false)
                        } else {
                            trackerServiceConn.startAndBind()
                            result.success(true)
                        }
                    }
                } else {
                    SharedPrefsHelper.setMorningAnkiLockActive(context, false)
                    trackerServiceConn.service?.refreshStudyConfig()
                    result.success(true)
                }
            }

            "updateInvincibleModeState" -> {
                val isOn = call.argument<Boolean>("isOn")
                val windowStartTod = call.argument<Int>("windowStartTod")
                val stored = SharedPrefsHelper.hasStoredInvincibleMode(context)
                if (isOn == null || windowStartTod == null || windowStartTod !in 0..1439 ||
                    (SharedPrefsHelper.isInvincibleModeOn(context) && !isOn) ||
                    (stored && SharedPrefsHelper.isTimeTampered(context) &&
                        (isOn != SharedPrefsHelper.isInvincibleModeOn(context) ||
                            windowStartTod != SharedPrefsHelper.getInvincibleWindowTod(context))) ||
                    (SharedPrefsHelper.isInvincibleModeRestrictingNow(context) &&
                        (!isOn || windowStartTod != SharedPrefsHelper.getInvincibleWindowTod(context)))
                ) {
                    result.success(false)
                    return
                }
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
                val json = call.arguments<String>()
                if (json == null || runCatching { org.json.JSONArray(json) }.isFailure) {
                    result.success(false)
                    return
                }
                SharedPrefsHelper.getSetDailyTodosJson(context, json)
                DailyTodoWidgetProvider.refreshAll(context)
                result.success(true)
            }

            "getStudyProgressJson" -> {
                result.success(SharedPrefsHelper.getSetStudyProgressJson(context, null))
            }

            "saveStudyProgressJson" -> {
                val json = call.argument<String>("json")
                val expected = call.argument<String>("expected")
                if (json == null || expected == null || runCatching { org.json.JSONObject(json) }.isFailure) {
                    result.success(false)
                    return
                }
                // Native focus logging and the floating notes tool use this same monitor.
                synchronized(SharedPrefsHelper) {
                    if (SharedPrefsHelper.getSetStudyProgressJson(context, null) != expected) {
                        result.success(false)
                        return
                    }
                    SharedPrefsHelper.getSetStudyProgressJson(context, json)
                }
                DailyTodoWidgetProvider.refreshAll(context)
                result.success(true)
            }

            "openBlackoutLauncher" -> {
                val mode = call.argument<String>("mode") ?: BlackoutLauncherActivity.MODE_OFFLINE
                val requestPin = call.argument<Boolean>("requestPin") ?: false
                val intent = BlackoutLauncherActivity.createIntent(context, mode, requestPin)
                val target = activity
                if (target != null) {
                    runCatching {
                        target.startActivity(intent)
                        result.success(true)
                    }.getOrElse {
                        result.success(AppUtils.launchActivitySafely(context, intent))
                    }
                } else {
                    result.success(AppUtils.launchActivitySafely(context, intent))
                }
            }

            "isDeviceOwnerApp" -> {
                val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as android.app.admin.DevicePolicyManager
                result.success(dpm.isDeviceOwnerApp(context.packageName))
            }

            "searchYoutubeChannels" -> {
                val query = call.argument<String>("query")?.trim().orEmpty()
                if (query.length < 2) {
                    result.success(emptyList<Map<String, Any>>())
                    return
                }
                if (disposed) {
                    result.success(emptyList<Map<String, Any>>())
                    return
                }
                youtubeWorker.execute {
                    val items = runCatching {
                        com.mindful.android.services.accessibility.YoutubeChannelEngine
                            .searchChannels(query)
                            .map { it.toMap() }
                    }.getOrDefault(emptyList())
                    mainHandler.post {
                        if (!disposed) result.success(items)
                    }
                }
            }

            "getYoutubeEngineStatus" -> {
                val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val hasNotifAccess = PermissionsHelper.getAndAskNotificationAccessPermission(context, false)
                com.mindful.android.services.accessibility.YoutubeChannelEngine.mediaSessionReady =
                    hasNotifAccess
                result.success(
                    com.mindful.android.services.accessibility.YoutubeChannelEngine.getStatusMap(cfg)
                )
            }

            "getActiveMandatoryStudySchedule" -> {
                val nowMs = System.currentTimeMillis()
                val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null))
                val occurrence = cfg.promptOccurrence(nowMs)
                if (occurrence == null || occurrence.endMs <= nowMs) {
                    result.success(mapOf("isActive" to false, "isUpcoming" to false))
                    return
                }
                val window = occurrence.window
                val active = nowMs >= occurrence.startMs
                result.success(
                    mapOf(
                        "isActive" to active,
                        "isUpcoming" to !active,
                        "id" to window.id,
                        "label" to window.label,
                        "mode" to window.mode,
                        "usePomodoro" to window.usePomodoro,
                        "startTod" to window.startTod,
                        "endTod" to window.endTod,
                        "startEpochMs" to occurrence.startMs,
                        "endEpochMs" to occurrence.endMs,
                        "fallbackEpochMs" to occurrence.fallbackMs,
                        "remainingSeconds" to (occurrence.endMs - nowMs + 999L) / 1000L,
                    )
                )
            }

            "getCalendarStatus" -> queryCalendar(result, GoogleCalendarHelper::getStatusMap)

            "requestCalendarPermission" -> {
                when {
                    GoogleCalendarHelper.hasPermission(context) -> result.success(true)
                    disposed || activity == null || pendingCalendarPermission != null ||
                        pendingAnkiPermission != null -> result.success(false)
                    else -> {
                        pendingCalendarPermission = result
                        if (!GoogleCalendarHelper.requestPermission(activity)) {
                            onCalendarPermissionResult()
                        }
                    }
                }
            }

            "upsertCalendarEvent" -> {
                val eventId = call.argument<Number>("eventId")?.toLong()
                val title = call.argument<String>("title")?.trim().orEmpty()
                val startMs = call.argument<Number>("startMs")?.toLong() ?: 0L
                val durationMinutes = call.argument<Number>("durationMinutes")?.toInt() ?: 30
                queryCalendar(result) { app ->
                    GoogleCalendarHelper.upsertEvent(app, eventId, title, startMs, durationMinutes)
                }
            }

            "deleteCalendarEvent" -> {
                val eventId = call.argument<Number>("eventId")?.toLong() ?: -1L
                queryCalendar(result) { app -> GoogleCalendarHelper.deleteEvent(app, eventId) }
            }

            "getUpcomingCalendarEvents" -> {
                val daysAhead = call.argument<Number>("daysAhead")?.toInt() ?: 7
                queryCalendar(result) { app -> GoogleCalendarHelper.getUpcomingEvents(app, daysAhead) }
            }

            "openInGoogleCalendar" -> {
                val eventId = call.argument<Number>("eventId")?.toLong()
                val title = call.argument<String>("title")?.trim().orEmpty()
                val startMs = call.argument<Number>("startMs")?.toLong() ?: 0L
                val durationMinutes = call.argument<Number>("durationMinutes")?.toInt() ?: 30
                result.success(
                    com.mindful.android.helpers.device.GoogleCalendarHelper.openInGoogleCalendar(
                        context = context,
                        title = title,
                        startMs = startMs,
                        durationMinutes = durationMinutes,
                        eventId = eventId,
                    )
                )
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
        if (appRestrictions != null) latestAppRestrictions = appRestrictions
        if (restrictionGroups != null) latestRestrictionGroups = restrictionGroups
        if (trackerServiceConn.isActive) {
            trackerServiceConn.service?.updateRestrictions(
                appRestrictions,
                restrictionGroups
            )
        } else if (appRestrictions?.isNotEmpty() == true || restrictionGroups?.isNotEmpty() == true ||
            StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(context, null)).needsChatTracking
        ) {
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
