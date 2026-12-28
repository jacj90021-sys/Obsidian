package com.example

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.Profile
import com.example.data.BookmarkEntity
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.data.DownloadEntity
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockDecision
import com.example.engine.adblock.AdBlockEngineBackend
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.security.PrivateSessionCoordinator
import com.example.engine.security.WebViewPrivacyBridge
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.TabsScreen
import com.example.ui.theme.ObsidianBrowserTheme
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P23PrivateBrowsingIsolationTest {

  @get:Rule val composeRule = createComposeRule()

  private class InMemoryCookieManager : CookieManager() {
    private val cookiesByHost = ConcurrentHashMap<String, LinkedHashMap<String, String>>()
    private var acceptCookie = true
    private val thirdPartyAccept = ConcurrentHashMap<WebView, Boolean>()

    override fun setAcceptCookie(accept: Boolean) {
      acceptCookie = accept
    }

    override fun acceptCookie(): Boolean = acceptCookie

    override fun setAcceptThirdPartyCookies(webview: WebView, accept: Boolean) {
      thirdPartyAccept[webview] = accept
    }

    override fun acceptThirdPartyCookies(webview: WebView): Boolean =
      thirdPartyAccept[webview] ?: false

    override fun setCookie(url: String, value: String?) {
      if (value == null) return
      val host = Uri.parse(url).host?.lowercase() ?: return
      val pair = value.substringBefore(';').trim()
      val eq = pair.indexOf('=')
      if (eq <= 0) return
      val name = pair.substring(0, eq).trim()
      val map = cookiesByHost.getOrPut(host) { LinkedHashMap() }
      synchronized(map) {
        map[name] = pair
      }
    }

    override fun setCookie(url: String, value: String?, callback: ValueCallback<Boolean>?) {
      setCookie(url, value)
      callback?.onReceiveValue(true)
    }

    override fun getCookie(url: String): String? {
      val host = Uri.parse(url).host?.lowercase() ?: return null
      val map = cookiesByHost[host] ?: return null
      synchronized(map) {
        if (map.isEmpty()) return null
        return map.values.joinToString("; ")
      }
    }

    override fun removeSessionCookies(callback: ValueCallback<Boolean>?) {
      callback?.onReceiveValue(true)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun removeSessionCookie() {
      removeSessionCookies(null)
    }

    override fun removeAllCookies(callback: ValueCallback<Boolean>?) {
      cookiesByHost.clear()
      callback?.onReceiveValue(true)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun removeAllCookie() {
      removeAllCookies(null)
    }

    override fun hasCookies(): Boolean = cookiesByHost.values.any { it.isNotEmpty() }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun removeExpiredCookie() = Unit

    override fun flush() = Unit
  }

  private class FakeProfileState(val name: String) {
    val cookieManager = InMemoryCookieManager()
    val webStorageKeys = ConcurrentHashMap<String, String>()
    val geoOrigins = CopyOnWriteArrayList<String>()
  }

  private class FakeProfileStorePrivacyBridge(
    override val isMultiProfileSupported: Boolean = true,
    override val isAttributionBehaviorSupported: Boolean = true,
    override val isPaymentRequestSupported: Boolean = true,
  ) : WebViewPrivacyBridge {
    val profiles = LinkedHashMap<String, FakeProfileState>().apply {
      put(Profile.DEFAULT_PROFILE_NAME, FakeProfileState(Profile.DEFAULT_PROFILE_NAME))
    }
    val attachedWebViews = ConcurrentHashMap<WebView, String>()
    val attachSequence = CopyOnWriteArrayList<String>()
    val deletedProfiles = CopyOnWriteArrayList<String>()
    val eventLog = CopyOnWriteArrayList<String>()
    var failAttachmentCount = 0
    var failStagingAttachmentOnly = false
    var onBeforeDeleteProfile: ((String) -> Unit)? = null

    override fun disableAttributionReporting(webSettings: WebSettings): Boolean =
      isAttributionBehaviorSupported

    override fun disablePaymentRequestAndInstruments(webSettings: WebSettings): Boolean =
      isPaymentRequestSupported

    override fun attachPrivateProfile(webView: WebView, profileName: String): Boolean {
      if (!isMultiProfileSupported || !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) {
        return false
      }
      if (failAttachmentCount > 0) {
        failAttachmentCount--
        return false
      }
      if (failStagingAttachmentOnly && attachSequence.contains(profileName)) {
        return false
      }
      val profile = profiles.getOrPut(profileName) { FakeProfileState(profileName) }
      attachedWebViews[webView] = profileName
      profile.cookieManager.setAcceptThirdPartyCookies(webView, false)
      attachSequence.add(profileName)
      eventLog.add("attach:$profileName")
      return true
    }

    override fun getProfileCookieManager(profileName: String): CookieManager? {
      if (!isMultiProfileSupported || !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) {
        return null
      }
      return profiles[profileName]?.cookieManager
    }

    override fun getAllProfileNames(): Set<String> {
      if (!isMultiProfileSupported) return emptySet()
      return profiles.keys.toSet()
    }

    override fun clearAndDeletePrivateProfile(profileName: String): Boolean {
      if (!isMultiProfileSupported) return false
      if (profileName == Profile.DEFAULT_PROFILE_NAME ||
        !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)
      ) {
        return false
      }
      onBeforeDeleteProfile?.invoke(profileName)
      val removed = profiles.remove(profileName)
      removed?.cookieManager?.removeAllCookies(null)
      removed?.webStorageKeys?.clear()
      removed?.geoOrigins?.clear()
      deletedProfiles.add(profileName)
      eventLog.add("delete:$profileName")
      return true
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

  private val noOpCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) = Unit
      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) = Unit
      override fun onProgressChanged(tabId: String, progress: Int) = Unit
      override fun onTitleChanged(tabId: String, title: String) = Unit
      override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) =
        Unit
      override fun onPageError(tabId: String, errorDescription: String) = Unit
      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) = Unit
      override fun onDownloadRequested(
        systemDownloadId: Long,
        fileName: String,
        url: String,
        mimeType: String,
        contentLength: Long,
      ) = Unit
      override fun onShowFileChooser(
        callback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) = Unit
    }

  private fun waitForUiCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      composeRule.waitForIdle()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      if (predicate()) return
      Thread.sleep(15)
    }
    composeRule.waitForIdle()
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertTrue("Timed out waiting for P23 condition", predicate())
  }

  @Test
  fun test01_sharedSessionProfileBetweenPrivateTabsNormalIsolationAndFinalTabCleanup() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true)
    val defaultCookies = bridge.profiles[Profile.DEFAULT_PROFILE_NAME]!!.cookieManager
    defaultCookies.setCookie("https://bank.example/", "NORMAL_AUTH=norm123")
    bridge.profiles[Profile.DEFAULT_PROFILE_NAME]!!.webStorageKeys["https://bank.example"] = "normal_state"

    val controller = WebViewController(privacyBridge = bridge)
    controller.setThirdPartyCookiePolicies(mapOf("partner.example" to true))
    controller.thirdPartyCookieApplier = { _, _ -> }

    // Open normal tab + two private tabs
    val normalWv =
      controller.getOrCreateWebView(
        context = context,
        tabId = "norm-1",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = false,
      )
    val privWv1 =
      controller.getOrCreateWebView(
        context = context,
        tabId = "priv-1",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = true,
      )
    val privWv2 =
      controller.getOrCreateWebView(
        context = context,
        tabId = "priv-2",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = true,
      )

    assertNull(controller.getPrivateProfileNameForTab("norm-1"))
    assertNull(bridge.attachedWebViews[normalWv])
    val sessionProfile = controller.getPrivateProfileNameForTab("priv-1")
    assertNotNull(sessionProfile)
    assertTrue(PrivateSessionCoordinator.isObsidianPrivateProfileName(sessionProfile))
    assertEquals(sessionProfile, controller.getPrivateProfileNameForTab("priv-2"))
    assertEquals(sessionProfile, bridge.attachedWebViews[privWv1])
    assertEquals(sessionProfile, bridge.attachedWebViews[privWv2])
    assertEquals(2, controller.activePrivateTabCountForTest())

    // Multi-tab private session shares isolated cookies/storage while staying invisible to normal Default profile
    val privProfileState = bridge.profiles[sessionProfile]!!
    privProfileState.cookieManager.setCookie("https://bank.example/", "PRIV_SESSION=p_secret")
    privProfileState.webStorageKeys["https://bank.example"] = "private_state"
    assertEquals("PRIV_SESSION=p_secret", bridge.getProfileCookieManager(sessionProfile!!)!!.getCookie("https://bank.example/"))
    assertEquals("NORMAL_AUTH=norm123", defaultCookies.getCookie("https://bank.example/"))
    assertFalse(controller.isThirdPartyCookiesAllowedForTab("priv-1", "https://partner.example/"))
    assertTrue(controller.isThirdPartyCookiesAllowedForTab("norm-1", "https://partner.example/"))

    // Load URL in private tabs so FP salts are initialized
    controller.loadUrl("priv-1", "https://bank.example/")
    controller.loadUrl("priv-2", "https://bank.example/")
    assertTrue(controller.hasPrivateFingerprintSaltForTest("priv-1"))
    assertTrue(controller.hasPrivateFingerprintSaltForTest("priv-2"))

    // Closing intermediate private tab destroys its WebView & FP salt but keeps shared session profile alive
    controller.destroyTab("priv-1")
    assertFalse(controller.hasWebView("priv-1"))
    assertFalse(controller.hasPrivateFingerprintSaltForTest("priv-1"))
    assertTrue(controller.hasWebView("priv-2"))
    assertEquals(1, controller.activePrivateTabCountForTest())
    assertTrue(bridge.deletedProfiles.isEmpty())
    assertEquals("PRIV_SESSION=p_secret", bridge.getProfileCookieManager(sessionProfile)!!.getCookie("https://bank.example/"))

    // Verify WebView destruction happens BEFORE ProfileStore deletion when final private tab closes
    var priv2StillInControllerAtDeleteTime = true
    bridge.onBeforeDeleteProfile = { deletingName ->
      if (deletingName == sessionProfile) {
        priv2StillInControllerAtDeleteTime = controller.hasWebView("priv-2")
      }
    }
    controller.destroyTab("priv-2")

    assertFalse("WebView must be removed and destroyed before ProfileStore deletion", priv2StillInControllerAtDeleteTime)
    assertFalse(controller.hasWebView("priv-2"))
    assertFalse(controller.hasPrivateFingerprintSaltForTest("priv-2"))
    assertEquals(0, controller.activePrivateTabCountForTest())
    assertNull(controller.activePrivateSessionProfileNameForTest())
    assertEquals(listOf(sessionProfile), bridge.deletedProfiles)
    assertNull(bridge.profiles[sessionProfile])
    assertFalse(privProfileState.cookieManager.hasCookies())
    assertTrue(privProfileState.webStorageKeys.isEmpty())

    // Normal profile cookies & storage remain completely untouched
    assertEquals("NORMAL_AUTH=norm123", defaultCookies.getCookie("https://bank.example/"))
    assertEquals("normal_state", bridge.profiles[Profile.DEFAULT_PROFILE_NAME]!!.webStorageKeys["https://bank.example"])
  }

  @Test
  fun test02_privateDownloadUsesPrivateCookiesStripsAttributionAndNeverEntersRoom() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()

    try {
      val dao = db.browserDao()
      val repository = BrowserRepository(dao, prefs)
      val bridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true)
      val controller = WebViewController(privacyBridge = bridge)
      val viewModel =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repository,
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]

      val normalCookieCalls = AtomicInteger(0)
      controller.normalCookieProvider = { url ->
        normalCookieCalls.incrementAndGet()
        if (url.contains("files.example")) "NORMAL_DL_COOKIE=norm_cookie_val" else null
      }
      val downloadIdSeq = AtomicLong(100L)
      val capturedRequests = CopyOnWriteArrayList<DownloadManager.Request>()
      controller.downloadEnqueuer = { _, req ->
        capturedRequests.add(req)
        downloadIdSeq.incrementAndGet()
      }

      // Add a persistent bookmark to verify private session cleanup never deletes bookmarks
      viewModel.addBookmark("Keep Bookmark", "https://keep.example")
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      val normalTabId = viewModel.uiState.value.activeTab.id
      controller.getOrCreateWebView(
        context = context,
        tabId = normalTabId,
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = viewModel,
        isPrivate = false,
      )

      // Open private tab
      viewModel.openNewPrivateTab("https://files.example/")
      val privateTabId = viewModel.uiState.value.activeTab.id
      assertTrue(viewModel.uiState.value.activeTab.isPrivate)
      controller.getOrCreateWebView(
        context = context,
        tabId = privateTabId,
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = viewModel,
        isPrivate = true,
      )

      val privProfileName = controller.getPrivateProfileNameForTab(privateTabId)!!
      bridge.getProfileCookieManager(privProfileName)!!.setCookie(
        "https://files.example/secret-report.pdf",
        "PRIV_DL_COOKIE=priv_cookie_val",
      )

      // 1. Trigger private download
      val privRequest =
        controller.handleDownloadRequest(
          context = context,
          tabId = privateTabId,
          url = "https://files.example/secret-report.pdf",
          userAgent = "ObsidianTest",
          contentDisposition = null,
          mimeType = "application/pdf",
          contentLength = 2048L,
          callbacks = viewModel,
        )
      assertNotNull(privRequest)
      // Must NOT touch normalCookieProvider / CookieManager.getInstance()
      assertEquals(0, normalCookieCalls.get())

      // Check private DownloadManager.Request headers & visibility metadata via Android Request fields
      val headersField = DownloadManager.Request::class.java.getDeclaredField("mRequestHeaders").apply {
        isAccessible = true
      }
      @Suppress("UNCHECKED_CAST")
      val rawHeaders = headersField.get(privRequest) as? List<android.util.Pair<String, String>>
      val cookieHeader = rawHeaders?.firstOrNull { it.first.equals("Cookie", ignoreCase = true) }?.second
      assertEquals("PRIV_DL_COOKIE=priv_cookie_val", cookieHeader)

      val descField = DownloadManager.Request::class.java.getDeclaredField("mDescription").apply {
        isAccessible = true
      }
      assertEquals("Private download", descField.get(privRequest)?.toString())

      val visibleField =
        DownloadManager.Request::class.java.getDeclaredField("mIsVisibleInDownloadsUi").apply {
          isAccessible = true
        }
      assertEquals(false, visibleField.get(privRequest))

      // Transient record stored in memory only, zero rows in Room downloads
      assertEquals(1, controller.getTransientPrivateDownloadsForTest().size)
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertTrue(runBlocking { dao.observeDownloads().first() }.isEmpty())

      // 2. Trigger normal download
      val normRequest =
        controller.handleDownloadRequest(
          context = context,
          tabId = normalTabId,
          url = "https://files.example/public-guide.pdf",
          userAgent = "ObsidianTest",
          contentDisposition = null,
          mimeType = "application/pdf",
          contentLength = 4096L,
          callbacks = viewModel,
        )
      assertNotNull(normRequest)
      assertEquals(1, normalCookieCalls.get())
      @Suppress("UNCHECKED_CAST")
      val normHeaders = headersField.get(normRequest) as? List<android.util.Pair<String, String>>
      assertEquals(
        "NORMAL_DL_COOKIE=norm_cookie_val",
        normHeaders?.firstOrNull { it.first.equals("Cookie", ignoreCase = true) }?.second,
      )
      assertEquals("Downloading with Obsidian", descField.get(normRequest)?.toString())

      Shadows.shadowOf(Looper.getMainLooper()).idle()
      val roomDownloads = runBlocking { dao.observeDownloads().first() }
      assertEquals(1, roomDownloads.size)
      assertEquals("public-guide.pdf", roomDownloads[0].fileName)
      assertEquals("https://files.example/public-guide.pdf", roomDownloads[0].url)

      // 3. Close final private tab: transient records cleared, Room downloads & bookmarks intact
      viewModel.closeTab(privateTabId)
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      assertTrue(controller.getTransientPrivateDownloadsForTest().isEmpty())
      assertEquals("Private browsing data cleared", viewModel.uiState.value.statusMessage)
      assertEquals(1, runBlocking { dao.observeDownloads().first() }.size)
      assertTrue(viewModel.uiState.value.bookmarks.any { it.url == "https://keep.example" })
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun test03_privateSubresourceRewriteTransportUsesProfileCookieStoreWithoutLeakingNormalCookies() {
    val receivedCookiesOnServer = CopyOnWriteArrayList<String>()
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/asset.js") { exchange ->
      receivedCookiesOnServer.add(exchange.requestHeaders.getFirst("Cookie") ?: "")
      exchange.responseHeaders.add("Set-Cookie", "priv_session_token=secret77; Path=/")
      val body = "console.log('ok');".toByteArray()
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      val port = server.address.port
      val context = ApplicationProvider.getApplicationContext<Context>()
      val backend =
        object : AdBlockEngineBackend {
          @Volatile override var isClosed = false
          override fun checkNetworkRequest(
            url: String,
            sourceUrl: String,
            requestType: String,
            method: String,
          ): AdBlockDecision {
            return if (url.contains("utm_source=1")) {
              AdBlockDecision(
                matched = false,
                important = false,
                matchedFilter = "||127.0.0.1^\$removeparam=utm_source",
                exceptionRule = null,
                redirect = null,
                rewrittenUrl = url.substringBefore("?"),
              )
            } else {
              AdBlockDecision.NOT_MATCHED
            }
          }
          override fun getCosmeticResources(url: String) = com.example.engine.adblock.CosmeticResources.EMPTY
          override fun getHiddenClassIdSelectors(
            classes: List<String>,
            ids: List<String>,
            exceptions: List<String>,
          ) = emptyList<String>()
          override fun close() {
            isClosed = true
          }
        }
      val runtime = AdBlockRuntime()
      runtime.initializeWithBackendForTest("||127.0.0.1^\$removeparam=utm_source", backend)

      val bridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true)
      val defaultCookies = bridge.profiles[Profile.DEFAULT_PROFILE_NAME]!!.cookieManager
      defaultCookies.setCookie("http://127.0.0.1:$port/asset.js", "normal_leak=should_not_send")

      val controller = WebViewController(adBlockRuntime = runtime, privacyBridge = bridge)
      controller.thirdPartyCookieApplier = { _, _ -> }
      val privWv =
        controller.getOrCreateWebView(
          context = context,
          tabId = "priv-sub-1",
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = noOpCallbacks,
          isPrivate = true,
        )
      controller.loadUrl("priv-sub-1", "http://127.0.0.1:$port/index.html")
      val sessionProfile = controller.getPrivateProfileNameForTab("priv-sub-1")!!
      val privCm = bridge.getProfileCookieManager(sessionProfile)!!

      val client = privWv.webViewClient
      // First rewrite request receives Set-Cookie from server into private CookieManager ONLY
      val req1 =
        FakeWebResourceRequest(
          rawUrl = "http://127.0.0.1:$port/asset.js?utm_source=1",
          mainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
        )
      val resp1 = client.shouldInterceptRequest(privWv, req1)
      assertNotNull(resp1)
      assertEquals(200, resp1!!.statusCode)
      resp1.data.use { it.readBytes() }

      assertEquals("priv_session_token=secret77", privCm.getCookie("http://127.0.0.1:$port/asset.js"))
      // Normal default CookieManager was never written with private cookie
      assertEquals("normal_leak=should_not_send", defaultCookies.getCookie("http://127.0.0.1:$port/asset.js"))

      // Second rewrite request reads from private CookieManager
      val req2 =
        FakeWebResourceRequest(
          rawUrl = "http://127.0.0.1:$port/asset.js?utm_source=1",
          mainFrame = false,
          headers = mapOf("Sec-Fetch-Dest" to "script"),
        )
      val resp2 = client.shouldInterceptRequest(privWv, req2)
      assertNotNull(resp2)
      resp2!!.data.use { it.readBytes() }
      assertEquals(listOf("", "priv_session_token=secret77"), receivedCookiesOnServer.toList())
    } finally {
      server.stop(0)
    }
  }

  @Test
  fun test04_privatePopupStagingAttachesSessionProfileAndFailsClosed() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true)
    val controller = WebViewController(privacyBridge = bridge)
    controller.thirdPartyCookieApplier = { _, _ -> }

    val openedTargets = CopyOnWriteArrayList<Pair<String, String>>()
    val blockedPopups = CopyOnWriteArrayList<Triple<String, String?, String>>()
    val callbacks =
      object : WebViewCallbacks by noOpCallbacks {
        override fun onOpenNewTabRequested(openerTabId: String, url: String): Boolean {
          openedTargets.add(openerTabId to url)
          return true
        }
        override fun onPopupBlocked(tabId: String, blockedUrl: String?, reason: String) {
          blockedPopups.add(Triple(tabId, blockedUrl, reason))
        }
      }

    val openerWv =
      controller.getOrCreateWebView(
        context = context,
        tabId = "priv-opener",
        settings = BrowserSettings(blockPopups = true),
        desktopMode = false,
        callbacks = callbacks,
        isPrivate = true,
      )
    val sessionProfile = controller.getPrivateProfileNameForTab("priv-opener")!!

    val msg1 = Message.obtain()
    msg1.obj = openerWv.WebViewTransport()
    val accepted =
      openerWv.webChromeClient?.onCreateWindow(openerWv, false, true, msg1) == true
    assertTrue(accepted)
    val stagingWv = (msg1.obj as WebView.WebViewTransport).webView!!
    assertEquals(sessionProfile, bridge.attachedWebViews[stagingWv])
    stagingWv.webViewClient.shouldOverrideUrlLoading(
      stagingWv,
      FakeWebResourceRequest("https://allowed-popup.example/path", mainFrame = true, gesture = true),
    )
    assertEquals(listOf("priv-opener" to "https://allowed-popup.example/path"), openedTargets.toList())
    assertEquals(0, controller.getPendingPopupCountForTest())

    // Now fail attachment for staging WebView: MUST fail closed cleanly without opening tab
    bridge.failStagingAttachmentOnly = true
    val msg2 = Message.obtain()
    msg2.obj = openerWv.WebViewTransport()
    val rejected =
      openerWv.webChromeClient?.onCreateWindow(openerWv, false, true, msg2) == true
    assertFalse(rejected)
    assertTrue(blockedPopups.any { it.first == "priv-opener" && it.third.contains("isolated WebView profile") })
    assertEquals(0, controller.getPendingPopupCountForTest())
  }

  @Test
  fun test05_failClosedWhenMultiProfileUnsupported() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val unsupportedBridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = false)
    val controller = WebViewController(privacyBridge = unsupportedBridge)
    assertFalse(controller.isMultiProfileIsolationSupported)
    assertNull(controller.registerPrivateTab("any-priv"))

    var threw = false
    try {
      controller.getOrCreateWebView(
        context = context,
        tabId = "any-priv",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = true,
      )
    } catch (_: IllegalStateException) {
      threw = true
    }
    assertTrue("WebViewController must throw rather than fall back to Default profile", threw)
    assertFalse(controller.hasWebView("any-priv"))

    // Partial attach failure also throws cleanly without leaving leaked tab registration
    val flakyBridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true).apply {
      failAttachmentCount = 1
    }
    val flakyController = WebViewController(privacyBridge = flakyBridge)
    var attachThrew = false
    try {
      flakyController.getOrCreateWebView(
        context = context,
        tabId = "flaky-priv",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = true,
      )
    } catch (_: IllegalStateException) {
      attachThrew = true
    }
    assertTrue(attachThrew)
    assertEquals(0, flakyController.activePrivateTabCountForTest())

    // BrowserViewModel fail-closed gate
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()
    try {
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = BrowserRepository(db.browserDao(), prefs),
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      assertFalse(vm.uiState.value.canOpenPrivateTab)
      vm.openNewPrivateTab("https://blocked-private.example")
      assertEquals(1, vm.uiState.value.tabs.size)
      assertFalse(vm.uiState.value.activeTab.isPrivate)
      assertTrue(vm.uiState.value.privateUnsupportedDialogVisible)
      vm.dismissPrivateUnsupportedDialog()
      assertFalse(vm.uiState.value.privateUnsupportedDialogVisible)
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun test06_crashOrphanCleanupBurnAllAndRendererGoneProtection() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true)
    // Simulated leftover profiles from an earlier killed/crashed process
    bridge.profiles["obsidian_private_s_crashed1"] = FakeProfileState("obsidian_private_s_crashed1").apply {
      cookieManager.setCookie("https://crashed.example/", "LEFTOVER=1")
    }
    bridge.profiles["obsidian_private_legacytab9"] = FakeProfileState("obsidian_private_legacytab9")
    bridge.profiles["user_third_party_profile"] = FakeProfileState("user_third_party_profile")
    bridge.profiles[Profile.DEFAULT_PROFILE_NAME]!!.cookieManager.setCookie("https://keep.example/", "OK=1")

    val controller = WebViewController(privacyBridge = bridge)
    controller.thirdPartyCookieApplier = { _, _ -> }
    val liveSession = controller.registerPrivateTab("live-1")!!
    bridge.profiles[liveSession] = FakeProfileState(liveSession).apply {
      cookieManager.setCookie("https://live.example/", "LIVE=1")
    }

    // Startup sweep deletes ONLY orphaned obsidian_private_* profiles, leaving live & Default untouched
    val removedCount = controller.cleanupOrphanedPrivateProfiles()
    assertEquals(2, removedCount)
    assertNull(bridge.profiles["obsidian_private_s_crashed1"])
    assertNull(bridge.profiles["obsidian_private_legacytab9"])
    assertNotNull(bridge.profiles[liveSession])
    assertNotNull(bridge.profiles[Profile.DEFAULT_PROFILE_NAME])
    assertNotNull(bridge.profiles["user_third_party_profile"])

    // Idempotent second call removes 0
    assertEquals(0, controller.cleanupOrphanedPrivateProfiles())

    // Renderer crash destroys only crashed WebView while preserving active session profile for recovery
    val crashCallbacks =
      object : WebViewCallbacks by noOpCallbacks {}
    val liveWv =
      controller.getOrCreateWebView(
        context = context,
        tabId = "live-1",
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = crashCallbacks,
        isPrivate = true,
      )
    liveWv.webViewClient.onRenderProcessGone(liveWv, null)
    assertFalse(controller.hasWebView("live-1"))
    assertEquals(liveSession, controller.activePrivateSessionProfileNameForTest())

    // DestroyAll tears down everything and cleans up orphans cleanly
    controller.destroyAll()
    assertNull(controller.activePrivateSessionProfileNameForTest())
    assertEquals(0, controller.activePrivateTabCountForTest())
    assertNull(bridge.profiles[liveSession])
  }

  @Test
  fun test07_composeUiPrivateDistinctionAndDisclosures() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }

    // Supported MULTI_PROFILE UI verification (normal home untouched vs private home info + indicators)
    val supportedStore = ViewModelStore()
    try {
      val repo = BrowserRepository(db.browserDao(), prefs)
      val bridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = true)
      val vm =
        ViewModelProvider(
          supportedStore,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = WebViewController(privacyBridge = bridge),
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      val showTabsState = androidx.compose.runtime.mutableStateOf(false)
      composeRule.setContent {
        ObsidianBrowserTheme {
          if (showTabsState.value) {
            TabsScreen(viewModel = vm, onNavigateBack = { showTabsState.value = false })
          } else {
            BrowserScreen(
              viewModel = vm,
              onNavigateToTabs = { showTabsState.value = true },
              onNavigateToBookmarks = {},
              onNavigateToHistory = {},
              onNavigateToDownloads = {},
              onNavigateToSettings = {},
            )
          }
        }
      }

      // Normal homepage obeys AGENTS.md rules: no private info card, no Speed Dial / New Tab labels
      composeRule.waitForIdle()
      assertEquals(0, composeRule.onAllNodesWithText("Speed Dial").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("New Tab").fetchSemanticsNodes().size)
      composeRule.onNodeWithTag("incognito_home_page").assertDoesNotExist()
      composeRule.onNodeWithTag("private_home_info_card").assertDoesNotExist()
      composeRule.onNodeWithTag("private_mode_indicator").assertDoesNotExist()
      composeRule.onNodeWithTag("nav_strip_bookmarks").assertIsDisplayed()
      composeRule.onNodeWithTag("nav_strip_history").assertIsDisplayed()
      composeRule.onNodeWithTag("shortcut_grid").assertIsDisplayed()

      // Switch to TabsScreen, tap enabled New Private Tab FAB
      showTabsState.value = true
      waitForUiCondition { composeRule.onAllNodesWithTag("new_private_tab_fab").fetchSemanticsNodes().isNotEmpty() }
      composeRule.onNodeWithTag("private_browsing_unavailable_banner").assertDoesNotExist()
      composeRule.onNodeWithTag("new_private_tab_fab").assertIsEnabled().performClick()

      waitForUiCondition { vm.uiState.value.activeTab.isPrivate && !showTabsState.value }
      composeRule.onNodeWithTag("private_mode_indicator").assertIsDisplayed()
      composeRule.onNodeWithTag("incognito_home_page").assertIsDisplayed()
      composeRule.onNodeWithTag("private_home_info_card").assertIsDisplayed()
      composeRule.onNodeWithText(
        context.getString(R.string.private_session_title),
      ).assertIsDisplayed()
      composeRule.onNodeWithText(
        context.getString(R.string.private_session_network_disclaimer),
      ).assertIsDisplayed()
      // Incognito NTP must NOT show public-mode nav strip or public Speed Dial shortcuts
      composeRule.onNodeWithTag("nav_strip_bookmarks").assertDoesNotExist()
      composeRule.onNodeWithTag("nav_strip_history").assertDoesNotExist()
      composeRule.onNodeWithTag("nav_strip_add_button").assertDoesNotExist()
      composeRule.onNodeWithTag("shortcut_grid").assertDoesNotExist()
      composeRule.onNodeWithTag("shortcut_tile_add").assertDoesNotExist()

      // Switch back to TabsScreen and verify Private badge on card
      val privateId = vm.uiState.value.activeTab.id
      showTabsState.value = true
      waitForUiCondition {
        composeRule.onAllNodesWithTag("tab_card_$privateId").fetchSemanticsNodes().isNotEmpty()
      }
      composeRule.onNodeWithTag("tabs_grid").performScrollToNode(hasTestTag("tab_card_$privateId"))
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("tab_private_badge_$privateId", useUnmergedTree = true).assertIsDisplayed()
    } finally {
      supportedStore.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun test08_composeUiUnsupportedMultiProfileDisabledControlsAndDialog() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }

    // Unsupported MULTI_PROFILE UI verification (disabled controls + banner + details dialog)
    val unsupportedStore = ViewModelStore()
    try {
      val repo = BrowserRepository(db.browserDao(), prefs)
      val unsupportedBridge = FakeProfileStorePrivacyBridge(isMultiProfileSupported = false)
      val unsupportedVm =
        ViewModelProvider(
          unsupportedStore,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = WebViewController(privacyBridge = unsupportedBridge),
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      val showTabsState = androidx.compose.runtime.mutableStateOf(true)
      composeRule.setContent {
        ObsidianBrowserTheme {
          if (showTabsState.value) {
            TabsScreen(viewModel = unsupportedVm, onNavigateBack = { showTabsState.value = false })
          } else {
            BrowserScreen(
              viewModel = unsupportedVm,
              onNavigateToTabs = { showTabsState.value = true },
              onNavigateToBookmarks = {},
              onNavigateToHistory = {},
              onNavigateToDownloads = {},
              onNavigateToSettings = {},
            )
          }
        }
      }

      composeRule.waitForIdle()
      composeRule.onNodeWithTag("private_browsing_unavailable_banner").assertIsDisplayed()
      composeRule.onNodeWithTag("new_private_tab_fab").assertIsNotEnabled()
      composeRule.onNodeWithTag("private_unavailable_details_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("private_unsupported_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("private_unsupported_ok_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("private_unsupported_dialog").assertDoesNotExist()

      // Also check BrowserScreen overflow menu disables private tab item
      showTabsState.value = false
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_open_private_tab").assertIsNotEnabled()
    } finally {
      unsupportedStore.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }
}
