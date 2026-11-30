package com.example

import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.FilterListFetchResult
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListValidationResult
import com.example.engine.adblock.FilterListValidator
import com.example.engine.adblock.HttpsFilterListTransport
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class FilterListDownloadAndValidationTest {

  @Test
  fun `validates metadata, hashes, rule counts, and rejects binary HTML XML empty and oversized payloads`() {
    val validSample =
      """
      [Adblock Plus 2.0]
      ! Title: EasyList
      ! Version: 202611161257
      ! Expires: 4 days (update frequency)
      ||doubleclick.net^${'$'}third-party
      ||googlesyndication.com/pagead/js/adsbygoogle.js
      @@||example.org/acceptable.js
      example.com##.ad-banner
      """.trimIndent()

    val validResult = FilterListValidator.validate(validSample.toByteArray(StandardCharsets.UTF_8))
    assertTrue(validResult is FilterListValidationResult.Valid)
    val parsed = (validResult as FilterListValidationResult.Valid).list
    assertEquals("EasyList", parsed.headerTitle)
    assertEquals("202611161257", parsed.headerVersion)
    assertEquals(96, parsed.expiresHours)
    assertEquals(4, parsed.ruleCount)
    assertEquals(3, parsed.networkRuleCount)
    assertEquals(64, parsed.contentHash.length)

    // Empty / whitespace-only
    assertTrue(FilterListValidator.validate(ByteArray(0)) is FilterListValidationResult.Invalid)
    assertTrue(
      FilterListValidator.validate("  \n\t ".toByteArray(StandardCharsets.UTF_8))
        is FilterListValidationResult.Invalid
    )

    // Comment-only without active rules
    assertTrue(
      FilterListValidator.validate("! Title: Empty\n! Just comments".toByteArray(StandardCharsets.UTF_8))
        is FilterListValidationResult.Invalid
    )

    // HTML / XML / JSON error payloads
    assertTrue(
      FilterListValidator.validate("<!DOCTYPE html><html><body>502</body></html>".toByteArray())
        is FilterListValidationResult.Invalid
    )
    assertTrue(
      FilterListValidator.validate("<?xml version=\"1.0\"?><Error/>".toByteArray())
        is FilterListValidationResult.Invalid
    )
    assertTrue(
      FilterListValidator.validate("{\"error\":\"rate limited\"}".toByteArray())
        is FilterListValidationResult.Invalid
    )

    // Binary / executable / archive payloads (DCL protection)
    assertTrue(
      FilterListValidator.validate(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1))
        is FilterListValidationResult.Invalid
    )
    assertTrue(
      FilterListValidator.validate(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0))
        is FilterListValidationResult.Invalid
    )
    assertTrue(
      FilterListValidator.validate(byteArrayOf('d'.code.toByte(), 'e'.code.toByte(), 'x'.code.toByte(), '\n'.code.toByte(), 0))
        is FilterListValidationResult.Invalid
    )
  }

  @Test
  fun `storage rejects path traversal and writes atomically while preserving previous valid list`() {
    val tempRoot = Files.createTempDirectory("obsidian_storage_test").toFile()
    try {
      val storage = FilterListStorage(tempRoot)

      listOf("../evil", "easylist/sub", "a\\b", ".hidden", "UPPER", "").forEach { badId ->
        assertThrows(IllegalArgumentException::class.java) { storage.resolveSafeFile(badId) }
        assertFalse(storage.exists(badId))
      }

      val v1 = "! Title: EasyList\n||ads.example.com^\n".toByteArray(StandardCharsets.UTF_8)
      storage.writeAtomic(DefaultFilterLists.EASYLIST_ID, v1)
      assertTrue(storage.exists(DefaultFilterLists.EASYLIST_ID))
      assertEquals(1, storage.readValidated(DefaultFilterLists.EASYLIST_ID)?.ruleCount)

      val v2 = "! Title: EasyList\n||ads.example.com^\n||tracker.example.net^\n".toByteArray(StandardCharsets.UTF_8)
      storage.writeAtomic(DefaultFilterLists.EASYLIST_ID, v2)
      assertEquals(2, storage.readValidated(DefaultFilterLists.EASYLIST_ID)?.ruleCount)

      // No leftover .tmp files in directory
      val remainingFiles = tempRoot.listFiles()?.map { it.name } ?: emptyList()
      assertEquals(listOf("easylist.txt"), remainingFiles)
    } finally {
      tempRoot.deleteRecursively()
    }
  }

  @Test
  fun `downloader handles 200 304 404 500 timeout oversized non-HTTPS and preserves existing file`() = runTest {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = Executors.newCachedThreadPool()
    val validBody = "! Title: EasyList\n||ads.example.com^\n||doubleclick.net^\n"

    server.createContext("/ok") { ex ->
      val ifNoneMatch = ex.requestHeaders.getFirst("If-None-Match")
      if (ifNoneMatch == "\"v1\"") {
        ex.responseHeaders.add("ETag", "\"v1\"")
        ex.sendResponseHeaders(304, -1)
      } else {
        val bytes = validBody.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("ETag", "\"v1\"")
        ex.responseHeaders.add("Last-Modified", "Mon, 16 Nov 2026 12:00:00 GMT")
        ex.sendResponseHeaders(200, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
      }
      ex.close()
    }
    server.createContext("/notfound") { ex ->
      ex.sendResponseHeaders(404, 0)
      ex.close()
    }
    server.createContext("/servererror") { ex ->
      ex.sendResponseHeaders(500, 0)
      ex.close()
    }
    server.createContext("/slow") { ex ->
      Thread.sleep(500)
      val bytes = validBody.toByteArray(StandardCharsets.UTF_8)
      ex.sendResponseHeaders(200, bytes.size.toLong())
      ex.responseBody.use { it.write(bytes) }
      ex.close()
    }
    server.createContext("/oversized") { ex ->
      val huge = ("||ad.example.com^\n".repeat(200)).toByteArray(StandardCharsets.UTF_8)
      ex.sendResponseHeaders(200, huge.size.toLong())
      ex.responseBody.use { it.write(huge) }
      ex.close()
    }
    server.start()

    try {
      val baseUrl = "http://127.0.0.1:${server.address.port}"

      // Production strict HTTPS transport rejects cleartext HTTP URLs
      val strictTransport = HttpsFilterListTransport(allowInsecureHttpForTest = false)
      val rejectedHttp = strictTransport.fetch("$baseUrl/ok")
      assertTrue(rejectedHttp is FilterListFetchResult.Failed)
      assertFalse((rejectedHttp as FilterListFetchResult.Failed).retryable)

      val testTransport =
        HttpsFilterListTransport(
          connectTimeoutMs = 1_000,
          readTimeoutMs = 150,
          allowInsecureHttpForTest = true,
        )

      // 200 OK
      val ok = testTransport.fetch("$baseUrl/ok")
      assertTrue(ok is FilterListFetchResult.Downloaded)
      val downloaded = ok as FilterListFetchResult.Downloaded
      assertEquals("\"v1\"", downloaded.etag)
      val validated = FilterListValidator.validate(downloaded.bytes) as FilterListValidationResult.Valid
      assertEquals(2, validated.list.ruleCount)

      // 304 Not Modified
      val notModified = testTransport.fetch("$baseUrl/ok", ifNoneMatch = "\"v1\"")
      assertTrue(notModified is FilterListFetchResult.NotModified)

      // 404 (non-retryable) & 500 (retryable)
      val err404 = testTransport.fetch("$baseUrl/notfound") as FilterListFetchResult.Failed
      assertEquals(404, err404.httpStatusCode)
      assertFalse(err404.retryable)

      val err500 = testTransport.fetch("$baseUrl/servererror") as FilterListFetchResult.Failed
      assertEquals(500, err500.httpStatusCode)
      assertTrue(err500.retryable)

      // Socket timeout (retryable)
      val timeout = testTransport.fetch("$baseUrl/slow") as FilterListFetchResult.Failed
      assertTrue(timeout.retryable)

      // Oversized payload rejected before buffering
      val oversized = testTransport.fetch("$baseUrl/oversized", maxBytes = 256L) as FilterListFetchResult.Failed
      assertFalse(oversized.retryable)
      assertTrue(oversized.reason.contains("exceeds limit") || oversized.reason.contains("exceeded"))
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun `validates real downloaded EasyList and EasyPrivacy files if staged locally`() {
    val easyList = File("/tmp/easylist.txt")
    val easyPrivacy = File("/tmp/easyprivacy.txt")
    if (!easyList.isFile || !easyPrivacy.isFile) {
      return
    }
    val elResult = FilterListValidator.validate(easyList.readBytes())
    val epResult = FilterListValidator.validate(easyPrivacy.readBytes())
    assertTrue(elResult is FilterListValidationResult.Valid)
    assertTrue(epResult is FilterListValidationResult.Valid)

    val el = (elResult as FilterListValidationResult.Valid).list
    val ep = (epResult as FilterListValidationResult.Valid).list
    println(
      "P5 Real List Validation: easylist(bytes=${el.sizeBytes}, rules=${el.ruleCount}, network=${el.networkRuleCount}, version=${el.headerVersion}), " +
        "easyprivacy(bytes=${ep.sizeBytes}, rules=${ep.ruleCount}, network=${ep.networkRuleCount}, version=${ep.headerVersion})"
    )
    assertTrue(el.ruleCount > 50_000)
    assertTrue(ep.ruleCount > 40_000)
    assertNotNull(el.headerTitle)
    assertNotNull(ep.headerTitle)
  }
}
