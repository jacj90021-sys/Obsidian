package com.example

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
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
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
    handleIncomingIntent(intent)

    setContent {
      ObsidianBrowserTheme {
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

  private fun handleIncomingIntent(intent: Intent?) {
    if (intent?.action == Intent.ACTION_VIEW) {
      val url = intent.dataString
      if (!url.isNullOrBlank()) {
        browserViewModel.handleExternalUrl(url)
      }
    }
  }
}
