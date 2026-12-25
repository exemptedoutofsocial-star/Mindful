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
package com.mindful.android.services.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.mindful.android.AppConstants.FACEBOOK_PACKAGE
import com.mindful.android.AppConstants.INSTAGRAM_BASEL_PACKAGE
import com.mindful.android.AppConstants.INSTAGRAM_PACKAGE
import com.mindful.android.AppConstants.REDDIT_PACKAGE
import com.mindful.android.AppConstants.SETTINGS_PACKAGES
import com.mindful.android.AppConstants.SNAPCHAT_PACKAGE
import com.mindful.android.AppConstants.YOUTUBE_PACKAGE
import com.mindful.android.R
import com.mindful.android.enums.PlatformFeatures
import com.mindful.android.helpers.device.PermissionsHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.StudyConfig
import com.mindful.android.models.Wellbeing
import com.mindful.android.receivers.DeviceAppsChangedReceiver
import com.mindful.android.utils.ThreadUtils
import java.util.concurrent.ExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * An AccessibilityService that monitors app usage and blocks access to specified content based on user settings.
 */
class MindfulAccessibilityService : AccessibilityService(), OnSharedPreferenceChangeListener {
    companion object {
        private const val TAG = "Mindful.MindfulAccessibilityService"

        const val ACTION_PERFORM_HOME_PRESS = "com.mindful.android.action.performHomePress"
        const val ACTION_MIDNIGHT_ACCESSIBILITY_RESET =
            "com.mindful.android.action.midnightAccessibilityReset"
        const val ACTION_TAMPER_PROTECTION_CHANGED =
            "com.mindful.android.action.tamperProtectionChanged"
        const val ACTION_SET_BOTTOM_SHIELD = "com.mindful.android.action.setBottomShield"
        const val EXTRA_SHOW_BOTTOM_SHIELD = "com.mindful.android.extra.showBottomShield"
        const val ACTION_SYNC_FLOATING_TOOLS = "com.mindful.android.action.syncFloatingTools"

        // Updated by FocusSessionService so Chrome Study Allowlist only runs on active work phase
        @Volatile
        var isFocusWorkPhaseActive: Boolean = false

        @Volatile
        var navigationGraceUntilElapsed: Long = 0L

        fun grantNavigationGraceStatic(durationMs: Long = 2_000L) {
            navigationGraceUntilElapsed = android.os.SystemClock.elapsedRealtime() + durationMs
        }

        // Set of desired events which will be processed
        private val desiredEvents = setOf(
            TYPE_WINDOWS_CHANGED,
            TYPE_WINDOW_STATE_CHANGED,
            TYPE_VIEW_SCROLLED
        )

        private val browserPackages = ConcurrentHashMap.newKeySet<String>()
        private val shortsPlatformPackages = ConcurrentHashMap.newKeySet<String>()
        private val devicePlatformPackages = ConcurrentHashMap.newKeySet<String>()
        private val studyInstagramPackages = ConcurrentHashMap.newKeySet<String>()
        private val studyYoutubePackages = ConcurrentHashMap.newKeySet<String>()
    }


    // Preserve event order; study checks and app-launch tracking share state.
    private val executorService: ExecutorService = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(16),
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )
    private var lastBlockElapsed = -500L
    private var lastRecentsBlockElapsed = -1000L
    private var lastPowerMenuBlockElapsed = -1000L
    private var lastMultiWindowBlockElapsed = -1000L
    private var lastShadeBlockElapsed = -1000L
    private var lastShadeToastElapsed = -2500L
    private var bottomShieldView: android.view.View? = null
    private var blackoutShieldRequested: Boolean = false
    private lateinit var floatingToolsManager: FocusFloatingToolsManager
    @Volatile private var cachedPomodoroState: com.mindful.android.models.PomodoroState? = null
    @Volatile private var cachedHomeLaunchers: Set<String> = emptySet()
    private val metadataHandler = Handler(Looper.getMainLooper())
    private var retryPackage: String? = null
    private data class EventTarget(val packageName: String, val windowId: Int)
    private val processingTarget = ThreadLocal<EventTarget>()
    @Volatile private var destroyed = false
    private var pendingContentPackage: String? = null
    private val contentCheck = Runnable {
        val target = pendingContentPackage
        pendingContentPackage = null
        if (target != null && !destroyed) enqueueEvent(target, null, null)
    }
    private val metadataRetry = Runnable {
        val target = retryPackage
        retryPackage = null
        if (target != null && !destroyed) enqueueEvent(target, null, null)
    }
    private val deviceAppsChangedReceiver: DeviceAppsChangedReceiver =
        DeviceAppsChangedReceiver(onAppsChanged = {
            com.mindful.android.helpers.device.ImpSystemAppsHelper.invalidateCache()
            refreshServiceConfig()
        })

    // Managers
    private lateinit var shortsPlatformManager: ShortsPlatformManager
    private lateinit var studyContentManager: StudyContentManager
    private lateinit var browserManager: BrowserManager
    private lateinit var deviceFeaturesManager: DeviceFeaturesManager
    private lateinit var trackingManager: TrackingManager

    @Volatile private var wellbeing = Wellbeing()
    @Volatile private var studyConfig = StudyConfig()

    override fun onCreate() {
        super.onCreate()
        trackingManager = TrackingManager(context = this)
        deviceFeaturesManager = DeviceFeaturesManager(
            context = this,
            blockedContentGoBack = { goBackWithToast() }
        )
        shortsPlatformManager = ShortsPlatformManager(
            context = this,
            blockedContentGoBack = { goBackWithToast() }
        )
        studyContentManager = StudyContentManager(
            context = this,
            onBlocked = { _, detail -> goBackWithToast(customMessage = detail) },
            onMetadataPending = { target ->
                metadataHandler.post {
                    if (!destroyed && retryPackage != target) {
                        metadataHandler.removeCallbacks(metadataRetry)
                        retryPackage = target
                        metadataHandler.postDelayed(metadataRetry, 500L)
                    }
                }
            }
        )
        browserManager = BrowserManager(
            context = this,
            shortsPlatformManager = shortsPlatformManager,
            studyContentManager = studyContentManager,
            blockedContentGoBack = { action, msg -> goBackWithToast(action, msg) }
        )
        floatingToolsManager = FocusFloatingToolsManager(context = this)

        // Register shared prefs listener and load data
        SharedPrefsHelper.registerUnregisterListenerToListenablePrefs(this, true, this)
        wellbeing = SharedPrefsHelper.getSetWellBeingSettings(this, null)
        studyConfig = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(this, null))
        floatingToolsManager.start(studyConfig)

        // Register listener for install and uninstall events
        deviceAppsChangedReceiver.register(this)
    }


    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_MIDNIGHT_ACCESSIBILITY_RESET -> {
                shortsPlatformManager.resetShortsScreenTime()
                Log.d(TAG, "onStartCommand: Midnight reset completed")
            }

            ACTION_TAMPER_PROTECTION_CHANGED -> {
                Log.d(TAG, "onStartCommand: Tamper protection changed")
                refreshServiceConfig()
            }

            ACTION_PERFORM_HOME_PRESS -> {
                Log.d(TAG, "onStartCommand: Pressing home button")
                goBackWithToast(GLOBAL_ACTION_HOME)
            }

            ACTION_SET_BOTTOM_SHIELD -> {
                val show = intent.getBooleanExtra(EXTRA_SHOW_BOTTOM_SHIELD, false)
                blackoutShieldRequested = show
                syncBottomTouchShield()
                if (::floatingToolsManager.isInitialized) floatingToolsManager.notifyStateChanged()
            }

            ACTION_SYNC_FLOATING_TOOLS -> {
                if (::floatingToolsManager.isInitialized) floatingToolsManager.notifyStateChanged()
                syncBottomTouchShield()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onServiceConnected() {
        // Redirects, tab switches, and inbox/feed transitions can occur without a
        // window-state event. Coalesce these noisier events below rather than missing them.
        serviceInfo?.let { info ->
            info.eventTypes = info.eventTypes or TYPE_WINDOW_CONTENT_CHANGED or TYPE_VIEW_FOCUSED
            serviceInfo = info
        }
        refreshServiceConfig()
        trackingManager.stopManualTracking()
        syncBottomTouchShield()
        Log.d(TAG, "onCreate: Accessibility service started successfully")
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        try {
            if (destroyed || executorService.isShutdown) return
            val eventPackageName = event.packageName?.toString() ?: return
            if (event.eventType == TYPE_WINDOW_CONTENT_CHANGED || event.eventType == TYPE_VIEW_FOCUSED) {
                val relevant = eventPackageName in SETTINGS_PACKAGES ||
                    (studyConfig.youtubeStudyEnabled && eventPackageName in studyYoutubePackages) ||
                    (studyConfig.instagramDirectOnlyEnabled && eventPackageName in studyInstagramPackages) ||
                    (studyConfig.chromeStudyAllowlistEnabled && isFocusWorkPhaseActive && eventPackageName in browserPackages)
                if (!relevant) return
                // Coalesce noisy scroll/content events to 300ms to cut Helio G99 CPU usage significantly
                if (pendingContentPackage == null) metadataHandler.postDelayed(contentCheck, 300L)
                pendingContentPackage = eventPackageName
                return
            }
            if (!desiredEvents.contains(event.eventType)) return
            val isStateOrWindows = event.eventType == TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == TYPE_WINDOWS_CHANGED
            val eventClassName = event.className?.toString().takeIf { event.eventType == TYPE_WINDOW_STATE_CHANGED }
            if (isStateOrWindows) {
                if (handlePowerMenuBlockIfNeeded(eventPackageName, eventClassName, event.source)) {
                    return
                }
                if (handleNotificationShadeBlockIfNeeded(eventPackageName, eventClassName)) {
                    return
                }
                if (handleRecentsOrHomeBlockIfNeeded(eventPackageName, eventClassName)) {
                    return
                }
            }
            // Only Reddit needs the original node. Other study checks use a fresh root.
            val eventSource = if (eventPackageName == REDDIT_PACKAGE) event.source else null
            enqueueEvent(
                eventPackageName = eventPackageName,
                eventClassName = eventClassName,
                eventSource = eventSource,
                eventWindowId = event.windowId,
                checkMultiWindow = isStateOrWindows,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to queue accessibility event", e)
        }
    }

    /**
     * Only guards Mindful itself from being forced into a floating window or split screen.
     * Leaves other apps' floating windows and split screens completely untouched.
     */
    private fun blockMindfulSelfMultiWindow(): Boolean {
        val rect = android.graphics.Rect()
        var bestArea = 0L
        var bestW = 0
        var bestH = 0
        var realW = 0
        var realH = 0
        runCatching {
            val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val bounds = wm.maximumWindowMetrics.bounds
                realW = bounds.width()
                realH = bounds.height()
            } else {
                val dm = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                realW = dm.widthPixels
                realH = dm.heightPixels
            }
            val allWindows = this.windows ?: return false
            for (win in allWindows) {
                if (win.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val pkg = win.root?.packageName?.toString() ?: continue
                if (pkg != this.packageName) continue
                win.getBoundsInScreen(rect)
                val w = rect.width()
                val h = rect.height()
                if (w < 100 || h < 100) continue
                val area = w.toLong() * h.toLong()
                if (area > bestArea) {
                    bestArea = area
                    bestW = w
                    bestH = h
                }
            }
        }
        if (bestArea == 0L || realW <= 0 || realH <= 0) return false
        val fullLong = maxOf(realW, realH)
        val fullShort = minOf(realW, realH)
        val winLong = maxOf(bestW, bestH)
        val winShort = minOf(bestW, bestH)
        val mindfulIsShrunk = winLong < fullLong * 0.85f || winShort < fullShort * 0.82f
        if (!mindfulIsShrunk) return false

        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastMultiWindowBlockElapsed < 650L) return true
        lastMultiWindowBlockElapsed = now

        metadataHandler.post {
            if (!destroyed) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                Toast.makeText(
                    this@MindfulAccessibilityService,
                    "Mindful only runs in fullscreen.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        return true
    }

    private fun enqueueEvent(
        eventPackageName: String,
        eventClassName: String?,
        eventSource: AccessibilityNodeInfo?,
        eventWindowId: Int? = null,
        checkMultiWindow: Boolean = false,
    ) {
        if (destroyed || executorService.isShutdown) return
        try {
            executorService.submit {
                try {
                    val root = rootInActiveWindow
                    val activePkg = root?.packageName?.toString()
                    if (checkMultiWindow && blockMindfulSelfMultiWindow()) {
                        return@submit
                    }
                    if (root == null || activePkg != eventPackageName) return@submit
                    val node = if (eventPackageName == REDDIT_PACKAGE) eventSource ?: root else root
                    processingTarget.set(EventTarget(eventPackageName, root.windowId))
                    if (eventPackageName !in studyYoutubePackages) studyContentManager.resetYoutubeMetadataRetries()
                    if (eventPackageName !in studyInstagramPackages) studyContentManager.resetInstagramMetadataRetries()

                    // Broadcast event
                    trackingManager.onNewEvent(eventPackageName)

                    // Dismiss Power Off / Restart menu during active focus/lock modes
                    if (handlePowerMenuBlockIfNeeded(eventPackageName, eventClassName, node)) {
                        return@submit
                    }

                    // Intercept Recent Apps / Overview / Home swipe-up during Offline Mode or Focus Blackout Mode
                    if (handleRecentsOrHomeBlockIfNeeded(eventPackageName, eventClassName)) {
                        return@submit
                    }

                    // CRITICAL FIX: Always run tamper & time-changer protection for SETTINGS_PACKAGES
                    // whenever Admin, Invincible Mode, Offline Learning, Anki Lock, or Focus is active!
                    if (eventPackageName in SETTINGS_PACKAGES) {
                        deviceFeaturesManager.blockFeatures(
                            packageName = eventPackageName,
                            node = node,
                            wellbeing = wellbeing.copy(),
                            eventClassName = eventClassName.takeIf { eventWindowId == root.windowId },
                        )
                    }

                    // Process wellbeing + study content blocking
                    if (shouldBlockContent() || shouldBlockStudyContent()) {
                        processEventInBackground(
                            packageName = eventPackageName,
                            node = node,
                            wellBeing = wellbeing.copy(),
                            currentStudyConfig = studyConfig.copy(),
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to process accessibility event", e)
                } finally {
                    processingTarget.remove()
                }
            }

        } catch (e: java.util.concurrent.RejectedExecutionException) {
            Log.d(TAG, "Accessibility executor has stopped", e)
        }
    }

    /**
     * Processes accessibility event in background thread instead of main thread.
     *
     * @param packageName The package name of the app generating the event.
     * @param node        The accessibility node representing the UI element currently in focus.
     */
    private fun processEventInBackground(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellBeing: Wellbeing,
        currentStudyConfig: StudyConfig,
    ) {
        try {
            if (packageName in shortsPlatformPackages) {
                shortsPlatformManager.blockDistraction(packageName, node, wellBeing)
            }

            if (packageName in studyYoutubePackages) {
                studyContentManager.checkYouTubeStudyMode(node, currentStudyConfig, packageName)
            }

            if (packageName in studyInstagramPackages) {
                studyContentManager.checkInstagramDirectOnly(node, currentStudyConfig, packageName)
            }

            if (packageName in browserPackages) {
                browserManager.blockDistraction(
                    packageName = packageName,
                    node = node,
                    wellbeing = wellBeing,
                    studyConfig = currentStudyConfig,
                    isFocusWorkActive = isFocusWorkPhaseActive,
                )
            }

        } catch (e: Exception) {
            Log.e(
                TAG,
                "processEventInBackground: Failed to process accessibility event in background",
                e
            )
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
        }
    }

    private fun isOnPomodoroBreakFast(): Boolean =
        SharedPrefsHelper.isFocusSessionActive(this) &&
            cachedPomodoroState?.reconcile(System.currentTimeMillis())?.phase == "breakTime"

    private fun isAnyStrictFocusActive(): Boolean {
        val offlineEnforcing = SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L
        val focusEnforcing = SharedPrefsHelper.isFocusSessionActive(this) && !isOnPomodoroBreakFast()
        val ankiEnforcing = SharedPrefsHelper.isMorningAnkiLockActive(this)
        return offlineEnforcing || focusEnforcing || ankiEnforcing
    }

    private fun handlePowerMenuBlockIfNeeded(
        packageName: String,
        className: String?,
        node: AccessibilityNodeInfo?,
    ): Boolean {
        if (!studyConfig.blockPowerMenuDuringFocus) return false
        if (packageName != com.mindful.android.AppConstants.SYSTEM_UI_PACKAGE && packageName != "android") {
            return false
        }
        if (!isAnyStrictFocusActive()) return false

        val cls = className?.lowercase().orEmpty()
        val classLooksLikePowerMenu = cls.contains("globalactions") ||
            cls.contains("powerdialog") ||
            cls.contains("powermenu") ||
            cls.contains("shutdowndialog") ||
            cls.contains("rebootdialog")

        val textLooksLikePowerMenu = if (!classLooksLikePowerMenu && node != null) {
            runCatching {
                val hasPowerOff = node.findAccessibilityNodeInfosByText("Power off").isNotEmpty() ||
                    node.findAccessibilityNodeInfosByText("Shut down").isNotEmpty()
                val hasRestart = node.findAccessibilityNodeInfosByText("Restart").isNotEmpty() ||
                    node.findAccessibilityNodeInfosByText("Reboot").isNotEmpty()
                hasPowerOff && hasRestart
            }.getOrDefault(false)
        } else false

        if (!classLooksLikePowerMenu && !textLooksLikePowerMenu) return false

        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPowerMenuBlockElapsed <= 400L) return true
        lastPowerMenuBlockElapsed = now

        metadataHandler.post {
            if (!destroyed) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                }
                performGlobalAction(GLOBAL_ACTION_BACK)
                Toast.makeText(
                    this@MindfulAccessibilityService,
                    "Power menu is paused during your focus session.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        return true
    }

    private fun handleNotificationShadeBlockIfNeeded(
        packageName: String,
        className: String?,
    ): Boolean {
        if (packageName != com.mindful.android.AppConstants.SYSTEM_UI_PACKAGE) return false
        if (!studyConfig.blockNotificationShadeInFocus &&
            !studyConfig.blockNotificationShadeInPomodoro &&
            !studyConfig.blockNotificationShadeInOffline
        ) {
            return false
        }

        val offlineEnforcing = SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L
        val focusEnforcing = SharedPrefsHelper.isFocusSessionActive(this) && !isOnPomodoroBreakFast()
        val pomodoroWorkActive = focusEnforcing &&
            cachedPomodoroState?.reconcile(System.currentTimeMillis())?.phase == "work"
        val normalFocusActive = focusEnforcing && !pomodoroWorkActive

        val shouldBlock = (offlineEnforcing && studyConfig.blockNotificationShadeInOffline) ||
            (pomodoroWorkActive && studyConfig.blockNotificationShadeInPomodoro) ||
            (normalFocusActive && studyConfig.blockNotificationShadeInFocus)
        if (!shouldBlock) return false

        val cls = className?.lowercase().orEmpty()
        if (cls.isEmpty()) return false
        // Skip unrelated System UI overlays (volume, power menu, toast, recents, screenshot)
        if (cls.contains("volume") ||
            cls.contains("power") ||
            cls.contains("globalactions") ||
            cls.contains("toast") ||
            cls.contains("keyguard") ||
            cls.contains("recents") ||
            cls.contains("overview") ||
            cls.contains("quickstep") ||
            cls.contains("screenshot") ||
            cls.contains("collapsedstatusbar")
        ) {
            return false
        }
        val looksLikeShade = cls.contains("notificationshade") ||
            cls.contains("notificationpanel") ||
            cls.contains("controlcenter") ||
            cls.contains("qspanel") ||
            cls.contains("quicksettings") ||
            cls.contains("shadewindow") ||
            cls.contains("statusbarexpanded") ||
            cls.contains("expandablenotificationrow") ||
            cls.contains("notificationstackscroller")
        if (!looksLikeShade) return false

        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastShadeBlockElapsed < 300L) return true
        lastShadeBlockElapsed = now

        val showToast = now - lastShadeToastElapsed > 2_000L
        if (showToast) lastShadeToastElapsed = now

        metadataHandler.post {
            if (!destroyed) {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                } else {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                if (showToast) {
                    Toast.makeText(
                        this@MindfulAccessibilityService,
                        "Notification panel is blocked during this focus mode.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        return true
    }

    private fun syncBottomTouchShield() {
        val offlineEnforcing = SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L &&
            studyConfig.offlineBlockRecents
        val focusBlackout = studyConfig.focusBlackoutLauncherEnabled &&
            SharedPrefsHelper.isFocusSessionActive(this) &&
            !isOnPomodoroBreakFast()
        val shouldPersistInApps = studyConfig.keepBottomBarBlockedInApps && (offlineEnforcing || focusBlackout)
        val shouldShow = blackoutShieldRequested || shouldPersistInApps
        setBottomTouchShieldVisible(shouldShow, fullHeight = blackoutShieldRequested)
    }

    private var lastShieldHeightPx: Int = -1

    private fun setBottomTouchShieldVisible(show: Boolean, fullHeight: Boolean = true) {
        ThreadUtils.runOnMainThread {
            if (destroyed || !show) {
                removeBottomTouchShield()
                return@runOnMainThread
            }
            val density = resources.displayMetrics.density
            val isTablet = resources.configuration.smallestScreenWidthDp >= 600
            val navBarResId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val navBarPx = if (navBarResId > 0) resources.getDimensionPixelSize(navBarResId) else 0
            val shieldHeight = if (fullHeight) {
                maxOf(navBarPx + (24 * density).toInt(), ((if (isTablet) 76 else 60) * density).toInt())
            } else {
                maxOf(navBarPx + (12 * density).toInt(), (36 * density).toInt())
            }

            if (bottomShieldView != null && lastShieldHeightPx == shieldHeight) return@runOnMainThread
            removeBottomTouchShield()
            runCatching {
                val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
                val shield = android.view.View(this).apply {
                    setBackgroundColor(
                        if (fullHeight) android.graphics.Color.BLACK else android.graphics.Color.argb(180, 0, 0, 0)
                    )
                    isClickable = true
                    isFocusable = false
                    setOnTouchListener { _, _ -> true }
                }
                val params = android.view.WindowManager.LayoutParams(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    shieldHeight,
                    android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    if (fullHeight) android.graphics.PixelFormat.OPAQUE else android.graphics.PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
                }
                wm.addView(shield, params)
                bottomShieldView = shield
                lastShieldHeightPx = shieldHeight
            }.onFailure { e ->
                Log.w(TAG, "Unable to attach bottom touch shield overlay", e)
            }
        }
    }

    private fun removeBottomTouchShield() {
        val shield = bottomShieldView ?: return
        bottomShieldView = null
        lastShieldHeightPx = -1
        runCatching {
            val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
            wm.removeViewImmediate(shield)
        }
    }

    private fun handleRecentsOrHomeBlockIfNeeded(packageName: String, className: String?): Boolean {
        if (!shouldBlockRecentsNow(packageName, className)) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRecentsBlockElapsed <= 150L) return true
        lastRecentsBlockElapsed = now

        val isOffline = SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L
        val mode = if (isOffline) {
            com.mindful.android.BlackoutLauncherActivity.MODE_OFFLINE
        } else {
            com.mindful.android.BlackoutLauncherActivity.MODE_FOCUS
        }
        val isSystemUi = packageName == com.mindful.android.AppConstants.SYSTEM_UI_PACKAGE
        metadataHandler.post {
            if (!destroyed) {
                if (isSystemUi && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                }
                performGlobalAction(GLOBAL_ACTION_BACK)
                com.mindful.android.utils.AppUtils.launchActivitySafely(
                    this,
                    com.mindful.android.BlackoutLauncherActivity.createIntent(this, mode)
                )
            }
        }
        return true
    }

    private fun shouldBlockRecentsNow(packageName: String, className: String?): Boolean {
        if (android.os.SystemClock.elapsedRealtime() < navigationGraceUntilElapsed) return false
        val offlineEnforcing = SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L &&
            studyConfig.offlineBlockRecents
        val focusBlackout = studyConfig.focusBlackoutLauncherEnabled &&
            SharedPrefsHelper.isFocusSessionActive(this) &&
            !isOnPomodoroBreakFast()
        if (!offlineEnforcing && !focusBlackout) return false

        // On Xiaomi HyperOS/MIUI (Redmi Pad), Recents often runs inside the Home launcher package.
        val homeLaunchers = cachedHomeLaunchers.ifEmpty {
            com.mindful.android.helpers.device.ImpSystemAppsHelper
                .getHomeLauncherPackages(packageManager, this.packageName)
                .also { cachedHomeLaunchers = it }
        }
        if (packageName in homeLaunchers) {
            return true
        }

        val cls = className?.lowercase().orEmpty()
        val isRecentsOrTaskClass = cls.contains("recents") ||
            cls.contains("overview") ||
            cls.contains("quickstep") ||
            cls.contains("taskswitcher") ||
            cls.contains("taskview") ||
            cls.contains("recentpanel") ||
            cls.contains("splitscreen") ||
            cls.contains("multiwindow") ||
            cls.contains("freeform") ||
            cls.contains("dockedstack")
        return packageName == com.mindful.android.AppConstants.SYSTEM_UI_PACKAGE && isRecentsOrTaskClass
    }

    private fun shouldBlockStudyContent(): Boolean {
        return studyConfig.youtubeStudyEnabled ||
                studyConfig.instagramDirectOnlyEnabled ||
                (studyConfig.chromeStudyAllowlistEnabled && isFocusWorkPhaseActive)
    }


    /**
     * Determines whether content should be blocked based on the current settings.
     *
     * @return `true` if content should be blocked based on the current settings,
     * `false` otherwise.
     */
    private fun shouldBlockContent(): Boolean {
        return wellbeing.blockedFeatures.isNotEmpty() ||
                wellbeing.blockedWebsites.isNotEmpty() ||
                wellbeing.nsfwWebsites.isNotEmpty() ||
                wellbeing.blockNsfwSites
    }


    /**
     * Performs the back action and shows a toast message indicating that the content is blocked.
     */
    private fun goBackWithToast(customAction: Int? = null, customMessage: String? = null) {
        val target = processingTarget.get()
        ThreadUtils.runOnMainThread {
            if (destroyed) return@runOnMainThread
            // Never execute a queued back action in another app or window.
            if (target != null) {
                val root = rootInActiveWindow
                if (root == null || root.packageName?.toString() != target.packageName ||
                    root.windowId != target.windowId) return@runOnMainThread
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastBlockElapsed < 500L) return@runOnMainThread
                lastBlockElapsed = now
            }
            // Drop duplicate requests rather than scheduling stale back presses.
            performGlobalAction(customAction ?: GLOBAL_ACTION_BACK)
            Toast.makeText(
                this@MindfulAccessibilityService,
                customMessage ?: getString(R.string.toast_blocked_content),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * Updates the service info with the latest settings and registered packages.
     */
    private fun refreshServiceConfig() {
        try {
            // Using hashset to avoid duplicates
            browserPackages.clear()
            devicePlatformPackages.clear()
            shortsPlatformPackages.clear()
            studyInstagramPackages.clear()
            studyYoutubePackages.clear()
            val pm = packageManager

            // Check admin and add ALL OEM settings packages for tamper protection
            if (PermissionsHelper.getAndAskAdminPermission(this, false)) {
                devicePlatformPackages.addAll(SETTINGS_PACKAGES)
            }

            // Fetch installed browser packages
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("http://www.google.com"))
            pm.queryIntentActivities(browserIntent, PackageManager.MATCH_ALL).forEach {
                browserPackages.add(it.activityInfo.packageName)
            }

            // Study mode targets
            if (studyConfig.instagramDirectOnlyEnabled) {
                studyInstagramPackages.addAll(studyConfig.instagramDirectPackages)
            }
            if (studyConfig.youtubeStudyEnabled) {
                studyYoutubePackages.add(YOUTUBE_PACKAGE)
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
                pm.queryIntentActivities(ytIntent, PackageManager.MATCH_ALL)
                    .filterNot { browserPackages.contains(it.activityInfo.packageName) }
                    .forEach { studyYoutubePackages.add(it.activityInfo.packageName) }
            }

            wellbeing.blockedFeatures.forEach { feature ->
                when (feature) {
                    /// Instagram
                    PlatformFeatures.INSTAGRAM_REELS,
                    PlatformFeatures.INSTAGRAM_EXPLORE,
                        -> shortsPlatformPackages.add(INSTAGRAM_PACKAGE)

                    // Snapchat
                    PlatformFeatures.SNAPCHAT_SPOTLIGHT,
                    PlatformFeatures.SNAPCHAT_DISCOVER,
                        -> shortsPlatformPackages.add(SNAPCHAT_PACKAGE)

                    // Facebook
                    PlatformFeatures.FACEBOOK_REELS ->
                        shortsPlatformPackages.add(FACEBOOK_PACKAGE)

                    // Reddit
                    PlatformFeatures.REDDIT_SHORTS ->
                        shortsPlatformPackages.add(REDDIT_PACKAGE)

                    // Youtube
                    PlatformFeatures.YOUTUBE_SHORTS -> {
                        // Add official package
                        shortsPlatformPackages.add(YOUTUBE_PACKAGE)

                        // Now add other unofficial clients
                        val ytIntent =
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
                        pm.queryIntentActivities(ytIntent, PackageManager.MATCH_ALL)
                            .filterNot { browserPackages.contains(it.activityInfo.packageName) }
                            .forEach {
                                shortsPlatformPackages.add(it.activityInfo.packageName)
                            }
                    }
                }
            }


            // Load nsfw website domains if needed
            if (wellbeing.blockNsfwSites) BrowserManager.initializeNsfwDomains()
            else BrowserManager.clearNsfwDomains()

            // Refresh in-memory caches used on accessibility hot paths
            cachedHomeLaunchers = com.mindful.android.helpers.device.ImpSystemAppsHelper
                .getHomeLauncherPackages(pm, packageName)
            cachedPomodoroState = com.mindful.android.models.PomodoroState
                .fromJson(SharedPrefsHelper.getSetPomodoroStateJson(this, null))

            Log.d(
                TAG, "refreshServiceConfig: Accessibility service config updated successfully: " +
                        "\n settings: $wellbeing" +
                        "\n device platforms: $devicePlatformPackages" +
                        "\n short platforms: $shortsPlatformPackages" +
                        "\n browsers: $browserPackages"
            )
        } catch (e: Exception) {
            Log.e(TAG, "refreshServiceInfo: Failed to refresh service info", e)
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
        }
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, changedKey: String?) {
        changedKey?.let { key ->
            when (key) {
                SharedPrefsHelper.PREF_KEY_WELLBEING_SETTINGS -> {
                    Log.d(TAG, "OnSharedPrefsChanged: Key changed = $changedKey")
                    wellbeing = SharedPrefsHelper.getSetWellBeingSettings(this, null)
                    refreshServiceConfig()
                }
                SharedPrefsHelper.PREF_KEY_STUDY_CONFIG -> {
                    Log.d(TAG, "OnSharedPrefsChanged: Key changed = $changedKey")
                    studyConfig = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(this, null))
                    refreshServiceConfig()
                    if (::floatingToolsManager.isInitialized) floatingToolsManager.updateConfig(studyConfig)
                    syncBottomTouchShield()
                }
                SharedPrefsHelper.PREF_KEY_POMODORO_STATE -> {
                    cachedPomodoroState = com.mindful.android.models.PomodoroState
                        .fromJson(SharedPrefsHelper.getSetPomodoroStateJson(this, null))
                    if (::floatingToolsManager.isInitialized) floatingToolsManager.notifyStateChanged()
                    syncBottomTouchShield()
                }
            }
        }
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        try {
            destroyed = true
            removeBottomTouchShield()
            if (::floatingToolsManager.isInitialized) floatingToolsManager.dispose()
            metadataHandler.removeCallbacksAndMessages(null)
            executorService.shutdownNow()
            trackingManager.startManualTracking()

            // Unregister prefs listener and receiver
            deviceAppsChangedReceiver.unRegister(this)
            SharedPrefsHelper.registerUnregisterListenerToListenablePrefs(this, false, this)
        } catch (e: Exception) {
            // ignored
        }

        Log.d(TAG, "onDestroy: Accessibility service destroyed")
        super.onDestroy()
    }
}
