package com.example.engine.security

import android.webkit.WebViewClient
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class HttpsUpgradeMode {
  STANDARD,
  HTTPS_ONLY,
}

enum class HttpsOnlyBlockReason {
  CONNECTION_UNAVAILABLE,
  DOWNGRADE_REDIRECT,
}

data class HttpsOnlyWarningInfo(
  val tabId: String,
  val originalHttpUrl: String,
  val upgradedHttpsUrl: String,
  val host: String,
  val reason: HttpsOnlyBlockReason,
)

sealed class AppNavigationDecision {
  data class Allow(val url: String) : AppNavigationDecision()
  data class UpgradeToHttps(
    val upgradedUrl: String,
    val originalHttpUrl: String,
  ) : AppNavigationDecision()
}

sealed class PageNavigationDecision {
  data object ContinueNormal : PageNavigationDecision()
  data class RedirectToHttps(
    val upgradedUrl: String,
    val originalHttpUrl: String,
  ) : PageNavigationDecision()
  data class BlockAndWarnHttpsOnly(val warning: HttpsOnlyWarningInfo) : PageNavigationDecision()
}

sealed class NavigationErrorDecision {
  data object ReportNormalError : NavigationErrorDecision()
  data class FallbackToHttp(val httpUrl: String) : NavigationErrorDecision()
  data class ShowHttpsOnlyWarning(val warning: HttpsOnlyWarningInfo) : NavigationErrorDecision()
}

/**
 * Manages HTTPS-first navigation upgrades, local/private host exclusions,
 * redirect-downgrade loop prevention, and tab/session-scoped HTTP fallback grants.
 *
 * Designed without Android Context or DNS calls so host classification and state
 * transitions execute deterministically in JVM unit tests and WebView callbacks.
 */
class HttpsUpgradeManager(
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  private data class PendingUpgrade(
    val originalHttpUrl: String,
    val upgradedHttpsUrl: String,
    val hostKey: String,
    val modeWhenInitiated: HttpsUpgradeMode,
    @Volatile var hadSslCertError: Boolean = false,
    val createdAtMs: Long,
  )

  private data class HttpSessionGrant(
    val hostKey: String,
    val grantedAtMs: Long,
  )

  private val pendingUpgradesByTab = ConcurrentHashMap<String, PendingUpgrade>()
  private val sessionGrantsByTab = ConcurrentHashMap<String, ConcurrentHashMap<String, HttpSessionGrant>>()
  private val downgradeAttemptTimestampsByTab = ConcurrentHashMap<String, MutableMap<String, Long>>()

  fun evaluateAppNavigation(
    tabId: String,
    url: String,
    mode: HttpsUpgradeMode,
    method: String = "GET",
  ): AppNavigationDecision {
    val parsed = parseHttpUrl(url) ?: return AppNavigationDecision.Allow(url)

    if (!method.equals("GET", ignoreCase = true)) {
      return AppNavigationDecision.Allow(url)
    }

    if (parsed.scheme == "https") {
      val currentPending = pendingUpgradesByTab[tabId]
      if (currentPending != null && currentPending.hostKey != parsed.hostKey) {
        pendingUpgradesByTab.remove(tabId)
      }
      return AppNavigationDecision.Allow(url)
    }

    if (isExcludedHost(parsed.host)) {
      pendingUpgradesByTab.remove(tabId)
      return AppNavigationDecision.Allow(url)
    }

    if (hasSessionGrant(tabId, parsed.hostKey)) {
      pendingUpgradesByTab.remove(tabId)
      return AppNavigationDecision.Allow(url)
    }

    val upgradedUrl = buildHttpsUrl(url, parsed)
    pendingUpgradesByTab[tabId] =
      PendingUpgrade(
        originalHttpUrl = url,
        upgradedHttpsUrl = upgradedUrl,
        hostKey = parsed.hostKey,
        modeWhenInitiated = mode,
        createdAtMs = clockMs(),
      )
    return AppNavigationDecision.UpgradeToHttps(
      upgradedUrl = upgradedUrl,
      originalHttpUrl = url,
    )
  }

  fun evaluatePageNavigation(
    tabId: String,
    url: String,
    isForMainFrame: Boolean,
    isRedirect: Boolean,
    method: String,
    mode: HttpsUpgradeMode,
    sourceUrl: String? = null,
  ): PageNavigationDecision {
    if (!isForMainFrame) {
      return PageNavigationDecision.ContinueNormal
    }

    val parsed = parseHttpUrl(url) ?: return PageNavigationDecision.ContinueNormal

    if (!method.equals("GET", ignoreCase = true)) {
      if (isRedirect &&
        mode == HttpsUpgradeMode.HTTPS_ONLY &&
        parsed.scheme == "http" &&
        !isExcludedHost(parsed.host) &&
        !hasSessionGrant(tabId, parsed.hostKey)
      ) {
        val now = clockMs()
        val activePending = pendingUpgradesByTab[tabId]
        val sourceIsHttps = sourceUrl != null && parseHttpUrl(sourceUrl)?.scheme == "https"
        val isDowngrade =
          (activePending != null && activePending.hostKey == parsed.hostKey) ||
            isRecentDowngradeRedirect(tabId, parsed.hostKey, now) ||
            sourceIsHttps
        if (isDowngrade) {
          val pending = pendingUpgradesByTab.remove(tabId)
          return PageNavigationDecision.BlockAndWarnHttpsOnly(
            HttpsOnlyWarningInfo(
              tabId = tabId,
              originalHttpUrl = url,
              upgradedHttpsUrl = pending?.upgradedHttpsUrl ?: buildHttpsUrl(url, parsed),
              host = parsed.host,
              reason = HttpsOnlyBlockReason.DOWNGRADE_REDIRECT,
            )
          )
        }
      }
      return PageNavigationDecision.ContinueNormal
    }

    if (parsed.scheme == "https") {
      val existing = pendingUpgradesByTab[tabId]
      if (existing != null && existing.hostKey != parsed.hostKey) {
        pendingUpgradesByTab.remove(tabId)
      }
      return PageNavigationDecision.ContinueNormal
    }

    // Scheme is "http"
    if (isExcludedHost(parsed.host)) {
      pendingUpgradesByTab.remove(tabId)
      return PageNavigationDecision.ContinueNormal
    }

    if (hasSessionGrant(tabId, parsed.hostKey)) {
      pendingUpgradesByTab.remove(tabId)
      return PageNavigationDecision.ContinueNormal
    }

    val activePending = pendingUpgradesByTab[tabId]
    val now = clockMs()
    val recentRedirectForHost = isRecentDowngradeRedirect(tabId, parsed.hostKey, now)

    val isDowngradeFromUpgrade =
      activePending != null &&
        activePending.hostKey == parsed.hostKey &&
        (isRedirect || recentRedirectForHost || samePathTarget(activePending.originalHttpUrl, url))

    if (isDowngradeFromUpgrade) {
      val pending = activePending!!
      pendingUpgradesByTab.remove(tabId)
      if (pending.hadSslCertError) {
        // Never downgrade back to HTTP after an SSL certificate error occurred.
        return PageNavigationDecision.BlockAndWarnHttpsOnly(
          HttpsOnlyWarningInfo(
            tabId = tabId,
            originalHttpUrl = url,
            upgradedHttpsUrl = pending.upgradedHttpsUrl,
            host = parsed.host,
            reason = HttpsOnlyBlockReason.DOWNGRADE_REDIRECT,
          )
        )
      }

      return when (mode) {
        HttpsUpgradeMode.STANDARD -> {
          grantHttpSessionAccess(tabId, parsed.hostKey)
          PageNavigationDecision.ContinueNormal
        }
        HttpsUpgradeMode.HTTPS_ONLY -> {
          PageNavigationDecision.BlockAndWarnHttpsOnly(
            HttpsOnlyWarningInfo(
              tabId = tabId,
              originalHttpUrl = url,
              upgradedHttpsUrl = pending.upgradedHttpsUrl,
              host = parsed.host,
              reason = HttpsOnlyBlockReason.DOWNGRADE_REDIRECT,
            )
          )
        }
      }
    }

    // Even without an activePending (for instance, server on an already-HTTPS page redirected to http://),
    // track redirect loops when isRedirect == true on a repeated downgrade attempt.
    if (isRedirect && recentRedirectForHost) {
      return when (mode) {
        HttpsUpgradeMode.STANDARD -> {
          grantHttpSessionAccess(tabId, parsed.hostKey)
          PageNavigationDecision.ContinueNormal
        }
        HttpsUpgradeMode.HTTPS_ONLY -> {
          PageNavigationDecision.BlockAndWarnHttpsOnly(
            HttpsOnlyWarningInfo(
              tabId = tabId,
              originalHttpUrl = url,
              upgradedHttpsUrl = buildHttpsUrl(url, parsed),
              host = parsed.host,
              reason = HttpsOnlyBlockReason.DOWNGRADE_REDIRECT,
            )
          )
        }
      }
    }

    val upgradedUrl = buildHttpsUrl(url, parsed)
    recordDowngradeWatch(tabId, parsed.hostKey, now)
    pendingUpgradesByTab[tabId] =
      PendingUpgrade(
        originalHttpUrl = url,
        upgradedHttpsUrl = upgradedUrl,
        hostKey = parsed.hostKey,
        modeWhenInitiated = mode,
        createdAtMs = now,
      )
    return PageNavigationDecision.RedirectToHttps(
      upgradedUrl = upgradedUrl,
      originalHttpUrl = url,
    )
  }

  fun markSslErrorOccurred(tabId: String, failingUrl: String?) {
    val pending = pendingUpgradesByTab[tabId] ?: return
    val failingHostKey = failingUrl?.let { parseHttpUrl(it)?.hostKey }
    if (failingHostKey == null || failingHostKey == pending.hostKey) {
      pending.hadSslCertError = true
    }
  }

  fun onMainFramePageCommitted(tabId: String, url: String) {
    val parsed = parseHttpUrl(url) ?: return
    val pending = pendingUpgradesByTab[tabId]
    if (pending != null && parsed.scheme == "https" && pending.hostKey == parsed.hostKey && !pending.hadSslCertError) {
      pendingUpgradesByTab.remove(tabId)
    }
  }

  fun onReceivedMainFrameError(
    tabId: String,
    failingUrl: String?,
    errorCode: Int,
    mode: HttpsUpgradeMode,
  ): NavigationErrorDecision {
    val pending = pendingUpgradesByTab[tabId] ?: return NavigationErrorDecision.ReportNormalError
    val failingParsed = failingUrl?.let(::parseHttpUrl)
    if (failingParsed != null && failingParsed.hostKey != pending.hostKey) {
      return NavigationErrorDecision.ReportNormalError
    }
    if (failingParsed != null && failingParsed.scheme != "https") {
      return NavigationErrorDecision.ReportNormalError
    }

    if (pending.hadSslCertError) {
      pendingUpgradesByTab.remove(tabId)
      return NavigationErrorDecision.ReportNormalError
    }

    if (!isHttpsTransportUnavailableError(errorCode)) {
      pendingUpgradesByTab.remove(tabId)
      return NavigationErrorDecision.ReportNormalError
    }

    pendingUpgradesByTab.remove(tabId)
    return NavigationErrorDecision.ShowHttpsOnlyWarning(
      HttpsOnlyWarningInfo(
        tabId = tabId,
        originalHttpUrl = pending.originalHttpUrl,
        upgradedHttpsUrl = pending.upgradedHttpsUrl,
        host = failingParsed?.host ?: extractHostFromKey(pending.hostKey),
        reason = HttpsOnlyBlockReason.CONNECTION_UNAVAILABLE,
      )
    )
  }

  fun allowHttpForTabSession(tabId: String, httpUrl: String): String {
    val parsed = parseHttpUrl(httpUrl) ?: return httpUrl
    pendingUpgradesByTab.remove(tabId)
    grantHttpSessionAccess(tabId, parsed.hostKey)
    return httpUrl
  }

  fun hasSessionGrantForUrl(tabId: String, url: String): Boolean {
    val parsed = parseHttpUrl(url) ?: return false
    return hasSessionGrant(tabId, parsed.hostKey)
  }

  fun clearTab(tabId: String) {
    pendingUpgradesByTab.remove(tabId)
    sessionGrantsByTab.remove(tabId)
    downgradeAttemptTimestampsByTab.remove(tabId)
  }

  fun clearAll() {
    pendingUpgradesByTab.clear()
    sessionGrantsByTab.clear()
    downgradeAttemptTimestampsByTab.clear()
  }

  private fun grantHttpSessionAccess(tabId: String, hostKey: String) {
    val tabGrants = sessionGrantsByTab.computeIfAbsent(tabId) { ConcurrentHashMap() }
    tabGrants[hostKey] = HttpSessionGrant(hostKey = hostKey, grantedAtMs = clockMs())
  }

  private fun hasSessionGrant(tabId: String, hostKey: String): Boolean {
    return sessionGrantsByTab[tabId]?.containsKey(hostKey) == true
  }

  private fun recordDowngradeWatch(tabId: String, hostKey: String, nowMs: Long) {
    val map = downgradeAttemptTimestampsByTab.computeIfAbsent(tabId) { ConcurrentHashMap() }
    map[hostKey] = nowMs
  }

  private fun isRecentDowngradeRedirect(tabId: String, hostKey: String, nowMs: Long): Boolean {
    val prev = downgradeAttemptTimestampsByTab[tabId]?.get(hostKey) ?: return false
    return (nowMs - prev) in 0..REDIRECT_LOOP_WINDOW_MS
  }

  private data class ParsedHttpUrl(
    val scheme: String,
    val host: String,
    val rawAuthority: String,
    val port: Int,
    val hostKey: String,
  )

  companion object {
    private const val REDIRECT_LOOP_WINDOW_MS = 10_000L

    internal fun isHttpsTransportUnavailableError(errorCode: Int): Boolean {
      return errorCode == WebViewClient.ERROR_CONNECT ||
        errorCode == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE ||
        errorCode == WebViewClient.ERROR_TIMEOUT ||
        errorCode == WebViewClient.ERROR_IO
    }

    internal fun buildHttpsUrl(originalUrl: String): String {
      val parsed = parseHttpUrl(originalUrl) ?: return originalUrl
      return if (parsed.scheme == "https") originalUrl else buildHttpsUrl(originalUrl, parsed)
    }

    private fun buildHttpsUrl(originalUrl: String, parsed: ParsedHttpUrl): String {
      val afterSchemeIdx = originalUrl.indexOf("://")
      if (afterSchemeIdx < 0) return originalUrl
      val rest = originalUrl.substring(afterSchemeIdx + 3)

      // Strip explicit default HTTP port :80 from authority if present.
      val authorityEnd = findAuthorityEnd(rest)
      val authority = rest.substring(0, authorityEnd)
      val tail = rest.substring(authorityEnd)
      val cleanedAuthority =
        if (parsed.port == 80 && authority.endsWith(":80")) {
          authority.dropLast(3)
        } else {
          authority
        }
      return "https://$cleanedAuthority$tail"
    }

    private fun findAuthorityEnd(restAfterScheme: String): Int {
      for (i in restAfterScheme.indices) {
        val c = restAfterScheme[i]
        if (c == '/' || c == '?' || c == '#') return i
      }
      return restAfterScheme.length
    }

    private fun samePathTarget(a: String, b: String): Boolean {
      return a.substringAfter("://").substringBefore('#') ==
        b.substringAfter("://").substringBefore('#')
    }

    private fun extractHostFromKey(hostKey: String): String {
      return if (hostKey.startsWith("[")) {
        hostKey.substringBefore("]") + "]"
      } else {
        hostKey.substringBefore(":")
      }
    }

    private fun parseHttpUrl(url: String): ParsedHttpUrl? {
      val trimmed = url.trim()
      val schemeEnd = trimmed.indexOf("://")
      if (schemeEnd <= 0) return null
      val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.ROOT)
      if (scheme != "http" && scheme != "https") return null

      val rest = trimmed.substring(schemeEnd + 3)
      val authorityEnd = findAuthorityEnd(rest)
      val rawAuthority = rest.substring(0, authorityEnd)
      if (rawAuthority.isEmpty()) return null

      // Strip optional userinfo (`user:pass@`) cleanly
      val hostPortPart = rawAuthority.substringAfterLast('@')
      if (hostPortPart.isEmpty()) return null

      var host: String
      var port = -1
      if (hostPortPart.startsWith("[")) {
        val closeBracket = hostPortPart.indexOf(']')
        if (closeBracket <= 1) return null
        host = hostPortPart.substring(0, closeBracket + 1).lowercase(Locale.ROOT)
        val afterBracket = hostPortPart.substring(closeBracket + 1)
        if (afterBracket.startsWith(":")) {
          port = afterBracket.substring(1).toIntOrNull() ?: return null
        } else if (afterBracket.isNotEmpty()) {
          return null
        }
      } else {
        val colonIdx = hostPortPart.indexOf(':')
        if (colonIdx >= 0) {
          host = hostPortPart.substring(0, colonIdx).lowercase(Locale.ROOT)
          port = hostPortPart.substring(colonIdx + 1).toIntOrNull() ?: return null
        } else {
          host = hostPortPart.lowercase(Locale.ROOT)
        }
      }

      if (host.isEmpty()) return null
      // Normalize URI host validation as a sanity check when well-formed
      val effectiveCustomPort =
        when {
          port <= 0 -> null
          scheme == "http" && port == 80 -> null
          scheme == "https" && port == 443 -> null
          else -> port
        }
      val normalizedHost = host.trimEnd('.')
      val hostKey =
        if (effectiveCustomPort != null) "$normalizedHost:$effectiveCustomPort" else normalizedHost

      return ParsedHttpUrl(
        scheme = scheme,
        host = normalizedHost,
        rawAuthority = rawAuthority,
        port = port,
        hostKey = hostKey,
      )
    }

    internal fun isExcludedHost(rawHost: String): Boolean {
      val host = rawHost.trim().trimEnd('.').lowercase(Locale.ROOT)
      if (host.isEmpty()) return true
      if (host == "localhost" || host.endsWith(".localhost")) return true

      // Bracketed or bare IPv6 literal
      val ipv6Candidate =
        if (host.startsWith("[") && host.endsWith("]")) {
          host.substring(1, host.length - 1)
        } else {
          host
        }
      if (ipv6Candidate.contains(':')) {
        val withoutZone = ipv6Candidate.substringBefore('%')
        val ipv6Bytes = parseIpv6Bytes(withoutZone) ?: return true
        return isExcludedIpv6Bytes(ipv6Bytes)
      }

      // Dotted IPv4 literal
      val ipv4 = parseIpv4Octets(host)
      if (ipv4 != null) {
        return isExcludedIpv4Octets(ipv4)
      }

      return false
    }

    private fun parseIpv4Octets(host: String): IntArray? {
      val parts = host.split('.')
      if (parts.size != 4) return null
      val octets = IntArray(4)
      for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        val value = part.toIntOrNull() ?: return null
        if (value !in 0..255) return null
        octets[i] = value
      }
      return octets
    }

    private fun isExcludedIpv4Octets(octets: IntArray): Boolean {
      val b0 = octets[0]
      val b1 = octets[1]
      return when {
        b0 == 0 -> true // 0.0.0.0/8 unspecified
        b0 == 10 -> true // 10.0.0.0/8 private
        b0 == 127 -> true // 127.0.0.0/8 loopback
        b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12 private
        b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 private
        b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local
        else -> false
      }
    }

    private fun parseIpv6Bytes(address: String): ByteArray? {
      if (address.isEmpty()) return null
      // Handle optional embedded IPv4 suffix like ::ffff:127.0.0.1
      var normalized = address
      var embeddedIpv4: IntArray? = null
      val lastColon = normalized.lastIndexOf(':')
      if (lastColon >= 0 && normalized.indexOf('.', startIndex = lastColon) > 0) {
        val v4Part = normalized.substring(lastColon + 1)
        embeddedIpv4 = parseIpv4Octets(v4Part) ?: return null
        normalized = normalized.substring(0, lastColon)
        if (normalized.endsWith(":")) {
          // keep trailing :: intact e.g. "::127.0.0.1" -> "::"
        }
      }

      val totalGroupsExpected = if (embeddedIpv4 != null) 6 else 8
      val doubleColonIndex = normalized.indexOf("::")
      val groups = IntArray(totalGroupsExpected)

      if (doubleColonIndex >= 0) {
        if (normalized.indexOf("::", doubleColonIndex + 2) >= 0) return null
        val leftStr = normalized.substring(0, doubleColonIndex)
        val rightStr = normalized.substring(doubleColonIndex + 2)
        val leftParts = if (leftStr.isEmpty()) emptyList() else leftStr.split(':')
        val rightParts = if (rightStr.isEmpty()) emptyList() else rightStr.split(':')
        val zeroFillCount = totalGroupsExpected - leftParts.size - rightParts.size
        if (zeroFillCount < 1) return null

        var cursor = 0
        for (part in leftParts) {
          groups[cursor++] = parseHexGroup(part) ?: return null
        }
        cursor += zeroFillCount
        for (part in rightParts) {
          groups[cursor++] = parseHexGroup(part) ?: return null
        }
      } else {
        val parts = normalized.split(':')
        if (parts.size != totalGroupsExpected) return null
        for (i in parts.indices) {
          groups[i] = parseHexGroup(parts[i]) ?: return null
        }
      }

      val result = ByteArray(16)
      for (i in 0 until totalGroupsExpected) {
        result[i * 2] = ((groups[i] ushr 8) and 0xFF).toByte()
        result[i * 2 + 1] = (groups[i] and 0xFF).toByte()
      }
      if (embeddedIpv4 != null) {
        result[12] = embeddedIpv4[0].toByte()
        result[13] = embeddedIpv4[1].toByte()
        result[14] = embeddedIpv4[2].toByte()
        result[15] = embeddedIpv4[3].toByte()
      }
      return result
    }

    private fun parseHexGroup(part: String): Int? {
      if (part.isEmpty() || part.length > 4) return null
      return part.toIntOrNull(16)?.takeIf { it in 0..0xFFFF }
    }

    private fun isExcludedIpv6Bytes(bytes: ByteArray): Boolean {
      if (bytes.size != 16) return true
      val allFirst15Zero = (0 until 15).all { bytes[it].toInt() == 0 }
      val b15 = bytes[15].toInt() and 0xFF
      if (allFirst15Zero && (b15 == 0 || b15 == 1)) {
        // :: unspecified or ::1 loopback
        return true
      }

      val b0 = bytes[0].toInt() and 0xFF
      val b1 = bytes[1].toInt() and 0xFF
      // fc00::/7 (Unique Local Address fc00:: .. fdff::)
      if ((b0 and 0xFE) == 0xFC) return true
      // fe80::/10 (Link-Local fe80:: .. febf::)
      if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true

      // IPv4-mapped IPv6 ::ffff:a.b.c.d
      val isIpv4Mapped =
        (0 until 10).all { bytes[it].toInt() == 0 } &&
          (bytes[10].toInt() and 0xFF) == 0xFF &&
          (bytes[11].toInt() and 0xFF) == 0xFF
      if (isIpv4Mapped) {
        val mappedV4 =
          intArrayOf(
            bytes[12].toInt() and 0xFF,
            bytes[13].toInt() and 0xFF,
            bytes[14].toInt() and 0xFF,
            bytes[15].toInt() and 0xFF,
          )
        return isExcludedIpv4Octets(mappedV4)
      }
      return false
    }

    /** Utility for normalizing URI host checks with standard URI parser fallback. */
    @Suppress("unused")
    private fun tryParseHostWithUri(url: String): String? {
      return try {
        URI(url).host
      } catch (_: Exception) {
        null
      }
    }
  }
}
