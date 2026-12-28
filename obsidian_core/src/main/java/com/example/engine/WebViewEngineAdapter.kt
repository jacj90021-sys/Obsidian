package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.WebView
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class WebViewEngineAdapter(
  val webViewController: WebViewController,
  private val chromiumAvailability: ChromiumRuntimeAvailability =
    ChromiumRuntimeAvailability.ArtifactNotBundled(
      expectedFactoryClass = ChromiumEngineLoader.EXPECTED_FACTORY_CLASS,
      reason = "Chromium runtime is unbuilt and unavailable; running OBSIDIAN WebView engine.",
    ),
  private val clearingBackend: DataClearingBackend = AndroidDataClearingBackend(),
) : BrowserEngineController {

  override val capabilities: BrowserEngineCapabilities
    get() =
      BrowserEngineCapabilities(
        engineKind = BrowserEngineKind.WEBVIEW,
        engineName = "Android System WebView",
        engineVersion = "system",
        supportsWebExtensions = false,
        supportsChromeWebStore = false,
        supportsMultiProfilePrivateTabs = webViewController.isMultiProfileIsolationSupported,
        chromiumAvailability = chromiumAvailability,
      )

  override val isMultiProfileIsolationSupported: Boolean
    get() = webViewController.isMultiProfileIsolationSupported

  override val isSafeBrowsingFeatureSupported: Boolean
    get() = webViewController.isSafeBrowsingFeatureSupported

  override fun cleanupOrphanedPrivateProfiles(): Int =
    webViewController.cleanupOrphanedPrivateProfiles()

  override fun ensureSafeBrowsingInitialized(context: Context) {
    webViewController.ensureSafeBrowsingInitialized(context)
  }

  override fun onNetworkEnvironmentChanged(status: DnsPrivacyStatus) {
    webViewController.onNetworkEnvironmentChanged(status)
  }

  override fun isThirdPartyCookiesAllowed(host: String?): Boolean =
    webViewController.isThirdPartyCookiesAllowed(host)

  override fun setThirdPartyCookiePolicies(policies: Map<String, Boolean>) {
    webViewController.setThirdPartyCookiePolicies(policies)
  }

  override fun onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs: Boolean) {
    webViewController.onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs)
  }

  override fun setWebRtcPolicy(policy: WebRtcPolicy) {
    webViewController.setWebRtcPolicy(policy)
  }

  override fun setFingerprintSettings(settings: FingerprintProtectionSettings) {
    webViewController.setFingerprintSettings(settings)
  }

  override fun setSiteFingerprintOverrides(overrides: Map<String, SiteFingerprintOverride>) {
    webViewController.setSiteFingerprintOverrides(overrides)
  }

  override fun registerPrivateTab(tabId: String): String? =
    webViewController.registerPrivateTab(tabId)

  override fun markPopupTargetApproved(tabId: String, url: String) {
    webViewController.markPopupTargetApproved(tabId, url)
  }

  override fun syncTabHttpsMode(tabId: String, mode: HttpsUpgradeMode) {
    webViewController.syncTabHttpsMode(tabId, mode)
  }

  override fun evaluateAndLoadUrl(tabId: String, url: String): LoadUrlOutcome =
    webViewController.evaluateAndLoadUrl(tabId, url)

  override fun loadUrl(tabId: String, url: String): String =
    webViewController.loadUrl(tabId, url)

  override fun getOrCreateTabView(
    context: Context,
    tabId: String,
    settings: BrowserSettings,
    desktopMode: Boolean,
    callbacks: WebViewCallbacks,
    isPrivate: Boolean,
  ): View =
    webViewController.getOrCreateWebView(
      context = context,
      tabId = tabId,
      settings = settings,
      desktopMode = desktopMode,
      callbacks = callbacks,
      isPrivate = isPrivate,
    )

  override fun applySettings(
    tabId: String,
    tabView: View,
    settings: BrowserSettings,
    desktopMode: Boolean,
  ) {
    if (tabView is WebView) {
      webViewController.applySettings(
        tabId = tabId,
        webView = tabView,
        settings = settings,
        desktopMode = desktopMode,
      )
    }
  }

  override fun hasTabView(tabId: String): Boolean = webViewController.hasWebView(tabId)

  override fun goBack(tabId: String): Boolean = webViewController.goBack(tabId)

  override fun goForward(tabId: String): Boolean = webViewController.goForward(tabId)

  override fun reload(tabId: String) {
    webViewController.reload(tabId)
  }

  override fun setDesktopMode(
    tabId: String,
    settings: BrowserSettings,
    enabled: Boolean,
    reloadIfLoaded: Boolean,
  ) {
    webViewController.setDesktopMode(
      tabId = tabId,
      settings = settings,
      enabled = enabled,
      reloadIfLoaded = reloadIfLoaded,
    )
  }

  override fun stopLoading(tabId: String) {
    webViewController.stopLoading(tabId)
  }

  override fun clearTabContext(tabId: String) {
    webViewController.clearTabContext(tabId)
  }

  override fun resetTabToHome(tabId: String) {
    webViewController.resetTabToHome(tabId)
  }

  override fun destroyTab(tabId: String) {
    webViewController.destroyTab(tabId)
  }

  override fun destroyAll() {
    webViewController.destroyAll()
  }

  override fun burnAllWebData(context: Context) {
    webViewController.burnAllWebData(context)
  }

  override fun setDataClearingInProgress(inProgress: Boolean) {
    webViewController.setDataClearingInProgress(inProgress)
  }

  override fun prepareDataClearing(request: WebDataClearRequest) {
    webViewController.prepareDataClearing(request)
  }

  override suspend fun clearWebData(
    context: Context,
    request: WebDataClearRequest,
  ): WebDataClearOutcome {
    val cleared = linkedSetOf<DataClearCategory>()
    val failures = linkedMapOf<DataClearCategory, String>()

    withContext(Dispatchers.Main.immediate) {
      webViewController.prepareDataClearing(request)
    }

    if (request.closeTabs) {
      cleared += DataClearCategory.OPEN_TABS
    }
    if (request.clearPrivateSession) {
      cleared += DataClearCategory.PRIVATE_SESSION
    }
    if (request.clearBrowsingHistory) {
      cleared += DataClearCategory.BROWSING_HISTORY
    }

    if (request.clearCookiesAndSiteAuth) {
      try {
        clearingBackend.clearCookiesAndSiteAuth(context)
        cleared += DataClearCategory.COOKIES_AND_SITE_AUTH
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        failures[DataClearCategory.COOKIES_AND_SITE_AUTH] =
          t.message ?: t::class.java.simpleName
      }
    }

    if (request.clearSiteStorage) {
      try {
        clearingBackend.clearSiteStorage(context)
        cleared += DataClearCategory.SITE_STORAGE
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        failures[DataClearCategory.SITE_STORAGE] =
          t.message ?: t::class.java.simpleName
      }
    }

    if (request.clearCache) {
      try {
        clearingBackend.clearAppAndWebCache(context)
        cleared += DataClearCategory.CACHE
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        failures[DataClearCategory.CACHE] =
          t.message ?: t::class.java.simpleName
      }
    }

    return WebDataClearOutcome(
      clearedCategories = cleared,
      failures = failures,
    )
  }

  override fun findInPage(tabId: String, query: String) {
    webViewController.findInPage(tabId, query)
  }

  override fun findNext(tabId: String, forward: Boolean) {
    webViewController.findNext(tabId, forward)
  }

  override fun clearFindMatches(tabId: String) {
    webViewController.clearFindMatches(tabId)
  }

  override fun setPageZoom(tabId: String, percent: Int, jsEnabled: Boolean) {
    webViewController.setPageZoom(tabId, percent, jsEnabled)
  }

  override fun getPageZoomForHost(url: String?): Int =
    webViewController.getPageZoomForHost(url)

  override fun clearHostZoomLevels() {
    webViewController.clearHostZoomLevels()
  }

  override fun allowSslExceptionForTabSession(tabId: String, info: SslErrorInfo) {
    webViewController.allowSslExceptionForTabSession(tabId, info)
  }

  override fun allowHttpForTabSession(tabId: String, httpUrl: String) {
    webViewController.allowHttpForTabSession(tabId, httpUrl)
  }

  override fun resolveSafeBrowsingWarning(tabId: String, requestId: Long, proceed: Boolean) {
    webViewController.resolveSafeBrowsingWarning(tabId, requestId, proceed)
  }

  override fun getCommittedUrl(tabId: String): String? = webViewController.getCommittedUrl(tabId)

  override fun captureTabThumbnail(tabId: String): Bitmap? =
    webViewController.captureTabThumbnail(tabId)

  override fun onAppForegroundChanged(inForeground: Boolean) {
    webViewController.onAppForegroundChanged(inForeground)
  }
}
