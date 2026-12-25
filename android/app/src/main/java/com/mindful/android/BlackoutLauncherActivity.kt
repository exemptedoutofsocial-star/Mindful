package com.mindful.android

import android.app.ActivityManager
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.StudyConfig
import com.mindful.android.receivers.DeviceAdminReceiver
import com.mindful.android.receivers.alarm.OfflineLearningExpiryReceiver
import com.mindful.android.services.timer.EmergencyPauseService
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils
import java.util.Locale

/**
 * Minimal pitch-black fullscreen launcher used during Offline Learning Mode
 * and (optionally) Online / Normal Focus Mode when redirecting the Home screen.
 *
 * Enforces sticky immersive fullscreen, disables back navigation, disables
 * split-screen/freeform resizing, and activates OS Lock Task Mode when
 * Mindful is Device Owner (or on explicit Screen Pinning request).
 */
class BlackoutLauncherActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "Mindful.BlackoutLauncher"
        const val EXTRA_MODE = "com.mindful.android.extra.blackoutMode"
        const val EXTRA_REQUEST_PIN = "com.mindful.android.extra.requestPin"
        const val MODE_OFFLINE = "offline"
        const val MODE_FOCUS = "focus"
        private const val EMERGENCY_PAUSE_MS = 5L * 60L * 1000L

        @Volatile
        var isForeground: Boolean = false

        fun createIntent(
            context: Context,
            mode: String,
            requestPin: Boolean = false,
        ): Intent {
            return Intent(context.applicationContext, BlackoutLauncherActivity::class.java).apply {
                putExtra(EXTRA_MODE, mode)
                putExtra(EXTRA_REQUEST_PIN, requestPin)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
        }
    }

    private lateinit var modeLabel: TextView
    private lateinit var timerText: TextView
    private lateinit var dockScroll: View
    private lateinit var dockContainer: LinearLayout
    private lateinit var emptyDockBtn: TextView
    private lateinit var emergencyBtn: View
    private lateinit var emergencyLabel: TextView
    private lateinit var pinBtn: View

    private val handler = Handler(Looper.getMainLooper())
    private var mode: String = MODE_OFFLINE
    private var isLockTaskActiveByUs = false
    private var pinRequestedOnce = false
    private lateinit var multiWindowGuard: MultiWindowGuard

    private val ticker = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            updateTimerAndCheckExpiry()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Fullscreen + display cutout edge-to-edge before inflating
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContentView(R.layout.activity_blackout_launcher)
        multiWindowGuard = MultiWindowGuard(this)

        modeLabel = findViewById(R.id.blackout_mode_label)
        timerText = findViewById(R.id.blackout_timer_text)
        dockScroll = findViewById(R.id.blackout_dock_scroll)
        dockContainer = findViewById(R.id.blackout_dock_container)
        emptyDockBtn = findViewById(R.id.blackout_empty_dock_btn)
        emergencyBtn = findViewById(R.id.blackout_emergency_btn)
        emergencyLabel = findViewById(R.id.blackout_emergency_label)
        pinBtn = findViewById(R.id.blackout_pin_btn)

        // Block Back button completely while locked
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                applyImmersiveFullscreen()
            }
        })

        val root = findViewById<View>(R.id.blackout_root)
        // Re-hide system bars whenever user tries to swipe them into view
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val barsVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars()) ||
                insets.isVisible(WindowInsetsCompat.Type.navigationBars())
            if (barsVisible) {
                handler.postDelayed({ applyImmersiveFullscreen() }, 80L)
            }
            WindowInsetsCompat.CONSUMED
        }
        // Consume all touches along the bottom navigation/gesture bar area locally too
        findViewById<View>(R.id.blackout_bottom_guard).setOnTouchListener { _, _ -> true }
        // Request OS gesture exclusion rects along bottom and side edges (API 29+)
        root.post { applyGestureExclusion(root) }

        emptyDockBtn.setOnClickListener { openMindfulApp() }
        emergencyBtn.setOnClickListener { onEmergencyClicked() }
        pinBtn.setOnClickListener {
            tryEnterLockTask(allowScreenPinning = true)
            updatePinButtonVisibility()
        }

        handleIntent(intent)
        applyImmersiveFullscreen()
        multiWindowGuard.sync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onMultiWindowModeChanged(
        isInMultiWindowMode: Boolean,
        newConfig: android.content.res.Configuration,
    ) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (::multiWindowGuard.isInitialized) multiWindowGuard.sync(isInMultiWindowMode)
    }

    private fun handleIntent(intent: Intent?) {
        val requestedMode = intent?.getStringExtra(EXTRA_MODE)
        mode = when {
            requestedMode == MODE_FOCUS -> MODE_FOCUS
            requestedMode == MODE_OFFLINE -> MODE_OFFLINE
            SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L -> MODE_OFFLINE
            SharedPrefsHelper.isFocusSessionActive(this) -> MODE_FOCUS
            else -> MODE_OFFLINE
        }
        val requestPin = intent?.getBooleanExtra(EXTRA_REQUEST_PIN, false) == true
        modeLabel.text = if (mode == MODE_OFFLINE) "OFFLINE MODE" else "FOCUS MODE"
        populateDock()
        updateTimerAndCheckExpiry()
        updatePinButtonVisibility()
        if (requestPin && !pinRequestedOnce) {
            pinRequestedOnce = true
            tryEnterLockTask(allowScreenPinning = true)
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        if (::multiWindowGuard.isInitialized) multiWindowGuard.sync()
        applyImmersiveFullscreen()
        setBottomTouchShield(shouldShowBottomShield())
        populateDock()
        updateTimerAndCheckExpiry()
        updatePinButtonVisibility()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        if (mode == MODE_OFFLINE && StudyConfig.fromJson(
                SharedPrefsHelper.getSetStudyConfigJson(this, null)
            ).offlineBlockRecents
        ) {
            // Auto-engage OS kiosk Lock Task Mode when Mindful is Device Owner
            tryEnterLockTask(allowScreenPinning = false)
        }
    }

    override fun onPause() {
        isForeground = false
        handler.removeCallbacks(ticker)
        setBottomTouchShield(false)
        super.onPause()
    }

    override fun onDestroy() {
        isForeground = false
        if (::multiWindowGuard.isInitialized) multiWindowGuard.dispose()
        setBottomTouchShield(false)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
            setBottomTouchShield(shouldShowBottomShield())
            findViewById<View>(R.id.blackout_root)?.let { applyGestureExclusion(it) }
        }
    }

    private fun shouldShowBottomShield(): Boolean {
        val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(this, null))
        return if (mode == MODE_OFFLINE) {
            cfg.offlineBlockRecents &&
                SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L &&
                SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) <= 0L
        } else {
            cfg.focusBlackoutLauncherEnabled && SharedPrefsHelper.isFocusSessionActive(this)
        }
    }

    private fun setBottomTouchShield(show: Boolean) {
        runCatching {
            val svc = com.mindful.android.services.accessibility.MindfulAccessibilityService::class.java
            if (com.mindful.android.utils.Utils.isServiceRunning(this, svc)) {
                startService(
                    Intent(applicationContext, svc)
                        .setAction(com.mindful.android.services.accessibility.MindfulAccessibilityService.ACTION_SET_BOTTOM_SHIELD)
                        .putExtra(com.mindful.android.services.accessibility.MindfulAccessibilityService.EXTRA_SHOW_BOTTOM_SHIELD, show)
                )
            }
        }
    }

    private fun updatePinButtonVisibility() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val showPin = !dpm.isDeviceOwnerApp(packageName) &&
            am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE
        pinBtn.visibility = if (showPin) View.VISIBLE else View.GONE
    }

    private fun applyGestureExclusion(root: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val w = root.width
            val h = root.height
            if (w <= 0 || h <= 0) return
            val edgePx = (48 * resources.displayMetrics.density).toInt()
            val bottomPx = (72 * resources.displayMetrics.density).toInt()
            root.systemGestureExclusionRects = listOf(
                android.graphics.Rect(0, h - bottomPx, w, h),
                android.graphics.Rect(0, h - edgePx * 4, edgePx, h),
                android.graphics.Rect(w - edgePx, h - edgePx * 4, w, h),
            )
        }
    }

    private fun applyImmersiveFullscreen() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
    }

    private fun getActiveAllowlist(): Set<String> {
        val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(this, null))
        return if (mode == MODE_OFFLINE) {
            SharedPrefsHelper.getOfflineLearningAllowlist(this)
                .ifEmpty { cfg.offlineLearningAllowlist }
        } else {
            val blocked = SharedPrefsHelper.getFocusSessionDistractingApps(this)
            cfg.offlineLearningAllowlist.filterNot { it in blocked }.toSet()
        }
    }

    private var lastDockKey: String = ""

    private fun populateDock() {
        val cfg = StudyConfig.fromJson(SharedPrefsHelper.getSetStudyConfigJson(this, null))
        val mandatoryActive = cfg.activeStudyScheduleAt(System.currentTimeMillis()) != null
        val allowlist = getActiveAllowlist()
            .filter {
                it != packageName &&
                    it != AppConstants.REMOVED_PACKAGE &&
                    it != AppConstants.TETHERING_PACKAGE &&
                    !(mandatoryActive && it == AppConstants.PLAY_STORE_PACKAGE)
            }
            .sorted()
        val dockKey = "$mode|${allowlist.joinToString(",")}"
        if (dockKey == lastDockKey && dockContainer.childCount > 0) return
        lastDockKey = dockKey

        dockContainer.removeAllViews()
        val pm = packageManager
        val inflater = LayoutInflater.from(this)

        val resolvedApps = allowlist.mapNotNull { pkg ->
            runCatching {
                val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
                val appInfo = pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
                val label = pm.getApplicationLabel(appInfo).toString().trim()
                // Never show raw `.com.` package repositories as app names
                if (AppUtils.isRawPackageName(label)) return@mapNotNull null
                val icon = pm.getApplicationIcon(appInfo)
                Triple(pkg, label, icon to launchIntent)
            }.getOrNull()
        }.sortedBy { it.second.lowercase(Locale.ROOT) }

        if (resolvedApps.isEmpty()) {
            dockScroll.visibility = View.GONE
            emptyDockBtn.visibility = View.VISIBLE
            return
        }

        dockScroll.visibility = View.VISIBLE
        emptyDockBtn.visibility = View.GONE

        resolvedApps.forEach { (pkg, label, iconAndIntent) ->
            val (icon, launchIntent) = iconAndIntent
            val itemView = inflater.inflate(R.layout.item_blackout_app, dockContainer, false)
            itemView.findViewById<ImageView>(R.id.blackout_app_icon).setImageDrawable(icon)
            itemView.findViewById<TextView>(R.id.blackout_app_label).text = label
            itemView.setOnClickListener {
                launchAllowedApp(pkg, launchIntent)
            }
            dockContainer.addView(itemView)
        }
    }

    private fun launchAllowedApp(pkg: String, launchIntent: Intent) {
        try {
            com.mindful.android.services.accessibility.MindfulAccessibilityService.grantNavigationGraceStatic(2_000L)
            // Keep Device Owner allowlist synced so launching dock apps stays inside Lock Task Mode
            syncDeviceOwnerLockTaskPackages()
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(launchIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch dock app $pkg", e)
            Toast.makeText(this, "Could not open app.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateTimerAndCheckExpiry() {
        if (mode == MODE_OFFLINE) {
            val remainingMs = SharedPrefsHelper.getOfflineLearningRemainingMs(this)
            val pauseRemainingMs = SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this)
            if (remainingMs <= 0L) {
                OfflineLearningExpiryReceiver.finish(this)
                refreshTrackerService()
                exitLockTaskAndFinish()
                return
            }
            if (pauseRemainingMs > 0L) {
                timerText.text = formatHms((pauseRemainingMs + 999L) / 1000L)
                modeLabel.text = "EMERGENCY PAUSE"
                emergencyLabel.text = "Resume Offline Mode"
                return
            }
            modeLabel.text = "OFFLINE MODE"
            emergencyLabel.text = "Emergency (5 min)"
            timerText.text = formatHms((remainingMs + 999L) / 1000L)
        } else {
            if (!SharedPrefsHelper.isFocusSessionActive(this)) {
                exitLockTaskAndFinish()
                return
            }
            modeLabel.text = "FOCUS MODE"
            emergencyLabel.text = "Emergency (5 min)"
            val startWall = SharedPrefsHelper.getFocusSessionStartWallMs(this)
            val durationSecs = SharedPrefsHelper.getFocusSessionDurationSecs(this)
            val elapsedSecs = if (startWall > 0L) {
                ((System.currentTimeMillis() - startWall) / 1000L).coerceAtLeast(0L)
            } else {
                0L
            }
            val displaySecs = if (durationSecs > 0) {
                (durationSecs - elapsedSecs).coerceAtLeast(0L)
            } else {
                elapsedSecs
            }
            timerText.text = formatHms(displaySecs)
        }
    }

    private fun formatHms(totalSecs: Long): String {
        val h = totalSecs / 3600L
        val m = (totalSecs % 3600L) / 60L
        val s = totalSecs % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun onEmergencyClicked() {
        // If already inside an offline emergency pause, button lets user resume early
        if (mode == MODE_OFFLINE && SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(this) > 0L) {
            SharedPrefsHelper.clearOfflineEmergencyPause(this)
            refreshTrackerService()
            updateTimerAndCheckExpiry()
            return
        }

        if (SharedPrefsHelper.isInvincibleModeRestrictingNow(this)) {
            Toast.makeText(
                this,
                "Emergency pause is locked during Invincible Mode.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val todayKey = DateTimeUtils.todayDateKey()
        val passesLeft = SharedPrefsHelper.getEmergencyPassesLeft(this, todayKey)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Emergency (5 min)")
            .setMessage(
                if (passesLeft > 0) {
                    "Use 1 emergency pass ($passesLeft left today) to pause restrictions for 5 minutes?"
                } else {
                    "No emergency passes left today. You can still return to Mindful settings."
                }
            )
            .apply {
                if (passesLeft > 0) {
                    setPositiveButton("Pause 5 min") { _, _ ->
                        activateFiveMinuteEmergency(todayKey)
                    }
                }
                setNeutralButton("Open Mindful") { _, _ ->
                    openMindfulApp()
                }
                setNegativeButton("Cancel", null)
            }
            .show()
    }

    private fun activateFiveMinuteEmergency(todayKey: String) {
        if (SharedPrefsHelper.isInvincibleModeRestrictingNow(this)) {
            Toast.makeText(this, "Locked during Invincible Mode.", Toast.LENGTH_LONG).show()
            return
        }
        if (mode == MODE_OFFLINE) {
            if (!SharedPrefsHelper.consumeEmergencyPass(this, todayKey)) {
                Toast.makeText(this, "No emergency passes left today.", Toast.LENGTH_SHORT).show()
                return
            }
            SharedPrefsHelper.setOfflineEmergencyPause(this, EMERGENCY_PAUSE_MS)
            refreshTrackerService()
            exitLockTaskAndFinish()
        } else {
            val intent = Intent(this, EmergencyPauseService::class.java).apply {
                action = ServiceBinder.ACTION_START_MINDFUL_SERVICE
            }
            runCatching { startService(intent) }
                .onSuccess {
                    Toast.makeText(this, "Emergency 5-minute pause started.", Toast.LENGTH_SHORT).show()
                    exitLockTaskAndFinish()
                }
                .onFailure {
                    Toast.makeText(this, "Could not start emergency pause.", Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun openMindfulApp() {
        com.mindful.android.services.accessibility.MindfulAccessibilityService.grantNavigationGraceStatic(2_000L)
        val uri = if (mode == MODE_OFFLINE) {
            "com.mindful.android://open/study?tab=1"
        } else {
            "com.mindful.android://open/activeSession"
        }
        syncDeviceOwnerLockTaskPackages()
        startActivity(AppUtils.getIntentForMindfulUri(this, uri))
    }

    private fun syncDeviceOwnerLockTaskPackages() {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isDeviceOwnerApp(packageName)) return
        val admin = ComponentName(this, DeviceAdminReceiver::class.java)
        val packages = (getActiveAllowlist() + packageName).toTypedArray()
        runCatching {
            dpm.setLockTaskPackages(admin, packages)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            }
        }.onFailure {
            Log.w(TAG, "Unable to update lock task packages", it)
        }
    }

    private fun tryEnterLockTask(allowScreenPinning: Boolean) {
        val dpm = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (am.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE) return

        if (dpm.isDeviceOwnerApp(packageName)) {
            syncDeviceOwnerLockTaskPackages()
            runCatching {
                startLockTask()
                isLockTaskActiveByUs = true
            }.onFailure { Log.w(TAG, "Failed to start DO lock task", it) }
        } else if (allowScreenPinning) {
            runCatching {
                startLockTask()
                isLockTaskActiveByUs = true
            }.onFailure { Log.w(TAG, "Failed to start screen pinning", it) }
        }
    }

    private fun exitLockTaskAndFinish() {
        if (isLockTaskActiveByUs) {
            runCatching { stopLockTask() }
            isLockTaskActiveByUs = false
        }
        finish()
    }

    private fun refreshTrackerService() {
        val conn = SafeServiceConnection(this, MindfulTrackerService::class.java)
        conn.setOnConnectedCallback { service ->
            service.refreshStudyConfig()
            conn.unBindService()
        }
        conn.startAndBind()
    }
}
