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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.example.navigation.BrowserNavHost
import com.example.ui.BrowserViewModel
import com.example.ui.theme.ObsidianBrowserTheme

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
      val uiState by browserViewModel.uiState.collectAsStateWithLifecycle()
      val isDarkTheme = uiState.settings.darkWebContent

      LaunchedEffect(isDarkTheme) {
        applySystemBarStyle(isDarkTheme)
        syncAppNightMode(isDarkTheme)
      }

      ObsidianBrowserTheme(darkTheme = isDarkTheme) {
        val navController = rememberNavController()
        BrowserNavHost(
          navController = navController,
          viewModel = browserViewModel,
        )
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
