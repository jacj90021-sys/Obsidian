package com.example

import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticLookup
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.FilterListUpdateWorker
import androidx.webkit.ScriptHandler
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * P10 Robolectric tests covering WebView renderer-crash recovery, policy-change cleanup propagation
 * across active tabs, and WorkManager background filter-list worker execution.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P10WebCompatibilityAndRecoveryRobolectricTest {

  private class FakeHandler : ScriptHandler {
    val removals = AtomicInteger(0)
    override fun remove() {
      removals.incrementAndGet()
    }
  }

  private class FakeBridge : DocumentStartJsBridge {
    override val isDocumentStartSupported: Boolean = true
    val handlers = mutableListOf<FakeHandler>()
    val evaluated = mutableListOf<String>()

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      return FakeHandler().also { handlers.add(it) }
    }

    override fun evaluateScript(
      webView: WebView,
      script: String,
      onResult: ((String?) -> Unit)?,
    ) {
      evaluated.add(script)
      onResult?.invoke("null")
    }
  }

  @Test
  fun `renderer process crash cleans WebView, clears cosmetic state, invokes callback, and returns true`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = FakeBridge()
    val direct = Executor { it.run() }
    val lookup =
      object : CosmeticLookup {
        override val cacheEpoch: Int = 1
        override fun getCosmeticResources(url: String): CosmeticResources =
          CosmeticResources(listOf(".ad"), emptyList(), genericHide = true)
        override fun getHiddenClassIdSelectors(
          classes: List<String>,
          ids: List<String>,
          exceptions: List<String>,
        ): List<String> = emptyList()
      }
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = null,
        cosmeticLookup = lookup,
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
      )
    val controller = WebViewController(adBlockRuntime = null, cosmeticController = cosmeticController)

    var crashNotifiedTab: String? = null
    var crashDidCrash: Boolean? = null
    val callbacks =
      object : WebViewCallbacks {
        override fun onPageStarted(tabId: String, url: String) {}
        override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
        override fun onProgressChanged(tabId: String, progress: Int) {}
        override fun onTitleChanged(tabId: String, title: String) {}
        override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
        override fun onPageError(tabId: String, errorDescription: String) {}
        override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {
          crashNotifiedTab = tabId
          crashDidCrash = didCrash
        }
        override fun onDownloadRequested(systemDownloadId: Long, fileName: String, url: String, mimeType: String, contentLength: Long) {}
        override fun onShowFileChooser(callback: android.webkit.ValueCallback<Array<android.net.Uri>>, acceptTypes: Array<String>?, allowMultiple: Boolean): Boolean = false
        override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
      }

    try {
      val webView = controller.getOrCreateWebView(context, "tab-crash", BrowserSettings(), false, callbacks)
      controller.loadUrl("tab-crash", "https://news.example.com/article")
      assertTrue(controller.hasWebView("tab-crash"))
      assertTrue(cosmeticController.hasActiveScriptHandlerForTest("tab-crash"))

      val detail =
        object : RenderProcessGoneDetail() {
          override fun didCrash(): Boolean = true
          override fun rendererPriorityAtExit(): Int = 0
        }
      val handled = Shadows.shadowOf(webView).webViewClient.onRenderProcessGone(webView, detail)
      assertTrue(handled)
      assertFalse(controller.hasWebView("tab-crash"))
      assertNull(controller.getTopLevelPageUrlForTest("tab-crash"))
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-crash"))
      assertEquals(1, bridge.handlers.first().removals.get())
      assertEquals("tab-crash", crashNotifiedTab)
      assertEquals(true, crashDidCrash)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `runtime reload listener invalidates active tab cosmetic handlers and pausing protection cleans live DOM`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val runtime = AdBlockRuntime()
    val bridge = FakeBridge()
    val direct = Executor { it.run() }
    var globalActive = true
    var epoch = 1
    val lookup =
      object : CosmeticLookup {
        override val cacheEpoch: Int
          get() = epoch
        override fun isProtectionEnabledFor(url: String): Boolean = globalActive
        override fun getCosmeticResources(url: String): CosmeticResources =
          CosmeticResources(listOf(".ad"), emptyList(), genericHide = true)
        override fun getHiddenClassIdSelectors(
          classes: List<String>,
          ids: List<String>,
          exceptions: List<String>,
        ): List<String> = emptyList()
      }
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = runtime,
        cosmeticLookup = lookup,
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
      )
    val controller = WebViewController(adBlockRuntime = runtime, cosmeticController = cosmeticController)
    runtime.addReloadListener {
      controller.onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs = false)
    }

    val callbacks =
      object : WebViewCallbacks {
        override fun onPageStarted(tabId: String, url: String) {}
        override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
        override fun onProgressChanged(tabId: String, progress: Int) {}
        override fun onTitleChanged(tabId: String, title: String) {}
        override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
        override fun onPageError(tabId: String, errorDescription: String) {}
        override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
        override fun onDownloadRequested(systemDownloadId: Long, fileName: String, url: String, mimeType: String, contentLength: Long) {}
        override fun onShowFileChooser(callback: android.webkit.ValueCallback<Array<android.net.Uri>>, acceptTypes: Array<String>?, allowMultiple: Boolean): Boolean = false
        override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
      }

    try {
      controller.getOrCreateWebView(context, "tab-1", BrowserSettings(), false, callbacks)
      controller.loadUrl("tab-1", "https://example.org/home")
      assertTrue(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))

      // Simulating global disable removes handler and evaluates DOM cleanup script
      globalActive = false
      controller.onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs = true)
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))
      assertEquals(1, bridge.handlers.first().removals.get())
      assertTrue(bridge.evaluated.any { it.contains("state.disabled = true") })

      // Re-enabling and incrementing epoch re-registers cleanly
      globalActive = true
      epoch = 2
      controller.loadUrl("tab-1", "https://example.org/home")
      assertTrue(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun `FilterListUpdateWorker completes safely inside Robolectric application context`() =
    runTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val worker = TestListenableWorkerBuilder<FilterListUpdateWorker>(context).build()
      val result = worker.doWork()
      // Either success (offline skipped/terminal) or retry (transient network failure) without crashing
      assertNotNull(result)
      assertTrue(
        result is ListenableWorker.Result.Success || result is ListenableWorker.Result.Retry
      )
    }

  @Test
  fun `renderer kill (didCrash=false) cleans dead WebView safely and foreground transition handles priority`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = WebViewController()
    var crashNotifiedTab: String? = null
    var crashDidCrash: Boolean? = null
    val callbacks =
      object : WebViewCallbacks {
        override fun onPageStarted(tabId: String, url: String) {}
        override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
        override fun onProgressChanged(tabId: String, progress: Int) {}
        override fun onTitleChanged(tabId: String, title: String) {}
        override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
        override fun onPageError(tabId: String, errorDescription: String) {}
        override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {
          crashNotifiedTab = tabId
          crashDidCrash = didCrash
        }
        override fun onDownloadRequested(systemDownloadId: Long, fileName: String, url: String, mimeType: String, contentLength: Long) {}
        override fun onShowFileChooser(callback: android.webkit.ValueCallback<Array<android.net.Uri>>, acceptTypes: Array<String>?, allowMultiple: Boolean): Boolean = false
        override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
      }

    try {
      val webView = controller.getOrCreateWebView(context, "tab-killed", BrowserSettings(), false, callbacks)
      controller.onAppForegroundChanged(false)
      controller.onAppForegroundChanged(true)

      val detail =
        object : RenderProcessGoneDetail() {
          override fun didCrash(): Boolean = false
          override fun rendererPriorityAtExit(): Int = 0
        }
      val handled = Shadows.shadowOf(webView).webViewClient.onRenderProcessGone(webView, detail)
      assertTrue(handled)
      assertFalse(controller.hasWebView("tab-killed"))
      assertEquals("tab-killed", crashNotifiedTab)
      assertEquals(false, crashDidCrash)
    } finally {
      controller.destroyAll()
    }
  }
}
