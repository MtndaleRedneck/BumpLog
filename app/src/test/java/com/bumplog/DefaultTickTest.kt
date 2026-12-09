package com.bumplog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultTickTest {
    @Test fun tickPositionsMatchTheSliderRanges() {
        assertEquals(0.4231f, defaultTickFraction(0.85f, 0.3f, 1.6f), 0.001f)
        assertEquals(0.2941f, defaultTickFraction(1.30f, 0.8f, 2.5f), 0.001f)
        assertEquals(0f, defaultTickFraction(0.1f, 0.3f, 1.6f), 0f)
        assertEquals(1f, defaultTickFraction(9f, 0.3f, 1.6f), 0f)
    }

    @Test fun hapticOnlyWhenLandingOnTheDefault() {
        assertTrue(landedOnDefault(0.80f, 0.85f, 0.85f))
        assertTrue(landedOnDefault(0.90f, 0.85f, 0.85f))
        assertFalse(landedOnDefault(0.85f, 0.85f, 0.85f))
        assertFalse(landedOnDefault(0.80f, 0.75f, 0.85f))
    }
}
