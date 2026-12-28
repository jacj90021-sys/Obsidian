package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class BrowserColorPalette(
  val isDark: Boolean,
  val backgroundPrimary: Color,
  val surfacePrimary: Color,
  val surfaceElevated: Color,
  val surfaceHover: Color,
  val borderSubtle: Color,
  val borderFocused: Color,
  val textPrimary: Color,
  val textSecondary: Color,
  val textMuted: Color,
  val iconActive: Color,
  val iconSecondary: Color,
  val iconDisabled: Color,
  val accentPrimary: Color,
  val accentContainer: Color,
  val incognitoAccent: Color,
  val incognitoContainer: Color,
  val flameAccent: Color,
  val flameContainer: Color,
  val secureGreen: Color,
  val dangerRed: Color,
  val shortcutTileLight: Color,
  val shortcutTileDark: Color,
  val shortcutTileBrandBorder: Color,
)

val LightBrowserColorPalette =
  BrowserColorPalette(
    isDark = false,
    backgroundPrimary = Color(0xFFFFFFFF),
    surfacePrimary = Color(0xFFF5F7FB),
    surfaceElevated = Color(0xFFEBEEF5),
    surfaceHover = Color(0xFFE0E5F0),
    borderSubtle = Color(0xFFD5DCE9),
    borderFocused = Color(0xFF2563EB),
    textPrimary = Color(0xFF141724),
    textSecondary = Color(0xFF525A72),
    textMuted = Color(0xFF8C95AD),
    iconActive = Color(0xFF1E2438),
    iconSecondary = Color(0xFF525A72),
    iconDisabled = Color(0xFFB3BACB),
    accentPrimary = Color(0xFF2563EB),
    accentContainer = Color(0xFFE4ECFF),
    incognitoAccent = Color(0xFF6D28D9),
    incognitoContainer = Color(0xFFEDE9FE),
    flameAccent = Color(0xFFE65322),
    flameContainer = Color(0xFFFFEFE9),
    secureGreen = Color(0xFF15803D),
    dangerRed = Color(0xFFDC2626),
    shortcutTileLight = Color(0xFFFFFFFF),
    shortcutTileDark = Color(0xFFF0F3F9),
    shortcutTileBrandBorder = Color(0xFFD5DCE9),
  )

val DarkBrowserColorPalette =
  BrowserColorPalette(
    isDark = true,
    backgroundPrimary = Color(0xFF191B28),
    surfacePrimary = Color(0xFF212434),
    surfaceElevated = Color(0xFF282C3F),
    surfaceHover = Color(0xFF31364D),
    borderSubtle = Color(0xFF343950),
    borderFocused = Color(0xFF6C9BFF),
    textPrimary = Color(0xFFF3F5FA),
    textSecondary = Color(0xFFA2A8C0),
    textMuted = Color(0xFF6B728E),
    iconActive = Color(0xFFE6E9F4),
    iconSecondary = Color(0xFFA2A8C0),
    iconDisabled = Color(0xFF4F556E),
    accentPrimary = Color(0xFF6C9BFF),
    accentContainer = Color(0xFF253252),
    incognitoAccent = Color(0xFFA78BFA),
    incognitoContainer = Color(0xFF2E264D),
    flameAccent = Color(0xFFFF7849),
    flameContainer = Color(0xFF3A2426),
    secureGreen = Color(0xFF4ADE80),
    dangerRed = Color(0xFFFF5C6C),
    shortcutTileLight = Color(0xFFFFFFFF),
    shortcutTileDark = Color(0xFF262A3D),
    shortcutTileBrandBorder = Color(0xFFFFFFFF),
  )

val LocalBrowserColors = staticCompositionLocalOf { LightBrowserColorPalette }

object BrowserColors {
  val isDark: Boolean
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.isDark

  // Core background and surface hierarchy
  val BackgroundPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.backgroundPrimary

  val SurfacePrimary: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.surfacePrimary

  val SurfaceElevated: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.surfaceElevated

  val SurfaceHover: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.surfaceHover

  // Borders and dividers
  val BorderSubtle: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.borderSubtle

  val BorderFocused: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.borderFocused

  // Text hierarchy
  val TextPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.textPrimary

  val TextSecondary: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.textSecondary

  val TextMuted: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.textMuted

  // Icon states
  val IconActive: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.iconActive

  val IconSecondary: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.iconSecondary

  val IconDisabled: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.iconDisabled

  // Brand & semantic accents
  val AccentPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.accentPrimary

  val AccentContainer: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.accentContainer

  val IncognitoAccent: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.incognitoAccent

  val IncognitoContainer: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.incognitoContainer

  val FlameAccent: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.flameAccent

  val FlameContainer: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.flameContainer

  val SecureGreen: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.secureGreen

  val DangerRed: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.dangerRed

  // Shortcut tile surfaces
  val ShortcutTileLight: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.shortcutTileLight

  val ShortcutTileDark: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.shortcutTileDark

  val ShortcutTileBrandBorder: Color
    @Composable @ReadOnlyComposable get() = LocalBrowserColors.current.shortcutTileBrandBorder
}
