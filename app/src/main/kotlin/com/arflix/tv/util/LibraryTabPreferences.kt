package com.arflix.tv.util

import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.google.gson.JsonParser

/** The Library's tabs, by the id their show/hide choice is stored under. */
val LIBRARY_TAB_IDS = listOf("watchlists", "lists", "servers", "downloads", "calendar")

/**
 * Per profile: the tabs the person chose to show (true) or hide (false). A tab with no entry
 * follows its default, see [isLibraryTabVisible].
 */
fun libraryTabsKey(profileId: String) = stringPreferencesKey("profile_${profileId}_library_tabs")

fun readLibraryTabChoices(json: String?): Map<String, Boolean> = kotlin.runCatching {
    val value = JsonParser.parseString(json ?: "{}")
    if (!value.isJsonObject) return@runCatching emptyMap<String, Boolean>()
    value.asJsonObject.entrySet().mapNotNull { (id, choice) ->
        if (id !in LIBRARY_TAB_IDS || !choice.isJsonPrimitive || !choice.asJsonPrimitive.isBoolean) null
        else id to choice.asBoolean
    }.toMap()
}.getOrDefault(emptyMap())

fun encodeLibraryTabChoices(choices: Map<String, Boolean>): String =
    Gson().toJson(choices.filterKeys { it in LIBRARY_TAB_IDS })

/**
 * Whether the Library shows tab [id]. With no choice made, Homeserver shows only once a home
 * server is connected, and every other tab shows. Downloads never shows where the device can't
 * download ([downloadsAvailable]), whatever was chosen.
 */
fun isLibraryTabVisible(
    id: String,
    choices: Map<String, Boolean>,
    hasHomeServer: Boolean,
    downloadsAvailable: Boolean,
): Boolean {
    if (id == "downloads" && !downloadsAvailable) return false
    return choices[id] ?: when (id) {
        "servers" -> hasHomeServer
        else -> true
    }
}
