package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val hm = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
fun fmtTime(ts: Long): String = hm.format(Instant.ofEpochSecond(ts))

@Composable
fun DashboardScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    val s = ui.status
    var grams by remember { mutableFloatStateOf(20f) }
    Column(
        modifier.padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(ui.config?.name?.ifBlank { null } ?: ui.info?.deviceId ?: "Feeder", style = MaterialTheme.typography.headlineSmall)
        Text(
            "via ${ui.transportKind?.name?.lowercase()} · ${s?.mode ?: ui.info?.mode} mode" +
                if (s?.timeSynced == false) " · clock not synced" else "",
            style = MaterialTheme.typography.bodySmall,
        )
        if (ui.release != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Update available: ${ui.release.version} (you have ${ui.info?.fw})")
                    Button(onClick = vm::startWifiUpdate) { Text("Update over Wi-Fi") }
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Bowl", style = MaterialTheme.typography.labelLarge)
                Text("%.1f g".format(s?.bowlG ?: 0.0), style = MaterialTheme.typography.displaySmall)
                Text("Hopper ${s?.hopperPct ?: 0} %", style = MaterialTheme.typography.labelLarge)
                LinearProgressIndicator(progress = { (s?.hopperPct ?: 0) / 100f }, modifier = Modifier.fillMaxWidth())
                s?.nextFeed?.let { Text("Next feed ${fmtTime(it.ts)} · ${it.grams.toInt()} g") }
                Text("Feeder: ${s?.feeder ?: "—"}" + (s?.vbatMv?.takeIf { it > 0 }?.let { " · battery %.2f V".format(it / 1000.0) } ?: ""))
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Feed now: ${grams.toInt()} g", style = MaterialTheme.typography.labelLarge)
                @Suppress("DEPRECATION")  // the simple value/onValueChange form is enough here
                Slider(value = grams, onValueChange = { grams = it }, valueRange = 5f..60f, steps = 10)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.feed(grams.toDouble()) }, enabled = s?.feeder in listOf(null, "idle")) { Text("Feed") }
                    OutlinedButton(onClick = vm::tare) { Text("Zero scale") }
                    OutlinedButton(onClick = vm::buzz) { Text("Beep") }
                }
            }
        }
        if (ui.events.isNotEmpty()) {
            Text("Recent events", style = MaterialTheme.typography.titleMedium)
            ui.events.take(10).forEach { e -> Text("${fmtTime(e.ts)}  ${e.type.replace('_', ' ')}  ${e.source}") }
        }
    }
}
