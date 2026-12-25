package com.mindful.android.services.accessibility

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mindful.android.models.StudyConfig
import com.mindful.android.services.notification.MindfulNotificationListenerService
import java.util.concurrent.ConcurrentHashMap

/**
 * Event-driven MediaSession engine for YouTube channel enforcement.
 *
 * Uses Android's MediaSessionManager (requires Notification Access) so Mindful
 * reads the exact playing video title & channel name in:
 * - Fullscreen & landscape tablet mode
 * - Picture-in-Picture & background playback
 * - Modern Litho/Elements YouTube builds with zero view IDs
 *
 * Zero polling, zero view-tree traversal — ideal for Redmi Pad (Helio G99).
 */
class YoutubeMediaSessionMonitor(
    private val context: Context,
    private val onBlockedPlayback: (channelLabel: String, packageName: String) -> Unit,
) {
    companion object {
        private const val TAG = "Mindful.YtMediaMonitor"
        private val VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")
    }

    private data class AttachedSession(
        val controller: MediaController,
        val callback: MediaController.Callback,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val manager: MediaSessionManager? = runCatching {
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    }.getOrNull()
    private val listenerComponent =
        ComponentName(context, MindfulNotificationListenerService::class.java)

    // Key by sessionToken (stable value equality) so fresh MediaController wrappers never leak callbacks.
    private val sessions = ConcurrentHashMap<MediaSession.Token, AttachedSession>()

    @Volatile private var started = false
    @Volatile private var config: StudyConfig = StudyConfig()
    @Volatile private var youtubePackages: Set<String> = emptySet()

    // Last observed YouTube MediaSession identity for fallback correlation inside StudyContentManager
    @Volatile var lastActiveIdentity: YoutubeChannelEngine.ChannelIdentity? = null
        private set

    private var lastBlockedKey: String = ""
    private var lastBlockedAtMs: Long = 0L

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        attachControllers(controllers.orEmpty())
    }

    fun start(studyConfig: StudyConfig, ytPackages: Set<String>) {
        config = studyConfig
        youtubePackages = ytPackages
        if (!studyConfig.youtubeStudyEnabled) {
            stop()
            return
        }
        val msm = manager ?: run {
            YoutubeChannelEngine.mediaSessionReady = false
            return
        }
        try {
            if (!started) {
                msm.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, mainHandler)
                started = true
            }
            val active = msm.getActiveSessions(listenerComponent)
            YoutubeChannelEngine.mediaSessionReady = true
            attachControllers(active)
        } catch (se: SecurityException) {
            // Notification Access not granted yet; UI shows 1-tap enable prompt
            started = false
            YoutubeChannelEngine.mediaSessionReady = false
            Log.d(TAG, "Notification access required for MediaSession engine")
        } catch (e: Exception) {
            YoutubeChannelEngine.mediaSessionReady = false
            Log.w(TAG, "Failed to start MediaSession monitor", e)
        }
    }

    fun update(studyConfig: StudyConfig, ytPackages: Set<String>) {
        config = studyConfig
        youtubePackages = ytPackages
        if (!studyConfig.youtubeStudyEnabled) {
            stop()
            return
        }
        if (!started || !YoutubeChannelEngine.mediaSessionReady) {
            start(studyConfig, ytPackages)
        } else {
            // Re-check currently active controllers under the new allowlist/blocklist
            sessions.values.forEach { evaluateController(it.controller) }
        }
    }

    fun stop() {
        val msm = manager
        if (started && msm != null) {
            runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
        }
        started = false
        clearCallbacks()
        lastActiveIdentity = null
    }

    fun dispose() = stop()

    private fun clearCallbacks() {
        sessions.values.forEach { attached ->
            runCatching { attached.controller.unregisterCallback(attached.callback) }
        }
        sessions.clear()
    }

    private fun attachControllers(controllers: List<MediaController>) {
        val keepByToken = controllers
            .filter { it.packageName in youtubePackages }
            .associateBy { it.sessionToken }

        // Detach stale sessions
        val staleTokens = sessions.keys.filter { it !in keepByToken.keys }
        staleTokens.forEach { token ->
            sessions.remove(token)?.let { attached ->
                runCatching { attached.controller.unregisterCallback(attached.callback) }
            }
        }
        // Attach new YouTube sessions
        for ((token, controller) in keepByToken) {
            if (sessions.containsKey(token)) continue
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    evaluateController(controller, metadata, controller.playbackState)
                }

                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    evaluateController(controller, controller.metadata, state)
                }

                override fun onSessionDestroyed() {
                    sessions.remove(token)?.let { attached ->
                        runCatching { attached.controller.unregisterCallback(attached.callback) }
                    }
                    if (sessions.isEmpty()) {
                        lastActiveIdentity = null
                    }
                }
            }
            sessions[token] = AttachedSession(controller, cb)
            runCatching { controller.registerCallback(cb, mainHandler) }
            evaluateController(controller, controller.metadata, controller.playbackState)
        }
    }

    private fun isPlayingOrBuffering(state: PlaybackState?): Boolean {
        val s = state?.state ?: return false
        return s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING
    }

    private fun extractIdentity(metadata: MediaMetadata?): YoutubeChannelEngine.ChannelIdentity? {
        if (metadata == null) return null
        val title = (metadata.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
            ?.trim()
            .orEmpty()
        val channelRaw = (metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_AUTHOR)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))
            ?.trim()
            .orEmpty()
        val mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.trim().orEmpty()
        val videoId = mediaId.takeIf { VIDEO_ID_REGEX.matches(it) }.orEmpty()

        // Ignore blank or generic placeholder metadata (e.g. ads / idle YouTube shell)
        val lowerTitle = title.lowercase()
        if (title.isEmpty() && channelRaw.isEmpty() && videoId.isEmpty()) return null
        if (lowerTitle == "advertisement" || lowerTitle == "ad" || lowerTitle == "youtube") return null

        val handles = LinkedHashSet<String>()
        val names = LinkedHashSet<String>()
        if (channelRaw.isNotEmpty()) {
            val cleaned = channelRaw
                .substringBefore(" • ")
                .substringBefore(" · ")
                .trim()
            if (cleaned.startsWith("@")) {
                handles.add(StudyConfig.normalizeHandle(cleaned))
            } else if (cleaned.length >= 2 && !cleaned.equals("YouTube", true)) {
                names.add(cleaned)
            }
        }
        return YoutubeChannelEngine.ChannelIdentity(
            handles = handles,
            channelNames = names,
            videoTitle = title,
            videoId = videoId,
            source = "MediaSession",
        )
    }

    private fun evaluateController(
        controller: MediaController,
        metadata: MediaMetadata? = controller.metadata,
        state: PlaybackState? = controller.playbackState,
    ) {
        val currentConfig = config
        if (!currentConfig.youtubeStudyEnabled) return
        val identity = extractIdentity(metadata) ?: return
        lastActiveIdentity = identity

        val playing = isPlayingOrBuffering(state)
        val verdict = YoutubeChannelEngine.evaluateChannel(identity, currentConfig)
        YoutubeChannelEngine.updateTelemetry(identity, verdict)

        if (!playing) return

        when (verdict) {
            YoutubeChannelEngine.Verdict.ALLOWED -> {
                lastBlockedKey = ""
                // In blocklist mode, still enrich if user blocked channels by UC... ID and MediaSession
                // only exposed the display name.
                if (currentConfig.youtubeFilterMode == StudyConfig.YOUTUBE_MODE_BLOCKLIST &&
                    currentConfig.blockedYoutubeChannelIds.isNotEmpty() &&
                    identity.channelIds.isEmpty()
                ) {
                    YoutubeChannelEngine.resolveVideoAsync(
                        videoId = identity.videoId,
                        title = identity.videoTitle,
                        artist = identity.channelNames.firstOrNull().orEmpty(),
                    ) { resolved ->
                        if (resolved == null) return@resolveVideoAsync
                        val enriched = identity.copy(
                            channelIds = if (resolved.channelId.isNotEmpty()) setOf(resolved.channelId) else identity.channelIds,
                            handles = if (resolved.handle.isNotEmpty()) identity.handles + resolved.handle else identity.handles,
                            channelNames = if (resolved.name.isNotEmpty()) identity.channelNames + resolved.name else identity.channelNames,
                            source = if (identity.videoId.isNotEmpty()) "YouTube oEmbed" else "YouTube Search",
                        )
                        val verifiedVerdict = YoutubeChannelEngine.evaluateChannel(enriched, config)
                        YoutubeChannelEngine.updateTelemetry(enriched, verifiedVerdict)
                        if (verifiedVerdict == YoutubeChannelEngine.Verdict.BLOCKED &&
                            isPlayingOrBuffering(controller.playbackState)
                        ) {
                            mainHandler.post { enforceBlock(controller, enriched) }
                        }
                    }
                }
            }
            YoutubeChannelEngine.Verdict.BLOCKED -> {
                // Only defer for async UC... ID resolution when the allowlist actually contains UC... IDs
                // and MediaSession only gave a display name. Otherwise pause instantaneously (works offline too!).
                val needsIdCheck = currentConfig.youtubeFilterMode == StudyConfig.YOUTUBE_MODE_ALLOWLIST &&
                    currentConfig.allowedYoutubeChannelIds.isNotEmpty() &&
                    identity.channelIds.isEmpty() &&
                    !currentConfig.youtubeBlockUnreadableMetadata
                if (needsIdCheck) {
                    YoutubeChannelEngine.resolveVideoAsync(
                        videoId = identity.videoId,
                        title = identity.videoTitle,
                        artist = identity.channelNames.firstOrNull().orEmpty(),
                    ) { resolved ->
                        val enriched = if (resolved != null) {
                            identity.copy(
                                channelIds = if (resolved.channelId.isNotEmpty()) setOf(resolved.channelId) else identity.channelIds,
                                handles = if (resolved.handle.isNotEmpty()) identity.handles + resolved.handle else identity.handles,
                                channelNames = if (resolved.name.isNotEmpty()) identity.channelNames + resolved.name else identity.channelNames,
                                source = if (identity.videoId.isNotEmpty()) "YouTube oEmbed" else "YouTube Search",
                            )
                        } else {
                            identity
                        }
                        val verifiedVerdict = YoutubeChannelEngine.evaluateChannel(enriched, config)
                        YoutubeChannelEngine.updateTelemetry(enriched, verifiedVerdict)
                        if (verifiedVerdict == YoutubeChannelEngine.Verdict.BLOCKED &&
                            isPlayingOrBuffering(controller.playbackState)
                        ) {
                            mainHandler.post { enforceBlock(controller, enriched) }
                        }
                    }
                    return
                }
                enforceBlock(controller, identity)
            }
            YoutubeChannelEngine.Verdict.UNKNOWN -> {
                // Only have title or video ID — resolve channel asynchronously via YouTube oEmbed/search!
                YoutubeChannelEngine.resolveVideoAsync(
                    videoId = identity.videoId,
                    title = identity.videoTitle,
                    artist = identity.channelNames.firstOrNull().orEmpty(),
                ) { resolved ->
                    if (resolved == null) return@resolveVideoAsync
                    val enriched = identity.copy(
                        channelIds = if (resolved.channelId.isNotEmpty()) setOf(resolved.channelId) else emptySet(),
                        handles = if (resolved.handle.isNotEmpty()) setOf(resolved.handle) else emptySet(),
                        channelNames = if (resolved.name.isNotEmpty()) setOf(resolved.name) else emptySet(),
                        source = if (identity.videoId.isNotEmpty()) "YouTube oEmbed" else "YouTube Search",
                    )
                    val resolvedVerdict = YoutubeChannelEngine.evaluateChannel(enriched, config)
                    YoutubeChannelEngine.updateTelemetry(enriched, resolvedVerdict)
                    if (resolvedVerdict == YoutubeChannelEngine.Verdict.BLOCKED &&
                        isPlayingOrBuffering(controller.playbackState)
                    ) {
                        mainHandler.post { enforceBlock(controller, enriched) }
                    }
                }
            }
        }
    }

    fun getCurrentSessionVerdict(studyConfig: StudyConfig): YoutubeChannelEngine.Verdict? {
        val id = lastActiveIdentity ?: return null
        return YoutubeChannelEngine.evaluateChannel(id, studyConfig)
    }

    fun isCurrentSessionBlocked(studyConfig: StudyConfig): Boolean =
        getCurrentSessionVerdict(studyConfig) == YoutubeChannelEngine.Verdict.BLOCKED

    /** Stops and pauses any active YouTube MediaSession (closes mini-player audio cleanly). */
    fun stopActiveYoutubePlayback(targetPackages: Set<String> = youtubePackages) {
        val activePkgs = targetPackages.ifEmpty { setOf(com.mindful.android.AppConstants.YOUTUBE_PACKAGE) }
        sessions.values.forEach { attached ->
            if (attached.controller.packageName in activePkgs) {
                runCatching { attached.controller.transportControls.pause() }
                runCatching { attached.controller.transportControls.stop() }
            }
        }
    }

    private fun enforceBlock(
        controller: MediaController,
        identity: YoutubeChannelEngine.ChannelIdentity,
    ) {
        if (!config.youtubeStudyEnabled) return
        val blockKey = "${identity.videoTitle}|${identity.displayLabel()}"
        val now = android.os.SystemClock.elapsedRealtime()
        if (blockKey == lastBlockedKey && now - lastBlockedAtMs < 1_500L) return
        lastBlockedKey = blockKey
        lastBlockedAtMs = now

        // IMMEDIATELY pause and stop the video so audio & mini-player stop in fullscreen, in-app miniplayer, and PiP!
        runCatching { controller.transportControls.pause() }
        runCatching { controller.transportControls.stop() }
        onBlockedPlayback(identity.displayLabel(), controller.packageName)
    }
}
