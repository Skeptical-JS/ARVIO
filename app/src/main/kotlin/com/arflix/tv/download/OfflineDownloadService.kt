package com.arflix.tv.download

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.arflix.tv.BuildConfig
import com.arflix.tv.R
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.data.repository.StreamRepository
import com.arflix.tv.network.OkHttpProvider
import com.arflix.tv.ui.screens.player.safePlaybackHeaders
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * Downloads queued films and episodes one at a time, in the foreground with a progress
 * notification, so a download keeps going with the screen off or the app in the background.
 * Each download gets a fresh link from its add-on when it starts, and again whenever the link
 * stops working (debrid links expire), then resumes where it stopped.
 */
@AndroidEntryPoint
class OfflineDownloadService : Service() {
    @Inject lateinit var streamRepository: StreamRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    @Volatile private var currentId: String? = null
    @Volatile private var currentJob: Job? = null

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(OkHttpProvider.dns)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
    private val downloader by lazy { OfflineFileDownloader(client) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        val id = intent?.getStringExtra(EXTRA_ID)
        when (intent?.action) {
            ACTION_PAUSE -> id?.let(::pause)
            ACTION_DELETE -> id?.let(::delete)
        }
        if (loop?.isActive != true) loop = scope.launch { runLoop() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        while (true) {
            val next = OfflineDownloadStore.snapshot(this)
                .filter { it.status == OfflineDownload.STATUS_QUEUED }
                .minByOrNull { it.createdAt }
                ?: break
            currentId = next.id
            val job = scope.launch { download(next.id) }
            currentJob = job
            job.join()
            currentId = null
            currentJob = null
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun pause(id: String) {
        OfflineDownloadStore.modify(this, id) {
            if (it.isActive) it.copy(status = OfflineDownload.STATUS_PAUSED) else it
        }
        if (currentId == id) currentJob?.cancel()
        updateNotification()
    }

    private fun delete(id: String) {
        if (currentId == id) currentJob?.cancel()
        // Let the copy loop notice the cancellation before its file is removed.
        scope.launch {
            currentJob?.takeIf { currentId == id }?.join()
            OfflineDownloadStore.delete(this@OfflineDownloadService, id)
            updateNotification()
        }
    }

    private suspend fun download(id: String) {
        var stream: StreamSource = OfflineDownloadStore.get(this, id)?.stream ?: return
        OfflineDownloadStore.modify(this, id) { it.copy(status = OfflineDownload.STATUS_DOWNLOADING, error = null) }
        updateNotification()

        var linkRefreshes = 0
        var interruptions = 0
        var lastProgressWrite = 0L
        try {
            while (true) {
                waitForNetwork()
                val resolved = runCatching { streamRepository.resolveStreamForPlayback(stream) }.getOrNull()
                val url = resolved?.url?.trim().orEmpty()
                if (url.isBlank() || url.startsWith("magnet:", ignoreCase = true)) {
                    fail(id, getString(R.string.download_error_no_link))
                    return
                }
                val headers = BASE_HEADERS + resolved?.behaviorHints?.proxyHeaders?.request.orEmpty().safePlaybackHeaders()
                val current = OfflineDownloadStore.get(this, id) ?: return
                val outcome = downloader.download(
                    url = url,
                    headers = headers,
                    existingPath = current.filePath,
                    newPath = { contentType ->
                        val ext = offlineFileExtension(resolved?.behaviorHints?.filename, url, contentType)
                        File(OfflineDownloadStore.directory(this), offlineFileBaseName(current) + "." + ext).absolutePath
                    },
                    onStart = { path, total ->
                        OfflineDownloadStore.modify(this, id) { it.copy(filePath = path, totalBytes = if (total > 0) total else it.totalBytes) }
                        updateNotification()
                    },
                    onProgress = { bytes ->
                        val now = System.currentTimeMillis()
                        if (now - lastProgressWrite >= PROGRESS_WRITE_MS) {
                            lastProgressWrite = now
                            OfflineDownloadStore.modify(this, id) { it.copy(downloadedBytes = bytes) }
                            updateNotification()
                        }
                    },
                )
                when (outcome) {
                    is DownloadOutcome.Completed -> {
                        OfflineDownloadStore.modify(this, id) {
                            it.copy(
                                status = OfflineDownload.STATUS_DONE,
                                filePath = outcome.path,
                                downloadedBytes = outcome.bytes,
                                totalBytes = outcome.bytes,
                                error = null,
                            )
                        }
                        notifyFinished(id)
                        return
                    }
                    is DownloadOutcome.LinkExpired -> {
                        streamRepository.forgetResolvedStream(stream)
                        if (++linkRefreshes > MAX_LINK_REFRESHES) {
                            fail(id, getString(R.string.download_error_link_expired, outcome.code))
                            return
                        }
                        stream = OfflineDownloadStore.get(this, id)?.stream ?: return
                    }
                    is DownloadOutcome.Interrupted -> {
                        if (++interruptions > MAX_INTERRUPTIONS) {
                            fail(id, getString(R.string.download_error_network, outcome.reason))
                            return
                        }
                        delay(backoffMs(interruptions))
                    }
                    is DownloadOutcome.Unsupported -> {
                        fail(id, getString(R.string.download_error_unsupported))
                        return
                    }
                    is DownloadOutcome.Failed -> {
                        fail(id, getString(R.string.download_error_failed, outcome.reason))
                        return
                    }
                    DownloadOutcome.DiskFull -> {
                        fail(id, getString(R.string.download_error_disk_full))
                        return
                    }
                }
            }
        } catch (e: CancellationException) {
            // Paused or deleted: keep what is on disk so a resume continues from it.
            OfflineDownloadStore.get(this, id)?.filePath?.let { path ->
                val bytes = OfflineDownloadStore.partFile(path).length()
                OfflineDownloadStore.modify(this, id) { it.copy(downloadedBytes = bytes) }
            }
            throw e
        } finally {
            updateNotification()
        }
    }

    private fun fail(id: String, message: String) {
        OfflineDownloadStore.modify(this, id) { it.copy(status = OfflineDownload.STATUS_FAILED, error = message) }
    }

    /** Waits (up to a while) for a connection instead of burning retries while offline. */
    private suspend fun waitForNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        var waited = 0L
        while (waited < NETWORK_WAIT_MS) {
            val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities)
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) return
            delay(5_000L)
            waited += 5_000L
        }
    }

    private fun startInForeground() {
        ensureChannel(this)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type)
    }

    private fun updateNotification() {
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val list = OfflineDownloadStore.snapshot(this)
        val running = currentId?.let { id -> list.firstOrNull { it.id == id } }
        val waiting = list.count { it.status == OfflineDownload.STATUS_QUEUED && it.id != running?.id }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentTitle(running?.displayName ?: getString(R.string.download_notification_idle))
        if (running != null) {
            if (running.totalBytes > 0) {
                builder.setProgress(1000, (running.progress * 1000).toInt(), false)
                builder.setContentText(
                    getString(R.string.download_progress, formatBytes(running.downloadedBytes), formatBytes(running.totalBytes))
                )
            } else {
                builder.setProgress(0, 0, true)
            }
            if (waiting > 0) builder.setSubText(getString(R.string.download_notification_queued, waiting))
            val pause = Intent(this, OfflineDownloadService::class.java).setAction(ACTION_PAUSE).putExtra(EXTRA_ID, running.id)
            builder.addAction(0, getString(R.string.download_pause),
                PendingIntent.getService(this, running.id.hashCode(), pause, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setContentIntent(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        return builder.build()
    }

    private fun notifyFinished(id: String) {
        val download = OfflineDownloadStore.get(this, id) ?: return
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.download_notification_done))
            .setContentText(download.displayName)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setContentIntent(PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        runCatching { NotificationManagerCompat.from(this).notify(id.hashCode(), builder.build()) }
    }

    companion object {
        const val CHANNEL_ID = "offline_downloads"
        private const val NOTIFICATION_ID = 0x0D1A
        private const val ACTION_PAUSE = "com.arflix.tv.download.PAUSE"
        private const val ACTION_DELETE = "com.arflix.tv.download.DELETE"
        private const val EXTRA_ID = "id"
        private const val PROGRESS_WRITE_MS = 1_000L
        private const val MAX_LINK_REFRESHES = 3
        private const val MAX_INTERRUPTIONS = 8
        private const val NETWORK_WAIT_MS = 10 * 60_000L
        private val BASE_HEADERS = mapOf(
            "Accept" to "*/*",
            "User-Agent" to OkHttpProvider.userAgent,
        )

        /** Downloads exist only in builds that turn them on (the GitHub APK), on phones and tablets. */
        val isAvailable: Boolean get() = BuildConfig.OFFLINE_DOWNLOADS_ENABLED

        internal fun backoffMs(failures: Int): Long = (2_000L shl failures.coerceIn(0, 4)).coerceAtMost(30_000L)

        fun ensureChannel(context: Context) {
            NotificationManagerCompat.from(context).createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.download_channel_name))
                    .build()
            )
        }

        /** Queues [download] (replacing an earlier download of the same title) and starts the service. */
        fun enqueue(context: Context, download: OfflineDownload): Boolean {
            OfflineDownloadStore.upsert(context, download.copy(status = OfflineDownload.STATUS_QUEUED))
            return start(context)
        }

        /** Puts a paused or failed download back in the queue; it continues from its partial file. */
        fun resume(context: Context, id: String): Boolean {
            OfflineDownloadStore.modify(context, id) {
                if (it.status == OfflineDownload.STATUS_DONE) it
                else it.copy(status = OfflineDownload.STATUS_QUEUED, error = null)
            }
            return start(context)
        }

        fun pause(context: Context, id: String) {
            val download = OfflineDownloadStore.get(context, id) ?: return
            if (download.status == OfflineDownload.STATUS_DOWNLOADING) {
                runCatching {
                    context.startService(Intent(context, OfflineDownloadService::class.java).setAction(ACTION_PAUSE).putExtra(EXTRA_ID, id))
                }
            } else {
                OfflineDownloadStore.modify(context, id) {
                    if (it.isActive) it.copy(status = OfflineDownload.STATUS_PAUSED) else it
                }
            }
        }

        fun delete(context: Context, id: String) {
            val download = OfflineDownloadStore.get(context, id) ?: return
            if (download.status == OfflineDownload.STATUS_DOWNLOADING) {
                runCatching {
                    context.startService(Intent(context, OfflineDownloadService::class.java).setAction(ACTION_DELETE).putExtra(EXTRA_ID, id))
                }.onFailure { OfflineDownloadStore.delete(context, id) }
            } else {
                OfflineDownloadStore.delete(context, id)
            }
        }

        /** Must run while the app is in the foreground on Android 12+. */
        private fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, OfflineDownloadService::class.java))
            true
        } catch (e: Exception) {
            false
        }

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1L shl 30 -> String.format(java.util.Locale.getDefault(), "%.1f GB", bytes / (1L shl 30).toDouble())
            bytes >= 1L shl 20 -> String.format(java.util.Locale.getDefault(), "%.0f MB", bytes / (1L shl 20).toDouble())
            else -> String.format(java.util.Locale.getDefault(), "%.0f KB", bytes / 1024.0)
        }
    }
}
