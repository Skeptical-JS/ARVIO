package com.arflix.tv.ui.screens.selfhost

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import com.arflix.tv.R
import com.arflix.tv.ui.components.CloudModalScrim
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.BackgroundElevated
import com.arflix.tv.ui.theme.ErrorRed
import com.arflix.tv.ui.theme.Pink
import com.arflix.tv.ui.theme.SuccessGreen
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.LocalDeviceType

/**
 * The "Use my own server" dialogs: the server address, then (when both this device and the server
 * already have data) the first-connect choice. [onConnected] runs once the connection is made and
 * the first sync has run.
 */
@Composable
fun SelfHostServerDialogs(
    viewModel: SelfHostServerViewModel,
    onConnected: () -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state.connectedMessage) {
        val message = state.connectedMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.onConnectedHandled()
        onConnected()
    }

    when {
        state.showChoiceDialog -> SelfHostChoiceModal(
            serverUrl = state.choiceServerUrl.orEmpty(),
            onMerge = viewModel::chooseMerge,
            onUseServer = viewModel::chooseUseServer,
            onDismiss = viewModel::cancelChoice
        )
        state.showConnectDialog -> SelfHostConnectModal(
            isWorking = state.isWorking,
            status = state.status,
            error = state.error,
            onConnect = { url, password -> viewModel.connect(url, password) },
            onPhoneLogin = { login -> viewModel.connect(login) },
            onDismiss = viewModel::dismissConnectDialog
        )
    }
}

@Composable
private fun SelfHostModalCard(
    onDismiss: () -> Unit,
    onKey: (androidx.compose.ui.input.key.KeyEvent) -> Boolean,
    maxWidth: androidx.compose.ui.unit.Dp = 600.dp,
    content: @Composable () -> Unit
) {
    val touchDevice = LocalDeviceType.current.isTouchDevice()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = !touchDevice
        )
    ) {
        CloudModalScrim(
            onDismiss = onDismiss,
            modifier = if (touchDevice) Modifier.systemBarsPadding().imePadding() else Modifier
        ) {
            Column(
                modifier = Modifier
                    .then(
                        if (touchDevice) Modifier.fillMaxWidth(0.92f).widthIn(max = maxWidth)
                        else Modifier.widthIn(max = maxWidth).fillMaxWidth()
                    )
                    .then(
                        if (touchDevice) Modifier
                            .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.88f)
                            .verticalScroll(rememberScrollState())
                        else Modifier
                    )
                    .background(BackgroundElevated, RoundedCornerShape(16.dp))
                    .padding(if (touchDevice) 20.dp else 32.dp)
                    .onPreviewKeyEvent { event -> if (touchDevice) false else onKey(event) },
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SelfHostButton(
    text: String,
    focused: Boolean,
    primary: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    focused -> SuccessGreen
                    primary -> Pink.copy(alpha = 0.6f)
                    else -> Color.White.copy(alpha = 0.1f)
                }
            )
            .clickable(enabled = enabled, onClick = onClick)
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) SuccessGreen.copy(alpha = 0.5f) else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = ArflixTypography.button,
            textAlign = TextAlign.Center,
            color = when {
                !enabled -> TextSecondary.copy(alpha = 0.5f)
                focused -> Color.White
                primary -> Color.Black
                else -> TextSecondary
            }
        )
    }
}

@Composable
private fun SelfHostTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    focused: Boolean,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    visualTransformation: VisualTransformation = VisualTransformation.None
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = ArflixTypography.caption,
            color = if (focused) Pink else TextSecondary,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        TextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            enabled = enabled,
            placeholder = { Text(placeholder, color = TextSecondary) },
            textStyle = ArflixTypography.body.copy(color = TextPrimary),
            visualTransformation = visualTransformation,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            colors = TextFieldDefaults.colors(
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                disabledTextColor = TextSecondary,
                focusedContainerColor = Color.White.copy(alpha = 0.1f),
                unfocusedContainerColor = Color.White.copy(alpha = 0.05f),
                disabledContainerColor = Color.White.copy(alpha = 0.05f),
                focusedIndicatorColor = Pink,
                unfocusedIndicatorColor = Color.Transparent,
                cursorColor = Pink
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onFocusChanged { if (it.isFocused) onFocused() }
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) Pink else Color.White.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(8.dp)
                )
        )
    }
}

/**
 * The server address and password; on a TV also a code to log in with a phone instead. Focus
 * order on a TV: -1 the code (nothing to press; keeps the keyboard away from it), 0 address,
 * 1 password, 2 cancel, 3 connect.
 */
@Composable
internal fun SelfHostConnectModal(
    isWorking: Boolean,
    status: String?,
    error: String?,
    onConnect: (String, String) -> Unit,
    onPhoneLogin: (com.arflix.tv.data.selfhost.TvLogin) -> Unit,
    onDismiss: () -> Unit
) {
    val touchDevice = LocalDeviceType.current.isTouchDevice()
    var url by rememberSaveable { mutableStateOf("") }
    // Not saveable: a password must not end up in the saved instance state.
    var password by remember { mutableStateOf("") }
    var focusedIndex by remember { mutableIntStateOf(if (touchDevice) 0 else -1) }
    val codeRequester = remember { FocusRequester() }
    val urlRequester = remember { FocusRequester() }
    val passwordRequester = remember { FocusRequester() }

    val loginLink = if (touchDevice) null else rememberTvLoginLink(
        onSession = onPhoneLogin,
        onPassword = { address, sentPassword ->
            url = address
            password = sentPassword
            onConnect(address, sentPassword)
        },
    )

    SelfHostModalCard(
        onDismiss = onDismiss,
        maxWidth = if (loginLink != null) 880.dp else 600.dp,
        onKey = { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.Back, Key.Escape -> { onDismiss(); true }
                Key.DirectionUp -> { focusedIndex = if (focusedIndex >= 2) 1 else (focusedIndex - 1).coerceAtLeast(-1); true }
                Key.DirectionDown -> { when (focusedIndex) { -1 -> focusedIndex = 0; 0 -> focusedIndex = 1; 1 -> focusedIndex = 3 }; true }
                Key.DirectionLeft -> { if (focusedIndex == 3) focusedIndex = 2; focusedIndex >= 2 }
                Key.DirectionRight -> { if (focusedIndex == 2) focusedIndex = 3; focusedIndex >= 2 }
                Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> when (focusedIndex) {
                    // Would reach the backdrop, which closes the dialog.
                    -1 -> true
                    2 -> { onDismiss(); true }
                    3 -> { if (!isWorking) onConnect(url, password); true }
                    else -> false
                }
                else -> false
            }
        }
    ) {
        if (!touchDevice) Box(modifier = Modifier.focusRequester(codeRequester).focusable())
        // In the dialog, so that what it focuses is there already.
        LaunchedEffect(focusedIndex) {
            if (touchDevice) return@LaunchedEffect
            when (focusedIndex) {
                -1 -> runCatching { codeRequester.requestFocus() }
                0 -> runCatching { urlRequester.requestFocus() }
                1 -> runCatching { passwordRequester.requestFocus() }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (loginLink != null) TvLoginPanel(loginLink, Modifier.width(220.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.selfhost_connect_title),
                    style = ArflixTypography.sectionTitle,
                    color = TextPrimary,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                Text(
                    text = stringResource(R.string.selfhost_connect_desc),
                    style = ArflixTypography.caption,
                    color = TextSecondary,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)
                )
                SelfHostTextField(
                    label = stringResource(R.string.selfhost_address_label),
                    value = url,
                    onValueChange = { url = it },
                    placeholder = stringResource(R.string.selfhost_address_placeholder),
                    focused = focusedIndex == 0,
                    enabled = !isWorking,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = {
                        focusedIndex = 1
                        runCatching { passwordRequester.requestFocus() }
                    }),
                    focusRequester = urlRequester,
                    onFocused = { if (touchDevice) focusedIndex = 0 }
                )
                Spacer(modifier = Modifier.height(16.dp))
                SelfHostTextField(
                    label = stringResource(R.string.selfhost_password_label),
                    value = password,
                    onValueChange = { password = it },
                    placeholder = stringResource(R.string.selfhost_password_placeholder),
                    focused = focusedIndex == 1,
                    enabled = !isWorking,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (!isWorking) onConnect(url, password) }),
                    focusRequester = passwordRequester,
                    onFocused = { if (touchDevice) focusedIndex = 1 }
                )

                val message = if (isWorking) status else error
                if (!message.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = message,
                        style = ArflixTypography.caption,
                        color = if (isWorking) TextSecondary else ErrorRed,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    SelfHostButton(
                        text = stringResource(R.string.cancel),
                        focused = focusedIndex == 2,
                        primary = false,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss
                    )
                    SelfHostButton(
                        text = stringResource(if (isWorking) R.string.selfhost_connecting else R.string.selfhost_connect),
                        focused = focusedIndex == 3,
                        primary = true,
                        enabled = !isWorking,
                        modifier = Modifier.weight(1f),
                        onClick = { onConnect(url, password) }
                    )
                }
            }
        }
    }
}

/**
 * Both this device and the server have data. Focus order on a TV: 0 merge (recommended),
 * 1 use the server's data, 2 cancel.
 */
@Composable
private fun SelfHostChoiceModal(
    serverUrl: String,
    onMerge: () -> Unit,
    onUseServer: () -> Unit,
    onDismiss: () -> Unit
) {
    var focusedIndex by remember { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }
    val touchDevice = LocalDeviceType.current.isTouchDevice()
    LaunchedEffect(Unit) { if (!touchDevice) runCatching { focusRequester.requestFocus() } }

    SelfHostModalCard(
        onDismiss = onDismiss,
        onKey = { event ->
            if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                Key.Back, Key.Escape -> { onDismiss(); true }
                Key.DirectionUp -> { focusedIndex = (focusedIndex - 1).coerceAtLeast(0); true }
                Key.DirectionDown -> { focusedIndex = (focusedIndex + 1).coerceAtMost(2); true }
                Key.DirectionLeft, Key.DirectionRight -> true
                Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> {
                    when (focusedIndex) {
                        0 -> onMerge()
                        1 -> onUseServer()
                        else -> onDismiss()
                    }
                    true
                }
                else -> false
            }
        }
    ) {
        Text(
            text = stringResource(R.string.selfhost_choice_title),
            style = ArflixTypography.sectionTitle,
            color = TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 12.dp)
        )
        Text(
            text = stringResource(R.string.selfhost_choice_desc, serverUrl),
            style = ArflixTypography.caption,
            color = TextSecondary,
            modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp)
        )
        // Holds key focus on a TV; the buttons below are drawn from focusedIndex.
        Box(
            modifier = Modifier
                .focusRequester(focusRequester)
                .focusable()
        )
        SelfHostButton(
            text = stringResource(R.string.selfhost_choice_merge),
            focused = focusedIndex == 0,
            primary = true,
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onMerge
        )
        Text(
            text = stringResource(R.string.selfhost_choice_merge_desc),
            style = ArflixTypography.caption,
            color = TextSecondary,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 16.dp)
        )
        SelfHostButton(
            text = stringResource(R.string.selfhost_choice_use_server),
            focused = focusedIndex == 1,
            primary = false,
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onUseServer
        )
        Text(
            text = stringResource(R.string.selfhost_choice_use_server_desc),
            style = ArflixTypography.caption,
            color = TextSecondary,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 16.dp)
        )
        SelfHostButton(
            text = stringResource(R.string.cancel),
            focused = focusedIndex == 2,
            primary = false,
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = onDismiss
        )
    }
}
