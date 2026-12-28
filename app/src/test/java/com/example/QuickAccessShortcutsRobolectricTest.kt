package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.QuickAccessDefaults
import com.example.data.QuickAccessKind
import com.example.data.QuickAccessShortcut
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockRuntime
import com.example.ui.BrowserViewModel
import com.example.ui.HomePageContent
import com.example.ui.theme.ObsidianBrowserTheme
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class QuickAccessShortcutsRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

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

  @Test
  fun defaults_unlimitedAdd_reorder_remove_and_persistence() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java).allowMainThreadQueries().build()
    val prefs = BrowserPreferences(context)
    try {
      prefs.clearForTest()
      val repo = BrowserRepository(db.browserDao(), prefs)

      // 1. Default items for new users: Bookmarks, History, Downloads
      val defaults = repo.settings.first().quickAccessShortcuts
      assertEquals(listOf("Bookmarks", "History", "Downloads"), defaults.map { it.title })
      assertEquals(
        listOf(QuickAccessKind.BOOKMARKS, QuickAccessKind.HISTORY, QuickAccessKind.DOWNLOADS),
        defaults.map { it.kind },
      )

      // 2. Unlimited additions (add 7 more -> 10 total)
      (1..7).forEach { idx ->
        repo.addQuickAccessShortcut("Site $idx", "https://site$idx.example.com")
      }
      val afterAdd = BrowserPreferences(context).settingsFlow.first().quickAccessShortcuts
      assertEquals(10, afterAdd.size)
      assertEquals("Site 7", afterAdd.last().title)

      // 3. Reordering persists
      val downloadsId = QuickAccessDefaults.ID_DOWNLOADS
      repo.moveQuickAccessShortcut(downloadsId, -1)
      val afterMove = BrowserPreferences(context).settingsFlow.first().quickAccessShortcuts
      assertEquals(listOf("Bookmarks", "Downloads", "History"), afterMove.take(3).map { it.title })

      // 4. Deleting persists (including removing everything without re-seeding defaults)
      afterMove.forEach { repo.deleteQuickAccessShortcut(it.id) }
      val afterClear = BrowserPreferences(context).settingsFlow.first().quickAccessShortcuts
      assertTrue(afterClear.isEmpty())

      // 5. Existing saved customizations are preserved on decode
      val custom =
        listOf(
          QuickAccessShortcut("c1", "Docs", "https://docs.example.com", QuickAccessKind.WEBSITE),
          QuickAccessShortcut("c2", "History", "obsidian://history", QuickAccessKind.HISTORY),
        )
      prefs.setQuickAccessShortcuts(custom)
      assertEquals(custom, BrowserPreferences(context).settingsFlow.first().quickAccessShortcuts)
    } finally {
      prefs.clearForTest()
      db.close()
    }
  }

  @Test
  fun ui_horizontalScroll_addButton_longPressReorderAndRemove_withoutEditButton() {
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

    var downloadsClicked = false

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
            quickAccessShortcuts = state.settings.quickAccessShortcuts,
            onDownloadsClick = { downloadsClicked = true },
            onAddQuickAccessClick = {},
            onDeleteQuickAccess = vm::deleteQuickAccessShortcut,
            onMoveQuickAccess = vm::moveQuickAccessShortcut,
          )
        }
      }

      waitForCondition { vm.uiState.value.settings.quickAccessShortcuts.size == 3 }
      composeRule.onNodeWithTag("quick_access_scroll_row").assertIsDisplayed()
      composeRule.onNodeWithTag("nav_strip_bookmarks").assertIsDisplayed()
      composeRule.onNodeWithTag("nav_strip_history").assertIsDisplayed()
      composeRule.onNodeWithTag("nav_strip_downloads").assertIsDisplayed()
      composeRule.onNodeWithTag("nav_strip_add_button").assertIsDisplayed()

      // Tap Downloads triggers callback
      composeRule.onNodeWithTag("nav_strip_downloads").performClick()
      assertTrue(downloadsClicked)

      // Add extra items and scroll horizontally to reach them
      (1..4).forEach { idx ->
        vm.addQuickAccessShortcut("Extra $idx", "https://extra$idx.example.com")
      }
      waitForCondition { vm.uiState.value.settings.quickAccessShortcuts.size == 7 }
      val lastItem = vm.uiState.value.settings.quickAccessShortcuts.last()
      composeRule
        .onNodeWithTag("quick_access_scroll_row")
        .performScrollToNode(hasTestTag("nav_strip_custom_${lastItem.id}"))
      composeRule.onNodeWithTag("nav_strip_custom_${lastItem.id}").assertIsDisplayed()

      // Long-press shows Move earlier / Move later / Remove, with NO Edit button
      composeRule
        .onNodeWithTag("nav_strip_custom_${lastItem.id}")
        .performTouchInput { longClick() }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("quick_access_options_dialog").assertIsDisplayed()
      composeRule.onNodeWithText(context.getString(R.string.edit_shortcut)).assertDoesNotExist()
      composeRule.onNodeWithTag("quick_access_option_move_earlier").performClick()
      waitForCondition {
        vm.uiState.value.settings.quickAccessShortcuts[5].id == lastItem.id
      }

      // Long-press again and remove
      composeRule
        .onNodeWithTag("nav_strip_custom_${lastItem.id}")
        .performTouchInput { longClick() }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("quick_access_option_remove").performClick()
      waitForCondition {
        vm.uiState.value.settings.quickAccessShortcuts.size == 6 &&
          vm.uiState.value.settings.quickAccessShortcuts.none { it.id == lastItem.id }
      }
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
