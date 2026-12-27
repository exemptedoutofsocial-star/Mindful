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
 * 1. YouTube Study Mode (multi-signal: MediaSession + oEmbed/search + Accessibility, allowlist & blocklist)
 * 2. Instagram Direct-only (keeps inbox/threads open; blocks feed, Stories, Reels, Explore)
 * 3. Chrome Study Allowlist (permits only configured sites during active focus session)
 */
class StudyContentManager(
    private val context: Context,
    private val onBlocked: (reason: String, detail: String?) -> Unit,
    private val onMetadataPending: (packageName: String) -> Unit,
    private val mediaSessionIdentityProvider: () -> YoutubeChannelEngine.ChannelIdentity? = { null },
    private val isPackageForeground: (String) -> Boolean = { true },
) {
    companion object {
        private const val TAG = "Mindful.StudyContentManager"
        private const val MAX_YOUTUBE_METADATA_RETRIES = 5
        private const val MAX_BFS_NODES = 280
        private const val FULLSCREEN_APPROVAL_TTL_MS = 30L * 60L * 1000L

        // Known YouTube channel/owner view IDs (legacy + modern + Shorts + forks like ReVanced/NewPipe/SmartTube)
        private val YOUTUBE_OWNER_VIEW_IDS = listOf(
            "channel_handle",
            "channel_id",
            "channel_name",
            "owner",
            "owner_name",
            "owner_container",
            "channel_title",
            "video_owner",
            "channel_attribution",
            "compact_channel_bar",
            "subscribe_button",
            "channel_bar",
            "watch_metadata_owner",
            "author",
            "uploader",
            "reel_channel_name",
            "reel_player_header",
            "reel_metadata_view",
            "reel_multi_format_link",
        )
        private val YOUTUBE_SHORTS_VIEW_IDS = listOf(
            "reel_player_underlay",
            "reel_recycler",
            "reel_player_page_container",
            "reel_player_overlay_container",
        )
        private val YOUTUBE_AD_VIEW_IDS = listOf(
            "ad_badge",
            "skip_ad_button",
            "ad_progress_text",
            "ad_countdown",
            "ad_info_icon",
            "sponsored_badge",
        )
        private val YOUTUBE_TITLE_VIEW_IDS = listOf(
            "title",
            "video_title",
            "player_video_title_view",
            "reel_title",
            "reel_player_page_header",
        )
        private val YOUTUBE_MINIPLAYER_DISMISS_IDS = listOf(
            "modern_miniplayer_close",
            "miniplayer_close_button",
            "mini_player_dismiss_button",
            "floaty_close_button",
            "close_button",
        )
        private val YOUTUBE_EXCLUDED_ID_HINTS = listOf(
            "comment",
            "composer",
            "input",
            "search_edit",
            "description_content",
            "expanded_description",
            "related",
            "playlist",
        )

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
        private val SUBSCRIBE_LABEL_REGEX = Regex(
            "(?:unsubscribe from|subscribed to|subscribe to|go to channel|navigate to channel|visit channel|join)\\s+([^.,\\n]{2,80})",
            RegexOption.IGNORE_CASE
        )

        // Shared across service + FgMethodCallHandler so the UI can display live classification status
        val variantSupportStatus = ConcurrentHashMap<String, String>()
    }

    private data class ExtractedYoutubeIdentity(
        val channelIds: Set<String> = emptySet(),
        val handles: Set<String> = emptySet(),
        val channelNames: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean
            get() = channelIds.isEmpty() && handles.isEmpty() && channelNames.isEmpty()

        fun displayLabel(): String =
            handles.firstOrNull()
                ?: channelNames.firstOrNull()
                ?: channelIds.firstOrNull()
                ?: "unknown channel"
    }

    private val youtubeMetadataRetryCount = AtomicInteger(0)
    private val instagramMetadataRetryCount = AtomicInteger(0)
    private var lastYoutubeRetryMs = -500L
    private var lastInstagramRetryMs = -500L
    private var lastHomeRedirectMs = -2000L
    private var lastYoutubeScanElapsed = -1000L
    private var lastInstagramScanElapsed = -1000L

    // Cache the most recently verified approved video so rotating to fullscreen
    // (where YouTube hides the metadata/subscribe row) keeps playing smoothly.
    private var lastApprovedVideoTitle: String? = null
    private var lastApprovedAtMs: Long = 0L

    private fun hasVisibleViewId(node: AccessibilityNodeInfo, packageName: String, id: String): Boolean =
        runCatching {
            node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                .any { it.isVisibleToUser }
        }.getOrDefault(false)

    fun isYoutubeSearchSurface(node: AccessibilityNodeInfo, packageName: String): Boolean {
        val searchIds = listOf("search_edit_text", "search_results", "search_box", "voice_search")
        if (searchIds.any { hasVisibleViewId(node, packageName, it) }) return true
        return runCatching {
            val editable = mutableListOf<AccessibilityNodeInfo>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(node)
            var visited = 0
            while (queue.isNotEmpty() && visited < 120) {
                val cur = queue.removeFirst()
                visited++
                if (cur.isVisibleToUser && cur.isEditable) {
                    editable.add(cur)
                    break
                }
                val count = cur.childCount.coerceAtMost(16)
                for (i in 0 until count) {
                    cur.getChild(i)?.let { queue.addLast(it) }
                }
            }
            editable.isNotEmpty()
        }.getOrDefault(false)
    }

    fun isYoutubeShortsOpen(node: AccessibilityNodeInfo, packageName: String): Boolean =
        YOUTUBE_SHORTS_VIEW_IDS.any { hasVisibleViewId(node, packageName, it) }

    fun isYoutubeWatchOrShortsOpen(node: AccessibilityNodeInfo, packageName: String): Boolean =
        isYoutubeShortsOpen(node, packageName) ||
            hasVisibleViewId(node, packageName, "watch_player") ||
            hasVisibleViewId(node, packageName, "player_view")

    fun dismissYoutubeMiniPlayer(node: AccessibilityNodeInfo?, packageName: String): Boolean {
        val root = node ?: return false
        return runCatching {
            for (id in YOUTUBE_MINIPLAYER_DISMISS_IDS) {
                val btn = root.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                    .firstOrNull { it.isVisibleToUser && it.isClickable }
                if (btn != null && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return@runCatching true
                }
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 120) {
                val cur = queue.removeFirst()
                visited++
                if (!cur.isVisibleToUser) continue
                val desc = cur.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val isMiniClose = desc == "close miniplayer" ||
                    desc == "dismiss miniplayer" ||
                    desc == "close player" ||
                    desc == "dismiss video"
                if (isMiniClose) {
                    if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@runCatching true
                    }
                    val parent = cur.parent
                    if (parent != null && parent.isClickable &&
                        parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ) {
                        return@runCatching true
                    }
                }
                val count = cur.childCount.coerceAtMost(16)
                for (i in 0 until count) {
                    cur.getChild(i)?.let { queue.addLast(it) }
                }
            }
            false
        }.getOrDefault(false)
    }

    /** Tries to collapse/minimize a fullscreen video or close a Short inside YouTube without closing the app. */
    fun collapseYoutubePlayer(node: AccessibilityNodeInfo?, packageName: String): Boolean {
        val root = node ?: return false
        return runCatching {
            val collapseIds = listOf(
                "player_collapse_button",
                "collapse_button",
                "reel_player_back_button",
                "back_button",
                "navigation_up",
            )
            for (id in collapseIds) {
                val btn = root.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                    .firstOrNull { it.isVisibleToUser && it.isClickable }
                if (btn != null && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return@runCatching true
                }
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 120) {
                val cur = queue.removeFirst()
                visited++
                if (!cur.isVisibleToUser) continue
                val desc = cur.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val isCollapse = desc == "minimize" ||
                    desc == "collapse" ||
                    desc == "exit fullscreen" ||
                    desc == "navigate up"
                if (isCollapse) {
                    if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@runCatching true
                    }
                    val parent = cur.parent
                    if (parent != null && parent.isClickable &&
                        parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ) {
                        return@runCatching true
                    }
                }
                val count = cur.childCount.coerceAtMost(16)
                for (i in 0 until count) {
                    cur.getChild(i)?.let { queue.addLast(it) }
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Detects whether a YouTube comments sheet/panel is **open** on either Watch or Shorts.
     * Carefully avoids matching the collapsed "Comments" teaser row or the Search screen.
     */
    fun isYoutubeCommentsPanelOpen(node: AccessibilityNodeInfo, packageName: String): Boolean {
        if (isYoutubeSearchSurface(node, packageName)) return false
        val openCommentIds = listOf(
            "comment_composer_box",
            "comment_thread_container",
            "comments_list",
            "comments_engagement_panel",
            "reel_comments_container",
            "comment_box",
        )
        if (openCommentIds.any { hasVisibleViewId(node, packageName, it) }) return true

        val hasCommentsHeader = runCatching {
            node.findAccessibilityNodeInfosByText("Comments").any {
                it.isVisibleToUser && it.text?.toString()?.trim().equals("Comments", ignoreCase = true)
            }
        }.getOrDefault(false)
        if (!hasCommentsHeader) return false

        val openSheetCues = listOf(
            "Add a comment",
            "No comments yet",
            "Comments are turned off",
            "Sort comments",
            "Top comments",
            "Newest first",
            "Close comments",
            "Close panel",
        )
        return openSheetCues.any { cue ->
            runCatching {
                node.findAccessibilityNodeInfosByText(cue).any { it.isVisibleToUser }
            }.getOrDefault(false)
        }
    }

    /** Clicks the Close/Dismiss control on an open YouTube comments sheet without closing the video. */
    fun dismissYoutubeCommentsPanel(node: AccessibilityNodeInfo?, packageName: String): Boolean {
        val root = node ?: return false
        return runCatching {
            val closeIds = listOf(
                "engagement_panel_close_button",
                "modern_close_button",
                "visibility_button",
                "close_button",
            )
            for (id in closeIds) {
                val btn = root.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                    .firstOrNull { it.isVisibleToUser && it.isClickable }
                if (btn != null && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return@runCatching true
                }
            }
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 160) {
                val cur = queue.removeFirst()
                visited++
                if (!cur.isVisibleToUser) continue
                val desc = cur.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val isClose = desc == "close" ||
                    desc == "close comments" ||
                    desc == "close panel" ||
                    desc == "dismiss"
                if (isClose) {
                    if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@runCatching true
                    }
                    val parent = cur.parent
                    if (parent != null && parent.isClickable &&
                        parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ) {
                        return@runCatching true
                    }
                }
                val count = cur.childCount.coerceAtMost(18)
                for (i in 0 until count) {
                    cur.getChild(i)?.let { queue.addLast(it) }
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Navigates inside YouTube straight to Search without pressing BACK out of the app.
     * Returns `true` if a Search button click or Search intent succeeded.
     */
    fun openYoutubeSearch(node: AccessibilityNodeInfo?, packageName: String): Boolean {
        // Strategy 1: Tap YouTube's visible Search button directly (works on Home, Watch & Shorts)
        val clickedSearch = if (node != null) {
            runCatching {
                val searchButtonIds = listOf("menu_search", "search_button", "search_icon", "toolbar_search")
                for (id in searchButtonIds) {
                    val btn = node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                        .firstOrNull { it.isVisibleToUser && it.isClickable }
                    if (btn != null && btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return@runCatching true
                    }
                }
                val queue = ArrayDeque<AccessibilityNodeInfo>()
                queue.add(node)
                var visited = 0
                while (queue.isNotEmpty() && visited < 180) {
                    val cur = queue.removeFirst()
                    visited++
                    if (!cur.isVisibleToUser) continue
                    val desc = cur.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                    if (desc == "search" || desc == "search youtube") {
                        if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            return@runCatching true
                        }
                        val parent = cur.parent
                        if (parent != null && parent.isClickable &&
                            parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        ) {
                            return@runCatching true
                        }
                    }
                    val count = cur.childCount.coerceAtMost(18)
                    for (i in 0 until count) {
                        cur.getChild(i)?.let { queue.addLast(it) }
                    }
                }
                false
            }.getOrDefault(false)
        } else {
            false
        }

        if (clickedSearch) {
            Log.d(TAG, "openYoutubeSearch: Tapped Search button")
            return true
        }

        // Strategy 2: Open YouTube Search intent directly (stays inside YouTube!)
        val launchedSearch = runCatching {
            val searchIntent = android.content.Intent(android.content.Intent.ACTION_SEARCH).apply {
                setPackage(packageName)
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            if (searchIntent.resolveActivity(context.packageManager) == null) return@runCatching false
            context.startActivity(searchIntent)
            true
        }.getOrDefault(false)

        if (launchedSearch) {
            Log.d(TAG, "openYoutubeSearch: Launched ACTION_SEARCH intent")
            return true
        }
        return false
    }

    fun isYoutubeHomeFeedOpen(node: AccessibilityNodeInfo, packageName: String): Boolean {
        val hasPivotBar = hasVisibleViewId(node, packageName, "pivot_bar") ||
            hasVisibleViewId(node, packageName, "bottom_bar")
        if (!hasPivotBar) return false
        val homeSelected = runCatching {
            val candidates = ArrayDeque<AccessibilityNodeInfo>()
            candidates.add(node)
            var visited = 0
            var foundHomeSelected = false
            while (candidates.isNotEmpty() && visited < 180) {
                val cur = candidates.removeFirst()
                visited++
                if (!cur.isVisibleToUser) continue
                val desc = cur.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                val txt = cur.text?.toString()?.trim()?.lowercase().orEmpty()
                if (cur.isSelected && (desc == "home" || txt == "home")) {
                    foundHomeSelected = true
                    break
                }
                val count = cur.childCount.coerceAtMost(18)
                for (i in 0 until count) {
                    cur.getChild(i)?.let { candidates.addLast(it) }
                }
            }
            foundHomeSelected
        }.getOrDefault(false)
        if (homeSelected) return true
        // Secondary signal: main feed list visible with pivot bar and no watch/search surface
        return hasVisibleViewId(node, packageName, "results") &&
            hasVisibleViewId(node, packageName, "chip_cloud")
    }

    private fun redirectYoutubeHomeToSearch(node: AccessibilityNodeInfo, packageName: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastHomeRedirectMs < 1_400L) return true
        lastHomeRedirectMs = now

        if (!openYoutubeSearch(node, packageName)) {
            onBlocked(
                "YOUTUBE_STUDY_HOME",
                "YouTube Home feed is blocked in Study Mode. Use Search to open approved study channels."
            )
        }
        return true
    }

    private fun extractVideoTitle(node: AccessibilityNodeInfo, packageName: String): String? {
        for (id in YOUTUBE_TITLE_VIEW_IDS) {
            val found = runCatching {
                node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                    .firstOrNull { it.isVisibleToUser && !it.text.isNullOrBlank() }
                    ?.text?.toString()?.trim()
            }.getOrNull()
            if (!found.isNullOrBlank() && found.length >= 3) return found
        }
        return null
    }

    private fun isExcludedMetadataNode(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        if (id.isNotEmpty() && YOUTUBE_EXCLUDED_ID_HINTS.any { id.contains(it) }) return true
        return node.isEditable
    }

    private fun extractCandidatesFromText(
        raw: String?,
        ids: MutableSet<String>,
        handles: MutableSet<String>,
        names: MutableSet<String>,
        fromOwnerNode: Boolean,
    ) {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > 220) return

        YOUTUBE_CHANNEL_ID_REGEX.findAll(text).forEach { ids.add(it.value) }
        YOUTUBE_HANDLE_REGEX.findAll(text).forEach {
            handles.add(StudyConfig.normalizeHandle(it.value))
        }

        // YouTube's native accessibility labels on the channel bar / subscribe button:
        // e.g. "Subscribe to Physics Wallah.", "Go to channel Khan Academy", "Unsubscribe from 3Blue1Brown."
        SUBSCRIBE_LABEL_REGEX.findAll(text).forEach { match ->
            val candidate = match.groupValues[1]
                .replace(Regex("\\s*(channel|to get access.*)$", RegexOption.IGNORE_CASE), "")
                .trim(' ', '.', ',', ':', '-', '•', '·')
            if (candidate.length >= 2 && !candidate.equals("this", true)) {
                names.add(candidate)
            }
        }

        if (fromOwnerNode) {
            val cleaned = text
                .substringBefore(" · ")
                .substringBefore(" • ")
                .substringBefore("\n")
                .trim(' ', '.', ',', ':')
            val lower = cleaned.lowercase()
            val isGenericButtonText = lower == "subscribe" ||
                lower == "subscribed" ||
                lower == "join" ||
                lower == "share" ||
                lower == "save" ||
                lower == "download" ||
                lower == "like" ||
                lower == "dislike" ||
                lower == "remix" ||
                lower == "clip" ||
                lower == "thanks" ||
                lower == "report" ||
                lower.endsWith("subscribers") ||
                lower.endsWith("views")
            if (cleaned.length in 2..80 && !isGenericButtonText && !cleaned.startsWith("@")) {
                names.add(cleaned)
            }
        }
    }

    /**
     * Multi-strategy YouTube channel detector designed for modern Litho/Elements YouTube
     * (2024–2026) as well as legacy views and third-party YouTube clients.
     */
    private fun extractYoutubeIdentity(
        root: AccessibilityNodeInfo,
        packageName: String,
    ): ExtractedYoutubeIdentity {
        val ids = LinkedHashSet<String>()
        val handles = LinkedHashSet<String>()
        val names = LinkedHashSet<String>()

        // Strategy 1: Known owner/channel/subscribe view IDs
        for (id in YOUTUBE_OWNER_VIEW_IDS) {
            runCatching {
                root.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                    .filter { it.isVisibleToUser && !isExcludedMetadataNode(it) }
                    .forEach { n ->
                        val isOwnerText = id != "subscribe_button"
                        extractCandidatesFromText(n.text?.toString(), ids, handles, names, isOwnerText)
                        extractCandidatesFromText(n.contentDescription?.toString(), ids, handles, names, false)
                    }
            }
        }

        // Strategy 2: Bounded BFS across visible nodes (captures Litho components with no view IDs,
        // such as "Subscribe to <Channel>." and "Go to channel <Channel>").
        if (ids.isEmpty() && handles.isEmpty() && names.isEmpty()) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_BFS_NODES) {
                val cur = queue.removeFirst()
                visited++
                if (!cur.isVisibleToUser || isExcludedMetadataNode(cur)) continue

                val desc = cur.contentDescription?.toString()
                val txt = cur.text?.toString()
                if (!desc.isNullOrBlank()) {
                    extractCandidatesFromText(desc, ids, handles, names, false)
                }
                if (!txt.isNullOrBlank()) {
                    extractCandidatesFromText(txt, ids, handles, names, false)
                }

                // Short-circuit as soon as we have a high-confidence owner label
                if (ids.isNotEmpty() || handles.isNotEmpty() || names.isNotEmpty()) {
                    break
                }

                val count = cur.childCount.coerceAtMost(24)
                for (i in 0 until count) {
                    cur.getChild(i)?.let { queue.addLast(it) }
                }
            }
        }

        return ExtractedYoutubeIdentity(ids, handles, names)
    }

    /**
     * Checks YouTube Study Mode for Home-screen blocking (search-only) and watch screens.
     * Combines MediaSession metadata (authoritative in fullscreen/Litho), Accessibility fallback,
     * and YouTube oEmbed/search verification for both Allowlist and Blocklist modes.
     */
    @Synchronized
    fun checkYouTubeStudyMode(
        node: AccessibilityNodeInfo,
        studyConfig: StudyConfig,
        packageName: String,
    ) {
        if (!studyConfig.youtubeStudyEnabled) return
        val scanNow = android.os.SystemClock.elapsedRealtime()
        if (scanNow - lastYoutubeScanElapsed < 350L) return
        lastYoutubeScanElapsed = scanNow

        val isShortsScreen = isYoutubeShortsOpen(node, packageName)
        val isWatchScreen =
            hasVisibleViewId(node, packageName, "watch_player") ||
                hasVisibleViewId(node, packageName, "player_view")

        // Block YouTube comment sections on both Watch videos and Shorts (even on allowed channels!)
        if (studyConfig.youtubeBlockComments && isYoutubeCommentsPanelOpen(node, packageName)) {
            onBlocked(
                "YOUTUBE_COMMENTS",
                "YouTube comments are blocked in Study Mode."
            )
            return
        }

        if (!isWatchScreen && !isShortsScreen) {
            resetYoutubeMetadataRetries()
            // Inbuilt YouTube Home Screen Blocker: redirect Home feed straight to Search
            if (studyConfig.youtubeBlockHomeScreen &&
                !isYoutubeSearchSurface(node, packageName) &&
                isYoutubeHomeFeedOpen(node, packageName)
            ) {
                redirectYoutubeHomeToSearch(node, packageName)
            }
            return
        }

        // Never block or burn retries during video ads
        if (YOUTUBE_AD_VIEW_IDS.any { hasVisibleViewId(node, packageName, it) }) {
            resetYoutubeMetadataRetries()
            return
        }

        val videoTitle = extractVideoTitle(node, packageName)
        val axIdentity = extractYoutubeIdentity(node, packageName)
        val msIdentity = mediaSessionIdentityProvider()

        // On Shorts, MediaSession can briefly lag behind swipes, so prefer fresh Accessibility
        // channel/handle info unless MediaSession matches the visible Short title/channel.
        val msMatchesCurrent = msIdentity != null && !msIdentity.isEmpty && (
            axIdentity.isEmpty ||
                (!isShortsScreen && videoTitle == null) ||
                (!isShortsScreen && msIdentity.videoTitle.isBlank()) ||
                (videoTitle != null && msIdentity.videoTitle.equals(videoTitle, true)) ||
                msIdentity.channelNames.any { m -> axIdentity.channelNames.any { a -> a.equals(m, true) } } ||
                msIdentity.handles.any { m -> axIdentity.handles.any { a -> a.equals(m, true) } }
            )

        val surfaceLabel = if (isShortsScreen) "Shorts" else "Watch"
        val effectiveIdentity = when {
            msMatchesCurrent && !axIdentity.isEmpty -> YoutubeChannelEngine.ChannelIdentity(
                channelIds = axIdentity.channelIds + msIdentity!!.channelIds,
                handles = axIdentity.handles + msIdentity.handles,
                channelNames = axIdentity.channelNames + msIdentity.channelNames,
                videoTitle = videoTitle ?: msIdentity.videoTitle,
                videoId = msIdentity.videoId,
                source = "MediaSession+$surfaceLabel",
            )
            msMatchesCurrent -> msIdentity!!.copy(
                videoTitle = msIdentity.videoTitle.ifBlank { videoTitle.orEmpty() },
                source = "MediaSession ($surfaceLabel)",
            )
            !axIdentity.isEmpty -> YoutubeChannelEngine.ChannelIdentity(
                channelIds = axIdentity.channelIds,
                handles = axIdentity.handles,
                channelNames = axIdentity.channelNames,
                videoTitle = videoTitle.orEmpty(),
                source = "Accessibility ($surfaceLabel)",
            )
            else -> YoutubeChannelEngine.ChannelIdentity(
                videoTitle = videoTitle.orEmpty(),
                source = "Accessibility ($surfaceLabel)",
            )
        }

        val nowMs = System.currentTimeMillis()
        val isBlocklist = studyConfig.youtubeFilterMode == StudyConfig.YOUTUBE_MODE_BLOCKLIST

        if (effectiveIdentity.isEmpty) {
            // Try resolving from video title asynchronously (e.g. Litho hid channel bar but title exists)
            if (!videoTitle.isNullOrBlank() && videoTitle.length >= 4) {
                YoutubeChannelEngine.resolveVideoAsync(title = videoTitle) { resolved ->
                    if (resolved == null) return@resolveVideoAsync
                    val resolvedId = YoutubeChannelEngine.ChannelIdentity(
                        channelIds = if (resolved.channelId.isNotEmpty()) setOf(resolved.channelId) else emptySet(),
                        handles = if (resolved.handle.isNotEmpty()) setOf(resolved.handle) else emptySet(),
                        channelNames = if (resolved.name.isNotEmpty()) setOf(resolved.name) else emptySet(),
                        videoTitle = videoTitle,
                        source = "YouTube Search ($surfaceLabel)",
                    )
                    val resolvedVerdict = YoutubeChannelEngine.evaluateChannel(resolvedId, studyConfig)
                    YoutubeChannelEngine.updateTelemetry(resolvedId, resolvedVerdict)
                    if (resolvedVerdict == YoutubeChannelEngine.Verdict.BLOCKED &&
                        isPackageForeground(packageName)
                    ) {
                        val found = resolvedId.displayLabel()
                        val msg = if (isBlocklist) {
                            "Channel '$found' is on your YouTube blocked list."
                        } else {
                            "Channel '$found' is not on your YouTube Study allowlist."
                        }
                        onBlocked("YOUTUBE_STUDY", msg)
                    }
                }
            }

            // Never fail-close when using Blocklist mode.
            if (isBlocklist) {
                resetYoutubeMetadataRetries()
                return
            }

            // Keep playing if this exact video/fullscreen session was already approved recently.
            // Never reuse a null-title approval inside Shorts so swiping to a blocked Short is caught.
            val cacheFresh = (nowMs - lastApprovedAtMs) < FULLSCREEN_APPROVAL_TTL_MS
            val sameVideoOrFullscreen = if (isShortsScreen) {
                videoTitle != null && videoTitle == lastApprovedVideoTitle
            } else {
                lastApprovedVideoTitle == null ||
                    videoTitle == null ||
                    videoTitle == lastApprovedVideoTitle
            }
            if (cacheFresh && lastApprovedAtMs > 0L && sameVideoOrFullscreen) {
                resetYoutubeMetadataRetries()
                return
            }

            if (!studyConfig.youtubeBlockUnreadableMetadata) {
                resetYoutubeMetadataRetries()
                return
            }

            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            if (nowElapsed - lastYoutubeRetryMs < 450L && youtubeMetadataRetryCount.get() <= MAX_YOUTUBE_METADATA_RETRIES) {
                onMetadataPending(packageName)
                return
            }
            lastYoutubeRetryMs = nowElapsed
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
        val verdict = YoutubeChannelEngine.evaluateChannel(effectiveIdentity, studyConfig)
        YoutubeChannelEngine.updateTelemetry(effectiveIdentity, verdict)

        if (verdict == YoutubeChannelEngine.Verdict.ALLOWED) {
            lastApprovedVideoTitle = videoTitle ?: effectiveIdentity.videoTitle.ifBlank { null }
            lastApprovedAtMs = nowMs
            return
        }

        if (verdict == YoutubeChannelEngine.Verdict.BLOCKED) {
            // Avoid false blocks when allowlist contains canonical UC... IDs and we only scraped display name.
            val needsIdCheck = !isBlocklist &&
                studyConfig.allowedYoutubeChannelIds.isNotEmpty() &&
                effectiveIdentity.channelIds.isEmpty() &&
                !studyConfig.youtubeBlockUnreadableMetadata
            if (needsIdCheck) {
                YoutubeChannelEngine.resolveVideoAsync(
                    videoId = effectiveIdentity.videoId,
                    title = effectiveIdentity.videoTitle,
                    artist = effectiveIdentity.channelNames.firstOrNull().orEmpty(),
                ) { resolved ->
                    val enriched = if (resolved != null) {
                        effectiveIdentity.copy(
                            channelIds = if (resolved.channelId.isNotEmpty()) setOf(resolved.channelId) else effectiveIdentity.channelIds,
                            handles = if (resolved.handle.isNotEmpty()) effectiveIdentity.handles + resolved.handle else effectiveIdentity.handles,
                            channelNames = if (resolved.name.isNotEmpty()) effectiveIdentity.channelNames + resolved.name else effectiveIdentity.channelNames,
                            source = if (effectiveIdentity.videoId.isNotEmpty()) "YouTube oEmbed" else "YouTube Search",
                        )
                    } else {
                        effectiveIdentity
                    }
                    val verifiedVerdict = YoutubeChannelEngine.evaluateChannel(enriched, studyConfig)
                    YoutubeChannelEngine.updateTelemetry(enriched, verifiedVerdict)
                    if (verifiedVerdict == YoutubeChannelEngine.Verdict.BLOCKED) {
                        lastApprovedVideoTitle = null
                        lastApprovedAtMs = 0L
                        if (isPackageForeground(packageName)) {
                            onBlocked(
                                "YOUTUBE_STUDY",
                                "Channel '${enriched.displayLabel()}' is not on your YouTube Study allowlist."
                            )
                        }
                    } else {
                        lastApprovedVideoTitle = videoTitle ?: enriched.videoTitle.ifBlank { null }
                        lastApprovedAtMs = System.currentTimeMillis()
                    }
                }
                return
            }

            // Blocked channel detected — clear approval cache and block!
            lastApprovedVideoTitle = null
            lastApprovedAtMs = 0L
            val found = effectiveIdentity.displayLabel()
            val msg = if (isBlocklist) {
                "Channel '$found' is on your YouTube blocked list."
            } else {
                "Channel '$found' is not on your YouTube Study allowlist."
            }
            Log.d(TAG, "checkYouTubeStudyMode: Blocking channel ($found, mode=${studyConfig.youtubeFilterMode})")
            onBlocked("YOUTUBE_STUDY", msg)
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
        val scanNow = android.os.SystemClock.elapsedRealtime()
        if (scanNow - lastInstagramScanElapsed < 350L) return
        lastInstagramScanElapsed = scanNow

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
    private var pendingAddressPackage: String? = null
    private var addressRetryAfter = 0L

    fun resetBrowserAddressRetry() {
        pendingAddressPackage = null
    }

    fun checkChromeStudyAllowlist(
        extractedUrl: String,
        isIncognito: Boolean,
        isFocusActive: Boolean,
        studyConfig: StudyConfig,
        browserPackage: String,
    ): Boolean {
        if (!studyConfig.chromeStudyAllowlistEnabled || !isFocusActive) {
            resetBrowserAddressRetry()
            return false
        }
        // A real new tab or focused omnibox is filtered out by BrowserManager.
        // An unreadable page gets one retry during redirects, never a permanent pass.
        if (!isIncognito && extractedUrl.isBlank() && studyConfig.chromeBlockUnreadableUrl) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (pendingAddressPackage != browserPackage) {
                pendingAddressPackage = browserPackage
                addressRetryAfter = now + 450L
                onMetadataPending(browserPackage)
                return false
            }
            if (now < addressRetryAfter) return false
        } else {
            resetBrowserAddressRetry()
        }

        if (isIncognito || extractedUrl.isBlank()) {
            if (isIncognito || studyConfig.chromeBlockUnreadableUrl) {
                onBlocked(
                    if (isIncognito) "CHROME_INCOGNITO" else "CHROME_STUDY_ALLOWLIST",
                    if (isIncognito) {
                        "Incognito blocked — switching to a normal tab."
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
        // Keep google.com root reachable as the safe new-tab redirect landing page
        if (StudyConfig.isBrowserLandingPage(extractedUrl)) {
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
