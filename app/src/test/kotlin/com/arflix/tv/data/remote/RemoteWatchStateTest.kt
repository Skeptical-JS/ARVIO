package com.arflix.tv.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteWatchStateTest {

    private fun status(state: RemotePlayerState, position: Double? = 10.0, duration: Double? = 100.0, at: Long = 1L) =
        RemotePlayerStatus(state = state, positionSeconds = position, durationSeconds = duration, updatedAt = at)

    private fun device(id: String, online: Boolean = true, status: RemotePlayerStatus? = null) =
        RemoteDeviceSummary(deviceId = id, name = id, online = online, lastSeenAt = 0L, status = status)

    @Test fun devicesEventReplacesTheListAndMarksItLoaded() {
        val state = RemoteWatchState().reduce(RemoteWatchEvent.Devices(listOf(device("a"), device("b"))), nowMs = 100L)
        assertTrue(state.loaded)
        assertEquals(listOf("a", "b"), state.devices.map { it.deviceId })
        assertEquals(100L, state.statusReceivedAt["a"])
    }

    @Test fun playOnListsDevicesOnThePhonesProfileAndTvsNobodyUses() {
        val state = RemoteWatchState().reduce(RemoteWatchEvent.Devices(listOf(
            device("mine").copy(profileId = "p1"),
            device("other").copy(profileId = "p2"),
            device("none"),
            device("idle-tv").copy(kind = "tv"),
            device("busy-tv").copy(kind = "tv", profileId = "p2"),
            device("old-server").copy(reportsProfile = false),
        )), 1L)
        assertEquals(listOf("mine", "idle-tv", "old-server"), state.forProfile("p1").devices.map { it.deviceId })
        assertEquals(listOf("old-server"), state.forProfile(null).devices.map { it.deviceId })
    }

    @Test fun anUnchangedStatusKeepsItsReceiveTime() {
        val playing = status(RemotePlayerState.PLAYING)
        val first = RemoteWatchState().reduce(RemoteWatchEvent.Devices(listOf(device("a", status = playing))), 100L)
        // A poll that returns the same status must not restart the local clock.
        val again = first.reduce(RemoteWatchEvent.Devices(listOf(device("a", status = playing))), 3_100L)
        assertEquals(100L, again.statusReceivedAt["a"])
        val changed = again.reduce(
            RemoteWatchEvent.Devices(listOf(device("a", status = playing.copy(positionSeconds = 13.0, updatedAt = 2L)))),
            3_200L
        )
        assertEquals(3_200L, changed.statusReceivedAt["a"])
    }

    @Test fun statusEventUpdatesOneDevice() {
        val start = RemoteWatchState().reduce(
            RemoteWatchEvent.Devices(listOf(device("a", online = false), device("b"))),
            100L
        )
        val paused = status(RemotePlayerState.PAUSED)
        val next = start.reduce(RemoteWatchEvent.Status("a", paused), 500L)
        assertEquals(paused, next.device("a")!!.status)
        assertTrue(next.device("a")!!.online)
        assertEquals(500L, next.statusReceivedAt["a"])
        assertNull(next.device("b")!!.status)
        // A status for a device the list doesn't have is ignored until the list includes it.
        assertEquals(next, next.reduce(RemoteWatchEvent.Status("zzz", paused), 600L))
        // A closed player reports null.
        assertNull(next.reduce(RemoteWatchEvent.Status("a", null), 700L).device("a")!!.status)
    }

    @Test fun connectionEvents() {
        val failed = RemoteWatchState().reduce(
            RemoteWatchEvent.Connection(RemoteConnection.FAILED, RemoteError.NOT_FOUND),
            1L
        )
        assertTrue(failed.loaded)
        assertEquals(RemoteError.NOT_FOUND, failed.error)
        val connecting = RemoteWatchState().reduce(RemoteWatchEvent.Connection(RemoteConnection.CONNECTING), 1L)
        assertFalse(connecting.loaded)
        val live = failed.reduce(RemoteWatchEvent.Connection(RemoteConnection.LIVE), 2L)
        assertNull(live.error)
        assertEquals(RemoteConnection.LIVE, live.connection)
    }

    @Test fun positionMovesOnOnlyWhilePlaying() {
        val playing = status(RemotePlayerState.PLAYING, position = 10.0, duration = 100.0)
        assertEquals(12.5, playing.estimatedPositionSeconds(receivedAtMs = 1_000L, nowMs = 3_500L), 0.0001)
        val paused = playing.copy(state = RemotePlayerState.PAUSED)
        assertEquals(10.0, paused.estimatedPositionSeconds(1_000L, 60_000L), 0.0)
        // Never past the end, never before the start.
        assertEquals(100.0, playing.estimatedPositionSeconds(0L, 500_000L), 0.0)
        assertEquals(10.0, playing.estimatedPositionSeconds(5_000L, 1_000L), 0.0)
        // Unknown duration: no upper bound.
        assertEquals(20.0, playing.copy(durationSeconds = null).estimatedPositionSeconds(0L, 10_000L), 0.0)
    }
}
