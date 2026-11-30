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
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.ServiceWorkerControllerBridge
import com.example.engine.adblock.ServiceWorkerRequestInterceptor
import com.example.engine.adblock.UrlRewriteValidationResult
import com.example.engine.adblock.UrlRewriteValidator
import com.example.engine.adblock.WebViewRequestInterceptor
import com.example.engine.adblock.WebViewRequestInterceptor.RequestInterceptionDecision
import java.io.File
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
class P14RemoveParamTest {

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
  fun `ordinary multiple repeated percent-encoded empty and query-less rewrites validate accurately`() {
    // 1. Ordinary $removeparam
    val single =
      UrlRewriteValidator.validate(
        "https://shop.example.org/item?fbclid=12345&id=7",
        "https://shop.example.org/item?id=7",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten("https://shop.example.org/item?id=7", removedParamCount = 1),
      single,
    )

    // 2. Multiple removed parameters (partial removal & complete query strip)
    val multiPartial =
      UrlRewriteValidator.validate(
        "https://shop.example.org/item?utm_source=news&fbclid=1&id=7&gclid=2",
        "https://shop.example.org/item?id=7",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten("https://shop.example.org/item?id=7", removedParamCount = 3),
      multiPartial,
    )

    val multiFullStrip =
      UrlRewriteValidator.validate(
        "https://shop.example.org/item?utm_source=news&fbclid=1#details",
        "https://shop.example.org/item#details",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten("https://shop.example.org/item#details", removedParamCount = 2),
      multiFullStrip,
    )

    // 3. Repeated parameter names: preserve surviving duplicates and strip targeted duplicates
    val repeatedKeep =
      UrlRewriteValidator.validate(
        "https://search.example.org/list?tag=a&utm=1&tag=b",
        "https://search.example.org/list?tag=a&tag=b",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten(
        "https://search.example.org/list?tag=a&tag=b",
        removedParamCount = 1,
      ),
      repeatedKeep,
    )

    val repeatedRemoved =
      UrlRewriteValidator.validate(
        "https://search.example.org/list?utm=1&utm=2&q=ok",
        "https://search.example.org/list?q=ok",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten("https://search.example.org/list?q=ok", removedParamCount = 2),
      repeatedRemoved,
    )

    // 4. Percent-encoded parameter names and values (case-normalized hex & UTF-8 equivalence)
    val encoded =
      UrlRewriteValidator.validate(
        "https://api.example.org/v1?utm%5Fsource=mail&a%20b=hello%2Bworld%2F1&lang=%C3%A9",
        "https://api.example.org/v1?a%20b=hello%2Bworld%2f1&lang=%c3%a9",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten(
        "https://api.example.org/v1?a%20b=hello%2Bworld%2f1&lang=%c3%a9",
        removedParamCount = 1,
      ),
      encoded,
    )

    // 5. Empty parameter values (`empty=`) and bare flags (`flag`)
    val emptyAndBare =
      UrlRewriteValidator.validate(
        "https://forms.example.org/submit?empty=&flag&fbclid=1",
        "https://forms.example.org/submit?empty=&flag",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten(
        "https://forms.example.org/submit?empty=&flag",
        removedParamCount = 1,
      ),
      emptyAndBare,
    )

    val emptyStripped =
      UrlRewriteValidator.validate(
        "https://forms.example.org/submit?fbclid=",
        "https://forms.example.org/submit",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten("https://forms.example.org/submit", removedParamCount = 1),
      emptyStripped,
    )

    // Stripping `=` from empty= into bare `empty` alters parameter syntax and must be rejected
    assertTrue(
      UrlRewriteValidator.validate(
        "https://forms.example.org/submit?empty=&fbclid=1",
        "https://forms.example.org/submit?empty",
      ) is UrlRewriteValidationResult.Rejected
    )

    // 6. Query-less URLs remain unchanged; synthetic query injection is rejected
    assertEquals(
      UrlRewriteValidationResult.Unchanged,
      UrlRewriteValidator.validate(
        "https://params.example.org/article#top",
        "https://params.example.org/article#top",
      ),
    )
    assertTrue(
      UrlRewriteValidator.validate(
        "https://params.example.org/article",
        "https://params.example.org/article?injected=1",
      ) is UrlRewriteValidationResult.Rejected
    )
  }

  @Test
  fun `rejects tampered unrelated parameters malformed urls and cross-origin open redirects`() {
    // 7. Unrelated parameters tampered, reordered, or added -> rejected
    val tamperedCases =
      listOf(
        // Reordered surviving params
        "https://a.example.org/p?x=1&y=2&utm=3" to "https://a.example.org/p?y=2&x=1",
        // Mutated surviving param value
        "https://a.example.org/p?x=1&utm=3" to "https://a.example.org/p?x=2",
        // Mutated surviving param name
        "https://a.example.org/p?x=1&utm=3" to "https://a.example.org/p?z=1",
        // Added extra parameter
        "https://a.example.org/p?x=1&utm=3" to "https://a.example.org/p?x=1&evil=1",
        // Duplicated parameter count above original
        "https://a.example.org/p?x=1&utm=3" to "https://a.example.org/p?x=1&x=1&x=1",
      )
    for ((orig, rew) in tamperedCases) {
      assertTrue(
        "Expected rejection for $orig -> $rew",
        UrlRewriteValidator.validate(orig, rew) is UrlRewriteValidationResult.Rejected,
      )
    }

    // 8. Invalid / malformed rewritten URLs
    val malformedCases =
      listOf(
        null,
        "",
        "   ",
        "/relative/path?x=1",
        "javascript:alert(1)",
        "data:text/plain,hello",
        "https://a.example.org/p?x=1\nSet-Cookie: a=b",
        "https://a.example.org\\p?x=1",
        "https://a.example.org:99999/p?x=1",
        "https://a.example.org:0/p?x=1",
        "https://999.999.999.999/p?x=1",
        "https://a.example.org/p?" + "a=1&".repeat(5000),
      )
    for (bad in malformedCases) {
      assertTrue(
        "Expected rejection for malformed rewrittenUrl=$bad",
        UrlRewriteValidator.validate("https://a.example.org/p?x=1&utm=2", bad)
          is UrlRewriteValidationResult.Rejected,
      )
    }

    // 9. Cross-origin, scheme downgrade, port change, userinfo change, path change, fragment change
    val unsafeOriginCases =
      listOf(
        // Cross-origin host swap
        "https://a.example.org/p?x=1&utm=2" to "https://evil.example.net/p?x=1",
        // Subdomain swap
        "https://a.example.org/p?x=1&utm=2" to "https://b.example.org/p?x=1",
        // Scheme downgrade
        "https://a.example.org/p?x=1&utm=2" to "http://a.example.org/p?x=1",
        // Port change
        "https://a.example.org/p?x=1&utm=2" to "https://a.example.org:8443/p?x=1",
        // Userinfo injection
        "https://a.example.org/p?x=1&utm=2" to "https://user@a.example.org/p?x=1",
        // Path rewrite
        "https://a.example.org/p?x=1&utm=2" to "https://a.example.org/other?x=1",
        // Fragment tampering
        "https://a.example.org/p?x=1&utm=2#sec1" to "https://a.example.org/p?x=1#sec2",
      )
    for ((orig, rew) in unsafeOriginCases) {
      assertTrue(
        "Expected security rejection for $orig -> $rew",
        UrlRewriteValidator.validate(orig, rew) is UrlRewriteValidationResult.Rejected,
      )
    }

    // Explicit default port (:443 on https) vs implicit 443 and uppercase scheme/host canonicalization ARE allowed
    val canonicalOrigin =
      UrlRewriteValidator.validate(
        "https://A.Example.org:443?x=1&utm=2",
        "https://a.example.org/?x=1",
      )
    assertEquals(
      UrlRewriteValidationResult.Rewritten("https://a.example.org/?x=1", removedParamCount = 1),
      canonicalOrigin,
    )
  }

  @Test
  fun `enforces decision precedence across important blocks exceptions redirect-rule and surrogates`() {
    val noopJsUri = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs="
    val url = "https://cdn.example.net/script.js?fbclid=1&v=2"
    val cleanUrl = "https://cdn.example.net/script.js?v=2"

    // 10. $important block (matched=true) overrides rewrittenUrl -> MUST Block, never Rewrite
    val importantDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = true,
            important = true,
            matchedFilter = "||cdn.example.net^\$important",
            rewrittenUrl = cleanUrl,
          ),
        originalUrl = url,
        requestType = "script",
        sourceUrl = "https://publisher.example.org/",
        partyRelationship = PartyRelationship.THIRD_PARTY,
      )
    assertTrue(importantDecision is RequestInterceptionDecision.Block)
    val importantBlock = importantDecision as RequestInterceptionDecision.Block
    assertFalse(importantBlock.isSurrogate)
    assertNull(importantBlock.outcome.rewrittenUrl)
    assertTrue(importantBlock.response.data.readBytes().isEmpty())

    // 11. Normal @@ exception (exceptionRule != null) suppresses rewriting -> MUST Allow
    val exceptionDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = false,
            exceptionRule = "@@||cdn.example.net^",
            rewrittenUrl = cleanUrl,
          ),
        originalUrl = url,
        requestType = "script",
      )
    assertTrue(exceptionDecision is RequestInterceptionDecision.Allow)
    assertNull((exceptionDecision as RequestInterceptionDecision.Allow).outcome?.rewrittenUrl)

    // 12. $redirect-rule without block (matched=false, redirect!=null) -> NEVER serves surrogate
    val redirectRuleOnly =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision = AdBlockDecision(matched = false, redirect = noopJsUri),
        originalUrl = url,
        requestType = "script",
      )
    assertTrue(redirectRuleOnly is RequestInterceptionDecision.Allow)

    // Paired non-blocking $redirect-rule + independent $removeparam -> allows safe Rewrite without surrogate
    val redirectRuleWithRewrite =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = false,
            redirect = noopJsUri,
            rewrittenUrl = cleanUrl,
          ),
        originalUrl = url,
        requestType = "script",
      )
    assertTrue(redirectRuleWithRewrite is RequestInterceptionDecision.Rewrite)
    assertEquals(cleanUrl, (redirectRuleWithRewrite as RequestInterceptionDecision.Rewrite).rewrittenUrl)

    // 13. Existing surrogate redirect (matched=true, redirect!=null) still serves surrogate even if rewrittenUrl is present
    val surrogateDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = true,
            redirect = noopJsUri,
            rewrittenUrl = cleanUrl,
          ),
        originalUrl = url,
        requestType = "script",
      )
    assertTrue(surrogateDecision is RequestInterceptionDecision.Block)
    val surrogateBlock = surrogateDecision as RequestInterceptionDecision.Block
    assertTrue(surrogateBlock.isSurrogate)
    assertNull(surrogateBlock.outcome.rewrittenUrl)
    assertEquals("(function(){})();", String(surrogateBlock.response.data.readBytes(), Charsets.UTF_8))

    // Valid authorized rewrite (`!matched && exceptionRule == null && valid rewrittenUrl`)
    val validRewrite =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision = AdBlockDecision(matched = false, rewrittenUrl = cleanUrl),
        originalUrl = url,
        requestType = "script",
      )
    assertTrue(validRewrite is RequestInterceptionDecision.Rewrite)
    assertEquals(1, (validRewrite as RequestInterceptionDecision.Rewrite).removedParamCount)
    assertEquals(cleanUrl, validRewrite.outcome.rewrittenUrl)

    // Unsafe rewrittenUrl in decision fails safe to Allow with rewrittenUrl == null
    val unsafeRewriteFallback =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision = AdBlockDecision(matched = false, rewrittenUrl = "https://evil.example.net/steal?v=2"),
        originalUrl = url,
        requestType = "script",
      )
    assertTrue(unsafeRewriteFallback is RequestInterceptionDecision.Allow)
    assertNull((unsafeRewriteFallback as RequestInterceptionDecision.Allow).outcome?.rewrittenUrl)
  }

  @Test
  fun `protects main-frame navigations across interceptors and WebViewController`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val runtime = AdBlockRuntime()
    val controller = WebViewController(runtime)
    try {
      val webView =
        controller.getOrCreateWebView(
          context = context,
          tabId = "tab-mainframe",
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = noOpCallbacks,
        )
      val client = Shadows.shadowOf(webView).webViewClient

      // 14. Main-frame navigation must always bypass network filtering and rewriting
      val mainFrameUrl = "https://publisher.example.org/article?fbclid=12345&id=7"
      val mainFrameReq = FakeWebResourceRequest(rawUrl = mainFrameUrl, mainFrame = true)

      assertNull(client.shouldInterceptRequest(webView, mainFrameReq))
      assertNull(
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = mainFrameUrl,
          isForMainFrame = true,
          topLevelPageUrl = mainFrameUrl,
        )
      )
      assertEquals(
        RequestInterceptionDecision.Allow(null),
        WebViewRequestInterceptor.evaluateInterception(runtime, mainFrameReq, mainFrameUrl),
      )
      assertNull(WebViewRequestInterceptor.shouldBlockRequest(runtime, mainFrameReq, mainFrameUrl))
      assertEquals(
        RequestInterceptionDecision.Allow(null),
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerInterception(runtime, mainFrameReq),
      )
      assertNull(ServiceWorkerRequestInterceptor.evaluateServiceWorkerRequest(runtime, mainFrameReq))
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun `real native engine enforces removeparam exceptions site policy missing-context and SW consistency`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||params.example.org^${'$'}removeparam=fbclid
      ||multi.example.org^${'$'}removeparam=utm_source
      ||multi.example.org^${'$'}removeparam=gclid
      ||rep.example.org^${'$'}removeparam=utm
      ||enc.example.org^${'$'}removeparam=utm_source
      ||empty.example.org^${'$'}removeparam=fbclid
      ||tp-param.example.net^${'$'}third-party,removeparam=track
      ||important-param.example.net^${'$'}removeparam=track
      ||important-param.example.net^${'$'}important
      ||exc-param.example.org^${'$'}removeparam=track
      @@||exc-param.example.org^
      ||rrule-param.example.net/sdk.js^${'$'}script,redirect-rule=noopjs
      ||rrule-param.example.net/sdk.js^${'$'}removeparam=track
      ||surr.example.net/ima.js^${'$'}script,redirect=noopjs
      """
        .trimIndent()

    val runtime = AdBlockRuntime()
    val bridge = RecordingServiceWorkerBridge()
    try {
      assertTrue(runtime.initialize(rules, EngineRuleSource.CUSTOM))
      assertTrue(ServiceWorkerRequestInterceptor.installIfSupported(runtime, bridge))
      val swClient = bridge.registeredClient!!
      val publisher = "https://publisher.example.org/story"

      // 1. Ordinary $removeparam via WebViewRequestInterceptor + ServiceWorkerRequestInterceptor
      val ordinaryReq =
        FakeWebResourceRequest(
          "https://params.example.org/pixel?fbclid=12345&id=7",
          headers = mapOf("Origin" to publisher, "Sec-Fetch-Dest" to "image"),
        )
      val wvOrdinary =
        WebViewRequestInterceptor.evaluateInterception(runtime, ordinaryReq, publisher)
          as RequestInterceptionDecision.Rewrite
      val swOrdinary =
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerInterception(runtime, ordinaryReq)
          as RequestInterceptionDecision.Rewrite
      assertEquals("https://params.example.org/pixel?id=7", wvOrdinary.rewrittenUrl)
      assertEquals(wvOrdinary.rewrittenUrl, swOrdinary.rewrittenUrl)
      assertEquals(1, wvOrdinary.removedParamCount)
      // Policy-only shouldBlockRequest returns null on Rewrite; P15 swClient executes rewrite transport (fails closed offline)
      assertNull(WebViewRequestInterceptor.shouldBlockRequest(runtime, ordinaryReq, publisher))
      val swOrdinaryResp = swClient.shouldInterceptRequest(ordinaryReq)
      assertNotNull(swOrdinaryResp)
      assertTrue(swOrdinaryResp!!.statusCode in listOf(502, 504))

      // 2. Multiple $removeparam rules + stripping all query params
      val multiDecision =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://multi.example.org/event?utm_source=mail&id=7&gclid=abc#done",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Rewrite
      assertEquals("https://multi.example.org/event?id=7#done", multiDecision.rewrittenUrl)
      assertEquals(2, multiDecision.removedParamCount)

      // 3. Repeated parameter names
      val repeatedDecision =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://rep.example.org/q?tag=a&utm=1&tag=b&utm=2",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Rewrite
      assertEquals("https://rep.example.org/q?tag=a&tag=b", repeatedDecision.rewrittenUrl)
      assertEquals(2, repeatedDecision.removedParamCount)

      // 4. Percent-encoded surviving parameters stay intact
      val encodedDecision =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://enc.example.org/api?utm_source=x&a%20b=hello%2Bworld%2F1",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Rewrite
      assertEquals("https://enc.example.org/api?a%20b=hello%2Bworld%2F1", encodedDecision.rewrittenUrl)

      // 5. Empty parameter values
      val emptyDecision =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://empty.example.org/log?empty=&flag&fbclid=",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Rewrite
      assertEquals("https://empty.example.org/log?empty=&flag", emptyDecision.rewrittenUrl)

      // 6. Query-less URL stays Allow with no rewrite
      val queryLess =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://params.example.org/pixel#top",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Allow
      assertNull(queryLess.outcome?.rewrittenUrl)

      // 10. $important block wins over $removeparam
      val importantDecision =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://important-param.example.net/ping?track=1&id=9",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Block
      assertFalse(importantDecision.isSurrogate)
      assertNull(importantDecision.outcome.rewrittenUrl)

      // 11. Normal @@ exception suppresses $removeparam
      val exceptionDecision =
        WebViewRequestInterceptor.evaluateInterception(
          adBlockRuntime = runtime,
          requestUrl = "https://exc-param.example.org/ping?track=1&id=9",
          isForMainFrame = false,
          topLevelPageUrl = publisher,
        ) as RequestInterceptionDecision.Allow
      assertNull(exceptionDecision.outcome?.rewrittenUrl)

      // 12. $redirect-rule without blocking + independent $removeparam -> NO surrogate served
      val redirectRuleReq =
        FakeWebResourceRequest(
          "https://rrule-param.example.net/sdk.js?track=1&v=2",
          headers = mapOf("Referer" to publisher, "Sec-Fetch-Dest" to "script"),
        )
      val redirectRuleDecision =
        WebViewRequestInterceptor.evaluateInterception(runtime, redirectRuleReq, publisher)
          as RequestInterceptionDecision.Rewrite
      assertEquals("https://rrule-param.example.net/sdk.js?v=2", redirectRuleDecision.rewrittenUrl)
      assertNull(WebViewRequestInterceptor.shouldBlockRequest(runtime, redirectRuleReq, publisher))
      val swRedirectRuleResp = swClient.shouldInterceptRequest(redirectRuleReq)
      assertNotNull(swRedirectRuleResp)
      assertTrue(swRedirectRuleResp!!.statusCode in listOf(502, 504))

      // 13. Existing surrogate $redirect=noopjs still returns executable JS response in both WebView & SW
      val surrReq =
        FakeWebResourceRequest(
          "https://surr.example.net/ima.js",
          headers = mapOf("Referer" to publisher, "Sec-Fetch-Dest" to "script"),
        )
      val wvSurr = WebViewRequestInterceptor.shouldBlockRequest(runtime, surrReq, publisher)!!
      val swSurr = swClient.shouldInterceptRequest(surrReq)!!
      assertEquals("(function(){})();", String(wvSurr.data.readBytes(), Charsets.UTF_8))
      assertEquals("(function(){})();", String(swSurr.data.readBytes(), Charsets.UTF_8))

      // 14. Missing source context suppresses $third-party,removeparam while keeping third-party active
      val tpWithOrigin =
        WebViewRequestInterceptor.evaluateInterception(
          runtime,
          FakeWebResourceRequest(
            "https://tp-param.example.net/e?track=1&id=5",
            headers = mapOf("Origin" to publisher),
          ),
          null,
        ) as RequestInterceptionDecision.Rewrite
      assertEquals("https://tp-param.example.net/e?id=5", tpWithOrigin.rewrittenUrl)

      val tpMissingSource =
        WebViewRequestInterceptor.evaluateInterception(
          runtime,
          FakeWebResourceRequest("https://tp-param.example.net/e?track=1&id=5"),
          null,
        ) as RequestInterceptionDecision.Allow
      assertNull(tpMissingSource.outcome?.rewrittenUrl)

      // Per-site and global disable suppress $removeparam across both WebView and SW
      runtime.setSitePolicies(mapOf("publisher.example.org" to false))
      assertEquals(
        RequestInterceptionDecision.Allow(null),
        WebViewRequestInterceptor.evaluateInterception(runtime, ordinaryReq, publisher),
      )
      assertEquals(
        RequestInterceptionDecision.Allow(null),
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerInterception(runtime, ordinaryReq),
      )
      runtime.setSitePolicies(emptyMap())

      runtime.setGlobalEnabled(false)
      assertEquals(
        RequestInterceptionDecision.Allow(null),
        WebViewRequestInterceptor.evaluateInterception(runtime, ordinaryReq, publisher),
      )
      assertEquals(
        RequestInterceptionDecision.Allow(null),
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerInterception(runtime, ordinaryReq),
      )
      runtime.setGlobalEnabled(true)
    } finally {
      runtime.shutdown()
    }
  }
}
