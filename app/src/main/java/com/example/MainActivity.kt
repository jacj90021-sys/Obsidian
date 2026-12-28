package com.example

import android.app.UiModeManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.example.navigation.BrowserNavHost
import com.example.ui.BrowserViewModel
import com.example.ui.theme.ObsidianBrowserTheme
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {

  private val browserViewModel: BrowserViewModel by viewModels {
    val app = application as ObsidianBrowserApp
    BrowserViewModel.Factory(
      repository = app.repository,
      webViewController = app.webViewController,
      engineController = app.engineController,
      adBlockRuntime = app.adBlockRuntime,
      filterListManager = app.filterListManager,
      dnsPrivacyMonitor = app.dnsPrivacyMonitor,
      dataClearingCoordinator = app.dataClearingCoordinator,
      automaticDataClearingManager = app.automaticDataClearingManager,
    )
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    applySystemBarStyle(darkTheme = false)
    syncAppNightMode(darkTheme = false)
    handleIncomingIntent(intent)

    setContent {
      val darkThemeFlow =
        remember(browserViewModel) {
          browserViewModel.uiState.map { it.settings.darkWebContent }.distinctUntilChanged()
        }
      val isDarkTheme by darkThemeFlow.collectAsStateWithLifecycle(initialValue = false)
      val app = application as ObsidianBrowserApp
      val isPrivacyVeilActive by
        app.automaticDataClearingManager.isPrivacyVeilActive.collectAsStateWithLifecycle()

      LaunchedEffect(isDarkTheme) {
        applySystemBarStyle(darkTheme = isDarkTheme)
        syncAppNightMode(isDarkTheme)
      }

      ObsidianBrowserTheme(darkTheme = isDarkTheme) {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = MaterialTheme.colorScheme.background,
        ) {
          Box(modifier = Modifier.fillMaxSize()) {
            val navController = rememberNavController()
            BrowserNavHost(
              navController = navController,
              viewModel = browserViewModel,
            )
            if (isPrivacyVeilActive) {
              Box(
                modifier =
                  Modifier.fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .testTag("privacy_clear_veil"),
              )
            }
          }
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingIntent(intent)
  }

  private fun applySystemBarStyle(darkTheme: Boolean) {
    val barStyle =
      if (darkTheme) {
        SystemBarStyle.dark(Color.TRANSPARENT)
      } else {
        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
      }
    enableEdgeToEdge(
      statusBarStyle = barStyle,
      navigationBarStyle = barStyle,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      window?.isNavigationBarContrastEnforced = false
    }
    window?.decorView?.setBackgroundColor(if (darkTheme) 0xFF191B28.toInt() else Color.WHITE)
  }

  private fun syncAppNightMode(darkTheme: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      val targetNightMode =
        if (darkTheme) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
      try {
        val uiModeManager = getSystemService(UiModeManager::class.java)
        uiModeManager?.setApplicationNightMode(targetNightMode)
      } catch (_: RuntimeException) {
        // Ignore on headless/test environments that do not implement UiModeManager night mode.
      }
    }
  }

  private fun handleIncomingIntent(intent: Intent?) {
    if (intent?.action == Intent.ACTION_VIEW) {
      val url = intent.dataString
      if (!url.isNullOrBlank()) {
        browserViewModel.handleExternalUrl(url)
      }
    }
  }
}
