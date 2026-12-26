package com.arflix.tv.data.remote

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.arflix.tv.MainActivity
import com.arflix.tv.data.model.MediaType
import com.arflix.tv.data.model.Profile
import com.arflix.tv.data.repository.AuthRepository
import com.arflix.tv.data.repository.IdleReturnCoordinator
import com.arflix.tv.data.repository.KidsContentFilter
import com.arflix.tv.data.repository.ProfileRepository
import com.arflix.tv.data.selfhost.SelfHostServer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/** The open player on this TV, as a phone's remote sees and drives it. Main thread only. */
interface TvRemotePlayer {
    fun status(): RemotePlayerStatus
    fun perform(command: RemoteCommand): RemoteCommandAck
}

/** A title a phone sent, waiting for the app's navigation to open it. */
data class TvPlayRequest(
    val command: RemoteCommand.PlayMedia,
    val profileId: String,
    /** A player left paused through an idle period is closing by itself; open this after it has. */
    val afterStalePlayer: Boolean,
    val receivedAtMs: Long,
)

/** What the TV receiver and the app's screens tell each other. */
object TvRemoteState {
    /** The profile picked (or its PIN entered) in the open app; null on the profile picker or when closed. */
    val sessionProfileId = MutableStateFlow<String?>(null)
    val appInForeground = MutableStateFlow(false)
    val player = MutableStateFlow<TvRemotePlayer?>(null)
    val pendingPlay = MutableStateFlow<TvPlayRequest?>(null)

    /** A request the app did not get to within this time is dropped, not played later by surprise. */
    const val PLAY_REQUEST_MAX_AGE_MS = 60_000L
}

/**
 * The profile a phone may play on: the one open in the app, or else the last one used, which
 * the app can open by itself. A profile with a PIN counts only while it is open.
 */
internal fun tvReceiverProfileId(sessionProfileId: String?, activeProfile: Profile?): String? =
    activeProfile?.takeIf { it.id == sessionProfileId || !it.isLocked }?.id

/** Why this TV can't take a title for [requestedProfileId], or null when it can. */
internal fun tvPlayRefusal(requestedProfileId: String?, receiverProfileId: String?, activeProfile: Profile?): String? = when {
    activeProfile == null -> RemoteAckErrors.NO_PROFILE
    requestedProfileId != activeProfile.id -> RemoteAckErrors.DIFFERENT_PROFILE
    receiverProfileId == null -> RemoteAckErrors.PROFILE_LOCKED
    else -> null
}

/**
 * The receiver side of remote control on a TV (web/docs/REMOTE-CONTROL.md): keeps this TV
 * listed on the self-hosted server, takes titles and player commands from phones in the
 * household, and reports the player's status. A browser tab does the same in
 * web/lib/remote/receiver.ts.
 */
@Singleton
class TvReceiver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: RemoteControlRepository,
    private val authRepository: AuthRepository,
    private val profileRepository: ProfileRepository,
    private val kidsContentFilter: dagger.Lazy<KidsContentFilter>,
    private val idleReturnCoordinator: dagger.Lazy<IdleReturnCoordinator>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tabId = UUID.randomUUID().toString().replace("-", "")
    private var job: Job? = null

    /** Starts listening; safe to call again. Idle until a self-hosted server is set. */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            SelfHostServer.baseUrl.collectLatest { base -> if (base != null) stayConnected() }
        }
    }

    private suspend fun stayConnected() {
        var failures = 0
        while (true) {
            if (authRepository.getAccessToken().isNullOrBlank()) {
                delay(SLOW_RETRY_MS)
                continue
            }
            var wait: Long? = null
            try {
                listen(onConnected = { failures = 0 })
            } catch (e: RemoteHttpException) {
                when (e.code) {
                    401 -> authRepository.refreshAccessToken()
                    // No remote routes here, or ids it will keep refusing.
                    400, 404 -> wait = UNAVAILABLE_RETRY_MS
                    // The server's device list is full.
                    503 -> wait = SLOW_RETRY_MS
                }
            } catch (e: IOException) {
                Log.d(TAG, "receiver stream ended: ${e.message}")
            }
            delay(wait ?: minOf(MAX_BACKOFF_MS, 1_000L shl failures.coerceAtMost(5)))
            failures++
        }
    }

    private suspend fun listen(onConnected: () -> Unit) = coroutineScope {
        var reporter: Job? = null
        repository.receiverEvents(tabId).collect { event ->
            when (event.event) {
                "hello" -> {
                    onConnected()
                    reporter?.cancel()
                    reporter = launch { reportStatus() }
                }
                // Not a child of this connection: a title being opened must survive a reconnect.
                "command" -> scope.launch { handle(event.data) }
            }
        }
        reporter?.cancel()
    }

    // ---- status ----

    private data class Report(val player: TvRemotePlayer?, val profileId: String?, val profileName: String?, val active: Boolean)

    private val reports: Flow<Report> = combine(
        TvRemoteState.player, TvRemoteState.sessionProfileId, profileRepository.activeProfile, TvRemoteState.appInForeground
    ) { player, session, profile, foreground ->
        val profileId = tvReceiverProfileId(session, profile)
        Report(player, profileId, profile?.name?.takeIf { profileId != null }, foreground)
    }.distinctUntilChanged()

    /** Posts every change at once, and the position every few seconds while playing. */
    private suspend fun reportStatus() = reports.collectLatest { report ->
        var sent: RemotePlayerStatus? = null
        var sentAt = 0L
        var posted = false
        do {
            val status = report.player?.let { player -> onMain { player.status() } }?.copy(profileName = report.profileName)
            val now = SystemClock.elapsedRealtime()
            if (!posted || needsPost(sent, status, now - sentAt)) {
                posted = repository.postReceiverStatus(tabId, report.active, report.profileId, status)
                sent = status
                sentAt = now
            }
            delay(STATUS_TICK_MS)
        } while (report.player != null || !posted)
    }

    // ---- commands ----

    private suspend fun handle(data: String) {
        val json = RemoteJson.objectOrNull(data) ?: return
        val commandId = json.optString("commandId", "").takeIf { it.isNotEmpty() } ?: return
        val ack = try {
            when (val command = RemoteJson.parseCommand(json.optJSONObject("command"))) {
                null -> refused(RemoteAckErrors.INVALID_COMMAND)
                is RemoteCommand.PlayMedia -> play(command)
                else -> {
                    val player = TvRemoteState.player.value
                    if (player == null) refused(RemoteAckErrors.NOT_PLAYING) else onMain { player.perform(command) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "command failed", e)
            refused(RemoteAckErrors.FAILED)
        }
        repository.postReceiverAck(commandId, ack)
    }

    private suspend fun play(command: RemoteCommand.PlayMedia): RemoteCommandAck {
        val profile = profileRepository.activeProfile.first()
        val receiverProfileId = tvReceiverProfileId(TvRemoteState.sessionProfileId.value, profile)
        tvPlayRefusal(command.profileId, receiverProfileId, profile)?.let { return refused(it) }
        val mediaType = if (command.media.mediaType == RemoteMediaType.TV) MediaType.TV else MediaType.MOVIE
        if (!kidsContentFilter.get().isAllowed(mediaType, command.media.tmdbId)) return refused(RemoteAckErrors.KIDS_BLOCKED)

        val inForeground = TvRemoteState.appInForeground.value
        if (!inForeground && !canOpenFromBackground(context)) {
            TvOpenPermission.askAgain(context)
            return refused(RemoteAckErrors.CANNOT_OPEN)
        }
        val stalePlayer = onMain {
            val coordinator = idleReturnCoordinator.get()
            val playerOpen = coordinator.isPlayerOpen
            coordinator.onUserInteraction() && playerOpen
        }
        TvRemoteState.pendingPlay.value = TvPlayRequest(
            command, receiverProfileId!!, stalePlayer, SystemClock.elapsedRealtime()
        )
        if (!inForeground) onMain { bringAppToFront() }
        val exact = command.stream?.toPlayableTvSource() != null
        return RemoteCommandAck(ok = true, mode = if (exact) RemotePlayMode.EXACT else RemotePlayMode.AUTO)
    }

    private fun bringAppToFront() {
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) {
            runCatching {
                @Suppress("DEPRECATION")
                power.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "arvio:play-on"
                ).acquire(WAKE_MS)
            }.onFailure { Log.w(TAG, "could not wake the screen: ${it.message}") }
        }
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
    }

    private fun refused(error: String) = RemoteCommandAck(ok = false, error = error)

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    companion object {
        private const val TAG = "TvReceiver"
        private const val SLOW_RETRY_MS = 60_000L
        private const val UNAVAILABLE_RETRY_MS = 5 * 60_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val STATUS_TICK_MS = 1_000L
        private const val STATUS_PLAYING_MS = 5_000L
        private const val WAKE_MS = 10_000L

        /** Since Android 10 an app in the background needs "Display over other apps" to open itself. */
        fun canOpenFromBackground(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)

        /** Whether [status] is worth posting after [sent] went out [elapsedMs] ago. */
        internal fun needsPost(sent: RemotePlayerStatus?, status: RemotePlayerStatus?, elapsedMs: Long): Boolean {
            if (sent == null || status == null) return sent != status
            if (sent.copy(positionSeconds = null, updatedAt = 0L) != status.copy(positionSeconds = null, updatedAt = 0L)) return true
            val playing = status.state == RemotePlayerState.PLAYING
            if (playing && elapsedMs >= STATUS_PLAYING_MS) return true
            // A seek: the position is not where playing on would have brought it.
            val expected = (sent.positionSeconds ?: 0.0) + if (playing) elapsedMs / 1000.0 else 0.0
            return abs((status.positionSeconds ?: 0.0) - expected) > 2.0
        }
    }
}

/** Whether to ask the TV's user to let ARVIO open itself; asked once, and again after a phone needed it. */
object TvOpenPermission {
    private const val PREFS = "tv_play_on"
    private const val DISMISSED = "open_permission_dismissed"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun shouldAsk(context: Context): Boolean =
        !TvReceiver.canOpenFromBackground(context) && !prefs(context).getBoolean(DISMISSED, false)

    fun dismiss(context: Context) = prefs(context).edit().putBoolean(DISMISSED, true).apply()

    fun askAgain(context: Context) = prefs(context).edit().remove(DISMISSED).apply()
}
