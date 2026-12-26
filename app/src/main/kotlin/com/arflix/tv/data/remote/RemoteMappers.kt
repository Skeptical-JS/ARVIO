package com.arflix.tv.data.remote

import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.ProxyHeaders
import com.arflix.tv.data.model.StreamBehaviorHints
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.data.model.Subtitle

/** Most subtitles sent with one stream: the server takes at most 64 KiB per request. */
internal const val REMOTE_MAX_SUBTITLES = 40

/**
 * Whether a source row can be offered for "Play on": it has something a receiver could
 * open (an http(s) or magnet link, or an info hash). Placeholder rows of the source list
 * (Telegram/YouTube search, addon notices, YouTube collection markers) can't.
 */
fun isRemotePlayableSource(stream: StreamSource): Boolean {
    val url = stream.url?.trim().orEmpty()
    return url.startsWith("http://", ignoreCase = true) ||
        url.startsWith("https://", ignoreCase = true) ||
        url.startsWith("magnet:", ignoreCase = true) ||
        (url.isEmpty() && !stream.infoHash.isNullOrBlank())
}

/**
 * The phone's source as the receiver sees it. [resolvedUrl] is the URL the phone's player
 * actually opened (a debrid link resolved from the addon's URL), when there is one.
 * Null when there is nothing to open: the receiver then picks a source itself.
 *
 * The browser decides whether it can play it (http(s), no required headers, not a
 * loopback host); this only carries the facts across.
 */
fun StreamSource.toRemoteStream(resolvedUrl: String? = null): RemoteStream? {
    val hash = infoHash?.trim()?.takeIf { it.isNotEmpty() }
    val url = resolvedUrl?.trim()?.takeIf { it.isNotEmpty() }
        ?: url?.trim()?.takeIf { it.isNotEmpty() }
        ?: hash?.let { "magnet:?xt=urn:btih:$it" }
        ?: return null
    // The server refuses the whole command when one field breaks its limits
    // (web/lib/server/remote/validate.ts): clamp what can be clamped, drop the rest.
    if (url.length > MAX_URL_LENGTH) return null
    val hints = behaviorHints?.let { h ->
        RemoteStreamHints(
            notWebReady = h.notWebReady.takeIf { it },
            filename = h.filename?.takeIf { it.isNotBlank() }?.take(1000),
            bingeGroup = h.bingeGroup?.takeIf { it.isNotBlank() }?.take(1000),
            requestHeaders = h.proxyHeaders?.request
                ?.filter { (name, value) -> HEADER_NAME.matches(name) && value.length <= MAX_URL_LENGTH }
                ?.entries?.take(50)?.associate { it.key to it.value }
                ?.takeIf { it.isNotEmpty() },
        ).takeIf { it != RemoteStreamHints() }
    }
    val remoteSubtitles = subtitles.asSequence()
        .filter { !it.isEmbedded }
        .filter { it.url.isHttpUrl() && it.url.length <= MAX_URL_LENGTH }
        .map {
            RemoteSubtitle(
                url = it.url,
                lang = it.lang.take(64),
                label = it.label.takeIf { label -> label.isNotBlank() }?.take(MAX_TITLE_LENGTH),
            )
        }
        .take(REMOTE_MAX_SUBTITLES)
        .toList()
    return RemoteStream(
        url = url,
        source = source.takeIf { it.isNotBlank() }?.take(4000),
        addonId = addonId.takeIf { it.isNotBlank() }?.take(500),
        addonName = addonName.takeIf { it.isNotBlank() }?.take(MAX_TITLE_LENGTH),
        quality = quality.takeIf { it.isNotBlank() }?.take(MAX_TITLE_LENGTH),
        size = size.takeIf { it.isNotBlank() }?.take(100),
        infoHash = hash?.takeIf { it.length <= 128 },
        fileIdx = fileIdx?.takeIf { it in 0..1_000_000 },
        behaviorHints = hints,
        subtitles = remoteSubtitles,
    )
}

/** What the source says about its formats, for StreamDeviceFit. */
internal fun RemoteStream.formatText(): String =
    listOfNotNull(quality, source, behaviorHints?.filename).joinToString(" ")

/**
 * The phone's source for this TV's player, or null when only the phone could open it (a magnet
 * link, or an address that means the phone itself): the TV then picks a source by its own addons.
 */
internal fun RemoteStream.toPlayableTvSource(): StreamSource? {
    if (!url.isHttpUrl()) return null
    val host = runCatching { java.net.URI(url).host }.getOrNull()?.lowercase()?.trim('[', ']')
        // Addon links can hold characters URI refuses; read the host by hand then.
        ?: url.substringAfter("://").substringBefore('/').substringAfterLast('@').substringBefore(':').lowercase()
    if (host.isBlank() || host == "localhost" || host.endsWith(".localhost") || host.startsWith("127.") ||
        host == "0.0.0.0" || host == "10.0.2.2" || host == "::1") return null
    return StreamSource(
        source = source ?: behaviorHints?.filename ?: addonName.orEmpty(),
        addonName = addonName.orEmpty(),
        addonId = addonId.orEmpty(),
        quality = quality.orEmpty(),
        size = size.orEmpty(),
        url = url,
        infoHash = infoHash,
        fileIdx = fileIdx,
        behaviorHints = behaviorHints?.let { hints ->
            StreamBehaviorHints(
                notWebReady = hints.notWebReady == true,
                bingeGroup = hints.bingeGroup,
                filename = hints.filename,
                proxyHeaders = hints.requestHeaders?.let { ProxyHeaders(request = it) },
            )
        },
        subtitles = subtitles.map { Subtitle(id = it.url, url = it.url, lang = it.lang, label = it.label ?: it.lang) },
    )
}

/**
 * The title to open on the receiver. [tmdbSeason]/[tmdbEpisode] are TMDB numbering (an
 * EpisodeIdentity's tmdbSeason/tmdbEpisode), used only for TV. Null when [tmdbId] is not a
 * TMDB id (addon-native items have negative ids).
 */
fun remoteMediaFor(
    mediaType: MediaType,
    tmdbId: Int,
    imdbId: String? = null,
    title: String? = null,
    tmdbSeason: Int? = null,
    tmdbEpisode: Int? = null,
    episodeTitle: String? = null,
    posterUrl: String? = null,
    backdropUrl: String? = null,
): RemoteMedia? {
    if (tmdbId <= 0 || tmdbId > 2_000_000_000) return null
    val isTv = mediaType == MediaType.TV
    // The server refuses an episode with only one of season/episode, and a film with either:
    // send both or neither.
    val season = tmdbSeason?.takeIf { isTv && it in 0..10_000 }
    val episode = tmdbEpisode?.takeIf { isTv && it in 1..100_000 }
    val hasEpisode = season != null && episode != null
    return RemoteMedia(
        tmdbId = tmdbId,
        mediaType = if (isTv) RemoteMediaType.TV else RemoteMediaType.MOVIE,
        // Only a real IMDb id (tt\d+) passes the server's check; other meta ids (kitsu:, ytv:) are dropped.
        imdbId = imdbId?.trim()?.takeIf { IMDB_ID.matches(it) },
        title = title?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_TITLE_LENGTH),
        season = season.takeIf { hasEpisode },
        episode = episode.takeIf { hasEpisode },
        episodeTitle = episodeTitle?.trim()?.takeIf { isTv && it.isNotEmpty() }?.take(MAX_TITLE_LENGTH),
        posterUrl = posterUrl?.takeIf { it.isHttpUrl() && it.length <= MAX_URL_LENGTH },
        backdropUrl = backdropUrl?.takeIf { it.isHttpUrl() && it.length <= MAX_URL_LENGTH },
    )
}

/** playMedia's startPositionSeconds: whole seconds, left out for the very start. */
fun remoteStartSeconds(positionMs: Long?): Double? =
    positionMs?.takeIf { it >= 1_000L }?.let { (it / 1_000L).toDouble() }

// The server's limits (web/lib/server/remote/validate.ts).
private val IMDB_ID = Regex("^tt\\d{1,12}$")
private val HEADER_NAME = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]{1,200}$")
private const val MAX_URL_LENGTH = 8192
private const val MAX_TITLE_LENGTH = 300

private fun String.isHttpUrl(): Boolean =
    startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)
