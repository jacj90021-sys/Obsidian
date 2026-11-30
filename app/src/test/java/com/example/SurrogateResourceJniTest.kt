package com.example

import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.EngineRuleSource
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SurrogateResourceJniTest {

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

  private fun decodeDataUri(dataUri: String, expectedMime: String): ByteArray {
    val prefix = "data:$expectedMime;base64,"
    assertTrue("Expected prefix '$prefix', got '$dataUri'", dataUri.startsWith(prefix))
    val base64Part = dataUri.removePrefix(prefix)
    return Base64.getDecoder().decode(base64Part)
  }

  @Test
  fun `resolves all six registered surrogate resources through JNI with valid payloads`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||ads.example.com/ima.js^${'$'}script,redirect=noopjs
      ||ads.example.com/ad.css^${'$'}stylesheet,redirect=noopcss
      ||ads.example.com/frame.html^${'$'}subdocument,redirect=noophtml
      ||ads.example.com/log.txt^${'$'}xmlhttprequest,redirect=nooptxt
      ||ads.example.com/pixel.gif^${'$'}image,redirect=1x1-transparent.gif
      ||ads.example.com/banner.png^${'$'}image,redirect=2x2-transparent.png
      """
        .trimIndent()

    AdBlockBridge.createEngine(rules).use { engine ->
      val js =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/ima.js",
          sourceUrl = "https://publisher.example.org/watch",
          requestType = "script",
        )
      assertTrue(js.matched)
      assertFalse(js.important)
      assertNull(js.exceptionRule)
      assertNull(js.rewrittenUrl)
      assertNotNull(js.redirect)
      assertEquals(
        "(function(){})();",
        String(decodeDataUri(js.redirect!!, "application/javascript"), Charsets.UTF_8),
      )

      val css =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/ad.css",
          sourceUrl = "https://publisher.example.org/watch",
          requestType = "stylesheet",
        )
      assertTrue(css.matched)
      assertEquals(
        "/* noop */\n",
        String(decodeDataUri(css.redirect!!, "text/css"), Charsets.UTF_8),
      )

      val html =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/frame.html",
          sourceUrl = "https://publisher.example.org/watch",
          requestType = "subdocument",
        )
      assertTrue(html.matched)
      assertEquals(
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body></body></html>",
        String(decodeDataUri(html.redirect!!, "text/html"), Charsets.UTF_8),
      )

      val txt =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/log.txt",
          sourceUrl = "https://publisher.example.org/watch",
          requestType = "xmlhttprequest",
        )
      assertTrue(txt.matched)
      assertEquals(
        "\n",
        String(decodeDataUri(txt.redirect!!, "text/plain"), Charsets.UTF_8),
      )

      val gif =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/pixel.gif",
          sourceUrl = "https://publisher.example.org/watch",
          requestType = "image",
        )
      assertTrue(gif.matched)
      val gifBytes = decodeDataUri(gif.redirect!!, "image/gif")
      assertEquals("GIF89a", String(gifBytes.copyOfRange(0, 6), Charsets.US_ASCII))
      assertEquals(0x3B.toByte(), gifBytes.last())

      val png =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/banner.png",
          sourceUrl = "https://publisher.example.org/watch",
          requestType = "image",
        )
      assertTrue(png.matched)
      val pngBytes = decodeDataUri(png.redirect!!, "image/png")
      val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
      assertTrue(pngBytes.copyOfRange(0, 8).contentEquals(pngMagic))
      val ihdrBuffer = ByteBuffer.wrap(pngBytes, 16, 8).order(ByteOrder.BIG_ENDIAN)
      assertEquals(2, ihdrBuffer.int)
      assertEquals(2, ihdrBuffer.int)
    }
  }

  @Test
  fun `preserves six-element JNI contract across redirect-rule exceptions important missing resources and removeparam`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val rules =
      """
      ||cdn.example.net/sdk.js^${'$'}script,redirect-rule=noopjs
      ||ads.example.com/normal.js^${'$'}script,redirect=noopjs
      @@||ads.example.com/normal.js^${'$'}script
      ||ads.example.com/exc-redirect.js^${'$'}script,redirect=noopjs
      @@||ads.example.com/exc-redirect.js^${'$'}script,redirect=noopjs
      ||ads.example.com/important.js^${'$'}script,redirect=noopjs,important
      @@||ads.example.com/important.js^${'$'}script
      ||ads.example.com/missing.js^${'$'}script,redirect=unknown-resource
      ||params.example.org^${'$'}removeparam=fbclid
      """
        .trimIndent()

    AdBlockBridge.createEngine(rules).use { engine ->
      // 1. $redirect-rule alone does NOT set matched=true even when redirect field is populated
      val redirectRuleOnly =
        engine.checkNetworkRequest(
          url = "https://cdn.example.net/sdk.js",
          sourceUrl = "https://publisher.example.org/",
          requestType = "script",
        )
      assertFalse(redirectRuleOnly.matched)
      assertNull(redirectRuleOnly.matchedFilter)
      assertTrue(redirectRuleOnly.redirect?.startsWith("data:application/javascript;base64,") == true)

      // 2. Normal @@ exception sets matched=false and isException=true
      val normalException =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/normal.js",
          sourceUrl = "https://publisher.example.org/",
          requestType = "script",
        )
      assertFalse(normalException.matched)
      assertTrue(normalException.isException)
      assertNotNull(normalException.exceptionRule)

      // 3. Explicit @@...$redirect=noopjs cancels both blocking and redirect metadata
      val redirectException =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/exc-redirect.js",
          sourceUrl = "https://publisher.example.org/",
          requestType = "script",
        )
      assertFalse(redirectException.matched)
      assertTrue(redirectException.isException)
      assertNull(redirectException.redirect)

      // 4. $important overrides normal @@ exception and returns surrogate redirect
      val importantOverride =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/important.js",
          sourceUrl = "https://publisher.example.org/",
          requestType = "script",
        )
      assertTrue(importantOverride.matched)
      assertTrue(importantOverride.important)
      assertNull(importantOverride.exceptionRule)
      assertTrue(importantOverride.redirect?.startsWith("data:application/javascript;base64,") == true)

      // 5. Missing redirect resource still blocks with redirect=null
      val missingResource =
        engine.checkNetworkRequest(
          url = "https://ads.example.com/missing.js",
          sourceUrl = "https://publisher.example.org/",
          requestType = "script",
        )
      assertTrue(missingResource.matched)
      assertNull(missingResource.redirect)

      // 6. Unmatched request returns NOT_MATCHED
      val unmatched =
        engine.checkNetworkRequest(
          url = "https://www.wikipedia.org/static/app.js",
          sourceUrl = "https://www.wikipedia.org/",
          requestType = "script",
        )
      assertEquals(AdBlockDecision.NOT_MATCHED, unmatched)

      // 7. 6th JNI element (rewrittenUrl) remains intact
      val rewritten =
        engine.checkNetworkRequest(
          url = "https://params.example.org/article?fbclid=12345&id=7",
          sourceUrl = "https://params.example.org/",
          requestType = "document",
        )
      assertFalse(rewritten.matched)
      assertNull(rewritten.redirect)
      assertEquals("https://params.example.org/article?id=7", rewritten.rewrittenUrl)
    }
  }

  @Test
  fun `runtime registers surrogate catalog on both initial initialization and reinitialization`() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val runtime = AdBlockRuntime()
    try {
      assertTrue(
        runtime.initialize(
          rulesText = "||ads.example.com/ima.js^${'$'}script,redirect=noopjs",
          source = EngineRuleSource.CUSTOM,
        )
      )
      val initialDecision =
        runtime.checkNetworkRequest(
          url = "https://ads.example.com/ima.js",
          sourceUrl = "https://news.example.org/",
          requestType = "script",
        )
      assertTrue(initialDecision.matched)
      assertEquals(
        "(function(){})();",
        String(decodeDataUri(initialDecision.redirect!!, "application/javascript"), Charsets.UTF_8),
      )

      runtime.reinitialize(
        rulesText = "||tracker.example.net/pixel.gif^${'$'}image,redirect=1x1-transparent.gif",
        source = EngineRuleSource.CUSTOM,
      )
      val recompiledDecision =
        runtime.checkNetworkRequest(
          url = "https://tracker.example.net/pixel.gif",
          sourceUrl = "https://news.example.org/",
          requestType = "image",
        )
      assertTrue(recompiledDecision.matched)
      val gifBytes = decodeDataUri(recompiledDecision.redirect!!, "image/gif")
      assertEquals("GIF89a", String(gifBytes.copyOfRange(0, 6), Charsets.US_ASCII))
    } finally {
      runtime.shutdown()
    }
  }
}
