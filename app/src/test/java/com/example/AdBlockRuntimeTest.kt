package com.example

import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.BaselineFilterRules
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AdBlockRuntimeTest {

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
  fun `runtime initializes once across repeated callers and evaluates baseline rules`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertFalse(runtime.isInitialized)
      assertEquals(0, runtime.activeHandleCount)

      assertTrue(runtime.initialize(BaselineFilterRules.RULES))
      // Simulating multiple tabs calling initialize() must reuse the single engine
      assertFalse(runtime.initialize(BaselineFilterRules.RULES))
      assertFalse(runtime.initialize(BaselineFilterRules.RULES))

      assertTrue(runtime.isInitialized)
      assertEquals(1, runtime.initializationCount)
      assertEquals(1, runtime.activeHandleCount)

      // 1. Matching network request blocked
      val blocked =
        runtime.checkNetworkRequest(
          url = "https://ads.example.com/banner.js",
          sourceUrl = "https://news.example.org/article",
          requestType = "script",
        )
      assertTrue(blocked.matched)
      assertEquals("||ads.example.com^", blocked.matchedFilter)

      // 2. Exception rule allows matching request
      val exceptionAllowed =
        runtime.checkNetworkRequest(
          url = "https://allowed.ads.example.com/pixel.js",
          sourceUrl = "https://news.example.org/article",
          requestType = "script",
        )
      assertFalse(exceptionAllowed.matched)
      assertTrue(exceptionAllowed.isException)

      // 3. Unmatched request allowed
      val unmatched =
        runtime.checkNetworkRequest(
          url = "https://www.wikipedia.org/static/logo.png",
          sourceUrl = "https://www.wikipedia.org/",
          requestType = "image",
        )
      assertEquals(AdBlockDecision.NOT_MATCHED, unmatched)

      // 4. First-party vs third-party behavior
      val thirdPartyBlocked =
        runtime.checkNetworkRequest(
          url = "https://tracker.example.net/collect.js",
          sourceUrl = "https://news.example.org/article",
          requestType = "script",
        )
      assertTrue(thirdPartyBlocked.matched)

      val firstPartyAllowed =
        runtime.checkNetworkRequest(
          url = "https://tracker.example.net/collect.js",
          sourceUrl = "https://app.tracker.example.net/dashboard",
          requestType = "script",
        )
      assertFalse(firstPartyAllowed.matched)

      // 5. Important overrides exception
      val importantBlocked =
        runtime.checkNetworkRequest(
          url = "https://forced.tracker.example.com/beacon",
          sourceUrl = "https://news.example.org/article",
          requestType = "xhr",
          method = "POST",
        )
      assertTrue(importantBlocked.matched)
      assertTrue(importantBlocked.important)

      // 6. Invalid URL handled safely without crashing
      val invalidUrl =
        runtime.checkNetworkRequest(
          url = "not a valid url",
          sourceUrl = "https://example.org",
          requestType = "other",
        )
      assertEquals(AdBlockDecision.NOT_MATCHED, invalidUrl)
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `rejects empty rules and handles malformed or comment-only rules safely`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertThrows(IllegalArgumentException::class.java) { runtime.initialize("") }
      assertThrows(IllegalArgumentException::class.java) { runtime.initialize("  \n\t ") }
      assertFalse(runtime.isInitialized)
      assertEquals(0, runtime.initializationCount)

      assertFalse(runtime.tryInitialize("   "))
      assertTrue(runtime.lastInitError is IllegalArgumentException)

      assertTrue(
        runtime.initialize(
          """
          ! comment only
          ||bad.example^${'$'}unknownoption123
          """.trimIndent()
        )
      )
      assertEquals(
        AdBlockDecision.NOT_MATCHED,
        runtime.checkNetworkRequest("https://example.org/app.js", "https://example.org", "script"),
      )
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `shutdown clears handle safely prevents stale calls and supports reinitialization`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    assertTrue(runtime.initialize("||alpha-ads.example^"))
    assertTrue(
      runtime
        .checkNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
        .matched
    )

    runtime.shutdown()
    // Idempotent second shutdown
    runtime.shutdown()

    assertFalse(runtime.isInitialized)
    assertEquals(0, runtime.activeHandleCount)
    assertNull(
      runtime.tryCheckNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
    )
    assertThrows(IllegalStateException::class.java) {
      runtime.checkNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
    }

    // Reinitialize after shutdown with different rules
    runtime.reinitialize("||beta-ads.example^")
    assertTrue(runtime.isInitialized)
    assertEquals(2, runtime.initializationCount)
    assertEquals(1, runtime.activeHandleCount)
    assertFalse(
      runtime
        .checkNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
        .matched
    )
    assertTrue(
      runtime
        .checkNetworkRequest("https://beta-ads.example/ad.js", "https://site.example", "script")
        .matched
    )

    runtime.shutdown()
  }

  @Test
  fun `concurrent initialization and multi-tab queries are serialized safely`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    val pool = Executors.newFixedThreadPool(8)
    val startGate = CountDownLatch(1)
    try {
      val tasks =
        (0 until 16).map { index ->
          Callable {
            startGate.await(5, TimeUnit.SECONDS)
            runtime.initialize(BaselineFilterRules.RULES)
            val blocked =
              runtime.checkNetworkRequest(
                url = "https://ads.example.com/script-$index.js",
                sourceUrl = "https://news.example.org/page-$index",
                requestType = "script",
              )
            val allowed =
              runtime.checkNetworkRequest(
                url = "https://www.wikipedia.org/page-$index",
                sourceUrl = "https://www.wikipedia.org/",
                requestType = "document",
              )
            blocked.matched && !allowed.matched
          }
        }
      startGate.countDown()
      val results = pool.invokeAll(tasks).map { it.get(10, TimeUnit.SECONDS) }
      assertTrue(results.all { it })
      assertEquals(1, runtime.initializationCount)
      assertEquals(1, runtime.activeHandleCount)
    } finally {
      pool.shutdownNow()
      runtime.shutdown()
    }
  }
}
