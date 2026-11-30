package com.example.engine.adblock

data class TrackerDomainCheckResult(
  val blocked: Boolean,
  val normalizedHost: String? = null,
  val matchedFilter: String? = null,
  val reason: String? = null,
)

/**
 * Pre-resolution tracker domain gate evaluated **before** opening a TCP/HTTPS socket (`URL.openConnection()`)
 * in [HttpUrlConnectionSubresourceTransport] and before establishing WebSocket or top-level
 * connections through [AdBlockRuntime].
 *
 * When a URL or redirect hop targets a known tracker domain matched by the active filter engine,
 * this guard rejects the connection before OS `getaddrinfo()` / DNS resolution occurs.
 */
object TrackerDomainGuard {
  fun checkBeforeConnect(
    adBlockRuntime: AdBlockRuntime?,
    targetUrl: String,
    sourceUrl: String = "",
    requestType: String = "other",
    method: String = "GET",
  ): TrackerDomainCheckResult {
    val host =
      RequestClassifier.extractNormalizedHostSupportingWebSocket(targetUrl)
        ?: return TrackerDomainCheckResult(
          blocked = true,
          normalizedHost = null,
          reason = "Invalid or missing target hostname",
        )

    val runtime = adBlockRuntime ?: return TrackerDomainCheckResult(blocked = false, normalizedHost = host)
    if (!runtime.globalEnabled || !runtime.dnsTrackerProtectionEnabled || !runtime.isInitialized) {
      return TrackerDomainCheckResult(blocked = false, normalizedHost = host)
    }

    val policyTarget = sourceUrl.takeIf { it.isNotBlank() } ?: targetUrl
    val decision =
      if (requestType == "websocket") {
        runtime.tryCheckWebSocketWithPolicy(
          url = targetUrl,
          sourceUrl = sourceUrl,
          policyTarget = policyTarget,
          method = method,
        )
      } else {
        runtime.tryCheckNetworkRequestWithPolicy(
          url = targetUrl,
          sourceUrl = sourceUrl,
          policyTarget = policyTarget,
          requestType = requestType,
          method = method,
        )
      }

    return if (decision != null && decision.matched) {
      TrackerDomainCheckResult(
        blocked = true,
        normalizedHost = host,
        matchedFilter = decision.matchedFilter,
        reason = "Blocked tracker domain before DNS resolution: $host",
      )
    } else {
      TrackerDomainCheckResult(blocked = false, normalizedHost = host)
    }
  }
}
