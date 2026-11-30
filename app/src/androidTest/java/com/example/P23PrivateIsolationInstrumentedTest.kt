package com.example

import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device Chromium/Blink instrumentation verification for AndroidX WebKit MULTI_PROFILE private
 * browsing isolation, shared private session state across multiple private tabs, final-tab cleanup,
 * and orphaned profile purging.
 *
 * NOTE: Requires an attached Android device or emulator with a MULTI_PROFILE-capable WebView.
 */
@RunWith(AndroidJUnit4::class)
class P23PrivateIsolationInstrumentedTest {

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
        callback: android.webkit.ValueCallback<Array<android.net.Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) = Unit
    }

  private fun <T> runOnMainThreadBlocking(block: () -> T): T {
    val result = AtomicReference<T>()
    val error = AtomicReference<Throwable?>()
    val latch = CountDownLatch(1)
    Handler(Looper.getMainLooper()).post {
      try {
        result.set(block())
      } catch (t: Throwable) {
        error.set(t)
      } finally {
        latch.countDown()
      }
    }
    assertTrue("Main-thread instrumentation block timed out", latch.await(15, TimeUnit.SECONDS))
    error.get()?.let { throw it }
    return result.get()
  }

  private fun evalJsSync(webView: WebView, script: String): String {
    val out = AtomicReference<String>("")
    val latch = CountDownLatch(1)
    runOnMainThreadBlocking {
      webView.evaluateJavascript(script) { value ->
        out.set(value ?: "null")
        latch.countDown()
      }
    }
    assertTrue("evaluateJavascript timed out", latch.await(10, TimeUnit.SECONDS))
    return out.get()
  }

  private fun loadHtmlSync(webView: WebView, baseUrl: String, html: String) {
    val latch = CountDownLatch(1)
    runOnMainThreadBlocking {
      webView.loadDataWithBaseURL(baseUrl, html, "text/html", "utf-8", null)
    }
    // Brief settle on WebView commit before JS storage probes
    Handler(Looper.getMainLooper()).postDelayed({ latch.countDown() }, 350L)
    assertTrue("HTML load settle timed out", latch.await(10, TimeUnit.SECONDS))
  }

  @Test
  fun testRealWebKitMultiProfileStorageIsolationSharedSessionAndCleanup() {
    assumeTrue(
      "WebViewFeature.MULTI_PROFILE unsupported on this device WebView APK",
      WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
    )

    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val controller = WebViewController()
    val testOrigin = "https://p23-isolation.example"

    val (normalWv, privWv1, privWv2, sessionProfile) =
      runOnMainThreadBlocking {
        // Seed simulated crashed leftover private profile before creating session
        val store = ProfileStore.getInstance()
        store.getOrCreateProfile("obsidian_private_crashed_instr")

        val norm =
          controller.getOrCreateWebView(
            context = context,
            tabId = "instr-norm",
            settings = BrowserSettings(),
            desktopMode = false,
            callbacks = noOpCallbacks,
            isPrivate = false,
          )
        val p1 =
          controller.getOrCreateWebView(
            context = context,
            tabId = "instr-p1",
            settings = BrowserSettings(),
            desktopMode = false,
            callbacks = noOpCallbacks,
            isPrivate = true,
          )
        val p2 =
          controller.getOrCreateWebView(
            context = context,
            tabId = "instr-p2",
            settings = BrowserSettings(),
            desktopMode = false,
            callbacks = noOpCallbacks,
            isPrivate = true,
          )
        val profileName = controller.getPrivateProfileNameForTab("instr-p1")!!
        assertEquals(profileName, controller.getPrivateProfileNameForTab("instr-p2"))
        assertEquals(profileName, WebViewCompat.getProfile(p1).name)
        assertEquals(profileName, WebViewCompat.getProfile(p2).name)
        assertEquals(Profile.DEFAULT_PROFILE_NAME, WebViewCompat.getProfile(norm).name)

        // Startup orphan sweep deletes leftover crashed profile while sparing active private session & Default
        val purged = controller.cleanupOrphanedPrivateProfiles()
        assertTrue(purged >= 1)
        assertNull(store.getProfile("obsidian_private_crashed_instr"))
        assertNotNull(store.getProfile(profileName))

        data class Setup(
          val n: WebView,
          val p1: WebView,
          val p2: WebView,
          val sessionName: String,
        )
        Setup(norm, p1, p2, profileName)
      }

    try {
      // Load HTML origin on all 3 WebViews
      loadHtmlSync(normalWv, testOrigin, "<html><body>Normal</body></html>")
      loadHtmlSync(privWv1, testOrigin, "<html><body>Private 1</body></html>")
      loadHtmlSync(privWv2, testOrigin, "<html><body>Private 2</body></html>")

      // Write private cookie & localStorage in p1; normal tab writes different marker
      runOnMainThreadBlocking {
        val privCm = ProfileStore.getInstance().getProfile(sessionProfile)!!.cookieManager
        privCm.setCookie(testOrigin, "P23_PRIV_COOKIE=secret_cookie; Path=/")
        privCm.flush()
        CookieManager.getInstance().setCookie(testOrigin, "P23_NORM_COOKIE=normal_cookie; Path=/")
        CookieManager.getInstance().flush()
      }

      evalJsSync(privWv1, "localStorage.setItem('p23_ls', 'private_ls'); 'ok';")
      evalJsSync(normalWv, "localStorage.setItem('p23_ls', 'normal_ls'); 'ok';")

      // p2 sees p1's private cookie & localStorage; normal sees only normal state
      val p2Cookie = evalJsSync(privWv2, "document.cookie")
      val p2Ls = evalJsSync(privWv2, "localStorage.getItem('p23_ls')")
      val normCookie = evalJsSync(normalWv, "document.cookie")
      val normLs = evalJsSync(normalWv, "localStorage.getItem('p23_ls')")

      assertTrue(p2Cookie.contains("P23_PRIV_COOKIE=secret_cookie"))
      assertFalse(p2Cookie.contains("P23_NORM_COOKIE"))
      assertEquals("\"private_ls\"", p2Ls)

      assertTrue(normCookie.contains("P23_NORM_COOKIE=normal_cookie"))
      assertFalse(normCookie.contains("P23_PRIV_COOKIE"))
      assertEquals("\"normal_ls\"", normLs)

      // Close intermediate private tab: p2 & session profile remain intact
      runOnMainThreadBlocking {
        controller.destroyTab("instr-p1")
        assertNotNull(ProfileStore.getInstance().getProfile(sessionProfile))
      }
      assertEquals("\"private_ls\"", evalJsSync(privWv2, "localStorage.getItem('p23_ls')"))

      // Close final private tab: WebView destroyed, cookies + WebStorage cleared, Profile deleted
      runOnMainThreadBlocking {
        controller.destroyTab("instr-p2")
        assertNull(ProfileStore.getInstance().getProfile(sessionProfile))
        val remainingNormalCookie = CookieManager.getInstance().getCookie(testOrigin)
        assertTrue(remainingNormalCookie?.contains("P23_NORM_COOKIE=normal_cookie") == true)
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
          WebStorageCompat.deleteBrowsingData(normalWv.context.let { ProfileStore.getInstance().getProfile(Profile.DEFAULT_PROFILE_NAME)!!.webStorage }) {}
        }
      }
    } finally {
      runOnMainThreadBlocking { controller.destroyAll() }
    }
  }
}
