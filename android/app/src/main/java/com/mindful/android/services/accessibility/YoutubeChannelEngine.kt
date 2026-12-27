package com.mindful.android.services.accessibility

import android.net.Uri
import android.util.Log
import com.mindful.android.models.StudyConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin YouTube Channel Engine (zero API keys, zero extra Gradle deps).
 *
 * Capabilities:
 * 1. Live YouTube channel search (`sp=EgIQAg%3D%3D` Channels filter + video-owner fallback).
 * 2. Direct video URL / ID -> channel lookup via YouTube's public oEmbed endpoint.
 * 3. Direct channel URL / `@handle` / `UC...` ID resolution via `ytInitialData`.
 * 4. Video `(title, artist)` -> canonical `UC...` channel resolution for accurate matching.
 * 5. Unified Allowlist & Blocklist verdict engine with LRU caches (lightweight on Helio G99).
 * 6. Live engine status telemetry so users can see exactly what was detected and how.
 */
object YoutubeChannelEngine {
    private const val TAG = "Mindful.YoutubeEngine"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 7_000
    private const val MAX_RESPONSE_BYTES = 2_500_000
    private const val SEARCH_CACHE_TTL_MS = 5L * 60L * 1000L
    private const val VIDEO_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    private const val NEGATIVE_CACHE_TTL_MS = 25L * 1000L
    private const val MAX_CACHE_ENTRIES = 120

    private val CHANNEL_ID_REGEX = Regex("UC[a-zA-Z0-9_-]{22}")
    private val HANDLE_REGEX = Regex("@[a-zA-Z0-9._-]{3,30}")
    private val VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")
    private val ALLOWED_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
    )

    private val lookupExecutor = Executors.newFixedThreadPool(2)
    // One network request per video. Each observer gets its latest callback,
    // even when Accessibility and MediaSession resolve the same ID together.
    private val inFlightLookups = mutableMapOf<String, MutableMap<Any, (ChannelResult?) -> Unit>>()

    data class ChannelResult(
        val channelId: String = "",
        val handle: String = "",
        val name: String = "",
        val subscriberText: String = "",
        val avatarUrl: String = "",
        val verified: Boolean = false,
    ) {
        fun toMap(): Map<String, Any> = mapOf(
            "channelId" to channelId,
            "handle" to handle,
            "name" to name,
            "subscriberText" to subscriberText,
            "avatarUrl" to avatarUrl,
            "verified" to verified,
        )
    }

    data class ChannelIdentity(
        val channelIds: Set<String> = emptySet(),
        val handles: Set<String> = emptySet(),
        val channelNames: Set<String> = emptySet(),
        val videoTitle: String = "",
        val videoId: String = "",
        val source: String = "",
    ) {
        val isEmpty: Boolean
            get() = channelIds.isEmpty() && handles.isEmpty() && channelNames.isEmpty()

        fun enrichedWith(result: ChannelResult): ChannelIdentity = copy(
            channelIds = result.channelId.takeIf { it.isNotBlank() }?.let { setOf(it) } ?: channelIds,
            handles = if (result.handle.isNotBlank()) handles + result.handle else handles,
            channelNames = if (result.name.isNotBlank()) channelNames + result.name else channelNames,
            source = if (videoId.isNotEmpty()) "YouTube oEmbed" else "YouTube Search",
        )

        /** Visible ownership takes precedence over stale player metadata. */
        fun corroborates(media: ChannelIdentity): Boolean {
            if (media.isEmpty) return false
            if (videoId.isNotBlank() && media.videoId.isNotBlank() && videoId != media.videoId) return false
            if (videoTitle.isNotBlank() && media.videoTitle.isNotBlank() &&
                !videoTitle.equals(media.videoTitle, true)
            ) return false
            if (channelIds.isNotEmpty() && media.channelIds.isNotEmpty()) {
                return channelIds.any { it in media.channelIds }
            }
            if (handles.isNotEmpty() && media.handles.isNotEmpty()) {
                return handles.any { h -> media.handles.any { it.equals(h, true) } }
            }
            if (channelNames.isNotEmpty() && media.channelNames.isNotEmpty()) {
                return channelNames.any { n -> media.channelNames.any { it.equals(n, true) } }
            }
            return videoTitle.isNotBlank() && videoTitle.equals(media.videoTitle, true)
        }

        fun displayLabel(): String =
            channelNames.firstOrNull()
                ?: handles.firstOrNull()
                ?: channelIds.firstOrNull()
                ?: "unknown channel"
    }

    enum class Verdict { ALLOWED, BLOCKED, UNKNOWN }

    private data class CacheEntry<T>(val value: T?, val expiresAtMs: Long)

    private val searchCache = ConcurrentHashMap<String, CacheEntry<List<ChannelResult>>>()
    private val videoCache = ConcurrentHashMap<String, CacheEntry<ChannelResult>>()

    // Live telemetry exposed to the UI
    @Volatile var mediaSessionReady: Boolean = false
    @Volatile var lastVideoTitle: String = ""
    @Volatile var lastChannelName: String = ""
    @Volatile var lastChannelId: String = ""
    @Volatile var lastHandle: String = ""
    @Volatile var lastSource: String = ""
    @Volatile var lastVerdict: String = "none"
    private val lastUpdatedMs = AtomicLong(0L)

    fun updateTelemetry(
        identity: ChannelIdentity,
        verdict: Verdict,
    ) {
        if (identity.videoTitle.isNotBlank()) lastVideoTitle = identity.videoTitle
        lastChannelName = identity.channelNames.firstOrNull().orEmpty()
        lastChannelId = identity.channelIds.firstOrNull().orEmpty()
        lastHandle = identity.handles.firstOrNull().orEmpty()
        lastSource = identity.source
        lastVerdict = verdict.name.lowercase(Locale.ROOT)
        lastUpdatedMs.set(System.currentTimeMillis())
    }

    fun getStatusMap(config: StudyConfig): Map<String, Any> = mapOf(
        "mediaSessionReady" to mediaSessionReady,
        "filterMode" to config.youtubeFilterMode,
        "lastVideoTitle" to lastVideoTitle,
        "lastChannelName" to lastChannelName,
        "lastChannelId" to lastChannelId,
        "lastHandle" to lastHandle,
        "lastSource" to lastSource,
        "lastVerdict" to lastVerdict,
        "lastUpdatedMs" to lastUpdatedMs.get(),
    )

    // ==================== MATCHING ENGINE (ALLOWLIST & BLOCKLIST) ====================

    private fun matchesSet(
        identity: ChannelIdentity,
        targetIds: Set<String>,
        targetHandles: Set<String>,
        targetNames: Set<String>,
    ): Boolean {
        if (targetIds.isEmpty() && targetHandles.isEmpty() && targetNames.isEmpty()) return false
        if (identity.channelIds.any { it in targetIds }) return true

        val normHandles = targetHandles.map { StudyConfig.normalizeHandle(it) }.filter { it.isNotEmpty() }.toSet()
        if (identity.handles.any { StudyConfig.normalizeHandle(it) in normHandles }) return true

        // A display name is not a handle. Prefixes and punctuation-stripped
        // lookalikes must not grant access to a different channel.
        val names = targetNames.map { StudyConfig.normalizeChannelName(it) }
            .filter { it.isNotBlank() }.toSet()
        return identity.channelNames.any { StudyConfig.normalizeChannelName(it) in names }
    }

    /**
     * Evaluates a detected channel against the user's YouTube rule:
     * - `allowlist`: matching channels -> ALLOWED; known non-matching -> BLOCKED.
     * - `blocklist`: matching channels -> BLOCKED; known non-matching -> ALLOWED.
     */
    fun evaluateChannel(identity: ChannelIdentity, config: StudyConfig): Verdict {
        if (identity.isEmpty) return Verdict.UNKNOWN
        val isBlocklist = config.youtubeFilterMode == StudyConfig.YOUTUBE_MODE_BLOCKLIST
        return if (isBlocklist) {
            val hit = matchesSet(
                identity,
                config.blockedYoutubeChannelIds,
                config.blockedYoutubeHandles,
                config.blockedYoutubeChannelNames,
            )
            if (hit) Verdict.BLOCKED else Verdict.ALLOWED
        } else {
            val hit = matchesSet(
                identity,
                config.allowedYoutubeChannelIds,
                config.allowedYoutubeHandles,
                config.allowedYoutubeChannelNames,
            )
            if (hit) Verdict.ALLOWED else Verdict.BLOCKED
        }
    }

    // ==================== URL & INPUT PARSERS ====================

    fun extractVideoIdFromUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return runCatching {
            val uri = Uri.parse(withScheme)
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
            if (host == "youtu.be") {
                val seg = uri.pathSegments.firstOrNull().orEmpty()
                return@runCatching seg.takeIf { VIDEO_ID_REGEX.matches(it) }
            }
            if (!host.endsWith("youtube.com")) return null
            val vParam = uri.getQueryParameter("v")
            if (!vParam.isNullOrBlank() && VIDEO_ID_REGEX.matches(vParam)) return@runCatching vParam
            val segments = uri.pathSegments
            if (segments.size >= 2 && (segments[0] == "shorts" || segments[0] == "live" || segments[0] == "embed")) {
                val candidate = segments[1]
                if (VIDEO_ID_REGEX.matches(candidate)) return@runCatching candidate
            }
            null
        }.getOrNull()
    }

    fun extractChannelHintFromUrl(rawUrl: String): ChannelIdentity? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return runCatching {
            val uri = Uri.parse(withScheme)
            val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
            if (!host.endsWith("youtube.com")) return null
            val segments = uri.pathSegments
            if (segments.isEmpty()) return null
            val first = segments[0]
            when {
                first.startsWith("@") -> {
                    val handle = StudyConfig.normalizeHandle(first)
                    if (HANDLE_REGEX.matches(handle)) {
                        ChannelIdentity(handles = setOf(handle), source = "Browser URL")
                    } else null
                }
                first == "channel" && segments.size >= 2 && CHANNEL_ID_REGEX.matches(segments[1]) -> {
                    ChannelIdentity(channelIds = setOf(segments[1]), source = "Browser URL")
                }
                else -> null
            }
        }.getOrNull()
    }

    // ==================== ASYNC RESOLUTION HELPERS ====================

    fun resolveVideoAsync(
        observer: Any,
        videoId: String = "",
        title: String = "",
        artist: String = "",
        onResolved: (ChannelResult?) -> Unit,
    ) {
        val cacheKey = when {
            VIDEO_ID_REGEX.matches(videoId) -> "id:$videoId"
            title.isNotBlank() -> "q:${title.lowercase(Locale.ROOT).trim()}|${artist.lowercase(Locale.ROOT).trim()}"
            else -> return onResolved(null)
        }
        val cached = videoCache[cacheKey]
        val now = System.currentTimeMillis()
        if (cached != null && now < cached.expiresAtMs) {
            onResolved(cached.value)
            return
        }
        synchronized(inFlightLookups) {
            val listeners = inFlightLookups[cacheKey]
            if (listeners != null) {
                listeners[observer] = onResolved
                return
            }
            inFlightLookups[cacheKey] = mutableMapOf(observer to onResolved)
        }
        lookupExecutor.submit {
            var resolved: ChannelResult? = null
            try {
                resolved = if (VIDEO_ID_REGEX.matches(videoId)) {
                    resolveVideoById(videoId)
                } else {
                    resolveVideoByTitleAndArtist(title, artist)
                }
                pruneIfNeeded(videoCache)
                videoCache[cacheKey] = CacheEntry(
                    value = resolved,
                    expiresAtMs = System.currentTimeMillis() + if (resolved != null) VIDEO_CACHE_TTL_MS else NEGATIVE_CACHE_TTL_MS,
                )
            } catch (e: Exception) {
                Log.d(TAG, "Async YouTube lookup failed: ${e.javaClass.simpleName}")
            } finally {
                val callbacks = synchronized(inFlightLookups) {
                    inFlightLookups.remove(cacheKey)?.values.orEmpty()
                }
                callbacks.forEach { callback ->
                    runCatching { callback(resolved) }
                        .onFailure { Log.w(TAG, "Channel result delivery failed", it) }
                }
            }
        }
    }

    fun resolveVideoById(videoId: String): ChannelResult? {
        if (!VIDEO_ID_REGEX.matches(videoId)) return null
        val key = "id:$videoId"
        val now = System.currentTimeMillis()
        videoCache[key]?.takeIf { now < it.expiresAtMs }?.let { return it.value }

        val oembedUrl = "https://www.youtube.com/oembed?url=" +
            URLEncoder.encode("https://www.youtube.com/watch?v=$videoId", "UTF-8") +
            "&format=json"
        val jsonStr = httpGetSafe(oembedUrl, maxBytes = 64_000) ?: return null
        val result = runCatching {
            val obj = JSONObject(jsonStr)
            val authorName = obj.optString("author_name", "").trim()
            val authorUrl = obj.optString("author_url", "").trim()
            val channelId = CHANNEL_ID_REGEX.find(authorUrl)?.value.orEmpty()
            val handle = HANDLE_REGEX.find(authorUrl)?.value?.let { StudyConfig.normalizeHandle(it) }.orEmpty()
            if (authorName.isEmpty() && channelId.isEmpty() && handle.isEmpty()) return@runCatching null

            // Enrich with canonical UC... ID if oEmbed only gave @handle
            if (channelId.isEmpty() && handle.isNotEmpty()) {
                resolveChannelFromUrl("https://www.youtube.com/$handle")
                    ?.copy(name = authorName.ifBlank { handle })
                    ?: ChannelResult(handle = handle, name = authorName)
            } else {
                ChannelResult(channelId = channelId, handle = handle, name = authorName)
            }
        }.getOrNull()

        pruneIfNeeded(videoCache)
        videoCache[key] = CacheEntry(
            value = result,
            expiresAtMs = System.currentTimeMillis() + if (result != null) VIDEO_CACHE_TTL_MS else NEGATIVE_CACHE_TTL_MS,
        )
        return result
    }

    fun resolveVideoByTitleAndArtist(title: String, artist: String?): ChannelResult? {
        val cleanTitle = title.trim()
        val cleanArtist = artist?.trim().orEmpty()
        if (cleanTitle.length < 2 && cleanArtist.length < 2) return null

        val query = listOf(cleanTitle, cleanArtist).filter { it.isNotBlank() }.joinToString(" ")
        val encoded = URLEncoder.encode(query, "UTF-8")
        // sp=EgIQAQ%3D%3D -> Videos only
        val html = httpGetSafe("https://www.youtube.com/results?search_query=$encoded&sp=EgIQAQ%3D%3D")
            ?: return null
        val initialData = extractYtInitialDataJson(html) ?: return null
        return runCatching {
            val root = JSONObject(initialData)
            val videos = mutableListOf<Pair<String, ChannelResult>>()
            collectVideoOwners(root, videos, limit = 12)
            if (videos.isEmpty()) return@runCatching null

            val targetTitle = cleanTitle.lowercase(Locale.ROOT)
            val targetArtist = cleanArtist.lowercase(Locale.ROOT)
            val best = videos.maxByOrNull { (vidTitle, owner) ->
                var score = 0
                val vt = vidTitle.lowercase(Locale.ROOT)
                val on = owner.name.lowercase(Locale.ROOT)
                if (targetTitle.isNotEmpty() && vt == targetTitle) score += 6
                else if (targetTitle.length >= 6 && (vt.contains(targetTitle) || targetTitle.contains(vt))) score += 4
                if (targetArtist.isNotEmpty() && on == targetArtist) score += 5
                else if (targetArtist.length >= 3 && (on.contains(targetArtist) || targetArtist.contains(on))) score += 3
                score
            } ?: return@runCatching null

            // Only trust a confident match
            val vt = best.first.lowercase(Locale.ROOT)
            val on = best.second.name.lowercase(Locale.ROOT)
            val titleMatch = targetTitle.length >= 4 && vt.length >= 4 &&
                (vt.contains(targetTitle.take(18)) || targetTitle.contains(vt.take(18)))
            val artistMatch = targetArtist.length >= 3 && (on.contains(targetArtist) || targetArtist.contains(on))
            if (titleMatch || artistMatch) best.second else null
        }.getOrNull()
    }

    // ==================== LIVE YOUTUBE CHANNEL SEARCH ====================

    fun searchChannels(rawQuery: String): List<ChannelResult> {
        val query = rawQuery.trim()
        if (query.length < 2) return emptyList()

        val cacheKey = query.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        searchCache[cacheKey]?.takeIf { now < it.expiresAtMs }?.value?.let {
            return it
        }

        val results = mutableListOf<ChannelResult>()

        // 1. Direct video URL -> YouTube oEmbed -> channel
        extractVideoIdFromUrl(query)?.let { vid ->
            resolveVideoById(vid)?.let { results.add(it) }
        }

        // 2. Direct channel URL / @handle / UC... ID
        if (results.isEmpty()) {
            val directChannelUrl = when {
                CHANNEL_ID_REGEX.matches(query) -> "https://www.youtube.com/channel/$query"
                query.startsWith("@") && HANDLE_REGEX.matches(query) ->
                    "https://www.youtube.com/${StudyConfig.normalizeHandle(query)}"
                query.contains("youtube.com/") -> {
                    val withScheme = if (query.startsWith("http")) query else "https://$query"
                    val uri = runCatching { Uri.parse(withScheme) }.getOrNull()
                    if (uri?.host?.lowercase(Locale.ROOT) in ALLOWED_HOSTS) withScheme else null
                }
                else -> null
            }
            if (directChannelUrl != null) {
                resolveChannelFromUrl(directChannelUrl)?.let { results.add(it) }
            }
        }

        // 3. Live YouTube Channels search (`sp=EgIQAg%3D%3D`)
        if (results.isEmpty()) {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val channelHtml = httpGetSafe(
                "https://www.youtube.com/results?search_query=$encoded&sp=EgIQAg%3D%3D"
            )
            if (channelHtml != null) {
                extractYtInitialDataJson(channelHtml)?.let { jsonStr ->
                    runCatching {
                        val root = JSONObject(jsonStr)
                        collectChannelRenderers(root, results, limit = 15)
                    }
                }
            }
            // Fallback: standard search page -> harvest unique channel owners from video cards
            if (results.isEmpty()) {
                val fallbackHtml = httpGetSafe("https://www.youtube.com/results?search_query=$encoded")
                if (fallbackHtml != null) {
                    extractYtInitialDataJson(fallbackHtml)?.let { jsonStr ->
                        runCatching {
                            val root = JSONObject(jsonStr)
                            val videoOwners = mutableListOf<Pair<String, ChannelResult>>()
                            collectVideoOwners(root, videoOwners, limit = 20)
                            val seen = LinkedHashSet<String>()
                            for ((_, owner) in videoOwners) {
                                val dedupKey = owner.channelId.ifBlank { owner.handle.ifBlank { owner.name.lowercase(Locale.ROOT) } }
                                if (dedupKey.isNotEmpty() && seen.add(dedupKey)) {
                                    results.add(owner)
                                    if (results.size >= 12) break
                                }
                            }
                        }
                    }
                }
            }
        }

        val deduped = results.distinctBy {
            it.channelId.ifBlank { it.handle.ifBlank { it.name.lowercase(Locale.ROOT) } }
        }
        pruneIfNeeded(searchCache)
        searchCache[cacheKey] = CacheEntry(
            value = deduped,
            expiresAtMs = System.currentTimeMillis() + if (deduped.isNotEmpty()) SEARCH_CACHE_TTL_MS else NEGATIVE_CACHE_TTL_MS,
        )
        return deduped
    }

    private fun resolveChannelFromUrl(url: String): ChannelResult? {
        val html = httpGetSafe(url) ?: return null
        val metaId = Regex("itemprop=\"channelId\"\\s+content=\"(UC[a-zA-Z0-9_-]{22})\"")
            .find(html)?.groupValues?.getOrNull(1).orEmpty()
        val initialData = extractYtInitialDataJson(html)
        if (initialData != null) {
            val fromJson = runCatching {
                val obj = JSONObject(initialData)
                val meta = obj.optJSONObject("metadata")?.optJSONObject("channelMetadataRenderer")
                if (meta != null) {
                    val id = meta.optString("externalId", metaId).ifBlank { metaId }
                    val title = meta.optString("title", "").trim()
                    val vanity = meta.optString("vanityChannelUrl", "")
                    val handle = HANDLE_REGEX.find(vanity)?.value?.let { StudyConfig.normalizeHandle(it) }
                        ?: HANDLE_REGEX.find(url)?.value?.let { StudyConfig.normalizeHandle(it) }.orEmpty()
                    val avatar = meta.optJSONObject("avatar")
                        ?.optJSONArray("thumbnails")
                        ?.optJSONObject(0)
                        ?.optString("url", "")
                        .orEmpty()
                        .let(::normalizeThumbUrl)
                    val subText = findSubscriberCountText(obj)
                    if (title.isNotEmpty() || id.isNotEmpty()) {
                        return@runCatching ChannelResult(
                            channelId = id,
                            handle = handle,
                            name = title.ifBlank { handle.ifBlank { id } },
                            subscriberText = subText,
                            avatarUrl = avatar,
                        )
                    }
                }
                null
            }.getOrNull()
            if (fromJson != null) return fromJson
        }
        val titleMeta = Regex("<meta\\s+property=\"og:title\"\\s+content=\"([^\"]+)\"")
            .find(html)?.groupValues?.getOrNull(1).orEmpty()
        val handle = HANDLE_REGEX.find(url)?.value?.let { StudyConfig.normalizeHandle(it) }.orEmpty()
        return if (metaId.isNotEmpty() || titleMeta.isNotEmpty()) {
            ChannelResult(channelId = metaId, handle = handle, name = titleMeta.ifBlank { handle.ifBlank { metaId } })
        } else null
    }

    // ==================== YOUTUBE JSON PARSERS ====================

    private fun collectChannelRenderers(
        node: Any?,
        out: MutableList<ChannelResult>,
        limit: Int,
        depth: Int = 0,
    ) {
        if (out.size >= limit || depth > 22 || node == null) return
        when (node) {
            is JSONObject -> {
                val cr = node.optJSONObject("channelRenderer")
                if (cr != null) {
                    parseChannelRenderer(cr)?.let { out.add(it) }
                    if (out.size >= limit) return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    val k = keys.next()
                    if (k == "channelRenderer") continue
                    collectChannelRenderers(node.opt(k), out, limit, depth + 1)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectChannelRenderers(node.opt(i), out, limit, depth + 1)
                }
            }
        }
    }

    private fun parseChannelRenderer(cr: JSONObject): ChannelResult? {
        val id = cr.optString("channelId", "").trim()
        if (!CHANNEL_ID_REGEX.matches(id)) return null
        val name = extractText(cr.opt("title")).trim()
        if (name.isEmpty()) return null

        val canonical = cr.optJSONObject("navigationEndpoint")
            ?.optJSONObject("browseEndpoint")
            ?.optString("canonicalBaseUrl", "")
            .orEmpty()
        val subField = extractText(cr.opt("subscriberCountText")).trim()
        val vidField = extractText(cr.opt("videoCountText")).trim()

        // YouTube 2023-2026 puts "@handle" in subscriberCountText and "13.2M subscribers" in videoCountText!
        val handle = when {
            subField.startsWith("@") -> StudyConfig.normalizeHandle(subField)
            canonical.startsWith("/@") -> StudyConfig.normalizeHandle(canonical.substring(1))
            else -> HANDLE_REGEX.find(canonical)?.value?.let { StudyConfig.normalizeHandle(it) }.orEmpty()
        }
        val subscriberText = when {
            subField.contains("subscriber", true) -> subField
            vidField.contains("subscriber", true) -> vidField
            else -> ""
        }
        val thumbs = cr.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        val avatarUrl = thumbs?.optJSONObject(thumbs.length() - 1)
            ?.optString("url", "")
            .orEmpty()
            .let(::normalizeThumbUrl)
        val badgesStr = cr.optJSONArray("ownerBadges")?.toString().orEmpty()
        val verified = badgesStr.contains("BADGE_STYLE_TYPE_VERIFIED")

        return ChannelResult(
            channelId = id,
            handle = handle,
            name = name,
            subscriberText = subscriberText,
            avatarUrl = avatarUrl,
            verified = verified,
        )
    }

    private fun collectVideoOwners(
        node: Any?,
        out: MutableList<Pair<String, ChannelResult>>,
        limit: Int,
        depth: Int = 0,
    ) {
        if (out.size >= limit || depth > 22 || node == null) return
        when (node) {
            is JSONObject -> {
                val vr = node.optJSONObject("videoRenderer")
                if (vr != null) {
                    val vidTitle = extractText(vr.opt("title")).trim()
                    val ownerRun = vr.optJSONObject("ownerText")
                        ?.optJSONArray("runs")
                        ?.optJSONObject(0)
                    val ownerName = ownerRun?.optString("text", "")?.trim().orEmpty()
                    val browse = ownerRun?.optJSONObject("navigationEndpoint")
                        ?.optJSONObject("browseEndpoint")
                    val chId = browse?.optString("browseId", "")?.trim().orEmpty()
                    val canonical = browse?.optString("canonicalBaseUrl", "")?.trim().orEmpty()
                    val handle = if (canonical.startsWith("/@")) {
                        StudyConfig.normalizeHandle(canonical.substring(1))
                    } else ""
                    val avatar = vr.optJSONObject("channelThumbnailSupportedRenderers")
                        ?.optJSONObject("channelThumbnailWithLinkRenderer")
                        ?.optJSONObject("thumbnail")
                        ?.optJSONArray("thumbnails")
                        ?.optJSONObject(0)
                        ?.optString("url", "")
                        .orEmpty()
                        .let(::normalizeThumbUrl)
                    if (ownerName.isNotEmpty() && (CHANNEL_ID_REGEX.matches(chId) || handle.isNotEmpty())) {
                        out.add(
                            vidTitle to ChannelResult(
                                channelId = if (CHANNEL_ID_REGEX.matches(chId)) chId else "",
                                handle = handle,
                                name = ownerName,
                                avatarUrl = avatar,
                            )
                        )
                    }
                    if (out.size >= limit) return
                }
                val keys = node.keys()
                while (keys.hasNext() && out.size < limit) {
                    val k = keys.next()
                    if (k == "videoRenderer") continue
                    collectVideoOwners(node.opt(k), out, limit, depth + 1)
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    if (out.size >= limit) break
                    collectVideoOwners(node.opt(i), out, limit, depth + 1)
                }
            }
        }
    }

    private fun extractText(raw: Any?): String {
        if (raw is JSONObject) {
            val simple = raw.optString("simpleText", "")
            if (simple.isNotEmpty()) return simple
            val runs = raw.optJSONArray("runs")
            if (runs != null) {
                val sb = StringBuilder()
                for (i in 0 until runs.length()) {
                    sb.append(runs.optJSONObject(i)?.optString("text", "").orEmpty())
                }
                return sb.toString()
            }
        }
        return ""
    }

    private fun findSubscriberCountText(root: JSONObject): String {
        val raw = Regex("\"([0-9][0-9.,]*[KMB]?\\s+subscribers)\"", RegexOption.IGNORE_CASE)
            .find(root.toString())
            ?.groupValues
            ?.getOrNull(1)
        return raw.orEmpty()
    }

    private fun normalizeThumbUrl(url: String): String = when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("https://") -> url
        url.startsWith("http://") -> "https://${url.removePrefix("http://")}"
        else -> ""
    }

    /** Balanced-brace extractor for `var ytInitialData = {...};` inside YouTube HTML. */
    private fun extractYtInitialDataJson(html: String): String? {
        val markers = listOf("var ytInitialData = ", "window[\"ytInitialData\"] = ")
        var startIdx = -1
        for (m in markers) {
            val idx = html.indexOf(m)
            if (idx >= 0) {
                startIdx = idx + m.length
                break
            }
        }
        if (startIdx < 0) return null
        val jsonStart = html.indexOf('{', startIdx)
        if (jsonStart < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in jsonStart until html.length) {
            val ch = html[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return html.substring(jsonStart, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun httpGetSafe(urlString: String, maxBytes: Int = MAX_RESPONSE_BYTES): String? {
        var conn: HttpURLConnection? = null
        return runCatching {
            var currentUrl = URL(urlString)
            if (!currentUrl.protocol.equals("https", true)) return null
            val host = currentUrl.host.lowercase(Locale.ROOT)
            if (host !in ALLOWED_HOSTS) return null

            conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false // validate redirects explicitly
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                setRequestProperty("Cookie", "CONSENT=YES+1")
            }

            var status = conn!!.responseCode
            var hops = 0
            while (status in 300..399 && hops < 3) {
                val loc = conn!!.getHeaderField("Location") ?: break
                val nextUrl = URL(currentUrl, loc)
                val nextHost = nextUrl.host.lowercase(Locale.ROOT)
                if (!nextUrl.protocol.equals("https", true) || nextHost !in ALLOWED_HOSTS) {
                    return null
                }
                currentUrl = nextUrl
                conn!!.disconnect()
                conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                    setRequestProperty("Cookie", "CONSENT=YES+1")
                }
                status = conn!!.responseCode
                hops++
            }
            if (status !in 200..299) return null

            val input = BufferedInputStream(conn!!.inputStream)
            val buffer = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) break
                out.write(buffer, 0, read)
            }
            out.toString("UTF-8")
        }.onFailure {
            Log.d(TAG, "httpGetSafe error for $urlString: ${it.message}")
        }.also {
            runCatching { conn?.disconnect() }
        }.getOrNull()
    }

    private fun <T> pruneIfNeeded(cache: ConcurrentHashMap<String, CacheEntry<T>>) {
        if (cache.size <= MAX_CACHE_ENTRIES) return
        val now = System.currentTimeMillis()
        cache.entries.removeIf { now >= it.value.expiresAtMs }
        if (cache.size > MAX_CACHE_ENTRIES) cache.clear()
    }
}
