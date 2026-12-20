package com.starlens.ar.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private fun skyPalette(red: Boolean) = darkColorScheme(
    primary = if (red) Color(0xFFFF796F) else Color(0xFF86E1F4),
    onPrimary = if (red) Color(0xFF300303) else Color(0xFF002632),
    primaryContainer = if (red) Color(0xFF521717) else Color(0xFF123E50),
    onPrimaryContainer = if (red) Color(0xFFFF9E93) else Color(0xFFC1F3FF),
    secondary = if (red) Color(0xFFFF9686) else Color(0xFFEFC78B),
    onSecondary = if (red) Color(0xFF310707) else Color(0xFF372508),
    secondaryContainer = if (red) Color(0xFF481214) else Color(0xFF20374C),
    onSecondaryContainer = if (red) Color(0xFFFFAB99) else Color(0xFFD5ECFF),
    tertiary = if (red) Color(0xFFE25151) else Color(0xFF9ABEFF),
    background = if (red) Color(0xFF080102) else Color(0xFF060C16),
    onBackground = if (red) Color(0xFFFFA192) else Color(0xFFE5F1FC),
    surface = if (red) Color(0xFF150405) else Color(0xFF0C1523),
    surfaceContainerLowest = if (red) Color(0xFF090101) else Color(0xFF060D18),
    surfaceContainerLow = if (red) Color(0xFF180405) else Color(0xFF0E1928),
    surfaceContainer = if (red) Color(0xFF220808) else Color(0xFF121F31),
    surfaceContainerHigh = if (red) Color(0xFF310D0D) else Color(0xFF19293D),
    surfaceContainerHighest = if (red) Color(0xFF401112) else Color(0xFF22344A),
    surfaceVariant = if (red) Color(0xFF360F10) else Color(0xFF22344A),
    onSurface = if (red) Color(0xFFFFA192) else Color(0xFFEAF4FF),
    onSurfaceVariant = if (red) Color(0xFFDC7970) else Color(0xFFAABCD1),
    outline = if (red) Color(0xFFB85D54) else Color(0xFF748AA1),
    outlineVariant = if (red) Color(0xFF58201E) else Color(0xFF2A3C52),
    inverseSurface = if (red) Color(0xFF441111) else Color(0xFF25384B),
    inverseOnSurface = if (red) Color(0xFFFFA192) else Color(0xFFE5F1FC),
    inversePrimary = if (red) Color(0xFFFF796F) else Color(0xFF86E1F4),
    error = if (red) Color(0xFFFF8077) else Color(0xFFFFA99F),
    errorContainer = Color(0xFF411519),
    onErrorContainer = Color(0xFFFFACA1)
)

private val StarDarkColorScheme = skyPalette(false)
private val NightVisionRedScheme = skyPalette(true)

@Composable
fun StarLensTheme(
    nightRedMode: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (nightRedMode) NightVisionRedScheme else StarDarkColorScheme,
        content = content
    )
}
