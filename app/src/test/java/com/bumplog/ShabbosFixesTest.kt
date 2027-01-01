package com.bumplog

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShabbosFixesTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        Db.closeForTests()
        Prefs.init(ctx)
    }

    private fun storedZip(name: String, body: ByteArray): File {
        val f = File(ctx.cacheDir, "t.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = body.size.toLong()
                crc = CRC32().apply { update(body) }.value
            })
            z.write(body)
            z.closeEntry()
        }
        return f
    }

    @Test fun readBackRejectsAFlippedByteAndForeignData() {
        val good = "{\"format\":\"BumpLog backup\",\"note\":\"AAAA\"}".toByteArray()
        val f = storedZip("backup.json", good)
        assertTrue(Backup.readsBack(f))
        val bytes = f.readBytes()
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("AAAA")
        bytes[at] = 'B'.code.toByte()
        f.writeBytes(bytes)
        assertFalse("checksum mismatch", Backup.readsBack(f))
        assertFalse("not a BumpLog backup", Backup.readsBack(storedZip("backup.json", "{}".toByteArray())))
        assertFalse("no report data", Backup.readsBack(storedZip("other.txt", good)))
    }

    @Test fun readAtMostStopsAtTheLimit() {
        val data = ByteArray(200_000) { it.toByte() }
        assertArrayEquals(data, ByteArrayInputStream(data).readAtMost(300_000))
        assertArrayEquals(data.copyOf(100_000), ByteArrayInputStream(data).readAtMost(100_000))
    }

    @Test fun realHitOnAHandMarkedSpotMakesItADetectedSpot() {
        val db = Db.get(ctx)
        val marked = db.recordHit(
            Hit(0, 0, 1L, 1000L, 40.7128, -74.006, 90.0, 40f, 0f, 0L, 0, DefectType.POTHOLE),
            DefectType.POTHOLE, manual = true)
        val after = db.recordHit(
            Hit(0, 0, 2L, 2000L, 40.71285, -74.00605, 100.0, 31f, 1.9f, 0L, 1, DefectType.POTHOLE),
            DefectType.POTHOLE)
        assertEquals(marked.id, after.id)
        assertFalse(after.manual)
        assertEquals(1, after.hitCount)
        assertEquals("time of the real hit", 2000L, after.firstTs)
        assertEquals(2000L, after.lastTs)
        assertEquals(40.71285, after.lat, 1e-9)
        assertEquals(-74.00605, after.lon, 1e-9)
        assertEquals(100.0, after.heading, 1e-9)
        assertEquals(1, db.readableDatabase.rawQuery("SELECT COUNT(*) FROM hits WHERE spot_id=?", arrayOf(after.id.toString()))
            .use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun repeatHitMovesTheLastHitTimeAndKeepsTheFirst() {
        val db = Db.get(ctx)
        val hit = Hit(0, 0, 1L, 1000L, 40.7128, -74.006, 90.0, 40f, 1.9f, 0L, 1, DefectType.POTHOLE)
        db.recordHit(hit, DefectType.POTHOLE)
        val again = db.recordHit(hit.copy(driveId = 2L, ts = 5000L), DefectType.POTHOLE)
        assertEquals(2, again.hitCount)
        assertEquals(1000L, again.firstTs)
        assertEquals(5000L, again.lastTs)
    }

    @Test fun csvImportKeepsASpotWithUnknownHeading() {
        val csv = "report_id,report_no,review,report_status,defect_type,hit_time,lat,lon,heading,speed_mph,peak_g,spot_hit_count,road,town,county,report_ts,manual\n" +
            "BL-20260101-ABCD,0,PENDING,NONE,POTHOLE,2026-01-01T10:00:00-0500,40.0,-74.0,-1,35,0.9,1,Main St,Anytown,Example County,,0\n"
        assertEquals(1, Db.get(ctx).importCsv(csv)!!.imported)
    }
}
