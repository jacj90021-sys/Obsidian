package com.example.engine.adblock

import androidx.annotation.VisibleForTesting
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class ScriptletInvocation(
  val canonicalName: String,
  val args: List<String>,
) {
  val signature: String
    get() =
      if (args.isEmpty()) {
        canonicalName
      } else {
        "$canonicalName(${args.joinToString(",")})"
      }
}

@Serializable
private data class JsonMatchSpec(
  val pattern: String = "",
  val isRegex: Boolean = false,
  val flags: String = "",
  val negated: Boolean = false,
)

@Serializable
private data class JsonPrunePathSpec(
  val segments: List<String>,
  val negated: Boolean = false,
)

/**
 * Controlled, clean-room scriptlet registry and ABP/uBO `+js(...)` rule index for Obsidian.
 *
 * Implements a bounded allowlist of Obsidian-authored clean-room scriptlets:
 * - `no-op` (`noopfn`)
 * - `set-constant` (`set`)
 * - `prevent-eval`
 * - `abort-on-property-read` (`aopr`)
 * - `abort-on-property-write` (`aopw`)
 * - `abort-current-script` (`acs`, `abort-current-inline-script`)
 * - `prevent-addEventListener` (`aeld`, `addEventListener-defuser`, `no-addEventListener`)
 * - `json-prune` (`prune-json`)
 * - `no-setTimeout-if` (`nostif`, `setTimeout-defuser`, `std`)
 * - `no-setInterval-if` (`nosiif`, `setInterval-defuser`, `sid`)
 * - `no-window-open-if` (`nowoif`, `window-open-defuser`)
 * - `nowebrtc` (`disable-webrtc`, `no-webrtc`)
 *
 * Security invariants:
 * - Arbitrary filter text is NEVER evaluated or interpolated unvalidated into JS.
 * - Unknown or unsupported scriptlet names (e.g. `rmnt`, `json-edit`, `trusted-set-cookie`)
 *   return `null` and are ignored without false claims.
 * - Target property chains and JSON paths strictly block `__proto__`, `prototype`, `constructor`,
 *   `eval`, and `Function`.
 */
object ScriptletRegistry {
  private val IDENTIFIER_SEGMENT_REGEX = Regex("^[A-Za-z_\$][A-Za-z0-9_\$]{0,63}$")
  private val JSON_PATH_KEY_REGEX = Regex("^[A-Za-z0-9_\\-\$]{1,64}$")
  private val NUMERIC_LITERAL_REGEX = Regex("^-?\\d{1,12}(?:\\.\\d{1,6})?$")
  private val BLOCKED_PROPERTY_SEGMENTS =
    setOf("__proto__", "prototype", "constructor", "eval", "function")

  private const val MAX_CHAIN_DEPTH = 6
  private const val MAX_JSON_PRUNE_PATHS = 24
  private const val MAX_JSON_PRUNE_DEPTH = 12

  private val SUPPORTED_CANONICAL_SCRIPTLETS =
    setOf(
      "no-op",
      "set-constant",
      "prevent-eval",
      "abort-on-property-read",
      "abort-on-property-write",
      "abort-current-script",
      "prevent-addEventListener",
      "json-prune",
      "no-setTimeout-if",
      "no-setInterval-if",
      "no-window-open-if",
      "nowebrtc",
    )

  private val ALIAS_TO_CANONICAL =
    mapOf(
      "no-op" to "no-op",
      "no-op.js" to "no-op",
      "noopfn" to "no-op",
      "noopfn.js" to "no-op",
      "set-constant" to "set-constant",
      "set-constant.js" to "set-constant",
      "set" to "set-constant",
      "set.js" to "set-constant",
      "prevent-eval" to "prevent-eval",
      "prevent-eval.js" to "prevent-eval",
      "abort-on-property-read" to "abort-on-property-read",
      "abort-on-property-read.js" to "abort-on-property-read",
      "aopr" to "abort-on-property-read",
      "aopr.js" to "abort-on-property-read",
      "abort-on-property-write" to "abort-on-property-write",
      "abort-on-property-write.js" to "abort-on-property-write",
      "aopw" to "abort-on-property-write",
      "aopw.js" to "abort-on-property-write",
      "abort-current-script" to "abort-current-script",
      "abort-current-script.js" to "abort-current-script",
      "abort-current-inline-script" to "abort-current-script",
      "abort-current-inline-script.js" to "abort-current-script",
      "acs" to "abort-current-script",
      "acs.js" to "abort-current-script",
      "prevent-addeventlistener" to "prevent-addEventListener",
      "prevent-addeventlistener.js" to "prevent-addEventListener",
      "addeventlistener-defuser" to "prevent-addEventListener",
      "addeventlistener-defuser.js" to "prevent-addEventListener",
      "no-addeventlistener" to "prevent-addEventListener",
      "no-addeventlistener.js" to "prevent-addEventListener",
      "aeld" to "prevent-addEventListener",
      "aeld.js" to "prevent-addEventListener",
      "json-prune" to "json-prune",
      "json-prune.js" to "json-prune",
      "prune-json" to "json-prune",
      "prune-json.js" to "json-prune",
      "no-settimeout-if" to "no-setTimeout-if",
      "no-settimeout-if.js" to "no-setTimeout-if",
      "settimeout-defuser" to "no-setTimeout-if",
      "settimeout-defuser.js" to "no-setTimeout-if",
      "nostif" to "no-setTimeout-if",
      "nostif.js" to "no-setTimeout-if",
      "std" to "no-setTimeout-if",
      "std.js" to "no-setTimeout-if",
      "no-setinterval-if" to "no-setInterval-if",
      "no-setinterval-if.js" to "no-setInterval-if",
      "setinterval-defuser" to "no-setInterval-if",
      "setinterval-defuser.js" to "no-setInterval-if",
      "nosiif" to "no-setInterval-if",
      "nosiif.js" to "no-setInterval-if",
      "sid" to "no-setInterval-if",
      "sid.js" to "no-setInterval-if",
      "no-window-open-if" to "no-window-open-if",
      "no-window-open-if.js" to "no-window-open-if",
      "window-open-defuser" to "no-window-open-if",
      "window-open-defuser.js" to "no-window-open-if",
      "nowoif" to "no-window-open-if",
      "nowoif.js" to "no-window-open-if",
      "nowebrtc" to "nowebrtc",
      "nowebrtc.js" to "nowebrtc",
      "disable-webrtc" to "nowebrtc",
      "disable-webrtc.js" to "nowebrtc",
      "no-webrtc" to "nowebrtc",
      "no-webrtc.js" to "nowebrtc",
    )

  fun canonicalizeName(scriptletName: String): String? {
    val clean = FilterPatternValidator.stripMatchingOuterQuotes(scriptletName.trim()).lowercase(Locale.US)
    return ALIAS_TO_CANONICAL[clean]
  }

  fun isSupported(scriptletName: String): Boolean {
    val canonical = canonicalizeName(scriptletName) ?: return false
    return canonical in SUPPORTED_CANONICAL_SCRIPTLETS
  }

  fun validateInvocation(scriptletName: String, args: List<String>): ScriptletInvocation? {
    val canonical = canonicalizeName(scriptletName) ?: return null
    val body = buildInvocationBody(canonical, args) ?: return null
    if (body.isEmpty()) return null
    val normalizedArgs =
      when (canonical) {
        "no-op",
        "abort-on-property-read",
        "abort-on-property-write" -> listOf(FilterPatternValidator.stripMatchingOuterQuotes(args.first().trim()))
        "set-constant" ->
          listOf(
            FilterPatternValidator.stripMatchingOuterQuotes(args.first().trim()),
            normalizeConstantArg(args.getOrNull(1)),
          )
        "prevent-eval", "nowebrtc" -> emptyList()
        "abort-current-script" -> {
          val target = FilterPatternValidator.stripMatchingOuterQuotes(args.first().trim())
          val search = FilterPatternValidator.parsePattern(args.getOrNull(1), allowEmpty = true)?.raw.orEmpty()
          val ctx = FilterPatternValidator.parsePattern(args.getOrNull(2), allowEmpty = true)?.raw.orEmpty()
          when {
            ctx.isNotEmpty() -> listOf(target, search, ctx)
            search.isNotEmpty() -> listOf(target, search)
            else -> listOf(target)
          }
        }
        "prevent-addEventListener" -> {
          val t = FilterPatternValidator.parsePattern(args.getOrNull(0), allowEmpty = true)?.raw.orEmpty()
          val h = FilterPatternValidator.parsePattern(args.getOrNull(1), allowEmpty = true)?.raw.orEmpty()
          when {
            h.isNotEmpty() -> listOf(t, h)
            t.isNotEmpty() -> listOf(t)
            else -> emptyList()
          }
        }
        "json-prune" -> {
          val removeNorm = normalizeJsonPathsString(args.firstOrNull()) ?: return null
          val obligNorm = normalizeJsonPathsOptional(args.getOrNull(1), allowNegation = true) ?: return null
          val stackNorm = FilterPatternValidator.parsePattern(args.getOrNull(2), allowEmpty = true)?.raw.orEmpty()
          when {
            stackNorm.isNotEmpty() -> listOf(removeNorm, obligNorm, stackNorm)
            obligNorm.isNotEmpty() -> listOf(removeNorm, obligNorm)
            else -> listOf(removeNorm)
          }
        }
        "no-setTimeout-if", "no-setInterval-if" -> {
          val needle = FilterPatternValidator.parsePattern(args.getOrNull(0), allowEmpty = true)?.raw.orEmpty()
          val delay = normalizeDelayArg(args.getOrNull(1)).orEmpty()
          when {
            delay.isNotEmpty() -> listOf(needle, delay)
            needle.isNotEmpty() -> listOf(needle)
            else -> emptyList()
          }
        }
        "no-window-open-if" -> {
          val raw = args.getOrNull(0)?.trim().orEmpty()
          val unwrapped = FilterPatternValidator.stripMatchingOuterQuotes(raw)
          if (unwrapped.isEmpty()) emptyList() else listOf(unwrapped)
        }
        else -> return null
      }
    return ScriptletInvocation(canonicalName = canonical, args = normalizedArgs)
  }

  fun generateScript(scriptletName: String, args: List<String>): String? {
    val canonical = canonicalizeName(scriptletName) ?: return null
    return buildInvocationBody(canonical, args)
  }

  internal fun buildInvocationBody(canonicalName: String, args: List<String>): String? {
    return when (canonicalName) {
      "no-op" -> {
        if (args.size > 1) return null
        val parts = parseSafePropertyChain(args.firstOrNull()) ?: return null
        val partsJson = Json.encodeToString(parts)
        """
        try {
          if (typeof window !== 'undefined') {
            const parts = $partsJson;
            let obj = window;
            for (let i = 0; i < parts.length - 1; i += 1) {
              const key = parts[i];
              if (!obj || (typeof obj !== 'object' && typeof obj !== 'function') || !Object.prototype.hasOwnProperty.call(obj, key)) {
                obj = null;
                break;
              }
              obj = obj[key];
            }
            const last = parts[parts.length - 1];
            if (obj && typeof obj[last] === 'function') {
              obj[last] = function() {};
            }
          }
        } catch (_e) {}
        """.trimIndent()
      }

      "set-constant" -> {
        if (args.size > 2) return null
        val parts = parseSafePropertyChain(args.firstOrNull()) ?: return null
        val safeValueJs = resolveSafeConstantJs(args.getOrNull(1)) ?: return null
        val partsJson = Json.encodeToString(parts)
        """
        try {
          if (typeof window !== 'undefined') {
            const parts = $partsJson;
            let obj = window;
            for (let i = 0; i < parts.length - 1; i += 1) {
              const key = parts[i];
              if (!obj || (typeof obj !== 'object' && typeof obj !== 'function')) {
                obj = null;
                break;
              }
              if (!Object.prototype.hasOwnProperty.call(obj, key) || obj[key] === null || (typeof obj[key] !== 'object' && typeof obj[key] !== 'function')) {
                obj[key] = {};
              }
              obj = obj[key];
            }
            const last = parts[parts.length - 1];
            if (obj) {
              Object.defineProperty(obj, last, {
                get: function() { return $safeValueJs; },
                set: function() {},
                configurable: true,
                enumerable: true
              });
            }
          }
        } catch (_e) {}
        """.trimIndent()
      }

      "prevent-eval" -> {
        if (args.isNotEmpty()) return null
        """
        try {
          if (typeof window !== 'undefined') {
            window.eval = function() { return ''; };
          }
        } catch (_e) {}
        """.trimIndent()
      }

      "abort-on-property-read" -> {
        if (args.size > 1) return null
        buildAbortPropertyScript(args, abortOnWrite = false)
      }

      "abort-on-property-write" -> {
        if (args.size > 1) return null
        buildAbortPropertyScript(args, abortOnWrite = true)
      }

      "abort-current-script" -> buildAbortCurrentScript(args)

      "prevent-addEventListener" -> buildPreventAddEventListenerScript(args)

      "json-prune" -> buildJsonPruneScript(args)

      "no-setTimeout-if" -> buildTimerDefuserScript(args, isInterval = false)

      "no-setInterval-if" -> buildTimerDefuserScript(args, isInterval = true)

      "no-window-open-if" -> buildNowoifScript(args)

      "nowebrtc" -> {
        if (args.isNotEmpty()) return null
        buildNoWebRtcScript()
      }

      else -> null
    }
  }

  private fun buildAbortPropertyScript(args: List<String>, abortOnWrite: Boolean): String? {
    val parts = parseSafePropertyChain(args.firstOrNull()) ?: return null
    val partsJson = Json.encodeToString(parts)
    val trapAttach =
      if (abortOnWrite) {
        """
        let currentVal = owner[prop];
        Object.defineProperty(owner, prop, {
          get: function() { return currentVal; },
          set: function() { throw new ReferenceError('Obsidian scriptlet abort'); },
          configurable: true
        });
        """.trimIndent()
      } else {
        """
        Object.defineProperty(owner, prop, {
          get: function() { throw new ReferenceError('Obsidian scriptlet abort'); },
          set: function() {},
          configurable: true
        });
        """.trimIndent()
      }
    return """
    try {
      if (typeof window !== 'undefined') {
        const parts = $partsJson;
        const attachTrap = function(owner, index) {
          if (!owner || (typeof owner !== 'object' && typeof owner !== 'function')) {
            return;
          }
          const prop = parts[index];
          const desc = Object.getOwnPropertyDescriptor(owner, prop);
          if (desc && desc.configurable === false) {
            return;
          }
          if (index === parts.length - 1) {
            $trapAttach
            return;
          }
          let inner = Object.prototype.hasOwnProperty.call(owner, prop) ? owner[prop] : undefined;
          if (inner && (typeof inner === 'object' || typeof inner === 'function')) {
            attachTrap(inner, index + 1);
            return;
          }
          Object.defineProperty(owner, prop, {
            get: function() { return inner; },
            set: function(nextVal) {
              inner = nextVal;
              if (inner && (typeof inner === 'object' || typeof inner === 'function')) {
                attachTrap(inner, index + 1);
              }
            },
            configurable: true
          });
        };
        attachTrap(window, 0);
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun buildAbortCurrentScript(args: List<String>): String? {
    if (args.isEmpty() || args.size > 3) return null
    val parts = parseSafePropertyChain(args.firstOrNull()) ?: return null
    val searchPat = FilterPatternValidator.parsePattern(args.getOrNull(1), allowEmpty = true) ?: return null
    val contextPat = FilterPatternValidator.parsePattern(args.getOrNull(2), allowEmpty = true) ?: return null
    val partsJson = Json.encodeToString(parts)
    val searchSpecJson =
      Json.encodeToString(
        JsonMatchSpec(
          pattern = searchPat.pattern,
          isRegex = searchPat.isRegex,
          flags = searchPat.flags,
        )
      )
    val ctxSpecJson =
      Json.encodeToString(
        JsonMatchSpec(
          pattern = contextPat.pattern,
          isRegex = contextPat.isRegex,
          flags = contextPat.flags,
        )
      )

    return """
    try {
      if (typeof window !== 'undefined' && typeof document !== 'undefined') {
        const parts = $partsJson;
        const searchSpec = $searchSpecJson;
        const ctxSpec = $ctxSpecJson;
        let searchRe = null;
        if (searchSpec.isRegex) {
          try { searchRe = new RegExp(searchSpec.pattern, searchSpec.flags); } catch (_e) { searchRe = null; }
        }
        let ctxRe = null;
        if (ctxSpec.isRegex) {
          try { ctxRe = new RegExp(ctxSpec.pattern, ctxSpec.flags); } catch (_e) { ctxRe = null; }
        }
        const matchesSpec = function(value, spec, re) {
          if (!spec.pattern && !spec.isRegex) return true;
          const str = typeof value === 'string' ? value : String(value || '');
          if (spec.isRegex) return re ? re.test(str) : false;
          return str.indexOf(spec.pattern) !== -1;
        };
        const shouldAbortNow = function() {
          const cs = document.currentScript;
          if (!cs) return false;
          if (ctxSpec.pattern || ctxSpec.isRegex) {
            const tag = String(cs.localName || cs.tagName || '').toLowerCase();
            if (!matchesSpec(tag, ctxSpec, ctxRe)) return false;
          }
          if (!searchSpec.pattern && !searchSpec.isRegex) {
            return !cs.src;
          }
          const codeText = String(cs.textContent || cs.innerText || '');
          return matchesSpec(codeText, searchSpec, searchRe);
        };
        const installAcsTrap = function(owner, index) {
          if (!owner || (typeof owner !== 'object' && typeof owner !== 'function')) return;
          const prop = parts[index];
          const desc = Object.getOwnPropertyDescriptor(owner, prop);
          if (desc && desc.configurable === false) return;
          if (index === parts.length - 1) {
            let currentVal = desc && Object.prototype.hasOwnProperty.call(desc, 'value')
              ? desc.value
              : owner[prop];
            const origGet = desc && typeof desc.get === 'function' ? desc.get : null;
            const origSet = desc && typeof desc.set === 'function' ? desc.set : null;
            Object.defineProperty(owner, prop, {
              get: function() {
                if (shouldAbortNow()) {
                  throw new ReferenceError('Obsidian acs abort');
                }
                return origGet ? origGet.call(this) : currentVal;
              },
              set: function(nextVal) {
                currentVal = nextVal;
                if (origSet) origSet.call(this, nextVal);
              },
              configurable: true,
              enumerable: desc ? !!desc.enumerable : true
            });
            return;
          }
          let inner = Object.prototype.hasOwnProperty.call(owner, prop) ? owner[prop] : undefined;
          if (inner && (typeof inner === 'object' || typeof inner === 'function')) {
            installAcsTrap(inner, index + 1);
            return;
          }
          Object.defineProperty(owner, prop, {
            get: function() { return inner; },
            set: function(nextVal) {
              inner = nextVal;
              if (inner && (typeof inner === 'object' || typeof inner === 'function')) {
                installAcsTrap(inner, index + 1);
              }
            },
            configurable: true
          });
        };
        installAcsTrap(window, 0);
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun buildPreventAddEventListenerScript(args: List<String>): String? {
    if (args.size > 2) return null
    val typePat = FilterPatternValidator.parsePattern(args.getOrNull(0), allowEmpty = true) ?: return null
    val handlerPat = FilterPatternValidator.parsePattern(args.getOrNull(1), allowEmpty = true) ?: return null
    val typeSpecJson =
      Json.encodeToString(JsonMatchSpec(typePat.pattern, typePat.isRegex, typePat.flags))
    val handlerSpecJson =
      Json.encodeToString(JsonMatchSpec(handlerPat.pattern, handlerPat.isRegex, handlerPat.flags))

    return """
    try {
      if (typeof document !== 'undefined') {
        const typeSpec = $typeSpecJson;
        const handlerSpec = $handlerSpecJson;
        const stateSym = Symbol.for('__obsidian_cosmetic_doc_state_v1');
        const st = document[stateSym] || (document[stateSym] = {});
        if (!st.aeldRules) st.aeldRules = [];
        let typeRe = null;
        if (typeSpec.isRegex) {
          try { typeRe = new RegExp(typeSpec.pattern, typeSpec.flags); } catch (_e) { typeRe = null; }
        }
        let handlerRe = null;
        if (handlerSpec.isRegex) {
          try { handlerRe = new RegExp(handlerSpec.pattern, handlerSpec.flags); } catch (_e) { handlerRe = null; }
        }
        st.aeldRules.push({
          typeSpec: typeSpec,
          typeRe: typeRe,
          handlerSpec: handlerSpec,
          handlerRe: handlerRe
        });
        const matchNeedle = function(str, spec, re) {
          if (!spec.pattern && !spec.isRegex) return true;
          if (spec.isRegex) return re ? re.test(str) : false;
          return str.indexOf(spec.pattern) !== -1;
        };
        if (!st.aeldWrapped) {
          st.aeldWrapped = true;
          const patchTarget = function(targetObj) {
            if (!targetObj || typeof targetObj.addEventListener !== 'function') return;
            if (targetObj.addEventListener.__obsidianAeldWrapped) return;
            const origAdd = targetObj.addEventListener;
            const wrapped = function(type, listener, options) {
              try {
                if (listener && listener.__obsidianInternal) {
                  return origAdd.apply(this, arguments);
                }
                const evType = typeof type === 'string' ? type : String(type || '');
                const fnSrc = typeof listener === 'function'
                  ? String(listener).slice(0, 8192)
                  : (listener && typeof listener.handleEvent === 'function'
                    ? String(listener.handleEvent).slice(0, 8192)
                    : String(listener || '').slice(0, 1024));
                const rules = st.aeldRules || [];
                for (let i = 0; i < rules.length; i += 1) {
                  const r = rules[i];
                  if (matchNeedle(evType, r.typeSpec, r.typeRe) && matchNeedle(fnSrc, r.handlerSpec, r.handlerRe)) {
                    return;
                  }
                }
              } catch (_err) {}
              return origAdd.apply(this, arguments);
            };
            wrapped.__obsidianAeldWrapped = true;
            targetObj.addEventListener = wrapped;
          };
          if (typeof EventTarget !== 'undefined' && EventTarget.prototype) {
            patchTarget(EventTarget.prototype);
          }
          if (typeof window !== 'undefined') patchTarget(window);
          patchTarget(document);
        }
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun buildJsonPruneScript(args: List<String>): String? {
    if (args.isEmpty() || args.size > 3) return null
    val removePaths = parseJsonPathList(args[0], allowNegation = false) ?: return null
    if (removePaths.isEmpty()) return null
    val obligatoryRaw = args.getOrNull(1)?.trim().orEmpty()
    val obligatoryPaths =
      if (obligatoryRaw.isEmpty()) emptyList() else (parseJsonPathList(obligatoryRaw, allowNegation = true) ?: return null)
    val stackPat = FilterPatternValidator.parsePattern(args.getOrNull(2), allowEmpty = true) ?: return null

    val removeJson = Json.encodeToString(removePaths)
    val obligJson = Json.encodeToString(obligatoryPaths)
    val stackSpecJson =
      Json.encodeToString(JsonMatchSpec(stackPat.pattern, stackPat.isRegex, stackPat.flags))

    return """
    try {
      if (typeof document !== 'undefined' && typeof JSON !== 'undefined') {
        const stateSym = Symbol.for('__obsidian_cosmetic_doc_state_v1');
        const st = document[stateSym] || (document[stateSym] = {});
        if (!st.jsonPruneRules) st.jsonPruneRules = [];
        const stackSpec = $stackSpecJson;
        let stackRe = null;
        if (stackSpec.isRegex) {
          try { stackRe = new RegExp(stackSpec.pattern, stackSpec.flags); } catch (_e) { stackRe = null; }
        }
        st.jsonPruneRules.push({
          removePaths: $removeJson,
          obligatoryPaths: $obligJson,
          stackSpec: stackSpec,
          stackRe: stackRe
        });
        const hasPath = function(node, segments, idx, depth) {
          if (depth > $MAX_JSON_PRUNE_DEPTH || node === null || node === undefined) return false;
          if (idx >= segments.length) return true;
          if (typeof node !== 'object') return false;
          const seg = segments[idx];
          if (seg === '[]') {
            if (!Array.isArray(node)) return false;
            const limit = Math.min(node.length, 256);
            for (let i = 0; i < limit; i += 1) {
              if (hasPath(node[i], segments, idx + 1, depth + 1)) return true;
            }
            return false;
          }
          if (seg === '*') {
            const keys = Object.keys(node);
            const limit = Math.min(keys.length, 128);
            for (let i = 0; i < limit; i += 1) {
              if (hasPath(node[keys[i]], segments, idx + 1, depth + 1)) return true;
            }
            return false;
          }
          if (!Object.prototype.hasOwnProperty.call(node, seg)) return false;
          return hasPath(node[seg], segments, idx + 1, depth + 1);
        };
        const deletePath = function(node, segments, idx, depth) {
          if (depth > $MAX_JSON_PRUNE_DEPTH || node === null || typeof node !== 'object') return;
          if (idx >= segments.length) return;
          const seg = segments[idx];
          const isLast = idx === segments.length - 1;
          if (seg === '[]') {
            if (!Array.isArray(node)) return;
            const limit = Math.min(node.length, 256);
            if (isLast) {
              node.length = 0;
            } else {
              for (let i = 0; i < limit; i += 1) {
                deletePath(node[i], segments, idx + 1, depth + 1);
              }
            }
            return;
          }
          if (seg === '*') {
            const keys = Object.keys(node);
            const limit = Math.min(keys.length, 128);
            for (let i = 0; i < limit; i += 1) {
              const k = keys[i];
              if (isLast) {
                delete node[k];
              } else {
                deletePath(node[k], segments, idx + 1, depth + 1);
              }
            }
            return;
          }
          if (!Object.prototype.hasOwnProperty.call(node, seg)) return;
          if (isLast) {
            delete node[seg];
          } else {
            deletePath(node[seg], segments, idx + 1, depth + 1);
          }
        };
        const applyPruneRules = function(root, capturedStack) {
          if (!root || typeof root !== 'object') return root;
          const rules = st.jsonPruneRules || [];
          for (let rIdx = 0; rIdx < rules.length; rIdx += 1) {
            const rule = rules[rIdx];
            if (rule.stackSpec.pattern || rule.stackSpec.isRegex) {
              const s = typeof capturedStack === 'string' ? capturedStack : String(new Error().stack || '');
              const okStack = rule.stackSpec.isRegex
                ? (rule.stackRe ? rule.stackRe.test(s) : false)
                : (s.indexOf(rule.stackSpec.pattern) !== -1);
              if (!okStack) continue;
            }
            let allObligatory = true;
            for (let o = 0; o < rule.obligatoryPaths.length; o += 1) {
              const ob = rule.obligatoryPaths[o];
              const found = hasPath(root, ob.segments, 0, 0);
              if (ob.negated ? found : !found) {
                allObligatory = false;
                break;
              }
            }
            if (!allObligatory) continue;
            for (let p = 0; p < rule.removePaths.length; p += 1) {
              deletePath(root, rule.removePaths[p].segments, 0, 0);
            }
          }
          return root;
        };
        if (!st.jsonPruneWrapped) {
          st.jsonPruneWrapped = true;
          const origParse = JSON.parse;
          JSON.parse = function() {
            const parsed = origParse.apply(this, arguments);
            return applyPruneRules(parsed, null);
          };
          if (typeof Response !== 'undefined' && Response.prototype && typeof Response.prototype.json === 'function') {
            const origRespJson = Response.prototype.json;
            Response.prototype.json = function() {
              const stackSnap = String(new Error().stack || '');
              return origRespJson.apply(this, arguments).then(function(parsed) {
                return applyPruneRules(parsed, stackSnap);
              });
            };
          }
        }
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun buildTimerDefuserScript(args: List<String>, isInterval: Boolean): String? {
    if (args.size > 2) return null
    val rawNeedle = args.getOrNull(0)?.trim().orEmpty()
    val unwrappedNeedle = FilterPatternValidator.stripMatchingOuterQuotes(rawNeedle)
    val negatedNeedle = unwrappedNeedle.startsWith("!") && unwrappedNeedle.length > 1
    val effectiveNeedleRaw = if (negatedNeedle) unwrappedNeedle.substring(1) else unwrappedNeedle
    val pat = FilterPatternValidator.parsePattern(effectiveNeedleRaw, allowEmpty = true) ?: return null
    val delayArg = args.getOrNull(1)?.trim().orEmpty()
    val delayParsed = parseDelaySpec(delayArg) ?: return null

    val propName = if (isInterval) "setInterval" else "setTimeout"
    val stateRulesKey = if (isInterval) "intervalRules" else "timeoutRules"
    val wrappedFlagKey = if (isInterval) "intervalWrapped" else "timeoutWrapped"

    val specJson = Json.encodeToString(JsonMatchSpec(pat.pattern, pat.isRegex, pat.flags, negatedNeedle))
    val delayNegated = delayParsed.first
    val delayVal = delayParsed.second

    return """
    try {
      if (typeof window !== 'undefined' && typeof document !== 'undefined' && typeof window['$propName'] === 'function') {
        const stateSym = Symbol.for('__obsidian_cosmetic_doc_state_v1');
        const st = document[stateSym] || (document[stateSym] = {});
        if (!st['$stateRulesKey']) st['$stateRulesKey'] = [];
        const needleSpec = $specJson;
        let needleRe = null;
        if (needleSpec.isRegex) {
          try { needleRe = new RegExp(needleSpec.pattern, needleSpec.flags); } catch (_e) { needleRe = null; }
        }
        st['$stateRulesKey'].push({
          needleSpec: needleSpec,
          needleRe: needleRe,
          hasDelay: ${delayVal != null},
          delayVal: ${delayVal ?: 0},
          delayNegated: $delayNegated
        });
        if (!st['$wrappedFlagKey']) {
          st['$wrappedFlagKey'] = true;
          const origTimer = window['$propName'];
          window['$propName'] = function(fn, delay) {
            try {
              const fnSrc = typeof fn === 'function' ? String(fn).slice(0, 8192) : String(fn || '').slice(0, 8192);
              const numericDelay = typeof delay === 'number' ? delay : Number(delay || 0);
              const rules = st['$stateRulesKey'] || [];
              for (let i = 0; i < rules.length; i += 1) {
                const r = rules[i];
                let needleMatched = true;
                if (r.needleSpec.pattern || r.needleSpec.isRegex) {
                  const rawHit = r.needleSpec.isRegex
                    ? (r.needleRe ? r.needleRe.test(fnSrc) : false)
                    : (fnSrc.indexOf(r.needleSpec.pattern) !== -1);
                  needleMatched = r.needleSpec.negated ? !rawHit : rawHit;
                }
                if (!needleMatched) continue;
                if (r.hasDelay) {
                  const delayHit = numericDelay === r.delayVal;
                  if (r.delayNegated ? delayHit : !delayHit) continue;
                }
                return 0;
              }
            } catch (_err) {}
            return origTimer.apply(this, arguments);
          };
        }
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun buildNowoifScript(args: List<String>): String? {
    if (args.size > 2) return null
    val rawUrl = FilterPatternValidator.stripMatchingOuterQuotes(args.getOrNull(0)?.trim().orEmpty())
    val negated = rawUrl.startsWith("!") && rawUrl.length > 1
    val effectiveRaw = if (negated) rawUrl.substring(1) else rawUrl
    val pat = FilterPatternValidator.parsePattern(effectiveRaw, allowEmpty = true) ?: return null
    val specJson = Json.encodeToString(JsonMatchSpec(pat.pattern, pat.isRegex, pat.flags, negated))

    return """
    try {
      if (typeof window !== 'undefined' && typeof document !== 'undefined' && typeof window.open === 'function') {
        const stateSym = Symbol.for('__obsidian_cosmetic_doc_state_v1');
        const st = document[stateSym] || (document[stateSym] = {});
        if (!st.nowoifRules) st.nowoifRules = [];
        const spec = $specJson;
        let urlRe = null;
        if (spec.isRegex) {
          try { urlRe = new RegExp(spec.pattern, spec.flags); } catch (_e) { urlRe = null; }
        }
        st.nowoifRules.push({ spec: spec, re: urlRe });
        if (!st.nowoifWrapped) {
          st.nowoifWrapped = true;
          const origOpen = window.open;
          window.open = function(url) {
            try {
              const target = typeof url === 'string' ? url : String(url || '');
              const rules = st.nowoifRules || [];
              for (let i = 0; i < rules.length; i += 1) {
                const r = rules[i];
                let hit = true;
                if (r.spec.pattern || r.spec.isRegex) {
                  const matched = r.spec.isRegex
                    ? (r.re ? r.re.test(target) : false)
                    : (target.indexOf(r.spec.pattern) !== -1);
                  hit = r.spec.negated ? !matched : matched;
                }
                if (hit) {
                  return { closed: false, focus: function(){}, blur: function(){}, close: function(){} };
                }
              }
            } catch (_err) {}
            return origOpen.apply(this, arguments);
          };
        }
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun buildNoWebRtcScript(): String {
    return """
    try {
      if (typeof window !== 'undefined' && typeof document !== 'undefined') {
        const stateSym = Symbol.for('__obsidian_cosmetic_doc_state_v1');
        const st = document[stateSym] || (document[stateSym] = {});
        if (!st.noWebRtcApplied) {
          st.noWebRtcApplied = true;
          const noopPromise = function() { return Promise.reject(new Error('WebRTC disabled')); };
          const FakePeerConnection = function() {
            this.localDescription = null;
            this.remoteDescription = null;
            this.signalingState = 'closed';
            this.iceConnectionState = 'closed';
            this.connectionState = 'closed';
          };
          FakePeerConnection.prototype = {
            createOffer: noopPromise,
            createAnswer: noopPromise,
            setLocalDescription: noopPromise,
            setRemoteDescription: noopPromise,
            addIceCandidate: noopPromise,
            createDataChannel: function() { return { send: function(){}, close: function(){} }; },
            addEventListener: function(){},
            removeEventListener: function(){},
            close: function(){}
          };
          const rtcNames = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection'];
          for (let i = 0; i < rtcNames.length; i += 1) {
            const name = rtcNames[i];
            if (name in window) {
              try {
                Object.defineProperty(window, name, {
                  value: FakePeerConnection,
                  writable: false,
                  configurable: true
                });
              } catch (_err) {
                window[name] = FakePeerConnection;
              }
            }
          }
        }
      }
    } catch (_e) {}
    """.trimIndent()
  }

  private fun parseSafePropertyChain(rawPath: String?): List<String>? {
    val unwrapped = FilterPatternValidator.stripMatchingOuterQuotes(rawPath?.trim().orEmpty())
    val trimmed = unwrapped.takeIf { it.isNotEmpty() && it.length <= 256 } ?: return null
    val parts = trimmed.split('.')
    if (parts.isEmpty() || parts.size > MAX_CHAIN_DEPTH) return null
    for (part in parts) {
      if (!IDENTIFIER_SEGMENT_REGEX.matches(part)) return null
      if (part.lowercase(Locale.US) in BLOCKED_PROPERTY_SEGMENTS) return null
    }
    return parts
  }

  private fun parseJsonPathList(rawArg: String?, allowNegation: Boolean): List<JsonPrunePathSpec>? {
    val unwrapped = FilterPatternValidator.stripMatchingOuterQuotes(rawArg?.trim().orEmpty())
    if (unwrapped.isEmpty() || unwrapped.length > 512) return null
    if (FilterPatternValidator.containsControlChars(unwrapped)) return null
    val tokens = unwrapped.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty() || tokens.size > MAX_JSON_PRUNE_PATHS) return null

    val result = ArrayList<JsonPrunePathSpec>(tokens.size)
    for (rawToken in tokens) {
      val negated = allowNegation && rawToken.startsWith("!") && rawToken.length > 1
      val cleanPath = if (negated) rawToken.substring(1) else rawToken
      if (cleanPath.isEmpty()) return null
      val segments = parseJsonPathSegments(cleanPath) ?: return null
      result.add(JsonPrunePathSpec(segments = segments, negated = negated))
    }
    return result
  }

  private fun parseJsonPathSegments(path: String): List<String>? {
    val rawParts = path.split('.')
    if (rawParts.isEmpty() || rawParts.size > MAX_JSON_PRUNE_DEPTH) return null
    val out = ArrayList<String>(rawParts.size * 2)
    for (part in rawParts) {
      if (part.isEmpty()) return null
      if (part == "[]" || part == "*") {
        out.add(part)
        continue
      }
      if (part.endsWith("[]") && part.length > 2) {
        val key = part.substring(0, part.length - 2)
        if (!isValidJsonKeySegment(key)) return null
        out.add(key)
        out.add("[]")
        continue
      }
      if (!isValidJsonKeySegment(part)) return null
      out.add(part)
    }
    return if (out.size <= MAX_JSON_PRUNE_DEPTH) out else null
  }

  private fun isValidJsonKeySegment(key: String): Boolean {
    if (!JSON_PATH_KEY_REGEX.matches(key)) return false
    return key.lowercase(Locale.US) !in BLOCKED_PROPERTY_SEGMENTS
  }

  private fun normalizeJsonPathsString(raw: String?): String? {
    val paths = parseJsonPathList(raw, allowNegation = false) ?: return null
    return paths.joinToString(" ") { p -> p.segments.joinToString(".") }
  }

  private fun normalizeJsonPathsOptional(raw: String?, allowNegation: Boolean): String? {
    val trimmed = FilterPatternValidator.stripMatchingOuterQuotes(raw?.trim().orEmpty())
    if (trimmed.isEmpty()) return ""
    val paths = parseJsonPathList(trimmed, allowNegation = allowNegation) ?: return null
    return paths.joinToString(" ") { p ->
      val body = p.segments.joinToString(".")
      if (p.negated) "!$body" else body
    }
  }

  private fun normalizeDelayArg(raw: String?): String? {
    val spec = parseDelaySpec(FilterPatternValidator.stripMatchingOuterQuotes(raw?.trim().orEmpty())) ?: return null
    val value = spec.second ?: return ""
    return if (spec.first) "!$value" else value.toString()
  }

  private fun parseDelaySpec(raw: String): Pair<Boolean, Int?>? {
    val trimmed = FilterPatternValidator.stripMatchingOuterQuotes(raw.trim())
    if (trimmed.isEmpty()) return false to null
    val negated = trimmed.startsWith("!") && trimmed.length > 1
    val numPart = if (negated) trimmed.substring(1) else trimmed
    val parsed = numPart.toIntOrNull() ?: return null
    if (parsed < 0 || parsed > 86_400_000) return null
    return negated to parsed
  }

  private fun normalizeConstantArg(raw: String?): String {
    val trimmed = raw?.trim()
    if (trimmed.isNullOrEmpty()) return "false"
    if (trimmed == "''" || trimmed == "\"\"") return "\"\""
    val unwrapped = FilterPatternValidator.stripMatchingOuterQuotes(trimmed)
    return if (unwrapped.isEmpty()) "\"\"" else unwrapped
  }

  private fun resolveSafeConstantJs(rawValue: String?): String? {
    val trimmed = rawValue?.trim()
    if (trimmed.isNullOrEmpty()) return "false"
    if (trimmed == "''" || trimmed == "\"\"") return "\"\""
    val unwrapped = FilterPatternValidator.stripMatchingOuterQuotes(trimmed)
    if (unwrapped.isEmpty()) return "\"\""
    return when (unwrapped.lowercase(Locale.US)) {
      "true" -> "true"
      "false" -> "false"
      "null" -> "null"
      "undefined" -> "undefined"
      "noopfunc" -> "function() {}"
      "truefunc" -> "function() { return true; }"
      "falsefunc" -> "function() { return false; }"
      "emptyobj", "{}" -> "{}"
      "emptyarr", "[]" -> "[]"
      else -> if (NUMERIC_LITERAL_REGEX.matches(unwrapped)) unwrapped else null
    }
  }
}

/**
 * Compact, thread-safe in-memory index of supported `##+js(...)` and `#@#+js(...)` filter rules.
 *
 * Built off the UI thread alongside native engine compilation so [AdBlockRuntime] exposes
 * host-matched, exception-aware scriptlets through [CosmeticResources] without expanding JNI
 * C ABI exports.
 */
class ScriptletRuleIndex private constructor(
  private val genericRules: List<ParsedRule>,
  private val hostRules: Map<String, List<ParsedRule>>,
  private val hostExceptions: Map<String, List<ParsedException>>,
) {
  data class ParsedRule(
    val excludedHosts: Set<String>,
    val invocation: ScriptletInvocation,
  )

  data class ParsedException(
    val excludedHosts: Set<String>,
    val invocation: ScriptletInvocation?, // null => disable all scriptlets on matched host
  )

  val isEmpty: Boolean
    get() = genericRules.isEmpty() && hostRules.isEmpty() && hostExceptions.isEmpty()

  val totalRuleCount: Int
    get() = genericRules.size + hostRules.values.sumOf { it.size }

  fun matchForUrl(url: String, genericHide: Boolean): List<ScriptletInvocation> {
    if (isEmpty) return emptyList()
    val host = RequestClassifier.extractNormalizedHost(url) ?: return emptyList()

    val candidates = ArrayList<ScriptletInvocation>()
    val seenSignatures = HashSet<String>()

    if (!genericHide) {
      for (rule in genericRules) {
        if (!matchesAnyDomain(host, rule.excludedHosts) && seenSignatures.add(rule.invocation.signature)) {
          candidates.add(rule.invocation)
        }
      }
    }

    val matchedHosts = hostHierarchyCandidates(host)
    for (candidateHost in matchedHosts) {
      val list = hostRules[candidateHost] ?: continue
      for (rule in list) {
        if (!matchesAnyDomain(host, rule.excludedHosts) && seenSignatures.add(rule.invocation.signature)) {
          candidates.add(rule.invocation)
        }
      }
    }

    if (candidates.isEmpty() || hostExceptions.isEmpty()) {
      return candidates
    }

    var suppressAll = false
    val suppressedSignatures = HashSet<String>()
    for (candidateHost in matchedHosts) {
      val excList = hostExceptions[candidateHost] ?: continue
      for (exc in excList) {
        if (!matchesAnyDomain(host, exc.excludedHosts)) {
          if (exc.invocation == null) {
            suppressAll = true
            break
          } else {
            suppressedSignatures.add(exc.invocation.signature)
          }
        }
      }
      if (suppressAll) break
    }

    if (suppressAll) return emptyList()
    if (suppressedSignatures.isEmpty()) return candidates
    return candidates.filter { it.signature !in suppressedSignatures }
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
      val parent = host.substring(dotIdx + 1)
      result.add(parent)
      dotIdx = host.indexOf('.', dotIdx + 1)
    }
    return result
  }

  companion object {
    const val MAX_INDEXED_SCRIPTLET_RULES = 2048
    val EMPTY = ScriptletRuleIndex(emptyList(), emptyMap(), emptyMap())

    fun parse(rulesText: String): ScriptletRuleIndex {
      if (rulesText.isBlank()) return EMPTY
      val generic = mutableListOf<ParsedRule>()
      val byHost = HashMap<String, MutableList<ParsedRule>>()
      val excByHost = HashMap<String, MutableList<ParsedException>>()
      var accepted = 0

      for (rawLine in rulesText.lineSequence()) {
        if (accepted >= MAX_INDEXED_SCRIPTLET_RULES) break
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) continue

        val excMarkerIdx = line.indexOf("#@#+js(")
        if (excMarkerIdx >= 0) {
          val domainsPart = line.substring(0, excMarkerIdx).trim()
          val expr = line.substring(excMarkerIdx + 7)
          if (!expr.endsWith(")")) continue
          val inner = expr.substring(0, expr.length - 1).trim()
          val invocation =
            if (inner.isEmpty()) {
              null
            } else {
              parseScriptletCall(inner) ?: continue
            }
          val (included, excluded) = FilterPatternValidator.extractDomainTokens(domainsPart)
          if (included.isEmpty()) continue
          val entry = ParsedException(excludedHosts = excluded, invocation = invocation)
          for (host in included) {
            excByHost.getOrPut(host) { mutableListOf() }.add(entry)
          }
          accepted += 1
          continue
        }

        val ruleMarkerIdx = line.indexOf("##+js(")
        if (ruleMarkerIdx >= 0) {
          val domainsPart = line.substring(0, ruleMarkerIdx).trim()
          val expr = line.substring(ruleMarkerIdx + 6)
          if (!expr.endsWith(")")) continue
          val inner = expr.substring(0, expr.length - 1).trim()
          if (inner.isEmpty()) continue
          val invocation = parseScriptletCall(inner) ?: continue
          val (included, excluded) = FilterPatternValidator.extractDomainTokens(domainsPart)
          val entry = ParsedRule(excludedHosts = excluded, invocation = invocation)
          val isExclusionOnlyGeneric = domainsPart.isNotEmpty() && included.isEmpty() && excluded.isNotEmpty()
          if (domainsPart.isEmpty() || isExclusionOnlyGeneric) {
            generic.add(entry)
            accepted += 1
          } else if (included.isNotEmpty()) {
            for (host in included) {
              byHost.getOrPut(host) { mutableListOf() }.add(entry)
            }
            accepted += 1
          }
        }
      }

      return if (generic.isEmpty() && byHost.isEmpty() && excByHost.isEmpty()) {
        EMPTY
      } else {
        ScriptletRuleIndex(genericRules = generic, hostRules = byHost, hostExceptions = excByHost)
      }
    }

    internal fun parseScriptletCall(rawInsideParens: String): ScriptletInvocation? {
      val args = splitScriptletArgs(rawInsideParens) ?: return null
      if (args.isEmpty()) return null
      val name = args[0]
      val rest = if (args.size > 1) args.subList(1, args.size) else emptyList()
      return ScriptletRegistry.validateInvocation(name, rest)
    }

    /**
     * Splits uBO/ABP `+js(...)` arguments at top-level commas while preserving commas inside
     * single/double quoted strings, `/regex/flags` literals (e.g. `/foo{1,3}/i`), and backslash
     * escapes (`\,`). Returns `null` on unterminated quotes or trailing dangling backslash.
     */
    @VisibleForTesting
    fun splitScriptletArgs(input: String): List<String>? {
      val result = ArrayList<String>(4)
      val current = StringBuilder()
      var escaped = false
      var quoteChar: Char? = null
      var inRegex = false
      var atArgStart = true
      var canStartRegex = true

      for (i in input.indices) {
        val ch = input[i]
        if (escaped) {
          if (quoteChar != null || inRegex) {
            // Preserve escapes inside quotes or regexes so downstream validators can interpret them.
            current.append('\\').append(ch)
          } else {
            current.append(ch)
          }
          escaped = false
          atArgStart = false
          canStartRegex = false
          continue
        }
        if (ch == '\\') {
          escaped = true
          atArgStart = false
          canStartRegex = false
          continue
        }
        if (quoteChar != null) {
          current.append(ch)
          if (ch == quoteChar) {
            quoteChar = null
          }
          atArgStart = false
          canStartRegex = false
          continue
        }
        if (inRegex) {
          current.append(ch)
          if (ch == '/') {
            inRegex = false
          }
          atArgStart = false
          canStartRegex = false
          continue
        }
        if (ch == '"' || ch == '\'') {
          if (atArgStart) {
            quoteChar = ch
          }
          current.append(ch)
          atArgStart = false
          canStartRegex = false
          continue
        }
        if (ch == '/' && canStartRegex) {
          inRegex = true
          current.append(ch)
          atArgStart = false
          canStartRegex = false
          continue
        }
        if (ch == ',') {
          result.add(current.toString().trim())
          current.clear()
          atArgStart = true
          canStartRegex = true
        } else {
          if (!ch.isWhitespace()) {
            canStartRegex = atArgStart && ch == '!'
            atArgStart = false
          }
          current.append(ch)
        }
      }

      if (escaped || quoteChar != null || inRegex) {
        return null
      }
      result.add(current.toString().trim())
      return result
    }
  }
}
