package com.example

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.FilterListFetchResult
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListTransport
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.theme.ObsidianBrowserTheme
import java.io.File
import java.nio.file.Files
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
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class BrowserMenusRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private class MenuHarness(
    val db: BrowserDatabase,
    val prefs: BrowserPreferences,
    val runtime: AdBlockRuntime,
    val webViewController: WebViewController,
    val store: ViewModelStore,
    val tempDir: File,
    val viewModel: BrowserViewModel,
  ) {
    fun dispose() {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      webViewController.destroyAll()
      runtime.shutdown()
      db.close()
      runBlocking { prefs.clearForTest() }
      tempDir.deleteRecursively()
    }
  }

  private fun createHarness(): MenuHarness {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val tempDir = Files.createTempDirectory("obsidian-menu-test").toFile()
    val runtime = AdBlockRuntime()
    val storage = FilterListStorage(tempDir)
    val manager =
      FilterListManager(
        dao = db.browserDao(),
        storage = storage,
        adBlockRuntime = runtime,
        transport =
          object : FilterListTransport {
            override suspend fun fetch(
              sourceUrl: String,
              ifNoneMatch: String?,
              ifModifiedSince: String?,
              maxBytes: Long,
            ): FilterListFetchResult {
              return FilterListFetchResult.Downloaded(
                bytes = "||ads.example.org^\n".toByteArray(),
                etag = "\"v1\"",
                lastModified = null,
              )
            }
          },
        ioDispatcher = Dispatchers.Unconfined,
        minRefreshIntervalMs = 0L,
      )
    val repository = BrowserRepository(db.browserDao(), prefs)
    val webViewController = WebViewController(adBlockRuntime = runtime)
    val store = ViewModelStore()
    val vm =
      ViewModelProvider(
        store,
        BrowserViewModel.Factory(
          repository = repository,
          webViewController = webViewController,
          adBlockRuntime = runtime,
          filterListManager = manager,
          ioDispatcher = Dispatchers.Unconfined,
        ),
      )[BrowserViewModel::class.java]
    composeRule.waitForIdle()
    return MenuHarness(db, prefs, runtime, webViewController, store, tempDir, vm)
  }

  @Test
  fun `top overflow menu shows sticky 5-button row, ordered sections, desktop checkbox, and coming soon toasts`() {
    val harness = createHarness()
    var historyNavigated = 0
    var dataClearingNavigated = 0
    var downloadsNavigated = 0
    var bookmarksNavigated = 0
    var settingsNavigated = 0

    try {
      harness.viewModel.loadUrlInActiveTab("https://example.org/article")
      composeRule.setContent {
        ObsidianBrowserTheme {
          BrowserScreen(
            viewModel = harness.viewModel,
            onNavigateToTabs = {},
            onNavigateToBookmarks = { bookmarksNavigated++ },
            onNavigateToHistory = { historyNavigated++ },
            onNavigateToDownloads = { downloadsNavigated++ },
            onNavigateToSettings = { settingsNavigated++ },
            onNavigateToAdBlockSettings = {},
            onNavigateToDataClearingSettings = { dataClearingNavigated++ },
          )
        }
      }
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()

      // Sticky top action bar has all 5 round action buttons
      composeRule.onNodeWithTag("overflow_menu_action_row").assertIsDisplayed()
      composeRule.onNodeWithTag("menu_action_back").assertIsDisplayed()
      composeRule.onNodeWithTag("menu_action_forward").assertIsDisplayed()
      composeRule.onNodeWithTag("menu_action_bookmark").assertIsDisplayed()
      composeRule.onNodeWithTag("menu_action_download").assertIsDisplayed()
      composeRule.onNodeWithTag("menu_action_reload").assertIsDisplayed()

      // Verify exact group items exist in order and scroll cleanly
      val expectedTags =
        listOf(
          "menu_new_tab",
          "menu_open_private_tab",
          "menu_move_tab_to_group",
          "menu_history",
          "menu_delete_browsing_data",
          "menu_site_protection",
          "menu_downloads",
          "menu_bookmarks",
          "menu_recent_tabs",
          "menu_zoom",
          "menu_share",
          "menu_find_in_page",
          "menu_translate",
          "menu_reading_mode",
          "menu_install_shortcut",
          "menu_desktop_site",
          "menu_settings",
          "menu_help_feedback",
        )
      val scrollChildrenTags =
        composeRule
          .onNodeWithTag("overflow_menu_scroll")
          .fetchSemanticsNode()
          .children
          .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
      assertEquals(expectedTags, scrollChildrenTags)
      expectedTags.forEach { tag ->
        composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
      }

      // Desktop site checkbox reflects state and toggles
      composeRule.onNodeWithTag("menu_desktop_site").performScrollTo()
      composeRule.onNodeWithTag("menu_desktop_site_checkbox", useUnmergedTree = true).assertIsOff()
      composeRule.onNodeWithTag("menu_desktop_site").performClick()
      composeRule.waitForIdle()
      assertTrue(harness.viewModel.uiState.value.activeTab.desktopMode)

      // Reopen overflow menu -> checkbox is checked; test placeholder item toast
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_desktop_site").performScrollTo()
      composeRule.onNodeWithTag("menu_desktop_site_checkbox", useUnmergedTree = true).assertIsOn()

      composeRule.onNodeWithTag("menu_translate").performScrollTo().performClick()
      composeRule.waitForIdle()
      assertEquals("Coming soon", ShadowToast.getTextOfLatestToast())

      // Verify working navigation callbacks
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_history").performScrollTo().performClick()
      composeRule.waitForIdle()
      assertEquals(1, historyNavigated)

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_delete_browsing_data").performScrollTo().performClick()
      composeRule.waitForIdle()
      assertEquals(1, dataClearingNavigated)

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_downloads").performScrollTo().performClick()
      composeRule.waitForIdle()
      assertEquals(1, downloadsNavigated)

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_bookmarks").performScrollTo().performClick()
      composeRule.waitForIdle()
      assertEquals(1, bookmarksNavigated)

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_settings").performScrollTo().performClick()
      composeRule.waitForIdle()
      assertEquals(1, settingsNavigated)

      // System back dismisses overflow Popup cleanly
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()
      pressBackOnTopWindow()
      composeRule.waitForIdle()
      assertEquals(0, composeRule.onAllNodesWithTag("overflow_menu_popup").fetchSemanticsNodes().size)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `bottom sheet shows extensions strip with store pill and 5-column page tools without overflow items`() {
    val harness = createHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://example.org/page")
      composeRule.setContent {
        ObsidianBrowserTheme {
          BrowserScreen(
            viewModel = harness.viewModel,
            onNavigateToTabs = {},
            onNavigateToBookmarks = {},
            onNavigateToHistory = {},
            onNavigateToDownloads = {},
            onNavigateToSettings = {},
          )
        }
      }
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("bottom_menu_button").performClick()
      composeRule.waitForIdle()

      // Drag handle, Extensions header + Store pill + +Add item, Page Tools header
      composeRule.onNodeWithTag("sheet_drag_handle").assertIsDisplayed()
      composeRule.onNodeWithText("Extensions").assertIsDisplayed()
      composeRule.onNodeWithTag("sheet_extensions_store_pill").assertIsDisplayed()
      composeRule.onNodeWithTag("sheet_extensions_row").assertIsDisplayed()
      composeRule.onNodeWithTag("sheet_extension_add_item").assertIsDisplayed()
      composeRule.onNodeWithText("Page Tools").assertIsDisplayed()

      // Must NOT contain "Extensions Store" banner or overflow-only items
      assertEquals(0, composeRule.onAllNodesWithText("Extensions Store").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("Settings").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("History").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("Bookmarks").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("Downloads").fetchSemanticsNodes().size)

      // 8 Page Tools items laid out across 2 aligned 5-column rows
      val row1Tags = listOf("tool_find", "tool_translate", "tool_add_home", "tool_new_tab", "tool_desktop_site")
      val row2Tags = listOf("tool_auto_play", "tool_zoom", "tool_inspect")
      row1Tags.forEach { composeRule.onNodeWithTag(it).assertIsDisplayed() }
      row2Tags.forEach { composeRule.onNodeWithTag(it).assertIsDisplayed() }

      val row1Top = composeRule.onNodeWithTag("tool_find").fetchSemanticsNode().boundsInRoot.top
      val row2Top = composeRule.onNodeWithTag("tool_auto_play").fetchSemanticsNode().boundsInRoot.top
      assertTrue("Row 2 must appear below Row 1", row2Top > row1Top)

      // Extensions Store pill triggers Coming soon toast without crashing
      composeRule.onNodeWithTag("sheet_extensions_store_pill").performClick()
      composeRule.waitForIdle()
      assertEquals("Coming soon", ShadowToast.getTextOfLatestToast())

      // Placeholder page tool triggers Coming soon toast and closes sheet
      composeRule.onNodeWithTag("tool_inspect").performClick()
      composeRule.waitForIdle()
      assertEquals("Coming soon", ShadowToast.getTextOfLatestToast())

      // Reopen sheet -> Find opens Find-in-page bar
      composeRule.onNodeWithTag("bottom_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("tool_find").performClick()
      composeRule.waitForIdle()
      assertTrue(harness.viewModel.uiState.value.findInPageVisible)

      // Reopen sheet -> New Tab creates second tab
      composeRule.onNodeWithTag("bottom_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("tool_new_tab").performClick()
      composeRule.waitForIdle()
      assertEquals(2, harness.viewModel.uiState.value.tabs.size)

      // Reopen sheet -> Scrim dismisses sheet cleanly
      composeRule.onNodeWithTag("bottom_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("bottom_tools_sheet_scrim").performClick()
      composeRule.waitForIdle()
      assertEquals(0, composeRule.onAllNodesWithTag("bottom_tools_sheet").fetchSemanticsNodes().size)
      assertFalse(harness.viewModel.uiState.value.activeTab.desktopMode)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `tapping disabled items or non-clickable areas inside three-dot menu or bottom sheet does not auto-close`() {
    val harness = createHarness()
    try {
      composeRule.setContent {
        ObsidianBrowserTheme {
          BrowserScreen(
            viewModel = harness.viewModel,
            onNavigateToTabs = {},
            onNavigateToBookmarks = {},
            onNavigateToHistory = {},
            onNavigateToDownloads = {},
            onNavigateToSettings = {},
          )
        }
      }
      composeRule.waitForIdle()

      // Home page: Back, Forward, Bookmark, Reload, Share, Find in page are all disabled
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()

      listOf(
        "menu_action_back",
        "menu_action_forward",
        "menu_action_bookmark",
        "menu_action_reload",
        "overflow_menu_action_row",
      ).forEach { tag ->
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
        assertEquals(
          "Menu was dismissed after clicking $tag",
          1,
          composeRule.onAllNodesWithTag("overflow_menu_popup").fetchSemanticsNodes().size,
        )
        composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()
      }

      // Clicking popup padding/border area (not an enabled menu row) keeps menu open
      composeRule.onNodeWithTag("overflow_menu_popup").performTouchInput {
        down(androidx.compose.ui.geometry.Offset(centerX, 2f))
        up()
      }
      composeRule.waitForIdle()
      assertEquals(1, composeRule.onAllNodesWithTag("overflow_menu_popup").fetchSemanticsNodes().size)
      composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()

      listOf("menu_share", "menu_find_in_page").forEach { tag ->
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()
      }

      // Back key dismisses the overflow menu
      pressBackOnTopWindow()
      composeRule.waitForIdle()
      assertEquals(0, composeRule.onAllNodesWithTag("overflow_menu_popup").fetchSemanticsNodes().size)

      // Visiting a site: opening three-dot menu stays open through loading/title/finished updates & animation
      harness.viewModel.loadUrlInActiveTab("https://example.org/article")
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()

      val activeTabId = harness.viewModel.uiState.value.activeTab.id
      harness.viewModel.onProgressChanged(activeTabId, 55)
      harness.viewModel.onTitleChanged(activeTabId, "Example Article")
      harness.viewModel.onPageFinished(
        tabId = activeTabId,
        url = "https://example.org/article",
        title = "Example Article",
        canGoBack = true,
        canGoForward = false,
      )
      composeRule.mainClock.advanceTimeBy(500)
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("overflow_menu_popup").assertIsDisplayed()

      // Outside tap dismisses the overflow Popup cleanly
      tapOutsideTopWindow()
      composeRule.waitForIdle()
      assertEquals(0, composeRule.onAllNodesWithTag("overflow_menu_popup").fetchSemanticsNodes().size)

      // Bottom tools sheet also stays open when tapping non-clickable header/sheet areas
      composeRule.onNodeWithTag("bottom_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("bottom_tools_sheet").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("bottom_tools_sheet").assertIsDisplayed()

      composeRule.onNodeWithTag("bottom_tools_sheet_scrim").performClick()
      composeRule.waitForIdle()
      assertEquals(0, composeRule.onAllNodesWithTag("bottom_tools_sheet").fetchSemanticsNodes().size)
    } finally {
      harness.dispose()
    }
  }

  private fun pressBackOnTopWindow() {
    composeRule.runOnIdle {
      val topWindowView = WindowInspector.getGlobalWindowViews().last()
      val now = SystemClock.uptimeMillis()
      topWindowView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, 0))
      topWindowView.dispatchKeyEvent(KeyEvent(now, now + 10, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0))
    }
  }

  private fun tapOutsideTopWindow() {
    composeRule.runOnIdle {
      val topWindowView = WindowInspector.getGlobalWindowViews().last()
      val now = SystemClock.uptimeMillis()
      val outsideEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_OUTSIDE, -10f, -10f, 0)
      topWindowView.dispatchTouchEvent(outsideEvent)
      outsideEvent.recycle()
    }
  }
}
