package com.example

import android.content.Context
import android.webkit.ValueCallback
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
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.ProceduralCosmeticRuleIndex
import com.example.engine.adblock.RuntimeCosmeticLookup
import com.example.engine.adblock.ScriptletRegistry
import com.example.engine.adblock.ScriptletRuleIndex
import java.io.File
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
class P18AdvancedCosmeticScriptletTest {

  private enum class CompatibilityTier {
    FULLY_SUPPORTED,
    PARTIALLY_SUPPORTED,
    UNSUPPORTED,
    INTENTIONALLY_EXCLUDED,
  }

  private class SimulatedBackend(
    private val networkEval: (url: String, sourceUrl: String, requestType: String) -> AdBlockDecision =
      { _, _, _ -> AdBlockDecision.NOT_MATCHED },
    private val cosmeticEval: (url: String) -> CosmeticResources = { CosmeticResources.EMPTY },
  ) : AdBlockEngineBackend {
    override var isClosed: Boolean = false
      private set

    override fun checkNetworkRequest(
      url: String,
      sourceUrl: String,
      requestType: String,
      method: String,
    ): AdBlockDecision = networkEval(url, sourceUrl, requestType)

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

  private val noOpCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onProgressChanged(tabId: String, progress: Int) {}
      override fun onTitleChanged(tabId: String, title: String) {}
      override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onPageError(tabId: String, errorDescription: String) {}
      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
      override fun onDownloadRequested(systemDownloadId: Long, fileName: String, url: String, mimeType: String, contentLength: Long) {}
      override fun onShowFileChooser(callback: ValueCallback<Array<android.net.Uri>>, acceptTypes: Array<String>?, allowMultiple: Boolean): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  private fun findNodeBinary(): String? {
    val candidates = listOf("/usr/local/bin/node", "/usr/bin/node", "node")
    for (candidate in candidates) {
      try {
        val proc = ProcessBuilder(candidate, "--version").start()
        if (proc.waitFor(2, TimeUnit.SECONDS) && proc.exitValue() == 0) {
          return candidate
        }
      } catch (_: Exception) {
        // try next
      }
    }
    return null
  }

  private fun ensureHostNativeLoaded(): Boolean {
    if (AdBlockBridge.isLibraryLoaded) return true
    val candidates =
      listOf(
        File("native/obsidian-adblock/target/release/libobsidian_adblock.so"),
        File("../native/obsidian-adblock/target/release/libobsidian_adblock.so"),
      )
    val found = candidates.firstOrNull { it.isFile } ?: return false
    AdBlockBridge.loadFromPathForTest(found.absolutePath)
    return AdBlockBridge.isLibraryLoaded
  }

  @Test
  fun testA_proceduralCosmeticParsingDomainScopingExceptionsAndMalformedRejection() {
    val rules =
      """
      ! Valid generic + domain-scoped procedural rules
      #?#div.generic-card:has-text(Sponsored)
      ~clean.example.org#?#div.promo-strip:has-text(/Promoted|Partner/i)
      news.example.com,~sub.news.example.com#?#span.badge:-abp-contains(Ad):upward(2)
      news.example.com#?#div.row:has(> span.label:has-text(Sponsored)):upward(.feed-card)
      news.example.com#?#div.post:has-text(Ad):not(:has-text(Editorial))
      feed.example.net#?#article.a:has-text(Ad), section.b:has-text(Promo)

      ! Procedural & cosmetic exceptions
      clean-proc.example.com#@?#span.badge:-abp-contains(Ad):upward(2)
      news.example.com#@?#div.post:has-text(Ad):not(:has-text(Editorial))
      suppressall.example.com#@?#
      allowgeneric.example.com#@#div.generic-card:has-text(Sponsored)

      ! Unsupported & malformed/unsafe rules that MUST be rejected cleanly
      bad.example.com#?#div:matches-css(color: rgb(255, 0, 0))
      bad.example.com#?#div:xpath(//span[contains(text(),'Ad')])
      bad.example.com#?#div.ad:style(opacity: 0.1)
      bad.example.com#?#div.ad:remove()
      bad.example.com#?#div:min-text-length(200)
      bad.example.com#?#*:has-text(Ad)
      bad.example.com#?#body:has-text(Ad)
      bad.example.com#?#html:has-text(Ad)
      bad.example.com#?#div.ad:upward(0)
      bad.example.com#?#div.ad:upward(99)
      bad.example.com#?#div.ad:has-text(/(a+)+/)
      bad.example.com#?#div.ad{display:block}</style><script>alert(1)</script>
      bad.example.com#?#div.ad:has-text(unclosed
      """.trimIndent()

    val index = ProceduralCosmeticRuleIndex.parse(rules)
    assertFalse(index.isEmpty)

    // 1. Domain rules + generic rules apply on news.example.com
    val onNews = index.matchForUrl("https://www.news.example.com/feed", genericHide = false)
    val newsKeys = onNews.map { it.key }.toSet()
    assertTrue(newsKeys.contains("div.generic-card:has-text(Sponsored)"))
    assertTrue(newsKeys.contains("div.promo-strip:has-text(/Promoted|Partner/i)"))
    assertTrue(newsKeys.contains("span.badge:-abp-contains(Ad):upward(2)"))
    assertTrue(newsKeys.contains("div.row:has(> span.label:has-text(Sponsored)):upward(.feed-card)"))
    // Excepted explicitly via news.example.com#@?#div.post:has-text(Ad):not(:has-text(Editorial))
    assertFalse(newsKeys.contains("div.post:has-text(Ad):not(:has-text(Editorial))"))

    // 2. Excluded subdomain (~sub.news.example.com) must NOT receive parent rule
    val onSubNews = index.matchForUrl("https://sub.news.example.com/feed", genericHide = false)
    assertFalse(onSubNews.any { it.key == "span.badge:-abp-contains(Ad):upward(2)" })

    // 3. ~clean.example.org rule excludes clean.example.org
    val onClean = index.matchForUrl("https://clean.example.org/home", genericHide = false)
    assertFalse(onClean.any { it.key.contains("promo-strip") })
    assertTrue(onClean.any { it.key == "div.generic-card:has-text(Sponsored)" })

    // 4. genericHide = true suppresses generic rules (and exclusion-only generic rules) while keeping domain-specific rules
    val onNewsGenericHide = index.matchForUrl("https://news.example.com/feed", genericHide = true)
    assertFalse(onNewsGenericHide.any { it.key == "div.generic-card:has-text(Sponsored)" })
    assertFalse(onNewsGenericHide.any { it.key.contains("promo-strip") })
    assertTrue(onNewsGenericHide.any { it.key == "span.badge:-abp-contains(Ad):upward(2)" })

    // 5. Wildcard empty #@?# suppresses all rules for suppressall.example.com
    val onSuppressAll = index.matchForUrl("https://suppressall.example.com/", genericHide = false)
    assertTrue(onSuppressAll.isEmpty())

    // 6. Standard #@# exception with procedural expression removes generic procedural match
    val onAllowGeneric = index.matchForUrl("https://allowgeneric.example.com/", genericHide = false)
    assertFalse(onAllowGeneric.any { it.key == "div.generic-card:has-text(Sponsored)" })

    // 7. Comma-separated branches expand cleanly
    val onFeed = index.matchForUrl("https://feed.example.net/", genericHide = false)
    assertTrue(onFeed.any { it.key == "article.a:has-text(Ad)" })
    assertTrue(onFeed.any { it.key == "section.b:has-text(Promo)" })

    // 8. Every invalid/unsupported/unsafe rule on bad.example.com was rejected
    val onBad = index.matchForUrl("https://bad.example.com/", genericHide = true)
    assertTrue("Expected zero malformed/unsupported rules, got: ${onBad.map { it.key }}", onBad.isEmpty())

    // Verify nested AST depth bound (> MAX_NESTING_DEPTH = 3 rejected)
    val tooDeep =
      ProceduralCosmeticRuleIndex.compileSingleSelectorForTest(
        "div.a:has(div.b:has(div.c:has(div.d:has(span:has-text(Ad)))))"
      )
    assertNull(tooDeep)
  }

  @Test
  fun testB_proceduralSelectorExecutionBoundsMutationThrottleAndCleanupInNodeV8() {
    val nodeBin = findNodeBinary()
    assumeTrue("Node.js runtime unavailable in test container", nodeBin != null)

    val rules =
      """
      news.example.com#?#div.card:has-text(Sponsored)
      news.example.com#?#p.promo-line:has-text(/partner\s+offer/i)
      news.example.com#?#span.badge:has-text(Ad):upward(2)
      news.example.com#?#span.inner-label:has-text(NativeAd):upward(section.feed-unit)
      news.example.com#?#div.nested-wrap:has(span.tag:has-text(Promo))
      news.example.com#?#div.keep-check:has-text(Sponsor):not(:has-text(Editorial))
      news.example.com#?#span.deep-anchor:has-text(TopTrap):upward(6)
      """.trimIndent()

    val index = ProceduralCosmeticRuleIndex.parse(rules)
    val matchedRules = index.matchForUrl("https://news.example.com/article", genericHide = false)
    assertEquals(7, matchedRules.size)

    val docStartScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = listOf(".static-banner"),
        expectedOrigin = "https://news.example.com",
        scriptlets = emptyList(),
        proceduralRules = matchedRules,
      )
    val cleanupScript = CosmeticScriptBuilder.buildDisableCleanupScript("https://news.example.com")
    val wrongOriginScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = emptyList(),
        expectedOrigin = "https://other.example.org",
        proceduralRules = matchedRules,
      )

    val harnessJs =
      """
      const vm = require('node:vm');
      const assert = require('node:assert/strict');

      const DOC_START = ${Json.encodeToString(docStartScript)};
      const CLEANUP = ${Json.encodeToString(cleanupScript)};
      const WRONG_ORIGIN = ${Json.encodeToString(wrongOriginScript)};

      let observerCallbacks = 0;
      let activeObserver = null;
      let queryCallCount = 0;

      function makeStyle(el) {
        const map = new Map();
        const styleObj = {
          setProperty(prop, val, prio) {
            map.set(prop, { val: String(val), prio: prio || '' });
            el._attrs['style'] = Array.from(map.entries()).map(([k, v]) => k + ':' + v.val + (v.prio ? '!' + v.prio : '')).join(';');
          },
          getPropertyValue(prop) { return map.has(prop) ? map.get(prop).val : ''; },
          getPropertyPriority(prop) { return map.has(prop) ? map.get(prop).prio : ''; },
          removeProperty(prop) {
            map.delete(prop);
            if (map.size === 0) delete el._attrs['style'];
            else el._attrs['style'] = Array.from(map.entries()).map(([k, v]) => k + ':' + v.val).join(';');
          },
          get display() { return this.getPropertyValue('display'); },
          set display(v) { if (v) this.setProperty('display', v, ''); else this.removeProperty('display'); }
        };
        return styleObj;
      }

      function matchesSimpleSelector(el, sel) {
        if (!el || el.nodeType !== 1) return false;
        const clean = sel.trim().replace(/^:scope\s*>\s*/, '');
        const parts = clean.split('.');
        const tagPart = parts[0].trim();
        const reqClasses = parts.slice(1).filter(Boolean);
        if (tagPart && tagPart !== '*' && el.tagName.toLowerCase() !== tagPart.toLowerCase()) {
          return false;
        }
        for (const c of reqClasses) {
          if (!el.classList.includes(c)) return false;
        }
        return true;
      }

      function makeEl(tag, id, classes, text) {
        const el = {
          nodeType: 1,
          tagName: tag.toUpperCase(),
          id: id || '',
          _attrs: {},
          classList: [...(classes || [])],
          children: [],
          parentNode: null,
          get parentElement() { return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null; },
          _text: text || '',
          get textContent() {
            let acc = this._text;
            for (const ch of this.children) acc += ch.textContent;
            return acc;
          },
          set textContent(v) { this._text = String(v); },
          setAttribute(k, v) { this._attrs[k] = String(v); if (k === 'id') this.id = String(v); },
          getAttribute(k) { return this._attrs[k] ?? null; },
          hasAttribute(k) { return Object.prototype.hasOwnProperty.call(this._attrs, k); },
          removeAttribute(k) { delete this._attrs[k]; },
          matches(sel) { return matchesSimpleSelector(this, sel); },
          appendChild(child) {
            if (child.parentNode && child.parentNode !== this) child.parentNode.removeChild(child);
            child.parentNode = this;
            if (!this.children.includes(child)) this.children.push(child);
            if ((this.tagName === 'HEAD' || this.tagName === 'HTML') && child.tagName === 'STYLE') {
              child.sheet = { cssRules: [], insertRule(r) { this.cssRules.push({ cssText: r }); } };
            }
            if (activeObserver && activeObserver._started) {
              observerCallbacks += 1;
              activeObserver._cb([{ target: this, addedNodes: [child], removedNodes: [] }]);
            }
            return child;
          },
          removeChild(child) {
            const idx = this.children.indexOf(child);
            if (idx >= 0) this.children.splice(idx, 1);
            child.parentNode = null;
            return child;
          },
          querySelectorAll(sel) {
            queryCallCount += 1;
            const out = [];
            const directOnly = sel.trim().startsWith(':scope >');
            const targetSel = sel.trim().replace(/^:scope\s*>\s*/, '');
            function walk(node, depth) {
              for (const ch of node.children) {
                if (ch.nodeType === 1) {
                  if (targetSel === '#__obsidian_cosmetic_style' && ch.id === '__obsidian_cosmetic_style') {
                    out.push(ch);
                  } else if (targetSel !== '#__obsidian_cosmetic_style' && matchesSimpleSelector(ch, targetSel)) {
                    out.push(ch);
                  }
                  if (!directOnly && depth < 12) walk(ch, depth + 1);
                }
              }
            }
            walk(this, 1);
            return out;
          }
        };
        el.style = makeStyle(el);
        return el;
      }

      const htmlEl = makeEl('html', '', [], '');
      const headEl = makeEl('head', '', [], '');
      const bodyEl = makeEl('body', '', [], '');
      htmlEl.children = [headEl, bodyEl];
      headEl.parentNode = htmlEl;
      bodyEl.parentNode = htmlEl;

      const cardSponsored = makeEl('div', 'c1', ['card'], 'Sponsored item');
      const cardEditorial = makeEl('div', 'c2', ['card'], 'Regular news item');
      const promoLine = makeEl('p', 'p1', ['promo-line'], 'Special PARTNER   offer today');
      const upward2Container = makeEl('div', 'u2-outer', ['container'], '');
      const upward2Mid = makeEl('div', 'u2-mid', ['row'], '');
      const upward2Badge = makeEl('span', 'b1', ['badge'], 'Ad');
      upward2OuterAttach: {
        upward2Mid.appendChild(upward2Badge);
        upward2Container.appendChild(upward2Mid);
      }
      const feedUnit = makeEl('section', 'sec-unit', ['feed-unit'], '');
      const feedMid = makeEl('div', '', [], '');
      const feedLabel = makeEl('span', '', ['inner-label'], 'NativeAd inside');
      feedMid.appendChild(feedLabel);
      feedUnit.appendChild(feedMid);

      const nestedWrapMatch = makeEl('div', 'nw1', ['nested-wrap'], '');
      nestedWrapMatch.appendChild(makeEl('span', '', ['tag'], 'Promo'));
      const nestedWrapClean = makeEl('div', 'nw2', ['nested-wrap'], '');
      nestedWrapClean.appendChild(makeEl('span', '', ['tag'], 'News'));

      const notRuleHidden = makeEl('div', 'kr1', ['keep-check'], 'Sponsor content');
      const notRuleKept = makeEl('div', 'kr2', ['keep-check'], 'Sponsor Editorial');

      // Deep upward rule targeting body MUST stop and leave body/html visible
      const deepWrap = makeEl('div', 'dw', [], '');
      const deepAnchor = makeEl('span', 'da', ['deep-anchor'], 'TopTrap');
      deepWrap.appendChild(deepAnchor);

      for (const node of [cardSponsored, cardEditorial, promoLine, upward2Container, feedUnit, nestedWrapMatch, nestedWrapClean, notRuleHidden, notRuleKept, deepWrap]) {
        bodyEl.appendChild(node);
      }

      const doc = {
        readyState: 'interactive',
        documentElement: htmlEl,
        head: headEl,
        body: bodyEl,
        createElement(t) { return makeEl(t, '', [], ''); },
        createTextNode(t) { return { nodeType: 3, textContent: t }; },
        getElementById(id) { return htmlEl.querySelectorAll('#' + id)[0] || null; },
        querySelectorAll(s) { return htmlEl.querySelectorAll(s); },
        addEventListener() {}
      };

      class FakeMutationObserver {
        constructor(cb) { this._cb = cb; this._started = false; activeObserver = this; }
        observe() { this._started = true; }
        disconnect() { this._started = false; }
      }

      const sandbox = {
        document: doc,
        location: { origin: 'https://news.example.com', href: 'https://news.example.com/article' },
        history: { pushState() {}, replaceState() {} },
        MutationObserver: FakeMutationObserver,
        CSS: { supports: () => true },
        WeakSet,
        Set,
        Map,
        Date,
        setTimeout,
        clearTimeout,
        queueMicrotask: (fn) => Promise.resolve().then(fn),
        Symbol,
        window: null
      };
      sandbox.window = sandbox;
      sandbox.window.addEventListener = () => {};

      (async () => {
        const ctx = vm.createContext(sandbox);

        // 1. Wrong origin makes zero DOM changes.
        vm.runInContext(WRONG_ORIGIN, ctx);
        assert.equal(cardSponsored.style.display, '');

        // 2. Document-start runs procedural rules immediately when interactive.
        vm.runInContext(DOC_START, ctx);
        assert.equal(cardSponsored.style.display, 'none');
        assert.equal(cardSponsored.style.getPropertyPriority('display'), 'important');
        assert.equal(cardEditorial.style.display, '');
        assert.equal(promoLine.style.display, 'none');
        assert.equal(upward2Container.style.display, 'none');
        assert.equal(feedUnit.style.display, 'none');
        assert.equal(nestedWrapMatch.style.display, 'none');
        assert.equal(nestedWrapClean.style.display, '');
        assert.equal(notRuleHidden.style.display, 'none');
        assert.equal(notRuleKept.style.display, '');
        // Body and html must NEVER be hidden even if upward(6) walks past root
        assert.equal(bodyEl.style.display, '');
        assert.equal(htmlEl.style.display, '');

        // 3. Rapid DOM insertion burst throttles/coalesces procedural queries and never triggers observer loops.
        const queriesBeforeBurst = queryCallCount;
        const obsBeforeBurst = observerCallbacks;
        const lateNodes = [];
        for (let i = 0; i < 12; i += 1) {
          const late = makeEl('div', 'late-' + i, ['card'], i === 5 ? 'Sponsored late' : 'Organic story ' + i);
          lateNodes.push(late);
          bodyEl.appendChild(late);
        }
        assert.equal(observerCallbacks - obsBeforeBurst, 12);
        // Coalesced timer executes after throttle window (~160ms)
        await new Promise((r) => setTimeout(r, 200));
        assert.equal(lateNodes[5].style.display, 'none');
        assert.equal(lateNodes[0].style.display, '');
        assert.equal(observerCallbacks - obsBeforeBurst, 12, 'Procedural hiding must NOT trigger re-entrant observer callbacks');
        assert.ok(queryCallCount - queriesBeforeBurst <= 80, 'Expected bounded queries during burst, saw ' + (queryCallCount - queriesBeforeBurst));

        // 4. Cleanup disables observer, restores hidden elements cleanly, and removes style element.
        vm.runInContext(CLEANUP, ctx);
        assert.equal(activeObserver._started, false);
        assert.equal(cardSponsored.style.display, '');
        assert.equal(upward2Container.style.display, '');
        assert.equal(feedUnit.style.display, '');
        assert.equal(doc.querySelectorAll('#__obsidian_cosmetic_style').length, 0);

        console.log('P18_PROCEDURAL_V8_OK');
      })().catch((err) => {
        console.error(err);
        process.exit(1);
      });
      """.trimIndent()

    val tempFile = File.createTempFile("obsidian_p18_proc_", ".cjs")
    try {
      tempFile.writeText(harnessJs)
      val process = ProcessBuilder(nodeBin!!, tempFile.absolutePath).redirectErrorStream(true).start()
      val output = process.inputStream.bufferedReader().readText()
      val exited = process.waitFor(10, TimeUnit.SECONDS)
      assertTrue("Node procedural V8 harness timed out", exited)
      assertTrue("Node procedural V8 test failed:\n$output", process.exitValue() == 0 && output.contains("P18_PROCEDURAL_V8_OK"))
    } finally {
      tempFile.delete()
    }
  }

  @Test
  fun testC_scriptletArgumentParsingAndRuntimeExecutionInNodeV8() {
    val nodeBin = findNodeBinary()
    assumeTrue("Node.js runtime unavailable in test container", nodeBin != null)

    // 1. Validate quote/escape/regex-aware splitting in ScriptletRuleIndex
    val splitQuoted = ScriptletRuleIndex.splitScriptletArgs("""aeld, click, "ad,popup" """)
    assertEquals(listOf("aeld", "click", "\"ad,popup\""), splitQuoted)
    val splitRegexQuantifier = ScriptletRuleIndex.splitScriptletArgs("""nostif, /banner\d{1,3}/i, 1000""")
    assertEquals(listOf("nostif", "/banner\\d{1,3}/i", "1000"), splitRegexQuantifier)
    val splitEscapedComma = ScriptletRuleIndex.splitScriptletArgs("""acs, document.write, foo\,bar""")
    assertEquals(listOf("acs", "document.write", "foo,bar"), splitEscapedComma)

    // 2. Verify unsupported scriptlets never claim support
    assertFalse(ScriptletRegistry.isSupported("json-edit"))
    assertFalse(ScriptletRegistry.isSupported("rmnt"))
    assertFalse(ScriptletRegistry.isSupported("trusted-set-cookie"))
    assertNull(ScriptletRegistry.generateScript("acs", listOf("__proto__.createElement", "ad")))
    assertNull(ScriptletRegistry.generateScript("json-prune", listOf("__proto__.polluted")))
    assertNull(ScriptletRegistry.generateScript("aeld", listOf("/(a+)+/", "click")))

    val rules =
      """
      stream.example.com##+js(acs, adTracker.init, /injectBanner|sponsored/i)
      stream.example.com##+js(aeld, "click", "openPopup,adRedirect")
      stream.example.com##+js(aeld, /^(?:mousedown|pointerdown)$/, /window\.open/)
      stream.example.com##+js(json-prune, "adPlacements playerAds nested.ads[].tracking", "videoDetails !cleanMode")
      stream.example.com##+js(nostif, /showAntiAdblock/, 1000)
      stream.example.com##+js(nosiif, pingBeacon)
      stream.example.com##+js(nowoif, /adserver|popunder/i)
      stream.example.com##+js(nowebrtc)
      stream.example.com#@#+js(nosiif, skippedProbe)
      stream.example.com##+js(json-edit, root, test)
      """.trimIndent()

    val index = ScriptletRuleIndex.parse(rules)
    val invocations = index.matchForUrl("https://www.stream.example.com/watch", genericHide = false)
    assertEquals(8, invocations.size)

    val docStartScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = emptyList(),
        expectedOrigin = "https://www.stream.example.com",
        scriptlets = invocations,
      )

    val harnessJs =
      """
      const vm = require('node:vm');
      const assert = require('node:assert/strict');

      const DOC_START = ${Json.encodeToString(docStartScript)};

      let legitClicks = 0;
      let blockedClicks = 0;
      let legitTimers = 0;
      let blockedTimers = 0;
      let openedUrls = [];
      const registeredListeners = [];

      class FakeEventTarget {}
      FakeEventTarget.prototype.addEventListener = function(type, fn) {
        registeredListeners.push({ type, fn });
      };

      const fakeDoc = Object.assign(new FakeEventTarget(), {
        readyState: 'interactive',
        currentScript: null,
        documentElement: { nodeType: 1, children: [], appendChild() {} },
        head: { nodeType: 1, children: [], appendChild() {} },
        createElement() { return { nodeType: 1, id: '', style: {}, setAttribute(){}, appendChild(){} }; },
        createTextNode(t) { return { nodeType: 3, textContent: t }; },
        getElementById() { return null; },
        querySelectorAll() { return []; }
      });

      class FakeRTCPeerConnection {}
      class FakeResponse {
        constructor(obj) { this._obj = obj; }
        json() { return Promise.resolve(this._obj); }
      }

      const sandbox = {
        EventTarget: FakeEventTarget,
        Response: FakeResponse,
        RTCPeerConnection: FakeRTCPeerConnection,
        document: fakeDoc,
        location: { origin: 'https://www.stream.example.com', href: 'https://www.stream.example.com/watch' },
        history: { pushState() {}, replaceState() {} },
        adTracker: { init: (tag) => 'ran:' + tag },
        showAntiAdblock() {},
        setTimeout(fn, delay) {
          if (typeof fn === 'function') fn();
          return 42;
        },
        setInterval(fn, delay) {
          if (typeof fn === 'function') fn();
          return 99;
        },
        open(url) {
          openedUrls.push(url);
          return { closed: false, realWindow: true, focus() {} };
        },
        JSON,
        Error,
        RegExp,
        Symbol,
        Object,
        Array,
        Promise,
        ReferenceError,
        window: null
      };
      sandbox.window = sandbox;
      sandbox.window.addEventListener = FakeEventTarget.prototype.addEventListener;

      (async () => {
        const ctx = vm.createContext(sandbox);
        vm.runInContext(DOC_START, ctx);

        // 1. acs: inline script matching /injectBanner|sponsored/i aborts on adTracker.init, legitimate script runs normally.
        fakeDoc.currentScript = { localName: 'script', src: '', textContent: 'window.adTracker.init("injectBanner");' };
        assert.throws(() => vm.runInContext('adTracker.init("x")', ctx), ReferenceError);
        fakeDoc.currentScript = { localName: 'script', src: '', textContent: 'window.adTracker.init("analyticsOk");' };
        assert.equal(vm.runInContext('adTracker.init("ok")', ctx), 'ran:ok');
        fakeDoc.currentScript = null;

        // 2. aeld: defuses matching click & pointerdown popups while allowing legitimate click listeners & internal SPA hook.
        vm.runInContext(`
          function badClick() { return 'openPopup,adRedirect'; }
          function badPointer() { return window.open('https://evil'); }
          function legitClick() { return 'playVideo'; }
          function internalHook() { return 'spa'; }
          internalHook.__obsidianInternal = true;
          document.addEventListener('click', badClick);
          window.addEventListener('pointerdown', badPointer);
          document.addEventListener('click', legitClick);
          window.addEventListener('popstate', internalHook);
        `, ctx);
        const typesAndNames = registeredListeners.map((r) => r.type + ':' + r.fn.name);
        assert.ok(!typesAndNames.includes('click:badClick'), 'aeld failed to defuse matching string needle');
        assert.ok(!typesAndNames.includes('pointerdown:badPointer'), 'aeld failed to defuse regex comma/quantifier needle');
        assert.ok(typesAndNames.includes('click:legitClick'), 'aeld broke legitimate click listener');
        assert.ok(typesAndNames.includes('popstate:internalHook'), 'aeld broke internal SPA hook');

        // 3. json-prune: works on BOTH JSON.parse AND Response.prototype.json(), honoring obligatoryProps & !cleanMode.
        const pruned = vm.runInContext(`JSON.parse('{"videoDetails":{"id":"v1"},"adPlacements":[1],"playerAds":[2],"nested":{"ads":[{"tracking":"t","ok":1}]},"title":"KeepMe"}')`, ctx);
        assert.equal(pruned.adPlacements, undefined);
        assert.equal(pruned.playerAds, undefined);
        assert.equal(pruned.nested.ads[0].tracking, undefined);
        assert.equal(pruned.nested.ads[0].ok, 1);
        assert.equal(pruned.title, 'KeepMe');

        // Missing obligatory videoDetails OR cleanMode present -> untouched!
        const untouchedNoOblig = vm.runInContext(`JSON.parse('{"adPlacements":[1],"other":true}')`, ctx);
        assert.deepStrictEqual(untouchedNoOblig.adPlacements, [1]);
        const untouchedNegated = vm.runInContext(`JSON.parse('{"videoDetails":{"id":"v1"},"cleanMode":true,"adPlacements":[1]}')`, ctx);
        assert.deepStrictEqual(untouchedNegated.adPlacements, [1]);

        const fetchJsonPruned = await vm.runInContext(`new Response({ videoDetails: { id: 'v2' }, adPlacements: ['ad'], stream: 'ok' }).json()`, ctx);
        assert.equal(fetchJsonPruned.adPlacements, undefined);
        assert.equal(fetchJsonPruned.stream, 'ok');

        // 4. nostif & nosiif: matching delay/needle defused cleanly, non-matching delay/fn runs normally.
        const tBlocked = vm.runInContext(`setTimeout(function() { showAntiAdblock(); return 'bad'; }, 1000)`, ctx);
        assert.equal(tBlocked, 0);
        let legitDelayRan = false;
        ctx.markLegit = () => { legitDelayRan = true; };
        vm.runInContext(`setTimeout(function() { showAntiAdblock(); markLegit(); }, 250)`, ctx);
        assert.equal(legitDelayRan, true, 'nostif must NOT defuse different delay');

        const iBlocked = vm.runInContext(`setInterval(function() { pingBeacon(); }, 500)`, ctx);
        assert.equal(iBlocked, 0);

        // 5. nowoif & nowebrtc
        const blockedWin = vm.runInContext(`window.open('https://adserver.bad/pop')`, ctx);
        assert.equal(blockedWin.realWindow, undefined);
        blockedWin.focus(); // must not throw!
        const legitWin = vm.runInContext(`window.open('https://www.stream.example.com/help')`, ctx);
        assert.equal(legitWin.realWindow, true);
        assert.equal(openedUrls.length, 1);

        const rtc = vm.runInContext(`new RTCPeerConnection()`, ctx);
        assert.equal(rtc.signalingState, 'closed');

        // 6. Re-executing DOC_START does NOT duplicate aeld/json-prune/timer rules.
        const aeldCountBefore = fakeDoc[Symbol.for('__obsidian_cosmetic_doc_state_v1')].aeldRules.length;
        const pruneCountBefore = fakeDoc[Symbol.for('__obsidian_cosmetic_doc_state_v1')].jsonPruneRules.length;
        vm.runInContext(DOC_START, ctx);
        assert.equal(fakeDoc[Symbol.for('__obsidian_cosmetic_doc_state_v1')].aeldRules.length, aeldCountBefore);
        assert.equal(fakeDoc[Symbol.for('__obsidian_cosmetic_doc_state_v1')].jsonPruneRules.length, pruneCountBefore);

        console.log('P18_SCRIPTLETS_V8_OK');
      })().catch((err) => {
        console.error(err);
        process.exit(1);
      });
      """.trimIndent()

    val tempFile = File.createTempFile("obsidian_p18_scriptlet_", ".cjs")
    try {
      tempFile.writeText(harnessJs)
      val process = ProcessBuilder(nodeBin!!, tempFile.absolutePath).redirectErrorStream(true).start()
      val output = process.inputStream.bufferedReader().readText()
      val exited = process.waitFor(10, TimeUnit.SECONDS)
      assertTrue("Node scriptlet V8 harness timed out", exited)
      assertTrue("Node scriptlet V8 test failed:\n$output", process.exitValue() == 0 && output.contains("P18_SCRIPTLETS_V8_OK"))
    } finally {
      tempFile.delete()
    }
  }

  @Test
  fun testD_realFilterListCompatibilityAuditAndBenchmark() {
    val realWorldCorpus =
      listOf(
        // Fully supported extended procedural rules
        "youtube.com#?#ytd-rich-item-renderer:has(span:has-text(Sponsored))" to CompatibilityTier.FULLY_SUPPORTED,
        "reddit.com#?#shreddit-ad-post:has-text(/Promoted/i)" to CompatibilityTier.FULLY_SUPPORTED,
        "news.site#?#span.label:has-text(Advertisement):upward(3)" to CompatibilityTier.FULLY_SUPPORTED,
        "news.site#?#a.cta-sponsor:has-text(Sponsored):upward(article.feed-card)" to CompatibilityTier.FULLY_SUPPORTED,
        "news.site#@?#span.label:has-text(Advertisement):upward(3)" to CompatibilityTier.FULLY_SUPPORTED,
        // Fully supported P18 + existing scriptlets
        "youtube.com##+js(json-prune, adPlacements playerAds, videoDetails)" to CompatibilityTier.FULLY_SUPPORTED,
        "news.site##+js(acs, document.createElement, /adblock|bab/i)" to CompatibilityTier.FULLY_SUPPORTED,
        "pop.site##+js(aeld, /^(?:click|mousedown)$/, window.open)" to CompatibilityTier.FULLY_SUPPORTED,
        "video.site##+js(nostif, /adblockDetected/, 1500)" to CompatibilityTier.FULLY_SUPPORTED,
        "video.site##+js(nosiif, telemetryPing)" to CompatibilityTier.FULLY_SUPPORTED,
        "pop.site##+js(nowoif, /doubleclick|popads/i)" to CompatibilityTier.FULLY_SUPPORTED,
        "track.site##+js(nowebrtc)" to CompatibilityTier.FULLY_SUPPORTED,
        "ads.site##+js(set-constant, canRunAds, trueFunc)" to CompatibilityTier.FULLY_SUPPORTED,
        // Unsupported upstream features (must NOT silently execute or claim support)
        "news.site#?#div.box:matches-css(background-color: rgb(255, 255, 255))" to CompatibilityTier.UNSUPPORTED,
        "news.site#?#div.box:xpath(//div[@data-ad='1'])" to CompatibilityTier.UNSUPPORTED,
        "news.site#?#div.box:style(display: block !important)" to CompatibilityTier.UNSUPPORTED,
        "news.site#?#div.box:remove()" to CompatibilityTier.UNSUPPORTED,
        "news.site#?#div.box:min-text-length(150)" to CompatibilityTier.UNSUPPORTED,
        "site.com##+js(rmnt, script, adblock)" to CompatibilityTier.UNSUPPORTED,
        "site.com##+js(json-edit, $.ads, null)" to CompatibilityTier.UNSUPPORTED,
        "site.com##+js(trusted-set-cookie, consent, 1)" to CompatibilityTier.UNSUPPORTED,
        // Intentionally excluded for security or compatibility
        "news.site#?#*:has-text(Ad)" to CompatibilityTier.INTENTIONALLY_EXCLUDED,
        "news.site#?#body:has-text(Sponsored)" to CompatibilityTier.INTENTIONALLY_EXCLUDED,
        "news.site#?#div.box:has-text(/(a+)+/)" to CompatibilityTier.INTENTIONALLY_EXCLUDED,
        "news.site#?#div.bad{display:block}</style>" to CompatibilityTier.INTENTIONALLY_EXCLUDED,
        "site.com##+js(acs, __proto__.x, y)" to CompatibilityTier.INTENTIONALLY_EXCLUDED,
        "site.com##+js(set, window.x, 1;eval('boom'))" to CompatibilityTier.INTENTIONALLY_EXCLUDED,
      )

    val combinedRules = realWorldCorpus.joinToString("\n") { it.first }
    val procIndex = ProceduralCosmeticRuleIndex.parse(combinedRules)
    val scriptletIndex = ScriptletRuleIndex.parse(combinedRules)

    // Verify exact classification on every rule without false acceptance
    assertEquals(1, procIndex.matchForUrl("https://www.youtube.com/watch?v=1", false).size)
    assertEquals(1, procIndex.matchForUrl("https://www.reddit.com/r/all", false).size)
    // news.site has upward(article.feed-card) + excepted upward(3); NONE of the unsupported/excluded rules should match!
    val newsProc = procIndex.matchForUrl("https://news.site/story", false)
    assertEquals(listOf("a.cta-sponsor:has-text(Sponsored):upward(article.feed-card)"), newsProc.map { it.key })

    assertEquals(1, scriptletIndex.matchForUrl("https://www.youtube.com/watch?v=1", false).size)
    assertEquals(1, scriptletIndex.matchForUrl("https://news.site/story", false).size)
    assertEquals(2, scriptletIndex.matchForUrl("https://pop.site/", false).size)
    assertEquals(2, scriptletIndex.matchForUrl("https://video.site/", false).size)
    assertEquals(1, scriptletIndex.matchForUrl("https://track.site/", false).size)
    assertTrue(scriptletIndex.matchForUrl("https://site.com/", false).isEmpty())

    // Benchmark 1,000 rules parse + 2,000 lookups
    val largeList =
      buildString {
        for (i in 0 until 500) {
          append("domain$i.example#?#div.card-$i:has-text(Sponsored):upward(2)\n")
          append("domain$i.example##+js(json-prune, adSlots$i, config)\n")
        }
      }
    val t0 = System.nanoTime()
    val benchProc = ProceduralCosmeticRuleIndex.parse(largeList)
    val benchScriptlets = ScriptletRuleIndex.parse(largeList)
    var hits = 0
    for (i in 0 until 1000) {
      val hostIdx = i % 500
      hits += benchProc.matchForUrl("https://www.domain$hostIdx.example/p", false).size
      hits += benchScriptlets.matchForUrl("https://www.domain$hostIdx.example/p", false).size
    }
    val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
    assertEquals(2000, hits)
    assertTrue("Expected fast bounded parse+lookup (< 1000ms), took ${elapsedMs}ms", elapsedMs < 1000.0)
  }

  @Test
  fun testE_robolectricLifecycleTabCloseDestroyReloadAndDocumentSuppression() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val rules =
      """
      ||exempt-doc.example^${'$'}document
      @@||exempt-doc.example^${'$'}document
      @@||elemhide-site.example^${'$'}elemhide
      @@||generichide-site.example^${'$'}generichide
      #?#div.generic-proc:has-text(Ad)
      ##+js(set-constant, genericFlag, true)
      exempt-doc.example#?#div.doc-proc:has-text(Ad)
      exempt-doc.example##+js(acs, adFn, ad)
      elemhide-site.example#?#div.eh-proc:has-text(Ad)
      generichide-site.example#?#div.domain-proc:has-text(Promo)
      generichide-site.example##+js(aeld, click, popunder)
      """.trimIndent()

    val backend =
      SimulatedBackend(
        networkEval = { url, _, reqType ->
          if (reqType == "document" && url.contains("exempt-doc.example")) {
            AdBlockDecision(false, false, null, "@@||exempt-doc.example^\$document", null, null)
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        },
        cosmeticEval = { url ->
          val genericHide = url.contains("generichide-site.example")
          CosmeticResources(
            hideSelectors = if (genericHide) emptyList() else listOf(".native-ad"),
            exceptions = emptyList(),
            genericHide = genericHide,
          )
        },
      )

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rules, backend, EngineRuleSource.CUSTOM)

    val bridge = RecordingDocStartBridge(isDocumentStartSupported = true)
    val direct = Executor { it.run() }
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = runtime,
        cosmeticLookup = RuntimeCosmeticLookup(runtime),
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
      )
    val webViewController = WebViewController(adBlockRuntime = runtime, cosmeticController = cosmeticController)

    try {
      // 1. $document exempt site suppresses procedural rules + scriptlets completely.
      val exemptRes = runtime.getCosmeticResources("https://exempt-doc.example/post")
      assertTrue(exemptRes.proceduralRules.isEmpty())
      assertTrue(exemptRes.scriptlets.isEmpty())
      assertTrue(exemptRes.genericHide)

      // 2. $elemhide exempt site suppresses procedural rules + scriptlets completely.
      val elemHideRes = runtime.getCosmeticResources("https://elemhide-site.example/page")
      assertTrue(elemHideRes.proceduralRules.isEmpty())
      assertTrue(elemHideRes.scriptlets.isEmpty())

      // 3. $generichide suppresses generic #?# + generic scriptlet, retains domain-specific #?# + aeld scriptlet.
      val genericHideRes = runtime.getCosmeticResources("https://generichide-site.example/feed")
      assertEquals(listOf("div.domain-proc:has-text(Promo)"), genericHideRes.proceduralRules.map { it.key })
      assertEquals(listOf("prevent-addEventListener(click,popunder)"), genericHideRes.scriptlets.map { it.signature })

      // 4. WebView lifecycle: procedural + scriptlets register once, never duplicate on onPageFinished, and clean up.
      val wv = webViewController.getOrCreateWebView(context, "tab-1", BrowserSettings(), false, noOpCallbacks)
      val client = Shadows.shadowOf(wv).webViewClient
      webViewController.loadUrl("tab-1", "https://generichide-site.example/feed")
      assertEquals(1, bridge.registeredHandlers.size)
      val h1 = bridge.registeredHandlers[0]
      assertTrue(h1.script.contains("div.domain-proc"))
      assertTrue(h1.script.contains("aeldWrapped"))

      // Finishing page must NOT re-evaluate duplicate document-start procedural/scriptlet code.
      val evalsBeforeFinish = bridge.evaluatedScripts.size
      client.onPageFinished(wv, "https://generichide-site.example/feed")
      assertEquals(evalsBeforeFinish, bridge.evaluatedScripts.size)

      // Site policy pause removes handler and invokes disable cleanup script (restoring hidden elements).
      runtime.setSitePolicies(mapOf("generichide-site.example" to false))
      cosmeticController.onPolicyChanged(clearActiveDomOnDisabledTabs = true)
      assertEquals(1, h1.removeCount.get())
      assertTrue(bridge.evaluatedScripts.any { it.contains("procHidden") })

      // Re-enabling policy, re-navigating, then closing tab / destroying cleans up remaining handler.
      runtime.setSitePolicies(emptyMap())
      cosmeticController.onPolicyChanged(clearActiveDomOnDisabledTabs = false)
      webViewController.loadUrl("tab-1", "https://generichide-site.example/feed")
      assertEquals(2, bridge.registeredHandlers.size)
      val h2 = bridge.registeredHandlers[1]
      webViewController.destroyTab("tab-1")
      assertEquals(1, h2.removeCount.get())
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))
    } finally {
      webViewController.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun testF_hostJniParityExtendedCosmeticsAndScriptlets() {
    assumeTrue("Host JNI library unavailable in container snapshot", ensureHostNativeLoaded())

    val rules =
      """
      ##.generic-ad-slot
      example.com#?#div.card:has-text(Sponsored):upward(2)
      example.com##+js(acs, document.createElement, adBanner)
      example.com##+js(json-prune, adSlots, items)
      @@||whitelisted.example^${'$'}document
      whitelisted.example#?#div.card:has-text(Ad)
      whitelisted.example##+js(aeld, click, pop)
      """.trimIndent()

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(rules, EngineRuleSource.CUSTOM))
      val onExample = runtime.getCosmeticResources("https://example.com/news")
      assertTrue(onExample.hideSelectors.contains(".generic-ad-slot"))
      assertFalse(onExample.hideSelectors.any { it.contains(":has-text") || it.contains("+js(") })
      assertEquals(listOf("div.card:has-text(Sponsored):upward(2)"), onExample.proceduralRules.map { it.key })
      assertEquals(2, onExample.scriptlets.size)

      val onWhitelisted = runtime.getCosmeticResources("https://whitelisted.example/")
      assertEquals(CosmeticResources.SUPPRESSED, onWhitelisted)
      assertTrue(onWhitelisted.proceduralRules.isEmpty())
      assertTrue(onWhitelisted.scriptlets.isEmpty())
    } finally {
      runtime.shutdown()
    }
  }
}
