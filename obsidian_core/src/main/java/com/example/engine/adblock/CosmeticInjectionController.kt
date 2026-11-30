package com.example.engine.adblock

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Seam abstracting [WebViewCompat.addDocumentStartJavaScript] and [WebView.evaluateJavascript]
 * for clean feature gating and deterministic JVM/Robolectric testing.
 */
interface DocumentStartJsBridge {
  val isDocumentStartSupported: Boolean

  fun addDocumentStartScript(
    webView: WebView,
    script: String,
    allowedOriginRules: Set<String>,
  ): ScriptHandler?

  fun evaluateScript(
    webView: WebView,
    script: String,
    onResult: ((String?) -> Unit)? = null,
  )
}

object AndroidWebKitDocumentStartBridge : DocumentStartJsBridge {
  override val isDocumentStartSupported: Boolean
    get() =
      try {
        WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
      } catch (_: UnsupportedOperationException) {
        false
      } catch (_: Throwable) {
        false
      }

  override fun addDocumentStartScript(
    webView: WebView,
    script: String,
    allowedOriginRules: Set<String>,
  ): ScriptHandler? {
    if (!isDocumentStartSupported || allowedOriginRules.isEmpty()) {
      return null
    }
    return try {
      WebViewCompat.addDocumentStartJavaScript(webView, script, allowedOriginRules)
    } catch (_: UnsupportedOperationException) {
      null
    }
  }

  override fun evaluateScript(
    webView: WebView,
    script: String,
    onResult: ((String?) -> Unit)?,
  ) {
    if (onResult != null) {
      webView.evaluateJavascript(script) { value -> onResult(value) }
    } else {
      webView.evaluateJavascript(script, null)
    }
  }
}

interface CosmeticLookup {
  val cacheEpoch: Int
  fun isProtectionEnabledFor(url: String): Boolean = true
  fun getCosmeticResources(url: String): CosmeticResources?
  fun getHiddenClassIdSelectors(
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String>,
  ): List<String>
}

class RuntimeCosmeticLookup(
  private val adBlockRuntime: AdBlockRuntime?,
) : CosmeticLookup {
  override val cacheEpoch: Int
    get() {
      val runtime = adBlockRuntime ?: return 0
      if (!runtime.isInitialized || !runtime.globalEnabled) return 0
      val mixed =
        runtime.initializationCount * 1_000_003 + (runtime.policyVersion and 0x7FFF_FFFFL).toInt()
      return if (mixed == 0) 1 else mixed
    }

  override fun isProtectionEnabledFor(url: String): Boolean {
    val runtime = adBlockRuntime ?: return false
    return runtime.isInitialized && runtime.isProtectionEnabledForUrl(url)
  }

  override fun getCosmeticResources(url: String): CosmeticResources? =
    adBlockRuntime?.tryGetCosmeticResources(url)

  override fun getHiddenClassIdSelectors(
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String>,
  ): List<String> =
    adBlockRuntime?.tryGetHiddenClassIdSelectors(classes, ids, exceptions) ?: emptyList()
}

/**
 * Coordinates P6 cosmetic filtering across WebView tab lifecycles:
 * - Resolves page-level rules off the UI thread via [CosmeticLookup] / [AdBlockRuntime].
 * - Registers origin-scoped [WebViewCompat.addDocumentStartJavaScript] when supported, with an
 *   honest `evaluateJavascript` fallback when `DOCUMENT_START_SCRIPT` is unavailable.
 * - Executes Kotlin-driven Phase-2 DOM class/id scanning when `$generichide` is false, exposing
 *   zero native query APIs (`@JavascriptInterface` / `WebMessageListener`) to webpage JS.
 * - Isolates per-tab `ScriptHandler` instances and cleans them up on cross-origin navigation,
 *   tab home reset, tab destruction, renderer termination, and burn cleanup.
 */
class CosmeticInjectionController(
  adBlockRuntime: AdBlockRuntime?,
  private val cosmeticLookup: CosmeticLookup = RuntimeCosmeticLookup(adBlockRuntime),
  private val jsBridge: DocumentStartJsBridge = AndroidWebKitDocumentStartBridge,
  private val backgroundExecutor: Executor = defaultBackgroundExecutor(),
  private val mainExecutor: Executor = defaultMainExecutor(),
  private val scheduleDelayedScan: ((delayMs: Long, block: () -> Unit) -> Unit)? =
    defaultDelayedScheduler(),
  private val clockMs: () -> Long = System::currentTimeMillis,
) {
  @Serializable
  private data class DomScanPayload(
    val origin: String = "",
    val href: String = "",
    val classes: List<String> = emptyList(),
    val ids: List<String> = emptyList(),
  )

  private data class ResourceCacheKey(
    val url: String,
    val engineInitCount: Int,
  )

  private class TabCosmeticState {
    var generation: Long = 0L
    var registeredEpoch: Int = 0
    var currentUrl: String? = null
    var activeOriginRule: String? = null
    var resources: CosmeticResources? = null
    var scriptHandler: ScriptHandler? = null
    var documentStartRegistered: Boolean = false
    var scriptletsApplied: Boolean = false
    var proceduralApplied: Boolean = false
    var cspApplied: Boolean = false
    var appliedSelectors: MutableSet<String> = HashSet()
    var lastIncrementalScanMs: Long = 0L
    var webViewRef: WeakReference<WebView>? = null
  }

  private val tabStates = ConcurrentHashMap<String, TabCosmeticState>()
  private val stateLock = Any()
  private val resourceCache = LruCache<ResourceCacheKey, CosmeticResources>(24)
  private val jsonParser = Json { ignoreUnknownKeys = true }

  val isUsingDocumentStartFallback: Boolean
    get() = !jsBridge.isDocumentStartSupported

  @VisibleForTesting
  fun hasActiveScriptHandlerForTest(tabId: String): Boolean {
    synchronized(stateLock) {
      return tabStates[tabId]?.scriptHandler != null
    }
  }

  @VisibleForTesting
  fun getActiveOriginRuleForTest(tabId: String): String? {
    synchronized(stateLock) {
      return tabStates[tabId]?.activeOriginRule
    }
  }

  @VisibleForTesting
  fun getAppliedSelectorsForTest(tabId: String): Set<String> {
    synchronized(stateLock) {
      return tabStates[tabId]?.appliedSelectors?.toSet() ?: emptySet()
    }
  }

  /**
   * Prepares cosmetic rules before a UI-initiated navigation (`loadUrl` / link override).
   * Always removes any previous `ScriptHandler` for this tab immediately so rules from an
   * earlier origin never bleed into the next document.
   */
  fun onNavigationRequested(tabId: String, webView: WebView?, url: String?) {
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null || url == null || !cosmeticLookup.isProtectionEnabledFor(url)) {
      clearTabContext(tabId)
      return
    }

    val expectedGen: Long
    val oldHandler: ScriptHandler?
    synchronized(stateLock) {
      val state = tabStates.getOrPut(tabId) { TabCosmeticState() }
      oldHandler = state.scriptHandler
      state.scriptHandler = null
      state.generation += 1L
      expectedGen = state.generation
      state.currentUrl = url
      state.activeOriginRule = originRule
      state.resources = null
      state.documentStartRegistered = false
      state.scriptletsApplied = false
      state.proceduralApplied = false
      state.cspApplied = false
      state.appliedSelectors.clear()
      state.lastIncrementalScanMs = 0L
      if (webView != null) {
        state.webViewRef = WeakReference(webView)
      }
    }
    safeRemoveHandler(oldHandler)

    val cached = getCachedResources(url)
    if (cached != null) {
      applyResolvedResources(
        tabId = tabId,
        expectedGen = expectedGen,
        originRule = originRule,
        resources = cached,
        registerDocumentStart = true,
        injectImmediately = false,
      )
      return
    }

    backgroundExecutor.execute {
      val resources = fetchAndCacheResources(url) ?: return@execute
      mainExecutor.execute {
        applyResolvedResources(
          tabId = tabId,
          expectedGen = expectedGen,
          originRule = originRule,
          resources = resources,
          registerDocumentStart = true,
          injectImmediately = false,
        )
      }
    }
  }

  /**
   * Called on Chromium's background IO thread when a main-frame request (including HTTP redirects)
   * is intercepted. Resolves cosmetic resources synchronously off the UI thread and schedules
   * document-start registration before the HTML payload parses.
   */
  fun onMainFrameIntercepted(tabId: String, url: String?) {
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null || url == null || !cosmeticLookup.isProtectionEnabledFor(url)) {
      mainExecutor.execute { clearTabContext(tabId) }
      return
    }
    val resources = fetchAndCacheResources(url) ?: return

    val expectedGen: Long?
    val shouldUpdate =
      synchronized(stateLock) {
        val state = tabStates[tabId]
        if (state == null || state.currentUrl != url || state.activeOriginRule != originRule) {
          val target = state ?: TabCosmeticState().also { tabStates[tabId] = it }
          val prevHandler = target.scriptHandler
          target.scriptHandler = null
          target.generation += 1L
          target.currentUrl = url
          target.activeOriginRule = originRule
          target.resources = resources
          target.documentStartRegistered = false
          target.scriptletsApplied = false
          target.proceduralApplied = false
          target.cspApplied = false
          target.appliedSelectors.clear()
          expectedGen = target.generation
          if (prevHandler != null) {
            mainExecutor.execute { safeRemoveHandler(prevHandler) }
          }
          true
        } else if (state.resources == null) {
          state.resources = resources
          expectedGen = state.generation
          !state.documentStartRegistered
        } else {
          expectedGen = null
          false
        }
      }

    if (shouldUpdate && expectedGen != null) {
      mainExecutor.execute {
        applyResolvedResources(
          tabId = tabId,
          expectedGen = expectedGen,
          originRule = originRule,
          resources = resources,
          registerDocumentStart = true,
          injectImmediately = false,
        )
      }
    }
  }

  /**
   * Called from `WebViewClient.onPageStarted` on the UI thread.
   * Cleans up stale handlers on unexpected origin shifts and triggers non-document-start fallback
   * injection when `DOCUMENT_START_SCRIPT` is unsupported.
   */
  fun onPageStarted(tabId: String, webView: WebView, url: String?) {
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null || url == null || !cosmeticLookup.isProtectionEnabledFor(url)) {
      clearTabContext(tabId)
      return
    }

    var oldHandler: ScriptHandler? = null
    val expectedGen: Long
    var cachedResources: CosmeticResources? = null
    synchronized(stateLock) {
      val state = tabStates.getOrPut(tabId) { TabCosmeticState() }
      state.webViewRef = WeakReference(webView)
      if (state.activeOriginRule != originRule || state.currentUrl != url) {
        oldHandler = state.scriptHandler
        state.scriptHandler = null
        state.generation += 1L
        state.currentUrl = url
        state.activeOriginRule = originRule
        state.resources = getCachedResources(url)
        state.documentStartRegistered = false
        state.scriptletsApplied = false
        state.proceduralApplied = false
        state.cspApplied = false
        state.appliedSelectors.clear()
        state.lastIncrementalScanMs = 0L
      }
      expectedGen = state.generation
      cachedResources = state.resources
    }
    safeRemoveHandler(oldHandler)

    val existing = cachedResources
    if (existing != null) {
      applyResolvedResources(
        tabId = tabId,
        expectedGen = expectedGen,
        originRule = originRule,
        resources = existing,
        registerDocumentStart = false,
        injectImmediately = !jsBridge.isDocumentStartSupported,
      )
      return
    }

    backgroundExecutor.execute {
      val resolved = fetchAndCacheResources(url) ?: return@execute
      mainExecutor.execute {
        applyResolvedResources(
          tabId = tabId,
          expectedGen = expectedGen,
          originRule = originRule,
          resources = resolved,
          registerDocumentStart = false,
          injectImmediately = !jsBridge.isDocumentStartSupported,
        )
      }
    }
  }

  /**
   * Called from `WebViewClient.onPageFinished` on the UI thread.
   * Ensures Phase-1 selectors are applied idempotently (covering fallback mode and redirects)
   * and triggers Kotlin-driven Phase-2 DOM class/id scanning when `$generichide` is false.
   */
  fun onPageFinished(tabId: String, webView: WebView, url: String?) {
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null || url == null || !cosmeticLookup.isProtectionEnabledFor(url)) {
      clearTabContext(tabId)
      return
    }

    val expectedGen: Long
    var resources: CosmeticResources?
    synchronized(stateLock) {
      val state = tabStates.getOrPut(tabId) { TabCosmeticState() }
      state.webViewRef = WeakReference(webView)
      if (state.activeOriginRule != originRule) {
        val oldHandler = state.scriptHandler
        state.scriptHandler = null
        state.generation += 1L
        state.activeOriginRule = originRule
        state.appliedSelectors.clear()
        state.documentStartRegistered = false
        state.scriptletsApplied = false
        state.proceduralApplied = false
        state.cspApplied = false
        safeRemoveHandler(oldHandler)
      }
      state.currentUrl = url
      if (state.resources == null) {
        state.resources = getCachedResources(url)
      }
      expectedGen = state.generation
      resources = state.resources
    }

    val resolved = resources
    if (resolved != null) {
      finishCosmeticPassOnPage(tabId, webView, expectedGen, originRule, resolved)
      return
    }

    backgroundExecutor.execute {
      val loaded = fetchAndCacheResources(url) ?: return@execute
      mainExecutor.execute {
        finishCosmeticPassOnPage(tabId, webView, expectedGen, originRule, loaded)
      }
    }
  }

  /**
   * Handles SPA (`history.pushState`/`replaceState`) URL updates reported by WebView.
   */
  fun onVisitedHistoryUpdated(tabId: String, webView: WebView, url: String?) {
    val originRule = CosmeticScriptBuilder.extractAllowedOriginRule(url)
    if (originRule == null || url == null) {
      return
    }
    if (!cosmeticLookup.isProtectionEnabledFor(url)) {
      clearTabContext(tabId)
      return
    }

    val expectedGen: Long
    val resources: CosmeticResources?
    val shouldScan: Boolean
    synchronized(stateLock) {
      val state = tabStates[tabId] ?: return
      if (state.activeOriginRule != originRule) {
        return
      }
      val now = clockMs()
      if (now - state.lastIncrementalScanMs < SPA_SCAN_COOLDOWN_MS) {
        return
      }
      state.lastIncrementalScanMs = now
      state.currentUrl = url
      expectedGen = state.generation
      resources = state.resources
      shouldScan = resources != null && !resources.genericHide
    }

    if (shouldScan && resources != null) {
      runDomClassIdScan(tabId, webView, expectedGen, originRule, resources, fullScan = false)
    }
  }

  fun clearTabContext(tabId: String) {
    val oldHandler: ScriptHandler?
    synchronized(stateLock) {
      val state = tabStates.remove(tabId)
      if (state != null) {
        state.generation += 1L
        oldHandler = state.scriptHandler
        state.scriptHandler = null
        state.appliedSelectors.clear()
      } else {
        oldHandler = null
      }
    }
    safeRemoveHandler(oldHandler)
  }

  fun clearAll() {
    val handlers = mutableListOf<ScriptHandler>()
    synchronized(stateLock) {
      tabStates.values.forEach { state ->
        state.generation += 1L
        state.scriptHandler?.let { handlers.add(it) }
        state.scriptHandler = null
        state.appliedSelectors.clear()
      }
      tabStates.clear()
      resourceCache.evictAll()
    }
    handlers.forEach(::safeRemoveHandler)
  }

  /**
   * Synchronizes active cosmetic script handlers and DOM state with updated AdBlock global,
   * filter-list, or per-site protection policies. Removes stale `ScriptHandler` instances and
   * tears down any active injected style/observer on newly exempted or globally disabled tabs.
   */
  fun onPolicyChanged(clearActiveDomOnDisabledTabs: Boolean = true) {
    val handlersToRemove = mutableListOf<ScriptHandler>()
    val domCleanups = mutableListOf<Pair<WebView, String>>()
    val currentEpoch = cosmeticLookup.cacheEpoch

    synchronized(stateLock) {
      resourceCache.evictAll()
      val iterator = tabStates.entries.iterator()
      while (iterator.hasNext()) {
        val (_, state) = iterator.next()
        val url = state.currentUrl
        val enabled = url != null && cosmeticLookup.isProtectionEnabledFor(url)
        val epochMismatch = currentEpoch != state.registeredEpoch

        if (!enabled || epochMismatch) {
          state.generation += 1L
          state.scriptHandler?.let { handlersToRemove.add(it) }
          state.scriptHandler = null
          state.documentStartRegistered = false
          state.scriptletsApplied = false
          state.proceduralApplied = false
          state.cspApplied = false
          state.resources = null
          state.appliedSelectors.clear()
          state.registeredEpoch = 0

          if (!enabled) {
            val webView = state.webViewRef?.get()
            val originRule = state.activeOriginRule
            if (clearActiveDomOnDisabledTabs && webView != null && originRule != null) {
              domCleanups.add(webView to originRule)
            }
            iterator.remove()
          }
        }
      }
    }

    if (handlersToRemove.isNotEmpty() || domCleanups.isNotEmpty()) {
      mainExecutor.execute {
        handlersToRemove.forEach(::safeRemoveHandler)
        domCleanups.forEach { (webView, originRule) ->
          val cleanupJs = CosmeticScriptBuilder.buildDisableCleanupScript(originRule)
          jsBridge.evaluateScript(webView, cleanupJs)
        }
      }
    }
  }

  private fun finishCosmeticPassOnPage(
    tabId: String,
    webView: WebView,
    expectedGen: Long,
    originRule: String,
    resources: CosmeticResources,
  ) {
    val isCurrent: Boolean
    val unappliedInitial: List<String>
    val pendingScriptlets: List<ScriptletInvocation>
    val pendingProcedural: List<ProceduralRuleSpec>
    synchronized(stateLock) {
      val state = tabStates[tabId]
      if (state != null && state.generation == expectedGen && state.activeOriginRule == originRule) {
        isCurrent = true
        state.resources = resources
        unappliedInitial = resources.hideSelectors.filter { it !in state.appliedSelectors }
        state.appliedSelectors.addAll(unappliedInitial)
        pendingScriptlets =
          if (!state.scriptletsApplied && resources.scriptlets.isNotEmpty()) {
            state.scriptletsApplied = true
            resources.scriptlets
          } else {
            emptyList()
          }
        pendingProcedural =
          if (!state.proceduralApplied && resources.proceduralRules.isNotEmpty()) {
            state.proceduralApplied = true
            resources.proceduralRules
          } else {
            emptyList()
          }
      } else {
        isCurrent = false
        unappliedInitial = emptyList()
        pendingScriptlets = emptyList()
        pendingProcedural = emptyList()
      }
    }
    if (!isCurrent) return

    // Ensure managed <style> + observer + any pending Phase-1 selectors, scriptlets, and procedural rules exist idempotently.
    val script =
      if (
        unappliedInitial.isNotEmpty() ||
          pendingScriptlets.isNotEmpty() ||
          pendingProcedural.isNotEmpty() ||
          !jsBridge.isDocumentStartSupported
      ) {
        CosmeticScriptBuilder.buildDocumentStartScript(
          hideSelectors = unappliedInitial,
          expectedOrigin = originRule,
          scriptlets = pendingScriptlets,
          proceduralRules = pendingProcedural,
        )
      } else {
        ""
      }
    if (script.isNotEmpty()) {
      jsBridge.evaluateScript(webView, script)
    }

    if (!resources.genericHide) {
      runDomClassIdScan(tabId, webView, expectedGen, originRule, resources, fullScan = true)
      scheduleDelayedScan?.invoke(POST_LOAD_RESCAN_DELAY_MS) {
        val currentWebView: WebView?
        val stillValid =
          synchronized(stateLock) {
            val s = tabStates[tabId]
            val valid =
              s != null &&
                s.generation == expectedGen &&
                s.activeOriginRule == originRule
            currentWebView = if (valid) s?.webViewRef?.get() else null
            valid && currentWebView != null
          }
        if (stillValid && currentWebView != null) {
          runDomClassIdScan(
            tabId = tabId,
            webView = currentWebView,
            expectedGen = expectedGen,
            originRule = originRule,
            resources = resources,
            fullScan = false,
          )
        }
      }
    }
  }

  private fun runDomClassIdScan(
    tabId: String,
    webView: WebView,
    expectedGen: Long,
    originRule: String,
    resources: CosmeticResources,
    fullScan: Boolean,
  ) {
    val scanUrl =
      synchronized(stateLock) {
        tabStates[tabId]?.currentUrl
      } ?: originRule
    if (!cosmeticLookup.isProtectionEnabledFor(scanUrl)) {
      return
    }
    val scanJs = CosmeticScriptBuilder.buildDomScanScript(originRule, fullScan)
    jsBridge.evaluateScript(webView, scanJs) { rawResult ->
      if (!cosmeticLookup.isProtectionEnabledFor(scanUrl)) {
        return@evaluateScript
      }
      if (rawResult.isNullOrBlank() || rawResult == "null") {
        return@evaluateScript
      }
      val payload =
        try {
          jsonParser.decodeFromString<DomScanPayload>(rawResult)
        } catch (_: Exception) {
          return@evaluateScript
        }
      if (payload.origin != originRule) {
        return@evaluateScript
      }
      if (payload.classes.isEmpty() && payload.ids.isEmpty()) {
        return@evaluateScript
      }

      backgroundExecutor.execute {
        if (!cosmeticLookup.isProtectionEnabledFor(scanUrl)) {
          return@execute
        }
        val matchedSelectors =
          cosmeticLookup.getHiddenClassIdSelectors(
            classes = payload.classes,
            ids = payload.ids,
            exceptions = resources.exceptions,
          )
        if (matchedSelectors.isEmpty()) {
          return@execute
        }

        mainExecutor.execute {
          if (!cosmeticLookup.isProtectionEnabledFor(scanUrl)) {
            return@execute
          }
          var targetWebView: WebView? = null
          val toApply: List<String> =
            synchronized(stateLock) {
              val state = tabStates[tabId]
              if (state == null || state.generation != expectedGen || state.activeOriginRule != originRule) {
                emptyList()
              } else {
                targetWebView = state.webViewRef?.get() ?: webView
                matchedSelectors.filter { it !in state.appliedSelectors }.also { fresh ->
                  state.appliedSelectors.addAll(fresh)
                }
              }
            }
          if (toApply.isNotEmpty() && targetWebView != null) {
            val applyScript = CosmeticScriptBuilder.buildApplySelectorsScript(toApply, originRule)
            if (applyScript.isNotEmpty()) {
              jsBridge.evaluateScript(targetWebView!!, applyScript)
            }
          }
        }
      }
    }
  }

  private fun applyResolvedResources(
    tabId: String,
    expectedGen: Long,
    originRule: String,
    resources: CosmeticResources,
    registerDocumentStart: Boolean,
    injectImmediately: Boolean,
  ) {
    val webView: WebView?
    val shouldRegisterDocStart: Boolean
    val activeUrl: String?
    val hasDocStartPayload =
      resources.hideSelectors.isNotEmpty() ||
        resources.scriptlets.isNotEmpty() ||
        resources.proceduralRules.isNotEmpty() ||
        resources.cspPolicies.isNotEmpty() ||
        resources.webSocketRules.isNotEmpty()
    synchronized(stateLock) {
      val state = tabStates[tabId] ?: return
      if (state.generation != expectedGen || state.activeOriginRule != originRule) {
        return
      }
      activeUrl = state.currentUrl
      if (activeUrl == null || !cosmeticLookup.isProtectionEnabledFor(activeUrl)) {
        return
      }
      state.resources = resources
      webView = state.webViewRef?.get()
      shouldRegisterDocStart =
        registerDocumentStart &&
          hasDocStartPayload &&
          !state.documentStartRegistered &&
          jsBridge.isDocumentStartSupported &&
          webView != null
      if (shouldRegisterDocStart) {
        state.documentStartRegistered = true
      }
    }

    if (webView == null) return

    if (shouldRegisterDocStart) {
      val script =
        CosmeticScriptBuilder.buildDocumentStartScript(
          hideSelectors = resources.hideSelectors,
          expectedOrigin = originRule,
          scriptlets = resources.scriptlets,
          proceduralRules = resources.proceduralRules,
          cspPolicies = resources.cspPolicies,
          webSocketRules = resources.webSocketRules,
          webSocketProtectionEnabled = resources.webSocketRules.isNotEmpty(),
        )
      val handler = jsBridge.addDocumentStartScript(webView, script, setOf(originRule))
      var duplicateOrStale = false
      val appliedEpoch = cosmeticLookup.cacheEpoch
      synchronized(stateLock) {
        val state = tabStates[tabId]
        val latestUrl = state?.currentUrl
        if (
          state == null ||
            latestUrl == null ||
            state.generation != expectedGen ||
            state.activeOriginRule != originRule ||
            !cosmeticLookup.isProtectionEnabledFor(latestUrl)
        ) {
          duplicateOrStale = true
        } else {
          state.scriptHandler = handler
          state.registeredEpoch = appliedEpoch
          if (handler != null) {
            state.appliedSelectors.addAll(resources.hideSelectors)
            if (resources.scriptlets.isNotEmpty()) {
              state.scriptletsApplied = true
            }
            if (resources.proceduralRules.isNotEmpty()) {
              state.proceduralApplied = true
            }
            if (resources.cspPolicies.isNotEmpty()) {
              state.cspApplied = true
            }
          }
        }
      }
      if (duplicateOrStale) {
        safeRemoveHandler(handler)
      }
      return
    }

    if (injectImmediately) {
      val unapplied: List<String>
      val pendingScriptlets: List<ScriptletInvocation>
      val pendingProcedural: List<ProceduralRuleSpec>
      synchronized(stateLock) {
        val state = tabStates[tabId] ?: return
        if (state.generation != expectedGen || state.activeOriginRule != originRule) {
          return
        }
        unapplied = resources.hideSelectors.filter { it !in state.appliedSelectors }
        state.appliedSelectors.addAll(unapplied)
        pendingScriptlets =
          if (!state.scriptletsApplied && resources.scriptlets.isNotEmpty()) {
            state.scriptletsApplied = true
            resources.scriptlets
          } else {
            emptyList()
          }
        pendingProcedural =
          if (!state.proceduralApplied && resources.proceduralRules.isNotEmpty()) {
            state.proceduralApplied = true
            resources.proceduralRules
          } else {
            emptyList()
          }
      }
      if (unapplied.isNotEmpty() || pendingScriptlets.isNotEmpty() || pendingProcedural.isNotEmpty()) {
        val fallbackScript =
          if (unapplied.isNotEmpty() || pendingProcedural.isNotEmpty()) {
            CosmeticScriptBuilder.buildDocumentStartScript(
              hideSelectors = unapplied,
              expectedOrigin = originRule,
              scriptlets = pendingScriptlets,
              proceduralRules = pendingProcedural,
            )
          } else {
            CosmeticScriptBuilder.buildScriptletsScript(
              scriptlets = pendingScriptlets,
              expectedOrigin = originRule,
            )
          }
        if (fallbackScript.isNotEmpty()) {
          jsBridge.evaluateScript(webView, fallbackScript)
        }
      }
    }
  }

  private fun getCachedResources(url: String): CosmeticResources? {
    val initCount = cosmeticLookup.cacheEpoch
    if (initCount <= 0) return null
    val key = ResourceCacheKey(url, initCount)
    synchronized(stateLock) {
      return resourceCache.get(key)
    }
  }

  private fun fetchAndCacheResources(url: String): CosmeticResources? {
    val initCount = cosmeticLookup.cacheEpoch
    if (initCount <= 0) return null
    val key = ResourceCacheKey(url, initCount)
    synchronized(stateLock) {
      resourceCache.get(key)?.let { return it }
    }
    val resolved = cosmeticLookup.getCosmeticResources(url) ?: return null
    synchronized(stateLock) {
      if (cosmeticLookup.cacheEpoch == initCount) {
        resourceCache.put(key, resolved)
      }
    }
    return resolved
  }

  private fun safeRemoveHandler(handler: ScriptHandler?) {
    if (handler == null) return
    try {
      handler.remove()
    } catch (t: Throwable) {
      Log.w(TAG, "Failed removing document-start cosmetic script handler: ${t.message}")
    }
  }

  companion object {
    private const val TAG = "ObsidianCosmetic"
    private const val SPA_SCAN_COOLDOWN_MS = 400L
    private const val POST_LOAD_RESCAN_DELAY_MS = 900L

    private val SHARED_BACKGROUND_EXECUTOR: ExecutorService by lazy {
      Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "obsidian-cosmetic-worker").apply { isDaemon = true }
      }
    }

    private fun defaultBackgroundExecutor(): ExecutorService = SHARED_BACKGROUND_EXECUTOR

    private fun defaultMainExecutor(): Executor {
      val handler = Handler(Looper.getMainLooper())
      return Executor { runnable ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
          runnable.run()
        } else {
          handler.post(runnable)
        }
      }
    }

    private fun defaultDelayedScheduler(): (Long, () -> Unit) -> Unit {
      val handler = Handler(Looper.getMainLooper())
      return { delayMs, block -> handler.postDelayed(block, delayMs) }
    }
  }
}
