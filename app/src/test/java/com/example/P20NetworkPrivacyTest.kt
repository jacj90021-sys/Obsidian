package com.example

import android.content.Context
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ScriptHandler
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.engine.LoadUrlOutcome
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockEngineBackend
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.CookieStoreBridge
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.HttpUrlConnectionSubresourceTransport
import com.example.engine.adblock.MainFrameRedirectTracker
import com.example.engine.adblock.PartyRelationship
import com.example.engine.adblock.RequestClassifier
import com.example.engine.adblock.SubresourceTransportRequest
import com.example.engine.adblock.SubresourceTransportResult
import com.example.engine.adblock.TrackerDomainGuard
import com.example.engine.adblock.WebSocketRuleIndex
import com.example.engine.adblock.WebViewRequestInterceptor
import com.example.engine.security.CookieHardeningPolicy
import com.example.engine.security.DnsPrivacyMonitor
import com.example.engine.security.DnsPrivacyStatus
import com.example.engine.security.PrivateDnsMode
import com.example.engine.security.WebRtcPolicy
import com.example.engine.security.WebRtcPrivacyScriptBuilder
import com.example.engine.security.WebViewPrivacyBridge
import com.example.ui.BrowserViewModel
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P20NetworkPrivacyTest {

  private class SimulatedBackend(
    private val networkEval: (url: String, sourceUrl: String, requestType: String, method: String) -> AdBlockDecision =
      { _, _, _, _ -> AdBlockDecision.NOT_MATCHED },
    private val cosmeticEval: (url: String) -> CosmeticResources = { CosmeticResources.EMPTY },
  ) : AdBlockEngineBackend {
    @Volatile override var isClosed: Boolean = false

    override fun checkNetworkRequest(
      url: String,
      sourceUrl: String,
      requestType: String,
      method: String,
    ): AdBlockDecision = networkEval(url, sourceUrl, requestType, method)

    override fun getCosmeticResources(url: String): CosmeticResources = cosmeticEval(url)

    override fun getHiddenClassIdSelectors(
      classes: List<String>,
      ids: List<String>,
      exceptions: List<String>,
    ): List<String> = emptyList()

    override fun close() {
      isClosed = true
    }
  }

  private class FakeWebResourceRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean = false,
    private val redirect: Boolean = false,
    private val gesture: Boolean = false,
    private val httpMethod: String = "GET",
    private val headers: Map<String, String> = emptyMap(),
  ) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = mainFrame
    override fun isRedirect(): Boolean = redirect
    override fun hasGesture(): Boolean = gesture
    override fun getMethod(): String = httpMethod
    override fun getRequestHeaders(): Map<String, String> = headers
  }

  private class FakeScriptHandler(
    val originRules: Set<String>,
    val script: String,
  ) : ScriptHandler {
    val removeCount = AtomicInteger(0)
    override fun remove() {
      removeCount.incrementAndGet()
    }
  }

  private class RecordingDocStartBridge(
    override val isDocumentStartSupported: Boolean = true,
  ) : DocumentStartJsBridge {
    val registeredHandlers = CopyOnWriteArrayList<FakeScriptHandler>()
    val evaluatedScripts = CopyOnWriteArrayList<String>()

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      return FakeScriptHandler(allowedOriginRules, script).also { registeredHandlers.add(it) }
    }

    override fun evaluateScript(
      webView: WebView,
      script: String,
      onResult: ((String?) -> Unit)?,
    ) {
      evaluatedScripts.add(script)
      onResult?.invoke("null")
    }
  }

  private class RecordingPrivacyBridge(
    override val isAttributionBehaviorSupported: Boolean = true,
    override val isPaymentRequestSupported: Boolean = true,
    override val isMultiProfileSupported: Boolean = true,
  ) : WebViewPrivacyBridge {
    val attributionDisableCount = AtomicInteger(0)
    val paymentDisableCount = AtomicInteger(0)
    val attachedProfiles = CopyOnWriteArrayList<String>()
    val deletedProfiles = CopyOnWriteArrayList<String>()

    override fun disableAttributionReporting(webSettings: WebSettings): Boolean {
      if (!isAttributionBehaviorSupported) return false
      attributionDisableCount.incrementAndGet()
      return true
    }

    override fun disablePaymentRequestAndInstruments(webSettings: WebSettings): Boolean {
      if (!isPaymentRequestSupported) return false
      paymentDisableCount.incrementAndGet()
      return true
    }

    override fun attachPrivateProfile(webView: WebView, profileName: String): Boolean {
      if (!isMultiProfileSupported) return false
      attachedProfiles.add(profileName)
      return true
    }

    override fun clearAndDeletePrivateProfile(profileName: String): Boolean {
      if (!isMultiProfileSupported) return false
      deletedProfiles.add(profileName)
      return true
    }
  }

  private class RecordingCookieStore : CookieStoreBridge {
    val cookies = LinkedHashMap<String, String>()
    val recordedSetCookies = CopyOnWriteArrayList<Pair<String, String>>()

    override fun getCookie(url: String): String? = cookies[url]

    override fun setCookie(url: String, setCookieHeader: String) {
      recordedSetCookies.add(url to setCookieHeader)
      cookies[url] = setCookieHeader.substringBefore(';')
    }
  }

  private val noOpCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onProgressChanged(tabId: String, progress: Int) {}
      override fun onTitleChanged(tabId: String, title: String) {}
      override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onPageError(tabId: String, errorDescription: String) {}
      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
      override fun onDownloadRequested(
        systemDownloadId: Long,
        fileName: String,
        url: String,
        mimeType: String,
        contentLength: Long,
      ) {}
      override fun onShowFileChooser(
        callback: android.webkit.ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  private fun findNodeBinary(): String? {
    val candidates = listOf("node", "/usr/bin/node", "/usr/local/bin/node")
    for (bin in candidates) {
      try {
        val proc = ProcessBuilder(bin, "--version").redirectErrorStream(true).start()
        if (proc.waitFor(3, TimeUnit.SECONDS) && proc.exitValue() == 0) {
          return bin
        }
      } catch (_: Exception) {
      }
    }
    return null
  }

  private fun runNodeHarness(jsCode: String) {
    val nodeBin = findNodeBinary()
    assumeTrue("Node.js runtime unavailable in container", nodeBin != null)
    val tempFile = File.createTempFile("obsidian-p20-", ".cjs")
    try {
      tempFile.writeText(jsCode)
      val proc = ProcessBuilder(nodeBin, tempFile.absolutePath).redirectErrorStream(true).start()
      assertTrue("Node harness timed out", proc.waitFor(10, TimeUnit.SECONDS))
      val output = proc.inputStream.bufferedReader().readText()
      assertEquals("Node harness failed:\n$output", 0, proc.exitValue())
    } finally {
      tempFile.delete()
    }
  }

  @Test
  fun test01_webSocketRuleIndexParsingEvaluationAndMixedContent() {
    val rules =
      """
      ||ws-tracker.example^${'$'}websocket
      ||third-party-ws.example^${'$'}websocket,3p,domain=news.example.co.uk
      ||first-party-ws.example^${'$'}websocket,1p
      ||important-ws.example^${'$'}websocket,important
      @@||important-ws.example^${'$'}websocket
      @@||allowed-ws.example^${'$'}websocket
      ||allowed-ws.example^${'$'}websocket
      ||badfiltered-ws.example^${'$'}websocket,domain=app.example
      ||badfiltered-ws.example^${'$'}websocket,domain=app.example,badfilter
      """.trimIndent()

    val index = WebSocketRuleIndex.parse(rules)
    assertEquals(7, index.ruleCount)

    // Basic WebSocket block
    val trackerEval = index.evaluate("wss://collect.ws-tracker.example/v1", "https://news.example/article")
    assertTrue(trackerEval.blocked)

    // Domain + 3p rule matches subdomains and excludes 1p
    assertTrue(
      index.evaluate("wss://cdn.third-party-ws.example/sock", "https://sub.news.example.co.uk/story").blocked
    )
    assertFalse(
      index.evaluate("wss://cdn.third-party-ws.example/sock", "https://other-site.example/").blocked
    )
    assertFalse(
      index.evaluate("wss://first-party-ws.example/sock", "https://other.example/").blocked
    )
    assertTrue(
      index.evaluate("wss://first-party-ws.example/sock", "https://app.first-party-ws.example/").blocked
    )

    // $important beats exception
    val impEval = index.evaluate("wss://important-ws.example/stream", "https://news.example/")
    assertTrue(impEval.blocked)
    assertTrue(impEval.important)

    // Exception beats non-$important block
    val allowedEval = index.evaluate("wss://allowed-ws.example/chat", "https://news.example/")
    assertFalse(allowedEval.blocked)
    assertNotNull(allowedEval.exceptionRule)

    // $badfilter cancels matching rule
    assertFalse(index.evaluate("wss://badfiltered-ws.example/sock", "https://app.example/").blocked)

    // Runtime WebSocket + mixed content + 403 interception check
    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rulesText = rules, backend = SimulatedBackend())

    // Blocked ws:// on https:// mixed-content (unless loopback)
    val mixedReq = FakeWebResourceRequest(rawUrl = "ws://plain.example/socket", mainFrame = false)
    val mixedRes =
      WebViewRequestInterceptor.interceptRequest(
        adBlockRuntime = runtime,
        request = mixedReq,
        topLevelPageUrl = "https://secure.example/dashboard",
      )
    assertNotNull(mixedRes)
    assertEquals(403, mixedRes!!.statusCode)

    // Loopback ws:// allowed on https://
    val loopbackReq = FakeWebResourceRequest(rawUrl = "ws://127.0.0.1:9000/dev", mainFrame = false)
    assertNull(
      WebViewRequestInterceptor.interceptRequest(
        adBlockRuntime = runtime,
        request = loopbackReq,
        topLevelPageUrl = "https://secure.example/dashboard",
      )
    )

    // Allowed wss:// chat passes interception cleanly
    val chatReq = FakeWebResourceRequest(rawUrl = "wss://chat.example/room", mainFrame = false)
    assertNull(
      WebViewRequestInterceptor.interceptRequest(
        adBlockRuntime = runtime,
        request = chatReq,
        topLevelPageUrl = "https://chat.example/",
      )
    )
  }

  @Test
  fun test02_webSocketJsGuardInterceptionAndCleanupInNodeV8() {
    val rules =
      """
      ||ws-tracker.example^${'$'}websocket
      ||only-3p-ws.example^${'$'}websocket,3p
      ||important-ws.example^${'$'}websocket,important
      @@||important-ws.example^${'$'}websocket
      @@||whitelisted-ws.example^${'$'}websocket
      ||whitelisted-ws.example^${'$'}websocket
      """.trimIndent()

    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rulesText = rules, backend = SimulatedBackend())
    val resources = runtime.getCosmeticResources("https://shop.example.co.uk/cart")
    assertTrue(resources.webSocketRules.isNotEmpty())

    val docStartScript =
      CosmeticScriptBuilder.buildDocumentStartScript(
        hideSelectors = resources.hideSelectors,
        expectedOrigin = "https://shop.example.co.uk",
        webSocketRules = resources.webSocketRules,
        webSocketProtectionEnabled = true,
      )
    val cleanupScript = CosmeticScriptBuilder.buildDisableCleanupScript("https://shop.example.co.uk")

    val jsCode =
      """
      const assert = require('assert');
      const createdConnections = [];
      class FakeWebSocket {
        constructor(url, protocols) {
          this.url = url;
          this.protocols = protocols;
          this.readyState = 1;
          createdConnections.push(url);
        }
        send() {}
        close() { this.readyState = 3; }
        addEventListener() {}
        removeEventListener() {}
      }
      FakeWebSocket.CONNECTING = 0;
      FakeWebSocket.OPEN = 1;
      FakeWebSocket.CLOSING = 2;
      FakeWebSocket.CLOSED = 3;

      globalThis.window = globalThis;
      globalThis.location = {
        origin: 'https://shop.example.co.uk',
        href: 'https://shop.example.co.uk/cart',
        protocol: 'https:',
        hostname: 'shop.example.co.uk'
      };
      globalThis.document = { head: null, documentElement: null, addEventListener: () => {} };
      globalThis.WebSocket = FakeWebSocket;
      globalThis.Event = class Event { constructor(type) { this.type = type; } };
      globalThis.CloseEvent = class CloseEvent { constructor(type, init) { this.type = type; Object.assign(this, init || {}); } };

      // Install Obsidian guard
      eval(${Json.encodeToString(docStartScript)});

      // 1. Blocked tracker WebSocket fails closed cleanly without synchronous throw and without hitting underlying socket
      const trackerWs = new globalThis.WebSocket('wss://sub.ws-tracker.example/events');
      let trackerErrors = 0;
      let trackerClose = null;
      trackerWs.onerror = () => { trackerErrors += 1; };
      trackerWs.onclose = (ev) => { trackerClose = ev; };
      assert.strictEqual(trackerWs.readyState, 3);
      assert.strictEqual(createdConnections.length, 0);

      // 2. Mixed content ws:// on https:// blocked
      const mixedWs = new globalThis.WebSocket('ws://plain-socket.example/feed');
      assert.strictEqual(mixedWs.readyState, 3);
      assert.strictEqual(createdConnections.length, 0);

      // 3. important overrides exception
      const impWs = new globalThis.WebSocket('wss://important-ws.example/telemetry');
      assert.strictEqual(impWs.readyState, 3);

      // 4. Exception overrides non-important block
      const allowedWs = new globalThis.WebSocket('wss://whitelisted-ws.example/live');
      assert.strictEqual(allowedWs.readyState, 1);

      // 5. 3p rule blocks cross-site host, but allows normal real-time chat WebSocket
      const blocked3p = new globalThis.WebSocket('wss://only-3p-ws.example/beacon');
      assert.strictEqual(blocked3p.readyState, 3);
      const legitimateChat = new globalThis.WebSocket('wss://realtime.shop.example.co.uk/chat', ['v1']);
      assert.strictEqual(legitimateChat.readyState, 1);
      assert.strictEqual(createdConnections.length, 2);

      // Wait one tick to verify async error + close events fire
      setTimeout(() => {
        assert.strictEqual(trackerErrors, 1);
        assert.ok(trackerClose && trackerClose.code === 1006 && trackerClose.wasClean === false);

        // Run disable cleanup and verify previously blocked URLs are now permitted
        eval(${Json.encodeToString(cleanupScript)});
        const afterCleanup = new globalThis.WebSocket('wss://sub.ws-tracker.example/events');
        assert.strictEqual(afterCleanup.readyState, 1);
        console.log('P20 WebSocket Node V8 verification PASSED');
      }, 20);
      """.trimIndent()

    runNodeHarness(jsCode)
  }

  @Test
  fun test03_webSocketProtectionRespectsToggleAndDocumentExceptions() {
    val rules =
      """
      ||ws-tracker.example^${'$'}websocket
      @@||exempt-doc.example^${'$'}document
      """.trimIndent()
    val backend =
      SimulatedBackend(
        networkEval = { url, _, requestType, _ ->
          if (requestType == "document" && url.startsWith("https://exempt-doc.example")) {
            AdBlockDecision(
              matched = false,
              important = false,
              matchedFilter = null,
              exceptionRule = "@@||exempt-doc.example^\$document",
              redirect = null,
              rewrittenUrl = null,
            )
          } else {
            AdBlockDecision.NOT_MATCHED
          }
        }
      )
    val runtime = AdBlockRuntime()
    runtime.initializeWithBackendForTest(rulesText = rules, backend = backend)

    // Active by default
    val trackerReq = FakeWebResourceRequest("wss://ws-tracker.example/log", mainFrame = false)
    assertEquals(
      403,
      WebViewRequestInterceptor.interceptRequest(runtime, trackerReq, "https://normal.example/")?.statusCode,
    )

    // Suppressed on $document exempt page
    assertNull(
      WebViewRequestInterceptor.interceptRequest(runtime, trackerReq, "https://exempt-doc.example/")
    )
    assertTrue(runtime.getCosmeticResources("https://exempt-doc.example/").webSocketRules.isEmpty())

    // Toggled OFF globally via P20 setting
    runtime.updateNetworkPrivacySettings(webSocketProtection = false)
    assertNull(
      WebViewRequestInterceptor.interceptRequest(runtime, trackerReq, "https://normal.example/")
    )
    assertTrue(runtime.getCosmeticResources("https://normal.example/").webSocketRules.isEmpty())
  }

  @Test
  fun test04_webRtcPrivacyModesRestrictDisabledAllowAndLiveToggleInNodeV8() {
    val restrictScript =
      WebRtcPrivacyScriptBuilder.buildDocumentStartScript(
        policy = WebRtcPolicy.RESTRICT_LOCAL_IP,
        expectedOrigin = "https://meet.example",
      )
    val switchDisabled =
      WebRtcPrivacyScriptBuilder.buildSetModeScript(WebRtcPolicy.DISABLED, "https://meet.example")
    val switchAllow =
      WebRtcPrivacyScriptBuilder.buildSetModeScript(WebRtcPolicy.ALLOW, "https://meet.example")

    val jsCode =
      """
      const assert = require('assert');
      globalThis.window = globalThis;
      globalThis.location = { origin: 'https://meet.example', href: 'https://meet.example/call' };
      globalThis.DOMException = class DOMException extends Error {
        constructor(msg, name) { super(msg); this.name = name; }
      };

      const fakeGum = () => Promise.resolve({ active: true });
      Object.defineProperty(globalThis, 'navigator', {
        value: { mediaDevices: { getUserMedia: fakeGum } },
        configurable: true,
        writable: true
      });

      const fakeSdp = [
        'v=0',
        'o=- 123 2 IN IP4 192.168.1.45',
        's=-',
        'c=IN IP4 192.168.1.45',
        'a=candidate:1 1 udp 2122260223 192.168.1.45 50000 typ host generation 0',
        'a=candidate:2 1 udp 2122194687 10.0.0.12 50001 typ host generation 0',
        'a=candidate:3 1 udp 2122129151 172.16.4.8 50002 typ host generation 0',
        'a=candidate:4 1 udp 2122063615 100.64.0.5 50003 typ host generation 0',
        'a=candidate:5 1 udp 2122000000 ::1 50004 typ host generation 0',
        'a=candidate:6 1 udp 2121999999 fe80::1 50005 typ host generation 0',
        'a=candidate:7 1 udp 2121999998 abcdef12.local 50006 typ host generation 0',
        'a=candidate:8 1 udp 1686052607 203.0.113.99 54321 typ srflx raddr 192.168.1.45 rport 54321',
        'a=candidate:9 1 udp 41885439 198.51.100.2 60000 typ relay raddr 203.0.113.99 rport 54321'
      ].join('\r\n');

      class FakeRTCPeerConnection {
        constructor() {
          this._listeners = { icecandidate: [] };
          this._onice = null;
        }
        get onicecandidate() { return this._onice; }
        set onicecandidate(fn) { this._onice = fn; }
        addEventListener(type, fn) {
          this._listeners[type] = this._listeners[type] || [];
          this._listeners[type].push(fn);
        }
        removeEventListener(type, fn) {
          if (!this._listeners[type]) return;
          this._listeners[type] = this._listeners[type].filter((f) => f !== fn);
        }
        emitIce(ev) {
          if (this._onice) this._onice(ev);
          (this._listeners.icecandidate || []).forEach((fn) => fn.call(this, ev));
        }
        createOffer() { return Promise.resolve({ type: 'offer', sdp: fakeSdp }); }
        createAnswer() { return Promise.resolve({ type: 'answer', sdp: fakeSdp }); }
        setLocalDescription(desc) { this._local = desc; return Promise.resolve(); }
        get localDescription() { return this._local || { type: 'offer', sdp: fakeSdp }; }
        getStats() {
          const m = new Map();
          m.set('h1', { type: 'local-candidate', candidateType: 'host', ip: '192.168.1.45' });
          m.set('s1', { type: 'local-candidate', candidateType: 'srflx', ip: '203.0.113.99' });
          return Promise.resolve(m);
        }
      }
      globalThis.RTCPeerConnection = FakeRTCPeerConnection;

      eval(${Json.encodeToString(restrictScript)});

      (async () => {
        const pc = new globalThis.RTCPeerConnection();
        const receivedProp = [];
        const receivedListener = [];
        const listenerFn = (ev) => receivedListener.push(ev.candidate);
        pc.onicecandidate = (ev) => receivedProp.push(ev.candidate);
        pc.addEventListener('icecandidate', listenerFn);

        // Emit host, loopback, link-local, mDNS, CGNAT, and srflx + null end-of-candidates
        pc.emitIce({ candidate: { type: 'host', address: '192.168.1.45', candidate: 'candidate:1 1 udp 1 192.168.1.45 5000 typ host' } });
        pc.emitIce({ candidate: { type: 'host', address: '10.0.0.5', candidate: 'candidate:2 1 udp 1 10.0.0.5 5001 typ host' } });
        pc.emitIce({ candidate: { type: 'host', address: '127.0.0.1', candidate: 'candidate:3 1 udp 1 127.0.0.1 5002 typ host' } });
        pc.emitIce({ candidate: { type: 'host', address: '169.254.1.2', candidate: 'candidate:4 1 udp 1 169.254.1.2 5003 typ host' } });
        pc.emitIce({ candidate: { type: 'host', address: '100.64.1.2', candidate: 'candidate:5 1 udp 1 100.64.1.2 5004 typ host' } });
        pc.emitIce({ candidate: { type: 'host', address: '::ffff:192.168.1.2', candidate: 'candidate:6 1 udp 1 ::ffff:192.168.1.2 5005 typ host' } });
        pc.emitIce({ candidate: { address: 'my-device.local', candidate: 'candidate:7 1 udp 1 my-device.local 5006 typ host' } });
        pc.emitIce({ candidate: { type: 'srflx', address: '203.0.113.99', relatedAddress: '192.168.1.45', candidate: 'candidate:8 1 udp 1 203.0.113.99 54321 typ srflx raddr 192.168.1.45 rport 54321' } });
        pc.emitIce({ candidate: null });

        assert.strictEqual(receivedProp.length, 2);
        assert.strictEqual(receivedProp[0].address, '203.0.113.99');
        assert.strictEqual(receivedProp[0].relatedAddress, '0.0.0.0');
        assert.ok(receivedProp[0].candidate.includes('raddr 0.0.0.0'));
        assert.ok(!receivedProp[0].candidate.includes('192.168.1.45'));
        assert.strictEqual(receivedProp[1], null);
        assert.strictEqual(receivedListener.length, 2);

        const offer = await pc.createOffer();
        assert.ok(!offer.sdp.includes('192.168.1.45'));
        assert.ok(!offer.sdp.includes('10.0.0.12'));
        assert.ok(!offer.sdp.includes('172.16.4.8'));
        assert.ok(!offer.sdp.includes('100.64.0.5'));
        assert.ok(!offer.sdp.includes('fe80::1'));
        assert.ok(!offer.sdp.includes('abcdef12.local'));
        assert.ok(offer.sdp.includes('203.0.113.99'));
        assert.ok(offer.sdp.includes('198.51.100.2'));

        const stats = await pc.getStats();
        assert.strictEqual(stats.has('h1'), false);
        assert.strictEqual(stats.has('s1'), true);

        // Toggle live to DISABLED
        eval(${Json.encodeToString(switchDisabled)});
        assert.throws(() => new globalThis.RTCPeerConnection(), (err) => err.name === 'NotAllowedError');
        await assert.rejects(() => globalThis.navigator.mediaDevices.getUserMedia({ audio: true }), (err) => err.name === 'NotAllowedError');

        // Toggle live to ALLOW
        eval(${Json.encodeToString(switchAllow)});
        const pcAllow = new globalThis.RTCPeerConnection();
        const rawOffer = await pcAllow.createOffer();
        assert.ok(rawOffer.sdp.includes('192.168.1.45'));
        const stream = await globalThis.navigator.mediaDevices.getUserMedia({ audio: true });
        assert.strictEqual(stream.active, true);
        console.log('P20 WebRTC Node V8 verification PASSED');
      })().catch((e) => {
        console.error(e);
        process.exit(1);
      });
      """.trimIndent()

    runNodeHarness(jsCode)
  }

  @Test
  fun test05_webRtcControllerLifecycleOriginResetAndPermissionDenial() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = RecordingDocStartBridge(isDocumentStartSupported = true)
    val controller = WebViewController(documentStartBridge = bridge)
    val tabId = "tab-webrtc"
    val webView =
      controller.getOrCreateWebView(
        context = context,
        tabId = tabId,
        settings = BrowserSettings(webRtcPolicy = WebRtcPolicy.RESTRICT_LOCAL_IP),
        desktopMode = false,
        callbacks = noOpCallbacks,
      )

    val webRtcHandlers = { bridge.registeredHandlers.filter { it.script.contains("__obsidian_webrtc_privacy_v1") } }

    // Register doc-start WebRTC protection for https://meet.example
    assertTrue(controller.loadUrl(tabId, "https://meet.example/room").startsWith("https://"))
    assertTrue(controller.hasActivePrivacyScriptHandlerForTest(tabId))
    assertEquals(1, webRtcHandlers().size)
    assertEquals(setOf("https://meet.example"), webRtcHandlers()[0].originRules)

    // Navigating to a different origin removes the old handler and binds strictly to the new origin
    controller.loadUrl(tabId, "https://other.example/")
    assertEquals(1, webRtcHandlers()[0].removeCount.get())
    assertEquals(2, webRtcHandlers().size)
    assertEquals(setOf("https://other.example"), webRtcHandlers()[1].originRules)

    // Navigating home removes handler completely
    controller.clearTabContext(tabId)
    assertFalse(controller.hasActivePrivacyScriptHandlerForTest(tabId))
    assertEquals(1, webRtcHandlers()[1].removeCount.get())

    // Switching WebRtcPolicy to DISABLED denies WebChromeClient WebRTC audio/video PermissionRequest
    controller.setWebRtcPolicy(WebRtcPolicy.DISABLED)
    var denied = false
    val fakePerm =
      object : PermissionRequest() {
        override fun getOrigin(): Uri = Uri.parse("https://meet.example")
        override fun getResources(): Array<String> = arrayOf(RESOURCE_AUDIO_CAPTURE, RESOURCE_VIDEO_CAPTURE)
        override fun grant(resources: Array<out String>?) {}
        override fun deny() {
          denied = true
        }
      }
    webView.webChromeClient?.onPermissionRequest(fakePerm)
    assertTrue(denied)

    // Switching to ALLOW clears privacy script handlers
    controller.loadUrl(tabId, "https://meet.example/room")
    assertTrue(controller.hasActivePrivacyScriptHandlerForTest(tabId))
    controller.setWebRtcPolicy(WebRtcPolicy.ALLOW)
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    assertFalse(controller.hasActivePrivacyScriptHandlerForTest(tabId))

    // Fallback path when DOCUMENT_START_SCRIPT is unsupported still registers nothing invalid
    val fallbackBridge = RecordingDocStartBridge(isDocumentStartSupported = false)
    val fallbackController = WebViewController(documentStartBridge = fallbackBridge)
    fallbackController.setWebRtcPolicy(WebRtcPolicy.RESTRICT_LOCAL_IP)
    val fbWebView =
      fallbackController.getOrCreateWebView(
        context = context,
        tabId = "tab-fb",
        settings = BrowserSettings(webRtcPolicy = WebRtcPolicy.RESTRICT_LOCAL_IP),
        desktopMode = false,
        callbacks = noOpCallbacks,
      )
    fallbackController.loadUrl("tab-fb", "https://fallback.example/")
    assertEquals(0, fallbackBridge.registeredHandlers.size)
    assertFalse(fallbackController.hasActivePrivacyScriptHandlerForTest("tab-fb"))
    assertNotNull(fbWebView)
  }

  @Test
  fun test06_trackerDomainGuardBlocksBeforeDnsOrTcpConnection() {
    // Real listening TCP server that counts EVERY incoming TCP accept()
    val acceptedCount = AtomicInteger(0)
    val trackerSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val acceptThread =
      Thread {
        while (!trackerSocket.isClosed) {
          try {
            val s = trackerSocket.accept()
            acceptedCount.incrementAndGet()
            s.close()
          } catch (_: Exception) {
            break
          }
        }
      }.apply {
        isDaemon = true
        start()
      }

    // Legitimate hop server that redirects to the tracker socket port with ?fbclid=123
    val hopperServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    hopperServer.createContext("/start") { exchange ->
      val target = "http://127.0.0.1:${trackerSocket.localPort}/pixel?fbclid=xyz"
      exchange.responseHeaders.add("Location", target)
      exchange.sendResponseHeaders(302, -1)
      exchange.close()
    }
    hopperServer.start()

    try {
      val trackerPort = trackerSocket.localPort
      val hopperPort = hopperServer.address.port

      val backend =
        SimulatedBackend(
          networkEval = { url, _, _, _ ->
            if (url.contains(":$trackerPort/")) {
              AdBlockDecision(
                matched = true,
                important = false,
                matchedFilter = "||127.0.0.1:$trackerPort^",
                exceptionRule = null,
                redirect = null,
                rewrittenUrl = null,
              )
            } else {
              AdBlockDecision.NOT_MATCHED
            }
          }
        )
      val runtime = AdBlockRuntime()
      runtime.initializeWithBackendForTest("||tracker-host.example^", backend)

      // 1. Direct TrackerDomainGuard check rejects before DNS/TCP
      val directCheck =
        TrackerDomainGuard.checkBeforeConnect(
          adBlockRuntime = runtime,
          targetUrl = "https://127.0.0.1:$trackerPort/beacon?id=1",
          sourceUrl = "https://news.example/",
          requestType = "script",
        )
      assertTrue(directCheck.blocked)
      assertEquals(0, acceptedCount.get())

      // 2. Real SubresourceTransport redirect from clean hop into blocked tracker host rejects BEFORE socket connect
      val transport = HttpUrlConnectionSubresourceTransport()
      val transportResult =
        transport.execute(
          SubresourceTransportRequest(
            rewrittenUrl = "http://127.0.0.1:$hopperPort/start",
            sourceUrl = "https://news.example/",
            preConnectCheck = { hopUrl, srcUrl, method ->
              TrackerDomainGuard.checkBeforeConnect(
                adBlockRuntime = runtime,
                targetUrl = hopUrl,
                sourceUrl = srcUrl,
                requestType = "script",
                method = method,
              )
            },
          )
        )
      assertTrue(transportResult is SubresourceTransportResult.SecurityRejected)
      assertEquals(0, acceptedCount.get())

      // 3. Disabling dnsTrackerProtection allows TrackerDomainGuard to stand down cleanly
      runtime.updateNetworkPrivacySettings(dnsTrackerProtection = false)
      val disabledCheck =
        TrackerDomainGuard.checkBeforeConnect(
          adBlockRuntime = runtime,
          targetUrl = "https://127.0.0.1:$trackerPort/beacon",
          sourceUrl = "https://news.example/",
        )
      assertFalse(disabledCheck.blocked)
    } finally {
      hopperServer.stop(0)
      trackerSocket.close()
      acceptThread.join(1000)
    }
  }

  @Test
  fun test07_dnsPrivacyMonitorDetectsModesAndTriggersCleanup() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val monitor = DnsPrivacyMonitor(context)
    val controller = WebViewController()
    val observed = CopyOnWriteArrayList<DnsPrivacyStatus>()
    monitor.addNetworkTransitionListener { status ->
      observed.add(status)
      controller.onNetworkEnvironmentChanged(status)
    }

    // Strict Private DNS hostname via LinkProperties
    val strictProps = android.net.LinkProperties()
    val setPrivateDnsActive =
      android.net.LinkProperties::class.java.getDeclaredMethod("setUsePrivateDns", Boolean::class.javaPrimitiveType)
    val setPrivateDnsServer =
      android.net.LinkProperties::class.java.getDeclaredMethod("setPrivateDnsServerName", String::class.java)
    setPrivateDnsActive.isAccessible = true
    setPrivateDnsServer.isAccessible = true

    setPrivateDnsActive.invoke(strictProps, true)
    setPrivateDnsServer.invoke(strictProps, "dns.quad9.net")
    monitor.updateFromLinkPropertiesForTest(connected = true, linkProperties = strictProps)
    assertEquals(PrivateDnsMode.STRICT_HOSTNAME, monitor.statusFlow.value.privateDnsMode)
    assertEquals("dns.quad9.net", monitor.statusFlow.value.privateDnsServerName)
    assertTrue(monitor.statusFlow.value.isConnected)
    assertEquals(1L, monitor.statusFlow.value.networkEpoch)

    // Opportunistic Private DNS (active = true, no server name)
    val oppProps = android.net.LinkProperties()
    setPrivateDnsActive.invoke(oppProps, true)
    setPrivateDnsServer.invoke(oppProps, null)
    monitor.updateFromLinkPropertiesForTest(connected = true, linkProperties = oppProps)
    assertEquals(PrivateDnsMode.OPPORTUNISTIC, monitor.statusFlow.value.privateDnsMode)
    assertNull(monitor.statusFlow.value.privateDnsServerName)
    assertEquals(2L, monitor.statusFlow.value.networkEpoch)

    // Off (active = false)
    val offProps = android.net.LinkProperties()
    setPrivateDnsActive.invoke(offProps, false)
    monitor.updateFromLinkPropertiesForTest(connected = true, linkProperties = offProps)
    assertEquals(PrivateDnsMode.OFF, monitor.statusFlow.value.privateDnsMode)
    assertEquals(3L, monitor.statusFlow.value.networkEpoch)

    // Disconnected
    monitor.updateFromLinkPropertiesForTest(connected = false, linkProperties = null)
    assertFalse(monitor.statusFlow.value.isConnected)
    assertEquals(4L, monitor.statusFlow.value.networkEpoch)
    assertEquals(4, observed.size)
    assertEquals(4L, controller.getLatestDnsPrivacyStatusForTest().networkEpoch)
  }

  @Test
  fun test08_crossSiteHeaderAndRefererIsolationPreservesLegitimateCdnsAndOAuth() {
    // Verify WebSocket + multi-part PSL party classification
    assertEquals(
      PartyRelationship.FIRST_PARTY,
      RequestClassifier.classifyParty("wss://ws.shop.co.uk/live", "https://www.shop.co.uk/home"),
    )
    assertEquals(
      PartyRelationship.THIRD_PARTY,
      RequestClassifier.classifyParty("wss://tracker.co.uk/ws", "https://www.shop.co.uk/home"),
    )

    // Referer trimming strictly on cross-site while keeping same-site paths
    assertEquals(
      "https://bank.example/",
      RequestClassifier.trimRefererOriginIfCrossSite(
        "https://bank.example/account/reset?token=supersecret",
        "https://cdn.other.example/script.js",
      ),
    )
    assertEquals(
      "https://bank.example/account/reset?tab=1",
      RequestClassifier.trimRefererOriginIfCrossSite(
        "https://bank.example/account/reset?tab=1",
        "https://api.bank.example/v2/profile",
      ),
    )

    // Real HTTP servers verifying outgoing header isolation on cross-site vs same-origin hops
    val receivedThirdPartyHeaders = LinkedHashMap<String, String>()
    val cdnServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    cdnServer.createContext("/lib.js") { ex ->
      for ((k, v) in ex.requestHeaders) {
        if (!v.isNullOrEmpty()) {
          receivedThirdPartyHeaders[k.lowercase()] = v.first()
        }
      }
      val body = "console.log('ok');".toByteArray()
      ex.responseHeaders.add("Content-Type", "application/javascript")
      ex.sendResponseHeaders(200, body.size.toLong())
      ex.responseBody.use { it.write(body) }
    }
    cdnServer.start()

    try {
      val transport = HttpUrlConnectionSubresourceTransport()
      val url = "http://127.0.0.1:${cdnServer.address.port}/lib.js"
      val res =
        transport.execute(
          SubresourceTransportRequest(
            rewrittenUrl = url,
            sourceUrl = "https://news.site.example/articles/secret?id=42",
            headers =
              mapOf(
                "Referer" to "https://news.site.example/articles/secret?id=42",
                "X-Client-Data" to "CHROME_ID_LEAK",
                "X-Requested-With" to "com.example.leakedapp",
                "Accept" to "*/*",
              ),
          )
        )
      assertTrue(res is SubresourceTransportResult.Success)
      assertEquals("https://news.site.example/", receivedThirdPartyHeaders["referer"])
      assertFalse(receivedThirdPartyHeaders.containsKey("x-client-data"))
      assertFalse(receivedThirdPartyHeaders.containsKey("x-requested-with"))
      assertEquals("*/*", receivedThirdPartyHeaders["accept"])
    } finally {
      cdnServer.stop(0)
    }
  }

  @Test
  fun test09_mainFrameThirdPartyBounceTrackingAndRedirectTracker() {
    val tracker = MainFrameRedirectTracker()
    tracker.recordMethod("tab-b", "GET")

    // Chain starts at 1st-party site
    tracker.evaluateMainFrameHop("tab-b", "https://shop.example/checkout", isRedirect = false)
    assertFalse(tracker.hasThirdPartyBounceInChain("tab-b"))

    // Redirect bounces through 3rd-party tracker
    tracker.evaluateMainFrameHop("tab-b", "https://bounce.tracker.example/r", isRedirect = true)
    assertTrue(tracker.hasThirdPartyBounceInChain("tab-b"))

    // Redirects back to 1st-party destination — bounce memory preserved until commit
    tracker.evaluateMainFrameHop("tab-b", "https://shop.example/done", isRedirect = true)
    assertTrue(tracker.hasThirdPartyBounceInChain("tab-b"))

    // Page commit resets chain bounce state cleanly
    tracker.onPageCommitted("tab-b", "https://shop.example/done")
    assertFalse(tracker.hasThirdPartyBounceInChain("tab-b"))
  }

  @Test
  fun test10_cookieHardeningPolicyRejectsAbusePreservesFirstPartySessions() {
    // 1. Third-party Set-Cookie blocked by default
    val blocked3p =
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://ad.tracker.example/pixel",
        sourceUrl = "https://publisher.example/news",
        rawSetCookie = "uid=999; Path=/; Secure; SameSite=None",
        allowThirdPartyCookiesForSource = false,
      )
    assertFalse(blocked3p.allowed)

    // 2. Third-party Set-Cookie allowed when site has P13-B permission AND cookie is valid
    val allowed3p =
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://embed.video.example/auth",
        sourceUrl = "https://publisher.example/news",
        rawSetCookie = "player=ok; Path=/; Secure; SameSite=None",
        allowThirdPartyCookiesForSource = true,
      )
    assertTrue(allowed3p.allowed)

    // 3. Reject SameSite=None without Secure or over HTTP
    assertFalse(
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://site.example/login",
        sourceUrl = "https://site.example/login",
        rawSetCookie = "sid=1; Path=/; SameSite=None",
        allowThirdPartyCookiesForSource = false,
      ).allowed
    )
    assertFalse(
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "http://site.example/login",
        sourceUrl = "http://site.example/login",
        rawSetCookie = "sid=1; Path=/; Secure; SameSite=None",
        allowThirdPartyCookiesForSource = false,
      ).allowed
    )

    // 4. Reject __Host- and __Secure- prefix violations
    assertFalse(
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://app.example/home",
        sourceUrl = "https://app.example/home",
        rawSetCookie = "__Host-sid=1; Domain=app.example; Path=/; Secure",
        allowThirdPartyCookiesForSource = false,
      ).allowed
    )
    assertFalse(
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "http://app.example/home",
        sourceUrl = "http://app.example/home",
        rawSetCookie = "__Secure-sid=1; Path=/; Secure",
        allowThirdPartyCookiesForSource = false,
      ).allowed
    )

    // 5. Reject public-suffix Domain cookie tossing (co.uk, com) & mismatched cross-site domains
    assertFalse(
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://shop.co.uk/",
        sourceUrl = "https://shop.co.uk/",
        rawSetCookie = "toss=1; Domain=co.uk; Path=/; Secure",
        allowThirdPartyCookiesForSource = false,
      ).allowed
    )
    assertFalse(
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://shop.example/",
        sourceUrl = "https://shop.example/",
        rawSetCookie = "spoof=1; Domain=other.example; Path=/; Secure",
        allowThirdPartyCookiesForSource = false,
      ).allowed
    )

    // 6. Preserve legitimate first-party session cookies
    val valid1p =
      CookieHardeningPolicy.evaluateSetCookie(
        requestUrl = "https://shop.example/login",
        sourceUrl = "https://shop.example/",
        rawSetCookie = "__Host-session=xyz123; Path=/; Secure; HttpOnly; SameSite=Lax",
        allowThirdPartyCookiesForSource = false,
      )
    assertTrue(valid1p.allowed)

    // 7. End-to-end transport integration blocks malformed Set-Cookie & stores valid 1P Set-Cookie
    val cookieServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    cookieServer.createContext("/session") { ex ->
      ex.responseHeaders.add("Set-Cookie", "bad=1; SameSite=None")
      ex.responseHeaders.add("Set-Cookie", "good_1p=abc; Path=/; SameSite=Lax")
      val body = "ok".toByteArray()
      ex.sendResponseHeaders(200, body.size.toLong())
      ex.responseBody.use { it.write(body) }
    }
    cookieServer.start()
    try {
      val store = RecordingCookieStore()
      val transport = HttpUrlConnectionSubresourceTransport(cookieStore = store)
      val port = cookieServer.address.port
      val res =
        transport.execute(
          SubresourceTransportRequest(
            rewrittenUrl = "http://127.0.0.1:$port/session",
            sourceUrl = "http://127.0.0.1:$port/home",
          )
        )
      assertTrue(res is SubresourceTransportResult.Success)
      assertEquals(1, store.recordedSetCookies.size)
      assertTrue(store.recordedSetCookies[0].second.startsWith("good_1p=abc"))
    } finally {
      cookieServer.stop(0)
    }
  }

  @Test
  fun test11_webViewPrivacyBridgeAndPrivateTabIsolationLifecycle() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val privacyBridge = RecordingPrivacyBridge(
      isAttributionBehaviorSupported = true,
      isPaymentRequestSupported = true,
      isMultiProfileSupported = true,
    )
    val controller = WebViewController(privacyBridge = privacyBridge)
    controller.setThirdPartyCookiePolicies(mapOf("partner.example" to true))

    val appliedCookiePolicies = CopyOnWriteArrayList<Boolean>()
    controller.thirdPartyCookieApplier = { _, allow -> appliedCookiePolicies.add(allow) }

    // Normal tab with exception gets 3P cookies enabled on partner.example, NO private profile
    val normalWv =
      controller.getOrCreateWebView(
        context = context,
        tabId = "normal-1",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = false,
      )
    assertEquals(0, privacyBridge.attachedProfiles.size)
    assertTrue(privacyBridge.attributionDisableCount.get() >= 1)
    assertTrue(privacyBridge.paymentDisableCount.get() >= 1)
    controller.applyThirdPartyCookiePolicy("normal-1", normalWv, "https://partner.example/")
    assertTrue(appliedCookiePolicies.last())

    // Private tab attaches isolated session profile AND forces 3P cookies OFF even for partner.example!
    val privateWv =
      controller.getOrCreateWebView(
        context = context,
        tabId = "priv-1",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = true,
      )
    val firstSessionProfile = controller.activePrivateSessionProfileNameForTest()
    assertNotNull(firstSessionProfile)
    assertEquals(listOf(firstSessionProfile!!), privacyBridge.attachedProfiles)
    assertTrue(controller.isPrivateTabForTest("priv-1"))
    controller.applyThirdPartyCookiePolicy("priv-1", privateWv, "https://partner.example/")
    assertFalse(appliedCookiePolicies.last())
    assertFalse(controller.isThirdPartyCookiesAllowedForTab("priv-1", "https://partner.example/"))

    // Destroy final private tab triggers clearAndDeletePrivateProfile
    controller.destroyTab("priv-1")
    assertEquals(listOf(firstSessionProfile), privacyBridge.deletedProfiles)
    assertFalse(controller.isPrivateTabForTest("priv-1"))

    // Burn triggers cleanup on remaining private session too
    controller.getOrCreateWebView(
      context = context,
      tabId = "priv-2",
      settings = BrowserSettings(),
      desktopMode = false,
      callbacks = noOpCallbacks,
      isPrivate = true,
    )
    val secondSessionProfile = controller.activePrivateSessionProfileNameForTest()!!
    controller.burnAllWebData(context)
    assertTrue(secondSessionProfile in privacyBridge.deletedProfiles)
  }

  @Test
  fun test12_browserViewModelPrivateTabsAndP20PreferencesPersistence() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    kotlinx.coroutines.runBlocking { prefs.clearForTest() }
    val store = androidx.lifecycle.ViewModelStore()
    try {
      val dao = db.browserDao()
      val repository = BrowserRepository(dao, prefs)
      val unsupportedBridge = RecordingPrivacyBridge(isMultiProfileSupported = false)
      val unsupportedController = WebViewController(privacyBridge = unsupportedBridge)
      val unsupportedVm =
        androidx.lifecycle.ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repository,
            webViewController = unsupportedController,
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]

      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      // Fail closed when WebKit MULTI_PROFILE is unavailable
      assertFalse(unsupportedVm.uiState.value.isMultiProfileSupported)
      unsupportedVm.openNewPrivateTab("https://secret.example/blocked")
      assertEquals(1, unsupportedVm.uiState.value.tabs.size)
      assertFalse(unsupportedVm.uiState.value.activeTab.isPrivate)
      assertTrue(unsupportedVm.uiState.value.privateUnsupportedDialogVisible)
    } finally {
      store.clear()
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    val supportedStore = androidx.lifecycle.ViewModelStore()
    try {
      val dao = db.browserDao()
      val repository = BrowserRepository(dao, prefs)
      val privacyBridge = RecordingPrivacyBridge(isMultiProfileSupported = true)
      val controller = WebViewController(privacyBridge = privacyBridge)
      val viewModel =
        androidx.lifecycle.ViewModelProvider(
          supportedStore,
          BrowserViewModel.Factory(
            repository = repository,
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]

      fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
          Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
          if (predicate()) return
          Thread.sleep(15)
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for condition", predicate())
      }

      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      assertTrue(viewModel.uiState.value.isMultiProfileSupported)

      // Persist P20 privacy preferences (pump Main Looper while DataStore finishes IO write)
      viewModel.setWebRtcPolicy(WebRtcPolicy.DISABLED)
      viewModel.setWebSocketProtectionEnabled(false)
      viewModel.setDnsTrackerProtectionEnabled(false)
      waitUntil {
        val s = viewModel.uiState.value.settings
        s.webRtcPolicy == WebRtcPolicy.DISABLED &&
          !s.webSocketProtectionEnabled &&
          !s.dnsTrackerProtectionEnabled
      }
      val persisted = kotlinx.coroutines.runBlocking { prefs.settingsFlow.first() }
      assertEquals(WebRtcPolicy.DISABLED, persisted.webRtcPolicy)
      assertFalse(persisted.webSocketProtectionEnabled)
      assertFalse(persisted.dnsTrackerProtectionEnabled)

      // Normal tab navigation records history and saves tab
      viewModel.loadUrlInActiveTab("https://public.example/page")
      val normalTabId = viewModel.uiState.value.activeTab.id
      viewModel.onPageFinished(normalTabId, "https://public.example/page", "Public", false, false)
      waitUntil {
        kotlinx.coroutines.runBlocking { dao.getSavedTabs().size == 1 } &&
          viewModel.uiState.value.history.any { it.url == "https://public.example/page" }
      }

      // Open private tab and finish loading — excluded from saved_tabs AND excluded from history!
      viewModel.openNewPrivateTab("https://secret.example/vault")
      val privateTab = viewModel.uiState.value.activeTab
      assertTrue(privateTab.isPrivate)
      viewModel.onPageFinished(privateTab.id, "https://secret.example/vault", "Vault", false, false)
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      val savedTabsAfterPrivate = kotlinx.coroutines.runBlocking { dao.getSavedTabs() }
      assertFalse(savedTabsAfterPrivate.any { it.id == privateTab.id })
      assertFalse(savedTabsAfterPrivate.any { it.url == "https://secret.example/vault" })
      assertFalse(viewModel.uiState.value.history.any { it.url == "https://secret.example/vault" })
    } finally {
      supportedStore.clear()
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      db.close()
      kotlinx.coroutines.runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun test13_hostNativeWebSocketFilterExecutionIfAvailable() {
    val runtime = AdBlockRuntime()
    val initialized =
      runtime.tryInitialize(
        rulesText = "||native-ws-tracker.example^\$websocket\n@@||native-ws-safe.example^\$websocket",
      )
    assumeTrue(
      "Host native libobsidian_adblock.so unavailable in container (arm64/x86_64 APK-only artifact)",
      initialized && AdBlockBridge.isLibraryLoaded,
    )
    try {
      val blocked =
        runtime.tryCheckWebSocketWithPolicy(
          url = "wss://collect.native-ws-tracker.example/s",
          sourceUrl = "https://site.example/",
          policyTarget = "https://site.example/",
        )
      assertNotNull(blocked)
      assertTrue(blocked!!.matched)

      val allowed =
        runtime.tryCheckWebSocketWithPolicy(
          url = "wss://native-ws-safe.example/s",
          sourceUrl = "https://site.example/",
          policyTarget = "https://site.example/",
        )
      assertNotNull(allowed)
      assertFalse(allowed!!.matched)
    } finally {
      runtime.shutdown()
    }
  }
}
