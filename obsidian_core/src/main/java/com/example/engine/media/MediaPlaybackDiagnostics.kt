package com.example.engine.media

import android.content.Context
import android.os.Build
import android.webkit.WebView

data class MediaErrorInfo(
  val tabId: String,
  val url: String,
  val errorCode: Int,
  val errorMessage: String,
  val timestamp: Long = System.currentTimeMillis(),
)

object MediaPlaybackDiagnostics {
  fun getProviderInfo(context: Context): String {
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WebView.getCurrentWebViewPackage()?.packageName ?: "unknown"
      } else {
        "legacy"
      }
    } catch (_: Throwable) {
      "unknown"
    }
  }

  fun getProviderVersion(context: Context): String {
    return try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
      } else {
        "legacy"
      }
    } catch (_: Throwable) {
      "unknown"
    }
  }
}
