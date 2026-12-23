package com.mindful.android.services.tracking

import android.app.Service.USAGE_STATS_SERVICE
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.mindful.android.AppConstants
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.enums.RestrictionType
import com.mindful.android.helpers.device.AnkiHelper
import com.mindful.android.helpers.device.NotificationHelper
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.helpers.usages.ScreenUsageHelper
import com.mindful.android.models.AppRestriction
import com.mindful.android.models.RestrictionGroup
import com.mindful.android.models.RestrictionState
import com.mindful.android.models.StudyConfig
import com.mindful.android.utils.DateTimeUtils

class RestrictionManager(
    private val context: Context,
    private val stopIfNoUsage: () -> Unit,
    private val usageStatsManager: UsageStatsManager = context.getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager,
) {
    private val TAG = "Mindful.RestrictionManager"

    val isIdle: Boolean
        get() = focusedApps.isEmpty()
                && bedtimeApps.isEmpty()
                && appsRestrictions.isEmpty()
                && restrictionGroups.isEmpty()
                && !isOfflineLearningActive()
                && !isMorningAnkiLocked()
                && !isScheduledChatActive()

    // Restrictions
    private var appsRestrictions = HashMap<String, AppRestriction>()
    private var restrictionGroups = HashMap<Int, RestrictionGroup>()

    // Focus & Break
    private var focusedApps = setOf<String>()
    private var isFocusOnBreak = false
    private var bedtimeApps = setOf<String>()

    // Study config (chat windows, morning Anki, etc.)
    private var studyConfig = StudyConfig.fromJson(
        SharedPrefsHelper.getSetStudyConfigJson(context, null)
    )

    // Persistent launch-count cache (date-keyed so service restarts don't reset it)
    private var launchCountDateKey = DateTimeUtils.todayDateKey()
    private val appsLaunchCount: HashMap<String, Int> =
        SharedPrefsHelper.loadAppsLaunchCount(context, launchCountDateKey)
    val getAppsLaunchCount: HashMap<String, Int> get() = appsLaunchCount

    private val alreadyRestrictedApps = HashMap<String, RestrictionState>(0)
    private val alreadyRestrictedGroups = HashMap<Int, RestrictionState>(0)

    fun refreshStudyConfig() {
        studyConfig = StudyConfig.fromJson(
            SharedPrefsHelper.getSetStudyConfigJson(context, null)
        )
        stopIfNoUsage.invoke()
    }

    fun setFocusOnBreak(onBreak: Boolean) {
        isFocusOnBreak = onBreak
        Log.d(TAG, "setFocusOnBreak: Pomodoro break mode = $onBreak")
    }

    fun isOfflineLearningActive(): Boolean {
        val endElapsed = SharedPrefsHelper.getOfflineLearningEndElapsedMs(context)
        val endWall = SharedPrefsHelper.getOfflineLearningEndWallMs(context)
        if (endElapsed <= 0L && endWall <= 0L) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val active = (endElapsed > 0L && nowElapsed < endElapsed) ||
                (endElapsed <= 0L && nowWall < endWall)
        if (!active) {
            SharedPrefsHelper.clearOfflineLearningLockout(context)
            // Restore DND once Offline Learning expires
            if (studyConfig.offlineLearningAutoDnd) {
                NotificationHelper.toggleDnd(context, DndWakeLock.FOCUS_MODE, false)
            }
        }
        return active
    }

    fun isMorningAnkiLocked(): Boolean {
        if (!studyConfig.morningPlannerEnabled || !studyConfig.morningAnkiMandatory) return false
        if (!SharedPrefsHelper.isMorningAnkiLockActive(context)) return false
        val todayKey = DateTimeUtils.todayDateKey()
        if (SharedPrefsHelper.getSetAnkiUnlockedDateKey(context, null) == todayKey) {
            SharedPrefsHelper.setMorningAnkiLockActive(context, false)
            return false
        }
        // Check real AnkiDroid due count; if deck is completed (0 due), unlock for today
        val due = AnkiHelper.getDueCountForDeck(
            context,
            studyConfig.morningAnkiDeckId,
            studyConfig.morningAnkiDeckName,
        )
        SharedPrefsHelper.getSetAnkiLastDueCount(context, due)
        if (due == 0) {
            SharedPrefsHelper.getSetAnkiUnlockedDateKey(context, todayKey)
            SharedPrefsHelper.setMorningAnkiLockActive(context, false)
            return false
        }
        // Keep locked when due > 0 (or if deck was previously active)
        return true
    }

    private fun isScheduledChatActive(): Boolean =
        studyConfig.scheduledChatEnabled && studyConfig.chatApps.isNotEmpty()

    fun resetCache() {
        alreadyRestrictedApps.clear()
        alreadyRestrictedGroups.clear()
        appsLaunchCount.clear()
        launchCountDateKey = DateTimeUtils.todayDateKey()
        SharedPrefsHelper.saveAppsLaunchCount(context, launchCountDateKey, appsLaunchCount)
    }

    fun updateRestrictions(
        appsRestrictionsMap: HashMap<String, AppRestriction>?,
        restrictionGroupsMap: HashMap<Int, RestrictionGroup>?,
    ) {
        appsRestrictionsMap?.let {
            appsRestrictions = it
            alreadyRestrictedApps.clear()
            Log.d(TAG, "updateRestrictions: Apps restrictions updated")
        }

        restrictionGroupsMap?.let {
            restrictionGroups = it
            alreadyRestrictedGroups.clear()
            Log.d(TAG, "updateRestrictions: Restriction groups updated")
        }
        stopIfNoUsage.invoke()
    }

    fun updateFocusedApps(apps: Set<String>?) {
        focusedApps = apps ?: emptySet()
        if (apps == null) {
            isFocusOnBreak = false
            stopIfNoUsage.invoke()
        }
        Log.d(TAG, "updateFocusedApps: Focus apps updated: $focusedApps")
    }

    fun updateBedtimeApps(apps: Set<String>?) {
        bedtimeApps = apps ?: emptySet()
        if (apps == null) stopIfNoUsage.invoke()
        Log.d(TAG, "updateBedtimeApps: Bedtime apps updated: $bedtimeApps")
    }


    /**
     * Evaluates rule precedence for [packageName]:
     * 1. Offline Learning Lockout (highest; only allowlisted study apps + Mindful allowed)
     * 2. Mandatory Morning Anki Lock (blocks non-allowlisted apps until deck due == 0)
     * 3. Active Focus Session (relaxed on Pomodoro break)
     * 4. Bedtime Schedule
     * 5. Scheduled Chat Window (independent from Instagram Direct-only)
     * 6. App/Group Active Periods, Launch Limits (persisted), and Screen-Time Timers
     *    (remain in force even during Pomodoro breaks)
     */
    fun isAppRestricted(packageName: String): RestrictionState? {
        // Never block Mindful itself or System UI
        if (packageName == context.packageName || packageName == AppConstants.SYSTEM_UI_PACKAGE) {
            return null
        }

        // Roll date key if midnight passed without receiver firing
        val todayKey = DateTimeUtils.todayDateKey()
        if (todayKey != launchCountDateKey) {
            resetCache()
        }

        // Precedence 1: Offline Learning Lockout
        if (isOfflineLearningActive()) {
            val allowlist = SharedPrefsHelper.getOfflineLearningAllowlist(context)
            if (packageName !in allowlist) {
                return RestrictionState(
                    type = RestrictionType.OFFLINE_LEARNING,
                    detail = "Offline Learning lockout is active. Only allowlisted study apps are accessible.",
                    actionLabel = "Open Study Dock",
                    actionUri = "com.mindful.android://open/study?tab=1",
                )
            }
        }

        // Precedence 2: Mandatory Morning Anki Lock
        if (isMorningAnkiLocked()) {
            val ankiAllowed = packageName == AppConstants.ANKIDROID_PACKAGE ||
                    packageName in studyConfig.morningAnkiAllowlist
            if (!ankiAllowed) {
                val due = SharedPrefsHelper.getSetAnkiLastDueCount(context, null)
                val detail = if (due > 0) {
                    "Complete your Anki deck ($due cards left) to unlock your device."
                } else {
                    "Complete your configured Anki deck to unlock your device."
                }
                return RestrictionState(
                    type = RestrictionType.MORNING_ANKI,
                    detail = detail,
                    actionLabel = "Open AnkiDroid",
                    actionUri = "com.mindful.android://open/study?tab=3",
                )
            }
        }

        // Precedence 3 & 4: Focus (relaxed on Pomodoro break), Bedtime, Cached
        val alreadyRestrictedState = evaluateIfAlreadyRestricted(packageName)
        if (alreadyRestrictedState != null) {
            return alreadyRestrictedState
        }

        // Precedence 5a: Scheduled Chat Window
        if (isScheduledChatActive() && packageName in studyConfig.chatApps) {
            if (studyConfig.chatWindowStartTod != studyConfig.chatWindowEndTod &&
                DateTimeUtils.isTimeOutsideTODs(
                    studyConfig.chatWindowStartTod,
                    studyConfig.chatWindowEndTod
                )
            ) {
                return RestrictionState(
                    type = RestrictionType.SCHEDULED_CHAT,
                    detail = "Outside your scheduled chat window.",
                    actionLabel = "Edit Chat Window",
                    actionUri = "com.mindful.android://open/study?tab=2",
                )
            }
        }

        // Precedence 5b: Hourly Chat/DM Budget (e.g. max 10 mins per hour, strictly UNDER daily limit)
        val futureStates: MutableSet<RestrictionState> = mutableSetOf()
        if (studyConfig.hourlyChatLimitEnabled && packageName in studyConfig.chatApps) {
            val nowMs = System.currentTimeMillis()
            val hourStartMs = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            val hourlyUsageSec = ScreenUsageHelper
                .fetchUsageForInterval(usageStatsManager, hourStartMs, nowMs)[packageName] ?: 0L
            val hourlyLimitSec = studyConfig.hourlyChatLimitMins * 60L
            if (hourlyUsageSec >= hourlyLimitSec) {
                return RestrictionState(
                    type = RestrictionType.SCHEDULED_CHAT,
                    detail = "Hourly DM limit reached (${studyConfig.hourlyChatLimitMins} min/hour). Daily limit still applies.",
                    screenTimeUsed = hourlyUsageSec,
                    screenTimeLimit = hourlyLimitSec,
                    actionLabel = "Edit Chat Limit",
                    actionUri = "com.mindful.android://open/study?tab=2",
                )
            } else {
                // Schedule exact expiration so user is kicked out the moment the hourly quota ends!
                futureStates.add(
                    RestrictionState(
                        type = RestrictionType.SCHEDULED_CHAT,
                        timeLeftMillis = (hourlyLimitSec - hourlyUsageSec) * 1000L,
                        screenTimeUsed = hourlyUsageSec,
                        screenTimeLimit = hourlyLimitSec,
                        detail = "Hourly DM limit reached (${studyConfig.hourlyChatLimitMins} min/hour). Daily limit still applies.",
                    )
                )
            }
        }

        // If no per-app restrictions, still return hourly DM expiration if scheduled
        val restriction = appsRestrictions[packageName]
        if (restriction == null) {
            return futureStates.minByOrNull { it.timeLeftMillis }
        }

        // Precedence 6a: Persistent app launch count
        val launchCount = appsLaunchCount.getOrDefault(packageName, 0) + 1
        if ((restriction.launchLimit > 0) && (launchCount > restriction.launchLimit)) {
            return RestrictionState(type = RestrictionType.LAUNCH_COUNT).also {
                alreadyRestrictedApps[packageName] = it
            }
        }
        appsLaunchCount[packageName] = launchCount
        SharedPrefsHelper.saveAppsLaunchCount(context, launchCountDateKey, appsLaunchCount)

        // Precedence 6b: Evaluate active periods
        evaluateActivePeriodLimit(restriction, futureStates)?.let { return it }

        // Precedence 6c: Evaluate screen time
        evaluateScreenTimeLimit(restriction, futureStates)?.let { return it }

        // Return the nearest expiration (hourly DM OR daily limit OR active period)
        return futureStates.minByOrNull { it.timeLeftMillis }
    }

    private fun evaluateIfAlreadyRestricted(packageName: String): RestrictionState? {
        return when {
            !isFocusOnBreak && focusedApps.contains(packageName) -> RestrictionState(
                type = RestrictionType.FOCUS,
                detail = "Blocked by your active Focus session.",
            )

            bedtimeApps.contains(packageName) -> RestrictionState(
                type = RestrictionType.BEDTIME,
                detail = "Blocked by your Bedtime schedule.",
            )

            alreadyRestrictedApps.containsKey(packageName) -> alreadyRestrictedApps[packageName]
            else -> null
        }
    }


    private fun evaluateActivePeriodLimit(
        restriction: AppRestriction,
        futureState: MutableSet<RestrictionState>,
    ): RestrictionState? {

        /// Check app's active period
        if (restriction.activePeriodStart != restriction.activePeriodEnd) {
            val state = RestrictionState(type = RestrictionType.APP_ACTIVE_PERIOD)

            /// Outside active period
            if (DateTimeUtils.isTimeOutsideTODs(
                    restriction.activePeriodStart,
                    restriction.activePeriodEnd
                )
            ) {
                Log.d(TAG, "evaluateActivePeriodLimit: App's active period is over")
                return state
            }
            /// Launched between active period calculate expiration time
            else {
                val willOverInMs = DateTimeUtils.todDifferenceFromNow(restriction.activePeriodEnd)
                futureState.add(state.copy(timeLeftMillis = willOverInMs))
            }
        }


        /// Check group's active period
        restrictionGroups[restriction.associatedGroupId]?.let {
            if (it.activePeriodStart != it.activePeriodEnd) {
                val state = RestrictionState(
                    type = RestrictionType.GROUP_ACTIVE_PERIOD,
                    groupName = it.groupName,
                )
                /// Outside active period
                if (DateTimeUtils.isTimeOutsideTODs(it.activePeriodStart, it.activePeriodEnd)) {
                    Log.d(
                        TAG,
                        "evaluateActivePeriodLimit: ${it.groupName} group's active period is over"
                    )
                    return state
                }
                /// Launched between active period calculate expiration time
                else {
                    val willOverInMs = DateTimeUtils.todDifferenceFromNow(it.activePeriodEnd)
                    futureState.add(state.copy(timeLeftMillis = willOverInMs))
                }
            }
        }

        return null
    }

    private fun evaluateScreenTimeLimit(
        restriction: AppRestriction,
        futureStates: MutableSet<RestrictionState>,
    ): RestrictionState? {
        // Usage map
        val screenUsage = ScreenUsageHelper.fetchAppUsageTodayTillNow(usageStatsManager)

        /// Check for app timer
        if (restriction.timerSec > 0) {
            val screenTimeSec: Long = screenUsage[restriction.appPackage] ?: 0

            /// App timer ran out
            if (screenTimeSec >= restriction.timerSec) {
                Log.d(TAG, "evaluateScreenTimeLimit: App's timer is over")
                val state = RestrictionState(
                    type = RestrictionType.APP_TIMER,
                    screenTimeUsed = screenTimeSec,
                    screenTimeLimit = restriction.timerSec.toLong(),
                    reminderType = restriction.reminderType,
                )

                alreadyRestrictedApps[restriction.appPackage] = state
                return state
            } else {
                /// App timer left so add expiration timestamp
                val leftAppLimitMs = (restriction.timerSec - screenTimeSec) * 1000L
                futureStates.add(
                    RestrictionState(
                        type = RestrictionType.APP_TIMER,
                        timeLeftMillis = leftAppLimitMs,
                        screenTimeUsed = screenTimeSec,
                        screenTimeLimit = restriction.timerSec.toLong(),
                        reminderType = restriction.reminderType,
                    )
                )
            }
        }


        /// Check group's timer ran out
        restrictionGroups[restriction.associatedGroupId]?.let { group ->
            // If group is already restricted
            if (alreadyRestrictedGroups.containsKey(group.id)) {
                return alreadyRestrictedGroups[group.id]
            }

            if (group.timerSec > 0) {
                val groupScreenTimeSec = group.distractingApps.sumOf { screenUsage[it] ?: 0 }

                /// group timer ran out
                if (groupScreenTimeSec >= group.timerSec) {
                    Log.d(TAG, "evaluateScreenTimeLimit: App's timer is over")
                    val state = RestrictionState(
                        type = RestrictionType.GROUP_TIMER,
                        screenTimeUsed = groupScreenTimeSec,
                        screenTimeLimit = group.timerSec.toLong(),
                        reminderType = restriction.reminderType,
                        groupName = group.groupName,
                    )

                    alreadyRestrictedGroups[group.id] = state
                    return state
                } else {
                    /// group timer left so add expiration timestamp
                    val leftAppLimitMs = (group.timerSec - groupScreenTimeSec) * 1000L
                    futureStates.add(
                        RestrictionState(
                            type = RestrictionType.GROUP_TIMER,
                            timeLeftMillis = leftAppLimitMs,
                            screenTimeUsed = groupScreenTimeSec,
                            screenTimeLimit = group.timerSec.toLong(),
                            reminderType = restriction.reminderType,
                            groupName = group.groupName,
                        )
                    )
                }
            }
        }

        return null
    }
}
