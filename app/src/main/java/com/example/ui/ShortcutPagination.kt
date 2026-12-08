package com.example.ui

import com.example.data.ShortcutEntity

data class ShortcutPage(
  val pageIndex: Int,
  val items: List<ShortcutEntity>,
  val showAddTile: Boolean,
) {
  val totalTileCount: Int
    get() = items.size + if (showAddTile) 1 else 0
}

data class PaginationDotWindow(
  val startIndex: Int,
  val endIndexInclusive: Int,
  val pageCount: Int,
  val selectedPage: Int,
  val hasLeadingOverflow: Boolean,
  val hasTrailingOverflow: Boolean,
) {
  val visibleIndices: IntRange
    get() = startIndex..endIndexInclusive
}

object ShortcutPagination {
  const val GRID_COLUMNS = 4
  const val MAX_ROWS_PER_PAGE = 3
  const val SHORTCUTS_PER_PAGE = GRID_COLUMNS * MAX_ROWS_PER_PAGE
  const val MAX_VISIBLE_DOTS = 5

  fun pageCountForShortcuts(shortcutCount: Int): Int {
    val safeCount = shortcutCount.coerceAtLeast(0)
    return (safeCount / SHORTCUTS_PER_PAGE) + 1
  }

  fun pageIndexForShortcutIndex(shortcutIndex: Int): Int =
    shortcutIndex.coerceAtLeast(0) / SHORTCUTS_PER_PAGE

  fun buildShortcutPages(shortcuts: List<ShortcutEntity>): List<ShortcutPage> {
    if (shortcuts.isEmpty()) {
      return listOf(ShortcutPage(pageIndex = 0, items = emptyList(), showAddTile = true))
    }
    val chunks = shortcuts.chunked(SHORTCUTS_PER_PAGE)
    val pages =
      chunks
        .mapIndexed { index, chunk ->
          val isLastChunk = index == chunks.lastIndex
          ShortcutPage(
            pageIndex = index,
            items = chunk,
            showAddTile = isLastChunk && chunk.size < SHORTCUTS_PER_PAGE,
          )
        }
        .toMutableList()
    if (chunks.last().size >= SHORTCUTS_PER_PAGE) {
      pages +=
        ShortcutPage(
          pageIndex = pages.size,
          items = emptyList(),
          showAddTile = true,
        )
    }
    return pages
  }

  fun computeDotWindow(
    pageCount: Int,
    selectedPage: Int,
    maxVisibleDots: Int = MAX_VISIBLE_DOTS,
  ): PaginationDotWindow {
    val safeCount = pageCount.coerceAtLeast(1)
    val safeSelected = selectedPage.coerceIn(0, safeCount - 1)
    val safeMaxDots = maxVisibleDots.coerceAtLeast(1)
    val start =
      if (safeCount <= safeMaxDots) {
        0
      } else {
        (safeSelected - safeMaxDots / 2).coerceIn(0, safeCount - safeMaxDots)
      }
    val end = (start + safeMaxDots - 1).coerceAtMost(safeCount - 1)
    return PaginationDotWindow(
      startIndex = start,
      endIndexInclusive = end,
      pageCount = safeCount,
      selectedPage = safeSelected,
      hasLeadingOverflow = start > 0,
      hasTrailingOverflow = end < safeCount - 1,
    )
  }
}
