package com.jarvis.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun JarvisTheme(useDarkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val colors = if (useDarkTheme) darkColorScheme(
        primary = Color(0xFF72DCE5), onPrimary = Color(0xFF00363B),
        primaryContainer = Color(0xFF17454A), onPrimaryContainer = Color(0xFFC6F6F8),
        // Techish orange accent for emphasis (progress, highlights).
        tertiary = Color(0xFFFFB77C), onTertiary = Color(0xFF4A2800),
        tertiaryContainer = Color(0xFF6A3B00), onTertiaryContainer = Color(0xFFFFDCC0),
        // Subtle purple for secondary chips.
        secondary = Color(0xFFC7BFFF), onSecondary = Color(0xFF2E2255),
        secondaryContainer = Color(0xFF352E52), onSecondaryContainer = Color(0xFFE5DEFF),
        background = Color(0xFF101416), surface = Color(0xFF101416),
        surfaceVariant = Color(0xFF252C30), onSurfaceVariant = Color(0xFFBDC8CD),
    ) else lightColorScheme(
        primary = Color(0xFF006871), onPrimary = Color.White,
        primaryContainer = Color(0xFFC6F1F4), onPrimaryContainer = Color(0xFF002F34),
        tertiary = Color(0xFF8B5000), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFFDCC0), onTertiaryContainer = Color(0xFF2C1600),
        secondary = Color(0xFF5A4E97), onSecondary = Color.White,
        secondaryContainer = Color(0xFFE5DEFF), onSecondaryContainer = Color(0xFF160E3B),
        background = Color(0xFFF6F8F8), surface = Color(0xFFF6F8F8),
        surfaceVariant = Color(0xFFE2E8EA), onSurfaceVariant = Color(0xFF40494D),
    )
    MaterialTheme(colorScheme = colors, content = content)
}
