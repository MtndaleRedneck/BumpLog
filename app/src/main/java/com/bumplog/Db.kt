package com.bumplog

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** review: PENDING, CONFIRMED, DISMISSED, FIXED.  reportStatus: NONE, SENT (handed to mail). FILED was retired in 1.14 and migrates to SENT. */
data class Spot(
    val id: Long, val reportId: String, val lat: Double, val lon: Double, val heading: Double,
    val type: DefectType, val typeUser: Boolean, val maxG: Float, val hitCount: Int, val speedMph: Float,
    val firstTs: Long, val lastTs: Long, val driveId: Long, val review: String, val warn: Boolean,
    val reportStatus: String, val sentTs: Long, val address: String, val cleanPasses: Int,
    val severity: String = "MAJOR", val fileTrip: Boolean = false, val saves: Int = 0,
    val fixedAfterReport: Boolean = false, val fixedTs: Long = 0,
    val reportNo: Int = 0, val town: String = "", val county: String = "", val reportTs: Long = 0,
    /** How a sent report turned out: NONE (waiting on the city), FIXED, UNCLEAR (city answered, meaning unclear), WONTFIX. */
    val reportOutcome: String = "NONE", val outcomeTs: Long = 0,
    /** Pinned by the driver himself (a pothole he avoided), not an impact the phone felt. */
    val manual: Boolean = false,
) {
    val severe: Boolean get() = maxG >= Prefs.severeG
    val title: String get() = address.ifBlank { "%.5f, %.5f".format(lat, lon) }
}

/** What the owner and the assistant see: the running number for reports confirmed since 1.14, the old code before that. */
// The date in the ref is frozen at the moment the number is issued (reportTs); a later re-hit moves lastTs but never the ref.
fun Spot.ref(): String = if (reportNo > 0) ReportNumbers.ref(reportNo, if (reportTs > 0) reportTs else lastTs) else reportId
fun Damage.ref(hit: Hit?): String = if (reportNo > 0) ReportNumbers.ref(reportNo, if (reportTs > 0) reportTs else hit?.ts ?: ts) else reportId

data class Hit(
    val id: Long, val spotId: Long, val driveId: Long, val ts: Long, val lat: Double, val lon: Double,
    val heading: Double, val speedMph: Float, val peakG: Float, val durationMs: Long, val peaks: Int, val type: DefectType,
    /** Placed with less confidence (old fix, no bearing, or a rejected correction). Kept for future tuning. */
    val lowConf: Boolean = false,
)

data class Damage(
    val id: Long, val reportId: String, val hitId: Long, val spotId: Long, val category: String,
    val note: String, val ts: Long, val status: String, val reportNo: Int = 0, val reportTs: Long = 0,
)

class Db private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "spotter.db", null, 8) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE spots(id INTEGER PRIMARY KEY AUTOINCREMENT, report_id TEXT, lat REAL, lon REAL, heading REAL,
            type TEXT, type_user INTEGER, max_g REAL, hit_count INTEGER, speed REAL, first_ts INTEGER, last_ts INTEGER,
            drive_id INTEGER, review TEXT, warn INTEGER, report_status TEXT, sent_ts INTEGER, address TEXT, clean_passes INTEGER, severity TEXT DEFAULT 'MAJOR', file_trip INTEGER DEFAULT 0, saves INTEGER DEFAULT 0, fixed_after_report INTEGER DEFAULT 0, fixed_ts INTEGER DEFAULT 0, report_no INTEGER DEFAULT 0, town TEXT DEFAULT '', county TEXT DEFAULT '', report_ts INTEGER DEFAULT 0, report_outcome TEXT DEFAULT 'NONE', outcome_ts INTEGER DEFAULT 0, manual INTEGER DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE hits(id INTEGER PRIMARY KEY AUTOINCREMENT, spot_id INTEGER, drive_id INTEGER, ts INTEGER,
            lat REAL, lon REAL, heading REAL, speed REAL, peak_g REAL, duration INTEGER, peaks INTEGER, type TEXT, low_conf INTEGER DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS hits_spot ON hits(spot_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS hits_drive ON hits(drive_id)")
        db.execSQL(
            """CREATE TABLE damage(id INTEGER PRIMARY KEY AUTOINCREMENT, report_id TEXT, hit_id INTEGER, spot_id INTEGER,
            category TEXT, note TEXT, ts INTEGER, status TEXT, report_no INTEGER DEFAULT 0, report_ts INTEGER DEFAULT 0, draft_id TEXT DEFAULT '')"""
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 8) {
            // Manual marks: a spot the driver pinned himself (a pothole he avoided), not an impact the phone felt.
            db.execSQL("ALTER TABLE spots ADD COLUMN manual INTEGER DEFAULT 0")
        }
        if (o < 2) {
            db.execSQL("ALTER TABLE spots ADD COLUMN fixed_after_report INTEGER DEFAULT 0")
            db.execSQL("ALTER TABLE spots ADD COLUMN fixed_ts INTEGER DEFAULT 0")
        }
        if (o < 3) {
            db.execSQL("ALTER TABLE spots ADD COLUMN report_no INTEGER DEFAULT 0")
            db.execSQL("ALTER TABLE spots ADD COLUMN town TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE spots ADD COLUMN county TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE damage ADD COLUMN report_no INTEGER DEFAULT 0")
            db.execSQL("CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT)")
            // Sent replaced Filed in 1.14.
            db.execSQL("UPDATE spots SET report_status='SENT' WHERE report_status='FILED'")
            db.execSQL("UPDATE damage SET status='SENT' WHERE status='FILED'")
            // The counter continues after the reports the owner already has (confirmed spots plus damage records, test spots excluded).
            val existing = db.rawQuery("SELECT (SELECT COUNT(*) FROM spots WHERE (review='CONFIRMED' OR (review='FIXED' AND report_status<>'NONE')) AND report_id NOT LIKE 'TEST-%') + (SELECT COUNT(*) FROM damage)", null)
                .use { it.moveToFirst(); it.getInt(0) }
            db.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES('report_counter', ?)", arrayOf(ReportNumbers.initialNext(existing).toString()))
        }
        if (o < 4) {
            // The hit date a report number was issued with; freezes the date in the ref.
            db.execSQL("ALTER TABLE spots ADD COLUMN report_ts INTEGER DEFAULT 0")
            db.execSQL("ALTER TABLE damage ADD COLUMN report_ts INTEGER DEFAULT 0")
        }
        if (o < 5) {
            // The Reported tab: what happened after a report went to the city.
            db.execSQL("ALTER TABLE spots ADD COLUMN report_outcome TEXT DEFAULT 'NONE'")
            db.execSQL("ALTER TABLE spots ADD COLUMN outcome_ts INTEGER DEFAULT 0")
        }
        if (o < 7) {
            // One sheet session owns one damage draft by this token, so a rebuild retries the
            // same row while a deliberate new report gets a new row - even for the same hit.
            db.execSQL("ALTER TABLE damage ADD COLUMN draft_id TEXT DEFAULT ''")
        }
        if (o < 6) {
            // Confidence flag on hits, and the Review lookup's indexes.
            db.execSQL("ALTER TABLE hits ADD COLUMN low_conf INTEGER DEFAULT 0")
            db.execSQL("CREATE INDEX IF NOT EXISTS hits_spot ON hits(spot_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS hits_drive ON hits(drive_id)")
        }
    }

    // ---- the shared report counter ----

    /** The number the next confirmed report gets. Never goes down. */
    @Synchronized fun counterNext(): Int =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k='report_counter'", null).use { if (it.moveToFirst()) it.getString(0).toIntOrNull() ?: 1 else 1 }

    /** Hands out the next number and advances the counter. Only confirm paths and damage creation call this. */
    @Synchronized private fun takeReportNo(): Int {
        val n = counterNext()
        writableDatabase.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES('report_counter', ?)", arrayOf((n + 1).toString()))
        return n
    }

    /** After a restore the counter must sit past every number the backup used. */
    @Synchronized fun bumpCounterTo(minNext: Int) {
        if (minNext > counterNext()) writableDatabase.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES('report_counter', ?)", arrayOf(minNext.toString()))
    }

    // ---- spots ----

    private fun spotOf(c: Cursor, o: Int = 0) = Spot(
        c.getLong(o), c.getString(o + 1) ?: "", c.getDouble(o + 2), c.getDouble(o + 3), c.getDouble(o + 4),
        DefectType.parse(c.getString(o + 5)), c.getInt(o + 6) == 1, c.getFloat(o + 7), c.getInt(o + 8), c.getFloat(o + 9),
        c.getLong(o + 10), c.getLong(o + 11), c.getLong(o + 12), c.getString(o + 13) ?: "PENDING", c.getInt(o + 14) == 1,
        c.getString(o + 15) ?: "NONE", c.getLong(o + 16), c.getString(o + 17) ?: "", c.getInt(o + 18),
        c.getString(o + 19) ?: "MAJOR", c.getInt(o + 20) == 1, c.getInt(o + 21), c.getInt(o + 22) == 1, c.getLong(o + 23),
        c.getInt(o + 24), c.getString(o + 25) ?: "", c.getString(o + 26) ?: "", c.getLong(o + 27),
        c.getString(o + 28) ?: "NONE", c.getLong(o + 29),
        c.getInt(o + 30) == 1,
    )

    private val spotCols = "id,report_id,lat,lon,heading,type,type_user,max_g,hit_count,speed,first_ts,last_ts,drive_id,review,warn,report_status,sent_ts,address,clean_passes,severity,file_trip,saves,fixed_after_report,fixed_ts,report_no,town,county,report_ts,report_outcome,outcome_ts,manual"

    /** Test-mode spots have report IDs starting with TEST-. They stay out of every list, count and export unless asked for. */
    private fun spots(where: String?, args: Array<String>?, order: String = "last_ts DESC", limit: String? = null, test: Boolean = false): List<Spot> {
        val out = ArrayList<Spot>()
        val w = listOfNotNull(where, if (test) null else "report_id NOT LIKE 'TEST-%'").joinToString(" AND ").ifEmpty { null }
        readableDatabase.query("spots", spotCols.split(",").toTypedArray(), w, args, null, null, order, limit).use { c ->
            while (c.moveToNext()) out.add(spotOf(c))
        }
        return out
    }

    @Synchronized fun spotByReportId(rid: String): Spot? = spots("report_id=?", arrayOf(rid), test = true).firstOrNull()
    @Synchronized fun spot(id: Long): Spot? = spots("id=?", arrayOf(id.toString()), test = true).firstOrNull()
    @Synchronized fun allSpots(): List<Spot> = spots(null, null)
    @Synchronized fun latestSpot(): Spot? = spots(null, null, limit = "1").firstOrNull()
    @Synchronized fun pendingSpots(): List<Spot> = spots("review='PENDING'", null)
    @Synchronized fun readyToSend(): List<Spot> = spots("review='CONFIRMED' AND report_status='NONE'", null)
    @Synchronized fun warnSpots(): List<Spot> = spots("warn=1 AND review NOT IN ('DISMISSED','FIXED')", null)
    @Synchronized fun driveSpots(driveId: Long): List<Spot> = spots("drive_id=?", arrayOf(driveId.toString()))

    /**
     * Records a hit. A hit within 30 m of an existing spot, travelling the same way, joins that spot
     * and bumps its count. Otherwise it starts a new spot.
     */
    @Synchronized fun recordHit(h: Hit, guess: DefectType, manual: Boolean = false): Spot {
        val db = writableDatabase
        // The join distance stays 30 m. A lat/lon box in the WHERE clause keeps the per-hit scan small
        // instead of loading every unfixed spot on the main thread (item 12).
        val latD = CLUSTER_M / 111_320.0
        val lonD = CLUSTER_M / (111_320.0 * kotlin.math.cos(Math.toRadians(h.lat))).coerceAtLeast(0.01)
        // A manual mark always starts its own labeled spot, never joins a detected one: joining would
        // bump the detected spot's hit count and move its pin for a pothole the driver avoided.
        val near = if (manual) null else spots("review!='FIXED' AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?",
            arrayOf((h.lat - latD).toString(), (h.lat + latD).toString(), (h.lon - lonD).toString(), (h.lon + lonD).toString())).filter {
            Geo.distance(it.lat, it.lon, h.lat, h.lon) <= CLUSTER_M &&
                (it.heading < 0 || h.heading < 0 || Geo.angleDiff(it.heading, h.heading) <= 50)
        }.minByOrNull { Geo.distance(it.lat, it.lon, h.lat, h.lon) }
        val spotId: Long
        // One transaction: a kill between the spot update and the hit insert never leaves the two out of step (item 14).
        db.beginTransaction()
        try {
        if (near != null) {
            spotId = near.id
            val maxG = maxOf(near.maxG, h.peakG)
            val v = ContentValues().apply {
                put("hit_count", if (near.manual) 1 else near.hitCount + 1); put("max_g", maxG); put("last_ts", h.ts)
                put("drive_id", h.driveId); put("clean_passes", 0)
                // A spot re-centres on the average of its hits only until its report is handed to the mail app
                // (the "did the email go out?" ask), not only after "Yes, sent": the handed-off position is what
                // the city gets. Later hits still count. A shaky fix never moves the pin at all (item 5).
                if (!h.lowConf && near.reportStatus == "NONE" && near.id.toString() !in Prefs.askSentFor.split(",")) {
                    val n = near.hitCount
                    put("lat", (near.lat * n + h.lat) / (n + 1)); put("lon", (near.lon * n + h.lon) / (n + 1))
                }
                if (!near.typeUser) put("type", guess.name)
                if (near.manual) put("manual", 0) // the phone has now felt it
                if (maxG >= Prefs.severeG && near.review != "DISMISSED") put("warn", 1)
            }
            db.update("spots", v, "id=?", arrayOf(spotId.toString()))
        } else {
            val v = ContentValues().apply {
                put("report_id", newReportId("BL", h.ts)); put("lat", h.lat); put("lon", h.lon); put("heading", h.heading)
                put("type", guess.name); put("type_user", 0); put("max_g", h.peakG); put("hit_count", 1)
                put("speed", h.speedMph); put("first_ts", h.ts); put("last_ts", h.ts); put("drive_id", h.driveId)
                put("review", "PENDING"); put("warn", if (h.peakG >= Prefs.severeG && guess != DefectType.RUMBLE) 1 else 0)
                put("report_status", "NONE"); put("sent_ts", 0); put("address", ""); put("clean_passes", 0)
                if (manual) put("manual", 1)
            }
            spotId = db.insert("spots", null, v)
        }
        val hv = ContentValues().apply {
            put("spot_id", spotId); put("drive_id", h.driveId); put("ts", h.ts); put("lat", h.lat); put("lon", h.lon)
            put("heading", h.heading); put("speed", h.speedMph); put("peak_g", h.peakG); put("duration", h.durationMs)
            put("peaks", h.peaks); put("type", guess.name); put("low_conf", h.lowConf)
        }
        db.insert("hits", null, hv)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        noteWrite()
        return spot(spotId)!!
    }

    @Synchronized fun update(id: Long, vararg kv: Pair<String, Any>) {
        val v = ContentValues()
        for ((k, x) in kv) when (x) {
            is Int -> v.put(k, x); is Long -> v.put(k, x); is Double -> v.put(k, x)
            is Float -> v.put(k, x); is Boolean -> v.put(k, if (x) 1 else 0); else -> v.put(k, x.toString())
        }
        writableDatabase.update("spots", v, "id=?", arrayOf(id.toString()))
        noteWrite()
    }

    fun setReview(id: Long, review: String) = update(id, "review" to review)
    /** Cancels a report before any email goes out: the spot stays on the phone as dismissed and is never mailed. */
    @Synchronized fun cancelReport(id: Long) = update(id, "review" to "DISMISSED", "warn" to 0)
    /** Undo of a cancel: the report is queued to send again. */
    @Synchronized fun restoreReport(id: Long) = update(id, "review" to "CONFIRMED")
    fun setWarn(id: Long, warn: Boolean) = update(id, "warn" to warn)
    fun setType(id: Long, t: DefectType) = update(id, "type" to t.name, "type_user" to true)
    fun setAddress(id: Long, a: String) = update(id, "address" to a)
    fun setPlace(id: Long, address: String, town: String, county: String) = update(id, "address" to address, "town" to town, "county" to county)
    /** The user confirmed what this is during the drive. [fileTrip] = include it in the end-of-trip email. */
    fun logSpot(id: Long, t: DefectType, severity: String, fileTrip: Boolean) {
        confirmForTrip(id, fileTrip, t, severity)
    }
    /** Every confirmation path uses the same update; the form can explicitly opt out of batching. */
    @Synchronized fun confirmForTrip(id: Long, fileTrip: Boolean = true, type: DefectType? = null, severity: String? = null) {
        val values = mutableListOf<Pair<String, Any>>("review" to "CONFIRMED", "warn" to true, "file_trip" to fileTrip)
        if (type != null) values += listOf("type" to type.name, "type_user" to true)
        if (severity != null) values += "severity" to severity
        // The running number is born here, once. A spot confirmed before keeps its number; a pre-1.14
        // spot confirmed now gets the next one. TEST spots never get one.
        val s = spot(id)
        if (s != null && s.reportNo == 0 && !s.reportId.startsWith("TEST-")) values += listOf("report_no" to takeReportNo(), "report_ts" to s.lastTs)
        update(id, *values.toTypedArray())
    }
    /** Carry unsent confirmations across drives. Re-hits may change drive_id, but never remove a queued spot. */
    @Synchronized fun tripSpots(driveId: Long): List<Spot> =
        spots(TripReportPolicy.queueWhere(driveId == TEST_DRIVE), null, test = driveId == TEST_DRIVE)
    /** A warned spot's heads-up fired and the driver passed it again (hit or no hit). */
    @Synchronized fun addSave(id: Long) { writableDatabase.execSQL("UPDATE spots SET saves=saves+1 WHERE id=?", arrayOf(id)); noteWrite() }
    /** Lifetime counters, all derived from the logged spots (so they go when the data is deleted). */
    class Score(val logged: Int, val sent: Int, val saves: Int, val warned: Int, val fixedAfterReport: Int = 0)
    @Synchronized fun score(): Score {
        val c = readableDatabase.rawQuery("SELECT " +
            "COALESCE(SUM(CASE WHEN review IN ('CONFIRMED','FIXED') THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN report_status='SENT' THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(saves),0)," +
            "COALESCE(SUM(CASE WHEN warn=1 AND review NOT IN ('DISMISSED','FIXED') THEN 1 ELSE 0 END),0)," +
            "COALESCE(SUM(CASE WHEN review='FIXED' AND fixed_after_report=1 THEN 1 ELSE 0 END),0) FROM spots WHERE report_id NOT LIKE 'TEST-%'", null)
        c.use { it.moveToFirst(); return Score(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4)) }
    }
    /** Saves per defect type. Spots whose type the user never confirmed are reported under null. */
    @Synchronized fun savesByType(): List<Pair<DefectType?, Int>> {
        val out = ArrayList<Pair<DefectType?, Int>>()
        readableDatabase.rawQuery("SELECT CASE WHEN type_user=1 THEN type ELSE NULL END AS t, SUM(saves) FROM spots WHERE saves>0 AND report_id NOT LIKE 'TEST-%' GROUP BY t", null).use {
            while (it.moveToNext()) out.add((if (it.isNull(0)) null else DefectType.parse(it.getString(0))) to it.getInt(1))
        }
        return out
    }
    /** The hardest single hit on record, test data excluded. */
    @Synchronized fun largestImpact(): Pair<Hit, Spot>? {
        val hid = readableDatabase.rawQuery("SELECT h.id FROM hits h JOIN spots s ON s.id=h.spot_id WHERE s.report_id NOT LIKE 'TEST-%' ORDER BY h.peak_g DESC LIMIT 1", null)
            .use { if (it.moveToFirst()) it.getLong(0) else return null }
        val h = hit(hid) ?: return null
        val s = spot(h.spotId) ?: return null
        return h to s
    }
    @Synchronized fun topSaves(n: Int = 5): List<Spot> = spots("saves>0", null, order = "saves DESC", limit = n.toString())
    fun markSent(id: Long, now: Long) = update(id, "report_status" to "SENT", "sent_ts" to now)

    /** Every spot whose report went to the mail app, newest send first - the Reported tab. */
    @Synchronized fun reportedSpots(): List<Spot> = spots("report_status='SENT'", null, order = "sent_ts DESC")

    /** The owner says how a sent report turned out (Fixed / Unclear / Won't fix). Fixed here is the same mark
     * as Mark fixed in Review, and picking anything else on a spot marked fixed brings it back as confirmed. */
    @Synchronized fun markOutcome(id: Long, outcome: String, now: Long) {
        update(id, "report_outcome" to outcome, "outcome_ts" to now)
        when (OutcomeSync.forOutcome(outcome, spot(id)?.review ?: "")) {
            OutcomeSync.Mark.FIX -> markFixed(id, now)
            OutcomeSync.Mark.REVIVE -> update(id, "review" to "CONFIRMED", "warn" to true, "fixed_ts" to 0L, "fixed_after_report" to false)
            OutcomeSync.Mark.NONE -> {}
        }
    }

    /** Report the same spot again: a fresh report number and send date, back to waiting on the city. */
    fun reportAgain(id: Long, now: Long) = update(id,
        "report_no" to takeReportNo(), "report_ts" to now, "sent_ts" to now,
        "report_outcome" to "NONE", "outcome_ts" to 0)
    /** Undoes a report-again whose email never went out: the old number, times and outcome come back. */
    fun unReportAgain(id: Long, reportNo: Int, reportTs: Long, sentTs: Long, outcome: String, outcomeTs: Long) =
        update(id, "report_no" to reportNo, "report_ts" to reportTs, "sent_ts" to sentTs, "report_outcome" to outcome, "outcome_ts" to outcomeTs)
    /** The conditional rollback: ONE statement, applied only while the row still carries the report time that this Report again set. Another re-report
     *  of the same spot changed report_ts, so it no-ops; running it twice is harmless. Returns whether it changed the row. */
    @Synchronized fun unReportAgainIf(r: Rollback): Boolean {
        val v = ContentValues().apply { put("report_no", r.reportNo); put("report_ts", r.reportTs); put("sent_ts", r.sentTs); put("report_outcome", r.outcome); put("outcome_ts", r.outcomeTs) }
        val n = writableDatabase.update("spots", v, "id=? AND report_ts=?", arrayOf(r.id.toString(), r.expectedTs.toString()))
        if (n > 0) noteWrite()
        return n > 0
    }
    /** Restores spots and hits from a BumpLog CSV export. Old codes (BL-/BD-/PS-, strictly checked) and the running
     * numbers are kept; IDs already here are skipped. Both the old 12-column layout and the current one with
     * report_no, town and county load. The shared counter ends up past every number the file used and past the
     * reports already on the phone, like a backup restore (a CSV carries no stored counter). */
    class ImportResult(val imported: Int, val skipped: Int, val damages: Int = 0)
    @Synchronized fun importCsv(text: String): ImportResult? {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
        val have = allSpots().map { it.reportId }.toMutableSet()
        val db = writableDatabase
        val made = HashMap<String, Long>()
        var n = 0
        var maxNo = 0
        // Quote-aware records first, sections after: a quoted field with a newline (or a
        // blank line) inside must not split a record or start the damage section early.
        val records = csvRecords(text.trimStart('\uFEFF')).dropWhile { it.isBlank() }
        val lines = records.takeWhile { it.isNotBlank() }
        val damageLines = records.drop(lines.size).dropWhile { it.isBlank() }.filter { it.isNotBlank() }
        if (lines.isEmpty() || !lines[0].startsWith("report_id,")) return null
        val header = splitCsv(lines[0])
        val withNo = ReportNumbers.spotsCsvHasNumbers(header)
        val skippedIds = HashSet<String>(); var bad = 0
        var dn = 0
        // One transaction: a failed import never leaves half the file behind.
        db.beginTransaction()
        try {
        for (line in lines.drop(1)) {
            val c = splitCsv(line)
            if (c.size < 12 || c[0].isBlank()) { bad++; continue }
            if (c[0] in have) { skippedIds.add(c[0]); continue }
            if (!ReportNumbers.isOldId(c[0]) || c[0].startsWith("BD-")) { bad++; continue }
            val b = if (withNo) 1 else 0
            try {
                val no = if (withNo) c[1].trim().toIntOrNull()?.takeIf { ReportNumbers.validNo(it.toLong()) } ?: 0 else 0
                val ts = fmt.parse(c[b + 4].trim())!!.time
                val lat = num(c[b + 5]); val lon = num(c[b + 6])
                val hd = num(c[b + 7]); val spd = num(c[b + 8])
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (hd != -1.0 && hd !in 0.0..360.0) || spd !in 0.0..300.0) { bad++; continue }
                val type = DefectType.parse(c[b + 3].trim()) // old JOINT rows read as Rough stretch
                val g = num(c[b + 9]).toFloat(); if (g !in 0f..50f) { bad++; continue }
                val rv = c[b + 1].trim().let { if (it in listOf("PENDING", "CONFIRMED", "DISMISSED", "FIXED")) it else "PENDING" }
                val rs = ReportNumbers.mapStatus(c[b + 2].trim())
                val road = c[b + 11].trim(); val town = if (withNo && c.size > 13) c[13].trim() else ""; val county = if (withNo && c.size > 14) c[14].trim() else ""
                val rts = if (withNo && c.size > 15) runCatching { fmt.parse(c[15].trim())!!.time }.getOrDefault(0L) else 0L
                val manual = withNo && c.size > 16 && c[16].trim() == "1"
                var sid = made[c[0]]
                if (sid == null) {
                    sid = db.insert("spots", null, ContentValues().apply {
                        put("report_id", c[0]); put("lat", lat); put("lon", lon); put("heading", hd)
                        put("type", type.name); put("type_user", 0); put("max_g", g); put("hit_count", 0)
                        put("speed", spd); put("first_ts", ts); put("last_ts", ts); put("drive_id", 0)
                        put("review", rv); put("warn", if (g >= Prefs.severeG && rv !in listOf("DISMISSED", "FIXED")) 1 else 0)
                        put("report_status", rs); put("sent_ts", 0)
                        put("address", road); put("clean_passes", 0)
                        put("report_no", no); put("town", town); put("county", county); put("report_ts", if (rts > 0) rts else if (no > 0) ts else 0)
                        if (manual) put("manual", 1)
                    })
                    made[c[0]] = sid; n++
                    if (no > maxNo) maxNo = no
                }
                db.insert("hits", null, ContentValues().apply {
                    put("spot_id", sid); put("drive_id", 0); put("ts", ts); put("lat", lat); put("lon", lon)
                    put("heading", hd); put("speed", spd); put("peak_g", g)
                    put("duration", 0); put("peaks", 1); put("type", type.name)
                })
                db.execSQL("UPDATE spots SET hit_count=hit_count+1, max_g=MAX(max_g,?), first_ts=MIN(first_ts,?), last_ts=MAX(last_ts,?) WHERE id=?", arrayOf<Any>(g, ts, ts, sid))
            } catch (e: Exception) { bad++ }
        }
        if (damageLines.isNotEmpty() && damageLines[0].startsWith("damage_report_id,")) {
            val dheader = splitCsv(damageLines[0])
            val dNo = ReportNumbers.damageCsvHasNumbers(dheader)
            val dhave = damages().map { it.reportId }.toMutableSet()
            for (line in damageLines.drop(1)) {
                try {
                    val f = splitCsv(line)
                    if (f.size < 6) { bad++; continue }
                    val rid = f[0]
                    if (rid in dhave) { skippedIds.add(rid); continue }
                    if (!ReportNumbers.isOldId(rid) || !rid.startsWith("BD-")) { bad++; continue }
                    val db2 = if (dNo) 1 else 0
                    val no = if (dNo) f[1].trim().toIntOrNull()?.takeIf { ReportNumbers.validNo(it.toLong()) } ?: 0 else 0
                    // damage columns: report_id,[report_no,]spot_report_id,category,created,status,note,...
                    val sid = db.rawQuery("SELECT id FROM spots WHERE report_id=?", arrayOf(f[db2 + 1])).use { if (it.moveToFirst()) it.getLong(0) else 0L }
                    val st = ReportNumbers.mapDamageStatus(f[db2 + 4].trim())
                    val created = fmt.parse(f[db2 + 3].trim())!!.time
                    val rts = f.getOrElse(db2 + 8) { "" }.trim().let { if (it.isEmpty()) 0L else runCatching { fmt.parse(it)!!.time }.getOrDefault(0L) }
                    db.insert("damage", null, ContentValues().apply {
                        put("report_id", rid); put("hit_id", 0); put("spot_id", sid); put("category", f[db2 + 2]); put("note", f.getOrElse(db2 + 5) { "" })
                        put("ts", created); put("status", st); put("report_no", no); put("report_ts", if (rts > 0) rts else if (no > 0) created else 0)
                    })
                    dhave.add(rid); dn++
                    if (no > maxNo) maxNo = no
                } catch (e: Exception) { bad++ }
            }
        }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        val existing = db.rawQuery("SELECT (SELECT COUNT(*) FROM spots WHERE (review='CONFIRMED' OR (review='FIXED' AND report_status<>'NONE')) AND report_id NOT LIKE 'TEST-%') + (SELECT COUNT(*) FROM damage)", null)
            .use { it.moveToFirst(); it.getInt(0) }
        bumpCounterTo(ReportNumbers.restoreNext(maxNo, 0, existing))
        noteWrite() // an import changes what warnings should fire: drop the service's cached list
        TabSnap.clear()
        return ImportResult(n, skippedIds.size + bad, dn)
    }

    /**
     * Quote-aware logical CSV records: a newline inside a quoted field does not end the
     * record. The writer quotes addresses/towns/counties that can contain newlines; reading
     * back must not split those records apart.
     */
    internal fun csvRecords(text: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder(); var inQ = false; var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                inQ && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cur.append('"'); cur.append('"'); i++ }
                c == '"' -> { inQ = !inQ; cur.append(c) }
                (c == '\n' || c == '\r') && !inQ -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    out.add(cur.toString()); cur.setLength(0)
                }
                else -> cur.append(c)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    /** Splits one CSV line, honouring double-quoted fields with doubled quotes. */
    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder(); var inQ = false; var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQ && c == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                c == '"' -> inQ = !inQ
                c == ',' && !inQ -> { out.add(cur.toString()); cur.setLength(0) }
                else -> cur.append(c)
            }
            i++
        }
        out.add(cur.toString()); return out
    }

    /** Marks a spot fixed. If it had been reported (sent to mail or filed), it also counts as fixed after reporting,
     * and the Reported tab shows the Fixed outcome too. */
    @Synchronized fun markFixed(id: Long, now: Long) {
        val s = spot(id) ?: return
        val kv = mutableListOf<Pair<String, Any>>("review" to "FIXED", "warn" to false, "fixed_ts" to now,
            "fixed_after_report" to (s.reportStatus != "NONE"))
        if (OutcomeSync.fixedOutcome(s.reportStatus)) { kv += "report_outcome" to "FIXED"; kv += "outcome_ts" to now }
        update(id, *kv.toTypedArray())
    }
    /** "Still there": the spot is not fixed, so the clean-pass count starts over. */
    @Synchronized fun resetCleanPasses(id: Long) = update(id, "clean_passes" to 0)
    @Synchronized fun addCleanPass(id: Long) {
        writableDatabase.execSQL("UPDATE spots SET clean_passes=clean_passes+1 WHERE id=?", arrayOf<Any>(id)); noteWrite()
    }

    // ---- hits ----

    private fun hitOf(c: Cursor, off: Int = 0) = Hit(
        c.getLong(off), c.getLong(off + 1), c.getLong(off + 2), c.getLong(off + 3), c.getDouble(off + 4), c.getDouble(off + 5), c.getDouble(off + 6),
        c.getFloat(off + 7), c.getFloat(off + 8), c.getLong(off + 9), c.getInt(off + 10), DefectType.parse(c.getString(off + 11)), c.getInt(off + 12) == 1,
    )

    private val hitCols = arrayOf("id", "spot_id", "drive_id", "ts", "lat", "lon", "heading", "speed", "peak_g", "duration", "peaks", "type", "low_conf")

    /** Review's list in one query: recent hits joined to their spots, newest first. */
    @Synchronized fun reviewRows(limit: Int = 200): List<Pair<Hit, Spot>> {
        val out = ArrayList<Pair<Hit, Spot>>()
        val cols = hitCols.joinToString(",") { "h.$it" } + "," + spotCols.split(",").joinToString(",") { "s.$it" }
        readableDatabase.rawQuery("SELECT $cols FROM hits h JOIN spots s ON s.id = h.spot_id ORDER BY h.ts DESC LIMIT ?",
            arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) out.add(hitOf(c) to spotOf(c, hitCols.size))
        }
        return out
    }

    /** Newest spots the Report-last-hit button may open: waiting on you, or confirmed and not yet sent. */
    @Synchronized fun reportableSpots(limit: Int = 6): List<Spot> =
        spots("review='PENDING' OR (review='CONFIRMED' AND report_status='NONE')", null, limit = limit.toString())

    @Synchronized fun hits(limit: Int = 200): List<Hit> {
        val out = ArrayList<Hit>()
        readableDatabase.query("hits", hitCols, null, null, null, null, "ts DESC", limit.toString()).use { c ->
            while (c.moveToNext()) out.add(hitOf(c))
        }
        return out
    }

    @Synchronized fun lastHitOf(spotId: Long): Hit? {
        readableDatabase.query("hits", hitCols, "spot_id=?", arrayOf(spotId.toString()), null, null, "ts DESC", "1").use { c ->
            return if (c.moveToFirst()) hitOf(c) else null
        }
    }

    @Synchronized fun hit(id: Long): Hit? {
        readableDatabase.query("hits", hitCols, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            return if (c.moveToFirst()) hitOf(c) else null
        }
    }

    @Synchronized fun hitsSince(ts: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM hits WHERE ts>=?", arrayOf(ts.toString())).use { c -> c.moveToFirst(); c.getInt(0) }

    @Synchronized fun hitsInDrive(driveId: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM hits WHERE drive_id=?", arrayOf(driveId.toString())).use { c -> c.moveToFirst(); c.getInt(0) }

    // ---- damage ----

    /** The row a draft token owns: an unsent one is a retry to update, a sent one is history. */
    @Synchronized fun damageForDraft(draftId: String): Damage? =
        readableDatabase.query("damage", arrayOf("id", "report_id", "hit_id", "spot_id", "category", "note", "ts", "status", "report_no", "report_ts"),
            "draft_id=?", arrayOf(draftId), null, null, "ts DESC", "1").use { c ->
            if (c.moveToFirst()) Damage(c.getLong(0), c.getString(1) ?: "", c.getLong(2), c.getLong(3), c.getString(4) ?: "", c.getString(5) ?: "", c.getLong(6), c.getString(7) ?: "", c.getInt(8), c.getLong(9)) else null
        }

    /** Files one draft. The draft token - not the hit - decides identity: rebuilding the sheet
     *  (recomposition, process restore) retries the SAME row with its report id, number and
     *  photos; a deliberate new report starts a new draft and gets a new row, even for the same
     *  hit and the same category. A row already handed to the mail app is never touched: a
     *  retried send of the same draft must not double-file. */
    @Synchronized fun addDamage(hitId: Long, spotId: Long, category: String, note: String, now: Long, draftId: String): Damage {
        if (draftId.isNotEmpty()) damageForDraft(draftId)?.let { old ->
            if (old.status == "SENT") return old
            val rts = hit(hitId)?.ts ?: now
            writableDatabase.update("damage", ContentValues().apply {
                put("hit_id", hitId); put("spot_id", spotId); put("category", category); put("note", note); put("report_ts", rts)
            }, "id=?", arrayOf(old.id.toString()))
            noteWrite()
            return old.copy(hitId = hitId, spotId = spotId, category = category, note = note, reportTs = rts)
        }
        val rid = newReportId("BD", now)
        val no = takeReportNo()
        val rts = hit(hitId)?.ts ?: now
        val v = ContentValues().apply {
            put("report_id", rid); put("hit_id", hitId); put("spot_id", spotId); put("category", category)
            put("note", note); put("ts", now); put("status", "NONE"); put("report_no", no); put("report_ts", rts); put("draft_id", draftId)
        }
        val id = writableDatabase.insert("damage", null, v)
        noteWrite()
        return Damage(id, rid, hitId, spotId, category, note, now, "NONE", no, rts)
    }

    @Synchronized fun markDamageSent(id: Long) {
        writableDatabase.update("damage", ContentValues().apply { put("status", "SENT") }, "id=?", arrayOf(id.toString()))
        noteWrite()
    }

    @Synchronized fun setDamageStatus(id: Long, status: String) {
        writableDatabase.update("damage", ContentValues().apply { put("status", status) }, "id=?", arrayOf(id.toString()))
        noteWrite()
    }
    @Synchronized fun queuedDamages(): List<Damage> = damages().filter { it.status == "QUEUED" }
    @Synchronized fun damages(): List<Damage> {
        val out = ArrayList<Damage>()
        readableDatabase.query("damage", arrayOf("id", "report_id", "hit_id", "spot_id", "category", "note", "ts", "status", "report_no", "report_ts"),
            null, null, null, null, "ts DESC").use { c ->
            while (c.moveToNext()) out.add(Damage(c.getLong(0), c.getString(1) ?: "", c.getLong(2), c.getLong(3), c.getString(4) ?: "", c.getString(5) ?: "", c.getLong(6), c.getString(7) ?: "", c.getInt(8), c.getLong(9)))
        }
        return out
    }

    /** Creates a flagged test spot. It has no hits, never warns on the road, and is invisible to lists and Stats. */
    @Synchronized fun addTestSpot(type: DefectType, confirmed: Boolean, severity: String, fileTrip: Boolean, maxG: Float): Spot {
        val now = System.currentTimeMillis()
        val id = writableDatabase.insert("spots", null, ContentValues().apply {
            put("report_id", "TEST-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now)) + "-" + (now % 1000))
            put("lat", 39.5); put("lon", -98.35); put("heading", -1.0); put("type", type.name); put("type_user", if (confirmed) 1 else 0)
            put("max_g", maxG); put("hit_count", 0); put("speed", 40.0); put("first_ts", now); put("last_ts", now); put("drive_id", TEST_DRIVE)
            put("review", if (confirmed) "CONFIRMED" else "PENDING"); put("warn", 0); put("report_status", "NONE"); put("sent_ts", 0)
            put("address", "Test location (not real)"); put("clean_passes", 0); put("severity", severity); put("file_trip", if (fileTrip) 1 else 0); put("saves", 0)
        })
        noteWrite()
        return spot(id)!!
    }
    @Synchronized fun clearTestData(): Int {
        val n = writableDatabase.delete("spots", "report_id LIKE 'TEST-%'", null)
        writableDatabase.delete("hits", "spot_id NOT IN (SELECT id FROM spots)", null)
        noteWrite()
        return n
    }
    @Synchronized fun testCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM spots WHERE report_id LIKE 'TEST-%'", null).use { it.moveToFirst(); it.getInt(0) }

    /** Parses a number that may use a comma decimal; throws on junk or non-finite values. */
    private fun num(t: String): Double {
        val v = t.trim().replace(',', '.').toDouble()
        if (!v.isFinite()) throw NumberFormatException(t)
        return v
    }

    @Synchronized fun wipeAll() {
        writableDatabase.execSQL("DELETE FROM spots"); writableDatabase.execSQL("DELETE FROM hits"); writableDatabase.execSQL("DELETE FROM damage")
        noteWrite()
        TabSnap.clear()
    }

    companion object {
        const val CLUSTER_M = 30.0
        const val TEST_DRIVE = -77L
        /** Bumped by every spot-table write, so cached reads (the drive-time warn list) refresh exactly when the data changes. */
        @Volatile var writes = 0L
            private set
        @Synchronized fun noteWrite() { writes++ }
        @Volatile private var inst: Db? = null
        fun get(ctx: Context): Db = inst ?: synchronized(this) { inst ?: Db(ctx.applicationContext).also { inst = it } }

        /** Tests only: Robolectric wipes the files dir between tests, so a held-open handle goes stale. */
        fun closeForTests() = synchronized(this) { inst?.close(); inst = null }

        fun newReportId(prefix: String, ts: Long): String {
            val d = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ts))
            val r = (1..4).map { "ABCDEFGHJKMNPQRSTUVWXYZ23456789".random() }.joinToString("")
            return "$prefix-$d-$r"
        }

        fun startOfToday(): Long = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
