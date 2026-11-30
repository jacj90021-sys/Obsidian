package com.example

import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.BaselineFilterRules
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.RequestClassifier
import com.example.engine.adblock.WebViewRequestInterceptor
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class WebRequestInterceptionTest {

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
  fun `classifies first-party third-party subdomains PSL suffixes IPs localhost and malformed hosts`() {
    // Same registrable domain & subdomains (first-party)
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty(
        "https://ads.example.com/banner.js",
        "https://example.com/article",
      ),
    )
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty(
        "https://cdn.static.example.com/app.css",
        "https://www.example.com/",
      ),
    )

    // Cross-site third-party
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty(
        "https://tracker.otherdomain.net/pixel.js",
        "https://example.com/article",
      ),
    )

    // Naive string suffix trap (`notexample.com` vs `example.com` MUST be third-party)
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty(
        "https://notexample.com/tracker.js",
        "https://example.com/",
      ),
    )

    // Multi-part public suffixes (co.uk, com.au, wildcard & exception PSL rules)
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty(
        "https://ads.example.co.uk/script.js",
        "https://example.co.uk/news",
      ),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty(
        "https://other.co.uk/script.js",
        "https://example.co.uk/news",
      ),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty(
        "https://site-a.github.io/app.js",
        "https://site-b.github.io/",
      ),
    )
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty(
        "https://sub.www.ck/logo.png",
        "https://www.ck/index.html",
      ),
    )

    // IP addresses (IPv4 & IPv6)
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty("http://192.168.1.10:8080/app.js", "http://192.168.1.10/"),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty("http://192.168.1.11/app.js", "http://192.168.1.10/"),
    )
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty("http://[::1]:8080/api", "http://[::1]/"),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty("http://[2001:db8::2]/a", "http://[2001:db8::1]/b"),
    )

    // Localhost
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty("http://localhost:8080/bundle.js", "http://localhost:3000/"),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty("http://sub.localhost/bundle.js", "http://localhost/"),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty("https://tracker.example.net/t.js", "http://localhost:3000/"),
    )

    // Malformed, non-HTTP, and missing top-level page context
    assertEquals(
      PartyRelationship.UNKNOWN,
      RequestClassifier.classifyParty("not a valid url", "https://example.com/"),
    )
    assertEquals(
      PartyRelationship.UNKNOWN,
      RequestClassifier.classifyParty("https://999.999.999.999/a", "https://example.com/"),
    )
    assertEquals(
      PartyRelationship.UNKNOWN,
      RequestClassifier.classifyParty("https://ads.example.com/a.js", null),
    )
    assertEquals(
      PartyRelationship.UNKNOWN,
      RequestClassifier.classifyParty("https://ads.example.com/a.js", "about:blank"),
    )
  }

  @Test
  fun `infers resource types conservatively from WebResourceRequest metadata`() {
    assertEquals(
      "document",
      RequestClassifier.inferResourceType(
        isForMainFrame = true,
        url = "https://example.com/article",
        headers = mapOf("Sec-Fetch-Dest" to "document"),
      ),
    )
    assertEquals(
      "script",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/load?v=1",
        headers = mapOf("Sec-Fetch-Dest" to "script"),
      ),
    )
    assertEquals(
      "subdocument",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://frame.example.com/embed",
        headers = mapOf("sec-fetch-dest" to "iframe"),
      ),
    )
    assertEquals(
      "xmlhttprequest",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://api.example.com/v1/events",
        headers = mapOf("Sec-Fetch-Dest" to "empty", "X-Requested-With" to "XMLHttpRequest"),
      ),
    )
    // Ambiguous Sec-Fetch-Dest: empty without XHR falls back to conservative "other"
    assertEquals(
      "other",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://api.example.com/collect",
        headers = mapOf("Sec-Fetch-Dest" to "empty", "Accept" to "*/*"),
      ),
    )
    // Missing headers and extensionless endpoint MUST NOT default to script or image
    assertEquals(
      "other",
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = "https://cdn.example.com/beacon",
        headers = null,
      ),
    )
  }

  @Test
  fun `evaluates filtering decisions through AdBlockRuntime for ads trackers exceptions and fallback`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(BaselineFilterRules.RULES))

      // Blocked ad subresource
      val adOutcome =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.example.com/banner.js",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
          topLevelPageUrl = "https://news.example.org/article",
        )
      assertNotNull(adOutcome)
      assertTrue(adOutcome!!.decision.matched)
      assertEquals("script", adOutcome.requestType)
      assertEquals(PartyRelationship.THIRD_PARTY, adOutcome.partyRelationship)

      // Matching third-party tracker blocked vs first-party allowed
      val trackerThirdParty =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://tracker.example.net/collect",
          isForMainFrame = false,
          topLevelPageUrl = "https://news.example.org/article",
        )
      assertTrue(trackerThirdParty!!.decision.matched)
      assertEquals(PartyRelationship.THIRD_PARTY, trackerThirdParty.partyRelationship)

      val trackerFirstParty =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://tracker.example.net/collect",
          isForMainFrame = false,
          topLevelPageUrl = "https://app.tracker.example.net/dashboard",
        )
      assertFalse(trackerFirstParty!!.decision.matched)
      assertEquals(PartyRelationship.FIRST_PARTY, trackerFirstParty.partyRelationship)

      // Exception rule allows matching request
      val exceptionAllowed =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://allowed.ads.example.com/pixel.js",
          isForMainFrame = false,
          topLevelPageUrl = "https://news.example.org/article",
        )
      assertFalse(exceptionAllowed!!.decision.matched)
      assertTrue(exceptionAllowed.decision.isException)

      // Unmatched URL allowed
      val unmatched =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://www.wikipedia.org/static/logo.png",
          isForMainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "image"),
          topLevelPageUrl = "https://www.wikipedia.org/",
        )
      assertFalse(unmatched!!.decision.matched)
      assertEquals("image", unmatched.requestType)

      // Important rule overrides exception
      val importantBlocked =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://forced.tracker.example.com/beacon",
          isForMainFrame = false,
          method = "POST",
          topLevelPageUrl = "https://news.example.org/article",
        )
      assertTrue(importantBlocked!!.decision.matched)
      assertTrue(importantBlocked.decision.important)

      // Main-frame navigation and non-HTTP schemes bypass filtering
      assertNull(
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.example.com/landing",
          isForMainFrame = true,
          topLevelPageUrl = "https://ads.example.com/landing",
        )
      )
      assertNull(
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "data:text/plain;base64,SGVsbG8=",
          isForMainFrame = false,
          topLevelPageUrl = "https://news.example.org/article",
        )
      )

      // Missing top-level page context falls back safely to Referer header if present, else ""
      val withReferer =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://tracker.example.net/collect",
          isForMainFrame = false,
          headers = mapOf("Referer" to "https://app.tracker.example.net/home"),
          topLevelPageUrl = null,
        )
      assertFalse(withReferer!!.decision.matched)
      assertEquals("https://app.tracker.example.net/home", withReferer.sourceUrl)

      // Invalid URL returns null cleanly without throwing
      assertNull(
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "not a valid url",
          isForMainFrame = false,
          topLevelPageUrl = "https://news.example.org/article",
        )
      )

      // Fail-open after runtime shutdown
      runtime.shutdown()
      assertNull(
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.example.com/banner.js",
          isForMainFrame = false,
          topLevelPageUrl = "https://news.example.org/article",
        )
      )
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `repeatable request-check latency benchmark stays fast across 2000 evaluations`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(BaselineFilterRules.RULES))

      val sampleUrls =
        listOf(
          "https://ads.example.com/banner.js",
          "https://allowed.ads.example.com/pixel.js",
          "https://tracker.example.net/collect.js",
          "https://www.wikipedia.org/static/images/project-logos/enwiki.png",
          "https://forced.tracker.example.com/beacon",
        )
      val headers = mapOf("Sec-Fetch-Dest" to "script")

      // Warm up JIT + JNI bridge
      repeat(200) { idx ->
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = sampleUrls[idx % sampleUrls.size],
          isForMainFrame = false,
          headers = headers,
          topLevelPageUrl = "https://news.example.org/article",
        )
      }

      val iterations = 2_000
      val startNs = System.nanoTime()
      var blockedCount = 0
      for (i in 0 until iterations) {
        val out =
          WebViewRequestInterceptor.evaluateRequest(
            adBlockRuntime = runtime,
            requestUrl = sampleUrls[i % sampleUrls.size],
            isForMainFrame = false,
            headers = headers,
            topLevelPageUrl = "https://news.example.org/article",
          )
        if (out?.decision?.matched == true) {
          blockedCount += 1
        }
      }
      val elapsedNs = System.nanoTime() - startNs
      val totalMs = elapsedNs / 1_000_000.0
      val avgMicros = (elapsedNs.toDouble() / iterations) / 1_000.0
      println(
        "P4 Host JNI Benchmark: iterations=$iterations totalMs=%.2f avgMicros=%.2f blocked=$blockedCount"
          .format(totalMs, avgMicros)
      )

      assertEquals((iterations / sampleUrls.size) * 3, blockedCount)
      assertTrue("Expected 2000 JNI checks under 500 ms, took $totalMs ms", totalMs < 500.0)
    } finally {
      runtime.shutdown()
    }
  }

  @Test
  fun `missing or malformed source context avoids false third-party-only blocking while keeping unconditional blocks`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertTrue(runtime.initialize(BaselineFilterRules.RULES))

      // Missing top-level URL + missing Referer/Origin:
      // 1) `$third-party`-only rule (`||tracker.example.net^$third-party`) MUST NOT falsely block
      val missingContextTracker =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://tracker.example.net/collect.js",
          isForMainFrame = false,
          headers = emptyMap(),
          topLevelPageUrl = null,
        )
      assertNotNull(missingContextTracker)
      assertFalse(missingContextTracker!!.decision.matched)
      assertEquals("", missingContextTracker.sourceUrl)
      assertEquals(PartyRelationship.UNKNOWN, missingContextTracker.partyRelationship)

      // 2) Malformed top-level URL & malformed Referer MUST resolve to "" and NOT falsely trigger $third-party
      val malformedContextTracker =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://tracker.example.net/collect.js",
          isForMainFrame = false,
          headers = mapOf("Referer" to "https://999.999.999.999/bad"),
          topLevelPageUrl = "javascript:void(0)",
        )
      assertNotNull(malformedContextTracker)
      assertFalse(malformedContextTracker!!.decision.matched)
      assertEquals("", malformedContextTracker.sourceUrl)

      // 3) Unconditional rule (`||ads.example.com^`) STILL blocks when source context is missing
      val missingContextAd =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://ads.example.com/banner.js",
          isForMainFrame = false,
          headers = null,
          topLevelPageUrl = null,
        )
      assertNotNull(missingContextAd)
      assertTrue(missingContextAd!!.decision.matched)

      // 4) Exception rule (`@@||allowed.ads.example.com^`) STILL allows when source context is missing
      val missingContextException =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://allowed.ads.example.com/pixel.js",
          isForMainFrame = false,
          headers = null,
          topLevelPageUrl = null,
        )
      assertNotNull(missingContextException)
      assertFalse(missingContextException!!.decision.matched)

      // 5) With valid third-party context restored via Origin, `$third-party` blocks normally
      val originContextTracker =
        WebViewRequestInterceptor.evaluateRequest(
          adBlockRuntime = runtime,
          requestUrl = "https://tracker.example.net/collect.js",
          isForMainFrame = false,
          headers = mapOf("Origin" to "https://news.example.org"),
          topLevelPageUrl = null,
        )
      assertNotNull(originContextTracker)
      assertTrue(originContextTracker!!.decision.matched)
      assertEquals(PartyRelationship.THIRD_PARTY, originContextTracker.partyRelationship)
    } finally {
      runtime.shutdown()
    }
  }
}
