package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.Locale

@VisibleForTesting
enum class CspValidationStatus {
  VALID_FOR_META,
  UNSUPPORTED_HEADER_ONLY,
  UNSAFE_OR_DISALLOWED,
  INVALID,
}

@VisibleForTesting
data class CspValidationResult(
  val status: CspValidationStatus,
  val normalizedPolicy: String? = null,
  val headerOnlyDirectives: List<String> = emptyList(),
  val reason: String? = null,
)

@VisibleForTesting
data class CspEvaluationResult(
  val activePolicies: List<String> = emptyList(),
  val matchedRuleCount: Int = 0,
  val suppressedByExceptionCount: Int = 0,
  val unsupportedHeaderOnlyRules: List<String> = emptyList(),
) {
  companion object {
    val EMPTY = CspEvaluationResult()
  }
}

/**
 * Strictly validates and normalizes `$csp=` payloads for safe `<meta http-equiv="Content-Security-Policy">`
 * document-start injection in Android System WebView.
 *
 * Security & correctness invariants:
 * - Never strips or alters directives to "make a page work". If any directive in a rule is
 *   HTTP-header-only (`frame-ancestors`, `sandbox`), the entire rule is classified as
 *   [CspValidationStatus.UNSUPPORTED_HEADER_ONLY] and excluded from `<meta>` injection.
 * - Rejects `report-uri` / `report-to` telemetry exfiltration vectors, control characters,
 *   HTML/attribute breakout characters (`<`, `>`, `"`, `` ` ``, `\`), non-standard `javascript:`
 *   schemes, and unrecognized directives.
 */
@VisibleForTesting
object CspPolicyValidator {
  const val MAX_POLICY_LENGTH = 2048
  const val MAX_DIRECTIVES_PER_POLICY = 16
  const val MAX_TOKENS_PER_DIRECTIVE = 64

  private val HEADER_ONLY_DIRECTIVES = setOf("frame-ancestors", "sandbox")
  private val DISALLOWED_REPORTING_DIRECTIVES = setOf("report-uri", "report-to")
  private val VALUELESS_DIRECTIVES = setOf("upgrade-insecure-requests", "block-all-mixed-content")

  private val VALUED_DIRECTIVES =
    setOf(
      "default-src",
      "script-src",
      "script-src-elem",
      "script-src-attr",
      "style-src",
      "style-src-elem",
      "style-src-attr",
      "img-src",
      "connect-src",
      "font-src",
      "object-src",
      "media-src",
      "frame-src",
      "child-src",
      "worker-src",
      "manifest-src",
      "prefetch-src",
      "form-action",
      "base-uri",
      "trusted-types",
      "navigate-to",
    )

  private val ALLOWED_SOURCE_KEYWORDS =
    setOf(
      "'self'",
      "'none'",
      "'unsafe-inline'",
      "'unsafe-eval'",
      "'strict-dynamic'",
      "'unsafe-hashes'",
      "'wasm-unsafe-eval'",
      "'report-sample'",
    )

  private val ALLOWED_SCHEME_SOURCES =
    setOf(
      "http:",
      "https:",
      "data:",
      "blob:",
      "mediastream:",
      "filesystem:",
      "ws:",
      "wss:",
    )

  private val NONCE_REGEX = Regex("^'nonce-[A-Za-z0-9+/_-]{1,256}={0,2}'$")
  private val HASH_REGEX = Regex("^'sha(256|384|512)-[A-Za-z0-9+/_-]{1,256}={0,2}'$")
  private val TRUSTED_TYPES_NAME_REGEX = Regex("^[A-Za-z0-9._/@:%-]+$")
  private val HOST_SOURCE_REGEX =
    Regex(
      "^(?:(?:https?|wss?)://)?(?:\\*\\.|\\*|\\[?[a-zA-Z0-9._-]+\\]?)(?::(?:\\*|\\d{1,5}))?(?:/[A-Za-z0-9._~!$&'()*+,;=:@%/-]*)?$"
    )
  private val WHITESPACE_REGEX = Regex("\\s+")

  fun validateForMeta(rawPolicy: String?): CspValidationResult {
    if (rawPolicy == null) {
      return CspValidationResult(status = CspValidationStatus.INVALID, reason = "Null policy")
    }
    val trimmed = rawPolicy.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_POLICY_LENGTH) {
      return CspValidationResult(status = CspValidationStatus.INVALID, reason = "Empty or oversized policy")
    }
    if (FilterPatternValidator.containsControlChars(trimmed)) {
      return CspValidationResult(status = CspValidationStatus.INVALID, reason = "Control characters rejected")
    }
    for (ch in trimmed) {
      if (ch == '<' || ch == '>' || ch == '"' || ch == '`' || ch == '\\' || ch == '{' || ch == '}' || ch == ',') {
        return CspValidationResult(
          status = CspValidationStatus.UNSAFE_OR_DISALLOWED,
          reason = "Disallowed character '$ch' in CSP policy",
        )
      }
    }

    val rawDirectives = trimmed.split(';').map { it.trim() }.filter { it.isNotEmpty() }
    if (rawDirectives.isEmpty() || rawDirectives.size > MAX_DIRECTIVES_PER_POLICY) {
      return CspValidationResult(status = CspValidationStatus.INVALID, reason = "No valid directives or limit exceeded")
    }

    val normalizedParts = ArrayList<String>(rawDirectives.size)
    val seenDirectives = HashSet<String>(rawDirectives.size)
    val headerOnlyFound = ArrayList<String>(2)

    for (rawDir in rawDirectives) {
      val tokens = rawDir.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
      if (tokens.isEmpty() || tokens.size > MAX_TOKENS_PER_DIRECTIVE) {
        return CspValidationResult(status = CspValidationStatus.INVALID, reason = "Invalid directive token count")
      }
      val name = tokens[0].lowercase(Locale.US)

      if (name in HEADER_ONLY_DIRECTIVES) {
        headerOnlyFound.add(name)
        continue
      }
      if (name in DISALLOWED_REPORTING_DIRECTIVES) {
        return CspValidationResult(
          status = CspValidationStatus.UNSAFE_OR_DISALLOWED,
          reason = "Reporting directive '$name' is disallowed",
        )
      }
      if (!seenDirectives.add(name)) {
        return CspValidationResult(
          status = CspValidationStatus.INVALID,
          reason = "Duplicate directive '$name' within single policy",
        )
      }

      if (name in VALUELESS_DIRECTIVES) {
        if (tokens.size != 1) {
          return CspValidationResult(
            status = CspValidationStatus.INVALID,
            reason = "Valueless directive '$name' must not include parameters",
          )
        }
        normalizedParts.add(name)
        continue
      }

      if (name == "require-trusted-types-for") {
        if (tokens.size != 2 || tokens[1].lowercase(Locale.US) != "'script'") {
          return CspValidationResult(
            status = CspValidationStatus.INVALID,
            reason = "Unsupported require-trusted-types-for value",
          )
        }
        normalizedParts.add("$name 'script'")
        continue
      }

      if (name == "trusted-types") {
        if (tokens.size < 2) {
          return CspValidationResult(status = CspValidationStatus.INVALID, reason = "Missing trusted-types values")
        }
        val ttTokens = ArrayList<String>(tokens.size)
        ttTokens.add(name)
        for (i in 1 until tokens.size) {
          val expr = tokens[i]
          val lower = expr.lowercase(Locale.US)
          if (lower == "'none'" || lower == "'allow-duplicates'" || expr == "*" || TRUSTED_TYPES_NAME_REGEX.matches(expr)) {
            ttTokens.add(if (lower.startsWith("'")) lower else expr)
          } else {
            return CspValidationResult(status = CspValidationStatus.INVALID, reason = "Invalid trusted-types token")
          }
        }
        normalizedParts.add(ttTokens.joinToString(" "))
        continue
      }

      if (name !in VALUED_DIRECTIVES) {
        return CspValidationResult(
          status = CspValidationStatus.INVALID,
          reason = "Unrecognized or unsupported CSP directive '$name'",
        )
      }

      if (tokens.size < 2) {
        return CspValidationResult(
          status = CspValidationStatus.INVALID,
          reason = "Directive '$name' missing source expressions",
        )
      }

      val dirTokens = ArrayList<String>(tokens.size)
      dirTokens.add(name)
      for (i in 1 until tokens.size) {
        val normalizedExpr = normalizeAndValidateSourceExpr(tokens[i])
          ?: return CspValidationResult(
            status = CspValidationStatus.INVALID,
            reason = "Invalid source expression in '$name'",
          )
        dirTokens.add(normalizedExpr)
      }
      normalizedParts.add(dirTokens.joinToString(" "))
    }

    if (headerOnlyFound.isNotEmpty()) {
      return CspValidationResult(
        status = CspValidationStatus.UNSUPPORTED_HEADER_ONLY,
        normalizedPolicy = null,
        headerOnlyDirectives = headerOnlyFound.distinct(),
        reason = "HTTP-header-only directives cannot be enforced via <meta>: ${headerOnlyFound.joinToString(", ")}",
      )
    }

    if (normalizedParts.isEmpty()) {
      return CspValidationResult(status = CspValidationStatus.INVALID, reason = "No valid directives parsed")
    }

    return CspValidationResult(
      status = CspValidationStatus.VALID_FOR_META,
      normalizedPolicy = normalizedParts.joinToString("; "),
    )
  }

  private fun normalizeAndValidateSourceExpr(rawToken: String): String? {
    val token = rawToken.trim()
    if (token.isEmpty() || token.length > 512) return null
    val lower = token.lowercase(Locale.US)

    if (token == "*") return "*"

    if (token.startsWith("'") || token.endsWith("'")) {
      if (lower in ALLOWED_SOURCE_KEYWORDS) return lower
      if (NONCE_REGEX.matches(token) || HASH_REGEX.matches(token)) return token
      return null
    }

    if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") ||
      lower.startsWith("file:") || lower.startsWith("intent:")
    ) {
      return null
    }

    if (lower.endsWith(":") && lower in ALLOWED_SCHEME_SOURCES) {
      return lower
    }

    if (lower.endsWith(":") && !lower.contains('/')) {
      // Unknown bare scheme source
      return null
    }

    if (!HOST_SOURCE_REGEX.matches(token)) return null
    val schemeSep = token.indexOf("://")
    return if (schemeSep > 0) {
      val schemeLower = token.substring(0, schemeSep).lowercase(Locale.US)
      if (schemeLower !in setOf("http", "https", "ws", "wss")) return null
      val rest = token.substring(schemeSep + 3)
      val slashIdx = rest.indexOf('/')
      if (slashIdx >= 0) {
        "$schemeLower://${rest.substring(0, slashIdx).lowercase(Locale.US)}${rest.substring(slashIdx)}"
      } else {
        "$schemeLower://${rest.lowercase(Locale.US)}"
      }
    } else {
      val slashIdx = token.indexOf('/')
      if (slashIdx >= 0) {
        "${token.substring(0, slashIdx).lowercase(Locale.US)}${token.substring(slashIdx)}"
      } else {
        token.lowercase(Locale.US)
      }
    }
  }
}

/**
 * Clean-room ABP/uBO `$csp` filter index for top-level documents.
 *
 * Supports:
 * - `$csp=<policy>` rules (validated strictly through [CspPolicyValidator])
 * - Blanket exceptions (`@@...$csp`) and policy-specific exceptions (`@@...$csp=<policy>`)
 * - `$important` precedence over `$csp` exception rules
 * - `$domain=` / `$from=` (including `~` exclusions), `$third-party`/`$3p`, `$1p`/`~third-party`
 * - `$badfilter` cancellation (independent of option order and policy whitespace)
 * - Classifying header-only rules (`frame-ancestors`, `sandbox`) honestly as unsupported without
 *   weakening or silently mutating rules.
 */
@VisibleForTesting
class CspRuleIndex private constructor(
  private val rules: List<ParsedCspRule>,
  val rejectedInvalidRuleCount: Int,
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

  internal data class ParsedCspRule(
    val rawRule: String,
    val isException: Boolean,
    val important: Boolean,
    val isHeaderOnlyUnsupported: Boolean,
    val normalizedPolicy: String?,
    val matchMode: HostMatchMode,
    val anchoredHost: String?,
    val patternRegex: Regex?,
    val partyConstraint: PartyConstraint,
    val includedDomains: Set<String>,
    val excludedDomains: Set<String>,
  ) {
    fun matches(
      targetUrl: String,
      targetHost: String,
      afterAuthority: String,
      sourceHost: String?,
      party: PartyRelationship,
    ): Boolean {
      when (partyConstraint) {
        PartyConstraint.ANY -> Unit
        PartyConstraint.THIRD_PARTY_ONLY -> if (party != PartyRelationship.THIRD_PARTY) return false
        PartyConstraint.FIRST_PARTY_ONLY -> if (party != PartyRelationship.FIRST_PARTY) return false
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
          if (targetHost != target && !targetHost.endsWith(".$target")) {
            return false
          }
          patternRegex == null || patternRegex.containsMatchIn(afterAuthority)
        }
        HostMatchMode.URL_PREFIX -> patternRegex?.matches(targetUrl) == true
        HostMatchMode.UNANCHORED -> patternRegex?.containsMatchIn(targetUrl) == true
        HostMatchMode.REGEX -> patternRegex?.containsMatchIn(targetUrl) == true
      }
    }
  }

  val ruleCount: Int
    get() = rules.count { !it.isException && !it.isHeaderOnlyUnsupported }

  val totalIndexedRuleCount: Int
    get() = rules.size

  val isEmpty: Boolean
    get() = rules.isEmpty()

  fun evaluate(targetUrl: String, sourceUrl: String? = null): CspEvaluationResult {
    if (rules.isEmpty()) return CspEvaluationResult.EMPTY
    val targetHost = RequestClassifier.extractNormalizedHost(targetUrl) ?: return CspEvaluationResult.EMPTY
    val afterAuthority = extractAfterAuthorityPrefix(targetUrl)
    val effectiveSource = sourceUrl?.trim()?.takeIf { it.isNotEmpty() }
    val sourceHost = effectiveSource?.let { RequestClassifier.extractNormalizedHost(it) } ?: targetHost
    val party =
      if (effectiveSource != null) {
        RequestClassifier.classifyParty(targetUrl, effectiveSource)
      } else {
        PartyRelationship.FIRST_PARTY
      }

    var blanketExceptionMatched = false
    val exceptedPolicies = HashSet<String>()
    val matchingPolicies = ArrayList<ParsedCspRule>()
    val unsupportedHeaderOnly = ArrayList<String>()

    for (rule in rules) {
      if (!rule.matches(targetUrl, targetHost, afterAuthority, sourceHost, party)) continue
      if (rule.isException) {
        val policy = rule.normalizedPolicy
        if (policy == null) {
          blanketExceptionMatched = true
        } else {
          exceptedPolicies.add(policy)
        }
      } else if (rule.isHeaderOnlyUnsupported) {
        unsupportedHeaderOnly.add(rule.rawRule)
      } else if (rule.normalizedPolicy != null) {
        matchingPolicies.add(rule)
      }
    }

    if (matchingPolicies.isEmpty() && unsupportedHeaderOnly.isEmpty()) {
      return CspEvaluationResult.EMPTY
    }

    val active = ArrayList<String>(matchingPolicies.size.coerceAtMost(MAX_ACTIVE_POLICIES_PER_PAGE))
    val seenPolicies = HashSet<String>(matchingPolicies.size)
    var suppressedCount = 0

    for (rule in matchingPolicies) {
      val policy = rule.normalizedPolicy ?: continue
      val cancelledByException =
        !rule.important && (blanketExceptionMatched || policy in exceptedPolicies)
      if (cancelledByException) {
        suppressedCount += 1
        continue
      }
      if (seenPolicies.add(policy)) {
        if (active.size < MAX_ACTIVE_POLICIES_PER_PAGE) {
          active.add(policy)
        }
      }
    }

    return CspEvaluationResult(
      activePolicies = active,
      matchedRuleCount = matchingPolicies.size,
      suppressedByExceptionCount = suppressedCount,
      unsupportedHeaderOnlyRules = unsupportedHeaderOnly,
    )
  }

  companion object {
    const val MAX_INDEXED_CSP_RULES = 2048
    const val MAX_ACTIVE_POLICIES_PER_PAGE = 16
    val EMPTY = CspRuleIndex(emptyList(), 0)

    fun parse(rulesText: String): CspRuleIndex {
      if (rulesText.isBlank()) return EMPTY

      data class PendingRule(
        val canonicalKey: String,
        val rawRule: String,
        val isException: Boolean,
        val important: Boolean,
        val isHeaderOnlyUnsupported: Boolean,
        val normalizedPolicy: String?,
        val pattern: String,
        val options: List<String>,
        val partyConstraint: PartyConstraint,
      )

      val badfilteredKeys = HashSet<String>()
      val pending = ArrayList<PendingRule>()
      var rejectedInvalid = 0

      for (rawLine in rulesText.lineSequence()) {
        if (pending.size >= MAX_INDEXED_CSP_RULES) break
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue
        if (!line.contains("csp", ignoreCase = true)) continue
        if (line.contains("##") || line.contains("#@#") || line.contains("#?#") || line.contains("#$#")) {
          continue
        }

        val isException = line.startsWith("@@")
        val body = if (isException) line.substring(2) else line
        val (pattern, options) = PageExceptionIndex.splitPatternAndOptions(body) ?: continue
        if (options.isEmpty()) continue

        var hasCsp = false
        var rawCspValue: String? = null
        var hasImportant = false
        var hasBadfilter = false
        var partyConstraint = PartyConstraint.ANY
        var rejected = false
        val normalizedOpts = ArrayList<String>(options.size)

        for (rawOpt in options) {
          val opt = rawOpt.trim()
          if (opt.isEmpty()) continue
          val eqIdx = opt.indexOf('=')
          val keyLower = (if (eqIdx >= 0) opt.substring(0, eqIdx) else opt).trim().lowercase(Locale.US)
          when (keyLower) {
            "~csp" -> {
              rejected = true
              break
            }
            "csp" -> {
              if (hasCsp) {
                rejected = true
                break
              }
              hasCsp = true
              rawCspValue =
                if (eqIdx >= 0) {
                  opt.substring(eqIdx + 1).trim().takeIf { it.isNotEmpty() }
                } else {
                  null
                }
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
            else -> normalizedOpts.add(opt.lowercase(Locale.US))
          }
        }

        if (rejected || !hasCsp) continue

        if (!isException && rawCspValue == null) {
          rejectedInvalid += 1
          continue
        }

        var isHeaderOnlyUnsupported = false
        val normalizedPolicy: String? =
          if (rawCspValue != null) {
            val validation = CspPolicyValidator.validateForMeta(rawCspValue)
            when (validation.status) {
              CspValidationStatus.VALID_FOR_META -> validation.normalizedPolicy
              CspValidationStatus.UNSUPPORTED_HEADER_ONLY -> {
                isHeaderOnlyUnsupported = true
                rawCspValue.lowercase(Locale.US)
              }
              CspValidationStatus.UNSAFE_OR_DISALLOWED,
              CspValidationStatus.INVALID -> {
                rejectedInvalid += 1
                continue
              }
            }
          } else {
            null
          }

        if (normalizedPolicy != null) {
          normalizedOpts.add("csp=$normalizedPolicy")
        } else {
          normalizedOpts.add("csp")
        }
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
              isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
              normalizedPolicy = if (isHeaderOnlyUnsupported) null else normalizedPolicy,
              pattern = pattern,
              options = options,
              partyConstraint = partyConstraint,
            )
          )
        }
      }

      if (pending.isEmpty()) {
        return if (rejectedInvalid == 0) EMPTY else CspRuleIndex(emptyList(), rejectedInvalid)
      }

      val compiled = ArrayList<ParsedCspRule>(pending.size)
      for (candidate in pending) {
        if (candidate.canonicalKey in badfilteredKeys) continue
        compileRule(
          rawRule = candidate.rawRule,
          isException = candidate.isException,
          important = candidate.important,
          isHeaderOnlyUnsupported = candidate.isHeaderOnlyUnsupported,
          normalizedPolicy = candidate.normalizedPolicy,
          pattern = candidate.pattern,
          options = candidate.options,
          partyConstraint = candidate.partyConstraint,
        )?.let { compiled.add(it) }
      }

      return if (compiled.isEmpty() && rejectedInvalid == 0) {
        EMPTY
      } else {
        CspRuleIndex(compiled, rejectedInvalid)
      }
    }

    private fun compileRule(
      rawRule: String,
      isException: Boolean,
      important: Boolean,
      isHeaderOnlyUnsupported: Boolean,
      normalizedPolicy: String?,
      pattern: String,
      options: List<String>,
      partyConstraint: PartyConstraint,
    ): ParsedCspRule? {
      val (includedDomains, excludedDomains) = parseDomainOption(options) ?: return null

      if (pattern.isEmpty() || pattern == "*" || pattern == "||*") {
        return ParsedCspRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
          normalizedPolicy = normalizedPolicy,
          matchMode = HostMatchMode.ANY,
          anchoredHost = null,
          patternRegex = null,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      if (pattern.startsWith("/") && pattern.endsWith("/") && pattern.length > 2) {
        val validated = FilterPatternValidator.parseRegexLiteral(pattern) ?: return null
        val regex =
          try {
            Regex(validated.pattern, RegexOption.IGNORE_CASE)
          } catch (_: Exception) {
            return null
          }
        return ParsedCspRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
          normalizedPolicy = normalizedPolicy,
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
          return ParsedCspRule(
            rawRule = rawRule,
            isException = isException,
            important = important,
            isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
            normalizedPolicy = normalizedPolicy,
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
        return ParsedCspRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
          normalizedPolicy = normalizedPolicy,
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
        return ParsedCspRule(
          rawRule = rawRule,
          isException = isException,
          important = important,
          isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
          normalizedPolicy = normalizedPolicy,
          matchMode = HostMatchMode.URL_PREFIX,
          anchoredHost = null,
          patternRegex = prefixRegex,
          partyConstraint = partyConstraint,
          includedDomains = includedDomains,
          excludedDomains = excludedDomains,
        )
      }

      val unanchoredRegex = compileAbpWildcardRegex(pattern, anchoredStart = false) ?: return null
      return ParsedCspRule(
        rawRule = rawRule,
        isException = isException,
        important = important,
        isHeaderOnlyUnsupported = isHeaderOnlyUnsupported,
        normalizedPolicy = normalizedPolicy,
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
