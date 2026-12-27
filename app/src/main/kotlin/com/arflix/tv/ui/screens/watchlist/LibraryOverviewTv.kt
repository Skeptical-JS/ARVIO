package com.arflix.tv.ui.screens.watchlist

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.arflix.tv.R
import com.arflix.tv.data.model.MediaItem
import com.arflix.tv.download.OfflineDownload
import com.arflix.tv.download.OfflineDownloadGroup
import com.arflix.tv.download.OfflineDownloadService.Companion.formatBytes
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.download.groupOfflineDownloads
import com.arflix.tv.ui.components.SkeletonBox
import com.arflix.tv.ui.screens.downloads.DownloadProgressBar
import com.arflix.tv.ui.screens.downloads.isPlayable
import com.arflix.tv.ui.skin.resolveAccentColor
import com.arflix.tv.ui.theme.BackgroundCard
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.tr
import kotlinx.coroutines.delay

private val TvCardWidth = 200.dp
private const val TV_SHELF_ITEMS = 20

/** One card of a TV shelf. [media] is what the page describes above the shelves while it is focused. */
private data class TvCard(
    val key: String,
    val title: String,
    val subtitle: String,
    val image: String?,
    val media: MediaItem? = null,
    val badge: ImageVector? = null,
    val progress: Float? = null,
    /** Said instead of the year and rating, for a title that is on this device. */
    val deviceLine: String? = null,
    val loadImage: (suspend () -> String?)? = null,
    val onClick: () -> Unit,
)

private data class TvShelf(val id: String, val title: String, val detail: String?, val cards: List<TvCard>, val loading: Boolean = false)

/** The download as a title, so it can use the same artwork, logo and description as any other. */
internal fun OfflineDownload.asMediaItem(): MediaItem =
    MediaItem(id = mediaId, title = title, mediaType = mediaType, image = posterUrl.orEmpty(), backdrop = backdropUrl)

/**
 * The Library's All page on TV: the focused title described over its artwork, and a shelf for each
 * section below, downloads first. Without a connection only the downloads are offered.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TvLibraryOverview(
    profileId: String,
    online: Boolean,
    showDownloads: Boolean,
    shelves: List<LibraryShelf>,
    lists: List<WatchlistSourceItem>,
    logos: Map<String, String>,
    ensureLogo: (MediaItem) -> Unit,
    loadPreview: suspend (MediaItem) -> LibraryPreview,
    collectionCover: suspend (WatchlistSourceItem) -> String?,
    onOpenDownload: (OfflineDownloadGroup) -> Unit,
    onOpenUnfinished: (OfflineDownload) -> Unit,
    onOpenDetails: (MediaItem) -> Unit,
    onOpenList: (WatchlistSourceItem) -> Unit,
    onBackdrop: (String?) -> Unit,
    onFindTitles: () -> Unit,
    onChooseSections: () -> Unit,
    error: String?,
    onRetry: () -> Unit,
    edge: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val all by OfflineDownloadStore.downloads(context).collectAsState()
    val downloads = remember(all, profileId, showDownloads) {
        if (showDownloads) all.filter { it.profileId == profileId } else emptyList()
    }
    // Only the finished ones, so a running download's progress doesn't read the disk again.
    val finished = downloads.filter { it.status == OfflineDownload.STATUS_DONE }
    val ready = remember(finished) { groupOfflineDownloads(finished.filter { it.isPlayable() }) }
    val offline = !online && ready.isNotEmpty()

    val downloadCards = ready.map { group ->
        val media = group.downloads.first()
        val count = group.downloads.size
        val episodes = if (media.displayEpisode == null) null else pluralStringResource(R.plurals.downloads_episode_count, count, count)
        TvCard("download-${group.key}", group.title, episodes ?: formatBytes(group.bytes),
            group.downloads.firstNotNullOfOrNull { it.backdropUrl } ?: group.posterUrl, media.asMediaItem(),
            badge = Icons.Default.Download, deviceLine = listOfNotNull(episodes, formatBytes(group.bytes)).joinToString(" · "),
        ) { onOpenDownload(group) }
    } + downloads.filter { it.status != OfflineDownload.STATUS_DONE }.map { download ->
        val status = stringResource(when (download.status) {
            OfflineDownload.STATUS_QUEUED -> R.string.download_status_queued
            OfflineDownload.STATUS_DOWNLOADING -> R.string.download_status_downloading
            OfflineDownload.STATUS_PAUSED -> R.string.download_status_paused
            else -> R.string.download_status_failed
        })
        val percent = if (download.totalBytes > 0) " · ${(download.progress * 100).toInt()}%" else ""
        TvCard("download-${download.id}", download.title, status + percent, download.backdropUrl ?: download.posterUrl,
            download.asMediaItem(),
            badge = when (download.status) {
                OfflineDownload.STATUS_QUEUED -> Icons.Outlined.Schedule
                OfflineDownload.STATUS_FAILED -> Icons.Default.PriorityHigh
                OfflineDownload.STATUS_PAUSED -> Icons.Default.Pause
                else -> Icons.Default.Download
            },
            progress = download.progress.takeIf { download.totalBytes > 0 }, deviceLine = status + percent,
        ) { onOpenUnfinished(download) }
    }
    fun mediaShelf(section: LibrarySection, title: String) = shelves.firstOrNull { it.section == section }
        ?.takeIf { it.items.isNotEmpty() || it.loading }
        ?.let { shelf ->
            TvShelf(section.id, title, shelf.detail, shelf.items.take(TV_SHELF_ITEMS).mapIndexed { index, item ->
                TvCard(watchlistItemKey(item, index), item.title, item.year, item.backdrop?.takeIf { it.isNotBlank() } ?: item.image, item) {
                    onOpenDetails(item)
                }
            }, shelf.loading && shelf.items.isEmpty())
        }
    val downloadsTitle = stringResource(if (offline) R.string.library_offline_ready else R.string.downloads_title)
    val watchlistTitle = LibrarySection.WATCHLISTS.title()
    val listsTitle = LibrarySection.LISTS.title()
    val serverTitle = LibrarySection.SERVERS.title()
    val rows = buildList {
        if (downloadCards.isNotEmpty()) add(TvShelf("downloads", downloadsTitle, formatBytes(downloads.sumOf { it.downloadedBytes }), downloadCards))
        if (offline) return@buildList
        mediaShelf(LibrarySection.WATCHLISTS, watchlistTitle)?.let(::add)
        if (lists.isNotEmpty()) add(TvShelf("lists", listsTitle, null, lists.take(TV_SHELF_ITEMS).map { source ->
            TvCard(source.id, tr(source.title), source.subtitle.orEmpty(), null, loadImage = { collectionCover(source) }) { onOpenList(source) }
        }))
        mediaShelf(LibrarySection.SERVERS, serverTitle)?.let(::add)
    }

    var focusedKey by remember { mutableStateOf<String?>(null) }
    // Where Details or the player was opened from: Back lands on that card again.
    var openedFrom by rememberSaveable { mutableStateOf<String?>(null) }
    val openedCard = remember { FocusRequester() }
    val list = rememberLazyListState()
    var focusedRow by remember { mutableIntStateOf(-1) }
    LaunchedEffect(focusedRow) { if (focusedRow >= 0) list.animateScrollToItem(focusedRow) }
    LaunchedEffect(Unit) {
        val target = openedFrom ?: return@LaunchedEffect
        val row = rows.indexOfFirst { shelf -> shelf.cards.any { "${shelf.id}/${it.key}" == target } }
        if (row >= 0) list.scrollToItem(row)
        for (attempt in 0 until 20) {
            withFrameNanos { }
            runCatching { openedCard.requestFocus() }
            if (focusedKey == target) break
        }
        openedFrom = null
    }

    val described = rows.firstNotNullOfOrNull { shelf -> shelf.cards.firstOrNull { "${shelf.id}/${it.key}" == focusedKey } }
        ?: rows.firstOrNull()?.cards?.firstOrNull()
    var preview by remember { mutableStateOf<Pair<String, MediaItem>?>(null) }
    var cover by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(described?.key, described?.media) {
        val card = described ?: return@LaunchedEffect onBackdrop(null)
        delay(100) // moving along a shelf must not fetch every title on the way
        val media = card.media
        if (media == null) {
            card.loadImage?.invoke().let { cover = card.key to it; onBackdrop(it) }
            return@LaunchedEffect
        }
        ensureLogo(media)
        val loaded = loadPreview(media).item
        preview = card.key to loaded
        onBackdrop(loaded.backdrop?.takeIf { it.isNotBlank() } ?: card.image)
    }

    Column(modifier.fillMaxWidth().testTag("library-overview")) {
        TvLibraryHero(described, preview?.takeIf { it.first == described?.key }?.second ?: described?.media,
            described?.media?.let { logos[watchlistLogoKey(it)] }, Modifier.height(166.dp))
        val rowSpec = LocalBringIntoViewSpec.current
        // The page moves a whole shelf at a time, so its heading stays with the focused card.
        CompositionLocalProvider(LocalBringIntoViewSpec provides StillBringIntoViewSpec) {
            LazyColumn(Modifier.weight(1f).horizontalBleed(edge), state = list,
                contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                itemsIndexed(rows, key = { _, shelf -> shelf.id }, contentType = { _, _ -> "shelf" }) { index, shelf ->
                    Column(Modifier.testTag("library-shelf-${shelf.id}"), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                        Row(Modifier.padding(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                            Text(shelf.title, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.alignByBaseline())
                            shelf.detail?.let { Text(it, color = TextSecondary, fontSize = 12.sp, modifier = Modifier.alignByBaseline()) }
                        }
                        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSpec) {
                            LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                if (shelf.loading) items(4) { SkeletonBox(Modifier.size(TvCardWidth, 112.5.dp), RoundedCornerShape(10.dp)) }
                                items(shelf.cards, key = { it.key }, contentType = { "card" }) { card ->
                                    val id = "${shelf.id}/${card.key}"
                                    TvLibraryCard(card,
                                        Modifier.testTag("library-tv-card-$id")
                                            .then(if (id == openedFrom) Modifier.focusRequester(openedCard) else Modifier),
                                        onFocused = { focusedKey = id; focusedRow = index },
                                        onClick = { openedFrom = id; card.onClick() })
                                }
                            }
                        }
                    }
                }
                item("end", contentType = "end") {
                    Column(Modifier.padding(horizontal = edge).onFocusChanged { if (it.hasFocus) focusedRow = rows.size },
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        val failed = !online || error != null
                        if (offline) Text(stringResource(R.string.library_offline_hint), color = TextSecondary, fontSize = 13.sp)
                        else if (rows.isEmpty()) {
                            Text(if (failed) tr("Library unavailable") else stringResource(R.string.mobile_library_empty_title),
                                color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(if (!online) stringResource(R.string.library_offline_hint) else error ?: stringResource(R.string.mobile_library_empty_hint),
                                color = TextSecondary, fontSize = 13.sp)
                        }
                        Row(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (rows.isEmpty()) TvLibraryButton(
                                if (failed) tr("Retry") else stringResource(R.string.mobile_library_empty_action),
                                onClick = if (failed) onRetry else onFindTitles)
                            TvLibraryButton(stringResource(R.string.library_sections_choose), icon = Icons.Outlined.Tune,
                                modifier = Modifier.testTag("library-edit-tabs"), onClick = onChooseSections)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private object StillBringIntoViewSpec : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

@Composable
private fun TvLibraryHero(card: TvCard?, media: MediaItem?, logo: String?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(0.46f).padding(top = 8.dp).testTag("library-hero"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (card == null) return@Column
        TvTitle(card.title, logo)
        val line = card.deviceLine
            ?: listOfNotNull(media?.year, media?.duration, media?.imdbRating?.takeIf { it.isNotBlank() }?.let { "IMDb $it" })
                .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { card.subtitle }
        if (line.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            if (card.deviceLine != null) Icon(Icons.Default.Download, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(15.dp))
            Text(line, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        media?.overview?.takeIf { it.isNotBlank() }?.let {
            Text(it, color = Color(0xFFC6C6C8), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The title's own lettering when there is a logo, else its name. */
@Composable
internal fun TvTitle(title: String, logo: String?, modifier: Modifier = Modifier) {
    var failed by remember(logo) { mutableStateOf(false) }
    Box(modifier.height(55.dp), contentAlignment = Alignment.CenterStart) {
        if (logo != null && !failed) AsyncImage(logo, contentDescription = title, contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart, onError = { failed = true }, modifier = Modifier.size(250.dp, 55.dp))
        else Text(title, color = Color.White, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TvLibraryCard(card: TvCard, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val accent = resolveAccentColor(Color.White)
    val image by produceState(card.image, card.key, card.image) { if (card.image == null) value = card.loadImage?.invoke() }
    Column(modifier.width(TvCardWidth).onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
        .clickable(interactionSource = null, indication = null, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            .drawBehind {
                // The ring sits outside the artwork with a gap, so it shows on artwork of any colour.
                if (focused) {
                    val out = 3.75.dp.toPx()
                    drawRoundRect(accent, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out),
                        CornerRadius(10.dp.toPx() + out), Stroke(2.5.dp.toPx()))
                }
            }
            .clip(RoundedCornerShape(10.dp)).background(BackgroundCard)) {
            AsyncImage(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                alignment = BiasAlignment(0f, -0.4f))
            card.badge?.let {
                Icon(it, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(7.dp)
                    .size(24.dp).background(Color.Black.copy(alpha = 0.82f), CircleShape).padding(5.dp))
            }
            card.progress?.let { DownloadProgressBar(it, Modifier.align(Alignment.BottomCenter).padding(9.dp)) }
        }
        Text(card.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 9.dp))
        Text(card.subtitle, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Artwork behind the top right of the TV Library, fading into the black page. */
@Composable
internal fun TvLibraryBackdrop(url: String?, modifier: Modifier = Modifier) {
    if (url.isNullOrBlank()) return
    Box(modifier.fillMaxWidth(0.62f).height(332.dp).testTag("library-tv-backdrop")) {
        AsyncImage(url, contentDescription = null, contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.5f),
            modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black, 0.6f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.8f), 0.36f to Color.Black.copy(alpha = 0.35f), 0.5f to Color.Black.copy(alpha = 0.15f), 1f to Color.Black)))
    }
}

/** A TV button: dark on the page, filled with the accent while focused. */
@Composable
internal fun TvLibraryButton(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    active: Boolean = false,
    large: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val accent = resolveAccentColor(Color.White)
    val ink = if (focused && accent.luminance() > 0.4f) Color.Black else Color.White
    Row(
        modifier.height(38.dp).onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(10.dp))
            .background(if (focused) accent else Color(0xFF1D1E20)).clickable(onClick = onClick).padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp)) }
        Text(label, color = ink, fontSize = if (large) 17.sp else 14.sp, fontWeight = if (large) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (active) Box(Modifier.size(6.dp).background(ink, CircleShape))
        trailingIcon?.let { Icon(it, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp)) }
    }
}

/**
 * A question on TV, in the page's black. A held OK button can open it, so OK does nothing here until
 * it has been let go and pressed again.
 */
@Composable
internal fun TvLibraryDialog(
    title: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    focusConfirm: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val initial = remember { FocusRequester() }
    var pressedHere by remember { mutableStateOf(false) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(440.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black)
                    .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
                    .onPreviewKeyEvent { event ->
                        if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                        if (event.nativeKeyEvent.action == AndroidKeyEvent.ACTION_DOWN && event.nativeKeyEvent.repeatCount == 0) pressedHere = true
                        !pressedHere
                    }
                    .padding(24.dp).testTag("library-tv-dialog"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                content()
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvLibraryButton(confirm, Modifier.testTag("library-tv-dialog-confirm")
                        .then(if (focusConfirm) Modifier.focusRequester(initial) else Modifier), onClick = onConfirm)
                    TvLibraryButton(stringResource(R.string.download_cancel),
                        if (focusConfirm) Modifier else Modifier.focusRequester(initial), onClick = onDismiss)
                }
            }
        }
        LaunchedEffect(Unit) { runCatching { initial.requestFocus() } }
    }
}
