package com.starlens.ar.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val CosmosDeep = Color(0xFF050914)
val CosmosSurface = Color(0xFF0D162C)
val CosmosCardGlass = Color(0xCC0B1328)
val StarCyan = Color(0xFF64D2FF)
val StarBlue = Color(0xFF5E9EFF)
val StarGold = Color(0xFFFFD573)
val NightRedPrimary = Color(0xFFFF5252)
val NightRedSurface = Color(0xCC1C0508)

private val StarDarkColorScheme = darkColorScheme(
    primary = StarCyan,
    secondary = StarGold,
    tertiary = StarBlue,
    background = CosmosDeep,
    surface = CosmosSurface,
    onPrimary = Color(0xFF001F2A),
    onSecondary = Color(0xFF261900),
    onBackground = Color(0xFFEAF1FF),
    onSurface = Color(0xFFEAF1FF)
)

private val NightVisionRedScheme = darkColorScheme(
    primary = NightRedPrimary,
    secondary = Color(0xFFFF8A80),
    tertiary = Color(0xFFD50000),
    background = Color(0xFF090102),
    surface = Color(0xFF160305),
    onPrimary = Color(0xFF2B0000),
    onBackground = Color(0xFFFFB4AB),
    onSurface = Color(0xFFFFB4AB)
)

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
