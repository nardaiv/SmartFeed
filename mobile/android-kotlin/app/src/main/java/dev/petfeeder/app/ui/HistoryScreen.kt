// Statistics page (plan.md Phase 7 + §16 N3): everything is computed on the phone from the feeder's raw
// log records (core/Analytics.kt). Charts are plain Canvas to keep the dependency list short.
package dev.petfeeder.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.petfeeder.app.core.Appetite
import dev.petfeeder.app.core.DaySummary
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as JTextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val RANGES = listOf(7, 14, 30)

@Composable
fun HistoryScreen(vm: FeederViewModel, ui: UiState, modifier: Modifier) {
    val h = ui.history
    LaunchedEffect(Unit) { vm.loadHistory(h.rangeDays) }
    val p = smartPalette()
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Statistics", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RANGES.forEach { d ->
                FilterChip(
                    selected = h.rangeDays == d, onClick = { if (!h.loading) vm.loadHistory(d) },
                    label = { Text("$d days") }, shape = PillShape,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = p.mint, selectedLabelColor = p.onMint,
                    ),
                )
            }
        }
        if (h.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.green, trackColor = MaterialTheme.colorScheme.outlineVariant)

        h.appetite?.let {
            if (it == Appetite.LOW) Banner("Eating less than usual today (30 % or more below the recent median).", kind = PillKind.Low)
            else Banner("Eating more than usual today (30 % or more above the recent median).", kind = PillKind.Info)
        }
        if (h.approximate) Banner("Some times are approximate: the feeder's clock wasn't synced when they were logged.")

        val s = h.stats
        if (s == null && !h.loading) {
            SmartCard(Modifier.fillMaxWidth()) {
                Text("No data yet", style = MaterialTheme.typography.titleMedium)
                Caption("The feeder logs the bowl weight every few minutes. Come back after the first meals.")
            }
            return@Column
        }
        if (s != null) {
            // Today so far vs. the average day.
            SmartCard(Modifier.fillMaxWidth()) {
                Caption("Eaten today so far")
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigValue(fmtG(s.todayEatenG), "g")
                    s.todayVsAvgPct?.let { pct ->
                        val kind = when { pct <= -30 -> PillKind.Low; pct >= 30 -> PillKind.Info; else -> PillKind.Ok }
                        Pill((if (pct >= 0) "+" else "−") + "${abs(pct)} % vs average", kind = kind)
                    }
                }
            }
            // 2 × 2 grid of the period's key numbers.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Eaten per day", fmtG(s.avgEatenG), Modifier.weight(1f), "g", "average, full days")
                StatTile("Meals per day", "%.1f".format(s.avgMeals), Modifier.weight(1f), sub = "${h.mealCount} meals in ${s.days} days")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Eaten of what was fed", s.eatenPct?.let { "$it" } ?: "—", Modifier.weight(1f),
                    if (s.eatenPct != null) "%" else "", "${fmtG(s.totalEatenG)} of ${fmtG(s.totalDispensedG)} g")
                StatTile("Food runs out in", h.daysUntilEmpty?.let { "%.0f".format(it) } ?: "—", Modifier.weight(1f),
                    if (h.daysUntilEmpty != null) "days" else "", if (h.daysUntilEmpty != null) "at the current rate" else "not enough data")
            }
        }

        if (h.days.isNotEmpty()) {
            var selected by remember(h.days) { mutableIntStateOf(h.days.lastIndex) }
            SmartCard(Modifier.fillMaxWidth()) {
                Text("Fed vs eaten", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Legend(p.green.copy(alpha = 0.35f), "Fed")
                    Legend(p.green, "Eaten")
                }
                DailyBars(h.days, selected) { selected = it }
                h.days.getOrNull(selected)?.let { d ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(longDay(d.day), style = MaterialTheme.typography.titleSmall)
                        Pill("${d.meals} meals")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Detail("Fed", "${fmtG(d.dispensedG)} g")
                        Detail("Eaten", "${fmtG(d.eatenG)} g")
                        Detail("Left in bowl", "${fmtG(d.leftoverG)} g")
                    }
                }
                Caption("Tap a day for details.")
            }
        }

        if (h.mealCount > 0) {
            SmartCard(Modifier.fillMaxWidth()) {
                Text("When it eats", style = MaterialTheme.typography.titleMedium)
                val peak = h.mealHours.indices.maxBy { h.mealHours[it] }
                Caption("Most meals start around %02d:00. Handy for choosing feeding times.".format(peak))
                HourBars(h.mealHours)
            }
        }

        if (h.meals.isNotEmpty()) {
            SmartCard(Modifier.fillMaxWidth()) {
                Text("Recent meals", style = MaterialTheme.typography.titleMedium)
                h.meals.take(10).forEachIndexed { i, m ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill(fmtTime(m.start))
                        Text("${fmtG(m.eatenG)} g", style = MaterialTheme.typography.titleSmall, color = p.greenStrong, modifier = Modifier.weight(1f))
                        Caption("in ${m.durationMin.roundToInt().coerceAtLeast(1)} min")
                    }
                }
            }
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(color = color, shape = CircleShape, modifier = Modifier.size(10.dp)) {}
        Caption(label)
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Column {
        Caption(label)
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}

/** Grouped bars per day (fed, eaten), dashed gridlines, day labels; tap selects a day. */
@Composable
private fun DailyBars(days: List<DaySummary>, selected: Int, onSelect: (Int) -> Unit) {
    val p = smartPalette()
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val selColor = p.mint
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 10.sp, color = labelColor)
    val max = days.maxOf { maxOf(it.dispensedG, it.eatenG) }.coerceAtLeast(1.0)
    val top = niceCeil(max)
    val every = when { days.size <= 10 -> 1; days.size <= 16 -> 2; else -> 5 }
    Box(Modifier.fillMaxWidth().height(180.dp).pointerInput(days) {
        detectTapGestures { o -> onSelect((o.x / (size.width / days.size.toFloat())).toInt().coerceIn(0, days.lastIndex)) }
    }) {
        Canvas(Modifier.fillMaxWidth().height(180.dp)) {
            val labelH = 16.dp.toPx()
            val chartH = size.height - labelH
            val slot = size.width / days.size
            // gridlines at 0, ½ and the top, with gram labels
            for (f in listOf(0.0, 0.5, 1.0)) {
                val y = chartH - (f * chartH).toFloat()
                drawLine(grid, Offset(0f, y), Offset(size.width, y), 1f,
                    pathEffect = if (f == 0.0) null else PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                if (f > 0) drawText(measurer, "${(top * f).roundToInt()} g", Offset(2f, y + 2f), labelStyle)
            }
            days.forEachIndexed { i, d ->
                val x0 = i * slot
                if (i == selected) drawRoundRect(selColor, Offset(x0 + slot * 0.05f, 0f), Size(slot * 0.9f, chartH), CornerRadius(8f, 8f))
                val bw = slot * 0.3f
                val fedH = (d.dispensedG / top * chartH).toFloat()
                val ateH = (d.eatenG / top * chartH).toFloat()
                drawRoundRect(p.green.copy(alpha = 0.35f), Offset(x0 + slot * 0.18f, chartH - fedH), Size(bw, fedH), CornerRadius(4f, 4f))
                drawRoundRect(p.green, Offset(x0 + slot * 0.52f, chartH - ateH), Size(bw, ateH), CornerRadius(4f, 4f))
                if (i % every == 0 || i == days.lastIndex) {
                    val text = shortDay(d.day, days.size)
                    val m = measurer.measure(text, labelStyle)
                    drawText(m, topLeft = Offset(x0 + (slot - m.size.width) / 2, chartH + 3f))
                }
            }
        }
    }
}

/** 24 hourly bars of meal starts, labelled every 6 hours. */
@Composable
private fun HourBars(hours: List<Int>) {
    val p = smartPalette()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 10.sp, color = labelColor)
    val max = (hours.maxOrNull() ?: 0).coerceAtLeast(1)
    Canvas(Modifier.fillMaxWidth().height(110.dp)) {
        val labelH = 16.dp.toPx()
        val chartH = size.height - labelH
        val slot = size.width / 24
        hours.forEachIndexed { h, n ->
            val bh = (n.toFloat() / max * chartH).coerceAtLeast(if (n > 0) 3f else 1f)
            drawRoundRect(if (n > 0) p.green else labelColor.copy(alpha = 0.25f),
                Offset(h * slot + slot * 0.15f, chartH - bh), Size(slot * 0.7f, bh), CornerRadius(3f, 3f))
            if (h % 6 == 0) drawText(measurer, "%02d".format(h), Offset(h * slot, chartH + 3f), style)
        }
    }
}

private fun fmtG(g: Double): String = if (g >= 100 || g == g.roundToInt().toDouble()) "%.0f".format(g) else "%.1f".format(g)

/** Rounds up to 1, 2 or 5 × 10ⁿ so gridline labels are tidy. */
private fun niceCeil(x: Double): Double {
    var m = 1.0
    while (m * 10 < x) m *= 10
    return listOf(1.0, 2.0, 5.0, 10.0).map { it * m }.first { it >= x }
}

private fun shortDay(iso: String, n: Int): String = runCatching {
    val d = LocalDate.parse(iso)
    if (n <= 7) d.dayOfWeek.getDisplayName(JTextStyle.SHORT, Locale.getDefault()) else d.dayOfMonth.toString()
}.getOrDefault(iso.takeLast(2))

private val longFmt = DateTimeFormatter.ofPattern("EEEE d MMM")
private fun longDay(iso: String): String = runCatching { LocalDate.parse(iso).format(longFmt) }.getOrDefault(iso)
