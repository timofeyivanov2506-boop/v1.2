package com.klipper.app.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Typography

private val Scheme = darkColorScheme(
    primary = Color(0xFFB39DFF),
    onPrimary = Color(0xFF1B0B4D),
    primaryContainer = Color(0xFF3A2D78),
    onPrimaryContainer = Color(0xFFE6DEFF),
    secondary = Color(0xFF6FE3C1),
    onSecondary = Color(0xFF00382B),
    background = Color(0xFF0E0E13),
    surface = Color(0xFF17171F),
    surfaceVariant = Color(0xFF23232F),
    onSurfaceVariant = Color(0xFFB8B8C8),
    onBackground = Color(0xFFECECF4),
    onSurface = Color(0xFFECECF4),
    error = Color(0xFFFF8A8A)
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(30.dp),
    extraLarge = RoundedCornerShape(38.dp)
)

internal val HeroShape = RoundedCornerShape(topStart = 38.dp, topEnd = 18.dp, bottomEnd = 38.dp, bottomStart = 28.dp)
internal val ClipShape = RoundedCornerShape(topStart = 32.dp, topEnd = 20.dp, bottomEnd = 32.dp, bottomStart = 20.dp)
internal val ControlShape = RoundedCornerShape(percent = 50)

private val BaseTypography = Typography()
private val AppTypography = BaseTypography.copy(
    displaySmall = BaseTypography.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.9f).sp),
    headlineSmall = BaseTypography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = BaseTypography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF5A43A8), primaryContainer = Color(0xFFE8DDFF),
    onPrimaryContainer = Color(0xFF221052), secondary = Color(0xFF426353),
    tertiary = Color(0xFF34666A), tertiaryContainer = Color(0xFFBCECF1),
    surface = Color(0xFFFDF8FF), background = Color(0xFFFDF8FF)
)

@Composable
fun KlipperTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        dark -> Scheme
        else -> LightScheme
    }
    MaterialTheme(colorScheme = scheme, shapes = AppShapes, typography = AppTypography, content = content)
}
