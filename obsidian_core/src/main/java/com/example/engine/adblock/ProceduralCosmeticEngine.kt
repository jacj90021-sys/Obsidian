package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * Typed AST step for validated ABP/uBO extended `#?#` procedural cosmetic rules.
 *
 * Kotlin validates selector syntax, regex safety, and nesting bounds at filter-compile time so
 * webpage JavaScript never parses untrusted rule strings dynamically.
 */
@Serializable
data class ProceduralStepSpec(
  val op: String, // "query", "sub_query", "has_text", "upward", "has", "not"
  val selector: String = "",
  val pattern: String = "",
  val isRegex: Boolean = false,
  val flags: String = "",
  val depth: Int = 0,
  val nested: List<ProceduralStepSpec> = emptyList(),
)

@Serializable
data class ProceduralRuleSpec(
  val key: String,
  val steps: List<ProceduralStepSpec>,
)

/**
 * Bounded parser, validator, and host-scoped matcher for extended cosmetic `#?#` and `#@?#` rules.
 *
 * Supported procedural operators:
 * - `:has-text(text|/regex/flags)` and `:-abp-contains(...)`
 * - `:upward(depth)` (`1..16`) and `:upward(cssSelector|proceduralSelector)`
 * - `:has(...)` and `:not(...)` containing nested procedural or standard CSS chains (depth <= 3)
 * - Chained descendant/combinator CSS refinement steps after procedural operators
 *
 * Intentionally rejected / unsupported operators (never executed or partially simulated):
 * `:xpath(...)`, `:matches-css(...)`, `:matches-attr(...)`, `:matches-path(...)`,
 * `:matches-media(...)`, `:matches-prop(...)`, `:min-text-length(...)`, `:watch-attr(...)`,
 * `:style(...)`, `:remove()`, `:remove-attr(...)`, `:remove-class(...)`.
 */
class ProceduralCosmeticRuleIndex private constructor(
  private val genericRules: List<ParsedRule>,
  private val hostRules: Map<String, List<ParsedRule>>,
  private val hostExceptions: Map<String, List<ParsedException>>,
) {
  data class ParsedRule(
    val excludedHosts: Set<String>,
    val spec: ProceduralRuleSpec,
  )

  data class ParsedException(
    val excludedHosts: Set<String>,
    val suppressedKey: String?, // null => suppress all procedural rules for matched host
  )

  val isEmpty: Boolean
    get() = genericRules.isEmpty() && hostRules.isEmpty() && hostExceptions.isEmpty()

  val totalRuleCount: Int
    get() = genericRules.size + hostRules.values.sumOf { it.size }

  fun matchForUrl(
    url: String,
    genericHide: Boolean,
    nativeExceptions: List<String> = emptyList(),
  ): List<ProceduralRuleSpec> {
    if (isEmpty) return emptyList()
    val host = RequestClassifier.extractNormalizedHost(url) ?: return emptyList()

    val candidates = ArrayList<ProceduralRuleSpec>()
    val seenKeys = HashSet<String>()

    if (!genericHide) {
      for (rule in genericRules) {
        if (candidates.size >= MAX_RULES_PER_PAGE) break
        if (!matchesAnyDomain(host, rule.excludedHosts) && seenKeys.add(rule.spec.key)) {
          candidates.add(rule.spec)
        }
      }
    }

    val hostChain = hostHierarchyCandidates(host)
    for (candidateHost in hostChain) {
      val rulesForHost = hostRules[candidateHost] ?: continue
      for (rule in rulesForHost) {
        if (candidates.size >= MAX_RULES_PER_PAGE) break
        if (!matchesAnyDomain(host, rule.excludedHosts) && seenKeys.add(rule.spec.key)) {
          candidates.add(rule.spec)
        }
      }
    }

    if (candidates.isEmpty()) return emptyList()

    val suppressedKeys = HashSet<String>(nativeExceptions.size)
    for (exc in nativeExceptions) {
      val trimmed = exc.trim()
      if (trimmed.isNotEmpty()) suppressedKeys.add(trimmed)
    }

    var suppressAll = false
    for (candidateHost in hostChain) {
      val excList = hostExceptions[candidateHost] ?: continue
      for (exc in excList) {
        if (!matchesAnyDomain(host, exc.excludedHosts)) {
          if (exc.suppressedKey == null) {
            suppressAll = true
            break
          } else {
            suppressedKeys.add(exc.suppressedKey)
          }
        }
      }
      if (suppressAll) break
    }

    if (suppressAll) return emptyList()
    if (suppressedKeys.isEmpty()) return candidates
    return candidates.filter { it.key !in suppressedKeys }
  }

  private fun matchesAnyDomain(host: String, domainSet: Set<String>): Boolean {
    if (domainSet.isEmpty()) return false
    for (domain in domainSet) {
      if (host == domain || host.endsWith(".$domain")) {
        return true
      }
    }
    return false
  }

  private fun hostHierarchyCandidates(host: String): List<String> {
    if (!host.contains('.')) return listOf(host)
    val result = ArrayList<String>(4)
    result.add(host)
    var dotIdx = host.indexOf('.')
    while (dotIdx >= 0 && dotIdx + 1 < host.length) {
      result.add(host.substring(dotIdx + 1))
      dotIdx = host.indexOf('.', dotIdx + 1)
    }
    return result
  }

  companion object {
    const val MAX_INDEXED_PROCEDURAL_RULES = 1024
    const val MAX_RULES_PER_PAGE = 128
    const val MAX_UPWARD_DEPTH = 16
    const val MAX_NESTING_DEPTH = 3
    const val MAX_STEPS_PER_RULE = 8

    val EMPTY = ProceduralCosmeticRuleIndex(emptyList(), emptyMap(), emptyMap())

    private val PROCEDURAL_PSEUDO_NAMES =
      setOf("has-text", "-abp-contains", "upward")
    private val ALLOWED_STANDARD_FUNCTION_PSEUDOS =
      setOf(
        "not",
        "is",
        "where",
        "has",
        "nth-child",
        "nth-last-child",
        "nth-of-type",
        "nth-last-of-type",
        "lang",
        "dir",
        "-abp-has",
      )
    private val FORBIDDEN_BASE_SELECTORS = setOf("*", "html", "body", ":root")

    fun parse(rulesText: String): ProceduralCosmeticRuleIndex {
      if (rulesText.isBlank()) return EMPTY

      val generic = ArrayList<ParsedRule>()
      val byHost = HashMap<String, MutableList<ParsedRule>>()
      val excByHost = HashMap<String, MutableList<ParsedException>>()
      var accepted = 0

      for (rawLine in rulesText.lineSequence()) {
        if (accepted >= MAX_INDEXED_PROCEDURAL_RULES) break
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue

        val procExcIdx = line.indexOf("#@?#")
        if (procExcIdx >= 0) {
          val domainsPart = line.substring(0, procExcIdx).trim()
          val expr = line.substring(procExcIdx + 4).trim()
          val (included, excluded) = FilterPatternValidator.extractDomainTokens(domainsPart)
          if (included.isEmpty()) continue
          if (expr.isEmpty()) {
            val exc = ParsedException(excludedHosts = excluded, suppressedKey = null)
            for (host in included) {
              excByHost.getOrPut(host) { mutableListOf() }.add(exc)
            }
            accepted += 1
          } else {
            val exprBranches = splitTopLevelCommas(expr)
            if (exprBranches.isEmpty()) continue
            for (branch in exprBranches) {
              val exc = ParsedException(excludedHosts = excluded, suppressedKey = branch.trim())
              for (host in included) {
                excByHost.getOrPut(host) { mutableListOf() }.add(exc)
              }
            }
            accepted += 1
          }
          continue
        }

        val stdExcIdx = line.indexOf("#@#")
        if (stdExcIdx >= 0) {
          val domainsPart = line.substring(0, stdExcIdx).trim()
          val expr = line.substring(stdExcIdx + 3).trim()
          if (expr.isNotEmpty() && containsProceduralMarker(expr)) {
            val (included, excluded) = FilterPatternValidator.extractDomainTokens(domainsPart)
            if (included.isNotEmpty()) {
              for (branch in splitTopLevelCommas(expr)) {
                val exc = ParsedException(excludedHosts = excluded, suppressedKey = branch.trim())
                for (host in included) {
                  excByHost.getOrPut(host) { mutableListOf() }.add(exc)
                }
              }
              accepted += 1
            }
          }
          continue
        }

        val procRuleIdx = line.indexOf("#?#")
        if (procRuleIdx >= 0) {
          val domainsPart = line.substring(0, procRuleIdx).trim()
          val expr = line.substring(procRuleIdx + 3).trim()
          if (expr.isEmpty() || expr.startsWith("+js(")) continue

          val (included, excluded) = FilterPatternValidator.extractDomainTokens(domainsPart)
          val isGenericExclusionOnly = domainsPart.isNotEmpty() && included.isEmpty() && excluded.isNotEmpty()
          if (domainsPart.isNotEmpty() && included.isEmpty() && !isGenericExclusionOnly) continue

          val compiledSpecs = compileSelectorExpression(expr)
          if (compiledSpecs.isEmpty()) continue

          for (spec in compiledSpecs) {
            val entry = ParsedRule(excludedHosts = excluded, spec = spec)
            if (domainsPart.isEmpty() || isGenericExclusionOnly) {
              generic.add(entry)
            } else {
              for (host in included) {
                byHost.getOrPut(host) { mutableListOf() }.add(entry)
              }
            }
          }
          accepted += 1
        }
      }

      return if (generic.isEmpty() && byHost.isEmpty() && excByHost.isEmpty()) {
        EMPTY
      } else {
        ProceduralCosmeticRuleIndex(
          genericRules = generic,
          hostRules = byHost,
          hostExceptions = excByHost,
        )
      }
    }

    @VisibleForTesting
    fun compileSingleSelectorForTest(expr: String): ProceduralRuleSpec? =
      compileSelectorExpression(expr).firstOrNull()

    private fun compileSelectorExpression(rawExpr: String): List<ProceduralRuleSpec> {
      val trimmed = rawExpr.trim()
      if (trimmed.isEmpty() || trimmed.length > CosmeticSelectorSanitizer.MAX_SELECTOR_LENGTH) {
        return emptyList()
      }
      if (FilterPatternValidator.containsControlChars(trimmed)) return emptyList()
      val lower = trimmed.lowercase(Locale.US)
      if (lower.contains("</style") || lower.contains("</script")) return emptyList()

      val branches = splitTopLevelCommas(trimmed)
      if (branches.isEmpty() || branches.size > 16) return emptyList()

      val compiled = ArrayList<ProceduralRuleSpec>(branches.size)
      for (branch in branches) {
        val steps = compileChain(branch, depth = 0, isNested = false, allowRootless = false) ?: return emptyList()
        if (steps.isEmpty() || steps.size > MAX_STEPS_PER_RULE) return emptyList()
        // Reject trivial wildcards or empty base selectors at root level to prevent full-DOM scans.
        val firstStep = steps.first()
        if (firstStep.op != "query" || firstStep.selector.lowercase(Locale.US) in FORBIDDEN_BASE_SELECTORS) {
          return emptyList()
        }
        compiled.add(ProceduralRuleSpec(key = branch, steps = steps))
      }
      return compiled
    }

    private fun compileChain(
      rawSelector: String,
      depth: Int,
      isNested: Boolean,
      allowRootless: Boolean,
    ): List<ProceduralStepSpec>? {
      if (depth > MAX_NESTING_DEPTH) return null
      val trimmed = rawSelector.trim()
      if (trimmed.isEmpty() || trimmed.length > CosmeticSelectorSanitizer.MAX_SELECTOR_LENGTH) return null
      if (FilterPatternValidator.containsControlChars(trimmed)) return null
      val lower = trimmed.lowercase(Locale.US)
      if (lower.contains("</style") || lower.contains("</script")) return null
      if (!hasBalancedSelectorSyntax(trimmed)) return null

      var normalizedInput = trimmed
      if (isNested && (normalizedInput.startsWith(">") || normalizedInput.startsWith("+") || normalizedInput.startsWith("~"))) {
        normalizedInput = ":scope $normalizedInput"
      }

      val steps = ArrayList<ProceduralStepSpec>(4)
      var cursor = 0
      val len = normalizedInput.length
      val cssSegmentStart = StringBuilder()

      fun flushCssSegment(isSubQuery: Boolean): Boolean {
        val rawCss = cssSegmentStart.toString().trim()
        cssSegmentStart.clear()
        if (rawCss.isEmpty()) return true
        val cleaned =
          if (isSubQuery && (rawCss.startsWith(">") || rawCss.startsWith("+") || rawCss.startsWith("~"))) {
            ":scope $rawCss"
          } else {
            rawCss
          }
        val safe = CosmeticSelectorSanitizer.sanitizeCssSelector(cleaned) ?: return false
        if (!hasOnlyAllowedStandardPseudos(safe)) return false
        val opName = if (isSubQuery) "sub_query" else "query"
        steps.add(ProceduralStepSpec(op = opName, selector = safe))
        return true
      }

      var quoteChar: Char? = null
      var escaped = false
      var bracketDepth = 0

      while (cursor < len) {
        val ch = normalizedInput[cursor]
        if (escaped) {
          cssSegmentStart.append(ch)
          escaped = false
          cursor += 1
          continue
        }
        if (ch == '\\') {
          cssSegmentStart.append(ch)
          escaped = true
          cursor += 1
          continue
        }
        if (quoteChar != null) {
          cssSegmentStart.append(ch)
          if (ch == quoteChar) quoteChar = null
          cursor += 1
          continue
        }
        if (ch == '"' || ch == '\'') {
          quoteChar = ch
          cssSegmentStart.append(ch)
          cursor += 1
          continue
        }
        if (ch == '[') {
          bracketDepth += 1
          cssSegmentStart.append(ch)
          cursor += 1
          continue
        }
        if (ch == ']') {
          bracketDepth -= 1
          if (bracketDepth < 0) return null
          cssSegmentStart.append(ch)
          cursor += 1
          continue
        }

        if (ch == ':' && bracketDepth == 0) {
          // Check pseudo-class function starting at cursor
          val parsedPseudo = tryReadFunctionalPseudo(normalizedInput, cursor)
          if (parsedPseudo != null) {
            val (rawName, rawArg, nextCursor) = parsedPseudo
            val pseudoName = rawName.lowercase(Locale.US)
            val isProceduralHas =
              (pseudoName == "has" || pseudoName == "-abp-has") && containsProceduralMarker(rawArg)
            val isProceduralNot =
              pseudoName == "not" && containsProceduralMarker(rawArg)

            if (pseudoName in PROCEDURAL_PSEUDO_NAMES || isProceduralHas || isProceduralNot) {
              if (!flushCssSegment(isSubQuery = steps.isNotEmpty())) return null
              if (steps.isEmpty() && !allowRootless) {
                // Anchor missing before top-level procedural pseudo (e.g. root `:has-text(x)`) -> reject
                return null
              }
              val step =
                when (pseudoName) {
                  "has-text", "-abp-contains" -> buildHasTextStep(rawArg) ?: return null
                  "upward" -> buildUpwardStep(rawArg, depth) ?: return null
                  "has", "-abp-has" -> {
                    val nested = compileChain(rawArg, depth + 1, isNested = true, allowRootless = false) ?: return null
                    if (nested.isEmpty()) return null
                    ProceduralStepSpec(op = "has", nested = nested)
                  }
                  "not" -> {
                    val nested = compileChain(rawArg, depth + 1, isNested = false, allowRootless = true) ?: return null
                    if (nested.isEmpty()) return null
                    ProceduralStepSpec(op = "not", nested = nested)
                  }
                  else -> return null
                }
              steps.add(step)
              if (steps.size > MAX_STEPS_PER_RULE) return null
              cursor = nextCursor
              continue
            } else if (pseudoName !in ALLOWED_STANDARD_FUNCTION_PSEUDOS) {
              // Unknown or unsupported pseudo-function (e.g., `:matches-css`, `:xpath`, `:style`).
              return null
            } else {
              // Append standard functional pseudo completely (preserving nested args for CSS validation).
              cssSegmentStart.append(normalizedInput, cursor, nextCursor)
              cursor = nextCursor
              continue
            }
          }
        }

        cssSegmentStart.append(ch)
        cursor += 1
      }

      if (cssSegmentStart.isNotEmpty()) {
        if (!flushCssSegment(isSubQuery = steps.isNotEmpty())) return null
      }

      return if (steps.size in 1..MAX_STEPS_PER_RULE) steps else null
    }

    private fun buildHasTextStep(rawArg: String): ProceduralStepSpec? {
      val parsed = FilterPatternValidator.parsePattern(rawArg, allowEmpty = false) ?: return null
      return ProceduralStepSpec(
        op = "has_text",
        pattern = parsed.pattern,
        isRegex = parsed.isRegex,
        flags = parsed.flags,
      )
    }

    private fun buildUpwardStep(rawArg: String, depth: Int): ProceduralStepSpec? {
      val trimmed = rawArg.trim()
      if (trimmed.isEmpty()) return null
      val numeric = trimmed.toIntOrNull()
      if (numeric != null) {
        if (numeric !in 1..MAX_UPWARD_DEPTH) return null
        return ProceduralStepSpec(op = "upward", depth = numeric)
      }
      if (containsProceduralMarker(trimmed)) {
        val nested = compileChain(trimmed, depth + 1, isNested = false, allowRootless = true) ?: return null
        if (nested.isEmpty()) return null
        return ProceduralStepSpec(op = "upward", nested = nested)
      }
      val cleanCss = CosmeticSelectorSanitizer.sanitizeCssSelector(trimmed) ?: return null
      if (!hasOnlyAllowedStandardPseudos(cleanCss)) return null
      if (cleanCss.lowercase(Locale.US) in FORBIDDEN_BASE_SELECTORS) return null
      return ProceduralStepSpec(op = "upward", selector = cleanCss)
    }

    private data class FunctionalPseudoMatch(
      val name: String,
      val arg: String,
      val nextIndex: Int,
    )

    private fun tryReadFunctionalPseudo(input: String, colonIdx: Int): FunctionalPseudoMatch? {
      if (colonIdx + 1 >= input.length) return null
      // Distinguish ::pseudo-element vs :pseudo-func(
      if (input[colonIdx + 1] == ':') return null
      var idx = colonIdx + 1
      val nameStart = idx
      while (idx < input.length) {
        val c = input[idx]
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_') {
          idx += 1
        } else {
          break
        }
      }
      if (idx == nameStart || idx >= input.length || input[idx] != '(') {
        return null
      }
      val name = input.substring(nameStart, idx)
      val argStart = idx + 1
      var depth = 1
      var pos = argStart
      var quoteChar: Char? = null
      var escaped = false
      var inRegex = false
      while (pos < input.length && depth > 0) {
        val c = input[pos]
        if (escaped) {
          escaped = false
          pos += 1
          continue
        }
        if (c == '\\') {
          escaped = true
          pos += 1
          continue
        }
        if (quoteChar != null) {
          if (c == quoteChar) quoteChar = null
          pos += 1
          continue
        }
        if (c == '"' || c == '\'') {
          if (!inRegex) quoteChar = c
          pos += 1
          continue
        }
        if (!inRegex && c == '/' && pos == argStart) {
          inRegex = true
          pos += 1
          continue
        } else if (inRegex && c == '/') {
          inRegex = false
          pos += 1
          continue
        }
        if (!inRegex) {
          if (c == '(') depth += 1
          else if (c == ')') {
            depth -= 1
            if (depth == 0) {
              return FunctionalPseudoMatch(
                name = name,
                arg = input.substring(argStart, pos),
                nextIndex = pos + 1,
              )
            }
          }
        }
        pos += 1
      }
      return null
    }

    private fun hasOnlyAllowedStandardPseudos(selector: String): Boolean {
      var i = 0
      var quoteChar: Char? = null
      var escaped = false
      var bracketDepth = 0
      while (i < selector.length) {
        val c = selector[i]
        if (escaped) {
          escaped = false
          i += 1
          continue
        }
        if (c == '\\') {
          escaped = true
          i += 1
          continue
        }
        if (quoteChar != null) {
          if (c == quoteChar) quoteChar = null
          i += 1
          continue
        }
        if (c == '"' || c == '\'') {
          quoteChar = c
          i += 1
          continue
        }
        if (c == '[') {
          bracketDepth += 1
          i += 1
          continue
        }
        if (c == ']') {
          bracketDepth -= 1
          i += 1
          continue
        }
        if (c == ':' && bracketDepth == 0) {
          val match = tryReadFunctionalPseudo(selector, i)
          if (match != null) {
            val lowerName = match.name.lowercase(Locale.US)
            if (lowerName !in ALLOWED_STANDARD_FUNCTION_PSEUDOS) return false
            if (!hasOnlyAllowedStandardPseudos(match.arg)) return false
            i = match.nextIndex
            continue
          }
        }
        i += 1
      }
      return true
    }

    private fun containsProceduralMarker(expr: String): Boolean {
      val lower = expr.lowercase(Locale.US)
      return lower.contains(":has-text(") ||
        lower.contains(":-abp-contains(") ||
        lower.contains(":upward(")
    }

    private fun hasBalancedSelectorSyntax(selector: String): Boolean {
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
          if (ch == quoteChar) quoteChar = null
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

    private fun splitTopLevelCommas(input: String): List<String> {
      val result = ArrayList<String>(2)
      var parenDepth = 0
      var bracketDepth = 0
      var quoteChar: Char? = null
      var escaped = false
      var start = 0
      for (i in input.indices) {
        val ch = input[i]
        if (escaped) {
          escaped = false
          continue
        }
        if (ch == '\\') {
          escaped = true
          continue
        }
        if (quoteChar != null) {
          if (ch == quoteChar) quoteChar = null
          continue
        }
        when (ch) {
          '"', '\'' -> quoteChar = ch
          '(' -> parenDepth += 1
          ')' -> parenDepth -= 1
          '[' -> bracketDepth += 1
          ']' -> bracketDepth -= 1
          ',' -> if (parenDepth == 0 && bracketDepth == 0) {
            val part = input.substring(start, i).trim()
            if (part.isEmpty()) return emptyList()
            result.add(part)
            start = i + 1
          }
        }
      }
      if (escaped || quoteChar != null || parenDepth != 0 || bracketDepth != 0) {
        return emptyList()
      }
      val tail = input.substring(start).trim()
      if (tail.isEmpty()) return emptyList()
      result.add(tail)
      return result
    }
  }
}
