package com.arflix.tv.download

import android.content.Context
import android.os.Environment
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The downloads on this device: queued, running, stopped and finished. Kept in plain
 * SharedPreferences, like the recordings list, because the files are per-device too.
 */
object OfflineDownloadStore {
    private const val PREFS = "offline_downloads"
    private const val KEY = "downloads_v1"
    private val gson = Gson()
    private val lock = Any()
    private val state = MutableStateFlow<List<OfflineDownload>>(emptyList())
    @Volatile private var loaded = false

    fun downloads(context: Context): StateFlow<List<OfflineDownload>> {
        ensureLoaded(context)
        return state.asStateFlow()
    }

    fun snapshot(context: Context): List<OfflineDownload> {
        ensureLoaded(context)
        return state.value
    }

    fun get(context: Context, id: String): OfflineDownload? = snapshot(context).firstOrNull { it.id == id }

    fun update(context: Context, transform: (List<OfflineDownload>) -> List<OfflineDownload>): List<OfflineDownload> {
        ensureLoaded(context)
        return synchronized(lock) {
            transform(state.value).also { list ->
                state.value = list
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY, gson.toJson(list)).apply()
            }
        }
    }

    /** Adds [download] at the top, replacing (and deleting the file of) any earlier one with its id. */
    fun upsert(context: Context, download: OfflineDownload) {
        val previous = get(context, download.id)
        update(context) { list -> listOf(download) + list.filterNot { it.id == download.id } }
        previous?.filePath?.takeIf { it != download.filePath }?.let(::deleteFiles)
    }

    fun modify(context: Context, id: String, change: (OfflineDownload) -> OfflineDownload) {
        update(context) { list -> list.map { if (it.id == id) change(it) else it } }
    }

    /** Removes the entry, its file and any partial file. */
    fun delete(context: Context, id: String) {
        val removed = get(context, id)
        update(context) { list -> list.filterNot { it.id == id } }
        removed?.filePath?.let(::deleteFiles)
    }

    /** Where downloads go: the app's own Movies folder, which needs no storage permission. */
    fun directory(context: Context): File {
        val external = runCatching { context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) }.getOrNull()
        val base = external ?: File(context.filesDir, "downloads")
        return File(base, "Downloads").apply { mkdirs() }
    }

    fun usedBytes(context: Context, profileId: String? = null): Long =
        snapshot(context)
            .filter { profileId == null || it.profileId == profileId }
            .sumOf { it.downloadedBytes.coerceAtLeast(0L) }

    internal fun partFile(path: String): File = File("$path.part")

    private fun deleteFiles(path: String) {
        runCatching { File(path).delete() }
        runCatching { partFile(path).delete() }
    }

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            val parsed = raw?.let {
                runCatching {
                    gson.fromJson<List<OfflineDownload>>(it, object : TypeToken<List<OfflineDownload>>() {}.type)
                }.getOrNull()
            }.orEmpty()
            state.value = parsed.afterRestart()
            loaded = true
        }
    }
}

/**
 * A process that died mid-download left entries marked as running: they go back in the queue
 * and resume from their partial file. Entries Gson could not fill in are dropped.
 */
@Suppress("SENSELESS_COMPARISON")
internal fun List<OfflineDownload>.afterRestart(): List<OfflineDownload> =
    filter { it.id != null && it.stream != null && it.status != null && it.mediaType != null }
        .map { if (it.status == OfflineDownload.STATUS_DOWNLOADING) it.copy(status = OfflineDownload.STATUS_QUEUED) else it }
