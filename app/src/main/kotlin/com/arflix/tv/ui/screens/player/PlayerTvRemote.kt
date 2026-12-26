package com.arflix.tv.ui.screens.player

import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.Subtitle
import com.arflix.tv.data.remote.RemoteAckErrors
import com.arflix.tv.data.remote.RemoteCommand
import com.arflix.tv.data.remote.RemoteCommandAck
import com.arflix.tv.data.remote.RemotePlayerState
import com.arflix.tv.data.remote.RemotePlayerStatus
import com.arflix.tv.data.remote.RemoteTrack
import com.arflix.tv.data.remote.TvRemotePlayer
import com.arflix.tv.data.remote.TvRemoteState
import com.arflix.tv.data.remote.remoteMediaFor
import com.arflix.tv.util.DeviceType
import com.arflix.tv.util.LocalDeviceType
import kotlin.math.roundToInt

/**
 * Lets a phone's remote drive this TV's player (see TvReceiver). Kept out of
 * PlayerScreenContent, whose register count must stay low (see PlayerScreenArgs).
 */
@Composable
internal fun PlayerTvRemoteHost(
    player: Player,
    isReleased: () -> Boolean,
    viewModel: PlayerViewModel,
    uiState: PlayerUiState,
    mediaType: MediaType,
    mediaId: Int,
    imdbId: String?,
    season: Int?,
    episode: Int?,
    playNext: (() -> Unit)?,
    onClose: () -> Unit,
) {
    if (LocalDeviceType.current != DeviceType.TV) return
    val context = LocalContext.current
    val state by rememberUpdatedState(uiState)
    val released by rememberUpdatedState(isReleased)
    val next by rememberUpdatedState(playNext)
    val close by rememberUpdatedState(onClose)
    DisposableEffect(player, mediaType, mediaId, season, episode) {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val remote = object : TvRemotePlayer {
            override fun status(): RemotePlayerStatus {
                val gone = released()
                val subtitles = state.subtitles.take(MAX_TRACKS)
                val volumeMax = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                return RemotePlayerStatus(
                    state = remotePlayerState(
                        hasError = state.error != null,
                        hasSource = state.selectedStreamUrl != null && !gone,
                        playbackState = if (gone) Player.STATE_IDLE else player.playbackState,
                        playWhenReady = !gone && player.playWhenReady,
                    ),
                    media = remoteMediaFor(
                        mediaType = mediaType, tmdbId = mediaId, imdbId = imdbId, title = state.title,
                        tmdbSeason = season, tmdbEpisode = episode, episodeTitle = state.episodeTitle,
                        posterUrl = state.posterUrl, backdropUrl = state.backdropUrl,
                    ),
                    positionSeconds = if (gone) 0.0 else player.currentPosition.coerceAtLeast(0L) / 1000.0,
                    durationSeconds = if (gone) null else player.duration.takeIf { it != C.TIME_UNSET && it > 0L }?.let { it / 1000.0 },
                    volume = (audio.getStreamVolume(AudioManager.STREAM_MUSIC).toDouble() / volumeMax).coerceIn(0.0, 1.0),
                    muted = audio.isStreamMute(AudioManager.STREAM_MUSIC),
                    subtitleTracks = subtitles.map { RemoteTrack(remoteSubtitleId(it), it.label.ifBlank { it.lang }.ifBlank { "?" }.take(200), it.lang.take(60).ifBlank { null }) }
                        .distinctBy { it.id },
                    activeSubtitleId = state.selectedSubtitle?.let(::remoteSubtitleId),
                    audioTracks = if (gone) emptyList() else audioTracks(player.currentTracks).map { it.track },
                    activeAudioId = if (gone) null else audioTracks(player.currentTracks).firstOrNull { it.selected }?.track?.id,
                    canNext = next != null,
                    streamLabel = state.selectedStream?.let { listOf(it.quality, it.addonName) }
                        ?.filter { it.isNotBlank() }?.joinToString(" · ")?.take(200)?.ifBlank { null },
                    updatedAt = System.currentTimeMillis(),
                )
            }

            override fun perform(command: RemoteCommand): RemoteCommandAck {
                if (command is RemoteCommand.Close) {
                    close()
                    return OK
                }
                if (released()) return RemoteCommandAck(ok = false, error = RemoteAckErrors.NOT_PLAYING)
                when (command) {
                    RemoteCommand.Play -> player.play()
                    RemoteCommand.Pause -> player.pause()
                    RemoteCommand.Toggle -> if (player.playWhenReady) player.pause() else player.play()
                    is RemoteCommand.Seek -> seekTo(command.positionSeconds)
                    is RemoteCommand.SeekBy -> seekTo(player.currentPosition / 1000.0 + command.deltaSeconds)
                    is RemoteCommand.Volume -> {
                        if (audio.isVolumeFixed) return UNSUPPORTED
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        if (command.level > 0) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (command.level.coerceIn(0.0, 1.0) * max).roundToInt(), 0)
                    }
                    is RemoteCommand.Mute -> {
                        if (audio.isVolumeFixed) return UNSUPPORTED
                        audio.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            if (command.muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0
                        )
                    }
                    is RemoteCommand.Subtitle -> {
                        val id = command.trackId
                        if (id == null) viewModel.disableSubtitles()
                        else viewModel.selectSubtitle(state.subtitles.firstOrNull { remoteSubtitleId(it) == id } ?: return UNSUPPORTED)
                    }
                    is RemoteCommand.Audio -> {
                        val option = audioTracks(player.currentTracks).firstOrNull { it.track.id == command.trackId } ?: return UNSUPPORTED
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .setOverrideForType(option.override)
                            .build()
                    }
                    RemoteCommand.Next -> (next ?: return UNSUPPORTED)()
                    RemoteCommand.Close, is RemoteCommand.PlayMedia -> return UNSUPPORTED
                }
                return OK
            }

            private fun seekTo(seconds: Double) {
                val end = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
                player.seekTo((seconds * 1000).toLong().coerceIn(0L, end))
            }
        }
        TvRemoteState.player.value = remote
        // The next episode's player may already have taken over.
        onDispose { TvRemoteState.player.compareAndSet(remote, null) }
    }
}

private const val MAX_TRACKS = 80
private val OK = RemoteCommandAck(ok = true)
private val UNSUPPORTED = RemoteCommandAck(ok = false, error = RemoteAckErrors.UNSUPPORTED)

internal fun remotePlayerState(hasError: Boolean, hasSource: Boolean, playbackState: Int, playWhenReady: Boolean): RemotePlayerState = when {
    hasError -> RemotePlayerState.ERROR
    !hasSource || playbackState == Player.STATE_IDLE -> RemotePlayerState.LOADING
    playbackState == Player.STATE_ENDED -> RemotePlayerState.ENDED
    !playWhenReady -> RemotePlayerState.PAUSED
    playbackState == Player.STATE_BUFFERING -> RemotePlayerState.BUFFERING
    else -> RemotePlayerState.PLAYING
}

/** Short and the same for as long as the player lists the subtitle; ids can hold whole URLs. */
internal fun remoteSubtitleId(subtitle: Subtitle): String =
    "s:" + Integer.toHexString("${subtitle.provider}|${subtitle.id}|${subtitle.url}".hashCode())

private class AudioOption(val track: RemoteTrack, val selected: Boolean, val override: TrackSelectionOverride)

private fun audioTracks(tracks: Tracks): List<AudioOption> = tracks.groups
    .filter { it.type == C.TRACK_TYPE_AUDIO }
    .flatMapIndexed { group, info ->
        (0 until info.length).filter { info.isTrackSupported(it) }.map { index ->
            val format = info.getTrackFormat(index)
            val language = format.language?.takeIf { it.isNotBlank() && it != "und" }
            val label = format.label?.takeIf { it.isNotBlank() }
                ?: language?.let { java.util.Locale.forLanguageTag(it).displayLanguage }
                ?: "${group + 1}"
            AudioOption(
                RemoteTrack("a:$group:$index", label.take(200), language?.take(60)),
                info.isTrackSelected(index),
                TrackSelectionOverride(info.mediaTrackGroup, index),
            )
        }
    }
    .take(MAX_TRACKS)
