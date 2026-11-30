package com.example

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ScriptHandler
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockEngineBackend
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CookieStoreBridge
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.HttpUrlConnectionSubresourceTransport
import com.example.engine.adblock.PageExceptionIndex
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.RequestClassifier
import com.example.engine.adblock.RuntimeCosmeticLookup
import com.example.engine.adblock.ScriptletRegistry
import com.example.engine.adblock.ScriptletRuleIndex
import com.example.engine.adblock.ServiceWorkerRequestInterceptor
import com.example.engine.adblock.WebViewRequestInterceptor
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class P16FilterCompatibilityTest {

  private class FakeWebResourceRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean = false,
    private val httpMethod: String = "GET",
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = mainFrame
    override fun isRedirect(): Boolean = false
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = httpMethod
    override fun getRequestHeaders(): Map<String, String> = headers
  }

  private data class ServerHit(
    val path: String,
    val query: String?,
    val method: String,
  ) {
    val fullUri: String
      get() = if (query.isNullOrEmpty()) path else "$path?$query"
  }

  /**
   * Deterministic in-memory backend mirroring Brave `adblock-rust` decision semantics for
   * Robolectric verification when host-architecture `.so` binaries are absent in container builds.
   */
  private class SimulatedNativeBackend(
    private val evaluator: (url: String, sourceUrl: String, requestType: String, method: String) -> AdBlockDecision,
    private val cosmeticProvider: (url: String) -> CosmeticResources = { CosmeticResources.EMPTY },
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

  private class RecordingDocStartBridge : DocumentStartJsBridge {
    override val isDocumentStartSupported: Boolean = true
    val registeredScripts = CopyOnWriteArrayList<Pair<Set<String>, String>>()
    val evaluatedScripts = CopyOnWriteArrayList<String>()
    val scanCount = AtomicInteger(0)

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      registeredScripts.add(allowedOriginRules to script)
      return ScriptHandler {}
    }

    override fun evaluateScript(
      webView: WebView,
      script: String,
      onResult: ((String?) -> Unit)?,
    ) {
      evaluatedScripts.add(script)
      if (script.contains("classes:") && script.contains("ids:")) {
        scanCount.incrementAndGet()
        onResult?.invoke("null")
      } else {
        onResult?.invoke("null")
      }
    }
  }

  private class InMemoryCookieStore : CookieStoreBridge {
    private val cookies = LinkedHashMap<String, String>()
    override fun getCookie(url: String): String? = cookies[Uri.parse(url).host]
    override fun setCookie(url: String, setCookieHeader: String) {
      Uri.parse(url).host?.let { host -> cookies[host] = setCookieHeader.substringBefore(';') }
    }
  }

  private val activeServers = mutableListOf<HttpServer>()

  @After
  fun tearDownServers() {
    activeServers.forEach { server ->
      try {
        server.stop(0)
      } catch (_: Throwable) {
      }
    }
    activeServers.clear()
  }

  private fun startServer(
    hits: CopyOnWriteArrayList<ServerHit>,
    handler: (com.sun.net.httpserver.HttpExchange) -> Unit,
  ): HttpServer {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/") { exchange ->
      hits.add(
        ServerHit(
          path = exchange.requestURI.rawPath,
          query = exchange.requestURI.rawQuery,
          method = exchange.requestMethod,
        ),
      )
      handler(exchange)
    }
    server.start()
    activeServers.add(server)
    return server
  }

  private fun findNodeBinary(): String? {
    for (candidate in listOf("/usr/local/bin/node", "/usr/bin/node", "node")) {
      try {
        val proc = ProcessBuilder(candidate, "--version").start()
        if (proc.waitFor(2, TimeUnit.SECONDS) && proc.exitValue() == 0) return candidate
      } catch (_: Exception) {
      }
    }
    return null
  }

  private fun loadHostNativeLibraryIfPresent(): Boolean {
    if (AdBlockBridge.isLibraryLoaded) return true
    val candidates =
      listOf(
        File("build/rust-host/release/libobsidian_adblock.so"),
        File("app/build/rust-host/release/libobsidian_adblock.so"),
        File("../native/obsidian-adblock/target/release/libobsidian_adblock.so"),
        File("native/obsidian-adblock/target/release/libobsidian_adblock.so"),
      )
    val found = candidates.firstOrNull { it.isFile && it.length() > 0L } ?: return false
    AdBlockBridge.loadFromPathForTest(found.absolutePath)
    return true
  }

  @Test
  fun testA_requestClassifierCoversModernFetchWorkersPingWebsocketXsltAndSecFetchSite() {
    // 1. Modern fetch() uses Sec-Fetch-Dest: empty + Sec-Fetch-Mode: cors/same-origin without X-Requested-With
    assertEquals(
      "xmlhttprequest",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://api.example.com/v2/telemetry",
        headers = mapOf("Sec-Fetch-Dest" to "empty", "Sec-Fetch-Mode" to "cors"),
      ),
    )
    assertEquals(
      "xmlhttprequest",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://site.example.com/graphql",
        headers = mapOf("Sec-Fetch-Dest" to "empty", "Sec-Fetch-Mode" to "same-origin"),
      ),
    )
    // Static fetch() with image extension retains image type (does not misclassify prefetch images as XHR)
    assertEquals(
      "image",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/hero.webp",
        headers = mapOf("Sec-Fetch-Dest" to "empty", "Sec-Fetch-Mode" to "cors"),
      ),
    )
    // Ambiguous Sec-Fetch-Dest: empty without Sec-Fetch-Mode or X-Requested-With preserves "other"
    assertEquals(
      "other",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://api.example.com/collect",
        headers = mapOf("Sec-Fetch-Dest" to "empty", "Accept" to "*/*"),
      ),
    )

    // 2. Web Workers, Worklets, Beacon ping, XSLT, WebSockets
    for (dest in listOf("worker", "sharedworker", "serviceworker", "audioworklet", "paintworklet")) {
      assertEquals(
        "script",
        RequestClassifier.inferResourceType(
          isForMainFrame = false,
          url = "https://cdn.example.com/worker-entry",
          headers = mapOf("Sec-Fetch-Dest" to dest),
        ),
      )
    }
    assertEquals(
      "ping",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://metrics.example.com/ping",
        headers = mapOf("Sec-Fetch-Dest" to "ping"),
      ),
    )
    assertEquals(
      "stylesheet",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/transform",
        headers = mapOf("Sec-Fetch-Dest" to "xslt"),
      ),
    )
    assertEquals(
      "websocket",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://rt.example.com/socket",
        headers = mapOf("Upgrade" to "websocket", "Sec-WebSocket-Key" to "dGhlIHNhbXBsZSBub25jZQ=="),
      ),
    )
    assertEquals(
      "websocket",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "wss://rt.example.com/stream",
        headers = null,
      ),
    )

    // 3. Expanded Accept + extension fallbacks
    assertEquals(
      "script",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/mod",
        headers = mapOf("Accept" to "application/javascript"),
      ),
    )
    assertEquals(
      "media",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/stream/playlist.m3u8",
        headers = null,
      ),
    )
    assertEquals(
      "font",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/fonts/inter",
        headers = mapOf("Accept" to "font/woff2"),
      ),
    )

    // 4. Sec-Fetch-Site party fallback handles Referrer-Policy: no-referrer & Service Workers
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty(
        requestUrl = "https://tracker.example.net/collect.js",
        topLevelPageUrl = null,
        headers = mapOf("Sec-Fetch-Site" to "cross-site"),
      ),
    )
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty(
        requestUrl = "https://cdn.publisher.org/bundle.js",
        topLevelPageUrl = null,
        headers = mapOf("Sec-Fetch-Site" to "same-site"),
      ),
    )
    assertEquals(
      PartyRelationship.UNKNOWN,
      RequestClassifier.classifyParty(
        requestUrl = "https://tracker.example.net/collect.js",
        topLevelPageUrl = null,
        headers = emptyMap(),
      ),
    )
  }

  @Test
  fun testB_pageExceptionIndexHandlesDocumentElemhideGenericblockBadfilterAndScoping() {
    val rules =
      """
      ! Page exception rules with badfilter cancellation and domain exclusions
      @@||whitelisted.example.org^${'$'}document
      @@||ads-only.example.com^
      @@||clean-cosmetics.example.org/articles/*${'$'}elemhide
      @@||badfiltered-ehide.example.org^${'$'}ehide
      @@||badfiltered-ehide.example.org^${'$'}elemhide,badfilter
      @@||domain-scoped.example.net^${'$'}elemhide,domain=domain-scoped.example.net|~ads.domain-scoped.example.net
      @@||gblock.example.org^${'$'}genericblock
      @@||badfiltered-gb.example.org^${'$'}genericblock
      @@||badfiltered-gb.example.org^${'$'}badfilter,genericblock
      """.trimIndent()

    // 1. Strict $document option gating: plain @@||ads-only.example.com^ is NOT $document
    assertTrue(PageExceptionIndex.hasDocumentOption("@@||whitelisted.example.org^\$document"))
    assertTrue(PageExceptionIndex.hasDocumentOption("@@||whitelisted.example.org^\$doc,important"))
    assertFalse(PageExceptionIndex.hasDocumentOption("@@||ads-only.example.com^"))
    assertFalse(PageExceptionIndex.hasDocumentOption("@@||site.com^\$~document"))

    // 2. Generic vs domain-specific network filter classification for $genericblock
    assertTrue(PageExceptionIndex.isGenericNetworkFilter("||doubleclick.net^"))
    assertTrue(PageExceptionIndex.isGenericNetworkFilter("||tracker.net^\$third-party,domain=~exempt.org"))
    assertFalse(PageExceptionIndex.isGenericNetworkFilter("||cdn.net/widget.js\$domain=gblock.example.org"))
    assertFalse(PageExceptionIndex.isGenericNetworkFilter("||cdn.net/widget.js\$from=gblock.example.org"))
    assertFalse(PageExceptionIndex.isGenericNetworkFilter("@@||allowed.com^"))

    // 3. Path, subdomain exclusion, and $badfilter matching
    val index = PageExceptionIndex.parse(rules)
    assertFalse(index.isEmpty)

    assertEquals(true to false, index.matchForPageUrl("https://www.clean-cosmetics.example.org/articles/123"))
    assertEquals(false to false, index.matchForPageUrl("https://www.clean-cosmetics.example.org/home"))
    assertEquals(false to false, index.matchForPageUrl("https://badfiltered-ehide.example.org/"))
    assertEquals(true to false, index.matchForPageUrl("https://domain-scoped.example.net/feed"))
    assertEquals(false to false, index.matchForPageUrl("https://ads.domain-scoped.example.net/frame"))
    assertEquals(false to true, index.matchForPageUrl("https://gblock.example.org/watch"))
    assertEquals(false to false, index.matchForPageUrl("https://badfiltered-gb.example.org/"))
  }

  @Test
  fun testC_adBlockRuntimeEnforcesDocumentElemhideGenericblockImportantAndCacheInvalidation() {
    val rulesV1 =
      """
      ||generic-ad.example.net^
      ||site-specific.example.net/widget.js${'$'}domain=gblock.example.org
      ||forced-tracker.example.net^${'$'}important
      @@||doc-whitelist.example.org^${'$'}document
      @@||ads-subresource-only.example.org^
      @@||ehide.example.org^${'$'}elemhide
      @@||gblock.example.org^${'$'}genericblock
      ehide.example.org##+js(set-constant, blockedFlag, true)
      """.trimIndent()

    val backendV1 =
      SimulatedNativeBackend(
        evaluator = { url, _, reqType, _ ->
          when {
            reqType == "document" && url.contains("doc-whitelist.example.org") ->
              AdBlockDecision(false, false, null, "@@||doc-whitelist.example.org^\$document", null, null)
            reqType == "document" && url.contains("ads-subresource-only.example.org") ->
              // Plain subresource exception matching URL on document check MUST NOT act as $document!
              AdBlockDecision(false, false, null, "@@||ads-subresource-only.example.org^", null, null)
            url.contains("generic-ad.example.net") ->
              AdBlockDecision(true, false, "||generic-ad.example.net^", null, null, null)
            url.contains("site-specific.example.net") ->
              AdBlockDecision(true, false, "||site-specific.example.net/widget.js\$domain=gblock.example.org", null, null, null)
            url.contains("forced-tracker.example.net") ->
              AdBlockDecision(true, true, "||forced-tracker.example.net^\$important", null, null, null)
            else -> AdBlockDecision.NOT_MATCHED
          }
        },
        cosmeticProvider = {
          CosmeticResources(hideSelectors = listOf(".ad-slot"), exceptions = emptyList(), genericHide = false)
        },
      )

    val runtime = AdBlockRuntime()
    try {
      runtime.initializeWithBackendForTest(rulesV1, backendV1)

      // 1. $document exempts third-party ad requests AND suppresses cosmetics on doc-whitelist.example.org
      val onDocWhitelisted =
        runtime.checkNetworkRequest(
          url = "https://forced-tracker.example.net/pixel.js",
          sourceUrl = "https://doc-whitelist.example.org/article",
          requestType = "script",
        )
      assertFalse(onDocWhitelisted.matched)
      assertEquals("@@||doc-whitelist.example.org^\$document", onDocWhitelisted.exceptionRule)
      val docWhitelistedCosmetic = runtime.getCosmeticResources("https://doc-whitelist.example.org/article")
      assertEquals(CosmeticResources.SUPPRESSED, docWhitelistedCosmetic)

      // 2. Plain @@||ads-subresource-only.example.org^ does NOT disable filtering for embedded ads!
      val onPlainSite =
        runtime.checkNetworkRequest(
          url = "https://generic-ad.example.net/banner.js",
          sourceUrl = "https://ads-subresource-only.example.org/page",
          requestType = "script",
        )
      assertTrue(onPlainSite.matched)

      // 3. $genericblock exempts generic non-$important rules while keeping domain-specific & $important rules active
      val genericBlockedOnGblock =
        runtime.checkNetworkRequest(
          url = "https://generic-ad.example.net/banner.js",
          sourceUrl = "https://gblock.example.org/home",
          requestType = "script",
        )
      assertFalse(genericBlockedOnGblock.matched)

      val specificBlockedOnGblock =
        runtime.checkNetworkRequest(
          url = "https://site-specific.example.net/widget.js",
          sourceUrl = "https://gblock.example.org/home",
          requestType = "script",
        )
      assertTrue(specificBlockedOnGblock.matched)

      val importantOnGblock =
        runtime.checkNetworkRequest(
          url = "https://forced-tracker.example.net/beacon",
          sourceUrl = "https://gblock.example.org/home",
          requestType = "xmlhttprequest",
        )
      assertTrue(importantOnGblock.matched)

      // 4. Page exception resolution caches per-page native $document probes (repeat checks don't repeat document queries)
      val callsBeforeCached = backendV1.networkCalls.get()
      runtime.checkNetworkRequest(
        url = "https://generic-ad.example.net/banner2.js",
        sourceUrl = "https://doc-whitelist.example.org/article",
        requestType = "script",
      )
      assertEquals(callsBeforeCached, backendV1.networkCalls.get())

      // 5. $elemhide suppresses selectors, scriptlets, AND skips CosmeticInjectionController handlers/scans
      val ehideResources = runtime.getCosmeticResources("https://ehide.example.org/post")
      assertEquals(CosmeticResources.SUPPRESSED, ehideResources)

      val context = ApplicationProvider.getApplicationContext<Context>()
      val docBridge = RecordingDocStartBridge()
      val direct = Executor { it.run() }
      val cosmeticController =
        CosmeticInjectionController(
          adBlockRuntime = runtime,
          cosmeticLookup = RuntimeCosmeticLookup(runtime),
          jsBridge = docBridge,
          backgroundExecutor = direct,
          mainExecutor = direct,
          scheduleDelayedScan = null,
        )
      val webView = WebView(context)
      try {
        cosmeticController.onNavigationRequested("tab-ehide", webView, "https://ehide.example.org/post")
        cosmeticController.onPageFinished("tab-ehide", webView, "https://ehide.example.org/post")
        assertTrue(docBridge.registeredScripts.isEmpty())
        assertEquals(0, docBridge.scanCount.get())

        // Normal site still receives selectors + DOM scan
        cosmeticController.onNavigationRequested("tab-normal", webView, "https://normal.example.org/post")
        cosmeticController.onPageFinished("tab-normal", webView, "https://normal.example.org/post")
        assertEquals(1, docBridge.registeredScripts.size)
        assertTrue(docBridge.scanCount.get() >= 1)
      } finally {
        webView.destroy()
      }

      // 6. Reinitializing runtime clears stale page exception cache cleanly
      val backendV2 =
        SimulatedNativeBackend(
          evaluator = { url, _, _, _ ->
            if (url.contains("forced-tracker.example.net")) {
              AdBlockDecision(true, true, "||forced-tracker.example.net^\$important", null, null, null)
            } else {
              AdBlockDecision.NOT_MATCHED
            }
          },
        )
      runtime.initializeWithBackendForTest("||forced-tracker.example.net^\$important", backendV2)
      val afterReinit =
        runtime.checkNetworkRequest(
          url = "https://forced-tracker.example.net/pixel.js",
          sourceUrl = "https://doc-whitelist.example.org/article",
          requestType = "script",
        )
      assertTrue(afterReinit.matched)
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun testD_newCleanRoomScriptletsAoprAopwTrueFalseFuncQuotesAndCompactCssExecuteSafelyInNodeV8() {
    val nodeBin = findNodeBinary()
    assumeTrue("Node.js runtime unavailable in test container", nodeBin != null)

    assertTrue(ScriptletRegistry.isSupported("abort-on-property-read"))
    assertTrue(ScriptletRegistry.isSupported("aopr"))
    assertTrue(ScriptletRegistry.isSupported("abort-on-property-write"))
    assertTrue(ScriptletRegistry.isSupported("aopw"))
    assertFalse(ScriptletRegistry.isSupported("json-edit"))

    val rules =
      """
      example.com##+js('set-constant', 'canRunAds', 'trueFunc')
      example.com##+js("set-constant", "adblockDetected", "falseFunc")
      example.com##+js(set, emptyBanner, '')
      example.com##+js(aopr, probeGuard.readFlag)
      example.com##+js(abort-on-property-write, probeWriteTarget)
      example.com##+js(aopr, __proto__.bad)
      example.com##+js(set, badVal, '1;evil()')
      """.trimIndent()

    val index = ScriptletRuleIndex.parse(rules)
    val invocations = index.matchForUrl("https://www.example.com/article", genericHide = false)
    assertEquals(5, invocations.size)

    val docStart =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = listOf(".initial-ad"),
        expectedOrigin = "https://www.example.com",
        scriptlets = invocations,
      )
    val phase2Apply =
      CosmeticScriptBuilder.buildApplySelectorsScript(
        selectors = listOf(".phase2-ad"),
        expectedOrigin = "https://www.example.com",
      )

    val harnessJs =
      """
      const vm = require('node:vm');
      const assert = require('node:assert/strict');

      const DOC_START = ${Json.encodeToString(docStart)};
      const PHASE2 = ${Json.encodeToString(phase2Apply)};
      const inserted = [];

      const head = { nodeType: 1, children: [], appendChild(c) { c.parentNode = this; this.children.push(c); if (c.tagName === 'STYLE') c.sheet = { cssRules: inserted, insertRule(r) { inserted.push(r); } }; } };
      const html = { nodeType: 1, children: [head], appendChild() {} };
      const fakeDoc = {
        readyState: 'complete',
        documentElement: html,
        head,
        createElement(t) { return { nodeType: 1, tagName: t.toUpperCase(), id: '', setAttribute(k, v) { if (k === 'id') this.id = v; }, appendChild() {} }; },
        createTextNode(t) { return { nodeType: 3, textContent: t }; },
        getElementById(id) { return head.children.find((c) => c.id === id) || null; },
        querySelectorAll(sel) { return sel === '#__obsidian_cosmetic_style' ? head.children.filter((c) => c.id === '__obsidian_cosmetic_style') : []; }
      };

      const sandbox = {
        document: fakeDoc,
        location: { origin: 'https://www.example.com', href: 'https://www.example.com/article' },
        window: null,
        probeWriteTarget: 'safeInitial',
        Symbol,
        Object,
        ReferenceError,
        CSS: { supports: () => true }
      };
      sandbox.window = sandbox;
      const ctx = vm.createContext(sandbox);

      vm.runInContext(DOC_START, ctx);
      vm.runInContext(PHASE2, ctx);

      assert.equal(ctx.canRunAds(), true);
      assert.equal(ctx.adblockDetected(), false);
      assert.equal(ctx.emptyBanner, '');

      // aopr on lazily created nested chain throws ReferenceError on read
      ctx.probeGuard = { readFlag: 123 };
      assert.throws(() => ctx.probeGuard.readFlag, /ReferenceError/);

      // aopw preserves reads and throws ReferenceError on writes
      assert.equal(ctx.probeWriteTarget, 'safeInitial');
      assert.throws(() => { ctx.probeWriteTarget = 'mutated'; }, /ReferenceError/);

      // Phase-2 compact apply inserted selector without duplicate <style> elements
      assert.equal(head.children.filter((c) => c.id === '__obsidian_cosmetic_style').length, 1);
      assert.ok(inserted.some((r) => r.includes('.initial-ad')));
      assert.ok(inserted.some((r) => r.includes('.phase2-ad')));

      console.log('P16_SCRIPTLET_VM_OK');
      """.trimIndent()

    val temp = File.createTempFile("obsidian_p16_scriptlets_", ".cjs")
    try {
      temp.writeText(harnessJs)
      val proc = ProcessBuilder(nodeBin!!, temp.absolutePath).redirectErrorStream(true).start()
      val out = proc.inputStream.bufferedReader().readText()
      assertTrue("Node harness timed out", proc.waitFor(10, TimeUnit.SECONDS))
      assertTrue("Node harness failed:\n$out", proc.exitValue() == 0 && out.contains("P16_SCRIPTLET_VM_OK"))
    } finally {
      temp.delete()
    }
  }

  @Test
  fun testE_noReferrerCrossSiteSecFetchSiteAndLiveHttpWebsiteCompatibility() {
    val hits = CopyOnWriteArrayList<ServerHit>()
    val server =
      startServer(hits) { exchange ->
        when (exchange.requestURI.rawPath) {
          "/api/report" -> {
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.responseHeaders.add("Access-Control-Allow-Origin", "https://publisher.example.org")
            val bytes = """{"ok":true,"uri":"${exchange.requestURI}"}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
          }
          "/first-party/app.js" -> {
            exchange.responseHeaders.add("Content-Type", "application/javascript")
            val bytes = "/*first-party-app*/".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
          }
          "/generic-banner.js" -> {
            exchange.responseHeaders.add("Content-Type", "application/javascript")
            val bytes = "/*generic-banner-allowed-on-genericblock*/".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
          }
          else -> {
            val bytes = "UNEXPECTED_NETWORK_HIT:${exchange.requestURI}".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
          }
        }
      }
    val port = server.address.port

    val rules =
      """
      ||127.0.0.1/blocked-tracker.js${'$'}third-party
      ||127.0.0.1/api/report${'$'}third-party,removeparam=fbclid
      ||127.0.0.1/generic-banner.js
      ||127.0.0.1/site-specific.js${'$'}domain=gblock.example.org
      ||127.0.0.1/forced-important.js${'$'}important
      ||127.0.0.1/surrogate-ima.js${'$'}script,redirect=noopjs
      @@||gblock.example.org^${'$'}genericblock
      """.trimIndent()

    val backend =
      SimulatedNativeBackend(
        evaluator = { url, sourceUrl, _, _ ->
          val isThirdParty =
            sourceUrl.isEmpty() ||
              RequestClassifier.classifyParty(url, sourceUrl) == PartyRelationship.THIRD_PARTY
          when {
            url.contains("/blocked-tracker.js") && isThirdParty ->
              AdBlockDecision(true, false, "||127.0.0.1/blocked-tracker.js\$third-party", null, null, null)
            url.contains("/api/report") && isThirdParty && url.contains("fbclid=") ->
              AdBlockDecision(
                matched = false,
                important = false,
                matchedFilter = "||127.0.0.1/api/report\$third-party,removeparam=fbclid",
                exceptionRule = null,
                redirect = null,
                rewrittenUrl = url.replace("fbclid=dropme&", "").replace("&fbclid=dropme", ""),
              )
            url.contains("/generic-banner.js") ->
              AdBlockDecision(true, false, "||127.0.0.1/generic-banner.js", null, null, null)
            url.contains("/site-specific.js") ->
              AdBlockDecision(true, false, "||127.0.0.1/site-specific.js\$domain=gblock.example.org", null, null, null)
            url.contains("/forced-important.js") ->
              AdBlockDecision(true, true, "||127.0.0.1/forced-important.js\$important", null, null, null)
            url.contains("/surrogate-ima.js") ->
              AdBlockDecision(
                matched = true,
                important = false,
                matchedFilter = "||127.0.0.1/surrogate-ima.js\$script,redirect=noopjs",
                exceptionRule = null,
                redirect = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs=",
                rewrittenUrl = null,
              )
            else -> AdBlockDecision.NOT_MATCHED
          }
        },
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rules, backend)
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())

    try {
      // 1. no-referrer Service Worker request with Sec-Fetch-Site: cross-site blocks $third-party tracker (0 hits)
      val noRefBlocked =
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerRequest(
          adBlockRuntime = runtime,
          request =
            FakeWebResourceRequest(
              "http://127.0.0.1:$port/blocked-tracker.js",
              headers = mapOf("Sec-Fetch-Dest" to "script", "Sec-Fetch-Site" to "cross-site"),
            ),
          transport = transport,
        )
      assertNotNull(noRefBlocked)
      assertArrayEquals(ByteArray(0), noRefBlocked!!.data.readBytes())

      // 2. no-referrer cross-site fetch() applies $third-party,removeparam over real HttpServer
      val noRefRewrite =
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerRequest(
          adBlockRuntime = runtime,
          request =
            FakeWebResourceRequest(
              "http://127.0.0.1:$port/api/report?fbclid=dropme&ev=page_view",
              headers =
                mapOf(
                  "Sec-Fetch-Dest" to "empty",
                  "Sec-Fetch-Mode" to "cors",
                  "Sec-Fetch-Site" to "cross-site",
                ),
            ),
          transport = transport,
        )
      assertNotNull(noRefRewrite)
      val apiBody = String(noRefRewrite!!.data.readBytes(), Charsets.UTF_8)
      assertTrue("Expected fbclid stripped in response body, got: $apiBody", apiBody.contains("ev=page_view") && !apiBody.contains("fbclid="))

      // 3. Same-origin / first-party request with Sec-Fetch-Site: same-origin allows without false $third-party hit
      assertNull(
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerRequest(
          adBlockRuntime = runtime,
          request =
            FakeWebResourceRequest(
              "http://127.0.0.1:$port/blocked-tracker.js",
              headers = mapOf("Sec-Fetch-Dest" to "script", "Sec-Fetch-Site" to "same-origin"),
            ),
          transport = transport,
        ),
      )

      // 4. $genericblock page unblocks generic rule while blocking domain-specific and $important rules
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/generic-banner.js"),
          topLevelPageUrl = "https://gblock.example.org/home",
          transport = transport,
        ),
      )
      assertNotNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/site-specific.js"),
          topLevelPageUrl = "https://gblock.example.org/home",
          transport = transport,
        ),
      )
      assertNotNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/forced-important.js"),
          topLevelPageUrl = "https://gblock.example.org/home",
          transport = transport,
        ),
      )

      // 5. Surrogate injection works with CORS Origin validation & fails closed on unsafe CORS
      val validCorsSurrogate =
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request =
            FakeWebResourceRequest(
              "http://127.0.0.1:$port/surrogate-ima.js",
              headers =
                mapOf(
                  "Sec-Fetch-Dest" to "script",
                  "Sec-Fetch-Mode" to "cors",
                  "Origin" to "https://publisher.example.org",
                ),
            ),
          topLevelPageUrl = "https://publisher.example.org/watch",
          transport = transport,
        )!!
      assertEquals("(function(){})();", String(validCorsSurrogate.data.readBytes(), Charsets.UTF_8))
      assertEquals(
        "https://publisher.example.org",
        validCorsSurrogate.responseHeaders["Access-Control-Allow-Origin"],
      )

      val unsafeCorsFallback =
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request =
            FakeWebResourceRequest(
              "http://127.0.0.1:$port/surrogate-ima.js",
              headers = mapOf("Sec-Fetch-Dest" to "script", "Sec-Fetch-Mode" to "cors", "Origin" to "null"),
            ),
          topLevelPageUrl = "https://publisher.example.org/watch",
          transport = transport,
        )!!
      assertArrayEquals(ByteArray(0), unsafeCorsFallback.data.readBytes())

      // 6. Main-frame navigation request bypasses interception cleanly (preserves native redirects/HTTPS/CSP/downloads)
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/blocked-tracker.js", mainFrame = true),
          topLevelPageUrl = "http://127.0.0.1:$port/blocked-tracker.js",
          transport = transport,
        ),
      )

      // Verify exact network hits: ONLY the rewritten /api/report?ev=page_view touched HttpServer!
      assertEquals(listOf("/api/report?ev=page_view"), hits.map { it.fullUri })
      assertNotEquals("/blocked-tracker.js", hits.firstOrNull()?.path)

      // 7. WebViewController preserves JavaScript popup blocking when BrowserSettings.blockPopups = true
      val context = ApplicationProvider.getApplicationContext<Context>()
      val wvController = WebViewController(adBlockRuntime = runtime)
      val webView =
        wvController.getOrCreateWebView(
          context = context,
          tabId = "tab-p16",
          settings = BrowserSettings(blockPopups = true),
          desktopMode = false,
          callbacks =
            object : WebViewCallbacks {
              override fun onPageStarted(tabId: String, url: String) {}
              override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
              override fun onProgressChanged(tabId: String, progress: Int) {}
              override fun onTitleChanged(tabId: String, title: String) {}
              override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
              override fun onPageError(tabId: String, errorDescription: String) {}
              override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
              override fun onDownloadRequested(systemDownloadId: Long, fileName: String, url: String, mimeType: String, contentLength: Long) {}
              override fun onShowFileChooser(callback: android.webkit.ValueCallback<Array<Uri>>, acceptTypes: Array<String>?, allowMultiple: Boolean): Boolean = false
              override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
            },
        )
      try {
        assertFalse(webView.settings.javaScriptCanOpenWindowsAutomatically)
        val wvClient = Shadows.shadowOf(webView).webViewClient
        assertNull(
          wvClient.shouldInterceptRequest(
            webView,
            FakeWebResourceRequest("http://127.0.0.1:$port/blocked-tracker.js", mainFrame = true),
          ),
        )
      } finally {
        wvController.destroyAll()
      }
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun testF_hostJniParityForFetchXhrNoReferrerDocumentElemhideAndGenericblock() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||api.tracker.example/collect${'$'}xmlhttprequest,third-party
      ||generic-ads.example.com^
      ||specific-ads.example.net/widget.js${'$'}domain=genericblock.example.org
      ||forced-tracker.example.net^${'$'}important
      @@||doc-exempt.example.org^${'$'}document
      @@||elemhide-exempt.example.org^${'$'}elemhide
      @@||genericblock.example.org^${'$'}genericblock
      generic.example.org##.ad-box
      elemhide-exempt.example.org##.ad-box
      """.trimIndent()

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(rules, source = EngineRuleSource.CUSTOM))

      // Modern fetch() CORS blocked by $xmlhttprequest,third-party even under Referrer-Policy: no-referrer
      val fetchBlocked =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://api.tracker.example/collect",
          isForMainFrame = false,
          headers =
            mapOf(
              "Sec-Fetch-Dest" to "empty",
              "Sec-Fetch-Mode" to "cors",
              "Sec-Fetch-Site" to "cross-site",
            ),
          topLevelPageUrl = null,
        )!!
      assertEquals("xmlhttprequest", fetchBlocked.requestType)
      assertTrue(fetchBlocked.decision.matched)

      // $document, $elemhide, and $genericblock against live native adblock-rust engine
      assertFalse(
        runtime
          .checkNetworkRequest(
            "https://forced-tracker.example.net/x.js",
            "https://doc-exempt.example.org/",
            "script",
          )
          .matched,
      )
      assertEquals(
        CosmeticResources.SUPPRESSED,
        runtime.getCosmeticResources("https://elemhide-exempt.example.org/"),
      )
      assertFalse(
        runtime
          .checkNetworkRequest(
            "https://generic-ads.example.com/ad.js",
            "https://genericblock.example.org/",
            "script",
          )
          .matched,
      )
      assertTrue(
        runtime
          .checkNetworkRequest(
            "https://specific-ads.example.net/widget.js",
            "https://genericblock.example.org/",
            "script",
          )
          .matched,
      )
      assertTrue(
        runtime
          .checkNetworkRequest(
            "https://forced-tracker.example.net/x.js",
            "https://genericblock.example.org/",
            "script",
          )
          .matched,
      )
    } finally {
      runtime.shutdown()
    }
  }
}
