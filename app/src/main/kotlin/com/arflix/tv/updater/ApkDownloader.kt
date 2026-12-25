package com.arflix.tv.updater

import android.content.Context
import com.arflix.tv.R
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ApkDownloader @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    /**
     * [update]'s APK at [destinationFile]: the complete copy from an earlier run when there is one,
     * else a fresh download. Other versions' APKs in the same folder are deleted first.
     */
    suspend fun reuseOrDownload(
        update: AppUpdate,
        destinationFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit
    ): Result<File> {
        destinationFile.parentFile?.listFiles()
            ?.filter { it.isFile && it.name != destinationFile.name && it.name.endsWith(".apk", ignoreCase = true) }
            ?.forEach { it.delete() }
        if (isCompleteDownload(update, destinationFile)) return Result.success(destinationFile)
        return download(update.assetUrl, destinationFile, onProgress)
    }

    suspend fun download(
        url: String,
        destinationFile: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit
    ): Result<File> {
        return runCatching {
            destinationFile.parentFile?.mkdirs()
            if (destinationFile.exists()) destinationFile.delete()

            // Use a dedicated client with longer timeouts for large APK downloads
            val downloadClient = okHttpClient.newBuilder()
                .connectTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
                .build()

            val request = Request.Builder().url(url).build()
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error(context.getString(R.string.update_error_download_http, response.code))
                }

                val body = response.body ?: error(context.getString(R.string.update_error_empty_download_body))
                val total = body.contentLength().takeIf { it > 0L }
                body.byteStream().use { input ->
                    FileOutputStream(destinationFile).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var downloaded = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                        output.flush()
                    }
                }
            }

            destinationFile
        }
    }
}

/** Only a file named after this release and of exactly its size is known to be the whole APK. */
internal fun isCompleteDownload(update: AppUpdate, file: File): Boolean {
    val size = update.assetSizeBytes?.takeIf { it > 0L } ?: return false
    val version = VersionUtils.normalize(update.tag)
    return version.isNotEmpty() && file.name.contains(version) && file.isFile && file.length() == size
}

/** 0..1 in whole percents, so a download redraws the screen at most a hundred times. */
internal fun downloadProgress(downloaded: Long, total: Long?): Float? =
    if (total != null && total > 0L) (downloaded * 100 / total).coerceIn(0, 100) / 100f else null
