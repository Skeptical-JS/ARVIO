package com.arflix.tv.ui.screens.selfhost

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.arflix.tv.R
import com.arflix.tv.data.repository.AuthRepository
import com.arflix.tv.data.selfhost.SelfHostServer
import com.arflix.tv.data.selfhost.TvLoginLink
import com.arflix.tv.ui.theme.BackgroundElevated
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The phone's side of [TvLoginLink]: asks, then sends the TV a session of its own. */
@HiltViewModel
class TvLoginViewModel @Inject constructor(private val authRepository: AuthRepository) : ViewModel() {
    enum class Step { ASK, SENDING, SENT, FAILED }

    private val _step = MutableStateFlow(Step.ASK)
    val step: StateFlow<Step> = _step.asStateFlow()

    fun send(link: TvLoginLink) {
        if (_step.value == Step.SENDING) return
        _step.value = Step.SENDING
        viewModelScope.launch {
            _step.value = if (authRepository.logInTv(link)) Step.SENT else Step.FAILED
        }
    }

    fun close() {
        TvLoginLink.pending.value = null
        _step.value = Step.ASK
    }
}

/** Shown on a phone opened by the TV's login code. */
@Composable
fun TvLoginHost() {
    val pending by TvLoginLink.pending.collectAsState()
    val link = pending ?: return
    val viewModel: TvLoginViewModel = hiltViewModel()
    val step by viewModel.step.collectAsStateWithLifecycle()
    val serverUrl by SelfHostServer.baseUrl.collectAsState()
    val server = serverUrl
    TvLoginDialog(link.matchCode, server, step, onSend = { viewModel.send(link) }, onClose = viewModel::close)
}

@Composable
internal fun TvLoginDialog(
    matchCode: String,
    server: String?,
    step: TvLoginViewModel.Step,
    onSend: () -> Unit,
    onClose: () -> Unit,
) {
    val asking = server != null && (step == TvLoginViewModel.Step.ASK || step == TvLoginViewModel.Step.FAILED)
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = BackgroundElevated,
        titleContentColor = Color.White,
        textContentColor = Color.White.copy(alpha = 0.8f),
        title = { Text(stringResource(R.string.tv_login_confirm_title)) },
        text = {
            Text(
                when {
                    server == null -> stringResource(R.string.tv_login_no_server)
                    step == TvLoginViewModel.Step.ASK -> stringResource(R.string.tv_login_confirm_text, server, matchCode)
                    step == TvLoginViewModel.Step.SENDING -> stringResource(R.string.tv_login_sending)
                    step == TvLoginViewModel.Step.SENT -> stringResource(R.string.tv_login_sent)
                    else -> stringResource(R.string.tv_login_failed)
                }
            )
        },
        confirmButton = {
            if (asking) {
                TextButton(onClick = onSend) {
                    Text(
                        stringResource(if (step == TvLoginViewModel.Step.FAILED) R.string.tv_login_retry else R.string.tv_login_confirm),
                        color = Color.White,
                    )
                }
            }
        },
        dismissButton = {
            if (step != TvLoginViewModel.Step.SENDING) {
                TextButton(onClick = onClose) {
                    Text(stringResource(if (asking) R.string.cancel else R.string.close), color = Color.White.copy(alpha = 0.7f))
                }
            }
        },
    )
}
