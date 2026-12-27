package com.arflix.tv.download

import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.StreamSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineDownloadGroupsTest {
    private fun download(id: String, media: Int, type: MediaType, season: Int? = null, episode: Int? = null, total: Long = 0, arrived: Long = 0) =
        OfflineDownload(id = id, profileId = "p", mediaType = type, mediaId = media, title = "Title $media",
            episodeTitle = episode?.let { "Part $it" }, displaySeason = season, displayEpisode = episode,
            stream = StreamSource("source", "addon", quality = "1080p", size = ""), totalBytes = total, downloadedBytes = arrived)

    @Test fun episodesOfASeriesComeTogetherInWatchingOrder() {
        val groups = groupOfflineDownloads(listOf(
            download("s2e1", 1, MediaType.TV, 2, 1), download("film", 2, MediaType.MOVIE),
            download("s1e10", 1, MediaType.TV, 1, 10), download("s1e2", 1, MediaType.TV, 1, 2)))
        assertEquals(listOf("TV_1", "MOVIE_2"), groups.map { it.key })
        assertEquals(listOf("s1e2", "s1e10", "s2e1"), groups.first().downloads.map { it.id })
    }

    @Test fun aFilmAndASeriesWithTheSameNumberStayApart() {
        assertEquals(2, groupOfflineDownloads(listOf(download("a", 7, MediaType.TV, 1, 1), download("b", 7, MediaType.MOVIE))).size)
    }

    @Test fun sizeFallsBackToWhatArrivedWhenTheTotalIsUnknown() {
        val group = groupOfflineDownloads(listOf(
            download("a", 1, MediaType.TV, 1, 1, total = 10, arrived = 10), download("b", 1, MediaType.TV, 1, 2, arrived = 5))).single()
        assertEquals(15L, group.bytes)
    }

    @Test fun searchLooksAtTheTitleAndTheEpisode() {
        val episode = download("a", 1, MediaType.TV, 1, 3)
        assertTrue(episode.matches("title 1"))
        assertTrue(episode.matches("PART 3"))
        assertTrue(episode.matches(""))
        assertFalse(episode.matches("other"))
    }
}
