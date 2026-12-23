package com.mindful.android.services.accessibility

import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.mindful.android.AppConstants
import com.mindful.android.models.StudyConfig
import com.mindful.android.utils.Utils
import java.util.Locale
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
) {
    companion object {
        private const val TAG = "Mindful.StudyContentManager"
        private const val MAX_YOUTUBE_METADATA_RETRIES = 3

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
        private val YOUTUBE_CHANNEL_ID_REGEX = Regex("""UC[a-zA-Z0-9_-]{22}""")
        private val YOUTUBE_HANDLE_REGEX = Regex("""@[a-zA-Z0-9._-]{3,30}""")

        // Shared across service + FgMethodCallHandler so the UI can display live classification status
        val variantSupportStatus = ConcurrentHashMap<String, String>()
    }

    private val youtubeMetadataRetryCount = AtomicInteger(0)
    private val lastYoutubeTitleHash = AtomicInteger(0)

    /**
     * Checks YouTube Study Mode for a video/channel screen.
     * Independent from Mindful's Shorts blocking.
     * Missing channel metadata is treated as an explicit pending state with bounded retries.
     */
    fun checkYouTubeStudyMode(
        node: AccessibilityNodeInfo,
        studyConfig: StudyConfig,
        packageName: String,
    ) {
        if (!studyConfig.youtubeStudyEnabled) return
        if (studyConfig.allowedYoutubeChannelIds.isEmpty() && studyConfig.allowedYoutubeHandles.isEmpty()) {
            return
        }

        val isWatchScreen =
            node.findAccessibilityNodeInfosByViewId("$packageName:id/watch_player").isNotEmpty() ||
                node.findAccessibilityNodeInfosByViewId("$packageName:id/player_view").isNotEmpty()
        if (!isWatchScreen) {
            youtubeMetadataRetryCount.set(0)
            return
        }

        val collectedText = StringBuilder()
        collectNodeText(node, collectedText, maxNodes = 80)
        val text = collectedText.toString()

        val titleHash = text.take(120).hashCode()
        if (titleHash != lastYoutubeTitleHash.getAndSet(titleHash)) {
            youtubeMetadataRetryCount.set(0)
        }

        val channelIds = YOUTUBE_CHANNEL_ID_REGEX.findAll(text).map { it.value }.toSet()
        val handles = YOUTUBE_HANDLE_REGEX.findAll(text)
            .map { StudyConfig.normalizeHandle(it.value) }
            .filter { it.isNotEmpty() }
            .toSet()

        if (channelIds.isEmpty() && handles.isEmpty()) {
            val attempt = youtubeMetadataRetryCount.incrementAndGet()
            if (attempt <= MAX_YOUTUBE_METADATA_RETRIES) {
                Log.d(
                    TAG,
                    "checkYouTubeStudyMode: Metadata missing (retry $attempt/$MAX_YOUTUBE_METADATA_RETRIES)"
                )
                return
            }
            onBlocked(
                "YOUTUBE_STUDY",
                "Channel metadata unavailable after $MAX_YOUTUBE_METADATA_RETRIES retries. Blocked for Study Mode safety."
            )
            return
        }

        youtubeMetadataRetryCount.set(0)
        val idAllowed = channelIds.any { it in studyConfig.allowedYoutubeChannelIds }
        val handleAllowed = handles.any { it in studyConfig.allowedYoutubeHandles }

        if (!idAllowed && !handleAllowed) {
            val found = (handles.firstOrNull() ?: channelIds.firstOrNull() ?: "unknown channel")
            Log.d(TAG, "checkYouTubeStudyMode: Blocking unapproved channel: $found")
            onBlocked(
                "YOUTUBE_STUDY",
                "Channel '$found' is not on your YouTube Study allowlist."
            )
        }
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

        val inDirectScreen = IG_DM_VIEW_IDS.any { id ->
            node.findAccessibilityNodeInfosByViewId("$packageName:id/$id").isNotEmpty()
        }
        if (inDirectScreen) {
            variantSupportStatus[packageName] = "supported"
            return
        }

        val inDistractingScreen = IG_DISTRACTING_VIEW_IDS.any { id ->
            node.findAccessibilityNodeInfosByViewId("$packageName:id/$id").isNotEmpty()
        }
        if (inDistractingScreen) {
            variantSupportStatus[packageName] = "supported"
            onBlocked(
                "INSTAGRAM_DIRECT_ONLY",
                "Instagram Direct-only mode is active. Feed, Stories, Reels, and Explore are blocked."
            )
            return
        }

        // If neither DM nor known distracting IDs are exposed (e.g. Basel or updated layout)
        if (packageName == AppConstants.INSTAGRAM_BASEL_PACKAGE ||
            !variantSupportStatus.containsKey(packageName)
        ) {
            variantSupportStatus[packageName] = "unsupported_variant"
            Log.w(TAG, "checkInstagramDirectOnly: $packageName could not be classified reliably")
        }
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
        if (studyConfig.chromeAllowedSites.isEmpty()) return false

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

        val host = Utils.parseHostNameFromUrl(extractedUrl) ?: return false
        if (!Utils.isHostMatched(host, studyConfig.chromeAllowedSites)) {
            onBlocked(
                "CHROME_STUDY_ALLOWLIST",
                "'$host' is not on your Chrome Study allowlist."
            )
            return true
        }
        return false
    }

    private fun collectNodeText(
        root: AccessibilityNodeInfo?,
        out: StringBuilder,
        maxNodes: Int,
    ) {
        if (root == null) return
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < maxNodes) {
            val current = stack.removeLast()
            visited++
            current.text?.let {
                if (it.isNotBlank()) out.append(it).append(' ')
            }
            current.contentDescription?.let {
                if (it.isNotBlank()) out.append(it).append(' ')
            }
            current.viewIdResourceName?.let {
                if (it.contains("UC")) out.append(it).append(' ')
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { stack.add(it) }
            }
        }
    }
}
