package com.bumplog

import androidx.compose.ui.unit.Dp
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun clock(ts: Long): String = SimpleDateFormat("h:mm a", Locale.US).format(Date(ts))
fun dayTime(ts: Long): String = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(ts))

class AlreadySentException : Exception("already sent")
fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

/** True when some app can take a mail handoff. Checked before anything is written. */
fun mailAppAvailable(ctx: Context, withPhotos: Boolean = false): Boolean {
    // Probe the shape the handoff actually uses: a photo-bearing report goes out as
    // SEND_MULTIPLE, and a mail app that answers mailto: SENDTO may not handle that.
    val probe = if (withPhotos) Intent(Intent.ACTION_SEND_MULTIPLE).setType("message/rfc822")
    else Intent(Intent.ACTION_SENDTO).setData(android.net.Uri.parse("mailto:"))
    return ctx.packageManager.queryIntentActivities(probe, 0).isNotEmpty()
}

/** Tells the user an earlier email question must be answered first, and shows that question (in the app, when it is the foreground screen). */
fun answerEarlierQuestionFirst(ctx: Context) {
    toast(ctx, "Answer the earlier email question first.")
    var c: Context? = ctx
    while (c is android.content.ContextWrapper && c !is MainActivity) c = c.baseContext
    (c as? MainActivity)?.surfaceAsk()
}

/** The one path for a mail whose delivery is asked about afterwards: the question slot is claimed BEFORE the mail app opens, so an older unanswered
 *  question is never replaced (nothing is opened and nothing is guessed); a refused hand-off gives the claim back. True when the mail was handed off. */
fun sendWithQuestion(ctx: Context, sentFor: String, kind: String, mail: Intent): Boolean {
    val tok = PendingAsk.reserve(sentFor, kind)
    if (tok == -1) { answerEarlierQuestionFirst(ctx); return false }
    if (handOffMail(ctx, mail)) return true
    PendingAsk.clearIf(tok)
    return false
}

/** Opens the mail app with the prepared message. Returns true when the handoff worked. */
fun handOffMail(ctx: Context, i: Intent): Boolean {
    if (Prefs.activeAddress.isBlank()) { toast(ctx, "Set your assistant address first (Settings > Assistant)."); return false }
    return try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }
    catch (e: Exception) { toast(ctx, "No mail app found."); false }
}

/** Builds the mail and hands it off. A throw while building counts as a refused hand-off (false), so a caller that already claimed the question slot rolls back exactly as it does for a refusal. */
fun handOffBuiltMail(ctx: Context, build: () -> Intent): Boolean {
    val mail = try { build() } catch (e: Exception) { android.util.Log.w("BumpLog", "mail could not be built", e); toast(ctx, "That didn't work. Try again."); return false }
    return handOffMail(ctx, mail)
}

/** Hands the setup email to the mail app and remembers that it went out, so the setup screen picks up at the check-with-you step even if the app was killed in between. */
fun sendSetupMail(ctx: android.content.Context): Boolean {
    val ok = handOffMail(ctx, Reports.setupMail(ctx))
    if (ok) Prefs.setupEmailSent = true
    return ok
}

/** failed = the last read threw (never "empty"): the not-loaded pane then offers a retry. */
class LoadState(val failed: Boolean, val retry: () -> Unit)

@Composable
internal fun LoadingSpots(tick: Int, load: suspend (Db) -> Unit): LoadState {
    val ctx = LocalContext.current
    var attempt by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(tick, attempt) {
        failed = false
        // the load does its Db read inside withContext(IO): the main thread never waits on the Db monitor
        try { load(Db.get(ctx)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { android.util.Log.w("BumpLog", "tab read failed", e); failed = true }
    }
    return LoadState(failed) { attempt++ }
}

/** Shown while a tab has no data read yet: blank at first, "Loading..." if the read takes over half a second, a retry if it failed. */
@Composable
internal fun NotLoadedPane(title: String, ls: LoadState, missing: Boolean = false) {
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(500); slow = true }
    Box(Modifier.fillMaxSize().pane(title).padding(16.dp)) {
        if (missing) Muted("This spot is no longer here.", 15)
        else if (ls.failed) Muted("Couldn't load. Tap to retry.", 15, Modifier.clickable { ls.retry() }.padding(vertical = 12.dp))
        else if (slow) Muted("Loading...", 15)
    }
}

fun spotIcon(s: Spot) = if (s.review == "DISMISSED") Icons.Default.Close else if (s.reportStatus == "SENT") Icons.Default.CheckCircle else if (s.severe) Icons.Default.Warning else Icons.Default.Place
@Composable fun spotColor(s: Spot): Color { val p = LocalPal.current; return if (s.reportStatus != "SENT" && s.severe) p.yellow else p.text }

@Composable
fun SpotRow(s: Spot, tag: String? = null, onClick: () -> Unit) {
    val p = LocalPal.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.cardGradient).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(p.card2), contentAlignment = Alignment.Center) {
            Icon(spotIcon(s), null, tint = spotColor(s), modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(s.title, 17, FontWeight.Bold)
            Muted("${clock(s.lastTs)}  -  ${s.speedMph.toInt()} mph" + if (s.hitCount > 1) "  -  ${s.hitCount} hits" else "")
        }
        if (tag != null) Chip(tag) else Txt("%.2fg".format(s.maxG), 17, FontWeight.Bold, spotColor(s))
    }
}

// ---------------------------------------------------------------- Home

@Composable
fun HomeScreen(live: LiveState, openSpot: (Long) -> Unit, openDamage: () -> Unit, permsOk: Boolean, askPerms: () -> Unit, togglePassenger: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val homeKey = homeDriveId(live.running, live.driveId, Prefs.lastDriveId)
    // Warm only if read at this tick AND for the drive shown now; otherwise a blank pane until the first read.
    val readHome = { db: Db -> val id = homeDriveId(live.running, live.driveId, Prefs.lastDriveId); HomeSnap(db.allSpots().take(6), if (id > 0) db.hitsInDrive(id) else 0, id) }
    // Final content on the first frame: the warm snapshot (same stamp and same drive) or one small read now.
    val first = remember { firstFrame(TabSnap.home, live.tick, usable = { it.driveKey == homeKey }) { readHome(Db.get(ctx)) } }
    var recent by remember { mutableStateOf(first?.recent ?: emptyList()) }
    var today by remember { mutableStateOf(first?.today ?: 0) }
    var loaded by remember { mutableStateOf(first != null) }   // false = nothing read yet: the counter shows a dash, never a final-looking 0
    val reportBusy = remember { mutableStateOf(false) }
    val markBusy = remember { mutableStateOf(false) }
    val homeLoad = LoadingSpots(live.tick) { db ->
        TabSnap.home.warm(Stamp.now(live.tick))?.takeIf { it.driveKey == homeKey }?.let { recent = it.recent; today = it.today; loaded = true; return@LoadingSpots }   // already read at this stamp (possibly by a late first-frame read): use it, no second read
        val st = Stamp.now(live.tick)   // read before the load: a write during it leaves this snapshot stale
        val r = withContext(Dispatchers.IO) { readHome(db) }; recent = r.recent; today = r.today; loaded = true; TabSnap.home.put(st, r)
    }
    val status = when {
        !Prefs.detectionEnabled -> "Detection off" to p.muted
        !permsOk -> "Needs permission" to p.muted
        !live.running -> "Starting..." to p.muted
        live.paused -> { val m = (Prefs.passengerLeftMs() + 59_999) / 60_000; "Paused - passenger, ${m / 60}h ${m % 60}m left" to p.muted }
        live.gpsLost -> "GPS lost - not logging" to p.yellow
        !live.gps -> "Waiting for GPS" to p.muted
        else -> "Detecting" to p.text
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val viewH = maxHeight
    val dens = androidx.compose.ui.platform.LocalDensity.current
    // Slight fixed padding top and bottom; the gaps between the blocks flex with the screen height (blocks never change size).
    // Start from the last measured spacing so the first frame after a tab switch is already final (no second layout pass).
    val nGaps = if (permsOk) 3 else 4
    val geoKey = GeoKey(viewH.value, nGaps, dens.density, dens.fontScale)
    val geo = TabSnap.homeGeo?.takeIf { it.key == geoKey }
    var gap by remember { mutableStateOf(geo?.gap ?: 10.dp) }
    var extraAct by remember { mutableStateOf(geo?.extra ?: 0.dp) }   // extra space above the action buttons
    var extraTop by remember { mutableStateOf(0.dp) }   // extra space above everything
    Column(Modifier.fillMaxSize().pane("Home").verticalScroll(ScrollMemory.get("Home")).padding(start = 16.dp, end = 16.dp, top = 16.dp + extraTop, bottom = 14.dp)) {
      Column(Modifier.onSizeChanged {
          val h = with(dens) { it.height.toDp() }
          val fixed = h - gap * nGaps - extraAct
          val free = viewH - 30.dp - fixed
          var g: Dp; var ea = 0.dp; var et = 0.dp
          g = (free / nGaps).coerceIn(4.dp, 16.dp); ea = (free - g * nGaps).coerceIn(0.dp, 32.dp)
          if (kotlin.math.abs((g - gap).value) > 0.5f) gap = g
          if (kotlin.math.abs((ea - extraAct).value) > 0.5f) extraAct = ea
          TabSnap.homeGeo = GeoSnap(geoKey, gap, extraAct)
          if (kotlin.math.abs((et - extraTop).value) > 0.5f) extraTop = et
      }, verticalArrangement = Arrangement.spacedBy(gap)) {
        val detOn = Prefs.detectionEnabled
        val togglePower = {
            Prefs.detectionEnabled = !detOn
            if (detOn) Prefs.passenger = false // Power off always returns to Driver
            // Off is a full stop: end an active drive so GPS, sensors and the status notification shut down too.
            if (detOn && live.running) ctx.startService(Intent(ctx, DriveService::class.java).setAction(DriveService.ACTION_STOP))
            // On is the master switch: logging starts right away and keeps running until Power is turned off.
            if (!detOn) try { DriveService.start(ctx) } catch (e: Exception) { }
            Live.bump()
        }
        val isPassenger = Prefs.passenger || live.paused
        Row(Modifier.fillMaxWidth().height(76.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val driverSub = if (live.running && !live.gps) "Waiting for GPS" else "Logging hits"
            val seg = listOf(false to "DRIVER" to driverSub, true to "PASSENGER" to "Not logging")
            @Composable fun Seg(k: Pair<Pair<Boolean, String>, String>, mod: Modifier) {
                val (mode, title) = k.first
                val on = isPassenger == mode
                Column(
                    mod.fillMaxHeight().alpha(if (detOn) 1f else 0.35f).pressFeel(detOn, onPress = { if (!on) togglePassenger() }).clip(RoundedCornerShape(20.dp))
                        .background(if (on) p.accentGradient else p.tileGradient),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Txt(title, 20, FontWeight.Bold, if (on) p.onAccent else p.text)
                    Txt(k.second, 13, FontWeight.Normal, if (on) p.onAccent else p.muted)
                }
            }
            Seg(seg[0], Modifier.weight(1f))
            Seg(seg[1], Modifier.weight(1f))
            PowerButton(detOn, togglePower)
        }
        if (!permsOk) Card(color = p.card2) {
            Txt("Allow location and notifications", 17, FontWeight.Bold)
            Muted("BumpLog needs these to log hits and warn you. Location stays on this phone.")
            Spacer(Modifier.height(10.dp)); SmallButton("Allow", Modifier.fillMaxWidth(), outline = false, onClick = askPerms)
        }
        val liveOn = detOn && !isPassenger && live.gps // Power off, Passenger and a lost GPS all freeze Live Data at dimmed values
        val dimA = Modifier.alpha(if (liveOn) 1f else 0.35f)
        val speedTxt = if (liveOn || live.gpsLost) "${live.speedMph.toInt()}" else "0" // GPS lost: frozen last values, dimmed (approved preview), not zeroed
        Card(pad = 14.dp) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
              Column(dimA.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Muted("LIVE DATA", 13, Modifier.asHeading())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Bottom) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) { Row(verticalAlignment = Alignment.Bottom) { Txt(speedTxt, 44, FontWeight.Bold); Spacer(Modifier.width(4.dp)); Txt("mph", 16, FontWeight.Normal, p.muted, Modifier.padding(bottom = 7.dp)) } }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) { Row(verticalAlignment = Alignment.Bottom) { Txt("%.1f".format(if (liveOn || live.gpsLost) live.lastG else 0f), 44, FontWeight.Bold); Spacer(Modifier.width(4.dp)); Txt("g", 16, FontWeight.Normal, p.muted, Modifier.padding(bottom = 7.dp)) } }
                }
                Wave(if (liveOn) live.wave else FloatArray(0), Modifier.fillMaxWidth().height(96.dp).padding(top = 6.dp), color = p.accent)
              }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) { Dot(status.second); Spacer(Modifier.width(8.dp)); Txt(status.first, 15, FontWeight.Medium, status.second) }
            }
        }
        @Composable fun Tile(label: String, value: String, unit: String? = null, mod: Modifier) = Card(mod.fillMaxHeight(), pad = 10.dp) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) { Txt(label, 11, FontWeight.Normal, p.muted, align = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
                Row(verticalAlignment = Alignment.Bottom) { Txt(value, 30, FontWeight.Bold); if (unit != null) { Spacer(Modifier.width(3.dp)); Txt(unit, 14, FontWeight.Normal, p.muted, Modifier.padding(bottom = 4.dp)) } }
            }
        }
        if (!loaded && homeLoad.failed) Muted("Couldn't load your hits. Tap to retry.", 14, Modifier.clickable { homeLoad.retry() }.padding(vertical = 8.dp))
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Tile(homeDriveLabel(live.running), if (loaded) "$today" else "-", null, Modifier.weight(1f))
            Tile(homeHardestHitLabel(live.running), "%.2f".format(live.hardestHitG), "g", Modifier.weight(1f))
        }
        Box(Modifier.padding(top = extraAct)) { Column {
            // Owner layout: Report last hit full width on its own row; the damage report and the manual mark split the row below.
            // Pill corners (32dp) on every home button.
            val (rPri, rSec) = 32.dp to 32.dp
            Column(Modifier.fillMaxWidth().heightIn(min = 76.dp).pressFeel(onPress = {
                DbQ.runOnce(ctx, reportBusy, work = { it.reportableSpots(1).firstOrNull() }) { s -> reportBusy.value = false; if (s == null) toast(ctx, "No hits logged yet.") else openSpot(s.id) }
            }).clip(RoundedCornerShape(rPri)).background(p.accentGradient).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                ReportMark()
                Txt("Report last hit", 17, FontWeight.Bold, p.onAccent, align = androidx.compose.ui.text.style.TextAlign.Center)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // The two half-width buttons are standard actions: 14dp corners, outlined, same 76dp height as the primary above.
                Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 76.dp).pressFeel(onPress = openDamage)
                    .clip(RoundedCornerShape(rSec)).background(p.card2).border(androidx.compose.foundation.BorderStroke(2.dp, p.accent), RoundedCornerShape(rSec))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Txt("File a damage report", 17, FontWeight.Bold, p.text, align = androidx.compose.ui.text.style.TextAlign.Center)
                }
                // Pin a spot the phone did not feel (a pothole he avoided): same log form as a detected hit, labeled manual.
                Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = 76.dp).pressFeel(onPress = {
                    val st = Live.state.value
                    val fresh = st.fixTs > 0 && System.currentTimeMillis() - st.fixTs < 10_000
                    if (!st.running || st.paused || !st.gps || !fresh) toast(ctx, "Marking needs logging on and a GPS fix.")
                    else DbQ.runOnce(ctx, markBusy, work = { db ->
                        db.recordHit(Hit(0, 0, st.driveId, System.currentTimeMillis(), st.lat, st.lon, st.heading, st.speedMph, 0f, 0, 0, DefectType.POTHOLE), DefectType.POTHOLE, manual = true).id
                    }) { id ->
                        markBusy.value = false; Live.bump()
                        ctx.startActivity(Intent(ctx, LogItActivity::class.java).putExtra("spot", id))
                    }
                }).clip(RoundedCornerShape(rSec)).background(p.card2).border(androidx.compose.foundation.BorderStroke(2.dp, p.accent), RoundedCornerShape(rSec))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Txt("Mark a spot myself", 17, FontWeight.Bold, p.text, align = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        } }
      }
    }
    }
}

val PowerOrange = Color(0xFFFF8A1F)

// ---------------------------------------------------------------- Severe hit alert (opens from the notification)

@Composable
fun AlertScreen(spotId: Long, tick: Int, onDone: () -> Unit, onConfirmed: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var s by remember { mutableStateOf<Spot?>(null) }
    var missing by remember { mutableStateOf(false) }
    val spotLoad = LoadingSpots(tick) { db -> val r = withContext(Dispatchers.IO) { db.spot(spotId) }; s = r; missing = r == null }
    val spot = s
    if (spot == null) { NotLoadedPane("Heads-up", spotLoad, missing); return }
    Column(Modifier.fillMaxSize().pane("Heads-up").verticalScroll(ScrollMemory.get("Heads-up")).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        val alertColor = if (spot.severe) p.yellow else p.accent
        Txt("BUMP DETECTED", 22, FontWeight.Bold, alertColor)
        Spacer(Modifier.height(12.dp))
        Icon(Icons.Default.Warning, null, tint = alertColor, modifier = Modifier.size(110.dp))
        Txt("%.2fg".format(spot.maxG), 76, FontWeight.Bold)
        Muted("${spot.title}  -  ${spot.speedMph.toInt()} mph", 17)
        Spacer(Modifier.height(14.dp))
        if (Prefs.audioMode != "OFF") Chip("Audio alert played", p.muted)
        Spacer(Modifier.height(20.dp))
        val busy = remember { mutableStateOf(false) }   // one tap at a time: Yes, No and Warn are mutually exclusive
        Txt("Real road defect?", 20, FontWeight.Bold, p.muted)
        Spacer(Modifier.height(14.dp))
        Dropdown("Defect type", spot.type.name, DefectType.values().map { it.name to it.label }, Modifier.fillMaxWidth()) { v -> DbQ.run(ctx, work = { it.setType(spot.id, DefectType.parse(v)) }) { Live.bump() } }
        Spacer(Modifier.height(14.dp))
        BigButton("Yes", Icons.Default.Check) { DbQ.runOnce(ctx, busy, work = { d -> d.confirmForTrip(spot.id); d.spot(spot.id)?.ref() ?: "" }) { ref -> ConfirmationNotice.show(ref, true); Live.bump(); onConfirmed() } }
        Spacer(Modifier.height(12.dp))
        BigButton("No", Icons.Default.Close, filled = false) { DbQ.runOnce(ctx, busy, work = { d -> d.setReview(spot.id, "DISMISSED"); d.setWarn(spot.id, false) }) { Live.bump(); onDone() } }
        Spacer(Modifier.height(12.dp))
        BigButton("Warn me here forever", Icons.Default.Place, filled = false) { DbQ.runOnce(ctx, busy, work = { it.setWarn(spot.id, true) }) { Live.bump(); onDone() } }
        Spacer(Modifier.height(16.dp))
        Muted("Hit saved automatically", 15)
    }
}

// ---------------------------------------------------------------- Review at destination


/** Time for a hit row: clock if it happened today, weekday within a week, date after that. */
fun hitWhen(ts: Long): String {
    val now = java.util.Calendar.getInstance(); val then = java.util.Calendar.getInstance().apply { timeInMillis = ts }
    val sameDay = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR) && now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR)
    return when {
        sameDay -> clock(ts)
        now.timeInMillis - ts <= 7 * 24 * 3_600_000L -> SimpleDateFormat("EEE h:mm a", Locale.US).format(Date(ts))
        else -> SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(ts))
    }
}

/** A hit counts as reported when its spot was sent and the hit happened at or before the send (sentTs 0 = restored from a backup, all of its hits count). */
fun hitReported(h: Hit, s: Spot) = s.reportStatus != "NONE" && (s.sentTs == 0L || h.ts <= s.sentTs)

/** One recent hit. Hits and spots are separate: a spot is a place, a hit is one pass over it. */
@Composable
fun HitRow(h: Hit, s: Spot, gray: Boolean = false, onClick: () -> Unit) {
    val p = LocalPal.current
    // The card background stays opaque: greying the whole row let the swipe "Dismiss" background bleed through.
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(p.cardGradient).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val fade = Modifier.alpha(if (gray) 0.45f else 1f)
        Column(fade.weight(1f)) {
            Txt(s.title, 17, FontWeight.Bold)
            Muted("${hitWhen(h.ts)}  -  ${h.speedMph.toInt()} mph  -  ${Reports.statusLabel(s)}")
            // The public ref once the spot is confirmed (old reports show their old code). Wraps at big fonts, never ellipsizes.
            if (s.review == "CONFIRMED" || s.reportStatus != "NONE") Txt(s.ref(), 12, FontWeight.Normal, p.muted, maxLines = 2)
        }
        Box(fade) { Txt("%.2fg".format(h.peakG), 17, FontWeight.Bold, if (h.peakG >= Prefs.severeG && s.reportStatus != "SENT") p.yellow else p.text) }
    }
}

/** The first frame reads only [cap] hits (a screenful plus a little, so the main thread never does ~200 point queries); the effect then loads the full list. */
private fun readReview(db: Db, cap: Int = 200): ReviewSnap {
    // Hits are listed one by one (never merged by spot). Hits logged after their spot was reported are kept in the data but not listed.
    val shown = db.hits(cap).mapNotNull { h -> db.spot(h.spotId)?.takeIf { !it.reportId.startsWith("TEST-") && (it.reportStatus == "NONE" || hitReported(h, it)) }?.let { h to it } }
    // A spot still waiting on you must always be reachable, however old its hits are: add its latest hit if it fell outside the recent window.
    val missing = (db.pendingSpots() + db.readyToSend()).distinctBy { it.id }
        .filter { sp -> !sp.reportId.startsWith("TEST-") && shown.none { it.second.id == sp.id } }
        .mapNotNull { sp -> db.lastHitOf(sp.id)?.takeIf { sp.reportStatus == "NONE" }?.let { it to sp } }
    return ReviewSnap(db.pendingSpots().size, db.hitsSince(Db.startOfToday()), (shown + missing).sortedByDescending { it.first.ts }, partial = cap < 200)
}

@Composable
fun ReviewScreen(live: LiveState, openSpot: (Long) -> Unit, openSetup: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val snack = remember { SnackbarHostState() }
    val first = remember { firstFrame(TabSnap.review, live.tick) { readReview(Db.get(ctx), cap = 30) } }
    var pendingCount by remember { mutableStateOf(first?.pending ?: 0) }
    var saved by remember { mutableStateOf(first?.saved ?: 0) }
    var allHits by remember { mutableStateOf(first?.hits ?: emptyList()) }
    var loaded by remember { mutableStateOf(first != null) }   // false = nothing read yet: a blank pane, not "0 to review"
    val reviewLoad = LoadingSpots(live.tick) { db ->
        TabSnap.review.warm(Stamp.now(live.tick))?.takeIf { !it.partial }?.let { pendingCount = it.pending; saved = it.saved; allHits = it.hits; loaded = true; return@LoadingSpots }
        val st = Stamp.now(live.tick)
        val r = withContext(Dispatchers.IO) { readReview(db) }; pendingCount = r.pending; saved = r.saved; allHits = r.hits; loaded = true; TabSnap.review.put(st, r)
    }
    if (!loaded) { NotLoadedPane("Review", reviewLoad); return }
    val scroll = ScrollMemory.get("Review")
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().pane("Review").verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(pad = 20.dp) {
            Muted("Today", 15, Modifier.fillMaxWidth().asHeading(), TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { Txt("$saved", 54, FontWeight.Bold); Muted("hits saved", 16) }
                Column(horizontalAlignment = Alignment.CenterHorizontally) { Txt("$pendingCount", 54, FontWeight.Bold, if (pendingCount == 0) p.text else p.accentText(p.card2)); Muted("to review", 16) }
            }
        }
        // The drive being shown is the live drive while running, otherwise the last drive that started, even if it logged no hits.
        val lastDrive = if (live.running) live.driveId else Prefs.lastDriveId
        val (cur, older) = allHits.partition { it.first.driveId == lastDrive }
        if (live.running || lastDrive > 0) {
            Muted(if (live.running) "THIS DRIVE" else "LAST DRIVE", 14, Modifier.padding(start = 4.dp, top = 6.dp).asHeading())
            if (cur.isEmpty()) Muted(if (live.running) "No hits yet this drive." else "No hits in your last drive.", 14, Modifier.padding(start = 4.dp))
        }
        cur.forEach { (h, sp) -> ReviewHitRow(h, sp, snack) { openSpot(sp.id) } }
        if (older.isNotEmpty()) Muted("OLDER HITS", 14, Modifier.padding(start = 4.dp, top = 6.dp).asHeading())
        older.forEach { (h, sp) -> ReviewHitRow(h, sp, snack) { openSpot(sp.id) } }
        Card(color = p.card, pad = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Email, null, tint = p.muted, modifier = Modifier.size(28.dp)); Spacer(Modifier.width(12.dp))
                val a = Prefs.activeAddress
                Muted(if (a.isBlank()) "No assistant address set yet" else "Sends to $a", 15)
            }
        }
    }
    // Long lists: a floating pill jumps back to the top (verified shape in the locked render).
    if (scroll.value > 600) {
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp)
            .clip(RoundedCornerShape(24.dp)).background(p.card2)
            .clickable { scope.launch { scroll.animateScrollTo(0) } }
            .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(StatsIcons.up, null, tint = p.text, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Txt("Top", 15, FontWeight.Bold)
        }
    }
    SnackbarHost(snack, Modifier.align(Alignment.BottomCenter)) { data -> androidx.compose.material3.Snackbar(data, shape = RoundedCornerShape(14.dp), containerColor = p.card2, contentColor = p.text) }
    }
}

/** One Review row. A "To review" card can be swiped away to dismiss it, with Undo; anything confirmed stays put. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ReviewHitRow(h: Hit, sp: Spot, snack: SnackbarHostState, openSpot: (Long) -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val canDismiss = sp.review == "PENDING"
    androidx.compose.runtime.key(sp.id) {
        val st = rememberSwipeToDismissBoxState(confirmValueChange = { it == SwipeToDismissBoxValue.EndToStart && canDismiss })
        LaunchedEffect(st.currentValue) {
            if (st.currentValue == SwipeToDismissBoxValue.EndToStart) {
                val wasWarn = sp.warn
                try {
                    // NonCancellable: if this row leaves the screen while the write waits, the write still runs, so the bump (and a refreshed list) must still follow it.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { DbQ.call(ctx) { db -> db.setReview(sp.id, "DISMISSED"); db.setWarn(sp.id, false) } }; Live.bump()
                    st.reset()
                    val r = snack.showSnackbar("Spot dismissed.", actionLabel = "Undo")
                    if (r == SnackbarResult.ActionPerformed) { DbQ.call(ctx) { db -> db.setReview(sp.id, "PENDING"); db.setWarn(sp.id, wasWarn) }; Live.bump() }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { st.reset(); toast(ctx, "That didn't work. Try again.") }
            }
        }
        SwipeToDismissBox(
            state = st,
            enableDismissFromStartToEnd = false,
            enableDismissFromEndToStart = canDismiss,
            backgroundContent = {
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(p.card2).padding(end = 20.dp), contentAlignment = Alignment.CenterEnd) {
                    Txt("Dismiss", 16, FontWeight.Bold, p.muted)
                }
            },
        ) { HitRow(h, sp, gray = hitReported(h, sp)) { openSpot(sp.id) } }
    }
}

// ---------------------------------------------------------------- One spot

@Composable
fun SpotScreen(spotId: Long, tick: Int, back: () -> Unit, openDamage: (Long) -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var s by remember { mutableStateOf<Spot?>(null) }
    var missing by remember { mutableStateOf(false) }
    val spotLoad = LoadingSpots(tick) { db -> val r = withContext(Dispatchers.IO) { db.spot(spotId) }; s = r; missing = r == null }
    val spot = s
    if (spot == null) { NotLoadedPane("Spot", spotLoad, missing); return }
    val spotBusy = remember { mutableStateOf(false) }   // confirm, restore and mark-fixed are one tap at a time
    var confirmFixed by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().pane("Spot").verticalScroll(ScrollMemory.get("Spot:$spotId")).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.fillMaxWidth()) {
            BackRow(spot.title, back)
            // Mark fixed lives in this menu, and only for a confirmed spot.
            if (spot.review == "CONFIRMED") Box(Modifier.align(Alignment.CenterEnd)) {
                IconButton({ menuOpen = true }) { Icon(Icons.Default.MoreVert, "More actions", tint = p.muted) }
                DropdownMenu(menuOpen, { menuOpen = false }, shape = RoundedCornerShape(14.dp), modifier = Modifier.background(p.card2)) {
                    DropdownMenuItem(text = { Txt("Mark fixed", 16) }, onClick = { menuOpen = false; confirmFixed = true })
                }
            }
        }
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("%.2fg".format(spot.maxG), 40, FontWeight.Bold, spotColor(spot)); Spacer(Modifier.weight(1f))
                Chip(Reports.statusLabel(spot)); if (spot.manual) { Spacer(Modifier.width(8.dp)); Chip("Manual", p.muted) }
            }
            Muted((if (spot.manual) "Marked " else "${spot.hitCount} hit(s)  -  last ") + "${dayTime(spot.lastTs)}  -  ${spot.speedMph.toInt()} mph")
            if (spot.manual) Muted("Marked by you on the road - no impact recorded.", 12)
            // The public ref shows once the spot is confirmed: Report # for new reports, the old code for old ones. Raw coordinates stay either way.
            Muted((if (spot.review == "CONFIRMED" || spot.reportStatus != "NONE") spot.ref() + "  -  " else "") + "%.5f, %.5f".format(spot.lat, spot.lon))
            if (spot.cleanPasses >= 2 && spot.review != "FIXED") { Spacer(Modifier.height(6.dp)); Txt("Drove past ${spot.cleanPasses} times without a hit. Fixed?", 14, color = p.muted) }
        }
        Dropdown(if (spot.typeUser) "Defect type" else "Defect type (guess - pick to confirm)", spot.type.name, DefectType.values().map { it.name to it.label }) { v -> DbQ.run(ctx, work = { it.setType(spot.id, DefectType.parse(v)) }) { Live.bump() } }
        Toggle("Warn me here", spot.warn, "Heads-up before this spot on future drives") { v -> DbQ.run(ctx, work = { it.setWarn(spot.id, v) }) { Live.bump() } }
        BigButton("Confirm as real defect", Icons.Default.Check, enabled = spot.review != "CONFIRMED") {
            DbQ.runOnce(ctx, spotBusy, work = { d -> d.confirmForTrip(spot.id); d.spot(spot.id)?.ref() ?: "" }) { ref -> ConfirmationNotice.show(ref, true); Live.bump(); back() }
        }
        if (TripReportPolicy.canSendNow(spot, Live.state.value.running, Live.state.value.driveId))
            BigButton("Send this report", Icons.Default.Send, filled = false) {
                if (sendWithQuestion(ctx, spot.id.toString(), "single", Reports.reportsMail(ctx, listOf(spot)))) Live.bump()
            }
        if (TripReportPolicy.canCancel(spot)) {
            var confirmCancel by remember { mutableStateOf(false) }
            DestructiveButton("Cancel report") { confirmCancel = true }
            if (confirmCancel)
                AlertDialog(shape = RoundedCornerShape(24.dp), containerColor = LocalPal.current.card2, onDismissRequest = { confirmCancel = false },
                    title = { Text("Cancel this report?") },
                    text = { Text("It won't be emailed, now or at the end of a drive. The spot stays on your phone as dismissed, and you can restore it from this screen.") },
                    confirmButton = { TextButton({
                        confirmCancel = false
                        DbQ.runOnce(ctx, spotBusy, work = { d -> d.cancelReport(spot.id) }) {
                            spotBusy.value = false
                            // An unanswered email question that covers only this spot goes away with it.
                            val q = PendingAsk.current(); if (q.sentFor == spot.id.toString()) PendingAsk.clearIf(q.gen)
                            Live.bump()
                        }
                    }) { Text("Cancel report", color = Color(0xFFFF8A8E)) } },
                    dismissButton = { TextButton({ confirmCancel = false }) { Text("Keep it") } })
        }
        if (spot.review == "DISMISSED" || spot.review == "FIXED")
            BigButton("Restore this spot", Icons.Default.Check, filled = false) { DbQ.runOnce(ctx, spotBusy, work = { d -> d.setReview(spot.id, "PENDING"); d.setWarn(spot.id, spot.severe); d.update(spot.id, "fixed_after_report" to false, "fixed_ts" to 0L) }) { spotBusy.value = false; Live.bump() } }
        if (confirmFixed)
            AlertDialog(shape = RoundedCornerShape(24.dp), containerColor = LocalPal.current.card2, onDismissRequest = { confirmFixed = false },
                title = { Text("Mark as fixed?") },
                text = { Text("It stops warning you. You can restore it any time from this screen.") },
                confirmButton = { TextButton({ confirmFixed = false; DbQ.runOnce(ctx, spotBusy, work = { it.markFixed(spot.id, System.currentTimeMillis()) }) { Celebrate.trigger(); Live.bump(); back() } }) { Text("Mark fixed") } },
                dismissButton = { TextButton({ confirmFixed = false }) { Text("Cancel") } })
        SmallButton("This one got me: damage report", Modifier.fillMaxWidth()) { openDamage(spot.id) }
        if (spot.reportStatus == "SENT") Muted("Sent ${dayTime(spot.sentTs)} - handed to your mail app. Press send there.", 12)
    }
}

// ---------------------------------------------------------------- Damage report

@Composable
private fun PhotoButtons(onPhotos: (List<android.net.Uri>) -> Unit) {
    val ctx = LocalContext.current
    var camUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val gallery = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetMultipleContents()) { if (it.isNotEmpty()) onPhotos(it) }
    val cam = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.TakePicture()) { ok -> if (ok) camUri?.let { onPhotos(listOf(it)) } }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SmallButton("Take photo", Modifier.weight(1f)) {
            val f = java.io.File(java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }, "cam-${System.currentTimeMillis()}.jpg")
            val u = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            camUri = u
            try { cam.launch(u) } catch (e: Exception) { toast(ctx, "No camera app found.") }
        }
        SmallButton("From gallery", Modifier.weight(1f)) { gallery.launch("image/*") }
    }
}

@Composable
fun DamageScreen(preSpot: Long, tick: Int, back: () -> Unit, openQueue: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var hits by remember { mutableStateOf(listOf<Hit>()) }
    var queued by remember { mutableStateOf(0) }
    var hitsLoaded by remember { mutableStateOf(false) }   // false = not read yet: never "No hits logged yet"
    val damageLoad = LoadingSpots(tick) { db -> val (h, q) = withContext(Dispatchers.IO) { db.hits(60) to db.queuedDamages().size }; hits = h; queued = q; hitsLoaded = true }
    // One sheet session = one draft token (kept across process restore): rebuilds retry the
    // same row; filing a second, separate report starts a new sheet with a new token.
    val draftId = androidx.compose.runtime.saveable.rememberSaveable { "draft-" + java.util.UUID.randomUUID().toString() }
    var picked by remember { mutableStateOf(0L) }
    var cat by remember { mutableStateOf("Tire") }
    var note by remember { mutableStateOf("") }
    var photos by remember { mutableStateOf(listOf<android.net.Uri>()) }
    val sendBusy = remember { mutableStateOf(false) }   // Send and Send-at-end-of-drive: one tap at a time
    LaunchedEffect(hits, preSpot) { if (picked == 0L) picked = hits.firstOrNull { it.spotId == preSpot }?.id ?: 0L }
    val recentCut = System.currentTimeMillis() - 20 * 60_000L
    val recent = hits.filter { it.ts >= recentCut }
    val earlier = hits.filter { it.ts < recentCut }.take(10)
    @Composable fun hitRow(h: Hit) {
        val sel = h.id == picked
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (sel) p.card2 else p.card)
            .let { if (sel) it.border(2.dp, p.accent, RoundedCornerShape(16.dp)) else it }
            .clickable { picked = h.id }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Txt(dayTime(h.ts), 16, FontWeight.Bold); Muted("${h.speedMph.toInt()} mph  -  ${h.type.label}") }
            Txt("%.2fg".format(h.peakG), 17, FontWeight.Bold, if (h.peakG >= Prefs.severeG) p.yellow else p.text)
        }
    }
    // Runs on the Db queue, not the main thread: it takes the Db monitor and copies photos. Everything it reads is captured by the caller first.
    fun build(db: Db, h: Hit?, cat: String, note: String, photos: List<android.net.Uri>): Damage? {
        h ?: return null
        val d = db.addDamage(h.id, h.spotId, cat, note, System.currentTimeMillis(), draftId)
        // A draft that was already sent is finished: its photos are not synced again, its status is not touched, and nothing is sent.
        if (d.status == "SENT") throw AlreadySentException()
        // Even an empty pick list syncs: clearing every photo must empty the outgoing set.
        // An unreadable pick throws, so the report is never sent with a shortened set.
        DamagePhotos.syncDraft(ctx, d.reportId, photos) // retry-safe: content identity, no duplicates, no orphan attaches
        return d
    }
    Column(Modifier.fillMaxSize().pane("File damage report").verticalScroll(ScrollMemory.get("Damage:$preSpot")).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted("Pick the hit that hurt your car. Your assistant works out where the claim should go.", 14, Modifier.asHeading())
        if (!hitsLoaded && damageLoad.failed) Muted("Couldn't load. Tap to retry.", 15, Modifier.clickable { damageLoad.retry() }.padding(vertical = 12.dp))
        if (hitsLoaded && hits.isEmpty()) Muted("No hits logged yet")
        if (recent.isNotEmpty()) { Txt("Last 20 minutes", 16, FontWeight.Bold); recent.forEach { hitRow(it) } }
        else if (hits.isNotEmpty()) Muted("Nothing in the last 20 minutes. Earlier hits:", 13)
        if (earlier.isNotEmpty()) { if (recent.isNotEmpty()) Txt("Earlier", 16, FontWeight.Bold); earlier.forEach { hitRow(it) } }
        Dropdown("What was damaged", cat, listOf("Tire", "Wheel or rim", "Suspension", "Alignment", "Body or undercarriage", "Other").map { it to it }) { cat = it }
        // A field disposed while it still has focus (its screen swapped away) would leave the cursor
        // handle on screen; dropping focus on dispose always takes the handle with it.
        val focusManager = LocalFocusManager.current
        DisposableEffect(Unit) { onDispose { focusManager.clearFocus() } }
        OutlinedTextField(note, { note = it }, shape = RoundedCornerShape(14.dp), label = { Text("Notes (optional)") }, modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.accent, unfocusedBorderColor = p.card2, focusedTextColor = p.text, unfocusedTextColor = p.text, cursorColor = p.accent))
        Txt("Photos", 16, FontWeight.Bold)
        Muted(if (photos.isEmpty()) "Optional. Add them now, or choose to send at the end of the drive and add them then." else "${photos.size} photo(s) added.", 13)
        PhotoButtons { photos = photos + it }
        // Retry is idempotent by draft token, so every tap builds FRESH: a failed mail
        // handoff followed by edits (hit, category, note, photos) retries with the edits,
        // never a stale row or a stale photo set. No duplicates: same token, same row.
        BigButton("Send now", Icons.Default.Send, enabled = picked != 0L) {
            // Check before build(): a failed mail handoff after the insert would leave a
            // duplicate row, burned report number and copied photos behind on every retry.
            if (Prefs.activeAddress.isBlank()) { toast(ctx, "Set your assistant address first (Settings > Assistant)."); return@BigButton }
            if (!mailAppAvailable(ctx, photos.isNotEmpty())) { toast(ctx, "No mail app found."); return@BigButton }
            val h = hits.firstOrNull { it.id == picked }; val c = cat; val n = note; val ph = photos.toList()
            DbQ.runOnce(ctx, sendBusy, fail = { e -> toast(ctx, if (e is AlreadySentException) "That report was already sent." else if (e is java.io.IOException) "A photo could not be saved - the report was not sent. Try again." else "That didn't work. Try again.") },
                work = { db ->
                    // The report is queued (so it is visible in the damage list whatever happens next) and HANDING is on disk BEFORE the mail is opened.
                    build(db, h, c, n, ph)?.let { d ->
                        db.setDamageStatus(d.id, "QUEUED")
                        if (!DamageMarks.beginHandOffDurable(d.id)) throw IllegalStateException("hand-off mark not saved")
                        d to db.spot(d.spotId)
                    }
                }) { r ->
                if (r == null) sendBusy.value = false
                else {
                    val (d, sp) = r
                    if (handOffMail(ctx, Reports.damageMail(ctx, d, h, sp))) { DamageMarks.handedOff(d.id); DamageMarks.settle(ctx, d.id) { toast(ctx, "Confirmed. ${d.ref(h)}. Handed to your mail app - press send there."); back() } }
                    else { DamageMarks.remove(d.id); sendBusy.value = false }
                }
            }
        }
        BigButton("Send at end of drive", Icons.Default.Check, filled = false, enabled = picked != 0L) {
            val h = hits.firstOrNull { it.id == picked }; val c = cat; val n = note; val ph = photos.toList()
            DbQ.runOnce(ctx, sendBusy, fail = { e -> toast(ctx, if (e is AlreadySentException) "That report was already sent." else if (e is java.io.IOException) "A photo could not be saved - the report was not queued. Try again." else "That didn't work. Try again.") },
                work = { db -> build(db, h, c, n, ph)?.also { db.setDamageStatus(it.id, "QUEUED") } }) { d ->
                if (d == null) sendBusy.value = false
                else { Live.bump(); toast(ctx, "Confirmed. ${d.ref(h)}. You'll get a reminder when the drive ends to add photos and send."); back() }
            }
        }
        if (queued > 0) SmallButton("Waiting to send ($queued)", Modifier.fillMaxWidth(), onClick = openQueue)
        Muted("Damage reports go to your assistant, not to the road authority, and are kept separate from road defect reports. If you already reported this spot, that is included.", 12)
    }
}

@Composable
fun DamageQueueScreen(tick: Int, back: () -> Unit) {
    val ctx = LocalContext.current
    var loadedList by remember { mutableStateOf<List<Damage>?>(null) }   // null = not read yet: never "Nothing waiting."
    var n by remember { mutableStateOf(0) }
    val queueLoad = LoadingSpots(tick + n) { db -> loadedList = withContext(Dispatchers.IO) { db.queuedDamages() } }
    val list = loadedList
    if (list == null) { NotLoadedPane("Damage reports waiting", queueLoad); return }
    // Reports already handed to the mail app whose sent mark did not land: retried here, and their Send stays off so they cannot be sent twice.
    val marks = DamageMarks.pending()
    val handing = DamageMarks.handing()
    androidx.compose.runtime.LaunchedEffect(list.size, tick, n) { DamageMarks.pending().forEach { id -> if (list.any { it.id == id }) DamageMarks.settle(ctx, id) { n++ } } }
    Column(Modifier.fillMaxSize().pane("Damage reports waiting").verticalScroll(ScrollMemory.get("DamageQueue")).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackRow("Damage reports waiting", back)
        if (list.isEmpty()) Muted("Nothing waiting.")
        list.forEach { d -> androidx.compose.runtime.key(d.id) {
            val rowBusy = remember { mutableStateOf(false) }
            Card {
                Txt("${d.category} - ${dayTime(d.ts)}", 17, FontWeight.Bold)
                val dh by androidx.compose.runtime.produceState<List<Hit?>?>(null, d.hitId) { value = listOf(try { DbQ.call(ctx) { it.hit(d.hitId) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }) }
                Muted(dh?.let { d.ref(it[0]) } ?: "", 13)
                if (d.note.isNotBlank()) Muted(d.note, 13)
                Muted("${DamagePhotos.files(ctx, d.reportId).size} photo(s) attached", 13)
                Spacer(Modifier.height(8.dp))
                PhotoButtons { DamagePhotos.add(ctx, d.reportId, it); n++ }
                Spacer(Modifier.height(8.dp))
                if (d.id in marks) Muted("Already in your mail app. Saving the sent mark. Do not send it again.", 13)
                if (d.id in handing && rowBusy.value) Muted("Opening the email...", 13)   // this row's own hand-off is in progress: no question yet
                else if (d.id in handing) {
                    Muted("BumpLog was interrupted while opening the email for this report. Did it go out?", 13)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Yes, it was sent", Modifier.weight(1f)) { DamageMarks.handedOff(d.id); n++ }
                        SmallButton("No, send again", Modifier.weight(1f)) { DamageMarks.remove(d.id); n++ }
                    }
                }
                BigButton("Send", Icons.Default.Send, enabled = d.id !in marks && d.id !in handing) {
                    DbQ.runOnce(ctx, rowBusy, fail = { toast(ctx, "That didn't work. Try again.") },
                        work = { db -> if (!DamageMarks.beginHandOffDurable(d.id)) throw IllegalStateException("hand-off mark not saved"); db.hit(d.hitId) to db.spot(d.spotId) }) { (h, sp) ->
                        if (handOffMail(ctx, Reports.damageMail(ctx, d, h, sp))) { DamageMarks.handedOff(d.id); DamageMarks.settle(ctx, d.id) { n++; Live.bump() } }
                        else { DamageMarks.remove(d.id); rowBusy.value = false }
                    }
                }
            }
        } }
        SmallButton("Back", Modifier.fillMaxWidth(), onClick = back)
    }
}

// ---------------------------------------------------------------- Stats

@Composable
fun StatsScreen(tick: Int, openSpot: (Long) -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val readStats = { db: Db -> StatsSnap(db.score(), db.largestImpact(), db.savesByType()) }
    val first = remember { firstFrame(TabSnap.stats, tick) { readStats(Db.get(ctx)) } }
    var sc by remember { mutableStateOf(first?.score) }
    var big by remember { mutableStateOf(first?.big) }
    var byType by remember { mutableStateOf(first?.byType ?: emptyList()) }
    val statsLoad = LoadingSpots(tick) { db ->
        TabSnap.stats.warm(Stamp.now(tick))?.let { sc = it.score; byType = it.byType; big = it.big; return@LoadingSpots }
        val st = Stamp.now(tick)
        val r = withContext(Dispatchers.IO) { readStats(db) }; sc = r.score; byType = r.byType; big = r.big; TabSnap.stats.put(st, r)
    }
    val s = sc
    if (s == null) { NotLoadedPane("Stats", statsLoad); return }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val viewH = maxHeight
    val dens = androidx.compose.ui.platform.LocalDensity.current
    // Slight fixed padding top and bottom; the gaps between the summary cards flex with the screen height (cards and text never change size).
    val statsKey = GeoKey(viewH.value, 0, dens.density, dens.fontScale)
    var gap by remember { mutableStateOf(TabSnap.statsGeo?.takeIf { it.key == statsKey }?.gap ?: 10.dp) }
    Column(Modifier.fillMaxSize().pane("Stats").verticalScroll(ScrollMemory.get("Stats")).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
      Column(Modifier.onSizeChanged {
          val h = with(dens) { it.height.toDp() }
          val cards = h - gap * 3
          // The top inset is the same 16dp as every other tab; one spacing S sits between the cards and below the last card.
          val want = ((viewH - cards - 16.dp) / 4).coerceIn(8.dp, 16.dp)
          if (kotlin.math.abs((want - gap).value) > 0.5f) gap = want
          TabSnap.statsGeo = GeoSnap(statsKey, gap, 0.dp)
      }, verticalArrangement = Arrangement.spacedBy(gap)) {
        Card(pad = 20.dp) { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Muted("TIMES AVOIDED", 13, Modifier.asHeading())
            Txt("${s.saves}", 56, FontWeight.Bold)
            Muted("Counts each time a warned spot's heads-up alert fired and you passed it again.", 13, align = TextAlign.Center)
        } }
        Card { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) { Muted("REPORTS SENT", 12); Txt("${s.sent}", 34, FontWeight.Bold) } }
        Card(pad = 16.dp) { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Muted("FIXED AFTER YOU REPORTED", 12)
            Txt("${s.fixedAfterReport}", 34, FontWeight.Bold)
            Muted("Spots you reported that were later marked fixed.", 12, align = TextAlign.Center)
        } }
        val bigHit = big
        Card(if (bigHit != null) Modifier.clickable { openSpot(bigHit.second.id) } else Modifier, pad = 16.dp) { Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Muted("HARDEST HIT", 12)
            Txt("%.2fg".format(bigHit?.first?.peakG ?: 0f), 34, FontWeight.Bold)
            if (bigHit != null) {
                val what = if (!bigHit.second.typeUser) "road defect" else bigHit.second.type.spoken
                Muted("${dayTime(bigHit.first.ts)} - $what at %d mph. Tap to open the spot.".format(bigHit.first.speedMph.toInt()), 12, align = TextAlign.Center)
            } else Muted("No hits yet.", 12, align = TextAlign.Center)
        } }
      }
        if (byType.isNotEmpty()) Card {
            Txt("Avoided", 18, FontWeight.Bold)
            byType.sortedByDescending { it.second }.forEach { (t, n) ->
                val name = t?.avoidedName ?: "Other (type not confirmed)"
                Row(Modifier.fillMaxWidth().padding(top = 6.dp)) { Txt(name, 16, modifier = Modifier.weight(1f)); Txt("$n", 16, FontWeight.Bold) }
            }
        }
    }    }
}

@Composable
fun PowerButton(detOn: Boolean, onClick: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    // The button is focusable through clickable (Enter or D-pad center are expected to click and set pressed; unproven until
    // the emulator script runs). Indication is off, so draw a ring when it holds focus.
    val focused by src.collectIsFocusedAsState()
    // Same light tick on touch-down as every other button; the existing sink-in depth stays. A key press goes through the same
    // clickable press interaction (pressed); that it ticks once is checked by the emulator script, not assumed.
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(pressed) { if (pressed && Prefs.haptics) view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP) }
    val shape = RoundedCornerShape(20.dp)
    val reduce = remember { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    val sunk = detOn || pressed
    val depth by androidx.compose.animation.core.animateDpAsState(if (sunk) 0.dp else 8.dp, androidx.compose.animation.core.tween(if (reduce) 0 else 90), label = "depth")
    // Ring is darkened in light mode so it keeps 3:1 against the light background.
    val ringColor = if (p.dark) PowerOrange else Color(0xFFC45E00)
    val raisedTop = if (p.dark) Color(0xFF5E636D) else Color(0xFFFFFFFF)
    val raisedBot = if (p.dark) Color(0xFF3B3F47) else Color(0xFFE2E2E8)
    val insetTop = if (p.dark) Color(0xFF111316) else Color(0xFFCFCFD6)
    val insetBot = if (p.dark) Color(0xFF26292F) else Color(0xFFE6E6EB)
    val edge = if (p.dark) listOf(Color(0xFF8A8F9A), Color(0xFF1B1D22)) else listOf(Color(0xFFFFFFFF), Color(0xFFB4B4BE))
    val m = Modifier.size(76.dp)
        .shadow(depth, shape, ambientColor = Color.Black, spotColor = Color.Black)
        .clip(shape)
        .background(androidx.compose.ui.graphics.Brush.verticalGradient(if (sunk) listOf(insetTop, insetBot) else listOf(raisedTop, raisedBot)))
        .border(if (detOn) 3.dp else 2.dp,
            androidx.compose.ui.graphics.Brush.verticalGradient(if (detOn) listOf(ringColor, ringColor) else edge), shape)
        .drawWithContent {
            drawContent()
            if (focused) drawRoundRect(p.text, topLeft = androidx.compose.ui.geometry.Offset(5.dp.toPx(), 5.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width - 10.dp.toPx(), size.height - 10.dp.toPx()),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        }
    val c = p.text
    Box(m.clickable(interactionSource = src, indication = null, role = androidx.compose.ui.semantics.Role.Switch, onClick = onClick)
        .semantics { contentDescription = "Bump detection"; stateDescription = if (detOn) "On" else "Off" }, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.size(40.dp).offset(y = if (sunk) 2.dp else 0.dp)) {
            val w = size.width * 0.09f
            val pad = size.width * 0.16f
            val d = size.width - 2 * pad
            drawArc(c, -60f, 300f, false, androidx.compose.ui.geometry.Offset(pad, pad + size.width * 0.04f), androidx.compose.ui.geometry.Size(d, d), style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            drawLine(c, androidx.compose.ui.geometry.Offset(size.width / 2, size.width * 0.08f), androidx.compose.ui.geometry.Offset(size.width / 2, size.width * 0.5f), w, androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}
