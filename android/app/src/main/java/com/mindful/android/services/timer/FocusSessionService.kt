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
package com.mindful.android.services.timer

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.quicksettings.TileService
import android.util.Log
import com.mindful.android.AppConstants.FOCUS_SESSION_SERVICE_NOTIFICATION_ID
import com.mindful.android.R
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.generics.SafeServiceConnection
import com.mindful.android.generics.ServiceBinder
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.device.NotificationHelper.FOCUS_CHANNEL_ID
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.models.FocusSession
import com.mindful.android.models.PomodoroState
import com.mindful.android.services.accessibility.MindfulAccessibilityService
import com.mindful.android.services.quickTiles.FocusQuickTileService
import com.mindful.android.services.tracking.MindfulTrackerService
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.DateTimeUtils
import com.mindful.android.utils.ThreadUtils
import java.util.Calendar
import kotlin.math.max

class FocusSessionService : Service() {
    companion object {
        private const val TAG = "Mindful.FocusSessionService"
        const val ACTION_RESTORE = "com.mindful.android.action.RESTORE_FOCUS"

        fun savedSession(context: Context): FocusSession? {
            if (!SharedPrefsHelper.isFocusSessionActive(context)) return null
            val saved = FocusSession(
                startTimeMsEpoch = SharedPrefsHelper.getFocusSessionStartWallMs(context),
                durationSecs = SharedPrefsHelper.getFocusSessionDurationSecs(context),
                distractingApps = SharedPrefsHelper.getFocusSessionDistractingApps(context),
                toggleDnd = DndWakeLock.FOCUS_MODE in SharedPrefsHelper.getDndClaims(context),
            )
            val linked = runCatching {
                FocusSession.fromJson(SharedPrefsHelper.getSetPomodoroFocusSessionJson(context))
            }.getOrNull()
            val cycle = if (linked?.startTimeMsEpoch == saved.startTimeMsEpoch) {
                PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(context, null))
                    ?: return null
            } else null
            return saved.takeIf { it.canResumeAt(System.currentTimeMillis(), cycle) }
        }

        fun clearSavedSession(context: Context) {
            SharedPrefsHelper.setFocusSessionMeta(context, active = false)
            SharedPrefsHelper.getSetPomodoroFocusSessionJson(context, "")
            NotificationHelper.toggleDnd(context, DndWakeLock.FOCUS_MODE, false)
            MindfulAccessibilityService.isFocusWorkPhaseActive = false
        }
    }

    private val mBinder = ServiceBinder(this@FocusSessionService)
    private lateinit var mTrackerServiceConn: SafeServiceConnection<MindfulTrackerService>
    private lateinit var mNotificationTimer: NotificationTimer


    private var session: FocusSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private val abandonUnboundStart = Runnable { if (session == null) stopSelf() }
    @Volatile private var isPomodoroSession = false
    @Volatile private var lastBreakState = false
    private var warnedFiveMin = false
    private var warnedOneMin = false
    private var lastDriftPulseElapsedMins = 0
    @Volatile private var cachedStudyConfig = com.mindful.android.models.StudyConfig()

    private fun notifyAccessibilityFloatingTools() {
        runCatching {
            val svc = MindfulAccessibilityService::class.java
            if (com.mindful.android.utils.Utils.isServiceRunning(this, svc)) {
                startService(
                    Intent(applicationContext, svc)
                        .setAction(MindfulAccessibilityService.ACTION_SYNC_FLOATING_TOOLS)
                )
            }
        }
    }

    override fun onCreate() {
        mTrackerServiceConn = SafeServiceConnection(
            context = this,
            serviceClass = MindfulTrackerService::class.java
        )
        super.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ServiceBinder.ACTION_START_MINDFUL_SERVICE) {
            // startForegroundService() must receive a notification even if the bind
            // callback is delayed or the caller disappears before sending a session.
            if (session == null) {
                try {
                    startForeground(
                        FOCUS_SESSION_SERVICE_NOTIFICATION_ID,
                        NotificationHelper.buildFgServiceNotification(this, getString(R.string.focus_session_notification_title))
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Unable to promote Focus service", e)
                    stopSelf()
                    return START_NOT_STICKY
                }
                handler.removeCallbacks(abandonUnboundStart)
                handler.postDelayed(abandonUnboundStart, 5_000L)
            }
            return START_STICKY
        }
        // Boot and sticky restarts have no Flutter client to deliver the session.
        if (intent == null || intent.action == ACTION_RESTORE) {
            if (session != null) return START_STICKY
            val saved = savedSession(this)
            if (saved != null) {
                startFocusSession(saved)
                return START_STICKY
            }
        }

        stopSelf()
        return START_NOT_STICKY
    }


    /**
     * Starts a countdown timer for a focus session. Configures notifications to show the remaining time
     * and handles DND mode if needed.
     */
    fun startFocusSession(focusSession: FocusSession) {
        if (session != null) {
            updateFocusSession(focusSession)
            return
        }
        handler.removeCallbacks(abandonUnboundStart)
        try {
            if (SharedPrefsHelper.getOfflineLearningRemainingMs(this) > 0L) {
                Log.w(TAG, "startFocusSession: Blocked because Offline Learning mode is active")
                stopSelf()
                return
            }
            val pomodoro = PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(this, null))
            val linkedPomodoro = pomodoro != null && pomodoro.phase != "idle" &&
                pomodoro.matchesFocusSession(focusSession)
            val studyCfg = com.mindful.android.models.StudyConfig.fromJson(
                SharedPrefsHelper.getSetStudyConfigJson(this, null)
            )
            cachedStudyConfig = studyCfg
            warnedFiveMin = false
            warnedOneMin = false
            lastDriftPulseElapsedMins = 0
            // Timed focus, DND and mandatory schedules still need a running
            // session when the selected profile has no distracting apps.
            session = focusSession
            isPomodoroSession = linkedPomodoro
            SharedPrefsHelper.setFocusSessionMeta(
                this,
                active = true,
                startWallMs = focusSession.startTimeMsEpoch,
                durationSecs = focusSession.durationSecs,
                distractingApps = focusSession.distractingApps,
            )
            if (isPomodoroSession) {
                SharedPrefsHelper.getSetPomodoroFocusSessionJson(this, focusSession.toJson())
            }
            lastBreakState = isPomodoroSession &&
                pomodoro?.reconcile(System.currentTimeMillis())?.phase == "breakTime"
            initializeSessionTimer(focusSession)

            startForeground(
                FOCUS_SESSION_SERVICE_NOTIFICATION_ID,
                mNotificationTimer.getInitialNotification
            )

            /// Start and bind tracking service
            MindfulAccessibilityService.isFocusWorkPhaseActive = !lastBreakState
            notifyAccessibilityFloatingTools()
            mTrackerServiceConn.setOnConnectedCallback { service: MindfulTrackerService ->
                val current = session ?: return@setOnConnectedCallback
                service.getRestrictionManager.setFocusSessionActive(true)
                service.getRestrictionManager.setFocusOnBreak(lastBreakState)
                service.getRestrictionManager.updateFocusedApps(
                    current.distractingApps
                )
                service.getLaunchTrackingManager.reInvokeLastLaunchEvent()
            }
            mTrackerServiceConn.startAndBind()

            // Toggle DND according to the session configurations
            if (focusSession.toggleDnd) NotificationHelper.toggleDnd(
                this,
                DndWakeLock.FOCUS_MODE,
                true
            )

            mNotificationTimer.startTimer()

            /// Update focus quick tile
            TileService.requestListeningState(
                this,
                ComponentName(this, FocusQuickTileService::class.java)
            )
            Log.d(TAG, "startFocusSession: FOCUS service started successfully")
        } catch (e: Exception) {
            Log.d(TAG, "startFocusSession: Failed to start FOCUS service", e)
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
            stopSelf()
        }
    }

    private fun initializeSessionTimer(session: FocusSession) {
        val isFiniteSession = session.durationSecs > 0
        val elapsedTimeMs = System.currentTimeMillis() - session.startTimeMsEpoch

        val timerDuration: Long = if (isFiniteSession) {
            session.durationSecs.toLong()
        } else {
            val cal = DateTimeUtils.todToTodayCal(0)
            cal.add(Calendar.DAY_OF_MONTH, 1)
            cal.timeInMillis / 1000L
        }


        mNotificationTimer = NotificationTimer(
            context = this,
            ongoingPendingIntent = AppUtils.getPendingIntentForMindfulUri(
                this,
                "com.mindful.android://open/activeSession"
            ),
            finishedPendingIntent = AppUtils.getPendingIntentForMindfulUri(
                this,
                "com.mindful.android://open/focus?tab=1"
            ),
            isFinite = isFiniteSession,
            title = getString(R.string.focus_session_notification_title),
            timerDurationSeconds = timerDuration,
            alreadyElapsedTimeSecond = max(0, elapsedTimeMs / 1000L),
            notificationId = FOCUS_SESSION_SERVICE_NOTIFICATION_ID,
            notificationChannelId = FOCUS_CHANNEL_ID,
            onTicked = { remainingTime ->
                // The Android timer advances breaks even if Flutter is backgrounded.
                if (isPomodoroSession) {
                    val current = PomodoroState.fromJson(SharedPrefsHelper.getSetPomodoroStateJson(this, null))
                        ?.reconcile(System.currentTimeMillis())
                    val onBreak = current?.phase == "breakTime"
                    if (onBreak != lastBreakState) {
                        ThreadUtils.runOnMainThread { setPomodoroBreak(onBreak) }
                    }
                }
                val cfg = cachedStudyConfig
                // Gentle ADHD-I Transition Warnings (5m and 1m before end)
                if (isFiniteSession && cfg.transitionWarningsEnabled && !lastBreakState) {
                    if (remainingTime in 296..300 && !warnedFiveMin) {
                        warnedFiveMin = true
                        ThreadUtils.runOnMainThread {
                            com.mindful.android.utils.Utils.vibrateDevice(this, 35L)
                            android.widget.Toast.makeText(
                                this,
                                "Gentle heads-up: 5 minutes left in this focus block.",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else if (remainingTime in 56..60 && !warnedOneMin) {
                        warnedOneMin = true
                        ThreadUtils.runOnMainThread {
                            com.mindful.android.utils.Utils.vibrateDevice(this, 35L)
                            android.widget.Toast.makeText(
                                this,
                                "1 minute left — wrap up smoothly and save your place.",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                // Optional Anti-Drift Pulse to gently notice daydream drift
                if (cfg.antiDriftPulseEnabled && !lastBreakState) {
                    val elapsedMins = ((System.currentTimeMillis() - session.startTimeMsEpoch) / 60_000L).toInt()
                    val interval = cfg.antiDriftPulseMins.coerceIn(10, 45)
                    if (elapsedMins >= interval && elapsedMins - lastDriftPulseElapsedMins >= interval) {
                        lastDriftPulseElapsedMins = elapsedMins
                        ThreadUtils.runOnMainThread {
                            com.mindful.android.utils.Utils.vibrateDevice(this, 25L)
                            android.widget.Toast.makeText(
                                this,
                                "Gentle check-in: still on your one step?",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                getString(
                    if (isFiniteSession) R.string.focus_session_notification_info
                    else R.string.focus_session_infinite_notification_info,
                    DateTimeUtils.secondsToTimeStr(remainingTime)
                )
            },
            onFinished = { getString(R.string.focus_session_success_notification_info) },
            onDispose = {
                ThreadUtils.runOnMainThread {
                    // A delayed callback from the previous timer must not
                    // tear down a newer session on the same bound service.
                    val active = this@FocusSessionService.session
                    if (active == null || active.startTimeMsEpoch == session.startTimeMsEpoch) {
                        releaseSessionRestrictions()
                        stopSelf()
                    }
                }
            },
        )
    }


    fun updateFocusSession(session: FocusSession): Boolean {
        val current = this.session
        if (current == null) {
            startFocusSession(session)
            return true
        }
        if (session.startTimeMsEpoch != current.startTimeMsEpoch ||
                session.durationSecs != current.durationSecs ||
                (SharedPrefsHelper.isInvincibleModeRestrictingNow(this) &&
                    !session.distractingApps.containsAll(current.distractingApps))) return false
        val updated = current.copy(distractingApps = session.distractingApps)
        this.session = updated
        SharedPrefsHelper.setFocusSessionMeta(
            this,
            active = true,
            startWallMs = updated.startTimeMsEpoch,
            durationSecs = updated.durationSecs,
            distractingApps = updated.distractingApps,
        )
        if (isPomodoroSession) {
            SharedPrefsHelper.getSetPomodoroFocusSessionJson(this, updated.toJson())
        }
        mTrackerServiceConn.service?.getRestrictionManager?.updateFocusedApps(session.distractingApps)
        mTrackerServiceConn.service?.getLaunchTrackingManager?.reInvokeLastLaunchEvent()
        Log.d(
            TAG,
            "updateDistractingApps: Focus session's distracting app's list updated successfully"
        )
        return true
    }

    /**
     * Toggles Pomodoro break state: relaxes session-level app blocking and Chrome Study Allowlist
     * while preserving independent daily limits, launch limits, bedtime, and offline lockout.
     */
    fun setPomodoroBreak(onBreak: Boolean) {
        if (!isPomodoroSession || lastBreakState == onBreak) return
        lastBreakState = onBreak
        MindfulAccessibilityService.isFocusWorkPhaseActive = !onBreak
        mTrackerServiceConn.service?.let { tracker ->
            tracker.getRestrictionManager.setFocusOnBreak(onBreak)
            tracker.getLaunchTrackingManager.reInvokeLastLaunchEvent()
        }
        Log.d(TAG, "setPomodoroBreak: onBreak=$onBreak")
    }


    fun giveUpOrStopFocusSession(isTheSessionSuccessful: Boolean) {
        releaseSessionRestrictions()
        if (!::mNotificationTimer.isInitialized) {
            stopSelf()
            return
        }
        mNotificationTimer.forceDisposeTimer(
            getString(
                if (isTheSessionSuccessful) R.string.focus_session_success_notification_info
                else R.string.focus_session_giveup_notification_info
            )
        )
    }


    private fun releaseSessionRestrictions() {
        clearSavedSession(this)
        session = null
        isPomodoroSession = false
        notifyAccessibilityFloatingTools()
        mTrackerServiceConn.service?.let { tracker ->
            tracker.getRestrictionManager.setFocusSessionActive(false)
            tracker.getRestrictionManager.setFocusOnBreak(false)
            tracker.getRestrictionManager.updateFocusedApps(null)
            tracker.getLaunchTrackingManager.reInvokeLastLaunchEvent()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::mNotificationTimer.isInitialized) mNotificationTimer.cancelTimer()
        releaseSessionRestrictions()
        mTrackerServiceConn.unBindService()
        stopForeground(STOP_FOREGROUND_REMOVE)
        Log.d(TAG, "onDestroy: FOCUS service destroyed successfully")

        /// Update focus quick tile
        TileService.requestListeningState(
            this,
            ComponentName(this, FocusQuickTileService::class.java)
        )
        super.onDestroy()
    }


    override fun onBind(intent: Intent): IBinder? {
        return if (intent.action == ServiceBinder.ACTION_BIND_TO_MINDFUL) mBinder
        else null
    }

}
