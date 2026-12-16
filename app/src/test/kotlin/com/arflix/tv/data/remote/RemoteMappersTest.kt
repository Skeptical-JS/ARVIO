package com.arflix.tv.data.remote

import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.ProxyHeaders
import com.arflix.tv.data.model.StreamBehaviorHints
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.data.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteMappersTest {

    private fun source(
        url: String? = "https://addon.example/play/1",
        infoHash: String? = null,
        hints: StreamBehaviorHints? = null,
        subtitles: List<Subtitle> = emptyList(),
    ) = StreamSource(
        source = "Torrentio 1080p",
        addonName = "Torrentio",
        addonId = "com.stremio.torrentio",
        quality = "1080p",
        size = "",
        url = url,
        infoHash = infoHash,
        fileIdx = 1,
        behaviorHints = hints,
        subtitles = subtitles,
    )

    @Test fun mapsTheSourceAndDropsBlankFields() {
        val stream = source(
            hints = StreamBehaviorHints(
                notWebReady = true,
                bingeGroup = "torrentio|1080p",
                filename = "Film.2024.mkv",
                proxyHeaders = ProxyHeaders(request = mapOf("User-Agent" to "VLC")),
            )
        ).toRemoteStream()!!
        assertEquals("https://addon.example/play/1", stream.url)
        assertEquals("Torrentio 1080p", stream.source)
        assertEquals("Torrentio", stream.addonName)
        assertEquals("com.stremio.torrentio", stream.addonId)
        assertEquals("1080p", stream.quality)
        assertNull(stream.size)
        assertEquals(1, stream.fileIdx)
        assertEquals(
            RemoteStreamHints(
                notWebReady = true,
                filename = "Film.2024.mkv",
                bingeGroup = "torrentio|1080p",
                requestHeaders = mapOf("User-Agent" to "VLC"),
            ),
            stream.behaviorHints
        )
    }

    @Test fun emptyHintsAreLeftOut() {
        val stream = source(hints = StreamBehaviorHints(notWebReady = false, proxyHeaders = ProxyHeaders(request = emptyMap())))
            .toRemoteStream()!!
        assertNull(stream.behaviorHints)
    }

    @Test fun valuesTheServerWouldRefuseAreDroppedOrClamped() {
        val stream = source(
            hints = StreamBehaviorHints(
                proxyHeaders = ProxyHeaders(request = mapOf("Bad Header" to "x", "Referer" to "https://a.example/")),
            )
        ).copy(fileIdx = -1, source = "s".repeat(5000)).toRemoteStream()!!
        assertEquals(mapOf("Referer" to "https://a.example/"), stream.behaviorHints!!.requestHeaders)
        assertNull(stream.fileIdx)
        assertEquals(4000, stream.source!!.length)
        assertNull(source(url = "https://a.example/" + "x".repeat(9000)).toRemoteStream())
        assertNull(remoteMediaFor(MediaType.MOVIE, 550, imdbId = "tt1234567890123")!!.imdbId)
    }

    @Test fun theResolvedUrlWins() {
        val stream = source().toRemoteStream(resolvedUrl = "https://cdn.debrid.example/abc.mkv")!!
        assertEquals("https://cdn.debrid.example/abc.mkv", stream.url)
        assertEquals("https://addon.example/play/1", source().toRemoteStream(resolvedUrl = " ")!!.url)
    }

    @Test fun aTorrentWithoutUrlBecomesAMagnet() {
        val stream = source(url = null, infoHash = "ABCDEF0123456789ABCDEF0123456789ABCDEF01").toRemoteStream()!!
        assertEquals("magnet:?xt=urn:btih:ABCDEF0123456789ABCDEF0123456789ABCDEF01", stream.url)
        assertEquals("ABCDEF0123456789ABCDEF0123456789ABCDEF01", stream.infoHash)
        assertNull(source(url = null).toRemoteStream())
    }

    @Test fun onlyAddonSubtitlesAWebPageCanFetchAreSent() {
        val stream = source(
            subtitles = listOf(
                Subtitle(id = "1", url = "https://subs.example/en.srt", lang = "eng", label = "English"),
                Subtitle(id = "2", url = "", lang = "deu", label = "Embedded", isEmbedded = true),
                Subtitle(id = "3", url = "file:///data/sub.srt", lang = "fra", label = "Local"),
                Subtitle(id = "4", url = "http://subs.example/es.vtt", lang = "spa", label = ""),
            )
        ).toRemoteStream()!!
        assertEquals(
            listOf(
                RemoteSubtitle("https://subs.example/en.srt", "eng", "English"),
                RemoteSubtitle("http://subs.example/es.vtt", "spa", null),
            ),
            stream.subtitles
        )
    }

    @Test fun subtitlesAreCapped() {
        val many = (1..100).map { Subtitle(id = "$it", url = "https://s.example/$it.vtt", lang = "eng", label = "#$it") }
        assertEquals(REMOTE_MAX_SUBTITLES, source(subtitles = many).toRemoteStream()!!.subtitles.size)
    }

    @Test fun placeholderRowsCannotBePlayedOn() {
        assertTrue(isRemotePlayableSource(source()))
        assertTrue(isRemotePlayableSource(source(url = "magnet:?xt=urn:btih:abc")))
        assertTrue(isRemotePlayableSource(source(url = null, infoHash = "abc")))
        assertFalse(isRemotePlayableSource(source(url = "arvio-telegram-search://row")))
        assertFalse(isRemotePlayableSource(source(url = "arvio-youtube-search://row")))
        assertFalse(isRemotePlayableSource(source(url = "arvio-addon-notice://0")))
        assertFalse(isRemotePlayableSource(source(url = "arvio-youtube://dQw4w9WgXcQ")))
        assertFalse(isRemotePlayableSource(source(url = null)))
    }

    @Test fun mediaForAnEpisodeUsesTmdbNumbering() {
        val media = remoteMediaFor(
            mediaType = MediaType.TV, tmdbId = 37854, imdbId = "tt0388629", title = "One Piece",
            tmdbSeason = 21, tmdbEpisode = 1000, episodeTitle = "Overwhelming Strength",
            posterUrl = "https://image.tmdb.org/p.jpg", backdropUrl = "/relative.jpg",
        )!!
        assertEquals(RemoteMediaType.TV, media.mediaType)
        assertEquals(21, media.season)
        assertEquals(1000, media.episode)
        assertEquals("Overwhelming Strength", media.episodeTitle)
        assertEquals("https://image.tmdb.org/p.jpg", media.posterUrl)
        assertNull(media.backdropUrl)
    }

    @Test fun mediaPassesTheServersChecks() {
        // A film never carries a season or episode.
        val movie = remoteMediaFor(MediaType.MOVIE, 550, imdbId = "tt0137523", tmdbSeason = 1, tmdbEpisode = 2, episodeTitle = "x")!!
        assertNull(movie.season)
        assertNull(movie.episode)
        assertNull(movie.episodeTitle)
        assertEquals("tt0137523", movie.imdbId)
        // Only tt\d+ is an IMDb id.
        assertNull(remoteMediaFor(MediaType.MOVIE, 550, imdbId = "kitsu:1")!!.imdbId)
        assertNull(remoteMediaFor(MediaType.MOVIE, 550, imdbId = "tt")!!.imdbId)
        assertNull(remoteMediaFor(MediaType.MOVIE, 550, imdbId = "tt12ab")!!.imdbId)
        // An episode needs both numbers, or neither is sent.
        val half = remoteMediaFor(MediaType.TV, 1399, tmdbSeason = 1, tmdbEpisode = null)!!
        assertNull(half.season)
        assertNull(half.episode)
        // Addon-native items have no TMDB id.
        assertNull(remoteMediaFor(MediaType.MOVIE, -42))
        assertNull(remoteMediaFor(MediaType.MOVIE, 0))
    }

    @Test fun startPositionIsWholeSecondsAndOmittedAtTheStart() {
        assertNull(remoteStartSeconds(null))
        assertNull(remoteStartSeconds(0L))
        assertNull(remoteStartSeconds(999L))
        assertEquals(61.0, remoteStartSeconds(61_900L)!!, 0.0)
    }
}
