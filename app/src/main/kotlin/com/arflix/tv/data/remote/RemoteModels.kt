package com.arflix.tv.data.remote

import org.json.JSONArray
import org.json.JSONObject

/*
 * Remote control: the messages this phone (controller) exchanges with a browser tab
 * (receiver) through a self-hosted server's /api/remote/ routes. Mirrors
 * web/lib/remote/protocol.ts; the contract is web/docs/REMOTE-CONTROL.md. Change both
 * sides together.
 *
 * Optional fields are left out of the JSON when null, as the TypeScript types expect.
 */

const val REMOTE_PROTOCOL_VERSION = 1

enum class RemoteMediaType(val wire: String) {
    MOVIE("movie"),
    TV("tv");

    companion object {
        fun fromWire(value: String?): RemoteMediaType? = entries.firstOrNull { it.wire == value }
    }
}

/** What to play: TMDB identity. [season]/[episode] are TMDB numbering. */
data class RemoteMedia(
    val tmdbId: Int,
    val mediaType: RemoteMediaType,
    val imdbId: String? = null,
    val title: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
)

data class RemoteSubtitle(val url: String, val lang: String, val label: String? = null)

data class RemoteStreamHints(
    val notWebReady: Boolean? = null,
    val filename: String? = null,
    val bingeGroup: String? = null,
    /** behaviorHints.proxyHeaders.request */
    val requestHeaders: Map<String, String>? = null,
)

/** One exact source the phone chose. The receiver may refuse it and pick its own. */
data class RemoteStream(
    val url: String,
    val source: String? = null,
    val addonId: String? = null,
    val addonName: String? = null,
    val quality: String? = null,
    val size: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val behaviorHints: RemoteStreamHints? = null,
    val subtitles: List<RemoteSubtitle> = emptyList(),
)

sealed class RemoteCommand(val type: String) {
    data object Play : RemoteCommand("play")
    data object Pause : RemoteCommand("pause")
    data object Toggle : RemoteCommand("toggle")
    data class Seek(val positionSeconds: Double) : RemoteCommand("seek")
    data class SeekBy(val deltaSeconds: Double) : RemoteCommand("seekBy")
    data class Volume(val level: Double) : RemoteCommand("volume")
    data class Mute(val muted: Boolean) : RemoteCommand("mute")
    /** [trackId] null turns subtitles off. */
    data class Subtitle(val trackId: String?) : RemoteCommand("subtitle")
    data class Audio(val trackId: String) : RemoteCommand("audio")
    data object Next : RemoteCommand("next")
    data object Close : RemoteCommand("close")
    data class PlayMedia(
        val media: RemoteMedia,
        val stream: RemoteStream? = null,
        val startPositionSeconds: Double? = null,
        val profileId: String? = null,
    ) : RemoteCommand("playMedia")
}

data class RemoteTrack(val id: String, val label: String, val lang: String? = null)

enum class RemotePlayerState(val wire: String) {
    IDLE("idle"),
    LOADING("loading"),
    PLAYING("playing"),
    PAUSED("paused"),
    BUFFERING("buffering"),
    ENDED("ended"),
    ERROR("error");

    companion object {
        /** An unknown state from a newer web app reads as idle. */
        fun fromWire(value: String?): RemotePlayerState = entries.firstOrNull { it.wire == value } ?: IDLE
    }
}

data class RemotePlayerStatus(
    val state: RemotePlayerState,
    val media: RemoteMedia? = null,
    val positionSeconds: Double? = null,
    val durationSeconds: Double? = null,
    val volume: Double? = null,
    val muted: Boolean? = null,
    val subtitleTracks: List<RemoteTrack> = emptyList(),
    val activeSubtitleId: String? = null,
    val audioTracks: List<RemoteTrack> = emptyList(),
    val activeAudioId: String? = null,
    val canNext: Boolean = false,
    /** The browser refused to start playback without a click in that tab. */
    val playBlocked: Boolean = false,
    val streamLabel: String? = null,
    val profileName: String? = null,
    val error: String? = null,
    val updatedAt: Long = 0L,
)

/** A receiver as controllers see it in GET /api/remote/devices. */
data class RemoteDeviceSummary(
    val deviceId: String,
    val name: String,
    val kind: String = "web",
    val platform: String? = null,
    val online: Boolean,
    val lastSeenAt: Long,
    val status: RemotePlayerStatus?,
    /** The profile in use in the browser; null when none is open there. */
    val profileId: String? = null,
    /** False for a server too old to say which profile a browser uses. */
    val reportsProfile: Boolean = true,
) {
    /** The ARVIO app on a TV, not a browser tab. */
    val isTv: Boolean get() = kind == "tv" || platform == TV_PLATFORM
}

/** The `platform` this app reports on a TV. */
const val TV_PLATFORM = "android-tv"

enum class RemotePlayMode(val wire: String) {
    /** The browser played the phone's exact stream. */
    EXACT("exact"),
    /** The browser could not play that stream and picked a source with its own addons. */
    AUTO("auto");

    companion object {
        fun fromWire(value: String?): RemotePlayMode? = entries.firstOrNull { it.wire == value }
    }
}

/** RemoteAckError values. Kept as strings: a newer web app may send ones this build doesn't know. */
object RemoteAckErrors {
    const val NO_PROFILE = "no_profile"
    const val PROFILE_LOCKED = "profile_locked"
    /** The browser is on another profile than this phone; titles do not move between profiles. */
    const val DIFFERENT_PROFILE = "different_profile"
    const val KIDS_BLOCKED = "kids_blocked"
    const val NOT_PLAYING = "not_playing"
    /** A TV whose ARVIO is closed and not allowed to open itself. */
    const val CANNOT_OPEN = "cannot_open"
    const val UNSUPPORTED = "unsupported"
    const val DISABLED = "disabled"
    const val INVALID_COMMAND = "invalid_command"
    const val FAILED = "failed"
}

data class RemoteCommandAck(
    val ok: Boolean,
    val mode: RemotePlayMode? = null,
    val error: String? = null,
    val message: String? = null,
)

/** 200 response of POST /api/remote/command. [ack] null: delivered, but the tab didn't answer in 5 s. */
data class RemoteCommandResult(
    val delivered: Boolean,
    val commandId: String?,
    val ack: RemoteCommandAck?,
)

/** JSON encoding and decoding of the protocol types (org.json, as elsewhere in the app). */
object RemoteJson {

    // ---- encode ----

    fun media(media: RemoteMedia): JSONObject = JSONObject().apply {
        put("tmdbId", media.tmdbId)
        put("mediaType", media.mediaType.wire)
        putOpt("imdbId", media.imdbId)
        putOpt("title", media.title)
        putOpt("season", media.season)
        putOpt("episode", media.episode)
        putOpt("episodeTitle", media.episodeTitle)
        putOpt("posterUrl", media.posterUrl)
        putOpt("backdropUrl", media.backdropUrl)
    }

    fun stream(stream: RemoteStream): JSONObject = JSONObject().apply {
        put("url", stream.url)
        putOpt("source", stream.source)
        putOpt("addonId", stream.addonId)
        putOpt("addonName", stream.addonName)
        putOpt("quality", stream.quality)
        putOpt("size", stream.size)
        putOpt("infoHash", stream.infoHash)
        putOpt("fileIdx", stream.fileIdx)
        stream.behaviorHints?.let { hints ->
            val json = JSONObject()
            json.putOpt("notWebReady", hints.notWebReady)
            json.putOpt("filename", hints.filename)
            json.putOpt("bingeGroup", hints.bingeGroup)
            hints.requestHeaders?.takeIf { it.isNotEmpty() }?.let { headers ->
                val request = JSONObject()
                headers.forEach { (name, value) -> request.put(name, value) }
                json.put("proxyHeaders", JSONObject().put("request", request))
            }
            if (json.length() > 0) put("behaviorHints", json)
        }
        if (stream.subtitles.isNotEmpty()) {
            val array = JSONArray()
            stream.subtitles.forEach { sub ->
                array.put(JSONObject().apply {
                    put("url", sub.url)
                    put("lang", sub.lang)
                    putOpt("label", sub.label)
                })
            }
            put("subtitles", array)
        }
    }

    fun command(command: RemoteCommand): JSONObject {
        val json = JSONObject().put("type", command.type)
        when (command) {
            RemoteCommand.Play, RemoteCommand.Pause, RemoteCommand.Toggle,
            RemoteCommand.Next, RemoteCommand.Close -> Unit
            is RemoteCommand.Seek -> putNumber(json, "positionSeconds", command.positionSeconds)
            is RemoteCommand.SeekBy -> putNumber(json, "deltaSeconds", command.deltaSeconds)
            is RemoteCommand.Volume -> putNumber(json, "level", command.level)
            is RemoteCommand.Mute -> json.put("muted", command.muted)
            // trackId is required: null (off) is sent as JSON null, not left out.
            is RemoteCommand.Subtitle -> json.put("trackId", command.trackId ?: JSONObject.NULL)
            is RemoteCommand.Audio -> json.put("trackId", command.trackId)
            is RemoteCommand.PlayMedia -> {
                json.put("media", media(command.media))
                command.stream?.let { json.put("stream", stream(it)) }
                command.startPositionSeconds?.let { putNumber(json, "startPositionSeconds", it) }
                json.putOpt("profileId", command.profileId)
            }
        }
        return json
    }

    /** Body of POST /api/remote/command. */
    fun commandRequest(
        deviceId: String,
        command: RemoteCommand,
        fromDeviceId: String?,
        fromName: String?,
    ): JSONObject = JSONObject().apply {
        put("deviceId", deviceId)
        put("command", command(command))
        if (fromDeviceId != null || fromName != null) {
            put("from", JSONObject().apply {
                putOpt("deviceId", fromDeviceId)
                putOpt("name", fromName)
            })
        }
    }

    fun track(track: RemoteTrack): JSONObject = JSONObject().apply {
        put("id", track.id)
        put("label", track.label)
        putOpt("lang", track.lang)
    }

    fun status(status: RemotePlayerStatus): JSONObject = JSONObject().apply {
        put("state", status.state.wire)
        status.media?.let { put("media", media(it)) }
        status.positionSeconds?.let { putNumber(this, "positionSeconds", it) }
        status.durationSeconds?.let { putNumber(this, "durationSeconds", it) }
        status.volume?.let { putNumber(this, "volume", it) }
        putOpt("muted", status.muted)
        if (status.subtitleTracks.isNotEmpty()) {
            put("subtitleTracks", JSONArray().apply { status.subtitleTracks.forEach { put(track(it)) } })
        }
        put("activeSubtitleId", status.activeSubtitleId ?: JSONObject.NULL)
        if (status.audioTracks.isNotEmpty()) {
            put("audioTracks", JSONArray().apply { status.audioTracks.forEach { put(track(it)) } })
        }
        put("activeAudioId", status.activeAudioId ?: JSONObject.NULL)
        if (status.canNext) put("canNext", true)
        if (status.playBlocked) put("playBlocked", true)
        putOpt("streamLabel", status.streamLabel)
        putOpt("profileName", status.profileName)
        putOpt("error", status.error)
        put("updatedAt", status.updatedAt)
    }

    fun device(device: RemoteDeviceSummary): JSONObject = JSONObject().apply {
        put("deviceId", device.deviceId)
        put("name", device.name)
        put("kind", device.kind)
        putOpt("platform", device.platform)
        put("online", device.online)
        put("lastSeenAt", device.lastSeenAt)
        if (device.reportsProfile) put("profileId", device.profileId ?: JSONObject.NULL)
        put("status", device.status?.let { status(it) } ?: JSONObject.NULL)
    }

    fun ack(ack: RemoteCommandAck): JSONObject = JSONObject().apply {
        put("ok", ack.ok)
        putOpt("mode", ack.mode?.wire)
        putOpt("error", ack.error)
        putOpt("message", ack.message)
    }

    // ---- decode ----

    fun parseMedia(json: JSONObject?): RemoteMedia? {
        if (json == null) return null
        val tmdbId = json.intOrNull("tmdbId") ?: return null
        val type = RemoteMediaType.fromWire(json.stringOrNull("mediaType")) ?: return null
        return RemoteMedia(
            tmdbId = tmdbId,
            mediaType = type,
            imdbId = json.stringOrNull("imdbId"),
            title = json.stringOrNull("title"),
            season = json.intOrNull("season"),
            episode = json.intOrNull("episode"),
            episodeTitle = json.stringOrNull("episodeTitle"),
            posterUrl = json.stringOrNull("posterUrl"),
            backdropUrl = json.stringOrNull("backdropUrl"),
        )
    }

    fun parseStream(json: JSONObject?): RemoteStream? {
        if (json == null) return null
        val url = json.stringOrNull("url") ?: return null
        val hints = json.optJSONObject("behaviorHints")?.let { h ->
            val request = h.optJSONObject("proxyHeaders")?.optJSONObject("request")
            RemoteStreamHints(
                notWebReady = h.booleanOrNull("notWebReady"),
                filename = h.stringOrNull("filename"),
                bingeGroup = h.stringOrNull("bingeGroup"),
                requestHeaders = request?.let { r ->
                    r.keys().asSequence().mapNotNull { key -> r.stringOrNull(key)?.let { key to it } }.toMap()
                },
            )
        }
        val subtitles = json.optJSONArray("subtitles")?.objects()?.mapNotNull { sub ->
            val subUrl = sub.stringOrNull("url") ?: return@mapNotNull null
            RemoteSubtitle(subUrl, sub.stringOrNull("lang").orEmpty(), sub.stringOrNull("label"))
        }.orEmpty()
        return RemoteStream(
            url = url,
            source = json.stringOrNull("source"),
            addonId = json.stringOrNull("addonId"),
            addonName = json.stringOrNull("addonName"),
            quality = json.stringOrNull("quality"),
            size = json.stringOrNull("size"),
            infoHash = json.stringOrNull("infoHash"),
            fileIdx = json.intOrNull("fileIdx"),
            behaviorHints = hints,
            subtitles = subtitles,
        )
    }

    fun parseCommand(json: JSONObject?): RemoteCommand? {
        if (json == null) return null
        return when (json.stringOrNull("type")) {
            "play" -> RemoteCommand.Play
            "pause" -> RemoteCommand.Pause
            "toggle" -> RemoteCommand.Toggle
            "next" -> RemoteCommand.Next
            "close" -> RemoteCommand.Close
            "seek" -> json.doubleOrNull("positionSeconds")?.let { RemoteCommand.Seek(it) }
            "seekBy" -> json.doubleOrNull("deltaSeconds")?.let { RemoteCommand.SeekBy(it) }
            "volume" -> json.doubleOrNull("level")?.let { RemoteCommand.Volume(it) }
            "mute" -> json.booleanOrNull("muted")?.let { RemoteCommand.Mute(it) }
            "subtitle" -> if (json.has("trackId")) RemoteCommand.Subtitle(json.stringOrNull("trackId")) else null
            "audio" -> json.stringOrNull("trackId")?.let { RemoteCommand.Audio(it) }
            "playMedia" -> parseMedia(json.optJSONObject("media"))?.let { media ->
                RemoteCommand.PlayMedia(
                    media = media,
                    stream = parseStream(json.optJSONObject("stream")),
                    startPositionSeconds = json.doubleOrNull("startPositionSeconds"),
                    profileId = json.stringOrNull("profileId"),
                )
            }
            else -> null
        }
    }

    fun parseTrack(json: JSONObject?): RemoteTrack? {
        if (json == null) return null
        val id = json.stringOrNull("id") ?: return null
        return RemoteTrack(id = id, label = json.stringOrNull("label") ?: id, lang = json.stringOrNull("lang"))
    }

    fun parseStatus(json: JSONObject?): RemotePlayerStatus? {
        if (json == null) return null
        return RemotePlayerStatus(
            state = RemotePlayerState.fromWire(json.stringOrNull("state")),
            media = parseMedia(json.optJSONObject("media")),
            positionSeconds = json.doubleOrNull("positionSeconds"),
            durationSeconds = json.doubleOrNull("durationSeconds"),
            volume = json.doubleOrNull("volume"),
            muted = json.booleanOrNull("muted"),
            subtitleTracks = json.optJSONArray("subtitleTracks")?.objects()?.mapNotNull(::parseTrack).orEmpty(),
            activeSubtitleId = json.stringOrNull("activeSubtitleId"),
            audioTracks = json.optJSONArray("audioTracks")?.objects()?.mapNotNull(::parseTrack).orEmpty(),
            activeAudioId = json.stringOrNull("activeAudioId"),
            canNext = json.booleanOrNull("canNext") == true,
            playBlocked = json.booleanOrNull("playBlocked") == true,
            streamLabel = json.stringOrNull("streamLabel"),
            profileName = json.stringOrNull("profileName"),
            error = json.stringOrNull("error"),
            updatedAt = json.longOrNull("updatedAt") ?: 0L,
        )
    }

    fun parseDevice(json: JSONObject?): RemoteDeviceSummary? {
        if (json == null) return null
        val deviceId = json.stringOrNull("deviceId") ?: return null
        return RemoteDeviceSummary(
            deviceId = deviceId,
            name = json.stringOrNull("name")?.takeIf { it.isNotBlank() } ?: deviceId,
            kind = json.stringOrNull("kind") ?: "web",
            platform = json.stringOrNull("platform"),
            online = json.booleanOrNull("online") == true,
            lastSeenAt = json.longOrNull("lastSeenAt") ?: 0L,
            status = parseStatus(json.optJSONObject("status")),
            profileId = json.stringOrNull("profileId"),
            reportsProfile = json.has("profileId"),
        )
    }

    /** `{"devices": RemoteDeviceSummary[]}` (GET /devices and the watch stream's `devices` event). */
    fun parseDevices(json: JSONObject?): List<RemoteDeviceSummary>? =
        json?.optJSONArray("devices")?.objects()?.mapNotNull(::parseDevice)

    fun parseAck(json: JSONObject?): RemoteCommandAck? {
        if (json == null) return null
        return RemoteCommandAck(
            ok = json.booleanOrNull("ok") == true,
            mode = RemotePlayMode.fromWire(json.stringOrNull("mode")),
            error = json.stringOrNull("error"),
            message = json.stringOrNull("message"),
        )
    }

    fun parseCommandResult(json: JSONObject?): RemoteCommandResult? {
        if (json == null) return null
        return RemoteCommandResult(
            delivered = json.booleanOrNull("delivered") == true,
            commandId = json.stringOrNull("commandId"),
            ack = parseAck(json.optJSONObject("ack")),
        )
    }

    /** Parses a body that should be a JSON object; null for anything else. */
    fun objectOrNull(text: String?): JSONObject? {
        val trimmed = text?.trim().orEmpty()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }

    // ---- helpers ----

    /** Whole numbers go out as integers ("12", not "12.0"). */
    private fun putNumber(json: JSONObject, name: String, value: Double) {
        if (value.isNaN() || value.isInfinite()) return
        if (value == Math.rint(value) && kotlin.math.abs(value) < Long.MAX_VALUE.toDouble()) {
            json.put(name, value.toLong())
        } else {
            json.put(name, value)
        }
    }

    private fun JSONObject.stringOrNull(name: String): String? {
        if (!has(name) || isNull(name)) return null
        return when (val value = opt(name)) {
            is String -> value
            // A track or profile id sent as a number still identifies it.
            is Number -> if (value is Double || value is Float) value.toString() else value.toLong().toString()
            else -> null
        }
    }

    private fun JSONObject.numberOrNull(name: String): Number? =
        if (!has(name) || isNull(name)) null else (opt(name) as? Number)

    private fun JSONObject.intOrNull(name: String): Int? = numberOrNull(name)?.toInt()

    private fun JSONObject.longOrNull(name: String): Long? = numberOrNull(name)?.toLong()

    private fun JSONObject.doubleOrNull(name: String): Double? =
        numberOrNull(name)?.toDouble()?.takeUnless { it.isNaN() || it.isInfinite() }

    private fun JSONObject.booleanOrNull(name: String): Boolean? =
        if (!has(name) || isNull(name)) null else (opt(name) as? Boolean)

    private fun JSONArray.objects(): List<JSONObject> =
        (0 until length()).mapNotNull { optJSONObject(it) }
}
