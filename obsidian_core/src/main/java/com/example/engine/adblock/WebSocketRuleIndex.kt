package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
data class WebSocketRuleSpec(
  val matchType: String,
  val pattern: String,
  val suffixRegex: String? = null,
  val isException: Boolean = false,
  val important: Boolean = false,
  val partyConstraint: String = "any",
)

@VisibleForTesting
data class WebSocketRuleEvaluation(
  val blocked: Boolean = false,
  val important: Boolean = false,
  val matchedFilter: String? = null,
  val exceptionRule: String? = null,
)

/**
 * Clean-room in-memory index for ABP/uBO `$websocket` blocking and `@@...$websocket` exception
 * rules.
 *
 * Dual enforcement path:
 * 1. Kotlin-side evaluation in [WebViewRequestInterceptor] and [ServiceWorkerRequestInterceptor]
 *    when WebView invokes `shouldInterceptRequest` with `ws://`, `wss://`, or HTTP Upgrade headers.
 * 2. Bounded origin-locked [WebSocketRuleSpec] export into `DOCUMENT_START_SCRIPT` so
 *    `new WebSocket(url)` tracker attempts can be blocked pre-connection in JS even when Chromium
 *    opens WebSocket upgrades natively without invoking `shouldInterceptRequest`.
 */
@VisibleForTesting
class WebSocketRuleIndex private constructor(
  private val rules: List<ParsedWebSocketRule>,
) {
  internal enum class MatchMode {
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

  internal data class ParsedWebSocketRule(
    val rawRule: String,
    val rawPattern: String,
    val isException: Boolean,
    val important: Boolean,
    val matchMode: MatchMode,
    val anchoredHost: String?,
    val patternRegex: Regex?,
    val jsRegexPattern: String?,
    val partyConstraint: PartyConstraint,
    val includedDomains: Set<String>,
    val excludedDomains: Set<String>,
  ) {
    fun matchesPageScope(sourceHost: String?): Boolean {
      if (excludedDomains.isNotEmpty() && sourceHost != null && matchesAnyDomain(sourceHost, excludedDomains)) {
        return false
      }
      if (includedDomains.isNotEmpty()) {
        if (sourceHost == null || !matchesAnyDomain(sourceHost, includedDomains)) {
          return false
        }
      }
      return true
    }

    fun matches(
      targetUrl: String,
      targetHost: String,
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

      if (!matchesPageScope(sourceHost)) return false

      return when (matchMode) {
        MatchMode.ANY -> true
        MatchMode.SUBDOMAIN -> {
          val target = anchoredHost ?: return false
          if (targetHost != target && !targetHost.endsWith(".$target")) {
            return false
          }
          patternRegex == null || patternRegex.containsMatchIn(afterAuthority)
        }
        MatchMode.URL_PREFIX -> patternRegex?.matches(targetUrl) == true
        MatchMode.UNANCHORED -> patternRegex?.containsMatchIn(targetUrl) == true
        MatchMode.REGEX -> patternRegex?.containsMatchIn(targetUrl) == true
      }
    }

    fun toJsSpec(): WebSocketRuleSpec? {
      val partyStr =
        when (partyConstraint) {
          PartyConstraint.ANY -> "any"
          PartyConstraint.THIRD_PARTY_ONLY -> "3p"
          PartyConstraint.FIRST_PARTY_ONLY -> "1p"
        }
      return when (matchMode) {
        MatchMode.ANY ->
          WebSocketRuleSpec(
            matchType = "any",
            pattern = "",
            isException = isException,
            important = important,
            partyConstraint = partyStr,
          )
        MatchMode.SUBDOMAIN ->
          WebSocketRuleSpec(
            matchType = "host",
            pattern = anchoredHost ?: return null,
            suffixRegex = jsRegexPattern,
            isException = isException,
            important = important,
            partyConstraint = partyStr,
          )
        MatchMode.URL_PREFIX,
        MatchMode.UNANCHORED,
        MatchMode.REGEX ->
          WebSocketRuleSpec(
            matchType = "regex",
            pattern = jsRegexPattern ?: return null,
            isException = isException,
            important = important,
            partyConstraint = partyStr,
          )
      }
    }
  }

  val isEmpty: Boolean
    get() = rules.isEmpty()

  val ruleCount: Int
    get() = rules.size

  fun evaluate(targetUrl: String, sourceUrl: String?): WebSocketRuleEvaluation {
    if (rules.isEmpty()) return WebSocketRuleEvaluation()
    val targetHost =
      RequestClassifier.extractNormalizedHostSupportingWebSocket(targetUrl)
        ?: return WebSocketRuleEvaluation()
    val afterAuthority = extractAfterAuthorityPrefix(targetUrl)
    val effectiveSource = sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
    val sourceHost = effectiveSource?.let { RequestClassifier.extractNormalizedHostSupportingWebSocket(it) }
    val party =
      if (effectiveSource != null) {
        RequestClassifier.classifyParty(targetUrl, effectiveSource)
      } else {
        PartyRelationship.FIRST_PARTY
      }

    var matchedImportantBlock: ParsedWebSocketRule? = null
    var matchedBlock: ParsedWebSocketRule? = null
    var matchedException: ParsedWebSocketRule? = null

    for (rule in rules) {
      if (!rule.matches(targetUrl, targetHost, afterAuthority, sourceHost, party)) continue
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
      return WebSocketRuleEvaluation(
        blocked = true,
        important = true,
        matchedFilter = matchedImportantBlock.rawRule,
        exceptionRule = null,
      )
    }
    if (matchedException != null) {
      return WebSocketRuleEvaluation(
        blocked = false,
        important = false,
        matchedFilter = null,
        exceptionRule = matchedException.rawRule,
      )
    }
    if (matchedBlock != null) {
      return WebSocketRuleEvaluation(
        blocked = true,
        important = false,
        matchedFilter = matchedBlock.rawRule,
        exceptionRule = null,
      )
    }
    return WebSocketRuleEvaluation()
  }

  fun exportSpecsForPage(pageUrl: String?, maxSpecs: Int = MAX_JS_RULES_PER_PAGE): List<WebSocketRuleSpec> {
    if (rules.isEmpty() || maxSpecs <= 0) return emptyList()
    val pageHost =
      pageUrl?.let { RequestClassifier.extractNormalizedHostSupportingWebSocket(it) }
        ?: return emptyList()
    val out = ArrayList<WebSocketRuleSpec>(minOf(rules.size, maxSpecs))
    for (rule in rules) {
      if (out.size >= maxSpecs) break
      if (!rule.matchesPageScope(pageHost)) continue
      rule.toJsSpec()?.let { out.add(it) }
    }
    return out
  }

  companion object {
    const val MAX_INDEXED_WEBSOCKET_RULES = 2048
    const val MAX_JS_RULES_PER_PAGE = 256
    val EMPTY = WebSocketRuleIndex(emptyList())

    fun parse(rulesText: String): WebSocketRuleIndex {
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
        if (pending.size >= MAX_INDEXED_WEBSOCKET_RULES) break
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue
        if (!line.contains("websocket", ignoreCase = true)) continue
        if (line.contains("##") || line.contains("#@#") || line.contains("#?#") || line.contains("#$#")) {
          continue
        }

        val isException = line.startsWith("@@")
        val body = if (isException) line.substring(2) else line
        val (pattern, options) = PageExceptionIndex.splitPatternAndOptions(body) ?: continue
        if (options.isEmpty()) continue

        var hasWebSocket = false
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
            "~websocket" -> {
              rejected = true
              break
            }
            "websocket" -> {
              hasWebSocket = true
              normalizedOpts.add("websocket")
            }
            "badfilter" -> hasBadfilter = true
            "important" -> {
              hasImportant = true
              normalizedOpts.add("important")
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

        if (rejected || !hasWebSocket) continue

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

      val compiled = ArrayList<ParsedWebSocketRule>(pending.size)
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

      return if (compiled.isEmpty()) EMPTY else WebSocketRuleIndex(compiled)
    }

    private fun compileRule(
      rawRule: String,
      isException: Boolean,
      important: Boolean,
      pattern: String,
      options: List<String>,
      partyConstraint: PartyConstraint,
    ): ParsedWebSocketRule? {
      val (includedDomains, excludedDomains) = parseDomainOption(options) ?: return null

      if (pattern.isEmpty() || pattern == "*" || pattern == "||*") {
        return ParsedWebSocketRule(
          rawRule = rawRule,
          rawPattern = pattern,
          isException = isException,
          important = important,
          matchMode = MatchMode.ANY,
          anchoredHost = null,
          patternRegex = null,
          jsRegexPattern = null,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("/") && pattern.endsWith("/") && pattern.length > 2) {
        val rawRegex = pattern.substring(1, pattern.length - 1)
        val validated = FilterPatternValidator.parseRegexLiteral("/$rawRegex/i") ?: return null
        val regex =
          try {
            Regex(validated.pattern, RegexOption.IGNORE_CASE)
          } catch (_: Exception) {
            return null
          }
        return ParsedWebSocketRule(
          rawRule = rawRule,
          rawPattern = pattern,
          isException = isException,
          important = important,
          matchMode = MatchMode.REGEX,
          anchoredHost = null,
          patternRegex = regex,
          jsRegexPattern = validated.pattern,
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
          val (fallbackRegex, jsSource) = compileAbpWildcardRegex(pattern, anchoredStart = false) ?: return null
          return ParsedWebSocketRule(
            rawRule = rawRule,
            rawPattern = pattern,
            isException = isException,
            important = important,
            matchMode = MatchMode.UNANCHORED,
            anchoredHost = null,
            patternRegex = fallbackRegex,
            jsRegexPattern = jsSource,
            partyConstraint = partyConstraint,
            includedDomains = includedDomains,
            excludedDomains = excludedDomains,
          )
        }
        val suffixPattern = if (delimIdx < 0) "" else rest.substring(delimIdx)
        val compiledSuffix =
          if (suffixPattern.isEmpty() || suffixPattern == "^" || suffixPattern == "^*") {
            null
          } else {
            compileAbpWildcardRegex(suffixPattern, anchoredStart = true) ?: return null
          }
        return ParsedWebSocketRule(
          rawRule = rawRule,
          rawPattern = pattern,
          isException = isException,
          important = important,
          matchMode = MatchMode.SUBDOMAIN,
          anchoredHost = rawHost,
          patternRegex = compiledSuffix?.first,
          jsRegexPattern = compiledSuffix?.second,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("|")) {
        val stripped = pattern.substring(1)
        val (prefixRegex, jsSource) = compileAbpWildcardRegex(stripped, anchoredStart = true) ?: return null
        return ParsedWebSocketRule(
          rawRule = rawRule,
          rawPattern = pattern,
          isException = isException,
          important = important,
          matchMode = MatchMode.URL_PREFIX,
          anchoredHost = null,
          patternRegex = prefixRegex,
          jsRegexPattern = jsSource,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      val (unanchoredRegex, jsSource) = compileAbpWildcardRegex(pattern, anchoredStart = false) ?: return null
      return ParsedWebSocketRule(
        rawRule = rawRule,
        rawPattern = pattern,
        isException = isException,
        important = important,
        matchMode = MatchMode.UNANCHORED,
        anchoredHost = null,
        patternRegex = unanchoredRegex,
        jsRegexPattern = jsSource,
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

    private fun compileAbpWildcardRegex(pattern: String, anchoredStart: Boolean): Pair<Regex, String>? {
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
            if (ch in "\\^$.|?*+()[]{}/") {
              sb.append('\\')
            }
            sb.append(ch)
          }
        }
        i += 1
      }
      val regexText = sb.toString()
      return try {
        Regex(regexText, RegexOption.IGNORE_CASE) to regexText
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
