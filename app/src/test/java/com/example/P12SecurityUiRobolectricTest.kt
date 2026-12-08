package com.example

import android.content.Context
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebViewClient
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.SafeBrowsingResponseCompat
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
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
import com.example.ui.SettingsScreen
import com.example.ui.components.HttpsOnlyWarningDialog
import com.example.ui.components.SafeBrowsingWarningDialog
import com.example.ui.components.SslWarningDialog
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.ui.theme.ObsidianBrowserTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P12SecurityUiRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private fun createStubBridge(supported: Boolean): WebViewSecurityBridge =
    object : WebViewSecurityBridge {
      override val isSafeBrowsingEnableSupported: Boolean = supported
      override val isStartSafeBrowsingSupported: Boolean = supported
      override val isSafeBrowsingHitSupported: Boolean = supported
      override val isSafeBrowsingBackToSafetySupported: Boolean = supported
      override val isSafeBrowsingProceedSupported: Boolean = supported
      override val isWebResourceErrorCodeSupported: Boolean = false
      override val isWebResourceErrorDescriptionSupported: Boolean = false

      override fun applySafeBrowsingEnabled(webSettings: WebSettings, enabled: Boolean) {}

      override fun startSafeBrowsing(context: Context, onInitialized: (Boolean) -> Unit) {
        onInitialized(supported)
      }

      override fun wrapResponse(response: SafeBrowsingResponseCompat): SafeBrowsingResponseHandle =
        object : SafeBrowsingResponseHandle {
          override fun backToSafety(report: Boolean) {}
          override fun proceed(report: Boolean) {}
        }

      override fun wrapSslHandler(handler: android.webkit.SslErrorHandler): SslErrorDecisionHandle =
        object : SslErrorDecisionHandle {
          override fun cancel() {}
          override fun proceed() {}
        }
    }

  private fun waitForUiCondition(
    timeoutMillis: Long = 5_000L,
    condition: () -> Boolean,
  ) {
    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (condition()) return
      Thread.sleep(15)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for UI condition", condition())
  }

  @Test
  fun `SslWarningDialog displays cert metadata and gates unsafe proceed behind deliberate confirmation`() {
    var wentBack = 0
    var proceeded = 0
    val info =
      SslErrorInfo(
        tabId = "tab-1",
        navigationUrl = "https://untrusted.example/pay",
        host = "untrusted.example",
        primaryError = android.net.http.SslError.SSL_UNTRUSTED,
        errorCategoryLabel = "Untrusted certificate authority",
        errorCategories = listOf("Untrusted certificate authority"),
        issuerName = "Unknown Root CA",
        issuedToName = "untrusted.example",
        validFrom = "2024-01-01 00:00 UTC",
        validUntil = "2027-01-01 00:00 UTC",
        sha256Fingerprint = "AA:BB:CC:DD:EE:FF",
      )

    composeRule.setContent {
      ObsidianBrowserTheme {
        SslWarningDialog(
          info = info,
          onGoBackToSafety = { wentBack++ },
          onProceedUnsafe = { proceeded++ },
        )
      }
    }

    composeRule.onNodeWithTag("ssl_warning_dialog").assertIsDisplayed()
    assertTrue(composeRule.onAllNodesWithText("untrusted.example", substring = true).fetchSemanticsNodes().size >= 3)
    composeRule.onNodeWithText("Unknown Root CA").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithText("2024-01-01 00:00 UTC").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithText("AA:BB:CC:DD:EE:FF").performScrollTo().assertIsDisplayed()
    composeRule.onNodeWithTag("ssl_warning_proceed_button").assertDoesNotExist()

    composeRule.onNodeWithTag("ssl_warning_advanced_toggle").performScrollTo().performClick()
    composeRule.onNodeWithTag("ssl_warning_proceed_button").performScrollTo().assertIsNotEnabled()
    composeRule.onNodeWithTag("ssl_warning_confirm_checkbox").performScrollTo().performClick()
    composeRule.onNodeWithTag("ssl_warning_proceed_button").performScrollTo().assertIsEnabled()

    composeRule.onNodeWithTag("ssl_warning_back_button").performClick()
    assertEquals(1, wentBack)
    assertEquals(0, proceeded)
  }

  @Test
  fun `HttpsOnlyWarningDialog invokes go-back and continue-over-HTTP callbacks`() {
    var httpsOnlyBack = 0
    var httpsOnlyProceed = 0

    composeRule.setContent {
      ObsidianBrowserTheme {
        HttpsOnlyWarningDialog(
          warning =
            HttpsOnlyWarningInfo(
              tabId = "tab-1",
              originalHttpUrl = "http://plain.example/home",
              upgradedHttpsUrl = "https://plain.example/home",
              host = "plain.example",
              reason = HttpsOnlyBlockReason.CONNECTION_UNAVAILABLE,
            ),
          onGoBack = { httpsOnlyBack++ },
          onContinueOverHttp = { httpsOnlyProceed++ },
        )
      }
    }
    composeRule.onNodeWithTag("https_only_warning_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("https_only_back_button").performClick()
    composeRule.onNodeWithTag("https_only_proceed_button").performClick()
    assertEquals(1, httpsOnlyBack)
    assertEquals(1, httpsOnlyProceed)
  }

  @Test
  fun `SafeBrowsingWarningDialog gates unsafe proceed behind deliberate confirmation`() {
    var sbBack = 0
    var sbProceed = 0

    composeRule.setContent {
      ObsidianBrowserTheme {
        SafeBrowsingWarningDialog(
          warning =
            SafeBrowsingWarningInfo(
              tabId = "tab-2",
              url = "https://malware.example/bad",
              host = "malware.example",
              threatType = WebViewClient.SAFE_BROWSING_THREAT_MALWARE,
              threatLabel = "Malware detected",
              requestId = 42L,
              canProceedWithOverride = true,
            ),
          onBackToSafety = { sbBack++ },
          onProceedUnsafe = { sbProceed++ },
        )
      }
    }
    composeRule.onNodeWithTag("safe_browsing_warning_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("safe_browsing_back_button").performClick()
    composeRule.onNodeWithTag("safe_browsing_advanced_toggle").performClick()
    composeRule.onNodeWithTag("safe_browsing_proceed_button").assertIsNotEnabled()
    composeRule.onNodeWithTag("safe_browsing_confirm_checkbox").performClick()
    composeRule.onNodeWithTag("safe_browsing_proceed_button").assertIsEnabled().performClick()
    assertEquals(1, sbBack)
    assertEquals(1, sbProceed)
  }

  @Test
  fun `SettingsScreen shows security controls toggles HTTPS-Only and accurately reflects Safe Browsing availability`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val repo = BrowserRepository(db.browserDao(), prefs)
    val unsupportedController = WebViewController(securityBridge = createStubBridge(supported = false))
    val store = ViewModelStore()
    val vm =
      ViewModelProvider(
        store,
        BrowserViewModel.Factory(repo, unsupportedController, ioDispatcher = Dispatchers.Unconfined),
      )[BrowserViewModel::class.java]

    try {
      composeRule.setContent {
        ObsidianBrowserTheme {
          SettingsScreen(viewModel = vm, onNavigateBack = {})
        }
      }
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_category_privacy_security"))
      composeRule.onNodeWithTag("settings_category_privacy_security").performClick()
      waitForUiCondition {
        composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasTestTag("setting_mixed_content_row"))
        true
      }
      composeRule.onNodeWithTag("setting_https_only_switch").assertIsOff()
      composeRule.onNodeWithTag("setting_safe_browsing_switch").assertIsNotEnabled()
      composeRule.onNodeWithText("Always blocked").assertIsDisplayed()
      composeRule.onNodeWithText("Unavailable on this device's WebView provider").assertIsDisplayed()

      composeRule.onNodeWithTag("setting_https_only_switch").performClick()
      waitForUiCondition {
        vm.uiState.value.settings.httpsUpgradeMode == HttpsUpgradeMode.HTTPS_ONLY
      }
      composeRule.onNodeWithTag("setting_https_only_switch").assertIsOn()
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      unsupportedController.destroyAll()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }
}
