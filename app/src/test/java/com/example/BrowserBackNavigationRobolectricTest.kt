package com.example

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.WebBackForwardList
import android.webkit.WebHistoryItem
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockRuntime
import com.example.ui.BrowserViewModel
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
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
class BrowserBackNavigationRobolectricTest {

  @get:Rule val composeRule = createEmptyComposeRule()

  private class FakeHistoryItem(
    private val itemUrl: String,
    private val itemOriginalUrl: String = itemUrl,
    private val itemTitle: String = itemUrl,
  ) : WebHistoryItem() {
    override fun getUrl(): String = itemUrl
    override fun getOriginalUrl(): String = itemOriginalUrl
    override fun getTitle(): String = itemTitle
    override fun getFavicon(): Bitmap? = null
    override fun clone(): WebHistoryItem = FakeHistoryItem(itemUrl, itemOriginalUrl, itemTitle)
  }

  private class FakeBackForwardList(
    private val items: List<String>,
    private val current: Int,
  ) : WebBackForwardList() {
    override fun getCurrentItem(): WebHistoryItem? = getItemAtIndex(current)
    override fun getCurrentIndex(): Int = current
    override fun getItemAtIndex(index: Int): WebHistoryItem? =
      items.getOrNull(index)?.let { FakeHistoryItem(it) }
    override fun getSize(): Int = items.size
    override fun clone(): WebBackForwardList = FakeBackForwardList(items, current)
  }

  private class RecordingWebView(context: Context) : WebView(context) {
    var historyUrls: MutableList<String> = mutableListOf()
    var historyIndex: Int = -1
    var forceCanGoBack: Boolean? = null
    var goBackCalls: Int = 0
    var goForwardCalls: Int = 0
    var destroyedCalled: Boolean = false

    override fun getUrl(): String? = historyUrls.getOrNull(historyIndex)

    override fun canGoBack(): Boolean = forceCanGoBack ?: (historyIndex > 0)

    override fun canGoForward(): Boolean = historyIndex in 0 until historyUrls.lastIndex

    override fun canGoBackOrForward(steps: Int): Boolean =
      (historyIndex + steps) in 0 until historyUrls.size

    override fun copyBackForwardList(): WebBackForwardList =
      FakeBackForwardList(historyUrls.toList(), historyIndex)

    override fun goBack() {
      goBackCalls++
      if (historyIndex > 0) historyIndex--
    }

    override fun goForward() {
      goForwardCalls++
      if (historyIndex < historyUrls.lastIndex) historyIndex++
    }

    override fun goBackOrForward(steps: Int) {
      val target = historyIndex + steps
      if (target in 0 until historyUrls.size) {
        if (steps < 0) goBackCalls++ else if (steps > 0) goForwardCalls++
        historyIndex = target
      }
    }

    override fun clearHistory() {
      val current = historyUrls.getOrNull(historyIndex)
      historyUrls = if (current != null) mutableListOf(current) else mutableListOf()
      historyIndex = if (historyUrls.isEmpty()) -1 else 0
    }

    override fun destroy() {
      destroyedCalled = true
      super.destroy()
    }
  }

  private class BackNavHarness {
    val context: Context = ApplicationProvider.getApplicationContext()
    val db: BrowserDatabase =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    val runtime = AdBlockRuntime()
    val controller = WebViewController(adBlockRuntime = runtime)
    val store = ViewModelStore()
    val viewModel: BrowserViewModel

    init {
      runBlocking { prefs.clearForTest() }
      val repo = BrowserRepository(db.browserDao(), prefs)
      viewModel =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = controller,
            adBlockRuntime = runtime,
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]
    }

    fun attachRecordedWebView(tabId: String, initialUrls: List<String>): RecordingWebView {
      val created = controller.getOrCreateWebView(
        context = context,
        tabId = tabId,
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = viewModel,
        isPrivate = false,
      )
      // Swap internal WebView reference via Reflection-free test setup:
      // Instead, register directly through destroy + getOrCreateWebView? No, webViews is private,
      // so let's verify real WebView + ShadowWebView AND WebViewController directly if needed.
      return RecordingWebView(context).also {
        it.historyUrls = initialUrls.toMutableList()
        it.historyIndex = initialUrls.lastIndex
        created.destroy()
      }
    }

    fun dispose() {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      controller.destroyAll()
      runtime.shutdown()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Suppress("UNCHECKED_CAST")
  private fun installCustomWebView(
    controller: WebViewController,
    tabId: String,
    customWebView: WebView,
  ) {
    // Initialize normal WebView entry first so callbacks/floors/touch listeners can be copied or verified
    val field = WebViewController::class.java.getDeclaredField("webViews")
    field.isAccessible = true
    val map = field.get(controller) as MutableMap<String, WebView>
    val previous = map.put(tabId, customWebView)
    previous?.destroy()
  }

  @Test
  fun `initial redirect chain on first visit returns straight to Home on single back press`() {
    val harness = BackNavHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://google.com")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      val realWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val rec = RecordingWebView(harness.context)
      rec.historyUrls = mutableListOf("about:blank", "https://google.com/", "https://www.google.com/")
      rec.historyIndex = 2
      installCustomWebView(harness.controller, tabId, rec)

      // Landing on www.google.com after initial redirects without user interaction advances landing floor
      realWebView.webViewClient.onPageStarted(rec, "https://www.google.com/", null)
      realWebView.webViewClient.onPageFinished(rec, "https://www.google.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      assertFalse(
        "Landing after initial redirect must not show in-page Back",
        harness.viewModel.uiState.value.activeTab.canGoBack,
      )

      // Single back press must return directly to Home instead of reloading google.com
      assertTrue(harness.viewModel.goBack())
      assertEquals(0, rec.goBackCalls)
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
      assertTrue(rec.destroyedCalled)
      assertFalse(harness.controller.hasWebView(tabId))
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `returning to Home clears WebView history so next fresh visit goes straight back to Home`() {
    val harness = BackNavHarness()
    try {
      // 1. Visit Google, then YouTube
      harness.viewModel.loadUrlInActiveTab("https://www.google.com")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      val firstRealWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val rec1 = RecordingWebView(harness.context)
      rec1.historyUrls = mutableListOf("https://www.google.com/")
      rec1.historyIndex = 0
      installCustomWebView(harness.controller, tabId, rec1)

      firstRealWebView.webViewClient.onPageFinished(rec1, "https://www.google.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      // Navigate to YouTube from Google
      harness.viewModel.loadUrlInActiveTab("https://m.youtube.com")
      rec1.historyUrls.add("https://m.youtube.com/")
      rec1.historyIndex = 1
      firstRealWebView.webViewClient.onPageFinished(rec1, "https://m.youtube.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertTrue(harness.viewModel.uiState.value.activeTab.canGoBack)

      // 2. Back #1 -> returns to Google; Back #2 -> returns to Home
      assertTrue(harness.viewModel.goBack())
      assertEquals(1, rec1.goBackCalls)
      assertEquals("https://www.google.com/", rec1.url)
      firstRealWebView.webViewClient.onPageFinished(rec1, "https://www.google.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertFalse(harness.viewModel.uiState.value.activeTab.isHomePage)

      assertTrue(harness.viewModel.goBack())
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
      assertTrue(rec1.destroyedCalled)
      assertFalse(harness.controller.hasWebView(tabId))
      val genAfterHome = harness.viewModel.uiState.value.activeTab.webViewGeneration
      assertTrue(genAfterHome >= 1)

      // 3. Fresh attempt from Home: visit YouTube alone -> Back once goes straight to Home (not Google)
      harness.viewModel.loadUrlInActiveTab("https://m.youtube.com")
      val secondRealWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      assertNotSame(firstRealWebView, secondRealWebView)

      val rec2 = RecordingWebView(harness.context)
      rec2.historyUrls = mutableListOf("https://m.youtube.com/")
      rec2.historyIndex = 0
      installCustomWebView(harness.controller, tabId, rec2)
      secondRealWebView.webViewClient.onPageFinished(rec2, "https://m.youtube.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      assertFalse(harness.viewModel.uiState.value.activeTab.canGoBack)
      assertTrue(harness.viewModel.goBack())
      assertEquals(0, rec2.goBackCalls)
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `user interaction on landing page preserves in-page back navigation while skipping about_blank`() {
    val harness = BackNavHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://www.google.com")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      val realWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val rec = RecordingWebView(harness.context)
      rec.historyUrls = mutableListOf("about:blank", "https://www.google.com/")
      rec.historyIndex = 1
      installCustomWebView(harness.controller, tabId, rec)

      realWebView.webViewClient.onPageFinished(rec, "https://www.google.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertFalse(harness.viewModel.uiState.value.activeTab.canGoBack)

      // Simulate user touching the page and performing a search navigation
      val now = SystemClock.uptimeMillis()
      val downEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 100f, 100f, 0)
      realWebView.dispatchTouchEvent(downEvent)
      downEvent.recycle()

      rec.historyUrls.add("https://www.google.com/search?q=obsidian")
      rec.historyIndex = 2
      realWebView.webViewClient.onPageFinished(rec, "https://www.google.com/search?q=obsidian")
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertTrue(harness.viewModel.uiState.value.activeTab.canGoBack)

      // Back #1 returns to Google landing page
      assertTrue(harness.viewModel.goBack())
      assertEquals(1, rec.goBackCalls)
      assertEquals("https://www.google.com/", rec.url)
      realWebView.webViewClient.onPageFinished(rec, "https://www.google.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertFalse(harness.viewModel.uiState.value.activeTab.isHomePage)

      // Back #2 skips about:blank at index 0 and returns straight to Home
      assertTrue(harness.viewModel.goBack())
      assertEquals(1, rec.goBackCalls)
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `empty back-forward list with user interaction still returns straight to Home`() {
    val harness = BackNavHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://example.com")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      val realWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val rec = RecordingWebView(harness.context)
      rec.historyUrls = mutableListOf()
      rec.historyIndex = -1
      rec.forceCanGoBack = true
      installCustomWebView(harness.controller, tabId, rec)

      // Even if user touched the WebView and WebView.canGoBack() falsely returns true with empty list,
      // controller.goBack must return false and ViewModel.goBack must return Home.
      val now = SystemClock.uptimeMillis()
      val downEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 50f, 50f, 0)
      realWebView.dispatchTouchEvent(downEvent)
      downEvent.recycle()

      assertFalse(harness.controller.goBack(tabId))
      assertTrue(harness.viewModel.goBack(dismissEditingOnly = false))
      assertEquals(0, rec.goBackCalls)
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
      assertTrue(rec.destroyedCalled)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `explicit UI arrow back dismisses editing and error state while navigating back`() {
    val harness = BackNavHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://www.google.com")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      val realWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val rec = RecordingWebView(harness.context)
      rec.historyUrls = mutableListOf("https://www.google.com/")
      rec.historyIndex = 0
      installCustomWebView(harness.controller, tabId, rec)

      realWebView.webViewClient.onPageFinished(rec, "https://www.google.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      // Simulate user tapping a link on google.com that triggers a broken page
      val now = SystemClock.uptimeMillis()
      val downEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 80f, 80f, 0)
      realWebView.dispatchTouchEvent(downEvent)
      downEvent.recycle()

      rec.historyUrls.add("https://www.google.com/broken")
      rec.historyIndex = 1
      realWebView.webViewClient.onPageFinished(rec, "https://www.google.com/broken")
      harness.viewModel.onPageError(tabId, "Network error")
      harness.viewModel.onAddressFocusChanged(true)
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertTrue(harness.viewModel.uiState.value.isEditingAddress)
      assertEquals("Network error", harness.viewModel.uiState.value.activeTab.errorMessage)

      // Toolbar/menu arrow back passes dismissEditingOnly = false:
      // clears editing, clears errorMessage, and performs back navigation in one tap.
      assertTrue(harness.viewModel.goBack(dismissEditingOnly = false))
      assertFalse(harness.viewModel.uiState.value.isEditingAddress)
      assertNull(harness.viewModel.uiState.value.activeTab.errorMessage)
      assertEquals(1, rec.goBackCalls)
      assertEquals("https://www.google.com/", rec.url)

      // Second tap with find-in-page open dismisses find bar and navigates all the way to Home.
      harness.viewModel.openFindInPage()
      assertTrue(harness.viewModel.uiState.value.findInPageVisible)
      assertTrue(harness.viewModel.goBack(dismissEditingOnly = false))
      assertFalse(harness.viewModel.uiState.value.findInPageVisible)
      assertTrue(harness.viewModel.uiState.value.activeTab.isHomePage)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `repeated non-crash renderer kills stop looping and clear stale navigation state`() {
    val harness = BackNavHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://example.com/app")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      harness.viewModel.onNavigationStateChanged(tabId, canGoBack = true, canGoForward = true)

      harness.viewModel.onRendererProcessGone(tabId, didCrash = false)
      val afterFirst = harness.viewModel.uiState.value.activeTab
      assertFalse(afterFirst.canGoBack)
      assertFalse(afterFirst.canGoForward)
      assertEquals(1, afterFirst.webViewGeneration)
      assertNull(afterFirst.errorMessage)

      harness.viewModel.onRendererProcessGone(tabId, didCrash = false)
      val afterSecond = harness.viewModel.uiState.value.activeTab
      assertFalse(afterSecond.canGoBack)
      assertFalse(afterSecond.canGoForward)
      assertEquals(2, afterSecond.webViewGeneration)
      assertTrue(afterSecond.errorMessage != null)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `SPA doUpdateVisitedHistory updates active tab url and back availability`() {
    val harness = BackNavHarness()
    try {
      harness.viewModel.loadUrlInActiveTab("https://spa.example.com")
      val tabId = harness.viewModel.uiState.value.activeTab.id
      val realWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tabId,
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val rec = RecordingWebView(harness.context)
      rec.historyUrls = mutableListOf("https://spa.example.com/")
      rec.historyIndex = 0
      installCustomWebView(harness.controller, tabId, rec)

      realWebView.webViewClient.onPageFinished(rec, "https://spa.example.com/")
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertFalse(harness.viewModel.uiState.value.activeTab.canGoBack)

      // Touch and pushState route change without full onPageFinished
      val now = SystemClock.uptimeMillis()
      val downEvent = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 60f, 60f, 0)
      realWebView.dispatchTouchEvent(downEvent)
      downEvent.recycle()

      rec.historyUrls.add("https://spa.example.com/settings")
      rec.historyIndex = 1
      realWebView.webViewClient.doUpdateVisitedHistory(rec, "https://spa.example.com/settings", false)
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      assertEquals("https://spa.example.com/settings", harness.viewModel.uiState.value.activeTab.url)
      assertEquals("https://spa.example.com/settings", harness.viewModel.uiState.value.addressInput)
      assertTrue(harness.viewModel.uiState.value.activeTab.canGoBack)
    } finally {
      harness.dispose()
    }
  }

  @Test
  fun `double tapping header back button in Settings never pops BrowserRoute to white screen`() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    val dao = BrowserDatabase.getInstance(app).browserDao()
    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
    }

    val activityController = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity = activityController.get()
      val vm = ViewModelProvider(activity)[BrowserViewModel::class.java]
      waitForUi {
        vm.uiState.value.hasLoadedShortcuts &&
          composeRule.onAllNodesWithTag("overflow_menu_button").fetchSemanticsNodes().size == 1
      }

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      waitForUi { composeRule.onAllNodesWithText("Settings").fetchSemanticsNodes().size == 1 }
      composeRule.onNodeWithText("Settings").performScrollTo().performClick()
      waitForUi { composeRule.onAllNodesWithTag("settings_list").fetchSemanticsNodes().size == 1 }

      // Rapid double-tap on the top-left header back arrow during the 220ms exit transition
      composeRule.mainClock.autoAdvance = false
      try {
        composeRule.onNodeWithTag("header_back_button").performClick()
        composeRule.mainClock.advanceTimeBy(40)
        if (composeRule.onAllNodesWithTag("header_back_button").fetchSemanticsNodes().isNotEmpty()) {
          composeRule.onNodeWithTag("header_back_button").performClick()
        }
      } finally {
        composeRule.mainClock.autoAdvance = true
      }

      waitForUi {
        composeRule.onAllNodesWithTag("overflow_menu_button").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("overflow_menu_button").assertIsDisplayed()
      composeRule.onNodeWithTag("nav_strip_bookmarks").assertIsDisplayed()
    } finally {
      activityController.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }

  private fun waitForUi(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (predicate()) return
      Thread.sleep(20)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for UI condition", predicate())
  }
}
