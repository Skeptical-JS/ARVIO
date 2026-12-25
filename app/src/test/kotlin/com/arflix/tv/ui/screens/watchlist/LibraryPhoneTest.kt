package com.arflix.tv.ui.screens.watchlist

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.intercept.Interceptor
import com.arflix.tv.data.model.*
import com.arflix.tv.data.repository.HomeServerCatalogCandidate
import com.arflix.tv.data.repository.HomeServerKind
import com.arflix.tv.data.repository.KidsContentFilter
import com.arflix.tv.download.OfflineDownload
import com.arflix.tv.download.OfflineDownloadStore
import com.arflix.tv.ui.components.AppBottomBar
import com.arflix.tv.ui.components.LocalBottomBarInset
import com.arflix.tv.ui.theme.ArvioTvTheme
import com.arflix.tv.util.DeviceType
import com.arflix.tv.util.LocalDeviceType
import com.google.gson.JsonParser
import com.arflix.tv.data.repository.ProfileAvatarImageManager
import dagger.hilt.internal.GeneratedComponent
import dagger.hilt.internal.GeneratedComponentManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.lang.reflect.Proxy

/** Stands in for the app's Hilt component: the header's avatar asks it for its image manager. */
class LibraryTestApplication : Application(), GeneratedComponentManager<Any> {
    override fun generatedComponent(): Any {
        val entryPoint = Class.forName("com.arflix.tv.ui.components.ProfileAvatarVisualEntryPoint")
        val images = mockk<ProfileAvatarImageManager>(relaxed = true)
        return Proxy.newProxyInstance(entryPoint.classLoader, arrayOf(entryPoint, GeneratedComponent::class.java)) { _, _, _ -> images }
    }
}

/**
 * The phone Library's All, Watchlists and Downloads pages. With the ARVIO_SCREENSHOTS environment
 * variable naming a folder, each test also saves what it shows there.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], application = LibraryTestApplication::class, qualifiers = "w393dp-h851dp-port-xxhdpi")
class LibraryPhoneTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val model = mockk<WatchlistViewModel>(relaxed = true)
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val art = File("src/androidTest/assets/library")
    private val gb = 1L shl 30
    private val played = mutableListOf<String>()
    private lateinit var ui: MutableStateFlow<WatchlistUiState>

    @After fun clear() { OfflineDownloadStore.update(context) { emptyList() } }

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

    private fun uri(name: String) = File(art, name).toURI().toString()

    private fun show(device: DeviceType = DeviceType.PHONE, online: Boolean = true) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        else shadowOf(capabilities).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        Coil.setImageLoader(ImageLoader.Builder(context).components {
            // Hardware bitmaps, which the cards ask for, can't be drawn into a screenshot.
            add(Interceptor { chain -> chain.proceed(chain.request.newBuilder().allowHardware(false).crossfade(false).build()) })
        }.build())
        val titles = JsonParser.parseString(File(art, "titles.json").readText()).asJsonArray.map { it.asJsonObject }.map {
            MediaItem(id = it["id"].asInt, title = it["title"].asString, year = it["year"].asString,
                mediaType = MediaType.valueOf(it["mediaType"].asString), image = uri(it["poster"].asString), backdrop = uri(it["backdrop"].asString))
        }
        val lists = listOf("Friday night", "Science fiction").mapIndexed { index, title ->
            WatchlistSourceItem.Catalog(CatalogConfig("list-$index", title, CatalogSourceType.TRAKT)) }
        val server = HomeServerCatalogCandidate("Movies", "movies", "Home NAS", "Movies", "movies", HomeServerKind.JELLYFIN, "fixture")
        ui = MutableStateFlow(WatchlistUiState(
            sources = listOf(WatchlistSourceItem.MyWatchlist, WatchlistSourceItem.TrackerList(TrackerLibraryProvider.TRAKT, "watchlist", "Watchlist")) + lists,
            isLoading = false, movies = titles.filter { it.mediaType == MediaType.MOVIE }, series = titles.filter { it.mediaType == MediaType.TV }))
        every { model.uiState } returns ui
        every { model.libraryState } returns MutableStateFlow(HomeLibraryUiState(providers = listOf(HomeServerKind.JELLYFIN),
            libraries = listOf(server), selectedProvider = HomeServerKind.JELLYFIN, selectedSourceRef = server.sourceRef, items = titles.reversed()))
        every { model.iptvLibraryState } returns MutableStateFlow(IptvLibraryUiState())
        every { model.logoUrls } returns MutableStateFlow(titles.associate { watchlistLogoKey(it) to uri("${it.id}-logo.png") })
        every { model.hasHomeServer } returns MutableStateFlow(true)
        every { model.libraryTabChoices } returns MutableStateFlow(emptyMap())
        every { model.kidsFilterState } returns MutableStateFlow(KidsContentFilter.State(null, "US", emptyMap()))
        every { model.applyKidsFilter(any<WatchlistUiState>(), any()) } answers { firstArg() }
        every { model.applyKidsFilter(any<HomeLibraryUiState>(), any()) } answers { firstArg() }
        every { model.selectSource(any()) } answers { ui.value = ui.value.copy(selectedSourceId = firstArg()) }
        coEvery { model.loadLibraryPreview(any()) } answers { LibraryPreview(firstArg()) }
        coEvery { model.collectionCover(any()) } answers { titles[lists.indexOf(firstArg()) + 2].backdrop }

        val file = File.createTempFile("download", ".mkv").path
        fun download(id: String, media: Int, status: String, size: Double, arrived: Double = size, season: Int? = null, episode: Int? = null, name: String? = null) =
            titles.first { it.id == media }.let {
                OfflineDownload(id = id, profileId = "p", mediaType = it.mediaType, mediaId = media, title = it.title, episodeTitle = name,
                    displaySeason = season, displayEpisode = episode, posterUrl = it.image, status = status, filePath = file,
                    stream = StreamSource("source", "addon", quality = "1080p", size = ""),
                    totalBytes = (size * gb).toLong(), downloadedBytes = (arrived * gb).toLong(),
                    error = "The link stopped working (HTTP 410).".takeIf { status == OfflineDownload.STATUS_FAILED })
            }
        OfflineDownloadStore.update(context) { listOf(
            download("opp", 872585, OfflineDownload.STATUS_DOWNLOADING, 7.4, 3.1),
            download("dune", 693134, OfflineDownload.STATUS_FAILED, 6.8, 0.9),
            download("tlou2", 100088, OfflineDownload.STATUS_DONE, 1.6, season = 1, episode = 2, name = "Infected"),
            download("tlou1", 100088, OfflineDownload.STATUS_DONE, 1.8, season = 1, episode = 1, name = "When You're Lost in the Darkness"),
            download("inter", 157336, OfflineDownload.STATUS_DONE, 6.4),
            download("sev1", 95396, OfflineDownload.STATUS_DONE, 2.2, season = 2, episode = 1, name = "Hello, Ms. Cobel"),
            download("other", 329865, OfflineDownload.STATUS_DONE, 4.1).copy(profileId = "someone-else"),
        ) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            ArvioTvTheme(oledBlackBackground = true, accentColorName = "White") {
                CompositionLocalProvider(LocalDeviceType provides device, LocalBottomBarInset provides 88.dp) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        WatchlistScreen(model, currentProfile = Profile(id = "p", name = "Ada", avatarColor = 0xFF2475BD),
                            onPlayDownload = { played += it.id })
                        // Wide screens have a rail at the side instead, which the app lays out.
                        if (maxWidth < maxHeight) AppBottomBar(currentRoute = "watchlist", onNavigate = {}, modifier = Modifier.align(Alignment.BottomCenter))
                    }
                }
            }
        }
        settle()
    }

    private fun settle() = repeat(8) {
        compose.mainClock.advanceTimeBy(100)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun shoot(name: String) {
        val out = System.getenv("ARVIO_SCREENSHOTS")?.takeIf { it.isNotBlank() } ?: return
        repeat(20) { Thread.sleep(50); settle() } // artwork decodes off the main thread
        val main = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(main.width, main.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            // The page, then any menu, sheet or dialog over it, each where Android put its window.
            windows().forEach { view ->
                val at = IntArray(2).also(view::getLocationOnScreen)
                canvas.save()
                canvas.translate(at[0].toFloat(), at[1].toFloat())
                view.draw(canvas)
                canvas.restore()
            }
        }
        File(out).mkdirs()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun windows(): List<View> {
        val global = Class.forName("android.view.WindowManagerGlobal")
        val instance = global.getMethod("getInstance").invoke(null)
        return (global.getDeclaredField("mViews").apply { isAccessible = true }.get(instance) as List<View>).toList()
    }
}
