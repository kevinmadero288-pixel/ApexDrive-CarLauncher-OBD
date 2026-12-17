package com.carlauncher.system.media

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.KeyEvent
import com.carlauncher.contracts.launcher.MediaPlaybackState
import com.carlauncher.contracts.launcher.SwcAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Puente reactivo desacoplado de NotificationListenerService con resolución automática
 * de carátulas (locales o descargadas por Internet cuando suena Spotify u otra app de audio)
 * y fallback a AudioManager.dispatchMediaKeyEvent para controles al volante (SWC).
 */
@Singleton
class MediaSessionRegistry @Inject constructor(
    private val albumArtResolver: AlbumArtResolver
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _playbackState = MutableStateFlow(MediaPlaybackState())
    val playbackState: StateFlow<MediaPlaybackState> = _playbackState.asStateFlow()

    @Volatile
    private var activeController: MediaController? = null

    private var artLoadJob: Job? = null
    private var lastResolvedTrackSignature: String? = null
    private var lastResolvedArtPath: String? = null

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            refreshFromActiveController()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            refreshFromActiveController()
        }

        override fun onSessionDestroyed() {
            bindController(null)
        }
    }

    fun onListenerConnectionChanged(connected: Boolean) {
        if (!connected) {
            bindController(null)
        }
        _playbackState.value = _playbackState.value.copy(permissionGranted = connected)
    }

    fun updateActiveControllers(controllers: List<MediaController>?) {
        val chosen = controllers?.firstOrNull { ctrl ->
            val st = try {
                ctrl.playbackState?.state
            } catch (_: Throwable) {
                null
            }
            st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
        } ?: controllers?.firstOrNull()

        bindController(chosen)
    }

    @Synchronized
    private fun bindController(newController: MediaController?) {
        val previous = activeController
        if (previous !== newController) {
            try {
                previous?.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {
            }
            activeController = newController
            try {
                newController?.registerCallback(controllerCallback)
            } catch (_: Throwable) {
            }
        }
        refreshFromActiveController()
    }

    private fun refreshFromActiveController() {
        val controller = activeController
        if (controller == null) {
            artLoadJob?.cancel()
            lastResolvedTrackSignature = null
            lastResolvedArtPath = null
            _playbackState.value = MediaPlaybackState(
                isPlaying = false,
                title = null,
                artist = null,
                album = null,
                sourcePackage = null,
                albumArtFilePath = null,
                hasActiveSession = false,
                permissionGranted = _playbackState.value.permissionGranted
            )
            return
        }

        try {
            val metadata = controller.metadata
            val pb = controller.playbackState
            val isPlaying = pb?.state == PlaybackState.STATE_PLAYING
            val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                    ?.takeIf { it.isNotBlank() }
            val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    ?.takeIf { it.isNotBlank() }
            val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }

            val embeddedBmp = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

            val artUri = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
                ?.takeIf { it.isNotBlank() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ART_URI)
                    ?.takeIf { it.isNotBlank() }
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
                    ?.takeIf { it.isNotBlank() }

            val signature = "${artist.orEmpty()}|${title.orEmpty()}|${album.orEmpty()}|${embeddedBmp != null}|${artUri.orEmpty()}"
            val preservedArt = if (signature == lastResolvedTrackSignature) lastResolvedArtPath else null

            _playbackState.value = MediaPlaybackState(
                isPlaying = isPlaying,
                title = title,
                artist = artist,
                album = album,
                sourcePackage = controller.packageName,
                albumArtFilePath = preservedArt,
                hasActiveSession = true,
                permissionGranted = true
            )

            if (!title.isNullOrBlank() && (signature != lastResolvedTrackSignature || preservedArt == null)) {
                lastResolvedTrackSignature = signature
                artLoadJob?.cancel()
                artLoadJob = scope.launch {
                    val resolvedPath = albumArtResolver.resolveCoverFilePath(
                        title = title,
                        artist = artist,
                        album = album,
                        embeddedBitmap = embeddedBmp,
                        artUriString = artUri
                    )
                    if (resolvedPath != null && lastResolvedTrackSignature == signature) {
                        lastResolvedArtPath = resolvedPath
                        _playbackState.value = _playbackState.value.copy(
                            albumArtFilePath = resolvedPath
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            _playbackState.value = _playbackState.value.copy(hasActiveSession = false, isPlaying = false)
        }
    }

    fun dispatchMediaControl(context: Context, action: SwcAction): Boolean {
        val controller = activeController
        if (controller != null) {
            try {
                when (action) {
                    SwcAction.NEXT_TRACK -> {
                        controller.transportControls.skipToNext()
                        return true
                    }
                    SwcAction.PREVIOUS_TRACK -> {
                        controller.transportControls.skipToPrevious()
                        return true
                    }
                    SwcAction.PLAY_PAUSE -> {
                        val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
                        if (playing) {
                            controller.transportControls.pause()
                        } else {
                            controller.transportControls.play()
                        }
                        return true
                    }
                    else -> Unit
                }
            } catch (_: Throwable) {
            }
        }

        val keyCode = when (action) {
            SwcAction.NEXT_TRACK -> KeyEvent.KEYCODE_MEDIA_NEXT
            SwcAction.PREVIOUS_TRACK -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            SwcAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> return false
        }

        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            true
        } catch (_: Throwable) {
            false
        }
    }
}
