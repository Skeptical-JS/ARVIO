package com.arflix.tv.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomaticUpdateTest {
    @get:Rule val folder = TemporaryFolder()

    private val update = AppUpdate(
        tag = "v2.6.0.12", title = "ARVIO 2.6.0.12", notes = "", releaseUrl = null,
        assetName = "arvio-2.6.0.12.apk", assetUrl = "https://example.com/arvio-2.6.0.12.apk", assetSizeBytes = 4L
    )

    @Test fun `numbered builds sort after each other and after the plain version`() {
        assertTrue(VersionUtils.isRemoteNewer("v2.6.0.12", "2.6.0.11-offline"))
        assertTrue(VersionUtils.isRemoteNewer("v2.6.0.10", "2.6.0.9-offline"))
        assertTrue(VersionUtils.isRemoteNewer("v2.6.1.13", "2.6.0.12-offline"))
        assertTrue(VersionUtils.isRemoteNewer("v2.6.0.1", "2.5-offline"))
        assertFalse(VersionUtils.isRemoteNewer("v2.6.0.12", "2.6.0.12-offline"))
        assertFalse(VersionUtils.isRemoteNewer("v2.6.0.12", "2.6.1.13-offline"))
    }

    @Test fun `only the whole apk of this release is reused`() {
        val apk = folder.newFile("arvio-2.6.0.12.apk").apply { writeBytes(ByteArray(4)) }
        assertTrue(isCompleteDownload(update, apk))
        assertFalse(isCompleteDownload(update.copy(assetSizeBytes = null), apk))
        apk.writeBytes(ByteArray(3))
        assertFalse(isCompleteDownload(update, apk))
        // An asset named the same in every release says nothing about its version.
        val generic = folder.newFile("app-release.apk").apply { writeBytes(ByteArray(4)) }
        assertFalse(isCompleteDownload(update, generic))
    }

    @Test fun `progress moves in whole percents`() {
        assertEquals(0.5f, downloadProgress(505, 1_000))
        assertEquals(1f, downloadProgress(1_000, 1_000))
        assertNull(downloadProgress(10, null))
    }

    @Test fun `a check leaves a running update alone and a stopped download stays on offer`() {
        val manager = UpdateStatusManager()
        assertFalse(manager.isBusy)
        manager.updateStatus(UpdateStatus.UpdateAvailable(update))
        assertFalse(manager.isBusy)
        manager.updateStatus(UpdateStatus.Downloading(0.2f, update))
        assertTrue(manager.isBusy)
        manager.downloadStopped()
        assertEquals(UpdateStatus.UpdateAvailable(update), manager.status.value)
        manager.updateStatus(UpdateStatus.ReadyToInstall("/x.apk", update))
        assertTrue(manager.isBusy)
        manager.downloadStopped()
        assertTrue(manager.status.value is UpdateStatus.ReadyToInstall)
    }
}
