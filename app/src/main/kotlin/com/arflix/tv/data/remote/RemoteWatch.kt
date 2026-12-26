package com.arflix.tv.data.remote

/** Why a remote request failed. */
enum class RemoteError {
    /** The receiver has no open connection (404 device_offline). */
    DEVICE_OFFLINE,
    /** No household sign-in, or the server refused the token after one refresh. */
    UNAUTHORIZED,
    /** The server has remote control off (404 not_found: not self-hosted, or trusted-network sync off). */
    NOT_FOUND,
    /** The server refused the command's shape (400 invalid_command, 413). */
    INVALID,
    /** No self-hosted server is set in this app. */
    NOT_CONFIGURED,
    /** Couldn't reach the server, or it answered something unexpected. */
    NETWORK,
}

sealed interface RemoteResult<out T> {
    data class Ok<T>(val value: T) : RemoteResult<T>
    data class Failed(val error: RemoteError, val message: String? = null) : RemoteResult<Nothing>
}

/** How the device list is being kept up to date. */
enum class RemoteConnection { CONNECTING, LIVE, POLLING, FAILED }

/** What [RemoteControlRepository.watch] emits. */
sealed interface RemoteWatchEvent {
    data class Devices(val devices: List<RemoteDeviceSummary>) : RemoteWatchEvent
    data class Status(val deviceId: String, val status: RemotePlayerStatus?) : RemoteWatchEvent
    data class Connection(val state: RemoteConnection, val error: RemoteError? = null) : RemoteWatchEvent
}

/**
 * The receivers as a controller screen shows them, folded from [RemoteWatchEvent]s.
 * [statusReceivedAt] is this phone's clock (elapsedRealtime) when each device's status last
 * changed, so a screen can move the position on between updates without trusting the
 * browser's clock.
 */
data class RemoteWatchState(
    val devices: List<RemoteDeviceSummary> = emptyList(),
    val loaded: Boolean = false,
    val connection: RemoteConnection = RemoteConnection.CONNECTING,
    val error: RemoteError? = null,
    val statusReceivedAt: Map<String, Long> = emptyMap(),
) {
    fun device(deviceId: String?): RemoteDeviceSummary? =
        deviceId?.let { id -> devices.firstOrNull { it.deviceId == id } }

    /**
     * Only the devices "Play on" can send to from [profileId]: those using that profile, and TVs
     * nobody is using, which open it themselves. Devices whose server does not report profiles
     * stay; they answer for themselves.
     */
    fun forProfile(profileId: String?): RemoteWatchState = copy(
        devices = devices.filter {
            !it.reportsProfile || (profileId != null && (it.profileId == profileId || (it.isTv && it.profileId == null)))
        }
    )

    fun reduce(event: RemoteWatchEvent, nowMs: Long): RemoteWatchState = when (event) {
        is RemoteWatchEvent.Devices -> {
            val previous = devices.associateBy { it.deviceId }
            val receivedAt = event.devices.associate { device ->
                val old = previous[device.deviceId]?.status
                val changed = old == null || device.status == null || old != device.status
                device.deviceId to (if (changed) nowMs else statusReceivedAt[device.deviceId] ?: nowMs)
            }
            copy(devices = event.devices, loaded = true, statusReceivedAt = receivedAt, error = null)
        }
        is RemoteWatchEvent.Status -> {
            if (devices.none { it.deviceId == event.deviceId }) {
                this
            } else {
                copy(
                    devices = devices.map { device ->
                        // A tab that posts a status is connected.
                        if (device.deviceId == event.deviceId) device.copy(status = event.status, online = true)
                        else device
                    },
                    statusReceivedAt = statusReceivedAt + (event.deviceId to nowMs),
                )
            }
        }
        is RemoteWatchEvent.Connection -> copy(
            connection = event.state,
            error = event.error,
            // A failure before anything arrived still ends the loading state.
            loaded = loaded || event.state == RemoteConnection.FAILED,
        )
    }
}

/**
 * The receiver's position now: the last reported position, moved on by the time since it
 * was received while the tab is playing, and kept within the duration.
 */
fun RemotePlayerStatus.estimatedPositionSeconds(receivedAtMs: Long, nowMs: Long): Double {
    val base = positionSeconds ?: 0.0
    val moved = if (state == RemotePlayerState.PLAYING) {
        base + ((nowMs - receivedAtMs).coerceAtLeast(0L) / 1000.0)
    } else {
        base
    }
    val duration = durationSeconds?.takeIf { it > 0.0 }
    return if (duration != null) moved.coerceIn(0.0, duration) else moved.coerceAtLeast(0.0)
}
