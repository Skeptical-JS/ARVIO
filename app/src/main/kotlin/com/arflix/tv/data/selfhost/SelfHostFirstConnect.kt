package com.arflix.tv.data.selfhost

import com.arflix.tv.data.repository.accountSyncPayloadRestoreRank
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What the first sync does when this device connects to a self-hosted ARVIO server.
 *
 * Every device uploads the whole account document. The upload merges into the server's copy
 * (Android ProfileListMerge and settings timestamps before the upload; the server's
 * merge.ts after it): profiles of both sides are kept, by id, with each profile's own data;
 * addons are a union; settings keep the newer value per field; Continue Watching keeps the
 * newer row per title. What an upload replaces are the per-profile history lists of a profile
 * both sides have: the server keeps only rows newer than the upload, and watched marks are not
 * merged at all. [historyToFold] is what this device must take in first, so that nothing on the
 * server is lost.
 */
internal object SelfHostFirstConnect {

    enum class Action {
        /** The server has nothing yet: this device's data becomes the household's. */
        UPLOAD_PHONE,
        /** This device has nothing worth keeping: take the server's data. */
        USE_SERVER,
        /** Both have data: the user chooses to merge this device in, or to use the server's. */
        ASK
    }

    private const val CONTINUE_WATCHING_KEY = "localContinueWatchingByProfile"
    private const val WATCHED_MOVIES_KEY = "localWatchedMoviesByProfile"
    private const val WATCHED_EPISODES_KEY = "localWatchedEpisodesByProfile"
    private val HISTORY_KEYS = listOf(
        CONTINUE_WATCHING_KEY,
        WATCHED_MOVIES_KEY,
        WATCHED_EPISODES_KEY,
        "watchlistByProfile"
    )

    fun decide(serverPayload: String?, localPayload: String?): Action = when {
        !hasData(serverPayload) -> Action.UPLOAD_PHONE
        !hasData(localPayload) -> Action.USE_SERVER
        else -> Action.ASK
    }

    /**
     * True when [payload] holds something a person made: profiles other than a fresh install's
     * "Profile 1", addons, IPTV, a watchlist, or watch history (which the restore rank ignores).
     */
    fun hasData(payload: String?): Boolean {
        if (payload.isNullOrBlank()) return false
        if (accountSyncPayloadRestoreRank(payload) > 10) return true
        val root = parse(payload) ?: return false
        return HISTORY_KEYS.any { key -> root.optJSONObject(key)?.let(::anyNonEmpty) == true }
    }

    /** The server's watch history for the profiles this device also has ([profileIds]). */
    data class HistoryFold(
        /** Profile id to the server's Continue Watching rows, as a JSON array. */
        val continueWatching: Map<String, String>,
        val watchedMovies: Map<String, List<Int>>,
        val watchedEpisodes: Map<String, List<String>>
    ) {
        val isEmpty: Boolean
            get() = continueWatching.isEmpty() && watchedMovies.isEmpty() && watchedEpisodes.isEmpty()
    }

    fun historyToFold(serverPayload: String, profileIds: Set<String>): HistoryFold {
        val root = parse(serverPayload) ?: return HistoryFold(emptyMap(), emptyMap(), emptyMap())
        return HistoryFold(
            continueWatching = perProfile(root, CONTINUE_WATCHING_KEY, profileIds) { array ->
                array.takeIf { it.length() > 0 }?.toString()
            },
            watchedMovies = perProfile(root, WATCHED_MOVIES_KEY, profileIds) { array ->
                (0 until array.length())
                    .mapNotNull { index ->
                        when (val value = array.opt(index)) {
                            is Number -> value.toInt()
                            is String -> value.trim().toIntOrNull()
                            else -> null
                        }
                    }
                    .filter { it > 0 }
                    .distinct()
                    .takeIf { it.isNotEmpty() }
            },
            watchedEpisodes = perProfile(root, WATCHED_EPISODES_KEY, profileIds) { array ->
                (0 until array.length())
                    .mapNotNull { index -> array.opt(index)?.takeIf { it is String }?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .takeIf { it.isNotEmpty() }
            }
        )
    }

    /** The lists to write back for the profiles in [server]: this device's entries, then the server's new ones. */
    fun <T> union(local: Map<String, List<T>>, server: Map<String, List<T>>): Map<String, List<T>> =
        server.mapValues { (profileId, values) -> (local[profileId].orEmpty() + values).distinct() }

    private fun <T : Any> perProfile(
        root: JSONObject,
        key: String,
        profileIds: Set<String>,
        convert: (JSONArray) -> T?
    ): Map<String, T> {
        val byProfile = root.optJSONObject(key) ?: return emptyMap()
        val out = LinkedHashMap<String, T>()
        for (profileId in profileIds) {
            if (!byProfile.has(profileId)) continue
            val array = jsonArrayOf(byProfile.opt(profileId)) ?: continue
            convert(array)?.let { out[profileId] = it }
        }
        return out
    }

    /** A per-profile list: a JSON array, or (older writers) a string holding one. */
    private fun jsonArrayOf(value: Any?): JSONArray? = when (value) {
        is JSONArray -> value
        is String -> try { JSONArray(value) } catch (e: JSONException) { null }
        else -> null
    }

    private fun anyNonEmpty(byProfile: JSONObject): Boolean {
        val keys = byProfile.keys()
        while (keys.hasNext()) {
            val array = jsonArrayOf(byProfile.opt(keys.next())) ?: continue
            if (array.length() > 0) return true
        }
        return false
    }

    private fun parse(payload: String): JSONObject? =
        try { JSONObject(payload) } catch (e: JSONException) { null }
}
