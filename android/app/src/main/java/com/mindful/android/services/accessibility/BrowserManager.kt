package com.mindful.android.services.accessibility

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Browser
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.core.net.toUri
import com.mindful.android.R
import com.mindful.android.models.StudyConfig
import com.mindful.android.models.Wellbeing
import com.mindful.android.utils.NsfwDomains
import com.mindful.android.utils.NsfwKeywords
import com.mindful.android.utils.ThreadUtils
import com.mindful.android.utils.Utils
import com.mindful.android.utils.executors.Throttler

class BrowserManager(
    private val context: Context,
    private val shortsPlatformManager: ShortsPlatformManager,
    private val studyContentManager: StudyContentManager,
    private val blockedContentGoBack: (customAction: Int?, customMessage: String?) -> Unit,
    private val isConfigCurrent: (StudyConfig) -> Boolean,
    private val isPackageForeground: (String) -> Boolean = { true },
) {
    private var mLastRedirectedUrl = ""
    @Volatile private var lastYoutubeLookupKey = ""
    private val throttler: Throttler = Throttler(1000L)


    /**
     * Blocks access to websites, short-form content, and non-allowlisted study sites.
     */
    fun blockDistraction(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellbeing: Wellbeing,
        studyConfig: StudyConfig = StudyConfig(),
        isFocusWorkActive: Boolean = false,
    ) {
        val isIncognito = isIncognitoWindow(node, packageName)
        val isOmniboxOpen = runCatching {
            node.findAccessibilityNodeInfosByViewId("$packageName:id/omnibox_suggestions_dropdown")
                .any { it.isVisibleToUser } ||
                node.findAccessibilityNodeInfosByViewId("$packageName:id/url_bar")
                    .any { it.isVisibleToUser && it.isFocused && it.isEditable }
        }.getOrDefault(false)
        var url = if (isOmniboxOpen) "" else extractBrowserUrl(node, packageName)
        // Invalidate delayed lookups as soon as the browser navigates elsewhere.
        if (!studyConfig.youtubeStudyEnabled || lastYoutubeLookupKey.isNotEmpty() &&
            YoutubeChannelEngine.extractVideoIdFromUrl(url) != lastYoutubeLookupKey
        ) {
            lastYoutubeLookupKey = ""
        }
        val isBrowserNewTab = !isIncognito && isNewTabPage(node, packageName, url)

        // Block Incognito cleanly by switching to a normal tab at google.com (never exit Chrome!)
        val offlineActive = com.mindful.android.helpers.storage.SharedPrefsHelper
            .getOfflineLearningRemainingMs(context) > 0L
        val mandatoryActive = studyConfig.activeStudyScheduleAt(System.currentTimeMillis()) != null
        val protectionActive = isFocusWorkActive ||
            offlineActive ||
            mandatoryActive ||
            studyConfig.chromeStudyAllowlistEnabled ||
            wellbeing.blockNsfwSites ||
            wellbeing.blockedWebsites.isNotEmpty() ||
            wellbeing.nsfwWebsites.isNotEmpty() ||
            com.mindful.android.helpers.storage.SharedPrefsHelper.isInvincibleModeOn(context) ||
            com.mindful.android.helpers.device.PermissionsHelper.getAndAskAdminPermission(context, false)
        if (isIncognito && protectionActive) {
            val redirectTarget = "https://www.google.com/"
            redirectToNormalTab(
                url = redirectTarget,
                browserPackage = packageName,
                openFreshNormalTab = true,
                toastMessage = "Incognito blocked — switched to a normal tab.",
            )
            return
        }

        // Draft text is not a navigated page. This applies to all web filters.
        if (isBrowserNewTab || isOmniboxOpen) {
            studyContentManager.resetBrowserAddressRetry()
            return
        }

        if (studyContentManager.checkChromeStudyAllowlist(
                extractedUrl = url,
                isIncognito = isIncognito,
                isFocusActive = isFocusWorkActive,
                studyConfig = studyConfig,
                browserPackage = packageName,
            )
        ) {
            return
        }

        // Return if url is empty or does not contain dot or have space this basically means its not url
        if (url.contains(" ") || !url.contains(".")) return

        // Clean google AMP wrapper prefixes robustly
        url = url
            .replace("google.com/amp/s/amp.", "")
            .replace("google.com/amp/s/", "")
            .replace("google.com/amp/", "")

        // Block websites using normalized subdomain/suffix matching
        val host = Utils.parseHostNameFromUrl(url) ?: return

        val isDomainBlocked =
            Utils.isHostMatched(host, wellbeing.blockedWebsites) ||
                Utils.isHostMatched(host, wellbeing.nsfwWebsites) ||
                isHostInNsfwMap(host)

        when {
            isDomainBlocked -> {
                Log.d(TAG, "blockDistraction: Blocked website $host opened in $packageName")
                blockedContentGoBack.invoke(null, "Blocked website: $host")
            }

            // Block short form content
            shortsPlatformManager.checkAndBlockShortsOnBrowser(wellbeing, url) -> return

            // YouTube Study Mode channel enforcement for browser tabs
            studyConfig.youtubeStudyEnabled &&
                isYoutubeHost(host) &&
                checkYoutubeBrowserUrl(packageName, url, studyConfig) -> return

            // Activate safe search if NSFW is blocked
            wellbeing.blockNsfwSites -> applySafeSearch(packageName, url, host)
        }
    }

    private fun isYoutubeHost(host: String): Boolean {
        val norm = Utils.normalizeHost(host)
        return norm == "youtu.be" || norm == "youtube.com" || norm.endsWith(".youtube.com")
    }

    private fun checkYoutubeBrowserUrl(
        packageName: String,
        url: String,
        studyConfig: StudyConfig,
    ): Boolean {
        // 1. Direct channel URL (/@handle or /channel/UC...)
        val channelHint = YoutubeChannelEngine.extractChannelHintFromUrl(url)
        if (channelHint != null) {
            lastYoutubeLookupKey = ""
            val verdict = YoutubeChannelEngine.evaluateChannel(channelHint, studyConfig)
            YoutubeChannelEngine.updateTelemetry(channelHint, verdict)
            if (verdict == YoutubeChannelEngine.Verdict.BLOCKED) {
                blockedContentGoBack.invoke(
                    null,
                    "Channel '${channelHint.displayLabel()}' is blocked by YouTube Study Mode."
                )
                return true
            }
            return false
        }

        // 2. Direct video URL -> cached oEmbed lookup -> allowlist/blocklist verdict
        val videoId = YoutubeChannelEngine.extractVideoIdFromUrl(url) ?: return false
        lastYoutubeLookupKey = videoId
        YoutubeChannelEngine.resolveVideoAsync(observer = this, videoId = videoId) { resolved ->
            if (lastYoutubeLookupKey != videoId || !isPackageForeground(packageName) ||
                !isConfigCurrent(studyConfig)
            ) return@resolveVideoAsync
            if (resolved == null) {
                if (studyConfig.youtubeFilterMode == StudyConfig.YOUTUBE_MODE_ALLOWLIST &&
                    studyConfig.youtubeBlockUnreadableMetadata
                ) {
                    blockedContentGoBack.invoke(null, "YouTube channel could not be verified.")
                }
                return@resolveVideoAsync
            }
            val identity = YoutubeChannelEngine.ChannelIdentity(
                channelIds = if (resolved.channelId.isNotEmpty()) setOf(resolved.channelId) else emptySet(),
                handles = if (resolved.handle.isNotEmpty()) setOf(resolved.handle) else emptySet(),
                channelNames = if (resolved.name.isNotEmpty()) setOf(resolved.name) else emptySet(),
                videoId = videoId,
                source = "Browser URL (oEmbed)",
            )
            val verdict = YoutubeChannelEngine.evaluateChannel(identity, studyConfig)
            YoutubeChannelEngine.updateTelemetry(identity, verdict)
            if (verdict == YoutubeChannelEngine.Verdict.BLOCKED &&
                lastYoutubeLookupKey == videoId &&
                isPackageForeground(packageName)
            ) {
                blockedContentGoBack.invoke(
                    null,
                    "Channel '${identity.displayLabel()}' is blocked by YouTube Study Mode."
                )
            }
        }
        return false
    }

    private fun isHostInNsfwMap(host: String): Boolean {
        if (nsfwDomains.isEmpty()) return false
        var candidate = Utils.normalizeHost(host)
        while (candidate.contains('.')) {
            if (nsfwDomains[candidate] == true) return true
            candidate = candidate.substringAfter('.')
        }
        return false
    }

    private fun isNewTabPage(
        node: AccessibilityNodeInfo,
        packageName: String,
        extractedUrl: String,
    ): Boolean {
        val norm = extractedUrl.trim().lowercase()
        // A real domain in the URL bar means this is an active website, not a new tab.
        if (norm.contains(".") && !norm.contains(" ") &&
            !norm.startsWith("chrome://") && !norm.startsWith("chrome-native://")
        ) {
            return false
        }
        if (norm.startsWith("chrome://newtab") ||
            norm.startsWith("chrome-native://newtab") ||
            norm == "about:blank" ||
            norm.contains("search google or type") ||
            norm.contains("search or type url") ||
            norm.contains("search or type web address")
        ) {
            return true
        }
        val ntpViewIds = listOf(
            "new_tab_page",
            "ntp_content",
            "ntp_scrollview",
            "search_box",
            "search_box_text",
            "most_visited_tiles",
            "mv_tiles_layout",
            "feed_stream_recycler_view",
            "logo_view",
            "doodle_view",
        )
        return runCatching {
            ntpViewIds.any { id ->
                node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                    .any { it.isVisibleToUser }
            }
        }.getOrDefault(false)
    }

    private fun isIncognitoWindow(node: AccessibilityNodeInfo, packageName: String): Boolean {
        return runCatching {
            // 1. Window title explicitly marked Incognito (or Private / InPrivate)
            val winTitle = node.window?.title?.toString()?.lowercase().orEmpty()
            if (winTitle in setOf("incognito", "inprivate", "private browsing") ||
                winTitle.endsWith(" - incognito") || winTitle.endsWith(" - inprivate")
            ) {
                return@runCatching true
            }

            // 2. Visible Incognito-exclusive toolbar badge / NTP / re-auth views
            val incognitoOnlyIds = listOf(
                "location_bar_incognito_badge",
                "incognito_badge",
                "incognito_reauth_view",
                "incognito_ntp_container",
                "incognito_ntp_scrollview",
                "incognito_interstitial",
                "incognito_status_icon",
                "inprivate_badge",
            )
            if (incognitoOnlyIds.any { id ->
                    node.findAccessibilityNodeInfosByViewId("$packageName:id/$id")
                        .any { it.isVisibleToUser }
                }
            ) {
                return@runCatching true
            }

            // 3. Visible Chrome incognito_icon (on tablets it may live under toolbar/container, not just location_bar!)
            // Exclude popup menu items and "New Incognito tab" / "Switch to Incognito" controls.
            val iconHit = node.findAccessibilityNodeInfosByViewId("$packageName:id/incognito_icon")
                .any { icon ->
                    if (!icon.isVisibleToUser) return@any false
                    val desc = icon.contentDescription?.toString()?.lowercase().orEmpty()
                    val parentDesc = icon.parent?.contentDescription?.toString()?.lowercase().orEmpty()
                    val isMenuOrSwitch = desc.contains("new incognito") ||
                        desc.contains("switch to incognito") ||
                        desc.contains("open incognito") ||
                        parentDesc.contains("new incognito") ||
                        parentDesc.contains("switch to incognito") ||
                        parentDesc.contains("open incognito")
                    !isMenuOrSwitch
                }
            if (iconHit) return@runCatching true

            // 4. Active webpage in Chrome Incognito (NTP banner is gone on real pages!):
            // check location_bar_status_icon / tab_switcher_button contentDescriptions.
            val statusIds = listOf(
                "location_bar_status_icon",
                "location_bar_status_icon_view",
                "security_icon",
                "tab_switcher_button",
            )
            val statusHit = statusIds.any { id ->
                node.findAccessibilityNodeInfosByViewId("$packageName:id/$id").any { v ->
                    if (!v.isVisibleToUser) return@any false
                    val d = v.contentDescription?.toString()?.lowercase().orEmpty()
                    d.contains("browsing in incognito") ||
                        d.contains("incognito mode") ||
                        d.contains("inprivate") ||
                        (d.contains("incognito") && !d.contains("new incognito") && !d.contains("switch to incognito"))
                }
            }
            if (statusHit) return@runCatching true

            // 5. Visible Incognito NTP / banner phrases (never match "Incognito tab" menu label!)
            val phrases = listOf(
                "You’ve gone Incognito",
                "You've gone incognito",
                "Others who use this device won’t see your activity",
                "Others who use this device won't see your activity",
                "You are browsing in Incognito",
                "Chrome won’t save",
                "Chrome won't save",
                "You’re browsing privately",
                "You're browsing privately",
                "You're in InPrivate",
            )
            phrases.any { phrase ->
                node.findAccessibilityNodeInfosByText(phrase).any {
                    it.isVisibleToUser && it.viewIdResourceName?.startsWith("$packageName:id/") == true
                }
            }
        }.getOrDefault(false)
    }

    private var lastTabRedirectElapsed = -2000L

    fun redirectToNormalTab(
        url: String = "https://www.google.com/",
        browserPackage: String,
        openFreshNormalTab: Boolean = true,
        toastMessage: String? = null,
    ) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastTabRedirectElapsed < 1500L) return
        lastTabRedirectElapsed = now

        ThreadUtils.runOnMainThread {
            if (!isPackageForeground(browserPackage)) return@runOnMainThread
            val intent = Intent(Intent.ACTION_VIEW, Utils.validateHttpsProtocol(url).toUri()).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                setPackage(browserPackage)
                addFlags(
                    if (openFreshNormalTab) {
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    } else {
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    }
                )
                if (!openFreshNormalTab) {
                    putExtra(Browser.EXTRA_APPLICATION_ID, browserPackage)
                }
                putExtra("create_new_tab", openFreshNormalTab)
            }
            if (intent.resolveActivity(context.packageManager) != null) {
                if (!toastMessage.isNullOrBlank()) {
                    Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
                }
                runCatching { context.startActivity(intent) }
                    .onFailure { Log.w(TAG, "Failed to redirect browser to $url", it) }
            }
        }
    }

    /**
     * Redirects the user to safe search results by using different techniques on different search engines.
     * Supported search engines are GOOGLE, BRAVE, BING, DUCKDUCKGO
     *
     * @param browserPackage The package name of the browser app.
     * @param url            The url from the browser's search bar.
     * @param hostDomain     The resolved host name for the provided url.
     */
    private fun applySafeSearch(browserPackage: String, url: String, hostDomain: String) {
        val query = runCatching {
            url.toUri().getQueryParameter("q")?.lowercase()
        }.getOrNull() ?: url

        // Apply safe search if searching maybe nsfw
        if (NsfwKeywords.keywords.none { query.contains(it) }) return

        val safeUrl = when {
            /// Google search
            !url.contains("safe=active")
                    && (url.contains("google.com/search?") || url.contains("bing.com/search?"))
                -> url.replace("/search?", "/search?safe=active&")

            /// Brave search
            !hostDomain.contains("safe.") && hostDomain.contains("search.brave.com")
                -> url.replace("search.brave.com", "safe.search.brave.com")

            /// DuckDuckGo search
            !hostDomain.contains("safe.") && hostDomain.contains("duckduckgo.com")
                -> url.replace("duckduckgo.com", "safe.duckduckgo.com")

            else -> return
        }

        // Redirect user
        throttler.submit {
            redirectUserToUrl(safeUrl, browserPackage)
        }
    }

    /**
     * Redirects the user to the new url in the specified browser.
     *
     * @param url            The url to which user will be redirected.
     * @param browserPackage The package name of the browser app.
     */
    private fun redirectUserToUrl(url: String, browserPackage: String) {
        // Return if received request for the same URL as previous
        if (mLastRedirectedUrl == url) return
        mLastRedirectedUrl = url

        // Post to the main thread
        ThreadUtils.runOnMainThread {
            val intent = Intent(Intent.ACTION_VIEW, Utils.validateHttpsProtocol(url).toUri())
                .apply {
                    putExtra(Browser.EXTRA_APPLICATION_ID, browserPackage)
                    setPackage(browserPackage)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

            if (intent.resolveActivity(context.packageManager) != null) {

                /// Toast
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_redirecting),
                    Toast.LENGTH_SHORT
                ).show()

                /// Redirect
                context.startActivity(intent)
                Log.d(
                    TAG,
                    "Redirecting user to safe search results in $browserPackage for url: $url"
                )

                // Clean redirection url after approximate loading time
                Handler(
                    Looper.myLooper() ?: Looper.getMainLooper()
                ).postDelayed({ mLastRedirectedUrl = "" }, 500L)
            } else {
                Log.e(TAG, "No application found to handle the Intent for URL: $url")
            }
        }
    }


    companion object {
        private const val TAG = "Mindful.BrowserEventsManager"
        private var nsfwDomains: Map<String, Boolean> = mapOf()

        fun initializeNsfwDomains() {
            nsfwDomains = NsfwDomains.init()
        }

        fun clearNsfwDomains() {
            nsfwDomains = mapOf()
        }

        /**
         * List of Ids of URL Bars used by different browsers.
         * These are used to retrieve/extract url from the browsers.
         */
        private val urlBarNodeIds = setOf(
            ":id/url_bar",  // Chrome, Brave, Kiwi, Vivaldi, Edge
            ":id/mozac_browser_toolbar_url_view",  // Firefox
            ":id/url",
            ":id/search",
            ":id/omnibarTextInput", // DuckDuckGo
            ":id/url_field", // Opera
            ":id/location_bar_edit_text", // Samsung Internet
            ":id/addressbarEdit",
            ":id/bro_omnibar_address_title_text",
            ":id/cbn_tv_title", // Quetta Browser
            ":id/search_box_text",
            ":id/address_bar_edit_text",
        )


        /**
         * Extracts the URL from the given AccessibilityNodeInfo based on the app package name.
         *
         * @param node        The AccessibilityNodeInfo of the current view.
         * @param packageName The package name of the app.
         * @return The extracted URL as a string.
         */
        private fun extractBrowserUrl(node: AccessibilityNodeInfo, packageName: String): String {
            try {
                // Find by input field class
                if (node.className == "android.widget.EditText") {
                    val txtSequence = node.text
                    if (!txtSequence.isNullOrBlank()) {
                        return txtSequence.toString()
                    }
                }

                // Find by recursive checking
                for (id in urlBarNodeIds) {
                    val urlBarNodes = node.findAccessibilityNodeInfosByViewId(packageName + id)
                    if (urlBarNodes.isNotEmpty()) {
                        val txtSequence = urlBarNodes.firstOrNull { it.isVisibleToUser }?.text
                        if (!txtSequence.isNullOrBlank()) {
                            return txtSequence.toString()
                        }
                    }
                }

            } catch (ignored: Exception) {
            }

            return ""
        }
    }
}
