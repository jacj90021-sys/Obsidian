package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.ui.HomePageContent
import com.example.ui.theme.ObsidianBrowserTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  @Test
  fun `app name matches Obsidian`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Obsidian", appName)
  }

  @Test
  fun `default shortcuts seed in exact reference order`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java).allowMainThreadQueries().build()
    try {
      val prefs = BrowserPreferences(context)
      val repository = BrowserRepository(db.browserDao(), prefs)
      repository.ensureDefaultShortcuts()
      val shortcuts = repository.shortcuts.first()
      assertEquals(
        listOf("Google", "YouTube", "Wikipedia", "GitHub", "Amazon", "Reddit", "Maps"),
        shortcuts.map { it.title },
      )
      assertTrue(repository.toggleBookmark("GitHub", "https://github.com"))
      assertEquals(1, repository.bookmarks.first().size)
    } finally {
      db.close()
    }
  }

  @Test
  fun `homepage renders nav strip and all eight shortcut tiles without forbidden labels`() {
    val shortcuts = BrowserRepository.defaultShortcuts()
    composeRule.setContent {
      ObsidianBrowserTheme {
        HomePageContent(
          shortcuts = shortcuts,
          onShortcutClick = {},
          onOpenInNewTab = {},
          onDeleteShortcut = {},
          onAddShortcutClick = {},
          onBookmarksClick = {},
          onHistoryClick = {},
        )
      }
    }
    composeRule.waitForIdle()

    composeRule.onNodeWithTag("nav_strip_bookmarks").assertIsDisplayed()
    composeRule.onNodeWithTag("nav_strip_history").assertIsDisplayed()
    composeRule.onNodeWithTag("nav_strip_add_button").assertIsDisplayed()

    listOf("Google", "YouTube", "Wikipedia", "GitHub", "Amazon", "Reddit", "Maps", "Add").forEach { label ->
      composeRule.onNodeWithText(label).assertIsDisplayed()
    }
    composeRule.onNodeWithText("Speed Dial").assertDoesNotExist()
    composeRule.onNodeWithText("New Tab").assertDoesNotExist()
  }

  @Test
  fun `renderer process termination recovers gracefully without crash loop`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val store = androidx.lifecycle.ViewModelStore()
    try {
      val repository = BrowserRepository(db.browserDao(), BrowserPreferences(context))
      val controller = com.example.engine.WebViewController()
      val viewModel =
        androidx.lifecycle.ViewModelProvider(
          store,
          com.example.ui.BrowserViewModel.Factory(
            repository = repository,
            webViewController = controller,
            ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
          ),
        )[com.example.ui.BrowserViewModel::class.java]

      viewModel.loadUrlInActiveTab("https://example.com")
      val initialTab = viewModel.uiState.value.activeTab

      // First crash increments webViewGeneration to auto-recover
      viewModel.onRendererProcessGone(initialTab.id, didCrash = true)
      val firstRecovery = viewModel.uiState.value.activeTab
      assertEquals(1, firstRecovery.webViewGeneration)
      assertEquals(null, firstRecovery.errorMessage)

      // Repeated crash shows recovery error UI instead of crash looping
      viewModel.onRendererProcessGone(initialTab.id, didCrash = true)
      val secondRecovery = viewModel.uiState.value.activeTab
      assertEquals(2, secondRecovery.webViewGeneration)
      assertTrue(secondRecovery.errorMessage != null)

      // Tapping retry clears error and bumps generation for fresh WebView
      viewModel.reloadOrStop()
      val afterRetry = viewModel.uiState.value.activeTab
      assertEquals(3, afterRetry.webViewGeneration)
      assertEquals(null, afterRetry.errorMessage)
    } finally {
      store.clear()
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      db.close()
    }
  }
}
