package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.transport.Transport
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val hm = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
fun fmtTime(ts: Long): String = hm.format(Instant.ofEpochSecond(ts))

@Composable
fun DashboardScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    val s = ui.status
    val p = smartPalette()
    var grams by rememberSaveable { mutableIntStateOf(20) }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header: name, then pills for the link and the mode (purple = setup, like the LED).
        Text(ui.config?.name?.ifBlank { null } ?: ui.info?.deviceId ?: "Feeder", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(ui.transportKind?.name ?: "—")
            val mode = s?.mode ?: ui.info?.mode ?: "?"
            Pill(mode.uppercase(), kind = when (mode) { "setup" -> PillKind.Setup; "eco" -> PillKind.Info; "safe" -> PillKind.Bad; else -> PillKind.Ok })
            if (s?.timeSynced == false) Pill("clock not synced", kind = PillKind.Warn)
        }

        val ota = ui.ota
        // Keep the phone awake while it streams firmware (Android may pause BLE for a sleeping app).
        val view = LocalView.current
        DisposableEffect(ota?.running == true) {
            view.keepScreenOn = ota?.running == true
            onDispose { view.keepScreenOn = false }
        }
        if (ota != null) {
            SmartCard(Modifier.fillMaxWidth()) {
                Text(when (ota.phase) {
                    "download" -> "Downloading and checking the firmware…"
                    "send-www" -> "Sending the web page over Bluetooth: ${ota.pct} %"
                    "send" -> "Sending firmware over Bluetooth: ${ota.pct} %  (keep the app open)"
                    "done" -> "Sent. The feeder verifies it and restarts; it keeps the old firmware if anything is wrong."
                    else -> "Update failed: ${ota.error}. The feeder keeps its current firmware; try again to resume."
                })
                if (ota.phase.startsWith("send")) LinearProgressIndicator(
                    progress = { ota.pct / 100f }, color = p.green, trackColor = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!ota.running) TextButton(onClick = vm::dismissOta) { Text("OK") }
            }
        } else if (ui.release != null) {
            SmartCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("NEW", kind = PillKind.Info)
                    Text("Update ${ui.release.version} (you have ${ui.info?.fw})", style = MaterialTheme.typography.titleSmall)
                }
                if (ui.transportKind == Transport.Kind.BLE) OutlinedButton(onClick = vm::startBleUpdate) { Text("Update over Bluetooth") }
                else OutlinedButton(onClick = vm::startWifiUpdate) { Text("Update over Wi-Fi") }
            }
        }

        // Bowl and hopper side by side: the two numbers that matter most.
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
            SmartCard(Modifier.weight(1f).fillMaxHeight()) {
                Caption("In the bowl")
                BigValue("%.1f".format(s?.bowlG ?: 0.0), "g")
                when (s?.feeder) {
                    null -> Pill("—")
                    "idle" -> Pill("Ready", kind = PillKind.Ok)
                    "fault" -> Pill("Fault", kind = PillKind.Bad)
                    else -> Pill(s.feeder.replaceFirstChar { it.uppercase() }, kind = PillKind.Info)
                }
            }
            val pct = s?.hopperPct ?: 0
            val lowPct = ui.config?.hopper?.lowPct ?: 15
            val level = when { s == null -> p.green; pct <= lowPct / 2 -> p.bad; pct <= lowPct -> p.low; else -> p.green }
            SmartCard(Modifier.weight(1f).fillMaxHeight()) {
                Caption("Food left")
                BigValue("$pct", "%", color = if (level == p.green) p.greenStrong else level)
                LinearProgressIndicator(
                    progress = { pct / 100f }, color = level, trackColor = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
                if (s != null && pct <= lowPct) Pill(if (pct <= lowPct / 2) "Refill now" else "Low", kind = if (pct <= lowPct / 2) PillKind.Bad else PillKind.Low)
            }
        }

        // Next feed + battery
        SmartCard(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Caption("Next feed")
                    Text(s?.nextFeed?.let { "${fmtTime(it.ts)}  ·  ${it.grams.toInt()} g" } ?: "No feed scheduled",
                        style = MaterialTheme.typography.titleMedium)
                }
                s?.vbatMv?.takeIf { it > 0 }?.let { mv ->
                    Pill("Battery %.2f V".format(mv / 1000.0), kind = if (mv < 3500) PillKind.Warn else PillKind.Neutral)
                }
            }
        }

        // Feed now: portion pill + one strong green button; secondary actions outlined.
        SmartCard(Modifier.fillMaxWidth()) {
            Text("Feed now", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                PortionStepper(grams, { grams = it })
                Button(onClick = { vm.feed(grams.toDouble()) }, enabled = s?.feeder in listOf(null, "idle")) { Text("Feed $grams g") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::tare) { Text("Zero scale") }
                OutlinedButton(onClick = vm::buzz) { Text("Beep") }
            }
        }

        if (ui.events.isNotEmpty()) {
            SmartCard(Modifier.fillMaxWidth()) {
                Text("Recent activity", style = MaterialTheme.typography.titleMedium)
                ui.events.take(10).forEachIndexed { i, e ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill(fmtTime(e.ts))
                        Text(eventText(e), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        eventKind(e.type)?.let { Pill(it.first, kind = it.second) }
                    }
                }
            }
        }
    }
}

private fun eventText(e: FeederEvent): String {
    val g = e.data["dispensed_g"]?.jsonPrimitive?.doubleOrNull ?: e.data["target_g"]?.jsonPrimitive?.doubleOrNull
    val what = e.type.replace('_', ' ').replaceFirstChar { it.uppercase() }
    return what + (g?.let { " · %.0f g".format(it) } ?: "") + (e.source.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
}

/** Event badges reuse the LED colours: red fault, orange low food, blue info. */
private fun eventKind(type: String): Pair<String, PillKind>? = when (type) {
    "feed_fault", "feed_missed" -> "fault" to PillKind.Bad
    "low_food" -> "low" to PillKind.Low
    "battery_low" -> "battery" to PillKind.Warn
    "feed_done" -> "fed" to PillKind.Ok
    "ota_failed" -> "update" to PillKind.Bad
    else -> null
}
