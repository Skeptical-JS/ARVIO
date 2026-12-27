package com.arflix.tv.download

import com.arflix.tv.data.model.MediaType

/** One film, or the downloaded episodes of one series in watching order. */
data class OfflineDownloadGroup(
    val mediaType: MediaType,
    val mediaId: Int,
    val title: String,
    val posterUrl: String?,
    val downloads: List<OfflineDownload>,
) {
    val key: String get() = "${mediaType.name}_$mediaId"
    val bytes: Long get() = downloads.sumOf { it.fileBytes }
}

/** The size of the file: the announced total once known, else what has arrived. */
val OfflineDownload.fileBytes: Long
    get() = totalBytes.takeIf { it > 0 } ?: downloadedBytes.coerceAtLeast(0L)

/** Puts the episodes of a series together, keeping the order in which titles first appear. */
fun groupOfflineDownloads(downloads: List<OfflineDownload>): List<OfflineDownloadGroup> =
    downloads.groupBy { it.mediaType to it.mediaId }.map { (media, items) ->
        OfflineDownloadGroup(
            mediaType = media.first,
            mediaId = media.second,
            title = items.first().title,
            posterUrl = items.firstNotNullOfOrNull { it.posterUrl?.takeIf(String::isNotBlank) },
            downloads = items.sortedWith(compareBy({ it.displaySeason ?: 0 }, { it.displayEpisode ?: 0 })),
        )
    }

fun OfflineDownload.matches(query: String): Boolean =
    query.isBlank() || title.contains(query, ignoreCase = true) || episodeTitle?.contains(query, ignoreCase = true) == true
