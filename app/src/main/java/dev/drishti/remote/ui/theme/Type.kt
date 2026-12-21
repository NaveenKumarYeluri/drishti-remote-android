package dev.drishti.remote.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Default = Typography()

val DrishtiTypography = Typography(
    headlineMedium = Default.headlineMedium.copy(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.25).sp,
    ),
    titleLarge = Default.titleLarge.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = Default.titleMedium.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    labelLarge = Default.labelLarge.copy(
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = Default.bodyLarge.copy(
        lineHeight = 24.sp,
    ),
    bodyMedium = Default.bodyMedium.copy(
        lineHeight = 20.sp,
    ),
)
