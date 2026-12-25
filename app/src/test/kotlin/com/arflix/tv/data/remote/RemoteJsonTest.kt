package com.arflix.tv.data.remote

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** The JSON shapes of web/lib/remote/protocol.ts, both ways. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class RemoteJsonTest {

    private val media = RemoteMedia(
        tmdbId = 95396,
        mediaType = RemoteMediaType.TV,
        imdbId = "tt11280740",
        title = "Severance",
        season = 2,
        episode = 3,
        episodeTitle = "Who Is Alive?",
        posterUrl = "https://image.tmdb.org/t/p/w500/poster.jpg",
        backdropUrl = "https://image.tmdb.org/t/p/original/backdrop.jpg",
    )

    private val stream = RemoteStream(
        url = "https://debrid.example/file.mkv",
        source = "Torrentio",
        addonId = "com.stremio.torrentio",
        addonName = "Torrentio",
        quality = "1080p",
        size = "4.2 GB",
        infoHash = "abcdef0123456789abcdef0123456789abcdef01",
        fileIdx = 2,
        behaviorHints = RemoteStreamHints(
            notWebReady = true,
            filename = "Severance.S02E03.mkv",
            bingeGroup = "torrentio|1080p",
            requestHeaders = mapOf("Referer" to "https://example.org/"),
        ),
        subtitles = listOf(RemoteSubtitle("https://subs.example/en.vtt", "eng", "English")),
    )

    @Test fun everyCommandRoundTrips() {
        val commands = listOf(
            RemoteCommand.Play,
            RemoteCommand.Pause,
            RemoteCommand.Toggle,
            RemoteCommand.Seek(754.5),
            RemoteCommand.SeekBy(-10.0),
            RemoteCommand.Volume(0.35),
            RemoteCommand.Mute(true),
            RemoteCommand.Subtitle("sub-2"),
            RemoteCommand.Subtitle(null),
            RemoteCommand.Audio("audio-1"),
            RemoteCommand.Next,
            RemoteCommand.Close,
            RemoteCommand.PlayMedia(media, stream, 1312.0, "profile-1"),
            RemoteCommand.PlayMedia(media.copy(mediaType = RemoteMediaType.MOVIE, season = null, episode = null)),
        )
        commands.forEach { command ->
            val json = JSONObject(RemoteJson.command(command).toString())
            assertEquals(command.type, json.getString("type"))
            assertEquals(command, RemoteJson.parseCommand(json))
        }
    }

    @Test fun commandShapesMatchTheProtocol() {
        assertEquals("""{"type":"play"}""", RemoteJson.command(RemoteCommand.Play).toString())
        // Whole numbers are sent as integers.
        assertEquals("""{"type":"seek","positionSeconds":12}""", RemoteJson.command(RemoteCommand.Seek(12.0)).toString())
        assertEquals("""{"type":"seekBy","deltaSeconds":-10}""", RemoteJson.command(RemoteCommand.SeekBy(-10.0)).toString())
        assertEquals("""{"type":"volume","level":0.5}""", RemoteJson.command(RemoteCommand.Volume(0.5)).toString())
        // Subtitles off is an explicit null track, never a missing field.
        val off = RemoteJson.command(RemoteCommand.Subtitle(null))
        assertTrue(off.has("trackId"))
        assertTrue(off.isNull("trackId"))

        val playMedia = RemoteJson.command(RemoteCommand.PlayMedia(media, stream, 90.0, "p1"))
        val mediaJson = playMedia.getJSONObject("media")
        assertEquals(95396, mediaJson.getInt("tmdbId"))
        assertEquals("tv", mediaJson.getString("mediaType"))
        assertEquals(2, mediaJson.getInt("season"))
        assertEquals(3, mediaJson.getInt("episode"))
        val streamJson = playMedia.getJSONObject("stream")
        assertEquals(
            "https://example.org/",
            streamJson.getJSONObject("behaviorHints").getJSONObject("proxyHeaders")
                .getJSONObject("request").getString("Referer")
        )
        assertEquals("eng", streamJson.getJSONArray("subtitles").getJSONObject(0).getString("lang"))
        assertEquals(90L, playMedia.getLong("startPositionSeconds"))
        assertFalse(playMedia.toString().contains("90.0"))
        assertEquals("p1", playMedia.getString("profileId"))
    }

    @Test fun optionalFieldsAreLeftOut() {
        val minimal = RemoteJson.command(
            RemoteCommand.PlayMedia(RemoteMedia(tmdbId = 1, mediaType = RemoteMediaType.MOVIE))
        )
        assertEquals("""{"type":"playMedia","media":{"tmdbId":1,"mediaType":"movie"}}""", minimal.toString())
        val bareStream = RemoteJson.stream(RemoteStream(url = "https://a.example/v.mp4"))
        assertEquals(1, bareStream.length())
        assertEquals("https://a.example/v.mp4", bareStream.getString("url"))
    }

    @Test fun commandRequestCarriesTheSender() {
        val body = RemoteJson.commandRequest("browser-123", RemoteCommand.Pause, "phone-12345678", "Pixel 8")
        assertEquals("browser-123", body.getString("deviceId"))
        assertEquals("pause", body.getJSONObject("command").getString("type"))
        assertEquals("phone-12345678", body.getJSONObject("from").getString("deviceId"))
        assertEquals("Pixel 8", body.getJSONObject("from").getString("name"))
        assertFalse(RemoteJson.commandRequest("b", RemoteCommand.Play, null, null).has("from"))
    }

    @Test fun parsesTheDeviceList() {
        val body = """
            {"devices":[
              {"deviceId":"web-abcdefgh","name":"Firefox on Linux","kind":"web","platform":"Linux",
               "online":true,"lastSeenAt":1765900000000,
               "status":{"state":"playing","media":{"tmdbId":95396,"mediaType":"tv","title":"Severance","season":2,"episode":3},
                 "positionSeconds":61.5,"durationSeconds":3200,"volume":0.8,"muted":false,
                 "subtitleTracks":[{"id":"s1","label":"English","lang":"en"}],"activeSubtitleId":null,
                 "audioTracks":[{"id":"a1","label":"English 5.1"}],"activeAudioId":"a1",
                 "canNext":true,"playBlocked":false,"streamLabel":"1080p · Torrentio","profileName":"Alex",
                 "updatedAt":1765900000123}},
              {"deviceId":"web-ijklmnop","name":"Chrome on Windows","kind":"web","online":false,
               "lastSeenAt":1765899000000,"profileId":null,"status":null},
              {"name":"no id, dropped"}
            ]}
        """.trimIndent()
        val devices = RemoteJson.parseDevices(RemoteJson.objectOrNull(body))!!
        assertEquals(2, devices.size)
        val first = devices[0]
        assertEquals("Firefox on Linux", first.name)
        assertTrue(first.online)
        val status = first.status!!
        assertEquals(RemotePlayerState.PLAYING, status.state)
        assertEquals(61.5, status.positionSeconds!!, 0.0)
        assertEquals(3200.0, status.durationSeconds!!, 0.0)
        assertEquals(listOf(RemoteTrack("s1", "English", "en")), status.subtitleTracks)
        assertNull(status.activeSubtitleId)
        assertEquals("a1", status.activeAudioId)
        assertTrue(status.canNext)
        assertFalse(status.playBlocked)
        assertEquals(2, status.media!!.season)
        assertEquals(1765900000123L, status.updatedAt)
        assertFalse(devices[1].online)
        assertNull(devices[1].status)
        assertFalse("an older server leaves profileId out", first.reportsProfile)
        assertTrue(devices[1].reportsProfile)
        assertNull(devices[1].profileId)
    }

    @Test fun statusAndDeviceRoundTrip() {
        val status = RemotePlayerStatus(
            state = RemotePlayerState.PAUSED,
            media = media,
            positionSeconds = 10.25,
            durationSeconds = 100.0,
            volume = 0.5,
            muted = true,
            subtitleTracks = listOf(RemoteTrack("s1", "English", "en")),
            activeSubtitleId = "s1",
            audioTracks = listOf(RemoteTrack("a1", "Original")),
            activeAudioId = null,
            canNext = true,
            playBlocked = true,
            streamLabel = "4K",
            profileName = "Kim",
            error = null,
            updatedAt = 42L,
        )
        val device = RemoteDeviceSummary("web-abcdefgh", "Safari on macOS", "web", "macOS", true, 7L, status, profileId = "p1")
        val parsed = RemoteJson.parseDevice(JSONObject(RemoteJson.device(device).toString()))
        assertEquals(device, parsed)
    }

    @Test fun unknownValuesFromANewerWebAppAreTolerated() {
        val status = RemoteJson.parseStatus(JSONObject("""{"state":"casting","updatedAt":1}"""))!!
        assertEquals(RemotePlayerState.IDLE, status.state)
        val ack = RemoteJson.parseAck(JSONObject("""{"ok":false,"error":"brand_new_error","mode":"other"}"""))!!
        assertFalse(ack.ok)
        assertEquals("brand_new_error", ack.error)
        assertNull(ack.mode)
        assertNull(RemoteJson.parseCommand(JSONObject("""{"type":"teleport"}""")))
    }

    @Test fun parsesCommandResults() {
        val auto = RemoteJson.parseCommandResult(
            JSONObject("""{"delivered":true,"commandId":"c1","ack":{"ok":true,"mode":"auto"}}""")
        )!!
        assertTrue(auto.delivered)
        assertEquals("c1", auto.commandId)
        assertEquals(RemoteCommandAck(ok = true, mode = RemotePlayMode.AUTO), auto.ack)
        val timedOut = RemoteJson.parseCommandResult(JSONObject("""{"delivered":true,"commandId":"c2","ack":null}"""))!!
        assertNotNull(timedOut)
        assertNull(timedOut.ack)
        val ack = RemoteCommandAck(ok = false, error = RemoteAckErrors.PROFILE_LOCKED, message = "PIN")
        assertEquals(ack, RemoteJson.parseAck(JSONObject(RemoteJson.ack(ack).toString())))
    }

    @Test fun nonJsonBodiesAreIgnored() {
        assertNull(RemoteJson.objectOrNull("<html>502</html>"))
        assertNull(RemoteJson.objectOrNull(""))
        assertNull(RemoteJson.objectOrNull(null))
        assertNull(RemoteJson.parseDevices(RemoteJson.objectOrNull("""{"error":"not_found"}""")))
    }
}
