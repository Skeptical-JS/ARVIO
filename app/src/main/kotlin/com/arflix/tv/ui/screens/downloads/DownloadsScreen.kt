package com.arflix.tv.ui.screens.downloads

import android.content.Context
import android.net.ConnectivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.arflix.tv.R
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.download.OfflineDownload
import com.arflix.tv.download.OfflineDownloadService
import com.arflix.tv.download.OfflineDownloadService.Companion.formatBytes
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.ui.components.LocalBottomBarInset
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.ui.theme.appBackgroundDark
import java.io.File

/**
 * The current profile's downloads: progress while they run, and Play once they are on the
 * device. Works without a connection: nothing here needs the network.
 */
@Composable
fun DownloadsScreen(
    profileId: String,
    onPlay: (OfflineDownload) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(appBackgroundDark())
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = TextPrimary)
            }
            Text(
                text = stringResource(R.string.downloads_title),
                style = ArflixTypography.heroTitle.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
                color = TextPrimary
            )
        }
        DownloadsContent(
            profileId = profileId,
            onPlay = onPlay,
            modifier = Modifier.weight(1f),
            horizontalPadding = 16.dp
        )
    }
}

/**
 * The profile's downloads with the storage they take: used by [DownloadsScreen] and by the
 * Library's Downloads tab.
 */
@Composable
fun DownloadsContent(
    profileId: String,
    onPlay: (OfflineDownload) -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 0.dp,
) {
    val context = LocalContext.current
    val all by OfflineDownloadStore.downloads(context).collectAsState()
    val downloads = remember(all, profileId) { all.filter { it.profileId == profileId } }
    var confirmDelete by remember { mutableStateOf<OfflineDownload?>(null) }

    Column(modifier = modifier.fillMaxWidth()) {
        val free = remember(all) { OfflineDownloadStore.directory(context).usableSpace }
        Text(
            text = stringResource(
                R.string.downloads_storage,
                formatBytes(downloads.sumOf { it.downloadedBytes }),
                formatBytes(free)
            ),
            style = ArflixTypography.caption.copy(fontSize = 12.sp),
            color = TextSecondary,
            modifier = Modifier.padding(start = horizontalPadding, end = horizontalPadding, bottom = 8.dp)
        )
        if (downloads.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Default.Download, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.downloads_empty), color = TextPrimary, style = ArflixTypography.body)
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.downloads_empty_hint),
                    color = TextSecondary,
                    style = ArflixTypography.caption,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = horizontalPadding, end = horizontalPadding, top = 4.dp,
                    bottom = 16.dp + LocalBottomBarInset.current
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(downloads, key = { it.id }) { download ->
                    DownloadRow(
                        download = download,
                        onPlay = { onPlay(download) },
                        onPause = { OfflineDownloadService.pause(context, download.id) },
                        onResume = { OfflineDownloadService.resume(context, download.id) },
                        onDelete = { confirmDelete = download }
                    )
                }
            }
        }
    }

    confirmDelete?.let { download ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            containerColor = Color(0xFF171717),
            titleContentColor = Color.White,
            textContentColor = Color.LightGray,
            title = { Text(stringResource(R.string.download_delete_confirm)) },
            text = { Text(download.displayName) },
            confirmButton = {
                TextButton(onClick = {
                    OfflineDownloadService.delete(context, download.id)
                    confirmDelete = null
                }) { Text(stringResource(R.string.download_delete), color = Pink) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(stringResource(R.string.download_cancel), color = Color.White)
                }
            }
        )
    }
}

@Composable
private fun DownloadRow(
    download: OfflineDownload,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val fileMissing = download.status == OfflineDownload.STATUS_DONE &&
        download.filePath?.let { !File(it).exists() } != false
    val playable = download.status == OfflineDownload.STATUS_DONE && !fileMissing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .clickable(enabled = playable, onClick = onPlay)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(78.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.08f))
        ) {
            if (!download.posterUrl.isNullOrBlank()) {
                AsyncImage(
                    model = download.posterUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = download.displayName,
                style = ArflixTypography.body.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = statusLine(download, fileMissing),
                style = ArflixTypography.caption.copy(fontSize = 12.sp),
                color = if (download.status == OfflineDownload.STATUS_FAILED || fileMissing) Pink else TextSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            if (download.isActive || download.status == OfflineDownload.STATUS_PAUSED) {
                Spacer(Modifier.height(6.dp))
                if (download.totalBytes > 0) {
                    LinearProgressIndicator(
                        progress = { download.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = Pink,
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )
                } else if (download.status == OfflineDownload.STATUS_DOWNLOADING) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = Pink,
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        when {
            playable -> IconButton(onClick = onPlay) {
                Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.download_play), tint = TextPrimary)
            }
            download.isActive -> IconButton(onClick = onPause) {
                Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.download_pause), tint = TextPrimary)
            }
            download.status == OfflineDownload.STATUS_PAUSED -> IconButton(onClick = onResume) {
                Icon(Icons.Default.Download, contentDescription = stringResource(R.string.download_resume), tint = TextPrimary)
            }
            download.status == OfflineDownload.STATUS_FAILED -> IconButton(onClick = onResume) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.download_retry), tint = TextPrimary)
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.download_delete), tint = TextSecondary)
        }
    }
}

@Composable
private fun statusLine(download: OfflineDownload, fileMissing: Boolean): String {
    if (fileMissing) return stringResource(R.string.download_file_missing)
    val status = stringResource(
        when (download.status) {
            OfflineDownload.STATUS_QUEUED -> R.string.download_status_queued
            OfflineDownload.STATUS_DOWNLOADING -> R.string.download_status_downloading
            OfflineDownload.STATUS_PAUSED -> R.string.download_status_paused
            OfflineDownload.STATUS_DONE -> R.string.download_status_done
            else -> R.string.download_status_failed
        }
    )
    val size = when {
        download.status == OfflineDownload.STATUS_DONE -> formatBytes(download.totalBytes.takeIf { it > 0 } ?: download.downloadedBytes)
        download.totalBytes > 0 -> stringResource(R.string.download_progress, formatBytes(download.downloadedBytes), formatBytes(download.totalBytes))
        download.downloadedBytes > 0 -> formatBytes(download.downloadedBytes)
        else -> null
    }
    return listOfNotNull(status, size, download.sourceLabel.takeIf { it.isNotBlank() }, download.error)
        .joinToString(" · ")
}

/**
 * Asks before a download starts, with its size and the free space, and warns on mobile data.
 * [alreadyDownloaded] says that a download of the same title will be replaced.
 */
@Composable
fun DownloadConfirmDialog(
    stream: StreamSource,
    title: String,
    alreadyDownloaded: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val free = remember { OfflineDownloadStore.directory(context).usableSpace }
    val size = stream.sizeBytes ?: stream.behaviorHints?.videoSize
    val metered = remember { isMetered(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF171717),
        titleContentColor = Color.White,
        textContentColor = Color.LightGray,
        title = { Text(stringResource(R.string.download_confirm_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
                Text(stream.source, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    if (size != null && size > 0) stringResource(R.string.download_confirm_size, formatBytes(size), formatBytes(free))
                    else stringResource(R.string.download_confirm_size_unknown, formatBytes(free))
                )
                if (metered) Text(stringResource(R.string.download_confirm_metered), color = Pink)
                if (alreadyDownloaded) Text(stringResource(R.string.download_confirm_replace))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.download_confirm_start), color = Pink) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.download_cancel), color = Color.White) }
        }
    )
}

private fun isMetered(context: Context): Boolean =
    runCatching { context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true }.getOrDefault(false)
