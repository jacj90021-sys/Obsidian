package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.engine.UrlUtils
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserTypography

@Composable
fun TabCountIcon(
  count: Int,
  tint: Color,
  modifier: Modifier = Modifier,
) {
  val label = if (count > 99) "99+" else count.coerceAtLeast(1).toString()
  Surface(
    modifier = modifier.size(22.dp),
    shape = RoundedCornerShape(6.dp),
    color = Color.Transparent,
    border = BorderStroke(2.dp, tint),
  ) {
    Box(contentAlignment = Alignment.Center) {
      Text(
        text = label,
        style =
          BrowserTypography.TabBadge.copy(
            fontWeight = FontWeight.Bold,
            fontSize =
              when {
                count > 99 -> 8.sp
                count > 9 -> 10.sp
                else -> 12.sp
              },
            lineHeight = 12.sp,
          ),
        color = tint,
      )
    }
  }
}

@Composable
fun BrandShortcutLogo(
  brandKey: String,
  title: String,
  url: String = "",
  modifier: Modifier = Modifier,
) {
  val normalizedKey = brandKey.lowercase()
  val drawableRes =
    when (normalizedKey) {
      "google" -> R.drawable.ic_brand_google
      "youtube" -> R.drawable.ic_brand_youtube
      "wikipedia" -> R.drawable.ic_brand_wikipedia
      "github" -> R.drawable.ic_brand_github
      "amazon" -> R.drawable.ic_brand_amazon
      "reddit" -> R.drawable.ic_brand_reddit
      "maps" -> R.drawable.ic_brand_maps
      else -> null
    }

  BoxWithConstraints(
    modifier = modifier.fillMaxSize(),
    contentAlignment = Alignment.Center,
  ) {
    when {
      drawableRes != null -> {
        val metrics =
          remember(maxWidth, maxHeight, normalizedKey) {
            computeShortcutLogoMetrics(
              availableWidth = maxWidth,
              availableHeight = maxHeight,
              brandKey = normalizedKey,
            )
          }
        Box(
          modifier = Modifier.fillMaxSize().padding(metrics.internalPadding),
          contentAlignment = Alignment.Center,
        ) {
          Image(
            painter = painterResource(id = drawableRes),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            alignment = Alignment.Center,
            modifier = Modifier.size(width = metrics.width, height = metrics.height),
          )
        }
      }
      normalizedKey == "add" -> {
        Icon(
          imageVector = ObsidianIcons.Add,
          contentDescription = null,
          tint = BrowserColors.TextSecondary,
          modifier = Modifier.size(28.dp),
        )
      }
      else -> {
        CustomFaviconOrMonogram(
          title = title,
          url = url,
          availableWidth = maxWidth,
          availableHeight = maxHeight,
        )
      }
    }
  }
}

@Composable
private fun CustomFaviconOrMonogram(
  title: String,
  url: String,
  availableWidth: Dp,
  availableHeight: Dp,
) {
  val host = remember(url) { UrlUtils.extractDisplayHost(url) }
  var loadFailed by remember(url) { mutableStateOf(host.isBlank()) }
  var intrinsicAspectRatio by remember(url) { mutableStateOf<Float?>(null) }
  var intrinsicMaxPx by remember(url) { mutableStateOf<Float?>(null) }

  val metrics =
    remember(availableWidth, availableHeight, intrinsicAspectRatio, intrinsicMaxPx) {
      computeShortcutLogoMetrics(
        availableWidth = availableWidth,
        availableHeight = availableHeight,
        brandKey = "",
        intrinsicAspectRatio = intrinsicAspectRatio,
        intrinsicMaxPx = intrinsicMaxPx,
      )
    }

  Box(
    modifier = Modifier.fillMaxSize().padding(metrics.internalPadding),
    contentAlignment = Alignment.Center,
  ) {
    if (!loadFailed && host.isNotBlank()) {
      val imageModifier =
        Modifier.size(width = metrics.width, height = metrics.height).let { base ->
          if (metrics.cornerRadius > 0.dp) base.clip(RoundedCornerShape(metrics.cornerRadius))
          else base
        }
      AsyncImage(
        model = "https://icons.duckduckgo.com/ip3/$host.ico",
        contentDescription = null,
        contentScale = ContentScale.Fit,
        alignment = Alignment.Center,
        filterQuality = FilterQuality.High,
        onSuccess = { state ->
          val size = state.painter.intrinsicSize
          if (size.isSpecified && size.width > 0f && size.height > 0f) {
            val ratio = (size.width / size.height).coerceIn(0.2f, 5f)
            intrinsicAspectRatio = ratio
            intrinsicMaxPx = maxOf(size.width, size.height)
          }
        },
        onError = { loadFailed = true },
        modifier = imageModifier,
      )
    } else {
      val letter = title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W"
      val monogramFontSp =
        (minOf(availableWidth, availableHeight).value * 0.38f).coerceIn(16f, 26f).sp
      Box(
        modifier = Modifier.size(width = metrics.width, height = metrics.height),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = letter,
          fontFamily = FontFamily.Default,
          fontWeight = FontWeight.SemiBold,
          fontSize = monogramFontSp,
          lineHeight = monogramFontSp,
          color = BrowserColors.AccentPrimary,
        )
      }
    }
  }
}

internal enum class ShortcutLogoShape {
  SOLID_CIRCLE,
  DENSE_CIRCLE,
  OPEN_CIRCLE,
  SOLID_WIDE,
  LIGHT_WIDE,
  LIGHT_SQUARE,
  NARROW_TALL,
}

internal data class ShortcutLogoMetrics(
  val width: Dp,
  val height: Dp,
  val internalPadding: Dp,
  val cornerRadius: Dp,
)

private fun resolveBrandLogoShape(brandKey: String): ShortcutLogoShape? =
  when (brandKey.lowercase()) {
    "reddit" -> ShortcutLogoShape.SOLID_CIRCLE
    "github" -> ShortcutLogoShape.DENSE_CIRCLE
    "google" -> ShortcutLogoShape.OPEN_CIRCLE
    "youtube" -> ShortcutLogoShape.SOLID_WIDE
    "wikipedia" -> ShortcutLogoShape.LIGHT_WIDE
    "amazon" -> ShortcutLogoShape.LIGHT_SQUARE
    "maps" -> ShortcutLogoShape.NARROW_TALL
    else -> null
  }

internal fun computeShortcutLogoMetrics(
  availableWidth: Dp,
  availableHeight: Dp,
  brandKey: String,
  intrinsicAspectRatio: Float? = null,
  intrinsicMaxPx: Float? = null,
): ShortcutLogoMetrics {
  val safeWidth = if (availableWidth.value.isFinite() && availableWidth > 0.dp) availableWidth else 60.dp
  val safeHeight = if (availableHeight.value.isFinite() && availableHeight > 0.dp) availableHeight else 60.dp
  val available = minOf(safeWidth, safeHeight)

  // Chrome/Edge-style safe zone: ~60% max logo slot (clamped 24..40.dp), >= 8.dp padding per side.
  val rawMaxSlot = (available * 0.60f).coerceIn(24.dp, 40.dp)
  val internalPadding = ((available - rawMaxSlot) / 2f).coerceAtLeast(8.dp)
  val maxSlot = (available - internalPadding * 2f).coerceIn(20.dp, 40.dp)
  val minSlot = (available * 0.36f).coerceIn(18.dp, 26.dp).coerceAtMost(maxSlot)

  val brandShape = resolveBrandLogoShape(brandKey)
  if (brandShape != null) {
    // Optical area normalization so solid circles, rounded pills, wide strokes, and tall pins
    // share the same perceived visual mass (~50% tile diameter on a 60.dp tile).
    val scale =
      when (brandShape) {
        ShortcutLogoShape.SOLID_CIRCLE -> 0.83f
        ShortcutLogoShape.DENSE_CIRCLE -> 0.84f
        ShortcutLogoShape.OPEN_CIRCLE -> 0.92f
        ShortcutLogoShape.SOLID_WIDE -> 0.94f
        ShortcutLogoShape.NARROW_TALL -> 0.98f
        ShortcutLogoShape.LIGHT_WIDE -> 1.00f
        ShortcutLogoShape.LIGHT_SQUARE -> 1.00f
      }
    val boxSize = (maxSlot * scale).coerceIn(minSlot, maxSlot)
    return ShortcutLogoMetrics(
      width = boxSize,
      height = boxSize,
      internalPadding = internalPadding,
      cornerRadius = 0.dp,
    )
  }

  // Remote/custom favicons: adapt bounding box to actual aspect ratio without clipping
  // transparent non-square logos, while softly rounding square opaque favicons.
  val aspect = intrinsicAspectRatio?.takeIf { it.isFinite() && it > 0f }
  val lowResFactor =
    if (intrinsicMaxPx != null && intrinsicMaxPx > 0f && intrinsicMaxPx <= 20f) 0.85f else 1.0f

  return when {
    aspect != null && aspect >= 1.25f -> {
      val w = (maxSlot * lowResFactor).coerceIn(minSlot, maxSlot)
      val h = (maxSlot * 0.85f * lowResFactor).coerceIn(minSlot, maxSlot)
      ShortcutLogoMetrics(
        width = w,
        height = h,
        internalPadding = internalPadding,
        cornerRadius = 0.dp,
      )
    }
    aspect != null && aspect <= 0.80f -> {
      val w = (maxSlot * 0.85f * lowResFactor).coerceIn(minSlot, maxSlot)
      val h = (maxSlot * 0.96f * lowResFactor).coerceIn(minSlot, maxSlot)
      ShortcutLogoMetrics(
        width = w,
        height = h,
        internalPadding = internalPadding,
        cornerRadius = 0.dp,
      )
    }
    else -> {
      val squareSide = (maxSlot * 0.83f * lowResFactor).coerceIn(minSlot, maxSlot)
      ShortcutLogoMetrics(
        width = squareSide,
        height = squareSide,
        internalPadding = internalPadding,
        cornerRadius = 6.dp,
      )
    }
  }
}
