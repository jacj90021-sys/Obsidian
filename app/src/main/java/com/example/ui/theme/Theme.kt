package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val ObsidianDarkColorScheme =
  darkColorScheme(
    primary = BrowserColors.AccentPrimary,
    onPrimary = BrowserColors.BackgroundPrimary,
    primaryContainer = BrowserColors.AccentContainer,
    onPrimaryContainer = BrowserColors.TextPrimary,
    secondary = BrowserColors.TextSecondary,
    onSecondary = BrowserColors.BackgroundPrimary,
    secondaryContainer = BrowserColors.SurfaceElevated,
    onSecondaryContainer = BrowserColors.TextPrimary,
    tertiary = BrowserColors.FlameAccent,
    onTertiary = BrowserColors.BackgroundPrimary,
    tertiaryContainer = BrowserColors.FlameContainer,
    onTertiaryContainer = BrowserColors.TextPrimary,
    background = BrowserColors.BackgroundPrimary,
    onBackground = BrowserColors.TextPrimary,
    surface = BrowserColors.SurfacePrimary,
    onSurface = BrowserColors.TextPrimary,
    surfaceVariant = BrowserColors.SurfaceElevated,
    onSurfaceVariant = BrowserColors.TextSecondary,
    outline = BrowserColors.BorderSubtle,
    outlineVariant = BrowserColors.BorderSubtle,
    error = BrowserColors.DangerRed,
    onError = BrowserColors.TextPrimary,
  )

@Composable
fun ObsidianBrowserTheme(content: @Composable () -> Unit) {
  MaterialTheme(
    colorScheme = ObsidianDarkColorScheme,
    typography = Typography,
    content = content,
  )
}
