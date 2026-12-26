package com.arflix.tv.ui.screens.player

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.arflix.tv.R
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.remote.RemoteCommand
import com.arflix.tv.data.remote.remoteMediaFor
import com.arflix.tv.data.remote.remoteStartSeconds
import com.arflix.tv.data.remote.toRemoteStream
import com.arflix.tv.data.repository.YouTubeCollection
import com.arflix.tv.ui.screens.remote.PlayOnHost
import com.arflix.tv.ui.screens.remote.PlayOnRequest
import com.arflix.tv.ui.screens.remote.rememberRemoteControlAvailable

/*
 * "Play on" a browser from the player: the stream playing here and its position go to ARVIO
 * in a browser on the self-hosted server, and local playback pauses. Kept out of
 * PlayerScreenContent, whose register count must stay low (see PlayerScreenArgs).
 */

/** Set from the cast button/chooser, read by [PlayerPlayOnHost] once the player exists. */
@Stable
internal class PlayerPlayOnState {
    /** The user asked to send the current stream to another device; the host builds the request. */
    var wanted by mutableStateOf(false)
    /** The device picked in the cast list; null shows the picker. */
    var targetDeviceId: String? = null
    var request by mutableStateOf<PlayOnRequest?>(null)

    fun ask(deviceId: String? = null) {
        targetDeviceId = deviceId
        wanted = true
    }
}

/** Films and episodes with a TMDB id, on phones and tablets connected to a self-hosted server. */
@Composable
internal fun rememberPlayerPlayOnAvailable(isLiveStream: Boolean, mediaId: Int): Boolean =
    rememberRemoteControlAvailable() && !isLiveStream && mediaId > 0

/**
 * Turns [PlayerPlayOnState.wanted] into a request built at that moment ([buildRequest] reads
 * the player's position), then shows the browser picker.
 */
@Composable
internal fun PlayerPlayOnHost(
    state: PlayerPlayOnState,
    buildRequest: () -> PlayOnRequest?,
    onOpenRemote: ((String) -> Unit)?,
) {
    val currentBuild by rememberUpdatedState(buildRequest)
    LaunchedEffect(state.wanted) {
        if (state.wanted) {
            state.wanted = false
            state.request = currentBuild()?.apply { targetDeviceId = state.targetDeviceId }
        }
    }
    PlayOnHost(
        request = state.request,
        onDismiss = { state.request = null },
        onOpenRemote = { deviceId -> onOpenRemote?.invoke(deviceId) },
    )
}

/**
 * The request for what is playing: the resolved stream ([PlayerUiState.selectedStreamUrl],
 * else the source's own URL) at [positionMs]. [onSent] pauses local playback. Null for a
 * YouTube clip, which has no TMDB title to open.
 */
internal fun playerPlayOnRequest(
    context: Context,
    uiState: PlayerUiState,
    mediaType: MediaType,
    mediaId: Int,
    imdbId: String?,
    tmdbSeason: Int?,
    tmdbEpisode: Int?,
    displaySeason: Int?,
    displayEpisode: Int?,
    positionMs: Long,
    onSent: () -> Unit,
): PlayOnRequest? {
    val stream = uiState.selectedStream
    if (stream?.addonId == YouTubeCollection.ADDON_ID) return null
    val isTv = mediaType == MediaType.TV
    val media = remoteMediaFor(
        mediaType = mediaType,
        tmdbId = mediaId,
        imdbId = imdbId,
        title = uiState.title,
        tmdbSeason = tmdbSeason,
        tmdbEpisode = tmdbEpisode,
        episodeTitle = uiState.episodeTitle,
        posterUrl = uiState.posterUrl,
        backdropUrl = uiState.backdropUrl,
    ) ?: return null
    val episodeLabel = if (isTv && displaySeason != null && displayEpisode != null) {
        context.getString(R.string.remote_episode_code, displaySeason, displayEpisode)
    } else {
        null
    }
    return PlayOnRequest(
        label = listOfNotNull(uiState.title.takeIf { it.isNotBlank() }, episodeLabel).joinToString(" · "),
        command = RemoteCommand.PlayMedia(
            media = media,
            stream = stream?.toRemoteStream(resolvedUrl = uiState.selectedStreamUrl),
            startPositionSeconds = remoteStartSeconds(positionMs),
        ),
        onSent = onSent,
    )
}
