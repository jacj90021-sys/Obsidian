package com.example

import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AdBlockEngineTest {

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
  fun `rejects empty or blank filter rules`() {
    assertThrows(IllegalArgumentException::class.java) { AdBlockBridge.createEngine("") }
    assertThrows(IllegalArgumentException::class.java) { AdBlockBridge.createEngine("   \n\t  ") }
  }

  @Test
  fun `blocks matching network filter and returns structured decision via JNI`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ! Minimal Obsidian test fixture
      ||ads.example.com^
      ||tracker.example.net^${'$'}third-party
      @@||allowed.ads.example.com^
      ||forced.tracker.example.com^${'$'}important
      @@||forced.tracker.example.com^
      """
        .trimIndent()

    AdBlockBridge.createEngine(rules).use { engine ->
      val blocked =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/banner.js",
          sourceUrl = "https://news.example.org/article",
          requestType = "script",
        )
      assertTrue(blocked.matched)
      assertFalse(blocked.important)
      assertEquals("||ads.example.com^", blocked.matchedFilter)
      assertNull(blocked.exceptionRule)

      // Exception rule allows request
      val allowed =
        engine.checkNetworkRequest(
          url = "https://allowed.ads.example.com/pixel.js",
          sourceUrl = "https://news.example.org/article",
          requestType = "script",
        )
      assertFalse(allowed.matched)
      assertTrue(allowed.isException)
      assertEquals("@@||allowed.ads.example.com^", allowed.exceptionRule)

      // Third-party rule blocks cross-site request but allows same-site request
      val blockedThirdParty =
        engine.checkNetworkRequest(
          url = "https://tracker.example.net/analytics.js",
          sourceUrl = "https://news.example.org/article",
          requestType = "script",
          method = "GET",
        )
      assertTrue(blockedThirdParty.matched)

      val allowedFirstParty =
        engine.checkNetworkRequest(
          url = "https://tracker.example.net/analytics.js",
          sourceUrl = "https://app.tracker.example.net/dashboard",
          requestType = "script",
          method = "GET",
        )
      assertFalse(allowedFirstParty.matched)

      // Important overrides exception
      val forced =
        engine.checkNetworkRequest(
          url = "https://forced.tracker.example.com/collect",
          sourceUrl = "https://news.example.org/article",
          requestType = "xhr",
          method = "POST",
        )
      assertTrue(forced.matched)
      assertTrue(forced.important)

      // Unmatched URL passes
      val unmatched =
        engine.checkNetworkRequest(
          url = "https://upload.wikimedia.org/logo.png",
          sourceUrl = "https://www.wikipedia.org/",
          requestType = "image",
        )
      assertEquals(AdBlockDecision.NOT_MATCHED, unmatched)

      // Invalid URL returns NOT_MATCHED cleanly without crashing JNI
      val invalid =
        engine.checkNetworkRequest(
          url = "not a valid url",
          sourceUrl = "https://example.org",
          requestType = "other",
        )
      assertEquals(AdBlockDecision.NOT_MATCHED, invalid)
    }
  }

  @Test
  fun `supports destruction repeated initialization and multiple independent engines via JNI`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val engineA = AdBlockBridge.createEngine("||alpha-ads.example^")
    val engineB = AdBlockBridge.createEngine("||beta-ads.example^")

    try {
      assertTrue(
        engineA
          .checkNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
          .matched
      )
      assertFalse(
        engineB
          .checkNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
          .matched
      )
      assertTrue(
        engineB
          .checkNetworkRequest("https://beta-ads.example/ad.js", "https://site.example", "script")
          .matched
      )
    } finally {
      engineA.close()
      engineB.close()
    }

    assertTrue(engineA.isClosed)
    assertTrue(engineB.isClosed)
    // Double close is safe & idempotent
    engineA.close()

    assertThrows(IllegalStateException::class.java) {
      engineA.checkNetworkRequest("https://alpha-ads.example/ad.js", "https://site.example", "script")
    }

    // Repeated initialization after destruction
    AdBlockBridge.createEngine("||gamma-ads.example^").use { engineC ->
      val res =
        engineC.checkNetworkRequest("https://gamma-ads.example/ad.js", "https://site.example", "script")
      assertTrue(res.matched)
      assertNotNull(res.matchedFilter)
    }
  }
}
