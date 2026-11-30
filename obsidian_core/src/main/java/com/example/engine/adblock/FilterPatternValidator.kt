package com.example.engine.adblock

import java.util.Locale
import java.util.regex.Pattern

internal data class ValidatedMatchPattern(
  val raw: String,
  val pattern: String,
  val isRegex: Boolean,
  val flags: String,
) {
  val isEmpty: Boolean
    get() = pattern.isEmpty() && !isRegex
}

/**
 * Shared pattern, regex, and string-unquoting validator for P18 procedural cosmetic operators and
 * scriptlet matchers.
 *
 * Ensures untrusted filter-list patterns are length-bounded, free of control characters, compiled
 * cleanly without invalid escapes, and screened against nested-quantifier ReDoS patterns before
 * serialization into document scripts.
 */
internal object FilterPatternValidator {
  const val MAX_REGEX_LENGTH = 128
  const val MAX_LITERAL_LENGTH = 256
  private val ALLOWED_REGEX_FLAGS = setOf('i', 'm', 's', 'u')

  fun containsControlChars(value: String): Boolean {
    for (ch in value) {
      if (ch.code < 0x20 || ch.code == 0x7F || ch == '\u2028' || ch == '\u2029') {
        return true
      }
    }
    return false
  }

  fun stripMatchingOuterQuotes(value: String): String {
    val trimmed = value.trim()
    if (trimmed.length >= 2) {
      val first = trimmed.first()
      val last = trimmed.last()
      if ((first == '\'' && last == '\'') || (first == '"' && last == '"')) {
        return unescapeQuotedContent(trimmed.substring(1, trimmed.length - 1), first).trim()
      }
    }
    return trimmed
  }

  private fun unescapeQuotedContent(inner: String, quote: Char): String {
    if (!inner.contains('\\')) return inner
    val sb = StringBuilder(inner.length)
    var i = 0
    while (i < inner.length) {
      val ch = inner[i]
      if (ch == '\\' && i + 1 < inner.length) {
        val next = inner[i + 1]
        when (next) {
          quote, '\\', ',' -> {
            sb.append(next)
            i += 2
            continue
          }
        }
      }
      sb.append(ch)
      i += 1
    }
    return sb.toString()
  }

  /**
   * Parses either a literal string or a `/regex/flags` needle.
   * Returns `null` if the pattern is unsafe, malformed, or uses unsupported flags.
   */
  fun parsePattern(rawInput: String?, allowEmpty: Boolean = false): ValidatedMatchPattern? {
    val trimmed = rawInput?.trim().orEmpty()
    if (trimmed.isEmpty()) {
      return if (allowEmpty) ValidatedMatchPattern("", "", isRegex = false, flags = "") else null
    }
    val candidate =
      if ((trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length >= 2) ||
        (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2)
      ) {
        stripMatchingOuterQuotes(trimmed)
      } else {
        trimmed
      }

    if (candidate.isEmpty()) {
      return if (allowEmpty) ValidatedMatchPattern("", "", isRegex = false, flags = "") else null
    }
    if (containsControlChars(candidate)) return null

    if (candidate.startsWith("/")) {
      return parseRegexLiteral(candidate)
    }
    if (candidate.length > MAX_LITERAL_LENGTH) return null
    return ValidatedMatchPattern(
      raw = candidate,
      pattern = candidate,
      isRegex = false,
      flags = "",
    )
  }

  fun parseRegexLiteral(candidate: String): ValidatedMatchPattern? {
    if (!candidate.startsWith("/") || candidate.length < 3) return null
    var closingSlash = -1
    var escaped = false
    for (i in 1 until candidate.length) {
      val ch = candidate[i]
      if (escaped) {
        escaped = false
        continue
      }
      if (ch == '\\') {
        escaped = true
        continue
      }
      if (ch == '/') {
        closingSlash = i
      }
    }
    if (closingSlash <= 1 || escaped) return null

    val patternBody = candidate.substring(1, closingSlash)
    if (patternBody.isEmpty() || patternBody.length > MAX_REGEX_LENGTH) return null
    if (containsControlChars(patternBody)) return null
    if (hasUnsafeRegexConstruct(patternBody)) return null

    val rawFlags = candidate.substring(closingSlash + 1)
    val flagChars = LinkedHashSet<Char>(4)
    for (ch in rawFlags) {
      val lower = ch.lowercaseChar()
      if (lower == 'g' || lower == 'y') {
        // Drop stateful global/sticky flags so RegExp.test() stays stateless and deterministic.
        continue
      }
      if (lower !in ALLOWED_REGEX_FLAGS) return null
      flagChars.add(lower)
    }
    val normalizedFlags = flagChars.sorted().joinToString("")

    var jvmFlags = 0
    if ('i' in normalizedFlags) jvmFlags = jvmFlags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
    if ('m' in normalizedFlags) jvmFlags = jvmFlags or Pattern.MULTILINE
    if ('s' in normalizedFlags) jvmFlags = jvmFlags or Pattern.DOTALL
    try {
      Pattern.compile(patternBody, jvmFlags)
    } catch (_: Exception) {
      return null
    }

    return ValidatedMatchPattern(
      raw = "/$patternBody/$normalizedFlags",
      pattern = patternBody,
      isRegex = true,
      flags = normalizedFlags,
    )
  }

  /**
   * Rejects backreferences and nested/adjacent quantifiers that can cause catastrophic backtracking.
   */
  private fun hasUnsafeRegexConstruct(pattern: String): Boolean {
    var inCharClass = false
    var escaped = false
    var parenDepth = 0
    val groupHasQuantifier = BooleanArray(16)
    var lastTokenWasQuantifiableGroupEnd = false
    var lastTokenWasQuantifier = false

    var i = 0
    while (i < pattern.length) {
      val ch = pattern[i]
      if (escaped) {
        escaped = false
        if (!inCharClass && ch in '1'..'9') {
          return true // backreference
        }
        lastTokenWasQuantifiableGroupEnd = false
        lastTokenWasQuantifier = false
        i += 1
        continue
      }
      if (ch == '\\') {
        escaped = true
        lastTokenWasQuantifiableGroupEnd = false
        lastTokenWasQuantifier = false
        i += 1
        continue
      }
      if (inCharClass) {
        if (ch == ']') {
          inCharClass = false
        }
        i += 1
        continue
      }
      when (ch) {
        '[' -> {
          inCharClass = true
          lastTokenWasQuantifiableGroupEnd = false
          lastTokenWasQuantifier = false
        }
        '(' -> {
          parenDepth += 1
          if (parenDepth >= groupHasQuantifier.size) return true
          groupHasQuantifier[parenDepth] = false
          lastTokenWasQuantifiableGroupEnd = false
          lastTokenWasQuantifier = false
        }
        ')' -> {
          if (parenDepth <= 0) return true
          val innerQuantified = groupHasQuantifier[parenDepth]
          parenDepth -= 1
          if (innerQuantified && parenDepth > 0) {
            groupHasQuantifier[parenDepth] = true
          }
          lastTokenWasQuantifiableGroupEnd = innerQuantified
          lastTokenWasQuantifier = false
        }
        '*', '+', '?' -> {
          if (ch == '?' && lastTokenWasQuantifier) {
            // Lazy modifier like `*?` / `+?` is benign.
            lastTokenWasQuantifier = false
          } else {
            if (lastTokenWasQuantifiableGroupEnd || lastTokenWasQuantifier) return true
            if (parenDepth > 0) groupHasQuantifier[parenDepth] = true
            lastTokenWasQuantifier = true
          }
          lastTokenWasQuantifiableGroupEnd = false
        }
        '{' -> {
          val closeBrace = pattern.indexOf('}', i + 1)
          if (closeBrace > i + 1) {
            val inner = pattern.substring(i + 1, closeBrace)
            if (inner.all { it.isDigit() || it == ',' }) {
              if (lastTokenWasQuantifiableGroupEnd || lastTokenWasQuantifier) return true
              if (parenDepth > 0) groupHasQuantifier[parenDepth] = true
              lastTokenWasQuantifiableGroupEnd = false
              lastTokenWasQuantifier = true
              i = closeBrace
            } else {
              lastTokenWasQuantifiableGroupEnd = false
              lastTokenWasQuantifier = false
            }
          } else {
            lastTokenWasQuantifiableGroupEnd = false
            lastTokenWasQuantifier = false
          }
        }
        else -> {
          lastTokenWasQuantifiableGroupEnd = false
          lastTokenWasQuantifier = false
        }
      }
      i += 1
    }
    return inCharClass || parenDepth != 0 || escaped
  }

  fun extractDomainTokens(domainsPart: String): Pair<List<String>, Set<String>> {
    if (domainsPart.isBlank()) return emptyList<String>() to emptySet()
    val included = ArrayList<String>(4)
    val excluded = HashSet<String>()
    for (rawToken in domainsPart.split(',')) {
      val token = rawToken.trim().lowercase(Locale.US)
      if (token.isEmpty() || token.contains('*')) continue
      if (token.startsWith("~")) {
        val normalized = AdBlockPolicy.normalizeTargetHost(token.substring(1)) ?: continue
        excluded.add(normalized)
      } else {
        val normalized = AdBlockPolicy.normalizeTargetHost(token) ?: continue
        included.add(normalized)
      }
    }
    return included to excluded
  }
}
