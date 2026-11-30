package com.example

import android.content.Context
import android.net.http.SslCertificate
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebSettings
import android.webkit.WebViewClient
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.SafeBrowsingResponseCompat
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.security.HttpsOnlyBlockReason
import com.example.engine.security.HttpsOnlyWarningInfo
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.SafeBrowsingResponseHandle
import com.example.engine.security.SafeBrowsingWarningInfo
import com.example.engine.security.SslErrorDecisionHandle
import com.example.engine.security.SslErrorInfo
import com.example.engine.security.WebViewSecurityBridge
import com.example.ui.BrowserViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebViewSecurityRobolectricTest {

  private val testDispatcher = StandardTestDispatcher()

  private class RecordingSecurityBridge(
    override var isSafeBrowsingEnableSupported: Boolean = true,
    override var isStartSafeBrowsingSupported: Boolean = true,
    override var isSafeBrowsingHitSupported: Boolean = true,
    override var isSafeBrowsingBackToSafetySupported: Boolean = true,
    override var isSafeBrowsingProceedSupported: Boolean = true,
  ) : WebViewSecurityBridge {
    override val isWebResourceErrorCodeSupported: Boolean = false
    override val isWebResourceErrorDescriptionSupported: Boolean = false

    val startCallCount = AtomicInteger(0)
    val appliedSafeBrowsingValues = mutableListOf<Boolean>()
    val sslHandlerEvents = mutableListOf<String>()

    override fun applySafeBrowsingEnabled(webSettings: WebSettings, enabled: Boolean) {
      if (!isSafeBrowsingEnableSupported) return
      appliedSafeBrowsingValues.add(enabled)
    }

    override fun startSafeBrowsing(context: Context, onInitialized: (Boolean) -> Unit) {
      if (!isStartSafeBrowsingSupported) {
        onInitialized(false)
        return
      }
      startCallCount.incrementAndGet()
      onInitialized(true)
    }

    override fun wrapResponse(response: SafeBrowsingResponseCompat): SafeBrowsingResponseHandle {
      return object : SafeBrowsingResponseHandle {
        override fun backToSafety(report: Boolean) {}
        override fun proceed(report: Boolean) {}
      }
    }

    override fun wrapSslHandler(handler: SslErrorHandler): SslErrorDecisionHandle {
      return object : SslErrorDecisionHandle {
        override fun cancel() {
          sslHandlerEvents.add("cancel")
        }

        override fun proceed() {
          sslHandlerEvents.add("proceed")
        }
      }
    }
  }

  private class RecordingSafeBrowsingHandle : SafeBrowsingResponseHandle {
    var backToSafetyCalls = 0
      private set
    var lastBackToSafetyReport: Boolean? = null
      private set
    var proceedCalls = 0
      private set
    var lastProceedReport: Boolean? = null
      private set

    override fun backToSafety(report: Boolean) {
      backToSafetyCalls++
      lastBackToSafetyReport = report
    }

    override fun proceed(report: Boolean) {
      proceedCalls++
      lastProceedReport = report
    }
  }

  private fun noOpCallbacks(
    onSslWarning: (SslErrorInfo) -> Unit = {},
    onHttpsOnlyWarning: (HttpsOnlyWarningInfo) -> Unit = {},
    onSafeBrowsingWarning: (SafeBrowsingWarningInfo) -> Unit = {},
  ): WebViewCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onProgressChanged(tabId: String, progress: Int) {}
      override fun onTitleChanged(tabId: String, title: String) {}
      override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onPageError(tabId: String, errorDescription: String) {}
      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
      override fun onDownloadRequested(systemDownloadId: Long, fileName: String, url: String, mimeType: String, contentLength: Long) {}
      override fun onShowFileChooser(callback: android.webkit.ValueCallback<Array<android.net.Uri>>, acceptTypes: Array<String>?, allowMultiple: Boolean): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
      override fun onSslErrorWarning(info: SslErrorInfo) = onSslWarning(info)
      override fun onHttpsOnlyWarning(info: HttpsOnlyWarningInfo) = onHttpsOnlyWarning(info)
      override fun onSafeBrowsingWarning(info: SafeBrowsingWarningInfo) = onSafeBrowsingWarning(info)
    }

  /**
   * Builds a genuine DER-encoded X.509 certificate using standard JDK security APIs
   * so Robolectric's SslCertificate preserves x509Certificate + SHA-256 fingerprint.
   */
  private fun buildSelfSignedX509Certificate(
    subjectCn: String,
    issuerCn: String,
    serialNumber: Long,
    notBefore: Date,
    notAfter: Date,
  ): X509Certificate {
    val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    val sha256WithRsaAlgId =
      derSequence(
        derOid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)),
        byteArrayOf(0x05, 0x00), // NULL
      )
    val tbsCertificate =
      derSequence(
        derInteger(BigInteger.valueOf(serialNumber).toByteArray()),
        sha256WithRsaAlgId,
        derSingleCnName(issuerCn),
        derSequence(derUtcTime(notBefore), derUtcTime(notAfter)),
        derSingleCnName(subjectCn),
        keyPair.public.encoded, // Already valid SubjectPublicKeyInfo DER
      )
    val signatureBytes =
      Signature.getInstance("SHA256withRSA").run {
        initSign(keyPair.private)
        update(tbsCertificate)
        sign()
      }
    val certDer =
      derSequence(
        tbsCertificate,
        sha256WithRsaAlgId,
        derBitString(signatureBytes),
      )
    return CertificateFactory.getInstance("X.509")
      .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
  }

  private fun derTag(tag: Int, content: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    out.write(tag)
    val len = content.size
    when {
      len < 128 -> out.write(len)
      len < 256 -> {
        out.write(0x81)
        out.write(len)
      }
      else -> {
        out.write(0x82)
        out.write((len shr 8) and 0xFF)
        out.write(len and 0xFF)
      }
    }
    out.write(content)
    return out.toByteArray()
  }

  private fun derSequence(vararg parts: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    parts.forEach { out.write(it) }
    return derTag(0x30, out.toByteArray())
  }

  private fun derSet(vararg parts: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    parts.forEach { out.write(it) }
    return derTag(0x31, out.toByteArray())
  }

  private fun derInteger(bytes: ByteArray): ByteArray = derTag(0x02, bytes)

  private fun derOid(bytes: ByteArray): ByteArray = derTag(0x06, bytes)

  private fun derBitString(bytes: ByteArray): ByteArray = derTag(0x03, byteArrayOf(0x00) + bytes)

  private fun derSingleCnName(cn: String): ByteArray {
    val cnOid = derOid(byteArrayOf(0x55, 0x04, 0x03)) // 2.5.4.3 id-at-commonName
    val cnVal = derTag(0x0C, cn.toByteArray(StandardCharsets.UTF_8)) // UTF8String
    return derSequence(derSet(derSequence(cnOid, cnVal)))
  }

  private fun derUtcTime(date: Date): ByteArray {
    val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }
    return derTag(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII))
  }

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `mixed content defaults strictly to MIXED_CONTENT_NEVER_ALLOW across all WebViews`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = WebViewController(securityBridge = RecordingSecurityBridge())
    val callbacks = noOpCallbacks()

    try {
      val webView1 = controller.getOrCreateWebView(context, "tab-1", BrowserSettings(), false, callbacks)
      val webView2 = controller.getOrCreateWebView(context, "tab-2", BrowserSettings(darkWebContent = false), true, callbacks)

      assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView1.settings.mixedContentMode)
      assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView2.settings.mixedContentMode)

      controller.applySettings("tab-1", webView1, BrowserSettings(javaScriptEnabled = false), desktopMode = true)
      assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView1.settings.mixedContentMode)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `onReceivedSslError fails closed by canceling immediately and surfaces certificate metadata`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = RecordingSecurityBridge()
    val controller = WebViewController(securityBridge = bridge)
    val captured = mutableListOf<SslErrorInfo>()
    val callbacks = noOpCallbacks(onSslWarning = { captured.add(it) })

    try {
      val webView = controller.getOrCreateWebView(context, "tab-ssl", BrowserSettings(), false, callbacks)
      val x509 =
        buildSelfSignedX509Certificate(
          subjectCn = "bad.example",
          issuerCn = "Untrusted Test CA",
          serialNumber = 101L,
          notBefore = Date(1_700_000_000_000L),
          notAfter = Date(1_730_000_000_000L),
        )
      val cert = SslCertificate(x509)
      val sslError = SslError(SslError.SSL_UNTRUSTED, cert, "https://bad.example/checkout")
      val handler = Shadow.newInstanceOf(SslErrorHandler::class.java)

      Shadows.shadowOf(webView).webViewClient.onReceivedSslError(webView, handler, sslError)

      assertEquals(listOf("cancel"), bridge.sslHandlerEvents)
      assertEquals(1, captured.size)
      val info = captured.first()
      assertEquals("tab-ssl", info.tabId)
      assertEquals("bad.example", info.host)
      assertEquals(SslError.SSL_UNTRUSTED, info.primaryError)
      assertEquals("Untrusted certificate authority", info.errorCategoryLabel)
      assertEquals("Untrusted Test CA", info.issuerName)
      assertEquals("bad.example", info.issuedToName)
      assertTrue(info.sha256Fingerprint.contains(":"))
      assertEquals(SslErrorInfo.sha256ColonHex(x509.encoded), info.sha256Fingerprint)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `ssl override is strictly scoped to host tab error and certificate fingerprint for session only`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = RecordingSecurityBridge()
    val controller = WebViewController(securityBridge = bridge)
    val captured = mutableListOf<SslErrorInfo>()
    val callbacks = noOpCallbacks(onSslWarning = { captured.add(it) })

    try {
      val webView1 = controller.getOrCreateWebView(context, "tab-1", BrowserSettings(), false, callbacks)
      val webView2 = controller.getOrCreateWebView(context, "tab-2", BrowserSettings(), false, callbacks)

      val originalX509 =
        buildSelfSignedX509Certificate(
          subjectCn = "self.example",
          issuerCn = "Self CA",
          serialNumber = 201L,
          notBefore = Date(1_700_000_000_000L),
          notAfter = Date(1_730_000_000_000L),
        )
      val originalError = SslError(SslError.SSL_UNTRUSTED, SslCertificate(originalX509), "https://self.example/page")

      val initialHandler = Shadow.newInstanceOf(SslErrorHandler::class.java)
      Shadows.shadowOf(webView1).webViewClient.onReceivedSslError(webView1, initialHandler, originalError)
      assertEquals("cancel", bridge.sslHandlerEvents.last())

      val info = captured.single()
      // Explicit user confirmation records session override for (tab-1, self.example, SSL_UNTRUSTED, fingerprint)
      controller.allowSslExceptionForTabSession("tab-1", info)

      // Matching host + tab-1 + same error + same fingerprint -> proceeds
      val matchingHandler = Shadow.newInstanceOf(SslErrorHandler::class.java)
      Shadows.shadowOf(webView1).webViewClient.onReceivedSslError(webView1, matchingHandler, originalError)
      assertEquals("proceed", bridge.sslHandlerEvents.last())

      // Different tab (tab-2) for same host & cert -> MUST still cancel & warn!
      val otherTabHandler = Shadow.newInstanceOf(SslErrorHandler::class.java)
      Shadows.shadowOf(webView2).webViewClient.onReceivedSslError(webView2, otherTabHandler, originalError)
      assertEquals("cancel", bridge.sslHandlerEvents.last())

      // Same tab-1 & host, DIFFERENT cert fingerprint -> MUST cancel & warn!
      val rotatedX509 =
        buildSelfSignedX509Certificate(
          subjectCn = "self.example",
          issuerCn = "Rogue CA",
          serialNumber = 202L,
          notBefore = Date(1_700_000_000_000L),
          notAfter = Date(1_730_000_000_000L),
        )
      val rotatedError = SslError(SslError.SSL_UNTRUSTED, SslCertificate(rotatedX509), "https://self.example/page")
      val rotatedHandler = Shadow.newInstanceOf(SslErrorHandler::class.java)
      Shadows.shadowOf(webView1).webViewClient.onReceivedSslError(webView1, rotatedHandler, rotatedError)
      assertEquals("cancel", bridge.sslHandlerEvents.last())

      // Same tab-1 & cert, DIFFERENT error code -> MUST cancel & warn!
      val mismatchError = SslError(SslError.SSL_IDMISMATCH, SslCertificate(originalX509), "https://self.example/page")
      val mismatchHandler = Shadow.newInstanceOf(SslErrorHandler::class.java)
      Shadows.shadowOf(webView1).webViewClient.onReceivedSslError(webView1, mismatchHandler, mismatchError)
      assertEquals("cancel", bridge.sslHandlerEvents.last())

      // Clearing tab context wipes the session exception cleanly
      controller.clearTabContext("tab-1")
      val afterClearHandler = Shadow.newInstanceOf(SslErrorHandler::class.java)
      Shadows.shadowOf(webView1).webViewClient.onReceivedSslError(webView1, afterClearHandler, originalError)
      assertEquals("cancel", bridge.sslHandlerEvents.last())
      assertEquals(listOf("cancel", "proceed", "cancel", "cancel", "cancel", "cancel"), bridge.sslHandlerEvents)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `safe browsing honors WebViewFeature gates on supported and unsupported providers`() {
    val context = ApplicationProvider.getApplicationContext<Context>()

    val supportedBridge = RecordingSecurityBridge()
    val supportedController = WebViewController(securityBridge = supportedBridge)
    try {
      assertTrue(supportedController.isSafeBrowsingFeatureSupported)
      val webView =
        supportedController.getOrCreateWebView(
          context,
          "tab-sb-1",
          BrowserSettings(safeBrowsingEnabled = true),
          false,
          noOpCallbacks(),
        )
      assertEquals(1, supportedBridge.startCallCount.get())
      assertEquals(listOf(true), supportedBridge.appliedSafeBrowsingValues)
      assertTrue(supportedController.isSafeBrowsingRuntimeReady)

      supportedController.applySettings(
        "tab-sb-1",
        webView,
        BrowserSettings(safeBrowsingEnabled = false),
        false,
      )
      assertEquals(listOf(true, false), supportedBridge.appliedSafeBrowsingValues)
    } finally {
      supportedController.destroyAll()
    }

    val unsupportedBridge =
      RecordingSecurityBridge(
        isSafeBrowsingEnableSupported = false,
        isStartSafeBrowsingSupported = false,
        isSafeBrowsingHitSupported = false,
        isSafeBrowsingBackToSafetySupported = false,
        isSafeBrowsingProceedSupported = false,
      )
    val unsupportedController = WebViewController(securityBridge = unsupportedBridge)
    try {
      assertFalse(unsupportedController.isSafeBrowsingFeatureSupported)
      unsupportedController.ensureSafeBrowsingInitialized(context)
      assertFalse(unsupportedController.isSafeBrowsingRuntimeReady)
      unsupportedController.getOrCreateWebView(
        context,
        "tab-sb-unsupported",
        BrowserSettings(safeBrowsingEnabled = true),
        false,
        noOpCallbacks(),
      )
      assertEquals(0, unsupportedBridge.startCallCount.get())
      assertTrue(unsupportedBridge.appliedSafeBrowsingValues.isEmpty())
    } finally {
      unsupportedController.destroyAll()
    }
  }

  @Test
  fun `safe browsing warning invokes backToSafety by default and proceed only on explicit override`() {
    val controller = WebViewController(securityBridge = RecordingSecurityBridge())
    val warnings = mutableListOf<SafeBrowsingWarningInfo>()
    val callbacks = noOpCallbacks(onSafeBrowsingWarning = { warnings.add(it) })

    try {
      val handle1 = RecordingSafeBrowsingHandle()
      controller.handleSafeBrowsingHitForTest(
        tabId = "tab-1",
        url = "https://phishing.example/login",
        threatType = WebViewClient.SAFE_BROWSING_THREAT_PHISHING,
        handle = handle1,
        callbacks = callbacks,
      )
      assertEquals(1, warnings.size)
      assertEquals("Deceptive / phishing site", warnings.first().threatLabel)
      assertTrue(warnings.first().canProceedWithOverride)

      controller.resolveSafeBrowsingWarning("tab-1", warnings.first().requestId, proceed = false)
      assertEquals(1, handle1.backToSafetyCalls)
      assertEquals(true, handle1.lastBackToSafetyReport)
      assertEquals(0, handle1.proceedCalls)

      val handle2 = RecordingSafeBrowsingHandle()
      controller.handleSafeBrowsingHitForTest(
        tabId = "tab-2",
        url = "https://malware.example/dl",
        threatType = WebViewClient.SAFE_BROWSING_THREAT_MALWARE,
        handle = handle2,
        callbacks = callbacks,
      )
      controller.resolveSafeBrowsingWarning("tab-2", warnings.last().requestId, proceed = true)
      assertEquals(1, handle2.proceedCalls)
      assertEquals(false, handle2.lastProceedReport)
      assertEquals(0, handle2.backToSafetyCalls)

      val handle3 = RecordingSafeBrowsingHandle()
      controller.handleSafeBrowsingHitForTest(
        tabId = "tab-3",
        url = "https://unwanted.example/app",
        threatType = WebViewClient.SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE,
        handle = handle3,
        callbacks = callbacks,
      )
      controller.destroyTab("tab-3")
      assertEquals(1, handle3.backToSafetyCalls)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun `viewmodel isolates warnings per tab clears stale dialogs and persists P12 security settings`() =
    runTest(testDispatcher) {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db =
        Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
          .allowMainThreadQueries()
          .setQueryExecutor(Runnable::run)
          .setTransactionExecutor(Runnable::run)
          .build()
      val prefs = BrowserPreferences(context)
      prefs.clearForTest()
      val repo = BrowserRepository(db.browserDao(), prefs)
      val bridge = RecordingSecurityBridge()
      val controller = WebViewController(securityBridge = bridge)
      val store = ViewModelStore()
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(repo, controller, ioDispatcher = testDispatcher),
        )[BrowserViewModel::class.java]
      advanceUntilIdle()

      try {
        val tab1Id = vm.uiState.value.activeTab.id
        val x509 =
          buildSelfSignedX509Certificate(
            subjectCn = "bad.test",
            issuerCn = "Bad CA",
            serialNumber = 301L,
            notBefore = Date(1_700_000_000_000L),
            notAfter = Date(1_730_000_000_000L),
          )
        val sslInfo =
          SslErrorInfo.fromSslError(
            tab1Id,
            SslError(SslError.SSL_EXPIRED, SslCertificate(x509), "https://bad.test/"),
          )

        vm.onSslErrorWarning(sslInfo)
        assertNotNull(vm.uiState.value.activeSslWarning)
        assertEquals("bad.test", vm.uiState.value.activeSslWarning?.host)

        vm.openInNewTab("https://safe.example")
        advanceUntilIdle()
        val tab2Id = vm.uiState.value.activeTab.id
        assertNull(vm.uiState.value.activeSslWarning)

        vm.selectTab(tab1Id)
        assertNotNull(vm.uiState.value.activeSslWarning)
        vm.dismissSslWarningGoBack(tab1Id)
        assertNull(vm.uiState.value.activeSslWarning)
        assertTrue(vm.uiState.value.activeTab.isHomePage)

        vm.onHttpsOnlyWarning(
          HttpsOnlyWarningInfo(
            tabId = tab2Id,
            originalHttpUrl = "http://legacy.example",
            upgradedHttpsUrl = "https://legacy.example",
            host = "legacy.example",
            reason = HttpsOnlyBlockReason.CONNECTION_UNAVAILABLE,
          )
        )
        vm.selectTab(tab2Id)
        assertNotNull(vm.uiState.value.activeHttpsOnlyWarning)
        vm.closeTab(tab2Id)
        assertNull(vm.uiState.value.httpsOnlyWarningsByTab[tab2Id])

        // Persist P12 security settings and wait cleanly for DataStore IO emission
        vm.setHttpsOnlyModeEnabled(true)
        vm.setSafeBrowsingEnabled(false)
        advanceUntilIdle()
        val savedSettings =
          withContext(Dispatchers.Default) {
            prefs.settingsFlow.first {
              it.httpsUpgradeMode == HttpsUpgradeMode.HTTPS_ONLY && !it.safeBrowsingEnabled
            }
          }
        assertEquals(HttpsUpgradeMode.HTTPS_ONLY, savedSettings.httpsUpgradeMode)
        assertFalse(savedSettings.safeBrowsingEnabled)
      } finally {
        store.clear()
        advanceUntilIdle()
        controller.destroyAll()
        db.close()
        prefs.clearForTest()
      }
    }
}
