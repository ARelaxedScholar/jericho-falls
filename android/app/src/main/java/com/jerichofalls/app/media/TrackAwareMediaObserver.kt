package com.jerichofalls.app.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Privacy-first `MediaSessionManager` metadata observer (`SPEC.md` §5.4, §6).
 *
 * Scoped strictly to active playback metadata (`TITLE`, `ARTIST`, `ALBUM`, `GENRE`)
 * for hierarchical `Track -> Artist -> Genre` EQ preference learning and local
 * listening analytics. Notifications themselves are NEVER read, logged, or transmitted.
 */
data class NowPlayingTrack(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val isPlaying: Boolean,
)

class TrackAwareMediaObserver : NotificationListenerService() {

    private var sessionManager: MediaSessionManager? = null
    private val activeControllers = mutableListOf<MediaController>()

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) {
            refreshActiveTrack()
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) {
            refreshActiveTrack()
        }
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        rebindControllers(controllers.orEmpty())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        sessionManager = manager
        val component = ComponentName(this, TrackAwareMediaObserver::class.java)
        runCatching {
            manager.addOnActiveSessionsChangedListener(sessionsListener, component)
            rebindControllers(manager.getActiveSessions(component))
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        detachControllers()
        _nowPlaying.value = null
    }

    // Explicitly ignore all notifications (SPEC §6 compliance).
    override fun onNotificationPosted(sbn: StatusBarNotification?) = Unit
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = Unit

    private fun rebindControllers(controllers: List<MediaController>) {
        detachControllers()
        activeControllers.addAll(controllers)
        for (controller in activeControllers) {
            runCatching { controller.registerCallback(controllerCallback) }
        }
        refreshActiveTrack()
    }

    private fun detachControllers() {
        for (controller in activeControllers) {
            runCatching { controller.unregisterCallback(controllerCallback) }
        }
        activeControllers.clear()
    }

    private fun refreshActiveTrack() {
        val playing = activeControllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: activeControllers.firstOrNull()

        val meta = playing?.metadata
        if (meta == null) {
            _nowPlaying.value = null
            return
        }
        val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty().trim()
        val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty().trim()
        val album = meta.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty().trim()
        val genre = meta.getString(MediaMetadata.METADATA_KEY_GENRE).orEmpty().trim()
        val isPlaying = playing.playbackState?.state == PlaybackState.STATE_PLAYING

        _nowPlaying.value = if (title.isEmpty() && artist.isEmpty()) {
            null
        } else {
            NowPlayingTrack(
                title = title,
                artist = artist,
                album = album,
                genre = genre,
                isPlaying = isPlaying,
            )
        }
    }

    companion object {
        private val _nowPlaying = MutableStateFlow<NowPlayingTrack?>(null)
        val nowPlaying: StateFlow<NowPlayingTrack?> = _nowPlaying.asStateFlow()
    }
}
