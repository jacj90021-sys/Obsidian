package com.example

import com.example.engine.adblock.SurrogateBuildResult
import com.example.engine.adblock.SurrogateResponseBuilder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.system.measureNanoTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SurrogateResponseBuilderTest {

  private companion object {
    const val NOOP_JS_URI = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs="
    const val NOOP_CSS_URI = "data:text/css;base64,Lyogbm9vcCAqLwo="
    const val NOOP_HTML_URI =
      "data:text/html;base64,PCFET0NUWVBFIGh0bWw+PGh0bWw+PGhlYWQ+PG1ldGEgY2hhcnNldD0idXRmLTgiPjwvaGVhZD48Ym9keT48L2JvZHk+PC9odG1sPg=="
    const val NOOP_TXT_URI = "data:text/plain;base64,Cg=="
    const val GIF_1X1_URI =
      "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAICRAEAOw=="
    const val PNG_2X2_URI =
      "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAC0lEQVR42mNgQAcAABIAAeRVjecAAAAASUVORK5CYII="
  }

  @Test
  fun `decodes all six allowlisted surrogate MIME types with accurate bytes encoding and security headers`() {
    val jsRes = SurrogateResponseBuilder.buildFromDataUri(NOOP_JS_URI)
    assertTrue(jsRes is SurrogateBuildResult.Success)
    jsRes as SurrogateBuildResult.Success
    assertEquals("application/javascript", jsRes.mimeType)
    assertEquals("application/javascript", jsRes.response.mimeType)
    assertEquals("UTF-8", jsRes.response.encoding)
    assertEquals(200, jsRes.response.statusCode)
    assertEquals("OK", jsRes.response.reasonPhrase)
    assertEquals("no-store", jsRes.response.responseHeaders["Cache-Control"])
    assertEquals("nosniff", jsRes.response.responseHeaders["X-Content-Type-Options"])
    assertNull(jsRes.response.responseHeaders["Access-Control-Allow-Origin"])
    assertNull(jsRes.response.responseHeaders["Access-Control-Allow-Credentials"])
    assertEquals("(function(){})();", String(jsRes.response.data.readBytes(), Charsets.UTF_8))

    val cssRes = SurrogateResponseBuilder.buildFromDataUri(NOOP_CSS_URI) as SurrogateBuildResult.Success
    assertEquals("text/css", cssRes.response.mimeType)
    assertEquals("UTF-8", cssRes.response.encoding)
    assertEquals("/* noop */\n", String(cssRes.response.data.readBytes(), Charsets.UTF_8))

    val htmlRes = SurrogateResponseBuilder.buildFromDataUri(NOOP_HTML_URI) as SurrogateBuildResult.Success
    assertEquals("text/html", htmlRes.response.mimeType)
    assertEquals("UTF-8", htmlRes.response.encoding)
    assertEquals(
      "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body></body></html>",
      String(htmlRes.response.data.readBytes(), Charsets.UTF_8),
    )

    val txtRes = SurrogateResponseBuilder.buildFromDataUri(NOOP_TXT_URI) as SurrogateBuildResult.Success
    assertEquals("text/plain", txtRes.response.mimeType)
    assertEquals("UTF-8", txtRes.response.encoding)
    assertEquals("\n", String(txtRes.response.data.readBytes(), Charsets.UTF_8))

    val gifRes = SurrogateResponseBuilder.buildFromDataUri(GIF_1X1_URI) as SurrogateBuildResult.Success
    assertEquals("image/gif", gifRes.response.mimeType)
    assertNull(gifRes.response.encoding)
    val gifBytes = gifRes.response.data.readBytes()
    assertArrayEquals(
      Base64.getDecoder().decode(GIF_1X1_URI.substringAfter(";base64,")),
      gifBytes,
    )
    assertEquals("GIF89a", String(gifBytes.copyOfRange(0, 6), Charsets.US_ASCII))
    assertEquals(0x3B.toByte(), gifBytes.last())

    val pngRes = SurrogateResponseBuilder.buildFromDataUri(PNG_2X2_URI) as SurrogateBuildResult.Success
    assertEquals("image/png", pngRes.response.mimeType)
    assertNull(pngRes.response.encoding)
    val pngBytes = pngRes.response.data.readBytes()
    assertArrayEquals(
      Base64.getDecoder().decode(PNG_2X2_URI.substringAfter(";base64,")),
      pngBytes,
    )
    val ihdr = ByteBuffer.wrap(pngBytes, 16, 8).order(ByteOrder.BIG_ENDIAN)
    assertEquals(2, ihdr.int)
    assertEquals(2, ihdr.int)
  }

  @Test
  fun `rejects all malformed unsupported oversized invalid-UTF8 and binary-disguised inputs`() {
    val oversizedEncodedPayload = "A".repeat(SurrogateResponseBuilder.MAX_ENCODED_BASE64_LENGTH + 4)
    val decoded8193Encoded = Base64.getEncoder().encodeToString(ByteArray(SurrogateResponseBuilder.MAX_DECODED_BYTES + 1) { 'x'.code.toByte() })
    val invalidUtf8B64 = Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x80.toByte()))
    val gifB64 = GIF_1X1_URI.substringAfter(";base64,")

    val invalidInputs =
      listOf(
        "null" to null,
        "empty" to "",
        "whitespace_only" to "   ",
        "missing_data_prefix" to "text/plain;base64,Cg==",
        "uppercase_data_prefix" to "DATA:text/plain;base64,Cg==",
        "wrong_scheme_http" to "https://cdn.example.com/noop.js",
        "wrong_scheme_javascript" to "javascript:alert(1)",
        "missing_mime" to "data:;base64,Cg==",
        "unsupported_mime_svg" to "data:image/svg+xml;base64,PHN2Zz48L3N2Zz4=",
        "unsupported_mime_xml" to "data:text/xml;base64,PHg+PC94Pg==",
        "unsupported_mime_json" to "data:application/json;base64,e30=",
        "unsupported_mime_wildcard" to "data:text/*;base64,Cg==",
        "unsupported_mime_any" to "data:*/*;base64,Cg==",
        "missing_base64_marker" to "data:text/plain,hello",
        "non_base64_charset" to "data:text/plain;charset=utf-8,hello",
        "url_safe_base64_dash_underscore" to "data:text/plain;base64,YWJj-Z1_",
        "invalid_base64_whitespace" to "data:text/plain;base64,C g==",
        "invalid_base64_newline" to "data:text/plain;base64,Cg==\n",
        "invalid_base64_symbol" to "data:text/plain;base64,C@==",
        "truncated_base64_len1" to "data:text/plain;base64,C",
        "truncated_base64_len3" to "data:text/plain;base64,Cg=",
        "non_canonical_trailing_pad_bits" to "data:text/plain;base64,Ch==",
        "empty_base64_payload" to "data:application/javascript;base64,",
        "oversized_encoded_payload" to "data:text/plain;base64,$oversizedEncodedPayload",
        "oversized_decoded_payload" to "data:text/plain;base64,$decoded8193Encoded",
        "invalid_utf8_in_js" to "data:application/javascript;base64,$invalidUtf8B64",
        "invalid_utf8_in_css" to "data:text/css;base64,$invalidUtf8B64",
        "invalid_utf8_in_html" to "data:text/html;base64,$invalidUtf8B64",
        "invalid_utf8_in_txt" to "data:text/plain;base64,$invalidUtf8B64",
        "binary_gif_bytes_disguised_as_js" to "data:application/javascript;base64,$gifB64",
        "binary_gif_bytes_disguised_as_text" to "data:text/plain;base64,$gifB64",
        "unexpected_charset_param" to "data:text/plain;charset=utf-8;base64,Cg==",
        "duplicate_semicolon_separator" to "data:text/plain;;base64,Cg==",
        "duplicate_colon_separator" to "data::text/plain;base64,Cg==",
        "uppercase_base64_marker" to "data:text/plain;BASE64,Cg==",
      )

    for ((label, input) in invalidInputs) {
      val result = SurrogateResponseBuilder.buildFromDataUri(input)
      assertTrue("Expected Invalid for $label, got $result", result is SurrogateBuildResult.Invalid)
    }
  }

  @Test
  fun `enforces strict CORS header policy without blind wildcard or credentials`() {
    // Non-CORS and omitted Sec-Fetch-Mode NEVER add Access-Control-Allow-Origin
    val noCors =
      SurrogateResponseBuilder.buildFromDataUri(
        NOOP_JS_URI,
        mapOf("Sec-Fetch-Mode" to "no-cors", "Origin" to "https://news.example.org"),
      ) as SurrogateBuildResult.Success
    assertNull(noCors.response.responseHeaders["Access-Control-Allow-Origin"])
    assertNull(noCors.response.responseHeaders["Access-Control-Allow-Credentials"])
    assertEquals("no-store", noCors.response.responseHeaders["Cache-Control"])
    assertEquals("nosniff", noCors.response.responseHeaders["X-Content-Type-Options"])

    // Valid CORS context echoes exact validated Origin and Vary: Origin
    val validCors =
      SurrogateResponseBuilder.buildFromDataUri(
        NOOP_JS_URI,
        mapOf("sec-fetch-mode" to "cors", "origin" to "https://publisher.example.org:8443"),
      ) as SurrogateBuildResult.Success
    assertEquals(
      "https://publisher.example.org:8443",
      validCors.response.responseHeaders["Access-Control-Allow-Origin"],
    )
    assertEquals("Origin", validCors.response.responseHeaders["Vary"])
    assertNull(validCors.response.responseHeaders["Access-Control-Allow-Credentials"])
    assertEquals("no-store", validCors.response.responseHeaders["Cache-Control"])
    assertEquals("nosniff", validCors.response.responseHeaders["X-Content-Type-Options"])

    // Insufficient / unsafe Origin under Sec-Fetch-Mode: cors fails closed (Invalid)
    val unsafeCorsHeaders =
      listOf(
        mapOf("Sec-Fetch-Mode" to "cors"),
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "null"),
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "*"),
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "javascript:alert(1)"),
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "file://local"),
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "https://evil.example/path"),
        mapOf("Sec-Fetch-Mode" to "cors", "Origin" to "https://user@evil.example"),
      )
    for (headers in unsafeCorsHeaders) {
      val result = SurrogateResponseBuilder.buildFromDataUri(NOOP_JS_URI, headers)
      assertTrue("Expected Invalid for CORS headers $headers", result is SurrogateBuildResult.Invalid)
    }
  }

  @Test
  fun `repeated surrogate decoding produces independent streams with low latency and memory overhead`() {
    // Warm up JIT
    repeat(200) {
      val warm = SurrogateResponseBuilder.buildFromDataUri(NOOP_JS_URI) as SurrogateBuildResult.Success
      warm.response.data.readBytes()
    }

    val first = SurrogateResponseBuilder.buildFromDataUri(PNG_2X2_URI) as SurrogateBuildResult.Success
    val second = SurrogateResponseBuilder.buildFromDataUri(PNG_2X2_URI) as SurrogateBuildResult.Success
    assertNotSame(first.response, second.response)
    assertNotSame(first.response.data, second.response.data)
    assertTrue(first.response.data.readBytes().isNotEmpty())
    assertTrue(second.response.data.readBytes().isNotEmpty())

    val runtimeMem = Runtime.getRuntime()
    System.gc()
    val memBefore = runtimeMem.totalMemory() - runtimeMem.freeMemory()
    val iterations = 2_000
    var decodedBytesTotal = 0L
    val elapsedNs = measureNanoTime {
      repeat(iterations) { idx ->
        val uri = if (idx % 2 == 0) NOOP_JS_URI else PNG_2X2_URI
        val built = SurrogateResponseBuilder.buildFromDataUri(uri) as SurrogateBuildResult.Success
        decodedBytesTotal += built.response.data.readBytes().size
      }
    }
    val memAfter = runtimeMem.totalMemory() - runtimeMem.freeMemory()
    val totalMs = elapsedNs / 1_000_000.0
    val avgMicros = (elapsedNs.toDouble() / iterations) / 1_000.0
    val deltaKb = (memAfter - memBefore) / 1024.0
    println(
      "P13C_SURROGATE_BENCHMARK iterations=$iterations totalMs=%.2f avgMicros=%.2f totalBytes=%d heapDeltaKb=%.1f"
        .format(totalMs, avgMicros, decodedBytesTotal, deltaKb)
    )

    val expectedPerPair =
      "(function(){})();".toByteArray(Charsets.UTF_8).size +
        Base64.getDecoder().decode(PNG_2X2_URI.substringAfter(";base64,")).size
    assertEquals(1_000L * expectedPerPair, decodedBytesTotal)
    assertTrue("Expected 2000 builds under 500 ms, took $totalMs ms", totalMs < 500.0)
  }
}
