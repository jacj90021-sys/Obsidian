package com.example.engine.security

import android.content.Context
import android.webkit.SslErrorHandler
import android.webkit.WebSettings
import androidx.webkit.SafeBrowsingResponseCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

interface SafeBrowsingResponseHandle {
  fun backToSafety(report: Boolean)
  fun proceed(report: Boolean)
}

interface SslErrorDecisionHandle {
  fun cancel()
  fun proceed()
}

interface WebViewSecurityBridge {
  val isSafeBrowsingEnableSupported: Boolean
  val isStartSafeBrowsingSupported: Boolean
  val isSafeBrowsingHitSupported: Boolean
  val isSafeBrowsingBackToSafetySupported: Boolean
  val isSafeBrowsingProceedSupported: Boolean
  val isWebResourceErrorCodeSupported: Boolean
  val isWebResourceErrorDescriptionSupported: Boolean

  fun applySafeBrowsingEnabled(webSettings: WebSettings, enabled: Boolean)
  fun startSafeBrowsing(context: Context, onInitialized: (Boolean) -> Unit)
  fun wrapResponse(response: SafeBrowsingResponseCompat): SafeBrowsingResponseHandle
  fun wrapSslHandler(handler: SslErrorHandler): SslErrorDecisionHandle
}

object AndroidWebKitSecurityBridge : WebViewSecurityBridge {
  override val isSafeBrowsingEnableSupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.SAFE_BROWSING_ENABLE)

  override val isStartSafeBrowsingSupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.START_SAFE_BROWSING)

  override val isSafeBrowsingHitSupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.SAFE_BROWSING_HIT)

  override val isSafeBrowsingBackToSafetySupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.SAFE_BROWSING_RESPONSE_BACK_TO_SAFETY)

  override val isSafeBrowsingProceedSupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.SAFE_BROWSING_RESPONSE_PROCEED)

  override val isWebResourceErrorCodeSupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.WEB_RESOURCE_ERROR_GET_CODE)

  override val isWebResourceErrorDescriptionSupported: Boolean
    get() = safeFeatureCheck(WebViewFeature.WEB_RESOURCE_ERROR_GET_DESCRIPTION)

  override fun applySafeBrowsingEnabled(webSettings: WebSettings, enabled: Boolean) {
    if (!isSafeBrowsingEnableSupported) return
    try {
      WebSettingsCompat.setSafeBrowsingEnabled(webSettings, enabled)
    } catch (_: UnsupportedOperationException) {
      // Ignored safely when WebView boundary provider is absent
    }
  }

  @Suppress("DEPRECATION")
  override fun startSafeBrowsing(context: Context, onInitialized: (Boolean) -> Unit) {
    if (!isStartSafeBrowsingSupported) {
      onInitialized(false)
      return
    }
    try {
      WebViewCompat.startSafeBrowsing(context.applicationContext) { supported ->
        onInitialized(supported == true)
      }
    } catch (_: Throwable) {
      onInitialized(false)
    }
  }

  override fun wrapResponse(response: SafeBrowsingResponseCompat): SafeBrowsingResponseHandle {
    return object : SafeBrowsingResponseHandle {
      override fun backToSafety(report: Boolean) {
        if (!isSafeBrowsingBackToSafetySupported) return
        try {
          response.backToSafety(report)
        } catch (_: UnsupportedOperationException) {
          // Unsupported by provider
        }
      }

      override fun proceed(report: Boolean) {
        if (!isSafeBrowsingProceedSupported) return
        try {
          response.proceed(report)
        } catch (_: UnsupportedOperationException) {
          // Unsupported by provider
        }
      }
    }
  }

  override fun wrapSslHandler(handler: SslErrorHandler): SslErrorDecisionHandle {
    return object : SslErrorDecisionHandle {
      override fun cancel() {
        handler.cancel()
      }

      override fun proceed() {
        handler.proceed()
      }
    }
  }

  private fun safeFeatureCheck(feature: String): Boolean {
    return try {
      WebViewFeature.isFeatureSupported(feature)
    } catch (_: Throwable) {
      false
    }
  }
}
