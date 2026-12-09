// Feeder settings: everything the firmware lets a client change (Wi-Fi, name, time zone, feeding, food
// container, scale, screen/power, updates, PIN, maintenance). Opened from the Settings tab.
package dev.petfeeder.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.ProvisionState
import dev.petfeeder.app.model.WifiNetwork
import dev.petfeeder.app.transport.Transport
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Time zones offered as chips (POSIX TZ strings, the format the firmware's setenv("TZ") expects). */
private val ZONES = listOf("WIB-7" to "WIB (Jakarta)", "WITA-8" to "WITA (Bali)", "WIT-9" to "WIT (Jayapura)", "UTC0" to "UTC")

/**
 * Editable copy of the config. Numbers are kept as text so a half-typed value doesn't jump around;
 * [errors] says what is wrong, [toJson] is the partial set_config sent on save.
 */
class ConfigDraft(c: Config) {
    var name by mutableStateOf(c.name)
    var tz by mutableStateOf(c.tz)
    var portion by mutableIntStateOf(c.feed.defaultG.toInt())
    var chime by mutableStateOf(c.feed.chime)
    var graceMin by mutableStateOf(c.feed.graceMin.toString())
    var emptyMm by mutableStateOf(c.hopper.emptyMm.toString())
    var fullMm by mutableStateOf(c.hopper.fullMm.toString())
    var lowPct by mutableStateOf(c.hopper.lowPct.toString())
    var oledS by mutableStateOf(c.power.oledTimeoutS.toString())
    var ecoMin by mutableStateOf(c.power.ecoSampleMin.toString())
    var bleInNormal by mutableStateOf(c.power.bleInNormal)
    var battery by mutableStateOf(c.power.battery)
    var repo by mutableStateOf(c.ota.repo)
    var autoCheck by mutableStateOf(c.ota.autoCheck)

    private fun int(s: String, r: IntRange) = s.trim().toIntOrNull()?.takeIf { it in r }

    fun errors(): List<String> = buildList {
        if (name.isBlank() || name.length > 31) add("Name: 1–31 characters")
        if (tz.isBlank() || tz.length > 31) add("Time zone: a POSIX string such as WIB-7")
        if (int(graceMin, 0..240) == null) add("Catch-up window: 0–240 minutes")
        val e = int(emptyMm, 20..2000)
        val f = int(fullMm, 20..2000)
        if (e == null || f == null) add("Container distances: 20–2000 mm")
        else if (f >= e) add("\"Full\" distance must be smaller than \"empty\" (the sensor looks down from the lid)")
        if (int(lowPct, 1..90) == null) add("Low-food alert: 1–90 %")
        if (int(oledS, 5..3600) == null) add("Screen timeout: 5–3600 s")
        if (int(ecoMin, 1..240) == null) add("ECO wake-up: 1–240 minutes")
        if (repo.isNotBlank() && !Regex("^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$").matches(repo.trim())) add("Update repository: owner/repo")
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("name", name.trim())
        put("tz", tz.trim())
        putJsonObject("feed") {
            put("default_g", portion.toDouble()); put("chime", chime); put("grace_min", graceMin.trim().toIntOrNull() ?: 0)
        }
        putJsonObject("hopper") {
            put("empty_mm", emptyMm.trim().toIntOrNull() ?: 0); put("full_mm", fullMm.trim().toIntOrNull() ?: 0)
            put("low_pct", lowPct.trim().toIntOrNull() ?: 0)
        }
        putJsonObject("power") {
            put("oled_timeout_s", oledS.trim().toIntOrNull() ?: 0); put("eco_sample_min", ecoMin.trim().toIntOrNull() ?: 0)
            put("ble_in_normal", bleInNormal); put("battery", battery)
        }
        putJsonObject("ota") { put("repo", repo.trim()); put("auto_check", autoCheck) }
    }
}

@Composable
fun DeviceSettingsScreen(vm: FeederViewModel, ui: UiState, onBack: () -> Unit, modifier: Modifier) {
    BackHandler(onBack = onBack)
    val config = ui.config
    val draft = remember(config) { ConfigDraft(config ?: Config()) }
    val original = remember(config) { ConfigDraft(config ?: Config()).toJson() }
    val errors = draft.errors()
    val changed = draft.toJson() != original
    val local = ui.transportKind != Transport.Kind.CLOUD

    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Settings") }
        }
        Text("Feeder settings", style = MaterialTheme.typography.headlineSmall)
        ui.info?.let { Caption("${it.deviceId} · firmware ${it.fw} · web ${it.www}") }

        WifiCard(vm, ui)

        if (config == null) {
            SmartCard(Modifier.fillMaxWidth()) { Caption("Loading the feeder's settings…"); CircularProgressIndicator() }
            return@Column
        }

        SmartCard(Modifier.fillMaxWidth()) {
            Text("General", style = MaterialTheme.typography.titleMedium)
            PillField(draft.name, { draft.name = it.take(31) }, "Feeder name")
            Caption("Time zone (feeding times follow it)")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                ZONES.forEach { (tz, label) -> ZoneChip(draft.tz == tz, label.substringBefore(" ")) { draft.tz = tz } }
            }
            if (ZONES.none { it.first == draft.tz }) PillField(draft.tz, { draft.tz = it }, "Custom POSIX time zone")
        }

        SmartCard(Modifier.fillMaxWidth()) {
            Text("Feeding", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Button portion", style = MaterialTheme.typography.bodyLarge)
                    Caption("Holding the feeder's button for 1 s gives this much")
                }
                PortionStepper(draft.portion, { draft.portion = it }, min = 5, max = 100)
            }
            SwitchRow("Chime before feeding", "Short melody so the pet learns the sound", draft.chime) { draft.chime = it }
            PillField(draft.graceMin, { draft.graceMin = it.filter(Char::isDigit) }, "Catch-up window (minutes)", number = true)
            Caption("If the feeder was off or asleep at a feeding time, it still feeds when it wakes within this window.")
        }

        SmartCard(Modifier.fillMaxWidth()) {
            Text("Food container", style = MaterialTheme.typography.titleMedium)
            val mm = ui.status?.hopperMm ?: 0
            Caption("The distance sensor looks down from the lid. Now it reads ${if (mm > 0) "$mm mm" else "—"}.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PillField(draft.emptyMm, { draft.emptyMm = it.filter(Char::isDigit) }, "Empty (mm)", Modifier.weight(1f), number = true)
                OutlinedButton(onClick = { draft.emptyMm = mm.toString() }, enabled = mm > 0) { Text("It's empty now") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PillField(draft.fullMm, { draft.fullMm = it.filter(Char::isDigit) }, "Full (mm)", Modifier.weight(1f), number = true)
                OutlinedButton(onClick = { draft.fullMm = mm.toString() }, enabled = mm > 0) { Text("It's full now") }
            }
            PillField(draft.lowPct, { draft.lowPct = it.filter(Char::isDigit) }, "Low-food alert below (%)", number = true)
        }

        ScaleCard(vm, ui, enabled = local)

        SmartCard(Modifier.fillMaxWidth()) {
            Text("Screen and power", style = MaterialTheme.typography.titleMedium)
            PillField(draft.oledS, { draft.oledS = it.filter(Char::isDigit) }, "Screen turns off after (s)", number = true)
            PillField(draft.ecoMin, { draft.ecoMin = it.filter(Char::isDigit) }, "In ECO, wake to weigh every (min)", number = true)
            SwitchRow("Runs on a battery", "Off when powered from USB or an adapter: the feeder then skips the battery reading and the app says \"No battery\"", draft.battery) { draft.battery = it }
            SwitchRow("Bluetooth in NORMAL mode", "Off saves a little power; the app then connects over Wi-Fi only", draft.bleInNormal) { draft.bleInNormal = it }
            if (!draft.bleInNormal && ui.transportKind == Transport.Kind.BLE) Banner("You're connected over Bluetooth: after saving, the feeder won't accept Bluetooth until setup mode.", kind = PillKind.Warn)
            var eco by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { eco = true }, enabled = local) { Text("Switch to ECO now") }
            if (eco) ConfirmDialog("Switch to ECO?", "Wi-Fi and Bluetooth turn off and the feeder only wakes to feed and weigh. To come back, hold the feeder's button for 3 s.", "Switch",
                onConfirm = { eco = false; vm.switchToEco() }, onDismiss = { eco = false })
        }

        SmartCard(Modifier.fillMaxWidth()) {
            Text("Updates", style = MaterialTheme.typography.titleMedium)
            SwitchRow("Check for updates automatically", "The feeder looks at GitHub Releases once a day", draft.autoCheck) { draft.autoCheck = it }
            PillField(draft.repo, { draft.repo = it }, "GitHub repository (owner/repo)")
        }

        if (errors.isNotEmpty() && changed) Banner(errors.joinToString("\n"), kind = PillKind.Bad)
        Button(onClick = { vm.saveDeviceSettings(draft.toJson()) }, enabled = changed && errors.isEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text(if (changed) "Save changes" else "No changes")
        }

        PinCard(vm, ui, enabled = local)
        MaintenanceCard(vm, enabled = local)
    }
}

// ------------------------------------------------------------------- Wi-Fi ---

@Composable
private fun WifiCard(vm: FeederViewModel, ui: UiState) {
    val scope = rememberCoroutineScope()
    val p = smartPalette()
    var networks by remember { mutableStateOf<List<WifiNetwork>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var ssid by remember { mutableStateOf("") }
    val pass = rememberTextFieldState()
    var result by remember { mutableStateOf<ProvisionState?>(null) }
    val busy = result?.state == "connecting"

    SmartCard(Modifier.fillMaxWidth()) {
        Text("Wi-Fi", style = MaterialTheme.typography.titleMedium)
        val current = ui.info?.wifiSsid.orEmpty()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (current.isNotEmpty()) {
                Pill("Connected", kind = PillKind.Ok)
                Text(current, style = MaterialTheme.typography.titleSmall)
                ui.status?.rssi?.takeIf { it < 0 }?.let { Caption("${signalWord(it)} ($it dBm)") }
            } else Pill("Not on Wi-Fi", kind = PillKind.Warn)
        }
        if (ui.transportKind == Transport.Kind.CLOUD) {
            Banner("For safety, Wi-Fi can only be changed at home: connect over Bluetooth or the home network.", kind = PillKind.Info)
            return@SmartCard
        }
        Caption("The feeder scans from where it stands. It needs a 2.4 GHz network; it tries the password first and keeps the old network if it fails.")
        OutlinedButton(onClick = {
            scope.launch {
                scanning = true; scanError = null
                try { networks = vm.scanWifi() } catch (e: Exception) { scanError = e.message ?: "scan failed" } finally { scanning = false }
            }
        }, enabled = !scanning && !busy) { Text(if (scanning) "Scanning…" else if (networks.isEmpty()) "Scan for networks" else "Scan again") }
        scanError?.let { Banner(it, kind = PillKind.Bad) }
        networks.forEach { n ->
            val selected = n.ssid == ssid
            Surface(
                color = if (selected) p.mint else MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth().clickable { ssid = n.ssid },
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(signalBars(n.rssi), style = MaterialTheme.typography.titleSmall, color = p.greenStrong)
                    Text(n.ssid, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    if (n.ssid == current) Pill("current")
                    if (!n.secure) Pill("open", kind = PillKind.Warn)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PillField(ssid, { ssid = it.take(32) }, "Network name (or pick one above)")
        OutlinedSecureTextField(pass, label = { Text("Password") }, modifier = Modifier.fillMaxWidth())
        Caption(when (ui.transportKind) {
            Transport.Kind.LAN -> "If it works the feeder restarts on the new network and this app loses it for a moment: find it again on Connect."
            Transport.Kind.BLE -> "If it works the feeder restarts on the new network; reconnect over Bluetooth or Wi-Fi."
            else -> "Demo: any password of 8+ characters works."
        })
        Button(onClick = {
            val flow = vm.provisionWifi(ssid.trim(), pass.text.toString()) ?: return@Button
            scope.launch {
                flow.catch { result = ProvisionState("fail", error = it.message) }.collect { result = it }
                if (result?.state == "ok") pass.clearText()
            }
        }, enabled = ssid.isNotBlank() && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (ssid.isBlank()) "Connect" else "Connect to ${ssid.trim()}")
        }
        when (result?.state) {
            "connecting" -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(2.dp)); Text("The feeder is trying the network (up to 15 s)…")
            }
            "ok" -> Banner("Connected${result?.ip?.let { " ($it)" } ?: ""}. The feeder is restarting on the new network.", kind = PillKind.Ok)
            "fail" -> Banner("Could not connect: ${result?.error ?: "unknown error"}. The feeder kept its old network.", kind = PillKind.Bad)
        }
    }
}

private fun signalBars(rssi: Int) = when { rssi >= -55 -> "▂▄▆█"; rssi >= -67 -> "▂▄▆_"; rssi >= -78 -> "▂▄__"; else -> "▂___" }
private fun signalWord(rssi: Int) = when { rssi >= -55 -> "strong"; rssi >= -67 -> "good"; rssi >= -78 -> "weak"; else -> "very weak" }

// ------------------------------------------------------------------- scale ---

@Composable
private fun ScaleCard(vm: FeederViewModel, ui: UiState, enabled: Boolean) {
    var known by remember { mutableStateOf("") }
    SmartCard(Modifier.fillMaxWidth()) {
        Text("Scale", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Caption("Reads now")
            BigValue("%.1f".format(ui.status?.bowlG ?: 0.0), "g")
        }
        Caption("1. Empty the bowl and press Zero.  2. Put something of known weight in it (a full 600 ml water bottle ≈ 620 g, or weigh it on a kitchen scale), type the weight, press Calibrate.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = vm::tare, enabled = enabled) { Text("Zero") }
            PillField(known, { known = it.filter { c -> c.isDigit() || c == '.' }.take(6) }, "Known weight (g)", Modifier.weight(1f), number = true)
        }
        val g = known.toDoubleOrNull()
        Button(onClick = { g?.let(vm::calibrate) }, enabled = enabled && g != null && g in 10.0..5000.0, modifier = Modifier.fillMaxWidth()) {
            Text("Calibrate")
        }
    }
}

// --------------------------------------------------------------------- PIN ---

@Composable
private fun PinCard(vm: FeederViewModel, ui: UiState, enabled: Boolean) {
    val pin = rememberTextFieldState()
    var confirmRemove by remember { mutableStateOf(false) }
    val pinSet = ui.info?.pinSet == true
    SmartCard(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Local PIN", style = MaterialTheme.typography.titleMedium)
            Pill(if (pinSet) "On" else "Off", kind = if (pinSet) PillKind.Ok else PillKind.Warn)
        }
        Caption(if (pinSet) "Feeding and settings on your Wi-Fi need the PIN. Forgot it? Hold the feeder's button for 10 s."
            else "Without a PIN, anyone on your Wi-Fi can feed or change settings.")
        OutlinedSecureTextField(
            pin, label = { Text(if (pinSet) "New PIN (4–8 digits)" else "PIN (4–8 digits)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth(),
        )
        val v = pin.text.toString()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.setPin(v); pin.clearText() }, enabled = enabled && v.length in 4..8 && v.all(Char::isDigit)) {
                Text(if (pinSet) "Change PIN" else "Set PIN")
            }
            if (pinSet) OutlinedButton(onClick = { confirmRemove = true }, enabled = enabled) { Text("Remove") }
        }
    }
    if (confirmRemove) ConfirmDialog("Remove the PIN?", "Anyone on your Wi-Fi will be able to feed and change settings.", "Remove",
        onConfirm = { confirmRemove = false; vm.setPin("") }, onDismiss = { confirmRemove = false })
}

// ------------------------------------------------------------- maintenance ---

@Composable
private fun MaintenanceCard(vm: FeederViewModel, enabled: Boolean) {
    var ask by remember { mutableStateOf<String?>(null) }
    val p = smartPalette()
    SmartCard(Modifier.fillMaxWidth()) {
        Text("Maintenance", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = vm::syncTime, modifier = Modifier.fillMaxWidth()) { Text("Set the feeder clock from this phone") }
        OutlinedButton(onClick = { ask = "reboot" }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("Restart the feeder") }
        OutlinedButton(
            onClick = { ask = "reset" }, enabled = enabled, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = p.bad),
        ) { Text("Factory reset") }
    }
    when (ask) {
        "reboot" -> ConfirmDialog("Restart the feeder?", "It is back in about 10 seconds. Feeding times are kept.", "Restart",
            onConfirm = { ask = null; vm.reboot() }, onDismiss = { ask = null })
        "reset" -> ConfirmDialog("Factory reset?", "Erases Wi-Fi, schedule, calibration, PIN, cloud pairing and all logs, then starts setup mode. This can't be undone.", "Erase everything",
            onConfirm = { ask = null; vm.factoryReset() }, onDismiss = { ask = null }, danger = true)
    }
}

// ----------------------------------------------------------------- helpers ---

@Composable
/** Single-line pill text field. Fills the width it is given (pass Modifier.weight(1f) inside a Row). */
private fun PillField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, number: Boolean = false) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, shape = PillShape, modifier = modifier.fillMaxWidth(),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
    )
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Caption(sub)
        }
        Switch(checked, onChange)
    }
}

@Composable
private fun ZoneChip(selected: Boolean, label: String, onClick: () -> Unit) {
    val p = smartPalette()
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) }, shape = PillShape,
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = p.mint, selectedLabelColor = p.onMint))
}

@Composable
private fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, danger: Boolean = false) {
    val p = smartPalette()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm, colors = if (danger) ButtonDefaults.textButtonColors(contentColor = p.bad) else ButtonDefaults.textButtonColors()) {
                Text(confirm)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
