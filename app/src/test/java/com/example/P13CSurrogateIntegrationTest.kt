package com.example

import android.content.Context
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.ServiceWorkerControllerBridge
import com.example.engine.adblock.ServiceWorkerRequestInterceptor
import com.example.engine.adblock.WebViewRequestInterceptor
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P13CSurrogateIntegrationTest {

  private class FakeWebResourceRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean = false,
    private val redirect: Boolean = false,
    private val httpMethod: String = "GET",
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = mainFrame
    override fun isRedirect(): Boolean = redirect
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = httpMethod
    override fun getRequestHeaders(): Map<String, String> = headers
  }

  private class RecordingServiceWorkerBridge : ServiceWorkerControllerBridge {
    override val isServiceWorkerSupported: Boolean = true
    var registeredClient: androidx.webkit.ServiceWorkerClientCompat? = null

    override fun setServiceWorkerClient(client: androidx.webkit.ServiceWorkerClientCompat) {
      registeredClient = client
    }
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

  private fun loadHostNativeLibraryIfPresent(): Boolean {
    val candidates =
      listOf(
        File("native/obsidian-adblock/target/release/libobsidian_adblock.so"),
        File("../native/obsidian-adblock/target/release/libobsidian_adblock.so"),
      )
    val hostLib = candidates.firstOrNull { it.isFile } ?: return false
    AdBlockBridge.loadFromPathForTest(hostLib.canonicalPath)
    return true
  }

  @Before
  fun setUp() {
    ServiceWorkerRequestInterceptor.resetForTest()
  }

  @After
  fun tearDown() {
    ServiceWorkerRequestInterceptor.resetForTest()
  }

  @Test
  fun `kotlin decision gate serves surrogates only when matched fails closed on invalid inputs and ignores removeparam`() {
    val noopJsUri = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs="
    val noopCssUri = "data:text/css;base64,Lyogbm9vcCAqLwo="
    val noopHtmlUri =
      "data:text/html;base64,PCFET0NUWVBFIGh0bWw+PGh0bWw+PGhlYWQ+PG1ldGEgY2hhcnNldD0idXRmLTgiPjwvaGVhZD48Ym9keT48L2JvZHk+PC9odG1sPg=="
    val noopTxtUri = "data:text/plain;base64,Cg=="
    val gifUri =
      "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAICRAEAOw=="
    val pngUri =
      "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAC0lEQVR42mNgQAcAABIAAeRVjecAAAAASUVORK5CYII="

    // 1. Allowed -> null
    assertNull(
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = false),
        "script",
      )
    )

    // 2. $redirect-rule or normal @@ exception with non-null redirect while matched=false -> MUST return null
    assertNull(
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = false, redirect = noopJsUri),
        "script",
      )
    )
    assertNull(
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = false, exceptionRule = "@@||ads.example.com^", redirect = noopJsUri),
        "script",
      )
    )

    // 3. $removeparam rewrittenUrl while matched=false -> MUST return null
    assertNull(
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = false, rewrittenUrl = "https://example.com/?clean=1"),
        "xmlhttprequest",
      )
    )

    // 4. Blocked without redirect -> empty 200 OK blocked response
    val blockedNoRedirect =
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = true, matchedFilter = "||ads.example.com^"),
        "script",
      )!!
    assertEquals("application/javascript", blockedNoRedirect.mimeType)
    assertEquals(200, blockedNoRedirect.statusCode)
    assertTrue(blockedNoRedirect.data.readBytes().isEmpty())

    // 5. Blocked with each of the 6 valid surrogates -> exact surrogate response + headers
    val validCases =
      listOf(
        Triple("script", noopJsUri, "application/javascript"),
        Triple("stylesheet", noopCssUri, "text/css"),
        Triple("subdocument", noopHtmlUri, "text/html"),
        Triple("xmlhttprequest", noopTxtUri, "text/plain"),
        Triple("image", gifUri, "image/gif"),
        Triple("image", pngUri, "image/png"),
      )
    for ((reqType, dataUri, expectedMime) in validCases) {
      val resp =
        WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
          AdBlockDecision(matched = true, redirect = dataUri),
          reqType,
        )!!
      assertEquals(expectedMime, resp.mimeType)
      assertEquals("no-store", resp.responseHeaders["Cache-Control"])
      assertEquals("nosniff", resp.responseHeaders["X-Content-Type-Options"])
      assertTrue(resp.data.readBytes().isNotEmpty())
    }

    // 6. Blocked with invalid/unsupported surrogate or unsafe CORS -> fails closed to empty blocked response (NEVER null)
    val invalidUris =
      listOf(
        "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=",
        "https://evil.example/payload.js",
        "data:application/javascript;base64,bad!!",
        "data:application/javascript;base64,",
      )
    for (badUri in invalidUris) {
      val fallback =
        WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
          AdBlockDecision(matched = true, redirect = badUri),
          "script",
        )!!
      assertEquals("application/javascript", fallback.mimeType)
      assertEquals(200, fallback.statusCode)
      assertTrue(fallback.data.readBytes().isEmpty())
    }

    // CORS insufficient Origin falls back closed to empty blocked response
    val corsFallback =
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = true, redirect = noopJsUri),
        "script",
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "null"),
      )!!
    assertTrue(corsFallback.data.readBytes().isEmpty())

    // Valid CORS Origin echoes exact Origin and Vary: Origin
    val corsAllowed =
      WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
        AdBlockDecision(matched = true, redirect = noopJsUri),
        "script",
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "https://publisher.example.org"),
      )!!
    assertEquals("https://publisher.example.org", corsAllowed.responseHeaders["Access-Control-Allow-Origin"])
    assertEquals("Origin", corsAllowed.responseHeaders["Vary"])
    assertEquals("(function(){})();", String(corsAllowed.data.readBytes(), Charsets.UTF_8))
  }

  @Test
  fun `enforces all 14 decision exception site-policy party and fail-closed regression cases`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||ads.example.com/plain.js^${'$'}script
      ||ads.example.com/ima.js^${'$'}script,redirect=noopjs
      ||cdn.example.net/only-rule.js^${'$'}script,redirect-rule=noopjs
      ||cdn.example.net/blocked-with-rule.js^${'$'}script
      ||cdn.example.net/blocked-with-rule.js^${'$'}script,redirect-rule=noopjs
      ||ads.example.com/normal-exc.js^${'$'}script,redirect=noopjs
      @@||ads.example.com/normal-exc.js^${'$'}script
      ||ads.example.com/explicit-exc.js^${'$'}script,redirect=noopjs
      @@||ads.example.com/explicit-exc.js^${'$'}script,redirect=noopjs
      ||ads.example.com/important.js^${'$'}script,redirect=noopjs,important
      @@||ads.example.com/important.js^${'$'}script
      ||ads.example.com/missing.js^${'$'}script,redirect=nonexistent-surrogate
      ||tracker.example.net/tp-sdk.js^${'$'}script,third-party,redirect=noopjs
      ||uncond.example.com/always.js^${'$'}script,redirect=noopjs
      """
        .trimIndent()

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(rules, EngineRuleSource.CUSTOM))
      val publisher = "https://publisher.example.org/article"

      // 1. Allowed request -> returns null
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest("https://publisher.example.org/app.js", headers = mapOf("Sec-Fetch-Dest" to "script")),
          publisher,
        )
      )

      // 2. Blocked without redirect -> empty 200 OK blocked response
      val plainBlocked =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest("https://ads.example.com/plain.js", headers = mapOf("Sec-Fetch-Dest" to "script")),
          publisher,
        )!!
      assertEquals("application/javascript", plainBlocked.mimeType)
      assertEquals(200, plainBlocked.statusCode)
      assertTrue(plainBlocked.data.readBytes().isEmpty())

      // 3. Blocked with $redirect=noopjs -> surrogate response
      val redirectSurrogate =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest("https://ads.example.com/ima.js", headers = mapOf("Sec-Fetch-Dest" to "script")),
          publisher,
        )!!
      assertEquals("application/javascript", redirectSurrogate.mimeType)
      assertEquals("nosniff", redirectSurrogate.responseHeaders["X-Content-Type-Options"])
      assertEquals("(function(){})();", String(redirectSurrogate.data.readBytes(), Charsets.UTF_8))

      // 4. $redirect-rule without matching blocking rule (matched=false, redirect!=null) -> MUST return null
      val rawRedirectRuleDecision =
        runtime.checkNetworkRequest("https://cdn.example.net/only-rule.js", publisher, "script", "GET")
      assertFalse(rawRedirectRuleDecision.matched)
      assertNotNull(rawRedirectRuleDecision.redirect)
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest("https://cdn.example.net/only-rule.js", headers = mapOf("Sec-Fetch-Dest" to "script")),
          publisher,
        )
      )

      // 5. $redirect-rule paired with blocking rule -> MUST return surrogate
      val blockedWithRule =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://cdn.example.net/blocked-with-rule.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          publisher,
        )!!
      assertEquals("(function(){})();", String(blockedWithRule.data.readBytes(), Charsets.UTF_8))

      // 6. Normal @@ exception cancelling block -> MUST return null
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://ads.example.com/normal-exc.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          publisher,
        )
      )

      // 7. Explicit @@...$redirect=... exception -> MUST return null
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://ads.example.com/explicit-exc.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          publisher,
        )
      )

      // 8. $important blocking+redirect overriding @@ exception -> MUST return surrogate
      val importantOverride =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://ads.example.com/important.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          publisher,
        )!!
      assertEquals("(function(){})();", String(importantOverride.data.readBytes(), Charsets.UTF_8))

      // 9. Blocked rule referencing unknown surrogate resource -> empty blocked response (NOT null)
      val missingResourceBlocked =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://ads.example.com/missing.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          publisher,
        )!!
      assertEquals("application/javascript", missingResourceBlocked.mimeType)
      assertTrue(missingResourceBlocked.data.readBytes().isEmpty())

      // 10. Invalid / unsupported redirect data URI (or insufficient CORS context) -> fail closed to empty blocked response;
      //     synthetic matched=false with valid redirect -> MUST return null!
      val unsupportedSvgFallback =
        WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
          decision =
            AdBlockDecision(
              matched = true,
              redirect = "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=",
            ),
          requestType = "image",
          requestHeaders = emptyMap(),
        )!!
      assertEquals("text/plain", unsupportedSvgFallback.mimeType)
      assertTrue(unsupportedSvgFallback.data.readBytes().isEmpty())

      val insufficientCorsFallback =
        WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
          decision =
            AdBlockDecision(
              matched = true,
              redirect = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs=",
            ),
          requestType = "script",
          requestHeaders = mapOf("Sec-Fetch-Mode" to "cors"),
        )!!
      assertEquals("application/javascript", insufficientCorsFallback.mimeType)
      assertTrue(insufficientCorsFallback.data.readBytes().isEmpty())

      assertNull(
        WebViewRequestInterceptor.buildBlockedOrSurrogateResponse(
          decision =
            AdBlockDecision(
              matched = false,
              redirect = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs=",
            ),
          requestType = "script",
          requestHeaders = emptyMap(),
        )
      )

      // 11. Per-site AdBlock protection disabled -> returns null even on $redirect match
      runtime.setSitePolicies(mapOf("publisher.example.org" to false))
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest("https://ads.example.com/ima.js", headers = mapOf("Sec-Fetch-Dest" to "script")),
          publisher,
        )
      )
      runtime.setSitePolicies(emptyMap())

      // 12. Global AdBlock protection disabled -> returns null
      runtime.setGlobalEnabled(false)
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest("https://ads.example.com/ima.js", headers = mapOf("Sec-Fetch-Dest" to "script")),
          publisher,
        )
      )
      runtime.setGlobalEnabled(true)

      // 13. First-party vs third-party ($third-party,redirect=noopjs)
      val tpBlocked =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://tracker.example.net/tp-sdk.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          "https://news.example.org/story",
        )!!
      assertEquals("(function(){})();", String(tpBlocked.data.readBytes(), Charsets.UTF_8))

      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://tracker.example.net/tp-sdk.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          "https://app.tracker.example.net/dashboard",
        )
      )

      // 14. Missing source context: $third-party stays unblocked (null), unconditional $redirect blocks with surrogate
      assertNull(
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://tracker.example.net/tp-sdk.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          null,
        )
      )
      val missingContextUncond =
        WebViewRequestInterceptor.shouldBlockRequest(
          runtime,
          FakeWebResourceRequest(
            "https://uncond.example.com/always.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
          null,
        )!!
      assertEquals("(function(){})();", String(missingContextUncond.data.readBytes(), Charsets.UTF_8))
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `webview client serves surrogates respects main-frame bypass per-site policies reloads and repeated streams`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val context = ApplicationProvider.getApplicationContext<Context>()
    val runtime = AdBlockRuntime()
    val controller = WebViewController(runtime)

    val initialRules =
      """
      ||ads.example.com/ima.js^${'$'}script,redirect=noopjs
      ||ads.example.com/style.css^${'$'}stylesheet,redirect=noopcss
      ||ads.example.com/frame.html^${'$'}subdocument,redirect=noophtml
      ||ads.example.com/log.txt^${'$'}xmlhttprequest,redirect=nooptxt
      ||ads.example.com/pixel.gif^${'$'}image,redirect=1x1-transparent.gif
      ||ads.example.com/banner.png^${'$'}image,redirect=2x2-transparent.png
      ||ads.example.com/no-surrogate.js^${'$'}script
      """
        .trimIndent()

    try {
      assertTrue(runtime.initialize(initialRules, EngineRuleSource.CUSTOM))
      val webView =
        controller.getOrCreateWebView(
          context = context,
          tabId = "tab-surrogate",
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = noOpCallbacks,
        )
      controller.loadUrl("tab-surrogate", "https://publisher.example.org/watch")
      val client = Shadows.shadowOf(webView).webViewClient

      // Main-frame navigation must always bypass even if URL matches redirect rule
      assertNull(
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest("https://ads.example.com/frame.html", mainFrame = true),
        )
      )

      // Verify all 6 surrogates through real WebViewClient.shouldInterceptRequest
      val jsResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/ima.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )!!
      assertEquals("application/javascript", jsResp.mimeType)
      assertEquals("(function(){})();", String(jsResp.data.readBytes(), Charsets.UTF_8))

      val cssResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/style.css",
            headers = mapOf("Sec-Fetch-Dest" to "style"),
          ),
        )!!
      assertEquals("text/css", cssResp.mimeType)
      assertEquals("/* noop */\n", String(cssResp.data.readBytes(), Charsets.UTF_8))

      val htmlResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/frame.html",
            headers = mapOf("Sec-Fetch-Dest" to "iframe"),
          ),
        )!!
      assertEquals("text/html", htmlResp.mimeType)
      assertTrue(String(htmlResp.data.readBytes(), Charsets.UTF_8).contains("<!DOCTYPE html>"))

      val txtResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/log.txt",
            headers = mapOf(
              "Sec-Fetch-Dest" to "empty",
              "X-Requested-With" to "XMLHttpRequest",
            ),
          ),
        )!!
      assertEquals("text/plain", txtResp.mimeType)
      assertEquals("\n", String(txtResp.data.readBytes(), Charsets.UTF_8))

      val gifResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/pixel.gif",
            headers = mapOf("Sec-Fetch-Dest" to "image"),
          ),
        )!!
      assertEquals("image/gif", gifResp.mimeType)
      assertNull(gifResp.encoding)
      assertEquals("GIF89a", String(gifResp.data.readBytes().copyOfRange(0, 6), Charsets.US_ASCII))

      val pngResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/banner.png",
            headers = mapOf("Sec-Fetch-Dest" to "image"),
          ),
        )!!
      assertEquals("image/png", pngResp.mimeType)
      assertNull(pngResp.encoding)
      assertEquals(0x89.toByte(), pngResp.data.readBytes()[0])

      // Repeated request for same surrogate must provide a fresh, unconsumed InputStream
      val repeatJsResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/ima.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )!!
      assertEquals("(function(){})();", String(repeatJsResp.data.readBytes(), Charsets.UTF_8))

      // Blocked without surrogate returns empty body
      val plainBlocked =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/no-surrogate.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )!!
      assertTrue(plainBlocked.data.readBytes().isEmpty())

      // Per-site disable bypasses surrogate interception cleanly
      runtime.setSitePolicies(mapOf("publisher.example.org" to false))
      assertNull(
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/ima.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )
      )
      runtime.setSitePolicies(emptyMap())

      // Post-filter-list reload preserves surrogate delivery
      runtime.reinitialize(
        rulesText = "||reloaded.ads.example/new.js^${'$'}script,redirect=noopjs",
        source = EngineRuleSource.DOWNLOADED_LISTS,
      )
      val reloadedResp =
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://reloaded.ads.example/new.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )!!
      assertEquals("(function(){})();", String(reloadedResp.data.readBytes(), Charsets.UTF_8))
      // Rule from previous ruleset no longer matches
      assertNull(
        client.shouldInterceptRequest(
          webView,
          FakeWebResourceRequest(
            "https://ads.example.com/ima.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )
      )
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun `service worker interception serves surrogates enforces missing-context conservatism and handles concurrency`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||sw-ads.example.com/ima.js^${'$'}script,redirect=noopjs
      ||sw-ads.example.com/pixel.gif^${'$'}image,redirect=1x1-transparent.gif
      ||sw-ads.example.com/plain.js^${'$'}script
      ||sw-tp.example.net/analytics.js^${'$'}script,third-party,redirect=noopjs
      """
        .trimIndent()

    val runtime = AdBlockRuntime()
    val bridge = RecordingServiceWorkerBridge()
    try {
      assertTrue(runtime.initialize(rules, EngineRuleSource.CUSTOM))
      assertTrue(ServiceWorkerRequestInterceptor.installIfSupported(runtime, bridge))
      val client = bridge.registeredClient!!

      // Valid SW script surrogate with Origin context
      val swScript =
        client.shouldInterceptRequest(
          FakeWebResourceRequest(
            rawUrl = "https://sw-ads.example.com/ima.js",
            headers = mapOf(
              "Origin" to "https://pwa.example.org",
              "Sec-Fetch-Dest" to "script",
              "Sec-Fetch-Mode" to "cors",
            ),
          )
        )!!
      assertEquals("application/javascript", swScript.mimeType)
      assertEquals("https://pwa.example.org", swScript.responseHeaders["Access-Control-Allow-Origin"])
      assertEquals("Origin", swScript.responseHeaders["Vary"])
      assertEquals("(function(){})();", String(swScript.data.readBytes(), Charsets.UTF_8))

      // Valid SW binary GIF surrogate with Referer context
      val swGif =
        client.shouldInterceptRequest(
          FakeWebResourceRequest(
            rawUrl = "https://sw-ads.example.com/pixel.gif",
            headers = mapOf("Referer" to "https://pwa.example.org/app", "Sec-Fetch-Dest" to "image"),
          )
        )!!
      assertEquals("image/gif", swGif.mimeType)
      assertNull(swGif.encoding)
      assertEquals("GIF89a", String(swGif.data.readBytes().copyOfRange(0, 6), Charsets.US_ASCII))

      // Blocked without surrogate -> empty 200 OK
      val swPlainBlocked =
        client.shouldInterceptRequest(
          FakeWebResourceRequest(
            rawUrl = "https://sw-ads.example.com/plain.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          )
        )!!
      assertTrue(swPlainBlocked.data.readBytes().isEmpty())

      // Allowed request -> null
      assertNull(
        client.shouldInterceptRequest(
          FakeWebResourceRequest(
            rawUrl = "https://pwa.example.org/chunk.js",
            headers = mapOf("Origin" to "https://pwa.example.org", "Sec-Fetch-Dest" to "script"),
          )
        )
      )

      // Missing Origin/Referer stays conservative for $third-party,redirect=noopjs (returns null)
      assertNull(
        client.shouldInterceptRequest(
          FakeWebResourceRequest(
            rawUrl = "https://sw-tp.example.net/analytics.js",
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          )
        )
      )

      // Per-site policy disable via Referer returns null
      runtime.setSitePolicies(mapOf("pwa.example.org" to false))
      assertNull(
        client.shouldInterceptRequest(
          FakeWebResourceRequest(
            rawUrl = "https://sw-ads.example.com/ima.js",
            headers = mapOf("Referer" to "https://pwa.example.org/index.html", "Sec-Fetch-Dest" to "script"),
          )
        )
      )
      runtime.setSitePolicies(emptyMap())

      // Repeated/concurrent SW init & interception checks remain race-free + benchmarked
      val workers = 4
      val perWorkerIterations = 250
      val pool = Executors.newFixedThreadPool(workers)
      val latch = CountDownLatch(workers)
      val successCount = AtomicInteger(0)
      try {
        val elapsedNs = measureNanoTime {
          repeat(workers) {
            pool.execute {
              try {
                ServiceWorkerRequestInterceptor.installIfSupported(runtime, bridge)
                repeat(perWorkerIterations) { idx ->
                  val req =
                    if (idx % 2 == 0) {
                      FakeWebResourceRequest(
                        rawUrl = "https://sw-ads.example.com/ima.js",
                        headers = mapOf("Referer" to "https://pwa.example.org/"),
                      )
                    } else {
                      FakeWebResourceRequest(
                        rawUrl = "https://sw-ads.example.com/pixel.gif",
                        headers = mapOf("Sec-Fetch-Dest" to "image"),
                      )
                    }
                  val resp = client.shouldInterceptRequest(req)
                  if (resp != null && resp.data.readBytes().isNotEmpty()) {
                    successCount.incrementAndGet()
                  }
                }
              } finally {
                latch.countDown()
              }
            }
          }
          assertTrue(latch.await(10, TimeUnit.SECONDS))
        }
        assertEquals(workers * perWorkerIterations, successCount.get())
        val totalMs = elapsedNs / 1_000_000.0
        println("P13C_SW_CONCURRENT_BENCHMARK requests=${workers * perWorkerIterations} totalMs=%.2f".format(totalMs))
      } finally {
        pool.shutdownNow()
      }
    } finally {
      runtime.shutdown()
    }
  }
}
