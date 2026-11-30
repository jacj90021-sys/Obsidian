package com.example

import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.BaselineFilterRules
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.FilterListCombiner
import com.example.engine.adblock.FilterListValidationResult
import com.example.engine.adblock.FilterListValidator
import com.example.engine.adblock.StoredFilterListContent
import com.example.engine.adblock.WebViewRequestInterceptor
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class FilterListEngineIntegrationTest {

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

  private val sampleEasyList =
    """
    [Adblock Plus 2.0]
    ! Title: EasyList
    ||doubleclick.net^${'$'}third-party
    ||googlesyndication.com/pagead/js/adsbygoogle.js
    @@||acceptable.example.org/banner.js
    ||forced.doubleclick.net^${'$'}important
    @@||forced.doubleclick.net^
    example.com##.ad-box
    ||bad-syntax.example^${'$'}unknownfutureoption
    """.trimIndent()

  private val sampleEasyPrivacy =
    """
    [Adblock Plus 1.1]
    ! Title: EasyPrivacy
    ||google-analytics.com/analytics.js${'$'}third-party
    ||segment.io^${'$'}third-party
    @@||firstparty-telemetry.example.org/ping.js
    """.trimIndent()

  @Test
  fun `combines multiple lists, excludes disabled lists, handles invalid syntax, and swaps atomically with zero gap`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      val elValid = FilterListValidator.validate(sampleEasyList.toByteArray()) as FilterListValidationResult.Valid
      val epValid = FilterListValidator.validate(sampleEasyPrivacy.toByteArray()) as FilterListValidationResult.Valid

      val combinedBoth =
        FilterListCombiner.combine(
          listOf(
            StoredFilterListContent(DefaultFilterLists.EASYLIST_ID, elValid.list.text, elValid.list.ruleCount),
            StoredFilterListContent(DefaultFilterLists.EASYPRIVACY_ID, epValid.list.text, epValid.list.ruleCount),
          )
        )!!

      assertTrue(
        runtime.initialize(
          rulesText = combinedBoth.combinedText,
          source = EngineRuleSource.DOWNLOADED_LISTS,
          listIds = combinedBoth.listIds,
        )
      )
      assertEquals(listOf("easylist", "easyprivacy"), runtime.activeListIds)

      // EasyList ad blocked
      val adDecision =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
          topLevelPageUrl = "https://news.example.org/story",
        )
      assertTrue(adDecision!!.decision.matched)

      // EasyPrivacy tracker blocked
      val trackerDecision =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://www.google-analytics.com/analytics.js",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
          topLevelPageUrl = "https://news.example.org/story",
        )
      assertTrue(trackerDecision!!.decision.matched)

      // Exception & $important precedence inside combined real-syntax lists
      assertFalse(
        runtime.checkNetworkRequest("https://acceptable.example.org/banner.js", "https://news.example.org/", "script").matched
      )
      val forced =
        runtime.checkNetworkRequest("https://forced.doubleclick.net/beacon", "https://news.example.org/", "xhr")
      assertTrue(forced.matched)
      assertTrue(forced.important)

      // Failed reload with blank rules MUST preserve existing active engine untouched
      assertFalse(runtime.tryReinitialize("   ", EngineRuleSource.DOWNLOADED_LISTS))
      assertTrue(runtime.isInitialized)
      assertTrue(
        runtime.checkNetworkRequest("https://www.google-analytics.com/analytics.js", "https://news.example.org/", "script").matched
      )

      // Disable EasyPrivacy -> rebuild with EasyList only -> EasyPrivacy tracker no longer blocked
      val easyListOnly =
        FilterListCombiner.combine(
          listOf(
            StoredFilterListContent(DefaultFilterLists.EASYLIST_ID, elValid.list.text, elValid.list.ruleCount),
          )
        )!!
      runtime.reinitialize(
        rulesText = easyListOnly.combinedText,
        source = EngineRuleSource.DOWNLOADED_LISTS,
        listIds = easyListOnly.listIds,
      )
      assertEquals(listOf("easylist"), runtime.activeListIds)
      assertTrue(
        runtime.checkNetworkRequest("https://securepubads.g.doubleclick.net/tag/js/gpt.js", "https://news.example.org/", "script").matched
      )
      assertFalse(
        runtime.checkNetworkRequest("https://www.google-analytics.com/analytics.js", "https://news.example.org/", "script").matched
      )
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `concurrent reader threads never observe destroyed handle or gap during atomic engine swaps`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    val stopFlag = AtomicBoolean(false)
    val pool = Executors.newFixedThreadPool(4)
    val startLatch = CountDownLatch(1)
    val readersWarmLatch = CountDownLatch(4)

    try {
      assertTrue(runtime.initialize("||shared-ad.example.com^\n||batch-a.example.net^"))

      // 4 continuous reader threads hammering checkNetworkRequest while writer swaps engines
      val readers =
        (0 until 4).map {
          pool.submit(
            Callable {
              startLatch.await(5, TimeUnit.SECONDS)
              var checks = 0
              while (!stopFlag.get() || checks < 50) {
                val res =
                  runtime.checkNetworkRequest(
                    url = "https://shared-ad.example.com/banner.js",
                    sourceUrl = "https://news.example.org/",
                    requestType = "script",
                  )
                if (!res.matched) {
                  throw AssertionError("Observed unexpected allow during swap at check $checks")
                }
                checks += 1
                if (checks == 10) {
                  readersWarmLatch.countDown()
                }
              }
              checks
            }
          )
        }

      startLatch.countDown()
      assertTrue(readersWarmLatch.await(5, TimeUnit.SECONDS))
      repeat(10) { iter ->
        runtime.reinitialize("||shared-ad.example.com^\n||batch-$iter.example.net^")
      }
      stopFlag.set(true)

      val totalChecks = readers.sumOf { it.get(10, TimeUnit.SECONDS) }
      assertTrue("Expected concurrent reader checks to complete safely", totalChecks >= 200)
    } finally {
      stopFlag.set(true)
      pool.shutdownNow()
      runtime.shutdown()
    }
  }

  @Test
  fun `benchmarks baseline vs full real EasyList and EasyPrivacy lists when present`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val easyListFile = File("/tmp/easylist.txt")
    val easyPrivacyFile = File("/tmp/easyprivacy.txt")
    assumeTrue(
      "Real EasyList/EasyPrivacy files not staged in /tmp for benchmark",
      easyListFile.isFile && easyPrivacyFile.isFile,
    )

    val elBytes = easyListFile.readBytes()
    val epBytes = easyPrivacyFile.readBytes()
    val elValid = (FilterListValidator.validate(elBytes) as FilterListValidationResult.Valid).list
    val epValid = (FilterListValidator.validate(epBytes) as FilterListValidationResult.Valid).list
    val combined =
      FilterListCombiner.combine(
        listOf(
          StoredFilterListContent(DefaultFilterLists.EASYLIST_ID, elValid.text, elValid.ruleCount),
          StoredFilterListContent(DefaultFilterLists.EASYPRIVACY_ID, epValid.text, epValid.ruleCount),
        )
      )!!

    val runtime = AdBlockRuntime()
    try {
      // 1. Measure baseline init & 2,000 request checks
      val baselineInitStart = System.nanoTime()
      runtime.initialize(BaselineFilterRules.RULES, EngineRuleSource.BASELINE_FALLBACK)
      val baselineInitMs = (System.nanoTime() - baselineInitStart) / 1_000_000.0

      val sampleUrls =
        listOf(
          "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
          "https://www.google-analytics.com/analytics.js",
          "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
          "https://en.wikipedia.org/static/images/project-logos/enwiki.png",
          "https://github.com/fluidicon.png",
        )
      val headers = mapOf("Sec-Fetch-Dest" to "script")

      repeat(200) { i ->
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = sampleUrls[i % sampleUrls.size],
          isForMainFrame = false,
          headers = headers,
          topLevelPageUrl = "https://news.example.org/article",
        )
      }

      val baseBenchStart = System.nanoTime()
      repeat(2_000) { i ->
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = sampleUrls[i % sampleUrls.size],
          isForMainFrame = false,
          headers = headers,
          topLevelPageUrl = "https://news.example.org/article",
        )
      }
      val baseBenchMs = (System.nanoTime() - baseBenchStart) / 1_000_000.0

      // 2. Measure full EasyList + EasyPrivacy compile & atomic swap time
      System.gc()
      val heapBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
      val swapStart = System.nanoTime()
      runtime.reinitialize(
        rulesText = combined.combinedText,
        source = EngineRuleSource.DOWNLOADED_LISTS,
        listIds = combined.listIds,
      )
      val swapMs = (System.nanoTime() - swapStart) / 1_000_000.0
      val heapAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()

      // Verify real EasyList & EasyPrivacy rules actually block real-world ad/tracker URLs and allow Wikipedia
      val gsDecision =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
          isForMainFrame = false,
          headers = headers,
          topLevelPageUrl = "https://news.example.org/article",
        )
      val gaDecision =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://www.google-analytics.com/analytics.js",
          isForMainFrame = false,
          headers = headers,
          topLevelPageUrl = "https://news.example.org/article",
        )
      val wikiDecision =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://en.wikipedia.org/static/images/project-logos/enwiki.png",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "image"),
          topLevelPageUrl = "https://en.wikipedia.org/wiki/Main_Page",
        )
      assertNotNull(gsDecision)
      assertNotNull(gaDecision)
      assertNotNull(wikiDecision)
      assertTrue("Expected real EasyList to block adsbygoogle.js", gsDecision!!.decision.matched)
      assertTrue("Expected real EasyPrivacy to block analytics.js", gaDecision!!.decision.matched)
      assertFalse("Expected Wikipedia logo to be allowed", wikiDecision!!.decision.matched)

      // 3. Measure 2,000 request checks against combined EasyList + EasyPrivacy
      val realBenchStart = System.nanoTime()
      repeat(2_000) { i ->
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = sampleUrls[i % sampleUrls.size],
          isForMainFrame = false,
          headers = headers,
          topLevelPageUrl = "https://news.example.org/article",
        )
      }
      val realBenchMs = (System.nanoTime() - realBenchStart) / 1_000_000.0

      println(
        ("P5 BENCHMARK SUMMARY: " +
          "easylist_bytes=${elValid.sizeBytes}, easylist_rules=${elValid.ruleCount}, " +
          "easyprivacy_bytes=${epValid.sizeBytes}, easyprivacy_rules=${epValid.ruleCount}, " +
          "combined_chars=${combined.combinedText.length}, combined_rules=${combined.totalRuleCount}, " +
          "baseline_init_ms=%.2f, baseline_2000_ms=%.2f (%.2f us/req), " +
          "full_init_swap_ms=%.2f, real_2000_ms=%.2f (%.2f us/req), jvm_heap_delta_bytes=%d")
          .format(
            baselineInitMs,
            baseBenchMs,
            (baseBenchMs * 1000.0) / 2000.0,
            swapMs,
            realBenchMs,
            (realBenchMs * 1000.0) / 2000.0,
            heapAfter - heapBefore,
          )
      )
    } finally {
      runtime.shutdown()
    }
  }
}
