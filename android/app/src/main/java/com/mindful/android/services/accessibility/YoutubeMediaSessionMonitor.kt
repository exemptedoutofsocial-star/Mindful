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
    @Volatile private var activeToken: MediaSession.Token? = null
    @Volatile private var lastActiveIdentity: YoutubeChannelEngine.ChannelIdentity? = null

    fun activeIdentityFor(packageName: String): YoutubeChannelEngine.ChannelIdentity? {
        val token = activeToken ?: return null
        val controller = sessions[token]?.controller ?: return null
        if (controller.packageName != packageName || !isPlayingOrBuffering(controller.playbackState)) return null
        return lastActiveIdentity
    }

    private fun clearPlayback(token: MediaSession.Token?) {
        if (token == activeToken) {
            activeToken = null
            lastActiveIdentity = null
        }
    }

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
        clearPlayback(activeToken)
        YoutubeChannelEngine.mediaSessionReady = false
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
            clearPlayback(token)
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
                    clearPlayback(token)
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
        val token = controller.sessionToken
        if (!started || !currentConfig.youtubeStudyEnabled || sessions[token]?.controller !== controller) return
        val identity = extractIdentity(metadata)
        if (identity == null || !isPlayingOrBuffering(state)) {
            clearPlayback(token)
            return
        }
        activeToken = token
        lastActiveIdentity = identity
        val verdict = YoutubeChannelEngine.evaluateChannel(identity, currentConfig)
        YoutubeChannelEngine.updateTelemetry(identity, verdict)
        val blocklist = currentConfig.youtubeFilterMode == StudyConfig.YOUTUBE_MODE_BLOCKLIST
        val needsLookup = when (verdict) {
            YoutubeChannelEngine.Verdict.UNKNOWN -> true
            YoutubeChannelEngine.Verdict.ALLOWED -> blocklist && identity.channelIds.isEmpty() &&
                currentConfig.blockedYoutubeChannelIds.isNotEmpty()
            YoutubeChannelEngine.Verdict.BLOCKED -> !blocklist && identity.channelIds.isEmpty() &&
                currentConfig.allowedYoutubeChannelIds.isNotEmpty() && !currentConfig.youtubeBlockUnreadableMetadata
        }
        if (!needsLookup) {
            if (verdict == YoutubeChannelEngine.Verdict.BLOCKED) enforceBlock(controller, identity)
            else lastBlockedKey = ""
            return
        }
        YoutubeChannelEngine.resolveVideoAsync(
            observer = token,
            videoId = identity.videoId,
            title = identity.videoTitle,
            artist = identity.channelNames.firstOrNull().orEmpty(),
        ) { resolved ->
            mainHandler.post {
                // A user can switch videos, change a rule or leave YouTube while
                // a network lookup is pending. Recheck at the point of enforcement.
                if (!started || currentConfig != config || sessions[token]?.controller !== controller ||
                    !isPlayingOrBuffering(controller.playbackState) ||
                    extractIdentity(controller.metadata) != identity
                ) return@post
                val enriched = resolved?.let { identity.enrichedWith(it) } ?: identity
                if (activeToken == token) lastActiveIdentity = enriched
                val verified = YoutubeChannelEngine.evaluateChannel(enriched, currentConfig)
                YoutubeChannelEngine.updateTelemetry(enriched, verified)
                if (verified == YoutubeChannelEngine.Verdict.BLOCKED) enforceBlock(controller, enriched)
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
