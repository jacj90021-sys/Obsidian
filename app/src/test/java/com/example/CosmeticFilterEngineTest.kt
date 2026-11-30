package com.example

import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.CosmeticSelectorSanitizer
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.FilterListCombiner
import com.example.engine.adblock.FilterListValidationResult
import com.example.engine.adblock.FilterListValidator
import com.example.engine.adblock.StoredFilterListContent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Host JVM JNI + unit verification of P6 cosmetic rule retrieval, syntax compatibility,
 * sanitization, origin rule extraction, and real EasyList/EasyPrivacy retrieval benchmarks.
 *
 * Intentionally runs on the Host JVM (not Robolectric) to avoid cross-classloader `.so` conflicts.
 */
class CosmeticFilterEngineTest {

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

  @Test
  fun `native engine resolves generic, domain-specific, exception, exclusion, and generichide rules`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ! P6 cosmetic capability fixture
      ##.generic-ad-banner
      ###generic-ad-slot
      ##div[data-ad-unit="leaderboard"]
      example.com##.example-only-banner
      example.com###promo-card
      example.com#@#.generic-ad-banner
      example.com#@#div[data-ad-unit="leaderboard"]
      example.org,~sub.example.org##.parent-only-ad
      @@||generichide.example.org^${'$'}generichide
      generichide.example.org##.explicit-banner
      ! Unsupported / out-of-scope rules safely excluded from plain hideSelectors:
      #@#.generic-ad-slot
      example.com##+js(set-constant, ads, false)
      example.com#?#div:-abp-contains(Sponsored)
      ! Malformed CSS rejected by css-validation:
      example.com##.bad {} body { background: red; }
      """.trimIndent()

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(rules, EngineRuleSource.CUSTOM))

      // 1. example.com receives domain rules + non-excepted misc generic selectors.
      val onExampleCom = runtime.getCosmeticResources("https://www.example.com/article?id=42")
      assertFalse(onExampleCom.genericHide)
      assertTrue(onExampleCom.hideSelectors.contains(".example-only-banner"))
      assertTrue(onExampleCom.hideSelectors.contains("#promo-card"))
      assertFalse(onExampleCom.hideSelectors.contains("""div[data-ad-unit="leaderboard"]"""))
      assertTrue(onExampleCom.exceptions.contains(".generic-ad-banner"))
      assertFalse(onExampleCom.hideSelectors.contains(".parent-only-ad"))

      // Scriptlets, extended procedural rules, and invalid CSS injection must NEVER appear.
      assertFalse(onExampleCom.hideSelectors.any { it.contains("+js") || it.contains("{") || it.contains("-abp-contains") })

      // 2. Class/ID lookup honors example.com exceptions while keeping non-excepted generic IDs.
      val exampleClassIds =
        runtime.getHiddenClassIdSelectors(
          classes = listOf("generic-ad-banner", "article-body"),
          ids = listOf("generic-ad-slot", "main-content"),
          exceptions = onExampleCom.exceptions,
        )
      assertFalse(exampleClassIds.contains(".generic-ad-banner"))
      assertTrue(exampleClassIds.contains("#generic-ad-slot"))

      // 3. Domainless generic `#@#` exception (`#@#.generic-ad-slot`) is unsupported in adblock-rust 0.13.5,
      // so `other.example` still receives generic rules including `#generic-ad-slot` and `div[data-ad-unit]`.
      val onOther = runtime.getCosmeticResources("https://other.example/page")
      assertFalse(onOther.genericHide)
      assertFalse(onOther.hideSelectors.contains(".example-only-banner"))
      assertTrue(onOther.hideSelectors.contains("""div[data-ad-unit="leaderboard"]"""))
      val otherClassIds =
        runtime.getHiddenClassIdSelectors(
          classes = listOf("generic-ad-banner"),
          ids = listOf("generic-ad-slot"),
          exceptions = onOther.exceptions,
        )
      assertTrue(otherClassIds.contains(".generic-ad-banner"))
      assertTrue(otherClassIds.contains("#generic-ad-slot"))

      // 4. Domain exclusions (~sub.example.org).
      val onParent = runtime.getCosmeticResources("https://example.org/home")
      val onExcludedSub = runtime.getCosmeticResources("https://sub.example.org/home")
      assertTrue(onParent.hideSelectors.contains(".parent-only-ad"))
      assertFalse(onExcludedSub.hideSelectors.contains(".parent-only-ad"))

      // 5. $generichide disables generic misc rules while keeping site-specific hiding.
      val onGenericHide = runtime.getCosmeticResources("https://generichide.example.org/story")
      assertTrue(onGenericHide.genericHide)
      assertTrue(onGenericHide.hideSelectors.contains(".explicit-banner"))
      assertFalse(onGenericHide.hideSelectors.contains("""div[data-ad-unit="leaderboard"]"""))

      // 6. Invalid / empty inputs degrade cleanly without crashing.
      val invalidUrlRes = runtime.getCosmeticResources("not-a-valid-url")
      assertEquals(CosmeticResources.EMPTY, invalidUrlRes)
      assertTrue(runtime.getHiddenClassIdSelectors(emptyList(), emptyList(), emptyList()).isEmpty())
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `runtime reinitialization updates cosmetic selectors and shutdown rejects post-close calls`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize("example.com##.v1-ad", EngineRuleSource.CUSTOM))
      assertTrue(runtime.getCosmeticResources("https://example.com").hideSelectors.contains(".v1-ad"))

      runtime.reinitialize("example.com##.v2-ad", EngineRuleSource.CUSTOM)
      val afterSwap = runtime.getCosmeticResources("https://example.com")
      assertFalse(afterSwap.hideSelectors.contains(".v1-ad"))
      assertTrue(afterSwap.hideSelectors.contains(".v2-ad"))

      runtime.shutdown()
      assertNull(runtime.tryGetCosmeticResources("https://example.com"))
      assertTrue(runtime.tryGetHiddenClassIdSelectors(listOf("v2-ad"), emptyList()).isEmpty())
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `sanitizer rejects CSS injection payloads and origin extractor enforces HTTP-HTTPS exact origins`() {
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector(".ad {} body { display: none; }"))
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector("</style><script>alert(1)</script>"))
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector("div[attr=\"unclosed]"))
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector("div;color:red"))
    assertNull(CosmeticSelectorSanitizer.sanitizeCssSelector(".bad\nline"))
    assertEquals(
      """a[href*="foo;bar"]""",
      CosmeticSelectorSanitizer.sanitizeCssSelector("""  a[href*="foo;bar"]  """),
    )
    assertEquals(
      ".ad-box > iframe[width=\"300\"]",
      CosmeticSelectorSanitizer.sanitizeCssSelector(".ad-box > iframe[width=\"300\"]"),
    )

    assertEquals("https://example.com", CosmeticScriptBuilder.extractAllowedOriginRule("https://example.com/path?a=1#frag"))
    assertEquals("https://example.com", CosmeticScriptBuilder.extractAllowedOriginRule("https://example.com:443/path"))
    assertEquals("http://localhost:8080", CosmeticScriptBuilder.extractAllowedOriginRule("http://localhost:8080/test"))
    assertEquals("http://[::1]:3000", CosmeticScriptBuilder.extractAllowedOriginRule("http://[::1]:3000/app"))
    assertNull(CosmeticScriptBuilder.extractAllowedOriginRule("https://*.example.com"))
    assertNull(CosmeticScriptBuilder.extractAllowedOriginRule("file:///sdcard/index.html"))
    assertNull(CosmeticScriptBuilder.extractAllowedOriginRule("about:blank"))
    assertNull(CosmeticScriptBuilder.extractAllowedOriginRule("javascript:alert(1)"))
    assertNull(CosmeticScriptBuilder.extractAllowedOriginRule("not a url"))
  }

  @Test
  fun `benchmarks real EasyList and EasyPrivacy cosmetic selector retrieval latency and payload sizes`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())
    val elFile = File("/tmp/easylist.txt")
    val epFile = File("/tmp/easyprivacy.txt")
    assumeTrue(
      "Real EasyList/EasyPrivacy files not staged in /tmp for benchmark",
      elFile.isFile && epFile.isFile,
    )

    val elValid = (FilterListValidator.validate(elFile.readBytes()) as FilterListValidationResult.Valid).list
    val epValid = (FilterListValidator.validate(epFile.readBytes()) as FilterListValidationResult.Valid).list
    val combined =
      FilterListCombiner.combine(
        listOf(
          StoredFilterListContent(DefaultFilterLists.EASYLIST_ID, elValid.text, elValid.ruleCount),
          StoredFilterListContent(DefaultFilterLists.EASYPRIVACY_ID, epValid.text, epValid.ruleCount),
        )
      )!!

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(combined.combinedText, EngineRuleSource.DOWNLOADED_LISTS, combined.listIds))

      val testUrls =
        listOf(
          "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
          "https://en.wikipedia.org/wiki/Main_Page",
          "https://www.reddit.com/",
          "https://github.com/explore",
          "https://news.example.com/article",
        )

      // Warmup
      testUrls.forEach { runtime.getCosmeticResources(it) }

      val startUrlNs = System.nanoTime()
      val iterations = 100
      val lastResources =
        testUrls.associateWith { url ->
          var latest = CosmeticResources.EMPTY
          repeat(iterations / testUrls.size) {
            latest = runtime.getCosmeticResources(url)
          }
          latest
        }
      val urlElapsedMs = (System.nanoTime() - startUrlNs) / 1_000_000.0

      // Benchmark hidden_class_id_selectors with 300 realistic DOM tokens including real EasyList rules
      val sampleClasses =
        listOf(
          "ADBox",
          "ADBAR",
          "ADFooter",
          "header-nav",
          "article-body",
          "main-content",
        ) + (1..294).map { "app-layout-class-$it" }
      val sampleIds =
        listOf("AdBillboard", "AdSense1", "AdSkyscraper", "root", "content", "footer") +
          (1..94).map { "node-id-$it" }

      val newsRes = lastResources.getValue("https://news.example.com/article")
      repeat(10) { runtime.getHiddenClassIdSelectors(sampleClasses, sampleIds, newsRes.exceptions) }
      val classIdStartNs = System.nanoTime()
      var matchedClassIdSelectors: List<String> = emptyList()
      repeat(100) {
        matchedClassIdSelectors =
          runtime.getHiddenClassIdSelectors(sampleClasses, sampleIds, newsRes.exceptions)
      }
      val matchedClassIdCount = matchedClassIdSelectors.size
      val classIdElapsedMs = (System.nanoTime() - classIdStartNs) / 1_000_000.0

      val sampleScriptBytes =
        CosmeticScriptBuilder.buildDocumentStartScript(
          hideSelectors = newsRes.hideSelectors,
          expectedOrigin = "https://news.example.com",
        ).toByteArray(Charsets.UTF_8).size

      assertTrue(
        "Expected real EasyList to match ADBox/AdBillboard rules, got $matchedClassIdSelectors",
        matchedClassIdSelectors.containsAll(listOf(".ADBox", ".ADBAR", "#AdBillboard", "#AdSense1")),
      )
      assertNotNull(lastResources["https://www.youtube.com/watch?v=dQw4w9WgXcQ"])

      val perSiteSummary =
        lastResources.entries.joinToString("; ") { (u, r) ->
          val host = u.substringAfter("://").substringBefore("/")
          "$host(hide=${r.hideSelectors.size},exc=${r.exceptions.size},gh=${r.genericHide})"
        }
      println(
        ("P6 NATIVE COSMETIC BENCHMARK: " +
          "url_100_calls_ms=%.2f (%.2f us/call), " +
          "classid_100_calls_ms=%.2f (%.2f us/call, matched=$matchedClassIdCount), " +
          "doc_start_js_bytes=$sampleScriptBytes, " +
          "sites=[$perSiteSummary]")
          .format(
            urlElapsedMs,
            (urlElapsedMs * 1000.0) / iterations,
            classIdElapsedMs,
            (classIdElapsedMs * 1000.0) / 100.0,
          )
      )
    } finally {
      runtime.shutdown()
    }
  }
}
