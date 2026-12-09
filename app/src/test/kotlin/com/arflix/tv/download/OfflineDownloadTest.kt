package com.arflix.tv.download

import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.StreamSource
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfflineDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val client = OkHttpClient()
    private val bigDisk: (File) -> Long = { Long.MAX_VALUE }

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun stream(url: String? = "https://debrid.example/file.mkv", infoHash: String? = null) =
        StreamSource(source = "1080p", addonName = "Addon", quality = "1080p", size = "", url = url, infoHash = infoHash)

    private fun bytes(n: Int) = ByteArray(n) { (it % 251).toByte() }

    @Test fun idsAreStablePerTitleEpisodeAndProfile() {
        assertEquals("p1:movie:550", offlineDownloadId("p1", MediaType.MOVIE, 550, null, null))
        assertEquals("p1:tv:1399:s1e2", offlineDownloadId("p1", MediaType.TV, 1399, 1, 2))
        // A movie never gets an episode suffix, even if one is passed by mistake.
        assertEquals("p2:movie:550", offlineDownloadId("p2", MediaType.MOVIE, 550, 1, 2))
    }

    @Test fun fileNamesAreSafeOnEveryFileSystem() {
        val download = OfflineDownload(
            id = "p:tv:1", profileId = "p", mediaType = MediaType.TV, mediaId = 1,
            title = "Amélie: Part 2/3 <Director's Cut>", displaySeason = 1, displayEpisode = 4, stream = stream(),
        )
        val name = offlineFileBaseName(download)
        assertTrue(name, name.matches(Regex("[A-Za-z0-9 ._\\-\\[\\]]+")))
        assertTrue(name, name.startsWith("Amelie Part 2 3 Director s Cut S1E4"))
    }

    @Test fun extensionPrefersFilenameThenUrlThenContentType() {
        assertEquals("mp4", offlineFileExtension("Movie.2020.mp4", "https://x/y.mkv", null))
        assertEquals("mkv", offlineFileExtension(null, "https://x/dl/Movie.MKV?token=1", null))
        assertEquals("webm", offlineFileExtension(null, "https://x/stream", "video/webm; charset=x"))
        assertEquals("mkv", offlineFileExtension(null, "https://x/stream", "application/octet-stream"))
    }

    @Test fun playlistsMagnetsAndDisplayRowsAreNotDownloadable() {
        assertTrue(isDownloadableSource(stream()))
        assertTrue(isDownloadableSource(stream(url = null, infoHash = "abc")))
        assertFalse(isDownloadableSource(stream(url = "https://x/master.m3u8")))
        assertFalse(isDownloadableSource(stream(url = "magnet:?xt=urn:btih:abc")))
        assertFalse(isDownloadableSource(stream(url = null)))
    }

    @Test fun downloadsWholeFileAndRenamesItWhenComplete() = runBlocking {
        val body = bytes(300_000)
        server.enqueue(MockResponse().setHeader("Content-Type", "video/x-matroska").setBody(Buffer().write(body)))
        val target = File(temp.root, "film.mkv").absolutePath
        var startedTotal = -1L
        val outcome = OfflineFileDownloader(client, bigDisk).download(
            url = server.url("/film.mkv").toString(), headers = mapOf("X-Test" to "1"),
            existingPath = null, newPath = { target },
            onStart = { _, total -> startedTotal = total }, onProgress = {},
        )
        assertEquals(DownloadOutcome.Completed(target, body.size.toLong()), outcome)
        assertEquals(body.size.toLong(), startedTotal)
        assertTrue(File(target).readBytes().contentEquals(body))
        assertFalse(OfflineDownloadStore.partFile(target).exists())
        val request = server.takeRequest()
        assertEquals("1", request.getHeader("X-Test"))
        assertEquals(null, request.getHeader("Range"))
    }

    @Test fun resumesPartialFileWithRangeRequest() = runBlocking {
        val body = bytes(200_000)
        val target = File(temp.root, "ep.mkv").absolutePath
        OfflineDownloadStore.partFile(target).writeBytes(body.copyOfRange(0, 50_000))
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 50000-199999/200000")
                .setBody(Buffer().write(body.copyOfRange(50_000, body.size)))
        )
        val outcome = OfflineFileDownloader(client, bigDisk).download(
            url = server.url("/ep.mkv").toString(), headers = emptyMap(),
            existingPath = target, newPath = { error("path already chosen") },
            onStart = { _, total -> assertEquals(200_000L, total) }, onProgress = {},
        )
        assertEquals(DownloadOutcome.Completed(target, 200_000L), outcome)
        assertTrue(File(target).readBytes().contentEquals(body))
        assertEquals("bytes=50000-", server.takeRequest().getHeader("Range"))
    }

    @Test fun serverIgnoringRangeRestartsFromTheBeginning() = runBlocking {
        val body = bytes(80_000)
        val target = File(temp.root, "x.mkv").absolutePath
        OfflineDownloadStore.partFile(target).writeBytes(ByteArray(10_000) { 7 })
        server.enqueue(MockResponse().setBody(Buffer().write(body)))
        val outcome = OfflineFileDownloader(client, bigDisk).download(
            url = server.url("/x").toString(), headers = emptyMap(),
            existingPath = target, newPath = { target }, onStart = { _, _ -> }, onProgress = {},
        )
        assertEquals(DownloadOutcome.Completed(target, 80_000L), outcome)
        assertTrue(File(target).readBytes().contentEquals(body))
    }

    @Test fun expiredLinkAsksForAFreshOne() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(403))
        val outcome = OfflineFileDownloader(client, bigDisk).download(
            url = server.url("/gone").toString(), headers = emptyMap(),
            existingPath = null, newPath = { File(temp.root, "g.mkv").absolutePath },
            onStart = { _, _ -> }, onProgress = {},
        )
        assertEquals(DownloadOutcome.LinkExpired(403), outcome)
    }

    @Test fun playlistBodyIsRejected() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream").setBody("#EXTM3U\n#EXT-X-VERSION:3\n"))
        val target = File(temp.root, "p.mkv").absolutePath
        val outcome = OfflineFileDownloader(client, bigDisk).download(
            url = server.url("/p").toString(), headers = emptyMap(),
            existingPath = null, newPath = { target }, onStart = { _, _ -> }, onProgress = {},
        )
        assertTrue(outcome is DownloadOutcome.Unsupported)
        assertFalse(File(target).exists())
        assertFalse(OfflineDownloadStore.partFile(target).exists())
    }

    @Test fun notEnoughSpaceStopsBeforeDownloading() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(bytes(1_000))))
        val outcome = OfflineFileDownloader(client, freeBytes = { 0L }).download(
            url = server.url("/f").toString(), headers = emptyMap(),
            existingPath = null, newPath = { File(temp.root, "f.mkv").absolutePath },
            onStart = { _, _ -> }, onProgress = {},
        )
        assertEquals(DownloadOutcome.DiskFull, outcome)
    }

    @Test fun contentRangeTotalParsing() {
        assertEquals(1000L, OfflineFileDownloader.contentRangeTotal("bytes 100-999/1000"))
        assertEquals(1000L, OfflineFileDownloader.contentRangeTotal("bytes */1000"))
        assertEquals(null, OfflineFileDownloader.contentRangeTotal("bytes 0-99/*"))
        assertEquals(null, OfflineFileDownloader.contentRangeTotal(null))
    }

    @Test fun interruptedDownloadsGoBackInTheQueueAfterARestart() {
        val running = OfflineDownload(
            id = "a", profileId = "p", mediaType = MediaType.MOVIE, mediaId = 1, title = "A",
            stream = stream(), status = OfflineDownload.STATUS_DOWNLOADING,
        )
        val done = running.copy(id = "b", status = OfflineDownload.STATUS_DONE)
        assertEquals(
            listOf(OfflineDownload.STATUS_QUEUED, OfflineDownload.STATUS_DONE),
            listOf(running, done).afterRestart().map { it.status }
        )
    }
}
