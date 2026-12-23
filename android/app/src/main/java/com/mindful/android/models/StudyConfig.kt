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

    // Offline Learning Auto-DND
    val offlineLearningAutoDnd: Boolean = true,

    // Morning Planner & Mandatory Anki
    val morningPlannerEnabled: Boolean = false,
    val morningPlannerTod: Int = 7 * 60, // 7:00 AM
    val morningAnkiMandatory: Boolean = false,
    val morningAnkiDeckName: String = "",
    val morningAnkiDeckId: Long = -1L,
    val morningAnkiDurationMins: Int = 15,
    val morningAnkiAllowlist: Set<String> = emptySet(),
) {
    companion object {
        fun normalizeHandle(raw: String): String {
            val trimmed = raw.trim().lowercase(Locale.ROOT)
                .removePrefix("https://youtube.com/")
                .removePrefix("https://www.youtube.com/")
                .removePrefix("http://youtube.com/")
                .removePrefix("http://www.youtube.com/")
                .substringBefore('/')
                .substringBefore('?')
            return if (trimmed.startsWith("@")) trimmed else if (trimmed.isNotEmpty()) "@$trimmed" else ""
        }

        fun normalizeChannelId(raw: String): String {
            val trimmed = raw.trim()
                .removePrefix("https://youtube.com/channel/")
                .removePrefix("https://www.youtube.com/channel/")
                .removePrefix("http://youtube.com/channel/")
                .removePrefix("http://www.youtube.com/channel/")
                .substringBefore('/')
                .substringBefore('?')
            return trimmed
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
                        .filter { it.startsWith("UC") && it.length >= 20 }
                        .toSet(),
                    allowedYoutubeHandles = rawHandles
                        .map { normalizeHandle(it) }
                        .filter { it.length > 1 }
                        .toSet(),
                    chromeStudyAllowlistEnabled = obj.optBoolean("chromeStudyAllowlistEnabled", false),
                    chromeAllowedSites = rawChromeSites
                        .map { Utils.normalizeHost(it) }
                        .filter { it.isNotEmpty() }
                        .toSet(),
                    chromeBlockUnreadableUrl = obj.optBoolean("chromeBlockUnreadableUrl", true),
                    instagramDirectOnlyEnabled = obj.optBoolean("instagramDirectOnlyEnabled", false),
                    instagramDirectPackages = rawIgPackages,
                    scheduledChatEnabled = obj.optBoolean("scheduledChatEnabled", false),
                    chatApps = JsonUtils.parseStringSet(
                        obj.optJSONArray("chatApps")?.toString()
                    ),
                    chatWindowStartTod = obj.optInt("chatWindowStartTod", 18 * 60),
                    chatWindowEndTod = obj.optInt("chatWindowEndTod", 19 * 60),
                    hourlyChatLimitEnabled = obj.optBoolean("hourlyChatLimitEnabled", false),
                    hourlyChatLimitMins = obj.optInt("hourlyChatLimitMins", 10).coerceIn(1, 60),
                    offlineLearningAutoDnd = obj.optBoolean("offlineLearningAutoDnd", true),
                    morningPlannerEnabled = obj.optBoolean("morningPlannerEnabled", false),
                    morningPlannerTod = obj.optInt("morningPlannerTod", 7 * 60),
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
