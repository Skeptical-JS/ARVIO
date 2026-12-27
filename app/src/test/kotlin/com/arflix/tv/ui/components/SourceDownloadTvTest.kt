package com.arflix.tv.ui.components

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.arflix.tv.data.model.StreamSource
import com.arflix.tv.ui.screens.downloads.DownloadConfirmDialog
import com.arflix.tv.util.DeviceType
import com.arflix.tv.util.LocalDeviceType
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** On TV, OK on a source plays it and holding OK downloads it. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = Application::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class SourceDownloadTvTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var source = StreamSource("Film.2024.1080p.mkv", "Addon", quality = "1080p", size = "4 GB", url = "https://example.com/film.mkv")
    private val events = mutableListOf<String>()

    @Before fun useARemote() = InstrumentationRegistry.getInstrumentation().setInTouchMode(false)

    private fun show(downloads: Boolean) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDeviceType provides DeviceType.TV) {
                StreamSelector(true, listOf(source), null, onSelect = { events += "play" },
                    onDownload = if (downloads) ({ events += "download" }) else null)
            }
        }
        compose.mainClock.advanceTimeBy(800)
    }

    private fun hold() = compose.onNode(isFocused()).performKeyInput {
        keyDown(Key.DirectionCenter)
        advanceEventTime(1_500)
        keyUp(Key.DirectionCenter)
    }

    @Test fun aPressPlaysAndAHoldDownloadsOnce() {
        show(downloads = true)
        compose.onNodeWithText("Hold OK to download", substring = true).assertIsDisplayed()
        compose.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(listOf("play"), events)
        hold()
        assertEquals(listOf("play", "download"), events)
    }

    @Test fun aSourceThatCannotBeSavedPlaysRightAway() {
        source = source.copy(url = "https://example.com/live.m3u8")
        show(downloads = true)
        compose.onNodeWithText("Hold OK to download", substring = true).assertDoesNotExist()
        hold()
        assertEquals(listOf("play"), events)
    }

    @Test fun withoutDownloadsAHoldStillPlaysOnce() {
        show(downloads = false)
        compose.onNodeWithText("Hold OK to download", substring = true).assertDoesNotExist()
        hold()
        assertEquals(listOf("play"), events)
    }

    @Test fun lettingGoOfTheHoldDoesNotConfirmTheDownload() {
        var open by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalDeviceType provides DeviceType.TV) {
                if (open) DownloadConfirmDialog(source, "Film", false, onConfirm = { events += "confirm"; open = false }, onDismiss = { open = false })
            }
        }
        compose.waitForIdle()
        val dialog = compose.onNodeWithTag("library-tv-dialog-confirm").assertIsFocused()
        // The rest of the press that opened it: only repeats and the release arrive here.
        compose.runOnUiThread {
            val root = dialogRoot()
            val now = android.os.SystemClock.uptimeMillis()
            root.dispatchKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER, 7))
            root.dispatchKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DPAD_CENTER, 0))
        }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), events)
        dialog.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals(listOf("confirm"), events)
    }

    private fun dialogRoot(): android.view.View {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val views = global.getDeclaredField("mViews").apply { isAccessible = true }.get(global.getMethod("getInstance").invoke(null)) as List<*>
        return views.last() as android.view.View
    }
}
