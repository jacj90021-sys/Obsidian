package com.example.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Unified rounded 24dp icon set for Obsidian Browser.
 *
 * Matches a crisp, balanced ~2.1dp rounded-stroke / rounded-fill visual weight across
 * address bar, bottom navigation, homepage, overflow menus, tabs, library screens,
 * and settings — while letting callers supply Obsidian's existing color tokens.
 */
object ObsidianIcons {
  private val StrokeBrush = SolidColor(Color.Black)

  val Search: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianSearch",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.2f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(10.75f, 4.5f)
          arcTo(6.25f, 6.25f, 0f, isMoreThanHalf = true, isPositiveArc = false, 10.75f, 17f)
          arcTo(6.25f, 6.25f, 0f, isMoreThanHalf = true, isPositiveArc = false, 10.75f, 4.5f)
          close()
          moveTo(15.4f, 15.4f)
          lineTo(20f, 20f)
        }
      }
      .build()
  }

  val Mic: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianMic",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(fill = StrokeBrush) {
          moveTo(12f, 3f)
          curveTo(13.66f, 3f, 15f, 4.34f, 15f, 6f)
          lineTo(15f, 10.8f)
          curveTo(15f, 12.46f, 13.66f, 13.8f, 12f, 13.8f)
          curveTo(10.34f, 13.8f, 9f, 12.46f, 9f, 10.8f)
          lineTo(9f, 6f)
          curveTo(9f, 4.34f, 10.34f, 3f, 12f, 3f)
          close()
        }
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.1f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(6.2f, 10.4f)
          lineTo(6.2f, 11.4f)
          arcTo(5.8f, 5.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.8f, 11.4f)
          lineTo(17.8f, 10.4f)
          moveTo(12f, 17.2f)
          lineTo(12f, 20.6f)
          moveTo(8.8f, 20.6f)
          lineTo(15.2f, 20.6f)
        }
      }
      .build()
  }

  val MoreVert: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianMoreVert",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(fill = StrokeBrush) {
          // Top dot
          moveTo(12f, 4f)
          arcTo(1.85f, 1.85f, 0f, true, false, 12f, 7.7f)
          arcTo(1.85f, 1.85f, 0f, true, false, 12f, 4f)
          close()
          // Middle dot
          moveTo(12f, 10.15f)
          arcTo(1.85f, 1.85f, 0f, true, false, 12f, 13.85f)
          arcTo(1.85f, 1.85f, 0f, true, false, 12f, 10.15f)
          close()
          // Bottom dot
          moveTo(12f, 16.3f)
          arcTo(1.85f, 1.85f, 0f, true, false, 12f, 20f)
          arcTo(1.85f, 1.85f, 0f, true, false, 12f, 16.3f)
          close()
        }
      }
      .build()
  }

  val ArrowBack: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianArrowBack",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = true,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.2f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(19.2f, 12f)
          lineTo(5f, 12f)
          moveTo(11f, 6f)
          lineTo(5f, 12f)
          lineTo(11f, 18f)
        }
      }
      .build()
  }

  val ArrowForward: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianArrowForward",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = true,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.2f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(4.8f, 12f)
          lineTo(19f, 12f)
          moveTo(13f, 6f)
          lineTo(19f, 12f)
          lineTo(13f, 18f)
        }
      }
      .build()
  }

  val ChevronLeft: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianChevronLeft",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = true,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.3f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(14.8f, 5.8f)
          lineTo(8.6f, 12f)
          lineTo(14.8f, 18.2f)
        }
      }
      .build()
  }

  val ChevronRight: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianChevronRight",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = true,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.3f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(9.2f, 5.8f)
          lineTo(15.4f, 12f)
          lineTo(9.2f, 18.2f)
        }
      }
      .build()
  }

  val Home: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianHome",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.15f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(4.6f, 10.6f)
          lineTo(10.7f, 4.9f)
          curveTo(11.45f, 4.2f, 12.55f, 4.2f, 13.3f, 4.9f)
          lineTo(19.4f, 10.6f)
          curveTo(19.8f, 10.95f, 20f, 11.45f, 20f, 12f)
          lineTo(20f, 18.3f)
          curveTo(20f, 19.4f, 19.1f, 20.3f, 18f, 20.3f)
          lineTo(14.7f, 20.3f)
          lineTo(14.7f, 15.3f)
          curveTo(14.7f, 14.5f, 14.05f, 13.85f, 13.25f, 13.85f)
          lineTo(10.75f, 13.85f)
          curveTo(9.95f, 13.85f, 9.3f, 14.5f, 9.3f, 15.3f)
          lineTo(9.3f, 20.3f)
          lineTo(6f, 20.3f)
          curveTo(4.9f, 20.3f, 4f, 19.4f, 4f, 18.3f)
          lineTo(4f, 12f)
          curveTo(4f, 11.45f, 4.2f, 10.95f, 4.6f, 10.6f)
          close()
        }
      }
      .build()
  }

  val Menu: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianMenu",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.2f,
          strokeLineCap = StrokeCap.Round,
        ) {
          moveTo(4.5f, 6.8f)
          lineTo(19.5f, 6.8f)
          moveTo(4.5f, 12f)
          lineTo(19.5f, 12f)
          moveTo(4.5f, 17.2f)
          lineTo(19.5f, 17.2f)
        }
      }
      .build()
  }

  val Add: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianAdd",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.3f,
          strokeLineCap = StrokeCap.Round,
        ) {
          moveTo(12f, 5.2f)
          lineTo(12f, 18.8f)
          moveTo(5.2f, 12f)
          lineTo(18.8f, 12f)
        }
      }
      .build()
  }

  val Close: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianClose",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.2f,
          strokeLineCap = StrokeCap.Round,
        ) {
          moveTo(6.5f, 6.5f)
          lineTo(17.5f, 17.5f)
          moveTo(17.5f, 6.5f)
          lineTo(6.5f, 17.5f)
        }
      }
      .build()
  }

  val Reload: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianReload",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.15f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(18.55f, 14.7f)
          arcTo(7.1f, 7.1f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.5f, 7.5f)
          lineTo(18.5f, 8.7f)
          moveTo(18.6f, 4.9f)
          lineTo(18.6f, 8.9f)
          lineTo(14.6f, 8.9f)
        }
      }
      .build()
  }

  val Bookmark: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianBookmark",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.1f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(6.5f, 5.8f)
          curveTo(6.5f, 4.7f, 7.4f, 3.8f, 8.5f, 3.8f)
          lineTo(15.5f, 3.8f)
          curveTo(16.6f, 3.8f, 17.5f, 4.7f, 17.5f, 5.8f)
          lineTo(17.5f, 20f)
          lineTo(12f, 16.4f)
          lineTo(6.5f, 20f)
          close()
        }
      }
      .build()
  }

  val BookmarkStar: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianBookmarkStar",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.0f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(6f, 5.5f)
          curveTo(6f, 4.4f, 6.9f, 3.5f, 8f, 3.5f)
          lineTo(16f, 3.5f)
          curveTo(17.1f, 3.5f, 18f, 4.4f, 18f, 5.5f)
          lineTo(18f, 20.2f)
          lineTo(12f, 16.5f)
          lineTo(6f, 20.2f)
          close()
        }
        path(fill = StrokeBrush) {
          // Small crisp star centered inside ribbon
          moveTo(12f, 6.9f)
          lineTo(12.95f, 8.85f)
          lineTo(15.1f, 9.15f)
          lineTo(13.55f, 10.65f)
          lineTo(13.9f, 12.8f)
          lineTo(12f, 11.78f)
          lineTo(10.1f, 12.8f)
          lineTo(10.45f, 10.65f)
          lineTo(8.9f, 9.15f)
          lineTo(11.05f, 8.85f)
          close()
        }
      }
      .build()
  }

  val BookmarkAdd: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianBookmarkAdd",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.05f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(17f, 11.2f)
          lineTo(17f, 20.1f)
          lineTo(11.4f, 16.5f)
          lineTo(5.8f, 20.1f)
          lineTo(5.8f, 6.1f)
          curveTo(5.8f, 5f, 6.7f, 4.1f, 7.8f, 4.1f)
          lineTo(11.8f, 4.1f)
          moveTo(17f, 3.6f)
          lineTo(17f, 9.2f)
          moveTo(14.2f, 6.4f)
          lineTo(19.8f, 6.4f)
        }
      }
      .build()
  }

  val BookmarkAdded: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianBookmarkAdded",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.1f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(6.5f, 5.8f)
          curveTo(6.5f, 4.7f, 7.4f, 3.8f, 8.5f, 3.8f)
          lineTo(15.5f, 3.8f)
          curveTo(16.6f, 3.8f, 17.5f, 4.7f, 17.5f, 5.8f)
          lineTo(17.5f, 20f)
          lineTo(12f, 16.4f)
          lineTo(6.5f, 20f)
          close()
          moveTo(9.3f, 10.2f)
          lineTo(11.2f, 12.1f)
          lineTo(14.8f, 8.3f)
        }
      }
      .build()
  }

  val Download: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianDownload",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(fill = StrokeBrush) {
          // Solid thick downward arrow
          moveTo(12f, 3.6f)
          curveTo(12.75f, 3.6f, 13.35f, 4.2f, 13.35f, 4.95f)
          lineTo(13.35f, 11.4f)
          lineTo(16.1f, 11.4f)
          curveTo(16.95f, 11.4f, 17.4f, 12.42f, 16.82f, 13.04f)
          lineTo(12.72f, 17.35f)
          curveTo(12.33f, 17.75f, 11.67f, 17.75f, 11.28f, 17.35f)
          lineTo(7.18f, 13.04f)
          curveTo(6.6f, 12.42f, 7.05f, 11.4f, 7.9f, 11.4f)
          lineTo(10.65f, 11.4f)
          lineTo(10.65f, 4.95f)
          curveTo(10.65f, 4.2f, 11.25f, 3.6f, 12f, 3.6f)
          close()
          // Rounded tray bar
          moveTo(5.2f, 19.1f)
          lineTo(18.8f, 19.1f)
          curveTo(19.46f, 19.1f, 20f, 19.64f, 20f, 20.3f)
          curveTo(20f, 20.96f, 19.46f, 21.5f, 18.8f, 21.5f)
          lineTo(5.2f, 21.5f)
          curveTo(4.54f, 21.5f, 4f, 20.96f, 4f, 20.3f)
          curveTo(4f, 19.64f, 4.54f, 19.1f, 5.2f, 19.1f)
          close()
        }
      }
      .build()
  }

  val NewTab: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianNewTab",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.05f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          // Rounded open square
          moveTo(11.6f, 5.0f)
          lineTo(6.8f, 5.0f)
          curveTo(5.45f, 5.0f, 4.4f, 6.05f, 4.4f, 7.4f)
          lineTo(4.4f, 17.2f)
          curveTo(4.4f, 18.55f, 5.45f, 19.6f, 6.8f, 19.6f)
          lineTo(16.6f, 19.6f)
          curveTo(17.95f, 19.6f, 19.0f, 18.55f, 19.0f, 17.2f)
          lineTo(19.0f, 12.4f)
          // Diagonal compose pencil
          moveTo(16.85f, 4.3f)
          curveTo(17.5f, 3.65f, 18.55f, 3.65f, 19.2f, 4.3f)
          lineTo(19.65f, 4.75f)
          curveTo(20.3f, 5.4f, 20.3f, 6.45f, 19.65f, 7.1f)
          lineTo(12.1f, 14.65f)
          lineTo(8.9f, 15.35f)
          lineTo(9.6f, 12.15f)
          close()
        }
      }
      .build()
  }

  val Folder: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianFolder",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.1f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(4f, 7.4f)
          curveTo(4f, 6.1f, 5.05f, 5f, 6.4f, 5f)
          lineTo(9.7f, 5f)
          curveTo(10.35f, 5f, 10.95f, 5.3f, 11.35f, 5.8f)
          lineTo(12.4f, 7f)
          lineTo(17.6f, 7f)
          curveTo(18.95f, 7f, 20f, 8.05f, 20f, 9.4f)
          lineTo(20f, 16.8f)
          curveTo(20f, 18.15f, 18.95f, 19.2f, 17.6f, 19.2f)
          lineTo(6.4f, 19.2f)
          curveTo(5.05f, 19.2f, 4f, 18.15f, 4f, 16.8f)
          close()
        }
      }
      .build()
  }

  val History: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianHistory",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.1f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(5.55f, 14.9f)
          arcTo(7.2f, 7.2f, 0f, isMoreThanHalf = true, isPositiveArc = false, 6.0f, 8.2f)
          moveTo(5.0f, 4.9f)
          lineTo(5.0f, 8.8f)
          lineTo(8.9f, 8.8f)
          moveTo(12.2f, 8.3f)
          lineTo(12.2f, 12.2f)
          lineTo(14.9f, 13.9f)
        }
      }
      .build()
  }

  val Delete: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianDelete",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(fill = StrokeBrush) {
          // Lid & handle
          moveTo(9.4f, 4.1f)
          curveTo(9.4f, 3.44f, 9.94f, 2.9f, 10.6f, 2.9f)
          lineTo(13.4f, 2.9f)
          curveTo(14.06f, 2.9f, 14.6f, 3.44f, 14.6f, 4.1f)
          lineTo(14.6f, 4.8f)
          lineTo(18.5f, 4.8f)
          curveTo(19.1f, 4.8f, 19.6f, 5.3f, 19.6f, 5.9f)
          curveTo(19.6f, 6.5f, 19.1f, 7f, 18.5f, 7f)
          lineTo(5.5f, 7f)
          curveTo(4.9f, 7f, 4.4f, 6.5f, 4.4f, 5.9f)
          curveTo(4.4f, 5.3f, 4.9f, 4.8f, 5.5f, 4.8f)
          lineTo(9.4f, 4.8f)
          close()
          // Rounded bin body
          moveTo(6.4f, 8.6f)
          lineTo(17.6f, 8.6f)
          lineTo(16.9f, 18.7f)
          curveTo(16.8f, 20f, 15.75f, 21f, 14.45f, 21f)
          lineTo(9.55f, 21f)
          curveTo(8.25f, 21f, 7.2f, 20f, 7.1f, 18.7f)
          close()
        }
      }
      .build()
  }

  val ShieldCheck: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianShieldCheck",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          fill = StrokeBrush,
          pathFillType = PathFillType.EvenOdd,
        ) {
          // Outer rounded shield
          moveTo(12f, 2.8f)
          lineTo(19.4f, 5.9f)
          curveTo(19.95f, 6.12f, 20.3f, 6.66f, 20.3f, 7.25f)
          lineTo(20.3f, 11.6f)
          curveTo(20.3f, 16.25f, 16.9f, 19.85f, 12.42f, 21.15f)
          curveTo(12.15f, 21.23f, 11.85f, 21.23f, 11.58f, 21.15f)
          curveTo(7.1f, 19.85f, 3.7f, 16.25f, 3.7f, 11.6f)
          lineTo(3.7f, 7.25f)
          curveTo(3.7f, 6.66f, 4.05f, 6.12f, 4.6f, 5.9f)
          close()
          // Transparent checkmark cutout
          moveTo(8.95f, 11.45f)
          lineTo(10.9f, 13.4f)
          lineTo(15.35f, 8.95f)
          lineTo(16.65f, 10.25f)
          lineTo(10.9f, 16f)
          lineTo(7.65f, 12.75f)
          close()
        }
      }
      .build()
  }

  val ShieldOff: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianShieldOff",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.1f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(12f, 3.1f)
          lineTo(19f, 6.0f)
          curveTo(19.5f, 6.2f, 19.8f, 6.7f, 19.8f, 7.25f)
          lineTo(19.8f, 11.5f)
          curveTo(19.8f, 15.9f, 16.6f, 19.3f, 12.35f, 20.6f)
          curveTo(12.12f, 20.68f, 11.88f, 20.68f, 11.65f, 20.6f)
          curveTo(7.4f, 19.3f, 4.2f, 15.9f, 4.2f, 11.5f)
          lineTo(4.2f, 7.25f)
          curveTo(4.2f, 6.7f, 4.5f, 6.2f, 5f, 6.0f)
          close()
          moveTo(9.2f, 9.2f)
          lineTo(14.8f, 14.8f)
          moveTo(14.8f, 9.2f)
          lineTo(9.2f, 14.8f)
        }
      }
      .build()
  }

  val ZoomIn: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianZoomIn",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.15f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          moveTo(10.6f, 4.4f)
          arcTo(6.2f, 6.2f, 0f, isMoreThanHalf = true, isPositiveArc = false, 10.6f, 16.8f)
          arcTo(6.2f, 6.2f, 0f, isMoreThanHalf = true, isPositiveArc = false, 10.6f, 4.4f)
          close()
          moveTo(15.2f, 15.2f)
          lineTo(20f, 20f)
          moveTo(10.6f, 7.8f)
          lineTo(10.6f, 13.4f)
          moveTo(7.8f, 10.6f)
          lineTo(13.4f, 10.6f)
        }
      }
      .build()
  }

  val Share: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianShare",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.0f,
          strokeLineCap = StrokeCap.Round,
        ) {
          moveTo(15.6f, 6.8f)
          lineTo(8.4f, 11f)
          moveTo(8.4f, 13f)
          lineTo(15.6f, 17.2f)
        }
        path(fill = StrokeBrush) {
          // Top-right node
          moveTo(17.3f, 3f)
          arcTo(2.8f, 2.8f, 0f, true, false, 17.3f, 8.6f)
          arcTo(2.8f, 2.8f, 0f, true, false, 17.3f, 3f)
          close()
          // Left node
          moveTo(6.7f, 9.2f)
          arcTo(2.8f, 2.8f, 0f, true, false, 6.7f, 14.8f)
          arcTo(2.8f, 2.8f, 0f, true, false, 6.7f, 9.2f)
          close()
          // Bottom-right node
          moveTo(17.3f, 15.4f)
          arcTo(2.8f, 2.8f, 0f, true, false, 17.3f, 21f)
          arcTo(2.8f, 2.8f, 0f, true, false, 17.3f, 15.4f)
          close()
        }
      }
      .build()
  }

  val FindInPage: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianFindInPage",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          stroke = StrokeBrush,
          strokeLineWidth = 2.0f,
          strokeLineCap = StrokeCap.Round,
          strokeLineJoin = StrokeJoin.Round,
        ) {
          // Rounded document outline with folded corner
          moveTo(13.6f, 3.6f)
          lineTo(7.4f, 3.6f)
          curveTo(6.1f, 3.6f, 5f, 4.7f, 5f, 6f)
          lineTo(5f, 18f)
          curveTo(5f, 19.3f, 6.1f, 20.4f, 7.4f, 20.4f)
          lineTo(16.6f, 20.4f)
          curveTo(17.9f, 20.4f, 19f, 19.3f, 19f, 18f)
          lineTo(19f, 9f)
          close()
          // Prominent magnifying glass inside page
          moveTo(11.3f, 9.5f)
          arcTo(3.4f, 3.4f, 0f, isMoreThanHalf = true, isPositiveArc = false, 11.3f, 16.3f)
          arcTo(3.4f, 3.4f, 0f, isMoreThanHalf = true, isPositiveArc = false, 11.3f, 9.5f)
          close()
          moveTo(13.8f, 15.4f)
          lineTo(16.1f, 17.7f)
        }
      }
      .build()
  }

  val Incognito: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianIncognito",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          fill = StrokeBrush,
          pathFillType = PathFillType.EvenOdd,
        ) {
          // Hat crown
          moveTo(6.6f, 11f)
          lineTo(8.5f, 4.8f)
          curveTo(8.8f, 3.9f, 9.7f, 3.5f, 10.6f, 3.85f)
          lineTo(12f, 4.45f)
          lineTo(13.4f, 3.85f)
          curveTo(14.3f, 3.5f, 15.2f, 3.9f, 15.5f, 4.8f)
          lineTo(17.4f, 11f)
          close()
          // Hat brim
          moveTo(3.1f, 11.6f)
          lineTo(20.9f, 11.6f)
          curveTo(21.5f, 11.6f, 22f, 12.1f, 22f, 12.7f)
          curveTo(22f, 13.3f, 21.5f, 13.8f, 20.9f, 13.8f)
          lineTo(3.1f, 13.8f)
          curveTo(2.5f, 13.8f, 2f, 13.3f, 2f, 12.7f)
          curveTo(2f, 12.1f, 2.5f, 11.6f, 3.1f, 11.6f)
          close()
          // Left lens outer
          moveTo(3.85f, 17.8f)
          arcTo(3.35f, 3.35f, 0f, true, false, 10.55f, 17.8f)
          arcTo(3.35f, 3.35f, 0f, true, false, 3.85f, 17.8f)
          close()
          // Left lens inner
          moveTo(5.65f, 17.8f)
          arcTo(1.55f, 1.55f, 0f, true, false, 8.75f, 17.8f)
          arcTo(1.55f, 1.55f, 0f, true, false, 5.65f, 17.8f)
          close()
          // Right lens outer
          moveTo(13.45f, 17.8f)
          arcTo(3.35f, 3.35f, 0f, true, false, 20.15f, 17.8f)
          arcTo(3.35f, 3.35f, 0f, true, false, 13.45f, 17.8f)
          close()
          // Right lens inner
          moveTo(15.25f, 17.8f)
          arcTo(1.55f, 1.55f, 0f, true, false, 18.35f, 17.8f)
          arcTo(1.55f, 1.55f, 0f, true, false, 15.25f, 17.8f)
          close()
          // Bridge
          moveTo(10.1f, 16.9f)
          curveTo(11.3f, 16.15f, 12.7f, 16.15f, 13.9f, 16.9f)
          lineTo(13.9f, 18.65f)
          curveTo(12.7f, 17.9f, 11.3f, 17.9f, 10.1f, 18.65f)
          close()
        }
      }
      .build()
  }

  val Flame: ImageVector by lazy {
    ImageVector.Builder(
        name = "ObsidianFlame",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
      )
      .apply {
        path(
          fill = StrokeBrush,
          pathFillType = PathFillType.EvenOdd,
        ) {
          // Outer smooth teardrop flame
          moveTo(12.3f, 2.2f)
          curveTo(12.3f, 2.2f, 19.2f, 7.8f, 19.2f, 14.2f)
          curveTo(19.2f, 18.2f, 16f, 21.5f, 12f, 21.5f)
          curveTo(8f, 21.5f, 4.8f, 18.2f, 4.8f, 14.2f)
          curveTo(4.8f, 12.1f, 5.6f, 10f, 6.9f, 8.4f)
          curveTo(6.8f, 9.9f, 7.5f, 11.1f, 8.5f, 11.7f)
          curveTo(8.2f, 8.5f, 9.6f, 5.2f, 12.3f, 2.2f)
          close()
          // Inner curved cutout
          moveTo(12.4f, 11.4f)
          curveTo(12.4f, 11.4f, 15.6f, 13.9f, 15.6f, 16.5f)
          curveTo(15.6f, 18.4f, 14f, 19.9f, 12.1f, 19.9f)
          curveTo(10.2f, 19.9f, 8.7f, 18.4f, 8.7f, 16.6f)
          curveTo(8.7f, 15.2f, 9.4f, 14.1f, 10.6f, 13.4f)
          curveTo(11.6f, 12.8f, 12.1f, 12.1f, 12.4f, 11.4f)
          close()
        }
      }
      .build()
  }
}
