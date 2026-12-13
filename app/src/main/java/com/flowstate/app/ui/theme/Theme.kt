package com.flowstate.app.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val FlowBlack = Color(0xFF000000)
/** Signal red, tuned for AA: 5.1:1 as text on #161616, 5.9:1 under black text. */
val FlowRed = Color(0xFFFF3B3B)

/** AMOLED dark scheme: true-black canvas, hairline outlines, a single signal red. Shared with the Glance widgets. */
val FlowDarkScheme = darkColorScheme(
    primary = FlowRed,
    onPrimary = FlowBlack,
    primaryContainer = Color(0xFF3A0B0D),
    onPrimaryContainer = Color(0xFFFFDAD6),
    secondary = Color(0xFFE8E8E8),
    onSecondary = FlowBlack,
    // Selected segments and chips: neutral grey, so red stays the only accent.
    secondaryContainer = Color(0xFF2A2A2A),
    onSecondaryContainer = Color(0xFFF2F2F2),
    tertiary = Color(0xFF4ADE80),
    background = FlowBlack,
    onBackground = Color(0xFFF2F2F2),
    surface = FlowBlack,
    onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF161616),
    onSurfaceVariant = Color(0xFF8C8C8C),
    surfaceContainerLowest = FlowBlack,
    surfaceContainerLow = Color(0xFF080808),
    surfaceContainer = Color(0xFF0E0E0E),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainerHighest = Color(0xFF1E1E1E),
    // Input borders and idle status dots need 3:1 against the surface (4.2:1 here).
    outline = Color(0xFF757575),
    outlineVariant = Color(0xFF1C1C1C),
    error = Color(0xFFFF5449),
)

/**
 * Monospace is the identity motif: small machine-readable labels (section names, states, step counts)
 * echo the dot-matrix voice of the requested Nothing OS direction. Body and titles stay proportional.
 */
val MonoFamily = FontFamily.Monospace

private val FlowTypography = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Medium),
        labelLarge = labelLarge.copy(fontFamily = MonoFamily, letterSpacing = 0.6.sp),
        labelMedium = labelMedium.copy(fontFamily = MonoFamily, letterSpacing = 0.6.sp),
        labelSmall = labelSmall.copy(fontFamily = MonoFamily, letterSpacing = 0.8.sp),
    )
}

@Composable
fun FlowTheme(dynamicColor: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // Material You accents on an AMOLED canvas.
        dynamicDarkColorScheme(context).copy(background = FlowBlack, surface = FlowBlack, surfaceContainerLowest = FlowBlack)
    } else FlowDarkScheme
    MaterialTheme(
        colorScheme = scheme,
        typography = FlowTypography,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
        ),
        content = content,
    )
}
