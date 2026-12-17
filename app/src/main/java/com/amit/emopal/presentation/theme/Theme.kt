package com.amit.emopal.presentation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.amit.emopal.R

private val ColorScheme = darkColorScheme(
    primary = Glow,
    onPrimary = OnGlow,
    primaryContainer = SageContainer,
    onPrimaryContainer = OnSageContainer,
    secondary = Sage,
    onSecondary = OnGlow,
    secondaryContainer = SageContainer,
    onSecondaryContainer = OnSageContainer,
    tertiary = Amber,
    background = Shell,
    onBackground = Ink,
    surface = Surface,
    onSurface = Ink,
    surfaceVariant = SurfaceLow,
    onSurfaceVariant = InkMuted,
    surfaceContainerLowest = Shell,
    surfaceContainerLow = SurfaceLow,
    surfaceContainer = SurfaceMid,
    surfaceContainerHigh = SurfaceHigh,
    surfaceContainerHighest = SurfaceHighest,
    outline = Outline,
    outlineVariant = OutlineVariant,
    error = ErrorSoft
)

// Static instances of the Stitch fonts, bundled in res/font (no network on the day), one file per
// weight. Cut from the Google Fonts variable files with fontTools' instancer: variation settings
// on a variable resource font weren't applied on the phone, so every weight rendered as 400.
private fun instance(res: Int, weight: FontWeight) = Font(res, weight)

private val Display = FontFamily(
    instance(R.font.wix_madefor_display_semibold, FontWeight.SemiBold),
    instance(R.font.wix_madefor_display_bold, FontWeight.Bold)
)
private val Body = FontFamily(
    instance(R.font.instrument_sans_regular, FontWeight.Normal),
    instance(R.font.instrument_sans_medium, FontWeight.Medium),
    instance(R.font.instrument_sans_semibold, FontWeight.SemiBold),
    instance(R.font.instrument_sans_bold, FontWeight.Bold)
)
val Mono = FontFamily(
    instance(R.font.source_code_pro_medium, FontWeight.Medium),
    instance(R.font.source_code_pro_semibold, FontWeight.SemiBold)
)

/** The Stitch type scale on Material 3's roles. */
private val EmoTypography = Typography(
    // The "EMO" wordmark on the home screen.
    displayMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 34.sp, letterSpacing = 6.sp),
    displaySmall = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp),
    headlineLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 35.sp),
    headlineMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp),
    headlineSmall = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 29.sp),
    titleLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp),
    labelMedium = TextStyle(fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 13.sp, letterSpacing = 0.06.em)
)

private val EmoShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun EmoPalTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    // The device look is dark by design; a light variant would fight the glow, so there isn't one.
    MaterialTheme(colorScheme = ColorScheme, typography = EmoTypography, shapes = EmoShapes, content = content)
}
