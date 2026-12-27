package com.mindful.android.services.tracking

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.WorkerThread
import com.mindful.android.AppConstants
import com.mindful.android.R
import com.mindful.android.enums.RestrictionType
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.helpers.device.AnkiHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.AppRestriction
import com.mindful.android.models.RestrictionGroup
import com.mindful.android.models.StudyConfig
import com.mindful.android.receivers.alarm.OfflineLearningExpiryReceiver
import com.mindful.android.utils.DateTimeUtils
import java.util.concurrent.Executors

class MindfulTrackerService : Service() {
    companion object {
        private const val TAG = "Mindful.MindfulTrackerService"
    }

    private val mBinder = ServiceBinder(this@MindfulTrackerService)

    private lateinit var overlayManager: OverlayManager
    private lateinit var reminderManager: ReminderManager

    private lateinit var restrictionManager: RestrictionManager
    val getRestrictionManager get() = restrictionManager

    private lateinit var launchTrackingManager: LaunchTrackingManager
    val getLaunchTrackingManager get() = launchTrackingManager
    private val handler = Handler(Looper.getMainLooper())
    private val offlineExpiry = Runnable { refreshStudyConfig() }
    private val offlinePauseExpiry = Runnable {
        SharedPrefsHelper.clearOfflineEmergencyPause(this)
        refreshStudyConfig()
    }
    private val ankiExecutor = Executors.newSingleThreadExecutor()
    private var ankiQueryInFlight = false
    private val ankiCheck = object : Runnable {
        override fun run() {
            if (trackingDisposed) return
            if (!SharedPrefsHelper.isMorningAnkiLockActive(this@MindfulTrackerService)) {
                overlayManager.dismissOverlayOfType(RestrictionType.MORNING_ANKI)
                launchTrackingManager.reInvokeLastLaunchEvent()
                return
            }
            if (ankiQueryInFlight) return
            val context = applicationContext
            val configJson = SharedPrefsHelper.getSetStudyConfigJson(context, null)
            val config = StudyConfig.fromJson(configJson)
            val generation = SharedPrefsHelper.getMorningAnkiLockGeneration(context)
            if (!config.morningPlannerEnabled || !config.morningAnkiMandatory) return
            ankiQueryInFlight = true
            ankiExecutor.execute {
                val due = try {
                    AnkiHelper.getDueCountForDeck(context, config.morningAnkiDeckId, config.morningAnkiDeckName)
                } catch (e: Exception) {
                    Log.w(TAG, "Anki completion check failed", e)
                    -1
                }
                handler.post {
                    ankiQueryInFlight = false
                    if (trackingDisposed) return@post
                    val completed = SharedPrefsHelper.applyMorningAnkiDueCount(
                            context, generation, configJson, due, DateTimeUtils.todayDateKey()
                        )
                    if (completed || !SharedPrefsHelper.isMorningAnkiLockActive(context)) {
                        refreshStudyConfig()
                    } else {
                        scheduleAnkiCheck()
                    }
                }
            }
        }
    }
    @Volatile
    private var trackingDisposed = false

    override fun onCreate() {
        overlayManager = OverlayManager(
            context = this,
            onNavigateToTarget = { targetPackage ->
                launchTrackingManager.grantNavigationGrace(targetPackage)
            },
            onRefreshYoutubeStudy = {
                restrictionManager.refreshStudyConfig(checkIdle = false)
            },
            onOpenOfflineLauncher = {
                com.mindful.android.utils.AppUtils.launchActivitySafely(
                    this,
                    com.mindful.android.BlackoutLauncherActivity.createIntent(
                        this,
                        com.mindful.android.BlackoutLauncherActivity.MODE_OFFLINE
                    )
                )
            },
        )
        reminderManager = ReminderManager(overlayManager) { packageName ->
            launchTrackingManager.recheckIfCurrent(packageName)
        }
        restrictionManager = RestrictionManager(this, ::stopIfNoUsage)
        launchTrackingManager = LaunchTrackingManager(
            context = this,
            onNewAppLaunched = ::onNewAppLaunch,
            ignoreLaunch = { it == packageName && overlayManager.isStrictOverlayShowing() },
            dismissOverlay = { overlayManager.dismissSheetOverlay() },
            cancelReminders = {
                restrictionManager.finishHourlyObservation()
                reminderManager.cancelReminders()
            },
        )
        launchTrackingManager.start()
        scheduleOfflineExpiry()
        scheduleAnkiCheck()
        super.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {

        if (intent?.action == ServiceBinder.ACTION_START_MINDFUL_SERVICE ||
            (intent == null && !restrictionManager.isIdle)
        ) {
            startFgService()
            // An alarm can start a new vault while this service is already
            // running. In that case onCreate and the binder callback do not run.
            refreshStudyConfig(checkIdle = false)
            return START_STICKY
        }

        stopIfNoUsage()
        return START_NOT_STICKY
    }

    fun refreshStudyConfig(checkIdle: Boolean = true) {
        scheduleOfflineExpiry()
        scheduleAnkiCheck()
        if (!SharedPrefsHelper.isMorningAnkiLockActive(this)) {
            overlayManager.dismissOverlayOfType(RestrictionType.MORNING_ANKI)
        }
        restrictionManager.refreshStudyConfig(checkIdle)
        if (!trackingDisposed) launchTrackingManager.reInvokeLastLaunchEvent()
    }

    private fun scheduleAnkiCheck() {
        handler.removeCallbacks(ankiCheck)
        if (!trackingDisposed && !ankiQueryInFlight && SharedPrefsHelper.isMorningAnkiLockActive(this)) {
            handler.postDelayed(ankiCheck, 5_000L)
        }
    }

    private fun scheduleOfflineExpiry() {
        handler.removeCallbacks(offlineExpiry)
        handler.removeCallbacks(offlinePauseExpiry)
        val remaining = SharedPrefsHelper.getOfflineLearningRemainingMs(this)
        if (remaining > 0L) {
            handler.postDelayed(offlineExpiry, remaining)
            val pauseRemaining = SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this)
            if (pauseRemaining > 0L) {
                overlayManager.dismissOverlayOfType(RestrictionType.OFFLINE_LEARNING)
                handler.postDelayed(offlinePauseExpiry, pauseRemaining)
            }
        } else {
            if (SharedPrefsHelper.getOfflineLearningEndWallMs(this) > 0L ||
                SharedPrefsHelper.getOfflineLearningEndElapsedMs(this) > 0L
            ) {
                OfflineLearningExpiryReceiver.finish(this)
            }
            overlayManager.dismissOverlayOfType(RestrictionType.OFFLINE_LEARNING)
        }
    }

    private fun startFgService() {
        try {
            val notification = NotificationHelper.buildFgServiceNotification(
                this,
                getString(R.string.app_blocker_running_notification_info)
            )
            startForeground(AppConstants.TRACKER_SERVICE_NOTIFICATION_ID, notification)
            Log.d(TAG, "startFgService: TRACKER service started successfully")
        } catch (e: Exception) {
            Log.e(TAG, "startFgService: Failed to start TRACKER service", e)
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
            stopIfNoUsage()
        }
    }

    fun onMidnightReset() {
        launchTrackingManager.runOnTrackingThread {
            restrictionManager.resetCache()
            overlayManager.dismissSheetOverlay()
            reminderManager.cancelReminders()
            // Strict overlays have no reminder timer but must still be re-evaluated at midnight.
            launchTrackingManager.reInvokeLastLaunchEvent()
        }
    }

    fun updateRestrictions(apps: HashMap<String, AppRestriction>?, groups: HashMap<Int, RestrictionGroup>?) {
        launchTrackingManager.runOnTrackingThread {
            restrictionManager.updateRestrictions(apps, groups)
            launchTrackingManager.reInvokeLastLaunchEvent()
        }
    }


    @WorkerThread
    private fun onNewAppLaunch(packageName: String, countLaunch: Boolean) {
        if (trackingDisposed) return
        try {
            // Focusable strict overlays report Mindful's own package as the active window.
            if (packageName == this.packageName && overlayManager.isStrictOverlayShowing()) {
                return
            }

            val isHomeLauncher = packageName in com.mindful.android.helpers.device.ImpSystemAppsHelper
                .getHomeLauncherPackages(packageManager, this.packageName)

            /// check current restrictions
            restrictionManager.finishHourlyObservation(nextPackage = packageName)
            val currentOrFutureState = restrictionManager.isAppRestricted(packageName, countLaunch)
            Log.d(TAG, "onNewAppLaunch: $packageName's evaluated state => $currentOrFutureState")

            reminderManager.cancelReminders()
            if (currentOrFutureState == null || currentOrFutureState.timeLeftMillis > 0L) {
                overlayManager.dismissSheetOverlay()
                restrictionManager.startHourlyObservation(packageName)
            }

            currentOrFutureState?.let {
                /// Already restricted
                if (it.timeLeftMillis <= 0L) {
                    // Route Home screen straight into the dedicated Blackout Launcher
                    // during Offline Mode or Online/Normal Focus Mode (with blackout option enabled).
                    if (isHomeLauncher && (it.type == RestrictionType.OFFLINE_LEARNING ||
                            (it.type == RestrictionType.FOCUS && restrictionManager.isFocusBlackoutActive()))
                    ) {
                        val mode = if (it.type == RestrictionType.OFFLINE_LEARNING) {
                            com.mindful.android.BlackoutLauncherActivity.MODE_OFFLINE
                        } else {
                            com.mindful.android.BlackoutLauncherActivity.MODE_FOCUS
                        }
                        launchTrackingManager.grantNavigationGrace(this.packageName, 1_500L)
                        val launched = com.mindful.android.utils.AppUtils.launchActivitySafely(
                            this,
                            com.mindful.android.BlackoutLauncherActivity.createIntent(this, mode)
                        )
                        if (launched) {
                            overlayManager.dismissSheetOverlay()
                            return
                        }
                    }

                    overlayManager.showSheetOverlay(
                        packageName = packageName,
                        restrictionState = it,
                    )
                }
                /// Under limit but will be exhausted in some time
                else {
                    reminderManager.scheduleReminders(
                        packageName = packageName,
                        state = it,
                    )
                }
            }
        } catch (e: Exception) {
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
            Log.e(TAG, "onNewAppLaunch: Failed to process new app launch event", e)
        }
    }

    private fun stopIfNoUsage() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { stopIfNoUsage() }
            return
        }
        if (restrictionManager.isIdle && !trackingDisposed) {
            Log.d(TAG, "Service no longer needed, stopping")
            // A bound service may be reused after stopSelf. Dispose its tracker only onDestroy.
            restrictionManager.finishHourlyObservation()
            reminderManager.cancelReminders()
            overlayManager.dismissSheetOverlay()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (!trackingDisposed) {
            trackingDisposed = true
            ankiExecutor.shutdownNow()
            launchTrackingManager.dispose()
        }
        reminderManager.cancelReminders()
        overlayManager.dispose()
        Log.d(TAG, "onDestroy: TRACKER service destroyed successfully")
        super.onDestroy()
    }


    override fun onBind(intent: Intent): IBinder? {
        return if (intent.action == ServiceBinder.ACTION_BIND_TO_MINDFUL) mBinder else null
    }
}
