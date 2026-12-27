package com.arflix.tv.ui.screens.watchlist

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.arflix.tv.R
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.download.OfflineDownload
import com.arflix.tv.download.OfflineDownloadGroup
import com.arflix.tv.download.OfflineDownloadService.Companion.formatBytes
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.download.groupOfflineDownloads
import com.arflix.tv.download.matches
import com.arflix.tv.ui.components.LocalBottomBarInset
import com.arflix.tv.ui.components.MediaCard
import com.arflix.tv.ui.components.MobileEmptyState
import com.arflix.tv.ui.components.MobilePillButton
import com.arflix.tv.ui.components.SkeletonBox
import com.arflix.tv.ui.screens.downloads.DownloadProgressRow
import com.arflix.tv.ui.screens.downloads.isPlayable
import com.arflix.tv.ui.theme.BackgroundCard
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.LocalDeviceType
import com.arflix.tv.util.tr

private val ShelfCardWidth = 112.dp
private const val SHELF_ITEMS = 20

/** The titles of one shelf on the Library's All page. */
internal data class LibraryShelf(
    val section: LibrarySection,
    val items: List<MediaItem>,
    val loading: Boolean = false,
    val detail: String? = null,
)

/**
 * The Library's All page on phones and tablets: a shelf for each section the profile shows, the
 * downloads first because they always play. Without a connection only the downloads are offered.
 */
@Composable
internal fun LibraryOverview(
    profileId: String,
    query: String,
    online: Boolean,
    showDownloads: Boolean,
    shelves: List<LibraryShelf>,
    lists: List<WatchlistSourceItem>,
    collectionCover: suspend (WatchlistSourceItem) -> String?,
    onOpenSection: (LibrarySection) -> Unit,
    onOpenDetails: (MediaItem) -> Unit,
    onOpenList: (WatchlistSourceItem) -> Unit,
    onPlayDownload: (OfflineDownload) -> Unit,
    onFindTitles: () -> Unit,
    onChooseSections: () -> Unit,
    error: String?,
    onRetry: () -> Unit,
    edge: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val all by OfflineDownloadStore.downloads(context).collectAsState()
    val downloads = remember(all, profileId, query, showDownloads) {
        if (showDownloads) all.filter { it.profileId == profileId && it.matches(query) } else emptyList()
    }
    // Only the finished ones, so a running download's progress doesn't read the disk again.
    val finished = downloads.filter { it.status == OfflineDownload.STATUS_DONE }
    val ready = remember(finished) { groupOfflineDownloads(finished.filter { it.isPlayable() }) }
    val current = downloads.firstOrNull { it.status == OfflineDownload.STATUS_DOWNLOADING }
        ?: downloads.firstOrNull { it.status != OfflineDownload.STATUS_DONE }
    fun open(group: OfflineDownloadGroup) =
        group.downloads.singleOrNull()?.let(onPlayDownload) ?: onOpenSection(LibrarySection.DOWNLOADS)

    LazyColumn(
        modifier.fillMaxWidth().testTag("library-overview"),
        contentPadding = PaddingValues(bottom = 16.dp + LocalBottomBarInset.current),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (!online && ready.isNotEmpty()) {
            offlineContent(ready, current, query, edge, ::open, onPlayDownload, { onOpenSection(LibrarySection.DOWNLOADS) })
            return@LazyColumn
        }
        val shownLists = lists.filter { it.title.contains(query, ignoreCase = true) }
        val filled = shelves.filter { it.items.isNotEmpty() || it.loading }
        if (downloads.isNotEmpty()) item("downloads", contentType = "downloads") {
            Column(Modifier.testTag("library-shelf-downloads")) {
                ShelfHeading(stringResource(R.string.downloads_title), formatBytes(downloads.sumOf { it.downloadedBytes })) {
                    onOpenSection(LibrarySection.DOWNLOADS)
                }
                current?.let { DownloadProgressRow(it, Modifier.padding(bottom = if (ready.isEmpty()) 0.dp else 16.dp)) }
                DownloadShelf(ready, edge, ::open)
            }
        }
        shelves.firstOrNull { it.section == LibrarySection.WATCHLISTS }?.takeIf { it in filled }?.let { shelf ->
            item("watchlist", contentType = "shelf") { TitleShelf(shelf, edge, onOpenSection, onOpenDetails) }
        }
        if (shownLists.isNotEmpty()) item("lists", contentType = "lists") {
            Column(Modifier.testTag("library-shelf-lists")) {
                ShelfHeading(LibrarySection.LISTS.title()) { onOpenSection(LibrarySection.LISTS) }
                LazyRow(Modifier.horizontalBleed(edge), contentPadding = PaddingValues(horizontal = edge),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(shownLists.take(SHELF_ITEMS), key = { it.id }) { ListCard(it, collectionCover) { onOpenList(it) } }
                }
            }
        }
        shelves.firstOrNull { it.section == LibrarySection.SERVERS }?.takeIf { it in filled }?.let { shelf ->
            item("server", contentType = "shelf") { TitleShelf(shelf, edge, onOpenSection, onOpenDetails) }
        }
        if (downloads.isEmpty() && filled.isEmpty() && shownLists.isEmpty()) item("empty", contentType = "empty") {
            Box(Modifier.fillMaxWidth().padding(top = 72.dp, bottom = 40.dp), contentAlignment = Alignment.Center) {
                val searching = query.isNotEmpty()
                val failed = !online || error != null
                MobileEmptyState(
                    icon = when { searching -> Icons.Outlined.Search; failed -> Icons.Outlined.CloudOff; else -> Icons.Default.BookmarkBorder },
                    title = when {
                        searching -> tr("No titles found")
                        failed -> tr("Library unavailable")
                        else -> stringResource(R.string.mobile_library_empty_title)
                    },
                    message = when {
                        searching -> null
                        !online -> stringResource(R.string.library_offline_hint)
                        else -> error ?: stringResource(R.string.mobile_library_empty_hint)
                    },
                    actionLabel = when {
                        searching -> null
                        failed -> tr("Retry")
                        else -> stringResource(R.string.mobile_library_empty_action)
                    },
                    onAction = when { searching -> null; failed -> onRetry; else -> onFindTitles },
                )
            }
        }
        if (query.isEmpty()) item("sections", contentType = "sections") {
            MobilePillButton(stringResource(R.string.library_sections_choose), filled = false,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("library-edit-tabs"), onClick = onChooseSections)
        }
    }
}

private fun LazyListScope.offlineContent(
    ready: List<OfflineDownloadGroup>,
    current: OfflineDownload?,
    query: String,
    edge: Dp,
    open: (OfflineDownloadGroup) -> Unit,
    onPlay: (OfflineDownload) -> Unit,
    onOpenDownloads: () -> Unit,
) {
    val lead = ready.first().takeIf { query.isEmpty() }
    if (lead != null) item("offline-lead", contentType = "offline-lead") {
        val download = lead.downloads.first()
        Box(Modifier.horizontalBleed(edge).fillMaxWidth().height(360.dp)) {
            AsyncImage(lead.posterUrl, contentDescription = null, contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                // Posters carry their own title; it must be gone where ours is written.
                0f to Color.Black, 0.18f to Color.Black.copy(alpha = 0.1f), 0.4f to Color.Black.copy(alpha = 0.2f), 0.66f to Color.Black.copy(alpha = 0.94f), 0.8f to Color.Black)))
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(lead.title, color = Color.White, fontSize = 28.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val detail = download.displayName.removePrefix(lead.title).removePrefix(" · ")
                Text(listOf(detail, formatBytes(download.downloadedBytes)).filter { it.isNotBlank() }.joinToString(" · "),
                    color = TextPrimary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MobilePillButton(stringResource(R.string.download_play), filled = true, leadingIcon = Icons.Default.PlayArrow,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("library-offline-play"), onClick = { onPlay(download) })
            }
        }
    }
    item("offline-ready", contentType = "downloads") {
        Column {
            ShelfHeading(stringResource(R.string.library_offline_ready), onClick = onOpenDownloads)
            DownloadShelf(ready, edge, open)
        }
    }
    current?.let { item("offline-current", contentType = "download") { DownloadProgressRow(it) } }
    item("offline-hint", contentType = "offline-hint") {
        Text(stringResource(R.string.library_offline_hint), color = TextSecondary, fontSize = 14.sp, lineHeight = 21.sp)
    }
}

@Composable
private fun ShelfHeading(title: String, detail: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(detail.orEmpty(), color = TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 10.dp, top = 4.dp))
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun DownloadShelf(groups: List<OfflineDownloadGroup>, edge: Dp, onOpen: (OfflineDownloadGroup) -> Unit) {
    if (groups.isEmpty()) return
    LazyRow(Modifier.horizontalBleed(edge), contentPadding = PaddingValues(horizontal = edge),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(groups, key = { it.key }) { group ->
            Column(Modifier.width(ShelfCardWidth).clip(RoundedCornerShape(10.dp)).clickable { onOpen(group) }) {
                Box {
                    AsyncImage(group.posterUrl, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(BackgroundCard))
                    Icon(Icons.Default.Download, contentDescription = stringResource(R.string.download_status_done), tint = Color.White,
                        modifier = Modifier.align(Alignment.TopEnd).padding(7.dp).size(26.dp)
                            .background(Color.Black.copy(alpha = 0.8f), CircleShape).padding(5.dp))
                }
                Text(group.title, color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                val count = group.downloads.size
                Text(
                    if (group.downloads.first().displayEpisode != null) pluralStringResource(R.plurals.downloads_episode_count, count, count)
                    else formatBytes(group.bytes),
                    color = TextSecondary, fontSize = 12.sp, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TitleShelf(shelf: LibraryShelf, edge: Dp, onOpenSection: (LibrarySection) -> Unit, onOpenDetails: (MediaItem) -> Unit) {
    Column(Modifier.testTag("library-shelf-${shelf.section.id}")) {
        ShelfHeading(shelf.section.title(), shelf.detail) { onOpenSection(shelf.section) }
        LazyRow(Modifier.horizontalBleed(edge), contentPadding = PaddingValues(horizontal = edge),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shelf.items.isEmpty()) items(6) {
                SkeletonBox(Modifier.width(ShelfCardWidth).aspectRatio(2f / 3f), RoundedCornerShape(10.dp))
            } else items(shelf.items.take(SHELF_ITEMS).withIndex().toList(), key = { (index, item) -> watchlistItemKey(item, index) }) { (_, item) ->
                MediaCard(item, width = ShelfCardWidth, isLandscape = false, onClick = { onOpenDetails(item) })
            }
        }
    }
}

@Composable
private fun ListCard(source: WatchlistSourceItem, collectionCover: suspend (WatchlistSourceItem) -> String?, onClick: () -> Unit) {
    val cover by produceState<String?>(null, source) { value = collectionCover(source) }
    Column(Modifier.width(216.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        AsyncImage(cover, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f).clip(RoundedCornerShape(12.dp)).background(BackgroundCard))
        Text(tr(source.title), color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
    }
}

internal data class LibraryPickerOption(val id: String, val label: String, val icon: ImageVector? = null)

/** A heading that opens a menu of what else can be shown here, in place of a second row of tabs. */
@Composable
internal fun LibraryPicker(
    options: List<LibraryPickerOption>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = 20.sp,
    optionTag: String = "library-option",
    footer: String? = null,
    onFooter: () -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    val selected = options.firstOrNull { it.id == selectedId } ?: options.firstOrNull() ?: return
    val hasMenu = options.size > 1 || footer != null
    val touch = LocalDeviceType.current.isTouchDevice()
    Box(modifier) {
        if (!touch && hasMenu) TvLibraryButton(selected.label, trailingIcon = Icons.Default.KeyboardArrowDown, large = fontSize >= 20.sp) { open = true }
        else Row(
            Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = hasMenu) { open = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(selected.label, color = TextPrimary, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (hasMenu) Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = TextPrimary,
                modifier = Modifier.padding(start = 4.dp).size(20.dp))
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = Color.Black,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
        ) {
            if (!touch) TvPickerOptions(options, selected, optionTag, footer, { open = false; onSelect(it) }, { open = false; onFooter() })
            else options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label, color = TextPrimary, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = option.icon?.let { { Icon(it, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(20.dp)) } },
                    trailingIcon = if (option.id != selected.id) null else {
                        { Icon(Icons.Outlined.Check, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(20.dp)) }
                    },
                    modifier = Modifier.testTag("$optionTag-${option.id}"),
                    onClick = { open = false; onSelect(option.id) },
                )
            }
            if (touch) footer?.let {
                DropdownMenuItem(text = { Text(it, color = TextPrimary, fontSize = 15.sp) }, onClick = { open = false; onFooter() })
            }
        }
    }
}

/** The menu's rows on TV, with the page's own focus colours; it opens on the current choice. */
@Composable
private fun ColumnScope.TvPickerOptions(
    options: List<LibraryPickerOption>,
    selected: LibraryPickerOption,
    optionTag: String,
    footer: String?,
    onSelect: (String) -> Unit,
    onFooter: () -> Unit,
) {
    val current = remember { FocusRequester() }
    options.forEach { option ->
        OledControl(option.label, icon = option.icon, trailingIcon = if (option.id == selected.id) Icons.Outlined.Check else null,
            modifier = Modifier.padding(horizontal = 8.dp).widthIn(min = 210.dp).fillMaxWidth().testTag("$optionTag-${option.id}")
                .then(if (option.id == selected.id) Modifier.focusRequester(current) else Modifier),
            onClick = { onSelect(option.id) })
    }
    footer?.let { OledControl(it, modifier = Modifier.padding(horizontal = 8.dp).fillMaxWidth(), onClick = onFooter) }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { current.requestFocus() } }
}

@Composable
internal fun LibraryIconButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    Box(modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(22.dp))
        if (active) Box(Modifier.align(Alignment.TopEnd).padding(11.dp).size(7.dp).background(Color.White, CircleShape))
    }
}

@Composable
internal fun LibraryOfflinePill() {
    Row(
        Modifier.height(34.dp).border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(Icons.Outlined.CloudOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.library_offline), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Lets a row run to the screen's edges from inside a page that has side padding. */
internal fun Modifier.horizontalBleed(edge: Dp): Modifier = layout { measurable, constraints ->
    val extra = edge.roundToPx()
    val width = constraints.maxWidth + 2 * extra
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

/** Whether any network with internet access is up. A network that is only local still counts. */
@Composable
internal fun rememberOnline(): State<Boolean> {
    val context = LocalContext.current.applicationContext
    val manager = remember { context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }
    return produceState(
        initialValue = manager == null ||
            manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
        manager,
    ) {
        if (manager == null) return@produceState
        val networks = java.util.Collections.synchronizedSet(mutableSetOf<Network>())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { networks += network; value = true }
            override fun onLost(network: Network) { networks -= network; value = networks.isNotEmpty() }
        }
        manager.registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback)
        awaitDispose { manager.unregisterNetworkCallback(callback) }
    }
}
