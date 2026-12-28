package com.example.engine

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import androidx.annotation.VisibleForTesting
import androidx.webkit.SafeBrowsingResponseCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebResourceErrorCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewFeature
import com.example.data.BrowserSettings
import com.example.data.WebDataClearRequest
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.AndroidWebKitDocumentStartBridge
import com.example.engine.adblock.CookieStoreBridge
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticScriptBuilder
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.ExternalSchemeLaunchResult
import com.example.engine.adblock.MainFrameNavigationDecision
import com.example.engine.adblock.MainFrameRedirectTracker
import com.example.engine.adblock.NavigationFilter
import com.example.engine.adblock.ProfileCookieStoreBridge
import com.example.engine.adblock.RedirectLoopCheckResult
import com.example.engine.adblock.WebViewRequestInterceptor
import com.example.engine.security.AndroidWebKitPrivacyBridge
import com.example.engine.security.AndroidWebKitSecurityBridge
import com.example.engine.security.AppNavigationDecision
import com.example.engine.security.DnsPrivacyStatus
import com.example.engine.security.EffectiveFingerprintConfig
import com.example.engine.security.FingerprintPolicyResolver
import com.example.engine.security.FingerprintProtectionScriptBuilder
import com.example.engine.security.FingerprintProtectionSettings
import com.example.engine.security.FingerprintSeedProvider
import com.example.engine.security.HttpsOnlyWarningInfo
import com.example.engine.security.HttpsUpgradeManager
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.NavigationErrorDecision
import com.example.engine.security.PageNavigationDecision
import com.example.engine.security.PrivateDownloadRecord
import com.example.engine.security.PrivateSessionCoordinator
import com.example.engine.security.SafeBrowsingResponseHandle
import com.example.engine.security.SafeBrowsingWarningInfo
import com.example.engine.security.ScopedSslExceptionStore
import com.example.engine.security.SiteFingerprintOverride
import com.example.engine.security.SslErrorInfo
import com.example.engine.security.WebRtcPolicy
import com.example.engine.security.WebRtcPrivacyScriptBuilder
import com.example.engine.security.WebViewPrivacyBridge
import com.example.engine.security.WebViewSecurityBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed class LoadUrlOutcome {
  data class Allowed(val effectiveUrl: String) : LoadUrlOutcome()
  data class Blocked(val blockedUrl: String, val matchedFilter: String?) : LoadUrlOutcome()
  data class ExternalHandled(val rawUrl: String) : LoadUrlOutcome()
  data class BlockedUnsafeScheme(val rawUrl: String, val scheme: String) : LoadUrlOutcome()
}

interface WebViewCallbacks {
  fun onPageStarted(tabId: String, url: String)
  fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean)
  fun onProgressChanged(tabId: String, progress: Int)
  fun onTitleChanged(tabId: String, title: String)
  fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean)
  fun onVisitedUrlChanged(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) {}
  fun onPageError(tabId: String, errorDescription: String)
  fun onRendererProcessGone(tabId: String, didCrash: Boolean)
  fun onDownloadRequested(
    systemDownloadId: Long,
    fileName: String,
    url: String,
    mimeType: String,
    contentLength: Long,
  )
  fun onDownloadRequested(
    tabId: String,
    isPrivate: Boolean,
    systemDownloadId: Long,
    fileName: String,
    url: String,
    mimeType: String,
    contentLength: Long,
  ) {
    onDownloadRequested(systemDownloadId, fileName, url, mimeType, contentLength)
  }
  fun onShowFileChooser(
    callback: ValueCallback<Array<Uri>>,
    acceptTypes: Array<String>?,
    allowMultiple: Boolean,
  ): Boolean
  fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int)

  fun onUrlUpgraded(tabId: String, upgradedUrl: String) {}
  fun onSslErrorWarning(info: SslErrorInfo) {}
  fun onHttpsOnlyWarning(info: HttpsOnlyWarningInfo) {}
  fun onSafeBrowsingWarning(info: SafeBrowsingWarningInfo) {}
  fun onCustomViewShown(view: android.view.View, callback: WebChromeClient.CustomViewCallback) {}
  fun onCustomViewHidden() {}
  fun onNavigationBlocked(tabId: String, blockedUrl: String, sourceUrl: String, matchedFilter: String?) {}
  fun onPopupBlocked(tabId: String, blockedUrl: String?, reason: String) {}
  fun onOpenNewTabRequested(openerTabId: String, url: String): Boolean = false
}

private data class AppliedWebConfig(
  val javaScriptEnabled: Boolean,
  val darkWebContent: Boolean,
  val blockPopups: Boolean,
  val desktopMode: Boolean,
  val safeBrowsingEnabled: Boolean,
  val webRtcPolicy: WebRtcPolicy,
  val webSocketProtectionEnabled: Boolean,
)

private data class PendingSafeBrowsingRequest(
  val requestId: Long,
  val url: String,
  val handle: SafeBrowsingResponseHandle,
)

class WebViewController(
  private val adBlockRuntime: AdBlockRuntime? = null,
  private val cosmeticController: CosmeticInjectionController =
    CosmeticInjectionController(adBlockRuntime),
  private val httpsUpgradeManager: HttpsUpgradeManager = HttpsUpgradeManager(),
  private val securityBridge: WebViewSecurityBridge = AndroidWebKitSecurityBridge,
  private val sslExceptionStore: ScopedSslExceptionStore = ScopedSslExceptionStore(),
  private val thirdPartyCookiePolicy: (String?) -> Boolean = { false },
  private val privacyBridge: WebViewPrivacyBridge = AndroidWebKitPrivacyBridge,
  private val documentStartBridge: DocumentStartJsBridge = AndroidWebKitDocumentStartBridge,
  private val fingerprintSeedProvider: FingerprintSeedProvider = FingerprintSeedProvider(),
) {
  private val webViews = mutableMapOf<String, WebView>()
  private val appliedConfigs = mutableMapOf<String, AppliedWebConfig>()
  private val topLevelPageUrls = ConcurrentHashMap<String, String>()
  private val lastSafeCommittedUrls = ConcurrentHashMap<String, String>()
  private val redirectTracker = MainFrameRedirectTracker()
  private val recentBlockedPageStartedUrls = ConcurrentHashMap<String, String>()
  private val popupApprovedTabUrls = ConcurrentHashMap<String, String>()
  private val tabHttpsModes = ConcurrentHashMap<String, HttpsUpgradeMode>()
  private val callbacksByTab = ConcurrentHashMap<String, WebViewCallbacks>()
  private val pendingSafeBrowsingHandles = ConcurrentHashMap<String, PendingSafeBrowsingRequest>()
  private val safeBrowsingRequestSeq = AtomicLong(0L)
  private val safeBrowsingInitAttempted = AtomicBoolean(false)
  private val safeBrowsingReady = AtomicBoolean(false)
  private val thirdPartyCookieExceptions = ConcurrentHashMap<String, Boolean>()
  private val isPrivateTabs = ConcurrentHashMap<String, Boolean>()
  private val privateCookieManagers = ConcurrentHashMap<String, CookieManager>()
  private val privateSessionCoordinator = PrivateSessionCoordinator()
  private val privacyScriptHandlers = ConcurrentHashMap<String, Pair<String, ScriptHandler>>()
  private val fingerprintScriptHandlers = ConcurrentHashMap<String, Pair<String, ScriptHandler>>()
  private val desktopViewportScriptHandlers = ConcurrentHashMap<String, ScriptHandler>()
  private val pageZoomScriptHandlers = ConcurrentHashMap<String, Pair<Int, ScriptHandler>>()
  private val tabZoomPercents = ConcurrentHashMap<String, Int>()
  private val hostZoomLevels = ConcurrentHashMap<String, Int>()
  private val bypassCacheOnNextLoadTabs = ConcurrentHashMap.newKeySet<String>()
  private val siteFingerprintOverrides = ConcurrentHashMap<String, SiteFingerprintOverride>()
  private val backHistoryFloorByTab = ConcurrentHashMap<String, Int>()
  private val userInteractedWithPageTabs = ConcurrentHashMap<String, Boolean>()

  @Volatile private var currentWebRtcPolicy: WebRtcPolicy = WebRtcPolicy.RESTRICT_LOCAL_IP
  @Volatile private var currentFingerprintSettings: FingerprintProtectionSettings =
    FingerprintProtectionSettings()
  @Volatile private var latestDnsPrivacyStatus: DnsPrivacyStatus = DnsPrivacyStatus()
  @Volatile private var appInForeground: Boolean = true
  private val dataClearingInProgress = AtomicBoolean(false)

  fun setDataClearingInProgress(inProgress: Boolean) {
    dataClearingInProgress.set(inProgress)
  }

  fun isDataClearingInProgress(): Boolean = dataClearingInProgress.get()

  val isMultiProfileIsolationSupported: Boolean
    get() = privacyBridge.isMultiProfileSupported

  val isCosmeticDocumentStartSupported: Boolean
    get() = !cosmeticController.isUsingDocumentStartFallback

  @VisibleForTesting
  var externalActivityLauncher: (Context, Intent) -> Unit = { ctx, intent ->
    ctx.startActivity(intent)
  }

  @VisibleForTesting
  var normalCookieProvider: (String) -> String? = { url ->
    try {
      CookieManager.getInstance().getCookie(url)
    } catch (_: Throwable) {
      null
    }
  }

  @VisibleForTesting
  var downloadEnqueuer: (Context, DownloadManager.Request) -> Long = { ctx, request ->
    val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
      ?: throw IllegalStateException("DownloadManager system service unavailable")
    dm.enqueue(request)
  }

  private val popupStagingCoordinator =
    PopupStagingCoordinator(
      adBlockRuntime = adBlockRuntime,
      thirdPartyCookieDisabler = { staging -> thirdPartyCookieApplier(staging, false) },
      externalActivityLauncher = { externalActivityLauncher },
      isTabPrivate = { tabId -> isPrivateTabs[tabId] == true || privateSessionCoordinator.hasPrivateTab(tabId) },
      attachPrivateProfileForTab = { stagingWebView, openerTabId ->
        val profileName = privateSessionCoordinator.getProfileNameForTab(openerTabId)
          ?: return@PopupStagingCoordinator false
        privacyBridge.attachPrivateProfile(stagingWebView, profileName)
      },
    )

  fun setThirdPartyCookiePolicies(policies: Map<String, Boolean>) {
    thirdPartyCookieExceptions.clear()
    for ((rawHost, allowed) in policies) {
      if (!allowed) continue
      val normalized = com.example.engine.adblock.AdBlockPolicy.normalizeTargetHost(rawHost) ?: continue
      thirdPartyCookieExceptions[normalized] = true
    }
    val applyToLiveWebViews = {
      webViews.entries.toList().forEach { (tabId, webView) ->
        applyThirdPartyCookiePolicy(tabId, webView)
      }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      applyToLiveWebViews()
    } else {
      Handler(Looper.getMainLooper()).post { applyToLiveWebViews() }
    }
  }

  fun isThirdPartyCookiesAllowed(host: String?): Boolean {
    val normalized = com.example.engine.adblock.AdBlockPolicy.normalizeTargetHost(host) ?: return false
    if (resolveMatchedThirdPartyCookieHost(normalized) != null) return true
    return thirdPartyCookiePolicy(normalized)
  }

  private fun resolveMatchedThirdPartyCookieHost(normalizedHost: String): String? {
    if (thirdPartyCookieExceptions[normalizedHost] == true) return normalizedHost
    val isIpV4 = normalizedHost.all { it.isDigit() || it == '.' }
    val isIpV6 = normalizedHost.contains(':')
    if (isIpV4 || isIpV6 || !normalizedHost.contains('.')) return null
    val labels = normalizedHost.split('.')
    for (i in 1 until labels.size - 1) {
      val candidate = labels.subList(i, labels.size).joinToString(".")
      if (thirdPartyCookieExceptions[candidate] == true) return candidate
    }
    return null
  }

  @VisibleForTesting
  var thirdPartyCookieApplier: (WebView, Boolean) -> Unit = { webView, allow ->
    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, allow)
  }

  fun registerPrivateTab(tabId: String): String? {
    if (!privacyBridge.isMultiProfileSupported) {
      return null
    }
    isPrivateTabs[tabId] = true
    return privateSessionCoordinator.registerPrivateTab(tabId)
  }

  fun cleanupOrphanedPrivateProfiles(): Int {
    if (!privacyBridge.isMultiProfileSupported) return 0
    val existingNames =
      try {
        privacyBridge.getAllProfileNames()
      } catch (_: Throwable) {
        return 0
      }
    val orphans = privateSessionCoordinator.findOrphanedPrivateProfileNames(existingNames)
    var removed = 0
    for (orphan in orphans) {
      if (privacyBridge.clearAndDeletePrivateProfile(orphan)) {
        removed++
      }
    }
    return removed
  }

  fun getPrivateProfileNameForTab(tabId: String): String? {
    if (isPrivateTabs[tabId] != true && !privateSessionCoordinator.hasPrivateTab(tabId)) {
      return null
    }
    return privateSessionCoordinator.getProfileNameForTab(tabId)
  }

  private fun getPrivateCookieManagerForTab(tabId: String): CookieManager? {
    privateCookieManagers[tabId]?.let { return it }
    if (Looper.myLooper() != Looper.getMainLooper()) {
      return null
    }
    val profileName = getPrivateProfileNameForTab(tabId) ?: return null
    return privacyBridge.getProfileCookieManager(profileName)?.also { cm ->
      privateCookieManagers[tabId] = cm
    }
  }

  fun isThirdPartyCookiesAllowedForTab(tabId: String, host: String?): Boolean {
    if (isPrivateTabs[tabId] == true) return false
    return isThirdPartyCookiesAllowed(host)
  }

  fun applyThirdPartyCookiePolicy(
    tabId: String,
    webView: WebView,
    urlOverride: String? = null,
  ) {
    val tabIsPrivate = isPrivateTabs[tabId] == true
    val allowThirdParty =
      if (tabIsPrivate) {
        false
      } else {
        val effectiveUrl =
          urlOverride?.takeIf { it.isNotBlank() } ?: topLevelPageUrls[tabId] ?: webView.url
        val hostname = com.example.engine.adblock.AdBlockPolicy.normalizeTargetHost(effectiveUrl)
        isThirdPartyCookiesAllowed(hostname)
      }
    if (tabIsPrivate) {
      val profileCookieManager = getPrivateCookieManagerForTab(tabId)
      if (profileCookieManager != null) {
        try {
          profileCookieManager.setAcceptThirdPartyCookies(webView, false)
        } catch (_: Throwable) {
        }
      }
    }
    thirdPartyCookieApplier(webView, allowThirdParty)
  }

  private val chromeVersionRegex = Regex("""Chrome/(\d+)""")
  private val wikiMobileHostRegex = Regex("""^([a-z0-9-]+)\.m\.(wikipedia|wiktionary|wikibooks|wikinews|wikiquote|wikisource|wikivoyage)\.org$""", RegexOption.IGNORE_CASE)
  private val mobileHostRewrites =
    mapOf(
      "m.youtube.com" to "www.youtube.com",
      "m.facebook.com" to "www.facebook.com",
      "mobile.facebook.com" to "www.facebook.com",
      "mobile.twitter.com" to "x.com",
      "mobile.x.com" to "x.com",
      "m.reddit.com" to "www.reddit.com",
      "m.imdb.com" to "www.imdb.com",
      "m.ebay.com" to "www.ebay.com",
      "m.twitch.tv" to "www.twitch.tv",
      "m.linkedin.com" to "www.linkedin.com",
      "m.soundcloud.com" to "soundcloud.com",
      "m.aliexpress.com" to "www.aliexpress.com",
      "m.yelp.com" to "www.yelp.com",
      "m.bbc.com" to "www.bbc.com",
      "m.bbc.co.uk" to "www.bbc.co.uk",
    )

  private fun resolveChromeMajorVersion(context: Context): String {
    val defaultUa =
      try {
        WebSettings.getDefaultUserAgent(context)
      } catch (_: Throwable) {
        ""
      }
    return chromeVersionRegex.find(defaultUa)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
      ?: "134"
  }

  private fun resolveDesktopUserAgent(context: Context): String {
    val major = resolveChromeMajorVersion(context)
    return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
  }

  private fun resolveDesktopUserAgentMetadata(context: Context): UserAgentMetadata {
    val major = resolveChromeMajorVersion(context)
    val fullVersion = "$major.0.0.0"
    val brands =
      listOf(
        UserAgentMetadata.BrandVersion.Builder()
          .setBrand("Chromium")
          .setMajorVersion(major)
          .setFullVersion(fullVersion)
          .build(),
        UserAgentMetadata.BrandVersion.Builder()
          .setBrand("Google Chrome")
          .setMajorVersion(major)
          .setFullVersion(fullVersion)
          .build(),
        UserAgentMetadata.BrandVersion.Builder()
          .setBrand("Not:A-Brand")
          .setMajorVersion("99")
          .setFullVersion("99.0.0.0")
          .build(),
      )
    val builder =
      UserAgentMetadata.Builder()
        .setBrandVersionList(brands)
        .setFullVersion(fullVersion)
        .setPlatform("Linux")
        .setPlatformVersion("")
        .setArchitecture("x86")
        .setModel("")
        .setMobile(false)
        .setBitness(64)
        .setWow64(false)
    try {
      if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)) {
        builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_DESKTOP))
      }
    } catch (_: UnsupportedOperationException) {
      // Safe fallback when WebView runtime lacks form-factors client hint support.
    } catch (_: NoSuchMethodError) {
      // Safe fallback on older WebView runtime versions.
    }
    return builder.build()
  }

  private fun normalizeUrlForDesktopMode(url: String): String {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
    val host = uri.host?.lowercase() ?: return url
    val rewrittenHost =
      mobileHostRewrites[host]
        ?: wikiMobileHostRegex.find(host)?.let { match ->
          "${match.groupValues[1]}.${match.groupValues[2]}.org"
        }
        ?: if (host == "www.youtube.com") host else return url
    val uriBuilder = uri.buildUpon().authority(rewrittenHost)
    if (rewrittenHost == "www.youtube.com" && uri.getQueryParameter("app") == null) {
      uriBuilder.appendQueryParameter("app", "desktop")
    }
    return uriBuilder.build().toString()
  }

  private fun normalizeUrlForMobileMode(url: String): String {
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url
    val host = uri.host?.lowercase() ?: return url
    if (host == "www.youtube.com" && uri.getQueryParameter("app") == "desktop") {
      val cleanBuilder = uri.buildUpon().clearQuery()
      uri.queryParameterNames.forEach { key ->
        if (key != "app") {
          uri.getQueryParameters(key).forEach { value ->
            cleanBuilder.appendQueryParameter(key, value)
          }
        }
      }
      return cleanBuilder.build().toString()
    }
    return url
  }

  private fun applyDesktopUserAgentAndHints(
    webView: WebView,
    webSettings: WebSettings,
    desktopMode: Boolean,
  ) {
    if (desktopMode) {
      webSettings.userAgentString = resolveDesktopUserAgent(webView.context)
      webSettings.layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
      webSettings.useWideViewPort = true
      webSettings.loadWithOverviewMode = true
    } else {
      webSettings.userAgentString = null
      webSettings.layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
      webSettings.useWideViewPort = true
      webSettings.loadWithOverviewMode = true
    }
    try {
      if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
        if (desktopMode) {
          WebSettingsCompat.setUserAgentMetadata(
            webSettings,
            resolveDesktopUserAgentMetadata(webView.context),
          )
        } else {
          WebSettingsCompat.setUserAgentMetadata(
            webSettings,
            UserAgentMetadata.Builder().build(),
          )
        }
      }
    } catch (_: UnsupportedOperationException) {
      // Safe fallback when WebView APK boundary provider lacks client hints support.
    } catch (_: NoSuchMethodError) {
      // Safe fallback on older WebView runtime versions.
    }
  }

  val isSafeBrowsingFeatureSupported: Boolean
    get() =
      securityBridge.isSafeBrowsingEnableSupported &&
        securityBridge.isStartSafeBrowsingSupported &&
        securityBridge.isSafeBrowsingHitSupported

  val isSafeBrowsingRuntimeReady: Boolean
    get() = safeBrowsingReady.get()

  fun ensureSafeBrowsingInitialized(
    context: Context,
    onResult: ((Boolean) -> Unit)? = null,
  ) {
    if (!securityBridge.isStartSafeBrowsingSupported) {
      safeBrowsingReady.set(false)
      onResult?.invoke(false)
      return
    }
    if (!safeBrowsingInitAttempted.compareAndSet(false, true)) {
      onResult?.invoke(safeBrowsingReady.get())
      return
    }
    securityBridge.startSafeBrowsing(context) { ready ->
      safeBrowsingReady.set(ready)
      onResult?.invoke(ready)
    }
  }

  fun hasWebView(tabId: String): Boolean = webViews.containsKey(tabId)

  fun getCommittedUrl(tabId: String): String? = webViews[tabId]?.url

  @VisibleForTesting
  fun getTopLevelPageUrlForTest(tabId: String): String? = topLevelPageUrls[tabId]

  @VisibleForTesting
  fun getCosmeticControllerForTest(): CosmeticInjectionController = cosmeticController

  @VisibleForTesting
  fun getHttpsUpgradeManagerForTest(): HttpsUpgradeManager = httpsUpgradeManager

  @VisibleForTesting
  fun getSslExceptionStoreForTest(): ScopedSslExceptionStore = sslExceptionStore

  @VisibleForTesting
  fun getPendingPopupCountForTest(): Int = popupStagingCoordinator.getPendingCount()

  @VisibleForTesting
  fun isPrivateTabForTest(tabId: String): Boolean =
    isPrivateTabs[tabId] == true || privateSessionCoordinator.hasPrivateTab(tabId)

  @VisibleForTesting
  fun activePrivateSessionProfileNameForTest(): String? =
    privateSessionCoordinator.getActiveSessionProfileName()

  @VisibleForTesting
  fun activePrivateTabCountForTest(): Int =
    privateSessionCoordinator.activePrivateTabCount()

  @VisibleForTesting
  fun getTransientPrivateDownloadsForTest(): List<PrivateDownloadRecord> =
    privateSessionCoordinator.getTransientDownloadsSnapshot()

  @VisibleForTesting
  fun hasActivePrivacyScriptHandlerForTest(tabId: String): Boolean =
    privacyScriptHandlers.containsKey(tabId)

  @VisibleForTesting
  fun hasActiveFingerprintScriptHandlerForTest(tabId: String): Boolean =
    fingerprintScriptHandlers.containsKey(tabId)

  @VisibleForTesting
  fun getFingerprintScriptHandlerTagForTest(tabId: String): String? =
    fingerprintScriptHandlers[tabId]?.first

  @VisibleForTesting
  fun getFingerprintSeedForTest(tabId: String, origin: String): String =
    fingerprintSeedProvider.deriveSeedHex(
      tabId = tabId,
      isPrivate = isPrivateTabs[tabId] == true,
      origin = origin,
    )

  @VisibleForTesting
  fun hasPrivateFingerprintSaltForTest(tabId: String): Boolean =
    fingerprintSeedProvider.hasPrivateSaltForTest(tabId)

  @VisibleForTesting
  fun getLatestDnsPrivacyStatusForTest(): DnsPrivacyStatus = latestDnsPrivacyStatus

  @VisibleForTesting
  fun markPopupTargetApproved(tabId: String, url: String) {
    popupApprovedTabUrls[tabId] = url
  }

  fun setWebRtcPolicy(policy: WebRtcPolicy) {
    val changed = currentWebRtcPolicy != policy
    currentWebRtcPolicy = policy
    if (changed) {
      val syncLive = {
        webViews.entries.toList().forEach { (tabId, webView) ->
          val tabUrl = topLevelPageUrls[tabId] ?: webView.url
          syncPrivacyScriptForUrl(tabId, webView, tabUrl, injectFallbackIfNeeded = false)
          val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(tabUrl)
          if (originRule != null) {
            safeEvaluateJavascript(
              webView,
              WebRtcPrivacyScriptBuilder.buildSetModeScript(policy, originRule),
            )
          }
        }
      }
      if (Looper.myLooper() == Looper.getMainLooper()) {
        syncLive()
      } else {
        Handler(Looper.getMainLooper()).post { syncLive() }
      }
    }
  }

  fun setFingerprintSettings(settings: FingerprintProtectionSettings) {
    val changed = currentFingerprintSettings != settings
    currentFingerprintSettings = settings
    if (changed) {
      resyncAllFingerprintScripts()
    }
  }

  fun setSiteFingerprintOverrides(overrides: Map<String, SiteFingerprintOverride>) {
    val normalized = mutableMapOf<String, SiteFingerprintOverride>()
    for ((rawHost, mode) in overrides) {
      if (mode == SiteFingerprintOverride.DEFAULT) continue
      val host = com.example.engine.adblock.AdBlockPolicy.normalizeTargetHost(rawHost) ?: continue
      normalized[host] = mode
    }
    if (siteFingerprintOverrides == normalized) return
    siteFingerprintOverrides.clear()
    siteFingerprintOverrides.putAll(normalized)
    resyncAllFingerprintScripts()
  }

  private fun resyncAllFingerprintScripts() {
    val syncLive = {
      webViews.entries.toList().forEach { (tabId, webView) ->
        val tabUrl = topLevelPageUrls[tabId] ?: webView.url
        syncFingerprintScriptForTab(
          tabId = tabId,
          webView = webView,
          url = tabUrl,
          injectFallbackIfNeeded = false,
          pushLiveConfig = true,
        )
      }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      syncLive()
    } else {
      Handler(Looper.getMainLooper()).post { syncLive() }
    }
  }

  fun onNetworkEnvironmentChanged(status: DnsPrivacyStatus) {
    latestDnsPrivacyStatus = status
    recentBlockedPageStartedUrls.clear()
  }

  fun clearTabContext(tabId: String) {
    topLevelPageUrls.remove(tabId)
    lastSafeCommittedUrls.remove(tabId)
    redirectTracker.clearTab(tabId)
    recentBlockedPageStartedUrls.remove(tabId)
    popupApprovedTabUrls.remove(tabId)
    popupStagingCoordinator.clearTab(tabId)
    cosmeticController.clearTabContext(tabId)
    removePrivacyScriptHandler(tabId)
    removeFingerprintScriptHandler(tabId)
    removeDesktopViewportScriptHandler(tabId)
    removePageZoomScriptHandler(tabId)
    tabZoomPercents.remove(tabId)
    bypassCacheOnNextLoadTabs.remove(tabId)
    httpsUpgradeManager.clearTab(tabId)
    sslExceptionStore.clearTab(tabId)
    cancelPendingSafeBrowsingForTab(tabId)
    backHistoryFloorByTab.remove(tabId)
    userInteractedWithPageTabs.remove(tabId)
  }

  fun resetTabToHome(tabId: String) {
    clearTabContext(tabId)
    appliedConfigs.remove(tabId)
    privateCookieManagers.remove(tabId)
    webViews.remove(tabId)?.let { webView ->
      destroyWebViewSafely(
        webView = webView,
        clearHistory = true,
        clearCacheAndForm = isPrivateTabs[tabId] == true,
      )
    }
  }

  fun onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs: Boolean = true) {
    cosmeticController.onPolicyChanged(clearActiveDomOnDisabledTabs)
  }

  fun syncTabHttpsMode(tabId: String, mode: HttpsUpgradeMode) {
    tabHttpsModes[tabId] = mode
  }

  fun allowHttpForTabSession(tabId: String, originalHttpUrl: String) {
    val allowedUrl = httpsUpgradeManager.allowHttpForTabSession(tabId, originalHttpUrl)
    topLevelPageUrls[tabId] = allowedUrl
    val webView = webViews[tabId]
    if (webView != null) {
      applyThirdPartyCookiePolicy(tabId, webView, allowedUrl)
    }
    syncPrivacyScriptForUrl(tabId, webView, allowedUrl)
    syncFingerprintScriptForTab(tabId, webView, allowedUrl)
    cosmeticController.onNavigationRequested(tabId, webView, allowedUrl)
    webView?.loadUrl(allowedUrl)
  }

  fun allowSslExceptionForTabSession(tabId: String, info: SslErrorInfo) {
    sslExceptionStore.allowForTabSession(info)
    val webView = webViews[tabId]
    if (info.navigationUrl.isNotBlank()) {
      topLevelPageUrls[tabId] = info.navigationUrl
      if (webView != null) {
        applyThirdPartyCookiePolicy(tabId, webView, info.navigationUrl)
      }
      syncPrivacyScriptForUrl(tabId, webView, info.navigationUrl)
      syncFingerprintScriptForTab(tabId, webView, info.navigationUrl)
      cosmeticController.onNavigationRequested(tabId, webView, info.navigationUrl)
      webView?.loadUrl(info.navigationUrl)
    } else {
      if (webView != null) {
        applyThirdPartyCookiePolicy(tabId, webView)
        val current = topLevelPageUrls[tabId] ?: webView.url
        syncPrivacyScriptForUrl(tabId, webView, current)
        syncFingerprintScriptForTab(tabId, webView, current)
      }
      webView?.reload()
    }
  }

  fun resolveSafeBrowsingWarning(tabId: String, requestId: Long, proceed: Boolean) {
    val pending = pendingSafeBrowsingHandles[tabId] ?: return
    if (pending.requestId != requestId) return
    pendingSafeBrowsingHandles.remove(tabId, pending)
    if (proceed && securityBridge.isSafeBrowsingProceedSupported) {
      pending.handle.proceed(false)
    } else {
      pending.handle.backToSafety(true)
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  fun getOrCreateWebView(
    context: Context,
    tabId: String,
    settings: BrowserSettings,
    desktopMode: Boolean,
    callbacks: WebViewCallbacks,
    isPrivate: Boolean = false,
  ): WebView {
    if (isPrivate && !privacyBridge.isMultiProfileSupported) {
      throw IllegalStateException("Private browsing requires WebKit MULTI_PROFILE isolation.")
    }
    val resolvedPrivateProfileName =
      if (isPrivate) {
        registerPrivateTab(tabId)
          ?: throw IllegalStateException("Private browsing requires an isolated WebKit profile.")
      } else {
        null
      }

    callbacksByTab[tabId] = callbacks
    tabHttpsModes[tabId] = settings.httpsUpgradeMode
    isPrivateTabs[tabId] = isPrivate
    currentWebRtcPolicy = settings.webRtcPolicy
    if (settings.safeBrowsingEnabled) {
      ensureSafeBrowsingInitialized(context)
    }

    val existing = webViews[tabId]
    if (existing != null) {
      (existing.parent as? ViewGroup)?.removeView(existing)
      applyRendererPriority(existing)
      try {
        existing.onResume()
      } catch (_: Throwable) {
      }
      applySettings(tabId, existing, settings, desktopMode)
      return existing
    }

    backHistoryFloorByTab[tabId] = 0
    userInteractedWithPageTabs.remove(tabId)

    val webView =
      WebView(context).apply {
        layoutParams =
          ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
          )
        setBackgroundColor(
          if (settings.darkWebContent) 0xFF191B28.toInt() else android.graphics.Color.WHITE
        )
        isFocusable = true
        isFocusableInTouchMode = true
        isScrollbarFadingEnabled = true
        applyRendererPriority(this)
        setOnTouchListener { v, event ->
          val wv = v as? WebView
          if (
            event.actionMasked == MotionEvent.ACTION_DOWN &&
              (!wv?.url.isNullOrBlank() || topLevelPageUrls.containsKey(tabId))
          ) {
            userInteractedWithPageTabs[tabId] = true
          }
          false
        }
        setOnKeyListener { v, _, event ->
          val wv = v as? WebView
          if (
            event.action == KeyEvent.ACTION_DOWN &&
              (!wv?.url.isNullOrBlank() || topLevelPageUrls.containsKey(tabId))
          ) {
            userInteractedWithPageTabs[tabId] = true
          }
          false
        }

        if (resolvedPrivateProfileName != null) {
          val attached = privacyBridge.attachPrivateProfile(this, resolvedPrivateProfileName)
          if (!attached) {
            stopLoading()
            destroy()
            isPrivateTabs.remove(tabId)
            privateCookieManagers.remove(tabId)
            privateSessionCoordinator.closePrivateTab(tabId)
            throw IllegalStateException(
              "Failed to attach isolated WebKit profile for private tab $tabId."
            )
          }
          privacyBridge.getProfileCookieManager(resolvedPrivateProfileName)?.let { cm ->
            privateCookieManagers[tabId] = cm
          }
        }
        applySettings(tabId, this, settings, desktopMode)

        webViewClient =
          object : WebViewClientCompat() {
            override fun shouldOverrideUrlLoading(
              view: WebView,
              request: WebResourceRequest,
            ): Boolean {
              if (dataClearingInProgress.get()) return true
              val uri = request.url ?: return false
              val rawUrl = uri.toString()
              val headers = request.requestHeaders
              val method = request.method ?: "GET"
              val isRedirect =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) request.isRedirect else false
              val currentSource = topLevelPageUrls[tabId] ?: view.url
              val scheme = NavigationFilter.extractScheme(rawUrl)

              if (!request.isForMainFrame) {
                if (scheme == "http" || scheme == "https") {
                  val mode = tabHttpsModes[tabId] ?: HttpsUpgradeMode.STANDARD
                  val decision =
                    httpsUpgradeManager.evaluatePageNavigation(
                      tabId = tabId,
                      url = rawUrl,
                      isForMainFrame = false,
                      isRedirect = isRedirect,
                      method = method,
                      mode = mode,
                    )
                  if (decision == PageNavigationDecision.ContinueNormal) {
                    cosmeticController.onNavigationRequested(tabId, view, rawUrl)
                  }
                  return false
                }
                if (scheme == "about" || scheme == "file") {
                  return false
                }
                if (scheme == null || scheme in setOf("javascript", "data", "blob", "vbscript")) {
                  return true
                }
                if (!request.hasGesture()) {
                  callbacks.onNavigationBlocked(
                    tabId = tabId,
                    blockedUrl = rawUrl,
                    sourceUrl = currentSource.orEmpty(),
                    matchedFilter = "subframe-external-scheme:$scheme",
                  )
                  return true
                }
                return handleExternalNavigationOverride(
                  context = context,
                  view = view,
                  tabId = tabId,
                  rawUrl = rawUrl,
                  scheme = scheme,
                  sourceUrl = currentSource,
                  method = method,
                  callbacks = callbacks,
                )
              }

              if (request.hasGesture()) {
                userInteractedWithPageTabs[tabId] = true
              }

              redirectTracker.recordMethod(tabId, method)
              val loopCheck = redirectTracker.evaluateMainFrameHop(tabId, rawUrl, isRedirect)
              if (loopCheck is RedirectLoopCheckResult.BlockLoop) {
                callbacks.onNavigationBlocked(
                  tabId = tabId,
                  blockedUrl = rawUrl,
                  sourceUrl = currentSource.orEmpty(),
                  matchedFilter = loopCheck.reason,
                )
                return true
              }

              return when (
                val navDecision =
                  NavigationFilter.evaluateNavigation(
                    adBlockRuntime = adBlockRuntime,
                    targetUrl = rawUrl,
                    sourceUrl = currentSource,
                    method = method,
                    headers = headers,
                    isPopup = false,
                  )
              ) {
                is MainFrameNavigationDecision.InternalWebScheme -> {
                  topLevelPageUrls.remove(tabId)
                  cosmeticController.clearTabContext(tabId)
                  removePrivacyScriptHandler(tabId)
                  removeFingerprintScriptHandler(tabId)
                  false
                }
                is MainFrameNavigationDecision.BlockUnsafeScheme -> {
                  callbacks.onNavigationBlocked(
                    tabId = tabId,
                    blockedUrl = navDecision.rawUrl,
                    sourceUrl = currentSource.orEmpty(),
                    matchedFilter = "unsafe-scheme:${navDecision.scheme}",
                  )
                  true
                }
                is MainFrameNavigationDecision.ExternalScheme -> {
                  if (isRedirect && !request.hasGesture()) {
                    callbacks.onNavigationBlocked(
                      tabId = tabId,
                      blockedUrl = navDecision.rawUrl,
                      sourceUrl = currentSource.orEmpty(),
                      matchedFilter = "ungestured-external-scheme:${navDecision.scheme}",
                    )
                    true
                  } else {
                    handleExternalNavigationOverride(
                      context = context,
                      view = view,
                      tabId = tabId,
                      rawUrl = navDecision.rawUrl,
                      scheme = navDecision.scheme,
                      sourceUrl = currentSource,
                      method = method,
                      callbacks = callbacks,
                    )
                  }
                }
                is MainFrameNavigationDecision.Block -> {
                  callbacks.onNavigationBlocked(
                    tabId = tabId,
                    blockedUrl = navDecision.blockedUrl,
                    sourceUrl = navDecision.sourceUrl,
                    matchedFilter = navDecision.matchedFilter,
                  )
                  true
                }
                is MainFrameNavigationDecision.Allow -> {
                  val mode = tabHttpsModes[tabId] ?: HttpsUpgradeMode.STANDARD
                  val rewrittenFrom = navDecision.rewrittenFromUrl
                  if (
                    rewrittenFrom != null &&
                      method.equals("GET", ignoreCase = true) &&
                      !redirectTracker.wasRecentlyRewrittenTo(tabId, navDecision.effectiveUrl)
                  ) {
                    redirectTracker.recordRewriteTarget(tabId, navDecision.effectiveUrl)
                    val rewrittenFinalUrl =
                      when (
                        val appDecision =
                          httpsUpgradeManager.evaluateAppNavigation(
                            tabId = tabId,
                            url = navDecision.effectiveUrl,
                            mode = mode,
                            method = method,
                          )
                      ) {
                        is AppNavigationDecision.Allow -> appDecision.url
                        is AppNavigationDecision.UpgradeToHttps -> {
                          callbacks.onUrlUpgraded(tabId, appDecision.upgradedUrl)
                          appDecision.upgradedUrl
                        }
                      }
                    topLevelPageUrls[tabId] = rewrittenFinalUrl
                    applyThirdPartyCookiePolicy(tabId, view, rewrittenFinalUrl)
                    syncPrivacyScriptForUrl(tabId, view, rewrittenFinalUrl)
                    syncFingerprintScriptForTab(tabId, view, rewrittenFinalUrl)
                    cosmeticController.onNavigationRequested(tabId, view, rewrittenFinalUrl)
                    view.loadUrl(rewrittenFinalUrl)
                    return true
                  }
                  if (!redirectTracker.wasRecentlyRewrittenTo(tabId, navDecision.effectiveUrl)) {
                    redirectTracker.clearRewriteHistory(tabId)
                  }

                  when (
                    val httpsDecision =
                      httpsUpgradeManager.evaluatePageNavigation(
                        tabId = tabId,
                        url = navDecision.effectiveUrl,
                        isForMainFrame = true,
                        isRedirect = isRedirect,
                        method = method,
                        mode = mode,
                        sourceUrl = currentSource,
                      )
                  ) {
                    PageNavigationDecision.ContinueNormal -> {
                      topLevelPageUrls[tabId] = navDecision.effectiveUrl
                      applyThirdPartyCookiePolicy(tabId, view, navDecision.effectiveUrl)
                      syncPrivacyScriptForUrl(tabId, view, navDecision.effectiveUrl)
                      syncFingerprintScriptForTab(tabId, view, navDecision.effectiveUrl)
                      cosmeticController.onNavigationRequested(tabId, view, navDecision.effectiveUrl)
                      false
                    }
                    is PageNavigationDecision.RedirectToHttps -> {
                      val upgradedCheck =
                        NavigationFilter.evaluateNavigation(
                          adBlockRuntime = adBlockRuntime,
                          targetUrl = httpsDecision.upgradedUrl,
                          sourceUrl = currentSource,
                          method = method,
                          headers = headers,
                          isPopup = false,
                        )
                      if (upgradedCheck is MainFrameNavigationDecision.Block) {
                        callbacks.onNavigationBlocked(
                          tabId = tabId,
                          blockedUrl = upgradedCheck.blockedUrl,
                          sourceUrl = upgradedCheck.sourceUrl,
                          matchedFilter = upgradedCheck.matchedFilter,
                        )
                        true
                      } else {
                        val finalUpgraded =
                          (upgradedCheck as? MainFrameNavigationDecision.Allow)?.effectiveUrl
                            ?: httpsDecision.upgradedUrl
                        topLevelPageUrls[tabId] = finalUpgraded
                        applyThirdPartyCookiePolicy(tabId, view, finalUpgraded)
                        callbacks.onUrlUpgraded(tabId, finalUpgraded)
                        syncPrivacyScriptForUrl(tabId, view, finalUpgraded)
                        syncFingerprintScriptForTab(tabId, view, finalUpgraded)
                        cosmeticController.onNavigationRequested(tabId, view, finalUpgraded)
                        view.loadUrl(finalUpgraded)
                        true
                      }
                    }
                    is PageNavigationDecision.BlockAndWarnHttpsOnly -> {
                      callbacks.onHttpsOnlyWarning(httpsDecision.warning)
                      true
                    }
                  }
                }
              }
            }

            override fun shouldInterceptRequest(
              view: WebView?,
              request: WebResourceRequest?,
            ): WebResourceResponse? {
              val req = request ?: return null
              val requestUrl = req.url?.toString()
              if (req.isForMainFrame) {
                val mainMethod = req.method ?: "GET"
                redirectTracker.recordMethod(tabId, mainMethod)
                if (WebViewRequestInterceptor.isHttpScheme(requestUrl) && requestUrl != null) {
                  val sourceForMainFrame = topLevelPageUrls[tabId] ?: requestUrl
                  val check =
                    NavigationFilter.evaluateNavigation(
                      adBlockRuntime = adBlockRuntime,
                      targetUrl = requestUrl,
                      sourceUrl = sourceForMainFrame,
                      method = mainMethod,
                      headers = req.requestHeaders,
                      isPopup = false,
                    )
                  if (check !is MainFrameNavigationDecision.Block) {
                    topLevelPageUrls[tabId] = requestUrl
                    scheduleMainThreadPrivacySync(tabId, view ?: webViews[tabId], requestUrl)
                    cosmeticController.onMainFrameIntercepted(tabId, requestUrl)
                  }
                } else {
                  topLevelPageUrls.remove(tabId)
                  scheduleMainThreadPrivacySync(tabId, view ?: webViews[tabId], null)
                  cosmeticController.onMainFrameIntercepted(tabId, null)
                }
                return null
              }
              val tabCookieStore: CookieStoreBridge? =
                if (isPrivateTabs[tabId] == true) {
                  ProfileCookieStoreBridge { getPrivateCookieManagerForTab(tabId) }
                } else {
                  null
                }
              return WebViewRequestInterceptor.interceptRequest(
                adBlockRuntime = adBlockRuntime,
                request = req,
                topLevelPageUrl = topLevelPageUrls[tabId],
                thirdPartyCookiePolicy = { host -> isThirdPartyCookiesAllowedForTab(tabId, host) },
                cookieStore = tabCookieStore,
              )
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
              if (dataClearingInProgress.get()) return
              if (!url.isNullOrBlank()) {
                val sourceForStart = topLevelPageUrls[tabId] ?: lastSafeCommittedUrls[tabId]
                val navCheck =
                  NavigationFilter.evaluateNavigation(
                    adBlockRuntime = adBlockRuntime,
                    targetUrl = url,
                    sourceUrl = sourceForStart,
                    method = redirectTracker.getLastMethod(tabId),
                    headers = null,
                    isPopup = false,
                  )
                if (navCheck is MainFrameNavigationDecision.Block) {
                  view?.stopLoading()
                  val prevBlocked = recentBlockedPageStartedUrls.put(tabId, url)
                  if (view != null && prevBlocked != url && resolveNavigableBackSteps(tabId, view) > 0) {
                    goBack(tabId)
                  }
                  callbacks.onNavigationBlocked(
                    tabId = tabId,
                    blockedUrl = navCheck.blockedUrl,
                    sourceUrl = navCheck.sourceUrl,
                    matchedFilter = navCheck.matchedFilter,
                  )
                  return
                }
                if (navCheck is MainFrameNavigationDecision.BlockUnsafeScheme) {
                  view?.stopLoading()
                  callbacks.onNavigationBlocked(
                    tabId = tabId,
                    blockedUrl = navCheck.rawUrl,
                    sourceUrl = sourceForStart.orEmpty(),
                    matchedFilter = "unsafe-scheme:${navCheck.scheme}",
                  )
                  return
                }
                recentBlockedPageStartedUrls.remove(tabId)

                httpsUpgradeManager.onMainFramePageCommitted(tabId, url)
                redirectTracker.onPageCommitted(tabId, url)
                if (WebViewRequestInterceptor.isHttpScheme(url)) {
                  topLevelPageUrls[tabId] = url
                  lastSafeCommittedUrls[tabId] = url
                } else {
                  topLevelPageUrls.remove(tabId)
                }
                if (view != null) {
                  applyThirdPartyCookiePolicy(tabId, view, url)
                  syncPrivacyScriptForUrl(tabId, view, url, injectFallbackIfNeeded = true)
                  syncFingerprintScriptForTab(tabId, view, url, injectFallbackIfNeeded = true)
                  if (appliedConfigs[tabId]?.desktopMode == true &&
                    !documentStartBridge.isDocumentStartSupported
                  ) {
                    safeEvaluateJavascript(view, DesktopViewportScriptBuilder.buildEnableScript())
                  }
                  applyStoredZoomForUrl(tabId, view, url)
                  cosmeticController.onPageStarted(tabId, view, url)
                }
                callbacks.onPageStarted(tabId, url)
              }
              if (view != null) {
                syncBackHistoryFloorIfLanding(tabId, view)
                callbacks.onNavigationStateChanged(
                  tabId,
                  effectiveCanGoBack(tabId, view),
                  view.canGoForward(),
                )
              }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
              if (dataClearingInProgress.get()) return
              if (view != null && bypassCacheOnNextLoadTabs.remove(tabId)) {
                view.settings.cacheMode = WebSettings.LOAD_DEFAULT
              }
              if (view != null && !url.isNullOrBlank()) {
                redirectTracker.onPageCommitted(tabId, url)
                if (WebViewRequestInterceptor.isHttpScheme(url)) {
                  topLevelPageUrls[tabId] = url
                }
                applyThirdPartyCookiePolicy(tabId, view, url)
                if (appliedConfigs[tabId]?.desktopMode == true) {
                  safeEvaluateJavascript(view, DesktopViewportScriptBuilder.buildEnableScript())
                }
                applyStoredZoomForUrl(tabId, view, url)
                cosmeticController.onPageFinished(tabId, view, url)
                syncBackHistoryFloorIfLanding(tabId, view)
                callbacks.onPageFinished(
                  tabId = tabId,
                  url = url,
                  title = view.title?.takeIf { it.isNotBlank() } ?: UrlUtils.extractDisplayHost(url),
                  canGoBack = effectiveCanGoBack(tabId, view),
                  canGoForward = view.canGoForward(),
                )
              }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
              if (dataClearingInProgress.get()) return
              if (view != null) {
                val hasValidUrl =
                  !url.isNullOrBlank() && !url.equals("about:blank", ignoreCase = true)
                if (hasValidUrl && WebViewRequestInterceptor.isHttpScheme(url)) {
                  topLevelPageUrls[tabId] = url!!
                  lastSafeCommittedUrls[tabId] = url
                }
                cosmeticController.onVisitedHistoryUpdated(tabId, view, url)
                syncBackHistoryFloorIfLanding(tabId, view)
                val canGoBack = effectiveCanGoBack(tabId, view)
                val canGoForward = view.canGoForward()
                if (hasValidUrl) {
                  callbacks.onVisitedUrlChanged(tabId, url!!, canGoBack, canGoForward)
                } else {
                  callbacks.onNavigationStateChanged(tabId, canGoBack, canGoForward)
                }
              }
            }

            override fun onReceivedSslError(
              view: WebView?,
              handler: SslErrorHandler?,
              error: SslError?,
            ) {
              if (handler == null) return
              val handle = securityBridge.wrapSslHandler(handler)
              if (error == null) {
                handle.cancel()
                return
              }
              val info = SslErrorInfo.fromSslError(tabId, error)
              httpsUpgradeManager.markSslErrorOccurred(tabId, info.navigationUrl)

              if (sslExceptionStore.isAllowed(tabId, info)) {
                handle.proceed()
                return
              }

              // Default fail-closed behavior: immediately cancel before alerting user.
              handle.cancel()
              callbacks.onSslErrorWarning(info)
            }

            override fun onSafeBrowsingHit(
              view: WebView,
              request: WebResourceRequest,
              threatType: Int,
              callback: SafeBrowsingResponseCompat,
            ) {
              val handle = securityBridge.wrapResponse(callback)
              if (!securityBridge.isSafeBrowsingHitSupported) {
                handle.backToSafety(true)
                return
              }
              val url = request.url?.toString().orEmpty()
              handleSafeBrowsingHitInternal(tabId, url, threatType, handle, callbacks)
            }

            override fun onReceivedError(
              view: WebView,
              request: WebResourceRequest,
              error: WebResourceErrorCompat,
            ) {
              if (!request.isForMainFrame) return
              val errorCode =
                if (securityBridge.isWebResourceErrorCodeSupported) {
                  error.errorCode
                } else {
                  ERROR_UNKNOWN
                }
              val message =
                if (securityBridge.isWebResourceErrorDescriptionSupported) {
                  error.description?.toString()?.takeIf { it.isNotBlank() }
                } else {
                  null
                } ?: "Unable to load page"
              handleMainFrameErrorInternal(
                tabId = tabId,
                view = view,
                failingUrl = request.url?.toString(),
                errorCode = errorCode,
                description = message,
                callbacks = callbacks,
              )
            }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun onReceivedError(
              view: WebView?,
              errorCode: Int,
              description: String?,
              failingUrl: String?,
            ) {
              if (securityBridge.isWebResourceErrorCodeSupported) return
              handleMainFrameErrorInternal(
                tabId = tabId,
                view = view,
                failingUrl = failingUrl,
                errorCode = errorCode,
                description = description?.takeIf { it.isNotBlank() } ?: "Unable to load page",
                callbacks = callbacks,
              )
            }

            override fun onRenderProcessGone(
              view: WebView?,
              detail: RenderProcessGoneDetail?,
            ): Boolean {
              val didCrash =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                  detail?.didCrash() == true
                } else {
                  false
                }
              Log.w(
                "WebViewController",
                "WebView renderer process gone for tab=$tabId didCrash=$didCrash",
              )
              popupStagingCoordinator.clearTab(tabId)
              cosmeticController.clearTabContext(tabId)
              removePrivacyScriptHandler(tabId)
              removeFingerprintScriptHandler(tabId)
              httpsUpgradeManager.clearTab(tabId)
              sslExceptionStore.clearTab(tabId)
              cancelPendingSafeBrowsingForTab(tabId)
              webViews.remove(tabId)
              appliedConfigs.remove(tabId)
              topLevelPageUrls.remove(tabId)
              lastSafeCommittedUrls.remove(tabId)
              redirectTracker.clearTab(tabId)
              recentBlockedPageStartedUrls.remove(tabId)
              callbacksByTab.remove(tabId)
              tabHttpsModes.remove(tabId)
              backHistoryFloorByTab.remove(tabId)
              userInteractedWithPageTabs.remove(tabId)
              privateCookieManagers.remove(tabId)
              if (view != null) {
                (view.parent as? ViewGroup)?.removeView(view)
                try {
                  view.destroy()
                } catch (_: Throwable) {
                }
              }
              callbacks.onRendererProcessGone(tabId, didCrash)
              return true
            }
          }

        webChromeClient =
          object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
              callbacks.onProgressChanged(tabId, newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
              if (!title.isNullOrBlank()) {
                callbacks.onTitleChanged(tabId, title)
              }
            }

            override fun onCreateWindow(
              view: WebView?,
              isDialog: Boolean,
              isUserGesture: Boolean,
              resultMsg: Message?,
            ): Boolean {
              val blockPopups = appliedConfigs[tabId]?.blockPopups ?: true
              val openerUrl = topLevelPageUrls[tabId] ?: view?.url
              return popupStagingCoordinator.handleCreateWindow(
                openerWebView = view,
                tabId = tabId,
                openerUrl = openerUrl,
                blockPopups = blockPopups,
                isUserGesture = isUserGesture,
                resultMsg = resultMsg,
                callbacks = callbacks,
                onOpenAllowedUrl = { openerTabId, targetUrl ->
                  if (!callbacks.onOpenNewTabRequested(openerTabId, targetUrl)) {
                    evaluateAndLoadUrl(openerTabId, targetUrl)
                  }
                },
              )
            }

            override fun onShowFileChooser(
              webView: WebView?,
              filePathCallback: ValueCallback<Array<Uri>>?,
              fileChooserParams: FileChooserParams?,
            ): Boolean {
              if (filePathCallback == null) return false
              val acceptTypes = fileChooserParams?.acceptTypes
              val allowMultiple =
                fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
              return callbacks.onShowFileChooser(filePathCallback, acceptTypes, allowMultiple)
            }

            override fun onShowCustomView(view: android.view.View?, callback: CustomViewCallback?) {
              if (view != null && callback != null) {
                callbacks.onCustomViewShown(view, callback)
              }
            }

            override fun onHideCustomView() {
              callbacks.onCustomViewHidden()
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
              if (request == null) return
              if (currentWebRtcPolicy == WebRtcPolicy.DISABLED) {
                val resources = request.resources ?: emptyArray()
                val requestsWebRtcMedia =
                  resources.any {
                    it == PermissionRequest.RESOURCE_AUDIO_CAPTURE ||
                      it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
                  }
                if (requestsWebRtcMedia) {
                  request.deny()
                  return
                }
              }
              super.onPermissionRequest(request)
            }
          }

        setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
          if (isDoneCounting) {
            val displayIndex = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0
            callbacks.onFindMatchesUpdated(displayIndex, numberOfMatches)
          }
        }

        setDownloadListener(
          DownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            handleDownloadRequest(
              context = context,
              tabId = tabId,
              url = url,
              userAgent = userAgent,
              contentDisposition = contentDisposition,
              mimeType = mimeType,
              contentLength = contentLength,
              callbacks = callbacks,
            )
          }
        )
      }

    webViews[tabId] = webView
    return webView
  }

  @VisibleForTesting
  fun handleDownloadRequest(
    context: Context,
    tabId: String,
    url: String?,
    userAgent: String?,
    contentDisposition: String?,
    mimeType: String?,
    contentLength: Long,
    callbacks: WebViewCallbacks,
  ): DownloadManager.Request? {
    if (url.isNullOrBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
      return null
    }
    val tabIsPrivate = isPrivateTabs[tabId] == true || privateSessionCoordinator.hasPrivateTab(tabId)
    val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
    val cookies =
      if (tabIsPrivate) {
        // Private downloads read cookies strictly from the isolated session profile CookieManager
        // and never fall back to CookieManager.getInstance().
        getPrivateCookieManagerForTab(tabId)?.getCookie(url)
      } else {
        normalCookieProvider(url)
      }

    val request =
      DownloadManager.Request(Uri.parse(url)).apply {
        setMimeType(mimeType)
        if (!userAgent.isNullOrBlank()) {
          addRequestHeader("User-Agent", userAgent)
        }
        if (!cookies.isNullOrBlank()) {
          addRequestHeader("Cookie", cookies)
        }
        setTitle(fileName)
        if (tabIsPrivate) {
          setDescription("Private download")
          @Suppress("DEPRECATION")
          setVisibleInDownloadsUi(false)
        } else {
          setDescription("Downloading with Obsidian")
        }
        setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
      }

    val downloadId =
      try {
        downloadEnqueuer(context, request)
      } catch (_: Throwable) {
        return null
      }
    val safeMime = mimeType ?: "application/octet-stream"
    if (tabIsPrivate) {
      privateSessionCoordinator.recordTransientDownload(
        PrivateDownloadRecord(
          systemDownloadId = downloadId,
          mimeType = safeMime,
          contentLength = contentLength,
        )
      )
    }
    callbacks.onDownloadRequested(
      tabId = tabId,
      isPrivate = tabIsPrivate,
      systemDownloadId = downloadId,
      fileName = fileName,
      url = url,
      mimeType = safeMime,
      contentLength = contentLength,
    )
    return request
  }

  @VisibleForTesting
  fun handleSafeBrowsingHitForTest(
    tabId: String,
    url: String,
    threatType: Int,
    handle: SafeBrowsingResponseHandle,
    callbacks: WebViewCallbacks,
  ) {
    handleSafeBrowsingHitInternal(tabId, url, threatType, handle, callbacks)
  }

  @VisibleForTesting
  fun handleMainFrameErrorForTest(
    tabId: String,
    failingUrl: String?,
    errorCode: Int,
    description: String,
    callbacks: WebViewCallbacks,
  ) {
    handleMainFrameErrorInternal(
      tabId = tabId,
      view = webViews[tabId],
      failingUrl = failingUrl,
      errorCode = errorCode,
      description = description,
      callbacks = callbacks,
    )
  }

  private fun handleSafeBrowsingHitInternal(
    tabId: String,
    url: String,
    threatType: Int,
    handle: SafeBrowsingResponseHandle,
    callbacks: WebViewCallbacks,
  ) {
    cancelPendingSafeBrowsingForTab(tabId)
    val requestId = safeBrowsingRequestSeq.incrementAndGet()
    val pending = PendingSafeBrowsingRequest(requestId = requestId, url = url, handle = handle)
    pendingSafeBrowsingHandles[tabId] = pending
    val info =
      SafeBrowsingWarningInfo(
        tabId = tabId,
        url = url,
        host = SslErrorInfo.extractHost(url),
        threatType = threatType,
        threatLabel = SafeBrowsingWarningInfo.threatLabelFor(threatType),
        requestId = requestId,
        canProceedWithOverride = securityBridge.isSafeBrowsingProceedSupported,
      )
    callbacks.onSafeBrowsingWarning(info)
  }

  private fun handleMainFrameErrorInternal(
    tabId: String,
    view: WebView?,
    failingUrl: String?,
    errorCode: Int,
    description: String,
    callbacks: WebViewCallbacks,
  ) {
    if (view != null && bypassCacheOnNextLoadTabs.remove(tabId)) {
      view.settings.cacheMode = WebSettings.LOAD_DEFAULT
    }
    val mode = tabHttpsModes[tabId] ?: HttpsUpgradeMode.STANDARD
    when (
      val decision =
        httpsUpgradeManager.onReceivedMainFrameError(
          tabId = tabId,
          failingUrl = failingUrl,
          errorCode = errorCode,
          mode = mode,
        )
    ) {
      NavigationErrorDecision.ReportNormalError -> {
        callbacks.onPageError(tabId, description)
      }
      is NavigationErrorDecision.FallbackToHttp -> {
        topLevelPageUrls[tabId] = decision.httpUrl
        if (view != null) {
          applyThirdPartyCookiePolicy(tabId, view, decision.httpUrl)
        }
        callbacks.onUrlUpgraded(tabId, decision.httpUrl)
        syncPrivacyScriptForUrl(tabId, view, decision.httpUrl)
        syncFingerprintScriptForTab(tabId, view, decision.httpUrl)
        cosmeticController.onNavigationRequested(tabId, view, decision.httpUrl)
        view?.loadUrl(decision.httpUrl)
      }
      is NavigationErrorDecision.ShowHttpsOnlyWarning -> {
        callbacks.onHttpsOnlyWarning(decision.warning)
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  fun applySettings(
    tabId: String,
    webView: WebView,
    settings: BrowserSettings,
    desktopMode: Boolean,
  ) {
    tabHttpsModes[tabId] = settings.httpsUpgradeMode
    if (currentWebRtcPolicy != settings.webRtcPolicy) {
      setWebRtcPolicy(settings.webRtcPolicy)
    }
    if (settings.safeBrowsingEnabled) {
      ensureSafeBrowsingInitialized(webView.context)
    }
    applyThirdPartyCookiePolicy(tabId, webView)
    val desired =
      AppliedWebConfig(
        javaScriptEnabled = settings.javaScriptEnabled,
        darkWebContent = settings.darkWebContent,
        blockPopups = settings.blockPopups,
        desktopMode = desktopMode,
        safeBrowsingEnabled = settings.safeBrowsingEnabled,
        webRtcPolicy = settings.webRtcPolicy,
        webSocketProtectionEnabled = settings.webSocketProtectionEnabled,
      )
    val desktopChanged = appliedConfigs[tabId]?.desktopMode != desktopMode
    val darkChanged = appliedConfigs[tabId]?.darkWebContent != settings.darkWebContent
    val nextFingerprintSettings = settings.toFingerprintProtectionSettings()
    if (currentFingerprintSettings != nextFingerprintSettings) {
      setFingerprintSettings(nextFingerprintSettings)
    }
    if (appliedConfigs[tabId] == desired) return
    appliedConfigs[tabId] = desired
    if (darkChanged) {
      webView.setBackgroundColor(
        if (settings.darkWebContent) 0xFF191B28.toInt() else android.graphics.Color.WHITE
      )
      webView.invalidate()
    }
    if (desktopChanged) {
      syncFingerprintScriptForTab(
        tabId = tabId,
        webView = webView,
        url = topLevelPageUrls[tabId] ?: webView.url,
        desktopModeOverride = desktopMode,
        pushLiveConfig = true,
      )
    }

    val webSettings = webView.settings
    webSettings.javaScriptEnabled = settings.javaScriptEnabled
    webSettings.domStorageEnabled = true
    @Suppress("DEPRECATION")
    webSettings.databaseEnabled = true
    webSettings.useWideViewPort = true
    webSettings.loadWithOverviewMode = true
    webSettings.builtInZoomControls = true
    webSettings.displayZoomControls = false
    webSettings.setSupportZoom(true)
    webSettings.setSupportMultipleWindows(true)
    webSettings.javaScriptCanOpenWindowsAutomatically = !settings.blockPopups
    webSettings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      webSettings.offscreenPreRaster = true
    }
    securityBridge.applySafeBrowsingEnabled(webSettings, settings.safeBrowsingEnabled)
    privacyBridge.disableAttributionReporting(webSettings)
    privacyBridge.disablePaymentRequestAndInstruments(webSettings)

    applyDesktopUserAgentAndHints(webView, webSettings, desktopMode)
    syncDesktopViewportScript(tabId, webView, desktopMode, injectLive = false)
    val initialZoom = tabZoomPercents[tabId] ?: getPageZoomForHost(topLevelPageUrls[tabId])
    syncPageZoomForWebView(tabId, webView, initialZoom, settings.javaScriptEnabled, injectLive = false)

    try {
      if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(webSettings, settings.darkWebContent)
      }
      if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
        @Suppress("DEPRECATION")
        WebSettingsCompat.setForceDark(
          webSettings,
          if (settings.darkWebContent) WebSettingsCompat.FORCE_DARK_ON
          else WebSettingsCompat.FORCE_DARK_OFF,
        )
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
          @Suppress("DEPRECATION")
          WebSettingsCompat.setForceDarkStrategy(
            webSettings,
            WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING,
          )
        }
      }
    } catch (_: UnsupportedOperationException) {
      // Safe fallback when WebView APK boundary provider is absent (e.g. Robolectric)
    }
  }

  fun evaluateAndLoadUrl(tabId: String, url: String): LoadUrlOutcome {
    if (dataClearingInProgress.get()) {
      return LoadUrlOutcome.Blocked(url, "data-clearing-in-progress")
    }
    redirectTracker.recordMethod(tabId, "GET")
    val preApprovedPopup = popupApprovedTabUrls.remove(tabId, url)
    val navDecision =
      if (preApprovedPopup) {
        MainFrameNavigationDecision.Allow(effectiveUrl = url)
      } else {
        NavigationFilter.evaluateNavigation(
          adBlockRuntime = adBlockRuntime,
          targetUrl = url,
          sourceUrl = null,
          method = "GET",
          headers = null,
          isPopup = false,
        )
      }
    val webView = webViews[tabId]
    val hasCommittedPage =
      webView != null &&
        (!webView.url.isNullOrBlank() || (webView.copyBackForwardList()?.size ?: 0) > 0)
    if (hasCommittedPage) {
      userInteractedWithPageTabs[tabId] = true
    }
    val callbacks = callbacksByTab[tabId]

    val candidateHttpUrl =
      when (navDecision) {
        is MainFrameNavigationDecision.Allow -> navDecision.effectiveUrl
        is MainFrameNavigationDecision.Block -> {
          callbacks?.onNavigationBlocked(
            tabId = tabId,
            blockedUrl = navDecision.blockedUrl,
            sourceUrl = navDecision.sourceUrl,
            matchedFilter = navDecision.matchedFilter,
          )
          return LoadUrlOutcome.Blocked(navDecision.blockedUrl, navDecision.matchedFilter)
        }
        is MainFrameNavigationDecision.BlockUnsafeScheme -> {
          callbacks?.onNavigationBlocked(
            tabId = tabId,
            blockedUrl = navDecision.rawUrl,
            sourceUrl = "",
            matchedFilter = "unsafe-scheme:${navDecision.scheme}",
          )
          return LoadUrlOutcome.BlockedUnsafeScheme(navDecision.rawUrl, navDecision.scheme)
        }
        is MainFrameNavigationDecision.InternalWebScheme -> {
          topLevelPageUrls.remove(tabId)
          cosmeticController.clearTabContext(tabId)
          removePrivacyScriptHandler(tabId)
          removeFingerprintScriptHandler(tabId)
          if (webView != null && webView.url != navDecision.rawUrl) {
            webView.loadUrl(navDecision.rawUrl)
          }
          return LoadUrlOutcome.Allowed(navDecision.rawUrl)
        }
        is MainFrameNavigationDecision.ExternalScheme -> {
          val ctx = webView?.context ?: return LoadUrlOutcome.ExternalHandled(navDecision.rawUrl)
          when (
            val ext =
              NavigationFilter.handleExternalScheme(
                context = ctx,
                rawUrl = navDecision.rawUrl,
                scheme = navDecision.scheme,
                adBlockRuntime = adBlockRuntime,
                sourceUrl = topLevelPageUrls[tabId],
                isPopup = false,
                activityLauncher = externalActivityLauncher,
              )
          ) {
            ExternalSchemeLaunchResult.LaunchedExternalApp,
            ExternalSchemeLaunchResult.HandledNoAppAvailable ->
              return LoadUrlOutcome.ExternalHandled(navDecision.rawUrl)
            is ExternalSchemeLaunchResult.BlockedFallbackHttpUrl -> {
              callbacks?.onNavigationBlocked(
                tabId = tabId,
                blockedUrl = ext.blocked.blockedUrl,
                sourceUrl = ext.blocked.sourceUrl,
                matchedFilter = ext.blocked.matchedFilter,
              )
              return LoadUrlOutcome.Blocked(ext.blocked.blockedUrl, ext.blocked.matchedFilter)
            }
            is ExternalSchemeLaunchResult.LoadFallbackHttpUrl -> ext.url
          }
        }
      }

    val mode = tabHttpsModes[tabId] ?: HttpsUpgradeMode.STANDARD
    val upgradedUrl =
      when (val decision = httpsUpgradeManager.evaluateAppNavigation(tabId, candidateHttpUrl, mode)) {
        is AppNavigationDecision.Allow -> decision.url
        is AppNavigationDecision.UpgradeToHttps -> {
          callbacks?.onUrlUpgraded(tabId, decision.upgradedUrl)
          decision.upgradedUrl
        }
      }

    val postUpgradeCheck =
      if (!preApprovedPopup && upgradedUrl != candidateHttpUrl) {
        NavigationFilter.evaluateNavigation(
          adBlockRuntime = adBlockRuntime,
          targetUrl = upgradedUrl,
          sourceUrl = null,
          method = "GET",
          headers = null,
          isPopup = false,
        )
      } else {
        null
      }

    val finalUrl =
      when (postUpgradeCheck) {
        is MainFrameNavigationDecision.Block -> {
          callbacks?.onNavigationBlocked(
            tabId = tabId,
            blockedUrl = postUpgradeCheck.blockedUrl,
            sourceUrl = postUpgradeCheck.sourceUrl,
            matchedFilter = postUpgradeCheck.matchedFilter,
          )
          return LoadUrlOutcome.Blocked(postUpgradeCheck.blockedUrl, postUpgradeCheck.matchedFilter)
        }
        is MainFrameNavigationDecision.Allow -> postUpgradeCheck.effectiveUrl
        else -> upgradedUrl
      }

    if ((navDecision as? MainFrameNavigationDecision.Allow)?.rewrittenFromUrl != null ||
      (postUpgradeCheck as? MainFrameNavigationDecision.Allow)?.rewrittenFromUrl != null
    ) {
      redirectTracker.recordRewriteTarget(tabId, finalUrl)
    } else {
      redirectTracker.clearRewriteHistory(tabId)
    }

    if (WebViewRequestInterceptor.isHttpScheme(finalUrl)) {
      topLevelPageUrls[tabId] = finalUrl
    } else {
      topLevelPageUrls.remove(tabId)
    }
    if (webView != null) {
      applyThirdPartyCookiePolicy(tabId, webView, finalUrl)
    }
    syncPrivacyScriptForUrl(tabId, webView, finalUrl)
    syncFingerprintScriptForTab(tabId, webView, finalUrl)
    cosmeticController.onNavigationRequested(tabId, webView, finalUrl)
    if (webView != null && webView.url != finalUrl) {
      webView.loadUrl(finalUrl)
    }
    return LoadUrlOutcome.Allowed(finalUrl)
  }

  fun loadUrl(tabId: String, url: String): String {
    return when (val outcome = evaluateAndLoadUrl(tabId, url)) {
      is LoadUrlOutcome.Allowed -> outcome.effectiveUrl
      is LoadUrlOutcome.Blocked -> outcome.blockedUrl
      is LoadUrlOutcome.ExternalHandled -> outcome.rawUrl
      is LoadUrlOutcome.BlockedUnsafeScheme -> outcome.rawUrl
    }
  }

  private fun handleExternalNavigationOverride(
    context: Context,
    view: WebView,
    tabId: String,
    rawUrl: String,
    scheme: String,
    sourceUrl: String?,
    method: String,
    callbacks: WebViewCallbacks,
  ): Boolean {
    when (
      val external =
        NavigationFilter.handleExternalScheme(
          context = context,
          rawUrl = rawUrl,
          scheme = scheme,
          adBlockRuntime = adBlockRuntime,
          sourceUrl = sourceUrl,
          isPopup = false,
          activityLauncher = externalActivityLauncher,
        )
    ) {
      ExternalSchemeLaunchResult.LaunchedExternalApp,
      ExternalSchemeLaunchResult.HandledNoAppAvailable -> return true
      is ExternalSchemeLaunchResult.BlockedFallbackHttpUrl -> {
        callbacks.onNavigationBlocked(
          tabId = tabId,
          blockedUrl = external.blocked.blockedUrl,
          sourceUrl = external.blocked.sourceUrl,
          matchedFilter = external.blocked.matchedFilter,
        )
        return true
      }
      is ExternalSchemeLaunchResult.LoadFallbackHttpUrl -> {
        val mode = tabHttpsModes[tabId] ?: HttpsUpgradeMode.STANDARD
        val upgraded =
          when (
            val appDecision =
              httpsUpgradeManager.evaluateAppNavigation(tabId, external.url, mode, method)
          ) {
            is AppNavigationDecision.Allow -> appDecision.url
            is AppNavigationDecision.UpgradeToHttps -> {
              callbacks.onUrlUpgraded(tabId, appDecision.upgradedUrl)
              appDecision.upgradedUrl
            }
          }
        val postCheck =
          if (upgraded != external.url) {
            NavigationFilter.evaluateNavigation(
              adBlockRuntime = adBlockRuntime,
              targetUrl = upgraded,
              sourceUrl = sourceUrl,
              method = method,
              headers = null,
              isPopup = false,
            )
          } else {
            null
          }
        if (postCheck is MainFrameNavigationDecision.Block) {
          callbacks.onNavigationBlocked(
            tabId = tabId,
            blockedUrl = postCheck.blockedUrl,
            sourceUrl = postCheck.sourceUrl,
            matchedFilter = postCheck.matchedFilter,
          )
          return true
        }
        val finalUrl =
          (postCheck as? MainFrameNavigationDecision.Allow)?.effectiveUrl ?: upgraded
        topLevelPageUrls[tabId] = finalUrl
        applyThirdPartyCookiePolicy(tabId, view, finalUrl)
        syncPrivacyScriptForUrl(tabId, view, finalUrl)
        syncFingerprintScriptForTab(tabId, view, finalUrl)
        cosmeticController.onNavigationRequested(tabId, view, finalUrl)
        view.loadUrl(finalUrl)
        return true
      }
    }
  }

  fun reload(tabId: String) {
    if (dataClearingInProgress.get()) return
    val webView = webViews[tabId] ?: return
    val currentUrl = webView.url ?: topLevelPageUrls[tabId]
    applyThirdPartyCookiePolicy(tabId, webView, currentUrl)
    if (!currentUrl.isNullOrBlank()) {
      syncPrivacyScriptForUrl(tabId, webView, currentUrl)
      syncFingerprintScriptForTab(tabId, webView, currentUrl)
      cosmeticController.onNavigationRequested(tabId, webView, currentUrl)
    }
    webView.reload()
  }

  fun setDesktopMode(
    tabId: String,
    settings: BrowserSettings,
    enabled: Boolean,
    reloadIfLoaded: Boolean = true,
  ) {
    val webView = webViews[tabId] ?: return
    appliedConfigs.remove(tabId)
    applySettings(tabId, webView, settings, desktopMode = enabled)
    syncDesktopViewportScript(tabId, webView, enabled, injectLive = true)
    if (!reloadIfLoaded || dataClearingInProgress.get()) return
    val currentUrl = webView.url ?: topLevelPageUrls[tabId]
    if (!currentUrl.isNullOrBlank() && WebViewRequestInterceptor.isHttpScheme(currentUrl)) {
      applyThirdPartyCookiePolicy(tabId, webView, currentUrl)
      syncPrivacyScriptForUrl(tabId, webView, currentUrl)
      syncFingerprintScriptForTab(
        tabId = tabId,
        webView = webView,
        url = currentUrl,
        desktopModeOverride = enabled,
        pushLiveConfig = true,
      )
      cosmeticController.onNavigationRequested(tabId, webView, currentUrl)
      val targetUrl =
        if (enabled) normalizeUrlForDesktopMode(currentUrl)
        else normalizeUrlForMobileMode(currentUrl)
      bypassCacheOnNextLoadTabs.add(tabId)
      webView.settings.cacheMode = WebSettings.LOAD_NO_CACHE
      if (targetUrl != currentUrl) {
        topLevelPageUrls[tabId] = targetUrl
        webView.loadUrl(targetUrl)
      } else {
        webView.reload()
      }
    }
  }

  fun stopLoading(tabId: String) {
    webViews[tabId]?.stopLoading()
  }

  fun goBack(tabId: String): Boolean {
    val webView = webViews[tabId] ?: return false
    val steps = resolveNavigableBackSteps(tabId, webView)
    if (steps <= 0) return false
    return if (steps == 1) {
      webView.goBack()
      true
    } else if (webView.canGoBackOrForward(-steps)) {
      webView.goBackOrForward(-steps)
      true
    } else {
      false
    }
  }

  private fun syncBackHistoryFloorIfLanding(tabId: String, webView: WebView) {
    if (userInteractedWithPageTabs[tabId] != true) {
      val history = webView.copyBackForwardList()
      val currentIndex = history?.currentIndex ?: -1
      if (currentIndex >= 0) {
        val prevFloor = backHistoryFloorByTab[tabId] ?: 0
        if (currentIndex > prevFloor) {
          backHistoryFloorByTab[tabId] = currentIndex
        }
      }
    }
  }

  private fun resolveNavigableBackSteps(tabId: String, webView: WebView): Int {
    if (!webView.canGoBack()) return 0
    val history = webView.copyBackForwardList()
    if (history == null || history.size == 0) {
      return 0
    }
    val currentIndex = history.currentIndex
    val floor = (backHistoryFloorByTab[tabId] ?: 0).coerceAtLeast(0)
    if (currentIndex <= floor) return 0
    for (idx in (currentIndex - 1) downTo floor) {
      val itemUrl = history.getItemAtIndex(idx)?.url.orEmpty()
      if (itemUrl.isNotBlank() && !itemUrl.equals("about:blank", ignoreCase = true)) {
        return currentIndex - idx
      }
    }
    return 0
  }

  private fun effectiveCanGoBack(tabId: String, webView: WebView): Boolean =
    resolveNavigableBackSteps(tabId, webView) > 0

  fun goForward(tabId: String): Boolean {
    val webView = webViews[tabId] ?: return false
    return if (webView.canGoForward()) {
      webView.goForward()
      true
    } else {
      false
    }
  }

  fun findInPage(tabId: String, query: String) {
    val webView = webViews[tabId] ?: return
    if (query.isBlank()) {
      webView.clearMatches()
    } else {
      webView.findAllAsync(query)
    }
  }

  fun findNext(tabId: String, forward: Boolean) {
    webViews[tabId]?.findNext(forward)
  }

  fun clearFindMatches(tabId: String) {
    webViews[tabId]?.clearMatches()
  }

  fun setPageZoom(tabId: String, percent: Int, jsEnabled: Boolean = true) {
    val clamped = PageZoomScriptBuilder.clampZoom(percent)
    tabZoomPercents[tabId] = clamped
    val url = topLevelPageUrls[tabId] ?: webViews[tabId]?.url
    if (isPrivateTabs[tabId] != true) {
      val host = normalizeZoomHost(url)
      if (host != null) {
        if (clamped == PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT) {
          hostZoomLevels.remove(host)
        } else {
          hostZoomLevels[host] = clamped
        }
      }
    }
    val webView = webViews[tabId] ?: return
    val effectiveJs = appliedConfigs[tabId]?.javaScriptEnabled ?: jsEnabled
    syncPageZoomForWebView(tabId, webView, clamped, effectiveJs, injectLive = true)
  }

  fun getPageZoomForHost(url: String?): Int {
    val host = normalizeZoomHost(url) ?: return PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT
    return hostZoomLevels[host] ?: PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT
  }

  fun clearHostZoomLevels() {
    hostZoomLevels.clear()
  }

  fun captureTabThumbnail(tabId: String): Bitmap? {
    val webView = webViews[tabId] ?: return null
    val viewWidth = webView.width
    val viewHeight = webView.height
    if (viewWidth <= 0 || viewHeight <= 0) return null
    val targetWidth = 360
    val scale = targetWidth.toFloat() / viewWidth.toFloat()
    val targetHeight = (viewHeight * scale).toInt().coerceIn(200, 640)
    return try {
      val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bitmap)
      canvas.scale(scale, scale)
      canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
      webView.draw(canvas)
      bitmap
    } catch (_: Throwable) {
      null
    }
  }

  fun destroyTab(tabId: String) {
    popupStagingCoordinator.clearTab(tabId)
    cosmeticController.clearTabContext(tabId)
    removePrivacyScriptHandler(tabId)
    removeFingerprintScriptHandler(tabId)
    removeDesktopViewportScriptHandler(tabId)
    removePageZoomScriptHandler(tabId)
    tabZoomPercents.remove(tabId)
    bypassCacheOnNextLoadTabs.remove(tabId)
    httpsUpgradeManager.clearTab(tabId)
    sslExceptionStore.clearTab(tabId)
    cancelPendingSafeBrowsingForTab(tabId)
    appliedConfigs.remove(tabId)
    topLevelPageUrls.remove(tabId)
    lastSafeCommittedUrls.remove(tabId)
    redirectTracker.clearTab(tabId)
    recentBlockedPageStartedUrls.remove(tabId)
    popupApprovedTabUrls.remove(tabId)
    tabHttpsModes.remove(tabId)
    callbacksByTab.remove(tabId)
    backHistoryFloorByTab.remove(tabId)
    userInteractedWithPageTabs.remove(tabId)
    privateCookieManagers.remove(tabId)
    val wasPrivate = isPrivateTabs.remove(tabId) == true || privateSessionCoordinator.hasPrivateTab(tabId)
    webViews.remove(tabId)?.let { webView ->
      destroyWebViewSafely(
        webView = webView,
        clearHistory = wasPrivate,
        clearCacheAndForm = wasPrivate,
      )
    }
    if (wasPrivate) {
      fingerprintSeedProvider.clearPrivateTab(tabId)
      val closeOutcome = privateSessionCoordinator.closePrivateTab(tabId)
      closeOutcome.sessionEndedProfileToDelete?.let { profileToDelete ->
        privacyBridge.clearAndDeletePrivateProfile(profileToDelete)
      }
    }
  }

  fun prepareDataClearing(request: WebDataClearRequest) {
    if (request.closeTabs) {
      popupStagingCoordinator.clearAll()
      cosmeticController.clearAll()
      removeAllPrivacyScriptHandlers()
      removeAllFingerprintScriptHandlers()
      removeAllDesktopViewportScriptHandlers()
      removeAllPageZoomScriptHandlers()
      tabZoomPercents.clear()
      if (request.clearSiteStorage || request.clearCookiesAndSiteAuth) {
        hostZoomLevels.clear()
      }
      bypassCacheOnNextLoadTabs.clear()
      httpsUpgradeManager.clearAll()
      sslExceptionStore.clearAll()
      cancelAllPendingSafeBrowsing()
      appliedConfigs.clear()
      topLevelPageUrls.clear()
      lastSafeCommittedUrls.clear()
      redirectTracker.clearAll()
      recentBlockedPageStartedUrls.clear()
      popupApprovedTabUrls.clear()
      tabHttpsModes.clear()
      callbacksByTab.clear()
      backHistoryFloorByTab.clear()
      userInteractedWithPageTabs.clear()
      privateCookieManagers.clear()
      val privateTabSnapshot = isPrivateTabs.filterValues { it }.keys.toSet()
      isPrivateTabs.clear()
      webViews.entries.toList().forEach { (tabId, webView) ->
        val wasPrivate = tabId in privateTabSnapshot || privateSessionCoordinator.hasPrivateTab(tabId)
        destroyWebViewSafely(
          webView = webView,
          clearHistory = request.clearBrowsingHistory || wasPrivate || request.clearPrivateSession,
          clearCacheAndForm = request.clearCache || request.clearSiteStorage || wasPrivate || request.clearPrivateSession,
        )
      }
      webViews.clear()
      if (request.clearCookiesAndSiteAuth || request.clearSiteStorage) {
        fingerprintSeedProvider.rotateNormalSaltAndClearPrivate()
      } else {
        fingerprintSeedProvider.clearAllPrivateTabs()
      }
      val sessionProfileToDelete = privateSessionCoordinator.endSessionAll()
      if (sessionProfileToDelete != null) {
        privacyBridge.clearAndDeletePrivateProfile(sessionProfileToDelete)
      }
      cleanupOrphanedPrivateProfiles()
      return
    }

    if (request.clearPrivateSession) {
      clearPrivateSessionWebData()
    }
    if (request.clearCookiesAndSiteAuth || request.clearSiteStorage) {
      fingerprintSeedProvider.rotateNormalSaltAndClearPrivate()
      hostZoomLevels.clear()
    }
    if (request.clearCookiesAndSiteAuth) {
      sslExceptionStore.clearAll()
    }
    if (request.clearBrowsingHistory) {
      redirectTracker.clearAll()
      lastSafeCommittedUrls.clear()
      recentBlockedPageStartedUrls.clear()
    }
    webViews.values.toList().forEach { webView ->
      if (request.clearCache) {
        webView.clearCache(true)
      }
      if (request.clearBrowsingHistory) {
        webView.clearHistory()
      }
      if (request.clearSiteStorage) {
        webView.clearFormData()
      }
    }
  }

  fun clearPrivateSessionWebData() {
    val privateTabIds =
      (isPrivateTabs.filterValues { it }.keys +
          webViews.keys.filter { privateSessionCoordinator.hasPrivateTab(it) })
        .toSet()
    privateTabIds.forEach { tabId -> destroyTab(tabId) }
    fingerprintSeedProvider.clearAllPrivateTabs()
    val sessionProfileToDelete = privateSessionCoordinator.endSessionAll()
    if (sessionProfileToDelete != null) {
      privacyBridge.clearAndDeletePrivateProfile(sessionProfileToDelete)
    }
    cleanupOrphanedPrivateProfiles()
  }

  fun clearActiveWebViewCache() {
    webViews.values.toList().forEach { it.clearCache(true) }
  }

  fun clearActiveWebViewHistory() {
    redirectTracker.clearAll()
    lastSafeCommittedUrls.clear()
    recentBlockedPageStartedUrls.clear()
    webViews.values.toList().forEach { it.clearHistory() }
  }

  fun clearActiveWebViewFormData() {
    webViews.values.toList().forEach { it.clearFormData() }
  }

  fun rotateNormalFingerprintSalt() {
    fingerprintSeedProvider.rotateNormalSaltAndClearPrivate()
  }

  fun burnAllWebData(context: Context) {
    CookieManager.getInstance().removeAllCookies(null)
    CookieManager.getInstance().flush()
    WebStorage.getInstance().deleteAllData()
    WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
    try {
      GeolocationPermissions.getInstance().clearAll()
    } catch (_: UnsupportedOperationException) {
      // Robolectric sandboxes without an active Chromium WebView provider throw here.
    }
    prepareDataClearing(
      WebDataClearRequest(
        closeTabs = true,
        clearCookiesAndSiteAuth = true,
        clearSiteStorage = true,
        clearCache = true,
        clearBrowsingHistory = true,
        clearPrivateSession = true,
      )
    )
  }

  fun destroyAll() {
    popupStagingCoordinator.clearAll()
    cosmeticController.clearAll()
    removeAllPrivacyScriptHandlers()
    removeAllFingerprintScriptHandlers()
    removeAllDesktopViewportScriptHandlers()
    removeAllPageZoomScriptHandlers()
    tabZoomPercents.clear()
    bypassCacheOnNextLoadTabs.clear()
    fingerprintSeedProvider.clearAllPrivateTabs()
    httpsUpgradeManager.clearAll()
    sslExceptionStore.clearAll()
    cancelAllPendingSafeBrowsing()
    appliedConfigs.clear()
    topLevelPageUrls.clear()
    lastSafeCommittedUrls.clear()
    redirectTracker.clearAll()
    recentBlockedPageStartedUrls.clear()
    popupApprovedTabUrls.clear()
    tabHttpsModes.clear()
    callbacksByTab.clear()
    backHistoryFloorByTab.clear()
    userInteractedWithPageTabs.clear()
    privateCookieManagers.clear()
    val privateTabSnapshot = isPrivateTabs.filterValues { it }.keys.toSet()
    isPrivateTabs.clear()
    webViews.entries.toList().forEach { (tabId, webView) ->
      val wasPrivate = tabId in privateTabSnapshot || privateSessionCoordinator.hasPrivateTab(tabId)
      destroyWebViewSafely(
        webView = webView,
        clearHistory = wasPrivate,
        clearCacheAndForm = wasPrivate,
      )
    }
    webViews.clear()
    val sessionProfileToDelete = privateSessionCoordinator.endSessionAll()
    if (sessionProfileToDelete != null) {
      privacyBridge.clearAndDeletePrivateProfile(sessionProfileToDelete)
    }
    cleanupOrphanedPrivateProfiles()
  }

  fun onAppForegroundChanged(inForeground: Boolean) {
    appInForeground = inForeground
    val applyLifecycle = {
      webViews.values.toList().forEach { webView ->
        applyRendererPriority(webView)
        try {
          if (inForeground) webView.onResume() else webView.onPause()
        } catch (_: Throwable) {
        }
      }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      applyLifecycle()
    } else {
      Handler(Looper.getMainLooper()).post { applyLifecycle() }
    }
  }

  private fun applyRendererPriority(webView: WebView) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      try {
        if (appInForeground) {
          webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        } else {
          webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
        }
      } catch (_: Throwable) {
        // Safe fallback on Robolectric / unsupported WebView shadows.
      }
    }
  }

  private fun destroyWebViewSafely(
    webView: WebView,
    clearHistory: Boolean,
    clearCacheAndForm: Boolean,
  ) {
    try {
      webView.onPause()
      (webView.parent as? ViewGroup)?.removeView(webView)
      webView.stopLoading()
      if (clearHistory) {
        webView.clearHistory()
      }
      if (clearCacheAndForm) {
        webView.clearCache(true)
        webView.clearFormData()
      }
      webView.destroy()
    } catch (_: Throwable) {
    }
  }

  private fun scheduleMainThreadPrivacySync(tabId: String, webView: WebView?, url: String?) {
    if (Looper.myLooper() == Looper.getMainLooper()) {
      val resolvedView = webViews[tabId] ?: return
      if (webView != null && resolvedView !== webView) return
      syncPrivacyScriptForUrl(tabId, resolvedView, url, injectFallbackIfNeeded = false)
      syncFingerprintScriptForTab(tabId, resolvedView, url, injectFallbackIfNeeded = false)
    } else {
      Handler(Looper.getMainLooper()).post {
        val resolvedView = webViews[tabId] ?: return@post
        if (webView != null && resolvedView !== webView) return@post
        syncPrivacyScriptForUrl(tabId, resolvedView, url, injectFallbackIfNeeded = false)
        syncFingerprintScriptForTab(tabId, resolvedView, url, injectFallbackIfNeeded = false)
      }
    }
  }

  private fun syncPrivacyScriptForUrl(
    tabId: String,
    webView: WebView?,
    url: String?,
    injectFallbackIfNeeded: Boolean = false,
  ) {
    val policy = currentWebRtcPolicy
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null || policy == WebRtcPolicy.ALLOW) {
      removePrivacyScriptHandler(tabId)
      if (policy == WebRtcPolicy.ALLOW && webView != null && originRule != null) {
        safeEvaluateJavascript(
          webView,
          WebRtcPrivacyScriptBuilder.buildSetModeScript(WebRtcPolicy.ALLOW, originRule),
        )
      }
      return
    }
    val desiredTag = "$originRule|${policy.jsMode}"
    val existing = privacyScriptHandlers[tabId]
    if (documentStartBridge.isDocumentStartSupported && webView != null) {
      if (existing != null && existing.first == desiredTag) {
        return
      }
      removePrivacyScriptHandler(tabId)
      val script =
        WebRtcPrivacyScriptBuilder.buildDocumentStartScript(
          policy = policy,
          expectedOrigin = originRule,
          blockMixedWebSocket = adBlockRuntime?.webSocketProtectionEnabled ?: true,
        )
      val handler = documentStartBridge.addDocumentStartScript(webView, script, setOf(originRule))
      if (handler != null) {
        privacyScriptHandlers[tabId] = desiredTag to handler
      }
    } else if (injectFallbackIfNeeded && webView != null) {
      removePrivacyScriptHandler(tabId)
      val script =
        WebRtcPrivacyScriptBuilder.buildDocumentStartScript(
          policy = policy,
          expectedOrigin = originRule,
          blockMixedWebSocket = adBlockRuntime?.webSocketProtectionEnabled ?: true,
        )
      safeEvaluateJavascript(webView, script)
    }
  }

  private fun removePrivacyScriptHandler(tabId: String) {
    val removed = privacyScriptHandlers.remove(tabId)?.second ?: return
    try {
      removed.remove()
    } catch (_: Throwable) {
      // Safe fallback if handler was already removed or WebView destroyed.
    }
  }

  private fun removeAllPrivacyScriptHandlers() {
    val keys = privacyScriptHandlers.keys.toList()
    keys.forEach(::removePrivacyScriptHandler)
  }

  private fun syncFingerprintScriptForTab(
    tabId: String,
    webView: WebView?,
    url: String?,
    injectFallbackIfNeeded: Boolean = false,
    desktopModeOverride: Boolean? = null,
    pushLiveConfig: Boolean = false,
  ) {
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null) {
      removeFingerprintScriptHandler(tabId)
      return
    }
    val resolvedPolicy =
      FingerprintPolicyResolver.resolveForUrl(
        urlOrHost = url,
        settings = currentFingerprintSettings,
        siteOverrides = siteFingerprintOverrides,
      )
    val config = resolvedPolicy.effectiveConfig
    val isPrivate = isPrivateTabs[tabId] == true
    val desktopMode = desktopModeOverride ?: appliedConfigs[tabId]?.desktopMode ?: false
    val seedHex = fingerprintSeedProvider.deriveSeedHex(tabId, isPrivate, originRule)

    if (!config.isAnyEnabled) {
      removeFingerprintScriptHandler(tabId)
      if (webView != null) {
        safeEvaluateJavascript(
          webView,
          FingerprintProtectionScriptBuilder.buildSetConfigScript(
            expectedOrigin = originRule,
            seedHex = seedHex,
            config = config,
            isDesktopMode = desktopMode,
          ),
        )
      }
      return
    }

    val desiredTag = "$originRule|$seedHex|${config.cacheTag()}|$desktopMode"
    val existing = fingerprintScriptHandlers[tabId]
    if (documentStartBridge.isDocumentStartSupported && webView != null) {
      if (existing != null && existing.first == desiredTag) {
        return
      }
      removeFingerprintScriptHandler(tabId)
      val script =
        FingerprintProtectionScriptBuilder.buildDocumentStartScript(
          expectedOrigin = originRule,
          seedHex = seedHex,
          config = config,
          isDesktopMode = desktopMode,
        )
      val handler = documentStartBridge.addDocumentStartScript(webView, script, setOf(originRule))
      if (handler != null) {
        fingerprintScriptHandlers[tabId] = desiredTag to handler
      }
      if (pushLiveConfig) {
        safeEvaluateJavascript(
          webView,
          FingerprintProtectionScriptBuilder.buildSetConfigScript(
            expectedOrigin = originRule,
            seedHex = seedHex,
            config = config,
            isDesktopMode = desktopMode,
          ),
        )
      }
    } else if (injectFallbackIfNeeded && webView != null) {
      removeFingerprintScriptHandler(tabId)
      val script =
        FingerprintProtectionScriptBuilder.buildDocumentStartScript(
          expectedOrigin = originRule,
          seedHex = seedHex,
          config = config,
          isDesktopMode = desktopMode,
        )
      safeEvaluateJavascript(webView, script)
    }
  }

  private fun removeFingerprintScriptHandler(tabId: String) {
    val removed = fingerprintScriptHandlers.remove(tabId)?.second ?: return
    try {
      removed.remove()
    } catch (_: Throwable) {
      // Safe fallback if handler was already removed or WebView destroyed.
    }
  }

  private fun removeAllFingerprintScriptHandlers() {
    val keys = fingerprintScriptHandlers.keys.toList()
    keys.forEach(::removeFingerprintScriptHandler)
  }

  private fun syncDesktopViewportScript(
    tabId: String,
    webView: WebView,
    desktopMode: Boolean,
    injectLive: Boolean,
  ) {
    if (desktopMode) {
      if (documentStartBridge.isDocumentStartSupported && !desktopViewportScriptHandlers.containsKey(tabId)) {
        val handler =
          documentStartBridge.addDocumentStartScript(
            webView,
            DesktopViewportScriptBuilder.buildEnableScript(),
            setOf("*"),
          )
        if (handler != null) {
          desktopViewportScriptHandlers[tabId] = handler
        }
      }
      if (injectLive) {
        safeEvaluateJavascript(webView, DesktopViewportScriptBuilder.buildEnableScript())
      }
    } else {
      removeDesktopViewportScriptHandler(tabId)
      if (injectLive) {
        safeEvaluateJavascript(webView, DesktopViewportScriptBuilder.buildDisableScript())
      }
    }
  }

  private fun removeDesktopViewportScriptHandler(tabId: String) {
    val removed = desktopViewportScriptHandlers.remove(tabId) ?: return
    try {
      removed.remove()
    } catch (_: Throwable) {
      // Safe fallback if handler was already removed or WebView destroyed.
    }
  }

  private fun removeAllDesktopViewportScriptHandlers() {
    val keys = desktopViewportScriptHandlers.keys.toList()
    keys.forEach(::removeDesktopViewportScriptHandler)
  }

  private fun normalizeZoomHost(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val host = UrlUtils.extractDisplayHost(url).trim().lowercase()
    return host.takeIf { it.isNotEmpty() && !it.equals("about:blank", ignoreCase = true) }
  }

  private fun applyStoredZoomForUrl(tabId: String, webView: WebView, url: String) {
    val jsEnabled = appliedConfigs[tabId]?.javaScriptEnabled ?: webView.settings.javaScriptEnabled
    val resolvedZoom = if (isPrivateTabs[tabId] == true) {
      tabZoomPercents[tabId] ?: PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT
    } else {
      getPageZoomForHost(url).also { tabZoomPercents[tabId] = it }
    }
    syncPageZoomForWebView(tabId, webView, resolvedZoom, jsEnabled, injectLive = true)
  }

  private fun syncPageZoomForWebView(
    tabId: String,
    webView: WebView,
    percent: Int,
    jsEnabled: Boolean,
    injectLive: Boolean,
  ) {
    val clamped = PageZoomScriptBuilder.clampZoom(percent)
    if (!jsEnabled) {
      removePageZoomScriptHandler(tabId)
      try {
        webView.settings.textZoom = clamped
      } catch (_: Throwable) {}
      return
    }
    // Keep textZoom neutral when Blink CSS zoom is active so elements aren't double-scaled.
    try {
      if (webView.settings.textZoom != PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT) {
        webView.settings.textZoom = PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT
      }
    } catch (_: Throwable) {}

    val existing = pageZoomScriptHandlers[tabId]
    if (clamped == PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT) {
      if (existing != null) {
        removePageZoomScriptHandler(tabId)
      }
      if (injectLive) {
        safeEvaluateJavascript(webView, PageZoomScriptBuilder.buildApplyZoomScript(clamped))
      }
      return
    }

    val script = PageZoomScriptBuilder.buildApplyZoomScript(clamped)
    if (documentStartBridge.isDocumentStartSupported && existing?.first != clamped) {
      removePageZoomScriptHandler(tabId)
      val handler = documentStartBridge.addDocumentStartScript(webView, script, setOf("*"))
      if (handler != null) {
        pageZoomScriptHandlers[tabId] = clamped to handler
      }
    }
    if (injectLive) {
      safeEvaluateJavascript(webView, script)
    }
  }

  private fun removePageZoomScriptHandler(tabId: String) {
    val removed = pageZoomScriptHandlers.remove(tabId)?.second ?: return
    try {
      removed.remove()
    } catch (_: Throwable) {
      // Safe fallback if handler was already removed or WebView destroyed.
    }
  }

  private fun removeAllPageZoomScriptHandlers() {
    val keys = pageZoomScriptHandlers.keys.toList()
    keys.forEach(::removePageZoomScriptHandler)
  }

  private fun safeEvaluateJavascript(webView: WebView, script: String) {
    try {
      documentStartBridge.evaluateScript(webView, script)
    } catch (_: Throwable) {
      // Safe fallback on Robolectric / headless WebViews without JS evaluation backend.
    }
  }

  private fun cancelPendingSafeBrowsingForTab(tabId: String) {
    pendingSafeBrowsingHandles.remove(tabId)?.handle?.backToSafety(true)
  }

  private fun cancelAllPendingSafeBrowsing() {
    val keys = pendingSafeBrowsingHandles.keys.toList()
    keys.forEach { key -> pendingSafeBrowsingHandles.remove(key)?.handle?.backToSafety(true) }
  }
}
