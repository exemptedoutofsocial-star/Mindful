package com.mindful.android.services.tracking

import android.app.Service.USAGE_STATS_SERVICE
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.app.KeyguardManager
import android.os.PowerManager
import android.util.Log
import androidx.annotation.WorkerThread
import com.mindful.android.receivers.AccessibilityReceiver
import com.mindful.android.receivers.DeviceLockUnlockReceiver
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.services.accessibility.MindfulAccessibilityService
import com.mindful.android.utils.Utils
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit


class LaunchTrackingManager(
    private val context: Context,
    private val onNewAppLaunched: (packageName: String, countLaunch: Boolean) -> Unit,
    private val ignoreLaunch: (String) -> Boolean,
    private val dismissOverlay: () -> Unit,
    private val cancelReminders: () -> Unit,
) {
    companion object {
        private const val TAG = "Mindful.LaunchTrackingManager"

        // Interval for tracking app launches in milliseconds
        private const val TIMER_RATE: Long = 750
    }

    private val executorService: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private fun submitIfRunning(action: () -> Unit) {
        try {
            executorService.execute { action() }
        } catch (_: RejectedExecutionException) {
            // Service has already been destroyed.
        }
    }
    internal fun runOnTrackingThread(action: () -> Unit) = submitIfRunning(action)
    private val lockUnlockReceiver = DeviceLockUnlockReceiver { isUnlocked ->
        submitIfRunning { if (isUnlocked) onDeviceUnlocked() else onDeviceLocked() }
    }
    private val accessibilityReceiver = AccessibilityReceiver(
        onNewAppLaunched = { submitIfRunning { invokeNewAppLaunched(it) } },
        onServiceStatusChanged = { isActive ->
            submitIfRunning {
                isManualTrackingOn = !isActive
                // Accessibility taking over is not a screen lock. Do not clear active
                // restrictions or timers merely because the tracking source changed.
                if (isActive) {
                    periodicTaskHandle?.cancel(false)
                    periodicTaskHandle = null
                } else if (deviceUnlocked) {
                    onDeviceUnlocked()
                }
            }
        },
    )

    private var periodicTaskHandle: ScheduledFuture<*>? = null
    private var usageStatsManager: UsageStatsManager? = null
    private var isManualTrackingOn: Boolean = true
    private var deviceUnlocked = false
    @Volatile
    private var isTrackingPaused: Boolean = false

    private var lastUsageQueryTimestamp = System.currentTimeMillis()
    private var lastLaunchedApp = ""
    // Keyed by "packageName/className" so Activity A pausing doesn't drop Activity B of the same app
    private val activeActivities = LinkedHashMap<String, String>()

    /** Returns a snapshot of all currently visible/resumed packages (split-screen safe). */
    fun getActiveAppsSnapshot(): Set<String> =
        synchronized(activeActivities) { activeActivities.values.toSet() }

    init {
        // Register receivers
        lockUnlockReceiver.register(context)
        accessibilityReceiver.register(context)

    }

    // The owning service must finish assigning its manager before callbacks can run.
    fun start() = submitIfRunning {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (power.isInteractive && !keyguard.isKeyguardLocked) onDeviceUnlocked()
    }


    @WorkerThread
    private fun onDeviceUnlocked() {
        deviceUnlocked = true
        // Check if accessibility is already running
        isManualTrackingOn =
            !Utils.isServiceRunning(context, MindfulAccessibilityService::class.java)

        // Start tracking manually only if accessibility is not running
        if (isManualTrackingOn) {
            // First cancel earlier task if already not cancelled
            periodicTaskHandle?.cancel(true)

            // Schedule new task
            periodicTaskHandle = executorService.scheduleWithFixedDelay(
                { findLaunchedApp() },
                0L,
                TIMER_RATE,
                TimeUnit.MILLISECONDS
            )
        }

        Log.d(TAG, "onDeviceUnlocked: Usage tracking started (isManual=$isManualTrackingOn)")
        // Rebuild the active activity snapshot rather than enforcing a stale foreground app.
        synchronized(activeActivities) { activeActivities.clear() }
        lastLaunchedApp = ""
        findLaunchedApp(6 * 60 * 60 * 1000L, countLaunch = false)
    }

    @WorkerThread
    private fun onDeviceLocked() {
        deviceUnlocked = false
        periodicTaskHandle?.cancel(true)
        periodicTaskHandle = null

        // Cancel reminders and remove overlay
        cancelReminders.invoke()
        dismissOverlay.invoke()
        Log.d(TAG, "onDeviceLocked: Usage tracking stopped")
    }

    /**
     * Detect if any app is opened using usage states.
     * @param msInPastFromLastCheck  past millis from the last check
     */
    @WorkerThread
    private fun findLaunchedApp(msInPastFromLastCheck: Long = 0L, countLaunch: Boolean = true) {
        if (!deviceUnlocked) return
        // Initialize usage states manager
        if (usageStatsManager == null) {
            usageStatsManager =
                context.getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        }

        val timeNow = System.currentTimeMillis()
        val start = (lastUsageQueryTimestamp - msInPastFromLastCheck).coerceAtMost(timeNow)
        lastUsageQueryTimestamp = timeNow

        val usageEvents = usageStatsManager?.queryEvents(start, timeNow)
        usageEvents?.let {
            val currentEvent = UsageEvents.Event()

            while (it.hasNextEvent()) {
                it.getNextEvent(currentEvent)

                val packageName = currentEvent.packageName ?: continue
                val activityKey = "$packageName/${currentEvent.className ?: ""}"
                when (currentEvent.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED ->
                        synchronized(activeActivities) {
                            activeActivities.remove(activityKey)
                            activeActivities[activityKey] = packageName
                        }

                    UsageEvents.Event.ACTIVITY_PAUSED,
                    UsageEvents.Event.ACTIVITY_STOPPED ->
                        synchronized(activeActivities) { activeActivities.remove(activityKey) }

                    else -> {}
                }
            }
        }

        // Switching between two already-visible split-screen apps does not change the set.
        // Detect the most recently resumed app even when that set is unchanged.
        val snapshot = getActiveAppsSnapshot()
        if (snapshot.isNotEmpty()) {
            // Prefer the most recently resumed app
            val latest = synchronized(activeActivities) { activeActivities.values.lastOrNull() }
            if (latest != null && latest != lastLaunchedApp) {
                invokeNewAppLaunched(latest, countLaunch)
            }
        }
        Log.d(TAG, "findLaunchedApp: Opened app:$lastLaunchedApp Active apps: $snapshot ")
    }

    @Volatile
    private var navigationGraceUntilElapsed: Long = 0L
    @Volatile
    private var navigationGraceAllowedPackage: String? = null

    /**
     * Grants a brief grace period after the user clicks an overlay action button
     * (e.g. Open AnkiDroid / Open Study Dock / Return to Mindful) so transient
     * Home-screen events during the activity transition never re-open the overlay in a loop.
     */
    fun grantNavigationGrace(targetPackage: String?, durationMs: Long = 2_500L) {
        navigationGraceAllowedPackage = targetPackage
        navigationGraceUntilElapsed = android.os.SystemClock.elapsedRealtime() + durationMs
        if (!targetPackage.isNullOrEmpty()) {
            lastLaunchedApp = targetPackage
        }
    }

    /**
     * Check and Invoke method when new app is launched and tracking is not paused.
     */
    private fun invokeNewAppLaunched(packageName: String, countLaunch: Boolean = true) {
        if (!deviceUnlocked) return
        if (ignoreLaunch(packageName)) return
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (nowElapsed < navigationGraceUntilElapsed) {
            val target = navigationGraceAllowedPackage
            if (target != null && packageName == target) {
                // Reached target — clear grace immediately and proceed
                navigationGraceUntilElapsed = 0L
                navigationGraceAllowedPackage = null
            } else {
                // Ignore transient Home/SystemUI bounce while target Activity comes to front
                return
            }
        }
        val changedPackage = packageName != lastLaunchedApp
        lastLaunchedApp = packageName
        if (packageName.isEmpty()) return
        if (isTrackingPaused && !SharedPrefsHelper.isInvincibleModeRestrictingNow(context) &&
            SharedPrefsHelper.getOfflineLearningRemainingMs(context) <= 0L &&
            !SharedPrefsHelper.isMorningAnkiLockActive(context)
        ) return

        onNewAppLaunched.invoke(packageName, countLaunch && changedPackage)
    }

    fun reInvokeLastLaunchEvent() {
        submitIfRunning { invokeNewAppLaunched(lastLaunchedApp, false) }
    }

    fun recheckIfCurrent(packageName: String) {
        submitIfRunning {
            if (lastLaunchedApp == packageName) invokeNewAppLaunched(packageName, false)
        }
    }

    fun onExplicitMindfulNavigation() {
        grantNavigationGrace(context.packageName)
        submitIfRunning { invokeNewAppLaunched(context.packageName, false) }
    }

    /**
     * Pauses or resumes app launch tracking.
     *
     * @param shouldPause True to pause tracking, false to resume.
     */
    fun pauseResumeTracking(shouldPause: Boolean) {
        submitIfRunning {
            val allowed = !SharedPrefsHelper.isInvincibleModeRestrictingNow(context) &&
                SharedPrefsHelper.getOfflineLearningRemainingMs(context) <= 0L &&
                !SharedPrefsHelper.isMorningAnkiLockActive(context)
            isTrackingPaused = shouldPause && allowed
            if (isTrackingPaused) {
                cancelReminders()
                dismissOverlay()
            } else invokeNewAppLaunched(lastLaunchedApp, false)
        }
    }

    /**
     * Detect if any app is opened in last 6 hours and it is still active.
     * Show overlay if that app is marked as distracting bedtime app.
     */
    fun detectActiveAppForBedtime() {
        submitIfRunning { findLaunchedApp(6 * 60 * 60 * 1000L, countLaunch = false) }
    }

    fun dispose() {
        // Un-Register receivers
        lockUnlockReceiver.unRegister(context)
        accessibilityReceiver.unRegister(context)

        periodicTaskHandle?.cancel(true)
        executorService.shutdownNow()

        onDeviceLocked()
    }
}
