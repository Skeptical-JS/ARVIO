package com.arflix.tv.ui.screens.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.arflix.tv.R
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.download.OfflineDownload
import com.arflix.tv.download.OfflineDownloadService
import com.arflix.tv.download.OfflineDownloadService.Companion.formatBytes
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.download.episodeCode
import com.arflix.tv.download.fileBytes
import com.arflix.tv.download.groupOfflineDownloads
import com.arflix.tv.ui.components.MobileEmptyState
import com.arflix.tv.ui.screens.watchlist.TvLibraryButton
import com.arflix.tv.ui.screens.watchlist.TvLibraryDialog
import com.arflix.tv.ui.screens.watchlist.TvTitle
import com.arflix.tv.ui.screens.watchlist.asMediaItem
import com.arflix.tv.ui.screens.watchlist.watchlistLogoKey
import com.arflix.tv.ui.skin.resolveAccentColor
import com.arflix.tv.ui.theme.ErrorRed
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary

/** A row of the list: one unfinished download, or a finished film or series. */
private data class TvEntry(val key: String, val downloads: List<OfflineDownload>, val finished: Boolean) {
    val first get() = downloads.first()
}

/**
 * Downloads on TV: the list on the left, and what the highlighted one offers on the right.
 * [startAt] is a download to highlight first. [focusOutside] says that the tabs or the top bar have
 * the focus, so a list that changes by itself does not take it from them.
 */
@Composable
internal fun TvDownloadsContent(
    profileId: String,
    startAt: String?,
    logos: Map<String, String>,
    ensureLogo: (MediaItem) -> Unit,
    onBackdrop: (String?) -> Unit,
    focusOutside: () -> Boolean,
    onExitUp: () -> Unit,
    onPlay: (OfflineDownload) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val all by OfflineDownloadStore.downloads(context).collectAsState()
    val mine = remember(all, profileId) { all.filter { it.profileId == profileId } }
    val waiting = mine.filter { it.status != OfflineDownload.STATUS_DONE }.map { TvEntry(it.id, listOf(it), false) }
    val finished = remember(mine) {
        groupOfflineDownloads(mine.filter { it.status == OfflineDownload.STATUS_DONE }).map { TvEntry(it.key, it.downloads, true) }
    }
    val entries = waiting + finished
    var selectedKey by rememberSaveable { mutableStateOf(startAt) }
    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    // A download that finishes moves into its film or series; a deleted one hands over to its neighbour.
    val selected = entries.firstOrNull { it.key == selectedKey }
        ?: entries.firstOrNull { entry -> entry.downloads.any { it.id == selectedKey } }
        ?: entries.getOrNull(selectedIndex.coerceAtMost(entries.lastIndex))
    var hasFocus by remember { mutableStateOf(false) }
    var inDetail by remember { mutableStateOf(false) }
    // Coming back from the player lands on the list again.
    var played by rememberSaveable { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<List<OfflineDownload>>(emptyList()) }
    val row = remember { FocusRequester() }
    val action = remember { FocusRequester() }

    LaunchedEffect(selected?.key) {
        withFrameNanos { }
        withFrameNanos { }
        if (hasFocus || focusOutside()) return@LaunchedEffect
        if (selected == null) onExitUp() else runCatching { row.requestFocus() }
    }
    LaunchedEffect(Unit) {
        if (!played && startAt == null) return@LaunchedEffect
        for (attempt in 0 until 20) {
            withFrameNanos { }
            runCatching { row.requestFocus() }
            if (hasFocus) break
        }
        played = false
    }
    LaunchedEffect(selected?.key) {
        onBackdrop(selected?.first?.let { it.backdropUrl ?: it.posterUrl })
        selected?.first?.asMediaItem()?.let(ensureLogo)
    }
    BackHandler(inDetail && selected != null) { runCatching { row.requestFocus() } }

    if (selected == null) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            MobileEmptyState(icon = Icons.Default.Download, title = stringResource(R.string.downloads_empty),
                message = stringResource(R.string.downloads_empty_hint_tv), actionLabel = null, onAction = null)
        }
        return
    }

    Row(modifier.fillMaxWidth().onFocusChanged { hasFocus = it.hasFocus }, horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        LazyColumn(Modifier.width(290.dp).fillMaxHeight().offset(x = (-6).dp).testTag("downloads-tv-list"),
            contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable fun Entry(entry: TvEntry) = TvDownloadRow(
                entry, selected = entry.key == selected.key,
                modifier = Modifier.testTag("download-tv-${entry.key}")
                    .then(if (entry.key == selected.key) Modifier.focusRequester(row) else Modifier)
                    .focusProperties { end = action },
                onFocused = { selectedKey = entry.key; selectedIndex = entries.indexOf(entry) },
                onClick = { runCatching { action.requestFocus() } })
            if (waiting.isNotEmpty()) {
                item("in-progress", contentType = "heading") { TvHeading(stringResource(R.string.downloads_in_progress)) }
                items(waiting, key = { it.key }, contentType = { "row" }) { Entry(it) }
            }
            if (finished.isNotEmpty()) {
                item("on-device", contentType = "heading") { TvHeading(stringResource(R.string.downloads_on_device)) }
                items(finished, key = { it.key }, contentType = { "row" }) { Entry(it) }
            }
        }
        TvDownloadDetail(
            selected, logos[watchlistLogoKey(selected.first.asMediaItem())], action,
            Modifier.weight(1f).fillMaxHeight().padding(top = 40.dp).focusProperties { start = row }
                .onFocusChanged { inDetail = it.hasFocus }.testTag("downloads-tv-detail"),
            leftwards = row,
            onPlay = { played = true; onPlay(it) },
            onDelete = { deleting = it },
        )
    }

    if (deleting.isNotEmpty()) TvLibraryDialog(
        title = stringResource(R.string.downloads_delete_confirm),
        confirm = stringResource(R.string.downloads_delete_count, deleting.size, formatBytes(deleting.sumOf { it.downloadedBytes })),
        focusConfirm = false,
        onConfirm = {
            // The buttons go away with the download: be on the list, which is still there.
            if (deleting.containsAll(selected.downloads)) runCatching { row.requestFocus() }
            else runCatching { action.requestFocus() }
            deleting.forEach { OfflineDownloadService.delete(context, it.id) }
            deleting = emptyList()
        },
        onDismiss = { deleting = emptyList() },
    ) {
        Text(deleting.joinToString("\n") { it.displayName }, color = TextSecondary, fontSize = 13.sp, lineHeight = 18.sp,
            maxLines = 6, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TvHeading(text: String) =
    Text(text, color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp, top = 5.dp, bottom = 2.dp))

@Composable
private fun TvDownloadRow(entry: TvEntry, selected: Boolean, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val accent = resolveAccentColor(Color.White)
    val ink = if (focused && accent.luminance() > 0.4f) Color.Black else TextPrimary
    val download = entry.first
    val failed = download.status == OfflineDownload.STATUS_FAILED
    Row(
        modifier.fillMaxWidth().height(52.dp).onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
            .clip(RoundedCornerShape(9.dp))
            .background(if (focused) accent else if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick).padding(start = 6.dp, end = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        AsyncImage(download.posterUrl, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(28.dp, 42.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.08f)))
        Column(Modifier.weight(1f)) {
            Text(download.title, color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val count = entry.downloads.size
            val code = episodeCode(download.displaySeason, download.displayEpisode)
            Text(
                when {
                    !entry.finished -> listOfNotNull(code, statusLabel(download),
                        "${(download.progress * 100).toInt()}%".takeIf { !failed && download.totalBytes > 0 }).joinToString(" · ")
                    code != null -> pluralStringResource(R.plurals.downloads_episode_count, count, count) + " · " + formatBytes(entry.downloads.sumOf { it.fileBytes })
                    else -> formatBytes(download.fileBytes)
                },
                color = ink.copy(alpha = 0.76f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!entry.finished) Icon(
            when (download.status) {
                OfflineDownload.STATUS_FAILED -> Icons.Default.PriorityHigh
                OfflineDownload.STATUS_PAUSED -> Icons.Default.Pause
                OfflineDownload.STATUS_QUEUED -> Icons.Outlined.Schedule
                else -> Icons.Default.Download
            }, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun TvDownloadDetail(
    entry: TvEntry,
    logo: String?,
    action: FocusRequester,
    modifier: Modifier,
    leftwards: FocusRequester,
    onPlay: (OfflineDownload) -> Unit,
    onDelete: (List<OfflineDownload>) -> Unit,
) {
    val context = LocalContext.current
    val download = entry.first
    val failed = download.status == OfflineDownload.STATUS_FAILED
    // The files can only change along with the list, so the disk is read once per list.
    val playable = remember(entry.downloads, entry.finished) { if (entry.finished) entry.downloads.filter { it.isPlayable() } else emptyList() }
    val series = entry.finished && download.displayEpisode != null
    val count = entry.downloads.size
    Column(modifier, verticalArrangement = Arrangement.spacedBy(13.dp)) {
        TvTitle(download.title, logo)
        Text(
            when {
                !entry.finished -> progressLine(download)
                playable.isEmpty() -> stringResource(R.string.download_file_missing)
                series -> pluralStringResource(R.plurals.downloads_episode_count, count, count) + " · " + formatBytes(entry.downloads.sumOf { it.fileBytes })
                else -> listOf(formatBytes(download.fileBytes), download.sourceLabel).filter { it.isNotBlank() }.joinToString(" · ")
            },
            color = if (failed || (entry.finished && playable.isEmpty())) ErrorRed else TextPrimary,
            fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (!entry.finished) download.displayName.removePrefix(download.title).removePrefix(" · ").takeIf { it.isNotBlank() }?.let {
            Text(it, color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!entry.finished && !failed && download.totalBytes > 0) DownloadProgressBar(download.progress, Modifier.width(430.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // One button that changes its meaning, so the focus stays on it when a download starts or ends.
            val primary: Triple<String, ImageVector, () -> Unit>? = when {
                entry.finished -> playable.firstOrNull()?.let { episode ->
                    val code = episodeCode(episode.displaySeason, episode.displayEpisode)
                    Triple(if (code == null) stringResource(R.string.download_play) else stringResource(R.string.download_play_episode, code),
                        Icons.Default.PlayArrow) { onPlay(episode) }
                }
                download.isActive -> Triple(stringResource(R.string.download_pause), Icons.Default.Pause) { OfflineDownloadService.pause(context, download.id) }
                failed -> Triple(stringResource(R.string.download_retry), Icons.Default.Refresh) { OfflineDownloadService.resume(context, download.id); Unit }
                else -> Triple(stringResource(R.string.download_resume), Icons.Default.Download) { OfflineDownloadService.resume(context, download.id); Unit }
            }
            primary?.let { (label, icon, run) ->
                TvLibraryButton(label, Modifier.focusRequester(action).focusProperties { start = leftwards }.testTag("downloads-tv-primary"), icon = icon, onClick = run)
            }
            TvLibraryButton(
                stringResource(if (entry.finished) R.string.download_delete else R.string.download_cancel_download),
                (if (primary == null) Modifier.focusRequester(action).focusProperties { start = leftwards } else Modifier).testTag("downloads-tv-delete"),
                icon = Icons.Outlined.Delete, onClick = { onDelete(entry.downloads) })
        }
        if (series) LazyColumn(Modifier.weight(1f).testTag("downloads-tv-episodes"), contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp)) {
            items(entry.downloads, key = { it.id }, contentType = { "episode" }) { episode ->
                TvEpisodeRow(episode, episode in playable, leftwards, { onPlay(episode) }, { onDelete(listOf(episode)) })
            }
        }
    }
}

@Composable
private fun TvEpisodeRow(episode: OfflineDownload, playable: Boolean, leftwards: FocusRequester, onPlay: () -> Unit, onDelete: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    var deleteFocused by remember { mutableStateOf(false) }
    val accent = resolveAccentColor(Color.White)
    val bright = if (accent.luminance() > 0.4f) Color.Black else Color.White
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.14f)))
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).height(36.dp).focusProperties { start = leftwards }.onFocusChanged { focused = it.isFocused }
                    .clip(RoundedCornerShape(8.dp)).background(if (focused) accent else Color.Transparent)
                    .clickable { if (playable) onPlay() }.padding(horizontal = 10.dp).testTag("download-tv-episode-${episode.id}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val ink = if (focused) bright else TextPrimary
                Text(episodeCode(episode.displaySeason, episode.displayEpisode).orEmpty(), color = ink.copy(alpha = 0.7f), fontSize = 13.sp)
                Text(episode.episodeTitle.orEmpty(), color = ink, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(if (playable) formatBytes(episode.fileBytes) else stringResource(R.string.download_file_missing),
                    color = if (playable || focused) ink.copy(alpha = 0.7f) else ErrorRed, fontSize = 12.sp, maxLines = 1)
            }
            val label = stringResource(R.string.download_delete)
            Box(
                Modifier.padding(start = 6.dp).size(36.dp).onFocusChanged { deleteFocused = it.isFocused }.clip(CircleShape)
                    .background(if (deleteFocused) accent else Color.Transparent).clickable(onClick = onDelete)
                    .semantics { contentDescription = "$label ${episode.displayName}" }.testTag("download-tv-delete-${episode.id}"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Outlined.Delete, contentDescription = null, tint = if (deleteFocused) bright else TextSecondary, modifier = Modifier.size(16.dp)) }
        }
    }
}

/** The space downloads take, at the end of the tab row. */
@Composable
internal fun TvDownloadsStorage(profileId: String) {
    val context = LocalContext.current
    val all by OfflineDownloadStore.downloads(context).collectAsState()
    val used = all.filter { it.profileId == profileId }.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
    val directory = remember { OfflineDownloadStore.directory(context) }
    val free = remember(used) { directory.usableSpace }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.downloads_storage_short, formatBytes(used), formatBytes(free)),
            color = TextSecondary, fontSize = 12.sp, maxLines = 1)
        StorageBar(used, free, remember { directory.totalSpace }, Modifier.width(96.dp).height(6.dp))
    }
}
