package com.example

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.Message
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.data.SearchEngine
import com.example.engine.LoadUrlOutcome
import com.example.engine.UrlUtils
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockEngineBackend
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.HttpUrlConnectionSubresourceTransport
import com.example.engine.adblock.MainFrameNavigationDecision
import com.example.engine.adblock.NavigationFilter
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.PopupRuleIndex
import com.example.engine.adblock.RequestClassifier
import com.example.engine.adblock.WebViewRequestInterceptor
import com.example.engine.security.HttpsUpgradeMode
import com.example.ui.BrowserViewModel
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P17NavigationPopupTest {

  private class FakeWebResourceRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean = true,
    private val redirect: Boolean = false,
    private val gesture: Boolean = false,
    private val httpMethod: String = "GET",
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = mainFrame
    override fun isRedirect(): Boolean = redirect
    override fun hasGesture(): Boolean = gesture
    override fun getMethod(): String = httpMethod
    override fun getRequestHeaders(): Map<String, String> = headers
  }

  private class SimulatedNativeBackend(
    private val evaluator: (url: String, sourceUrl: String, requestType: String, method: String) -> AdBlockDecision,
    private val cosmeticProvider: (url: String) -> CosmeticResources = {
      CosmeticResources(hideSelectors = listOf(".ad-banner"), exceptions = emptyList(), genericHide = false)
    },
  ) : AdBlockEngineBackend {
    @Volatile override var isClosed: Boolean = false
    val networkCalls = AtomicInteger(0)

    override fun checkNetworkRequest(
      url: String,
      sourceUrl: String,
      requestType: String,
      method: String,
    ): AdBlockDecision {
      networkCalls.incrementAndGet()
      return evaluator(url, sourceUrl, requestType, method)
    }

    override fun getCosmeticResources(url: String): CosmeticResources = cosmeticProvider(url)

    override fun getHiddenClassIdSelectors(
      classes: List<String>,
      ids: List<String>,
      exceptions: List<String>,
    ): List<String> = emptyList()

    override fun close() {
      isClosed = true
    }
  }

  private data class BlockedNavEvent(
    val tabId: String,
    val blockedUrl: String,
    val sourceUrl: String,
    val matchedFilter: String?,
  )

  private data class BlockedPopupEvent(
    val tabId: String,
    val blockedUrl: String?,
    val reason: String,
  )

  private class RecordingCallbacks(
    private val openNewTabHandler: (String, String) -> Boolean = { _, _ -> false },
  ) : WebViewCallbacks {
    val pageStartedUrls = CopyOnWriteArrayList<String>()
    val upgradedUrls = CopyOnWriteArrayList<String>()
    val blockedNavEvents = CopyOnWriteArrayList<BlockedNavEvent>()
    val blockedPopupEvents = CopyOnWriteArrayList<BlockedPopupEvent>()
    val openNewTabRequests = CopyOnWriteArrayList<Pair<String, String>>()
    val httpsOnlyWarnings = CopyOnWriteArrayList<String>()

    override fun onPageStarted(tabId: String, url: String) {
      pageStartedUrls.add(url)
    }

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

    override fun onUrlUpgraded(tabId: String, upgradedUrl: String) {
      upgradedUrls.add(upgradedUrl)
    }

    override fun onHttpsOnlyWarning(info: com.example.engine.security.HttpsOnlyWarningInfo) {
      httpsOnlyWarnings.add(info.originalHttpUrl)
    }

    override fun onNavigationBlocked(
      tabId: String,
      blockedUrl: String,
      sourceUrl: String,
      matchedFilter: String?,
    ) {
      blockedNavEvents.add(BlockedNavEvent(tabId, blockedUrl, sourceUrl, matchedFilter))
    }

    override fun onPopupBlocked(tabId: String, blockedUrl: String?, reason: String) {
      blockedPopupEvents.add(BlockedPopupEvent(tabId, blockedUrl, reason))
    }

    override fun onOpenNewTabRequested(openerTabId: String, url: String): Boolean {
      openNewTabRequests.add(openerTabId to url)
      return openNewTabHandler(openerTabId, url)
    }
  }

  private data class VmHarness(
    val context: Context,
    val db: BrowserDatabase,
    val prefs: BrowserPreferences,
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

  private fun createVmHarness(adBlockRuntime: AdBlockRuntime): VmHarness {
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
    val controller = WebViewController(adBlockRuntime = adBlockRuntime)
    val store = ViewModelStore()
    val vm =
      ViewModelProvider(
        store,
        BrowserViewModel.Factory(
          repository = repo,
          webViewController = controller,
          adBlockRuntime = adBlockRuntime,
          ioDispatcher = Dispatchers.Unconfined,
        ),
      )[BrowserViewModel::class.java]
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    return VmHarness(context, db, prefs, controller, store, vm)
  }

  private val activeServers = CopyOnWriteArrayList<HttpServer>()

  @After
  fun tearDownServers() {
    for (server in activeServers) {
      server.stop(0)
    }
    activeServers.clear()
  }

  private fun startServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.executor = Executor { command -> command.run() }
    server.createContext("/") { exchange -> handler(exchange) }
    server.start()
    activeServers.add(server)
    return server
  }

  private fun loadHostNativeLibraryIfPresent(): Boolean {
    val overridePath = System.getProperty("obsidian.hostJniPath")?.takeIf { it.isNotBlank() }
    val candidates =
      listOfNotNull(
        overridePath?.let { File(it) },
        File("native/obsidian-adblock/target/debug/libobsidian_adblock.so"),
        File("../native/obsidian-adblock/target/debug/libobsidian_adblock.so"),
        File("native/obsidian-adblock/target/release/libobsidian_adblock.so"),
        File("../native/obsidian-adblock/target/release/libobsidian_adblock.so"),
      )
    val found = candidates.firstOrNull { it.isFile } ?: return false
    AdBlockBridge.loadFromPathForTest(found.absolutePath)
    return AdBlockBridge.isLibraryLoaded
  }

  @Test
  fun testA_navigationFiltering_blockAllowExceptionsImportantAndRemoveParam() {
    val rules =
      """
      ||ads.example.com^
      @@||allowed.ads.example.com^
      ||forced.example.com^${'$'}important
      @@||forced.example.com^
      ||search.example.org/watch${'$'}removeparam=utm_source
      """.trimIndent()

    val backend =
      SimulatedNativeBackend(
        evaluator = { url, _, reqType, _ ->
          when {
            url.contains("forced.example.com") ->
              AdBlockDecision(true, true, "||forced.example.com^\$important", null, null, null)
            url.contains("allowed.ads.example.com") ->
              AdBlockDecision(false, false, null, "@@||allowed.ads.example.com^", null, null)
            url.contains("ads.example.com") ->
              AdBlockDecision(true, false, "||ads.example.com^", null, null, null)
            reqType == "document" && url.contains("search.example.org/watch") && url.contains("utm_source=") ->
              AdBlockDecision(
                matched = false,
                important = false,
                matchedFilter = "||search.example.org/watch\$removeparam=utm_source",
                exceptionRule = null,
                redirect = null,
                rewrittenUrl = "https://search.example.org/watch?v=42",
              )
            else -> AdBlockDecision.NOT_MATCHED
          }
        }
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rules, backend)

    val context = ApplicationProvider.getApplicationContext<Context>()
    val callbacks = RecordingCallbacks()
    val controller = WebViewController(adBlockRuntime = runtime)
    val webView =
      controller.getOrCreateWebView(
        context = context,
        tabId = "tab-nav-1",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = callbacks,
      )
    val client = Shadows.shadowOf(webView).webViewClient
    val shadowWebView = Shadows.shadowOf(webView)

    try {
      // 1. Blocked top-level URL via shouldOverrideUrlLoading
      val blockedOverride =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://ads.example.com/offer", mainFrame = true),
        )
      assertTrue(blockedOverride)
      assertEquals(1, callbacks.blockedNavEvents.size)
      assertEquals("https://ads.example.com/offer", callbacks.blockedNavEvents[0].blockedUrl)
      assertNull(controller.getTopLevelPageUrlForTest("tab-nav-1"))

      // 2. Allowed top-level URL passes cleanly
      val allowedOverride =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://publisher.example.org/home", mainFrame = true),
        )
      assertFalse(allowedOverride)
      assertEquals("https://publisher.example.org/home", controller.getTopLevelPageUrlForTest("tab-nav-1"))

      // 3. Domain exception allows top-level navigation
      val exceptionOverride =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://allowed.ads.example.com/partner", mainFrame = true),
        )
      assertFalse(exceptionOverride)

      // 4. $important overrides @@ exception
      val importantOverride =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://forced.example.com/click", mainFrame = true),
        )
      assertTrue(importantOverride)
      assertEquals(2, callbacks.blockedNavEvents.size)

      // 5. Direct loadUrl / evaluateAndLoadUrl blocks ||ads.example.com^ without touching WebView
      val outcome = controller.evaluateAndLoadUrl("tab-nav-1", "https://ads.example.com/direct")
      assertTrue(outcome is LoadUrlOutcome.Blocked)
      assertNull(shadowWebView.lastLoadedUrl)

      // 6. Top-level GET navigation $removeparam strips tracking param & loop guard breaks repeat
      val rewrittenOverride =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://search.example.org/watch?v=42&utm_source=promo", mainFrame = true),
        )
      assertTrue(rewrittenOverride)
      assertEquals("https://search.example.org/watch?v=42", shadowWebView.lastLoadedUrl)

      // Verify ViewModel keeps safe URL when typed blocked URL is submitted
      val harness = createVmHarness(runtime)
      try {
        harness.viewModel.loadUrlInActiveTab("https://publisher.example.org/news")
        assertEquals("https://publisher.example.org/news", harness.viewModel.uiState.value.activeTab.url)
        harness.viewModel.loadUrlInActiveTab("https://ads.example.com/banner")
        assertEquals("https://publisher.example.org/news", harness.viewModel.uiState.value.activeTab.url)
        assertTrue(harness.viewModel.uiState.value.statusMessage?.contains("Blocked") == true)
      } finally {
        harness.dispose()
      }

      // 7. Preserves P15/P16 contract: shouldInterceptRequest for mainFrame returns null
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://ads.example.com/offer", mainFrame = true),
          topLevelPageUrl = "https://ads.example.com/offer",
        ),
      )
      assertNull(
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest("https://ads.example.com/offer", mainFrame = true),
        ),
      )
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun testB_documentRuleConsistencyAcrossNavSubresourceCosmeticsAndScriptlets() {
    val rules =
      """
      ||ads.example.com^
      ||tracker.example.net/beacon.js
      ||surrogate-ad.example.com/ima.js${'$'}script,redirect=noopjs
      ||clean-param.example.org/api${'$'}removeparam=fbclid
      @@||doc-exempt.example.org^${'$'}document
      @@||partner.example.net^${'$'}document,domain=opener.org
      @@||plain.example.org^
      partner.example.net##.sponsored
      partner.example.net##+js(set-constant, partnerFlag, true)
      doc-exempt.example.org##.ad-box
      plain.example.org##.ad-box
      @@||badfiltered-popup.example.com^${'$'}popup
      @@||badfiltered-popup.example.com^${'$'}badfilter,popup
      """.trimIndent()

    val backend =
      SimulatedNativeBackend(
        evaluator = { url, sourceUrl, reqType, _ ->
          val srcHost = RequestClassifier.extractNormalizedHost(sourceUrl)
          when {
            reqType == "document" && url.contains("doc-exempt.example.org") ->
              AdBlockDecision(false, false, null, "@@||doc-exempt.example.org^\$document", null, null)
            reqType == "document" && url.contains("partner.example.net") && srcHost == "opener.org" ->
              AdBlockDecision(false, false, null, "@@||partner.example.net^\$document,domain=opener.org", null, null)
            reqType == "document" && url.contains("plain.example.org") ->
              // Plain exception without $document must NOT exempt subresources or cosmetics!
              AdBlockDecision(false, false, null, "@@||plain.example.org^", null, null)
            url.contains("surrogate-ad.example.com/ima.js") ->
              AdBlockDecision(
                matched = true,
                important = false,
                matchedFilter = "||surrogate-ad.example.com/ima.js\$script,redirect=noopjs",
                exceptionRule = null,
                redirect = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs=",
                rewrittenUrl = null,
              )
            url.contains("clean-param.example.org/api") && url.contains("fbclid=") ->
              AdBlockDecision(
                matched = false,
                important = false,
                matchedFilter = "||clean-param.example.org/api\$removeparam=fbclid",
                exceptionRule = null,
                redirect = null,
                rewrittenUrl = "https://clean-param.example.org/api?ok=1",
              )
            url.contains("ads.example.com") || url.contains("tracker.example.net") ->
              AdBlockDecision(true, false, "||ads.example.com^", null, null, null)
            else -> AdBlockDecision.NOT_MATCHED
          }
        }
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rules, backend)
    val transport = HttpUrlConnectionSubresourceTransport()

    try {
      // 1. Unscoped $document allows top-level nav AND exempts subresources, surrogates, $removeparam, cosmetics
      val docNav =
        NavigationFilter.evaluateNavigation(
          adBlockRuntime = runtime,
          targetUrl = "https://doc-exempt.example.org/article",
          sourceUrl = null,
        )
      assertTrue(docNav is MainFrameNavigationDecision.Allow && docNav.documentExempt)
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://ads.example.com/ad.js", mainFrame = false),
          topLevelPageUrl = "https://doc-exempt.example.org/article",
          transport = transport,
        ),
      )
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://surrogate-ad.example.com/ima.js", mainFrame = false),
          topLevelPageUrl = "https://doc-exempt.example.org/article",
          transport = transport,
        ),
      )
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://clean-param.example.org/api?ok=1&fbclid=drop", mainFrame = false),
          topLevelPageUrl = "https://doc-exempt.example.org/article",
          transport = transport,
        ),
      )
      assertEquals(CosmeticResources.SUPPRESSED, runtime.getCosmeticResources("https://doc-exempt.example.org/article"))

      // 2. Domain-scoped $document from opener.org propagates consistently to subresources & scriptlets
      val scopedNav =
        NavigationFilter.evaluateNavigation(
          adBlockRuntime = runtime,
          targetUrl = "https://partner.example.net/dashboard",
          sourceUrl = "https://opener.org/portal",
        )
      assertTrue(scopedNav is MainFrameNavigationDecision.Allow && scopedNav.documentExempt)
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://tracker.example.net/beacon.js", mainFrame = false),
          topLevelPageUrl = "https://partner.example.net/dashboard",
          transport = transport,
        ),
      )
      assertEquals(CosmeticResources.SUPPRESSED, runtime.getCosmeticResources("https://partner.example.net/dashboard"))

      // 3. Re-navigating directly without opener.org clears scoped $document exemption cleanly
      val nonExemptNav =
        NavigationFilter.evaluateNavigation(
          adBlockRuntime = runtime,
          targetUrl = "https://partner.example.net/dashboard",
          sourceUrl = null,
        )
      assertTrue(nonExemptNav is MainFrameNavigationDecision.Allow && !nonExemptNav.documentExempt)
      assertNotNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://tracker.example.net/beacon.js", mainFrame = false),
          topLevelPageUrl = "https://partner.example.net/dashboard",
          transport = transport,
        ),
      )
      assertFalse(runtime.getCosmeticResources("https://partner.example.net/dashboard").hideSelectors.isEmpty())

      // 4. Plain @@||plain.example.org^ (without $document) still blocks subresources on plain.example.org
      assertNotNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("https://ads.example.com/ad.js", mainFrame = false),
          topLevelPageUrl = "https://plain.example.org/page",
          transport = transport,
        ),
      )

      // 5. PopupRuleIndex supports $popup, $popunder, $domain, $third-party, $important, and $badfilter
      val popupIndex =
        PopupRuleIndex.parse(
          """
          ||pop-ad.example.com^${'$'}popup,third-party
          ||popunder.example.org^${'$'}popunder,domain=publisher.org|~safe.publisher.org
          @@||popunder.example.org^${'$'}popunder
          ||forced-pop.example.net^${'$'}popup,important
          @@||forced-pop.example.net^${'$'}popup
          ||cancelled.example.net^${'$'}popup,domain=publisher.org
          ||cancelled.example.net^${'$'}domain=publisher.org,badfilter,popup
          """.trimIndent(),
        )
      assertTrue(popupIndex.evaluate("https://pop-ad.example.com/p", "https://publisher.org").blocked)
      assertFalse(popupIndex.evaluate("https://pop-ad.example.com/p", "https://pop-ad.example.com").blocked)
      // @@||popunder.example.org^$popunder unblocks non-important rule
      assertFalse(popupIndex.evaluate("https://popunder.example.org/x", "https://publisher.org").blocked)
      // $important beats @@ exception
      assertTrue(popupIndex.evaluate("https://forced-pop.example.net/x", "https://publisher.org").blocked)
      // $badfilter order-independently cancels rule
      assertFalse(popupIndex.evaluate("https://cancelled.example.net/x", "https://publisher.org").blocked)
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun testC_redirectsLoopGuardAndHttpsUpgradeIntegration() {
    val serverHits = CopyOnWriteArrayList<String>()
    val server =
      startServer { exchange ->
        serverHits.add(exchange.requestURI.rawPath)
        when (exchange.requestURI.rawPath) {
          "/redirect-to-blocked" -> {
            exchange.responseHeaders.add("Location", "https://redirect-ads.example.net/landing")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
          }
          else -> {
            val bytes = "<html><body>OK</body></html>".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
          }
        }
      }
    val port = server.address.port

    val backend =
      SimulatedNativeBackend(
        evaluator = { url, _, _, _ ->
          if (url.contains("redirect-ads.example.net")) {
            AdBlockDecision(true, false, "||redirect-ads.example.net^", null, null, null)
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        }
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest("||redirect-ads.example.net^", backend)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val callbacks = RecordingCallbacks()
    val controller = WebViewController(adBlockRuntime = runtime)
    val webView =
      controller.getOrCreateWebView(
        context = context,
        tabId = "tab-redir",
        settings = BrowserSettings(httpsUpgradeMode = HttpsUpgradeMode.HTTPS_ONLY),
        desktopMode = false,
        callbacks = callbacks,
      )
    val client = Shadows.shadowOf(webView).webViewClient
    val shadowWebView = Shadows.shadowOf(webView)

    try {
      // 1. Safe initial page committed
      client.onPageStarted(webView, "https://publisher.example.org/article", null)
      assertEquals("https://publisher.example.org/article", controller.getTopLevelPageUrlForTest("tab-redir"))

      // 2. Redirect via shouldOverrideUrlLoading(isRedirect = true) to blocked domain is blocked
      val redirBlocked =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://redirect-ads.example.net/offer", mainFrame = true, redirect = true),
        )
      assertTrue(redirBlocked)
      assertEquals(1, callbacks.blockedNavEvents.size)
      assertEquals("https://publisher.example.org/article", controller.getTopLevelPageUrlForTest("tab-redir"))

      // 3. Server 302 redirect skipping shouldOverrideUrlLoading is caught by onPageStarted guard
      client.onPageStarted(webView, "http://127.0.0.1:$port/redirect-to-blocked", null)
      val countBefore = callbacks.pageStartedUrls.size
      client.onPageStarted(webView, "https://redirect-ads.example.net/landing", null)
      assertEquals(countBefore, callbacks.pageStartedUrls.size)
      assertEquals(2, callbacks.blockedNavEvents.size)
      // Safe committed page URL was NOT overwritten by blocked redirect
      assertEquals("http://127.0.0.1:$port/redirect-to-blocked", controller.getTopLevelPageUrlForTest("tab-redir"))

      // 4. Legitimate cross-domain redirect passes through cleanly
      val legitRedirect =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://partner.example.org/story", mainFrame = true, redirect = true),
        )
      assertFalse(legitRedirect)
      assertEquals("https://partner.example.org/story", controller.getTopLevelPageUrlForTest("tab-redir"))

      // 5. HTTP navigation upgrades to HTTPS under HttpsUpgradeMode
      val loaded = controller.loadUrl("tab-redir", "http://clean.example.com/news")
      assertEquals("https://clean.example.com/news", loaded)
      assertTrue(callbacks.upgradedUrls.contains("https://clean.example.com/news"))

      // 6. HTTPS->HTTP downgrade triggers HTTPS-Only warning cleanly
      val downgradeBlocked =
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("http://clean.example.com/news", mainFrame = true, redirect = true),
        )
      assertTrue(downgradeBlocked)
      assertTrue(callbacks.httpsOnlyWarnings.contains("http://clean.example.com/news"))
      assertFalse(shadowWebView.wasDestroyCalled())
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun testD_externalAppSchemesAndSafeFallback() {
    val backend =
      SimulatedNativeBackend(
        evaluator = { url, _, _, _ ->
          if (url.contains("ads.example.com")) {
            AdBlockDecision(true, false, "||ads.example.com^", null, null, null)
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        }
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest("||ads.example.com^", backend)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val callbacks = RecordingCallbacks()
    val controller = WebViewController(adBlockRuntime = runtime)
    val launchedIntents = CopyOnWriteArrayList<Intent>()
    var throwNotFound = false
    controller.externalActivityLauncher = { _, intent ->
      if (throwNotFound) {
        throw ActivityNotFoundException("No handler installed")
      }
      launchedIntents.add(intent)
    }

    val webView =
      controller.getOrCreateWebView(
        context = context,
        tabId = "tab-ext",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = callbacks,
      )
    val client = Shadows.shadowOf(webView).webViewClient
    val shadowWebView = Shadows.shadowOf(webView)

    try {
      // 1. Valid intent: URI launches sanitized browsable Intent (component/selector/grant flags stripped)
      val intentUri =
        "intent://open/item#Intent;scheme=obsidianapp;package=com.vendor.app;component=com.vendor.app/.SecretActivity;end"
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest(intentUri, mainFrame = true, gesture = true),
        ),
      )
      assertEquals(1, launchedIntents.size)
      val launched = launchedIntents[0]
      assertNull(launched.component)
      assertNull(launched.selector)
      assertTrue(launched.categories?.contains(Intent.CATEGORY_BROWSABLE) == true)
      assertTrue((launched.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0)

      // 2. When intent handler fails, blocked browser_fallback_url MUST be blocked instead of loading
      throwNotFound = true
      val blockedFallbackEncoded = URLEncoder.encode("https://ads.example.com/malvertising", "UTF-8")
      val blockedIntent =
        "intent://open#Intent;scheme=custom;S.browser_fallback_url=$blockedFallbackEncoded;end"
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest(blockedIntent, mainFrame = true, gesture = true),
        ),
      )
      assertEquals(1, callbacks.blockedNavEvents.size)
      assertEquals("https://ads.example.com/malvertising", callbacks.blockedNavEvents[0].blockedUrl)
      assertNull(shadowWebView.lastLoadedUrl)

      // 3. Clean HTTP browser_fallback_url upgrades to HTTPS and loads safely
      val cleanFallbackEncoded = URLEncoder.encode("http://clean.example.org/app-info", "UTF-8")
      val cleanIntent =
        "intent://open#Intent;scheme=custom;S.browser_fallback_url=$cleanFallbackEncoded;end"
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest(cleanIntent, mainFrame = true, gesture = true),
        ),
      )
      assertEquals("https://clean.example.org/app-info", shadowWebView.lastLoadedUrl)

      // 4. Direct market: and mailto: launch safely without prepending https://
      throwNotFound = false
      assertEquals("mailto:hello@example.org", UrlUtils.normalizeShortcutUrl("mailto:hello@example.org"))
      assertEquals(
        "market://details?id=com.example.app",
        UrlUtils.resolveInputToUrl("market://details?id=com.example.app", SearchEngine.GOOGLE),
      )
      assertEquals(
        "http://localhost:3000",
        UrlUtils.resolveInputToUrl("localhost:3000", SearchEngine.GOOGLE),
      )
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("market://details?id=com.example.app", mainFrame = true, gesture = true),
        ),
      )
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("mailto:hello@example.org", mainFrame = true, gesture = true),
        ),
      )
      assertEquals(3, launchedIntents.size)

      // 5. Subframe ungestured external app trigger is blocked cleanly
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("market://details?id=com.spam.ad", mainFrame = false, gesture = false),
        ),
      )
      assertEquals(3, launchedIntents.size)

      // 6. Unsafe javascript:, data:, blob:, vbscript: navigations are blocked
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("javascript:alert(1)", mainFrame = true),
        ),
      )
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("data:text/html,<h1>Phish</h1>", mainFrame = true),
        ),
      )
      assertTrue(
        controller.evaluateAndLoadUrl("tab-ext", "vbscript:msgbox(1)") is LoadUrlOutcome.BlockedUnsafeScheme,
      )
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun testE_popupAndPopunderStagingLifecycleAndCleanup() {
    val rules =
      """
      ||ads.example.com^
      ||popunder.example.org^${'$'}popunder
      ||popup-blocked.example.net^${'$'}popup,domain=news.org
      ||popup-allowed.example.com^
      @@||popup-allowed.example.com^${'$'}popup,domain=news.org
      """.trimIndent()

    val backend =
      SimulatedNativeBackend(
        evaluator = { url, _, _, _ ->
          when {
            url.contains("ads.example.com") || url.contains("popup-allowed.example.com") ->
              AdBlockDecision(true, false, "||ads.example.com^", null, null, null)
            else -> AdBlockDecision.NOT_MATCHED
          }
        }
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rules, backend)
    val harness = createVmHarness(runtime)
    val launchedPopupIntents = CopyOnWriteArrayList<Intent>()
    harness.controller.externalActivityLauncher = { _, intent -> launchedPopupIntents.add(intent) }

    try {
      harness.viewModel.loadUrlInActiveTab("https://news.org/frontpage")
      val tab1Id = harness.viewModel.uiState.value.activeTab.id
      val openerWebView =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = tab1Id,
          settings = BrowserSettings(blockPopups = true),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      // Verify WebView settings enforce setSupportMultipleWindows(true) and disallow unrequested popups
      assertTrue(openerWebView.settings.supportMultipleWindows())
      assertFalse(openerWebView.settings.javaScriptCanOpenWindowsAutomatically)

      val chromeClient = Shadows.shadowOf(openerWebView).webChromeClient

      // 1. Ungestured script popup when blockPopups = true is rejected immediately with 0 staging WebViews
      val transportRejected = openerWebView.WebViewTransport()
      val msgRejected = Message.obtain().apply { obj = transportRejected }
      assertFalse(chromeClient.onCreateWindow(openerWebView, false, false, msgRejected))
      assertNull(transportRejected.webView)
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(harness.viewModel.uiState.value.statusMessage?.contains("Blocked popup") == true)

      // 2. When blockPopups = false, script popup to ad/popunder/$popup rule is STILL staged & blocked!
      harness.controller.applySettings(
        tabId = tab1Id,
        webView = openerWebView,
        settings = BrowserSettings(blockPopups = false),
        desktopMode = false,
      )
      assertTrue(openerWebView.settings.javaScriptCanOpenWindowsAutomatically)

      val transportAdPopup = openerWebView.WebViewTransport()
      val msgAdPopup = Message.obtain().apply { obj = transportAdPopup }
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, false, msgAdPopup))
      val adStaging = transportAdPopup.webView!!
      assertEquals(1, harness.controller.getPendingPopupCountForTest())
      // Verify staging WebView security lockdown
      assertFalse(adStaging.settings.javaScriptEnabled)
      assertFalse(adStaging.settings.supportMultipleWindows())
      assertFalse(adStaging.settings.javaScriptCanOpenWindowsAutomatically)
      assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, adStaging.settings.mixedContentMode)
      assertFalse(adStaging.settings.allowFileAccess)
      assertFalse(adStaging.settings.allowContentAccess)

      val adStagingClient = Shadows.shadowOf(adStaging).webViewClient
      assertTrue(
        adStagingClient.shouldOverrideUrlLoading(
          adStaging,
          FakeWebResourceRequest("https://popunder.example.org/landing", mainFrame = true),
        ),
      )
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(adStaging).wasDestroyCalled())
      assertEquals(1, harness.viewModel.uiState.value.tabs.size)

      // 3. Domain-scoped $popup rule blocks popup from news.org
      val transportDomainPopup = openerWebView.WebViewTransport()
      val msgDomainPopup = Message.obtain().apply { obj = transportDomainPopup }
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, msgDomainPopup))
      val domainStaging = transportDomainPopup.webView!!
      assertTrue(
        Shadows.shadowOf(domainStaging).webViewClient.shouldOverrideUrlLoading(
          domainStaging,
          FakeWebResourceRequest("https://popup-blocked.example.net/offer", mainFrame = true),
        ),
      )
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(domainStaging).wasDestroyCalled())
      assertEquals(1, harness.viewModel.uiState.value.tabs.size)

      // 4. about:blank popunder followed by redirect to blocked domain is destroyed & blocked
      val transportBlankPopunder = openerWebView.WebViewTransport()
      val msgBlankPopunder = Message.obtain().apply { obj = transportBlankPopunder }
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, msgBlankPopunder))
      val blankStaging = transportBlankPopunder.webView!!
      val blankClient = Shadows.shadowOf(blankStaging).webViewClient
      assertFalse(
        blankClient.shouldOverrideUrlLoading(
          blankStaging,
          FakeWebResourceRequest("about:blank", mainFrame = true),
        ),
      )
      assertEquals(1, harness.controller.getPendingPopupCountForTest())
      assertFalse(Shadows.shadowOf(blankStaging).wasDestroyCalled())
      assertTrue(
        blankClient.shouldOverrideUrlLoading(
          blankStaging,
          FakeWebResourceRequest("https://ads.example.com/pop", mainFrame = true, redirect = true),
        ),
      )
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(blankStaging).wasDestroyCalled())

      // 5. Watchdog timeout on idle about:blank popunder destroys staging WebView
      val transportIdleWatchdog = openerWebView.WebViewTransport()
      val msgIdleWatchdog = Message.obtain().apply { obj = transportIdleWatchdog }
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, msgIdleWatchdog))
      val idleStaging = transportIdleWatchdog.webView!!
      Shadows.shadowOf(idleStaging).webViewClient.onPageStarted(idleStaging, "about:blank", null)
      assertEquals(1, harness.controller.getPendingPopupCountForTest())
      Shadows.shadowOf(Looper.getMainLooper()).idleFor(2600, TimeUnit.MILLISECONDS)
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(idleStaging).wasDestroyCalled())

      // 6. User-initiated popup allowed by @@...$popup opens a real new tab and destroys staging WebView
      val transportAllowedPopup = openerWebView.WebViewTransport()
      val msgAllowedPopup = Message.obtain().apply { obj = transportAllowedPopup }
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, msgAllowedPopup))
      val allowedStaging = transportAllowedPopup.webView!!
      assertTrue(
        Shadows.shadowOf(allowedStaging).webViewClient.shouldOverrideUrlLoading(
          allowedStaging,
          FakeWebResourceRequest("https://popup-allowed.example.com/oauth", mainFrame = true, gesture = true),
        ),
      )
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(allowedStaging).wasDestroyCalled())
      assertEquals(2, harness.viewModel.uiState.value.tabs.size)
      assertEquals(
        "https://popup-allowed.example.com/oauth",
        harness.viewModel.uiState.value.activeTab.url,
      )
      // Opening tab's own WebView loads cleanly with popup approval preserved
      val popupTabId = harness.viewModel.uiState.value.activeTab.id
      val loadResult =
        harness.controller.evaluateAndLoadUrl(popupTabId, "https://popup-allowed.example.com/oauth")
      assertTrue(loadResult is LoadUrlOutcome.Allowed)

      // 7. External-app popup: ungestured market: is blocked; gestured market: launches intent safely
      val transportExtAuto = openerWebView.WebViewTransport()
      assertTrue(
        chromeClient.onCreateWindow(openerWebView, false, false, Message.obtain().apply { obj = transportExtAuto }),
      )
      val extAutoStaging = transportExtAuto.webView!!
      assertTrue(
        Shadows.shadowOf(extAutoStaging).webViewClient.shouldOverrideUrlLoading(
          extAutoStaging,
          FakeWebResourceRequest("market://details?id=com.spam.popup", mainFrame = true),
        ),
      )
      assertEquals(0, launchedPopupIntents.size)
      assertTrue(Shadows.shadowOf(extAutoStaging).wasDestroyCalled())

      val transportExtUser = openerWebView.WebViewTransport()
      assertTrue(
        chromeClient.onCreateWindow(openerWebView, false, true, Message.obtain().apply { obj = transportExtUser }),
      )
      val extUserStaging = transportExtUser.webView!!
      assertTrue(
        Shadows.shadowOf(extUserStaging).webViewClient.shouldOverrideUrlLoading(
          extUserStaging,
          FakeWebResourceRequest("market://details?id=com.legit.app", mainFrame = true, gesture = true),
        ),
      )
      assertEquals(1, launchedPopupIntents.size)
      assertTrue(Shadows.shadowOf(extUserStaging).wasDestroyCalled())

      // 8. Staging cap + destroyTab / burnAllData leaves ZERO orphaned staging WebViews
      val transportCap1 = openerWebView.WebViewTransport()
      val transportCap2 = openerWebView.WebViewTransport()
      val transportCap3 = openerWebView.WebViewTransport()
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, Message.obtain().apply { obj = transportCap1 }))
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, Message.obtain().apply { obj = transportCap2 }))
      assertTrue(chromeClient.onCreateWindow(openerWebView, false, true, Message.obtain().apply { obj = transportCap3 }))
      assertEquals(2, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(transportCap1.webView!!).wasDestroyCalled())

      harness.controller.destroyTab(tab1Id)
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(transportCap2.webView!!).wasDestroyCalled())
      assertTrue(Shadows.shadowOf(transportCap3.webView!!).wasDestroyCalled())

      val opener2 =
        harness.controller.getOrCreateWebView(
          context = harness.context,
          tabId = "tab-burn",
          settings = BrowserSettings(blockPopups = false),
          desktopMode = false,
          callbacks = harness.viewModel,
        )
      val transportBurn = opener2.WebViewTransport()
      assertTrue(
        Shadows.shadowOf(opener2).webChromeClient.onCreateWindow(
          opener2,
          false,
          true,
          Message.obtain().apply { obj = transportBurn },
        ),
      )
      assertEquals(1, harness.controller.getPendingPopupCountForTest())
      harness.viewModel.burnAllData(harness.context)
      assertEquals(0, harness.controller.getPendingPopupCountForTest())
      assertTrue(Shadows.shadowOf(transportBurn.webView!!).wasDestroyCalled())
    } finally {
      harness.dispose()
      runtime.shutdown()
    }
  }

  @Test
  fun testF_hostJniParityNavigationDocumentAndPopupRules() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||ads.example.com^
      @@||allowed.ads.example.com^
      ||forced.tracker.net^${'$'}important
      @@||forced.tracker.net^
      @@||doc-exempt.example.org^${'$'}document
      ||search.example.org/item${'$'}removeparam=utm_medium
      ||pop-ad.example.net^${'$'}popup
      """.trimIndent()

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(rules, source = EngineRuleSource.CUSTOM))

      assertTrue(
        NavigationFilter.evaluateNavigation(runtime, "https://ads.example.com/offer")
          is MainFrameNavigationDecision.Block,
      )
      assertTrue(
        NavigationFilter.evaluateNavigation(runtime, "https://allowed.ads.example.com/offer")
          is MainFrameNavigationDecision.Allow,
      )
      assertTrue(
        NavigationFilter.evaluateNavigation(runtime, "https://forced.tracker.net/click")
          is MainFrameNavigationDecision.Block,
      )

      val docNav =
        NavigationFilter.evaluateNavigation(runtime, "https://doc-exempt.example.org/home")
          as MainFrameNavigationDecision.Allow
      assertTrue(docNav.documentExempt)

      val rewriteNav =
        NavigationFilter.evaluateNavigation(
          runtime,
          "https://search.example.org/item?id=9&utm_medium=social",
        ) as MainFrameNavigationDecision.Allow
      assertEquals("https://search.example.org/item?id=9", rewriteNav.effectiveUrl)

      val popupNav =
        NavigationFilter.evaluateNavigation(
          runtime,
          "https://pop-ad.example.net/offer",
          sourceUrl = "https://publisher.org",
          isPopup = true,
        ) as MainFrameNavigationDecision.Block
      assertTrue(popupNav.blockedByPopupRule)
    } finally {
      runtime.shutdown()
    }
  }
}
