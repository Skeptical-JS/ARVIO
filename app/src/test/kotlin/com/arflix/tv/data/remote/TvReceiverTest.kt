package com.arflix.tv.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvReceiverTest {
    @Test fun aProfileIsInUseOnlyWhileTheAppShowsOrPlays() {
        assertEquals("p1", tvProfileInUse("p1", inForeground = true, playerOpen = false))
        assertEquals("playing in the background", "p1", tvProfileInUse("p1", inForeground = false, playerOpen = true))
        assertNull("closed", tvProfileInUse("p1", inForeground = false, playerOpen = false))
        assertNull("on the profile picker", tvProfileInUse(null, inForeground = true, playerOpen = false))
    }

    @Test fun aTvNobodyUsesTakesAnyProfileAndABusyOneOnlyItsOwn() {
        assertNull(tvPlayRefusal("p1", profileInUse = null))
        assertNull(tvPlayRefusal("p1", profileInUse = "p1"))
        assertEquals(RemoteAckErrors.DIFFERENT_PROFILE, tvPlayRefusal("p2", profileInUse = "p1"))
        assertEquals(RemoteAckErrors.NO_PROFILE, tvPlayRefusal(null, profileInUse = null))
    }

    @Test fun theTvPlaysThePhonesSourceOnlyWhenItCanReachIt() {
        val stream = RemoteStream(
            url = "https://cdn.example/a.mkv", source = "A 1080p", addonId = "a", quality = "1080p",
            behaviorHints = RemoteStreamHints(filename = "a.mkv", requestHeaders = mapOf("Referer" to "https://x.example")),
            subtitles = listOf(RemoteSubtitle("https://cdn.example/a.srt", "en")),
        )
        val source = stream.toPlayableTvSource()!!
        assertEquals("https://cdn.example/a.mkv", source.url)
        assertEquals("https://x.example", source.behaviorHints!!.proxyHeaders!!.request!!["Referer"])
        assertEquals("en", source.subtitles.single().lang)
        for (url in listOf("magnet:?xt=urn:btih:abc", "http://127.0.0.1:8090/x", "http://localhost/x", "http://[::1]/x", "http://10.0.2.2/x", "nonsense")) {
            assertNull(url, stream.copy(url = url).toPlayableTvSource())
        }
    }

    @Test fun statusGoesOutOnChangesSeeksAndEveryFewSecondsOfPlay() {
        val playing = RemotePlayerStatus(RemotePlayerState.PLAYING, positionSeconds = 10.0, updatedAt = 1)
        fun later(position: Double) = playing.copy(positionSeconds = position, updatedAt = 2)
        assertFalse(TvReceiver.needsPost(playing, later(11.0), 1_000))
        assertTrue(TvReceiver.needsPost(playing, later(15.0), 5_000))
        assertTrue("a seek", TvReceiver.needsPost(playing, later(300.0), 1_000))
        assertTrue(TvReceiver.needsPost(playing, later(11.0).copy(state = RemotePlayerState.PAUSED), 1_000))
        val paused = playing.copy(state = RemotePlayerState.PAUSED)
        assertFalse(TvReceiver.needsPost(paused, paused.copy(updatedAt = 9), 60_000))
        assertTrue(TvReceiver.needsPost(playing, null, 0))
        assertFalse(TvReceiver.needsPost(null, null, 0))
    }
}
