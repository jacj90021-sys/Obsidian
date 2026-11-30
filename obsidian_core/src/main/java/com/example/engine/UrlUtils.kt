package com.example.engine

import android.net.Uri
import com.example.data.SearchEngine
import java.net.URLEncoder
import java.util.Locale

object UrlUtils {
  private val SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")
  private val SCHEME_PREFIX_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):.*")
  private val OPAQUE_SCHEMES =
    setOf("mailto", "tel", "sms", "geo", "intent", "market", "about", "javascript", "data", "blob", "vbscript")
  private val DOMAIN_REGEX =
    Regex("^(localhost|([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}|(\\d{1,3}\\.){3}\\d{1,3})(:\\d+)?(/.*)?$")

  private fun hasKnownOpaqueScheme(value: String): Boolean {
    val match = SCHEME_PREFIX_REGEX.matchEntire(value) ?: return false
    return match.groupValues[1].lowercase(Locale.US) in OPAQUE_SCHEMES
  }

  fun resolveInputToUrl(
    rawInput: String,
    searchEngine: SearchEngine,
  ): String {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("about:") || trimmed.startsWith("file://")) return trimmed
    if (SCHEME_REGEX.matches(trimmed) || hasKnownOpaqueScheme(trimmed)) return trimmed

    if (!trimmed.contains(' ') && DOMAIN_REGEX.matches(trimmed)) {
      val scheme =
        if (trimmed.startsWith("localhost") || trimmed.first().isDigit()) "http://" else "https://"
      return scheme + trimmed
    }

    val encoded = URLEncoder.encode(trimmed, "UTF-8")
    return "${searchEngine.searchUrlPrefix}$encoded"
  }

  fun normalizeShortcutUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return if (SCHEME_REGEX.matches(trimmed) || hasKnownOpaqueScheme(trimmed)) trimmed else "https://$trimmed"
  }

  fun extractDisplayHost(url: String?): String {
    if (url.isNullOrBlank()) return ""
    return try {
      val uri = Uri.parse(url)
      val host = uri.host ?: return url
      host.removePrefix("www.")
    } catch (_: Exception) {
      url
    }
  }

  fun isSecureUrl(url: String?): Boolean {
    return url?.startsWith("https://", ignoreCase = true) == true
  }
}
