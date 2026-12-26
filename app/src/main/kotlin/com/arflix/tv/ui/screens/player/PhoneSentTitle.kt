package com.arflix.tv.ui.screens.player

import com.arflix.tv.data.model.MediaType

/**
 * Tells the next player for a title that a phone sent it to this TV ("Play on"). Nobody at the TV
 * chose its source, so that player prefers sources this device can decode and moves on from one
 * that fails even when automatic switching is off.
 */
internal object PhoneSentTitle {
    internal const val MAX_AGE_MS = 2 * 60_000L

    private data class Entry(val mediaType: MediaType, val mediaId: Int, val atMs: Long)

    @Volatile private var entry: Entry? = null

    fun put(mediaType: MediaType, mediaId: Int, nowMs: Long = System.currentTimeMillis()) {
        entry = Entry(mediaType, mediaId, nowMs)
    }

    /** True once for the title that was sent. */
    fun take(mediaType: MediaType, mediaId: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        val current = entry ?: return false
        entry = null
        return current.mediaType == mediaType && current.mediaId == mediaId && nowMs - current.atMs in 0..MAX_AGE_MS
    }
}

/** [streams] that [fits] accepts, or all of them when it accepts none. Order is kept. */
internal fun <T> preferFitting(streams: List<T>, fits: (T) -> Boolean): List<T> =
    streams.filter(fits).ifEmpty { streams }
