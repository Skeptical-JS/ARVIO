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
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.data.repository.AuthRepository
import com.arflix.tv.data.repository.CloudSyncRepository
import com.arflix.tv.data.repository.IdleReturnCoordinator
import com.arflix.tv.data.repository.KidsContentFilter
import com.arflix.tv.data.repository.ProfileRepository
import com.arflix.tv.data.repository.ProfileSwitcher
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.device.StreamDeviceFit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    /** Already the active profile; the open app may still have to show it. */
    val profileId: String,
    /** The phone's source, when this TV can reach and decode it; null: find one by [preferred] or rank. */
    val source: StreamSource?,
    /** The add-on and release to look for first; null when this TV can't decode that release. */
    val preferred: RemoteStream?,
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
 * The profile someone is using on this TV: the one open in the app while the app is on screen or
 * playing. Null on the profile picker or with the app closed; a phone's profile is opened then.
 */
internal fun tvProfileInUse(sessionProfileId: String?, inForeground: Boolean, playerOpen: Boolean): String? =
    sessionProfileId?.takeIf { inForeground || playerOpen }

/** Why this TV can't take a title for [requestedProfileId], or null when it can. */
internal fun tvPlayRefusal(requestedProfileId: String?, profileInUse: String?): String? = when {
    requestedProfileId == null -> RemoteAckErrors.NO_PROFILE
    profileInUse != null && profileInUse != requestedProfileId -> RemoteAckErrors.DIFFERENT_PROFILE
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
    private val profileSwitcher: dagger.Lazy<ProfileSwitcher>,
    private val cloudSyncRepository: dagger.Lazy<CloudSyncRepository>,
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
        val profileId = tvProfileInUse(session, foreground, player != null)
        Report(player, profileId, profile?.name?.takeIf { profile.id == profileId }, foreground)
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

    /**
     * Opens the title on the phone's profile, signing in to that profile first when nobody is
     * using this TV. Its PIN is not asked for again: the phone sends the profile open there,
     * which took the PIN on the phone, and only this household's devices reach this server.
     */
    private suspend fun play(command: RemoteCommand.PlayMedia): RemoteCommandAck {
        val inForeground = TvRemoteState.appInForeground.value
        val profileInUse = tvProfileInUse(
            TvRemoteState.sessionProfileId.value, inForeground, TvRemoteState.player.value != null
        )
        tvPlayRefusal(command.profileId, profileInUse)?.let { return refused(it) }
        if (!inForeground && !canOpenFromBackground(context)) {
            TvOpenPermission.askAgain(context)
            return refused(RemoteAckErrors.CANNOT_OPEN)
        }
        val profile = findProfile(command.profileId!!) ?: return refused(RemoteAckErrors.NO_PROFILE)
        if (profileInUse == null) profileSwitcher.get().switchTo(profile)
        // After the switch: the filter follows the active profile.
        val mediaType = if (command.media.mediaType == RemoteMediaType.TV) MediaType.TV else MediaType.MOVIE
        if (!kidsContentFilter.get().isAllowed(mediaType, command.media.tmdbId)) return refused(RemoteAckErrors.KIDS_BLOCKED)

        val decodable = command.stream?.takeIf { StreamDeviceFit.fits(it.formatText(), StreamDeviceFit.support(context)) }
        val source = decodable?.toPlayableTvSource()
        val stalePlayer = onMain {
            val coordinator = idleReturnCoordinator.get()
            val playerOpen = coordinator.isPlayerOpen
            coordinator.onUserInteraction() && playerOpen
        }
        TvRemoteState.pendingPlay.value = TvPlayRequest(
            command, profile.id, source, decodable, stalePlayer, SystemClock.elapsedRealtime()
        )
        if (!inForeground) onMain { bringAppToFront() }
        return RemoteCommandAck(ok = true, mode = if (source != null) RemotePlayMode.EXACT else RemotePlayMode.AUTO)
    }

    /** The household profile [id]; one made on another device a moment ago is fetched first. */
    private suspend fun findProfile(id: String): Profile? {
        suspend fun local() = profileRepository.getProfiles().firstOrNull { it.id == id }
        local()?.let { return it }
        // Not cancelled by the timeout: a half-applied pull is worse than a late one.
        val pull = scope.async { runCatching { cloudSyncRepository.get().pullFromCloud() } }
        withTimeoutOrNull(PROFILE_PULL_WAIT_MS) { pull.await() }
        return local()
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
        /** Within the 5 s the server waits for an answer. */
        private const val PROFILE_PULL_WAIT_MS = 3_500L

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
