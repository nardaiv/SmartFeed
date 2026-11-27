package dev.petfeeder.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import dev.petfeeder.app.core.Appetite
import dev.petfeeder.app.core.DaySummary

@Composable
fun HistoryScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    LaunchedEffect(Unit) { vm.loadHistory() }
    val h = ui.history
    Column(modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Last 7 days", style = MaterialTheme.typography.headlineSmall)
        if (h.loading) CircularProgressIndicator()
        if (h.approximate) Text("Some times are approximate (the feeder clock was not synced).", style = MaterialTheme.typography.bodySmall)
        h.appetite?.let {
            Text(if (it == Appetite.LOW) "Eating less than usual today" else "Eating more than usual today",
                color = MaterialTheme.colorScheme.error)
        }
        h.daysUntilEmpty?.let { Text("Hopper empty in about $it days") }
        if (h.days.isNotEmpty()) EatenBars(h.days)
        h.days.reversed().forEach { d ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(d.day)
                Text("fed ${d.dispensedG} g · ate ${d.eatenG} g · ${d.meals} meals")
            }
        }
        if (h.meals.isNotEmpty()) {
            Text("Recent meals", style = MaterialTheme.typography.titleMedium)
            h.meals.forEach { m -> Text("${fmtTime(m.start)}  ${m.eatenG} g in ${m.durationMin} min") }
        }
    }
}

/** Grams eaten per day. Plain Canvas keeps the dependency list short (the plan's Vico is optional). */
@Composable
private fun EatenBars(days: List<DaySummary>) {
    val color = MaterialTheme.colorScheme.primary
    val max = (days.maxOf { it.eatenG }).coerceAtLeast(1.0)
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        val w = size.width / days.size
        days.forEachIndexed { i, d ->
            val bh = (d.eatenG / max * size.height).toFloat()
            drawRect(color, topLeft = Offset(i * w + w * 0.15f, size.height - bh), size = Size(w * 0.7f, bh))
        }
    }
}
