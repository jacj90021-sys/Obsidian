package com.example

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
import android.webkit.ValueCallback
import android.webkit.WebSettings
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserSettings
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.ui.BrowserViewModel
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.DarkBrowserColorPalette
import com.example.ui.theme.LightBrowserColorPalette
import com.example.ui.theme.ObsidianBrowserTheme
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-night")
class P27ThemeToggleRobolectricTest {

  @get:Rule val composeRule = createEmptyComposeRule()

  private fun noOpCallbacks() =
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
      override fun onNavigationStateChanged(
        tabId: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) {}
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
      ) = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  private fun waitForCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (predicate()) return
      Thread.sleep(20)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for condition", predicate())
  }

  @Test
  fun defaultSettings_andFreshPreferences_haveDarkThemeOff() {
    val defaults = BrowserSettings()
    assertFalse("BrowserSettings.darkWebContent must default to false", defaults.darkWebContent)

    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    runBlocking {
      prefs.clearForTest()
      val loaded = prefs.settingsFlow.first()
      assertFalse("Fresh DataStore must default darkWebContent to false", loaded.darkWebContent)
    }
  }

  @Test
  fun themeDefaultsToWhite_andTogglesToDarkPalette() {
    assertEquals(Color.White, LightBrowserColorPalette.backgroundPrimary)
    assertFalse(LightBrowserColorPalette.isDark)
    assertEquals(Color(0xFF191B28), DarkBrowserColorPalette.backgroundPrimary)
    assertTrue(DarkBrowserColorPalette.isDark)

    var observedIsDark: Boolean? = null
    var observedBg: Color? = null
    var observedM3Bg: Color? = null
    var observedSurfaceTint: Color? = null

    val controller = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
    try {
      controller.get().setContentView(
        androidx.compose.ui.platform.ComposeView(controller.get()).apply {
          setContent {
            ObsidianBrowserTheme {
              observedIsDark = BrowserColors.isDark
              observedBg = BrowserColors.BackgroundPrimary
              observedM3Bg = MaterialTheme.colorScheme.background
              observedSurfaceTint = MaterialTheme.colorScheme.surfaceTint
            }
          }
        }
      )
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      assertEquals(false, observedIsDark)
      assertEquals(Color.White, observedBg)
      assertEquals(Color.White, observedM3Bg)
      assertEquals(Color.Transparent, observedSurfaceTint)
    } finally {
      controller.pause().stop().destroy()
    }
  }

  @Test
  fun webViewDefaultsToWhiteBackground_andSwitchesToDarkWhenEnabled() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = WebViewController()
    try {
      val webView =
        controller.getOrCreateWebView(
          context = context,
          tabId = "theme-tab",
          settings = BrowserSettings(),
          desktopMode = false,
          callbacks = noOpCallbacks(),
        )
      assertEquals(android.graphics.Color.WHITE, Shadows.shadowOf(webView).backgroundColor)

      controller.applySettings(
        tabId = "theme-tab",
        webView = webView,
        settings = BrowserSettings(darkWebContent = true),
        desktopMode = false,
      )
      assertEquals(0xFF191B28.toInt(), Shadows.shadowOf(webView).backgroundColor)

      controller.applySettings(
        tabId = "theme-tab",
        webView = webView,
        settings = BrowserSettings(darkWebContent = false),
        desktopMode = false,
      )
      assertEquals(android.graphics.Color.WHITE, Shadows.shadowOf(webView).backgroundColor)
      assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, webView.settings.mixedContentMode)
    } finally {
      controller.destroyAll()
    }
  }

  @Test
  fun settingsDarkThemeSwitch_isRenamed_offByDefaultEvenInOsNightMode_andPersistsToggle() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    val dao = BrowserDatabase.getInstance(app).browserDao()
    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
    }

    val controller1 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity1 = controller1.get()
      val vm1 = ViewModelProvider(activity1)[BrowserViewModel::class.java]

      waitForCondition {
        vm1.uiState.value.hasLoadedShortcuts &&
          composeRule.onAllNodesWithTag("bottom_menu_button").fetchSemanticsNodes().size == 1
      }

      // Even under OS -night qualifier, default theme MUST always be white and toggle OFF
      assertFalse(vm1.uiState.value.settings.darkWebContent)
      assertEquals(
        android.graphics.Color.WHITE,
        (activity1.window.decorView.background as? ColorDrawable)?.color,
      )

      // Open Settings via overflow menu
      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithText("Settings").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithText("Settings").performScrollTo().performClick()

      waitForCondition {
        composeRule.onAllNodesWithTag("settings_list").fetchSemanticsNodes().size == 1
      }

      composeRule.onNodeWithTag("settings_category_appearance_navigation").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasText("Dark theme"))
      composeRule.onNodeWithText("Dark theme").assertIsDisplayed()
      assertEquals(
        "Old 'Dark web pages' label must not be shown",
        0,
        composeRule.onAllNodesWithText("Dark web pages").fetchSemanticsNodes().size,
      )

      val switchNode = composeRule.onNodeWithTag("setting_dark_theme_switch")
      switchNode.assertIsOff()

      // Toggle Dark theme ON
      switchNode.performClick()
      waitForCondition {
        vm1.uiState.value.settings.darkWebContent &&
          runBlocking { prefs.settingsFlow.first().darkWebContent }
      }
      switchNode.assertIsOn()
      assertEquals(
        DarkBrowserColorPalette.backgroundPrimary.toArgb(),
        (activity1.window.decorView.background as? ColorDrawable)?.color,
      )
    } finally {
      controller1.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // Restart Activity -> Dark theme preference remains ON
    val controller2 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity2 = controller2.get()
      val vm2 = ViewModelProvider(activity2)[BrowserViewModel::class.java]
      waitForCondition { vm2.uiState.value.settings.darkWebContent }

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithText("Settings").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithText("Settings").performScrollTo().performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("settings_category_appearance_navigation").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasText("Dark theme"))

      val switchNode = composeRule.onNodeWithTag("setting_dark_theme_switch")
      switchNode.assertIsOn()

      // Toggle Dark theme OFF -> returns to White default
      switchNode.performClick()
      waitForCondition {
        !vm2.uiState.value.settings.darkWebContent &&
          !runBlocking { prefs.settingsFlow.first().darkWebContent }
      }
      switchNode.assertIsOff()
      assertEquals(
        android.graphics.Color.WHITE,
        (activity2.window.decorView.background as? ColorDrawable)?.color,
      )
    } finally {
      controller2.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }
}
