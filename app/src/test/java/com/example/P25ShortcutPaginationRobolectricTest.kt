package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.ShortcutEntity
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockRuntime
import com.example.ui.BrowserViewModel
import com.example.ui.HomePageContent
import com.example.ui.ShortcutPagination
import com.example.ui.theme.ObsidianBrowserTheme
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class P25ShortcutPaginationRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private fun sampleShortcuts(count: Int): List<ShortcutEntity> =
    (1..count).map { idx ->
      ShortcutEntity(
        id = idx.toLong(),
        title = "Site $idx",
        url = "https://site$idx.example.com",
        brandKey = "custom",
        sortOrder = idx - 1,
        isDefault = false,
      )
    }

  private fun waitForCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (predicate()) return
      Thread.sleep(15)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for condition", predicate())
  }

  private fun dotNodesCount(): Int =
    composeRule
      .onAllNodes(
        SemanticsMatcher("pagination dot") { node ->
          val tag = node.config.getOrNull(SemanticsProperties.TestTag)
          tag != null && tag.startsWith("shortcut_pagination_dot_")
        }
      )
      .fetchSemanticsNodes()
      .size

  private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(
    key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>
  ): T? = if (contains(key)) get(key) else null

  @Test
  fun test01_paginationAndSlidingWindowMath_11_12_13_24_25_50_60_and_85_shortcuts() {
    val emptyPages = ShortcutPagination.buildShortcutPages(emptyList())
    assertEquals(1, emptyPages.size)
    assertTrue(emptyPages.first().items.isEmpty())
    assertTrue(emptyPages.first().showAddTile)

    // 11 shortcuts -> 1 page
    val pages11 = ShortcutPagination.buildShortcutPages(sampleShortcuts(11))
    assertEquals(1, pages11.size)
    assertEquals(1, ShortcutPagination.pageCountForShortcuts(11))
    assertEquals(11, pages11[0].items.size)
    assertTrue(pages11[0].showAddTile)

    // 12 shortcuts -> 2 pages, second page empty (never >1 empty page)
    val pages12 = ShortcutPagination.buildShortcutPages(sampleShortcuts(12))
    assertEquals(2, pages12.size)
    assertEquals(2, ShortcutPagination.pageCountForShortcuts(12))
    assertEquals(12, pages12[0].items.size)
    assertFalse(pages12[0].showAddTile)
    assertTrue(pages12[1].items.isEmpty())
    assertTrue(pages12[1].showAddTile)

    // 13 shortcuts -> still 2 pages, 1 shortcut on second page
    val pages13 = ShortcutPagination.buildShortcutPages(sampleShortcuts(13))
    assertEquals(2, pages13.size)
    assertEquals(2, ShortcutPagination.pageCountForShortcuts(13))
    assertEquals(listOf(12, 1), pages13.map { it.items.size })
    assertFalse(pages13[0].showAddTile)
    assertTrue(pages13[1].showAddTile)

    // 24 shortcuts -> 3 pages, third page empty
    val pages24 = ShortcutPagination.buildShortcutPages(sampleShortcuts(24))
    assertEquals(3, pages24.size)
    assertEquals(3, ShortcutPagination.pageCountForShortcuts(24))
    assertEquals(listOf(12, 12, 0), pages24.map { it.items.size })
    assertFalse(pages24[1].showAddTile)
    assertTrue(pages24[2].showAddTile)

    // 25 shortcuts -> 3 pages, third page has 1 shortcut
    val pages25 = ShortcutPagination.buildShortcutPages(sampleShortcuts(25))
    assertEquals(3, pages25.size)
    assertEquals(listOf(12, 12, 1), pages25.map { it.items.size })

    // 50, 60, and 85 shortcuts -> exact empty-page creation only on multiples of 12
    val pages50 = ShortcutPagination.buildShortcutPages(sampleShortcuts(50))
    assertEquals(5, pages50.size)
    assertEquals(listOf(12, 12, 12, 12, 2), pages50.map { it.items.size })

    val pages60 = ShortcutPagination.buildShortcutPages(sampleShortcuts(60))
    assertEquals(6, pages60.size)
    assertEquals(listOf(12, 12, 12, 12, 12, 0), pages60.map { it.items.size })

    val pages85 = ShortcutPagination.buildShortcutPages(sampleShortcuts(85))
    assertEquals(8, pages85.size)
    assertEquals(listOf(12, 12, 12, 12, 12, 12, 12, 1), pages85.map { it.items.size })

    // Verify sliding dot window across 8 pages (never > 5 visible dots)
    val startWindow = ShortcutPagination.computeDotWindow(pageCount = 8, selectedPage = 0)
    assertEquals(0..4, startWindow.visibleIndices)
    assertFalse(startWindow.hasLeadingOverflow)
    assertTrue(startWindow.hasTrailingOverflow)

    val midWindow = ShortcutPagination.computeDotWindow(pageCount = 8, selectedPage = 4)
    assertEquals(2..6, midWindow.visibleIndices)
    assertTrue(midWindow.hasLeadingOverflow)
    assertTrue(midWindow.hasTrailingOverflow)

    val endWindow = ShortcutPagination.computeDotWindow(pageCount = 8, selectedPage = 7)
    assertEquals(3..7, endWindow.visibleIndices)
    assertTrue(endWindow.hasLeadingOverflow)
    assertFalse(endWindow.hasTrailingOverflow)
  }

  @Test
  fun test02_composeUi_11_12_emptySwipe_addOne_24_thirdEmpty_and_bidirectionalSwiping() {
    val shortcutsState = mutableStateOf(sampleShortcuts(11))
    val pageState = mutableStateOf(0)

    composeRule.setContent {
      ObsidianBrowserTheme {
        HomePageContent(
          shortcuts = shortcutsState.value,
          onShortcutClick = {},
          onOpenInNewTab = {},
          onDeleteShortcut = {},
          onAddShortcutClick = {},
          onBookmarksClick = {},
          onHistoryClick = {},
          currentPage = pageState.value,
          onPageChanged = { pageState.value = it },
        )
      }
    }

    // 1. 11 shortcuts -> one page, one dot
    composeRule.waitForIdle()
    assertEquals(1, dotNodesCount())
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsDisplayed().assertIsSelected()
    composeRule.onNodeWithText("Site 11").assertIsDisplayed()
    composeRule.onNodeWithTag("shortcut_tile_add").assertIsDisplayed()

    // 2. 12 shortcuts -> Page 1 full, second EMPTY page + second dot created automatically
    shortcutsState.value = sampleShortcuts(12)
    composeRule.waitForIdle()
    assertEquals(2, dotNodesCount())
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsDisplayed().assertIsSelected()
    composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsDisplayed()
    composeRule.onNodeWithText("Site 12").assertIsDisplayed()

    // 3. Swipe left BEFORE adding shortcut #13 -> second empty page becomes visible
    composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeLeft() }
    waitForCondition { pageState.value == 1 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()
    composeRule.onNodeWithTag("shortcut_grid_page_1").assertIsDisplayed()
    composeRule.onNodeWithTag("nav_strip_bookmarks").assertIsDisplayed()
    composeRule.onNodeWithTag("nav_strip_history").assertIsDisplayed()
    composeRule.onNodeWithTag("nav_strip_add_button").assertIsDisplayed()
    composeRule.onNodeWithTag("shortcut_tile_add").assertIsDisplayed()
    composeRule.onNodeWithText("Site 13").assertDoesNotExist()

    // 4. Add one shortcut while on Page 2 -> Page 2 contains 1 shortcut, still 2 dots
    shortcutsState.value = sampleShortcuts(13)
    composeRule.waitForIdle()
    assertEquals(2, dotNodesCount())
    composeRule.onNodeWithText("Site 13").assertIsDisplayed()

    // 5. Fill second page to 12 (24 total) -> third EMPTY page + dot 3 appear automatically
    shortcutsState.value = sampleShortcuts(24)
    composeRule.waitForIdle()
    assertEquals(3, dotNodesCount())
    composeRule.onNodeWithTag("shortcut_pagination_dot_2").assertIsDisplayed()
    composeRule.onNodeWithText("Site 24").assertIsDisplayed()

    // Swipe left to Page 3 (empty) and swipe back through all pages in both directions
    composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeLeft() }
    waitForCondition { pageState.value == 2 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_2").assertIsSelected()
    composeRule.onNodeWithTag("shortcut_grid_page_2").assertIsDisplayed()

    composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeRight() }
    waitForCondition { pageState.value == 1 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()
    composeRule.onNodeWithText("Site 13").assertIsDisplayed()

    composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeRight() }
    waitForCondition { pageState.value == 0 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsSelected()
    composeRule.onNodeWithText("Site 1").assertIsDisplayed()

    // 6. Verify lower open-area swipe gesture also works and doesn't get swallowed
    composeRule.onNodeWithTag("shortcut_empty_swipe_area").performTouchInput { swipeLeft() }
    waitForCondition { pageState.value == 1 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()

    // 7. 65 shortcuts (6 pages) -> max 5 visible dots, rapid swiping first -> last & dot navigation back
    shortcutsState.value = sampleShortcuts(65)
    pageState.value = 0
    waitForCondition { pageState.value == 0 }
    composeRule.waitForIdle()
    assertEquals(5, dotNodesCount())
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsSelected()
    composeRule.onNodeWithTag("shortcut_pagination_dot_5").assertDoesNotExist()

    // Rapid horizontal swipes across all 6 pages (0 -> 5) and back (5 -> 0)
    repeat(5) { expectedNext ->
      composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeLeft() }
      waitForCondition { pageState.value == expectedNext + 1 }
    }
    assertEquals(5, dotNodesCount())
    composeRule.onNodeWithTag("shortcut_pagination_dot_5").assertIsDisplayed().assertIsSelected()
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertDoesNotExist()
    composeRule.onNodeWithText("Site 65").assertIsDisplayed()

    repeat(5) { step ->
      composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeRight() }
      waitForCondition { pageState.value == 4 - step }
    }
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsSelected()

    // Tap dot 4 then dot 0 via sliding window
    composeRule.onNodeWithTag("shortcut_pagination_dot_4").performClick()
    waitForCondition { pageState.value == 4 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_2").performClick()
    waitForCondition { pageState.value == 2 }
    composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsDisplayed().performClick()
    waitForCondition { pageState.value == 0 }
  }

  @Test
  fun test03_endToEnd_add12thCreatesEmptyPage_swipeAndAdd13th_edit_move_delete_and_clamp() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbExecutor = Executors.newSingleThreadExecutor()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .setQueryExecutor(dbExecutor)
        .setTransactionExecutor(dbExecutor)
        .allowMainThreadQueries()
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking {
      prefs.clearForTest()
      prefs.markShortcutsSeeded()
      db.browserDao().insertShortcuts(sampleShortcuts(11).map { it.copy(id = 0L) })
    }
    val store = ViewModelStore()
    val controller = WebViewController(AdBlockRuntime())
    val repo = BrowserRepository(db.browserDao(), prefs)
    val vm =
      ViewModelProvider(
        store,
        BrowserViewModel.Factory(
          repository = repo,
          webViewController = controller,
          ioDispatcher = Dispatchers.Unconfined,
        ),
      )[BrowserViewModel::class.java]

    try {
      composeRule.setContent {
        val state = vm.uiState.collectAsStateWithLifecycle().value
        ObsidianBrowserTheme {
          HomePageContent(
            shortcuts = state.shortcuts,
            onShortcutClick = {},
            onOpenInNewTab = {},
            onDeleteShortcut = vm::deleteShortcut,
            onAddShortcutClick = {},
            onBookmarksClick = {},
            onHistoryClick = {},
            hasLoadedShortcuts = state.hasLoadedShortcuts,
            currentPage = state.settings.homeShortcutPage,
            onPageChanged = vm::setHomeShortcutPage,
            onEditShortcut = vm::editShortcut,
            onMoveShortcut = vm::moveShortcut,
          )
        }
      }

      // 11 shortcuts -> 1 page
      waitForCondition { vm.uiState.value.hasLoadedShortcuts && vm.uiState.value.shortcuts.size == 11 }
      assertEquals(1, dotNodesCount())

      // Add 12th shortcut -> Page 0 reaches 12 shortcuts, stays on Page 0, and auto-creates empty Page 1 (2 dots!)
      vm.addShortcut("Site 12", "https://site12.example.com")
      waitForCondition {
        vm.uiState.value.shortcuts.size == 12 && vm.uiState.value.settings.homeShortcutPage == 0
      }
      assertEquals(2, dotNodesCount())
      composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsSelected()
      composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsDisplayed()

      // Swipe left onto the newly created empty Page 1 without adding another shortcut first
      composeRule.onNodeWithTag("shortcut_grid").performTouchInput { swipeLeft() }
      waitForCondition { vm.uiState.value.settings.homeShortcutPage == 1 }
      composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()
      composeRule.onNodeWithTag("shortcut_grid_page_1").assertIsDisplayed()

      // Add 13th shortcut -> appears directly on Page 1
      vm.addShortcut("Obsidian Docs", "https://obsidian.example")
      waitForCondition {
        vm.uiState.value.shortcuts.size == 13 && vm.uiState.value.settings.homeShortcutPage == 1
      }
      assertEquals(2, dotNodesCount())
      val added = vm.uiState.value.shortcuts.last()
      composeRule.onNodeWithTag("shortcut_tile_${added.brandKey}_${added.id}").assertIsDisplayed()

      // Long-press -> Edit shortcut #13
      composeRule
        .onNodeWithTag("shortcut_tile_${added.brandKey}_${added.id}")
        .performTouchInput { longClick() }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("shortcut_options_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("shortcut_option_edit").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("shortcut_title_input").performTextReplacement("Obsidian Portal")
      composeRule.onNodeWithTag("shortcut_url_input").performTextReplacement("portal.example.org")
      composeRule.onNodeWithText(context.getString(R.string.save)).performClick()
      waitForCondition {
        vm.uiState.value.shortcuts.any {
          it.id == added.id && it.title == "Obsidian Portal" && it.url == "https://portal.example.org"
        }
      }

      // Long-press -> Move earlier crosses page boundary (index 12 -> index 11 on Page 0)
      composeRule
        .onNodeWithTag("shortcut_tile_${added.brandKey}_${added.id}")
        .performTouchInput { longClick() }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("shortcut_option_move_earlier").performClick()
      waitForCondition {
        vm.uiState.value.shortcuts[11].id == added.id && vm.uiState.value.settings.homeShortcutPage == 0
      }
      composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsSelected()

      // Move back later onto Page 1 -> delete shortcut #13 (leaves 12 shortcuts -> stays on empty Page 1)
      composeRule
        .onNodeWithTag("shortcut_tile_${added.brandKey}_${added.id}")
        .performTouchInput { longClick() }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("shortcut_option_move_later").performClick()
      waitForCondition {
        vm.uiState.value.shortcuts[12].id == added.id && vm.uiState.value.settings.homeShortcutPage == 1
      }

      composeRule
        .onNodeWithTag("shortcut_tile_${added.brandKey}_${added.id}")
        .performTouchInput { longClick() }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("shortcut_option_remove").performClick()
      waitForCondition {
        vm.uiState.value.shortcuts.size == 12 && vm.uiState.value.settings.homeShortcutPage == 1
      }
      assertEquals(2, dotNodesCount())
      composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()

      // Delete the 12th shortcut while still logically on Page 1 -> drops to 11 shortcuts, clamps back to Page 0 (1 dot)
      val twelfthId = vm.uiState.value.shortcuts.last().id
      vm.deleteShortcut(twelfthId)
      waitForCondition {
        vm.uiState.value.shortcuts.size == 11 && vm.uiState.value.settings.homeShortcutPage == 0
      }
      assertEquals(1, dotNodesCount())
      composeRule.onNodeWithTag("shortcut_pagination_dot_0").assertIsSelected()
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      controller.destroyAll()
      db.close()
      dbExecutor.shutdownNow()
      runBlocking { prefs.clearForTest() }
    }
  }
}
