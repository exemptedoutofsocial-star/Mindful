package com.mindful.android.models

import com.mindful.android.AppConstants
import com.mindful.android.utils.JsonUtils
import com.mindful.android.utils.Utils
import org.json.JSONObject
import java.util.Locale

data class StudyConfig(
    // YouTube Study Mode
    val youtubeStudyEnabled: Boolean = false,
    val allowedYoutubeChannelIds: Set<String> = emptySet(),
    val allowedYoutubeHandles: Set<String> = emptySet(),
    val allowedYoutubeChannelNames: Set<String> = emptySet(),
    val youtubeBlockUnreadableMetadata: Boolean = false,
    val youtubeBlockHomeScreen: Boolean = true,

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

    // Morning Planner & Mandatory Anki
    val morningPlannerEnabled: Boolean = false,
    val morningPlannerTod: Int = 7 * 60, // 7:00 AM
    val morningAnkiMandatory: Boolean = false,
    val morningAnkiDeckName: String = "",
    val morningAnkiDeckId: Long = -1L,
    val morningAnkiDurationMins: Int = 15,
    val morningAnkiAllowlist: Set<String> = emptySet(),
) {
    val hasYoutubeAllowlist: Boolean
        get() = allowedYoutubeChannelIds.isNotEmpty() ||
            allowedYoutubeHandles.isNotEmpty() ||
            allowedYoutubeChannelNames.isNotEmpty()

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
        return (previous.youtubeStudyEnabled && (!youtubeStudyEnabled ||
                !previous.allowedYoutubeChannelIds.containsAll(allowedYoutubeChannelIds) ||
                !previous.allowedYoutubeHandles.containsAll(allowedYoutubeHandles) ||
                !previous.allowedYoutubeChannelNames.containsAll(allowedYoutubeChannelNames) ||
                (previous.youtubeBlockUnreadableMetadata && !youtubeBlockUnreadableMetadata) ||
                (previous.youtubeBlockHomeScreen && !youtubeBlockHomeScreen))) ||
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
            (previous.offlineLearningAutoDnd && !offlineLearningAutoDnd) ||
            (previous.offlineBlockRecents && !offlineBlockRecents) ||
            (previous.keepBottomBarBlockedInApps && !keepBottomBarBlockedInApps) ||
            (previous.focusBlackoutLauncherEnabled && !focusBlackoutLauncherEnabled) ||
            (previous.blockPowerMenuDuringFocus && !blockPowerMenuDuringFocus) ||
            (previous.autostartOnBoot && !autostartOnBoot) ||
            (previous.chatReopenCooldownEnabled && (!chatReopenCooldownEnabled ||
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
                val rawChromeSites = JsonUtils.parseStringSet(
                    obj.optJSONArray("chromeAllowedSites")?.toString()
                )
                val rawIgPackages = JsonUtils.parseStringSet(
                    obj.optJSONArray("instagramDirectPackages")?.toString()
                ).ifEmpty { setOf(AppConstants.INSTAGRAM_PACKAGE) }

                StudyConfig(
                    youtubeStudyEnabled = obj.optBoolean("youtubeStudyEnabled", false),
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
                    youtubeBlockUnreadableMetadata = obj.optBoolean("youtubeBlockUnreadableMetadata", false),
                    youtubeBlockHomeScreen = obj.optBoolean("youtubeBlockHomeScreen", true),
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
                    activeSubjectTag = obj.optString("activeSubjectTag", "Class 11").ifBlank { "Class 11" },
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
    }
}
