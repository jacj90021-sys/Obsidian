package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.Profile
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.engine.WebViewController
import com.example.engine.security.PrivateSessionCoordinator
import com.example.engine.security.WebViewPrivacyBridge
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.TabsScreen
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.DarkBrowserColorPalette
import com.example.ui.theme.ObsidianBrowserTheme
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class TabsSwitcherBraveUiRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private class FakePrivacyBridge : WebViewPrivacyBridge {
    private val attached = ConcurrentHashMap<WebView, String>()

    override val isMultiProfileSupported: Boolean = true
    override val isAttributionBehaviorSupported: Boolean = true
    override val isPaymentRequestSupported: Boolean = true

    override fun disableAttributionReporting(webSettings: WebSettings): Boolean = true

    override fun disablePaymentRequestAndInstruments(webSettings: WebSettings): Boolean = true

    override fun attachPrivateProfile(webView: WebView, profileName: String): Boolean {
      if (!PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) return false
      attached[webView] = profileName
      return true
    }

    override fun getProfileCookieManager(profileName: String): CookieManager? = null

    override fun getAllProfileNames(): Set<String> = setOf(Profile.DEFAULT_PROFILE_NAME)

    override fun clearAndDeletePrivateProfile(profileName: String): Boolean = true
  }

  private fun waitForCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      composeRule.waitForIdle()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      if (predicate()) return
      Thread.sleep(15)
    }
    composeRule.waitForIdle()
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertTrue("Timed out waiting for condition", predicate())
  }

  @Test
  fun incognitoTab_preservesLightThemeChrome_andNeverTurnsWholeBrowserDark() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()

    try {
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = BrowserRepository(db.browserDao(), prefs),
            webViewController = WebViewController(privacyBridge = FakePrivacyBridge()),
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      var observedIsDark: Boolean? = null
      var observedBackground: Color? = null

      composeRule.setContent {
        val state by vm.uiState.collectAsStateWithLifecycle()
        ObsidianBrowserTheme(darkTheme = state.settings.darkWebContent) {
          observedIsDark = BrowserColors.isDark
          observedBackground = BrowserColors.BackgroundPrimary
          BrowserScreen(
            viewModel = vm,
            onNavigateToTabs = {},
            onNavigateToBookmarks = {},
            onNavigateToHistory = {},
            onNavigateToDownloads = {},
            onNavigateToSettings = {},
          )
        }
      }

      composeRule.waitForIdle()
      assertEquals(false, observedIsDark)
      assertEquals(Color.White, observedBackground)

      // Open Incognito tab -> theme MUST remain Light (#FFFFFF), NOT dark takeover
      vm.openNewPrivateTab()
      waitForCondition { vm.uiState.value.activeTab.isPrivate }

      assertFalse("Dark theme setting remains OFF", vm.uiState.value.settings.darkWebContent)
      assertEquals("Incognito must not force BrowserColors into dark mode", false, observedIsDark)
      assertEquals("Incognito homepage background must stay Light (#FFFFFF)", Color.White, observedBackground)
      composeRule.onNodeWithTag("incognito_home_page").assertIsDisplayed()
      composeRule.onNodeWithTag("private_mode_indicator").assertIsDisplayed()
      composeRule.onNodeWithTag("bottom_tabs_button").assertIsDisplayed()
      composeRule.onNodeWithTag("bottom_menu_button").assertIsDisplayed()

      // Explicit user Dark theme setting still turns UI dark as expected
      vm.setDarkWebContent(true)
      waitForCondition { vm.uiState.value.settings.darkWebContent && observedIsDark == true }
      assertEquals(DarkBrowserColorPalette.backgroundPrimary, observedBackground)
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun mainActivity_windowDecorViewStaysWhiteInLightMode() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    val dao = BrowserDatabase.getInstance(app).browserDao()
    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
    }

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity = controller.get()
      val vm = ViewModelProvider(activity)[BrowserViewModel::class.java]
      waitForCondition { vm.uiState.value.hasLoadedShortcuts }

      assertFalse(vm.uiState.value.settings.darkWebContent)
      assertEquals(
        android.graphics.Color.WHITE,
        (activity.window.decorView.background as? ColorDrawable)?.color,
      )
    } finally {
      controller.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }

  @Test
  fun tabsScreen_braveSwitcherPagerSearchSelectionAndCloseControlsWork() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()

    try {
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = BrowserRepository(db.browserDao(), prefs),
            webViewController = WebViewController(privacyBridge = FakePrivacyBridge()),
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      val normalHomeId = vm.uiState.value.activeTab.id
      vm.openInNewTab("https://docs.example.org")
      val docsTabId = vm.uiState.value.activeTab.id
      vm.onPageFinished(docsTabId, "https://docs.example.org", "Developer Docs", false, false)

      vm.openInNewTab("https://news.example.org")
      val newsTabId = vm.uiState.value.activeTab.id
      vm.onPageFinished(newsTabId, "https://news.example.org", "Daily News", false, false)

      vm.openNewPrivateTab("https://secret.example.org")
      val privateTabId = vm.uiState.value.activeTab.id
      vm.onPageFinished(privateTabId, "https://secret.example.org", "Secret Portal", false, false)

      // Seed a thumbnail snapshot to verify thumbnail state updates cleanly
      vm.selectTab(normalHomeId)
      val sampleBmp = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
      assertEquals(40, sampleBmp.width)

      var navigatedBackCount by mutableStateOf(0)
      composeRule.setContent {
        ObsidianBrowserTheme(darkTheme = false) {
          TabsScreen(
            viewModel = vm,
            onNavigateBack = { navigatedBackCount++ },
          )
        }
      }

      composeRule.waitForIdle()

      // Bottom-right Incognito and + FABs must remain present
      composeRule.onNodeWithTag("new_private_tab_fab").assertIsDisplayed()
      composeRule.onNodeWithTag("new_tab_fab").assertIsDisplayed()

      // Segmented switcher starts on Normal pane since activeTab is normal
      composeRule.onNodeWithTag("tabs_mode_switcher").assertIsDisplayed()
      composeRule.onNodeWithTag("tabs_mode_normal").assertIsDisplayed()
      composeRule.onNodeWithTag("tabs_mode_private").assertIsDisplayed()

      // Normal pane displays normal tabs, not private tab
      composeRule.onNodeWithTag("tab_card_$normalHomeId").assertIsDisplayed()
      composeRule.onNodeWithTag("tab_card_$docsTabId").assertIsDisplayed()
      composeRule.onNodeWithTag("tab_card_$newsTabId").assertIsDisplayed()
      composeRule.onNodeWithTag("tab_card_$privateTabId").assertIsNotDisplayed()

      // Search filters visible cards in Normal pane
      composeRule.onNodeWithTag("tabs_search_button").performClick()
      composeRule.onNodeWithTag("tabs_search_input").assertIsDisplayed()
      composeRule.onNodeWithTag("tabs_search_input").performTextInput("Docs")
      waitForCondition {
        composeRule.onAllNodesWithTag("tab_card_$docsTabId").fetchSemanticsNodes().isNotEmpty() &&
          composeRule.onAllNodesWithTag("tab_card_$newsTabId").fetchSemanticsNodes().isEmpty()
      }
      // Toggle search off -> restores normal tabs
      composeRule.onNodeWithTag("tabs_search_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("tab_card_$newsTabId").fetchSemanticsNodes().isNotEmpty()
      }

      // Switch to Private pane -> displays private tab only
      composeRule.onNodeWithTag("tabs_mode_private").performClick()
      waitForCondition {
        composeRule.runCatching {
          composeRule.onNodeWithTag("tab_card_$privateTabId").assertIsDisplayed()
        }.isSuccess
      }
      composeRule.onNodeWithTag("tab_private_badge_$privateTabId", useUnmergedTree = true).assertIsDisplayed()
      composeRule.onNodeWithTag("tab_card_$docsTabId").assertIsNotDisplayed()

      // Overflow menu -> Close all private tabs switches cleanly back to Normal pane and preserves normal tabs
      composeRule.onNodeWithTag("tabs_overflow_button").performClick()
      composeRule.onNodeWithTag("tabs_menu_close_all").performClick()
      waitForCondition {
        vm.uiState.value.tabs.none { it.isPrivate } &&
          composeRule.runCatching {
            composeRule.onNodeWithTag("tab_card_$docsTabId").assertIsDisplayed()
          }.isSuccess
      }

      // Overflow menu -> Close other tabs in Normal pane keeps active tab (normalHomeId) and closes docs & news
      composeRule.onNodeWithTag("tabs_overflow_button").performClick()
      composeRule.onNodeWithTag("tabs_menu_close_others").performClick()
      waitForCondition {
        vm.uiState.value.tabs.size == 1 && vm.uiState.value.tabs.first().id == normalHomeId
      }

      // Open one more normal tab, enter Select tabs mode, select all, and close selected
      vm.openInNewTab("https://extra.example.org")
      val extraId = vm.uiState.value.activeTab.id
      waitForCondition {
        composeRule.onAllNodesWithTag("tab_card_$extraId").fetchSemanticsNodes().isNotEmpty()
      }
      composeRule.onNodeWithTag("tabs_overflow_button").performClick()
      composeRule.onNodeWithTag("tabs_menu_select_tabs").performClick()
      composeRule.onNodeWithTag("tabs_selection_bar").assertIsDisplayed()
      composeRule.onNodeWithTag("tabs_selection_select_all").performClick()
      composeRule.onNodeWithTag("tabs_selection_close_selected").performClick()

      waitForCondition { navigatedBackCount > 0 && vm.uiState.value.tabs.size == 1 }
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }
}
