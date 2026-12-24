package com.mindful.android.services.accessibility

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.mindful.android.BlackoutLauncherActivity
import com.mindful.android.R
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.PomodoroState
import com.mindful.android.models.StudyConfig
import com.mindful.android.utils.AppUtils
import com.mindful.android.widgets.DailyTodoWidgetProvider
import java.util.Locale
import kotlin.math.abs

/**
 * Manages optional draggable Accessibility-overlay bubbles during Focus / Offline modes.
 * Zero idle CPU: the 1-second timer tick stops completely whenever no Focus/Offline
 * session is running (or when the timer bubble is disabled/hidden).
 */
class FocusFloatingToolsManager(private val context: Context) {
    companion object {
        private const val TAG = "Mindful.FloatingTools"
        private const val TIMER_POS_KEY = "floating_timer_pos"
        private const val DUMP_POS_KEY = "floating_dump_pos"
        private const val DRAG_THRESHOLD_PX = 14f
    }

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var timerView: View? = null
    private var timerParams: WindowManager.LayoutParams? = null
    private var dumpBubbleView: View? = null
    private var dumpBubbleParams: WindowManager.LayoutParams? = null
    private var dumpPanelView: View? = null

    @Volatile private var currentConfig: StudyConfig = StudyConfig()
    @Volatile private var cachedPomodoro: PomodoroState? = null
    @Volatile private var disposed = false
    private var tickerScheduled = false

    private val ticker = object : Runnable {
        override fun run() {
            tickerScheduled = false
            if (disposed) return
            val keepTicking = syncOverlays()
            if (keepTicking) {
                tickerScheduled = true
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    fun start(config: StudyConfig) {
        currentConfig = config
        refreshPomodoroCache()
        scheduleSync()
    }

    fun updateConfig(config: StudyConfig) {
        currentConfig = config
        scheduleSync()
    }

    fun notifyStateChanged() {
        refreshPomodoroCache()
        scheduleSync()
    }

    private fun refreshPomodoroCache() {
        cachedPomodoro = PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
    }

    private fun scheduleSync() {
        mainHandler.post {
            if (disposed) return@post
            mainHandler.removeCallbacks(ticker)
            tickerScheduled = false
            val keepTicking = syncOverlays()
            if (keepTicking && !tickerScheduled) {
                tickerScheduled = true
                mainHandler.postDelayed(ticker, 1000L)
            }
        }
    }

    fun dispose() {
        disposed = true
        mainHandler.removeCallbacksAndMessages(null)
        tickerScheduled = false
        mainHandler.post {
            removeViewSafe(timerView)
            timerView = null
            timerParams = null
            removeViewSafe(dumpBubbleView)
            dumpBubbleView = null
            dumpBubbleParams = null
            closeDumpPanel()
        }
    }

    /** Returns true only when an active timer bubble needs 1-second updates. */
    private fun syncOverlays(): Boolean {
        if (disposed) return false
        val cfg = currentConfig
        val offlineActive = SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(context) <= 0L
        val focusActive = SharedPrefsHelper.isFocusSessionActive(context)
        val hideForBlackout = BlackoutLauncherActivity.isForeground
        val shouldShowAny = (offlineActive || focusActive) && !hideForBlackout

        val showingTimer = shouldShowAny && cfg.floatingTimerEnabled
        if (showingTimer) {
            ensureTimerBubble()
            updateTimerText(offlineActive)
        } else {
            removeViewSafe(timerView)
            timerView = null
            timerParams = null
        }

        if (shouldShowAny && cfg.floatingBrainDumpEnabled) {
            ensureDumpBubble()
        } else {
            removeViewSafe(dumpBubbleView)
            dumpBubbleView = null
            dumpBubbleParams = null
            closeDumpPanel()
        }

        // Only keep the 1s tick alive while a session is active AND timer is shown
        return showingTimer
    }

    private fun makeOverlayParams(x: Int, y: Int, focusable: Boolean = false): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun ensureTimerBubble() {
        if (timerView != null) return
        runCatching {
            val density = context.resources.displayMetrics.density
            val screenW = context.resources.displayMetrics.widthPixels
            val saved = SharedPrefsHelper.getFloatingBubblePos(context, TIMER_POS_KEY)
            val initX = saved?.first ?: (screenW - (110 * density).toInt()).coerceAtLeast(16)
            val initY = saved?.second ?: (120 * density).toInt()

            val view = LayoutInflater.from(context).inflate(R.layout.floating_timer_bubble, null)
            val params = makeOverlayParams(initX, initY, focusable = false)
            attachDraggableTouch(
                view = view,
                params = params,
                posKey = TIMER_POS_KEY,
                onTap = { openActiveFocusScreen() },
            )
            wm.addView(view, params)
            timerView = view
            timerParams = params
        }.onFailure {
            Log.w(TAG, "Unable to attach floating timer bubble", it)
        }
    }

    private fun ensureDumpBubble() {
        if (dumpBubbleView != null) return
        runCatching {
            val density = context.resources.displayMetrics.density
            val screenW = context.resources.displayMetrics.widthPixels
            val saved = SharedPrefsHelper.getFloatingBubblePos(context, DUMP_POS_KEY)
            val initX = saved?.first ?: (screenW - (110 * density).toInt()).coerceAtLeast(16)
            val initY = saved?.second ?: (176 * density).toInt()

            val view = LayoutInflater.from(context).inflate(R.layout.floating_brain_dump_bubble, null)
            val params = makeOverlayParams(initX, initY, focusable = false)
            attachDraggableTouch(
                view = view,
                params = params,
                posKey = DUMP_POS_KEY,
                onTap = { toggleDumpPanel() },
            )
            wm.addView(view, params)
            dumpBubbleView = view
            dumpBubbleParams = params
        }.onFailure {
            Log.w(TAG, "Unable to attach floating brain dump bubble", it)
        }
    }

    private fun updateTimerText(offlineActive: Boolean) {
        val textView = timerView?.findViewById<TextView>(R.id.floating_timer_text) ?: return
        val displaySecs: Long = if (offlineActive) {
            (SharedPrefsHelper.getOfflineLearningRemainingMs(context) + 999L) / 1000L
        } else {
            val pomo = cachedPomodoro?.reconcile(System.currentTimeMillis())
            if (pomo != null && pomo.isRunning && pomo.phaseEndEpochMs > 0L) {
                ((pomo.phaseEndEpochMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            } else {
                val startWall = SharedPrefsHelper.getFocusSessionStartWallMs(context)
                val durationSecs = SharedPrefsHelper.getFocusSessionDurationSecs(context)
                val elapsed = if (startWall > 0L) {
                    ((System.currentTimeMillis() - startWall) / 1000L).coerceAtLeast(0L)
                } else 0L
                if (durationSecs > 0) (durationSecs - elapsed).coerceAtLeast(0L) else elapsed
            }
        }
        val h = displaySecs / 3600L
        val m = (displaySecs % 3600L) / 60L
        val s = displaySecs % 60L
        textView.text = if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    private fun openActiveFocusScreen() {
        MindfulAccessibilityService.grantNavigationGraceStatic(2_000L)
        val offlineActive = SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L &&
            SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(context) <= 0L
        val intent = if (offlineActive) {
            BlackoutLauncherActivity.createIntent(context, BlackoutLauncherActivity.MODE_OFFLINE)
        } else {
            AppUtils.getIntentForMindfulUri(context, "com.mindful.android://open/activeSession")
        }
        AppUtils.launchActivitySafely(context, intent)
    }

    private fun toggleDumpPanel() {
        if (dumpPanelView != null) {
            closeDumpPanel()
            return
        }
        runCatching {
            val view = LayoutInflater.from(context).inflate(R.layout.floating_brain_dump_panel, null)
            val input = view.findViewById<EditText>(R.id.floating_dump_input)
            val cancelBtn = view.findViewById<Button>(R.id.floating_dump_cancel_btn)
            val saveBtn = view.findViewById<Button>(R.id.floating_dump_save_btn)
            val tagIdea = view.findViewById<TextView>(R.id.floating_dump_tag_idea)
            val tagMistake = view.findViewById<TextView>(R.id.floating_dump_tag_mistake)
            val tagKanji = view.findViewById<TextView>(R.id.floating_dump_tag_kanji)

            var selectedTag = "Idea"
            fun updateTagChips() {
                val activeBg = R.drawable.bg_blackout_pill
                val inactiveBg = R.drawable.bg_blackout_dock
                val activeColor = Color.WHITE
                val inactiveColor = Color.parseColor("#CBD5E1")
                listOf("Idea" to tagIdea, "Mistake" to tagMistake, "Kanji" to tagKanji).forEach { (tag, chip) ->
                    val active = tag == selectedTag
                    chip.setBackgroundResource(if (active) activeBg else inactiveBg)
                    chip.setTextColor(if (active) activeColor else inactiveColor)
                }
            }
            tagIdea.setOnClickListener { selectedTag = "Idea"; updateTagChips() }
            tagMistake.setOnClickListener { selectedTag = "Mistake"; updateTagChips() }
            tagKanji.setOnClickListener { selectedTag = "Kanji"; updateTagChips() }

            cancelBtn.setOnClickListener { closeDumpPanel() }
            saveBtn.setOnClickListener {
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) {
                    closeDumpPanel()
                    return@setOnClickListener
                }
                val saved = SharedPrefsHelper.appendBrainDumpItemAndAwardXp(context, text, selectedTag)
                if (saved) {
                    DailyTodoWidgetProvider.refreshAll(context)
                    Toast.makeText(
                        context,
                        "Saved under $selectedTag (+5 XP). Back gently when ready.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                closeDumpPanel()
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                y = (90 * context.resources.displayMetrics.density).toInt()
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
            }
            wm.addView(view, params)
            dumpPanelView = view
            input.requestFocus()
            mainHandler.postDelayed({
                runCatching {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
                }
            }, 120L)
        }.onFailure {
            Log.w(TAG, "Unable to open brain dump panel", it)
        }
    }

    private fun closeDumpPanel() {
        val panel = dumpPanelView ?: return
        dumpPanelView = null
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(panel.windowToken, 0)
        }
        removeViewSafe(panel)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDraggableTouch(
        view: View,
        params: WindowManager.LayoutParams,
        posKey: String,
        onTap: () -> Unit,
    ) {
        var initialX = 0
        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > DRAG_THRESHOLD_PX || abs(dy) > DRAG_THRESHOLD_PX) {
                        moved = true
                    }
                    if (moved) {
                        val metrics = context.resources.displayMetrics
                        val maxX = (metrics.widthPixels - view.width).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - view.height).coerceAtLeast(0)
                        params.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        params.y = (initialY + dy.toInt()).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(view, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        SharedPrefsHelper.saveFloatingBubblePos(context, posKey, params.x, params.y)
                    } else {
                        onTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun removeViewSafe(view: View?) {
        view ?: return
        runCatching { wm.removeViewImmediate(view) }
    }
}
