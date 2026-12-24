package com.mindful.android.services.accessibility

import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.mindful.android.AppConstants
import com.mindful.android.models.StudyConfig
import com.mindful.android.utils.Utils
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Enforces study-focused content controls:
 * 1. YouTube Study Mode (canonical channel ID or exact normalized @handle allowlist)
 * 2. Instagram Direct-only (keeps inbox/threads open; blocks feed, Stories, Reels, Explore)
 * 3. Chrome Study Allowlist (permits only configured sites during active focus session)
 */
class StudyContentManager(
    private val context: Context,
    private val onBlocked: (reason: String, detail: String?) -> Unit,
    private val onMetadataPending: (packageName: String) -> Unit,
) {
    companion object {
        private const val TAG = "Mindful.StudyContentManager"
        private const val MAX_YOUTUBE_METADATA_RETRIES = 3
        // Display names and owner descriptions are user-controlled text, not identity.
        private const val YOUTUBE_HANDLE_ID = "channel_handle"
        private const val YOUTUBE_CHANNEL_ID = "channel_id"

        // Known Instagram view IDs for inbox/threads vs distracting surfaces
        private val IG_DM_VIEW_IDS = listOf(
            "direct_inbox_container",
            "direct_thread_container",
            "direct_inbox_recycler_view",
            "row_thread_composer_edittext",
            "message_list",
            "direct_private_share_sheet",
        )
        private val IG_DISTRACTING_VIEW_IDS = listOf(
            "clips_video_container",          // Reels
            "action_bar_search_edit_text",    // Explore
            "reel_viewer_root",               // Stories viewer
            "tray_play_container",            // Stories tray
            "feed_timeline_container",        // Home Feed
            "main_feed_recycler_view",        // Home Feed
        )
        private val YOUTUBE_CHANNEL_ID_REGEX = Regex("UC[a-zA-Z0-9_-]{22}")
        private val YOUTUBE_HANDLE_REGEX = Regex("@[a-zA-Z0-9._-]{3,30}")

        // Shared across service + FgMethodCallHandler so the UI can display live classification status
        val variantSupportStatus = ConcurrentHashMap<String, String>()
    }

    private val youtubeMetadataRetryCount = AtomicInteger(0)
    private val instagramMetadataRetryCount = AtomicInteger(0)
    private var lastYoutubeRetryMs = -500L
    private var lastInstagramRetryMs = -500L

    /**
     * Checks YouTube Study Mode for a video/channel screen.
     * Independent from Mindful's Shorts blocking.
     * Missing channel metadata is treated as an explicit pending state with bounded retries.
     */
    @Synchronized
    fun checkYouTubeStudyMode(
        node: AccessibilityNodeInfo,
        studyConfig: StudyConfig,
        packageName: String,
    ) {
        if (!studyConfig.youtubeStudyEnabled) return

        val isWatchScreen =
            node.findAccessibilityNodeInfosByViewId("$packageName:id/watch_player").isNotEmpty() ||
                node.findAccessibilityNodeInfosByViewId("$packageName:id/player_view").isNotEmpty()
        if (!isWatchScreen) {
            resetYoutubeMetadataRetries()
            return
        }

        // Match only exact values exposed in canonical-identity fields. An approved
        // handle pasted into a channel display name must not authorize playback.
        fun identityValues(id: String, pattern: Regex): Set<String> =
            node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                .filter { it.isVisibleToUser }
                .flatMap { listOfNotNull(it.text?.toString()?.trim(), it.contentDescription?.toString()?.trim()) }
                .filter { it.matches(pattern) }.toSet()
        val channelIds = identityValues(YOUTUBE_CHANNEL_ID, YOUTUBE_CHANNEL_ID_REGEX)
        val handles = identityValues(YOUTUBE_HANDLE_ID, YOUTUBE_HANDLE_REGEX)
            .map { StudyConfig.normalizeHandle(it) }.toSet()

        if (channelIds.isEmpty() && handles.isEmpty()) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastYoutubeRetryMs < 450L && youtubeMetadataRetryCount.get() <= MAX_YOUTUBE_METADATA_RETRIES) {
                onMetadataPending(packageName)
                return
            }
            lastYoutubeRetryMs = now
            val attempt = youtubeMetadataRetryCount.incrementAndGet()
            if (attempt <= MAX_YOUTUBE_METADATA_RETRIES) {
                Log.d(
                    TAG,
                    "checkYouTubeStudyMode: Metadata missing (retry $attempt/$MAX_YOUTUBE_METADATA_RETRIES)"
                )
                onMetadataPending(packageName)
                return
            }
            onBlocked(
                "YOUTUBE_STUDY",
                "Channel metadata unavailable after $MAX_YOUTUBE_METADATA_RETRIES retries. Blocked for Study Mode safety."
            )
            return
        }

        resetYoutubeMetadataRetries()
        val idAllowed = channelIds.size == 1 && channelIds.all { it in studyConfig.allowedYoutubeChannelIds }
        val handleAllowed = handles.size == 1 && handles.all { it in studyConfig.allowedYoutubeHandles }

        if (!idAllowed && !handleAllowed) {
            val found = (handles.firstOrNull() ?: channelIds.firstOrNull() ?: "unknown channel")
            Log.d(TAG, "checkYouTubeStudyMode: Blocking unapproved channel: $found")
            onBlocked(
                "YOUTUBE_STUDY",
                "Channel '$found' is not on your YouTube Study allowlist."
            )
        }
    }

    fun resetYoutubeMetadataRetries() {
        youtubeMetadataRetryCount.set(0)
        lastYoutubeRetryMs = -500L
    }

    fun resetInstagramMetadataRetries() {
        instagramMetadataRetryCount.set(0)
        lastInstagramRetryMs = -500L
    }

    /**
     * Enforces Instagram Direct-only mode: keeps inbox & threads usable while blocking
     * feed, Stories, Reels, and Explore. Explicitly reports unsupported variants if no
     * known signals are detected.
     */
    fun checkInstagramDirectOnly(
        node: AccessibilityNodeInfo,
        studyConfig: StudyConfig,
        packageName: String,
    ) {
        if (!studyConfig.instagramDirectOnlyEnabled) return
        if (packageName !in studyConfig.instagramDirectPackages) return
        if (packageName == AppConstants.INSTAGRAM_BASEL_PACKAGE) {
            variantSupportStatus[packageName] = "unsupported_variant"
            return
        }

        fun visible(id: String): Boolean = node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
            .any { it.isVisibleToUser }
        // Full-screen distracting viewers take precedence over an inbox/DM share sheet.
        val inDirectScreen = IG_DM_VIEW_IDS.any { visible(it) }
        val inDistractingScreen = IG_DISTRACTING_VIEW_IDS.take(3).any { visible(it) } ||
            (!inDirectScreen && IG_DISTRACTING_VIEW_IDS.any { visible(it) })
        if (inDistractingScreen) {
            resetInstagramMetadataRetries()
            variantSupportStatus[packageName] = "supported"
            onBlocked(
                "INSTAGRAM_DIRECT_ONLY",
                "Instagram Direct-only mode is active. Feed, Stories, Reels, and Explore are blocked."
            )
            return
        }
        if (inDirectScreen) {
            resetInstagramMetadataRetries()
            variantSupportStatus[packageName] = "supported"
            return
        }

        // Briefly tolerate transient loading; never silently treat an unknown
        // Instagram layout as approved once the bounded retries are exhausted.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastInstagramRetryMs < 450L && instagramMetadataRetryCount.get() <= MAX_YOUTUBE_METADATA_RETRIES) {
            onMetadataPending(packageName)
            return
        }
        lastInstagramRetryMs = now
        val attempt = instagramMetadataRetryCount.incrementAndGet()
        if (attempt <= MAX_YOUTUBE_METADATA_RETRIES) {
            onMetadataPending(packageName)
            return
        }
        variantSupportStatus[packageName] = "unsupported_variant"
        onBlocked("INSTAGRAM_DIRECT_ONLY", "Instagram screen could not be verified as Direct messages.")
    }

    /**
     * Enforces Chrome Study Allowlist during an active focus session.
     * Uses subdomain matching via [Utils.isHostMatched] and explicitly handles
     * incognito or unreadable URLs.
     */
    fun checkChromeStudyAllowlist(
        extractedUrl: String,
        isIncognito: Boolean,
        isFocusActive: Boolean,
        studyConfig: StudyConfig,
        browserPackage: String,
    ): Boolean {
        if (!studyConfig.chromeStudyAllowlistEnabled || !isFocusActive) return false

        if (isIncognito || extractedUrl.isBlank()) {
            if (studyConfig.chromeBlockUnreadableUrl) {
                onBlocked(
                    "CHROME_STUDY_ALLOWLIST",
                    if (isIncognito) {
                        "Incognito tabs are blocked during Chrome Study Allowlist mode."
                    } else {
                        "Browser URL could not be read in $browserPackage. Blocked for focus safety."
                    }
                )
                return true
            }
            return false
        }

        val host = StudyConfig.parseStudyHost(extractedUrl)
        if (host == null) {
            if (studyConfig.chromeBlockUnreadableUrl) {
                onBlocked("CHROME_STUDY_ALLOWLIST", "Browser address could not be verified.")
                return true
            }
            return false
        }
        if (!Utils.isHostMatched(host, studyConfig.chromeAllowedSites)) {
            onBlocked(
                "CHROME_STUDY_ALLOWLIST",
                "'$host' is not on your Chrome Study allowlist."
            )
            return true
        }
        return false
    }

}
