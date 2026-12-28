package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import com.example.data.BrowserSettings
import com.example.data.DataClearCategory
import com.example.data.WebDataClearOutcome
import com.example.data.WebDataClearRequest
import com.example.engine.security.DnsPrivacyStatus
import com.example.engine.security.FingerprintProtectionSettings
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.SiteFingerprintOverride
import com.example.engine.security.SslErrorInfo
import com.example.engine.security.WebRtcPolicy

enum class BrowserEngineKind {
  WEBVIEW,
  CHROMIUM,
}

/**
 * Runtime status of the optional Chromium engine factory.
 *
 * Chromium M147 is currently unbuilt and unavailable inside this environment, so
 * [ArtifactNotBundled] is the expected active state and WebView remains the active engine.
 */
sealed class ChromiumRuntimeAvailability {
  data class Available(
    val chromiumVersion: String,
    val supportsDesktopAndroidExtensions: Boolean,
  ) : ChromiumRuntimeAvailability()

  data class ArtifactNotBundled(
    val expectedFactoryClass: String,
    val reason: String,
  ) : ChromiumRuntimeAvailability()

  data class InitializationFailed(
    val expectedFactoryClass: String,
    val errorClass: String,
    val message: String,
  ) : ChromiumRuntimeAvailability()
}

data class BrowserEngineCapabilities(
  val engineKind: BrowserEngineKind,
  val engineName: String,
  val engineVersion: String,
  val supportsWebExtensions: Boolean,
  val supportsChromeWebStore: Boolean,
  val supportsMultiProfilePrivateTabs: Boolean,
  val chromiumAvailability: ChromiumRuntimeAvailability,
)

interface ChromiumEngineProviderFactory {
  fun createEngine(context: Context): BrowserEngineController?
}

interface BrowserEngineController {
  val capabilities: BrowserEngineCapabilities

  val isMultiProfileIsolationSupported: Boolean

  val isSafeBrowsingFeatureSupported: Boolean

  fun cleanupOrphanedPrivateProfiles(): Int

  fun ensureSafeBrowsingInitialized(context: Context)

  fun onNetworkEnvironmentChanged(status: DnsPrivacyStatus)

  fun isThirdPartyCookiesAllowed(host: String?): Boolean

  fun setThirdPartyCookiePolicies(policies: Map<String, Boolean>)

  fun onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs: Boolean = true)

  fun setWebRtcPolicy(policy: WebRtcPolicy)

  fun setFingerprintSettings(settings: FingerprintProtectionSettings)

  fun setSiteFingerprintOverrides(overrides: Map<String, SiteFingerprintOverride>)

  fun registerPrivateTab(tabId: String): String?

  fun markPopupTargetApproved(tabId: String, url: String)

  fun syncTabHttpsMode(tabId: String, mode: HttpsUpgradeMode)

  fun evaluateAndLoadUrl(tabId: String, url: String): LoadUrlOutcome

  fun loadUrl(tabId: String, url: String): String

  fun getOrCreateTabView(
    context: Context,
    tabId: String,
    settings: BrowserSettings,
    desktopMode: Boolean,
    callbacks: WebViewCallbacks,
    isPrivate: Boolean = false,
  ): View

  fun applySettings(
    tabId: String,
    tabView: View,
    settings: BrowserSettings,
    desktopMode: Boolean,
  )

  fun hasTabView(tabId: String): Boolean

  fun goBack(tabId: String): Boolean

  fun goForward(tabId: String): Boolean

  fun reload(tabId: String)

  fun setDesktopMode(
    tabId: String,
    settings: BrowserSettings,
    enabled: Boolean,
    reloadIfLoaded: Boolean = true,
  ) {}

  fun stopLoading(tabId: String)

  fun clearTabContext(tabId: String)

  fun resetTabToHome(tabId: String) {
    clearTabContext(tabId)
  }

  fun destroyTab(tabId: String)

  fun destroyAll()

  fun burnAllWebData(context: Context)

  fun setDataClearingInProgress(inProgress: Boolean) {}

  fun prepareDataClearing(request: WebDataClearRequest) {}

  suspend fun clearWebData(context: Context, request: WebDataClearRequest): WebDataClearOutcome {
    if (request.coversAllWebCategories) {
      burnAllWebData(context)
    } else {
      prepareDataClearing(request)
    }
    val cleared = buildSet {
      if (request.closeTabs) add(DataClearCategory.OPEN_TABS)
      if (request.clearCookiesAndSiteAuth) add(DataClearCategory.COOKIES_AND_SITE_AUTH)
      if (request.clearSiteStorage) add(DataClearCategory.SITE_STORAGE)
      if (request.clearCache) add(DataClearCategory.CACHE)
      if (request.clearBrowsingHistory) add(DataClearCategory.BROWSING_HISTORY)
      if (request.clearPrivateSession) add(DataClearCategory.PRIVATE_SESSION)
    }
    return WebDataClearOutcome(clearedCategories = cleared)
  }

  fun findInPage(tabId: String, query: String)

  fun findNext(tabId: String, forward: Boolean)

  fun clearFindMatches(tabId: String)

  fun setPageZoom(tabId: String, percent: Int, jsEnabled: Boolean = true) {}

  fun getPageZoomForHost(url: String?): Int = PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT

  fun clearHostZoomLevels() {}

  fun allowSslExceptionForTabSession(tabId: String, info: SslErrorInfo)

  fun allowHttpForTabSession(tabId: String, httpUrl: String)

  fun resolveSafeBrowsingWarning(tabId: String, requestId: Long, proceed: Boolean)

  fun getCommittedUrl(tabId: String): String?

  fun captureTabThumbnail(tabId: String): Bitmap? = null

  fun onAppForegroundChanged(inForeground: Boolean) {}
}
