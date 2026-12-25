package com.arflix.tv.ui.screens.downloads

import android.content.Context
import android.net.ConnectivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.arflix.tv.R
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.download.OfflineDownload
import com.arflix.tv.download.OfflineDownloadGroup
import com.arflix.tv.download.OfflineDownloadService
import com.arflix.tv.download.OfflineDownloadService.Companion.formatBytes
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.download.fileBytes
import com.arflix.tv.download.groupOfflineDownloads
import com.arflix.tv.download.matches
import com.arflix.tv.ui.components.LocalBottomBarInset
import com.arflix.tv.ui.components.MobileEmptyState
import com.arflix.tv.ui.components.MobilePillButton
import com.arflix.tv.ui.screens.watchlist.LibraryPicker
import com.arflix.tv.ui.screens.watchlist.LibraryPickerOption
import com.arflix.tv.ui.screens.watchlist.TvLibraryDialog
import com.arflix.tv.ui.skin.resolveAccentColor
import com.arflix.tv.ui.theme.ErrorRed
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.LocalDeviceType
import com.arflix.tv.util.tr
import java.io.File

/** Finished, and its file is still where it was saved. Reads the disk. */
internal fun OfflineDownload.isPlayable(): Boolean =
    status == OfflineDownload.STATUS_DONE && filePath?.let { File(it).exists() } == true

/**
 * The profile's downloads in the Library: the storage they take, what is still arriving, and what
 * is ready, with a series' episodes together. Works without a connection.
 */
@Composable
fun DownloadsContent(
    profileId: String,
    onPlay: (OfflineDownload) -> Unit,
    modifier: Modifier = Modifier,
    query: String = "",
) {
    val context = LocalContext.current
    val all by OfflineDownloadStore.downloads(context).collectAsState()
    val mine = remember(all, profileId) { all.filter { it.profileId == profileId } }
    val shown = remember(mine, query) { mine.filter { it.matches(query) } }
    val inProgress = shown.filter { it.status != OfflineDownload.STATUS_DONE }
    var type by rememberSaveable { mutableStateOf<MediaType?>(null) }
    val onDevice = remember(shown, type) {
        groupOfflineDownloads(shown.filter { it.status == OfflineDownload.STATUS_DONE && (type == null || it.mediaType == type) })
    }
    val hasFinished = shown.any { it.status == OfflineDownload.STATUS_DONE }
    var expanded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    // A download can be deleted from elsewhere while it is selected.
    val selection = mine.filter { it.id in picked }

    fun stopSelecting() { selecting = false; picked = emptyList() }
    fun toggle(downloads: List<OfflineDownload>) {
        val ids = downloads.map { it.id }
        picked = if (picked.containsAll(ids)) picked - ids.toSet() else (picked + ids).distinct()
    }
    fun select(downloads: List<OfflineDownload>) { selecting = true; picked = downloads.map { it.id } }

    BackHandler(selecting) { stopSelecting() }

    if (mine.isEmpty() || shown.isEmpty()) {
        Box(modifier.fillMaxWidth().padding(bottom = LocalBottomBarInset.current), contentAlignment = Alignment.Center) {
            MobileEmptyState(
                icon = if (mine.isEmpty()) Icons.Default.Download else Icons.Outlined.Search,
                title = stringResource(if (mine.isEmpty()) R.string.downloads_empty else R.string.downloads_none_match),
                message = if (mine.isEmpty()) stringResource(R.string.downloads_empty_hint) else null,
                actionLabel = null,
                onAction = null,
            )
        }
        return
    }

    val selectButton: @Composable () -> Unit = {
        TextAction(
            label = if (selecting) tr("Done") else stringResource(R.string.downloads_select),
            modifier = Modifier.testTag("downloads-select"),
            onClick = { if (selecting) stopSelecting() else selecting = true },
        )
    }
    Column(modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp + if (selecting) 0.dp else LocalBottomBarInset.current),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item("storage", contentType = "storage") { StorageMeter(mine) }
            if (inProgress.isNotEmpty()) {
                item("in-progress", contentType = "heading") {
                    // Something must always lead to Select, or an unwanted download could not be removed.
                    SectionHeading(stringResource(R.string.downloads_in_progress)) { if (!hasFinished) selectButton() }
                }
                items(inProgress, key = { it.id }, contentType = { "download" }) { download ->
                    DownloadProgressRow(
                        download,
                        selected = (download.id in picked).takeIf { selecting },
                        onSelect = { toggle(listOf(download)) },
                        onLongPress = { select(listOf(download)) },
                    )
                }
            }
            if (hasFinished) {
                item("on-device", contentType = "heading") {
                    SectionHeading(stringResource(R.string.downloads_on_device)) {
                        LibraryPicker(
                            options = listOf(
                                LibraryPickerOption("", stringResource(R.string.search_filter_all)),
                                LibraryPickerOption(MediaType.MOVIE.name, stringResource(R.string.movies)),
                                LibraryPickerOption(MediaType.TV.name, stringResource(R.string.series)),
                            ),
                            selectedId = type?.name.orEmpty(),
                            fontSize = 14.sp,
                            onSelect = { id -> type = MediaType.entries.firstOrNull { it.name == id } },
                        )
                        Spacer(Modifier.width(10.dp))
                        selectButton()
                    }
                }
                items(onDevice, key = { it.key }, contentType = { "group" }) { group ->
                    DownloadGroupRows(
                        group,
                        expanded = group.key in expanded,
                        onExpand = { expanded = if (group.key in expanded) expanded - group.key else expanded + group.key },
                        picked = picked.takeIf { selecting },
                        onSelect = ::toggle,
                        onLongPress = ::select,
                        onPlay = onPlay,
                    )
                }
            }
        }
        if (selecting) {
            MobilePillButton(
                if (selection.isEmpty()) stringResource(R.string.downloads_delete_hint)
                else stringResource(R.string.downloads_delete_count, selection.size, formatBytes(selection.sumOf { it.downloadedBytes })),
                filled = selection.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp + LocalBottomBarInset.current).testTag("downloads-delete"),
                onClick = { if (selection.isNotEmpty()) confirmDelete = true },
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = Color(0xFF171717),
            titleContentColor = Color.White,
            textContentColor = Color.LightGray,
            title = { Text(stringResource(R.string.downloads_delete_confirm)) },
            text = { Text(selection.joinToString("\n") { it.displayName }, maxLines = 8, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    selection.forEach { OfflineDownloadService.delete(context, it.id) }
                    confirmDelete = false
                    stopSelecting()
                }) { Text(stringResource(R.string.download_delete), color = Pink) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.download_cancel), color = Color.White) }
            }
        )
    }
}

@Composable
private fun StorageMeter(downloads: List<OfflineDownload>) {
    val context = LocalContext.current
    val used = downloads.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
    val directory = remember { OfflineDownloadStore.directory(context) }
    val free = remember(used) { directory.usableSpace }
    val total = remember { directory.totalSpace }
    val accent = resolveAccentColor(Color.White)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.downloads_used, formatBytes(used)), color = TextPrimary, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.downloads_free, formatBytes(free)), color = TextSecondary, fontSize = 13.sp)
        }
        if (total > 0) {
            StorageBar(used, free, total, Modifier.fillMaxWidth().height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                StorageLegend(accent, stringResource(R.string.downloads_title))
                StorageLegend(OtherAppsGrey, stringResource(R.string.downloads_storage_other))
            }
        }
    }
}

/** Downloads, other apps and free space of the device as one bar. */
@Composable
internal fun StorageBar(used: Long, free: Long, total: Long, modifier: Modifier = Modifier) {
    if (total <= 0) return
    val mine = (used.toFloat() / total).coerceIn(0f, 1f)
    val other = ((total - free - used).toFloat() / total).coerceIn(0f, 1f - mine)
    Row(
        modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.12f)),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // A few hundred MB on a large device would otherwise be thinner than a pixel.
        if (used > 0) Box(Modifier.weight(mine.coerceAtLeast(0.01f)).fillMaxHeight().background(resolveAccentColor(Color.White)))
        if (other > 0f) Box(Modifier.weight(other).fillMaxHeight().background(OtherAppsGrey))
        (1f - mine - other).let { if (it > 0f) Spacer(Modifier.weight(it)) }
    }
}

@Composable
private fun StorageLegend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, color = TextSecondary, fontSize = 12.sp)
    }
}

@Composable
private fun SectionHeading(title: String, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        trailing()
    }
}

/** A download that is not finished: its progress, and the one button that moves it along. */
@Composable
internal fun DownloadProgressRow(
    download: OfflineDownload,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    onSelect: () -> Unit = {},
    onLongPress: () -> Unit = {},
) {
    val context = LocalContext.current
    val failed = download.status == OfflineDownload.STATUS_FAILED
    DownloadRow(
        title = download.displayName,
        subtitle = progressLine(download),
        posterUrl = download.posterUrl,
        modifier = modifier.testTag("download-${download.id}"),
        subtitleColor = if (failed) ErrorRed else TextSecondary,
        progress = download.progress.takeIf { !failed && download.totalBytes > 0 },
        selected = selected,
        onClick = if (selected != null) onSelect else null,
        onLongPress = onLongPress,
    ) {
        when {
            download.isActive -> RoundAction(Icons.Default.Pause, stringResource(R.string.download_pause)) {
                OfflineDownloadService.pause(context, download.id)
            }
            failed -> RoundAction(Icons.Default.Refresh, stringResource(R.string.download_retry)) {
                OfflineDownloadService.resume(context, download.id)
            }
            else -> RoundAction(Icons.Default.Download, stringResource(R.string.download_resume)) {
                OfflineDownloadService.resume(context, download.id)
            }
        }
    }
}

@Composable
private fun DownloadGroupRows(
    group: OfflineDownloadGroup,
    expanded: Boolean,
    onExpand: () -> Unit,
    picked: List<String>?,
    onSelect: (List<OfflineDownload>) -> Unit,
    onLongPress: (List<OfflineDownload>) -> Unit,
    onPlay: (OfflineDownload) -> Unit,
) {
    val single = group.downloads.singleOrNull()
    // The files can only change along with the list, so the disk is read once per list.
    val playable = remember(group) { group.downloads.filter { it.isPlayable() }.map { it.id }.toSet() }
    val selected = picked?.let { ids -> group.downloads.all { it.id in ids } }
    val missing = single != null && single.id !in playable
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DownloadRow(
            title = single?.displayName ?: group.title,
            subtitle = when {
                missing -> stringResource(R.string.download_file_missing)
                single != null -> listOfNotNull(formatBytes(group.bytes), single.sourceLabel.takeIf { it.isNotBlank() }).joinToString(" · ")
                else -> pluralStringResource(R.plurals.downloads_episode_count, group.downloads.size, group.downloads.size) +
                    " · " + formatBytes(group.bytes)
            },
            posterUrl = group.posterUrl,
            subtitleColor = if (missing) ErrorRed else TextSecondary,
            modifier = Modifier.testTag("download-group-${group.key}"),
            selected = selected,
            onClick = when {
                picked != null -> ({ onSelect(group.downloads) })
                single == null -> onExpand
                missing -> null
                else -> ({ onPlay(single) })
            },
            onLongPress = { onLongPress(group.downloads) },
        ) {
            if (single == null) Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = TextPrimary,
                modifier = Modifier.padding(12.dp).size(24.dp).rotate(if (expanded) 180f else 0f))
            else if (!missing) RoundAction(Icons.Default.PlayArrow, stringResource(R.string.download_play)) { onPlay(single) }
        }
        if (single == null && expanded) group.downloads.forEach { episode ->
            EpisodeRow(
                episode,
                playable = episode.id in playable,
                selected = picked?.contains(episode.id),
                onClick = when {
                    picked != null -> ({ onSelect(listOf(episode)) })
                    episode.id in playable -> ({ onPlay(episode) })
                    else -> null
                },
                onLongPress = { onLongPress(listOf(episode)) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    episode: OfflineDownload,
    playable: Boolean,
    selected: Boolean?,
    onClick: (() -> Unit)?,
    onLongPress: () -> Unit,
) {
    val name = episode.displayName.removePrefix(episode.title).removePrefix(" · ").ifBlank { episode.title }
    Row(
        Modifier.fillMaxWidth().padding(start = 64.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .combinedClickable(onLongClick = onLongPress, onClick = { onClick?.invoke() })
            .testTag("download-${episode.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, color = TextPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(
            if (playable) formatBytes(episode.fileBytes) else stringResource(R.string.download_status_failed),
            color = if (playable) TextSecondary else ErrorRed, fontSize = 12.sp, modifier = Modifier.padding(start = 10.dp),
        )
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (selected != null) SelectionMark(selected, name)
            else if (playable) Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.download_play),
                tint = TextPrimary, modifier = Modifier.size(20.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadRow(
    title: String,
    subtitle: String,
    posterUrl: String?,
    modifier: Modifier = Modifier,
    subtitleColor: Color = TextSecondary,
    progress: Float? = null,
    selected: Boolean? = null,
    onClick: (() -> Unit)?,
    onLongPress: () -> Unit,
    action: @Composable () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .combinedClickable(onLongClick = onLongPress, onClick = { onClick?.invoke() }),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AsyncImage(
            model = posterUrl?.takeIf { it.isNotBlank() },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(52.dp, 78.dp).clip(RoundedCornerShape(6.dp)).background(Color.White.copy(alpha = 0.08f)),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = TextPrimary, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = subtitleColor, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (progress != null) DownloadProgressBar(progress)
        }
        if (selected != null) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { SelectionMark(selected, title) }
        else action()
    }
}

@Composable
internal fun DownloadProgressBar(progress: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f))) {
        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(resolveAccentColor(Color.White)))
    }
}

/** Shows whether a row is selected; the row itself takes the tap. */
@Composable
private fun SelectionMark(selected: Boolean, title: String) {
    val label = stringResource(R.string.downloads_select_item, title)
    Box(
        Modifier.size(24.dp).clip(CircleShape)
            .background(if (selected) Color.White else Color.Transparent)
            .border(2.dp, TextPrimary, CircleShape)
            .semantics { contentDescription = label; this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun RoundAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.1f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = TextPrimary, modifier = Modifier.size(22.dp)) }
}

@Composable
private fun TextAction(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun statusLabel(download: OfflineDownload): String = stringResource(
    when (download.status) {
        OfflineDownload.STATUS_QUEUED -> R.string.download_status_queued
        OfflineDownload.STATUS_DOWNLOADING -> R.string.download_status_downloading
        OfflineDownload.STATUS_PAUSED -> R.string.download_status_paused
        else -> R.string.download_status_failed
    }
)

@Composable
internal fun progressLine(download: OfflineDownload): String {
    val size = when {
        download.totalBytes > 0 -> stringResource(R.string.download_progress, formatBytes(download.downloadedBytes), formatBytes(download.totalBytes))
        download.downloadedBytes > 0 -> formatBytes(download.downloadedBytes)
        else -> null
    }
    return listOfNotNull(statusLabel(download), size, download.error).joinToString(" · ")
}

private val OtherAppsGrey = Color(0xFF6B6C70)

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
    val details: @Composable () -> Unit = {
        Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
        Text(stream.source, color = Color.LightGray, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(
            if (size != null && size > 0) stringResource(R.string.download_confirm_size, formatBytes(size), formatBytes(free))
            else stringResource(R.string.download_confirm_size_unknown, formatBytes(free)),
            color = Color.LightGray,
        )
        if (metered) Text(stringResource(R.string.download_confirm_metered), color = Pink)
        if (alreadyDownloaded) Text(stringResource(R.string.download_confirm_replace), color = Color.LightGray)
    }
    if (!LocalDeviceType.current.isTouchDevice()) {
        TvLibraryDialog(stringResource(R.string.download_confirm_title), stringResource(R.string.download_confirm_start),
            onConfirm, onDismiss, focusConfirm = true) { details() }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF171717),
        titleContentColor = Color.White,
        textContentColor = Color.LightGray,
        title = { Text(stringResource(R.string.download_confirm_title)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { details() } },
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
