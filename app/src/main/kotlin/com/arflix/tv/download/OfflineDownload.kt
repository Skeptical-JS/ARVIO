package com.arflix.tv.download

import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.StreamSource
import java.text.Normalizer
import java.util.Locale

/**
 * A film or episode saved on this device to watch without a connection. Downloads belong to the
 * profile that started them (a kids profile never sees another profile's files) and stay on this
 * device only, like the files themselves.
 */
data class OfflineDownload(
    val id: String,
    val profileId: String,
    val mediaType: MediaType,
    /** TMDB id, the same id the player and the trackers use. */
    val mediaId: Int,
    val imdbId: String? = null,
    val title: String,
    val episodeTitle: String? = null,
    val displaySeason: Int? = null,
    val displayEpisode: Int? = null,
    val tmdbSeason: Int? = null,
    val tmdbEpisode: Int? = null,
    val posterUrl: String? = null,
    /** Wide artwork for TV; missing on downloads made before TV had them. */
    val backdropUrl: String? = null,
    /** The source as the add-on listed it; resolved again whenever a download (re)starts. */
    val stream: StreamSource,
    val sourceLabel: String = "",
    val status: String = STATUS_QUEUED,
    val filePath: String? = null,
    val downloadedBytes: Long = 0L,
    /** 0 while unknown. */
    val totalBytes: Long = 0L,
    val error: String? = null,
    val createdAt: Long = 0L,
) {
    val isFinal: Boolean get() = status == STATUS_DONE || status == STATUS_FAILED || status == STATUS_PAUSED
    val isActive: Boolean get() = status == STATUS_QUEUED || status == STATUS_DOWNLOADING
    val progress: Float
        get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f

    /** "Title · S1E2 · Episode name", for lists and the notification. */
    val displayName: String
        get() = buildList {
            add(title)
            episodeCode(displaySeason, displayEpisode)?.let(::add)
            episodeTitle?.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" · ")

    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_DOWNLOADING = "downloading"
        /** Stopped by the user; the partial file is kept so it can resume. */
        const val STATUS_PAUSED = "paused"
        const val STATUS_DONE = "done"
        const val STATUS_FAILED = "failed"
    }
}

/** One download per film or episode and profile: downloading it again replaces the old one. */
internal fun offlineDownloadId(
    profileId: String,
    mediaType: MediaType,
    mediaId: Int,
    tmdbSeason: Int?,
    tmdbEpisode: Int?,
): String = buildString {
    append(profileId).append(':')
    append(if (mediaType == MediaType.TV) "tv" else "movie").append(':').append(mediaId)
    if (mediaType == MediaType.TV && tmdbSeason != null && tmdbEpisode != null) {
        append(":s").append(tmdbSeason).append('e').append(tmdbEpisode)
    }
}

internal fun episodeCode(season: Int?, episode: Int?): String? =
    if (season != null && episode != null) "S${season}E$episode" else null

/** A file name every Android file system accepts: ASCII letters, digits and a few separators. */
internal fun offlineFileBaseName(download: OfflineDownload): String {
    val base = buildList {
        add(download.title)
        episodeCode(download.displaySeason, download.displayEpisode)?.let(::add)
    }.joinToString(" ")
    val ascii = Normalizer.normalize(base, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    val safe = ascii.replace(Regex("[^A-Za-z0-9 ._-]+"), " ").replace(Regex("\\s+"), " ").trim().take(80)
    val suffix = Integer.toHexString(download.id.hashCode())
    return (if (safe.isBlank()) "download" else safe) + " [" + suffix + "]"
}

private val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "wmv", "flv", "3gp", "mpg", "mpeg")

/**
 * The extension to save under: the add-on's file name first, then the link's path, then the
 * server's content type. Falls back to mkv, which the player detects by content anyway.
 */
internal fun offlineFileExtension(filename: String?, url: String?, contentType: String?): String {
    fun extOf(name: String?): String? = name
        ?.substringBefore('?')?.substringBefore('#')
        ?.substringAfterLast('/')
        ?.substringAfterLast('.', "")
        ?.lowercase(Locale.ROOT)
        ?.takeIf { it in VIDEO_EXTENSIONS }
    extOf(filename)?.let { return it }
    extOf(url)?.let { return it }
    val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return when (type) {
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "video/x-msvideo" -> "avi"
        "video/quicktime" -> "mov"
        "video/mp2t" -> "ts"
        else -> "mkv"
    }
}

/** Stream playlists (HLS/DASH) are not single files; they can't be saved this way yet. */
internal fun isStreamPlaylist(url: String?, contentType: String?): Boolean {
    val path = url?.substringBefore('?')?.lowercase(Locale.ROOT).orEmpty()
    if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return true
    val type = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return type == "application/vnd.apple.mpegurl" || type == "application/x-mpegurl" ||
        type == "audio/mpegurl" || type == "application/dash+xml"
}

/** Whether a source row could be downloaded at all (display-only rows and live channels can't). */
fun isDownloadableSource(stream: StreamSource): Boolean {
    if (stream.url.isNullOrBlank() && stream.infoHash.isNullOrBlank()) return false
    val url = stream.url.orEmpty()
    if (url.startsWith("magnet:", ignoreCase = true) && stream.infoHash.isNullOrBlank()) return false
    if (isStreamPlaylist(url, null)) return false
    return true
}
