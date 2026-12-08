package com.bumplog

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * Target of the two drive-stop notification actions that change state (restart logging, send
 * the trip). It is a NON-EXPORTED activity, not a receiver: Android 12+ blocks notification
 * taps that first hit a broadcast receiver (the "notification trampoline" restriction), which
 * would silently strand the tap. A PendingIntent aimed straight at an activity fires directly,
 * and exported="false" keeps the side effects unreachable for any other app - the same boundary
 * the receiver gave, through a route that still works. The screen is NoDisplay and finishes at
 * once; state goes through Prefs and the app opens plainly, without command extras.
 */
class InternalActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val db = Db.get(this)
        // MainActivity first, plain: the normal screen sits behind whatever follows, and a mail
        // composer (when one opens) lands on top of it. No command extras are forwarded.
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        when (intent.getStringExtra("do")) {
            "restart" -> {
                Prefs.detectionEnabled = true
                Prefs.restartWanted = true // MainActivity applies its usual start + permission flow
                Notifier.cancel(this, Notifier.ID_CAR)
            }
            "sendtrip" -> {
                val driveId = intent.getLongExtra("drive", 0L)
                if (driveId != 0L) {
                    if (!Prefs.setupDone) {
                        // Assistant setup happens once before the first report; the trip waits for it.
                        Prefs.pendingTrip = driveId
                    } else {
                        val list = db.tripSpots(driveId)
                        if (list.isEmpty()) Toast.makeText(this, "No confirmed reports left to send.", Toast.LENGTH_LONG).show()
                        else {
                            // The question slot is claimed before the mail opens. An older unanswered question blocks this send: MainActivity (started above) shows it.
                            val mail = Reports.reportsMail(this, list)   // built BEFORE the claim: nothing can throw between the claim and the hand-off
                            val tok = PendingAsk.reserve(list.joinToString(",") { it.id.toString() }, "trip")
                            if (tok != -1 && !handOffMail(this, mail)) PendingAsk.clearIf(tok)
                        }
                    }
                }
            }
            "discardtrip" -> {
                val driveId = intent.getLongExtra("drive", 0L)
                if (driveId != 0L) {
                    val list = db.tripSpots(driveId)
                    if (list.isEmpty()) Toast.makeText(this, "Nothing left to discard.", Toast.LENGTH_LONG).show()
                    else {
                        val ids = list.joinToString(",") { it.id.toString() }
                        list.forEach { db.cancelReport(it.id) }
                        // An unanswered "did the email go out?" question about these spots is moot now.
                        val q = PendingAsk.current()
                        if (q.sentFor.split(",").filter { it.isNotBlank() }.all { it in ids.split(",") }) PendingAsk.clearIf(q.gen)
                        Notifier.discarded(this, list.size, ids)
                    }
                } else Notifier.cancel(this, Notifier.ID_DRIVE_DONE)
            }
            "undodiscard" -> {
                val ids = intent.getStringExtra("ids").orEmpty().split(",").mapNotNull { it.toLongOrNull() }
                if (ids.isNotEmpty()) {
                    ids.forEach { db.restoreReport(it) }
                    Toast.makeText(this, if (ids.size == 1) "Report restored. It will send at the end of the drive." else "${ids.size} reports restored.", Toast.LENGTH_LONG).show()
                }
                Notifier.cancel(this, Notifier.ID_DRIVE_DONE)
            }
        }
        Live.bump()
        finish()
    }

    companion object {
        fun restartIntent(ctx: Context) = Intent(ctx, InternalActionActivity::class.java).putExtra("do", "restart")
        fun sendTripIntent(ctx: Context, driveId: Long) = Intent(ctx, InternalActionActivity::class.java).putExtra("do", "sendtrip").putExtra("drive", driveId)
        fun discardTripIntent(ctx: Context, driveId: Long) = Intent(ctx, InternalActionActivity::class.java).putExtra("do", "discardtrip").putExtra("drive", driveId)
        fun undoDiscardIntent(ctx: Context, ids: String) = Intent(ctx, InternalActionActivity::class.java).putExtra("do", "undodiscard").putExtra("ids", ids)
    }
}
