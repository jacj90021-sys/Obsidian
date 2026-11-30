package com.example

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.engine.adblock.BaselineFilterRules
import com.example.ui.BrowserViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdBlockApplicationRobolectricTest {

  @Test
  fun `application startup stays safe when Android native library is unavailable in Robolectric`() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    // Robolectric runs on host JVM without Android Bionic .so loader; startup must not crash
    assertFalse(app.adBlockRuntime.isInitialized)
    assertEquals(0, app.adBlockRuntime.activeHandleCount)
    assertNotNull(app.adBlockRuntime.lastInitError)

    // Safe lifecycle behavior even when native engine is not initialized
    assertNull(
      app.adBlockRuntime.tryCheckNetworkRequest(
        url = "https://ads.example.com/banner.js",
        sourceUrl = "https://news.example.org/",
        requestType = "script",
      )
    )
    assertThrows(IllegalStateException::class.java) {
      app.adBlockRuntime.checkNetworkRequest(
        url = "https://ads.example.com/banner.js",
        sourceUrl = "https://news.example.org/",
        requestType = "script",
      )
    }
    assertThrows(IllegalArgumentException::class.java) { app.adBlockRuntime.initialize("   ") }

    // Idempotent shutdown when uninitialized
    app.adBlockRuntime.shutdown()
    assertFalse(app.adBlockRuntime.isInitialized)

    // Ordinary browser startup & navigation state remain unaffected
    val store = ViewModelStore()
    try {
      val viewModel =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = app.repository,
            webViewController = app.webViewController,
            ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]

      viewModel.loadUrlInActiveTab("https://example.org")
      assertEquals("https://example.org", viewModel.uiState.value.activeTab.url)

      viewModel.openInNewTab("https://www.wikipedia.org")
      assertEquals(2, viewModel.uiState.value.tabs.size)
      assertEquals("https://www.wikipedia.org", viewModel.uiState.value.activeTab.url)
    } finally {
      store.clear()
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }
  }

  @Test
  fun `baseline fixture contains required P3 rule categories`() {
    val rules = BaselineFilterRules.RULES
    assertTrue(rules.contains("||ads.example.com^"))
    assertTrue(rules.contains("||tracker.example.net^\$third-party"))
    assertTrue(rules.contains("@@||allowed.ads.example.com^"))
    assertTrue(rules.contains("||forced.tracker.example.com^\$important"))
    assertTrue(rules.contains("@@||forced.tracker.example.com^"))
  }
}
