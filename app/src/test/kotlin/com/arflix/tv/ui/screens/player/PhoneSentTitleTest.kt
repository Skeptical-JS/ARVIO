package com.arflix.tv.ui.screens.player

import com.arflix.tv.data.model.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSentTitleTest {
    @Test fun isTakenOnceByTheTitleThatWasSent() {
        PhoneSentTitle.put(MediaType.MOVIE, 7, nowMs = 1_000)
        assertTrue(PhoneSentTitle.take(MediaType.MOVIE, 7, nowMs = 2_000))
        assertFalse(PhoneSentTitle.take(MediaType.MOVIE, 7, nowMs = 2_000))
        PhoneSentTitle.put(MediaType.MOVIE, 7, nowMs = 1_000)
        assertFalse("another title", PhoneSentTitle.take(MediaType.TV, 7, nowMs = 2_000))
        PhoneSentTitle.put(MediaType.MOVIE, 7, nowMs = 1_000)
        assertFalse("old", PhoneSentTitle.take(MediaType.MOVIE, 7, nowMs = 1_001 + PhoneSentTitle.MAX_AGE_MS))
    }

    @Test fun fittingSourcesComeFirstButNothingIsLeftWithoutAny() {
        assertEquals(listOf(2, 4), preferFitting(listOf(1, 2, 3, 4)) { it % 2 == 0 })
        assertEquals(listOf(1, 3), preferFitting(listOf(1, 3)) { it % 2 == 0 })
    }
}
