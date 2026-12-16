package com.arflix.tv.ui.screens.details

import android.content.Context
import com.arflix.tv.R
import com.arflix.tv.data.model.Episode
import com.arflix.tv.data.model.EpisodeIdentity
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.data.remote.RemoteCommand
import com.arflix.tv.data.remote.remoteMediaFor
import com.arflix.tv.data.remote.remoteStartSeconds
import com.arflix.tv.data.remote.toRemoteStream
import com.arflix.tv.data.repository.YouTubeCollection
import com.arflix.tv.ui.screens.remote.PlayOnRequest

/*
 * "Play on…" from a title's page: the same film or episode, and resume point, the Play
 * button would use, or one exact source from the source list.
 */

/** Whether this page's title can be sent to a browser at all (a TMDB film or show). */
internal fun canPlayOnRemote(state: DetailsUiState, mediaId: Int): Boolean =
    mediaId > 0 && state.item != null && !state.isYouTubeVideo &&
        YouTubeCollection.videoIdFromMetaId(state.imdbId) == null

/**
 * The title-level request: what the Play button would play. Mirrors the Play button's
 * episode and resume choice in DetailsScreen (onButtonClickRemembered, index 0).
 */
internal fun detailsTitlePlayOnRequest(
    context: Context,
    state: DetailsUiState,
    mediaType: MediaType,
    mediaId: Int,
    selectedEp: Episode?,
    currentEpisodeIndex: Int,
): PlayOnRequest? {
    if (!canPlayOnRemote(state, mediaId)) return null
    val item = state.item ?: return null
    if (mediaType != MediaType.TV) {
        val media = remoteMediaFor(
            mediaType = mediaType, tmdbId = mediaId, imdbId = state.imdbId, title = item.title,
            posterUrl = item.image, backdropUrl = item.backdrop,
        ) ?: return null
        return PlayOnRequest(
            label = item.title,
            command = RemoteCommand.PlayMedia(media = media, startPositionSeconds = remoteStartSeconds(state.playPositionMs)),
        )
    }

    val fallbackEp = state.episodes.getOrNull(currentEpisodeIndex)
    val season = selectedEp?.seasonNumber ?: state.playSeason ?: fallbackEp?.seasonNumber ?: 1
    val episode = selectedEp?.episodeNumber ?: state.playEpisode ?: fallbackEp?.episodeNumber ?: 1
    val playTarget = selectedEp == null && state.playSeason != null
    val tmdbSeason = selectedEp?.tmdbSeasonNumber
        ?: (if (playTarget) state.playTmdbSeason ?: season else null)
        ?: fallbackEp?.tmdbSeasonNumber
        ?: season
    val tmdbEpisode = selectedEp?.tmdbEpisodeNumber
        ?: (if (playTarget) state.playTmdbEpisode ?: episode else null)
        ?: fallbackEp?.tmdbEpisodeNumber
        ?: episode
    val startPositionMs = when {
        selectedEp != null -> state.episodePlaybackProgress[selectedEp.identity]?.positionMs
        season == state.playSeason && episode == state.playEpisode -> state.playPositionMs
        else -> null
    }
    val episodeItem = selectedEp
        ?: state.episodes.firstOrNull { it.seasonNumber == season && it.episodeNumber == episode }
    val media = remoteMediaFor(
        mediaType = mediaType, tmdbId = mediaId, imdbId = state.imdbId, title = item.title,
        tmdbSeason = tmdbSeason, tmdbEpisode = tmdbEpisode, episodeTitle = episodeItem?.name,
        posterUrl = item.image, backdropUrl = item.backdrop,
    ) ?: return null
    return PlayOnRequest(
        label = "${item.title} · ${context.getString(R.string.remote_episode_code, season, episode)}",
        command = RemoteCommand.PlayMedia(media = media, startPositionSeconds = remoteStartSeconds(startPositionMs)),
    )
}

/**
 * One source from the source list, for the episode the list was loaded for ([identity]).
 * Mirrors the resume choice of the source list's onSelect in DetailsScreen.
 */
internal fun detailsSourcePlayOnRequest(
    context: Context,
    state: DetailsUiState,
    mediaType: MediaType,
    mediaId: Int,
    identity: EpisodeIdentity?,
    stream: StreamSource,
): PlayOnRequest? {
    if (!canPlayOnRemote(state, mediaId)) return null
    val item = state.item ?: return null
    val isTv = mediaType == MediaType.TV
    val startPositionMs = if (!isTv) {
        state.playPositionMs
    } else {
        identity?.let { state.episodePlaybackProgress[it]?.positionMs }
            ?: if (
                identity?.displaySeason == state.playSeason &&
                identity?.displayEpisode == state.playEpisode
            ) state.playPositionMs else null
    }
    val episodeItem = identity?.let { id -> state.episodes.firstOrNull { it.identity == id } }
    val media = remoteMediaFor(
        mediaType = mediaType, tmdbId = mediaId, imdbId = state.imdbId, title = item.title,
        tmdbSeason = identity?.tmdbSeason, tmdbEpisode = identity?.tmdbEpisode,
        episodeTitle = episodeItem?.name,
        posterUrl = item.image, backdropUrl = item.backdrop,
    ) ?: return null
    val episodeLabel = identity?.takeIf { isTv }?.let {
        context.getString(R.string.remote_episode_code, it.displaySeason, it.displayEpisode)
    }
    val sourceLabel = listOf(stream.quality, stream.addonName).filter { it.isNotBlank() }.joinToString(" · ")
    return PlayOnRequest(
        label = listOfNotNull(item.title, episodeLabel, sourceLabel.takeIf { it.isNotEmpty() }).joinToString(" · "),
        command = RemoteCommand.PlayMedia(
            media = media,
            stream = stream.toRemoteStream(),
            startPositionSeconds = remoteStartSeconds(startPositionMs),
        ),
    )
}
