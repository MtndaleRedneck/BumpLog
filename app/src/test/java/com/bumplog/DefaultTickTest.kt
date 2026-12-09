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

    @Test fun dragOntoTheDefaultTicksOnceOnTheCommittedStep() {
        // stored 0.80, the slider reports raw 0.83: it commits 0.85 (the default), so it ticks even though raw 0.83 is not within 0.001 of 0.85
        assertTrue(dragTicksDefault(0.80f, 0.83f, 0.85f))
        // now stored 0.85: raw wiggles inside the same step (0.84, 0.86, 0.85) commit 0.85 again and must not tick
        assertFalse(dragTicksDefault(0.85f, 0.84f, 0.85f))
        assertFalse(dragTicksDefault(0.85f, 0.86f, 0.85f))
        assertFalse(dragTicksDefault(0.85f, 0.85f, 0.85f))
        // leaving and coming back ticks again; a value that stays off the default never ticks
        assertFalse(dragTicksDefault(0.85f, 0.90f, 0.85f))
        assertTrue(dragTicksDefault(0.90f, 0.86f, 0.85f))
        assertFalse(dragTicksDefault(0.80f, 0.77f, 0.85f))
        // the severe default on its grid
        assertTrue(dragTicksDefault(1.25f, 1.28f, 1.30f))
        assertEquals(0.85f, steppedValue(0.83f), 0f)
        assertEquals(1.30f, steppedValue(1.31f), 0f)
    }
}
