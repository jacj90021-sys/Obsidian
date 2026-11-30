package com.example.engine.adblock

import java.util.Locale

data class PageExceptionFlags(
  val documentExempt: Boolean = false,
  val documentExceptionRule: String? = null,
  val elemHideExempt: Boolean = false,
  val genericBlockExempt: Boolean = false,
)

/**
 * In-memory index for ABP/uBO page-level exception options (`@@...$elemhide`, `@@...$ehide`,
 * `@@...$genericblock`) plus `$document` / `$genericblock` rule inspection helpers.
 *
 * Respects domain scoping (`$domain=...` / `$from=...` with `~` exclusions), `$badfilter`
 * cancellation across the full rule set, and host-boundary / path-wildcard pattern matching.
 */
class PageExceptionIndex private constructor(
  private val rules: List<ParsedPageException>,
) {
  internal enum class HostMatchMode {
    ANY,
    SUBDOMAIN,
    URL_PREFIX,
    UNANCHORED,
    REGEX,
  }

  internal data class ParsedPageException(
    val elemHide: Boolean,
    val genericBlock: Boolean,
    val matchMode: HostMatchMode,
    val anchoredHost: String?,
    val patternRegex: Regex?,
    val includedDomains: Set<String>,
    val excludedDomains: Set<String>,
  ) {
    fun matches(pageUrl: String, pageHost: String, afterSchemeHost: String): Boolean {
      if (excludedDomains.isNotEmpty() && matchesAnyDomain(pageHost, excludedDomains)) {
        return false
      }
      if (includedDomains.isNotEmpty() && !matchesAnyDomain(pageHost, includedDomains)) {
        return false
      }
      return when (matchMode) {
        HostMatchMode.ANY -> true
        HostMatchMode.SUBDOMAIN -> {
          val target = anchoredHost ?: return false
          if (pageHost != target && !pageHost.endsWith(".$target")) {
            return false
          }
          patternRegex == null || patternRegex.containsMatchIn(afterSchemeHost)
        }
        HostMatchMode.URL_PREFIX -> patternRegex?.matches(pageUrl) == true
        HostMatchMode.UNANCHORED -> patternRegex?.containsMatchIn(pageUrl) == true
        HostMatchMode.REGEX -> patternRegex?.containsMatchIn(pageUrl) == true
      }
    }
  }

  val isEmpty: Boolean
    get() = rules.isEmpty()

  val ruleCount: Int
    get() = rules.size

  fun matchForPageUrl(pageUrl: String): Pair<Boolean, Boolean> {
    if (rules.isEmpty()) return false to false
    val pageHost = RequestClassifier.extractNormalizedHost(pageUrl) ?: return false to false
    val afterSchemeHost = extractAfterAuthorityPrefix(pageUrl)
    var elemHide = false
    var genericBlock = false
    for (rule in rules) {
      if (elemHide && genericBlock) break
      if (rule.elemHide == elemHide && rule.genericBlock == genericBlock) continue
      if (rule.matches(pageUrl, pageHost, afterSchemeHost)) {
        if (rule.elemHide) elemHide = true
        if (rule.genericBlock) genericBlock = true
      }
    }
    return elemHide to genericBlock
  }

  companion object {
    const val MAX_INDEXED_PAGE_EXCEPTIONS = 2048
    val EMPTY = PageExceptionIndex(emptyList())

    private val DOCUMENT_OPTION_TOKENS = setOf("document", "doc")
    private val ELEMHIDE_OPTION_TOKENS = setOf("elemhide", "ehide")

    /**
     * Returns `true` only when [exceptionRule] explicitly carries the `$document` (or `$doc`)
     * option, preventing plain subresource exceptions like `@@||ads.com^` from whitelisting an
     * entire top-level document and its embedded third-party trackers.
     */
    fun hasDocumentOption(exceptionRule: String?): Boolean {
      if (exceptionRule.isNullOrBlank()) return false
      val trimmed = exceptionRule.trim()
      if (!trimmed.startsWith("@@")) return false
      val (_, options) = splitPatternAndOptions(trimmed.substring(2)) ?: return false
      var hasPositiveDoc = false
      for (opt in options) {
        val lower = opt.trim().lowercase(Locale.US)
        if (lower == "~document" || lower == "~doc") return false
        if (lower in DOCUMENT_OPTION_TOKENS) {
          hasPositiveDoc = true
        }
      }
      return hasPositiveDoc
    }

    /**
     * Returns `true` when [matchedFilter] represents a generic network blocking rule (no positive
     * `$domain=` or `$from=` restriction). Rules containing only `~excluded.com` negations remain
     * generic under ABP/uBO/Brave `$genericblock` semantics.
     */
    fun isGenericNetworkFilter(matchedFilter: String?): Boolean {
      if (matchedFilter.isNullOrBlank()) return false
      val trimmed = matchedFilter.trim()
      if (trimmed.startsWith("@@")) return false
      val (_, options) = splitPatternAndOptions(trimmed) ?: return true
      if (options.isEmpty()) return true
      for (rawOpt in options) {
        val opt = rawOpt.trim()
        val eqIdx = opt.indexOf('=')
        if (eqIdx <= 0) continue
        val key = opt.substring(0, eqIdx).trim().lowercase(Locale.US)
        if (key == "domain" || key == "from") {
          val domains = opt.substring(eqIdx + 1)
          for (token in domains.split('|')) {
            val clean = token.trim()
            if (clean.isNotEmpty() && !clean.startsWith("~")) {
              return false
            }
          }
        }
      }
      return true
    }

    fun parse(rulesText: String): PageExceptionIndex {
      if (rulesText.isBlank()) return EMPTY

      data class PendingRule(
        val canonicalKey: String,
        val pattern: String,
        val options: List<String>,
        val elemHide: Boolean,
        val genericBlock: Boolean,
      )

      val badfilteredKeys = HashSet<String>()
      val pending = ArrayList<PendingRule>()

      for (rawLine in rulesText.lineSequence()) {
        if (pending.size >= MAX_INDEXED_PAGE_EXCEPTIONS) break
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue
        if (!line.startsWith("@@")) continue
        // Fast skip of unrelated rules without regex/split allocations
        if (
          !line.contains("elemhide", ignoreCase = true) &&
            !line.contains("ehide", ignoreCase = true) &&
            !line.contains("genericblock", ignoreCase = true)
        ) {
          continue
        }

        val body = line.substring(2)
        val (pattern, options) = splitPatternAndOptions(body) ?: continue
        if (options.isEmpty()) continue

        var hasElemHide = false
        var hasGenericBlock = false
        var hasBadfilter = false
        var rejected = false
        val normalizedNonBadfilterOpts = ArrayList<String>(options.size)

        for (rawOpt in options) {
          val opt = rawOpt.trim()
          if (opt.isEmpty()) continue
          val lower = opt.lowercase(Locale.US)
          when (lower) {
            "~elemhide", "~ehide", "~genericblock", "~document", "~doc" -> {
              rejected = true
              break
            }
            "badfilter" -> hasBadfilter = true
            in ELEMHIDE_OPTION_TOKENS -> {
              hasElemHide = true
              val canonicalToken = if (lower == "ehide") "elemhide" else lower
              normalizedNonBadfilterOpts.add(canonicalToken)
            }
            "genericblock" -> {
              hasGenericBlock = true
              normalizedNonBadfilterOpts.add(lower)
            }
            else -> normalizedNonBadfilterOpts.add(lower)
          }
        }
        if (rejected || (!hasElemHide && !hasGenericBlock)) continue

        normalizedNonBadfilterOpts.sort()
        val key = "$pattern\$${normalizedNonBadfilterOpts.joinToString(",")}"
        if (hasBadfilter) {
          badfilteredKeys.add(key)
        } else {
          pending.add(PendingRule(key, pattern, options, hasElemHide, hasGenericBlock))
        }
      }

      if (pending.isEmpty()) return EMPTY

      val compiled = ArrayList<ParsedPageException>(pending.size)
      for (candidate in pending) {
        if (candidate.canonicalKey in badfilteredKeys) continue
        compileRule(candidate.pattern, candidate.options, candidate.elemHide, candidate.genericBlock)
          ?.let { compiled.add(it) }
      }

      return if (compiled.isEmpty()) EMPTY else PageExceptionIndex(compiled)
    }

    private fun compileRule(
      pattern: String,
      options: List<String>,
      elemHide: Boolean,
      genericBlock: Boolean,
    ): ParsedPageException? {
      val (includedDomains, excludedDomains) = parseDomainOption(options) ?: return null

      if (pattern.isEmpty() || pattern == "*" || pattern == "||*") {
        return ParsedPageException(
          elemHide = elemHide,
          genericBlock = genericBlock,
          matchMode = HostMatchMode.ANY,
          anchoredHost = null,
          patternRegex = null,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("/") && pattern.endsWith("/") && pattern.length > 2) {
        val rawRegex = pattern.substring(1, pattern.length - 1)
        if (rawRegex.length > 256) return null
        val regex =
          try {
            Regex(rawRegex, RegexOption.IGNORE_CASE)
          } catch (_: Exception) {
            return null
          }
        return ParsedPageException(
          elemHide = elemHide,
          genericBlock = genericBlock,
          matchMode = HostMatchMode.REGEX,
          anchoredHost = null,
          patternRegex = regex,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("||")) {
        val rest = pattern.substring(2)
        val delimIdx = rest.indexOfAny(charArrayOf('^', '/', '?', '*', '#', ':'))
        val rawHost = (if (delimIdx < 0) rest else rest.substring(0, delimIdx)).trim().lowercase(Locale.US)
        if (rawHost.isEmpty() || !isValidAnchorHost(rawHost)) {
          val fallbackRegex = compileAbpWildcardRegex(pattern, anchoredStart = false) ?: return null
          return ParsedPageException(
            elemHide = elemHide,
            genericBlock = genericBlock,
            matchMode = HostMatchMode.UNANCHORED,
            anchoredHost = null,
            patternRegex = fallbackRegex,
            includedDomains = includedDomains,
            excludedDomains = excludedDomains,
          )
        }
        val suffixPattern = if (delimIdx < 0) "" else rest.substring(delimIdx)
        val suffixRegex =
          if (suffixPattern.isEmpty() || suffixPattern == "^" || suffixPattern == "^*") {
            null
          } else {
            compileAbpWildcardRegex(suffixPattern, anchoredStart = true) ?: return null
          }
        return ParsedPageException(
          elemHide = elemHide,
          genericBlock = genericBlock,
          matchMode = HostMatchMode.SUBDOMAIN,
          anchoredHost = rawHost,
          patternRegex = suffixRegex,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("|")) {
        val stripped = pattern.substring(1)
        val prefixRegex = compileAbpWildcardRegex(stripped, anchoredStart = true) ?: return null
        return ParsedPageException(
          elemHide = elemHide,
          genericBlock = genericBlock,
          matchMode = HostMatchMode.URL_PREFIX,
          anchoredHost = null,
          patternRegex = prefixRegex,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      val unanchoredRegex = compileAbpWildcardRegex(pattern, anchoredStart = false) ?: return null
      return ParsedPageException(
        elemHide = elemHide,
        genericBlock = genericBlock,
        matchMode = HostMatchMode.UNANCHORED,
        anchoredHost = null,
        patternRegex = unanchoredRegex,
        includedDomains = includedDomains,
        excludedDomains = excludedDomains,
      )
    }

    internal fun splitPatternAndOptions(ruleWithoutAtAt: String): Pair<String, List<String>>? {
      if (ruleWithoutAtAt.startsWith("/")) {
        var escaped = false
        var closingSlash = -1
        for (i in 1 until ruleWithoutAtAt.length) {
          val ch = ruleWithoutAtAt[i]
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
        if (closingSlash > 0) {
          val afterRegex = ruleWithoutAtAt.substring(closingSlash + 1)
          return if (afterRegex.startsWith("$")) {
            val pattern = ruleWithoutAtAt.substring(0, closingSlash + 1)
            val opts = afterRegex.substring(1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
            pattern to opts
          } else if (afterRegex.isEmpty()) {
            ruleWithoutAtAt to emptyList()
          } else {
            null
          }
        }
      }

      val dollarIdx = ruleWithoutAtAt.lastIndexOf('$')
      if (dollarIdx < 0) {
        return ruleWithoutAtAt to emptyList()
      }
      val pattern = ruleWithoutAtAt.substring(0, dollarIdx)
      val optsPart = ruleWithoutAtAt.substring(dollarIdx + 1)
      val options = optsPart.split(',').map { it.trim() }.filter { it.isNotEmpty() }
      return pattern to options
    }

    private fun parseDomainOption(options: List<String>): Pair<Set<String>, Set<String>>? {
      val included = HashSet<String>()
      val excluded = HashSet<String>()
      for (rawOpt in options) {
        val eqIdx = rawOpt.indexOf('=')
        if (eqIdx <= 0) continue
        val key = rawOpt.substring(0, eqIdx).trim().lowercase(Locale.US)
        if (key != "domain" && key != "from") continue
        val rawValue = rawOpt.substring(eqIdx + 1).trim()
        if (rawValue.isEmpty()) continue
        for (token in rawValue.split('|')) {
          val clean = token.trim().lowercase(Locale.US)
          if (clean.isEmpty()) continue
          if (clean.startsWith("~")) {
            val host = AdBlockPolicy.normalizeTargetHost(clean.substring(1)) ?: return null
            excluded.add(host)
          } else {
            val host = AdBlockPolicy.normalizeTargetHost(clean) ?: return null
            included.add(host)
          }
        }
      }
      return included to excluded
    }

    private fun compileAbpWildcardRegex(pattern: String, anchoredStart: Boolean): Regex? {
      if (pattern.length > 256) return null
      val sb = StringBuilder(pattern.length * 2 + 8)
      if (anchoredStart) {
        sb.append('^')
      }
      var i = 0
      while (i < pattern.length) {
        val ch = pattern[i]
        when (ch) {
          '*' -> sb.append(".*")
          '^' -> sb.append("(?:[^a-zA-Z0-9_.\\-%]|$)")
          '|' -> {
            if (i == pattern.length - 1) {
              sb.append('$')
            } else {
              sb.append("\\|")
            }
          }
          else -> {
            if (ch in "\\^$.|?*+()[]{}") {
              sb.append('\\')
            }
            sb.append(ch)
          }
        }
        i += 1
      }
      return try {
        Regex(sb.toString(), RegexOption.IGNORE_CASE)
      } catch (_: Exception) {
        null
      }
    }

    private fun isValidAnchorHost(host: String): Boolean {
      if (host.length > 253) return false
      for (ch in host) {
        val ok = ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '-' || ch == ':'
        if (!ok) return false
      }
      return true
    }

    private fun extractAfterAuthorityPrefix(url: String): String {
      val schemeEnd = url.indexOf("://")
      if (schemeEnd <= 0) return ""
      val authStart = schemeEnd + 3
      var pathStart = url.length
      for (i in authStart until url.length) {
        val ch = url[i]
        if (ch == '/' || ch == '?' || ch == '#') {
          pathStart = i
          break
        }
      }
      val auth = url.substring(authStart, pathStart)
      val atIdx = auth.lastIndexOf('@')
      val hostPort = if (atIdx >= 0) auth.substring(atIdx + 1) else auth
      val portSuffix =
        if (hostPort.startsWith("[")) {
          val close = hostPort.indexOf(']')
          if (close > 0 && close + 1 < hostPort.length && hostPort[close + 1] == ':') {
            hostPort.substring(close + 1)
          } else {
            ""
          }
        } else {
          val colon = hostPort.indexOf(':')
          if (colon > 0) hostPort.substring(colon) else ""
        }
      val tail = if (pathStart < url.length) url.substring(pathStart) else "/"
      return portSuffix + tail
    }

    private fun matchesAnyDomain(host: String, domainSet: Set<String>): Boolean {
      for (domain in domainSet) {
        if (host == domain || host.endsWith(".$domain")) {
          return true
        }
      }
      return false
    }
  }
}
