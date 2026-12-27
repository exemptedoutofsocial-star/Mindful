package com.mindful.android.services.tracking

import android.app.Service.USAGE_STATS_SERVICE
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.mindful.android.AppConstants
import com.mindful.android.enums.RestrictionType
import com.mindful.android.helpers.storage.SharedPrefsHelper
import com.mindful.android.helpers.usages.ScreenUsageHelper
import com.mindful.android.models.AppRestriction
import com.mindful.android.models.RestrictionGroup
import com.mindful.android.models.RestrictionState
import com.mindful.android.models.StudyConfig
import com.mindful.android.utils.DateTimeUtils
import java.util.concurrent.ConcurrentHashMap
import java.util.Calendar

class RestrictionManager(
    private val context: Context,
    private val stopIfNoUsage: () -> Unit,
    private val usageStatsManager: UsageStatsManager = context.getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager,
) {
    private val TAG = "Mindful.RestrictionManager"

    val isIdle: Boolean
        get() = focusedApps.isEmpty()
                && !isFocusSessionActive
                && bedtimeApps.isEmpty()
                && appsRestrictions.isEmpty()
                && restrictionGroups.isEmpty()
                && !isOfflineLearningActive()
                && !hasActiveMorningAnkiGate()
                && !studyConfig.needsChatTracking

    // Restrictions
    @Volatile private var appsRestrictions = HashMap<String, AppRestriction>()
    @Volatile private var restrictionGroups = HashMap<Int, RestrictionGroup>()

    // Focus & Break
    @Volatile private var focusedApps = setOf<String>()
    @Volatile private var isFocusOnBreak = false
    @Volatile private var isFocusSessionActive = SharedPrefsHelper.isFocusSessionActive(context)
    @Volatile private var bedtimeApps = setOf<String>()

    // Study config (chat windows, morning Anki, etc.)
    @Volatile
    private var studyConfig = StudyConfig.fromJson(
        SharedPrefsHelper.getSetStudyConfigJson(context, null)
    )

    // Persistent launch-count cache (date-keyed so service restarts don't reset it)
    private var launchCountDateKey = DateTimeUtils.todayDateKey()
    private val appsLaunchCount = ConcurrentHashMap(SharedPrefsHelper.loadAppsLaunchCount(context, launchCountDateKey))
    val getAppsLaunchCount: HashMap<String, Int> get() = HashMap(appsLaunchCount)

    private val alreadyRestrictedApps = ConcurrentHashMap<String, RestrictionState>()
    private val alreadyRestrictedGroups = ConcurrentHashMap<Int, RestrictionState>()

    // UsageStats can report foreground events late. Keep a per-hour lower bound
    // from actual foreground intervals, reconciled with (not added to) OS usage.
    private val hourlyObservedMs = mutableMapOf<String, Long>()
    private val dailyObservedMs = mutableMapOf<String, Long>()
    private val lastLeftChatAppElapsed = ConcurrentHashMap<String, Long>()
    private var observedHourStart = -1L
    private var observedDayStart = -1L
    private var observedPackage: String? = null
    private var observedStartElapsed = 0L
    private var chatVisitStartElapsed: Long? = null

    private fun hourStart(now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun dayStart(now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Synchronized
    fun finishHourlyObservation(nextPackage: String? = null) {
        val pkg = observedPackage
        // Reminder ticks and policy refreshes re-evaluate the same foreground
        // app. Split its usage interval without treating that as leaving chat.
        if (pkg == null || pkg != nextPackage) {
            val entered = chatVisitStartElapsed
            chatVisitStartElapsed = null
            if (pkg != null && entered != null && pkg in studyConfig.chatApps &&
                studyConfig.chatReopenCooldownEnabled
            ) {
                val nowElapsed = SystemClock.elapsedRealtime()
                if (nowElapsed - entered >= 3_000L) {
                    lastLeftChatAppElapsed[pkg] = nowElapsed
                }
            }
        }
        if (pkg == null && !studyConfig.hourlyChatLimitEnabled) return
        val now = System.currentTimeMillis()
        val currentHour = hourStart(now)
        val currentDay = dayStart(now)
        val elapsed = (SystemClock.elapsedRealtime() - observedStartElapsed).coerceAtLeast(0L)
        val sameHour = observedHourStart == currentHour
        if (!sameHour) {
            hourlyObservedMs.clear()
            observedHourStart = currentHour
        }
        val sameDay = observedDayStart == currentDay
        if (!sameDay) {
            dailyObservedMs.clear()
            observedDayStart = currentDay
        }
        pkg?.let { packageName ->
            val inHour = if (sameHour) elapsed else minOf(elapsed, (now - currentHour).coerceAtLeast(0L))
            hourlyObservedMs[packageName] = (hourlyObservedMs[packageName] ?: 0L) + inHour
            val inDay = if (sameDay) elapsed else minOf(elapsed, (now - currentDay).coerceAtLeast(0L))
            dailyObservedMs[packageName] = (dailyObservedMs[packageName] ?: 0L) + inDay
        }
        observedPackage = null
    }

    @Synchronized
    private fun reconcileHourlyUsage(packageName: String, hour: Long, reportedMs: Long): Long {
        if (observedHourStart != hour) {
            hourlyObservedMs.clear()
            observedHourStart = hour
        }
        val usage = maxOf(reportedMs, hourlyObservedMs[packageName] ?: 0L)
        hourlyObservedMs[packageName] = usage
        return usage
    }

    @Synchronized
    fun startHourlyObservation(packageName: String) {
        if ((studyConfig.hourlyChatLimitEnabled || studyConfig.chatReopenCooldownEnabled) &&
            packageName in studyConfig.chatApps
        ) {
            observedPackage = packageName
            observedStartElapsed = SystemClock.elapsedRealtime()
            if (chatVisitStartElapsed == null) chatVisitStartElapsed = observedStartElapsed
        }
    }

    @Synchronized
    private fun reconcileDailyUsage(packageName: String, day: Long, reportedMs: Long): Long {
        if (observedDayStart != day) {
            dailyObservedMs.clear()
            observedDayStart = day
        }
        if (!studyConfig.hourlyChatLimitEnabled || packageName !in studyConfig.chatApps) return reportedMs
        val usage = maxOf(reportedMs, dailyObservedMs[packageName] ?: 0L)
        dailyObservedMs[packageName] = usage
        return usage
    }

    fun refreshStudyConfig(checkIdle: Boolean = true) {
        studyConfig = StudyConfig.fromJson(
            SharedPrefsHelper.getSetStudyConfigJson(context, null)
        )
        isFocusSessionActive = SharedPrefsHelper.isFocusSessionActive(context)
        if (!studyConfig.chatReopenCooldownEnabled) {
            lastLeftChatAppElapsed.clear()
        } else {
            lastLeftChatAppElapsed.keys.retainAll(studyConfig.chatApps)
        }
        // Clear cached YouTube restriction entries when Study Mode state changes
        alreadyRestrictedApps.keys.removeAll { isYoutubePackage(it) }
        if (checkIdle) stopIfNoUsage.invoke()
    }

    fun setFocusOnBreak(onBreak: Boolean) {
        isFocusOnBreak = onBreak
        Log.d(TAG, "setFocusOnBreak: Pomodoro break mode = $onBreak")
    }

    fun setFocusSessionActive(active: Boolean) {
        isFocusSessionActive = active
        if (!active) {
            isFocusOnBreak = false
            stopIfNoUsage.invoke()
        }
    }

    fun isFocusBlackoutActive(): Boolean =
        !isFocusOnBreak && isFocusSessionActive && studyConfig.focusBlackoutLauncherEnabled

    fun isOfflineLearningActive(): Boolean =
        SharedPrefsHelper.getOfflineLearningRemainingMs(context) > 0L

    fun isOfflineEnforcingNow(): Boolean =
        isOfflineLearningActive() && SharedPrefsHelper.getOfflineEmergencyPauseRemainingMs(context) <= 0L

    private fun isYoutubePackage(packageName: String): Boolean =
        packageName == AppConstants.YOUTUBE_PACKAGE ||
            packageName.endsWith(AppConstants.YOUTUBE_CLIENT_PACKAGE_SUFFIX)

    private fun isYoutubeStudyBypassActive(packageName: String): Boolean {
        if (!isYoutubePackage(packageName)) return false
        if (!studyConfig.youtubeStudyEnabled) return false
        if (!studyConfig.canUseYoutubeStudyShortcut) {
            return false
        }
        if (SharedPrefsHelper.getSetYoutubeStudyBypassDateKey(context, null) != DateTimeUtils.todayDateKey()) {
            return false
        }
        return com.mindful.android.utils.Utils.isServiceRunning(
            context,
            com.mindful.android.services.accessibility.MindfulAccessibilityService::class.java
        )
    }

    private fun hasActiveMorningAnkiGate(): Boolean =
        studyConfig.morningPlannerEnabled && studyConfig.morningAnkiMandatory &&
            SharedPrefsHelper.isMorningAnkiLockActive(context)

    // Provider queries run separately from restriction evaluation; a slow AnkiDroid
    // database must never stall app launch tracking or daily/hourly enforcement.
    fun isMorningAnkiLocked(): Boolean = hasActiveMorningAnkiGate()

    private fun isScheduledChatActive(): Boolean =
        studyConfig.scheduledChatEnabled && studyConfig.chatApps.isNotEmpty()

    fun resetCache() {
        alreadyRestrictedApps.clear()
        alreadyRestrictedGroups.clear()
        launchCountDateKey = DateTimeUtils.todayDateKey()
        // Re-read persisted counts; a duplicate or clock-shifted reset must not erase them.
        val persisted = SharedPrefsHelper.loadAppsLaunchCount(context, launchCountDateKey)
        appsLaunchCount.clear()
        appsLaunchCount.putAll(persisted)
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
            isFocusSessionActive = SharedPrefsHelper.isFocusSessionActive(context)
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
     * 3. Active Focus Session (relaxed on Pomodoro break; optionally blocks Home -> Blackout Launcher)
     * 4. Bedtime Schedule
     * 5. Scheduled Chat Window (independent from Instagram Direct-only)
     * 6. App/Group Active Periods, Launch Limits (persisted), and Screen-Time Timers
     *    (remain in force even during Pomodoro breaks; YouTube Study Mode can bypass timer/launch
     *    limits once explicitly enabled with channels and active Accessibility enforcement)
     */
    fun isAppRestricted(packageName: String, countLaunch: Boolean = true): RestrictionState? {
        // Never block Mindful itself or System UI
        if (packageName == context.packageName || packageName == AppConstants.SYSTEM_UI_PACKAGE) {
            return null
        }

        // Precedence 0: Permanently block Google Play Store during mandatory study sessions
        if (packageName == AppConstants.PLAY_STORE_PACKAGE &&
            studyConfig.activeStudyScheduleAt(System.currentTimeMillis()) != null
        ) {
            return RestrictionState(
                type = RestrictionType.FOCUS,
                detail = "Play Store is permanently blocked during mandatory study sessions.",
                actionLabel = "Back to Study",
                actionUri = "com.mindful.android://open/home",
            )
        }

        // Roll date key if midnight passed without receiver firing
        val todayKey = DateTimeUtils.todayDateKey()
        if (todayKey != launchCountDateKey) {
            resetCache()
        }

        val ytStudyBypass = isYoutubeStudyBypassActive(packageName)

        // Precedence 1: Offline Learning Lockout (respects 5-min Emergency Pause and active YouTube Study Mode)
        if (isOfflineEnforcingNow()) {
            val allowlist = SharedPrefsHelper.getOfflineLearningAllowlist(context)
            if (packageName !in allowlist && !ytStudyBypass) {
                return RestrictionState(
                    type = RestrictionType.OFFLINE_LEARNING,
                    detail = "Offline Learning lockout is active. Only allowlisted study apps are accessible.",
                    actionLabel = "Open Study Dock",
                    actionUri = "com.mindful.android://open/study?tab=1",
                )
            }
        }

        // Precedence 2: Mandatory Morning Anki Lock (allows YouTube Study Mode when explicitly switched)
        if (isMorningAnkiLocked()) {
            val ankiAllowed = packageName == AppConstants.ANKIDROID_PACKAGE ||
                    packageName in studyConfig.morningAnkiAllowlist ||
                    ytStudyBypass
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

        // Precedence 3a: Focus Mode Blackout Launcher redirect for Home screen
        if (isFocusBlackoutActive() &&
            packageName in com.mindful.android.helpers.device.ImpSystemAppsHelper.getHomeLauncherPackages(
                context.packageManager,
                context.packageName
            )
        ) {
            return RestrictionState(
                type = RestrictionType.FOCUS,
                detail = "Focus Mode launcher is active.",
                actionLabel = "Open Focus Launcher",
            )
        }

        // Precedence 3b & 4: Focus (relaxed on Pomodoro break), Bedtime, Cached
        val alreadyRestrictedState = evaluateIfAlreadyRestricted(packageName, ytStudyBypass)
        if (alreadyRestrictedState != null) {
            return alreadyRestrictedState
        }

        val futureStates: MutableSet<RestrictionState> = mutableSetOf()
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
            if (studyConfig.chatWindowStartTod != studyConfig.chatWindowEndTod) {
                futureStates.add(RestrictionState(
                    type = RestrictionType.SCHEDULED_CHAT,
                    timeLeftMillis = DateTimeUtils.todDifferenceFromNow(studyConfig.chatWindowEndTod),
                    detail = "Outside your scheduled chat window.",
                ))
            }
        }

        // Precedence 5b: Chat App Reopen Cooldown (reduces anxious compulsive re-checking)
        if (studyConfig.chatReopenCooldownEnabled && packageName in studyConfig.chatApps) {
            val leftAt = lastLeftChatAppElapsed[packageName] ?: 0L
            if (leftAt > 0L) {
                val cooldownMs = studyConfig.chatReopenCooldownMins * 60_000L
                val elapsedSinceLeave = SystemClock.elapsedRealtime() - leftAt
                if (elapsedSinceLeave < cooldownMs) {
                    val leftSec = ((cooldownMs - elapsedSinceLeave + 999L) / 1000L).toInt()
                    val leftMins = leftSec / 60
                    val remSecs = leftSec % 60
                    return RestrictionState(
                        type = RestrictionType.SCHEDULED_CHAT,
                        detail = "Short breath cooldown: ${leftMins}m ${remSecs}s left before reopening. Silence right now ≠ anything is wrong.",
                        actionLabel = "Edit Cooldown",
                        actionUri = "com.mindful.android://open/study?tab=2",
                    )
                }
            }
        }

        // Precedence 5c: Hourly Chat/DM Budget (e.g. max 10 mins per hour, strictly UNDER daily limit)
        if (studyConfig.hourlyChatLimitEnabled && packageName in studyConfig.chatApps) {
            val nowMs = System.currentTimeMillis()
            val hourStartMs = hourStart(nowMs)
            val reportedMs = ScreenUsageHelper
                .fetchUsageMillisForInterval(usageStatsManager, hourStartMs, nowMs)[packageName] ?: 0L
            val hourlyUsageMs = reconcileHourlyUsage(packageName, hourStartMs, reportedMs)
            val hourlyUsageSec = hourlyUsageMs / 1000L
            val hourlyLimitSec = studyConfig.hourlyChatLimitMins * 60L
            val hourlyLimitMs = hourlyLimitSec * 1000L
            if (hourlyUsageMs >= hourlyLimitMs) {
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
                        // Re-evaluate at the next hour boundary rather than carrying
                        // the old hour's remaining budget into the next hour.
                        timeLeftMillis = minOf(
                            hourlyLimitMs - hourlyUsageMs,
                            (hourStartMs + 3_600_000L - nowMs).coerceAtLeast(1L)
                        ),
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
        val launchCount = appsLaunchCount.getOrDefault(packageName, 0) + if (countLaunch) 1 else 0
        if (!ytStudyBypass && (restriction.launchLimit > 0) && (launchCount > restriction.launchLimit)) {
            return RestrictionState(type = RestrictionType.LAUNCH_COUNT).also {
                alreadyRestrictedApps[packageName] = it
            }
        }
        if (countLaunch) {
            appsLaunchCount[packageName] = launchCount
            SharedPrefsHelper.saveAppsLaunchCount(context, launchCountDateKey, appsLaunchCount)
        }

        // Precedence 6b: Evaluate active periods (skipped only when YouTube Study Mode bypass is active)
        if (!ytStudyBypass) {
            evaluateActivePeriodLimit(restriction, futureStates)?.let { return it }
        }

        // Precedence 6c: Evaluate screen time (skipped only when YouTube Study Mode bypass is active)
        if (!ytStudyBypass) {
            evaluateScreenTimeLimit(restriction, futureStates)?.let { return it }
        }

        // Return the nearest expiration (hourly DM OR daily limit OR active period)
        return futureStates.minByOrNull { it.timeLeftMillis }
    }

    private fun evaluateIfAlreadyRestricted(
        packageName: String,
        ytStudyBypass: Boolean = false,
    ): RestrictionState? {
        return when {
            !isFocusOnBreak && !ytStudyBypass && focusedApps.contains(packageName) -> RestrictionState(
                type = RestrictionType.FOCUS,
                detail = "Blocked by your active Focus session.",
            )

            !ytStudyBypass && bedtimeApps.contains(packageName) -> RestrictionState(
                type = RestrictionType.BEDTIME,
                detail = "Blocked by your Bedtime schedule.",
            )

            alreadyRestrictedApps.containsKey(packageName) -> {
                val cached = alreadyRestrictedApps[packageName]
                if (ytStudyBypass && (cached?.type == RestrictionType.APP_TIMER ||
                        cached?.type == RestrictionType.GROUP_TIMER ||
                        cached?.type == RestrictionType.LAUNCH_COUNT ||
                        cached?.type == RestrictionType.FOCUS ||
                        cached?.type == RestrictionType.BEDTIME ||
                        cached?.type == RestrictionType.APP_ACTIVE_PERIOD ||
                        cached?.type == RestrictionType.GROUP_ACTIVE_PERIOD)) {
                    null
                } else {
                    cached
                }
            }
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
        val now = System.currentTimeMillis()
        val day = dayStart(now)
        val screenUsage = ScreenUsageHelper.fetchUsageMillisForInterval(usageStatsManager, day, now)
        fun usageMs(packageName: String) = reconcileDailyUsage(packageName, day, screenUsage[packageName] ?: 0L)

        /// Check for app timer
        if (restriction.timerSec > 0) {
            val screenTimeMs = usageMs(restriction.appPackage)
            val screenTimeSec = screenTimeMs / 1000L
            val limitMs = restriction.timerSec * 1000L

            /// App timer ran out
            if (screenTimeMs >= limitMs) {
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
                val leftAppLimitMs = limitMs - screenTimeMs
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
                val groupScreenTimeMs = group.distractingApps.sumOf { usageMs(it) }
                val groupScreenTimeSec = groupScreenTimeMs / 1000L
                val groupLimitMs = group.timerSec * 1000L

                /// group timer ran out
                if (groupScreenTimeMs >= groupLimitMs) {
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
                    val leftAppLimitMs = groupLimitMs - groupScreenTimeMs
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
