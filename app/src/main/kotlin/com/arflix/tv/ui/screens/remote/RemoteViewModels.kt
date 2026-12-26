package com.arflix.tv.ui.screens.remote

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arflix.tv.R
import com.arflix.tv.data.remote.RemoteAckErrors
import com.arflix.tv.data.remote.RemoteCommand
import com.arflix.tv.data.remote.RemoteCommandAck
import com.arflix.tv.data.remote.RemoteControlRepository
import com.arflix.tv.data.remote.RemoteError
import com.arflix.tv.data.remote.RemotePlayMode
import com.arflix.tv.data.remote.RemoteResult
import com.arflix.tv.data.remote.RemoteWatchState
import com.arflix.tv.data.repository.ProfileManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What came of sending a title to a browser. */
sealed interface PlayOnOutcome {
    /** The tab has it. [ack] null: delivered, but the tab hasn't answered yet. */
    data class Sent(val deviceId: String, val ack: RemoteCommandAck?) : PlayOnOutcome
    /** The tab answered no ([RemoteAckErrors]). */
    data class Refused(val ack: RemoteCommandAck) : PlayOnOutcome
    data class Failed(val error: RemoteError) : PlayOnOutcome
}

/** The message to show for an outcome; null when a successful send needs none. */
@StringRes
internal fun playOnMessage(outcome: PlayOnOutcome): Int? = when (outcome) {
    is PlayOnOutcome.Sent -> when {
        outcome.ack == null -> R.string.remote_play_on_no_answer
        outcome.ack?.mode == RemotePlayMode.AUTO -> R.string.remote_play_on_auto
        else -> null
    }
    is PlayOnOutcome.Refused -> ackErrorMessage(outcome.ack.error)
    is PlayOnOutcome.Failed -> remoteErrorMessage(outcome.error)
}

@StringRes
internal fun ackErrorMessage(error: String?): Int = when (error) {
    RemoteAckErrors.PROFILE_LOCKED -> R.string.remote_error_profile_locked
    RemoteAckErrors.DIFFERENT_PROFILE -> R.string.remote_error_different_profile
    RemoteAckErrors.NO_PROFILE -> R.string.remote_error_no_profile
    RemoteAckErrors.KIDS_BLOCKED -> R.string.remote_error_kids_blocked
    RemoteAckErrors.NOT_PLAYING -> R.string.remote_error_not_playing
    RemoteAckErrors.CANNOT_OPEN -> R.string.remote_error_cannot_open
    RemoteAckErrors.UNSUPPORTED -> R.string.remote_error_unsupported
    RemoteAckErrors.DISABLED -> R.string.remote_error_disabled
    RemoteAckErrors.INVALID_COMMAND -> R.string.remote_error_invalid
    else -> R.string.remote_error_failed
}

@StringRes
internal fun remoteErrorMessage(error: RemoteError): Int = when (error) {
    RemoteError.DEVICE_OFFLINE -> R.string.remote_error_device_offline
    RemoteError.UNAUTHORIZED -> R.string.remote_error_unauthorized
    RemoteError.NOT_FOUND -> R.string.remote_error_not_found
    RemoteError.INVALID -> R.string.remote_error_invalid
    RemoteError.NOT_CONFIGURED -> R.string.remote_error_not_configured
    RemoteError.NETWORK -> R.string.remote_error_network
}

/** Folds a watch stream into the state a screen draws. */
private fun Flow<com.arflix.tv.data.remote.RemoteWatchEvent>.toWatchState(): Flow<RemoteWatchState> =
    runningFold(RemoteWatchState()) { state, event -> state.reduce(event, RemoteControlRepository.nowMs()) }

/** The "Play on" device picker: lists the browsers on this phone's profile and sends a title to one. */
@HiltViewModel
class PlayOnViewModel @Inject constructor(
    private val repository: RemoteControlRepository,
    private val profileManager: ProfileManager,
) : ViewModel() {

    val watchState: StateFlow<RemoteWatchState> = repository.watch(null)
        .toWatchState()
        .combine(profileManager.activeProfileId) { state, profileId -> state.forProfile(profileId) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RemoteWatchState())

    val lastDeviceId: StateFlow<String?> = repository.lastDeviceId
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _sendingTo = MutableStateFlow<String?>(null)
    val sendingTo: StateFlow<String?> = _sendingTo.asStateFlow()

    /** Sends [command] to [deviceId] with this phone's active profile, then reports on the main thread. */
    fun send(deviceId: String, command: RemoteCommand.PlayMedia, onResult: (PlayOnOutcome) -> Unit) {
        if (_sendingTo.value != null) return
        _sendingTo.value = deviceId
        viewModelScope.launch {
            val profileId = command.profileId ?: profileManager.getProfileId()
                .takeIf { it.isNotBlank() && it != DEFAULT_PROFILE_ID }
            val outcome = when (val result = repository.sendCommand(deviceId, command.copy(profileId = profileId))) {
                is RemoteResult.Failed -> PlayOnOutcome.Failed(result.error)
                is RemoteResult.Ok -> {
                    val ack = result.value.ack
                    if (ack != null && !ack.ok) PlayOnOutcome.Refused(ack)
                    else PlayOnOutcome.Sent(deviceId, ack)
                }
            }
            if (outcome is PlayOnOutcome.Sent) repository.setLastDeviceId(deviceId)
            _sendingTo.value = null
            onResult(outcome)
        }
    }

    private companion object {
        /** ProfileManager's id when no profile is chosen; not a real profile on the server. */
        const val DEFAULT_PROFILE_ID = "default"
    }
}

/** The remote control screen: one browser's player, or the list to pick one from. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RemoteControlViewModel @Inject constructor(
    private val repository: RemoteControlRepository,
) : ViewModel() {

    private val _selectedDeviceId = MutableStateFlow<String?>(null)
    val selectedDeviceId: StateFlow<String?> = _selectedDeviceId.asStateFlow()
    private var opened = false

    val watchState: StateFlow<RemoteWatchState> = _selectedDeviceId
        .flatMapLatest { id -> repository.watch(id).toWatchState() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RemoteWatchState())

    val lastDeviceId: StateFlow<String?> = repository.lastDeviceId
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val messageChannel = Channel<Int>(Channel.BUFFERED)
    /** One-off messages (string resources) for a toast. */
    val messages: Flow<Int> = messageChannel.receiveAsFlow()

    /** The navigation argument, applied once so a picked device survives recomposition. */
    fun open(deviceId: String?) {
        if (opened) return
        opened = true
        _selectedDeviceId.value = deviceId
    }

    fun select(deviceId: String?) {
        _selectedDeviceId.value = deviceId
        if (deviceId != null) viewModelScope.launch { repository.setLastDeviceId(deviceId) }
    }

    fun send(command: RemoteCommand) {
        val deviceId = _selectedDeviceId.value ?: return
        viewModelScope.launch {
            when (val result = repository.sendCommand(deviceId, command)) {
                is RemoteResult.Failed -> messageChannel.trySend(remoteErrorMessage(result.error))
                is RemoteResult.Ok -> {
                    val ack = result.value.ack
                    if (ack != null && !ack.ok) messageChannel.trySend(ackErrorMessage(ack.error))
                }
            }
        }
    }
}
