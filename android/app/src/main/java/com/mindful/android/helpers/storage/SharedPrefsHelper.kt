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
package com.mindful.android.helpers.storage

import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.util.Log
import com.mindful.android.enums.DndWakeLock
import com.mindful.android.models.Wellbeing
import com.mindful.android.utils.AppUtils
import com.mindful.android.utils.JsonUtils
import org.json.JSONArray
import org.json.JSONObject

/**
 * Helper class to manage SharedPreferences operations.
 * Provides methods to store and retrieve various application settings and data.
 */
object SharedPrefsHelper {
    private var mUniquePrefs: SharedPreferences? = null
    private const val UNIQUE_PREFS_BOX = "UniquePrefs"
    private const val PREF_KEY_NOTIFICATION_PERMISSION_COUNT = "notificationPermissionCount"
    private const val PREF_KEY_SHORTS_SCREEN_TIME = "shortsScreenTime"
    private const val PREF_KEY_DND_WAKE_LOCK = "dndWakeLock"
    private const val PREF_KEY_DND_CHANGED = "dndChangedByMindful"
    private const val PREF_KEY_DND_CLAIMS = "dndClaims"
    private const val PREF_KEY_EXCLUDED_APPS = "excludedApps"

    private var mListenablePrefs: SharedPreferences? = null
    private const val LISTENABLE_PREFS_BOX = "UniquePrefs"
    const val PREF_KEY_WELLBEING_SETTINGS: String = "wellBeingSettings"
    const val PREF_KEY_STUDY_CONFIG: String = "studyConfigJson"
    const val PREF_KEY_POMODORO_STATE: String = "pomodoroStateJson"
    const val PREF_KEY_DAILY_TODOS: String = "dailyTodosJson"
    const val PREF_KEY_STUDY_PROGRESS: String = "studyProgressJson"

    private const val PREF_KEY_LAUNCH_COUNTS_DATE = "launchCountsDate"
    private const val PREF_KEY_LAUNCH_COUNTS_MAP = "launchCountsMap"
    private const val PREF_KEY_EMERGENCY_DATE = "emergencyDate"
    private const val PREF_KEY_EMERGENCY_LEFT = "emergencyPassesLeft"
    private const val PREF_KEY_OFFLINE_END_WALL = "offlineLearningEndWallMs"
    private const val PREF_KEY_OFFLINE_END_ELAPSED = "offlineLearningEndElapsedMs"
    private const val PREF_KEY_OFFLINE_ALLOWLIST = "offlineLearningAllowlist"
    private const val PREF_KEY_OFFLINE_BOOT_COUNT = "offlineLearningBootCount"
    private const val PREF_KEY_OFFLINE_START_WALL = "offlineLearningStartWallMs"
    private const val PREF_KEY_OFFLINE_PLANNED_MINS = "offlineLearningPlannedMins"
    private const val PREF_KEY_OFFLINE_SUBJECT = "offlineLearningSubject"
    private const val PREF_KEY_OFFLINE_PAUSE_END_WALL = "offlinePauseEndWallMs"
    private const val PREF_KEY_OFFLINE_PAUSE_END_ELAPSED = "offlinePauseEndElapsedMs"
    private const val PREF_KEY_OFFLINE_PAUSE_BOOT = "offlinePauseBootCount"
    private const val PREF_KEY_YT_STUDY_BYPASS_DATE = "youtubeStudyBypassDate"
    private const val PREF_KEY_FOCUS_ACTIVE = "focusSessionActive"
    private const val PREF_KEY_FOCUS_START_WALL = "focusSessionStartWallMs"
    private const val PREF_KEY_FOCUS_DURATION_SECS = "focusSessionDurationSecs"
    private const val PREF_KEY_FOCUS_DISTRACTING_APPS = "focusSessionDistractingApps"
    private const val PREF_KEY_CLOCK_SKEW_DETECTED = "clockSkewDetected"
    private const val PREF_KEY_ANKI_LOCK_DATE = "ankiUnlockedDateKey"
    private const val PREF_KEY_ANKI_LOCK_ACTIVE = "ankiLockActive"
    private const val PREF_KEY_ANKI_LOCK_GENERATION = "ankiLockGeneration"
    private const val PREF_KEY_ANKI_LAST_DUE_COUNT = "ankiLastDueCount"
    private const val PREF_KEY_INVINCIBLE_ON = "invincibleModeOn"
    private const val PREF_KEY_INVINCIBLE_WINDOW_TOD = "invincibleWindowTod"
    private const val PREF_KEY_UNINSTALL_WINDOW_TOD = "uninstallWindowTod"
    private const val PREF_KEY_CLOCK_ANCHOR_WALL = "clockAnchorWallMs"
    private const val PREF_KEY_CLOCK_ANCHOR_ELAPSED = "clockAnchorElapsedMs"
    private const val PREF_KEY_CLOCK_ANCHOR_BOOT = "clockAnchorBootCount"
    private const val CLOCK_RECOVERY_MS = 24L * 60L * 60L * 1000L
    const val DEFAULT_DAILY_EMERGENCY_PASSES = 3

    private var mCrashLogPrefs: SharedPreferences? = null
    private const val CRASH_LOG_PREFS_BOX = "CrashLogPrefs"
    private const val PREF_KEY_CRASH_LOGS = "crashLogs"


    private fun checkAndInitializeUniquePrefs(context: Context) {
        if (mUniquePrefs != null) return
        mUniquePrefs =
            context.applicationContext.getSharedPreferences(UNIQUE_PREFS_BOX, Context.MODE_PRIVATE)
    }

    private fun checkAndInitializeListenablePrefs(context: Context) {
        if (mListenablePrefs != null) return
        mListenablePrefs =
            context.applicationContext.getSharedPreferences(
                LISTENABLE_PREFS_BOX,
                Context.MODE_PRIVATE
            )
    }

    private fun checkAndInitializeCrashLogPrefs(context: Context) {
        if (mCrashLogPrefs != null) return
        mCrashLogPrefs = context.applicationContext.getSharedPreferences(
            CRASH_LOG_PREFS_BOX,
            Context.MODE_PRIVATE
        )
    }


    /**
     * Registers or Unregister a listener to/from SharedPreferences changes.
     * To listenable prefs box
     *
     * @param context        The application context.
     * @param shouldRegister If TRUE the callback will be registered else unregistered.
     * @param callback       The listener to register.
     */
    fun registerUnregisterListenerToListenablePrefs(
        context: Context,
        shouldRegister: Boolean,
        callback: OnSharedPreferenceChangeListener?,
    ) {
        checkAndInitializeListenablePrefs(context)
        try {
            if (shouldRegister) {
                mListenablePrefs!!.registerOnSharedPreferenceChangeListener(callback)
            } else {
                mListenablePrefs!!.unregisterOnSharedPreferenceChangeListener(callback)
            }
        } catch (ignored: Exception) {
        }
    }

    /**
     * Fetches the well-being settings if jsonWellBeingSettings is null else store it's json.
     *
     * @param context               The application context.
     * @param jsonWellBeing The JSON string of well-being settings.
     */
    fun getSetWellBeingSettings(
        context: Context,
        jsonWellBeing: String?,
    ): Wellbeing {
        checkAndInitializeListenablePrefs(context)
        if (jsonWellBeing == null) {
            val json = mListenablePrefs!!.getString(PREF_KEY_WELLBEING_SETTINGS, "{}")!!
            return Wellbeing.fromJson(json)
        } else {
            mListenablePrefs!!.edit().putString(PREF_KEY_WELLBEING_SETTINGS, jsonWellBeing)
                .apply()
            return Wellbeing.fromJson(jsonWellBeing)
        }
    }


    /**
     * Get the wake lock set for the dnd to modify it if lock is null else store it.
     *
     * @param context The application context.
     * @param lock   The lock type for dnd.
     */
    fun getSetDndWakeLock(context: Context, lock: DndWakeLock?): DndWakeLock {
        checkAndInitializeUniquePrefs(context)
        // store it
        lock?.let {
            mUniquePrefs!!.edit().putInt(PREF_KEY_DND_WAKE_LOCK, it.ordinal)
                .apply()
            return it
        }

        // fetch it
        return DndWakeLock.values()[mUniquePrefs!!.getInt(PREF_KEY_DND_WAKE_LOCK, 0)]
    }

    // Old persisted locks cannot prove Mindful changed the user's original DND state.
    fun getSetDndChangedByMindful(context: Context, changed: Boolean? = null): Boolean {
        checkAndInitializeUniquePrefs(context)
        changed?.let { mUniquePrefs!!.edit().putBoolean(PREF_KEY_DND_CHANGED, it).apply() }
        return mUniquePrefs!!.getBoolean(PREF_KEY_DND_CHANGED, false)
    }

    fun getDndClaims(context: Context): Set<DndWakeLock> {
        checkAndInitializeUniquePrefs(context)
        val saved = mUniquePrefs!!.getStringSet(PREF_KEY_DND_CLAIMS, null)
        if (saved != null) return DndWakeLock.values().filter { it.name in saved }.toSet()
        // A legacy lock alone cannot establish whether DND was enabled by Mindful.
        return if (getSetDndChangedByMindful(context)) {
            setOf(getSetDndWakeLock(context, null)) - DndWakeLock.NONE
        } else emptySet()
    }

    fun setDndClaims(context: Context, claims: Set<DndWakeLock>, changed: Boolean) {
        checkAndInitializeUniquePrefs(context)
        mUniquePrefs!!.edit()
            .putStringSet(PREF_KEY_DND_CLAIMS, claims.map { it.name }.toSet())
            .putBoolean(PREF_KEY_DND_CHANGED, changed)
            .putInt(PREF_KEY_DND_WAKE_LOCK, (claims.firstOrNull() ?: DndWakeLock.NONE).ordinal)
            .apply()
    }

    /**
     * Get the notification permission request count if count is null else store it.
     *
     * @param context The application context.
     * @param count   The number of requests.
     */
    fun getSetNotificationAskCount(context: Context, count: Int?): Int {
        checkAndInitializeUniquePrefs(context)
        // store it
        count?.let {
            mUniquePrefs!!.edit().putInt(PREF_KEY_NOTIFICATION_PERMISSION_COUNT, it).apply()
            return it
        }

        // fetch it
        return mUniquePrefs!!.getInt(PREF_KEY_NOTIFICATION_PERMISSION_COUNT, 0)
    }


    /**
     * Fetches the hashset of excluded apps if jsonExcludedApps is null else store it's json.
     *
     * @param context          The application context.
     * @param jsonExcludedApps The JSON string of excluded apps.
     */
    fun getSetExcludedApps(context: Context, jsonExcludedApps: String?): Set<String> {
        checkAndInitializeUniquePrefs(context)
        if (jsonExcludedApps == null) {
            return JsonUtils.parseStringSet(
                mUniquePrefs!!.getString(PREF_KEY_EXCLUDED_APPS, "")
            )
        } else {
            mUniquePrefs!!.edit().putString(PREF_KEY_EXCLUDED_APPS, jsonExcludedApps).apply()
            return JsonUtils.parseStringSet(jsonExcludedApps)
        }
    }

    /**
     * Fetches the short content's screen time if screenTime is null else store it's json.
     *
     * @param context    The application context.
     * @param screenTime The short content's screen time.
     */
    fun getSetShortsScreenTimeMs(context: Context, screenTime: Long?): Long {
        checkAndInitializeUniquePrefs(context)

        // store it
        screenTime?.let {
            mUniquePrefs!!.edit().putLong(PREF_KEY_SHORTS_SCREEN_TIME, it).apply()
            return it

        }

        // fetch it
        return mUniquePrefs!!.getLong(PREF_KEY_SHORTS_SCREEN_TIME, 0L)
    }


    /**
     * Creates and Inserts a new crash log into SharedPreferences based on the passed exception.
     *
     * @param context   The application context used to retrieve app version and store the log.
     * @param exception The exception that was thrown, which will be logged in the crash log.
     */
    fun insertCrashLogToPrefs(context: Context, exception: Throwable) {
        checkAndInitializeCrashLogPrefs(context)

        // Create new object
        val currentLog = JSONObject()
        try {
            currentLog.put("appVersion", AppUtils.getAppVersion(context))
            currentLog.put("timeStamp", System.currentTimeMillis())
            currentLog.put("error", exception.toString())
            currentLog.put("stackTrace", Log.getStackTraceString(exception))
        } catch (ignored: Exception) {
        }

        // Get existing crash logs
        val crashLogsJson = mCrashLogPrefs!!.getString(PREF_KEY_CRASH_LOGS, "[]")
        val crashLogsArray = try {
            JSONArray(crashLogsJson)
        } catch (e1: Exception) {
            JSONArray()
        }

        // Insert current log and update prefs
        crashLogsArray.put(currentLog)

        mCrashLogPrefs!!.edit().putString(PREF_KEY_CRASH_LOGS, crashLogsArray.toString()).apply()
    }


    /**
     * Retrieves the crash logs from SharedPreferences as a JSON Array string.
     *
     * @param context The application context used to access SharedPreferences.
     * @return A JSON string representing the stored crash logs array.
     */
    fun getCrashLogsArrayJsonString(context: Context): String {
        checkAndInitializeCrashLogPrefs(context)
        return mCrashLogPrefs!!.getString(PREF_KEY_CRASH_LOGS, "[]")!!
    }

    /**
     * Clears all the stored crash logs from shared prefs.
     *
     * @param context The application context used to access SharedPreferences.
     */
    fun clearCrashLogs(context: Context) {
        checkAndInitializeCrashLogPrefs(context)
        mCrashLogPrefs!!.edit().putString(PREF_KEY_CRASH_LOGS, "[]").apply()
    }

    // ==================== PERSISTENT LAUNCH COUNTS ====================

    fun loadAppsLaunchCount(context: Context, todayKey: String): HashMap<String, Int> {
        checkAndInitializeUniquePrefs(context)
        val savedDate = mUniquePrefs!!.getString(PREF_KEY_LAUNCH_COUNTS_DATE, "")
        if (savedDate != todayKey && (savedDate.isNullOrEmpty() || !isTimeTampered(context))) {
            mUniquePrefs!!.edit()
                .putString(PREF_KEY_LAUNCH_COUNTS_DATE, todayKey)
                .putString(PREF_KEY_LAUNCH_COUNTS_MAP, "{}")
                .apply()
            return HashMap()
        }
        val raw = mUniquePrefs!!.getString(PREF_KEY_LAUNCH_COUNTS_MAP, "{}") ?: "{}"
        val map = HashMap<String, Int>()
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optInt(k, 0)
            }
        }
        return map
    }

    fun saveAppsLaunchCount(context: Context, todayKey: String, counts: Map<String, Int>) {
        checkAndInitializeUniquePrefs(context)
        val obj = JSONObject()
        counts.forEach { (k, v) -> obj.put(k, v) }
        val savedDate = mUniquePrefs!!.getString(PREF_KEY_LAUNCH_COUNTS_DATE, "")
        val countDate = if (!savedDate.isNullOrEmpty() && isTimeTampered(context)) savedDate else todayKey
        mUniquePrefs!!.edit()
            .putString(PREF_KEY_LAUNCH_COUNTS_DATE, countDate)
            .putString(PREF_KEY_LAUNCH_COUNTS_MAP, obj.toString())
            .apply()
    }

    // ==================== NATIVE EMERGENCY PASS QUOTA ====================

    fun getEmergencyPassesLeft(context: Context, todayKey: String): Int {
        checkAndInitializeUniquePrefs(context)
        val savedDate = mUniquePrefs!!.getString(PREF_KEY_EMERGENCY_DATE, "")
        // Prevent clock-forward/backward reset abuse if skew was flagged
        val skewFlag = isTimeTampered(context)
        if (savedDate != todayKey && !skewFlag) {
            mUniquePrefs!!.edit()
                .putString(PREF_KEY_EMERGENCY_DATE, todayKey)
                .putInt(PREF_KEY_EMERGENCY_LEFT, DEFAULT_DAILY_EMERGENCY_PASSES)
                .apply()
            return DEFAULT_DAILY_EMERGENCY_PASSES
        }
        return mUniquePrefs!!.getInt(PREF_KEY_EMERGENCY_LEFT, DEFAULT_DAILY_EMERGENCY_PASSES)
    }

    @Synchronized
    fun consumeEmergencyPass(context: Context, todayKey: String): Boolean {
        val left = getEmergencyPassesLeft(context, todayKey)
        if (left <= 0) return false
        mUniquePrefs!!.edit()
            .putString(PREF_KEY_EMERGENCY_DATE, todayKey)
            .putInt(PREF_KEY_EMERGENCY_LEFT, left - 1)
            .apply()
        return true
    }

    @Synchronized
    fun setClockSkewDetected(context: Context, detected: Boolean) {
        checkAndInitializeUniquePrefs(context)
        mUniquePrefs!!.edit().putBoolean(PREF_KEY_CLOCK_SKEW_DETECTED, detected).apply()
        // Recovery is measured from actual elapsed time, never a movable midnight.
        if (detected) recordClockAnchor(context)
    }

    fun isClockSkewDetected(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getBoolean(PREF_KEY_CLOCK_SKEW_DETECTED, false)
    }

    // ==================== STUDY FEATURES & POMODORO ====================

    @Synchronized
    fun getSetStudyConfigJson(context: Context, json: String?): String {
        checkAndInitializeListenablePrefs(context)
        if (json == null) {
            return mListenablePrefs!!.getString(PREF_KEY_STUDY_CONFIG, "{}") ?: "{}"
        }
        mListenablePrefs!!.edit().putString(PREF_KEY_STUDY_CONFIG, json).apply()
        return json
    }

    fun getSetPomodoroStateJson(context: Context, json: String?): String {
        checkAndInitializeListenablePrefs(context)
        if (json == null) {
            return mListenablePrefs!!.getString(PREF_KEY_POMODORO_STATE, "{}") ?: "{}"
        }
        mListenablePrefs!!.edit().putString(PREF_KEY_POMODORO_STATE, json).apply()
        return json
    }

    // ==================== OFFLINE LEARNING LOCKOUT ====================

    fun setOfflineLearningLockout(
        context: Context,
        endWallMs: Long,
        endElapsedMs: Long,
        allowlist: Set<String>,
        durationMinutes: Int = 0,
        subject: String = "",
    ) {
        checkAndInitializeUniquePrefs(context)
        val arr = JSONArray()
        allowlist.forEach { arr.put(it) }
        mUniquePrefs!!.edit()
            .putLong(PREF_KEY_OFFLINE_END_WALL, endWallMs)
            .putLong(PREF_KEY_OFFLINE_END_ELAPSED, endElapsedMs)
            .putInt(PREF_KEY_OFFLINE_BOOT_COUNT, getBootCount(context))
            .putLong(PREF_KEY_OFFLINE_START_WALL, System.currentTimeMillis())
            .putInt(PREF_KEY_OFFLINE_PLANNED_MINS, durationMinutes.coerceAtLeast(0))
            .putString(PREF_KEY_OFFLINE_SUBJECT, subject.trim())
            .putString(PREF_KEY_OFFLINE_ALLOWLIST, arr.toString())
            .apply()
    }

    @Synchronized
    fun clearOfflineLearningLockout(context: Context) {
        checkAndInitializeUniquePrefs(context)
        val startWall = mUniquePrefs!!.getLong(PREF_KEY_OFFLINE_START_WALL, 0L)
        val plannedMins = mUniquePrefs!!.getInt(PREF_KEY_OFFLINE_PLANNED_MINS, 0)
        val subject = mUniquePrefs!!.getString(PREF_KEY_OFFLINE_SUBJECT, "")?.trim().orEmpty()
        mUniquePrefs!!.edit()
            .putLong(PREF_KEY_OFFLINE_END_WALL, 0L)
            .putLong(PREF_KEY_OFFLINE_END_ELAPSED, 0L)
            .putLong(PREF_KEY_OFFLINE_START_WALL, 0L)
            .putInt(PREF_KEY_OFFLINE_PLANNED_MINS, 0)
            .putString(PREF_KEY_OFFLINE_SUBJECT, "")
            .apply()
        if (startWall > 0L) {
            val rawElapsedMins = ((System.currentTimeMillis() - startWall) / 60_000L).toInt()
            val loggedMins = if (plannedMins > 0) {
                rawElapsedMins.coerceIn(0, plannedMins)
            } else {
                rawElapsedMins.coerceAtLeast(0)
            }
            if (loggedMins >= 1) {
                val safeSubject = subject.ifBlank { "Study" }
                recordSubjectFocusMinutes(context, safeSubject, loggedMins)
            }
        }
    }

    @Synchronized
    fun recordSubjectFocusMinutes(context: Context, rawSubject: String, minutes: Int): Boolean {
        val subject = rawSubject.trim()
        if (subject.isEmpty() || minutes <= 0) return false
        checkAndInitializeListenablePrefs(context)
        return runCatching {
            val todayKey = com.mindful.android.utils.DateTimeUtils.todayDateKey()
            val existing = mListenablePrefs!!.getString(PREF_KEY_STUDY_PROGRESS, "{}") ?: "{}"
            val obj = if (existing.isBlank() || existing == "{}") JSONObject() else JSONObject(existing)

            val subjectsObj = obj.optJSONObject("subjectFocusMinutes") ?: JSONObject()
            subjectsObj.put(subject, subjectsObj.optInt(subject, 0) + minutes)
            obj.put("subjectFocusMinutes", subjectsObj)

            val dailyFocusObj = obj.optJSONObject("dailyFocusMinutes") ?: JSONObject()
            dailyFocusObj.put(todayKey, dailyFocusObj.optInt(todayKey, 0) + minutes)
            obj.put("dailyFocusMinutes", dailyFocusObj)

            val dailySubjectObj = obj.optJSONObject("dailySubjectMinutes") ?: JSONObject()
            val todaySubjectObj = dailySubjectObj.optJSONObject(todayKey) ?: JSONObject()
            todaySubjectObj.put(subject, todaySubjectObj.optInt(subject, 0) + minutes)
            dailySubjectObj.put(todayKey, todaySubjectObj)
            obj.put("dailySubjectMinutes", dailySubjectObj)

            mListenablePrefs!!.edit().putString(PREF_KEY_STUDY_PROGRESS, obj.toString()).apply()
            true
        }.getOrDefault(false)
    }

    fun getOfflineLearningEndWallMs(context: Context): Long {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getLong(PREF_KEY_OFFLINE_END_WALL, 0L)
    }

    fun getOfflineLearningEndElapsedMs(context: Context): Long {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getLong(PREF_KEY_OFFLINE_END_ELAPSED, 0L)
    }

    fun getOfflineLearningRemainingMs(context: Context): Long {
        val endElapsed = getOfflineLearningEndElapsedMs(context)
        val endWall = getOfflineLearningEndWallMs(context)
        val storedBoot = mUniquePrefs!!.getInt(PREF_KEY_OFFLINE_BOOT_COUNT, -1)
        val currentBoot = getBootCount(context)
        val sameBoot = storedBoot == -1 || currentBoot == -1 || storedBoot == currentBoot
        return when {
            endElapsed > 0L && sameBoot -> (endElapsed - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            endWall > 0L -> (endWall - System.currentTimeMillis()).coerceAtLeast(0L)
            else -> 0L
        }
    }

    private fun getBootCount(context: Context): Int = runCatching {
        android.provider.Settings.Global.getInt(context.contentResolver, "boot_count", -1)
    }.getOrDefault(-1)

    fun getSetPomodoroFocusSessionJson(context: Context, json: String? = null): String {
        checkAndInitializeUniquePrefs(context)
        json?.let { mUniquePrefs!!.edit().putString("pomodoroFocusSessionJson", it).apply() }
        return mUniquePrefs!!.getString("pomodoroFocusSessionJson", "") ?: ""
    }

    fun getOfflineLearningAllowlist(context: Context): Set<String> {
        checkAndInitializeUniquePrefs(context)
        return JsonUtils.parseStringSet(
            mUniquePrefs!!.getString(PREF_KEY_OFFLINE_ALLOWLIST, "[]")
        )
    }

    fun setOfflineLearningAllowlist(context: Context, allowlist: Set<String>) {
        checkAndInitializeUniquePrefs(context)
        val arr = JSONArray()
        allowlist.forEach { arr.put(it) }
        mUniquePrefs!!.edit()
            .putString(PREF_KEY_OFFLINE_ALLOWLIST, arr.toString())
            .apply()
    }

    // ==================== OFFLINE EMERGENCY PAUSE (5 min) ====================

    fun setOfflineEmergencyPause(context: Context, durationMs: Long) {
        checkAndInitializeUniquePrefs(context)
        val nowWall = System.currentTimeMillis()
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        mUniquePrefs!!.edit()
            .putLong(PREF_KEY_OFFLINE_PAUSE_END_WALL, nowWall + durationMs)
            .putLong(PREF_KEY_OFFLINE_PAUSE_END_ELAPSED, nowElapsed + durationMs)
            .putInt(PREF_KEY_OFFLINE_PAUSE_BOOT, getBootCount(context))
            .apply()
    }

    fun clearOfflineEmergencyPause(context: Context) {
        checkAndInitializeUniquePrefs(context)
        mUniquePrefs!!.edit()
            .putLong(PREF_KEY_OFFLINE_PAUSE_END_WALL, 0L)
            .putLong(PREF_KEY_OFFLINE_PAUSE_END_ELAPSED, 0L)
            .apply()
    }

    fun getOfflineEmergencyPauseRemainingMs(context: Context): Long {
        checkAndInitializeUniquePrefs(context)
        val endElapsed = mUniquePrefs!!.getLong(PREF_KEY_OFFLINE_PAUSE_END_ELAPSED, 0L)
        val endWall = mUniquePrefs!!.getLong(PREF_KEY_OFFLINE_PAUSE_END_WALL, 0L)
        val storedBoot = mUniquePrefs!!.getInt(PREF_KEY_OFFLINE_PAUSE_BOOT, -1)
        val currentBoot = getBootCount(context)
        val sameBoot = storedBoot == -1 || currentBoot == -1 || storedBoot == currentBoot
        return when {
            endElapsed > 0L && sameBoot -> (endElapsed - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            endWall > 0L -> (endWall - System.currentTimeMillis()).coerceAtLeast(0L)
            else -> 0L
        }
    }

    // ==================== YOUTUBE STUDY MODE POST-LIMIT BYPASS ====================

    fun getSetYoutubeStudyBypassDateKey(context: Context, dateKey: String?): String {
        checkAndInitializeUniquePrefs(context)
        if (dateKey != null) {
            mUniquePrefs!!.edit().putString(PREF_KEY_YT_STUDY_BYPASS_DATE, dateKey).apply()
            return dateKey
        }
        return mUniquePrefs!!.getString(PREF_KEY_YT_STUDY_BYPASS_DATE, "") ?: ""
    }

    // ==================== FOCUS SESSION STATE (for Blackout Launcher) ====================

    fun setFocusSessionMeta(
        context: Context,
        active: Boolean,
        startWallMs: Long = 0L,
        durationSecs: Int = 0,
        distractingApps: Set<String> = emptySet(),
    ) {
        checkAndInitializeUniquePrefs(context)
        val arr = JSONArray()
        if (active) distractingApps.forEach { arr.put(it) }
        mUniquePrefs!!.edit()
            .putBoolean(PREF_KEY_FOCUS_ACTIVE, active)
            .putLong(PREF_KEY_FOCUS_START_WALL, if (active) startWallMs else 0L)
            .putInt(PREF_KEY_FOCUS_DURATION_SECS, if (active) durationSecs else 0)
            .putString(PREF_KEY_FOCUS_DISTRACTING_APPS, arr.toString())
            .apply()
    }

    fun getFocusSessionDistractingApps(context: Context): Set<String> {
        checkAndInitializeUniquePrefs(context)
        return JsonUtils.parseStringSet(
            mUniquePrefs!!.getString(PREF_KEY_FOCUS_DISTRACTING_APPS, "[]")
        )
    }

    fun isFocusSessionActive(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getBoolean(PREF_KEY_FOCUS_ACTIVE, false)
    }

    fun getFocusSessionStartWallMs(context: Context): Long {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getLong(PREF_KEY_FOCUS_START_WALL, 0L)
    }

    fun getFocusSessionDurationSecs(context: Context): Int {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getInt(PREF_KEY_FOCUS_DURATION_SECS, 0)
    }

    // ==================== MORNING PLANNER & ANKI LOCK ====================

    @Synchronized
    fun setMorningAnkiLockActive(context: Context, active: Boolean) {
        checkAndInitializeUniquePrefs(context)
        val prefs = mUniquePrefs!!
        prefs.edit().putBoolean(PREF_KEY_ANKI_LOCK_ACTIVE, active)
            .putLong(PREF_KEY_ANKI_LOCK_GENERATION, prefs.getLong(PREF_KEY_ANKI_LOCK_GENERATION, 0L) + 1L)
            .apply()
    }

    fun getMorningAnkiLockGeneration(context: Context): Long {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getLong(PREF_KEY_ANKI_LOCK_GENERATION, 0L)
    }

    /** Apply a provider result only to the same configured gate that was queried. */
    @Synchronized
    fun applyMorningAnkiDueCount(
        context: Context, generation: Long, configJson: String, due: Int, todayKey: String,
    ): Boolean {
        checkAndInitializeUniquePrefs(context)
        val prefs = mUniquePrefs!!
        if (prefs.getLong(PREF_KEY_ANKI_LOCK_GENERATION, 0L) != generation ||
            getSetStudyConfigJson(context, null) != configJson) return false
        val completed = due == 0 && prefs.getBoolean(PREF_KEY_ANKI_LOCK_ACTIVE, false)
        val edit = prefs.edit().putInt(PREF_KEY_ANKI_LAST_DUE_COUNT, due)
        if (completed) {
            edit.putString(PREF_KEY_ANKI_LOCK_DATE, todayKey)
                .putBoolean(PREF_KEY_ANKI_LOCK_ACTIVE, false)
                .putLong(PREF_KEY_ANKI_LOCK_GENERATION, generation + 1L)
        }
        edit.apply()
        return completed
    }

    /** A scheduled planner query must not re-arm a gate that was turned off while querying. */
    @Synchronized
    fun applyScheduledMorningAnkiDueCount(
        context: Context, generation: Long, configJson: String, due: Int, todayKey: String,
    ): Boolean {
        checkAndInitializeUniquePrefs(context)
        val prefs = mUniquePrefs!!
        if (prefs.getLong(PREF_KEY_ANKI_LOCK_GENERATION, 0L) != generation ||
            getSetStudyConfigJson(context, null) != configJson) return false
        val edit = prefs.edit().putInt(PREF_KEY_ANKI_LAST_DUE_COUNT, due)
        if (due >= 0) {
            edit.putBoolean(PREF_KEY_ANKI_LOCK_ACTIVE, due > 0)
                .putString(PREF_KEY_ANKI_LOCK_DATE, if (due == 0) todayKey else "")
                .putLong(PREF_KEY_ANKI_LOCK_GENERATION, generation + 1L)
        }
        edit.apply()
        return true
    }

    fun isMorningAnkiLockActive(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getBoolean(PREF_KEY_ANKI_LOCK_ACTIVE, false)
    }

    fun getSetAnkiUnlockedDateKey(context: Context, dateKey: String?): String {
        checkAndInitializeUniquePrefs(context)
        if (dateKey != null) {
            mUniquePrefs!!.edit().putString(PREF_KEY_ANKI_LOCK_DATE, dateKey).apply()
            return dateKey
        }
        return mUniquePrefs!!.getString(PREF_KEY_ANKI_LOCK_DATE, "") ?: ""
    }

    fun getSetAnkiLastDueCount(context: Context, dueCount: Int?): Int {
        checkAndInitializeUniquePrefs(context)
        if (dueCount != null) {
            mUniquePrefs!!.edit().putInt(PREF_KEY_ANKI_LAST_DUE_COUNT, dueCount).apply()
            return dueCount
        }
        return mUniquePrefs!!.getInt(PREF_KEY_ANKI_LAST_DUE_COUNT, -1)
    }

    // ==================== DAILY TO-DO & STUDY PROGRESS ====================

    fun getSetDailyTodosJson(context: Context, json: String?): String {
        checkAndInitializeListenablePrefs(context)
        if (json == null) {
            return mListenablePrefs!!.getString(PREF_KEY_DAILY_TODOS, "[]") ?: "[]"
        }
        mListenablePrefs!!.edit().putString(PREF_KEY_DAILY_TODOS, json).apply()
        return json
    }

    @Synchronized
    fun getSetStudyProgressJson(context: Context, json: String?): String {
        checkAndInitializeListenablePrefs(context)
        if (json == null) {
            return mListenablePrefs!!.getString(PREF_KEY_STUDY_PROGRESS, "{}") ?: "{}"
        }
        mListenablePrefs!!.edit().putString(PREF_KEY_STUDY_PROGRESS, json).apply()
        return json
    }

    @Synchronized
    fun appendBrainDumpItemAndAwardXp(
        context: Context,
        rawText: String,
        tag: String = "Idea",
    ): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false
        val safeTag = if (tag in setOf("Idea", "Mistake", "Kanji")) tag else "Idea"
        checkAndInitializeListenablePrefs(context)
        return runCatching {
            val existing = mListenablePrefs!!.getString(PREF_KEY_STUDY_PROGRESS, "{}") ?: "{}"
            val obj = if (existing.isBlank() || existing == "{}") JSONObject() else JSONObject(existing)
            val arr = obj.optJSONArray("brainDumpItems") ?: JSONArray()
            val item = JSONObject().apply {
                put("id", "${System.currentTimeMillis()}_${(100..999).random()}")
                put("text", text)
                put("tag", safeTag)
                put("createdAtMs", System.currentTimeMillis())
                put("archived", false)
            }
            val updated = JSONArray()
            updated.put(item)
            for (i in 0 until minOf(arr.length(), 199)) {
                updated.put(arr.get(i))
            }
            obj.put("brainDumpItems", updated)
            val xp = obj.optInt("xpTotal", 0) + 5
            obj.put("xpTotal", xp)
            mListenablePrefs!!.edit().putString(PREF_KEY_STUDY_PROGRESS, obj.toString()).apply()
            true
        }.getOrDefault(false)
    }

    fun getFloatingBubblePos(context: Context, keyPrefix: String): Pair<Int, Int>? {
        checkAndInitializeUniquePrefs(context)
        if (!mUniquePrefs!!.contains("${keyPrefix}_x") || !mUniquePrefs!!.contains("${keyPrefix}_y")) {
            return null
        }
        return mUniquePrefs!!.getInt("${keyPrefix}_x", 0) to
            mUniquePrefs!!.getInt("${keyPrefix}_y", 0)
    }

    fun saveFloatingBubblePos(context: Context, keyPrefix: String, x: Int, y: Int) {
        checkAndInitializeUniquePrefs(context)
        mUniquePrefs!!.edit()
            .putInt("${keyPrefix}_x", x)
            .putInt("${keyPrefix}_y", y)
            .apply()
    }

    // ==================== NATIVE INVINCIBLE MODE & TIME-CHANGE GUARD ====================

    fun setInvincibleMode(context: Context, isOn: Boolean, windowStartTod: Int) {
        checkAndInitializeUniquePrefs(context)
        val wasOn = isInvincibleModeOn(context)
        mUniquePrefs!!.edit()
            .putBoolean(PREF_KEY_INVINCIBLE_ON, isOn)
            .putInt(PREF_KEY_INVINCIBLE_WINDOW_TOD, windowStartTod)
            .apply()
        if (isOn && !wasOn && isAutoTimeEnabled(context)) {
            recordClockAnchor(context)
        }
    }

    fun getInvincibleWindowTod(context: Context): Int {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getInt(PREF_KEY_INVINCIBLE_WINDOW_TOD, 0)
    }

    fun getUninstallWindowTod(context: Context): Int {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getInt(PREF_KEY_UNINSTALL_WINDOW_TOD, 0)
    }

    fun hasStoredUninstallWindow(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.contains(PREF_KEY_UNINSTALL_WINDOW_TOD)
    }

    fun hasStoredInvincibleMode(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.contains(PREF_KEY_INVINCIBLE_ON)
    }

    fun isInvincibleModeOn(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        return mUniquePrefs!!.getBoolean(PREF_KEY_INVINCIBLE_ON, false)
    }

    fun setUninstallWindowTod(context: Context, windowStartTod: Int) {
        checkAndInitializeUniquePrefs(context)
        mUniquePrefs!!.edit()
            .putInt(PREF_KEY_UNINSTALL_WINDOW_TOD, windowStartTod)
            .apply()
    }

    fun recordClockAnchor(context: Context) {
        checkAndInitializeUniquePrefs(context)
        mUniquePrefs!!.edit()
            .putLong(PREF_KEY_CLOCK_ANCHOR_WALL, System.currentTimeMillis())
            .putLong(PREF_KEY_CLOCK_ANCHOR_ELAPSED, android.os.SystemClock.elapsedRealtime())
            .putInt(PREF_KEY_CLOCK_ANCHOR_BOOT, getBootCount(context))
            .apply()
    }

    fun isAutoTimeEnabled(context: Context): Boolean {
        return runCatching {
            android.provider.Settings.Global.getInt(
                context.contentResolver,
                android.provider.Settings.Global.AUTO_TIME,
                0
            ) == 1
        }.getOrDefault(false)
    }

    /**
     * Detects clock manipulation via:
     * 1. Explicit clock-skew flag set by TimeChangeReceiver
     * 2. Disabled automatic network time (`AUTO_TIME == 0`)
     * 3. Monotonic elapsedRealtime vs wall-clock drift (> 2 minutes)
     */
    @Synchronized
    fun isTimeTampered(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        val flagged = mUniquePrefs!!.getBoolean(PREF_KEY_CLOCK_SKEW_DETECTED, false)
        if (!isAutoTimeEnabled(context)) {
            if (!flagged) setClockSkewDetected(context, true)
            // Time spent with automatic time disabled must not count towards recovery.
            if (mUniquePrefs!!.getLong(PREF_KEY_CLOCK_ANCHOR_ELAPSED, 0L) != 0L) {
                mUniquePrefs!!.edit().putLong(PREF_KEY_CLOCK_ANCHOR_ELAPSED, 0L).apply()
            }
            return true
        }

        val anchorWall = mUniquePrefs!!.getLong(PREF_KEY_CLOCK_ANCHOR_WALL, 0L)
        val anchorElapsed = mUniquePrefs!!.getLong(PREF_KEY_CLOCK_ANCHOR_ELAPSED, 0L)
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        val anchorBoot = mUniquePrefs!!.getInt(PREF_KEY_CLOCK_ANCHOR_BOOT, -1)
        val currentBoot = getBootCount(context)
        val sameBoot = anchorBoot < 0 || currentBoot < 0 || anchorBoot == currentBoot
        if (anchorWall > 0L && anchorElapsed > 0L && nowElapsed >= anchorElapsed && sameBoot) {
            val wallDelta = System.currentTimeMillis() - anchorWall
            val elapsedDelta = nowElapsed - anchorElapsed
            if (kotlin.math.abs(wallDelta - elapsedDelta) > 120_000L) {
                setClockSkewDetected(context, true)
                return true
            }
            if (flagged) {
                if (elapsedDelta < CLOCK_RECOVERY_MS) return true
                // Automatic time remained stable for one full monotonic day.
                setClockSkewDetected(context, false)
                recordClockAnchor(context)
            }
        } else {
            recordClockAnchor(context)
            if (flagged) return true
        }
        return false
    }

    fun isInvincibleModeRestrictingNow(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        val isOn = mUniquePrefs!!.getBoolean(PREF_KEY_INVINCIBLE_ON, false)
        if (!isOn) return false
        // If clock was tampered with or auto-time is off, lock Invincible window shut
        if (isTimeTampered(context)) return true
        val startTod = mUniquePrefs!!.getInt(PREF_KEY_INVINCIBLE_WINDOW_TOD, 0)
        val endTod = (startTod + 10) % (24 * 60)
        return com.mindful.android.utils.DateTimeUtils.isTimeOutsideTODs(startTod, endTod)
    }

    fun isUninstallWindowAllowedNow(context: Context): Boolean {
        checkAndInitializeUniquePrefs(context)
        if (!hasStoredUninstallWindow(context) || isTimeTampered(context)) return false
        val startTod = mUniquePrefs!!.getInt(PREF_KEY_UNINSTALL_WINDOW_TOD, 0)
        val endTod = (startTod + 10) % (24 * 60)
        return !com.mindful.android.utils.DateTimeUtils.isTimeOutsideTODs(startTod, endTod)
    }
}
