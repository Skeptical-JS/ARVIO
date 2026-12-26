package com.arflix.tv.ui.screens.selfhost

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.arflix.tv.util.DeviceType
import com.arflix.tv.util.LocalDeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowDialog

/** The dialog opens on the QR code, not in a text field, and still answers the TV's remote. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [33], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class SelfHostConnectModalTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var connected = 0
    private var dismissed = 0

    private fun open() {
        compose.setContent {
            CompositionLocalProvider(LocalDeviceType provides DeviceType.TV) {
                SelfHostConnectModal(
                    isWorking = false, status = null, error = null,
                    onConnect = { _, _ -> connected++ }, onPhoneLogin = {}, onDismiss = { dismissed++ },
                )
            }
        }
        compose.waitForIdle()
    }

    private fun press(vararg codes: Int) = codes.forEach { code ->
        compose.runOnUiThread {
            val dialog = ShadowDialog.getLatestDialog()
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        compose.waitForIdle()
    }

    @Test fun okOnTheCodeDoesNothingAndDownLeadsToConnect() {
        open()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, connected + dismissed)
        press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, connected)
    }

    @Test fun backClosesItFromTheCode() {
        open()
        press(KeyEvent.KEYCODE_BACK)
        assertTrue(dismissed > 0)
    }
}
