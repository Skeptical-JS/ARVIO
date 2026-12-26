package com.arflix.tv.ui.screens.selfhost

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.arflix.tv.R
import com.arflix.tv.data.selfhost.TvLogin
import com.arflix.tv.data.selfhost.TvLoginLink
import com.arflix.tv.server.TvLoginServer
import com.arflix.tv.ui.components.QrCodeImage
import com.arflix.tv.ui.theme.ArflixTypography
import com.arflix.tv.ui.theme.TextPrimary
import com.arflix.tv.ui.theme.TextSecondary
import com.arflix.tv.util.DeviceIpAddress

/** Runs the login page's server while shown; null until it is up, or when this TV has no network address. */
@Composable
internal fun rememberTvLoginLink(onSession: (TvLogin) -> Unit, onPassword: (String, String) -> Unit): TvLoginLink? {
    val context = LocalContext.current
    val currentOnSession by rememberUpdatedState(onSession)
    val currentOnPassword by rememberUpdatedState(onPassword)
    val texts = TvLoginServer.Texts(
        title = stringResource(R.string.tv_login_page_title),
        hint = stringResource(R.string.tv_login_page_hint),
        openApp = stringResource(R.string.tv_login_page_open_app),
        orType = stringResource(R.string.tv_login_page_or_type),
        address = stringResource(R.string.selfhost_address_label),
        password = stringResource(R.string.selfhost_password_label),
        send = stringResource(R.string.phone_input_page_send),
        sent = stringResource(R.string.tv_login_page_sent),
        notSent = stringResource(R.string.phone_input_page_not_sent),
        expired = stringResource(R.string.phone_input_page_expired),
    )
    var link by remember { mutableStateOf<TvLoginLink?>(null) }
    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val server = TvLoginServer.start(
            texts,
            onSession = { login -> main.post { currentOnSession(login) } },
            onPassword = { address, password -> main.post { currentOnPassword(address, password) } },
        )
        link = DeviceIpAddress.get(context)?.let { ip -> server?.link(ip) }
        onDispose { runCatching { server?.stop() } }
    }
    return link
}

/** The QR code that logs this TV in from a phone. */
@Composable
internal fun TvLoginPanel(link: TvLoginLink, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.tv_login_qr_title),
            style = ArflixTypography.cardTitle,
            color = TextPrimary,
            textAlign = TextAlign.Center,
        )
        Box(Modifier.size(204.dp).clip(RoundedCornerShape(10.dp)).background(Color.White).padding(4.dp)) {
            QrCodeImage(data = link.pageUrl, sizePx = 480, modifier = Modifier.size(196.dp))
        }
        Text(
            text = stringResource(R.string.tv_login_qr_hint),
            style = ArflixTypography.caption,
            color = TextSecondary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.tv_login_code, link.matchCode),
            style = ArflixTypography.body,
            color = TextPrimary,
            textAlign = TextAlign.Center,
        )
    }
}
