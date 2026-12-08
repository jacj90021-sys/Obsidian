package com.example.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp as lerpFloat
import com.example.R
import com.example.data.ShortcutEntity
import com.example.ui.components.HorizontalNavStrip
import com.example.ui.components.ShortcutOptionsDialog
import com.example.ui.components.ShortcutPageIndicator
import com.example.ui.components.ShortcutTile
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Composable
fun HomePageContent(
  shortcuts: List<ShortcutEntity>,
  onShortcutClick: (String) -> Unit,
  onOpenInNewTab: (String) -> Unit,
  onDeleteShortcut: (Long) -> Unit,
  onAddShortcutClick: () -> Unit,
  onBookmarksClick: () -> Unit,
  onHistoryClick: () -> Unit,
  modifier: Modifier = Modifier,
  isPrivate: Boolean = false,
  hasLoadedShortcuts: Boolean = true,
  currentPage: Int = 0,
  onPageChanged: (Int) -> Unit = {},
  onEditShortcut: (id: Long, title: String, url: String) -> Unit = { _, _, _ -> },
  onMoveShortcut: (id: Long, delta: Int) -> Unit = { _, _ -> },
) {
  var selectedShortcutForOptions by remember { mutableStateOf<ShortcutEntity?>(null) }
  val coroutineScope = rememberCoroutineScope()

  Box(
    modifier = modifier.fillMaxSize().background(BrowserColors.BackgroundPrimary),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier.fillMaxSize().widthIn(max = 560.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      HorizontalNavStrip(
        onBookmarksClick = onBookmarksClick,
        onHistoryClick = onHistoryClick,
        onAddShortcutClick = onAddShortcutClick,
      )

      if (isPrivate) {
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .padding(
                horizontal = BrowserDimensions.ScreenHorizontalPadding,
                vertical = BrowserDimensions.Space8,
              )
              .testTag("private_home_info_card"),
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfaceElevated,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.AccentPrimary.copy(alpha = 0.65f)),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
            verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space4),
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(
                imageVector = Icons.Outlined.VisibilityOff,
                contentDescription = null,
                tint = BrowserColors.AccentPrimary,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
              Text(
                text = stringResource(R.string.private_session_title),
                style = BrowserTypography.SectionTitle,
                color = BrowserColors.AccentPrimary,
              )
            }
            Text(
              text = stringResource(R.string.private_session_lifetime_desc),
              style = BrowserTypography.Secondary,
              color = BrowserColors.TextPrimary,
            )
            Text(
              text = stringResource(R.string.private_session_network_disclaimer),
              style = BrowserTypography.ShortcutLabel,
              color = BrowserColors.TextSecondary,
            )
          }
        }
      } else {
        Spacer(modifier = Modifier.height(BrowserDimensions.Space16))
      }

      if (hasLoadedShortcuts || shortcuts.isNotEmpty()) {
        val pages = remember(shortcuts) { ShortcutPagination.buildShortcutPages(shortcuts) }
        val clampedExternalPage = currentPage.coerceIn(0, pages.lastIndex)
        val pagerState =
          rememberPagerState(
            initialPage = clampedExternalPage,
            pageCount = { pages.size },
          )
        var lastSyncedExternalPage by remember { mutableIntStateOf(clampedExternalPage) }

        LaunchedEffect(pagerState) {
          snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
              lastSyncedExternalPage = settled
              onPageChanged(settled)
            }
        }

        LaunchedEffect(clampedExternalPage, pages.size) {
          if (clampedExternalPage != lastSyncedExternalPage) {
            lastSyncedExternalPage = clampedExternalPage
            if (pagerState.currentPage != clampedExternalPage && !pagerState.isScrollInProgress) {
              pagerState.animateScrollToPage(
                page = clampedExternalPage,
                animationSpec =
                  spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                  ),
              )
            }
          } else if (pagerState.currentPage > pages.lastIndex) {
            pagerState.scrollToPage(pages.lastIndex)
          }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth().weight(1f)) {
          val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
          val visibleRows =
            if (pages.size > 1) {
              ShortcutPagination.MAX_ROWS_PER_PAGE
            } else {
              ((pages.first().totalTileCount + ShortcutPagination.GRID_COLUMNS - 1) /
                ShortcutPagination.GRID_COLUMNS)
                .coerceIn(1, ShortcutPagination.MAX_ROWS_PER_PAGE)
            }
          val singleRowHeight = 76.dp + (18.dp * fontScale)
          val maxAvailablePagerHeight =
            (maxHeight - BrowserDimensions.MinTouchTarget - BrowserDimensions.Space8)
              .coerceAtLeast(110.dp)
          val standardVerticalPadding = BrowserDimensions.Space12
          val standardRowSpacing = BrowserDimensions.Space20
          val standardGridHeight =
            (standardVerticalPadding * 2) +
              (singleRowHeight * visibleRows) +
              (standardRowSpacing * (visibleRows - 1).coerceAtLeast(0))
          val useCompactSpacing = maxAvailablePagerHeight < standardGridHeight
          val verticalPadding = if (useCompactSpacing) BrowserDimensions.Space4 else standardVerticalPadding
          val rowSpacing = if (useCompactSpacing) BrowserDimensions.Space8 else standardRowSpacing
          val targetGridHeight =
            (verticalPadding * 2) +
              (singleRowHeight * visibleRows) +
              (rowSpacing * (visibleRows - 1).coerceAtLeast(0))
          val pagerHeight = targetGridHeight.coerceAtMost(maxAvailablePagerHeight)
          val needsEmergencyScroll = pagerHeight < targetGridHeight
          val pagerFlingBehavior =
            PagerDefaults.flingBehavior(
              state = pagerState,
              pagerSnapDistance = PagerSnapDistance.atMost(1),
            )
          val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr

          Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            HorizontalPager(
              state = pagerState,
              beyondViewportPageCount = 1,
              flingBehavior = pagerFlingBehavior,
              key = { pageIdx -> "shortcut_page_$pageIdx" },
              modifier =
                Modifier.fillMaxWidth()
                  .height(pagerHeight)
                  .testTag("shortcut_grid"),
            ) { pageIndex ->
              val page = pages[pageIndex]
              val pageOffset =
                abs((pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction)
                  .coerceIn(0f, 1f)
              val pageAlpha = lerpFloat(1f, 0.72f, pageOffset)
              val pageScale = lerpFloat(1f, 0.96f, pageOffset)

              LazyVerticalGrid(
                columns = GridCells.Fixed(ShortcutPagination.GRID_COLUMNS),
                userScrollEnabled = needsEmergencyScroll,
                modifier =
                  Modifier.fillMaxSize()
                    .graphicsLayer {
                      alpha = pageAlpha
                      scaleX = pageScale
                      scaleY = pageScale
                    }
                    .testTag("shortcut_grid_page_$pageIndex"),
                contentPadding =
                  PaddingValues(
                    horizontal = BrowserDimensions.ScreenHorizontalPadding,
                    vertical = verticalPadding,
                  ),
                horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
                verticalArrangement = Arrangement.spacedBy(rowSpacing),
              ) {
                itemsIndexed(
                  items = page.items,
                  key = { index, item ->
                    if (item.id != 0L) item.id else "shortcut_${pageIndex}_${item.brandKey}_$index"
                  },
                ) { _, shortcut ->
                  ShortcutTile(
                    title = shortcut.title,
                    brandKey = shortcut.brandKey,
                    url = shortcut.url,
                    onClick = { onShortcutClick(shortcut.url) },
                    onLongClick = { selectedShortcutForOptions = shortcut },
                    modifier = Modifier.testTag("shortcut_tile_${shortcut.brandKey}_${shortcut.id}"),
                  )
                }
                if (page.showAddTile) {
                  item(key = "add_tile") {
                    ShortcutTile(
                      title = stringResource(R.string.add),
                      brandKey = "add",
                      onClick = onAddShortcutClick,
                      modifier = Modifier.testTag("shortcut_tile_add"),
                    )
                  }
                }
              }
            }

            Spacer(modifier = Modifier.height(BrowserDimensions.Space4))

            ShortcutPageIndicator(
              pageCount = pages.size,
              currentPage = pagerState.currentPage,
              currentPageOffsetFraction = pagerState.currentPageOffsetFraction,
              onSelectPage = { targetPage ->
                coroutineScope.launch {
                  pagerState.animateScrollToPage(
                    page = targetPage.coerceIn(0, pages.lastIndex),
                    animationSpec =
                      spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                      ),
                  )
                }
              },
            )

            Box(
              modifier =
                Modifier.fillMaxWidth()
                  .weight(1f)
                  .scrollable(
                    state = pagerState,
                    orientation = Orientation.Horizontal,
                    reverseDirection = isLtr,
                    flingBehavior = pagerFlingBehavior,
                  )
                  .testTag("shortcut_empty_swipe_area"),
            )
          }
        }
      }
    }
  }

  selectedShortcutForOptions?.let { shortcut ->
    val shortcutIndex = shortcuts.indexOfFirst { it.id == shortcut.id }
    ShortcutOptionsDialog(
      shortcut = shortcut,
      canMoveEarlier = shortcutIndex > 0,
      canMoveLater = shortcutIndex >= 0 && shortcutIndex < shortcuts.lastIndex,
      onDismiss = { selectedShortcutForOptions = null },
      onOpenInNewTab = {
        onOpenInNewTab(shortcut.url)
        selectedShortcutForOptions = null
      },
      onEdit = { newTitle, newUrl ->
        onEditShortcut(shortcut.id, newTitle, newUrl)
        selectedShortcutForOptions = null
      },
      onMoveEarlier = {
        onMoveShortcut(shortcut.id, -1)
        selectedShortcutForOptions = null
      },
      onMoveLater = {
        onMoveShortcut(shortcut.id, 1)
        selectedShortcutForOptions = null
      },
      onDelete = {
        onDeleteShortcut(shortcut.id)
        selectedShortcutForOptions = null
      },
    )
  }
}
