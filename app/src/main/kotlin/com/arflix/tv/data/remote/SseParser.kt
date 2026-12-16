package com.arflix.tv.data.remote

/** One server-sent event: its `event:` name ("message" when none was given) and its data. */
data class SseEvent(val event: String, val data: String)

/**
 * Line-by-line server-sent events parser (the subset the remote routes use): `event:` and
 * `data:` fields, several `data:` lines joined with "\n", a blank line ending the event,
 * and comment lines (": ping") ignored. `id:` and `retry:` are ignored too.
 *
 * Feed it lines without their line terminator, as BufferedSource.readUtf8Line returns them.
 */
class SseParser {
    private var eventName: String? = null
    private val data = StringBuilder()
    private var hasData = false

    /** Returns the event a blank line completes, else null. */
    fun feed(line: String): SseEvent? {
        if (line.isEmpty()) return dispatch()
        if (line.startsWith(":")) return null
        val colon = line.indexOf(':')
        val field = if (colon < 0) line else line.substring(0, colon)
        var value = if (colon < 0) "" else line.substring(colon + 1)
        if (value.startsWith(" ")) value = value.substring(1)
        when (field) {
            "event" -> eventName = value
            "data" -> {
                if (hasData) data.append('\n')
                data.append(value)
                hasData = true
            }
            else -> Unit
        }
        return null
    }

    /** Drops a half-received event, e.g. when the connection is reopened. */
    fun reset() {
        eventName = null
        data.setLength(0)
        hasData = false
    }

    private fun dispatch(): SseEvent? {
        // Per the SSE spec an event with no data is not dispatched.
        val event = if (hasData) SseEvent(eventName?.takeIf { it.isNotEmpty() } ?: "message", data.toString()) else null
        reset()
        return event
    }
}
