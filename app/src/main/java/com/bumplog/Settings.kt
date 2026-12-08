package com.bumplog

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

const val REPO_ISSUES = "https://github.com/MtndaleRedneck/BumpLog/issues"

fun batteryDone(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@Composable
fun SettingsCard(content: @Composable ColumnScope.() -> Unit) = Card(content = content)

@Composable
fun AddressField(label: String, value: String, onChange: (String) -> Unit) {
    val p = LocalPal.current
    val bad = value.isNotBlank() && !Prefs.isValidEmail(value)
    // A field disposed while it still has focus (its screen swapped away) would leave the cursor
    // handle on screen; dropping focus on dispose always takes the handle with it.
    val focusManager = LocalFocusManager.current
    DisposableEffect(Unit) { onDispose { focusManager.clearFocus() } }
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, isError = bad,
        supportingText = { if (bad) Text("Enter exactly one email address, like name@example.com. Nothing is sent until it is valid.") }, modifier = Modifier.fillMaxWidth(),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = p.accent, unfocusedBorderColor = p.card2, focusedTextColor = p.text, unfocusedTextColor = p.text, cursorColor = p.accent))
}

@SuppressLint("MissingPermission")
fun pairedDevices(ctx: Context): List<Pair<String, String>> {
    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return emptyList()
    return try {
        ctx.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices?.map { it.address to (it.name ?: it.address) } ?: emptyList()
    } catch (e: Exception) { emptyList() }
}

@Composable
fun SettingsScreen(tick: Int, scroll: androidx.compose.foundation.ScrollState, askPerms: () -> Unit, openVoice: () -> Unit, openBug: () -> Unit, openSetup: () -> Unit, onCheckUpdates: (UpdateInfo) -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    // Local copies so the screen redraws as values change.
    var cutoff by remember { mutableStateOf(Prefs.cutoffG) }
    var severe by remember { mutableStateOf(Prefs.severeG) }
    var minSpeed by remember { mutableStateOf(Prefs.minSpeedMph) }
    var autoOff by remember { mutableStateOf(Prefs.autoOffMin) }
    var accent by remember { mutableStateOf(Prefs.accent) }
    var reportIcon by remember { mutableStateOf(Prefs.reportIcon) }
    var haptics by remember { mutableStateOf(Prefs.haptics) }
    var assistant by remember { mutableStateOf(Prefs.assistant) }
    var address by remember { mutableStateOf(Prefs.rawActiveAddress) }
    var auto by remember { mutableStateOf(Prefs.autoStart) }
    var far by remember { mutableStateOf(Prefs.warnFarFt) }
    var near by remember { mutableStateOf(Prefs.warnNearFt) }
    var audio by remember { mutableStateOf(Prefs.audioMode) }
    var tone by remember { mutableStateOf(Prefs.tone) }
    var toneTitle by remember { mutableStateOf(Prefs.toneCustomTitle) }
    var voice by remember { mutableStateOf(Prefs.voice) }
    var lock by remember { mutableStateOf(Prefs.lockButtons) }
    var hitTimeout by remember { mutableStateOf(Prefs.hitTimeoutSec.toString()) }
    var car by remember { mutableStateOf(Prefs.carAddress) }
    var batt by remember { mutableStateOf(batteryDone(ctx)) }
    var confirmWipe by remember { mutableStateOf(BuildConfig.DEBUG && Testing.openWipeOnce.also { Testing.openWipeOnce = false }) }
    var permsOk by remember { mutableStateOf(permsGranted(ctx)) }
    LaunchedEffect(tick) { batt = batteryDone(ctx); permsOk = permsGranted(ctx) }
    // Re-check live every time the app comes back to the front, so a row reappears if something is revoked later.
    val owner = LocalContext.current as? androidx.lifecycle.LifecycleOwner
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { batt = batteryDone(ctx); permsOk = permsGranted(ctx) } }
        owner?.lifecycle?.addObserver(obs)
        onDispose { owner?.lifecycle?.removeObserver(obs) }
    }
    val voices = remember(Sound.voicesVersion) { Sound.init(ctx); Sound.voices() }
    val cars = remember { pairedDevices(ctx) }

    var showTesting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().pane("Settings").verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Sits at the very top so he can flip the home buttons between the three radius options himself (owner decision).
        SettingsCard {
            Txt("Button corners", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Spacer(Modifier.height(10.dp))
            var corners by remember { mutableStateOf(Prefs.buttonCorners) }
            PillRow(listOf(
                Triple("Pills", if (corners == "A") PillKind.Fill else PillKind.Outline) { corners = "A"; Prefs.buttonCorners = "A"; Live.bump() },
                Triple("Mixed", if (corners == "B") PillKind.Fill else PillKind.Outline) { corners = "B"; Prefs.buttonCorners = "B"; Live.bump() },
                Triple("Soft", if (corners == "C") PillKind.Fill else PillKind.Outline) { corners = "C"; Prefs.buttonCorners = "C"; Live.bump() },
            ))
            Spacer(Modifier.height(6.dp))
            Muted("Corners on the home buttons: Pills 32dp, Mixed 18 and 14dp, Soft 24dp.", 12)
        }

        SettingsCard {
            Txt("Accent color", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Spacer(Modifier.height(10.dp))
            val rows = Swatches.chunked(4)   // two rows of four, same as Listen Later
            // Choices are saved as colours, so the order here is free to change. Sage leads the first row.
            rows.forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    row.forEachIndexed { c, col ->
                        val idx = r * 4 + c
                        // 48 dp touch target around the same 46 dp circle, so the look is unchanged. Four across is 192 dp, which
                        // fits the card's inner width down to a 320 dp-wide screen (320 - 32 pane - 32 card = 256).
                        Box(Modifier.size(48.dp)
                            .pressFeel(role = androidx.compose.ui.semantics.Role.RadioButton, selected = accent == idx, onPress = { accent = idx; Prefs.accent = idx; Live.bump() })
                            .semantics { contentDescription = "Accent color, ${SwatchNames.getOrElse(idx) { "custom" }}" },
                            contentAlignment = Alignment.Center) {
                            Box(Modifier.size(46.dp).clip(CircleShape).background(col)
                                .let { if (accent == idx) it.border(3.dp, p.text, CircleShape) else it })
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            // The whole row toggles (and is one Switch node for TalkBack and the emulator script); the switch itself is display-only.
            ToggleRow("Vibrate on press", haptics) { haptics = it; Prefs.haptics = it }
            Spacer(Modifier.height(10.dp))
            Txt("Report icon on home screen", 15)
            Spacer(Modifier.height(8.dp))
            // Two buttons, the chosen one filled. Same look as the app's other button pairs.
            PillRow(listOf(
                Triple("Monochrome", if (reportIcon == "mono") PillKind.Fill else PillKind.Outline) { reportIcon = "mono"; Prefs.reportIcon = "mono"; Live.bump() },
                Triple("Full color", if (reportIcon == "color") PillKind.Fill else PillKind.Outline) { reportIcon = "color"; Prefs.reportIcon = "color"; Live.bump() },
            ))
        }

        SettingsCard {
            Row { Txt("Sensitivity", 16, FontWeight.Bold, modifier = Modifier.weight(1f).asHeading()); Txt("%.2fg".format(cutoff), 16, FontWeight.Bold, p.accent) }
            Slider(cutoff, { cutoff = Math.round(it * 20) / 20f; Prefs.cutoffG = cutoff }, valueRange = 0.3f..1.6f,
                colors = SliderDefaults.colors(thumbColor = p.accent, activeTrackColor = p.accent, inactiveTrackColor = p.card2))
            Row(Modifier.fillMaxWidth()) { Muted("0.3 more alerts", 12, Modifier.weight(1f)); Muted("0.85 default", 12); Muted("  1.6 fewer", 12) }
            Spacer(Modifier.height(12.dp))
            Row { Txt("Severe hit level", 15, FontWeight.Bold, modifier = Modifier.weight(1f)); Txt("%.2fg".format(severe), 15, FontWeight.Bold, p.accent) }
            Slider(severe, { severe = Math.round(it * 20) / 20f; Prefs.severeG = severe }, valueRange = 0.8f..2.5f,
                colors = SliderDefaults.colors(thumbColor = p.accent, activeTrackColor = p.accent, inactiveTrackColor = p.card2))
            Muted("Hits above this pop an alert. 1.30 default.", 12)
        }
        SettingsCard {
            Txt("Driving", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Spacer(Modifier.height(10.dp))
            StepperRow("Minimum speed", "$minSpeed mph", { minSpeed = (minSpeed - 5).coerceAtLeast(5); Prefs.minSpeedMph = minSpeed }, { minSpeed = (minSpeed + 5).coerceAtMost(60); Prefs.minSpeedMph = minSpeed })
            Spacer(Modifier.height(10.dp))
            StepperRow("Turn off when not driving", "$autoOff min", { autoOff = (autoOff - 5).coerceAtLeast(10); Prefs.autoOffMin = autoOff }, { autoOff = (autoOff + 5).coerceAtMost(120); Prefs.autoOffMin = autoOff })
            Spacer(Modifier.height(6.dp))
            Muted("Power turns off after the phone sits this long; a notification can turn it back on.", 12)
        }

        SettingsCard {
            Txt("Warnings before a saved spot", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Muted("Two stages: a heads-up, then a final chime.", 12)
            Spacer(Modifier.height(10.dp))
            StepperRow("Heads-up distance", "$far ft", { far = (far - 220).coerceAtLeast(660); Prefs.warnFarFt = far }, { far = (far + 220).coerceAtMost(2640); Prefs.warnFarFt = far })
            Spacer(Modifier.height(10.dp))
            StepperRow("Final warning", "$near ft", { near = (near - 100).coerceAtLeast(200); Prefs.warnNearFt = near }, { near = (near + 100).coerceAtMost(1000); Prefs.warnNearFt = near })
        }

        SettingsCard {
            Txt("Alerts", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Spacer(Modifier.height(10.dp))
            Dropdown("Sound", audio, Sound.modes) { audio = it; Prefs.audioMode = it }
            Spacer(Modifier.height(8.dp))
            // Custom opens Android's own sound picker (no permission). The row shows the picked sound's name.
            val pickTone = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
                val uri = res.data?.let { androidx.core.content.IntentCompat.getParcelableExtra(it, android.media.RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java) }
                if (uri != null) {
                    try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
                    Prefs.toneCustomUri = uri.toString(); Prefs.toneCustomTitle = Sound.customToneTitle(ctx); toneTitle = Prefs.toneCustomTitle
                }
            }
            val toneOpts = Sound.tones.map { (k, v) -> if (k == Sound.CUSTOM && toneTitle.isNotBlank()) k to "Custom: $toneTitle" else k to v }
            Dropdown("Tone", tone, toneOpts) { picked -> tone = picked; Prefs.tone = picked; if (picked == Sound.CUSTOM) pickTone.launch(Sound.pickToneIntent()) }
            Spacer(Modifier.height(6.dp))
            SmallButton("Play tone", Modifier.fillMaxWidth()) { Sound.previewTone(ctx) }
            Spacer(Modifier.height(12.dp))
            // Same minus/plus control as the other time settings. Steps through the same four values the dropdown offered.
            val hitSteps = listOf("10", "20", "30", "0")
            val hitIdx = hitSteps.indexOf(hitTimeout).coerceAtLeast(0)
            StepperRow("Major-hit alert dismisses after", if (hitSteps[hitIdx] == "0") "Never" else "${hitSteps[hitIdx]} sec",
                { hitTimeout = hitSteps[(hitIdx - 1).coerceAtLeast(0)]; Prefs.hitTimeoutSec = hitTimeout.toInt() },
                { hitTimeout = hitSteps[(hitIdx + 1).coerceAtMost(hitSteps.lastIndex)]; Prefs.hitTimeoutSec = hitTimeout.toInt() })
            Spacer(Modifier.height(4.dp))
            ToggleRow("Lock buttons while moving", lock, "Alerts show no buttons above the minimum speed.") { lock = it; Prefs.lockButtons = it }
            Spacer(Modifier.height(8.dp))
            Muted("Alerts also pop up as a notification with Yes, No, and Warn buttons.", 12)
        }
        Card(Modifier.pressFeel(onPress = { openVoice() }), pad = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt("Voice", 16, FontWeight.Bold)
                    Muted(when (voice) { "" -> "Phone default"; Sound.CUSTOM -> "My own recordings"; else -> Sound.naturalVoices.firstOrNull { it.first == voice }?.second?.let { "Natural voice: $it" } ?: voices.firstOrNull { it.first == voice }?.second ?: "Phone default" }, 12)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.text, modifier = Modifier.size(28.dp))
            }
        }
        SettingsCard {
            Txt("Assistant", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Spacer(Modifier.height(10.dp))
            Dropdown("Send reports to", assistant, listOf("INSTINCT" to "Instinct", "TAB" to "Tab", "CUSTOM" to "Custom")) {
                assistant = it; Prefs.assistant = it; address = Prefs.rawActiveAddress
            }
            Spacer(Modifier.height(8.dp))
            AddressField(if (assistant == "CUSTOM") "Email address" else "Your ${if (assistant == "TAB") "Tab" else "Instinct"} address", address) { address = it; Prefs.activeAddress = it }
            Muted("Saved on this phone only. Picking a preset fills in the address you saved for it.", 12)
        }
        Card(pad = 16.dp) {
            Txt("Set up your assistant", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Muted("Copy the BumpLog guide into your own AI chat, or send the setup email again - it carries the full guide. After the setup email, your assistant checks that it was really you.", 12)
            Spacer(Modifier.height(8.dp))
            SmallButton("Copy assistant guide", Modifier.fillMaxWidth()) {
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("BumpLog assistant guide", Reports.guideText(ctx)))
                toast(ctx, "Copied. Paste it into your assistant's chat.")
            }
            Spacer(Modifier.height(6.dp))
            SmallButton("Resend setup email", Modifier.fillMaxWidth()) { if (sendSetupMail(ctx)) openSetup() }
        }
        SettingsCard {
            ToggleRow("Car Bluetooth prompts", auto, "Start logging when your car connects, stop when it disconnects. Off by default.") { auto = it; Prefs.autoStart = it }
            if (auto && cars.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Dropdown("Car", car, listOf("" to "Choose your car") + cars) { car = it; Prefs.carAddress = it; Prefs.carName = cars.firstOrNull { c -> c.first == it }?.second ?: "" }
            }
        }
        Card(Modifier.pressFeel(onPress = { Notifier.openPersistentSettings(ctx) }), pad = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt("Persistent notification", 16, FontWeight.Bold)
                    Muted("Sits in your notification shade while driving.", 12)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.text, modifier = Modifier.size(28.dp))
            }
        }
        // Setup rows only show while something still needs doing; they come back by themselves if a permission or the battery exemption is lost.
        if (!permsOk) Card(Modifier.pressFeel(onPress = { askPerms() }), pad = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Permissions", 16, FontWeight.Bold, modifier = Modifier.weight(1f))
                Txt("Set up", 17, FontWeight.Bold, p.accentText(p.card2))
            }
        }
        if (!batt) Card(Modifier.pressFeel(onPress = { batterySetup(ctx) }), pad = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Txt("Battery setup", 16, FontWeight.Bold); Muted("Samsung can stop BumpLog mid-drive. Tap to fix.", 12) }
                Txt("Set up", 17, FontWeight.Bold, p.accentText(p.card2))
            }
        }
        BackupCards()
        // Rarely used: tucked behind one tap (owner consolidation call).
        Card(Modifier.pressFeel(onPress = { showTesting = !showTesting }), pad = 16.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Testing", 16, FontWeight.Bold, modifier = Modifier.weight(1f))
                Icon(if (showTesting) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, tint = p.text, modifier = Modifier.size(28.dp))
            }
            if (showTesting) {
                Muted("Fire the real alerts without driving. Test spots are flagged TEST and never count toward Stats.", 12)
                Spacer(Modifier.height(8.dp))
                SmallButton("Simulate a major hit", Modifier.fillMaxWidth()) { Testing.majorHit(ctx); Live.bump() }
                Spacer(Modifier.height(6.dp))
                SmallButton("Simulate a warn-ahead alert", Modifier.fillMaxWidth()) { Testing.warnAhead(ctx); Live.bump() }
                Spacer(Modifier.height(6.dp))
                SmallButton("Simulate end of trip", Modifier.fillMaxWidth()) { Testing.endOfTrip(ctx); Live.bump() }
                Spacer(Modifier.height(6.dp))
                SmallButton("Simulate car connected", Modifier.fillMaxWidth()) { Notifier.carConnected(ctx) }
                Spacer(Modifier.height(6.dp))
                SmallButton("Clear test data", Modifier.fillMaxWidth()) {
                    DbQ.run(ctx, work = { it.clearTestData() }) { n -> Live.bump(); toast(ctx, if (n == 0) "No test data." else "Cleared $n test spot(s).") }
                }
            }
        }
        DestructiveButton("Delete all logged data") { confirmWipe = true }
        // Same locked card design as the other apps: Feedback & bugs, then Updates last.
        Card(Modifier.pressFeel(onPress = openBug), pad = 16.dp) {
            Txt("Feedback & bugs", 16, FontWeight.Bold, modifier = Modifier.asHeading())
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Send feedback, report a bug, or suggest a feature", 14, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = p.text, modifier = Modifier.size(28.dp))
            }
        }
        // Updates: untitled card, BingeMote's order - button first, then the version with "You're up to date." on the
        // right, which hides after 5 seconds.
        Card(pad = 16.dp) {
            var checking by remember { mutableStateOf(false) }
            var result by remember { mutableStateOf("") }
            // Bumped at every check start and every result. The hide timer is keyed on it, so a new check or result cancels
            // an older timer, and a late timer can never erase a newer result (for example a failure).
            var resultSeq by remember { mutableStateOf(0) }
            val scope = rememberCoroutineScope()
            LaunchedEffect(resultSeq) { if (result == "You're up to date.") { kotlinx.coroutines.delay(5000); result = "" } }
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).pressFeel(!checking) {
                    checking = true
                    result = ""; resultSeq++
                    scope.launch {
                        if (BuildConfig.DEBUG && Testing.fakeUpToDateCount > 0) {
                            Testing.fakeUpToDateCount--
                            checking = false; result = "You're up to date."; resultSeq++
                            return@launch
                        }
                        var failed = false
                        val info = try {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Updater.checkOrThrow(BuildConfig.VERSION_NAME) }
                        } catch (e: Exception) { failed = true; null }
                        checking = false
                        when {
                            failed -> { result = "Couldn't check right now. Try again later."; resultSeq++ }
                            info == null -> { result = "You're up to date."; resultSeq++ }
                            // The offer pop-up owns the release flow; it shows this already-fetched info and its notes.
                            else -> onCheckUpdates(info)
                        }
                    }
                }.clip(RoundedCornerShape(14.dp)).background(p.accentGradient), contentAlignment = Alignment.Center) {
                Txt(if (checking) "Checking..." else "Check for updates", 15, FontWeight.SemiBold, p.onAccent)
            }
            if (result.isNotEmpty() && result != "You're up to date.") {
                Spacer(Modifier.height(8.dp))
                Muted(result, 12)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Muted("Version ${BuildConfig.VERSION_NAME}", 12)
                Spacer(Modifier.weight(1f))
                if (result == "You're up to date.") Muted(result, 12)
            }
        }
        if (confirmWipe) AlertDialog(onDismissRequest = { confirmWipe = false },
            confirmButton = { TextButton({ confirmWipe = false; DbQ.run(ctx, fail = { Live.bump(); toast(ctx, "Delete did not finish. Some data may already be gone. Open Settings and Delete again.") }, work = { db -> db.wipeAll(); DamagePhotos.wipeAll(ctx); PendingAsk.clearAll(); DamageMarks.clearAll(); Prefs.wipeLocalExtras(ctx) }) { Live.bump() } }) { Text("Delete") } },
            dismissButton = {
                Row {
                    // Back up first is optional and never deletes anything. With an auto-backup folder the new zip is
                    // read back complete before it counts; the share sheet is just the sheet - it never confirms a save.
                    TextButton({
                        if (Prefs.backupFolder.isNotBlank()) {
                            runIo(ctx) {
                                when (val r = Backup.autoSaveVerifiedResult(ctx)) {
                                    is Backup.SaveResult.Saved -> "Backup saved and checked."
                                    is Backup.SaveResult.NoFolder -> "Pick a backup folder first - nothing was deleted."
                                    is Backup.SaveResult.TooLarge -> "Backup is too big: ${r.reason} Nothing was deleted."
                                    is Backup.SaveResult.Failed -> "Backup failed: ${r.reason} Nothing was deleted."
                                }
                            }
                        } else {
                            runIo(ctx) { ctx.startActivity(Backup.shareIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Save or share the file yourself. Delete stays here when you're back." }
                        }
                    }) { Text("Back up first") }
                    TextButton({ confirmWipe = false }) { Text("Cancel") }
                }
            },
            title = { Text("Delete all data?") }, text = { Text("Every logged hit, spot, report, damage photo, voice recording, and draft on this phone will be erased. Backups and files you saved elsewhere stay.") })
    }
}

fun permsGranted(ctx: Context): Boolean {
    fun ok(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    return ok(Manifest.permission.ACCESS_FINE_LOCATION) && ok(Manifest.permission.POST_NOTIFICATIONS) && ok(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
}

@SuppressLint("BatteryLife")
fun batterySetup(ctx: Context) {
    val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { ctx.startActivity(i) } catch (e: Exception) { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    toast(ctx, "Allow it. Also on Samsung: Settings > Battery > Background usage limits > Never sleeping apps > add BumpLog.")
}

// ---------------------------------------------------------------- First-run setup

@Composable
fun SetupScreen(done: () -> Unit) {
    val p = LocalPal.current
    val ctx = LocalContext.current
    var assistant by remember { mutableStateOf(Prefs.assistant) }
    var address by remember { mutableStateOf(Prefs.rawActiveAddress) }
    var sent by remember { mutableStateOf(Prefs.setupEmailSent) }
    Column(Modifier.fillMaxSize().pane(if (sent) "Setup email sent" else "Set up your assistant").verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BackRow(if (sent) "Setup email sent" else "Set up your assistant", done)
        if (!sent) {
            Muted("BumpLog emails your road reports to an AI assistant. Add its address, then send the setup email so it knows what to do with them.", 14)
            Card(pad = 16.dp) {
                Txt("Assistant", 18, FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Dropdown("Assistant", assistant, listOf("INSTINCT" to "Instinct", "TAB" to "Tab", "CUSTOM" to "Custom")) { assistant = it; Prefs.assistant = it; address = Prefs.rawActiveAddress }
                Spacer(Modifier.height(8.dp))
                AddressField("Its email address", address) { address = it; Prefs.activeAddress = it }
                Muted("Saved on this phone only. Reports are not sent until the setup email goes out.", 12)
            }
            BigButton("Send setup email", Icons.Default.Send, enabled = Prefs.isValidEmail(address)) {
                if (sendSetupMail(ctx)) sent = true
            }
            Muted("Required before your first report is sent.", 12, Modifier.fillMaxWidth(), androidx.compose.ui.text.style.TextAlign.Center)
        } else {
            Card(pad = 16.dp) {
                Txt("Your assistant will check with you", 18, FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Muted("It should ask if you set up BumpLog. Say yes, and you're done.", 14)
            }
            BigButton("Done", Icons.Default.Check) {
                Prefs.setupDone = true
                Prefs.guideSeen = Reports.GUIDE_VERSION
                done()
            }
            BigButton("Send the setup email again", Icons.Default.Send, filled = false) { sendSetupMail(ctx) }
        }
    }
}


internal fun runIo(ctx: Context, after: () -> Unit = {}, work: () -> String) {
    val h = android.os.Handler(android.os.Looper.getMainLooper())
    Thread {
        val msg = try { work() } catch (e: Backup.BackupTooLarge) { "Backup is too big: ${e.reason}" } catch (e: Exception) { "That didn't work. Try again." }
        h.post { if (msg.isNotBlank()) android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show(); after(); Live.bump() }
    }.start()
}

/** Save to device, share, and restore. The zip is the full backup; the CSV is for spreadsheets. */
@Composable
private fun BackupCards() {
    val ctx = LocalContext.current
    val p = LocalPal.current
    val saveZip = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) runIo(ctx) {
            ctx.contentResolver.openOutputStream(uri)?.use { Backup.writeZip(ctx, it) } ?: error("could not open the file")
            "Backup saved."
        }
    }
    val saveCsv = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) runIo(ctx) {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(Reports.csvText(ctx).toByteArray()) } ?: error("could not open the file")
            "CSV saved."
        }
    }
    val restore = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runIo(ctx) {
            val ins = ctx.contentResolver.openInputStream(uri)?.buffered() ?: error("could not open the file")
            ins.use { i ->
                i.mark(8)
                val head = ByteArray(4); val n = i.read(head); i.reset()
                if (n == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()) {
                    when (val o = Backup.restoreZip(ctx, i)) {
                        is Backup.RestoreResult.NotABackup -> "That file is not a BumpLog backup."
                        is Backup.RestoreResult.Refused -> "That backup can't be restored: ${o.reason}."
                        is Backup.RestoreResult.Done -> o.r.let { r ->
                            "Restored ${r.spots} spot(s), ${r.hits} hit(s), ${r.damages} damage report(s), ${r.photos} photo(s) and ${r.settings} setting(s)." +
                                (if (r.skipped > 0) " Skipped ${r.skipped} already here or unreadable." else "") +
                                (if (r.incomplete) " Some photos, voice clips or settings did not copy - run Restore again with the same file to finish." else "")
                        }
                    }
                } else {
                    val b = i.readNBytes(1_000_001)
                    if (b.size > 1_000_000) "That file is over 1 MB, so it was not imported."
                    else {
                        val r = Db.get(ctx).importCsv(String(b))
                        if (r == null) "That file is not a BumpLog backup or CSV export."
                        else "Imported ${r.imported} spot(s)" + (if (r.damages > 0) " and ${r.damages} damage report(s) (CSV has no photos or settings)" else "") +
                            "." + (if (r.skipped > 0) " Skipped ${r.skipped} (already here or unreadable)." else "")
                    }
                }
            }
        }
    }
    Card(pad = 16.dp) {
        Txt("Backup", 16, FontWeight.Bold, modifier = Modifier.asHeading())
        Muted("Your reports, damage records, photos, voice recordings, and settings in one file. Restore after a reinstall to get everything back.", 12)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("Save to device", Modifier.weight(1f)) { saveZip.launch(Backup.fileName("zip")) }
            SmallButton("Share", Modifier.weight(1f)) { runIo(ctx) { ctx.startActivity(Backup.shareIntent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "" } }
        }
        Spacer(Modifier.height(6.dp))
        SmallButton("Restore from backup", Modifier.fillMaxWidth()) { restore.launch(arrayOf("application/zip", "application/x-zip-compressed", "text/*", "application/octet-stream")) }
        Spacer(Modifier.height(10.dp))
        var folderSet by remember { mutableStateOf(Prefs.backupFolder.isNotBlank()) }
        val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                Prefs.backupFolder = uri.toString(); folderSet = true
            }
        }
        if (!folderSet) SmallButton("Turn on auto backup", Modifier.fillMaxWidth()) { pickFolder.launch(null) }
        else {
            Muted("Auto backup is on: the full backup saves to your folder weekly and after each trip email.", 12)
            if (Prefs.lastBackupTs > 0) Muted("Last backup: " + java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(Prefs.lastBackupTs)), 12)
            // Visible even when notification permission is denied: a failed weekly save stays here until a save succeeds.
            if (Prefs.lastBackupError.isNotBlank()) Muted("Backup failed: " + Prefs.lastBackupError, 12)
        }
        // One honest line about automatic backups: off, on-but-never-succeeded, or the date of the last one that wrote.
        Muted(
            if (!folderSet) "Auto backup: off"
            else if (Prefs.lastBackupTs > 0) "Last auto backup: " + java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(Prefs.lastBackupTs))
            else "Auto backup: on - no backup saved yet", 12)
        // The spreadsheet export lives inside Backup now (owner consolidation); the buttons name the format to tell them apart.
        Spacer(Modifier.height(10.dp))
        Txt("Spreadsheet CSV", 15, FontWeight.Bold)
        Spacer(Modifier.height(2.dp))
        Muted("Hits, spots, and damage records for a spreadsheet. Photos stay in the backup file. Restore reads this too.", 12)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallButton("Save CSV", Modifier.weight(1f)) { saveCsv.launch("BumpLog-export.csv") }
            SmallButton("Share CSV", Modifier.weight(1f)) { ctx.startActivity(Reports.csv(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
