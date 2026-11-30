package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.Locale

@VisibleForTesting
data class PopupRuleEvaluation(
  val blocked: Boolean = false,
  val important: Boolean = false,
  val matchedFilter: String? = null,
  val exceptionRule: String? = null,
)

/**
 * Clean-room in-memory index for ABP/uBO `$popup` and `$popunder` network filter rules and
 * `@@...$popup` / `@@...$popunder` exception rules.
 *
 * `adblock-rust 0.13.5` checks subresources and `document` rules natively via `Engine`, while
 * `$popup` / `$popunder` modifiers require explicit rule evaluation for `WebChromeClient.onCreateWindow`
 * and popup navigation inspection.
 *
 * Supports `$domain=` / `$from=` (with `~` exclusions), `$third-party` / `$3p` / `~third-party` /
 * `$1p`, `$important`, `$badfilter` cancellation (independent of option order), and ABP host/prefix/
 * wildcard/regex pattern matching within a strict rule cap.
 */
@VisibleForTesting
class PopupRuleIndex private constructor(
  private val rules: List<ParsedPopupRule>,
) {
  internal enum class HostMatchMode {
    ANY,
    SUBDOMAIN,
    URL_PREFIX,
    UNANCHORED,
    REGEX,
  }

  internal enum class PartyConstraint {
    ANY,
    THIRD_PARTY_ONLY,
    FIRST_PARTY_ONLY,
  }

  internal data class ParsedPopupRule(
    val rawRule: String,
    val isException: Boolean,
    val important: Boolean,
    val matchMode: HostMatchMode,
    val anchoredHost: String?,
    val patternRegex: Regex?,
    val partyConstraint: PartyConstraint,
    val includedDomains: Set<String>,
    val excludedDomains: Set<String>,
  ) {
    fun matches(
      popupUrl: String,
      popupHost: String,
      afterAuthority: String,
      sourceHost: String?,
      party: PartyRelationship,
    ): Boolean {
      when (partyConstraint) {
        PartyConstraint.ANY -> Unit
        PartyConstraint.THIRD_PARTY_ONLY -> {
          if (party != PartyRelationship.THIRD_PARTY) return false
        }
        PartyConstraint.FIRST_PARTY_ONLY -> {
          if (party != PartyRelationship.FIRST_PARTY) return false
        }
      }

      if (excludedDomains.isNotEmpty() && sourceHost != null && matchesAnyDomain(sourceHost, excludedDomains)) {
        return false
      }
      if (includedDomains.isNotEmpty()) {
        if (sourceHost == null || !matchesAnyDomain(sourceHost, includedDomains)) {
          return false
        }
      }

      return when (matchMode) {
        HostMatchMode.ANY -> true
        HostMatchMode.SUBDOMAIN -> {
          val target = anchoredHost ?: return false
          if (popupHost != target && !popupHost.endsWith(".$target")) {
            return false
          }
          patternRegex == null || patternRegex.containsMatchIn(afterAuthority)
        }
        HostMatchMode.URL_PREFIX -> patternRegex?.matches(popupUrl) == true
        HostMatchMode.UNANCHORED -> patternRegex?.containsMatchIn(popupUrl) == true
        HostMatchMode.REGEX -> patternRegex?.containsMatchIn(popupUrl) == true
      }
    }
  }

  val isEmpty: Boolean
    get() = rules.isEmpty()

  val ruleCount: Int
    get() = rules.size

  fun evaluate(popupUrl: String, sourceUrl: String?): PopupRuleEvaluation {
    if (rules.isEmpty()) return PopupRuleEvaluation()
    val popupHost = RequestClassifier.extractNormalizedHost(popupUrl) ?: return PopupRuleEvaluation()
    val afterAuthority = extractAfterAuthorityPrefix(popupUrl)
    val effectiveSource = sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
    val sourceHost = effectiveSource?.let { RequestClassifier.extractNormalizedHost(it) }
    val party =
      if (effectiveSource != null) {
        RequestClassifier.classifyParty(popupUrl, effectiveSource)
      } else {
        PartyRelationship.FIRST_PARTY
      }

    var matchedImportantBlock: ParsedPopupRule? = null
    var matchedBlock: ParsedPopupRule? = null
    var matchedException: ParsedPopupRule? = null

    for (rule in rules) {
      if (!rule.matches(popupUrl, popupHost, afterAuthority, sourceHost, party)) continue
      if (rule.isException) {
        if (matchedException == null) {
          matchedException = rule
        }
      } else if (rule.important) {
        matchedImportantBlock = rule
        break
      } else if (matchedBlock == null) {
        matchedBlock = rule
      }
    }

    if (matchedImportantBlock != null) {
      return PopupRuleEvaluation(
        blocked = true,
        important = true,
        matchedFilter = matchedImportantBlock.rawRule,
        exceptionRule = null,
      )
    }
    if (matchedException != null) {
      return PopupRuleEvaluation(
        blocked = false,
        important = false,
        matchedFilter = null,
        exceptionRule = matchedException.rawRule,
      )
    }
    if (matchedBlock != null) {
      return PopupRuleEvaluation(
        blocked = true,
        important = false,
        matchedFilter = matchedBlock.rawRule,
        exceptionRule = null,
      )
    }
    return PopupRuleEvaluation()
  }

  companion object {
    const val MAX_INDEXED_POPUP_RULES = 2048
    val EMPTY = PopupRuleIndex(emptyList())

    private val POPUP_OPTION_TOKENS = setOf("popup", "popunder")

    fun parse(rulesText: String): PopupRuleIndex {
      if (rulesText.isBlank()) return EMPTY

      data class PendingRule(
        val canonicalKey: String,
        val rawRule: String,
        val isException: Boolean,
        val important: Boolean,
        val pattern: String,
        val options: List<String>,
        val partyConstraint: PartyConstraint,
      )

      val badfilteredKeys = HashSet<String>()
      val pending = ArrayList<PendingRule>()

      for (rawLine in rulesText.lineSequence()) {
        if (pending.size >= MAX_INDEXED_POPUP_RULES) break
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue
        if (!line.contains("popup", ignoreCase = true) && !line.contains("popunder", ignoreCase = true)) {
          continue
        }
        // Skip cosmetic/scriptlet rules quickly
        if (line.contains("##") || line.contains("#@#") || line.contains("#?#") || line.contains("#$#")) {
          continue
        }

        val isException = line.startsWith("@@")
        val body = if (isException) line.substring(2) else line
        val (pattern, options) = PageExceptionIndex.splitPatternAndOptions(body) ?: continue
        if (options.isEmpty()) continue

        var hasPopup = false
        var hasImportant = false
        var hasBadfilter = false
        var partyConstraint = PartyConstraint.ANY
        var rejected = false
        val normalizedOpts = ArrayList<String>(options.size)

        for (rawOpt in options) {
          val opt = rawOpt.trim()
          if (opt.isEmpty()) continue
          val lower = opt.lowercase(Locale.US)
          when (lower) {
            "~popup", "~popunder" -> {
              rejected = true
              break
            }
            "popup", "popunder" -> {
              hasPopup = true
              normalizedOpts.add(lower)
            }
            "badfilter" -> hasBadfilter = true
            "important" -> {
              hasImportant = true
              normalizedOpts.add(lower)
            }
            "third-party", "3p" -> {
              partyConstraint = PartyConstraint.THIRD_PARTY_ONLY
              normalizedOpts.add("third-party")
            }
            "~third-party", "~3p", "first-party", "1p" -> {
              partyConstraint = PartyConstraint.FIRST_PARTY_ONLY
              normalizedOpts.add("~third-party")
            }
            else -> normalizedOpts.add(lower)
          }
        }

        if (rejected || !hasPopup) continue

        normalizedOpts.sort()
        val prefix = if (isException) "@@" else ""
        val key = "$prefix$pattern\$${normalizedOpts.joinToString(",")}"
        if (hasBadfilter) {
          badfilteredKeys.add(key)
        } else {
          pending.add(
            PendingRule(
              canonicalKey = key,
              rawRule = line,
              isException = isException,
              important = hasImportant,
              pattern = pattern,
              options = options,
              partyConstraint = partyConstraint,
            )
          )
        }
      }

      if (pending.isEmpty()) return EMPTY

      val compiled = ArrayList<ParsedPopupRule>(pending.size)
      for (candidate in pending) {
        if (candidate.canonicalKey in badfilteredKeys) continue
        compileRule(
          rawRule = candidate.rawRule,
          isException = candidate.isException,
          important = candidate.important,
          pattern = candidate.pattern,
          options = candidate.options,
          partyConstraint = candidate.partyConstraint,
        )?.let { compiled.add(it) }
      }

      return if (compiled.isEmpty()) EMPTY else PopupRuleIndex(compiled)
    }

    private fun compileRule(
      rawRule: String,
      isException: Boolean,
      important: Boolean,
      pattern: String,
      options: List<String>,
      partyConstraint: PartyConstraint,
    ): ParsedPopupRule? {
      val (includedDomains, excludedDomains) = parseDomainOption(options) ?: return null

      if (pattern.isEmpty() || pattern == "*" || pattern == "||*") {
        return ParsedPopupRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          matchMode = HostMatchMode.ANY,
          anchoredHost = null,
          patternRegex = null,
          partyConstraint = partyConstraint,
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
        return ParsedPopupRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          matchMode = HostMatchMode.REGEX,
          anchoredHost = null,
          patternRegex = regex,
          partyConstraint = partyConstraint,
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
          return ParsedPopupRule(
            rawRule = rawRule,
            isException = isException,
            important = important,
            matchMode = HostMatchMode.UNANCHORED,
            anchoredHost = null,
            patternRegex = fallbackRegex,
            partyConstraint = partyConstraint,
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
        return ParsedPopupRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          matchMode = HostMatchMode.SUBDOMAIN,
          anchoredHost = rawHost,
          patternRegex = suffixRegex,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("|")) {
        val stripped = pattern.substring(1)
        val prefixRegex = compileAbpWildcardRegex(stripped, anchoredStart = true) ?: return null
        return ParsedPopupRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          matchMode = HostMatchMode.URL_PREFIX,
          anchoredHost = null,
          patternRegex = prefixRegex,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      val unanchoredRegex = compileAbpWildcardRegex(pattern, anchoredStart = false) ?: return null
      return ParsedPopupRule(
        rawRule = rawRule,
        isException = isException,
        important = important,
        matchMode = HostMatchMode.UNANCHORED,
        anchoredHost = null,
        patternRegex = unanchoredRegex,
        partyConstraint = partyConstraint,
        includedDomains = includedDomains,
        excludedDomains = excludedDomains,
      )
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
