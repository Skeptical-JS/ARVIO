package com.arflix.tv.ui.screens.watchlist

import com.arflix.tv.util.encodeLibraryTabChoices
import com.arflix.tv.util.readLibraryTabChoices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTabsTest {
    private val all = LibrarySection.entries - LibrarySection.OVERVIEW

    @Test fun homeserverIsHiddenByDefaultUntilAServerIsConnected() {
        assertEquals(all - LibrarySection.SERVERS - LibrarySection.DOWNLOADS,
            libraryVisibleSections(emptyMap(), hasHomeServer = false, downloadsAvailable = false))
        assertEquals(all - LibrarySection.DOWNLOADS,
            libraryVisibleSections(emptyMap(), hasHomeServer = true, downloadsAvailable = false))
    }

    @Test fun aChoiceOverridesTheHomeserverDefault() {
        assertTrue(LibrarySection.SERVERS in libraryVisibleSections(mapOf("servers" to true), false, false))
        assertTrue(LibrarySection.SERVERS !in libraryVisibleSections(mapOf("servers" to false), true, false))
    }

    @Test fun downloadsShowOnlyWhereTheDeviceCanDownload() {
        assertTrue(LibrarySection.DOWNLOADS in libraryVisibleSections(emptyMap(), false, downloadsAvailable = true))
        assertTrue(LibrarySection.DOWNLOADS !in libraryVisibleSections(mapOf("downloads" to true), false, downloadsAvailable = false))
    }

    @Test fun hiddenTabsStayHiddenButTheLibraryNeverEndsUpEmpty() {
        val hidden = all.associate { it.id to false }
        assertEquals(listOf(LibrarySection.WATCHLISTS), libraryVisibleSections(hidden, true, true))
        assertEquals(listOf(LibrarySection.CALENDAR), libraryVisibleSections(hidden, true, true, forceCalendar = true))
        assertEquals(listOf(LibrarySection.DOWNLOADS), libraryVisibleSections(hidden, true, true, forceDownloads = true))
        assertEquals(listOf(LibrarySection.WATCHLISTS), libraryVisibleSections(hidden, true, false, forceDownloads = true))
        assertEquals(listOf(LibrarySection.WATCHLISTS, LibrarySection.LISTS),
            libraryVisibleSections(mapOf("calendar" to false), false, false))
    }

    @Test fun theAllPageLeadsOnPhonesAndCannotBeHidden() {
        val phone = libraryVisibleSections(mapOf("all" to false), false, downloadsAvailable = true, overview = true)
        assertEquals(listOf(LibrarySection.OVERVIEW, LibrarySection.DOWNLOADS, LibrarySection.WATCHLISTS,
            LibrarySection.LISTS, LibrarySection.CALENDAR), phone)
        assertTrue(LibrarySection.OVERVIEW !in libraryVisibleSections(emptyMap(), true, false))
        assertEquals(listOf(LibrarySection.OVERVIEW, LibrarySection.WATCHLISTS),
            libraryVisibleSections(all.associate { it.id to false }, true, true, overview = true))
    }

    @Test fun choicesRoundTripAndIgnoreUnknownOrBrokenValues() {
        val choices = mapOf("servers" to true, "calendar" to false)
        assertEquals(choices, readLibraryTabChoices(encodeLibraryTabChoices(choices)))
        assertEquals(mapOf("lists" to false), readLibraryTabChoices("""{"lists":false,"bogus":true,"calendar":"no"}"""))
        assertEquals(emptyMap<String, Boolean>(), readLibraryTabChoices("not json"))
        assertEquals(emptyMap<String, Boolean>(), readLibraryTabChoices(null))
    }
}
