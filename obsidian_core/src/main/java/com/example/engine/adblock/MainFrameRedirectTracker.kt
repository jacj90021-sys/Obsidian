package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@VisibleForTesting
sealed class RedirectLoopCheckResult {
  data object Allow : RedirectLoopCheckResult()
  data class BlockLoop(val reason: String, val hopCount: Int) : RedirectLoopCheckResult()
}

/**
 * Tracks per-tab main-frame `$removeparam` rewrite history, redirect hop counts/cycles, and
 * active main-frame HTTP method (`GET` / `POST` / etc.) to harden HTTP 301/302/303/307/308
 * navigation handling without breaking OAuth single-bounce flows or replaying `POST` bodies.
 */
@VisibleForTesting
class MainFrameRedirectTracker {
  private class TabRedirectState {
    val rewriteHistory: LinkedHashSet<String> = LinkedHashSet()
    val redirectHops: ArrayList<String> = ArrayList()
    var lastMethod: String = "GET"
    var chainOriginUrl: String? = null
    var sawThirdPartyHop: Boolean = false
  }

  private val tabs = ConcurrentHashMap<String, TabRedirectState>()

  @Synchronized
  fun recordMethod(tabId: String, method: String?) {
    val normalized = method?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: "GET"
    tabs.getOrPut(tabId) { TabRedirectState() }.lastMethod = normalized
  }

  @Synchronized
  fun getLastMethod(tabId: String): String {
    return tabs[tabId]?.lastMethod ?: "GET"
  }

  @Synchronized
  fun wasRecentlyRewrittenTo(tabId: String, targetUrl: String): Boolean {
    return tabs[tabId]?.rewriteHistory?.contains(targetUrl) == true
  }

  @Synchronized
  fun recordRewriteTarget(tabId: String, targetUrl: String) {
    val state = tabs.getOrPut(tabId) { TabRedirectState() }
    if (state.rewriteHistory.size >= MAX_REWRITE_HISTORY) {
      val first = state.rewriteHistory.firstOrNull()
      if (first != null) {
        state.rewriteHistory.remove(first)
      }
    }
    state.rewriteHistory.add(targetUrl)
  }

  @Synchronized
  fun clearRewriteHistory(tabId: String) {
    tabs[tabId]?.rewriteHistory?.clear()
  }

  @Synchronized
  fun hasThirdPartyBounceInChain(tabId: String): Boolean {
    return tabs[tabId]?.sawThirdPartyHop == true
  }

  @Synchronized
  fun evaluateMainFrameHop(
    tabId: String,
    targetUrl: String,
    isRedirect: Boolean,
  ): RedirectLoopCheckResult {
    val state = tabs.getOrPut(tabId) { TabRedirectState() }
    if (!isRedirect) {
      state.redirectHops.clear()
      state.chainOriginUrl = targetUrl
      state.sawThirdPartyHop = false
      return RedirectLoopCheckResult.Allow
    }

    val origin = state.chainOriginUrl ?: state.redirectHops.firstOrNull() ?: targetUrl
    if (state.chainOriginUrl == null) {
      state.chainOriginUrl = origin
    }
    if (RequestClassifier.classifyParty(targetUrl, origin) == PartyRelationship.THIRD_PARTY) {
      state.sawThirdPartyHop = true
    }

    state.redirectHops.add(targetUrl)
    if (state.redirectHops.size > MAX_MAIN_FRAME_REDIRECT_HOPS) {
      val hops = state.redirectHops.size
      state.redirectHops.clear()
      state.chainOriginUrl = null
      state.sawThirdPartyHop = false
      return RedirectLoopCheckResult.BlockLoop(
        reason = "redirect-hop-limit:$hops",
        hopCount = hops,
      )
    }

    val sameUrlHits = state.redirectHops.count { it == targetUrl }
    if (sameUrlHits >= MAX_EXACT_URL_REPEATS_IN_CHAIN) {
      val hops = state.redirectHops.size
      state.redirectHops.clear()
      state.chainOriginUrl = null
      state.sawThirdPartyHop = false
      return RedirectLoopCheckResult.BlockLoop(
        reason = "redirect-cycle:$sameUrlHits",
        hopCount = hops,
      )
    }

    return RedirectLoopCheckResult.Allow
  }

  @Synchronized
  fun onPageCommitted(tabId: String, committedUrl: String) {
    val state = tabs[tabId] ?: return
    state.redirectHops.clear()
    state.chainOriginUrl = committedUrl
    state.sawThirdPartyHop = false
    if (committedUrl !in state.rewriteHistory) {
      state.rewriteHistory.clear()
    }
  }

  @Synchronized
  fun clearTab(tabId: String) {
    tabs.remove(tabId)
  }

  @Synchronized
  fun clearAll() {
    tabs.clear()
  }

  companion object {
    const val MAX_REWRITE_HISTORY = 16
    const val MAX_MAIN_FRAME_REDIRECT_HOPS = 12
    const val MAX_EXACT_URL_REPEATS_IN_CHAIN = 3
  }
}
