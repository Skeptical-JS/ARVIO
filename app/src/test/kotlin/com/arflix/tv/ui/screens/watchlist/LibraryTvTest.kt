package com.arflix.tv.ui.screens.watchlist

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.util.DeviceType
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** The TV Library's All, Watchlists and Downloads pages, used with a remote. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = LibraryTestApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LibraryTvTest : LibraryScreenFixture() {
    private fun openDownloads() {
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
    }

    @Test fun allPageLeadsWithDownloadsAndMovesShelfByShelf() {
        show(DeviceType.TV)
        compose.onNodeWithTag("library-tab-all").assertIsFocused()
        press(Key.DirectionDown)
        compose.onNodeWithTag("library-tv-card-downloads/download-TV_100088").assertIsFocused()
        shoot("tv-all")
        press(Key.DirectionDown)
        shoot("tv-all-watchlist")
        press(Key.DirectionCenter)
        assertEquals("OK opens the focused title", 1, opened.size)
        press(Key.DirectionUp, 2)
        compose.onNodeWithTag("library-tab-all").assertIsFocused()
    }

    @Test fun backFromDetailsLandsOnTheCardThatOpenedIt() {
        show(DeviceType.TV)
        press(Key.DirectionDown, 2)
        press(Key.DirectionRight, 2)
        val card = compose.onNode(isFocused()).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]
        press(Key.DirectionCenter)
        inLibrary = false
        settle()
        inLibrary = true
        settle()
        compose.onNodeWithTag(card).assertIsFocused()
        press(Key.DirectionUp, 2)
        compose.onNodeWithTag("library-tab-all").assertIsFocused()
    }

    @Test fun sectionsAreChosenAtTheEndOfTheAllPage() {
        show(DeviceType.TV)
        press(Key.DirectionDown, 5)
        compose.onNodeWithTag("library-edit-tabs").assertIsFocused()
        shoot("tv-all-end")
        press(Key.DirectionCenter)
        press(Key.DirectionDown)
        shoot("tv-sections")
        press(Key.DirectionCenter)
        verify { model.setLibraryTabVisible("downloads", false) }
    }

    @Test fun watchlistHasOneRowOfTabsAndASourceMenu() {
        show(DeviceType.TV)
        press(Key.DirectionRight, 2)
        press(Key.DirectionCenter)
        compose.onNodeWithTag("library-sources").assertDoesNotExist()
        compose.onNodeWithTag("library-edit-tabs").assertDoesNotExist()
        press(Key.DirectionDown)
        shoot("tv-watchlist")
        press(Key.DirectionCenter)
        press(Key.DirectionDown)
        shoot("tv-watchlist-sources")
        press(Key.DirectionCenter)
        verify { model.selectSource("tracker_trakt_watchlist") }
    }

    @Test fun downloadsPlayFromTheListAndByEpisode() {
        show(DeviceType.TV)
        openDownloads()
        press(Key.DirectionDown)
        compose.onNodeWithTag("download-tv-opp").assertIsFocused()
        press(Key.DirectionRight)
        compose.onNodeWithTag("downloads-tv-primary").assertIsFocused()
        shoot("tv-downloads-running")
        press(Key.DirectionLeft)
        press(Key.DirectionDown, 2)
        compose.onNodeWithTag("download-tv-TV_100088").assertIsFocused()
        shoot("tv-downloads")
        press(Key.DirectionRight)
        press(Key.DirectionDown, 2)
        compose.onNodeWithTag("download-tv-episode-tlou2").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(listOf("tlou2"), played)
        press(Key.DirectionLeft)
        compose.onNodeWithTag("download-tv-TV_100088").assertIsFocused()
    }

    @Test fun deletingAsksFirstAndLeavesTheFocusOnTheList() {
        show(DeviceType.TV)
        openDownloads()
        press(Key.DirectionDown, 3)
        press(Key.DirectionRight, 2)
        compose.onNodeWithTag("downloads-tv-delete").assertIsFocused()
        press(Key.DirectionCenter)
        shoot("tv-downloads-delete")
        press(Key.DirectionCenter)
        assertEquals("Cancel has the focus, so a second OK deletes nothing", 7, OfflineDownloadStore.snapshot(context).size)
        press(Key.DirectionCenter)
        press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        assertEquals(setOf("opp", "dune", "inter", "sev1"),
            OfflineDownloadStore.snapshot(context).filter { it.profileId == "p" }.map { it.id }.toSet())
        settle()
        compose.onNodeWithTag("download-tv-MOVIE_157336").assertIsFocused()
    }

    @Test fun withoutAConnectionOnlyDownloadsAreOffered() {
        show(DeviceType.TV, online = false)
        compose.onNodeWithTag("library-shelf-watchlists").assertDoesNotExist()
        press(Key.DirectionDown)
        shoot("tv-offline")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(listOf("inter"), played)
    }
}
