package com.mg4.control.service

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.mg4.control.hardware.MG4Hardware
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Contrôleur du mini-lecteur média côté conducteur & de la Cruising Music Card (WS 2 / WS 7).
 *
 * Utilise la permission `MEDIA_CONTENT_CONTROL` déjà présente dans le manifeste pour lire titre,
 * artiste, progression, état lecture/pause et pochette (redimensionnée ≤ 96 px pour épargner la
 * RAM MT2712, avec repli texte seul si BT AVRCP n'envoie pas d'image). Les commandes Précédent /
 * Lecture-Pause / Suivant passent toujours par [MG4Hardware] afin de préserver le routage AllGo
 * pour Android Auto / CarPlay.
 */
object MediaMiniPlayerController {

    private const val MAX_ART_PX = 96

    data class TrackInfo(
        val title: String,
        val artist: String,
        val playing: Boolean,
        val hasSession: Boolean,
        val artwork: Bitmap? = null,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
    ) {
        val progressFraction: Float
            get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    }

    fun readActiveTrack(ctx: Context, includeArtwork: Boolean = false): TrackInfo {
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
        val pb = active.playbackState
        val playing = pb?.state == PlaybackState.STATE_PLAYING
        val durationMs = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.takeIf { it > 0L } ?: 0L
        val positionMs = pb?.position?.takeIf { it >= 0L } ?: 0L
        val art = if (includeArtwork && meta != null) {
            val raw = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            downscaleArt(raw)
        } else {
            null
        }
        return TrackInfo(
            title = title.trim(),
            artist = artist.trim(),
            playing = playing,
            hasSession = true,
            artwork = art,
            positionMs = positionMs,
            durationMs = durationMs,
        )
    }

    private fun downscaleArt(src: Bitmap?): Bitmap? {
        if (src == null || src.isRecycled || src.width <= 0 || src.height <= 0) return null
        if (src.width <= MAX_ART_PX && src.height <= MAX_ART_PX) return src
        return runCatching {
            Bitmap.createScaledBitmap(src, MAX_ART_PX, MAX_ART_PX, true)
        }.getOrNull() ?: src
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
