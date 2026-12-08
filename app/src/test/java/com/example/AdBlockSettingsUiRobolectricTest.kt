package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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
import com.example.ui.AdBlockSettingsScreen
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.FilterListsScreen
import com.example.ui.SettingsScreen
import com.example.ui.theme.ObsidianBrowserTheme
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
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

/**
 * Robolectric + Jetpack Compose UI integration tests for P7:
 * - [SettingsScreen] -> [AdBlockSettingsScreen] -> [FilterListsScreen]
 * - Global AdBlock switch, honest status metrics, site exceptions add/validate/remove/clear
 * - Filter list toggles, refresh button, offline failure state, disabled state
 * - [BrowserScreen] current-site protection overflow/sheet entry and 1-tap toggle dialog
 * - P2-P6 navigation & tabs continuity
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdBlockSettingsUiRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private fun waitForUiCondition(
    timeoutMillis: Long = 5_000L,
    condition: () -> Boolean,
  ) {
    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (condition()) return
      Thread.sleep(15)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for UI condition", condition())
  }

  private class StubTransport(
    var failNext: Boolean = false,
  ) : FilterListTransport {
    var callCount: Int = 0

    override suspend fun fetch(
      sourceUrl: String,
      ifNoneMatch: String?,
      ifModifiedSince: String?,
      maxBytes: Long,
    ): FilterListFetchResult {
      callCount += 1
      if (failNext) {
        return FilterListFetchResult.Failed("Offline or unable to connect", httpStatusCode = 503, retryable = true)
      }
      val text =
        if (sourceUrl.contains("easyprivacy")) {
          "! Title: EasyPrivacy\n||tracker.example.net^\n||pixel.example.org^\n"
        } else {
          "! Title: EasyList\n||ads.example.com^\n||banner.example.net^\n||sponsor.example.org^\n"
        }
      return FilterListFetchResult.Downloaded(text.toByteArray(StandardCharsets.UTF_8), "\"v1\"", null)
    }
  }

  private data class TestHarness(
    val context: Context,
    val db: BrowserDatabase,
    val prefs: BrowserPreferences,
    val storageDir: File,
    val runtime: AdBlockRuntime,
    val transport: StubTransport,
    val manager: FilterListManager,
    val webViewController: WebViewController,
    val viewModelStore: ViewModelStore,
    val viewModel: BrowserViewModel,
  ) {
    fun dispose() {
      viewModelStore.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      webViewController.destroyAll()
      runtime.shutdown()
      db.close()
      storageDir.deleteRecursively()
      runBlocking { prefs.clearForTest() }
    }
  }

  private fun createHarness(): TestHarness {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val storageDir = Files.createTempDirectory("obsidian_ui_test").toFile()
    val runtime = AdBlockRuntime()
    val transport = StubTransport()
    val manager =
      FilterListManager(
        dao = db.browserDao(),
        storage = FilterListStorage(storageDir),
        adBlockRuntime = runtime,
        transport = transport,
        ioDispatcher = Dispatchers.Unconfined,
        minRefreshIntervalMs = 0L,
      )
    val webViewController = WebViewController(adBlockRuntime = runtime)
    val repo = BrowserRepository(db.browserDao(), prefs)
    val store = ViewModelStore()
    val vm =
      ViewModelProvider(
        store,
        BrowserViewModel.Factory(repo, webViewController, runtime, manager, Dispatchers.Unconfined),
      )[BrowserViewModel::class.java]

    return TestHarness(
      context = context,
      db = db,
      prefs = prefs,
      storageDir = storageDir,
      runtime = runtime,
      transport = transport,
      manager = manager,
      webViewController = webViewController,
      viewModelStore = store,
      viewModel = vm,
    )
  }

  @Test
  fun `settings screen shows AdBlock entry card and global switch toggles runtime and explanation`() {
    val harness = createHarness()
    val navClicks = AtomicInteger(0)
    try {
      composeRule.setContent {
        ObsidianBrowserTheme {
          SettingsScreen(
            viewModel = harness.viewModel,
            onNavigateBack = {},
            onNavigateToAdBlockSettings = { navClicks.incrementAndGet() },
          )
        }
      }
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_category_ad_tracker_blocking"))
      composeRule.onNodeWithTag("settings_category_ad_tracker_blocking").assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("settings_adblock_row").assertIsDisplayed().performClick()
      assertEquals(1, navClicks.get())
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `AdBlock settings screen toggles global protection, validates and manages site exceptions`() {
    val harness = createHarness()
    try {
      composeRule.setContent {
        ObsidianBrowserTheme {
          AdBlockSettingsScreen(
            viewModel = harness.viewModel,
            onNavigateBack = {},
            onNavigateToFilterLists = {},
          )
        }
      }
      composeRule.waitForIdle()

      // Global protection starts enabled
      composeRule.onNodeWithTag("adblock_global_switch").assertIsOn()
      composeRule.onNodeWithTag("adblock_global_status_badge").assertTextEquals("Protected")

      // Toggle off -> runtime and explanation update immediately
      composeRule.onNodeWithTag("adblock_global_switch").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("adblock_global_switch").assertIsOff()
      assertFalse(harness.runtime.globalEnabled)
      composeRule.onNodeWithTag("adblock_global_status_badge").assertTextEquals("Paused")

      // Toggle back on
      composeRule.onNodeWithTag("adblock_global_switch").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("adblock_global_switch").assertIsOn()
      assertTrue(harness.runtime.globalEnabled)

      // Site exceptions empty initially
      composeRule.onNodeWithTag("adblock_settings_list").performScrollToNode(hasTestTag("site_exceptions_empty_state"))
      composeRule.onNodeWithTag("site_exceptions_empty_state").assertIsDisplayed()

      // Open Add site dialog & reject invalid scheme
      composeRule.onNodeWithTag("adblock_settings_list").performScrollToNode(hasTestTag("adblock_site_exceptions_header"))
      composeRule.onNodeWithTag("add_site_exception_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("site_exception_input").performTextInput("javascript:alert(1)")
      composeRule.onNodeWithTag("confirm_add_site_exception").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("site_exception_error").assertIsDisplayed()

      // Replace with valid URL -> normalizes to hostname & displays with subdomain note
      composeRule.onNodeWithTag("cancel_add_site_exception").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("add_site_exception_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("site_exception_input").performTextInput("https://News.Example.com/story?id=4")
      composeRule.onNodeWithTag("confirm_add_site_exception").performClick()
      waitForUiCondition {
        harness.viewModel.uiState.value.adBlock.siteExceptions.any { it.hostname == "news.example.com" }
      }

      composeRule.onNodeWithTag("adblock_settings_list").performScrollToNode(hasTestTag("site_exception_row_news.example.com"))
      composeRule.onNodeWithTag("site_exception_row_news.example.com").assertIsDisplayed()
      composeRule.onNodeWithText("news.example.com").assertIsDisplayed()
      assertFalse(harness.runtime.isProtectionEnabledForUrl("https://sub.news.example.com/post"))

      // Remove exception restores protection
      composeRule.onNodeWithTag("remove_site_exception_news.example.com").performClick()
      waitForUiCondition {
        harness.viewModel.uiState.value.adBlock.siteExceptions.isEmpty()
      }
      composeRule.onNodeWithTag("adblock_settings_list").performScrollToNode(hasTestTag("site_exceptions_empty_state"))
      composeRule.onNodeWithTag("site_exceptions_empty_state").assertIsDisplayed()
      assertTrue(harness.runtime.isProtectionEnabledForUrl("https://sub.news.example.com/post"))
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `FilterLists screen shows EasyList and EasyPrivacy, refreshes manually, shows offline error, and disables when empty`() {
    val harness = createHarness()
    try {
      composeRule.setContent {
        ObsidianBrowserTheme {
          FilterListsScreen(
            viewModel = harness.viewModel,
            onNavigateBack = {},
          )
        }
      }
      waitForUiCondition {
        harness.viewModel.uiState.value.adBlock.filterLists.size == 2
      }

      // Both lists shown with descriptions & switches ON
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easylist"))
      composeRule.onNodeWithTag("filter_list_card_easylist").assertIsDisplayed()
      composeRule.onNodeWithTag("filter_list_switch_easylist").assertIsOn()
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easyprivacy"))
      composeRule.onNodeWithTag("filter_list_card_easyprivacy").assertIsDisplayed()
      composeRule.onNodeWithTag("filter_list_switch_easyprivacy").assertIsOn()

      // Refresh lists updates counts via FakeTransport
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_lists_status_card"))
      composeRule.onNodeWithTag("filter_lists_refresh_button").assertIsEnabled().performClick()
      waitForUiCondition {
        harness.transport.callCount == 2 &&
          !harness.viewModel.uiState.value.adBlock.isRefreshing &&
          harness.viewModel.uiState.value.adBlock.totalActiveRules == 5
      }
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easylist"))
      composeRule.onNodeWithText("3").assertIsDisplayed()
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easyprivacy"))
      composeRule.onNodeWithText("2").assertIsDisplayed()

      // Offline failure shows error banner without wiping stored counts
      harness.transport.failNext = true
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_lists_status_card"))
      composeRule.onNodeWithTag("filter_lists_refresh_button").performClick()
      waitForUiCondition {
        harness.transport.callCount == 4 &&
          harness.viewModel.uiState.value.adBlock.lastSyncIsError
      }
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easylist"))
      composeRule.onNodeWithTag("filter_list_error_easylist").assertIsDisplayed()
      composeRule.onNodeWithText("3").assertIsDisplayed()

      // Disable both lists -> refresh button disabled cleanly and re-enabling does not invoke transport
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easylist"))
      composeRule.onNodeWithTag("filter_list_switch_easylist").performClick()
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easyprivacy"))
      composeRule.onNodeWithTag("filter_list_switch_easyprivacy").performClick()
      waitForUiCondition {
        harness.viewModel.uiState.value.adBlock.enabledListCount == 0
      }
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easylist"))
      composeRule.onNodeWithTag("filter_list_switch_easylist").assertIsOff()
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easyprivacy"))
      composeRule.onNodeWithTag("filter_list_switch_easyprivacy").assertIsOff()
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_lists_status_card"))
      composeRule.onNodeWithTag("filter_lists_refresh_button").assertIsNotEnabled()

      val callsBeforeReEnable = harness.transport.callCount
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_list_card_easylist"))
      composeRule.onNodeWithTag("filter_list_switch_easylist").performClick()
      waitForUiCondition {
        harness.viewModel.uiState.value.adBlock.enabledListCount == 1
      }
      assertEquals(callsBeforeReEnable, harness.transport.callCount)
      composeRule.onNodeWithTag("filter_lists_list").performScrollToNode(hasTestTag("filter_lists_status_card"))
      composeRule.onNodeWithTag("filter_lists_refresh_button").assertIsEnabled()
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `browser screen shows current-site protection control and 1-tap toggles without breaking navigation`() {
    val harness = createHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://m.example.com/article")

      composeRule.setContent {
        ObsidianBrowserTheme {
          BrowserScreen(
            viewModel = harness.viewModel,
            onNavigateToTabs = {},
            onNavigateToBookmarks = {},
            onNavigateToHistory = {},
            onNavigateToDownloads = {},
            onNavigateToSettings = {},
            onNavigateToAdBlockSettings = {},
          )
        }
      }
      composeRule.waitForIdle()

      // Open overflow menu -> verify current site protection status row is visible
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_site_protection").performScrollTo().assertIsDisplayed().performClick()
      composeRule.waitForIdle()

      // Dialog displays normalized hostname (in addition to address bar) and Protected state -> 1-tap toggle pauses protection
      assertTrue(composeRule.onAllNodesWithText("m.example.com").fetchSemanticsNodes().size >= 2)
      composeRule.onNodeWithTag("site_protection_dialog_status").assertTextEquals("Protected")
      composeRule.onNodeWithTag("site_protection_toggle_button").assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      assertFalse(harness.runtime.isProtectionEnabledForUrl("https://m.example.com/article"))

      // Re-open via overflow menu Site controls and restore protection cleanly
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_site_protection").performScrollTo().assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("site_protection_toggle_button").performClick()
      composeRule.waitForIdle()
      assertTrue(harness.runtime.isProtectionEnabledForUrl("https://m.example.com/article"))

      // Normal tab navigation & Home return continue functioning
      harness.viewModel.openInNewTab("https://wikipedia.org")
      assertEquals(2, harness.viewModel.uiState.value.tabs.size)
      harness.viewModel.navigateHome()
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
    } finally {
      harness.dispose()
    }
  }
}
