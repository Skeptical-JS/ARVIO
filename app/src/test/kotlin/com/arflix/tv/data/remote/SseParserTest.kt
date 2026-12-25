package com.arflix.tv.data.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class SseParserTest {

    private fun parse(vararg lines: String): List<SseEvent> {
        val parser = SseParser()
        return lines.mapNotNull { parser.feed(it) }
    }

    @Test fun parsesNamedEvents() {
        val events = parse(
            "event: devices",
            """data: {"devices":[]}""",
            "",
            "event: status",
            """data: {"deviceId":"web-abcdefgh","status":null}""",
            "",
        )
        assertEquals(
            listOf(
                SseEvent("devices", """{"devices":[]}"""),
                SseEvent("status", """{"deviceId":"web-abcdefgh","status":null}"""),
            ),
            events
        )
    }

    @Test fun ignoresCommentsAndPings() {
        val events = parse(": ping", "", ": connected", "event: hello", "data: {}", "", ": ping", "")
        assertEquals(listOf(SseEvent("hello", "{}")), events)
    }

    @Test fun joinsMultiLineData() {
        assertEquals(listOf(SseEvent("message", "a\nb\nc")), parse("data: a", "data: b", "data:c", ""))
    }

    @Test fun anEventWithoutDataIsNotDispatched() {
        assertEquals(emptyList<SseEvent>(), parse("event: devices", ""))
        // The name doesn't leak into the next event.
        assertEquals(listOf(SseEvent("message", "x")), parse("event: devices", "", "data: x", ""))
    }

    @Test fun onlyOneLeadingSpaceIsStripped() {
        assertEquals(listOf(SseEvent("message", " padded")), parse("data:  padded", ""))
    }

    @Test fun ignoresIdAndRetryFields() {
        assertEquals(listOf(SseEvent("status", "1")), parse("id: 7", "retry: 3000", "event: status", "data: 1", ""))
    }

    @Test fun aHalfEventIsNotEmittedWithoutItsBlankLine() {
        val parser = SseParser()
        parser.feed("event: devices")
        parser.feed("data: {}")
        parser.reset()
        assertEquals(SseEvent("message", "y"), listOf("data: y", "").mapNotNull { parser.feed(it) }.single())
    }
}
