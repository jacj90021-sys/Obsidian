package com.example

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ScriptHandler
import com.example.data.BrowserSettings
import com.example.engine.LoadUrlOutcome
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockEngineBackend
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.CspPolicyValidator
import com.example.engine.adblock.CspRuleIndex
import com.example.engine.adblock.CspValidationStatus
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.MainFrameRedirectTracker
import com.example.engine.adblock.RedirectLoopCheckResult
import com.example.engine.adblock.RuntimeCosmeticLookup
import com.example.engine.adblock.HttpUrlConnectionSubresourceTransport
import com.example.engine.adblock.SubresourceTransportRequest
import com.example.engine.adblock.SubresourceTransportResult
import com.example.engine.adblock.WebViewRequestInterceptor
import com.example.engine.security.HttpsOnlyBlockReason
import com.example.engine.security.HttpsOnlyWarningInfo
import com.example.engine.security.HttpsUpgradeManager
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.PageNavigationDecision
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
class P19MainFrameCspAndRedirectTest {

  private class SimulatedBackend(
    private val networkEval: (url: String, sourceUrl: String, requestType: String, method: String) -> AdBlockDecision =
      { _, _, _, _ -> AdBlockDecision.NOT_MATCHED },
    private val cosmeticEval: (url: String) -> CosmeticResources = { CosmeticResources.EMPTY },
  ) : AdBlockEngineBackend {
    @Volatile override var isClosed: Boolean = false

    override fun checkNetworkRequest(
      url: String,
      sourceUrl: String,
      requestType: String,
      method: String,
    ): AdBlockDecision = networkEval(url, sourceUrl, requestType, method)

    override fun getCosmeticResources(url: String): CosmeticResources = cosmeticEval(url)

    override fun getHiddenClassIdSelectors(
      classes: List<String>,
      ids: List<String>,
      exceptions: List<String>,
    ): List<String> = emptyList()

    override fun close() {
      isClosed = true
    }
  }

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

  private class FakeScriptHandler(
    val originRules: Set<String>,
    val script: String,
  ) : ScriptHandler {
    val removeCount = AtomicInteger(0)
    override fun remove() {
      removeCount.incrementAndGet()
    }
  }

  private class RecordingDocStartBridge(
    override val isDocumentStartSupported: Boolean = true,
  ) : DocumentStartJsBridge {
    val registeredHandlers = mutableListOf<FakeScriptHandler>()
    val evaluatedScripts = mutableListOf<String>()

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      return FakeScriptHandler(allowedOriginRules, script).also { registeredHandlers.add(it) }
    }

    override fun evaluateScript(
      webView: WebView,
      script: String,
      onResult: ((String?) -> Unit)?,
    ) {
      evaluatedScripts.add(script)
      onResult?.invoke("null")
    }
  }

  private class RecordingCallbacks : WebViewCallbacks {
    val pageStartedUrls = CopyOnWriteArrayList<String>()
    val blockedNavFilters = CopyOnWriteArrayList<Pair<String, String?>>()
    val upgradedUrls = CopyOnWriteArrayList<String>()
    val httpsOnlyWarnings = CopyOnWriteArrayList<HttpsOnlyWarningInfo>()

    override fun onPageStarted(tabId: String, url: String) {
      pageStartedUrls.add(url)
    }

    override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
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
      callback: android.webkit.ValueCallback<Array<Uri>>,
      acceptTypes: Array<String>?,
      allowMultiple: Boolean,
    ): Boolean = false
    override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    override fun onUrlUpgraded(tabId: String, upgradedUrl: String) {
      upgradedUrls.add(upgradedUrl)
    }
    override fun onHttpsOnlyWarning(info: HttpsOnlyWarningInfo) {
      httpsOnlyWarnings.add(info)
    }
    override fun onNavigationBlocked(tabId: String, blockedUrl: String, sourceUrl: String, matchedFilter: String?) {
      blockedNavFilters.add(blockedUrl to matchedFilter)
    }
  }

  private fun findNodeBinary(): String? {
    val candidates = listOf("node", "/usr/bin/node", "/usr/local/bin/node")
    for (bin in candidates) {
      try {
        val proc = ProcessBuilder(bin, "--version").redirectErrorStream(true).start()
        if (proc.waitFor(3, TimeUnit.SECONDS) && proc.exitValue() == 0) {
          return bin
        }
      } catch (_: Exception) {
      }
    }
    return null
  }

  private fun runNodeHarness(jsCode: String) {
    val nodeBin = findNodeBinary()
    assumeTrue("Node.js runtime unavailable in container", nodeBin != null)
    val tempFile = File.createTempFile("obsidian-p19-", ".cjs")
    try {
      tempFile.writeText(jsCode)
      val proc = ProcessBuilder(nodeBin, tempFile.absolutePath).redirectErrorStream(true).start()
      assertTrue("Node harness timed out", proc.waitFor(10, TimeUnit.SECONDS))
      val output = proc.inputStream.bufferedReader().readText()
      assertEquals("Node harness failed:\n$output", 0, proc.exitValue())
    } finally {
      tempFile.delete()
    }
  }

  @Test
  fun test01_cspRuleParserExceptionsImportantBadfilterAndDomainScoping() {
    val rules =
      """
      ||ad-host.example^${'$'}csp=script-src 'none'; object-src 'none'
      ||multi.example^${'$'}csp=script-src 'self' https://cdn.multi.example
      ||multi.example^${'$'}csp=script-src 'none'
      ||important.example^${'$'}csp=script-src 'none',important
      @@||important.example^${'$'}csp
      ||blanket-allow.example^${'$'}csp=default-src 'self'
      @@||blanket-allow.example^${'$'}csp
      ||specific-allow.example^${'$'}csp=script-src 'none'
      ||specific-allow.example^${'$'}csp=img-src 'self' https:
      @@||specific-allow.example^${'$'}csp=script-src 'none'
      ||scoped.example^${'$'}csp=connect-src 'none',domain=portal.scoped.example|~blocked.portal.scoped.example
      ||badfilter-site.example^${'$'}domain=badfilter-site.example,csp=script-src 'none'
      ||badfilter-site.example^${'$'}csp=script-src   'none',domain=badfilter-site.example,badfilter
      ||thirdparty-csp.example^${'$'}csp=script-src 'none',3p
      ||firstparty-csp.example^${'$'}csp=script-src 'self',1p
      """.trimIndent()

    val index = CspRuleIndex.parse(rules)

    // Basic single multi-directive policy
    val adHostEval = index.evaluate("https://sub.ad-host.example/page")
    assertEquals(listOf("script-src 'none'; object-src 'none'"), adHostEval.activePolicies)

    // Conflicting rules preserved as separate policies so browser intersects cleanly (strictest wins)
    val multiEval = index.evaluate("https://multi.example/home")
    assertEquals(
      listOf("script-src 'self' https://cdn.multi.example", "script-src 'none'"),
      multiEval.activePolicies,
    )

    // $important beats blanket @@...$csp exception
    val importantEval = index.evaluate("https://important.example/p")
    assertEquals(listOf("script-src 'none'"), importantEval.activePolicies)
    assertEquals(0, importantEval.suppressedByExceptionCount)

    // Blanket exception suppresses non-$important $csp rules
    val blanketEval = index.evaluate("https://blanket-allow.example/p")
    assertTrue(blanketEval.activePolicies.isEmpty())
    assertEquals(1, blanketEval.suppressedByExceptionCount)

    // Policy-specific exception cancels ONLY matching normalized policy, preserving others
    val specificEval = index.evaluate("https://specific-allow.example/p")
    assertEquals(listOf("img-src 'self' https:"), specificEval.activePolicies)
    assertEquals(1, specificEval.suppressedByExceptionCount)

    // Domain scoping + ~negated subdomain exclusion
    assertEquals(
      listOf("connect-src 'none'"),
      index.evaluate("https://portal.scoped.example/", sourceUrl = "https://portal.scoped.example/").activePolicies,
    )
    assertTrue(
      index.evaluate("https://blocked.portal.scoped.example/", sourceUrl = "https://blocked.portal.scoped.example/")
        .activePolicies
        .isEmpty()
    )

    // Option-order & whitespace-independent $badfilter cancellation
    assertTrue(index.evaluate("https://badfilter-site.example/").activePolicies.isEmpty())

    // $3p vs $1p party evaluation
    assertTrue(
      index.evaluate("https://thirdparty-csp.example/", sourceUrl = "https://thirdparty-csp.example/")
        .activePolicies
        .isEmpty()
    )
    assertEquals(
      listOf("script-src 'none'"),
      index.evaluate("https://thirdparty-csp.example/", sourceUrl = "https://referrer.other.test/").activePolicies,
    )
    assertEquals(
      listOf("script-src 'self'"),
      index.evaluate("https://firstparty-csp.example/", sourceUrl = "https://firstparty-csp.example/").activePolicies,
    )
  }

  @Test
  fun test02_cspPolicyValidatorStrictSecurityAndHeaderOnlyClassification() {
    // Valid policies
    val valid = CspPolicyValidator.validateForMeta(" SCRIPT-SRC  'self'  https://cdn.Example.com/assets/js/ ; upgrade-insecure-requests ; ")
    assertEquals(CspValidationStatus.VALID_FOR_META, valid.status)
    assertEquals("script-src 'self' https://cdn.example.com/assets/js/; upgrade-insecure-requests", valid.normalizedPolicy)

    // Valid nonce and hash tokens preserved with exact base64 case
    val hashValid = CspPolicyValidator.validateForMeta("script-src 'nonce-AbCdEf123==' 'sha256-XyZ987+/'")
    assertEquals(CspValidationStatus.VALID_FOR_META, hashValid.status)
    assertEquals("script-src 'nonce-AbCdEf123==' 'sha256-XyZ987+/'", hashValid.normalizedPolicy)

    // Header-only directives (even when mixed with valid directives) must NOT be stripped to force a pass
    val frameAncestorsOnly = CspPolicyValidator.validateForMeta("frame-ancestors 'none'")
    assertEquals(CspValidationStatus.UNSUPPORTED_HEADER_ONLY, frameAncestorsOnly.status)
    assertEquals(listOf("frame-ancestors"), frameAncestorsOnly.headerOnlyDirectives)
    assertNull(frameAncestorsOnly.normalizedPolicy)

    val mixedSandbox = CspPolicyValidator.validateForMeta("script-src 'none'; sandbox allow-scripts")
    assertEquals(CspValidationStatus.UNSUPPORTED_HEADER_ONLY, mixedSandbox.status)
    assertEquals(listOf("sandbox"), mixedSandbox.headerOnlyDirectives)
    assertNull(mixedSandbox.normalizedPolicy)

    // Reporting directives rejected cleanly
    assertEquals(
      CspValidationStatus.UNSAFE_OR_DISALLOWED,
      CspPolicyValidator.validateForMeta("script-src 'self'; report-uri https://evil.test/csp").status,
    )
    assertEquals(
      CspValidationStatus.UNSAFE_OR_DISALLOWED,
      CspPolicyValidator.validateForMeta("default-src 'self'; report-to csp-endpoint").status,
    )

    // Untrusted / HTML breakout / control chars / javascript: scheme rejected
    assertEquals(
      CspValidationStatus.UNSAFE_OR_DISALLOWED,
      CspPolicyValidator.validateForMeta("script-src 'none'\"><script>alert(1)</script>").status,
    )
    assertEquals(
      CspValidationStatus.INVALID,
      CspPolicyValidator.validateForMeta("script-src 'none'\r\nX-Injected: 1").status,
    )
    assertEquals(
      CspValidationStatus.INVALID,
      CspPolicyValidator.validateForMeta("script-src javascript:alert(1)").status,
    )
    assertEquals(
      CspValidationStatus.INVALID,
      CspPolicyValidator.validateForMeta("upgrade-insecure-requests invalid-arg").status,
    )
    assertEquals(
      CspValidationStatus.INVALID,
      CspPolicyValidator.validateForMeta("unknown-directive 'none'").status,
    )
  }

  @Test
  fun test03_cspRuntimePrecedenceDocumentVsElemhideAndPerSiteToggle() {
    val rules =
      """
      ||target.example^${'$'}csp=script-src 'none'
      ||doc-exempt.example^${'$'}csp=script-src 'none'
      @@||doc-exempt.example^${'$'}document
      ||elemhide-only.example^${'$'}csp=script-src 'none'
      @@||elemhide-only.example^${'$'}elemhide
      elemhide-only.example##.ad-box
      """.trimIndent()

    val runtime = AdBlockRuntime()
    val backend =
      SimulatedBackend(
        networkEval = { url, _, reqType, _ ->
          if (reqType == "document" && url.contains("doc-exempt.example")) {
            AdBlockDecision(
              matched = false,
              important = false,
              matchedFilter = null,
              exceptionRule = "@@||doc-exempt.example^\$document",
              redirect = null,
              rewrittenUrl = null,
            )
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        },
        cosmeticEval = { url ->
          if (url.contains("elemhide-only.example")) {
            CosmeticResources(listOf(".ad-box"), emptyList(), genericHide = false)
          } else {
            CosmeticResources(listOf(".generic-ad"), emptyList(), genericHide = false)
          }
        },
      )

    runtime.initializeWithBackendForTest(rules, backend)

    // Normal protected site gets both cosmetics & CSP
    val normalRes = runtime.getCosmeticResources("https://target.example/article")
    assertEquals(listOf("script-src 'none'"), normalRes.cspPolicies)
    assertEquals(listOf(".generic-ad"), normalRes.hideSelectors)

    // $document suppresses BOTH cosmetics AND $csp
    val docRes = runtime.getCosmeticResources("https://doc-exempt.example/page")
    assertTrue(docRes.genericHide)
    assertTrue(docRes.hideSelectors.isEmpty())
    assertTrue(docRes.cspPolicies.isEmpty())
    assertTrue(runtime.evaluateCspForUrl("https://doc-exempt.example/page").activePolicies.isEmpty())

    // $elemhide suppresses cosmetics ONLY, while $csp MUST still apply
    val elemRes = runtime.getCosmeticResources("https://elemhide-only.example/page")
    assertTrue(elemRes.genericHide)
    assertTrue(elemRes.hideSelectors.isEmpty())
    assertEquals(listOf("script-src 'none'"), elemRes.cspPolicies)

    // Per-site toggle off suppresses $csp
    runtime.setSitePolicies(mapOf("target.example" to false))
    assertTrue(runtime.getCosmeticResources("https://target.example/article").cspPolicies.isEmpty())
    assertTrue(runtime.evaluateCspForUrl("https://target.example/article").activePolicies.isEmpty())

    // Re-enable restores $csp
    runtime.setSitePolicies(emptyMap())
    assertEquals(
      listOf("script-src 'none'"),
      runtime.evaluateCspForUrl("https://target.example/article").activePolicies,
    )
  }

  @Test
  fun test04_documentStartCspMetaInjectionAndNoObserverLoopInNodeV8() {
    val policies =
      listOf(
        "script-src 'self' https://cdn.news.example",
        "script-src 'none'",
        "frame-ancestors 'none'", // must be filtered out as header-only by sanitizeCspPolicies
      )

    val docStartScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = listOf(".banner-ad"),
        expectedOrigin = "https://news.example",
        cspPolicies = policies,
      )
    val cleanupScript = CosmeticScriptBuilder.buildDisableCleanupScript("https://news.example")
    val wrongOriginScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = emptyList(),
        expectedOrigin = "https://other.example",
        cspPolicies = listOf("default-src 'none'"),
      )

    val harnessJs =
      """
      const assert = require('node:assert/strict');
      const vm = require('node:vm');

      const DOC_START = ${Json.encodeToString(docStartScript)};
      const CLEANUP = ${Json.encodeToString(cleanupScript)};
      const WRONG_ORIGIN = ${Json.encodeToString(wrongOriginScript)};

      let observerInstalls = 0;
      let observerTriggers = 0;
      let activeObserverCb = null;

      function makeElement(tagName) {
        const attrs = {};
        const el = {
          nodeType: 1,
          tagName: tagName.toUpperCase(),
          id: '',
          type: '',
          httpEquiv: '',
          content: '',
          children: [],
          parentNode: null,
          _attrs: attrs,
          setAttribute(k, v) { attrs[k] = String(v); },
          getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
          appendChild(child) {
            child.parentNode = el;
            el.children.push(child);
            if (activeObserverCb) {
              activeObserverCb([{ target: el, addedNodes: [child], removedNodes: [] }]);
            }
            return child;
          },
          removeChild(child) {
            const idx = el.children.indexOf(child);
            if (idx >= 0) el.children.splice(idx, 1);
            child.parentNode = null;
          },
        };
        return el;
      }

      const head = makeElement('head');
      const docEl = makeElement('html');
      docEl.appendChild(head);

      const document = {
        readyState: 'loading',
        documentElement: docEl,
        head: head,
        createElement: (tag) => makeElement(tag),
        createTextNode: (txt) => ({ nodeType: 3, textContent: txt }),
        getElementById: (id) => head.children.find((c) => c.id === id) || null,
        querySelectorAll: (sel) => {
          if (sel.includes('#__obsidian_cosmetic_style') && sel.includes('data-obsidian-csp')) {
            return head.children.filter((c) => c.id === '__obsidian_cosmetic_style' || c.getAttribute('data-obsidian-csp') === '1');
          }
          if (sel === '#__obsidian_cosmetic_style') {
            return head.children.filter((c) => c.id === '__obsidian_cosmetic_style');
          }
          return [];
        },
        addEventListener: () => {},
      };

      const context = {
        document,
        location: { origin: 'https://news.example', href: 'https://news.example/story' },
        CSS: { supports: () => true },
        MutationObserver: class {
          constructor(cb) { activeObserverCb = cb; observerInstalls += 1; }
          observe() {}
          disconnect() { activeObserverCb = null; }
        },
        Symbol,
        Set,
        WeakSet,
        queueMicrotask: (fn) => fn(),
        setTimeout,
        clearTimeout,
      };
      vm.createContext(context);

      // Run doc-start twice (idempotency check) + wrong origin (must not inject)
      vm.runInContext(WRONG_ORIGIN, context);
      assert.equal(head.children.length, 0, 'Wrong-origin CSP script must not inject');

      vm.runInContext(DOC_START, context);
      vm.runInContext(DOC_START, context);

      const metas = head.children.filter((c) => c.tagName === 'META');
      assert.equal(metas.length, 2, 'Conflicting valid policies must be injected as 2 distinct <meta> tags');
      assert.equal(metas[0].httpEquiv, 'Content-Security-Policy');
      assert.equal(metas[0].content, "script-src 'self' https://cdn.news.example");
      assert.equal(metas[0].getAttribute('data-obsidian-csp'), '1');
      assert.equal(metas[1].content, "script-src 'none'");
      assert.equal(metas[1].getAttribute('data-obsidian-csp'), '1');
      assert.equal(observerInstalls, 1, 'Observer installed once');

      // Run cleanup script
      vm.runInContext(CLEANUP, context);
      assert.equal(head.children.filter((c) => c.tagName === 'META').length, 0, 'Cleanup must remove managed CSP meta tags');
      assert.equal(head.children.filter((c) => c.id === '__obsidian_cosmetic_style').length, 0);
      """.trimIndent()

    runNodeHarness(harnessJs)
  }

  @Test
  fun test05_robolectricDocStartCspGatingSupportedVsFallbackAndOriginSwitch() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val rules =
      """
      ||csp-only.example^${'$'}csp=script-src 'none'
      ||doc-exempt.example^${'$'}csp=script-src 'none'
      @@||doc-exempt.example^${'$'}document
      """.trimIndent()

    val runtime = AdBlockRuntime()
    val backend =
      SimulatedBackend(
        networkEval = { url, _, reqType, _ ->
          if (reqType == "document" && url.contains("doc-exempt.example")) {
            AdBlockDecision(false, false, null, "@@||doc-exempt.example^\$document", null, null)
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        },
        cosmeticEval = { CosmeticResources.EMPTY },
      )
    runtime.initializeWithBackendForTest(rules, backend)

    val immediate = Executor { it.run() }

    // Case A: DOCUMENT_START_SCRIPT supported -> registers doc-start script carrying CSP policy
    val supportedBridge = RecordingDocStartBridge(isDocumentStartSupported = true)
    val controllerSupported =
      CosmeticInjectionController(
        adBlockRuntime = runtime,
        cosmeticLookup = RuntimeCosmeticLookup(runtime),
        jsBridge = supportedBridge,
        backgroundExecutor = immediate,
        mainExecutor = immediate,
        scheduleDelayedScan = null,
      )
    assertFalse(controllerSupported.isUsingDocumentStartFallback)

    val webView = WebView(context)
    try {
      controllerSupported.onNavigationRequested("tab-1", webView, "https://csp-only.example/home")
      assertEquals(1, supportedBridge.registeredHandlers.size)
      assertTrue(controllerSupported.hasActiveScriptHandlerForTest("tab-1"))
      val registeredScript = supportedBridge.registeredHandlers[0].script
      assertTrue(registeredScript.contains("Content-Security-Policy"))
      assertTrue(registeredScript.contains("script-src 'none'"))

      // Navigate away to $document exempt origin -> removes previous handler and registers nothing
      controllerSupported.onNavigationRequested("tab-1", webView, "https://doc-exempt.example/")
      assertEquals(1, supportedBridge.registeredHandlers[0].removeCount.get())
      assertEquals(1, supportedBridge.registeredHandlers.size)
      assertFalse(controllerSupported.hasActiveScriptHandlerForTest("tab-1"))
    } finally {
      webView.destroy()
    }

    // Case B: DOCUMENT_START_SCRIPT unsupported -> MUST NOT inject CSP <meta> via post-load evaluateJavascript
    val fallbackBridge = RecordingDocStartBridge(isDocumentStartSupported = false)
    val controllerFallback =
      CosmeticInjectionController(
        adBlockRuntime = runtime,
        cosmeticLookup = RuntimeCosmeticLookup(runtime),
        jsBridge = fallbackBridge,
        backgroundExecutor = immediate,
        mainExecutor = immediate,
        scheduleDelayedScan = null,
      )
    assertTrue(controllerFallback.isUsingDocumentStartFallback)

    val webViewFallback = WebView(context)
    try {
      controllerFallback.onNavigationRequested("tab-2", webViewFallback, "https://csp-only.example/home")
      controllerFallback.onPageStarted("tab-2", webViewFallback, "https://csp-only.example/home")
      controllerFallback.onPageFinished("tab-2", webViewFallback, "https://csp-only.example/home")

      assertTrue(fallbackBridge.registeredHandlers.isEmpty())
      for (script in fallbackBridge.evaluatedScripts) {
        assertFalse(
          "Fallback evaluateJavascript must NOT inject post-load CSP <meta> tags",
          script.contains("INITIAL_CSP_POLICIES = [\"script-src"),
        )
      }
    } finally {
      webViewFallback.destroy()
    }
  }

  @Test
  fun test06_http301_302_303_307_308_mainFrameRedirectAndPostPreservation() {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val receivedMethodsOnTarget = CopyOnWriteArrayList<String>()
    val receivedBodiesOnTarget = CopyOnWriteArrayList<String>()
    try {
      server.createContext("/r301") { ex ->
        ex.responseHeaders.add("Location", "/final-get")
        ex.sendResponseHeaders(301, -1)
        ex.close()
      }
      server.createContext("/r302") { ex ->
        ex.responseHeaders.add("Location", "/final-get")
        ex.sendResponseHeaders(302, -1)
        ex.close()
      }
      server.createContext("/r303") { ex ->
        ex.responseHeaders.add("Location", "/final-get")
        ex.sendResponseHeaders(303, -1)
        ex.close()
      }
      server.createContext("/r307") { ex ->
        ex.responseHeaders.add("Location", "/post-target")
        ex.sendResponseHeaders(307, -1)
        ex.close()
      }
      server.createContext("/r308") { ex ->
        ex.responseHeaders.add("Location", "/post-target")
        ex.sendResponseHeaders(308, -1)
        ex.close()
      }
      server.createContext("/final-get") { ex ->
        val body = "OK GET".toByteArray()
        ex.sendResponseHeaders(200, body.size.toLong())
        ex.responseBody.use { it.write(body) }
      }
      server.createContext("/post-target") { ex ->
        receivedMethodsOnTarget.add(ex.requestMethod)
        receivedBodiesOnTarget.add(ex.requestBody.bufferedReader().readText())
        val resp = "POST_OK".toByteArray()
        ex.sendResponseHeaders(200, resp.size.toLong())
        ex.responseBody.use { it.write(resp) }
      }
      server.start()

      val baseUrl = "http://127.0.0.1:${server.address.port}"

      // Verify HttpURLConnection behavior for local server 307/308 baseline (sanity check server responses)
      for ((codePath, expectedStatus) in listOf("/r301" to 301, "/r302" to 302, "/r303" to 303, "/r307" to 307, "/r308" to 308)) {
        val conn = URL("$baseUrl$codePath").openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        assertEquals(expectedStatus, conn.responseCode)
        conn.disconnect()
      }

      // Now verify WebViewController navigation + redirect handling in Robolectric
      val context = ApplicationProvider.getApplicationContext<Context>()
      val rules =
        """
        ||blocked-redirect-ad.example^
        ||clean.example^${'$'}removeparam=utm_source
        """.trimIndent()
      val runtime = AdBlockRuntime()
      val backend =
        SimulatedBackend(
          networkEval = { url, _, _, _ ->
            when {
              url.contains("blocked-redirect-ad.example") ->
                AdBlockDecision(true, false, "||blocked-redirect-ad.example^", null, null, null)
              url.contains("utm_source=") ->
                AdBlockDecision(false, false, "||clean.example^\$removeparam=utm_source", null, null, url.substringBefore("?"))
              else -> AdBlockDecision.NOT_MATCHED
            }
          }
        )
      runtime.initializeWithBackendForTest(rules, backend)

      val controller = WebViewController(adBlockRuntime = runtime)
      val callbacks = RecordingCallbacks()
      val webView =
        controller.getOrCreateWebView(
          context = context,
          tabId = "tab-redirects",
          settings = BrowserSettings(httpsUpgradeMode = HttpsUpgradeMode.STANDARD),
          desktopMode = false,
          callbacks = callbacks,
        )
      val client = Shadows.shadowOf(webView).webViewClient

      // 1) Initial HTTPS page load
      assertEquals(LoadUrlOutcome.Allowed("https://site.example/form"), controller.evaluateAndLoadUrl("tab-redirects", "https://site.example/form"))

      // 2) 307/308 HTTPS POST redirect must return false (delegating cleanly to WebView without loadUrl GET replay!)
      val post307Req =
        FakeWebResourceRequest(
          rawUrl = "https://site.example/submit-307?utm_source=keep_on_post",
          mainFrame = true,
          redirect = true,
          httpMethod = "POST",
        )
      assertFalse(
        "307 POST redirect must preserve native WebView POST handling and NOT intercept via loadUrl()",
        client.shouldOverrideUrlLoading(webView, post307Req),
      )

      // CRITICAL P15/P16/P17 invariant preserved: shouldInterceptRequest(isForMainFrame=true) ALWAYS null
      assertNull(client.shouldInterceptRequest(webView, post307Req))

      // onPageStarted preserves last main-frame context cleanly
      client.onPageStarted(webView, "https://site.example/submit-307?utm_source=keep_on_post", null)
      assertEquals("https://site.example/submit-307?utm_source=keep_on_post", controller.getTopLevelPageUrlForTest("tab-redirects"))

      // 3) 302 cross-origin redirect to allowed origin updates topLevelPageUrls cleanly
      val get302CrossOrigin =
        FakeWebResourceRequest(
          rawUrl = "https://dest.other.example/welcome",
          mainFrame = true,
          redirect = true,
          httpMethod = "GET",
          headers = mapOf("Referer" to "https://site.example/"),
        )
      val crossOriginHandled = client.shouldOverrideUrlLoading(webView, get302CrossOrigin)
      // On first visit in STANDARD mode HTTP would upgrade, HTTPS continues normal:
      assertFalse(crossOriginHandled)
      assertEquals("https://dest.other.example/welcome", controller.getTopLevelPageUrlForTest("tab-redirects"))

      // 4) Redirect to ad-blocked domain OR unsafe javascript: scheme MUST be blocked
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("https://blocked-redirect-ad.example/pop", mainFrame = true, redirect = true),
        )
      )
      assertTrue(
        client.shouldOverrideUrlLoading(
          webView,
          FakeWebResourceRequest("javascript:alert(1)", mainFrame = true, redirect = true),
        )
      )
      assertEquals(2, callbacks.blockedNavFilters.size)

      controller.destroyTab("tab-redirects")
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun test07_httpsUpgradePostDowngradeBlockingAndRedirectLoopGuard() {
    val upgradeManager = HttpsUpgradeManager(clockMs = { 1_000_000L })

    // Explicit non-redirect HTTP POST continues normal (existing contract)
    assertEquals(
      PageNavigationDecision.ContinueNormal,
      upgradeManager.evaluatePageNavigation(
        tabId = "t1",
        url = "http://form.example/submit",
        isForMainFrame = true,
        isRedirect = false,
        method = "POST",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
      ),
    )

    // HTTPS -> HTTPS 307/308 POST redirect continues normal without downgrade warning or rewrite
    assertEquals(
      PageNavigationDecision.ContinueNormal,
      upgradeManager.evaluatePageNavigation(
        tabId = "t1",
        url = "https://secure.example/v2/submit",
        isForMainFrame = true,
        isRedirect = true,
        method = "POST",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
        sourceUrl = "https://secure.example/v1/submit",
      ),
    )

    // HTTPS -> HTTP 307/308 POST downgrade redirect in HTTPS_ONLY mode MUST block and warn!
    val downgrade =
      upgradeManager.evaluatePageNavigation(
        tabId = "t1",
        url = "http://secure.example/plaintext-submit",
        isForMainFrame = true,
        isRedirect = true,
        method = "POST",
        mode = HttpsUpgradeMode.HTTPS_ONLY,
        sourceUrl = "https://secure.example/v1/submit",
      )
    assertTrue(downgrade is PageNavigationDecision.BlockAndWarnHttpsOnly)
    assertEquals(
      HttpsOnlyBlockReason.DOWNGRADE_REDIRECT,
      (downgrade as PageNavigationDecision.BlockAndWarnHttpsOnly).warning.reason,
    )

    // MainFrameRedirectTracker loop vs legitimate OAuth bounce verification
    val tracker = MainFrameRedirectTracker()
    // Legitimate single OAuth bounce: app -> idp -> app -> dashboard (app visited twice) MUST pass
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://app.example/login", isRedirect = false))
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://auth.example/oauth", isRedirect = true))
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://app.example/callback", isRedirect = true))
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://app.example/login", isRedirect = true))

    // Tight cycle (>= 3 identical hops) blocks immediately
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://loop.example/a", isRedirect = true))
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://loop.example/b", isRedirect = true))
    assertEquals(RedirectLoopCheckResult.Allow, tracker.evaluateMainFrameHop("t2", "https://loop.example/a", isRedirect = true))
    val cycleBlock = tracker.evaluateMainFrameHop("t2", "https://loop.example/a", isRedirect = true)
    assertTrue(cycleBlock is RedirectLoopCheckResult.BlockLoop)

    // Verify WebViewController fires onNavigationBlocked on tight redirect cycle
    val context = ApplicationProvider.getApplicationContext<Context>()
    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest("||unused.example^", SimulatedBackend())
    val controller = WebViewController(adBlockRuntime = runtime)
    val callbacks = RecordingCallbacks()
    val webView =
      controller.getOrCreateWebView(
        context = context,
        tabId = "tab-loop",
        settings = BrowserSettings(httpsUpgradeMode = HttpsUpgradeMode.HTTPS_ONLY),
        desktopMode = false,
        callbacks = callbacks,
      )
    val client = Shadows.shadowOf(webView).webViewClient
    assertFalse(client.shouldOverrideUrlLoading(webView, FakeWebResourceRequest("https://a.example/1", mainFrame = true, redirect = true)))
    assertFalse(client.shouldOverrideUrlLoading(webView, FakeWebResourceRequest("https://a.example/1", mainFrame = true, redirect = true)))
    assertTrue(client.shouldOverrideUrlLoading(webView, FakeWebResourceRequest("https://a.example/1", mainFrame = true, redirect = true)))
    assertTrue(callbacks.blockedNavFilters.any { it.second?.startsWith("redirect-cycle:") == true })
    controller.destroyTab("tab-loop")
  }

  @Test
  fun test08_subresource307_308_stickyAuthStrippingSecFetchSiteAndCycleDetection() {
    val authHeaderServerA = CopyOnWriteArrayList<String?>()
    val authHeaderServerB = CopyOnWriteArrayList<String?>()
    val observedHopMethods = CopyOnWriteArrayList<String>()

    val serverA = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val serverB = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    try {
      serverA.createContext("/start-bounce") { ex ->
        authHeaderServerA.add(ex.requestHeaders.getFirst("Authorization"))
        observedHopMethods.add("A1:${ex.requestMethod}")
        ex.responseHeaders.add("Location", "http://127.0.0.1:${serverB.address.port}/hop")
        ex.sendResponseHeaders(307, -1)
        ex.close()
      }
      serverA.createContext("/returned") { ex ->
        authHeaderServerA.add(ex.requestHeaders.getFirst("Authorization"))
        observedHopMethods.add("A2:${ex.requestMethod}")
        val bytes = "FINAL".toByteArray()
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
      }
      serverA.createContext("/cycle-1") { ex ->
        ex.responseHeaders.add("Location", "/cycle-2")
        ex.sendResponseHeaders(308, -1)
        ex.close()
      }
      serverA.createContext("/cycle-2") { ex ->
        ex.responseHeaders.add("Location", "/cycle-1")
        ex.sendResponseHeaders(307, -1)
        ex.close()
      }
      serverB.createContext("/hop") { ex ->
        authHeaderServerB.add(ex.requestHeaders.getFirst("Authorization"))
        observedHopMethods.add("B:${ex.requestMethod}")
        ex.responseHeaders.add("Location", "http://127.0.0.1:${serverA.address.port}/returned")
        ex.sendResponseHeaders(308, -1)
        ex.close()
      }
      serverA.start()
      serverB.start()

      val transport = HttpUrlConnectionSubresourceTransport()
      val seenSecFetchSites = CopyOnWriteArrayList<String?>()

      // 1) A -> B -> A sticky Authorization stripping + Sec-Fetch-Site propagation
      val bounceResult =
        transport.execute(
          SubresourceTransportRequest(
            rewrittenUrl = "http://127.0.0.1:${serverA.address.port}/start-bounce",
            method = "GET",
            headers = mapOf("Authorization" to "Bearer secret-token"),
            sourceUrl = "http://127.0.0.1:${serverA.address.port}/",
            evaluateRedirectHop = { _, hopHeaders ->
              seenSecFetchSites.add(hopHeaders["Sec-Fetch-Site"])
              WebViewRequestInterceptor.RequestInterceptionDecision.Allow(null)
            },
          )
        )
      assertTrue(bounceResult is SubresourceTransportResult.Success)
      bounceResult as SubresourceTransportResult.Success
      assertEquals(2, bounceResult.redirectCount)
      assertEquals("FINAL", bounceResult.response.data.bufferedReader().readText())

      // First hop on server A had auth; server B stripped it; return to server A did NOT re-attach it!
      assertEquals(listOf("Bearer secret-token", null), authHeaderServerA.toList())
      assertEquals(listOf<String?>(null), authHeaderServerB.toList())
      assertEquals(listOf("A1:GET", "B:GET", "A2:GET"), observedHopMethods.toList())
      assertEquals(listOf("same-site", "same-site"), seenSecFetchSites.toList())

      // 2) Exact cycle detected immediately -> 508 Loop Detected (only 2 hops executed instead of 5+)
      val cycleResult =
        transport.execute(
          SubresourceTransportRequest(
            rewrittenUrl = "http://127.0.0.1:${serverA.address.port}/cycle-1",
            method = "GET",
          )
        )
      assertTrue(cycleResult is SubresourceTransportResult.NetworkFailure)
      cycleResult as SubresourceTransportResult.NetworkFailure
      assertEquals(508, cycleResult.failClosedResponse.statusCode)
      assertTrue(cycleResult.reason.contains("cycle", ignoreCase = true))
    } finally {
      serverA.stop(0)
      serverB.stop(0)
    }
  }

  @Test
  fun test09_realWorldCspAndRedirectCompatibilityAuditAndBenchmark() {
    val realWorldCorpus =
      listOf(
        // Valid meta-enforceable CSP rules
        "||ad-publisher.example^${'$'}csp=script-src 'self' https://trusted.cdn.example" to CspValidationStatus.VALID_FOR_META,
        "||inline-block.example^${'$'}csp=script-src 'none'; object-src 'none'" to CspValidationStatus.VALID_FOR_META,
        "||upgrade-site.example^${'$'}csp=upgrade-insecure-requests" to CspValidationStatus.VALID_FOR_META,
        // Unsupported HTTP-header-only directives (must be classified honestly, NOT stripped)
        "||framing.example^${'$'}csp=frame-ancestors 'none'" to CspValidationStatus.UNSUPPORTED_HEADER_ONLY,
        "||sandboxed.example^${'$'}csp=sandbox allow-same-origin allow-scripts" to CspValidationStatus.UNSUPPORTED_HEADER_ONLY,
        "||mixed-header.example^${'$'}csp=script-src 'none'; frame-ancestors 'self'" to CspValidationStatus.UNSUPPORTED_HEADER_ONLY,
        // Disallowed/unsafe telemetry or breakout payloads
        "||report.example^${'$'}csp=default-src 'self'; report-uri https://collector.example/report" to CspValidationStatus.UNSAFE_OR_DISALLOWED,
        "||xss.example^${'$'}csp=script-src 'none'\"><svg onload=alert(1)>" to CspValidationStatus.UNSAFE_OR_DISALLOWED,
      )

    for ((rule, expectedStatus) in realWorldCorpus) {
      val policy = rule.substringAfter("csp=")
      assertEquals("Unexpected status for rule: $rule", expectedStatus, CspPolicyValidator.validateForMeta(policy).status)
    }

    val index = CspRuleIndex.parse(realWorldCorpus.joinToString("\n") { it.first })
    assertEquals(3, index.ruleCount)
    assertEquals(2, index.rejectedInvalidRuleCount)
    assertEquals(1, index.evaluate("https://mixed-header.example/").unsupportedHeaderOnlyRules.size)
    assertTrue(index.evaluate("https://mixed-header.example/").activePolicies.isEmpty())

    // Benchmark 1,000 CSP rules parse + 2,000 lookups
    val largeList =
      buildString {
        for (i in 0 until 500) {
          append("||site$i.example^${'$'}csp=script-src 'self' https://cdn$i.example\n")
          append("||exempt$i.example^${'$'}csp=script-src 'none'\n")
        }
      }
    val t0 = System.nanoTime()
    val bench = CspRuleIndex.parse(largeList)
    var hits = 0
    for (i in 0 until 1000) {
      val idx = i % 500
      hits += bench.evaluate("https://site$idx.example/path").activePolicies.size
      hits += bench.evaluate("https://exempt$idx.example/path").activePolicies.size
    }
    val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
    assertEquals(2000, hits)
    assertTrue("Expected fast bounded CSP parse+eval (< 1000ms), took ${elapsedMs}ms", elapsedMs < 1000.0)
  }

  @Test
  fun test10_popupRedirectCrossOriginCookiePolicyAndHostJniParity() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val rules =
      """
      ||popup-ad.example^${'$'}popup
      ||csp-popup-dest.example^${'$'}csp=script-src 'none'
      ||doc-exempt-dest.example^${'$'}csp=script-src 'none'
      @@||doc-exempt-dest.example^${'$'}document
      """.trimIndent()

    val runtime = AdBlockRuntime()
    val backend =
      SimulatedBackend(
        networkEval = { url, _, reqType, _ ->
          if (reqType == "document" && url.contains("doc-exempt-dest.example")) {
            AdBlockDecision(false, false, null, "@@||doc-exempt-dest.example^\$document", null, null)
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        },
      )
    runtime.initializeWithBackendForTest(rules, backend)

    val cookieCalls = CopyOnWriteArrayList<Pair<String?, Boolean>>()
    val controller = WebViewController(adBlockRuntime = runtime)
    controller.thirdPartyCookieApplier = { view, allow ->
      cookieCalls.add((view.tag as? String ?: controller.getTopLevelPageUrlForTest("tab-p19")) to allow)
    }
    controller.setThirdPartyCookiePolicies(mapOf("cookie-allowed.example" to true))

    val callbacks = RecordingCallbacks()
    val webView =
      controller.getOrCreateWebView(
        context = context,
        tabId = "tab-p19",
        settings = BrowserSettings(httpsUpgradeMode = HttpsUpgradeMode.STANDARD),
        desktopMode = false,
        callbacks = callbacks,
      )
    val client = Shadows.shadowOf(webView).webViewClient

    // Allowed host enables 3P cookies, then cross-origin redirect disables 3P cookies for new host
    assertEquals(
      LoadUrlOutcome.Allowed("https://cookie-allowed.example/start"),
      controller.evaluateAndLoadUrl("tab-p19", "https://cookie-allowed.example/start"),
    )
    assertFalse(
      client.shouldOverrideUrlLoading(
        webView,
        FakeWebResourceRequest("https://csp-popup-dest.example/landing", mainFrame = true, redirect = true),
      )
    )
    assertEquals("https://csp-popup-dest.example/landing", controller.getTopLevelPageUrlForTest("tab-p19"))
    assertTrue("First origin should permit 3P cookies", cookieCalls.any { it.second })
    assertFalse("Cross-origin redirect to non-exempt origin must disable 3P cookies", cookieCalls.last().second)

    // Pre-approved popup target loads cleanly and $document exemption suppresses $csp
    controller.markPopupTargetApproved("tab-p19", "https://doc-exempt-dest.example/home")
    assertEquals(
      LoadUrlOutcome.Allowed("https://doc-exempt-dest.example/home"),
      controller.evaluateAndLoadUrl("tab-p19", "https://doc-exempt-dest.example/home"),
    )
    assertTrue(runtime.evaluateCspForUrl("https://doc-exempt-dest.example/home").activePolicies.isEmpty())
    assertEquals(
      listOf("script-src 'none'"),
      runtime.evaluateCspForUrl("https://csp-popup-dest.example/landing").activePolicies,
    )

    // Blocked popup target is stopped by PopupRuleIndex / tryEvaluateMainFrameNavigation
    val popupCheck =
      com.example.engine.adblock.NavigationFilter.evaluateNavigation(
        adBlockRuntime = runtime,
        targetUrl = "https://popup-ad.example/offer",
        sourceUrl = "https://csp-popup-dest.example/landing",
        isPopup = true,
      )
    assertTrue(popupCheck is com.example.engine.adblock.MainFrameNavigationDecision.Block)

    controller.destroyTab("tab-p19")
    runtime.shutdown()
  }

  @Test
  fun test11_hostJniParityCspAndDocumentSuppression() {
    assumeTrue("Native host libobsidian_adblock.so unavailable in container", AdBlockBridge.isLibraryLoaded)
    val rules =
      """
      ||popup-ad.example^${'$'}popup
      ||csp-popup-dest.example^${'$'}csp=script-src 'none'
      ||doc-exempt-dest.example^${'$'}csp=script-src 'none'
      @@||doc-exempt-dest.example^${'$'}document
      """.trimIndent()
    val nativeRuntime = AdBlockRuntime()
    assertTrue(nativeRuntime.tryInitialize(rules))
    try {
      assertEquals(
        listOf("script-src 'none'"),
        nativeRuntime.evaluateCspForUrl("https://csp-popup-dest.example/landing").activePolicies,
      )
      assertTrue(nativeRuntime.evaluateCspForUrl("https://doc-exempt-dest.example/home").activePolicies.isEmpty())
    } finally {
      nativeRuntime.shutdown()
    }
  }
}
