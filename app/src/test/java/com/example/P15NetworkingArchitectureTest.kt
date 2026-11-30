package com.example

import android.net.Uri
import android.webkit.WebResourceRequest
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CookieStoreBridge
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.HttpUrlConnectionSubresourceTransport
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.ServiceWorkerControllerBridge
import com.example.engine.adblock.ServiceWorkerRequestInterceptor
import com.example.engine.adblock.SubresourceTransport
import com.example.engine.adblock.SubresourceTransportRequest
import com.example.engine.adblock.SubresourceTransportResult
import com.example.engine.adblock.WebViewRequestInterceptor
import com.example.engine.adblock.WebViewRequestInterceptor.EvaluationOutcome
import com.example.engine.adblock.WebViewRequestInterceptor.RequestInterceptionDecision
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P15NetworkingArchitectureTest {

  private data class RecordedRequest(
    val method: String,
    val uri: String,
    val headers: Map<String, List<String>>,
  ) {
    fun firstHeaderIgnoreCase(name: String): String? {
      for ((k, v) in headers) {
        if (k.equals(name, ignoreCase = true)) {
          return v.firstOrNull()
        }
      }
      return null
    }
  }

  private class InMemoryCookieStore : CookieStoreBridge {
    private val store = LinkedHashMap<String, MutableMap<String, String>>()

    @Synchronized
    override fun getCookie(url: String): String? {
      val host = Uri.parse(url).host?.lowercase(Locale.US) ?: return null
      val map = store[host] ?: return null
      if (map.isEmpty()) return null
      return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    @Synchronized
    override fun setCookie(url: String, setCookieHeader: String) {
      val host = Uri.parse(url).host?.lowercase(Locale.US) ?: return
      val pair = setCookieHeader.substringBefore(';').trim()
      val eq = pair.indexOf('=')
      if (eq <= 0) return
      val name = pair.substring(0, eq).trim()
      val value = pair.substring(eq + 1).trim()
      val hostCookies = store.getOrPut(host) { LinkedHashMap() }
      hostCookies[name] = value
    }

    @Synchronized
    fun snapshotCookiesForHost(host: String): Map<String, String> =
      store[host.lowercase(Locale.US)]?.toMap() ?: emptyMap()
  }

  private class FakeWebResourceRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean = false,
    private val redirect: Boolean = false,
    private val httpMethod: String = "GET",
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)

    override fun isForMainFrame(): Boolean = mainFrame

    override fun isRedirect(): Boolean = redirect

    override fun hasGesture(): Boolean = false

    override fun getMethod(): String = httpMethod

    override fun getRequestHeaders(): Map<String, String> = headers
  }

  private class RecordingServiceWorkerBridge : ServiceWorkerControllerBridge {
    override val isServiceWorkerSupported: Boolean = true
    var registeredClient: androidx.webkit.ServiceWorkerClientCompat? = null

    override fun setServiceWorkerClient(client: androidx.webkit.ServiceWorkerClientCompat) {
      registeredClient = client
    }
  }

  private val startedServers = mutableListOf<HttpServer>()

  @After
  fun tearDown() {
    startedServers.forEach { server ->
      runCatching { server.stop(0) }
    }
    startedServers.clear()
    ServiceWorkerRequestInterceptor.resetForTest()
  }

  private fun startLocalHttpServer(
    recorded: CopyOnWriteArrayList<RecordedRequest>,
    handler: (com.sun.net.httpserver.HttpExchange) -> Unit,
  ): HttpServer {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    server.executor = Executors.newCachedThreadPool()
    server.createContext("/") { exchange ->
      val headerCopy = LinkedHashMap<String, List<String>>()
      for ((k, v) in exchange.requestHeaders) {
        headerCopy[k] = v.toList()
      }
      recorded.add(
        RecordedRequest(
          method = exchange.requestMethod,
          uri = exchange.requestURI.toString(),
          headers = headerCopy,
        ),
      )
      handler(exchange)
    }
    server.start()
    startedServers.add(server)
    return server
  }

  private fun startLocalHttpsServer(
    recorded: CopyOnWriteArrayList<RecordedRequest>,
    handler: (com.sun.net.httpserver.HttpExchange) -> Unit,
  ): Pair<HttpsServer, SSLContext> {
    val tempDir = Files.createTempDirectory("obsidian-p15-tls").toFile()
    val keystoreFile = File(tempDir, "test-localhost.p12")
    val password = "changeit"
    val keytoolPath = File(System.getProperty("java.home"), "bin/keytool").absolutePath
    val process =
      ProcessBuilder(
        keytoolPath,
        "-genkeypair",
        "-alias",
        "obsidian-test",
        "-keyalg",
        "RSA",
        "-keysize",
        "2048",
        "-validity",
        "2",
        "-storetype",
        "PKCS12",
        "-keystore",
        keystoreFile.absolutePath,
        "-storepass",
        password,
        "-keypass",
        password,
        "-dname",
        "CN=127.0.0.1, O=ObsidianTest",
        "-ext",
        "SAN=IP:127.0.0.1",
      ).redirectErrorStream(true).start()
    val exited = process.waitFor(20, TimeUnit.SECONDS)
    val toolOut = process.inputStream.bufferedReader().readText()
    assertTrue("keytool must succeed: $toolOut", exited && process.exitValue() == 0)

    val ks = KeyStore.getInstance("PKCS12")
    keystoreFile.inputStream().use { ks.load(it, password.toCharArray()) }
    tempDir.deleteRecursively()

    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    kmf.init(ks, password.toCharArray())
    val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    tmf.init(ks)

    val sslContext = SSLContext.getInstance("TLS")
    sslContext.init(kmf.keyManagers, tmf.trustManagers, null)

    val server = HttpsServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
    server.httpsConfigurator = HttpsConfigurator(sslContext)
    server.executor = Executors.newCachedThreadPool()
    server.createContext("/") { exchange ->
      val headerCopy = LinkedHashMap<String, List<String>>()
      for ((k, v) in exchange.requestHeaders) {
        headerCopy[k] = v.toList()
      }
      recorded.add(
        RecordedRequest(
          method = exchange.requestMethod,
          uri = exchange.requestURI.toString(),
          headers = headerCopy,
        ),
      )
      handler(exchange)
    }
    server.start()
    startedServers.add(server)
    return server to sslContext
  }

  private fun rewriteDecision(
    originalUrl: String,
    rewrittenUrl: String,
    sourceUrl: String = originalUrl,
    requestType: String = "script",
    removedParamCount: Int = 1,
  ): RequestInterceptionDecision.Rewrite {
    val decision =
      AdBlockDecision(
        matched = false,
        important = false,
        matchedFilter = "||127.0.0.1^\$removeparam",
        exceptionRule = null,
        redirect = null,
        rewrittenUrl = rewrittenUrl,
      )
    return WebViewRequestInterceptor.resolveInterceptionDecision(
      decision = decision,
      originalUrl = originalUrl,
      requestType = requestType,
      sourceUrl = sourceUrl,
      partyRelationship = PartyRelationship.FIRST_PARTY,
    ) as RequestInterceptionDecision.Rewrite
  }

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
  fun testA_urlRewritingTransmitsOnlyStrippedUrlToRealEndpoint() {
    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    val server =
      startLocalHttpServer(recorded) { exchange ->
        val body = "{\"ok\":true,\"uri\":\"${exchange.requestURI}\"}".toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.responseHeaders.add("X-Served-Uri", exchange.requestURI.toString())
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
    val port = server.address.port
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())

    // 1. Single removed parameter
    val orig1 = "http://127.0.0.1:$port/resource?utm_source=google&id=45"
    val rew1 = "http://127.0.0.1:$port/resource?id=45"
    val resp1 =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(orig1, rew1, sourceUrl = "http://127.0.0.1:$port/article.html"),
        requestUrl = orig1,
        isForMainFrame = false,
        method = "GET",
        topLevelPageUrl = "http://127.0.0.1:$port/article.html",
        transport = transport,
      )!!
    assertEquals(200, resp1.statusCode)
    assertEquals("application/json", resp1.mimeType)
    assertEquals("utf-8", resp1.encoding)
    val body1 = resp1.data.use { String(it.readBytes(), Charsets.UTF_8) }
    assertEquals("{\"ok\":true,\"uri\":\"/resource?id=45\"}", body1)

    // 2. Multiple removed parameters
    val orig2 = "http://127.0.0.1:$port/resource?utm_source=google&fbclid=xyz&id=45&gclid=abc"
    val rew2 = "http://127.0.0.1:$port/resource?id=45"
    val resp2 =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision =
          rewriteDecision(
            orig2,
            rew2,
            sourceUrl = "http://127.0.0.1:$port/article.html",
            removedParamCount = 3,
          ),
        requestUrl = orig2,
        isForMainFrame = false,
        method = "GET",
        topLevelPageUrl = "http://127.0.0.1:$port/article.html",
        transport = transport,
      )!!
    assertEquals(200, resp2.statusCode)
    val body2 = resp2.data.use { String(it.readBytes(), Charsets.UTF_8) }
    assertEquals("{\"ok\":true,\"uri\":\"/resource?id=45\"}", body2)

    // 3. All query parameters stripped
    val orig3 = "http://127.0.0.1:$port/clean?utm_source=google"
    val rew3 = "http://127.0.0.1:$port/clean"
    val resp3 =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(orig3, rew3, sourceUrl = "http://127.0.0.1:$port/article.html"),
        requestUrl = orig3,
        isForMainFrame = false,
        method = "GET",
        topLevelPageUrl = "http://127.0.0.1:$port/article.html",
        transport = transport,
      )!!
    assertEquals(200, resp3.statusCode)
    resp3.data.use { it.readBytes() }

    assertEquals(listOf("/resource?id=45", "/resource?id=45", "/clean"), recorded.map { it.uri })
    assertTrue(
      recorded.none {
        it.uri.contains("utm_source") || it.uri.contains("fbclid") || it.uri.contains("gclid")
      },
    )
  }

  @Test
  fun testB_blockedImportantAndSurrogateRequestsNeverContactEndpoint() {
    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    val server =
      startLocalHttpServer(recorded) { exchange ->
        val body = "SHOULD_NOT_BE_REACHED".toByteArray(Charsets.UTF_8)
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
    val port = server.address.port
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())

    // 1. Standard blocked request
    val blockedUrl = "http://127.0.0.1:$port/tracker.js?utm_source=1"
    val blockDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision = AdBlockDecision(matched = true, matchedFilter = "||127.0.0.1/tracker.js"),
        originalUrl = blockedUrl,
        requestType = "script",
        sourceUrl = "http://127.0.0.1:$port/",
      ) as RequestInterceptionDecision.Block
    val blockResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = blockDecision,
        requestUrl = blockedUrl,
        isForMainFrame = false,
        transport = transport,
      )!!
    assertEquals(200, blockResp.statusCode)
    assertEquals("application/javascript", blockResp.mimeType)
    assertArrayEquals(ByteArray(0), blockResp.data.readBytes())

    // 2. $important block overriding rewrittenUrl
    val importantDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = true,
            important = true,
            matchedFilter = "||127.0.0.1/pixel\$important",
            rewrittenUrl = "http://127.0.0.1:$port/pixel?id=1",
          ),
        originalUrl = "http://127.0.0.1:$port/pixel?utm=1&id=1",
        requestType = "image",
        sourceUrl = "http://127.0.0.1:$port/",
      ) as RequestInterceptionDecision.Block
    assertFalse(importantDecision.isSurrogate)
    WebViewRequestInterceptor.executeInterceptionDecision(
      decision = importantDecision,
      requestUrl = "http://127.0.0.1:$port/pixel?utm=1&id=1",
      isForMainFrame = false,
      transport = transport,
    )!!

    // 3. $redirect=noopjs surrogate
    val surrogateUrl = "http://127.0.0.1:$port/ima3.js"
    val surrogateDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = true,
            matchedFilter = "||127.0.0.1/ima3.js\$redirect=noopjs",
            redirect = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs=",
          ),
        originalUrl = surrogateUrl,
        requestType = "script",
        sourceUrl = "http://127.0.0.1:$port/",
      ) as RequestInterceptionDecision.Block
    assertTrue(surrogateDecision.isSurrogate)
    val surrogateResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = surrogateDecision,
        requestUrl = surrogateUrl,
        isForMainFrame = false,
        transport = transport,
      )!!
    assertEquals("(function(){})();", String(surrogateResp.data.readBytes(), Charsets.UTF_8))

    assertTrue("Blocked and surrogate requests must never contact endpoint", recorded.isEmpty())
  }

  @Test
  fun testC_normalAllowedAndUnsupportedMethodsStayOnNativeWebViewWithoutProxying() {
    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    val server =
      startLocalHttpServer(recorded) { exchange ->
        val body = "native:${exchange.requestURI}".toByteArray(Charsets.UTF_8)
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
    val port = server.address.port
    val proxyCallCount = AtomicInteger(0)
    val sentinelTransport =
      object : SubresourceTransport {
        override fun execute(request: SubresourceTransportRequest): SubresourceTransportResult {
          proxyCallCount.incrementAndGet()
          error("Should never be invoked for Allow / main-frame / POST / WebSocket")
        }
      }

    // 1. Unmatched Allow decision -> returns null (native WebView handles directly)
    val allowDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision = AdBlockDecision.NOT_MATCHED,
        originalUrl = "http://127.0.0.1:$port/normal?utm_source=google&id=45",
        requestType = "xhr",
      )
    assertNull(
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = allowDecision,
        requestUrl = "http://127.0.0.1:$port/normal?utm_source=google&id=45",
        isForMainFrame = false,
        transport = sentinelTransport,
      ),
    )

    // 2. Normal @@ exception suppressing rewrite -> returns null
    val excDecision =
      WebViewRequestInterceptor.resolveInterceptionDecision(
        decision =
          AdBlockDecision(
            matched = false,
            exceptionRule = "@@||127.0.0.1/normal",
            rewrittenUrl = "http://127.0.0.1:$port/normal?id=45",
          ),
        originalUrl = "http://127.0.0.1:$port/normal?utm_source=google&id=45",
        requestType = "xhr",
      )
    assertNull(
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = excDecision,
        requestUrl = "http://127.0.0.1:$port/normal?utm_source=google&id=45",
        isForMainFrame = false,
        transport = sentinelTransport,
      ),
    )

    // 3. Even if Rewrite decision passed, main-frame, POST/PUT, and WebSocket bypass custom transport
    val sampleRewrite =
      rewriteDecision(
        originalUrl = "http://127.0.0.1:$port/api?utm_source=1&id=9",
        rewrittenUrl = "http://127.0.0.1:$port/api?id=9",
      )
    assertNull(
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = sampleRewrite,
        requestUrl = "http://127.0.0.1:$port/api?utm_source=1&id=9",
        isForMainFrame = true,
        transport = sentinelTransport,
      ),
    )
    assertNull(
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = sampleRewrite,
        requestUrl = "http://127.0.0.1:$port/api?utm_source=1&id=9",
        isForMainFrame = false,
        method = "POST",
        transport = sentinelTransport,
      ),
    )
    assertNull(
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = sampleRewrite,
        requestUrl = "http://127.0.0.1:$port/api?utm_source=1&id=9",
        isForMainFrame = false,
        method = "GET",
        headers = mapOf("Upgrade" to "websocket", "Sec-WebSocket-Key" to "dGhlIHNhbXBsZSBub25jZQ=="),
        transport = sentinelTransport,
      ),
    )
    assertEquals(0, proxyCallCount.get())

    // Simulate WebView natively fetching unrewritten normal URL directly
    val conn =
      java.net.URL("http://127.0.0.1:$port/normal?utm_source=google&id=45").openConnection()
        as java.net.HttpURLConnection
    val nativeBody = conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    conn.disconnect()
    assertEquals("native:/normal?utm_source=google&id=45", nativeBody)
    assertEquals(listOf("/normal?utm_source=google&id=45"), recorded.map { it.uri })
  }

  @Test
  fun testD_cookiesThirdPartyPolicyAndOriginScopedAuthorization() {
    val crossRecorded = CopyOnWriteArrayList<RecordedRequest>()
    val crossServer =
      startLocalHttpServer(crossRecorded) { exchange ->
        val body = "cross-origin-ok".toByteArray(Charsets.UTF_8)
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }
    val crossPort = crossServer.address.port

    val primaryRecorded = CopyOnWriteArrayList<RecordedRequest>()
    val primaryServer =
      startLocalHttpServer(primaryRecorded) { exchange ->
        if (exchange.requestURI.path == "/redirect-cross") {
          exchange.responseHeaders.add("Location", "http://127.0.0.1:$crossPort/final")
          exchange.sendResponseHeaders(302, -1)
          exchange.close()
        } else {
          exchange.responseHeaders.add("Set-Cookie", "pref=dark; Path=/; HttpOnly")
          exchange.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
          val body = "cookie-ok".toByteArray(Charsets.UTF_8)
          exchange.sendResponseHeaders(200, body.size.toLong())
          exchange.responseBody.use { it.write(body) }
        }
      }
    val primaryPort = primaryServer.address.port

    val cookieStore = InMemoryCookieStore()
    cookieStore.setCookie("http://127.0.0.1:$primaryPort/", "session=firstparty")
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = cookieStore)

    // 1. First-party request preserves Cookie & Authorization, persists Set-Cookie, strips Set-Cookie from WebResourceResponse
    val origFp = "http://127.0.0.1:$primaryPort/api?utm_source=x&item=1"
    val rewFp = "http://127.0.0.1:$primaryPort/api?item=1"
    val fpResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(origFp, rewFp, sourceUrl = "http://127.0.0.1:$primaryPort/home"),
        requestUrl = origFp,
        isForMainFrame = false,
        headers = mapOf("Authorization" to "Bearer secret-tok"),
        topLevelPageUrl = "http://127.0.0.1:$primaryPort/home",
        transport = transport,
        thirdPartyCookiePolicy = { false },
      )!!
    assertEquals("cookie-ok", String(fpResp.data.readBytes(), Charsets.UTF_8))
    assertNull("Set-Cookie must not leak into WebResourceResponse headers", fpResp.responseHeaders["Set-Cookie"])
    assertEquals("session=firstparty", primaryRecorded[0].firstHeaderIgnoreCase("Cookie"))
    assertEquals("Bearer secret-tok", primaryRecorded[0].firstHeaderIgnoreCase("Authorization"))
    assertEquals("dark", cookieStore.snapshotCookiesForHost("127.0.0.1")["pref"])

    // 2. Third-party blocked by default (P13-B): neither sends Cookie nor persists Set-Cookie
    val tpStore = InMemoryCookieStore()
    tpStore.setCookie("http://127.0.0.1:$primaryPort/", "tracker_id=abc")
    val tpTransport = HttpUrlConnectionSubresourceTransport(cookieStore = tpStore)
    val tpOrig = "http://127.0.0.1:$primaryPort/pixel?fbclid=123&id=9"
    val tpRew = "http://127.0.0.1:$primaryPort/pixel?id=9"
    val tpBlockedResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(tpOrig, tpRew, sourceUrl = "https://publisher.example.org/news"),
        requestUrl = tpOrig,
        isForMainFrame = false,
        topLevelPageUrl = "https://publisher.example.org/news",
        transport = tpTransport,
        thirdPartyCookiePolicy = { false },
      )!!
    tpBlockedResp.data.readBytes()
    assertNull(primaryRecorded[1].firstHeaderIgnoreCase("Cookie"))
    assertNull(tpStore.snapshotCookiesForHost("127.0.0.1")["pref"])

    // 3. Third-party explicitly permitted for publisher: sends Cookie & persists Set-Cookie
    val tpAllowedResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(tpOrig, tpRew, sourceUrl = "https://publisher.example.org/news"),
        requestUrl = tpOrig,
        isForMainFrame = false,
        topLevelPageUrl = "https://publisher.example.org/news",
        transport = tpTransport,
        thirdPartyCookiePolicy = { page -> page == "https://publisher.example.org/news" },
      )!!
    tpAllowedResp.data.readBytes()
    assertEquals("tracker_id=abc", primaryRecorded[2].firstHeaderIgnoreCase("Cookie"))
    assertEquals("dark", tpStore.snapshotCookiesForHost("127.0.0.1")["pref"])

    // 4. Cross-origin redirect strips Authorization on hop 2 (different port = different origin)
    val redirOrig = "http://127.0.0.1:$primaryPort/redirect-cross?utm_source=1"
    val redirRew = "http://127.0.0.1:$primaryPort/redirect-cross"
    val crossResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(redirOrig, redirRew, sourceUrl = "http://127.0.0.1:$primaryPort/home"),
        requestUrl = redirOrig,
        isForMainFrame = false,
        headers = mapOf("Authorization" to "Bearer cross-secret"),
        topLevelPageUrl = "http://127.0.0.1:$primaryPort/home",
        transport = transport,
        thirdPartyCookiePolicy = { false },
      )!!
    assertEquals("cross-origin-ok", String(crossResp.data.readBytes(), Charsets.UTF_8))
    assertEquals("Bearer cross-secret", primaryRecorded[3].firstHeaderIgnoreCase("Authorization"))
    assertNull("Authorization MUST be stripped across origins", crossRecorded[0].firstHeaderIgnoreCase("Authorization"))
  }

  @Test
  fun testE_largeChunkedResponseStreamsIncrementallyWithoutFullBodyBuffering() {
    val firstPhaseSent = CountDownLatch(1)
    val releaseSecondPhase = CountDownLatch(1)
    val chunkSize = 64 * 1024
    val firstChunks = 4 // 256 KiB
    val secondChunks = 16 // 1024 KiB (total 1.25 MiB)
    val totalExpectedBytes = (firstChunks + secondChunks) * chunkSize

    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    val server =
      startLocalHttpServer(recorded) { exchange ->
        exchange.responseHeaders.add("Content-Type", "application/octet-stream")
        exchange.sendResponseHeaders(200, 0) // chunked transfer encoding
        exchange.responseBody.use { out ->
          val chunk = ByteArray(chunkSize)
          for (c in 0 until firstChunks) {
            chunk.fill((c % 251).toByte())
            out.write(chunk)
            out.flush()
          }
          firstPhaseSent.countDown()
          releaseSecondPhase.await(10, TimeUnit.SECONDS)
          for (c in firstChunks until firstChunks + secondChunks) {
            chunk.fill((c % 251).toByte())
            out.write(chunk)
          }
          out.flush()
        }
      }
    val port = server.address.port
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())

    val orig = "http://127.0.0.1:$port/large.bin?utm_source=email"
    val rew = "http://127.0.0.1:$port/large.bin"
    val resp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(orig, rew, sourceUrl = "http://127.0.0.1:$port/"),
        requestUrl = orig,
        isForMainFrame = false,
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = transport,
      )!!

    // Crucial streaming proof: execute() MUST return WebResourceResponse before server sends Phase 2!
    assertTrue("First chunks sent", firstPhaseSent.await(5, TimeUnit.SECONDS))
    assertEquals(1L, releaseSecondPhase.count)

    val stream = resp.data
    val readBuf = ByteArray(8192)
    var totalRead = 0
    // Read initial 64 KiB incrementally while Phase 2 is still gated.
    while (totalRead < 64 * 1024) {
      val n = stream.read(readBuf)
      assertTrue(n > 0)
      totalRead += n
    }
    assertEquals(1L, releaseSecondPhase.count)

    // Now unblock remaining chunks and stream through to EOF.
    releaseSecondPhase.countDown()
    stream.use { s ->
      while (true) {
        val n = s.read(readBuf)
        if (n < 0) break
        for (i in 0 until n) {
          val globalIdx = totalRead + i
          val expectedByte = ((globalIdx / chunkSize) % 251).toByte()
          assertEquals("Byte mismatch at offset $globalIdx", expectedByte, readBuf[i])
        }
        totalRead += n
      }
    }
    assertEquals(totalExpectedBytes, totalRead)
  }

  @Test
  fun testF_redirectChainHopRewritesBlockedHopsAndLoopProtection() {
    val blockedServerHits = CopyOnWriteArrayList<RecordedRequest>()
    val blockedServer =
      startLocalHttpServer(blockedServerHits) { exchange ->
        val body = "SHOULD_NOT_REACH_BLOCKED_HOP".toByteArray(Charsets.UTF_8)
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }

    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    lateinit var serverRef: HttpServer
    serverRef =
      startLocalHttpServer(recorded) { exchange ->
        when (exchange.requestURI.path) {
          "/hop1" -> {
            exchange.responseHeaders.add(
              "Location",
              "/hop2?fbclid=drop&keep=2",
            )
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
          }
          "/hop2" -> {
            val body = "hop2:${exchange.requestURI}".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
          }
          "/to-blocked" -> {
            exchange.responseHeaders.add(
              "Location",
              "http://127.0.0.1:${blockedServer.address.port}/ad.js",
            )
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
          }
          "/loop" -> {
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${serverRef.address.port}/loop")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
          }
          else -> {
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
          }
        }
      }
    val port = serverRef.address.port
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())

    // 1. Hop 2 stripped by $removeparam evaluator -> server receives /hop2?keep=2 ONLY
    val orig1 = "http://127.0.0.1:$port/hop1?utm_source=a&id=1"
    val rew1 = "http://127.0.0.1:$port/hop1?id=1"
    val resp1 =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(orig1, rew1, sourceUrl = "http://127.0.0.1:$port/"),
        requestUrl = orig1,
        isForMainFrame = false,
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = transport,
        redirectHopEvaluator = { hopUrl, _ ->
          if (hopUrl.contains("/hop2") && hopUrl.contains("fbclid=drop")) {
            rewriteDecision(hopUrl, "http://127.0.0.1:$port/hop2?keep=2")
          } else {
            RequestInterceptionDecision.Allow(null)
          }
        },
      )!!
    assertEquals("hop2:/hop2?keep=2", String(resp1.data.readBytes(), Charsets.UTF_8))
    assertEquals(listOf("/hop1?id=1", "/hop2?keep=2"), recorded.map { it.uri })

    // 2. Redirect hop matched by surrogate block never contacts blockedServer
    val toBlockedOrig = "http://127.0.0.1:$port/to-blocked?utm=1"
    val toBlockedRew = "http://127.0.0.1:$port/to-blocked"
    val blockedHopResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(toBlockedOrig, toBlockedRew, sourceUrl = "http://127.0.0.1:$port/"),
        requestUrl = toBlockedOrig,
        isForMainFrame = false,
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = transport,
        redirectHopEvaluator = { hopUrl, _ ->
          WebViewRequestInterceptor.resolveInterceptionDecision(
            decision =
              AdBlockDecision(
                matched = true,
                matchedFilter = "||127.0.0.1/ad.js\$redirect=noopjs",
                redirect = "data:application/javascript;base64,KGZ1bmN0aW9uKCl7fSkoKTs=",
              ),
            originalUrl = hopUrl,
            requestType = "script",
          )
        },
      )!!
    assertEquals("(function(){})();", String(blockedHopResp.data.readBytes(), Charsets.UTF_8))
    assertTrue("Blocked redirect target must not be contacted", blockedServerHits.isEmpty())

    // 3. Exceeding maxRedirects fails closed with 508
    val limitedTransport =
      HttpUrlConnectionSubresourceTransport(
        cookieStore = InMemoryCookieStore(),
        maxRedirects = 2,
      )
    val loopOrig = "http://127.0.0.1:$port/loop?utm=1"
    val loopRew = "http://127.0.0.1:$port/loop"
    val loopResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(loopOrig, loopRew, sourceUrl = "http://127.0.0.1:$port/"),
        requestUrl = loopOrig,
        isForMainFrame = false,
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = limitedTransport,
      )!!
    assertEquals(508, loopResp.statusCode)
    assertArrayEquals(ByteArray(0), loopResp.data.readBytes())
  }

  @Test
  fun testG_realTlsVerificationHttpsDowngradeRejectionAndFailureFailClosed() {
    val plainHits = CopyOnWriteArrayList<RecordedRequest>()
    val plainServer =
      startLocalHttpServer(plainHits) { exchange ->
        val body = "INSECURE_HTTP_DOWNGRADE".toByteArray(Charsets.UTF_8)
        exchange.sendResponseHeaders(200, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
      }

    val httpsHits = CopyOnWriteArrayList<RecordedRequest>()
    val (httpsServer, testSslContext) =
      startLocalHttpsServer(httpsHits) { exchange ->
        if (exchange.requestURI.path == "/downgrade") {
          exchange.responseHeaders.add(
            "Location",
            "http://127.0.0.1:${plainServer.address.port}/plain",
          )
          exchange.sendResponseHeaders(302, -1)
          exchange.close()
        } else {
          val body = "tls-ok:${exchange.requestURI}".toByteArray(Charsets.UTF_8)
          exchange.responseHeaders.add("Content-Type", "application/javascript")
          exchange.sendResponseHeaders(200, body.size.toLong())
          exchange.responseBody.use { it.write(body) }
        }
      }
    val tlsPort = httpsServer.address.port

    // 1. Valid TLS with test trust store succeeds
    val trustedTransport =
      HttpUrlConnectionSubresourceTransport(
        cookieStore = InMemoryCookieStore(),
        sslSocketFactory = testSslContext.socketFactory,
      )
    val tlsOrig = "https://127.0.0.1:$tlsPort/app.js?utm_source=t&v=2"
    val tlsRew = "https://127.0.0.1:$tlsPort/app.js?v=2"
    val trustedResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(tlsOrig, tlsRew, sourceUrl = "https://127.0.0.1:$tlsPort/"),
        requestUrl = tlsOrig,
        isForMainFrame = false,
        topLevelPageUrl = "https://127.0.0.1:$tlsPort/",
        transport = trustedTransport,
      )!!
    assertEquals(200, trustedResp.statusCode)
    assertEquals("tls-ok:/app.js?v=2", String(trustedResp.data.readBytes(), Charsets.UTF_8))

    // 2. Production default transport (no trust override) MUST fail closed on untrusted cert
    val strictDefaultTransport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())
    val strictResult =
      strictDefaultTransport.execute(
        SubresourceTransportRequest(rewrittenUrl = tlsRew, sourceUrl = "https://127.0.0.1:$tlsPort/"),
      )
    assertTrue("Untrusted TLS cert must fail closed with SecurityRejected", strictResult is SubresourceTransportResult.SecurityRejected)
    val rejected = strictResult as SubresourceTransportResult.SecurityRejected
    assertEquals(502, rejected.failClosedResponse.statusCode)
    assertArrayEquals(ByteArray(0), rejected.failClosedResponse.data.readBytes())

    // 3. HTTPS -> HTTP 302 downgrade must be rejected fail-closed (403) without hitting HTTP endpoint
    val dgOrig = "https://127.0.0.1:$tlsPort/downgrade?utm=1"
    val dgRew = "https://127.0.0.1:$tlsPort/downgrade"
    val dgResult =
      trustedTransport.execute(
        SubresourceTransportRequest(rewrittenUrl = dgRew, sourceUrl = "https://127.0.0.1:$tlsPort/"),
      )
    assertTrue("HTTPS -> HTTP downgrade must fail closed with SecurityRejected", dgResult is SubresourceTransportResult.SecurityRejected)
    assertEquals(403, (dgResult as SubresourceTransportResult.SecurityRejected).failClosedResponse.statusCode)
    assertTrue("Downgraded HTTP target must never be requested", plainHits.isEmpty())

    // 4. Connection refused / unreachable port fails closed cleanly without falling back to original URL
    val closedPort =
      java.net.ServerSocket(0).use { it.localPort }
    val unreachableOrig = "https://127.0.0.1:$closedPort/down.js?utm_source=1"
    val unreachableRew = "https://127.0.0.1:$closedPort/down.js"
    val unreachableResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision = rewriteDecision(unreachableOrig, unreachableRew, sourceUrl = "https://127.0.0.1:$closedPort/"),
        requestUrl = unreachableOrig,
        isForMainFrame = false,
        topLevelPageUrl = "https://127.0.0.1:$closedPort/",
        transport = strictDefaultTransport,
      )!!
    assertTrue(unreachableResp.statusCode in listOf(502, 504))
    assertArrayEquals(ByteArray(0), unreachableResp.data.readBytes())
  }

  @Test
  fun testH_corsGzipRangeHeadAnd404ErrorResponses() {
    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    val server =
      startLocalHttpServer(recorded) { exchange ->
        when (exchange.requestURI.path) {
          "/cors-gzip" -> {
            val rawPayload = "console.log('rewritten-gzip');".toByteArray(Charsets.UTF_8)
            val compressed =
              ByteArrayOutputStream().use { baos ->
                GZIPOutputStream(baos).use { gz -> gz.write(rawPayload) }
                baos.toByteArray()
              }
            exchange.responseHeaders.add("Content-Type", "application/javascript; charset=UTF-8")
            exchange.responseHeaders.add("Content-Encoding", "gzip")
            exchange.responseHeaders.add("Access-Control-Allow-Origin", "https://app.example.com")
            exchange.responseHeaders.add("Access-Control-Allow-Credentials", "true")
            exchange.responseHeaders.add("Vary", "Origin")
            exchange.sendResponseHeaders(200, compressed.size.toLong())
            exchange.responseBody.use { it.write(compressed) }
          }
          "/missing" -> {
            val errBody = "not-here".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(404, errBody.size.toLong())
            exchange.responseBody.use { it.write(errBody) }
          }
          "/head-only" -> {
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.responseHeaders.add("X-Head-Ok", "yes")
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
          }
          "/ranged" -> {
            val slice = "0123456789".toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.responseHeaders.add("Content-Range", "bytes 0-9/100")
            exchange.sendResponseHeaders(206, slice.size.toLong())
            exchange.responseBody.use { it.write(slice) }
          }
          else -> {
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
          }
        }
      }
    val port = server.address.port
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = InMemoryCookieStore())

    // 1. CORS + GZIP streaming decompression
    val gzipResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision =
          rewriteDecision(
            originalUrl = "http://127.0.0.1:$port/cors-gzip?utm=1",
            rewrittenUrl = "http://127.0.0.1:$port/cors-gzip",
            sourceUrl = "https://app.example.com/",
          ),
        requestUrl = "http://127.0.0.1:$port/cors-gzip?utm=1",
        isForMainFrame = false,
        headers = mapOf("Origin" to "https://app.example.com"),
        topLevelPageUrl = "https://app.example.com/",
        transport = transport,
      )!!
    fun responseHeader(headers: Map<String, String>?, target: String): String? {
      if (headers == null) return null
      return headers.entries.firstOrNull { it.key.equals(target, ignoreCase = true) }?.value
    }

    assertEquals(200, gzipResp.statusCode)
    assertEquals("console.log('rewritten-gzip');", String(gzipResp.data.readBytes(), Charsets.UTF_8))
    assertEquals("https://app.example.com", responseHeader(gzipResp.responseHeaders, "Access-Control-Allow-Origin"))
    assertEquals("true", responseHeader(gzipResp.responseHeaders, "Access-Control-Allow-Credentials"))
    assertEquals("Origin", responseHeader(gzipResp.responseHeaders, "Vary"))
    assertNull("Decompressed response must strip Content-Encoding", responseHeader(gzipResp.responseHeaders, "Content-Encoding"))
    assertNull("Decompressed response must strip compressed Content-Length", responseHeader(gzipResp.responseHeaders, "Content-Length"))

    // 2. HTTP 404 error body preserved
    val errResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision =
          rewriteDecision(
            originalUrl = "http://127.0.0.1:$port/missing?utm=1",
            rewrittenUrl = "http://127.0.0.1:$port/missing",
            sourceUrl = "http://127.0.0.1:$port/",
          ),
        requestUrl = "http://127.0.0.1:$port/missing?utm=1",
        isForMainFrame = false,
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = transport,
      )!!
    assertEquals(404, errResp.statusCode)
    assertEquals("not-here", String(errResp.data.readBytes(), Charsets.UTF_8))

    // 3. HEAD request preserves headers with empty body
    val headResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision =
          rewriteDecision(
            originalUrl = "http://127.0.0.1:$port/head-only?utm=1",
            rewrittenUrl = "http://127.0.0.1:$port/head-only",
            sourceUrl = "http://127.0.0.1:$port/",
          ),
        requestUrl = "http://127.0.0.1:$port/head-only?utm=1",
        isForMainFrame = false,
        method = "HEAD",
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = transport,
      )!!
    assertEquals(200, headResp.statusCode)
    assertEquals("yes", responseHeader(headResp.responseHeaders, "X-Head-Ok"))
    assertArrayEquals(ByteArray(0), headResp.data.readBytes())

    // 4. Range 206 Partial Content forces Accept-Encoding: identity and returns slice
    val rangeResp =
      WebViewRequestInterceptor.executeInterceptionDecision(
        decision =
          rewriteDecision(
            originalUrl = "http://127.0.0.1:$port/ranged?utm=1",
            rewrittenUrl = "http://127.0.0.1:$port/ranged",
            sourceUrl = "http://127.0.0.1:$port/",
          ),
        requestUrl = "http://127.0.0.1:$port/ranged?utm=1",
        isForMainFrame = false,
        headers = mapOf("Range" to "bytes=0-9"),
        topLevelPageUrl = "http://127.0.0.1:$port/",
        transport = transport,
      )!!
    assertEquals(206, rangeResp.statusCode)
    assertEquals("0123456789", String(rangeResp.data.readBytes(), Charsets.UTF_8))
    assertEquals("identity", recorded[3].firstHeaderIgnoreCase("Accept-Encoding"))
  }

  @Test
  fun testI_serviceWorkerCookiePolicyRegistrationAndFailOpenAllowedPassthrough() {
    val bridge = RecordingServiceWorkerBridge()
    val runtime = AdBlockRuntime()
    val allowedSites = mutableSetOf("https://trusted.example.org/app")
    assertTrue(
      ServiceWorkerRequestInterceptor.installIfSupported(
        adBlockRuntime = runtime,
        bridge = bridge,
        thirdPartyCookiePolicy = { site -> site in allowedSites },
      ),
    )
    assertNotNull(bridge.registeredClient)
    val allowedReq =
      FakeWebResourceRequest(
        "https://cdn.example.net/chunk.js?v=1",
        headers = mapOf("Referer" to "https://trusted.example.org/app"),
      )
    assertNull(bridge.registeredClient!!.shouldInterceptRequest(allowedReq))
  }

  @Test
  fun testJ_hostJniEndToEndWebViewAndServiceWorkerNetworkVerification() {
    assumeTrue("Host JNI test library not built", loadHostNativeLibraryIfPresent())

    val recorded = CopyOnWriteArrayList<RecordedRequest>()
    val server =
      startLocalHttpServer(recorded) { exchange ->
        when (exchange.requestURI.path) {
          "/resource" -> {
            exchange.responseHeaders.add("Set-Cookie", "sw_ok=1; Path=/")
            exchange.responseHeaders.add("Content-Type", "application/javascript")
            val body = "/*${exchange.requestURI}*/".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
          }
          "/allowed.js" -> {
            exchange.responseHeaders.add("Content-Type", "application/javascript")
            val body = "/*allowed:${exchange.requestURI}*/".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
          }
          else -> {
            val body = "SHOULD_NOT_BE_REACHED".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
          }
        }
      }
    val port = server.address.port

    val rules =
      """
      ||127.0.0.1/resource${'$'}removeparam=utm_source
      ||127.0.0.1/resource${'$'}removeparam=fbclid
      ||127.0.0.1/blocked.js
      ||127.0.0.1/surrogate.js${'$'}redirect=noopjs
      @@||127.0.0.1/allowed.js${'$'}document
      @@||127.0.0.1/allowed.js
      """.trimIndent()

    val runtime = AdBlockRuntime()
    assertTrue(runtime.initialize(rules, source = EngineRuleSource.CUSTOM))
    val cookieStore = InMemoryCookieStore()
    cookieStore.setCookie("http://127.0.0.1:$port/", "tok=abc")
    val transport = HttpUrlConnectionSubresourceTransport(cookieStore = cookieStore)

    try {
      // 1. WebView pipeline: $removeparam executes real HTTP request with stripped params only
      val wvRewriteReq =
        FakeWebResourceRequest(
          "http://127.0.0.1:$port/resource?utm_source=google&fbclid=xyz&id=45",
          headers = mapOf("Sec-Fetch-Dest" to "script"),
        )
      val wvResp =
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = wvRewriteReq,
          topLevelPageUrl = "http://127.0.0.1:$port/index.html",
          transport = transport,
          thirdPartyCookiePolicy = { false },
        )!!
      assertEquals("/*/resource?id=45*/", String(wvResp.data.readBytes(), Charsets.UTF_8))

      // 2. Service Worker pipeline: shares exact rewrite + cookie enforcement
      val swRewriteReq =
        FakeWebResourceRequest(
          "http://127.0.0.1:$port/resource?utm_source=sw&id=88",
          headers = mapOf("Referer" to "http://127.0.0.1:$port/sw.js", "Sec-Fetch-Dest" to "script"),
        )
      val swResp =
        ServiceWorkerRequestInterceptor.evaluateServiceWorkerRequest(
          adBlockRuntime = runtime,
          request = swRewriteReq,
          transport = transport,
          thirdPartyCookiePolicy = { false },
        )!!
      assertEquals("/*/resource?id=88*/", String(swResp.data.readBytes(), Charsets.UTF_8))

      // 3. Blocked & surrogate requests do NOT touch network
      val blockedResp =
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/blocked.js"),
          topLevelPageUrl = "http://127.0.0.1:$port/index.html",
          transport = transport,
        )!!
      assertArrayEquals(ByteArray(0), blockedResp.data.readBytes())

      val surrResp =
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/surrogate.js"),
          topLevelPageUrl = "http://127.0.0.1:$port/index.html",
          transport = transport,
        )!!
      assertEquals("(function(){})();", String(surrResp.data.readBytes(), Charsets.UTF_8))

      // 4. Allowed exception returns null (native WebView)
      assertNull(
        WebViewRequestInterceptor.interceptRequest(
          adBlockRuntime = runtime,
          request = FakeWebResourceRequest("http://127.0.0.1:$port/allowed.js?utm_source=keep&id=1"),
          topLevelPageUrl = "http://127.0.0.1:$port/index.html",
          transport = transport,
        ),
      )

      assertEquals(listOf("/resource?id=45", "/resource?id=88"), recorded.map { it.uri })
      assertEquals("tok=abc", recorded[0].firstHeaderIgnoreCase("Cookie"))
      assertEquals("1", cookieStore.snapshotCookiesForHost("127.0.0.1")["sw_ok"])
    } finally {
      runtime.shutdown()
    }
  }
}
