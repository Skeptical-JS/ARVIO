package com.arflix.tv.data.selfhost

import android.app.Application
import com.arflix.tv.data.selfhost.SelfHostFirstConnect.Action
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, manifest = Config.NONE, sdk = [28])
@ConscryptMode(ConscryptMode.Mode.OFF)
class SelfHostFirstConnectTest {

    private fun profile(id: String, name: String = id) = JSONObject().put("id", id).put("name", name)

    /** A fresh install: one untouched "Profile 1" and nothing else. */
    private fun freshInstall() = JSONObject()
        .put("profiles", JSONArray().put(profile("p1", "Profile 1").put("avatarId", 0)))
        .put("profileSettingsById", JSONObject().put("p1", JSONObject()))

    private fun household(vararg names: String) = JSONObject()
        .put("profiles", JSONArray(names.map { profile(it.lowercase(), it) }))
        .put("profileSettingsById", JSONObject())

    private fun cwRow(id: Int, updatedAtMs: Long) = JSONObject()
        .put("id", id).put("mediaType", "movie").put("title", "Film $id")
        .put("progress", 40).put("updatedAtMs", updatedAtMs)

    @Test
    fun `a server without a document takes this device's data`() {
        assertEquals(Action.UPLOAD_PHONE, SelfHostFirstConnect.decide(null, household("Isiah").toString()))
        assertEquals(Action.UPLOAD_PHONE, SelfHostFirstConnect.decide("", household("Isiah").toString()))
    }

    @Test
    fun `a server holding only a fresh install's profile takes this device's data`() {
        assertEquals(
            Action.UPLOAD_PHONE,
            SelfHostFirstConnect.decide(freshInstall().toString(), household("Isiah").toString())
        )
    }

    @Test
    fun `a device with nothing of its own takes the server's data`() {
        assertEquals(
            Action.USE_SERVER,
            SelfHostFirstConnect.decide(household("Isiah", "Kids").toString(), freshInstall().toString())
        )
        assertEquals(Action.USE_SERVER, SelfHostFirstConnect.decide(household("Isiah").toString(), null))
    }

    @Test
    fun `both sides with data ask`() {
        assertEquals(
            Action.ASK,
            SelfHostFirstConnect.decide(household("Isiah", "Kids").toString(), household("Isiah").toString())
        )
    }

    @Test
    fun `watch history counts as data even on a placeholder profile`() {
        val server = freshInstall().put(
            "localContinueWatchingByProfile",
            JSONObject().put("p1", JSONArray().put(cwRow(1, 1_000L)))
        )
        assertTrue(SelfHostFirstConnect.hasData(server.toString()))
        assertEquals(Action.ASK, SelfHostFirstConnect.decide(server.toString(), household("Isiah").toString()))

        val emptyHistory = freshInstall().put("localWatchedMoviesByProfile", JSONObject().put("p1", JSONArray()))
        assertFalse(SelfHostFirstConnect.hasData(emptyHistory.toString()))
    }

    @Test
    fun `history to fold covers only the profiles both sides have`() {
        val server = household("Isiah", "Web")
            .put(
                "localContinueWatchingByProfile",
                JSONObject()
                    .put("isiah", JSONArray().put(cwRow(10, 5_000L)))
                    .put("web", JSONArray().put(cwRow(11, 6_000L)))
            )
            .put(
                "localWatchedMoviesByProfile",
                JSONObject().put("isiah", JSONArray().put(603).put("550").put(0)).put("web", JSONArray().put(1))
            )
            // An older writer stored the list as a JSON string.
            .put("localWatchedEpisodesByProfile", JSONObject().put("isiah", "[\"show_tmdb:1399:1:1\",\"show_tmdb:1399:1:1\"]"))

        val fold = SelfHostFirstConnect.historyToFold(server.toString(), setOf("isiah", "phone-only"))

        assertEquals(setOf("isiah"), fold.continueWatching.keys)
        assertEquals(10, JSONArray(fold.continueWatching.getValue("isiah")).getJSONObject(0).getInt("id"))
        assertEquals(mapOf("isiah" to listOf(603, 550)), fold.watchedMovies)
        assertEquals(mapOf("isiah" to listOf("show_tmdb:1399:1:1")), fold.watchedEpisodes)
        assertFalse(fold.isEmpty)
    }

    @Test
    fun `nothing to fold from a document without shared profiles`() {
        val fold = SelfHostFirstConnect.historyToFold(household("Web").toString(), setOf("isiah"))
        assertTrue(fold.isEmpty)
        assertTrue(SelfHostFirstConnect.historyToFold("not json", setOf("isiah")).isEmpty)
    }

    @Test
    fun `union keeps this device's marks and adds the server's`() {
        val merged = SelfHostFirstConnect.union(
            local = mapOf("isiah" to listOf(1, 2), "phone-only" to listOf(9)),
            server = mapOf("isiah" to listOf(2, 3), "new" to listOf(4))
        )
        assertEquals(mapOf("isiah" to listOf(1, 2, 3), "new" to listOf(4)), merged)
    }
}
