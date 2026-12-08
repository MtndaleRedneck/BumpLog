package com.bumplog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A manual mark near a detected spot is its own record: the detected spot's hit count,
 * timestamps and pin never move for a pothole the driver avoided (release-review blocker
 * on 1.21.2: the merge path used to swallow the mark and bump the detected spot instead).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManualMarkTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        Db.closeForTests()
        Prefs.init(ctx)
    }

    @Test
    fun manualMarkNearDetectedSpotStartsItsOwnSpot() {
        val db = Db.get(ctx)
        val detected = db.recordHit(
            Hit(0, 0, 1L, 1000L, 40.7128, -74.006, 90.0, 40f, 1.9f, 0L, 1, DefectType.POTHOLE),
            DefectType.POTHOLE)
        // ~1.4 m away, same heading: the old merge path would have joined this to the detected spot.
        val manual = db.recordHit(
            Hit(0, 0, 1L, 2000L, 40.71281, -74.00601, 90.0, 40f, 0f, 0L, 0, DefectType.POTHOLE),
            DefectType.POTHOLE, manual = true)

        assertNotEquals("a manual mark never joins a detected spot", detected.id, manual.id)
        assertTrue("the new record is labeled manual", manual.manual)

        val after = db.spot(detected.id)!!
        assertEquals("detected hit count untouched", 1, after.hitCount)
        assertEquals("detected last timestamp untouched", 1000L, after.lastTs)
        assertEquals("detected pin latitude untouched", 40.7128, after.lat, 1e-9)
        assertEquals("detected pin longitude untouched", -74.006, after.lon, 1e-9)
        assertFalse("detected spot stays a detected spot", after.manual)
    }
}
