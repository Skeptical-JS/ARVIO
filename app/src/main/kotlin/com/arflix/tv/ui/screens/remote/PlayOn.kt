package com.arflix.tv.ui.screens.remote

import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Laptop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arflix.tv.R
import com.arflix.tv.data.remote.RemoteCommand
import com.arflix.tv.data.remote.RemoteConnection
import com.arflix.tv.data.remote.RemoteDeviceSummary
import com.arflix.tv.data.remote.RemoteError
import com.arflix.tv.data.remote.RemoteMediaType
import com.arflix.tv.data.remote.RemotePlayerState
import com.arflix.tv.data.remote.RemotePlayerStatus
import com.arflix.tv.data.remote.RemoteWatchState
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.util.LocalDeviceType

/**
 * A title (and maybe an exact source) waiting for the user to pick a browser.
 * [label] is shown under the picker's title; [onSent] runs after the browser took it
 * (the player uses it to pause local playback).
 */
@Stable
class PlayOnRequest(
    val label: String,
    val command: RemoteCommand.PlayMedia,
    val onSent: (() -> Unit)? = null,
) {
    /** Already picked (a TV in the cast list): sent there at once; the picker shows the progress. */
    var targetDeviceId: String? = null
}

/**
 * Remote control and "Play on" exist only on phones and tablets connected to a self-hosted
 * server; every entry point is hidden otherwise.
 */
@Composable
fun rememberRemoteControlAvailable(): Boolean {
    val isTouch = LocalDeviceType.current.isTouchDevice()
    val baseUrl by SelfHostServer.baseUrl.collectAsState()
    return isTouch && baseUrl != null
}

/** The TVs with ARVIO that are reachable now and on this phone's profile. */
@Composable
internal fun rememberArvioTvs(): List<RemoteDeviceSummary> {
    val viewModel: PlayOnViewModel = hiltViewModel()
    val state by viewModel.watchState.collectAsStateWithLifecycle()
    return remember(state.devices) { state.devices.filter { it.isTv && it.online } }
}

/** "media.tailnet.ts.net:3000" for the empty-state hint. */
internal fun selfHostServerLabel(): String {
    val url = SelfHostServer.current() ?: return ""
    return runCatching {
        val uri = java.net.URI(url)
        val host = uri.host ?: return@runCatching url
        if (uri.port > 0) "$host:${uri.port}" else host
    }.getOrDefault(url)
}

/**
 * Shows the browser picker while [request] is set and sends the title to the browser the
 * user picks. After a successful send it closes ([onDismiss]) and opens the remote for that
 * browser ([onOpenRemote]). Messages (the browser picked its own source, a locked profile,
 * an offline tab) are shown as toasts.
 */
@Composable
fun PlayOnHost(
    request: PlayOnRequest?,
    onDismiss: () -> Unit,
    onOpenRemote: (deviceId: String) -> Unit,
) {
    if (request == null) return
    val viewModel: PlayOnViewModel = hiltViewModel()
    val state by viewModel.watchState.collectAsStateWithLifecycle()
    val lastDeviceId by viewModel.lastDeviceId.collectAsStateWithLifecycle()
    val sendingTo by viewModel.sendingTo.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val currentRequest by rememberUpdatedState(request)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnOpenRemote by rememberUpdatedState(onOpenRemote)

    val send = { deviceId: String ->
        val sending = currentRequest
        viewModel.send(deviceId, sending.command) { outcome ->
            playOnMessage(outcome)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
            if (outcome is PlayOnOutcome.Sent) {
                sending.onSent?.invoke()
                currentOnDismiss()
                currentOnOpenRemote(outcome.deviceId)
            }
        }
    }
    LaunchedEffect(request) {
        request.targetDeviceId?.let { target ->
            request.targetDeviceId = null
            send(target)
        }
    }

    RemoteDevicePickerDialog(
        subtitle = request.label,
        state = state,
        lastDeviceId = lastDeviceId,
        sendingTo = sendingTo,
        onPick = { device -> send(device.deviceId) },
        onDismiss = onDismiss,
    )
}

/** The online browsers, last used first, then as the server sorts them (newest activity first). */
internal fun pickerOrder(devices: List<RemoteDeviceSummary>, lastDeviceId: String?): List<RemoteDeviceSummary> =
    devices.sortedWith(
        compareByDescending<RemoteDeviceSummary> { it.online }
            .thenByDescending { it.deviceId == lastDeviceId }
    )

@Composable
private fun RemoteDevicePickerDialog(
    subtitle: String,
    state: RemoteWatchState,
    lastDeviceId: String?,
    sendingTo: String?,
    onPick: (RemoteDeviceSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF1C1C1E))
                .padding(vertical = 18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.remote_picker_title),
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!state.loaded || state.connection == RemoteConnection.CONNECTING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            val devices = remember(state.devices, lastDeviceId) { pickerOrder(state.devices, lastDeviceId) }
            if (devices.isEmpty()) {
                RemoteDevicesEmpty(
                    state,
                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    hint = R.string.remote_picker_empty_hint,
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(devices, key = { it.deviceId }) { device ->
                        RemoteDeviceRow(
                            device = device,
                            isLastUsed = device.deviceId == lastDeviceId,
                            isSending = device.deviceId == sendingTo,
                            enabled = sendingTo == null && device.online,
                            onClick = { onPick(device) },
                        )
                    }
                }
            }
            Text(
                text = stringResource(R.string.remote_cancel),
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(end = 12.dp, top = 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}

/** No browsers: why (an error from the server) or how to get one ("Open ARVIO in a browser on …"). */
@Composable
internal fun RemoteDevicesEmpty(
    state: RemoteWatchState,
    modifier: Modifier = Modifier,
    @StringRes hint: Int = R.string.remote_devices_empty_hint,
) {
    val error = state.error?.takeIf { state.connection == RemoteConnection.FAILED }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when {
            error != null && error != RemoteError.NETWORK -> {
                Text(stringResource(remoteErrorMessage(error)), color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
            }
            !state.loaded -> {
                Text(stringResource(R.string.remote_connecting), color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
            }
            else -> {
                Text(
                    stringResource(R.string.remote_devices_empty),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    stringResource(hint, selfHostServerLabel()),
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp
                )
                if (error == RemoteError.NETWORK) {
                    Text(stringResource(R.string.remote_error_network), color = Color.White.copy(alpha = 0.5f), fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
internal fun RemoteDeviceRow(
    device: RemoteDeviceSummary,
    isLastUsed: Boolean,
    isSending: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val alpha = if (device.online) 1f else 0.45f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = if (device.isTv) Icons.Default.Tv else Icons.Default.Laptop,
            contentDescription = null,
            tint = Color.White.copy(alpha = alpha),
            modifier = Modifier.size(24.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = Color.White.copy(alpha = alpha),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (device.online) nowPlayingLine(device.status) else stringResource(R.string.remote_device_offline),
                color = Color.White.copy(alpha = 0.55f * alpha),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        when {
            isSending -> CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = Color.White
            )
            isLastUsed && device.online -> Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(stringResource(R.string.remote_device_last_used), color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp)
            }
        }
    }
}

/** "Dune: Part Two · Playing", "Severance S2 · E3 · Paused", or "Nothing playing". */
@Composable
internal fun nowPlayingLine(status: RemotePlayerStatus?): String {
    if (status == null) return stringResource(R.string.remote_device_idle)
    val media = status.media ?: return stringResource(R.string.remote_device_idle)
    val parts = mutableListOf<String>()
    val title = media.title?.takeIf { it.isNotBlank() }
    if (title != null) parts.add(title)
    episodeCode(media.mediaType, media.season, media.episode)?.let { parts.add(it) }
    parts.add(stringResource(stateLabel(status.state)))
    return parts.joinToString(" · ")
}

@Composable
internal fun episodeCode(type: RemoteMediaType, season: Int?, episode: Int?): String? =
    if (type == RemoteMediaType.TV && season != null && episode != null) {
        stringResource(R.string.remote_episode_code, season, episode)
    } else {
        null
    }

internal fun stateLabel(state: RemotePlayerState): Int = when (state) {
    RemotePlayerState.IDLE -> R.string.remote_state_idle
    RemotePlayerState.LOADING -> R.string.remote_state_loading
    RemotePlayerState.PLAYING -> R.string.remote_state_playing
    RemotePlayerState.PAUSED -> R.string.remote_state_paused
    RemotePlayerState.BUFFERING -> R.string.remote_state_buffering
    RemotePlayerState.ENDED -> R.string.remote_state_ended
    RemotePlayerState.ERROR -> R.string.remote_state_error
}
