package com.example.engine

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.webkit.WebViewClientCompat
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.ExternalSchemeLaunchResult
import com.example.engine.adblock.MainFrameNavigationDecision
import com.example.engine.adblock.NavigationFilter
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates locked-down, bounded transient staging [WebView] instances created from
 * [android.webkit.WebChromeClient.onCreateWindow] so `window.open` / `target="_blank"` targets and
 * `about:blank` popunder redirects are inspected before opening a browser tab or external app.
 */
internal class PopupStagingCoordinator(
  private val adBlockRuntime: AdBlockRuntime?,
  private val thirdPartyCookieDisabler: (WebView) -> Unit,
  private val mainHandler: Handler = Handler(Looper.getMainLooper()),
  private val externalActivityLauncher: () -> (Context, Intent) -> Unit,
  private val isTabPrivate: (String) -> Boolean = { false },
  private val attachPrivateProfileForTab: (WebView, String) -> Boolean = { _, _ -> false },
) {
  private data class PendingPopupEntry(
    val webView: WebView,
    val openerUrl: String?,
    val isUserGesture: Boolean,
    val disposed: AtomicBoolean = AtomicBoolean(false),
    @Volatile var lastSeenUrl: String? = null,
    @Volatile var watchdog: Runnable? = null,
  )

  private val pendingByTab = ConcurrentHashMap<String, CopyOnWriteArrayList<PendingPopupEntry>>()

  @VisibleForTesting
  fun getPendingCount(): Int = pendingByTab.values.sumOf { it.size }

  fun clearTab(tabId: String) {
    val list = pendingByTab.remove(tabId) ?: return
    for (entry in list) {
      disposeEntry(tabId, entry)
    }
  }

  fun clearAll() {
    val keys = pendingByTab.keys.toList()
    for (tabId in keys) {
      clearTab(tabId)
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  fun handleCreateWindow(
    openerWebView: WebView?,
    tabId: String,
    openerUrl: String?,
    blockPopups: Boolean,
    isUserGesture: Boolean,
    resultMsg: Message?,
    callbacks: WebViewCallbacks,
    onOpenAllowedUrl: (openerTabId: String, targetUrl: String) -> Unit,
  ): Boolean {
    if (openerWebView == null || resultMsg == null) {
      return false
    }
    val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false

    if (blockPopups && !isUserGesture) {
      callbacks.onPopupBlocked(tabId, null, "Blocked unrequested popup window")
      return false
    }

    val entries = pendingByTab.getOrPut(tabId) { CopyOnWriteArrayList() }
    while (entries.size >= MAX_PENDING_PER_TAB) {
      val oldest = entries.firstOrNull() ?: break
      disposeEntry(tabId, oldest)
    }
    while (getPendingCount() >= MAX_TOTAL_PENDING) {
      val anyTab = pendingByTab.entries.firstOrNull { it.value.isNotEmpty() } ?: break
      val oldestGlobal = anyTab.value.firstOrNull() ?: break
      disposeEntry(anyTab.key, oldestGlobal)
    }

    val context = openerWebView.context
    val stagingWebView =
      WebView(context).apply {
        settings.apply {
          javaScriptEnabled = false
          domStorageEnabled = false
          @Suppress("DEPRECATION")
          databaseEnabled = false
          @Suppress("DEPRECATION")
          saveFormData = false
          setSupportMultipleWindows(false)
          javaScriptCanOpenWindowsAutomatically = false
          mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
          allowFileAccess = false
          allowContentAccess = false
        }
      }
    if (isTabPrivate(tabId) && !attachPrivateProfileForTab(stagingWebView, tabId)) {
      stagingWebView.stopLoading()
      stagingWebView.destroy()
      callbacks.onPopupBlocked(
        tabId = tabId,
        blockedUrl = null,
        reason = "Blocked private popup without isolated WebView profile",
      )
      return false
    }
    thirdPartyCookieDisabler(stagingWebView)

    val entry =
      PendingPopupEntry(
        webView = stagingWebView,
        openerUrl = openerUrl,
        isUserGesture = isUserGesture,
      )
    val watchdog =
      Runnable {
        if (disposeEntry(tabId, entry)) {
          callbacks.onPopupBlocked(
            tabId = tabId,
            blockedUrl = entry.lastSeenUrl,
            reason = "Blocked idle or blank popup window",
          )
        }
      }
    entry.watchdog = watchdog
    entries.add(entry)
    mainHandler.postDelayed(watchdog, STAGING_WATCHDOG_TIMEOUT_MS)

    stagingWebView.webViewClient =
      object : WebViewClientCompat() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
          return evaluateAndDisposeStagingTarget(
            context = context,
            tabId = tabId,
            entry = entry,
            rawUrl = request.url?.toString(),
            method = request.method ?: "GET",
            headers = request.requestHeaders,
            callbacks = callbacks,
            onOpenAllowedUrl = onOpenAllowedUrl,
          )
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
          if (entry.disposed.get()) return
          evaluateAndDisposeStagingTarget(
            context = context,
            tabId = tabId,
            entry = entry,
            rawUrl = url,
            method = "GET",
            headers = null,
            callbacks = callbacks,
            onOpenAllowedUrl = onOpenAllowedUrl,
          )
        }

        override fun shouldInterceptRequest(
          view: WebView?,
          request: WebResourceRequest?,
        ): WebResourceResponse? {
          if (request == null || request.isForMainFrame) {
            return null
          }
          // Staging WebViews must never fetch third-party subresources.
          return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }

        override fun onRenderProcessGone(
          view: WebView?,
          detail: RenderProcessGoneDetail?,
        ): Boolean {
          disposeEntry(tabId, entry, alreadyGone = true)
          return true
        }
      }

    transport.webView = stagingWebView
    if (resultMsg.target != null) {
      resultMsg.sendToTarget()
    }
    return true
  }

  private fun evaluateAndDisposeStagingTarget(
    context: Context,
    tabId: String,
    entry: PendingPopupEntry,
    rawUrl: String?,
    method: String,
    headers: Map<String, String>?,
    callbacks: WebViewCallbacks,
    onOpenAllowedUrl: (openerTabId: String, targetUrl: String) -> Unit,
  ): Boolean {
    val candidate = rawUrl?.trim()
    if (candidate.isNullOrEmpty() || candidate.equals("about:blank", ignoreCase = true)) {
      entry.lastSeenUrl = candidate
      return false
    }

    if (!disposeEntry(tabId, entry)) {
      return true
    }

    when (
      val decision =
        NavigationFilter.evaluateNavigation(
          adBlockRuntime = adBlockRuntime,
          targetUrl = candidate,
          sourceUrl = entry.openerUrl,
          method = method,
          headers = headers,
          isPopup = true,
        )
    ) {
      is MainFrameNavigationDecision.Allow -> {
        onOpenAllowedUrl(tabId, decision.effectiveUrl)
      }
      is MainFrameNavigationDecision.Block -> {
        val reason = decision.matchedFilter ?: "Blocked popup destination"
        callbacks.onPopupBlocked(tabId, decision.blockedUrl, reason)
      }
      is MainFrameNavigationDecision.BlockUnsafeScheme -> {
        callbacks.onPopupBlocked(
          tabId = tabId,
          blockedUrl = decision.rawUrl,
          reason = "Blocked unsafe popup scheme: ${decision.scheme}",
        )
      }
      is MainFrameNavigationDecision.InternalWebScheme -> {
        callbacks.onPopupBlocked(
          tabId = tabId,
          blockedUrl = decision.rawUrl,
          reason = "Blocked internal scheme in popup",
        )
      }
      is MainFrameNavigationDecision.ExternalScheme -> {
        if (!entry.isUserGesture) {
          callbacks.onPopupBlocked(
            tabId = tabId,
            blockedUrl = decision.rawUrl,
            reason = "Blocked automatic external app popup: ${decision.scheme}",
          )
        } else {
          when (
            val external =
              NavigationFilter.handleExternalScheme(
                context = context,
                rawUrl = decision.rawUrl,
                scheme = decision.scheme,
                adBlockRuntime = adBlockRuntime,
                sourceUrl = entry.openerUrl,
                isPopup = true,
                activityLauncher = externalActivityLauncher(),
              )
          ) {
            ExternalSchemeLaunchResult.LaunchedExternalApp,
            ExternalSchemeLaunchResult.HandledNoAppAvailable -> Unit
            is ExternalSchemeLaunchResult.LoadFallbackHttpUrl -> {
              onOpenAllowedUrl(tabId, external.url)
            }
            is ExternalSchemeLaunchResult.BlockedFallbackHttpUrl -> {
              callbacks.onPopupBlocked(
                tabId = tabId,
                blockedUrl = external.blocked.blockedUrl,
                reason = external.blocked.matchedFilter ?: "Blocked popup fallback URL",
              )
            }
          }
        }
      }
    }
    return true
  }

  private fun disposeEntry(
    tabId: String,
    entry: PendingPopupEntry,
    alreadyGone: Boolean = false,
  ): Boolean {
    if (!entry.disposed.compareAndSet(false, true)) {
      return false
    }
    entry.watchdog?.let { mainHandler.removeCallbacks(it) }
    entry.watchdog = null
    pendingByTab[tabId]?.let { list ->
      list.remove(entry)
      if (list.isEmpty()) {
        pendingByTab.remove(tabId, list)
      }
    }
    try {
      if (!alreadyGone) {
        entry.webView.stopLoading()
        entry.webView.clearHistory()
        entry.webView.clearCache(true)
        entry.webView.clearFormData()
      }
      entry.webView.destroy()
    } catch (_: Throwable) {
    }
    return true
  }

  companion object {
    const val MAX_PENDING_PER_TAB = 2
    const val MAX_TOTAL_PENDING = 6
    const val STAGING_WATCHDOG_TIMEOUT_MS = 2500L
  }
}
