package com.example

import android.content.Context
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.WebViewRequestInterceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebViewInterceptionRobolectricTest {

  private class FakeWebResourceRequest(
    private val rawUrl: String,
    private val mainFrame: Boolean,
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

  private val noOpCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) {}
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
        callback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  @Test
  fun `tabs isolate top-level page context handle redirects and clean up on close`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val runtime = AdBlockRuntime()
    val controller = WebViewController(runtime)

    try {
      val webViewA =
        controller.getOrCreateWebView(
          context = context,
          tabId = "tab-a",
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = noOpCallbacks,
        )
      val webViewB =
        controller.getOrCreateWebView(
          context = context,
          tabId = "tab-b",
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = noOpCallbacks,
        )

      val clientA = Shadows.shadowOf(webViewA).webViewClient
      val clientB = Shadows.shadowOf(webViewB).webViewClient

      // Initial loads set per-tab contexts independently
      controller.loadUrl("tab-a", "https://news.example.org/home")
      controller.loadUrl("tab-b", "https://app.tracker.example.net/dashboard")
      assertEquals("https://news.example.org/home", controller.getTopLevelPageUrlForTest("tab-a"))
      assertEquals(
        "https://app.tracker.example.net/dashboard",
        controller.getTopLevelPageUrlForTest("tab-b"),
      )

      // Main-frame redirect in tab-a updates ONLY tab-a and returns null (never blocked)
      val redirectRes =
        clientA.shouldInterceptRequest(
          webViewA,
          FakeWebResourceRequest(
            rawUrl = "https://ads.example.com/landing",
            mainFrame = true,
            redirect = true,
          ),
        )
      assertNull(redirectRes)
      assertEquals("https://ads.example.com/landing", controller.getTopLevelPageUrlForTest("tab-a"))
      assertEquals(
        "https://app.tracker.example.net/dashboard",
        controller.getTopLevelPageUrlForTest("tab-b"),
      )

      // Subresource when native runtime is uninitialized fails open (returns null) so browsing works
      val subRes =
        clientB.shouldInterceptRequest(
          webViewB,
          FakeWebResourceRequest(
            rawUrl = "https://cdn.example.com/app.js",
            mainFrame = false,
            headers = mapOf("Sec-Fetch-Dest" to "script"),
          ),
        )
      assertNull(subRes)

      // Closing tab-a drops only tab-a context without affecting tab-b
      controller.destroyTab("tab-a")
      assertNull(controller.getTopLevelPageUrlForTest("tab-a"))
      assertEquals(
        "https://app.tracker.example.net/dashboard",
        controller.getTopLevelPageUrlForTest("tab-b"),
      )

      // Navigating home clears tab-b context
      controller.clearTabContext("tab-b")
      assertNull(controller.getTopLevelPageUrlForTest("tab-b"))
    } finally {
      controller.destroyAll()
      runtime.shutdown()
    }
  }

  @Test
  fun `synthetic blocked WebResourceResponse has safe empty body MIME type and headers`() {
    val scriptResponse = WebViewRequestInterceptor.createBlockedResponse("script")
    assertEquals("application/javascript", scriptResponse.mimeType)
    assertEquals("UTF-8", scriptResponse.encoding)
    assertEquals(200, scriptResponse.statusCode)
    assertEquals("no-store", scriptResponse.responseHeaders["Cache-Control"])
    assertNotNull(scriptResponse.data)
    assertTrue(scriptResponse.data.readBytes().isEmpty())

    val cssResponse = WebViewRequestInterceptor.createBlockedResponse("stylesheet")
    assertEquals("text/css", cssResponse.mimeType)
    assertTrue(cssResponse.data.readBytes().isEmpty())

    val iframeResponse = WebViewRequestInterceptor.createBlockedResponse("subdocument")
    assertEquals("text/html", iframeResponse.mimeType)
    assertTrue(iframeResponse.data.readBytes().isEmpty())

    val fallbackResponse = WebViewRequestInterceptor.createBlockedResponse("other")
    assertEquals("text/plain", fallbackResponse.mimeType)
    assertTrue(fallbackResponse.data.readBytes().isEmpty())
  }
}
