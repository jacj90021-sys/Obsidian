package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

import androidx.compose.ui.graphics.Color

private val ObsidianLightColorScheme =
  lightColorScheme(
    primary = LightBrowserColorPalette.accentPrimary,
    onPrimary = LightBrowserColorPalette.backgroundPrimary,
    primaryContainer = LightBrowserColorPalette.accentContainer,
    onPrimaryContainer = LightBrowserColorPalette.textPrimary,
    secondary = LightBrowserColorPalette.textSecondary,
    onSecondary = LightBrowserColorPalette.backgroundPrimary,
    secondaryContainer = LightBrowserColorPalette.surfaceElevated,
    onSecondaryContainer = LightBrowserColorPalette.textPrimary,
    tertiary = LightBrowserColorPalette.flameAccent,
    onTertiary = LightBrowserColorPalette.backgroundPrimary,
    tertiaryContainer = LightBrowserColorPalette.flameContainer,
    onTertiaryContainer = LightBrowserColorPalette.textPrimary,
    background = LightBrowserColorPalette.backgroundPrimary,
    onBackground = LightBrowserColorPalette.textPrimary,
    surface = LightBrowserColorPalette.surfacePrimary,
    onSurface = LightBrowserColorPalette.textPrimary,
    surfaceVariant = LightBrowserColorPalette.surfaceElevated,
    onSurfaceVariant = LightBrowserColorPalette.textSecondary,
    surfaceTint = Color.Transparent,
    outline = LightBrowserColorPalette.borderSubtle,
    outlineVariant = LightBrowserColorPalette.borderSubtle,
    error = LightBrowserColorPalette.dangerRed,
    onError = LightBrowserColorPalette.backgroundPrimary,
  )

private val ObsidianDarkColorScheme =
  darkColorScheme(
    primary = DarkBrowserColorPalette.accentPrimary,
    onPrimary = DarkBrowserColorPalette.backgroundPrimary,
    primaryContainer = DarkBrowserColorPalette.accentContainer,
    onPrimaryContainer = DarkBrowserColorPalette.textPrimary,
    secondary = DarkBrowserColorPalette.textSecondary,
    onSecondary = DarkBrowserColorPalette.backgroundPrimary,
    secondaryContainer = DarkBrowserColorPalette.surfaceElevated,
    onSecondaryContainer = DarkBrowserColorPalette.textPrimary,
    tertiary = DarkBrowserColorPalette.flameAccent,
    onTertiary = DarkBrowserColorPalette.backgroundPrimary,
    tertiaryContainer = DarkBrowserColorPalette.flameContainer,
    onTertiaryContainer = DarkBrowserColorPalette.textPrimary,
    background = DarkBrowserColorPalette.backgroundPrimary,
    onBackground = DarkBrowserColorPalette.textPrimary,
    surface = DarkBrowserColorPalette.surfacePrimary,
    onSurface = DarkBrowserColorPalette.textPrimary,
    surfaceVariant = DarkBrowserColorPalette.surfaceElevated,
    onSurfaceVariant = DarkBrowserColorPalette.textSecondary,
    surfaceTint = Color.Transparent,
    outline = DarkBrowserColorPalette.borderSubtle,
    outlineVariant = DarkBrowserColorPalette.borderSubtle,
    error = DarkBrowserColorPalette.dangerRed,
    onError = DarkBrowserColorPalette.textPrimary,
  )

@Composable
fun ObsidianBrowserTheme(
  darkTheme: Boolean = false,
  content: @Composable () -> Unit,
) {
  val palette = if (darkTheme) DarkBrowserColorPalette else LightBrowserColorPalette
  val colorScheme = if (darkTheme) ObsidianDarkColorScheme else ObsidianLightColorScheme
  CompositionLocalProvider(LocalBrowserColors provides palette) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = Typography,
      content = content,
    )
  }
}
