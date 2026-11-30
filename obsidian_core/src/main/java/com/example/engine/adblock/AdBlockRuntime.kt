package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

enum class EngineRuleSource {
  NONE,
  BASELINE_FALLBACK,
  DOWNLOADED_LISTS,
  CUSTOM,
}

@VisibleForTesting
data class MainFrameAdBlockResult(
  val decision: AdBlockDecision,
  val documentExempt: Boolean,
  val blockedByPopupRule: Boolean = false,
)

/**
 * Thread-safe application-level lifecycle owner for Obsidian's single active [NativeAdBlockEngine].
 *
 * Multiple tabs and background threads share the active native instance via read-lock queries,
 * while engine construction during reload happens *before* swapping under a brief write lock so
 * active protection has zero downtime and failed reloads preserve the previous valid engine.
 */
class AdBlockRuntime {
  private val lock = ReentrantReadWriteLock()
  private val lifecycleMutex = Any()
  private val reloadListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
  private var activeEngine: AdBlockEngineBackend? = null
  private var activeScriptletIndex: ScriptletRuleIndex = ScriptletRuleIndex.EMPTY
  private var activeProceduralIndex: ProceduralCosmeticRuleIndex = ProceduralCosmeticRuleIndex.EMPTY
  private var activePageExceptionIndex: PageExceptionIndex = PageExceptionIndex.EMPTY
  private var activePopupRuleIndex: PopupRuleIndex = PopupRuleIndex.EMPTY
  private var activeCspIndex: CspRuleIndex = CspRuleIndex.EMPTY
  private var activeWebSocketRuleIndex: WebSocketRuleIndex = WebSocketRuleIndex.EMPTY
  private val pageExceptionCacheLock = Any()
  private val pageExceptionCache =
    object : LinkedHashMap<String, PageExceptionFlags>(64, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PageExceptionFlags>?): Boolean {
        return size > 64
      }
    }
  private val scopedDocumentExemptions =
    object : LinkedHashMap<String, String>(32, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
        return size > 32
      }
    }
  private var initCount: Int = 0
  private var lastError: Throwable? = null
  private var shutdownEpoch: Long = 0L
  private var sourceMode: EngineRuleSource = EngineRuleSource.NONE
  private var loadedIds: List<String> = emptyList()

  @Volatile private var policySnapshot = AdBlockPolicySnapshot()
  @Volatile var webSocketProtectionEnabled: Boolean = true
  @Volatile var dnsTrackerProtectionEnabled: Boolean = true

  val isInitialized: Boolean
    get() = lock.read {
      val engine = activeEngine
      engine != null && !engine.isClosed
    }

  val initializationCount: Int
    get() = lock.read { initCount }

  val activeHandleCount: Int
    get() = lock.read {
      val engine = activeEngine
      if (engine != null && !engine.isClosed) 1 else 0
    }

  val activeScriptletRuleCount: Int
    get() = lock.read { activeScriptletIndex.totalRuleCount }

  val activeProceduralRuleCount: Int
    get() = lock.read { activeProceduralIndex.totalRuleCount }

  val activePopupRuleCount: Int
    get() = lock.read { activePopupRuleIndex.ruleCount }

  val activeCspRuleCount: Int
    get() = lock.read { activeCspIndex.ruleCount }

  val activeWebSocketRuleCount: Int
    get() = lock.read { activeWebSocketRuleIndex.ruleCount }

  val lastInitError: Throwable?
    get() = lock.read { lastError }

  val activeRuleSource: EngineRuleSource
    get() = lock.read { sourceMode }

  val activeListIds: List<String>
    get() = lock.read { loadedIds }

  val globalEnabled: Boolean
    get() = policySnapshot.globalEnabled

  val sitePolicies: Map<String, Boolean>
    get() = policySnapshot.sitePolicies

  val policyVersion: Long
    get() = policySnapshot.version

  fun addReloadListener(listener: () -> Unit) {
    reloadListeners.add(listener)
  }

  fun removeReloadListener(listener: () -> Unit) {
    reloadListeners.remove(listener)
  }

  private fun notifyReloadListeners() {
    for (listener in reloadListeners) {
      try {
        listener()
      } catch (_: Throwable) {
        // Keep engine lifecycle isolated from listener failures.
      }
    }
  }

  fun setGlobalEnabled(enabled: Boolean) {
    updatePolicySnapshot(globalEnabled = enabled)
  }

  fun setSitePolicies(policies: Map<String, Boolean>) {
    updatePolicySnapshot(sitePolicies = policies)
  }

  fun updateNetworkPrivacySettings(
    webSocketProtection: Boolean = webSocketProtectionEnabled,
    dnsTrackerProtection: Boolean = dnsTrackerProtectionEnabled,
  ) {
    lock.write {
      val wsChanged = webSocketProtectionEnabled != webSocketProtection
      webSocketProtectionEnabled = webSocketProtection
      dnsTrackerProtectionEnabled = dnsTrackerProtection
      if (wsChanged) {
        val prev = policySnapshot
        policySnapshot = prev.copy(version = prev.version + 1L)
      }
    }
  }

  fun updatePolicySnapshot(
    globalEnabled: Boolean = policySnapshot.globalEnabled,
    sitePolicies: Map<String, Boolean> = policySnapshot.sitePolicies,
  ) {
    val sanitizedPolicies = LinkedHashMap<String, Boolean>(sitePolicies.size)
    for ((rawHost, enabled) in sitePolicies) {
      val normalized = AdBlockPolicy.normalizeTargetHost(rawHost) ?: continue
      sanitizedPolicies[normalized] = enabled
    }
    val immutablePolicies = java.util.Collections.unmodifiableMap(sanitizedPolicies)
    lock.write {
      val prev = policySnapshot
      if (prev.globalEnabled != globalEnabled || prev.sitePolicies != immutablePolicies) {
        policySnapshot =
          AdBlockPolicySnapshot(
            globalEnabled = globalEnabled,
            sitePolicies = immutablePolicies,
            version = prev.version + 1L,
          )
      }
    }
  }

  fun resolveProtectionForUrl(urlOrHost: String?): SiteProtectionStatus {
    return AdBlockPolicy.resolveProtection(urlOrHost, policySnapshot)
  }

  fun isProtectionEnabledForUrl(urlOrHost: String?): Boolean {
    return AdBlockPolicy.resolveProtection(urlOrHost, policySnapshot).effectiveEnabled
  }

  /**
   * Initializes the native engine once if not already active.
   *
   * @return `true` if a new native engine was created, `false` if already initialized.
   * @throws IllegalArgumentException if [rulesText] is empty or blank.
   * @throws UnsatisfiedLinkError if `libobsidian_adblock.so` cannot be loaded in the current runtime.
   */
  fun initialize(
    rulesText: String = BaselineFilterRules.RULES,
    source: EngineRuleSource = inferSource(rulesText),
    listIds: List<String> = emptyList(),
  ): Boolean {
    require(rulesText.isNotBlank()) { "Filter rules must not be empty or blank." }
    if (isInitialized) {
      return false
    }
    val initialized =
      synchronized(lifecycleMutex) {
        val alreadyActive = lock.read {
          val existing = activeEngine
          existing != null && !existing.isClosed
        }
        if (alreadyActive) {
          return false
        }
        val scriptletIndex = ScriptletRuleIndex.parse(rulesText)
        val proceduralIndex = ProceduralCosmeticRuleIndex.parse(rulesText)
        val pageExceptionIndex = PageExceptionIndex.parse(rulesText)
        val popupRuleIndex = PopupRuleIndex.parse(rulesText)
        val cspIndex = CspRuleIndex.parse(rulesText)
        val webSocketIndex = WebSocketRuleIndex.parse(rulesText)
        val created = AdBlockBridge.createEngine(rulesText)
        lock.write {
          activeEngine = created
          activeScriptletIndex = scriptletIndex
          activeProceduralIndex = proceduralIndex
          activePageExceptionIndex = pageExceptionIndex
          activePopupRuleIndex = popupRuleIndex
          activeCspIndex = cspIndex
          activeWebSocketRuleIndex = webSocketIndex
          synchronized(pageExceptionCacheLock) {
            pageExceptionCache.clear()
            scopedDocumentExemptions.clear()
          }
          initCount += 1
          lastError = null
          sourceMode = source
          loadedIds = listIds.toList()
        }
        true
      }
    if (initialized) {
      notifyReloadListeners()
    }
    return initialized
  }

  /**
   * Non-throwing startup initializer that records [lastInitError] on failure so ordinary browser
   * startup remains unaffected when native loading is unavailable (e.g. host Robolectric tests).
   */
  fun tryInitialize(
    rulesText: String = BaselineFilterRules.RULES,
    source: EngineRuleSource = inferSource(rulesText),
    listIds: List<String> = emptyList(),
  ): Boolean {
    return try {
      initialize(rulesText, source, listIds)
    } catch (t: Throwable) {
      lock.write { lastError = t }
      false
    }
  }

  /**
   * Builds and validates a replacement native engine *before* swapping or destroying the active
   * handle. If creation fails, the previously active engine remains running untouched.
   */
  fun reinitialize(
    rulesText: String = BaselineFilterRules.RULES,
    source: EngineRuleSource = inferSource(rulesText),
    listIds: List<String> = emptyList(),
  ) {
    require(rulesText.isNotBlank()) { "Filter rules must not be empty or blank." }
    var swapped = false
    synchronized(lifecycleMutex) {
      val epochBeforeBuild = lock.read { shutdownEpoch }
      val scriptletIndex = ScriptletRuleIndex.parse(rulesText)
      val proceduralIndex = ProceduralCosmeticRuleIndex.parse(rulesText)
      val pageExceptionIndex = PageExceptionIndex.parse(rulesText)
      val popupRuleIndex = PopupRuleIndex.parse(rulesText)
      val cspIndex = CspRuleIndex.parse(rulesText)
      val webSocketIndex = WebSocketRuleIndex.parse(rulesText)
      val created = AdBlockBridge.createEngine(rulesText)
      val previous =
        lock.write {
          if (shutdownEpoch != epochBeforeBuild) {
            null
          } else {
            val old = activeEngine
            activeEngine = created
            activeScriptletIndex = scriptletIndex
            activeProceduralIndex = proceduralIndex
            activePageExceptionIndex = pageExceptionIndex
            activePopupRuleIndex = popupRuleIndex
            activeCspIndex = cspIndex
            activeWebSocketRuleIndex = webSocketIndex
            synchronized(pageExceptionCacheLock) {
              pageExceptionCache.clear()
              scopedDocumentExemptions.clear()
            }
            initCount += 1
            lastError = null
            sourceMode = source
            loadedIds = listIds.toList()
            swapped = true
            old
          }
        }
      if (lock.read { shutdownEpoch != epochBeforeBuild && activeEngine !== created }) {
        created.close()
        return
      }
      previous?.close()
    }
    if (swapped) {
      notifyReloadListeners()
    }
  }

  /**
   * Non-throwing reload helper that preserves the existing active engine on failure and returns
   * `true` when the new engine was built and swapped into service.
   */
  fun tryReinitialize(
    rulesText: String,
    source: EngineRuleSource,
    listIds: List<String> = emptyList(),
  ): Boolean {
    return try {
      reinitialize(rulesText, source, listIds)
      true
    } catch (t: Throwable) {
      lock.write { lastError = t }
      false
    }
  }

  @VisibleForTesting
  fun initializeWithBackendForTest(
    rulesText: String,
    backend: AdBlockEngineBackend,
    source: EngineRuleSource = EngineRuleSource.CUSTOM,
    listIds: List<String> = emptyList(),
  ) {
    require(rulesText.isNotBlank()) { "Filter rules must not be empty or blank." }
    var previous: AdBlockEngineBackend? = null
    synchronized(lifecycleMutex) {
      val scriptletIndex = ScriptletRuleIndex.parse(rulesText)
      val proceduralIndex = ProceduralCosmeticRuleIndex.parse(rulesText)
      val pageExceptionIndex = PageExceptionIndex.parse(rulesText)
      val popupRuleIndex = PopupRuleIndex.parse(rulesText)
      val cspIndex = CspRuleIndex.parse(rulesText)
      val webSocketIndex = WebSocketRuleIndex.parse(rulesText)
      previous =
        lock.write {
          val old = activeEngine
          activeEngine = backend
          activeScriptletIndex = scriptletIndex
          activeProceduralIndex = proceduralIndex
          activePageExceptionIndex = pageExceptionIndex
          activePopupRuleIndex = popupRuleIndex
          activeCspIndex = cspIndex
          activeWebSocketRuleIndex = webSocketIndex
          synchronized(pageExceptionCacheLock) {
            pageExceptionCache.clear()
            scopedDocumentExemptions.clear()
          }
          initCount += 1
          lastError = null
          sourceMode = source
          loadedIds = listIds.toList()
          old
        }
      previous?.close()
    }
    notifyReloadListeners()
  }

  /**
   * Evaluates a network request against the active engine, honoring global and per-site policies.
   *
   * @throws IllegalStateException if the runtime has not been initialized or was shut down.
   */
  fun checkNetworkRequest(
    url: String,
    sourceUrl: String = "",
    requestType: String = "other",
    method: String = "GET",
  ): AdBlockDecision {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      check(engine != null && !engine.isClosed) {
        "AdBlockRuntime is not initialized or has been shut down."
      }
      val contextTarget = sourceUrl.takeIf { it.isNotBlank() } ?: url
      if (!AdBlockPolicy.resolveProtection(contextTarget, snapshot).effectiveEnabled) {
        return@read AdBlockDecision.NOT_MATCHED
      }
      evaluateNetworkWithPageExceptionsLocked(engine, url, sourceUrl, requestType, method)
    }
  }

  /**
   * Evaluates a network request safely, returning `null` if the runtime is uninitialized or closed,
   * or [AdBlockDecision.NOT_MATCHED] when protection is disabled globally or for the source site.
   */
  fun tryCheckNetworkRequest(
    url: String,
    sourceUrl: String = "",
    requestType: String = "other",
    method: String = "GET",
  ): AdBlockDecision? {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        null
      } else {
        val contextTarget = sourceUrl.takeIf { it.isNotBlank() } ?: url
        if (!AdBlockPolicy.resolveProtection(contextTarget, snapshot).effectiveEnabled) {
          AdBlockDecision.NOT_MATCHED
        } else {
          evaluateNetworkWithPageExceptionsLocked(engine, url, sourceUrl, requestType, method)
        }
      }
    }
  }

  /**
   * Single-pass interception path used by [WebViewRequestInterceptor]: checks global/per-site
   * policy once against [policyTarget], returning `null` if bypassed or engine uninitialized.
   */
  internal fun tryCheckNetworkRequestWithPolicy(
    url: String,
    sourceUrl: String,
    policyTarget: String,
    requestType: String,
    method: String,
  ): AdBlockDecision? {
    val snapshot = policySnapshot
    if (!snapshot.globalEnabled || !AdBlockPolicy.resolveProtection(policyTarget, snapshot).effectiveEnabled) {
      return null
    }
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        null
      } else {
        evaluateNetworkWithPageExceptionsLocked(engine, url, sourceUrl, requestType, method)
      }
    }
  }

  @VisibleForTesting
  fun tryCheckWebSocketWithPolicy(
    url: String,
    sourceUrl: String,
    policyTarget: String,
    method: String = "GET",
  ): AdBlockDecision? {
    val snapshot = policySnapshot
    if (
      !snapshot.globalEnabled ||
        !webSocketProtectionEnabled ||
        !AdBlockPolicy.resolveProtection(policyTarget, snapshot).effectiveEnabled
    ) {
      return null
    }
    if (isMixedContentWebSocket(targetUrl = url, sourceUrl = sourceUrl)) {
      return AdBlockDecision(
        matched = true,
        important = true,
        matchedFilter = "mixed-content-websocket",
        exceptionRule = null,
        redirect = null,
        rewrittenUrl = null,
      )
    }
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        return@read null
      }
      val pageFlags =
        if (sourceUrl.isNotBlank()) {
          resolvePageExceptionsLocked(engine, sourceUrl)
        } else {
          PageExceptionFlags()
        }
      if (pageFlags.documentExempt) {
        return@read AdBlockDecision(
          matched = false,
          important = false,
          matchedFilter = null,
          exceptionRule = pageFlags.documentExceptionRule,
          redirect = null,
          rewrittenUrl = null,
        )
      }

      val ruleEval = activeWebSocketRuleIndex.evaluate(url, sourceUrl)
      val nativeDecision = engine.checkNetworkRequest(url, sourceUrl, "websocket", method)

      if (ruleEval.blocked && ruleEval.important) {
        return@read AdBlockDecision(
          matched = true,
          important = true,
          matchedFilter = ruleEval.matchedFilter,
          exceptionRule = null,
          redirect = null,
          rewrittenUrl = null,
        )
      }
      if (nativeDecision.matched && nativeDecision.important) {
        return@read nativeDecision
      }
      if (ruleEval.exceptionRule != null) {
        return@read AdBlockDecision(
          matched = false,
          important = false,
          matchedFilter = null,
          exceptionRule = ruleEval.exceptionRule,
          redirect = null,
          rewrittenUrl = null,
        )
      }
      if (!nativeDecision.matched && nativeDecision.exceptionRule != null) {
        return@read nativeDecision
      }
      if (ruleEval.blocked) {
        if (
          pageFlags.genericBlockExempt &&
            PageExceptionIndex.isGenericNetworkFilter(ruleEval.matchedFilter)
        ) {
          return@read AdBlockDecision.NOT_MATCHED
        }
        return@read AdBlockDecision(
          matched = true,
          important = false,
          matchedFilter = ruleEval.matchedFilter,
          exceptionRule = null,
          redirect = null,
          rewrittenUrl = null,
        )
      }
      if (nativeDecision.matched) {
        if (
          pageFlags.genericBlockExempt &&
            PageExceptionIndex.isGenericNetworkFilter(nativeDecision.matchedFilter)
        ) {
          return@read AdBlockDecision.NOT_MATCHED
        }
        return@read nativeDecision
      }
      AdBlockDecision.NOT_MATCHED
    }
  }

  @VisibleForTesting
  fun tryEvaluateMainFrameNavigation(
    url: String,
    sourceUrl: String,
    method: String = "GET",
    isPopup: Boolean = false,
    forceThirdPartyContext: Boolean = false,
  ): MainFrameAdBlockResult? {
    val snapshot = policySnapshot
    if (!snapshot.globalEnabled) {
      return null
    }
    val hasSource = sourceUrl.isNotBlank()
    if (hasSource && !AdBlockPolicy.resolveProtection(sourceUrl, snapshot).effectiveEnabled) {
      return MainFrameAdBlockResult(AdBlockDecision.NOT_MATCHED, documentExempt = false)
    }
    if ((!isPopup || !hasSource) && !AdBlockPolicy.resolveProtection(url, snapshot).effectiveEnabled) {
      return MainFrameAdBlockResult(AdBlockDecision.NOT_MATCHED, documentExempt = false)
    }

    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        return@read null
      }

      val effectiveSource =
        when {
          hasSource -> sourceUrl
          forceThirdPartyContext -> CROSS_SITE_SENTINEL_ORIGIN
          else -> url
        }

      val docDecision = engine.checkNetworkRequest(url, effectiveSource, "document", method)
      val docExceptionRule = docDecision.exceptionRule
      val docExempt =
        !docDecision.matched &&
          docExceptionRule != null &&
          PageExceptionIndex.hasDocumentOption(docExceptionRule)

      synchronized(pageExceptionCacheLock) {
        if (docExempt) {
          scopedDocumentExemptions[url] = docExceptionRule!!
          pageExceptionCache.remove(url)
        } else if (!isPopup) {
          if (scopedDocumentExemptions.remove(url) != null) {
            pageExceptionCache.remove(url)
          }
        }
      }

      if (isPopup) {
        val popupSource =
          when {
            hasSource -> sourceUrl
            forceThirdPartyContext -> CROSS_SITE_SENTINEL_ORIGIN
            else -> null
          }
        val popupEval = activePopupRuleIndex.evaluate(url, popupSource)
        if (popupEval.blocked) {
          if (popupEval.important) {
            return@read MainFrameAdBlockResult(
              decision =
                AdBlockDecision(
                  matched = true,
                  important = true,
                  matchedFilter = popupEval.matchedFilter,
                  exceptionRule = null,
                  redirect = null,
                  rewrittenUrl = null,
                ),
              documentExempt = false,
              blockedByPopupRule = true,
            )
          }
          if (docDecision.matched && docDecision.important) {
            return@read MainFrameAdBlockResult(
              decision = docDecision,
              documentExempt = false,
              blockedByPopupRule = true,
            )
          }
          if (!docExempt) {
            return@read MainFrameAdBlockResult(
              decision =
                AdBlockDecision(
                  matched = true,
                  important = false,
                  matchedFilter = popupEval.matchedFilter,
                  exceptionRule = null,
                  redirect = null,
                  rewrittenUrl = null,
                ),
              documentExempt = false,
              blockedByPopupRule = true,
            )
          }
        } else if (popupEval.exceptionRule != null && docDecision.matched && !docDecision.important) {
          return@read MainFrameAdBlockResult(
            decision =
              AdBlockDecision(
                matched = false,
                important = false,
                matchedFilter = null,
                exceptionRule = popupEval.exceptionRule,
                redirect = null,
                rewrittenUrl = docDecision.rewrittenUrl,
              ),
            documentExempt = docExempt,
            blockedByPopupRule = false,
          )
        }
      }

      if (docExempt) {
        return@read MainFrameAdBlockResult(
          decision = docDecision.copy(matched = false, rewrittenUrl = null, redirect = null),
          documentExempt = true,
          blockedByPopupRule = false,
        )
      }

      MainFrameAdBlockResult(
        decision = docDecision,
        documentExempt = false,
        blockedByPopupRule = false,
      )
    }
  }

  /**
   * Internal native query without re-resolving policy, used by missing-source first-party fallback.
   */
  internal fun tryCheckNetworkRequestRaw(
    url: String,
    sourceUrl: String,
    requestType: String,
    method: String,
  ): AdBlockDecision? {
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        null
      } else {
        engine.checkNetworkRequest(url, sourceUrl, requestType, method)
      }
    }
  }

  private fun evaluateNetworkWithPageExceptionsLocked(
    engine: AdBlockEngineBackend,
    url: String,
    sourceUrl: String,
    requestType: String,
    method: String,
  ): AdBlockDecision {
    val pageFlags =
      if (sourceUrl.isNotBlank()) {
        resolvePageExceptionsLocked(engine, sourceUrl)
      } else {
        PageExceptionFlags()
      }

    if (pageFlags.documentExempt) {
      return AdBlockDecision(
        matched = false,
        important = false,
        matchedFilter = null,
        exceptionRule = pageFlags.documentExceptionRule,
        redirect = null,
        rewrittenUrl = null,
      )
    }

    val decision = engine.checkNetworkRequest(url, sourceUrl, requestType, method)
    if (
      decision.matched &&
        !decision.important &&
        pageFlags.genericBlockExempt &&
        PageExceptionIndex.isGenericNetworkFilter(decision.matchedFilter)
    ) {
      return AdBlockDecision.NOT_MATCHED
    }
    return decision
  }

  internal fun resolvePageExceptionsForUrl(pageUrl: String): PageExceptionFlags {
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        PageExceptionFlags()
      } else {
        resolvePageExceptionsLocked(engine, pageUrl)
      }
    }
  }

  private fun resolvePageExceptionsLocked(
    engine: AdBlockEngineBackend,
    pageUrl: String,
  ): PageExceptionFlags {
    if (RequestClassifier.extractNormalizedHost(pageUrl) == null) {
      return PageExceptionFlags()
    }
    synchronized(pageExceptionCacheLock) {
      pageExceptionCache[pageUrl]?.let { return it }
    }

    val scopedDocRule =
      synchronized(pageExceptionCacheLock) {
        scopedDocumentExemptions[pageUrl]
      }
    val docDecision = engine.checkNetworkRequest(pageUrl, pageUrl, "document", "GET")
    val nativeDocExempt =
      !docDecision.matched &&
        docDecision.exceptionRule != null &&
        PageExceptionIndex.hasDocumentOption(docDecision.exceptionRule)
    val docExempt = nativeDocExempt || (!docDecision.matched && scopedDocRule != null)
    val effectiveDocRule =
      when {
        nativeDocExempt -> docDecision.exceptionRule
        !docDecision.matched -> scopedDocRule
        else -> null
      }
    val (elemHide, genericBlock) = activePageExceptionIndex.matchForPageUrl(pageUrl)
    val resolved =
      PageExceptionFlags(
        documentExempt = docExempt,
        documentExceptionRule = effectiveDocRule,
        elemHideExempt = elemHide,
        genericBlockExempt = genericBlock,
      )
    synchronized(pageExceptionCacheLock) {
      pageExceptionCache[pageUrl] = resolved
    }
    return resolved
  }

  @VisibleForTesting
  fun evaluateCspForUrl(url: String, sourceUrl: String? = null): CspEvaluationResult {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        return@read CspEvaluationResult.EMPTY
      }
      if (!AdBlockPolicy.resolveProtection(url, snapshot).effectiveEnabled) {
        return@read CspEvaluationResult.EMPTY
      }
      val pageFlags = resolvePageExceptionsLocked(engine, url)
      if (pageFlags.documentExempt) {
        return@read CspEvaluationResult.EMPTY
      }
      activeCspIndex.evaluate(url, sourceUrl)
    }
  }

  /**
   * Retrieves URL-specific cosmetic filtering resources, safe scriptlets, and validated `$csp`
   * policies from the active engine, returning [CosmeticResources.EMPTY] if protection is disabled
   * for [url], or [CosmeticResources.SUPPRESSED] when `$document` exempts the page (note that
   * `$elemhide` suppresses cosmetics only while preserving `$csp`).
   *
   * @throws IllegalStateException if the runtime has not been initialized or was shut down.
   */
  fun getCosmeticResources(url: String): CosmeticResources {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      check(engine != null && !engine.isClosed) {
        "AdBlockRuntime is not initialized or has been shut down."
      }
      if (!AdBlockPolicy.resolveProtection(url, snapshot).effectiveEnabled) {
        return@read CosmeticResources.EMPTY
      }
      val pageFlags = resolvePageExceptionsLocked(engine, url)
      if (pageFlags.documentExempt) {
        return@read CosmeticResources.SUPPRESSED
      }
      val cspPolicies = activeCspIndex.evaluate(url, null).activePolicies
      val wsRules =
        if (webSocketProtectionEnabled) activeWebSocketRuleIndex.exportSpecsForPage(url)
        else emptyList()
      if (pageFlags.elemHideExempt) {
        return@read if (cspPolicies.isEmpty() && wsRules.isEmpty()) {
          CosmeticResources.SUPPRESSED
        } else {
          CosmeticResources.SUPPRESSED.copy(
            cspPolicies = cspPolicies,
            webSocketRules = wsRules,
          )
        }
      }
      val nativeRes = engine.getCosmeticResources(url)
      val scriptlets = activeScriptletIndex.matchForUrl(url, nativeRes.genericHide)
      val procedural = activeProceduralIndex.matchForUrl(url, nativeRes.genericHide, nativeRes.exceptions)
      if (scriptlets.isEmpty() && procedural.isEmpty() && cspPolicies.isEmpty() && wsRules.isEmpty()) {
        nativeRes
      } else {
        nativeRes.copy(
          scriptlets = scriptlets,
          proceduralRules = procedural,
          cspPolicies = cspPolicies,
          webSocketRules = wsRules,
        )
      }
    }
  }

  /**
   * Safely retrieves URL-specific cosmetic filtering resources, matched scriptlets, and validated
   * `$csp` policies, returning `null` if uninitialized or protection is disabled for [url], or
   * [CosmeticResources.SUPPRESSED] when `$document` exempts the page (`$elemhide` suppresses
   * cosmetics only while preserving `$csp`).
   */
  fun tryGetCosmeticResources(url: String): CosmeticResources? {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed) {
        null
      } else if (!AdBlockPolicy.resolveProtection(url, snapshot).effectiveEnabled) {
        null
      } else {
        val pageFlags = resolvePageExceptionsLocked(engine, url)
        if (pageFlags.documentExempt) {
          return@read CosmeticResources.SUPPRESSED
        }
        val cspPolicies = activeCspIndex.evaluate(url, null).activePolicies
        val wsRules =
          if (webSocketProtectionEnabled) activeWebSocketRuleIndex.exportSpecsForPage(url)
          else emptyList()
        if (pageFlags.elemHideExempt) {
          return@read if (cspPolicies.isEmpty() && wsRules.isEmpty()) {
            CosmeticResources.SUPPRESSED
          } else {
            CosmeticResources.SUPPRESSED.copy(
              cspPolicies = cspPolicies,
              webSocketRules = wsRules,
            )
          }
        }
        val nativeRes = engine.getCosmeticResources(url)
        val scriptlets = activeScriptletIndex.matchForUrl(url, nativeRes.genericHide)
        val procedural = activeProceduralIndex.matchForUrl(url, nativeRes.genericHide, nativeRes.exceptions)
        if (scriptlets.isEmpty() && procedural.isEmpty() && cspPolicies.isEmpty() && wsRules.isEmpty()) {
          nativeRes
        } else {
          nativeRes.copy(
            scriptlets = scriptlets,
            proceduralRules = procedural,
            cspPolicies = cspPolicies,
            webSocketRules = wsRules,
          )
        }
      }
    }
  }

  /**
   * Evaluates generic `.class` and `#id` rules matching observed DOM tokens against the active
   * native engine, honoring page-level cosmetic exceptions and global protection status.
   *
   * @throws IllegalStateException if the runtime has not been initialized or was shut down.
   */
  fun getHiddenClassIdSelectors(
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String> = emptyList(),
  ): List<String> {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      check(engine != null && !engine.isClosed) {
        "AdBlockRuntime is not initialized or has been shut down."
      }
      if (!snapshot.globalEnabled) {
        return@read emptyList()
      }
      engine.getHiddenClassIdSelectors(classes, ids, exceptions)
    }
  }

  /**
   * Safely evaluates generic `.class` and `#id` rules, returning an empty list if uninitialized
   * or globally disabled.
   */
  fun tryGetHiddenClassIdSelectors(
    classes: List<String>,
    ids: List<String>,
    exceptions: List<String> = emptyList(),
  ): List<String> {
    val snapshot = policySnapshot
    return lock.read {
      val engine = activeEngine
      if (engine == null || engine.isClosed || !snapshot.globalEnabled) {
        emptyList()
      } else {
        engine.getHiddenClassIdSelectors(classes, ids, exceptions)
      }
    }
  }

  /**
   * Destroys the native engine and clears any handle references. Idempotent across repeated calls.
   */
  fun shutdown() {
    var hadEngine = false
    synchronized(lifecycleMutex) {
      val engine =
        lock.write {
          shutdownEpoch += 1L
          val existing = activeEngine
          activeEngine = null
          activeScriptletIndex = ScriptletRuleIndex.EMPTY
          activeProceduralIndex = ProceduralCosmeticRuleIndex.EMPTY
          activePageExceptionIndex = PageExceptionIndex.EMPTY
          activePopupRuleIndex = PopupRuleIndex.EMPTY
          activeCspIndex = CspRuleIndex.EMPTY
          activeWebSocketRuleIndex = WebSocketRuleIndex.EMPTY
          synchronized(pageExceptionCacheLock) {
            pageExceptionCache.clear()
            scopedDocumentExemptions.clear()
          }
          sourceMode = EngineRuleSource.NONE
          loadedIds = emptyList()
          hadEngine = existing != null
          existing
        }
      engine?.close()
    }
    if (hadEngine) {
      notifyReloadListeners()
    }
  }

  private fun inferSource(rulesText: String): EngineRuleSource {
    return if (rulesText == BaselineFilterRules.RULES) {
      EngineRuleSource.BASELINE_FALLBACK
    } else {
      EngineRuleSource.CUSTOM
    }
  }

  companion object {
    private const val CROSS_SITE_SENTINEL_ORIGIN = "https://cross-site.obsidian.invalid/"

    internal fun isMixedContentWebSocket(targetUrl: String, sourceUrl: String): Boolean {
      val lowerSource = sourceUrl.trim().lowercase()
      val lowerTarget = targetUrl.trim().lowercase()
      if (!lowerSource.startsWith("https://") || !lowerTarget.startsWith("ws://")) {
        return false
      }
      val host = RequestClassifier.extractNormalizedHostSupportingWebSocket(targetUrl) ?: return true
      return host != "localhost" && host != "127.0.0.1" && host != "::1"
    }
  }
}
