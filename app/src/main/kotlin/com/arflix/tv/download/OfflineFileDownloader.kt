package com.arflix.tv.download

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal sealed class DownloadOutcome {
    data class Completed(val path: String, val bytes: Long) : DownloadOutcome()
    /** The link stopped working (debrid links expire): get a fresh one and resume. */
    data class LinkExpired(val code: Int) : DownloadOutcome()
    /** A network error; worth retrying from where it stopped. */
    data class Interrupted(val reason: String) : DownloadOutcome()
    data class Unsupported(val reason: String) : DownloadOutcome()
    data class Failed(val reason: String) : DownloadOutcome()
    object DiskFull : DownloadOutcome()
}

/**
 * Copies one video file to the device, resuming a partial `.part` file with an HTTP range
 * request when the server allows it. The file only gets its real name once it is complete, so a
 * half-downloaded file is never offered for playback.
 */
internal class OfflineFileDownloader(
    private val client: OkHttpClient,
    private val freeBytes: (File) -> Long = { it.usableSpace },
) {
    /**
     * @param existingPath the final path chosen on an earlier attempt, or null on the first one.
     * @param newPath picks the final path from the server's content type on the first attempt.
     * @param onStart called once the response is accepted, with the final path and total size (0 if unknown).
     * @param onProgress called with the bytes on disk so far, as the copy goes.
     */
    suspend fun download(
        url: String,
        headers: Map<String, String>,
        existingPath: String?,
        newPath: (contentType: String?) -> String,
        onStart: (path: String, totalBytes: Long) -> Unit,
        onProgress: (bytes: Long) -> Unit,
    ): DownloadOutcome {
        val alreadyHave = existingPath?.let { OfflineDownloadStore.partFile(it).length() } ?: 0L
        val request = Request.Builder().url(url).apply {
            headers.forEach { (name, value) -> header(name, value) }
            header("Accept-Encoding", "identity")
            if (alreadyHave > 0) header("Range", "bytes=$alreadyHave-")
        }.build()
        val response = try {
            client.newCall(request).execute()
        } catch (e: IOException) {
            return DownloadOutcome.Interrupted(e.message ?: e::class.java.simpleName)
        } catch (e: IllegalArgumentException) {
            return DownloadOutcome.Unsupported(e.message ?: "Unsupported link")
        }
        return response.use { handle(it, url, alreadyHave, existingPath, newPath, onStart, onProgress) }
    }

    private suspend fun handle(
        response: Response,
        url: String,
        alreadyHave: Long,
        existingPath: String?,
        newPath: (String?) -> String,
        onStart: (String, Long) -> Unit,
        onProgress: (Long) -> Unit,
    ): DownloadOutcome {
        val code = response.code
        if (code == 416 && existingPath != null && alreadyHave > 0) {
            // Nothing left to send: the partial file is already the whole file.
            val total = contentRangeTotal(response.header("Content-Range"))
            return if (total == null || total == alreadyHave) finish(existingPath, alreadyHave)
            else restart(existingPath)
        }
        if (code == 401 || code == 403 || code == 404 || code == 410) return DownloadOutcome.LinkExpired(code)
        if (code !in 200..299) return DownloadOutcome.Failed("HTTP $code")

        val contentType = response.header("Content-Type")
        val finalUrl = response.request.url.toString()
        if (isStreamPlaylist(finalUrl, contentType)) {
            return DownloadOutcome.Unsupported("stream playlist")
        }
        if (contentType?.startsWith("text/html", ignoreCase = true) == true) {
            return DownloadOutcome.Failed("the link returned a web page, not a video")
        }

        val resuming = code == 206 && alreadyHave > 0
        val path = existingPath ?: newPath(contentType)
        val part = OfflineDownloadStore.partFile(path)
        part.parentFile?.mkdirs()
        if (!resuming && part.exists()) part.delete()
        val bodyLength = response.body?.contentLength()?.takeIf { it >= 0 } ?: -1L
        val total = contentRangeTotal(response.header("Content-Range"))
            ?: if (bodyLength >= 0) bodyLength + (if (resuming) alreadyHave else 0L) else 0L
        if (total > 0 && freeBytes(part.parentFile ?: part) < (total - part.length()) + MIN_FREE_BYTES) {
            return DownloadOutcome.DiskFull
        }
        onStart(path, total)

        val body = response.body ?: return DownloadOutcome.Interrupted("empty response")
        var written = if (resuming) alreadyHave else 0L
        var sinceSpaceCheck = 0L
        var playlist = false
        try {
            FileOutputStream(part, resuming).use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var firstChunk = !resuming
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (firstChunk) {
                            firstChunk = false
                            if (looksLikePlaylist(buffer, read)) {
                                playlist = true
                                break
                            }
                        }
                        out.write(buffer, 0, read)
                        written += read
                        sinceSpaceCheck += read
                        if (sinceSpaceCheck >= SPACE_CHECK_BYTES) {
                            sinceSpaceCheck = 0L
                            if (freeBytes(part.parentFile ?: part) < MIN_FREE_BYTES) return DownloadOutcome.DiskFull
                        }
                        onProgress(written)
                    }
                }
            }
        } catch (e: IOException) {
            return DownloadOutcome.Interrupted(e.message ?: e::class.java.simpleName)
        }
        if (playlist) {
            part.delete()
            return DownloadOutcome.Unsupported("stream playlist")
        }
        if (total > 0 && written < total) return DownloadOutcome.Interrupted("connection closed early")
        return finish(path, written)
    }

    private fun finish(path: String, bytes: Long): DownloadOutcome {
        val part = OfflineDownloadStore.partFile(path)
        val target = File(path)
        if (target.exists()) target.delete()
        return if (part.renameTo(target)) DownloadOutcome.Completed(path, bytes)
        else DownloadOutcome.Failed("could not save the file")
    }

    private fun restart(path: String): DownloadOutcome {
        OfflineDownloadStore.partFile(path).delete()
        return DownloadOutcome.Interrupted("restarting")
    }

    companion object {
        /** Below this much free space a download stops rather than fill the device. */
        const val MIN_FREE_BYTES = 500L * 1024 * 1024
        private const val BUFFER_BYTES = 256 * 1024
        private const val SPACE_CHECK_BYTES = 64L * 1024 * 1024

        /** "bytes 100-199/1000" → 1000; "bytes star/1000" → 1000; unknown totals → null. */
        internal fun contentRangeTotal(header: String?): Long? =
            header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0 }

        internal fun looksLikePlaylist(buffer: ByteArray, length: Int): Boolean {
            val head = String(buffer, 0, minOf(length, 16), Charsets.UTF_8).trimStart('﻿', ' ', '\r', '\n', '\t')
            return head.startsWith("#EXTM3U") || head.startsWith("<?xml") || head.startsWith("<MPD")
        }
    }
}
