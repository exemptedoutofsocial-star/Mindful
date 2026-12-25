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
                .isNotEmpty() ||
                node.findAccessibilityNodeInfosByViewId("$packageName:id/url_bar")
                    .any { it.isFocused && it.isEditable }
        }.getOrDefault(false)
        var url = extractBrowserUrl(node, packageName)
        val isChromeNewTab = packageName == "com.android.chrome" &&
            node.findAccessibilityNodeInfosByViewId("$packageName:id/new_tab_page")
                .any { it.isVisibleToUser }

        // Chrome Study Allowlist runs BEFORE returning on blank/unreadable URLs
        // Skip blocking while the user is actively typing in the omnibox suggestions dropdown
        if ((isIncognito || (!isOmniboxOpen && !isChromeNewTab)) &&
            studyContentManager.checkChromeStudyAllowlist(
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
        YoutubeChannelEngine.resolveVideoAsync(videoId = videoId) { resolved ->
            if (resolved == null || lastYoutubeLookupKey != videoId) return@resolveVideoAsync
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

    private fun isIncognitoWindow(node: AccessibilityNodeInfo, packageName: String): Boolean {
        return runCatching {
            node.findAccessibilityNodeInfosByViewId("$packageName:id/incognito_icon").isNotEmpty() ||
                node.findAccessibilityNodeInfosByViewId("$packageName:id/incognito_badge").isNotEmpty() ||
                node.findAccessibilityNodeInfosByText("You've gone incognito").isNotEmpty() ||
                node.findAccessibilityNodeInfosByText("Incognito tab").isNotEmpty()
        }.getOrDefault(false)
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
                // Return if suggestion box is open for chromium based browsers
                if (node.findAccessibilityNodeInfosByViewId("$packageName:id/omnibox_suggestions_dropdown")
                        .isNotEmpty()
                ) {
                    return ""
                }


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
                        val txtSequence = urlBarNodes.first().text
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
