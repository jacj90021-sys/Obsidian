package com.example

import android.content.Context
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.ui.AdBlockSettingsScreen
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.theme.ObsidianBrowserTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P13BMediaAndCookiesRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private val testDispatcher = StandardTestDispatcher()

  private fun createViewModelCallbacks(
    shownEvents: MutableList<Pair<View, WebChromeClient.CustomViewCallback>> = mutableListOf(),
    hiddenEvents: AtomicInteger = AtomicInteger(0),
  ): WebViewCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) {}
      override fun onProgressChanged(tabId: String, progress: Int) {}
      override fun onTitleChanged(tabId: String, title: String) {}
      override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onPageError(tabId: String, errorDescription: String) {}
      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
      override fun onDownloadRequested(
        systemDownloadId: Long,
        fileName: String,
        url: String,
        mimeType: String,
        contentLength: Long,
      ) {}
      override fun onShowFileChooser(
        callback: android.webkit.ValueCallback<Array<android.net.Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
      override fun onCustomViewShown(view: View, callback: WebChromeClient.CustomViewCallback) {
        shownEvents.add(view to callback)
      }
      override fun onCustomViewHidden() {
        hiddenEvents.incrementAndGet()
      }
    }

  private data class VmHarness(
    val context: Context,
    val db: BrowserDatabase,
    val prefs: BrowserPreferences,
    val repo: BrowserRepository,
    val controller: WebViewController,
    val store: ViewModelStore,
    val viewModel: BrowserViewModel,
  ) {
    fun dispose() {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      controller.destroyAll()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }

  private fun createVmHarness(useUnconfined: Boolean = true): VmHarness {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val repo = BrowserRepository(db.browserDao(), prefs)
    val controller = WebViewController()
    val store = ViewModelStore()
    val dispatcher = if (useUnconfined) Dispatchers.Unconfined else testDispatcher
    val vm =
      ViewModelProvider(
        store,
        BrowserViewModel.Factory(repo, controller, ioDispatcher = dispatcher),
      )[BrowserViewModel::class.java]
    return VmHarness(context, db, prefs, repo, controller, store, vm)
  }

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

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `third-party cookies default to blocked and obey per-site and subdomain dot-boundary matching`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = WebViewController()
    val recordedCalls = mutableListOf<Pair<WebView, Boolean>>()
    val delegate = controller.thirdPartyCookieApplier
    controller.thirdPartyCookieApplier = { view, allow ->
      recordedCalls.add(view to allow)
      delegate(view, allow)
    }
    val callbacks = createViewModelCallbacks()

    try {
      val webView = controller.getOrCreateWebView(context, "tab-1", BrowserSettings(), false, callbacks)
      assertEquals(listOf(webView to false), recordedCalls)
      assertFalse(controller.isThirdPartyCookiesAllowed("example.com"))

      controller.setThirdPartyCookiePolicies(mapOf("https://Example.COM/watch" to true))

      // Exact + subdomain match at dot boundaries
      assertTrue(controller.isThirdPartyCookiesAllowed("example.com"))
      assertTrue(controller.isThirdPartyCookiesAllowed("m.example.com"))
      assertTrue(controller.isThirdPartyCookiesAllowed("cdn.video.example.com"))

      // Sibling / lookalike domains and invalid inputs remain blocked
      assertFalse(controller.isThirdPartyCookiesAllowed("badexample.com"))
      assertFalse(controller.isThirdPartyCookiesAllowed("example.com.attacker.org"))
      assertFalse(controller.isThirdPartyCookiesAllowed("other.org"))
      assertFalse(controller.isThirdPartyCookiesAllowed(null))
      assertFalse(controller.isThirdPartyCookiesAllowed("com"))

      // IPv4 literals require exact match and do not suffix-match
      controller.setThirdPartyCookiePolicies(mapOf("168.1.1" to true))
      assertFalse(controller.isThirdPartyCookiesAllowed("192.168.1.1"))
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `applySettings does not skip third-party cookie policy when AppliedWebConfig is unchanged`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = WebViewController()
    val recordedCalls = mutableListOf<Pair<WebView, Boolean>>()
    val delegate = controller.thirdPartyCookieApplier
    controller.thirdPartyCookieApplier = { view, allow ->
      recordedCalls.add(view to allow)
      delegate(view, allow)
    }
    val callbacks = createViewModelCallbacks()
    val settings = BrowserSettings()

    try {
      // Create WebView with blocked policy on about:blank
      val webView = controller.getOrCreateWebView(context, "tab-1", settings, false, callbacks)
      assertEquals(false, recordedCalls.last().second)

      // Allow site and load URL -> applyThirdPartyCookiePolicy enables 3P cookies for this WebView
      controller.setThirdPartyCookiePolicies(mapOf("themoviebox.xyz" to true))
      controller.loadUrl("tab-1", "https://themoviebox.xyz/watch")
      assertEquals(webView to true, recordedCalls.last())

      // Calling applySettings again with identical BrowserSettings & desktopMode MUST NOT skip re-applying cookie policy
      val countBeforeReapply = recordedCalls.size
      controller.applySettings("tab-1", webView, settings, desktopMode = false)
      assertEquals(countBeforeReapply + 1, recordedCalls.size)
      assertEquals(
        "applySettings early-return skipped setAcceptThirdPartyCookies!",
        webView to true,
        recordedCalls.last(),
      )

      // Recreating/reusing the WebView for the same tab also re-applies policy cleanly
      val countBeforeReuse = recordedCalls.size
      val reused = controller.getOrCreateWebView(context, "tab-1", settings, false, callbacks)
      assertTrue(recordedCalls.size > countBeforeReuse)
      assertEquals(reused to true, recordedCalls.last())

      // Navigating same reused WebView to a non-allowed site blocks 3P cookies immediately
      controller.loadUrl("tab-1", "https://wikipedia.org/wiki/Main_Page")
      assertEquals(reused to false, recordedCalls.last())

      // Page started/redirect onto an allowed site enables 3P cookies immediately
      Shadows.shadowOf(reused).webViewClient.onPageStarted(reused, "https://sub.themoviebox.xyz/player", null)
      assertEquals(reused to true, recordedCalls.last())

      // Clearing policies updates live WebView back to blocked on main thread
      controller.setThirdPartyCookiePolicies(emptyMap())
      assertEquals(reused to false, recordedCalls.last())
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `third-party cookie policy persists across repository reopen and stays independent of AdBlock exceptions`() =
    runTest(testDispatcher) {
      Dispatchers.setMain(testDispatcher)
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "p13b_cookies_persist_${System.nanoTime()}.db"
      var db =
        Room.databaseBuilder(context, BrowserDatabase::class.java, dbName)
          .allowMainThreadQueries()
          .setQueryExecutor(Runnable::run)
          .setTransactionExecutor(Runnable::run)
          .build()

      try {
        val repo1 = BrowserRepository(db.browserDao(), BrowserPreferences(context))
        assertEquals("themoviebox.xyz", repo1.setSiteThirdPartyCookies("https://TheMovieBox.xyz/video", true))

        // Enabling then restoring AdBlock protection on the same host MUST NOT wipe thirdPartyCookiesAllowed
        repo1.setSiteProtectionException("themoviebox.xyz", protectionEnabled = false)
        assertTrue(repo1.removeSiteProtectionException("themoviebox.xyz"))

        val stored1 = repo1.getSiteProtectionPolicies().single()
        assertEquals("themoviebox.xyz", stored1.hostname)
        assertTrue(stored1.protectionEnabled)
        assertTrue(stored1.thirdPartyCookiesAllowed)
        db.close()

        // Simulate app/WebView restart
        db =
          Room.databaseBuilder(context, BrowserDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        val repo2 = BrowserRepository(db.browserDao(), BrowserPreferences(context))
        val policies = repo2.getSiteProtectionPolicies()
        assertEquals(1, policies.size)
        assertTrue(policies.first().thirdPartyCookiesAllowed)

        val controller2 = WebViewController()
        val appliedAfterRestore = mutableListOf<Pair<WebView, Boolean>>()
        val delegate2 = controller2.thirdPartyCookieApplier
        controller2.thirdPartyCookieApplier = { view, allow ->
          appliedAfterRestore.add(view to allow)
          delegate2(view, allow)
        }
        try {
          controller2.setThirdPartyCookiePolicies(
            policies.filter { it.thirdPartyCookiesAllowed }.associate { it.hostname to true }
          )
          val recreatedWebView =
            controller2.getOrCreateWebView(context, "tab-restored", BrowserSettings(), false, createViewModelCallbacks())
          controller2.loadUrl("tab-restored", "https://cdn.themoviebox.xyz/embed")
          assertEquals(recreatedWebView to true, appliedAfterRestore.last())
        } finally {
          controller2.destroyAll()
        }

        // Disabling 3P cookies when AdBlock protection is default cleans up row
        repo2.setSiteThirdPartyCookies("themoviebox.xyz", false)
        assertTrue(repo2.getSiteProtectionPolicies().isEmpty())
      } finally {
        db.close()
        context.deleteDatabase(dbName)
      }
    }

  @Test
  fun `SiteProtectionDialog third-party cookie toggle updates UI WebView and does not pollute AdBlock exceptions`() {
    val harness = createVmHarness(useUnconfined = true)
    try {
      harness.viewModel.loadUrlInActiveTab("https://player.example.org/watch")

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

      // Open SiteProtectionDialog
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_site_protection").performScrollTo().performClick()
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("third_party_cookies_switch").assertIsOff()
      composeRule.onNodeWithTag("third_party_cookies_switch").performClick()
      waitForUiCondition {
        harness.viewModel.uiState.value.currentSiteThirdPartyCookiesAllowed &&
          harness.controller.isThirdPartyCookiesAllowed("player.example.org")
      }
      composeRule.onNodeWithTag("third_party_cookies_switch").assertIsOn()

      // Toggle back off
      composeRule.onNodeWithTag("third_party_cookies_switch").performClick()
      waitForUiCondition {
        !harness.viewModel.uiState.value.currentSiteThirdPartyCookiesAllowed &&
          !harness.controller.isThirdPartyCookiesAllowed("player.example.org")
      }
      composeRule.onNodeWithTag("third_party_cookies_switch").assertIsOff()
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `AdBlockSettingsScreen does not display third-party-cookie-only policies as AdBlock exceptions`() {
    val harness = createVmHarness(useUnconfined = true)
    try {
      runBlocking { harness.repo.setSiteThirdPartyCookies("video.example.com", true) }

      composeRule.setContent {
        ObsidianBrowserTheme {
          AdBlockSettingsScreen(
            viewModel = harness.viewModel,
            onNavigateBack = {},
            onNavigateToFilterLists = {},
          )
        }
      }
      waitForUiCondition { harness.viewModel.uiState.value.adBlock.siteExceptions.isNotEmpty() }
      composeRule.onNodeWithTag("adblock_settings_list").performScrollToNode(hasTestTag("site_exceptions_empty_state"))
      composeRule.onNodeWithTag("site_exceptions_empty_state").assertIsDisplayed()
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `fullscreen custom view overlay BackHandler priority re-parenting and duplicate callback prevention work`() {
    val harness = createVmHarness(useUnconfined = true)
    try {
      harness.viewModel.loadUrlInActiveTab("https://video.example.com/clip")
      lateinit var backDispatcher: androidx.activity.OnBackPressedDispatcher

      composeRule.setContent {
        backDispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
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

      val webView =
        harness.controller.getOrCreateWebView(
          harness.context,
          harness.viewModel.uiState.value.activeTab.id,
          BrowserSettings(),
          false,
          harness.viewModel,
        )
      val chromeClient = Shadows.shadowOf(webView).webChromeClient
      val callbackCount = AtomicInteger(0)
      val customView = View(harness.context)
      // Pre-attach to a stale container to verify safe re-parenting without IllegalStateException
      val staleParent = FrameLayout(harness.context)
      staleParent.addView(customView)

      lateinit var callback: WebChromeClient.CustomViewCallback
      callback =
        WebChromeClient.CustomViewCallback {
          callbackCount.incrementAndGet()
          // Simulate Chromium WebChromeClient re-entrantly invoking onHideCustomView
          chromeClient.onHideCustomView()
        }

      chromeClient.onShowCustomView(customView, callback)
      composeRule.waitForIdle()

      assertNotNull(harness.viewModel.uiState.value.customView)
      composeRule.onNodeWithTag("fullscreen_custom_view_container").assertIsDisplayed()
      composeRule.onNodeWithTag("fullscreen_custom_view").assertIsDisplayed()

      // Back press exits fullscreen (not page/home navigation) and invokes callback ONCE
      composeRule.runOnUiThread { backDispatcher.onBackPressed() }
      composeRule.waitForIdle()

      assertEquals(1, callbackCount.get())
      assertNull(harness.viewModel.uiState.value.customView)
      assertFalse("Back press during fullscreen must not exit to Home", harness.viewModel.uiState.value.activeTab.isHomePage)
      composeRule.onNodeWithTag("fullscreen_custom_view_container").assertDoesNotExist()

      // WebView-initiated onHideCustomView MUST NOT invoke CustomViewCallback.onCustomViewHidden()
      val webHideCount = AtomicInteger(0)
      val customView2 = View(harness.context)
      chromeClient.onShowCustomView(customView2) { webHideCount.incrementAndGet() }
      composeRule.waitForIdle()
      assertNotNull(harness.viewModel.uiState.value.customView)

      chromeClient.onHideCustomView()
      composeRule.waitForIdle()
      assertEquals(0, webHideCount.get())
      assertNull(harness.viewModel.uiState.value.customView)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `fullscreen cleans up across tab switch active close navigation reload burn crash and store clear`() {
    Dispatchers.setMain(testDispatcher)
    val harness = createVmHarness(useUnconfined = false)
    try {
      runTest(testDispatcher) {
        val vm = harness.viewModel
        advanceUntilIdle()
        vm.loadUrlInActiveTab("https://tab1.example.com")
        val tab1Id = vm.uiState.value.activeTab.id

        fun enterFullscreen(): AtomicInteger {
          val hiddenCalls = AtomicInteger(0)
          vm.onCustomViewShown(View(harness.context)) { hiddenCalls.incrementAndGet() }
          assertNotNull(vm.uiState.value.customView)
          return hiddenCalls
        }

        // 1. Tab switch exits fullscreen
        val switchCalls = enterFullscreen()
        vm.openInNewTab("https://tab2.example.com")
        advanceUntilIdle()
        assertEquals(1, switchCalls.get())
        assertNull(vm.uiState.value.customView)

        val tab2Id = vm.uiState.value.activeTab.id
        vm.selectTab(tab1Id)
        val selectCalls = enterFullscreen()
        vm.selectTab(tab2Id)
        assertEquals(1, selectCalls.get())
        assertNull(vm.uiState.value.customView)

        // 2. Closing a BACKGROUND tab keeps active tab fullscreen
        val bgCloseCalls = enterFullscreen()
        vm.closeTab(tab1Id)
        assertEquals(0, bgCloseCalls.get())
        assertNotNull(vm.uiState.value.customView)

        // Closing the ACTIVE tab exits fullscreen
        vm.closeTab(tab2Id)
        assertEquals(1, bgCloseCalls.get())
        assertNull(vm.uiState.value.customView)

        // 3. Loading a URL / onPageStarted / reload / navigateHome / burn / crash exit fullscreen
        vm.loadUrlInActiveTab("https://nav.example.com")
        val navCalls = enterFullscreen()
        vm.loadUrlInActiveTab("https://other.example.com")
        assertEquals(1, navCalls.get())

        val pageStartedCalls = enterFullscreen()
        vm.onPageStarted(vm.uiState.value.activeTab.id, "https://redirect.example.com")
        assertEquals(1, pageStartedCalls.get())

        val reloadCalls = enterFullscreen()
        vm.reloadOrStop()
        assertEquals(1, reloadCalls.get())

        val homeCalls = enterFullscreen()
        vm.navigateHome()
        assertEquals(1, homeCalls.get())

        vm.loadUrlInActiveTab("https://crash.example.com")
        val crashCalls = enterFullscreen()
        vm.onRendererProcessGone(vm.uiState.value.activeTab.id, didCrash = true)
        assertEquals(1, crashCalls.get())

        vm.loadUrlInActiveTab("https://burn.example.com")
        val burnCalls = enterFullscreen()
        vm.burnAllData(harness.context)
        assertEquals(1, burnCalls.get())

        // 4. ViewModelStore.clear() invokes onCleared() -> cleans up remaining fullscreen cleanly
        val clearCalls = enterFullscreen()
        harness.store.clear()
        advanceUntilIdle()
        assertEquals(1, clearCalls.get())
        assertNull(vm.uiState.value.customView)
      }
    } finally {
      harness.dispose()
    }
  }
}
