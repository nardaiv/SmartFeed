package dev.petfeeder.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import android.os.Build
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.petfeeder.app.R

class MainActivity : ComponentActivity() {
    private val vm: FeederViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { PetFeederTheme { PetFeederRoot(vm) } }
    }
}

private val Mulish = FontFamily(Font(R.font.mulish_medium, FontWeight.Medium), Font(R.font.mulish_bold, FontWeight.Bold))

/** SmartFeed palette (plan.md §16 N3). #30a83c is for decoration; filled buttons and green text use #197e25 (5.2:1 with white). */
private val LightColors = lightColorScheme(
    primary = Color(0xFF197E25), onPrimary = Color.White,
    primaryContainer = Color(0xFFDEFDE4), onPrimaryContainer = Color(0xFF197E25),
    secondary = Color(0xFF6B6D70), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDEFDE4), onSecondaryContainer = Color(0xFF197E25),
    tertiary = Color(0xFF034EB1), onTertiary = Color.White,
    error = Color(0xFFCE1736), onError = Color.White,
    errorContainer = Color(0xFFFDE8EC), onErrorContainer = Color(0xFFCE1736),
    background = Color(0xFFF3F5F7), onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black, onSurfaceVariant = Color(0xFF6B6D70),
    surfaceVariant = Color(0xFFF3F5F7),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
    outline = Color(0xFFA7A9AC), outlineVariant = Color(0xFFDFE1E4),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF3FBF4C), onPrimary = Color(0xFF05260A),
    primaryContainer = Color(0xFF12351A), onPrimaryContainer = Color(0xFF8BE59A),
    secondaryContainer = Color(0xFF12351A), onSecondaryContainer = Color(0xFF8BE59A),
    tertiary = Color(0xFF7FB0FF),
    error = Color(0xFFFF6B81), errorContainer = Color(0xFF3D1620), onErrorContainer = Color(0xFFFF6B81),
    background = Color(0xFF0F1113), surface = Color(0xFF1B1D20), onSurface = Color(0xFFF1F2F3),
    onSurfaceVariant = Color(0xFFA7A9AC),
    surfaceContainerLowest = Color(0xFF1B1D20), surfaceContainerLow = Color(0xFF1B1D20), surfaceContainer = Color(0xFF1B1D20),
    surfaceContainerHigh = Color(0xFF1B1D20), surfaceContainerHighest = Color(0xFF1B1D20),
    outline = Color(0xFF6B6D70), outlineVariant = Color(0xFF33363A),
)

private val SmartShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(8.dp), extraLarge = RoundedCornerShape(16.dp),
)

/** Mulish 500 for body text, 700 for headings, labels and buttons; sizes from the plan (24/20 headings, 16 body, 14 labels, 12 captions). */
private fun smartTypography(): Typography {
    val base = Typography()
    fun TextStyle.mulish(weight: FontWeight, size: Int? = null) =
        copy(fontFamily = Mulish, fontWeight = weight, fontSize = size?.sp ?: fontSize)
    return Typography(
        displayLarge = base.displayLarge.mulish(FontWeight.Bold), displayMedium = base.displayMedium.mulish(FontWeight.Bold),
        displaySmall = base.displaySmall.mulish(FontWeight.Bold),
        headlineLarge = base.headlineLarge.mulish(FontWeight.Bold, 24), headlineMedium = base.headlineMedium.mulish(FontWeight.Bold, 24),
        headlineSmall = base.headlineSmall.mulish(FontWeight.Bold, 20),
        titleLarge = base.titleLarge.mulish(FontWeight.Bold, 20), titleMedium = base.titleMedium.mulish(FontWeight.Bold, 16),
        titleSmall = base.titleSmall.mulish(FontWeight.Bold, 14),
        bodyLarge = base.bodyLarge.mulish(FontWeight.Medium, 16), bodyMedium = base.bodyMedium.mulish(FontWeight.Medium, 14),
        bodySmall = base.bodySmall.mulish(FontWeight.Medium, 12),
        labelLarge = base.labelLarge.mulish(FontWeight.Bold, 14), labelMedium = base.labelMedium.mulish(FontWeight.Bold, 12),
        labelSmall = base.labelSmall.mulish(FontWeight.Bold, 11),
    )
}

/** Dynamic (wallpaper) colour is off so the app matches the website; flip [dynamic] to bring it back. */
@Composable
fun PetFeederTheme(dynamic: Boolean = false, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        dynamic && Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = scheme, typography = remember { smartTypography() }, shapes = SmartShapes, content = content)
}
