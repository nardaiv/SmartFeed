// SmartFeed building blocks (plan.md §16 N3): white 8 dp cards with a hairline and no shadow on the gray
// canvas, fully round pills, big bold green numbers. Status colours match the feeder's RGB LED.
package dev.petfeeder.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

val PillShape = RoundedCornerShape(50)

/** Colours outside Material's scheme. Light values from plan.md §16 N3; dark ones are lifted for contrast. */
data class SmartPalette(
    val green: Color,        // bars, icons, decoration (not text on white)
    val greenStrong: Color,  // green text and numbers
    val mint: Color, val onMint: Color,
    val low: Color, val lowBg: Color,        // orange: low food
    val bad: Color, val badBg: Color,        // red: fault, empty
    val info: Color, val infoBg: Color,      // blue: dispensing, info
    val setup: Color,                        // violet: setup mode (purple LED)
    val warnBg: Color, val warnFg: Color,    // offline, stale, battery
)

@Composable
fun smartPalette(): SmartPalette = if (isSystemInDarkTheme()) SmartPalette(
    green = Color(0xFF3FBF4C), greenStrong = Color(0xFF8BE59A), mint = Color(0xFF12351A), onMint = Color(0xFF8BE59A),
    low = Color(0xFFFF8A3D), lowBg = Color(0xFF3D2412), bad = Color(0xFFFF6B81), badBg = Color(0xFF3D1620),
    info = Color(0xFF7FB0FF), infoBg = Color(0xFF14284A), setup = Color(0xFFA794F5),
    warnBg = Color(0xFF3A3410), warnFg = Color(0xFFF3D27A),
) else SmartPalette(
    green = Color(0xFF30A83C), greenStrong = Color(0xFF197E25), mint = Color(0xFFDEFDE4), onMint = Color(0xFF197E25),
    low = Color(0xFFFB6001), lowBg = Color(0xFFFFEBDD), bad = Color(0xFFCE1736), badBg = Color(0xFFFDE8EC),
    info = Color(0xFF034EB1), infoBg = Color(0xFFE3EDFB), setup = Color(0xFF7457DD),
    warnBg = Color(0xFFFAF9CA), warnFg = Color(0xFF9F5C0C),
)

/** White card, 8 dp corners, 1 dp hairline, no shadow. */
@Composable
fun SmartCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(0.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

enum class PillKind { Neutral, Ok, Info, Low, Bad, Setup, Warn }

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, kind: PillKind = PillKind.Neutral) {
    val p = smartPalette()
    val (bg, fg) = when (kind) {
        PillKind.Neutral -> MaterialTheme.colorScheme.outlineVariant to MaterialTheme.colorScheme.onSurfaceVariant
        PillKind.Ok -> p.mint to p.onMint
        PillKind.Info -> p.infoBg to p.info
        PillKind.Low -> p.lowBg to p.low
        PillKind.Bad -> p.badBg to p.bad
        PillKind.Setup -> p.setup to Color.White
        PillKind.Warn -> p.warnBg to p.warnFg
    }
    Surface(color = bg, contentColor = fg, shape = PillShape, modifier = modifier) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
    }
}

/** Banner for warnings and notices: a tinted 8 dp box. */
@Composable
fun Banner(text: String, modifier: Modifier = Modifier, kind: PillKind = PillKind.Warn) {
    val p = smartPalette()
    val (bg, fg) = when (kind) {
        PillKind.Bad -> p.badBg to p.bad
        PillKind.Info -> p.infoBg to p.info
        PillKind.Low -> p.lowBg to p.low
        PillKind.Ok -> p.mint to p.onMint
        else -> p.warnBg to p.warnFg
    }
    Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(8.dp), modifier = modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

/** Small caps-free label above a value. */
@Composable
fun Caption(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Big bold number in green-strong, with a smaller unit. */
@Composable
fun BigValue(value: String, unit: String = "", color: Color = smartPalette().greenStrong) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(value, style = MaterialTheme.typography.headlineLarge, color = color)
        if (unit.isNotEmpty()) Text(
            " $unit", style = MaterialTheme.typography.titleMedium, color = color,
            modifier = Modifier.padding(bottom = 3.dp),
        )
    }
}

/** A labelled number for statistics grids. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, unit: String = "", sub: String? = null) {
    SmartCard(modifier) {
        Caption(label)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = MaterialTheme.typography.headlineSmall, color = smartPalette().greenStrong)
            if (unit.isNotEmpty()) Text(" $unit", style = MaterialTheme.typography.labelLarge, color = smartPalette().greenStrong,
                modifier = Modifier.padding(bottom = 2.dp))
        }
        sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Round portion pill `−  25 g  +` (the mydealz vote pill, without its red/blue meaning). */
@Composable
fun PortionStepper(grams: Int, onChange: (Int) -> Unit, min: Int = 5, max: Int = 60, step: Int = 5) {
    Surface(shape = PillShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), color = MaterialTheme.colorScheme.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onChange((grams - step).coerceAtLeast(min)) }, enabled = grams > min, modifier = Modifier.size(44.dp)) {
                Text("−", style = MaterialTheme.typography.titleLarge)
            }
            Text("$grams g", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 64.dp))
            IconButton(onClick = { onChange((grams + step).coerceAtMost(max)) }, enabled = grams < max, modifier = Modifier.size(44.dp)) {
                Text("+", style = MaterialTheme.typography.titleLarge)
            }
        }
    }
}
