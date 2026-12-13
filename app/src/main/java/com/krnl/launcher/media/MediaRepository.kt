package com.krnl.launcher.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import com.krnl.launcher.util.StateHolder

data class MediaPlaybackInfo(
    val hasPermission: Boolean = false,
    val hasActiveSession: Boolean = false,
    val isPlaying: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val packageName: String = ""
)

class MediaRepository(
    private val context: Context,
    private val labelLookup: (String) -> String? = { null },
    private val labelStore: (String, String) -> Unit = { _, _ -> }
) {

    private val mediaSessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    private val listenerComponent = ComponentName(context, KrnlMediaListenerService::class.java)

    val playback = StateHolder(MediaPlaybackInfo())

    private var activeController: MediaController? = null
    private val watched = LinkedHashMap<MediaSession.Token, Pair<MediaController, MediaController.Callback>>()
    private var sessionsListenerRegistered = false
    private val labelCache = HashMap<String, String>()

    private val sessionsChangedListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        watchControllers(controllers.orEmpty())
    }

    fun isNotificationAccessGranted(): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        val prefix = "${context.packageName}/"
        return enabled.split(':').any { it.startsWith(prefix) }
    }

    fun openNotificationAccessSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    @Synchronized
    fun refreshSessions() {
        val manager = mediaSessionManager
        val granted = isNotificationAccessGranted()
        if (!granted || manager == null) {
            unwatchAll()
            if (sessionsListenerRegistered) {
                runCatching { manager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
                sessionsListenerRegistered = false
            }
            playback.value = MediaPlaybackInfo(hasPermission = false)
            return
        }

        if (!sessionsListenerRegistered) {
            runCatching {
                manager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent)
                sessionsListenerRegistered = true
            }
        }

        val controllers = runCatching { manager.getActiveSessions(listenerComponent) }.getOrDefault(emptyList())
        watchControllers(controllers)
    }

    @Synchronized
    private fun watchControllers(controllers: List<MediaController>) {
        val tokens = controllers.mapTo(HashSet()) { it.sessionToken }
        watched.keys.filter { it !in tokens }.forEach { token ->
            watched.remove(token)?.let { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        }
        controllers.forEach { controller ->
            if (watched.containsKey(controller.sessionToken)) return@forEach
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = pickBest()
                override fun onMetadataChanged(metadata: MediaMetadata?) = pickBest()
                override fun onSessionDestroyed() = refreshSessions()
            }
            if (runCatching { controller.registerCallback(cb) }.isSuccess) {
                watched[controller.sessionToken] = controller to cb
            }
        }
        pickBest()
    }

    @Synchronized
    private fun pickBest() {
        val controllers = watched.values.map { it.first }
        val current = activeController?.takeIf { c -> controllers.any { it.sessionToken == c.sessionToken } }
        activeController = when {
            current != null && isPlayingState(current.playbackState?.state) -> current
            else -> controllers.firstOrNull { isPlayingState(it.playbackState?.state) }
                ?: current
                ?: controllers.firstOrNull { !it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank() }
                ?: controllers.firstOrNull()
        }
        emitCurrentState()
    }

    private fun isPlayingState(state: Int?): Boolean = when (state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING -> true
        else -> false
    }

    private fun appLabel(pkg: String): String = synchronized(labelCache) {
        labelCache.getOrPut(pkg) {
            labelLookup(pkg) ?: runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().also { labelStore(pkg, it) }
            }.getOrDefault("")
        }
    }

    private fun emitCurrentState() {
        val controller = activeController
        if (controller == null) {
            playback.value = MediaPlaybackInfo(hasPermission = true, hasActiveSession = false)
            return
        }
        val meta = runCatching { controller.metadata }.getOrNull()
        val rawTitle = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val rawArtist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: ""
        val isPlaying = isPlayingState(runCatching { controller.playbackState?.state }.getOrNull())
        val label = appLabel(controller.packageName)
        val title = rawTitle.trim().ifBlank { if (isPlaying) label else "" }
        val artist = if (rawTitle.isBlank()) "" else rawArtist.trim().ifBlank { label }

        playback.value = MediaPlaybackInfo(
            hasPermission = true,
            hasActiveSession = title.isNotBlank(),
            isPlaying = isPlaying,
            title = title,
            artist = artist,
            packageName = controller.packageName
        )
    }

    fun trimCaches() {
        synchronized(labelCache) { labelCache.clear() }
    }

    fun togglePlayPause() {
        val controller = activeController ?: return
        val controls = controller.transportControls
        val isPlaying = isPlayingState(controller.playbackState?.state)
        runCatching {
            if (isPlaying) controls.pause() else controls.play()
        }
    }

    fun skipNext() {
        runCatching { activeController?.transportControls?.skipToNext() }
    }

    fun skipPrevious() {
        runCatching { activeController?.transportControls?.skipToPrevious() }
    }

    fun openPlayer(fallbackPackage: String): Boolean {
        val pkg = activeController?.packageName ?: fallbackPackage.ifBlank { null } ?: return false
        return runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent != null) {
                context.startActivity(intent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun resume() {
        val controller = activeController
        if (controller != null) {
            runCatching { controller.transportControls.play() }
            return
        }
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val t = SystemClock.uptimeMillis()
        runCatching {
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        }
    }

    @Synchronized
    private fun unwatchAll() {
        watched.values.forEach { (c, cb) -> runCatching { c.unregisterCallback(cb) } }
        watched.clear()
        activeController = null
    }

    fun cleanup() {
        unwatchAll()
        if (sessionsListenerRegistered) {
            runCatching { mediaSessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener) }
            sessionsListenerRegistered = false
        }
    }
}
