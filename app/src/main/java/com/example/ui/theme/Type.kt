package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object BrowserTypography {
  val ScreenTitle =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.SemiBold,
      fontSize = 20.sp,
      lineHeight = 26.sp,
      letterSpacing = 0.sp,
    )

  val SectionTitle =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.SemiBold,
      fontSize = 15.sp,
      lineHeight = 20.sp,
      letterSpacing = 0.1.sp,
    )

  val Body =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.Normal,
      fontSize = 15.sp,
      lineHeight = 22.sp,
      letterSpacing = 0.15.sp,
    )

  val Secondary =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.Normal,
      fontSize = 13.sp,
      lineHeight = 18.sp,
      letterSpacing = 0.2.sp,
    )

  val ButtonLabel =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.Medium,
      fontSize = 14.sp,
      lineHeight = 18.sp,
      letterSpacing = 0.1.sp,
    )

  val ShortcutLabel =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.Normal,
      fontSize = 12.sp,
      lineHeight = 16.sp,
      letterSpacing = 0.2.sp,
    )

  val AddressBar =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.Normal,
      fontSize = 15.sp,
      lineHeight = 20.sp,
      letterSpacing = 0.1.sp,
    )

  val TabBadge =
    TextStyle(
      fontFamily = FontFamily.Default,
      fontWeight = FontWeight.Bold,
      fontSize = 11.sp,
      lineHeight = 12.sp,
      letterSpacing = 0.sp,
    )
}

val Typography =
  Typography(
    titleLarge = BrowserTypography.ScreenTitle,
    titleMedium = BrowserTypography.SectionTitle,
    bodyLarge = BrowserTypography.Body,
    bodyMedium = BrowserTypography.Secondary,
    labelLarge = BrowserTypography.ButtonLabel,
    labelMedium = BrowserTypography.ShortcutLabel,
  )
