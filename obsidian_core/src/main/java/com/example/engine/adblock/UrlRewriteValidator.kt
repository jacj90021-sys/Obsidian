package com.example.engine.adblock

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

sealed class UrlRewriteValidationResult {
  data class Rewritten(val url: String, val removedParamCount: Int) : UrlRewriteValidationResult()

  data object Unchanged : UrlRewriteValidationResult()

  data class Rejected(val reason: String) : UrlRewriteValidationResult()
}

/**
 * Strict validator for Brave `adblock-rust` `$removeparam` `rewrittenUrl` candidates.
 *
 * Security & correctness invariants:
 * - Zero network requests, zero `java.net.URL` DNS lookups, and zero logging of query values.
 * - Rejects malformed, non-HTTP(S), oversized, relative, backslash, or control-char URLs.
 * - Enforces strict origin equality (scheme + normalized host + effective port) and identical
 *   userinfo, path (treating empty authority path and `"/"` equivalently), and fragment so
 *   `$removeparam` can never cause an open redirect or path/fragment tampering.
 * - Requires every surviving query parameter to match an ordered subsequence of the original
 *   URL's query parameters while removing at least one parameter, preserving repeated names,
 *   percent-encoded names/values, empty values (`flag=`, `flag`), and query-less URLs.
 */
object UrlRewriteValidator {

  const val MAX_URL_LENGTH: Int = 16 * 1024
  private const val MAX_CANONICALIZATION_EXPANSION = 128

  private data class ParsedHttpUrl(
    val scheme: String,
    val userInfo: String,
    val normalizedHost: String,
    val effectivePort: Int,
    val normalizedPath: String,
    val rawQuery: String?,
    val fragment: String?,
  )

  private data class QueryParamToken(
    val normalizedHexName: String,
    val normalizedHexValue: String,
    val decodedName: String?,
    val decodedValue: String?,
    val hasEquals: Boolean,
  )

  fun validate(originalUrl: String?, rewrittenUrl: String?): UrlRewriteValidationResult {
    if (originalUrl == null || originalUrl.isEmpty()) {
      return UrlRewriteValidationResult.Rejected("Empty original URL")
    }
    if (rewrittenUrl == null || rewrittenUrl.isEmpty()) {
      return UrlRewriteValidationResult.Rejected("Empty rewritten URL")
    }
    if (originalUrl.length > MAX_URL_LENGTH || rewrittenUrl.length > MAX_URL_LENGTH) {
      return UrlRewriteValidationResult.Rejected("URL exceeds maximum length")
    }
    if (rewrittenUrl.length > originalUrl.length + MAX_CANONICALIZATION_EXPANSION) {
      return UrlRewriteValidationResult.Rejected("Rewritten URL unexpectedly expands length")
    }
    if (hasUnsafeChars(originalUrl) || hasUnsafeChars(rewrittenUrl)) {
      return UrlRewriteValidationResult.Rejected("URL contains whitespace, control chars, or backslash")
    }
    if (originalUrl == rewrittenUrl) {
      return UrlRewriteValidationResult.Unchanged
    }

    val orig =
      parseHttpUrl(originalUrl)
        ?: return UrlRewriteValidationResult.Rejected("Malformed or non-HTTP(S) original URL")
    val rew =
      parseHttpUrl(rewrittenUrl)
        ?: return UrlRewriteValidationResult.Rejected("Malformed or non-HTTP(S) rewritten URL")

    if (orig.scheme != rew.scheme ||
      orig.normalizedHost != rew.normalizedHost ||
      orig.effectivePort != rew.effectivePort ||
      orig.userInfo != rew.userInfo
    ) {
      return UrlRewriteValidationResult.Rejected("Cross-origin or authority change rejected")
    }

    if (orig.normalizedPath != rew.normalizedPath) {
      return UrlRewriteValidationResult.Rejected("Path modification rejected")
    }

    if (orig.fragment != rew.fragment) {
      return UrlRewriteValidationResult.Rejected("Fragment modification rejected")
    }

    val origTokens = parseQueryTokens(orig.rawQuery)
    val rewTokens = parseQueryTokens(rew.rawQuery)

    if (origTokens.isEmpty()) {
      return if (rewTokens.isEmpty()) {
        UrlRewriteValidationResult.Unchanged
      } else {
        UrlRewriteValidationResult.Rejected("Cannot introduce query parameters to query-less URL")
      }
    }

    if (rewTokens.size > origTokens.size) {
      return UrlRewriteValidationResult.Rejected("Rewritten URL has more query parameters than original")
    }

    if (!isOrderedSubsequence(origTokens, rewTokens)) {
      return UrlRewriteValidationResult.Rejected("Rewritten query parameters altered or reordered")
    }

    val removedCount = origTokens.size - rewTokens.size
    if (removedCount <= 0) {
      return UrlRewriteValidationResult.Unchanged
    }

    return UrlRewriteValidationResult.Rewritten(
      url = rewrittenUrl,
      removedParamCount = removedCount,
    )
  }

  private fun hasUnsafeChars(url: String): Boolean {
    for (ch in url) {
      if (ch <= ' ' || ch == '\u007F' || ch == '\\') {
        return true
      }
    }
    return false
  }

  private fun parseHttpUrl(url: String): ParsedHttpUrl? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = url.substring(0, schemeEnd).lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") return null

    val afterScheme = schemeEnd + 3
    if (afterScheme >= url.length) return null

    val authorityEnd = findFirstIndex(url, afterScheme, charArrayOf('/', '?', '#'))
    val rawAuthority = url.substring(afterScheme, authorityEnd)
    if (rawAuthority.isEmpty()) return null

    val atIdx = rawAuthority.lastIndexOf('@')
    val userInfo = if (atIdx >= 0) rawAuthority.substring(0, atIdx) else ""
    val hostPort = if (atIdx >= 0) rawAuthority.substring(atIdx + 1) else rawAuthority
    if (hostPort.isEmpty()) return null

    val rawPort: Int? =
      if (hostPort.startsWith("[")) {
        val closeBracket = hostPort.indexOf(']')
        if (closeBracket <= 1) return null
        if (closeBracket + 1 == hostPort.length) {
          null
        } else if (hostPort[closeBracket + 1] == ':') {
          val portStr = hostPort.substring(closeBracket + 2)
          parseStrictPort(portStr) ?: return null
        } else {
          return null
        }
      } else {
        val colonIdx = hostPort.indexOf(':')
        if (colonIdx >= 0) {
          val portStr = hostPort.substring(colonIdx + 1)
          parseStrictPort(portStr) ?: return null
        } else {
          null
        }
      }

    val defaultPort = if (scheme == "https") 443 else 80
    val effectivePort = rawPort ?: defaultPort

    val normalizedHost = RequestClassifier.extractNormalizedHost(url) ?: return null

    val fragStart = url.indexOf('#', startIndex = authorityEnd)
    val beforeFragEnd = if (fragStart >= 0) fragStart else url.length
    val fragment = if (fragStart >= 0) url.substring(fragStart + 1) else null

    val queryStart = url.indexOf('?', startIndex = authorityEnd).takeIf { it in 0 until beforeFragEnd }
    val rawPathEnd = queryStart ?: beforeFragEnd
    val rawPath = url.substring(authorityEnd, rawPathEnd)
    val normalizedPath = if (rawPath.isEmpty()) "/" else rawPath

    val rawQuery =
      if (queryStart != null) {
        url.substring(queryStart + 1, beforeFragEnd)
      } else {
        null
      }

    return ParsedHttpUrl(
      scheme = scheme,
      userInfo = userInfo,
      normalizedHost = normalizedHost,
      effectivePort = effectivePort,
      normalizedPath = normalizedPath,
      rawQuery = rawQuery,
      fragment = fragment,
    )
  }

  private fun parseStrictPort(portStr: String): Int? {
    if (portStr.isEmpty()) return null
    val port = portStr.toIntOrNull() ?: return null
    if (port !in 1..65535 || port.toString() != portStr) return null
    return port
  }

  private fun findFirstIndex(s: String, startIndex: Int, targets: CharArray): Int {
    for (i in startIndex until s.length) {
      val c = s[i]
      for (t in targets) {
        if (c == t) return i
      }
    }
    return s.length
  }

  private fun parseQueryTokens(rawQuery: String?): List<QueryParamToken> {
    if (rawQuery.isNullOrEmpty()) return emptyList()
    val parts = rawQuery.split('&')
    val tokens = ArrayList<QueryParamToken>(parts.size)
    for (part in parts) {
      if (part.isEmpty()) continue
      val eqIdx = part.indexOf('=')
      val rawName: String
      val rawValue: String
      val hasEquals: Boolean
      if (eqIdx >= 0) {
        rawName = part.substring(0, eqIdx)
        rawValue = part.substring(eqIdx + 1)
        hasEquals = true
      } else {
        rawName = part
        rawValue = ""
        hasEquals = false
      }
      tokens.add(
        QueryParamToken(
          normalizedHexName = normalizePercentHexCase(rawName),
          normalizedHexValue = normalizePercentHexCase(rawValue),
          decodedName = decodePercentUtf8OrNull(rawName),
          decodedValue = decodePercentUtf8OrNull(rawValue),
          hasEquals = hasEquals,
        )
      )
    }
    return tokens
  }

  private fun isOrderedSubsequence(
    original: List<QueryParamToken>,
    rewritten: List<QueryParamToken>,
  ): Boolean {
    var origIdx = 0
    for (rewToken in rewritten) {
      var matched = false
      while (origIdx < original.size) {
        val origToken = original[origIdx++]
        if (tokensEquivalent(origToken, rewToken)) {
          matched = true
          break
        }
      }
      if (!matched) return false
    }
    return true
  }

  private fun tokensEquivalent(orig: QueryParamToken, rew: QueryParamToken): Boolean {
    if (orig.hasEquals != rew.hasEquals) return false
    if (orig.normalizedHexName == rew.normalizedHexName &&
      orig.normalizedHexValue == rew.normalizedHexValue
    ) {
      return true
    }
    if (orig.decodedName != null &&
      orig.decodedValue != null &&
      orig.decodedName == rew.decodedName &&
      orig.decodedValue == rew.decodedValue
    ) {
      return true
    }
    return false
  }

  private fun normalizePercentHexCase(input: String): String {
    if (!input.contains('%')) return input
    val sb = StringBuilder(input.length)
    var i = 0
    while (i < input.length) {
      val ch = input[i]
      if (ch == '%' && i + 2 < input.length && isHexDigit(input[i + 1]) && isHexDigit(input[i + 2])) {
        sb.append('%')
        sb.append(input[i + 1].uppercaseChar())
        sb.append(input[i + 2].uppercaseChar())
        i += 3
      } else {
        sb.append(ch)
        i += 1
      }
    }
    return sb.toString()
  }

  private fun decodePercentUtf8OrNull(input: String): String? {
    if (!input.contains('%')) return input
    val bytes = ByteArray(input.length)
    var byteLen = 0
    var i = 0
    while (i < input.length) {
      val ch = input[i]
      if (ch == '%') {
        if (i + 2 >= input.length) return null
        val hi = hexValue(input[i + 1])
        val lo = hexValue(input[i + 2])
        if (hi < 0 || lo < 0) return null
        bytes[byteLen++] = ((hi shl 4) or lo).toByte()
        i += 3
      } else if (ch.code <= 0x7F) {
        bytes[byteLen++] = ch.code.toByte()
        i += 1
      } else {
        val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
        for (b in utf8) {
          if (byteLen >= bytes.size) return null
          bytes[byteLen++] = b
        }
        i += 1
      }
    }
    return try {
      Charsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, 0, byteLen))
        .toString()
    } catch (_: CharacterCodingException) {
      null
    }
  }

  private fun isHexDigit(ch: Char): Boolean =
    ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

  private fun hexValue(ch: Char): Int =
    when (ch) {
      in '0'..'9' -> ch - '0'
      in 'a'..'f' -> ch - 'a' + 10
      in 'A'..'F' -> ch - 'A' + 10
      else -> -1
    }
}
