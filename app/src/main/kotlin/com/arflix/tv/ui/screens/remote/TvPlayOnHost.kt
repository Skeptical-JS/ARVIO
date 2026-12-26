package com.arflix.tv.ui.screens.remote

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.navigation.NavHostController
import com.arflix.tv.BuildConfig
import com.arflix.tv.R
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.Profile
import com.arflix.tv.data.remote.RemoteMediaType
import com.arflix.tv.data.remote.TvOpenPermission
import com.arflix.tv.data.remote.TvPlayRequest
import com.arflix.tv.data.remote.TvRemoteState
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.navigation.Screen
import com.arflix.tv.ui.screens.player.PhoneSentTitle
import com.arflix.tv.ui.screens.player.PickedSourceHandoff
import com.arflix.tv.ui.theme.BackgroundElevated
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Play on" for this TV: opens the title a phone sent ([TvRemoteState.pendingPlay]) and tells
 * the receiver which profile is open. The receiver has already made the phone's profile the
 * active one; [onOpenProfile] marks it as picked, as choosing it on the profile picker does.
 */
@Composable
internal fun TvPlayOnHost(
    navController: NavHostController,
    activeProfile: Profile?,
    sessionProfileId: String?,
    currentRoute: String?,
    onOpenProfile: (String) -> Unit,
) {
    DisposableEffect(sessionProfileId) {
        TvRemoteState.sessionProfileId.value = sessionProfileId
        onDispose { TvRemoteState.sessionProfileId.value = null }
    }
    val request by TvRemoteState.pendingPlay.collectAsState()
    LaunchedEffect(request, activeProfile?.id, currentRoute != null) {
        val play = request ?: return@LaunchedEffect
        val fresh = SystemClock.elapsedRealtime() - play.receivedAtMs <= TvRemoteState.PLAY_REQUEST_MAX_AGE_MS
        // The switch to the phone's profile may reach this screen a moment after the request.
        if (fresh && (currentRoute == null || activeProfile?.id != play.profileId)) return@LaunchedEffect
        if (fresh) {
            if (play.afterStalePlayer) {
                withTimeoutOrNull(STALE_PLAYER_EXIT_MS) {
                    while (navController.currentDestination?.route?.startsWith("player") == true) delay(100L)
                }
            }
            val profileChanges = sessionProfileId != play.profileId
            onOpenProfile(play.profileId)
            navController.openRemoteTitle(play, profileChanges)
        }
        TvRemoteState.pendingPlay.compareAndSet(play, null)
    }

    val serverUrl by SelfHostServer.baseUrl.collectAsState()
    if (BuildConfig.TV_RECEIVER_SERVICE && serverUrl != null && currentRoute == Screen.Home.route) TvOpenPermissionPrompt()
}

private const val STALE_PLAYER_EXIT_MS = 3_000L

private fun NavHostController.openRemoteTitle(request: TvPlayRequest, profileChanges: Boolean) {
    if (profileChanges || currentDestination?.route == Screen.ProfileSelection.route) {
        // Back from the player then leads to this profile's Home; no screen of another profile stays.
        navigate(Screen.Home.route) { popUpTo(graph.id) { inclusive = true } }
    }
    val media = request.command.media
    val mediaType = if (media.mediaType == RemoteMediaType.TV) MediaType.TV else MediaType.MOVIE
    PhoneSentTitle.put(mediaType, media.tmdbId)
    if (mediaType == MediaType.TV && (media.season == null || media.episode == null)) {
        // No episode named: the details page picks the next one, as its Play button does.
        navigate(Screen.Details.createRoute(mediaType, media.tmdbId, autoPlay = true)) {
            popUpTo(Screen.Player.route) { inclusive = true }
        }
        return
    }
    val source = request.source
    if (source != null) PickedSourceHandoff.put(source, listOf(source))
    val stream = request.preferred
    navigate(
        Screen.Player.createRoute(
            mediaType = mediaType,
            mediaId = media.tmdbId,
            seasonNumber = media.season,
            episodeNumber = media.episode,
            imdbId = media.imdbId,
            streamUrl = source?.url,
            preferredAddonId = stream?.addonId,
            preferredSourceName = stream?.source,
            preferredBingeGroup = stream?.behaviorHints?.bingeGroup,
            startPositionMs = request.command.startPositionSeconds?.let { (it * 1000).toLong() },
        )
    ) {
        popUpTo(Screen.Player.route) { inclusive = true }
    }
}

/** Asks once for "Display over other apps", which Android requires to open a closed app. */
@Composable
private fun TvOpenPermissionPrompt() {
    val context = LocalContext.current
    var asking by remember { mutableStateOf(TvOpenPermission.shouldAsk(context)) }
    if (!asking) return
    val close = {
        TvOpenPermission.dismiss(context)
        asking = false
    }
    val focus = remember { FocusRequester() }
    Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(16.dp), color = BackgroundElevated, contentColor = Color.White) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.tv_open_permission_title), fontSize = 22.sp)
                Text(stringResource(R.string.tv_open_permission_text), fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            close()
                            openOverlaySettings(context)
                        },
                        modifier = Modifier.focusRequester(focus),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    ) { Text(stringResource(R.string.tv_open_permission_allow)) }
                    Button(
                        onClick = close,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray, contentColor = Color.White),
                    ) { Text(stringResource(R.string.tv_open_permission_later)) }
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}

private fun openOverlaySettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, R.string.tv_open_permission_unavailable, Toast.LENGTH_LONG).show()
    }
}
