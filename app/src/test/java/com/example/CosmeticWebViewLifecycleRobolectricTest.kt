package com.example

import android.content.Context
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ScriptHandler
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AndroidWebKitDocumentStartBridge
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticLookup
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.ScriptletInvocation
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Robolectric WebView lifecycle verification for P6 cosmetic injection:
 * - Graceful feature gating when `DOCUMENT_START_SCRIPT` provider is absent (Robolectric / legacy WebView).
 * - Per-tab `ScriptHandler` registration, strict HTTP(S) `allowedOriginRules`, cross-tab isolation,
 *   handler cleanup on cross-origin navigation, home reset, tab close, burn, and Phase-2 / fallback paths.
 *
 * Uses [CosmeticLookup] in Robolectric to avoid cross-classloader `.so` conflicts (native JNI
 * execution is verified separately in [CosmeticFilterEngineTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CosmeticWebViewLifecycleRobolectricTest {

  private class FakeScriptHandler(
    val originRules: Set<String>,
    val script: String,
  ) : ScriptHandler {
    val removeCount = AtomicInteger(0)
    override fun remove() {
      removeCount.incrementAndGet()
    }
  }

  private class RecordingDocumentStartBridge(
    override val isDocumentStartSupported: Boolean,
    var scanPayloadJson: String? = null,
  ) : DocumentStartJsBridge {
    val registeredHandlers = mutableListOf<FakeScriptHandler>()
    val evaluatedScripts = mutableListOf<Pair<WebView, String>>()

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      val handler = FakeScriptHandler(allowedOriginRules, script)
      registeredHandlers.add(handler)
      return handler
    }

    override fun evaluateScript(
      webView: WebView,
      script: String,
      onResult: ((String?) -> Unit)?,
    ) {
      evaluatedScripts.add(webView to script)
      if (script.contains("classes:") && script.contains("ids:")) {
        onResult?.invoke(scanPayloadJson)
      } else {
        onResult?.invoke("null")
      }
    }
  }

  private class StubCosmeticLookup : CosmeticLookup {
    override val cacheEpoch: Int = 1
    override fun getCosmeticResources(url: String): CosmeticResources {
      return when {
        url.startsWith("https://news.example.com") ->
          CosmeticResources(listOf(".news-ad"), emptyList(), genericHide = false)
        url.startsWith("https://docs.example.org") ->
          CosmeticResources(listOf(".docs-promo"), emptyList(), genericHide = true)
        url.startsWith("https://video.example.net") ->
          CosmeticResources(
            hideSelectors = emptyList(),
            exceptions = emptyList(),
            genericHide = true,
            scriptlets = listOf(ScriptletInvocation("set-constant", listOf("adDisabled", "true"))),
          )
        else -> CosmeticResources.EMPTY
      }
    }

    override fun getHiddenClassIdSelectors(
      classes: List<String>,
      ids: List<String>,
      exceptions: List<String>,
    ): List<String> {
      return classes.filter { it == "late-ad" && ".late-ad" !in exceptions }.map { ".$it" }
    }
  }

  private class FakeMainFrameRequest(
    private val rawUrl: String,
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = true
    override fun isRedirect(): Boolean = false
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = "GET"
    override fun getRequestHeaders(): Map<String, String> = emptyMap()
  }

  private val noOpCallbacks =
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
        callback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  @Test
  fun `android webkit bridge reports fallback safely when provider feature is absent in Robolectric`() {
    val controller = CosmeticInjectionController(adBlockRuntime = null, jsBridge = AndroidWebKitDocumentStartBridge)
    assertFalse(AndroidWebKitDocumentStartBridge.isDocumentStartSupported)
    assertTrue(controller.isUsingDocumentStartFallback)
    val webView = WebView(ApplicationProvider.getApplicationContext())
    assertNull(
      AndroidWebKitDocumentStartBridge.addDocumentStartScript(
        webView,
        CosmeticScriptBuilder.buildDocumentStartScript(listOf(".ad"), "https://example.com"),
        setOf("https://example.com"),
      )
    )
    webView.destroy()
  }

  @Test
  fun `document-start handlers isolate origins across tabs, deduplicate Phase-2 rules, and clean up reliably`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge =
      RecordingDocumentStartBridge(
        isDocumentStartSupported = true,
        scanPayloadJson =
          """{"origin":"https://news.example.com","href":"https://news.example.com/story","classes":["late-ad"],"ids":[]}""",
      )
    val direct = Executor { it.run() }
    val fakeTime = AtomicLong(1_000L)
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = null,
        cosmeticLookup = StubCosmeticLookup(),
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
        clockMs = fakeTime::get,
      )
    val controller = WebViewController(adBlockRuntime = null, cosmeticController = cosmeticController)

    try {
      val webViewA = controller.getOrCreateWebView(context, "tab-a", BrowserSettings(), false, noOpCallbacks)
      val webViewB = controller.getOrCreateWebView(context, "tab-b", BrowserSettings(), false, noOpCallbacks)

      // 1. Register tab-a and tab-b with distinct origins -> strict single-origin allowlists, no wildcards
      controller.loadUrl("tab-a", "https://news.example.com/story")
      controller.loadUrl("tab-b", "https://docs.example.org/guide")

      assertEquals(2, bridge.registeredHandlers.size)
      val handlerA1 = bridge.registeredHandlers[0]
      val handlerB1 = bridge.registeredHandlers[1]
      assertEquals(setOf("https://news.example.com"), handlerA1.originRules)
      assertTrue(handlerA1.script.contains(".news-ad"))
      assertFalse(handlerA1.script.contains(".docs-promo"))
      assertEquals(setOf("https://docs.example.org"), handlerB1.originRules)
      assertTrue(handlerB1.script.contains(".docs-promo"))
      assertFalse(handlerB1.script.contains(".news-ad"))

      // 2. Finishing tab-a triggers Phase-2 DOM scan and applies `.late-ad` once without duplicating `.news-ad`
      val clientA = Shadows.shadowOf(webViewA).webViewClient
      clientA.onPageFinished(webViewA, "https://news.example.com/story")
      assertTrue(cosmeticController.getAppliedSelectorsForTest("tab-a").containsAll(listOf(".news-ad", ".late-ad")))
      val phase2ApplyScripts = bridge.evaluatedScripts.filter { it.second.contains(".late-ad") }
      assertEquals(1, phase2ApplyScripts.size)

      // SPA history update re-scans incrementally after cooldown without re-applying `.late-ad`
      fakeTime.addAndGet(500L)
      clientA.doUpdateVisitedHistory(webViewA, "https://news.example.com/story/2", false)
      assertEquals(1, bridge.evaluatedScripts.count { it.second.contains(".late-ad") })

      // 3. Cross-origin navigation on tab-a removes old handlerA1 cleanly before creating handlerA2
      controller.loadUrl("tab-a", "https://docs.example.org/other")
      assertEquals(1, handlerA1.removeCount.get())
      assertEquals(0, handlerB1.removeCount.get())
      assertEquals(3, bridge.registeredHandlers.size)
      val handlerA2 = bridge.registeredHandlers[2]

      // 4. Navigating tab-a to about:blank removes handlerA2 without touching tab-b's handlerB1
      clientA.shouldInterceptRequest(webViewA, FakeMainFrameRequest("about:blank"))
      assertEquals(1, handlerA2.removeCount.get())
      assertEquals(0, handlerB1.removeCount.get())
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-a"))
      assertTrue(cosmeticController.hasActiveScriptHandlerForTest("tab-b"))

      // 5. Burn cleanup removes remaining active handlerB1 cleanly
      controller.burnAllWebData(context)
      assertEquals(1, handlerB1.removeCount.get())
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-b"))
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `fallback mode injects via evaluateJavascript without registering document-start handlers`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = RecordingDocumentStartBridge(isDocumentStartSupported = false)
    val direct = Executor { it.run() }
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = null,
        cosmeticLookup = StubCosmeticLookup(),
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
      )
    val controller = WebViewController(adBlockRuntime = null, cosmeticController = cosmeticController)

    try {
      val webView = controller.getOrCreateWebView(context, "tab-fallback", BrowserSettings(), false, noOpCallbacks)
      val client = Shadows.shadowOf(webView).webViewClient
      assertTrue(cosmeticController.isUsingDocumentStartFallback)

      controller.loadUrl("tab-fallback", "https://news.example.com/live")
      client.onPageStarted(webView, "https://news.example.com/live", null)
      assertTrue(bridge.registeredHandlers.isEmpty())
      assertTrue(bridge.evaluatedScripts.any { it.second.contains(".news-ad") })

      // Scriptlet-only origin runs scriptlets once across onPageStarted + onPageFinished
      controller.loadUrl("tab-fallback", "https://video.example.net/watch")
      client.onPageStarted(webView, "https://video.example.net/watch", null)
      client.onPageFinished(webView, "https://video.example.net/watch")
      val scriptletEvalCount = bridge.evaluatedScripts.count { it.second.contains("adDisabled") }
      assertEquals(1, scriptletEvalCount)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `empty cosmetic resources skip empty document-start registration while scriptlets register cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = RecordingDocumentStartBridge(isDocumentStartSupported = true)
    val direct = Executor { it.run() }
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = null,
        cosmeticLookup = StubCosmeticLookup(),
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
      )
    val controller = WebViewController(adBlockRuntime = null, cosmeticController = cosmeticController)

    try {
      controller.getOrCreateWebView(context, "tab-empty", BrowserSettings(), false, noOpCallbacks)
      controller.loadUrl("tab-empty", "https://clean.example.org/")
      assertEquals(0, bridge.registeredHandlers.size)

      controller.loadUrl("tab-empty", "https://video.example.net/clip")
      assertEquals(1, bridge.registeredHandlers.size)
      assertTrue(bridge.registeredHandlers.first().script.contains("adDisabled"))
    } finally {
      controller.destroyAll()
    }
  }
}
