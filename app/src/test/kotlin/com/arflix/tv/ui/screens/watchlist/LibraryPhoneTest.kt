package com.arflix.tv.ui.screens.watchlist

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

/**
 * The phone Library's All, Watchlists and Downloads pages.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = LibraryTestApplication::class, qualifiers = "w393dp-h851dp-port-xxhdpi")
class LibraryPhoneTest : LibraryScreenFixture() {
    @Test fun allPageShowsEverySectionAndOpensThem() {
        show()
        compose.onNodeWithTag("library-shelf-downloads").assertIsDisplayed()
        compose.onNodeWithTag("library-shelf-watchlists").assertIsDisplayed()
        shoot("library-all")
        // The clock is held for the screenshots, so scroll by hand instead of with performScrollTo.
        repeat(3) { compose.onNodeWithTag("library-overview").performTouchInput { swipeUp() }; settle() }
        shoot("library-all-end")
        compose.onNodeWithTag("library-edit-tabs").performClick()
        settle()
        compose.onNodeWithTag("library-tab-toggle-calendar").performClick()
        verify { model.setLibraryTabVisible("calendar", false) }
        shoot("library-sections")
    }

    @Test fun watchlistSourcesAreInTheHeadingNotInASecondRowOfTabs() {
        show()
        compose.onNodeWithTag("library-tab-watchlists").performClick()
        settle()
        compose.onNodeWithTag("library-sources").assertDoesNotExist()
        shoot("library-watchlist")
        compose.onNode(hasAnyAncestor(hasTestTag("library-source-picker")) and hasClickAction()).performClick()
        settle()
        shoot("library-watchlist-sources")
        compose.onNodeWithTag("library-source-tracker_trakt_watchlist").performClick()
        verify { model.selectSource("tracker_trakt_watchlist") }
    }

    @Test fun avatarMenuOpensDownloadsEvenWhenItsTabIsHidden() {
        show(openDownloads = true, tabChoices = mapOf("downloads" to false))
        compose.onNodeWithTag("library-overview").assertDoesNotExist()
        compose.onNodeWithTag("download-group-TV_100088").assertExists()
    }

    @Test fun downloadsGroupEpisodesAndPlay() {
        show()
        compose.onNodeWithTag("library-tab-downloads").performClick()
        settle()
        compose.onNodeWithTag("download-tlou2").assertDoesNotExist()
        compose.onNodeWithTag("download-group-TV_100088").performClick()
        settle()
        shoot("library-downloads")
        compose.onNodeWithTag("download-tlou2").performClick()
        assertEquals(listOf("tlou2"), played)
    }

    @Test fun selectedDownloadsAreDeletedTogether() {
        show()
        compose.onNodeWithTag("library-tab-downloads").performClick()
        settle()
        compose.onNodeWithTag("downloads-select").performClick()
        settle()
        compose.onNodeWithTag("download-group-TV_100088").performClick()
        compose.onNodeWithTag("download-group-MOVIE_157336").performClick()
        settle()
        assertEquals("Selecting must not play", emptyList<String>(), played)
        shoot("library-downloads-select")
        compose.onNodeWithTag("downloads-delete").performClick()
        settle()
        assertEquals("Nothing goes before the question is answered", 7, OfflineDownloadStore.snapshot(context).size)
        compose.onNodeWithText("Delete").performClick()
        settle()
        assertEquals(setOf("opp", "dune", "sev1"), OfflineDownloadStore.snapshot(context).filter { it.profileId == "p" }.map { it.id }.toSet())
    }

    @Test fun withoutAConnectionTheDownloadsLeadThePage() {
        show(online = false)
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithTag("library-shelf-watchlists").assertDoesNotExist()
        shoot("library-offline")
        compose.onNodeWithTag("library-offline-play").performClick()
        assertEquals(listOf("tlou1"), played)
    }

    @Config(qualifiers = "w851dp-h393dp-land-xxhdpi")
    @Test fun sidewaysPhoneKeepsSearchAndTheSourceMenu() {
        show()
        shoot("library-landscape")
        compose.onNodeWithTag("library-tab-watchlists").performClick()
        settle()
        compose.onNodeWithTag("library-source-picker").assertIsDisplayed()
        compose.onNodeWithTag("library-filters").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search library").assertIsDisplayed()
        shoot("library-landscape-watchlist")
    }

    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    @Test fun tabletUsesTheSameSingleRowOfTabs() {
        show(DeviceType.TABLET)
        shoot("library-tablet")
        compose.onNodeWithTag("library-tab-watchlists").performClick()
        settle()
        compose.onNodeWithTag("library-sources").assertDoesNotExist()
        shoot("library-tablet-watchlist")
    }
}
