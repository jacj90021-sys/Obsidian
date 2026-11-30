package com.example.engine.adblock

import kotlinx.serialization.json.Json

/**
 * Page-level cosmetic filtering payload for a top-level URL.
 *
 * Combines hide selectors and cosmetic exceptions returned by native `adblock-rust` with safe,
 * allowlisted [ScriptletInvocation]s parsed by [ScriptletRuleIndex] and bounded extended
 * `#?#` [ProceduralRuleSpec]s parsed by [ProceduralCosmeticRuleIndex].
 */
data class CosmeticResources(
  val hideSelectors: List<String>,
  val exceptions: List<String>,
  val genericHide: Boolean,
  val scriptlets: List<ScriptletInvocation> = emptyList(),
  val proceduralRules: List<ProceduralRuleSpec> = emptyList(),
  val cspPolicies: List<String> = emptyList(),
  val webSocketRules: List<WebSocketRuleSpec> = emptyList(),
) {
  companion object {
    val EMPTY =
      CosmeticResources(
        hideSelectors = emptyList(),
        exceptions = emptyList(),
        genericHide = false,
        scriptlets = emptyList(),
        proceduralRules = emptyList(),
        cspPolicies = emptyList(),
        webSocketRules = emptyList(),
      )

    /**
     * Used when a page is suppressed by `@@...$elemhide` or `@@...$document` so neither
     * specific selectors/scriptlets/procedural rules nor Phase-2 class/id scans execute.
     */
    val SUPPRESSED =
      CosmeticResources(
        hideSelectors = emptyList(),
        exceptions = emptyList(),
        genericHide = true,
        scriptlets = emptyList(),
        proceduralRules = emptyList(),
        cspPolicies = emptyList(),
        webSocketRules = emptyList(),
      )
  }
}

/**
 * Treats all selector payloads from filter lists as untrusted data and removes malformed or
 * unsafe selector strings before they ever reach style generation or WebView JS evaluation.
 */
object CosmeticSelectorSanitizer {
  const val MAX_SELECTOR_LENGTH = 4096
  const val MAX_SELECTORS_PER_BATCH = 8192
  const val MAX_DOM_TOKENS_PER_SCAN = 4096

  private val RAW_HTML_BREAKOUT_TOKENS = arrayOf("</style", "</script")

  fun decodeSelectorJsonArray(rawJson: String?, maxItems: Int = MAX_SELECTORS_PER_BATCH): List<String> {
    if (rawJson.isNullOrBlank()) return emptyList()
    val decoded =
      try {
        Json.decodeFromString<List<String>>(rawJson)
      } catch (_: Exception) {
        return emptyList()
      }
    if (decoded.isEmpty()) return emptyList()
    val result = ArrayList<String>(decoded.size.coerceAtMost(maxItems))
    val seen = HashSet<String>(decoded.size.coerceAtMost(maxItems))
    for (candidate in decoded) {
      if (result.size >= maxItems) break
      val clean = sanitizeCssSelector(candidate) ?: continue
      if (seen.add(clean)) {
        result.add(clean)
      }
    }
    return result
  }

  /**
   * Decodes raw cosmetic exception strings without dropping selector strings, while still
   * bounding count and rejecting empty/control-byte values.
   */
  fun decodeExceptionJsonArray(rawJson: String?, maxItems: Int = MAX_SELECTORS_PER_BATCH): List<String> {
    if (rawJson.isNullOrBlank()) return emptyList()
    val decoded =
      try {
        Json.decodeFromString<List<String>>(rawJson)
      } catch (_: Exception) {
        return emptyList()
      }
    if (decoded.isEmpty()) return emptyList()
    val result = ArrayList<String>(decoded.size.coerceAtMost(maxItems))
    val seen = HashSet<String>(decoded.size.coerceAtMost(maxItems))
    for (item in decoded) {
      if (result.size >= maxItems) break
      val trimmed = item.trim()
      if (trimmed.isEmpty() || trimmed.length > MAX_SELECTOR_LENGTH) continue
      if (containsControlChars(trimmed)) continue
      if (seen.add(trimmed)) {
        result.add(trimmed)
      }
    }
    return result
  }

  fun sanitizeCssSelector(selector: String?): String? {
    if (selector.isNullOrBlank()) return null
    val trimmed = selector.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_SELECTOR_LENGTH) return null
    if (containsControlChars(trimmed)) return null

    val lower = trimmed.lowercase()
    for (token in RAW_HTML_BREAKOUT_TOKENS) {
      if (lower.contains(token)) return null
    }
    if (!hasBalancedSafeSelectorSyntax(trimmed)) return null
    return trimmed
  }

  fun sanitizeDomTokens(tokens: List<String>, maxCount: Int = MAX_DOM_TOKENS_PER_SCAN): List<String> {
    if (tokens.isEmpty()) return emptyList()
    val out = ArrayList<String>(tokens.size.coerceAtMost(maxCount))
    val seen = HashSet<String>(tokens.size.coerceAtMost(maxCount))
    for (raw in tokens) {
      if (out.size >= maxCount) break
      val trimmed = raw.trim()
      if (trimmed.isEmpty() || trimmed.length > 256) continue
      if (containsControlChars(trimmed)) continue
      if (seen.add(trimmed)) {
        out.add(trimmed)
      }
    }
    return out
  }

  private fun containsControlChars(value: String): Boolean {
    for (ch in value) {
      if (ch.code < 0x20 || ch.code == 0x7F || ch == '\u2028' || ch == '\u2029') {
        return true
      }
    }
    return false
  }

  private fun hasBalancedSafeSelectorSyntax(selector: String): Boolean {
    var parenDepth = 0
    var bracketDepth = 0
    var quoteChar: Char? = null
    var escaped = false
    for (ch in selector) {
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\') {
        escaped = true
        continue
      }
      if (quoteChar != null) {
        if (ch == quoteChar) {
          quoteChar = null
        }
        continue
      }
      when (ch) {
        '"', '\'' -> quoteChar = ch
        '{', '}', ';' -> return false
        '(' -> parenDepth += 1
        ')' -> {
          parenDepth -= 1
          if (parenDepth < 0) return false
        }
        '[' -> bracketDepth += 1
        ']' -> {
          bracketDepth -= 1
          if (bracketDepth < 0) return false
        }
      }
    }
    return !escaped && quoteChar == null && parenDepth == 0 && bracketDepth == 0
  }
}
