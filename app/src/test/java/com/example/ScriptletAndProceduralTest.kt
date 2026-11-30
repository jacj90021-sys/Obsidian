package com.example

import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.CosmeticSelectorSanitizer
import com.example.engine.adblock.ScriptletRegistry
import com.example.engine.adblock.ScriptletRuleIndex
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ScriptletAndProceduralTest {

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

  @Test
  fun `ScriptletRegistry enforces strict scriptlet, property-chain, and constant allowlists`() {
    assertTrue(ScriptletRegistry.isSupported("no-op"))
    assertTrue(ScriptletRegistry.isSupported("noopfn"))
    assertTrue(ScriptletRegistry.isSupported("set-constant"))
    assertTrue(ScriptletRegistry.isSupported("set"))
    assertTrue(ScriptletRegistry.isSupported("prevent-eval"))
    assertTrue(ScriptletRegistry.isSupported("acs"))
    assertFalse(ScriptletRegistry.isSupported("aliased-window-method-no-op"))
    assertFalse(ScriptletRegistry.isSupported("json-edit"))
    assertFalse(ScriptletRegistry.isSupported("malicious-scriptlet"))

    val script = ScriptletRegistry.generateScript("set-constant", listOf("someVar", "false"))
    assertNotNull(script)
    assertTrue(script!!.contains("someVar"))
    assertTrue(script.contains("false"))

    val noOpScript = ScriptletRegistry.generateScript("no-op", listOf("trackEvent"))
    assertNotNull(noOpScript)
    assertTrue(noOpScript!!.contains("trackEvent"))

    assertNull(ScriptletRegistry.generateScript("unknown", listOf("arg")))

    // Arbitrary JS injection / prototype pollution / forbidden segment attacks MUST return null
    assertNull(ScriptletRegistry.generateScript("no-op", listOf("eval")))
    assertNull(ScriptletRegistry.generateScript("set-constant", listOf("someVar", "1; alert(1)//")))
    assertNull(ScriptletRegistry.generateScript("set-constant", listOf("someVar", "window.location")))
    assertNull(ScriptletRegistry.generateScript("set-constant", listOf("__proto__.polluted", "true")))
    assertNull(ScriptletRegistry.generateScript("set-constant", listOf("Object.prototype.x", "true")))
    assertNull(ScriptletRegistry.generateScript("no-op", listOf("a\");alert(1);//")))
    assertNull(ScriptletRegistry.generateScript("no-op", listOf("constructor")))
    assertNull(ScriptletRegistry.generateScript("prevent-eval", listOf("unexpectedArg")))
  }

  @Test
  fun `ScriptletRuleIndex parses ##+js and #@#+js rules with domain exclusions and genericHide gating`() {
    val rules =
      """
      ! comment line
      ##+js(set-constant, globalAdFlag, false)
      example.com,~ads.example.com##+js(set, trackerObj.disabled, true)
      news.example.com##+js(noopfn, adInit)
      news.example.com##+js(prevent-eval)
      trusted.example.com#@#+js(set-constant, globalAdFlag, false)
      special.example.com#@#+js()
      malicious.example.com##+js(set-constant, x, 1;evil())
      unsupported.example.com##+js(acs, document.createElement, ad)
      """.trimIndent()

    val index = ScriptletRuleIndex.parse(rules)
    assertFalse(index.isEmpty)

    // Standard host gets generic rule + domain rule
    val onExample = index.matchForUrl("https://example.com/article", genericHide = false)
    assertEquals(2, onExample.size)
    assertEquals("set-constant(globalAdFlag,false)", onExample[0].signature)
    assertEquals("set-constant(trackerObj.disabled,true)", onExample[1].signature)

    // Subdomain excluded via ~ads.example.com only receives generic rule
    val onExcludedSub = index.matchForUrl("https://ads.example.com/", genericHide = false)
    assertEquals(listOf("set-constant(globalAdFlag,false)"), onExcludedSub.map { it.signature })

    // Subdomain with its own scriptlet rules + inherited parent rule
    val onNews = index.matchForUrl("https://news.example.com/", genericHide = false)
    assertEquals(
      setOf(
        "set-constant(globalAdFlag,false)",
        "set-constant(trackerObj.disabled,true)",
        "no-op(adInit)",
        "prevent-eval",
      ),
      onNews.map { it.signature }.toSet(),
    )

    // genericHide=true suppresses generic ##+js(...) but keeps domain-specific rules
    val onNewsGenericHide = index.matchForUrl("https://news.example.com/", genericHide = true)
    assertFalse(onNewsGenericHide.any { it.signature == "set-constant(globalAdFlag,false)" })
    assertTrue(onNewsGenericHide.any { it.signature == "no-op(adInit)" })

    // Specific #@#+js(...) removes matching invocation while leaving domain rule active
    val onTrusted = index.matchForUrl("https://trusted.example.com/", genericHide = false)
    assertEquals(listOf("set-constant(trackerObj.disabled,true)"), onTrusted.map { it.signature })

    // Wildcard empty #@#+js() suppresses all scriptlets on special.example.com
    val onSpecial = index.matchForUrl("https://special.example.com/", genericHide = false)
    assertTrue(onSpecial.isEmpty())
  }

  @Test
  fun `procedural selector boundary accepts standard CSS has() and rejects style-breaking inputs`() {
    // Standard CSS Level 4 :has() passes static sanitizer (runtime gated by CSS.supports)
    assertNotNull(CosmeticSelectorSanitizer.sanitizeCssSelector("div.card:has(> .sponsored)"))
    // Breakout / injection strings rejected
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector("div{color:red}"))
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector("</style><script>alert(1)</script>"))
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector("div:has(.ad"))
  }

  @Test
  fun `end-to-end document-start script executes validated scriptlets once per origin in Node V8`() {
    val nodeBin = findNodeBinary()
    assumeTrue("Node.js runtime unavailable in test container", nodeBin != null)

    val rules =
      """
      example.com##+js(set, adConfig.enabled, false)
      example.com##+js(set-constant, adCounter, 0)
      example.com##+js(no-op, trackBeacon)
      example.com##+js(prevent-eval)
      example.com##+js(set, injected, 1;globalThis.__pwned=true)
      """.trimIndent()

    val index = ScriptletRuleIndex.parse(rules)
    val invocations = index.matchForUrl("https://www.example.com/watch", genericHide = false)
    assertEquals(4, invocations.size)

    val docStartScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = listOf(".ad-unit"),
        expectedOrigin = "https://www.example.com",
        scriptlets = invocations,
      )
    val wrongOriginScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = emptyList(),
        expectedOrigin = "https://other.example.org",
        scriptlets = invocations,
      )

    val harnessJs =
      """
      const vm = require('node:vm');
      const assert = require('node:assert/strict');

      const DOC_START = ${Json.encodeToString(docStartScript)};
      const WRONG_ORIGIN = ${Json.encodeToString(wrongOriginScript)};

      let beaconCalls = 0;
      const fakeDoc = {
        readyState: 'complete',
        documentElement: { nodeType: 1, children: [], appendChild(c) { this.children.push(c); } },
        head: { nodeType: 1, children: [], appendChild(c) { this.children.push(c); } },
        createElement(t) { return { nodeType: 1, tagName: t.toUpperCase(), id: '', _attrs: {}, setAttribute(k, v){ this._attrs[k]=v; if (k==='id') this.id=v; }, appendChild(){} }; },
        createTextNode(t) { return { nodeType: 3, textContent: t }; },
        getElementById() { return null; },
        querySelectorAll() { return []; }
      };

      const sandbox = {
        document: fakeDoc,
        location: { origin: 'https://www.example.com', href: 'https://www.example.com/watch' },
        trackBeacon() { beaconCalls += 1; return 'sent'; },
        eval(code) { return 'UNBLOCKED:' + code; },
        window: null,
        Symbol,
        Object,
        CSS: { supports: () => true }
      };
      sandbox.window = sandbox;

      const ctx = vm.createContext(sandbox);

      // 1. Wrong-origin script must NOT alter window globals.
      vm.runInContext(WRONG_ORIGIN, ctx);
      assert.equal(ctx.adConfig, undefined);
      assert.equal(ctx.trackBeacon(), 'sent');
      assert.equal(beaconCalls, 1);

      // 2. Matching-origin scriptlet execution applies all 4 validated scriptlets cleanly.
      vm.runInContext(DOC_START, ctx);
      assert.equal(ctx.__pwned, undefined);
      assert.equal(ctx.adConfig.enabled, false);
      ctx.adConfig.enabled = true;
      assert.equal(ctx.adConfig.enabled, false);
      assert.equal(ctx.adCounter, 0);
      assert.equal(ctx.trackBeacon(), undefined);
      assert.equal(beaconCalls, 1); // original function no-op'd
      assert.equal(ctx.eval('1+1'), '');

      // 3. Re-running script on the same document does NOT re-execute scriptlets (executedScriptlets guard).
      let extraDefineCount = 0;
      const origEval = ctx.eval;
      ctx.eval = function sentinel() { extraDefineCount += 1; return origEval(); };
      vm.runInContext(DOC_START, ctx);
      assert.equal(typeof ctx.eval, 'function');
      assert.equal(ctx.eval.name, 'sentinel'); // prevent-eval NOT re-invoked!

      console.log('SCRIPTLET_JS_OK');
      """.trimIndent()

    val tempFile = File.createTempFile("obsidian_scriptlet_js_test_", ".cjs")
    try {
      tempFile.writeText(harnessJs)
      val process = ProcessBuilder(nodeBin!!, tempFile.absolutePath).redirectErrorStream(true).start()
      val output = process.inputStream.bufferedReader().readText()
      val exited = process.waitFor(10, TimeUnit.SECONDS)
      assertTrue("Node scriptlet JS harness timed out", exited)
      assertTrue("Node scriptlet JS test failed:\n$output", process.exitValue() == 0 && output.contains("SCRIPTLET_JS_OK"))
    } finally {
      tempFile.delete()
    }
  }
}
