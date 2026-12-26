package com.arflix.tv.ui.screens.selfhost

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arflix.tv.R
import com.arflix.tv.data.repository.AuthRepository
import com.arflix.tv.data.repository.CloudSyncRepository
import com.arflix.tv.data.selfhost.SelfHostFirstConnect
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.data.selfhost.TvLogin
import com.arflix.tv.util.AppLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

data class SelfHostUiState(
    /** The server this install syncs with; null on ARVIO Cloud. */
    val serverUrl: String? = null,
    val showConnectDialog: Boolean = false,
    val showChoiceDialog: Boolean = false,
    /** The server address the choice dialog is about. */
    val choiceServerUrl: String? = null,
    val isWorking: Boolean = false,
    /** What is happening while [isWorking]. */
    val status: String? = null,
    val error: String? = null,
    /** Set once a connect finished; the host shows it and calls [SelfHostServerViewModel.onConnectedHandled]. */
    val connectedMessage: String? = null
) {
    val isDialogOpen: Boolean get() = showConnectDialog || showChoiceDialog
}

/**
 * Connects this install to a self-hosted ARVIO web server (sign-in and account sync there instead
 * of ARVIO Cloud) and disconnects it again. Shared by Settings and the profile picker.
 */
@HiltViewModel
class SelfHostServerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val authRepository: AuthRepository,
    private val cloudSyncRepository: CloudSyncRepository
) : ViewModel() {

    private enum class FirstSync { MERGE_PHONE, USE_SERVER }

    /** A server session waiting for the user's first-connect choice, with the server's document. */
    private var pendingSession: AuthRepository.SelfHostSession? = null
    private var pendingServerPayload: String? = null

    private val _uiState = MutableStateFlow(SelfHostUiState(serverUrl = SelfHostServer.current()))
    val uiState: StateFlow<SelfHostUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            SelfHostServer.baseUrl.collect { url -> _uiState.update { it.copy(serverUrl = url) } }
        }
    }

    fun openConnectDialog() {
        if (SelfHostServer.isActive || _uiState.value.isWorking) return
        _uiState.update { it.copy(showConnectDialog = true, error = null, status = null) }
    }

    fun dismissConnectDialog() {
        if (_uiState.value.isWorking) return
        _uiState.update { it.copy(showConnectDialog = false, error = null, status = null) }
    }

    fun connect(rawUrl: String, password: String) = connect { authRepository.requestSelfHostSession(rawUrl, password) }

    /** Connects this TV with the session a phone sent it. */
    fun connect(login: TvLogin) = connect {
        Result.success(AuthRepository.SelfHostSession(login.baseUrl, login.accessToken, login.refreshToken))
    }

    private fun connect(requestSession: suspend () -> Result<AuthRepository.SelfHostSession>) {
        if (_uiState.value.isWorking || SelfHostServer.isActive) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(isWorking = true, error = null, status = context.getString(R.string.selfhost_status_connecting))
            }
            val session = requestSession().getOrElse { error ->
                fail(error.message)
                return@launch
            }
            val serverPayload = authRepository.loadSelfHostAccountPayload(session).getOrElse { error ->
                fail(error.message)
                return@launch
            }
            val localPayload = try {
                cloudSyncRepository.buildCloudSnapshotJson()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            when (SelfHostFirstConnect.decide(serverPayload, localPayload)) {
                SelfHostFirstConnect.Action.UPLOAD_PHONE -> finish(session, serverPayload, FirstSync.MERGE_PHONE)
                SelfHostFirstConnect.Action.USE_SERVER -> finish(session, serverPayload, FirstSync.USE_SERVER)
                SelfHostFirstConnect.Action.ASK -> {
                    pendingSession = session
                    pendingServerPayload = serverPayload
                    _uiState.update {
                        it.copy(
                            isWorking = false,
                            status = null,
                            showConnectDialog = false,
                            showChoiceDialog = true,
                            choiceServerUrl = session.baseUrl
                        )
                    }
                }
            }
        }
    }

    /** "Merge this phone into the server": upload this device's data, merged with the server's. */
    fun chooseMerge() = resolveChoice(FirstSync.MERGE_PHONE)

    /** "Use the server's data": replace this device's data with the server's. */
    fun chooseUseServer() = resolveChoice(FirstSync.USE_SERVER)

    fun cancelChoice() {
        if (_uiState.value.isWorking) return
        pendingSession = null
        pendingServerPayload = null
        _uiState.update { it.copy(showChoiceDialog = false, choiceServerUrl = null) }
    }

    private fun resolveChoice(firstSync: FirstSync) {
        val session = pendingSession ?: return
        if (_uiState.value.isWorking) return
        val serverPayload = pendingServerPayload
        pendingSession = null
        pendingServerPayload = null
        viewModelScope.launch { finish(session, serverPayload, firstSync) }
    }

    private suspend fun finish(
        session: AuthRepository.SelfHostSession,
        serverPayload: String?,
        firstSync: FirstSync
    ) {
        _uiState.update {
            it.copy(
                isWorking = true,
                showChoiceDialog = false,
                showConnectDialog = true,
                error = null,
                status = context.getString(R.string.selfhost_status_syncing)
            )
        }

        // Leaving ARVIO Cloud: upload what it has not seen yet, as signing out does, so that
        // account is not left behind. Best effort; the local data stays either way.
        if (!authRepository.getCurrentUserId().isNullOrBlank()) {
            withTimeoutOrNull(5_000L) {
                runCatching { cloudSyncRepository.pushToCloud(force = true) }
            }
        }

        when (firstSync) {
            FirstSync.MERGE_PHONE -> {
                if (serverPayload != null) {
                    runCatching { cloudSyncRepository.foldRemoteWatchHistoryIntoLocal(serverPayload) }
                        .onFailure { AppLogger.recordException(it, mapOf("error_area" to "SelfHost", "flow" to "fold_history")) }
                }
                cloudSyncRepository.markLocalStateDirtyNow()
            }
            FirstSync.USE_SERVER -> cloudSyncRepository.discardPendingLocalChanges()
        }

        val activated = when (firstSync) {
            FirstSync.MERGE_PHONE -> {
                // Upload before the account is announced: the auth-state observers (Settings, the
                // app) pull from the server as soon as it signs in, and that pull would replace
                // this device's profiles before they reach the server. The upload merges into the
                // server's document (profiles of both kept). A failed upload undoes the connect,
                // leaving this device's data as it was.
                val stored = authRepository.storeSelfHostSession(session)
                if (stored.isFailure) {
                    stored
                } else {
                    cloudSyncRepository.pushLocalSnapshotThen(60_000L) { pushed ->
                        if (pushed.isSuccess) {
                            authRepository.signInToStoredSelfHostSession(session)
                        } else {
                            authRepository.abandonSelfHostSession()
                            Result.failure<Unit>(pushed.exceptionOrNull() ?: IllegalStateException())
                        }
                    }
                }
            }
            FirstSync.USE_SERVER -> authRepository.activateSelfHostSession(session)
        }
        if (activated.isFailure) {
            fail(activated.exceptionOrNull()?.message)
            return
        }

        // MERGE_PHONE: the pull brings the merged result, including the server's profiles, here.
        val synced = withTimeoutOrNull(60_000L) {
            cloudSyncRepository.pullFromCloud(pushPendingLocalFirst = false)
        }.let { it != null && it != CloudSyncRepository.RestoreResult.FAILED }
        runCatching { cloudSyncRepository.rememberRemoteRevision() }

        _uiState.update {
            it.copy(
                isWorking = false,
                status = null,
                showConnectDialog = false,
                choiceServerUrl = null,
                connectedMessage = context.getString(
                    if (synced) R.string.selfhost_connected else R.string.selfhost_connected_sync_failed,
                    session.baseUrl
                )
            )
        }
    }

    fun onConnectedHandled() {
        _uiState.update { it.copy(connectedMessage = null) }
    }

    /**
     * Signs out of the server and returns to ARVIO Cloud: like signing out, this device's
     * account data is cleared (it stays on the server) and the app restarts.
     */
    fun disconnect() {
        if (_uiState.value.isWorking) return
        viewModelScope.launch {
            _uiState.update { it.copy(isWorking = true) }
            authRepository.disconnectSelfHost()
            com.arflix.tv.util.restartApp(context)
        }
    }

    private fun fail(message: String?) {
        _uiState.update {
            it.copy(
                isWorking = false,
                status = null,
                showChoiceDialog = false,
                showConnectDialog = true,
                error = message?.takeIf { text -> text.isNotBlank() }
                    ?: context.getString(R.string.selfhost_error_unreachable)
            )
        }
    }
}
