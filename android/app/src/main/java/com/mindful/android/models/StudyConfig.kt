package com.mindful.android.models

import com.mindful.android.AppConstants
import com.mindful.android.utils.JsonUtils
import com.mindful.android.utils.Utils
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

data class StudyConfig(
    // YouTube Study Mode
    val youtubeStudyEnabled: Boolean = false,
    val youtubeFilterMode: String = YOUTUBE_MODE_ALLOWLIST,
    val allowedYoutubeChannelIds: Set<String> = emptySet(),
    val allowedYoutubeHandles: Set<String> = emptySet(),
    val allowedYoutubeChannelNames: Set<String> = emptySet(),
    val blockedYoutubeChannelIds: Set<String> = emptySet(),
    val blockedYoutubeHandles: Set<String> = emptySet(),
    val blockedYoutubeChannelNames: Set<String> = emptySet(),
    val youtubeBlockUnreadableMetadata: Boolean = false,
    val youtubeBlockHomeScreen: Boolean = true,
    val youtubeBlockPipOutsideApp: Boolean = true,
    val youtubeBlockComments: Boolean = true,

    // Chrome Study Allowlist (focus-session policy)
    val chromeStudyAllowlistEnabled: Boolean = false,
    val chromeAllowedSites: Set<String> = emptySet(),
    val chromeBlockUnreadableUrl: Boolean = true,

    // Instagram Direct-only
    val instagramDirectOnlyEnabled: Boolean = false,
    val instagramDirectPackages: Set<String> = setOf(AppConstants.INSTAGRAM_PACKAGE),

    // Scheduled Chat Windows & Hourly Chat/DM Budget
    val scheduledChatEnabled: Boolean = false,
    val chatApps: Set<String> = emptySet(),
    val chatWindowStartTod: Int = 18 * 60, // 6:00 PM
    val chatWindowEndTod: Int = 19 * 60,   // 7:00 PM
    val hourlyChatLimitEnabled: Boolean = false,
    val hourlyChatLimitMins: Int = 10,

    // Offline Learning Auto-DND, saved allowlist & fullscreen/recents lock
    val offlineLearningAutoDnd: Boolean = true,
    val offlineLearningAllowlist: Set<String> = emptySet(),
    val offlineBlockRecents: Boolean = true,
    val keepBottomBarBlockedInApps: Boolean = false,

    // Online / Normal Focus Mode blackout launcher & focus safety controls
    val focusBlackoutLauncherEnabled: Boolean = false,
    val blockPowerMenuDuringFocus: Boolean = true,
    val autostartOnBoot: Boolean = true,
    val floatingTimerEnabled: Boolean = true,
    val floatingBrainDumpEnabled: Boolean = true,

    // ADHD-I / OCD / Anxious Attachment supports (no background music; user uses Spotify)
    val transitionWarningsEnabled: Boolean = true,
    val antiDriftPulseEnabled: Boolean = true,
    val antiDriftPulseMins: Int = 15,
    val ifThenCue: String = "",
    val settingsEditCooldownEnabled: Boolean = false,
    val settingsEditMaxPerDay: Int = 2,
    val chatReopenCooldownEnabled: Boolean = false,
    val chatReopenCooldownMins: Int = 10,
    val topThreeTodosOnly: Boolean = true,
    val activeSubjectTag: String = "Class 11",
    val customSubjects: List<String> = DEFAULT_SUBJECTS,

    // Per-mode notification panel / Control Center blocking
    val blockNotificationShadeInFocus: Boolean = false,
    val blockNotificationShadeInPomodoro: Boolean = false,
    val blockNotificationShadeInOffline: Boolean = false,

    // Fixed Mandatory Study Schedules (auto-start normal Online Focus or Offline Learning)
    val studySchedules: List<StudyScheduleWindow> = emptyList(),

    // Morning Planner & Mandatory Anki
    val morningPlannerEnabled: Boolean = false,
    val morningPlannerTod: Int = 7 * 60, // 7:00 AM
    val morningAnkiMandatory: Boolean = false,
    val morningAnkiDeckName: String = "",
    val morningAnkiDeckId: Long = -1L,
    val morningAnkiDurationMins: Int = 15,
    val morningAnkiAllowlist: Set<String> = emptySet(),
) {
    val needsChatTracking: Boolean
        get() = chatApps.isNotEmpty() &&
            (scheduledChatEnabled || hourlyChatLimitEnabled || chatReopenCooldownEnabled)

    val hasYoutubeAllowlist: Boolean
        get() = allowedYoutubeChannelIds.isNotEmpty() ||
            allowedYoutubeHandles.isNotEmpty() ||
            allowedYoutubeChannelNames.isNotEmpty()

    // A saved allowlist can remain in settings while blocklist mode is active.
    val canUseYoutubeStudyShortcut: Boolean
        get() = youtubeFilterMode == YOUTUBE_MODE_ALLOWLIST && hasYoutubeAllowlist

    val hasYoutubeBlocklist: Boolean
        get() = blockedYoutubeChannelIds.isNotEmpty() ||
            blockedYoutubeHandles.isNotEmpty() ||
            blockedYoutubeChannelNames.isNotEmpty()

    fun activeStudyScheduleAt(nowMs: Long = System.currentTimeMillis()): Pair<StudyScheduleWindow, Int>? {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
        val calDow = cal.get(java.util.Calendar.DAY_OF_WEEK)
        // Map Calendar.DAY_OF_WEEK (Sun=1..Sat=7) -> ISO (Mon=1..Sun=7)
        val isoDay = if (calDow == java.util.Calendar.SUNDAY) 7 else calDow - 1
        val prevIsoDay = if (isoDay == 1) 7 else isoDay - 1
        val minuteOfDay = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        for (window in studySchedules) {
            if (!window.isEnabled || window.startTod == window.endTod) continue
            val rem = window.remainingMinutesAt(isoDay, prevIsoDay, minuteOfDay)
            if (rem > 0) return window to rem
        }
        return null
    }

    /** Returns the soonest enabled window starting within `1..leadMinutes` minutes from `nowMs`. */
    fun upcomingStudyScheduleAt(
        nowMs: Long = System.currentTimeMillis(),
        leadMinutes: Int = StudyScheduleWindow.PRE_NOTIFY_MINUTES,
    ): Pair<StudyScheduleWindow, Int>? {
        var best: Pair<StudyScheduleWindow, Int>? = null
        for (window in studySchedules) {
            if (!window.isEnabled || window.startTod == window.endTod) continue
            val startMs = window.nextStartEpochMs(nowMs) ?: continue
            val deltaMs = startMs - nowMs
            if (deltaMs in 1L..(leadMinutes * 60_000L)) {
                val minsUntil = ((deltaMs + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                if (best == null || minsUntil < best.second) {
                    best = window to minsUntil
                }
            }
        }
        return best
    }

    fun promptOccurrence(nowMs: Long): StudyOccurrence? {
        val active = activeStudyScheduleAt(nowMs)
        val window = active?.first ?: upcomingStudyScheduleAt(nowMs)?.first ?: return null
        val start = if (active != null) {
            window.activeStartEpochMs(nowMs)
        } else {
            window.nextStartEpochMs(nowMs)
        } ?: return null
        return StudyOccurrence(window, start)
    }

    /** Evaluate policy changes natively; the Flutter controls are not a trust boundary. */
    fun weakens(previous: StudyConfig): Boolean {
        fun inChatWindow(config: StudyConfig, minute: Int): Boolean {
            val start = config.chatWindowStartTod
            val end = config.chatWindowEndTod
            return when {
                start == end -> true
                start < end -> minute in start until end
                else -> minute >= start || minute < end
            }
        }
        val youtubeWeakened = previous.youtubeStudyEnabled && (
            !youtubeStudyEnabled ||
                previous.youtubeFilterMode != youtubeFilterMode ||
                (previous.youtubeFilterMode == YOUTUBE_MODE_ALLOWLIST &&
                    youtubeFilterMode == YOUTUBE_MODE_ALLOWLIST && (
                    !previous.allowedYoutubeChannelIds.containsAll(allowedYoutubeChannelIds) ||
                        !previous.allowedYoutubeHandles.containsAll(allowedYoutubeHandles) ||
                        !previous.allowedYoutubeChannelNames.containsAll(allowedYoutubeChannelNames)
                    )) ||
                (previous.youtubeFilterMode == YOUTUBE_MODE_BLOCKLIST &&
                    youtubeFilterMode == YOUTUBE_MODE_BLOCKLIST && (
                    !blockedYoutubeChannelIds.containsAll(previous.blockedYoutubeChannelIds) ||
                        !blockedYoutubeHandles.containsAll(previous.blockedYoutubeHandles) ||
                        !blockedYoutubeChannelNames.containsAll(previous.blockedYoutubeChannelNames)
                    )) ||
                (previous.youtubeBlockUnreadableMetadata && !youtubeBlockUnreadableMetadata) ||
                (previous.youtubeBlockHomeScreen && !youtubeBlockHomeScreen) ||
                (previous.youtubeBlockComments && !youtubeBlockComments)
            )
        val scheduleWeakened = previous.studySchedules.filter { it.isEnabled }.any { oldW ->
            val match = studySchedules.firstOrNull { it.id == oldW.id && it.isEnabled }
            // A same-length window moved to a later hour drops protected minutes.
            match == null || !match.covers(oldW)
        }
        return youtubeWeakened ||
            scheduleWeakened ||
            (previous.youtubeBlockPipOutsideApp && !youtubeBlockPipOutsideApp) ||
            (previous.chromeStudyAllowlistEnabled && (!chromeStudyAllowlistEnabled ||
                !previous.chromeAllowedSites.containsAll(chromeAllowedSites) ||
                (previous.chromeBlockUnreadableUrl && !chromeBlockUnreadableUrl))) ||
            (previous.instagramDirectOnlyEnabled && (!instagramDirectOnlyEnabled ||
                !instagramDirectPackages.containsAll(previous.instagramDirectPackages))) ||
            (previous.scheduledChatEnabled && (!scheduledChatEnabled ||
                !chatApps.containsAll(previous.chatApps) ||
                (0 until 1440).any { inChatWindow(this, it) && !inChatWindow(previous, it) })) ||
            (previous.hourlyChatLimitEnabled && (!hourlyChatLimitEnabled ||
                !chatApps.containsAll(previous.chatApps) ||
                hourlyChatLimitMins > previous.hourlyChatLimitMins)) ||
            !previous.offlineLearningAllowlist.containsAll(offlineLearningAllowlist) ||
            (previous.offlineLearningAutoDnd && !offlineLearningAutoDnd) ||
            (previous.offlineBlockRecents && !offlineBlockRecents) ||
            (previous.keepBottomBarBlockedInApps && !keepBottomBarBlockedInApps) ||
            (previous.focusBlackoutLauncherEnabled && !focusBlackoutLauncherEnabled) ||
            (previous.blockPowerMenuDuringFocus && !blockPowerMenuDuringFocus) ||
            (previous.blockNotificationShadeInFocus && !blockNotificationShadeInFocus) ||
            (previous.blockNotificationShadeInPomodoro && !blockNotificationShadeInPomodoro) ||
            (previous.blockNotificationShadeInOffline && !blockNotificationShadeInOffline) ||
            (previous.autostartOnBoot && !autostartOnBoot) ||
            (previous.chatReopenCooldownEnabled && (!chatReopenCooldownEnabled ||
                !chatApps.containsAll(previous.chatApps) ||
                chatReopenCooldownMins < previous.chatReopenCooldownMins)) ||
            (previous.morningPlannerEnabled && (!morningPlannerEnabled ||
                morningPlannerTod != previous.morningPlannerTod)) ||
            (previous.morningAnkiMandatory && (!morningAnkiMandatory ||
                !previous.morningAnkiAllowlist.containsAll(morningAnkiAllowlist) ||
                ((previous.morningAnkiDeckId > 0 || previous.morningAnkiDeckName.isNotBlank()) &&
                    (morningAnkiDeckId != previous.morningAnkiDeckId ||
                        morningAnkiDeckName != previous.morningAnkiDeckName))))
    }

    companion object {
        const val YOUTUBE_MODE_ALLOWLIST = "allowlist"
        const val YOUTUBE_MODE_BLOCKLIST = "blocklist"
        val DEFAULT_SUBJECTS = listOf("Class 11", "JLPT N4", "Error Review", "Revision")

        fun normalizeHandle(raw: String): String {
            val trimmed = raw.trim().lowercase(Locale.ROOT)
                .removePrefix("https://youtube.com/")
                .removePrefix("https://www.youtube.com/")
                .removePrefix("https://m.youtube.com/")
                .removePrefix("http://youtube.com/")
                .removePrefix("http://www.youtube.com/")
                .removePrefix("http://m.youtube.com/")
                .substringBefore('/')
                .substringBefore('?')
            return if (trimmed.startsWith("@")) trimmed else if (trimmed.isNotEmpty()) "@$trimmed" else ""
        }

        fun normalizeChannelName(raw: String): String =
            raw.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")

        fun compactKey(raw: String): String =
            raw.trim()
                .removePrefix("@")
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]"), "")

        fun normalizeChannelId(raw: String): String {
            val trimmed = raw.trim()
                .removePrefix("https://youtube.com/channel/")
                .removePrefix("https://www.youtube.com/channel/")
                .removePrefix("https://m.youtube.com/channel/")
                .removePrefix("http://youtube.com/channel/")
                .removePrefix("http://www.youtube.com/channel/")
                .removePrefix("http://m.youtube.com/channel/")
                .substringBefore('/')
                .substringBefore('?')
            return trimmed
        }

        fun parseStudyHost(raw: String): String? {
            val value = raw.trim()
            if (value.isBlank() || value.any { it.isWhitespace() }) return null
            val uri = runCatching {
                java.net.URI(if (value.contains("://")) value else "https://$value")
            }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return null
            if (uri.userInfo != null) return null
            return uri.host?.let { Utils.normalizeHost(it) }?.takeIf { it.isNotEmpty() }
        }

        fun isBrowserLandingPage(raw: String): Boolean {
            val url = raw.trim().lowercase(Locale.ROOT).removeSuffix("/")
                .removePrefix("https://").removePrefix("http://")
            return url == "google.com" || url == "www.google.com"
        }

        fun enableYoutubeStudyInJson(rawJson: String): String {
            val obj = runCatching {
                if (rawJson.isBlank() || rawJson == "{}") JSONObject() else JSONObject(rawJson)
            }.getOrDefault(JSONObject())
            obj.put("youtubeStudyEnabled", true)
            return obj.toString()
        }

        fun fromJson(json: String): StudyConfig {
            if (json.isBlank() || json == "{}") return StudyConfig()
            return runCatching {
                val obj = JSONObject(json)
                val rawChannelIds = JsonUtils.parseStringSet(
                    obj.optJSONArray("allowedYoutubeChannelIds")?.toString()
                )
                val rawHandles = JsonUtils.parseStringSet(
                    obj.optJSONArray("allowedYoutubeHandles")?.toString()
                )
                val rawNames = JsonUtils.parseStringSet(
                    obj.optJSONArray("allowedYoutubeChannelNames")?.toString()
                )
                val rawBlockedChannelIds = JsonUtils.parseStringSet(
                    obj.optJSONArray("blockedYoutubeChannelIds")?.toString()
                )
                val rawBlockedHandles = JsonUtils.parseStringSet(
                    obj.optJSONArray("blockedYoutubeHandles")?.toString()
                )
                val rawBlockedNames = JsonUtils.parseStringSet(
                    obj.optJSONArray("blockedYoutubeChannelNames")?.toString()
                )
                val filterMode = when (obj.optString("youtubeFilterMode", YOUTUBE_MODE_ALLOWLIST)) {
                    YOUTUBE_MODE_BLOCKLIST -> YOUTUBE_MODE_BLOCKLIST
                    else -> YOUTUBE_MODE_ALLOWLIST
                }
                val rawChromeSites = JsonUtils.parseStringSet(
                    obj.optJSONArray("chromeAllowedSites")?.toString()
                )
                val rawIgPackages = JsonUtils.parseStringSet(
                    obj.optJSONArray("instagramDirectPackages")?.toString()
                ).ifEmpty { setOf(AppConstants.INSTAGRAM_PACKAGE) }
                val rawSubjectsArr = obj.optJSONArray("customSubjects")
                val parsedSubjects = mutableListOf<String>()
                if (rawSubjectsArr != null) {
                    for (i in 0 until rawSubjectsArr.length()) {
                        val s = rawSubjectsArr.optString(i, "").trim()
                        if (s.isNotEmpty() && parsedSubjects.none { it.equals(s, true) }) {
                            parsedSubjects.add(s)
                        }
                    }
                }
                val subjects = if (parsedSubjects.isNotEmpty()) parsedSubjects else DEFAULT_SUBJECTS

                StudyConfig(
                    youtubeStudyEnabled = obj.optBoolean("youtubeStudyEnabled", false),
                    youtubeFilterMode = filterMode,
                    allowedYoutubeChannelIds = rawChannelIds
                        .map { normalizeChannelId(it) }
                        .filter { it.matches(Regex("UC[a-zA-Z0-9_-]{22}")) }
                        .toSet(),
                    allowedYoutubeHandles = rawHandles
                        .map { normalizeHandle(it) }
                        .filter { it.matches(Regex("@[a-z0-9._-]{3,30}")) }
                        .toSet(),
                    allowedYoutubeChannelNames = rawNames
                        .map { normalizeChannelName(it) }
                        .filter { it.length >= 2 }
                        .toSet(),
                    blockedYoutubeChannelIds = rawBlockedChannelIds
                        .map { normalizeChannelId(it) }
                        .filter { it.matches(Regex("UC[a-zA-Z0-9_-]{22}")) }
                        .toSet(),
                    blockedYoutubeHandles = rawBlockedHandles
                        .map { normalizeHandle(it) }
                        .filter { it.matches(Regex("@[a-z0-9._-]{3,30}")) }
                        .toSet(),
                    blockedYoutubeChannelNames = rawBlockedNames
                        .map { normalizeChannelName(it) }
                        .filter { it.length >= 2 }
                        .toSet(),
                    youtubeBlockUnreadableMetadata = obj.optBoolean("youtubeBlockUnreadableMetadata", false),
                    youtubeBlockHomeScreen = obj.optBoolean("youtubeBlockHomeScreen", true),
                    youtubeBlockPipOutsideApp = obj.optBoolean("youtubeBlockPipOutsideApp", true),
                    youtubeBlockComments = obj.optBoolean("youtubeBlockComments", true),
                    chromeStudyAllowlistEnabled = obj.optBoolean("chromeStudyAllowlistEnabled", false),
                    chromeAllowedSites = rawChromeSites
                        .mapNotNull { parseStudyHost(it) }
                        .toSet(),
                    chromeBlockUnreadableUrl = obj.optBoolean("chromeBlockUnreadableUrl", true),
                    instagramDirectOnlyEnabled = obj.optBoolean("instagramDirectOnlyEnabled", false),
                    instagramDirectPackages = rawIgPackages,
                    scheduledChatEnabled = obj.optBoolean("scheduledChatEnabled", false),
                    chatApps = JsonUtils.parseStringSet(
                        obj.optJSONArray("chatApps")?.toString()
                    ),
                    chatWindowStartTod = obj.optInt("chatWindowStartTod", 18 * 60).coerceIn(0, 1439),
                    chatWindowEndTod = obj.optInt("chatWindowEndTod", 19 * 60).coerceIn(0, 1439),
                    hourlyChatLimitEnabled = obj.optBoolean("hourlyChatLimitEnabled", false),
                    hourlyChatLimitMins = obj.optInt("hourlyChatLimitMins", 10).coerceIn(1, 60),
                    offlineLearningAutoDnd = obj.optBoolean("offlineLearningAutoDnd", true),
                    offlineLearningAllowlist = JsonUtils.parseStringSet(
                        obj.optJSONArray("offlineLearningAllowlist")?.toString()
                    ),
                    offlineBlockRecents = obj.optBoolean("offlineBlockRecents", true),
                    keepBottomBarBlockedInApps = obj.optBoolean("keepBottomBarBlockedInApps", false),
                    focusBlackoutLauncherEnabled = obj.optBoolean("focusBlackoutLauncherEnabled", false),
                    blockPowerMenuDuringFocus = obj.optBoolean("blockPowerMenuDuringFocus", true),
                    autostartOnBoot = obj.optBoolean("autostartOnBoot", true),
                    floatingTimerEnabled = obj.optBoolean("floatingTimerEnabled", true),
                    floatingBrainDumpEnabled = obj.optBoolean("floatingBrainDumpEnabled", true),
                    transitionWarningsEnabled = obj.optBoolean("transitionWarningsEnabled", true),
                    antiDriftPulseEnabled = obj.optBoolean("antiDriftPulseEnabled", true),
                    antiDriftPulseMins = obj.optInt("antiDriftPulseMins", 15).coerceIn(10, 45),
                    ifThenCue = obj.optString("ifThenCue", ""),
                    settingsEditCooldownEnabled = obj.optBoolean("settingsEditCooldownEnabled", false),
                    settingsEditMaxPerDay = obj.optInt("settingsEditMaxPerDay", 2).coerceIn(1, 5),
                    chatReopenCooldownEnabled = obj.optBoolean("chatReopenCooldownEnabled", false),
                    chatReopenCooldownMins = obj.optInt("chatReopenCooldownMins", 10).coerceIn(2, 30),
                    topThreeTodosOnly = obj.optBoolean("topThreeTodosOnly", true),
                    activeSubjectTag = obj.optString("activeSubjectTag", subjects.first()).ifBlank { subjects.first() },
                    customSubjects = subjects,
                    blockNotificationShadeInFocus = obj.optBoolean("blockNotificationShadeInFocus", false),
                    blockNotificationShadeInPomodoro = obj.optBoolean("blockNotificationShadeInPomodoro", false),
                    blockNotificationShadeInOffline = obj.optBoolean("blockNotificationShadeInOffline", false),
                    studySchedules = parseSchedules(obj.optJSONArray("studySchedules")),
                    morningPlannerEnabled = obj.optBoolean("morningPlannerEnabled", false),
                    morningPlannerTod = obj.optInt("morningPlannerTod", 7 * 60).coerceIn(0, 1439),
                    morningAnkiMandatory = obj.optBoolean("morningAnkiMandatory", false),
                    morningAnkiDeckName = obj.optString("morningAnkiDeckName", ""),
                    morningAnkiDeckId = obj.optLong("morningAnkiDeckId", -1L),
                    morningAnkiDurationMins = obj.optInt("morningAnkiDurationMins", 15),
                    morningAnkiAllowlist = JsonUtils.parseStringSet(
                        obj.optJSONArray("morningAnkiAllowlist")?.toString()
                    ),
                )
            }.getOrDefault(StudyConfig())
        }

        private fun parseSchedules(arr: org.json.JSONArray?): List<StudyScheduleWindow> {
            if (arr == null) return emptyList()
            val out = mutableListOf<StudyScheduleWindow>()
            for (i in 0 until arr.length().coerceAtMost(12)) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                if (id.isEmpty()) continue
                val startTod = o.optInt("startTod", 17 * 60).coerceIn(0, 1439)
                val endTod = o.optInt("endTod", 18 * 60).coerceIn(0, 1439)
                if (startTod == endTod) continue
                val mode = if (o.optString("mode", StudyScheduleWindow.MODE_FOCUS) == StudyScheduleWindow.MODE_OFFLINE) {
                    StudyScheduleWindow.MODE_OFFLINE
                } else {
                    StudyScheduleWindow.MODE_FOCUS
                }
                val daysArr = o.optJSONArray("daysOfWeek")
                val days = mutableSetOf<Int>()
                if (daysArr != null) {
                    for (j in 0 until daysArr.length()) {
                        val d = daysArr.optInt(j, -1)
                        if (d in 1..7) days.add(d)
                    }
                }
                out.add(
                    StudyScheduleWindow(
                        id = id,
                        label = o.optString("label", "Study Block").trim().ifBlank { "Study Block" },
                        startTod = startTod,
                        endTod = endTod,
                        mode = mode,
                        usePomodoro = o.optBoolean("usePomodoro", false),
                        daysOfWeek = if (days.isNotEmpty()) days else setOf(1, 2, 3, 4, 5, 6, 7),
                        isEnabled = o.optBoolean("isEnabled", true),
                    )
                )
            }
            return out
        }
    }
}

/** One dated occurrence, shared by the prompt and the automatic fallback. */
data class StudyOccurrence(val window: StudyScheduleWindow, val startMs: Long) {
    val endMs = Calendar.getInstance().apply {
        timeInMillis = startMs
        if (window.endTod < window.startTod) add(Calendar.DAY_OF_YEAR, 1)
        set(Calendar.HOUR_OF_DAY, window.endTod / 60)
        set(Calendar.MINUTE, window.endTod % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val fallbackMs = startMs + StudyScheduleWindow.AUTO_OFFLINE_DELAY_MINUTES * 60_000L
}

data class StudyScheduleWindow(
    val id: String = "",
    val label: String = "Study Block",
    val startTod: Int = 17 * 60,
    val endTod: Int = 18 * 60,
    val mode: String = MODE_FOCUS,
    val usePomodoro: Boolean = false,
    val daysOfWeek: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7), // ISO: 1=Mon .. 7=Sun
    val isEnabled: Boolean = true,
) {
    companion object {
        const val MODE_FOCUS = "focus"
        const val MODE_OFFLINE = "offline"
        const val PRE_NOTIFY_MINUTES = 5
        const val AUTO_OFFLINE_DELAY_MINUTES = 10
    }

    fun durationMinutes(): Int =
        if (endTod > startTod) endTod - startTod else (1440 - startTod) + endTod

    fun covers(old: StudyScheduleWindow): Boolean {
        if (!isEnabled || startTod == endTod) return false
        val offset = (old.startTod - startTod + 1440) % 1440
        if (offset + old.durationMinutes() > durationMinutes()) return false
        return old.daysOfWeek.all { day ->
            val startDay = if (startTod <= old.startTod) day else if (day == 1) 7 else day - 1
            startDay in daysOfWeek
        }
    }

    /** Returns remaining minutes if active at `(isoDay, minuteOfDay)`, else `0`. Handles overnight windows. */
    fun remainingMinutesAt(isoDay: Int, prevIsoDay: Int, minuteOfDay: Int): Int {
        if (!isEnabled || startTod == endTod) return 0
        return if (endTod > startTod) {
            if (isoDay in daysOfWeek && minuteOfDay in startTod until endTod) {
                endTod - minuteOfDay
            } else 0
        } else {
            when {
                isoDay in daysOfWeek && minuteOfDay >= startTod -> (1440 - minuteOfDay) + endTod
                prevIsoDay in daysOfWeek && minuteOfDay < endTod -> endTod - minuteOfDay
                else -> 0
            }
        }
    }

    fun activeStartEpochMs(nowMs: Long): Long? {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val day = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 + 1
        val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        if (remainingMinutesAt(day, if (day == 1) 7 else day - 1, minute) <= 0) return null
        if (minute < startTod) cal.add(Calendar.DAY_OF_YEAR, -1)
        cal.set(Calendar.HOUR_OF_DAY, startTod / 60)
        cal.set(Calendar.MINUTE, startTod % 60)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    /** Returns the next future start epoch ms strictly after `nowMs`, or null if disabled. */
    fun nextStartEpochMs(nowMs: Long = System.currentTimeMillis()): Long? {
        if (!isEnabled || startTod == endTod || daysOfWeek.isEmpty()) return null
        val startH = startTod / 60
        val startM = startTod % 60
        for (offset in 0..7) {
            val cal = java.util.Calendar.getInstance().apply {
                timeInMillis = nowMs
                add(java.util.Calendar.DAY_OF_YEAR, offset)
                set(java.util.Calendar.HOUR_OF_DAY, startH)
                set(java.util.Calendar.MINUTE, startM)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= nowMs) continue
            val calDow = cal.get(java.util.Calendar.DAY_OF_WEEK)
            val isoDay = if (calDow == java.util.Calendar.SUNDAY) 7 else calDow - 1
            if (isoDay in daysOfWeek) return cal.timeInMillis
        }
        return null
    }

    /**
     * Returns the earliest upcoming alarm trigger strictly after `nowMs`:
     * - If currently inside the first `AUTO_OFFLINE_DELAY_MINUTES` of an active window,
     *   schedules the exact `start + 10 min` auto-offline fallback deadline.
     * - Otherwise schedules `start - 5 min` (confirmation screen) or `start`.
     */
    fun nextAlarmEpochMs(
        nowMs: Long = System.currentTimeMillis(),
        leadMinutes: Int = PRE_NOTIFY_MINUTES,
    ): Long? {
        if (!isEnabled || startTod == endTod || daysOfWeek.isEmpty()) return null
        activeStartEpochMs(nowMs)?.let { start ->
            val occurrence = StudyOccurrence(this, start)
            if (occurrence.fallbackMs > nowMs && occurrence.fallbackMs < occurrence.endMs) {
                return occurrence.fallbackMs
            }
        }

        val startMs = nextStartEpochMs(nowMs) ?: return null
        val leadMs = startMs - (leadMinutes * 60_000L)
        return if (leadMs > nowMs) leadMs else startMs
    }
}
