package dev.petfeeder.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.R
import dev.petfeeder.app.model.ScheduleSlot

private val timeRe = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")

@Composable
fun ScheduleScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    val slots = remember(ui.config) { mutableStateListOf<ScheduleSlot>().apply { addAll(ui.config?.schedule.orEmpty()) } }
    val valid = slots.all { timeRe.matches(it.time) && it.grams in 1.0..200.0 }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Feeding schedule", style = MaterialTheme.typography.headlineSmall)
        Text("Runs on the feeder's own clock, even with Wi-Fi and Bluetooth off (ECO).", style = MaterialTheme.typography.bodySmall)
        if (slots.isEmpty()) SmartCard(Modifier.fillMaxWidth()) { Caption("No feeding times yet. Add one below.") }
        slots.forEachIndexed { i, s ->
          SmartCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(s.time, { slots[i] = s.copy(time = it) }, label = { Text("Time") }, singleLine = true,
                    isError = !timeRe.matches(s.time), modifier = Modifier.weight(1.1f))
                OutlinedTextField(if (s.grams == 0.0) "" else s.grams.toInt().toString(),
                    { slots[i] = s.copy(grams = it.toDoubleOrNull() ?: 0.0) }, label = { Text("Grams") }, singleLine = true,
                    modifier = Modifier.weight(1f))
                Switch(s.enabled, { slots[i] = s.copy(enabled = it) })
                IconButton(onClick = { slots.removeAt(i) }) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = "Remove this feeding time",
                        tint = smartPalette().bad)
                }
            }
          }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                slots += ScheduleSlot((slots.maxOfOrNull { it.id } ?: 0) + 1, "12:00", 30.0)
            }, enabled = slots.size < 8) { Text("Add") }
            Button(onClick = { vm.saveSchedule(slots.sortedBy { it.time }) }, enabled = valid) { Text("Save") }
        }
    }
}
