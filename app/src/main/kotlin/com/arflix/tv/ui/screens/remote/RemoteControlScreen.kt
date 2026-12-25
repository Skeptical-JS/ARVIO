package com.arflix.tv.ui.screens.remote

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.arflix.tv.R
import com.arflix.tv.data.remote.RemoteCommand
import com.arflix.tv.data.remote.RemoteConnection
import com.arflix.tv.data.remote.RemoteControlRepository
import com.arflix.tv.data.remote.RemoteDeviceSummary
import com.arflix.tv.data.remote.RemotePlayerState
import com.arflix.tv.data.remote.RemotePlayerStatus
import com.arflix.tv.data.remote.RemoteTrack
import com.arflix.tv.data.remote.RemoteWatchState
import com.arflix.tv.data.remote.estimatedPositionSeconds
import com.arflix.tv.ui.components.LocalBottomBarInset
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.ui.theme.WarningOrange
import com.arflix.tv.ui.theme.appBackgroundDark
import kotlinx.coroutines.delay

/**
 * A phone remote for ARVIO playing in a browser tab on the self-hosted server. With
 * [deviceId] null (opened from Settings) it lists the browsers first.
 */
@Composable
fun RemoteControlScreen(
    deviceId: String?,
    onBack: () -> Unit,
    viewModel: RemoteControlViewModel = hiltViewModel(),
) {
    LaunchedEffect(deviceId) { viewModel.open(deviceId) }
    val selectedId by viewModel.selectedDeviceId.collectAsStateWithLifecycle()
    val state by viewModel.watchState.collectAsStateWithLifecycle()
    val lastDeviceId by viewModel.lastDeviceId.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }
    BackHandler(onBack = onBack)

    val device = state.device(selectedId)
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
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.remote_back), tint = TextPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.remote_control_title),
                    style = ArflixTypography.heroTitle.copy(fontSize = 24.sp, fontWeight = FontWeight.Bold),
                    color = TextPrimary
                )
                Text(
                    text = connectionLine(state, device, selectedId != null),
                    style = ArflixTypography.caption.copy(fontSize = 12.sp),
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selectedId != null) {
                IconButton(onClick = { viewModel.select(null) }) {
                    Icon(Icons.Default.Devices, contentDescription = stringResource(R.string.remote_switch_device), tint = TextPrimary)
                }
            }
        }

        val id = selectedId
        if (id == null) {
            RemoteDeviceList(
                state = state,
                lastDeviceId = lastDeviceId,
                onPick = { viewModel.select(it.deviceId) },
            )
        } else {
            RemotePlayerPanel(
                state = state,
                deviceId = id,
                device = device,
                onCommand = viewModel::send,
            )
        }
    }
}

@Composable
private fun connectionLine(state: RemoteWatchState, device: RemoteDeviceSummary?, hasSelection: Boolean): String = when {
    state.connection == RemoteConnection.FAILED && state.error != null -> stringResource(remoteErrorMessage(state.error))
    !state.loaded -> stringResource(R.string.remote_connecting)
    state.connection == RemoteConnection.CONNECTING -> stringResource(R.string.remote_reconnecting)
    hasSelection && device != null -> device.name
    state.connection == RemoteConnection.POLLING -> stringResource(R.string.remote_polling)
    else -> selfHostServerLabel()
}

@Composable
private fun RemoteDeviceList(
    state: RemoteWatchState,
    lastDeviceId: String?,
    onPick: (RemoteDeviceSummary) -> Unit,
) {
    val devices = remember(state.devices, lastDeviceId) { pickerOrder(state.devices, lastDeviceId) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 16.dp + LocalBottomBarInset.current)
    ) {
        Text(
            text = stringResource(R.string.remote_picker_choose_device),
            style = ArflixTypography.caption.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            color = TextSecondary,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )
        if (devices.isEmpty()) {
            RemoteDevicesEmpty(state, Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        } else {
            devices.forEach { device ->
                RemoteDeviceRow(
                    device = device,
                    isLastUsed = device.deviceId == lastDeviceId,
                    isSending = false,
                    // An offline browser can still be opened: the remote shows when it's back.
                    enabled = true,
                    onClick = { onPick(device) },
                )
            }
        }
    }
}

@Composable
private fun RemotePlayerPanel(
    state: RemoteWatchState,
    deviceId: String,
    device: RemoteDeviceSummary?,
    onCommand: (RemoteCommand) -> Unit,
) {
    val status = device?.status
    val online = device?.online == true
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp + LocalBottomBarInset.current),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!state.loaded) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
            }
        } else {
            RemotePlayerPanelContent(state, deviceId, status, online, onCommand)
        }
    }
}

@Composable
private fun RemotePlayerPanelContent(
    state: RemoteWatchState,
    deviceId: String,
    status: RemotePlayerStatus?,
    online: Boolean,
    onCommand: (RemoteCommand) -> Unit,
) {
    if (!online) {
        RemoteBanner(stringResource(R.string.remote_offline_banner))
    } else if (status?.playBlocked == true) {
        RemoteBanner(stringResource(R.string.remote_play_blocked))
    }
    NowPlayingCard(status)
    if (online && status?.media != null) {
        PlaybackControls(
            status = status,
            receivedAtMs = state.statusReceivedAt[deviceId] ?: RemoteControlRepository.nowMs(),
            onCommand = onCommand,
        )
    } else if (online) {
        Text(
            text = stringResource(R.string.remote_nothing_playing_hint),
            style = ArflixTypography.caption.copy(fontSize = 13.sp),
            color = TextSecondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun RemoteBanner(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(WarningOrange.copy(alpha = 0.16f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(Icons.Default.Info, contentDescription = null, tint = WarningOrange, modifier = Modifier.size(20.dp))
        Text(text = text, color = TextPrimary, style = ArflixTypography.caption.copy(fontSize = 13.sp))
    }
}

@Composable
private fun NowPlayingCard(status: RemotePlayerStatus?) {
    val media = status?.media
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(72.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center
        ) {
            val poster = media?.posterUrl ?: media?.backdropUrl
            if (poster != null) {
                AsyncImage(
                    model = poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.Laptop, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (status == null || media == null) {
                Text(
                    text = stringResource(R.string.remote_device_idle),
                    style = ArflixTypography.body.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                    color = TextPrimary
                )
            } else {
                NowPlayingDetails(status, media)
            }
        }
    }
}

@Composable
private fun NowPlayingDetails(status: RemotePlayerStatus, media: com.arflix.tv.data.remote.RemoteMedia) {
    Text(
        text = media.title?.takeIf { it.isNotBlank() } ?: "TMDB ${media.tmdbId}",
        style = ArflixTypography.body.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
        color = TextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
    val episodeLine = listOfNotNull(
        episodeCode(media.mediaType, media.season, media.episode),
        media.episodeTitle?.takeIf { it.isNotBlank() }
    ).joinToString(" · ")
    if (episodeLine.isNotEmpty()) {
        Text(episodeLine, style = ArflixTypography.caption.copy(fontSize = 13.sp), color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(
        text = stringResource(stateLabel(status.state)),
        style = ArflixTypography.caption.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
        color = if (status.state == RemotePlayerState.ERROR) WarningOrange else TextPrimary.copy(alpha = 0.85f)
    )
    status.error?.takeIf { status.state == RemotePlayerState.ERROR && it.isNotBlank() }?.let {
        Text(it, style = ArflixTypography.caption.copy(fontSize = 12.sp), color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val details = listOfNotNull(
        status.profileName?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.remote_profile, it) },
        status.streamLabel?.takeIf { it.isNotBlank() }
    ).joinToString(" · ")
    if (details.isNotEmpty()) {
        Text(details, style = ArflixTypography.caption.copy(fontSize = 12.sp), color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlaybackControls(
    status: RemotePlayerStatus,
    receivedAtMs: Long,
    onCommand: (RemoteCommand) -> Unit,
) {
    val playing = status.state == RemotePlayerState.PLAYING
    // Move the position on locally between status updates while the browser plays.
    var nowMs by remember { mutableLongStateOf(RemoteControlRepository.nowMs()) }
    LaunchedEffect(playing, receivedAtMs) {
        nowMs = RemoteControlRepository.nowMs()
        while (playing) {
            delay(500)
            nowMs = RemoteControlRepository.nowMs()
        }
    }
    val duration = status.durationSeconds?.takeIf { it > 0.0 }
    val position = status.estimatedPositionSeconds(receivedAtMs, nowMs)
    var dragSeconds by remember { mutableStateOf<Float?>(null) }
    // A sent seek shows its target until the browser reports the new position.
    var pendingSeconds by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(receivedAtMs) { pendingSeconds = null }
    LaunchedEffect(pendingSeconds) {
        if (pendingSeconds != null) {
            delay(4_000)
            pendingSeconds = null
        }
    }
    val shownSeconds = dragSeconds ?: pendingSeconds ?: position.toFloat()

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Slider(
            value = shownSeconds.coerceIn(0f, (duration ?: 1.0).toFloat()),
            onValueChange = { dragSeconds = it },
            onValueChangeFinished = {
                dragSeconds?.let { target ->
                    pendingSeconds = target
                    onCommand(RemoteCommand.Seek(target.toDouble().coerceAtLeast(0.0)))
                }
                dragSeconds = null
            },
            valueRange = 0f..(duration ?: 1.0).toFloat(),
            enabled = duration != null,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f)
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatClock(shownSeconds.toDouble()), style = ArflixTypography.caption.copy(fontSize = 12.sp), color = TextSecondary)
            Text(duration?.let { formatClock(it) } ?: "--:--", style = ArflixTypography.caption.copy(fontSize = 12.sp), color = TextSecondary)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        RoundControl(Icons.Default.Replay10, stringResource(R.string.remote_back_10)) {
            pendingSeconds = (shownSeconds - 10f).coerceAtLeast(0f)
            onCommand(RemoteCommand.SeekBy(-10.0))
        }
        val showPause = playing || status.state == RemotePlayerState.BUFFERING || status.state == RemotePlayerState.LOADING
        RoundControl(
            icon = if (showPause) Icons.Default.Pause else Icons.Default.PlayArrow,
            description = stringResource(R.string.remote_play_pause),
            primary = true,
        ) {
            onCommand(if (showPause) RemoteCommand.Pause else RemoteCommand.Play)
        }
        RoundControl(Icons.Default.Forward10, stringResource(R.string.remote_forward_10)) {
            pendingSeconds = (shownSeconds + 10f).let { s -> duration?.let { s.coerceAtMost(it.toFloat()) } ?: s }
            onCommand(RemoteCommand.SeekBy(10.0))
        }
        if (status.canNext) {
            RoundControl(Icons.Default.SkipNext, stringResource(R.string.remote_next_episode)) {
                onCommand(RemoteCommand.Next)
            }
        }
    }

    VolumeRow(status, onCommand)
    TrackRow(status, onCommand)

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        TextButton(onClick = { onCommand(RemoteCommand.Close) }) {
            Icon(Icons.Default.Close, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.remote_close_player), color = TextPrimary)
        }
    }
}

@Composable
private fun RoundControl(
    icon: ImageVector,
    description: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val size = if (primary) 72.dp else 56.dp
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (primary) Color(0xFFF5F5F7) else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (primary) Color(0xFF111214) else TextPrimary,
            modifier = Modifier.size(if (primary) 36.dp else 28.dp)
        )
    }
}

@Composable
private fun VolumeRow(status: RemotePlayerStatus, onCommand: (RemoteCommand) -> Unit) {
    val muted = status.muted == true
    var dragLevel by remember { mutableStateOf<Float?>(null) }
    var pendingLevel by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(status.volume) { pendingLevel = null }
    val level = dragLevel ?: pendingLevel ?: (status.volume ?: 1.0).toFloat()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = { onCommand(RemoteCommand.Mute(!muted)) }) {
            Icon(
                imageVector = if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = stringResource(if (muted) R.string.remote_unmute else R.string.remote_mute),
                tint = TextPrimary
            )
        }
        Slider(
            value = (if (muted && dragLevel == null) 0f else level).coerceIn(0f, 1f),
            onValueChange = { dragLevel = it },
            onValueChangeFinished = {
                dragLevel?.let { target ->
                    pendingLevel = target
                    onCommand(RemoteCommand.Volume(target.toDouble().coerceIn(0.0, 1.0)))
                }
                dragLevel = null
            },
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f)
            ),
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
    }
}

@Composable
private fun TrackRow(status: RemotePlayerStatus, onCommand: (RemoteCommand) -> Unit) {
    var picker by remember { mutableStateOf<TrackKind?>(null) }
    val subtitleLabel = status.subtitleTracks.firstOrNull { it.id == status.activeSubtitleId }?.label
        ?: stringResource(R.string.remote_subtitles_off)
    val audioLabel = status.audioTracks.firstOrNull { it.id == status.activeAudioId }?.label
        ?: stringResource(R.string.remote_no_tracks)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        TrackButton(
            icon = Icons.Default.Subtitles,
            title = stringResource(R.string.remote_subtitles),
            value = subtitleLabel,
            enabled = status.subtitleTracks.isNotEmpty(),
            modifier = Modifier.weight(1f),
            onClick = { picker = TrackKind.SUBTITLE }
        )
        TrackButton(
            icon = Icons.Default.Audiotrack,
            title = stringResource(R.string.remote_audio),
            value = audioLabel,
            enabled = status.audioTracks.size > 1,
            modifier = Modifier.weight(1f),
            onClick = { picker = TrackKind.AUDIO }
        )
    }
    when (picker) {
        TrackKind.SUBTITLE -> TrackPickerDialog(
            title = stringResource(R.string.remote_subtitles),
            tracks = status.subtitleTracks,
            activeId = status.activeSubtitleId,
            offLabel = stringResource(R.string.remote_subtitles_off),
            onPick = { id ->
                picker = null
                onCommand(RemoteCommand.Subtitle(id))
            },
            onDismiss = { picker = null }
        )
        TrackKind.AUDIO -> TrackPickerDialog(
            title = stringResource(R.string.remote_audio),
            tracks = status.audioTracks,
            activeId = status.activeAudioId,
            offLabel = null,
            onPick = { id ->
                picker = null
                if (id != null) onCommand(RemoteCommand.Audio(id))
            },
            onDismiss = { picker = null }
        )
        null -> Unit
    }
}

private enum class TrackKind { SUBTITLE, AUDIO }

@Composable
private fun TrackButton(
    icon: ImageVector,
    title: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else 0.45f
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = null, tint = TextPrimary.copy(alpha = alpha), modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = ArflixTypography.caption.copy(fontSize = 12.sp), color = TextSecondary.copy(alpha = alpha))
            Text(
                value,
                style = ArflixTypography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                color = TextPrimary.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Lists [tracks]; [offLabel] adds an "Off" entry that picks null. */
@Composable
private fun TrackPickerDialog(
    title: String,
    tracks: List<RemoteTrack>,
    activeId: String?,
    offLabel: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF171717),
        titleContentColor = Color.White,
        textContentColor = Color.LightGray,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .widthIn(min = 240.dp)
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (offLabel != null) {
                    TrackOption(offLabel, null, activeId == null) { onPick(null) }
                }
                tracks.forEach { track ->
                    TrackOption(track.label, track.lang, track.id == activeId) { onPick(track.id) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.remote_cancel), color = Color.White)
            }
        }
    )
}

@Composable
private fun TrackOption(label: String, lang: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!lang.isNullOrBlank() && !label.contains(lang, ignoreCase = true)) {
                Text(lang, color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp)
            }
        }
        if (selected) {
            Icon(Icons.Default.Check, contentDescription = stringResource(R.string.selected), tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

/** 1:02:03 or 4:05. */
internal fun formatClock(seconds: Double): String {
    val total = seconds.coerceAtLeast(0.0).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
