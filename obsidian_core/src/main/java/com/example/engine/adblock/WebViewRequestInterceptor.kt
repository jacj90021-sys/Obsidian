package com.example.engine.adblock

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.annotation.VisibleForTesting
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * Evaluates Android WebView network requests against [AdBlockRuntime] and executes blocking,
 * surrogate (`$redirect`), and selective `$removeparam` rewrite decisions (`rewrittenUrl`).
 *
 * Known WebView response & navigation limitations:
 * - Returning a synthetic empty `200 OK` [WebResourceResponse] suppresses network transmission
 *   and prevents broken-resource console/crash cascades, but cannot replicate browser-native
 *   `ERR_BLOCKED_BY_CLIENT` network errors or modify server response headers.
 * - Surrogate redirection (`$redirect`) is authorized strictly when `decision.matched == true`
 *   (because `$redirect-rule` and normal `@@` exceptions can populate `decision.redirect` while
 *   `decision.matched == false`), and falls back closed to [createBlockedResponse] whenever a
 *   surrogate fails strict data URI validation or lacks safe CORS Origin context.
 * - `$removeparam` (`rewrittenUrl`) is validated strictly via [UrlRewriteValidator] and executed
 *   selectively via [HttpUrlConnectionSubresourceTransport] ONLY when `!decision.matched &&
 *   decision.exceptionRule == null` for eligible bodyless HTTP(S) `GET`/`HEAD` subresource and
 *   Service Worker requests (`non-WebSocket`). Unmatched (`Allow`) traffic stays 100% on native
 *   WebView networking; `POST`/`PUT`/`PATCH`/`DELETE` requests stay on native WebView because
 *   [WebResourceRequest] omits request body streams.
 * - Main-frame navigation requests (`isForMainFrame == true`) always bypass AdBlock filtering
 *   (`Allow(null)` / `null`) so page navigations, redirects, OAuth/SSO callbacks, and downloads
 *   remain intact.
 */
object WebViewRequestInterceptor {
  private val EMPTY_BYTES = ByteArray(0)
  private val BLOCKED_RESPONSE_HEADERS = mapOf("Cache-Control" to "no-store")
  private val DEFAULT_REWRITE_TRANSPORT: SubresourceTransport by lazy {
    HttpUrlConnectionSubresourceTransport()
  }

  sealed class RequestInterceptionDecision {
    data class Allow(val outcome: EvaluationOutcome? = null) : RequestInterceptionDecision()

    data class Block(
      val response: WebResourceResponse,
      val isSurrogate: Boolean,
      val outcome: EvaluationOutcome,
    ) : RequestInterceptionDecision()

    data class Rewrite(
      val rewrittenUrl: String,
      val removedParamCount: Int,
      val outcome: EvaluationOutcome,
    ) : RequestInterceptionDecision()
  }

  data class EvaluationOutcome(
    val decision: AdBlockDecision,
    val requestType: String,
    val sourceUrl: String,
    val partyRelationship: PartyRelationship,
    val rewrittenUrl: String? = null,
  )

  private data class EvaluatedContext(
    val normalizedUrl: String,
    val decision: AdBlockDecision,
    val requestType: String,
    val sourceUrl: String,
    val partyRelationship: PartyRelationship,
  )

  /**
   * Shared P15 request interception pipeline used by both [WebViewController] and
   * [ServiceWorkerRequestInterceptor]. Routes only validated `$removeparam` `GET`/`HEAD`
   * rewrites through [transport] while keeping allowed traffic on native WebView (`null`) and
   * serving blocked/surrogate responses directly without network traffic.
   */
  fun interceptRequest(
    adBlockRuntime: AdBlockRuntime?,
    request: WebResourceRequest?,
    topLevelPageUrl: String?,
    transport: SubresourceTransport = DEFAULT_REWRITE_TRANSPORT,
    thirdPartyCookiePolicy: ((String?) -> Boolean)? = null,
    cookieStore: CookieStoreBridge? = null,
  ): WebResourceResponse? {
    val req = request ?: return null
    val requestUrl = req.url?.toString()
    val method = req.method ?: "GET"
    val headers = req.requestHeaders ?: emptyMap()
    val decision =
      evaluateInterception(
        adBlockRuntime = adBlockRuntime,
        request = req,
        topLevelPageUrl = topLevelPageUrl,
        includePartyClassification = false,
      )
    val effectiveTransport =
      if (cookieStore != null && transport === DEFAULT_REWRITE_TRANSPORT) {
        HttpUrlConnectionSubresourceTransport(cookieStore = cookieStore)
      } else {
        transport
      }
    return executeInterceptionDecision(
      decision = decision,
      requestUrl = requestUrl,
      isForMainFrame = req.isForMainFrame,
      method = method,
      headers = headers,
      topLevelPageUrl = topLevelPageUrl,
      adBlockRuntime = adBlockRuntime,
      transport = effectiveTransport,
      thirdPartyCookiePolicy = thirdPartyCookiePolicy,
    )
  }

  @VisibleForTesting
  fun executeInterceptionDecision(
    decision: RequestInterceptionDecision,
    requestUrl: String?,
    isForMainFrame: Boolean,
    method: String = "GET",
    headers: Map<String, String> = emptyMap(),
    topLevelPageUrl: String? = null,
    adBlockRuntime: AdBlockRuntime? = null,
    transport: SubresourceTransport = DEFAULT_REWRITE_TRANSPORT,
    thirdPartyCookiePolicy: ((String?) -> Boolean)? = null,
    redirectHopEvaluator: ((hopUrl: String, hopHeaders: Map<String, String>) -> RequestInterceptionDecision)? =
      null,
  ): WebResourceResponse? {
    return when (decision) {
      is RequestInterceptionDecision.Allow -> null
      is RequestInterceptionDecision.Block -> decision.response
      is RequestInterceptionDecision.Rewrite -> {
        if (isForMainFrame || !isEligibleForRewriteTransport(method, headers, decision.rewrittenUrl)) {
          return null
        }
        val sourceUrl =
          decision.outcome.sourceUrl.ifEmpty {
            resolveSourceUrl(topLevelPageUrl = topLevelPageUrl, headers = headers)
          }
        val cookiePolicy = thirdPartyCookiePolicy ?: { false }
        val transportRequest =
          SubresourceTransportRequest(
            rewrittenUrl = decision.rewrittenUrl,
            method = method,
            headers = headers,
            sourceUrl = sourceUrl,
            allowThirdPartyCookies = cookiePolicy,
            preConnectCheck = { hopUrl, hopSourceUrl, hopMethod ->
              TrackerDomainGuard.checkBeforeConnect(
                adBlockRuntime = adBlockRuntime,
                targetUrl = hopUrl,
                sourceUrl = hopSourceUrl,
                requestType = "other",
                method = hopMethod,
              )
            },
            evaluateRedirectHop = { hopUrl, hopHeaders ->
              if (redirectHopEvaluator != null) {
                redirectHopEvaluator(hopUrl, hopHeaders)
              } else {
                val hopTopLevel = topLevelPageUrl ?: sourceUrl.takeIf { it.isNotEmpty() }
                evaluateInterception(
                  adBlockRuntime = adBlockRuntime,
                  requestUrl = hopUrl,
                  isForMainFrame = false,
                  method = method,
                  headers = hopHeaders,
                  topLevelPageUrl = hopTopLevel,
                )
              }
            },
          )
        when (val result = transport.execute(transportRequest)) {
          is SubresourceTransportResult.Success -> result.response
          is SubresourceTransportResult.InterceptedRedirect -> result.response
          is SubresourceTransportResult.SecurityRejected -> result.failClosedResponse
          is SubresourceTransportResult.NetworkFailure -> result.failClosedResponse
        }
      }
    }
  }

  internal fun isEligibleForRewriteTransport(
    method: String?,
    headers: Map<String, String>?,
    url: String?,
  ): Boolean {
    if (!isHttpScheme(url)) return false
    val normalizedMethod = method?.trim()?.uppercase(Locale.US)?.ifEmpty { "GET" } ?: "GET"
    if (normalizedMethod != "GET" && normalizedMethod != "HEAD") {
      return false
    }
    val upgrade = RequestClassifier.findHeaderIgnoreCase(headers, "Upgrade")?.trim()
    if (upgrade.equals("websocket", ignoreCase = true)) {
      return false
    }
    if (RequestClassifier.findHeaderIgnoreCase(headers, "Sec-WebSocket-Key") != null) {
      return false
    }
    return true
  }

  /**
   * Policy-only blocking/surrogate check without executing rewrite network transport.
   * Returns `null` for both [RequestInterceptionDecision.Allow] and
   * [RequestInterceptionDecision.Rewrite].
   */
  fun shouldBlockRequest(
    adBlockRuntime: AdBlockRuntime?,
    request: WebResourceRequest?,
    topLevelPageUrl: String?,
  ): WebResourceResponse? {
    return when (
      val decision =
        evaluateInterception(
          adBlockRuntime = adBlockRuntime,
          request = request,
          topLevelPageUrl = topLevelPageUrl,
          includePartyClassification = false,
        )
    ) {
      is RequestInterceptionDecision.Block -> decision.response
      is RequestInterceptionDecision.Rewrite -> null
      is RequestInterceptionDecision.Allow -> null
    }
  }

  fun evaluateInterception(
    adBlockRuntime: AdBlockRuntime?,
    request: WebResourceRequest?,
    topLevelPageUrl: String?,
  ): RequestInterceptionDecision {
    return evaluateInterception(
      adBlockRuntime = adBlockRuntime,
      request = request,
      topLevelPageUrl = topLevelPageUrl,
      includePartyClassification = true,
    )
  }

  private fun evaluateInterception(
    adBlockRuntime: AdBlockRuntime?,
    request: WebResourceRequest?,
    topLevelPageUrl: String?,
    includePartyClassification: Boolean,
  ): RequestInterceptionDecision {
    val uri = request?.url ?: return RequestInterceptionDecision.Allow(null)
    return evaluateInterceptionInternal(
      adBlockRuntime = adBlockRuntime,
      requestUrl = uri.toString(),
      isForMainFrame = request.isForMainFrame,
      method = request.method,
      headers = request.requestHeaders,
      topLevelPageUrl = topLevelPageUrl,
      includePartyClassification = includePartyClassification,
    )
  }

  fun evaluateInterception(
    adBlockRuntime: AdBlockRuntime?,
    requestUrl: String?,
    isForMainFrame: Boolean,
    method: String? = "GET",
    headers: Map<String, String>? = null,
    topLevelPageUrl: String? = null,
  ): RequestInterceptionDecision {
    return evaluateInterceptionInternal(
      adBlockRuntime = adBlockRuntime,
      requestUrl = requestUrl,
      isForMainFrame = isForMainFrame,
      method = method,
      headers = headers,
      topLevelPageUrl = topLevelPageUrl,
      includePartyClassification = true,
    )
  }

  private fun evaluateInterceptionInternal(
    adBlockRuntime: AdBlockRuntime?,
    requestUrl: String?,
    isForMainFrame: Boolean,
    method: String?,
    headers: Map<String, String>?,
    topLevelPageUrl: String?,
    includePartyClassification: Boolean,
  ): RequestInterceptionDecision {
    val ctx =
      evaluateInternal(
        adBlockRuntime = adBlockRuntime,
        requestUrl = requestUrl,
        isForMainFrame = isForMainFrame,
        method = method,
        headers = headers,
        topLevelPageUrl = topLevelPageUrl,
        includePartyClassification = includePartyClassification,
      ) ?: return RequestInterceptionDecision.Allow(null)

    return resolveInterceptionDecision(
      decision = ctx.decision,
      originalUrl = ctx.normalizedUrl,
      requestType = ctx.requestType,
      sourceUrl = ctx.sourceUrl,
      partyRelationship = ctx.partyRelationship,
      requestHeaders = headers,
    )
  }

  @VisibleForTesting
  fun resolveInterceptionDecision(
    decision: AdBlockDecision,
    originalUrl: String,
    requestType: String,
    sourceUrl: String = "",
    partyRelationship: PartyRelationship = PartyRelationship.UNKNOWN,
    requestHeaders: Map<String, String>? = null,
  ): RequestInterceptionDecision {
    if (decision.matched) {
      var isSurrogate = false
      var response: WebResourceResponse? = null
      val redirectUri = decision.redirect
      if (!redirectUri.isNullOrEmpty()) {
        when (val surrogate = SurrogateResponseBuilder.buildFromDataUri(redirectUri, requestHeaders)) {
          is SurrogateBuildResult.Success -> {
            isSurrogate = true
            response = surrogate.response
          }
          is SurrogateBuildResult.Invalid -> Unit // Fail closed to safe blocked response below.
        }
      }
      val finalResponse = response ?: createBlockedResponse(requestType)
      val outcome =
        EvaluationOutcome(
          decision = decision,
          requestType = requestType,
          sourceUrl = sourceUrl,
          partyRelationship = partyRelationship,
          rewrittenUrl = null,
        )
      return RequestInterceptionDecision.Block(
        response = finalResponse,
        isSurrogate = isSurrogate,
        outcome = outcome,
      )
    }

    val validatedRewrite = resolveValidatedRewrite(originalUrl, decision)
    val outcome =
      EvaluationOutcome(
        decision = decision,
        requestType = requestType,
        sourceUrl = sourceUrl,
        partyRelationship = partyRelationship,
        rewrittenUrl = validatedRewrite?.url,
      )
    return if (validatedRewrite != null) {
      RequestInterceptionDecision.Rewrite(
        rewrittenUrl = validatedRewrite.url,
        removedParamCount = validatedRewrite.removedParamCount,
        outcome = outcome,
      )
    } else {
      RequestInterceptionDecision.Allow(outcome = outcome)
    }
  }

  internal fun resolveValidatedRewrite(
    originalUrl: String,
    decision: AdBlockDecision,
  ): UrlRewriteValidationResult.Rewritten? {
    if (decision.matched || decision.exceptionRule != null) {
      return null
    }
    val candidate = decision.rewrittenUrl ?: return null
    return UrlRewriteValidator.validate(originalUrl, candidate) as? UrlRewriteValidationResult.Rewritten
  }

  @VisibleForTesting
  fun buildBlockedOrSurrogateResponse(
    decision: AdBlockDecision,
    requestType: String,
    requestHeaders: Map<String, String>? = null,
  ): WebResourceResponse? {
    if (!decision.matched) {
      // Critical gate: `$redirect-rule` and normal `@@` exceptions can still populate
      // `decision.redirect` upstream; never serve a surrogate unless the engine blocked.
      return null
    }
    return when (
      val resolved =
        resolveInterceptionDecision(
          decision = decision,
          originalUrl = "",
          requestType = requestType,
          requestHeaders = requestHeaders,
        )
    ) {
      is RequestInterceptionDecision.Block -> resolved.response
      is RequestInterceptionDecision.Rewrite,
      is RequestInterceptionDecision.Allow -> null
    }
  }

  /**
   * Evaluates a request in pure Kotlin + [AdBlockRuntime] without touching [android.webkit] UI APIs.
   * Returns `null` when the request should bypass filtering (main-frame, non-HTTP(S), malformed,
   * policy-exempted, or uninitialized engine).
   */
  fun evaluateRequest(
    adBlockRuntime: AdBlockRuntime?,
    requestUrl: String?,
    isForMainFrame: Boolean,
    method: String? = "GET",
    headers: Map<String, String>? = null,
    topLevelPageUrl: String? = null,
  ): EvaluationOutcome? {
    val ctx =
      evaluateInternal(
        adBlockRuntime = adBlockRuntime,
        requestUrl = requestUrl,
        isForMainFrame = isForMainFrame,
        method = method,
        headers = headers,
        topLevelPageUrl = topLevelPageUrl,
        includePartyClassification = true,
      ) ?: return null
    val validatedRewrite = resolveValidatedRewrite(ctx.normalizedUrl, ctx.decision)
    return EvaluationOutcome(
      decision = ctx.decision,
      requestType = ctx.requestType,
      sourceUrl = ctx.sourceUrl,
      partyRelationship = ctx.partyRelationship,
      rewrittenUrl = validatedRewrite?.url,
    )
  }

  private fun evaluateInternal(
    adBlockRuntime: AdBlockRuntime?,
    requestUrl: String?,
    isForMainFrame: Boolean,
    method: String?,
    headers: Map<String, String>?,
    topLevelPageUrl: String?,
    includePartyClassification: Boolean,
  ): EvaluatedContext? {
    if (adBlockRuntime == null || !adBlockRuntime.globalEnabled || !adBlockRuntime.isInitialized) {
      return null
    }
    if (isForMainFrame) return null

    val url = requestUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val scheme = extractScheme(url) ?: return null
    if (scheme != "http" && scheme != "https" && scheme != "ws" && scheme != "wss") return null

    val effectiveSourceUrl =
      resolveSourceUrl(topLevelPageUrl = topLevelPageUrl, headers = headers)
    val policyTarget = effectiveSourceUrl.ifEmpty { url }
    val requestType =
      RequestClassifier.inferResourceType(
        isForMainFrame = false,
        url = url,
        headers = headers,
      )
    val normalizedMethod = method?.trim()?.takeIf { it.isNotEmpty() } ?: "GET"

    val party = RequestClassifier.classifyParty(url, effectiveSourceUrl, headers)
    val decision =
      if (requestType == "websocket") {
        evaluateWebSocketDecision(
          adBlockRuntime = adBlockRuntime,
          url = url,
          effectiveSourceUrl = effectiveSourceUrl,
          policyTarget = policyTarget,
          method = normalizedMethod,
          party = party,
        ) ?: return null
      } else if (effectiveSourceUrl.isNotEmpty()) {
        adBlockRuntime.tryCheckNetworkRequestWithPolicy(
          url = url,
          sourceUrl = effectiveSourceUrl,
          policyTarget = policyTarget,
          requestType = requestType,
          method = normalizedMethod,
        ) ?: return null
      } else {
        when (party) {
          PartyRelationship.THIRD_PARTY ->
            // Chromium Fetch Metadata confirmed cross-site (`Sec-Fetch-Site: cross-site`) despite
            // stripped Referer/Origin (e.g. `Referrer-Policy: no-referrer` or Service Workers).
            adBlockRuntime.tryCheckNetworkRequestWithPolicy(
              url = url,
              sourceUrl = "",
              policyTarget = policyTarget,
              requestType = requestType,
              method = normalizedMethod,
            ) ?: return null
          PartyRelationship.FIRST_PARTY ->
            adBlockRuntime.tryCheckNetworkRequestWithPolicy(
              url = url,
              sourceUrl = url,
              policyTarget = url,
              requestType = requestType,
              method = normalizedMethod,
            ) ?: return null
          PartyRelationship.UNKNOWN ->
            evaluateWithMissingSourceContext(
              adBlockRuntime = adBlockRuntime,
              url = url,
              policyTarget = policyTarget,
              requestType = requestType,
              method = normalizedMethod,
            ) ?: return null
        }
      }

    val effectiveParty = if (includePartyClassification) party else PartyRelationship.UNKNOWN
    return EvaluatedContext(
      normalizedUrl = url,
      decision = decision,
      requestType = requestType,
      sourceUrl = effectiveSourceUrl,
      partyRelationship = effectiveParty,
    )
  }

  private fun evaluateWebSocketDecision(
    adBlockRuntime: AdBlockRuntime,
    url: String,
    effectiveSourceUrl: String,
    policyTarget: String,
    method: String,
    party: PartyRelationship,
  ): AdBlockDecision? {
    if (effectiveSourceUrl.isNotEmpty()) {
      return adBlockRuntime.tryCheckWebSocketWithPolicy(
        url = url,
        sourceUrl = effectiveSourceUrl,
        policyTarget = policyTarget,
        method = method,
      )
    }
    return when (party) {
      PartyRelationship.THIRD_PARTY ->
        adBlockRuntime.tryCheckWebSocketWithPolicy(
          url = url,
          sourceUrl = "",
          policyTarget = policyTarget,
          method = method,
        )
      PartyRelationship.FIRST_PARTY ->
        adBlockRuntime.tryCheckWebSocketWithPolicy(
          url = url,
          sourceUrl = url,
          policyTarget = url,
          method = method,
        )
      PartyRelationship.UNKNOWN -> {
        val thirdPartyAssumed =
          adBlockRuntime.tryCheckWebSocketWithPolicy(
            url = url,
            sourceUrl = "",
            policyTarget = policyTarget,
            method = method,
          ) ?: return null
        if (!thirdPartyAssumed.matched) return thirdPartyAssumed
        val firstPartySameOrigin =
          adBlockRuntime.tryCheckWebSocketWithPolicy(
            url = url,
            sourceUrl = url,
            policyTarget = url,
            method = method,
          ) ?: return null
        if (firstPartySameOrigin.matched) thirdPartyAssumed else AdBlockDecision.NOT_MATCHED
      }
    }
  }

  /**
   * Upstream `adblock::request::Request::new` sets `is_third_party = true` whenever `source_url`
   * is empty or unparseable. When top-level page context, `Referer`/`Origin`, AND `Sec-Fetch-Site`
   * metadata are all absent/unknown, confirm that any block or `$removeparam` rewrite also holds
   * under first-party source context (`url`) so `$third-party`-only rules do not falsely fire while
   * unconditional rules still apply.
   */
  private fun evaluateWithMissingSourceContext(
    adBlockRuntime: AdBlockRuntime,
    url: String,
    policyTarget: String,
    requestType: String,
    method: String,
  ): AdBlockDecision? {
    val thirdPartyAssumed =
      adBlockRuntime.tryCheckNetworkRequestWithPolicy(
        url = url,
        sourceUrl = "",
        policyTarget = policyTarget,
        requestType = requestType,
        method = method,
      ) ?: return null
    if (!thirdPartyAssumed.matched && thirdPartyAssumed.rewrittenUrl.isNullOrEmpty()) {
      return thirdPartyAssumed
    }
    val firstPartySameOrigin =
      adBlockRuntime.tryCheckNetworkRequestRaw(
        url = url,
        sourceUrl = url,
        requestType = requestType,
        method = method,
      ) ?: return null

    if (thirdPartyAssumed.matched) {
      return if (firstPartySameOrigin.matched) {
        thirdPartyAssumed
      } else if (
        !firstPartySameOrigin.rewrittenUrl.isNullOrEmpty() &&
          firstPartySameOrigin.exceptionRule == null
      ) {
        firstPartySameOrigin
      } else {
        AdBlockDecision.NOT_MATCHED
      }
    }

    return if (
      !firstPartySameOrigin.matched &&
        firstPartySameOrigin.exceptionRule == null &&
        !firstPartySameOrigin.rewrittenUrl.isNullOrEmpty()
    ) {
      thirdPartyAssumed.copy(rewrittenUrl = firstPartySameOrigin.rewrittenUrl)
    } else {
      thirdPartyAssumed.copy(rewrittenUrl = null)
    }
  }

  fun createBlockedResponse(requestType: String): WebResourceResponse {
    if (requestType == "websocket") {
      return WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Forbidden",
        BLOCKED_RESPONSE_HEADERS,
        ByteArrayInputStream(EMPTY_BYTES),
      )
    }
    val mimeType =
      when (requestType) {
        "script" -> "application/javascript"
        "stylesheet" -> "text/css"
        "subdocument", "document" -> "text/html"
        else -> "text/plain"
      }
    return WebResourceResponse(
      mimeType,
      "UTF-8",
      200,
      "OK",
      BLOCKED_RESPONSE_HEADERS,
      ByteArrayInputStream(EMPTY_BYTES),
    )
  }

  @VisibleForTesting
  fun resolveSourceUrl(
    topLevelPageUrl: String?,
    headers: Map<String, String>?,
  ): String {
    val top = topLevelPageUrl?.trim()
    if (!top.isNullOrEmpty() && isValidHttpSource(top)) {
      return top
    }
    val referer = RequestClassifier.findHeaderIgnoreCase(headers, "Referer")?.trim()
    if (!referer.isNullOrEmpty() && isValidHttpSource(referer)) {
      return referer
    }
    val origin = RequestClassifier.findHeaderIgnoreCase(headers, "Origin")?.trim()
    if (!origin.isNullOrEmpty() && isValidHttpSource(origin)) {
      return origin
    }
    return ""
  }

  internal fun isHttpScheme(url: String?): Boolean {
    val scheme = extractScheme(url ?: return false) ?: return false
    return scheme == "http" || scheme == "https"
  }

  private fun isValidHttpSource(url: String): Boolean {
    return isHttpScheme(url) && RequestClassifier.extractNormalizedHost(url) != null
  }

  private fun extractScheme(url: String): String? {
    val idx = url.indexOf("://")
    if (idx <= 0) return null
    return url.substring(0, idx).lowercase(Locale.US)
  }
}
