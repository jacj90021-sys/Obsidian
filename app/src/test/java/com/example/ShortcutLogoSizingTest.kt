package com.example

import androidx.compose.ui.unit.dp
import com.example.ui.components.computeShortcutLogoMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutLogoSizingTest {

  @Test
  fun standardTile_balancesOpticalWeightAcrossAllBundledBrands() {
    val tile = 60.dp
    val reddit = computeShortcutLogoMetrics(tile, tile, "reddit")
    val github = computeShortcutLogoMetrics(tile, tile, "github")
    val google = computeShortcutLogoMetrics(tile, tile, "google")
    val youtube = computeShortcutLogoMetrics(tile, tile, "youtube")
    val maps = computeShortcutLogoMetrics(tile, tile, "maps")
    val wikipedia = computeShortcutLogoMetrics(tile, tile, "wikipedia")
    val amazon = computeShortcutLogoMetrics(tile, tile, "amazon")

    // Safe internal padding stays generous around every logo inside the 60.dp tile.
    listOf(reddit, github, google, youtube, maps, wikipedia, amazon).forEach { metrics ->
      assertEquals(12.dp, metrics.internalPadding)
      assertTrue(metrics.width <= 36.dp && metrics.height <= 36.dp)
      assertTrue(metrics.width >= 21.dp && metrics.height >= 21.dp)
      // Bundled transparent vector shapes are never rounded-clipped.
      assertEquals(0.dp, metrics.cornerRadius)
    }

    // Solid circles are optically scaled smaller than open/light/narrow marks.
    assertTrue(reddit.width < google.width)
    assertTrue(github.width < google.width)
    assertTrue(google.width < youtube.width)
    assertTrue(youtube.width < wikipedia.width)
    assertTrue(reddit.width < amazon.width)
    assertTrue(reddit.height < maps.height)
  }

  @Test
  fun adaptsAcrossSmallPhoneLargePhoneAndTabletContainers() {
    val small = computeShortcutLogoMetrics(48.dp, 48.dp, "google")
    val standard = computeShortcutLogoMetrics(60.dp, 60.dp, "google")
    val large = computeShortcutLogoMetrics(68.dp, 68.dp, "google")
    val tablet = computeShortcutLogoMetrics(96.dp, 96.dp, "google")

    // Scales smoothly up from small to large tiles, then caps cleanly on tablets.
    assertTrue(small.width < standard.width)
    assertTrue(standard.width < large.width)
    assertTrue(tablet.width <= 40.dp)
    assertTrue(tablet.internalPadding >= 28.dp)
    // Always fits strictly inside the tile with balanced padding on both sides.
    assertTrue(small.width + small.internalPadding * 2f <= 48.dp)
    assertTrue(standard.width + standard.internalPadding * 2f <= 60.dp)
    assertTrue(large.width + large.internalPadding * 2f <= 68.dp)
    assertTrue(tablet.width + tablet.internalPadding * 2f <= 96.dp)
  }

  @Test
  fun customFavicons_adaptToShapeWithoutClippingNonSquareMarks() {
    val square =
      computeShortcutLogoMetrics(
        availableWidth = 60.dp,
        availableHeight = 60.dp,
        brandKey = "custom",
        intrinsicAspectRatio = 1.0f,
        intrinsicMaxPx = 64f,
      )
    val wide =
      computeShortcutLogoMetrics(
        availableWidth = 60.dp,
        availableHeight = 60.dp,
        brandKey = "custom",
        intrinsicAspectRatio = 2.2f,
        intrinsicMaxPx = 128f,
      )
    val tall =
      computeShortcutLogoMetrics(
        availableWidth = 60.dp,
        availableHeight = 60.dp,
        brandKey = "custom",
        intrinsicAspectRatio = 0.55f,
        intrinsicMaxPx = 128f,
      )
    val lowResSquare =
      computeShortcutLogoMetrics(
        availableWidth = 60.dp,
        availableHeight = 60.dp,
        brandKey = "custom",
        intrinsicAspectRatio = 1.0f,
        intrinsicMaxPx = 16f,
      )

    assertEquals(square.width, square.height)
    assertEquals(6.dp, square.cornerRadius)

    // Wide and tall transparent logos never get forced square clipping.
    assertTrue(wide.width > wide.height)
    assertEquals(0.dp, wide.cornerRadius)
    assertTrue(tall.height > tall.width)
    assertEquals(0.dp, tall.cornerRadius)

    // Tiny 16px legacy favicons stay slightly more compact to reduce blur.
    assertTrue(lowResSquare.width < square.width)
    assertTrue(lowResSquare.width >= 21.dp)
  }
}
