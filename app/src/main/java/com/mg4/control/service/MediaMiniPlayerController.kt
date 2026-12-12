package com.mg4.control.service

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.mg4.control.hardware.MG4Hardware
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Contrôleur du mini-lecteur média côté conducteur (WS 7).
 *
 * Utilise la permission `MEDIA_CONTENT_CONTROL` déjà présente dans le manifeste pour lire titre,
 * artiste et état lecture/pause en mode texte seul (aucun chargement de pochette lourd), et
 * délègue les commandes Précédent / Lecture-Pause / Suivant à [MG4Hardware] afin de préserver
 * le routage AllGo pour Android Auto / CarPlay.
 */
object MediaMiniPlayerController {

    data class TrackInfo(
        val title: String,
        val artist: String,
        val playing: Boolean,
        val hasSession: Boolean,
    )

    fun readActiveTrack(ctx: Context): TrackInfo {
        val msm = runCatching {
            ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
        }.getOrNull() ?: return TrackInfo("", "", playing = false, hasSession = false)

        val sessions = runCatching { msm.getActiveSessions(null) }.getOrNull().orEmpty()
        if (sessions.isEmpty()) {
            return TrackInfo("", "", playing = false, hasSession = false)
        }
        val active = sessions.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: sessions.firstOrNull {
            it.metadata != null
        } ?: sessions.first()

        val meta = active.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val playing = active.playbackState?.state == PlaybackState.STATE_PLAYING
        return TrackInfo(
            title = title.trim(),
            artist = artist.trim(),
            playing = playing,
            hasSession = true,
        )
    }

    fun formatLine(info: TrackInfo, fallbackLabel: String): String = when {
        info.title.isNotEmpty() && info.artist.isNotEmpty() -> "${info.title} · ${info.artist}"
        info.title.isNotEmpty() -> info.title
        else -> fallbackLabel
    }

    fun previous() {
        CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.mediaPrevious() } }
    }

    fun playPause() {
        CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.mediaPlayPause() } }
    }

    fun next() {
        CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.mediaNext() } }
    }
}
