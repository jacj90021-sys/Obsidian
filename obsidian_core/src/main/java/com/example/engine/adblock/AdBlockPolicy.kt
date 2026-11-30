package com.example.engine.adblock

import java.net.IDN
import java.net.InetAddress
import java.util.Locale

enum class ProtectionDisableReason {
  NONE,
  GLOBAL_DISABLED,
  SITE_EXCEPTION,
}

data class SiteProtectionStatus(
  val effectiveEnabled: Boolean,
  val normalizedHost: String?,
  val reason: ProtectionDisableReason,
  val matchedPolicyHost: String? = null,
)

data class AdBlockPolicySnapshot(
  val globalEnabled: Boolean = true,
  val sitePolicies: Map<String, Boolean> = emptyMap(),
  val version: Long = 0L,
)

/**
 * Canonical normalization and resolution rules for global and per-site AdBlock protection.
 *
 * Per-site policy model (**Hostname + Subdomains, most-specific match wins**):
 * - Storing a policy for hostname `example.com` matches `example.com` and any subdomain
 *   (`www.example.com`, `m.example.com`, `a.b.example.com`) strictly at dot boundaries.
 * - Sibling or lookalike domains (`badexample.com`, `example.com.attacker.org`) never match.
 * - Bare public suffixes (`com`, `co.uk`, `github.io`) are rejected during normalization so a
 *   policy cannot accidentally disable protection for an entire TLD or hosting suffix.
 * - IPv4 and canonical IPv6 literals require exact IP equality and do not suffix-match.
 * - URL paths, query strings, fragments, userinfo, and ports are stripped on normalization.
 * - Global protection takes precedence: when `globalEnabled == false`, protection is disabled
 *   for every site regardless of site-specific rules.
 */
object AdBlockPolicy {
  private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")
  private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
  private val HOST_LABEL_REGEX = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")

  /**
   * Normalizes an `http://`/`https://` URL or bare hostname into a canonical lowercase ASCII
   * (Punycode) hostname or IP string suitable for policy persistence and lookup.
   *
   * Returns `null` for blank inputs, unsupported schemes (`ftp:`, `javascript:`, `file:`, `about:`,
   * `data:`, etc.), wildcards (`*`), malformed hosts, bare public suffixes (`com`, `co.uk`), or
   * un-schemed inputs containing paths/queries/fragments.
   */
  fun normalizeTargetHost(rawInput: String?): String? {
    if (rawInput.isNullOrBlank()) return null
    val trimmed = rawInput.trim()
    if (trimmed.length > 512) return null
    for (ch in trimmed) {
      if (ch <= ' ' || ch == '\\' || ch == '*') return null
    }

    val rawHost =
      if (trimmed.contains("://")) {
        RequestClassifier.extractNormalizedHost(trimmed) ?: return null
      } else {
        // Reject unsupported scheme URIs without `//` (e.g. `javascript:alert(1)`, `about:blank`)
        // as well as paths, queries, fragments, and credentials in un-schemed input unless valid IPv6.
        if (trimmed.contains('/') || trimmed.contains('?') || trimmed.contains('#') || trimmed.contains('@')) {
          return null
        }
        val bracketedIpv6 =
          if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
            trimmed.substring(1, trimmed.length - 1)
          } else {
            null
          }
        val candidate =
          if (bracketedIpv6 != null) {
            bracketedIpv6
          } else if (trimmed.contains(':')) {
            // Allow bare valid IPv6 literals, but reject scheme:opaque or host:port strings
            normalizeIpLiteral(trimmed) ?: return null
          } else if (SCHEME_PREFIX_REGEX.matches(trimmed)) {
            return null
          } else {
            trimmed
          }
        normalizeBareHost(candidate) ?: return null
      }

    val canonical = normalizeIpLiteral(rawHost) ?: rawHost
    if (normalizeIpLiteral(canonical) != null) {
      return canonical
    }
    if (canonical == "localhost" || canonical.endsWith(".localhost")) {
      return canonical
    }
    if (!canonical.contains('.')) {
      return null
    }
    // Reject bare public suffixes like `com` or `co.uk`, and require valid domain syntax.
    return if (RequestClassifier.extractRegistrableDomain(canonical) != null) canonical else null
  }

  /**
   * Resolves effective AdBlock protection for [urlOrHost] against [snapshot].
   */
  fun resolveProtection(
    urlOrHost: String?,
    snapshot: AdBlockPolicySnapshot,
  ): SiteProtectionStatus {
    val host = normalizeTargetHost(urlOrHost)
    if (!snapshot.globalEnabled) {
      return SiteProtectionStatus(
        effectiveEnabled = false,
        normalizedHost = host,
        reason = ProtectionDisableReason.GLOBAL_DISABLED,
        matchedPolicyHost = null,
      )
    }
    if (host == null || snapshot.sitePolicies.isEmpty()) {
      return SiteProtectionStatus(
        effectiveEnabled = true,
        normalizedHost = host,
        reason = ProtectionDisableReason.NONE,
        matchedPolicyHost = null,
      )
    }

    // Exact match for IP literals or single-label localhost
    if (normalizeIpLiteral(host) != null || !host.contains('.')) {
      val explicit = snapshot.sitePolicies[host]
      return if (explicit == false) {
        SiteProtectionStatus(
          effectiveEnabled = false,
          normalizedHost = host,
          reason = ProtectionDisableReason.SITE_EXCEPTION,
          matchedPolicyHost = host,
        )
      } else {
        SiteProtectionStatus(
          effectiveEnabled = true,
          normalizedHost = host,
          reason = ProtectionDisableReason.NONE,
          matchedPolicyHost = if (explicit == true) host else null,
        )
      }
    }

    // Walk exact hostname then parent subdomains at dot boundaries down to two labels (eTLD+1/2).
    val labels = host.split('.')
    for (i in 0 until labels.size - 1) {
      val candidate = labels.subList(i, labels.size).joinToString(".")
      val policyEnabled = snapshot.sitePolicies[candidate]
      if (policyEnabled != null) {
        return if (!policyEnabled) {
          SiteProtectionStatus(
            effectiveEnabled = false,
            normalizedHost = host,
            reason = ProtectionDisableReason.SITE_EXCEPTION,
            matchedPolicyHost = candidate,
          )
        } else {
          SiteProtectionStatus(
            effectiveEnabled = true,
            normalizedHost = host,
            reason = ProtectionDisableReason.NONE,
            matchedPolicyHost = candidate,
          )
        }
      }
    }

    return SiteProtectionStatus(
      effectiveEnabled = true,
      normalizedHost = host,
      reason = ProtectionDisableReason.NONE,
      matchedPolicyHost = null,
    )
  }

  private fun normalizeBareHost(raw: String): String? {
    val stripped = raw.trimEnd('.')
    if (stripped.isEmpty()) return null
    normalizeIpLiteral(stripped)?.let { return it }

    val asciiHost =
      if (stripped.any { it.code > 127 }) {
        try {
          IDN.toASCII(stripped, IDN.ALLOW_UNASSIGNED)
        } catch (_: IllegalArgumentException) {
          return null
        }
      } else {
        stripped
      }
    val lower = asciiHost.lowercase(Locale.US)
    if (lower.length > 253) return null
    val labels = lower.split('.')
    if (labels.any { !HOST_LABEL_REGEX.matches(it) }) return null
    if (labels.last().all { it.isDigit() }) return null
    return lower
  }

  private fun normalizeIpLiteral(host: String): String? {
    val ipv4Match = IPV4_REGEX.matchEntire(host)
    if (ipv4Match != null) {
      for (idx in 1..4) {
        val octet = ipv4Match.groupValues[idx].toIntOrNull() ?: return null
        if (octet !in 0..255) return null
      }
      return host
    }
    if (host.contains(':')) {
      return try {
        InetAddress.getByName(host).hostAddress?.lowercase(Locale.US)
      } catch (_: Exception) {
        null
      }
    }
    return null
  }
}
