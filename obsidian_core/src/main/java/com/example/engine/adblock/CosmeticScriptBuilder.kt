package com.example.engine.adblock

import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Generates strict, origin-locked, self-contained CSS injection JavaScript and DOM class/id
 * inspection scripts for Android WebView cosmetic filtering.
 *
 * Security invariants:
 * - Filter rules and selectors are NEVER executed as JavaScript code; they are strictly serialized
 *   as JSON string data and validated via `CSS.supports('selector(...)')` + CSSOM `insertRule`.
 * - No callable native bridges (`@JavascriptInterface` or `WebMessageListener`) are exposed to
 *   webpage JavaScript.
 * - Origin allowlist rules for [androidx.webkit.WebViewCompat.addDocumentStartJavaScript] never
 *   contain wildcards, paths, queries, fragments, or non-HTTP(S) schemes.
 */
object CosmeticScriptBuilder {
  const val STYLE_ELEMENT_ID = "__obsidian_cosmetic_style"

  private const val BATCH_SIZE = 64
  private const val MAX_PROCEDURAL_NODES_PER_RULE = 256
  private const val MAX_PROCEDURAL_UPWARD_DEPTH = 16
  private const val PROCEDURAL_THROTTLE_MS = 150

  /**
   * Extracts a canonical `scheme://host[:port]` origin rule compatible with
   * `WebViewCompat.addDocumentStartJavaScript`, or `null` for non-HTTP(S) or invalid URLs.
   */
  fun extractAllowedOriginRule(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val trimmed = url.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null

    val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.US)
    if (scheme != "http" && scheme != "https") return null

    val normalizedHost = RequestClassifier.extractNormalizedHost(trimmed) ?: return null
    val formattedHost = if (normalizedHost.contains(':')) "[$normalizedHost]" else normalizedHost

    val authStart = schemeEnd + 3
    var authEnd = trimmed.length
    for (i in authStart until trimmed.length) {
      val ch = trimmed[i]
      if (ch == '/' || ch == '?' || ch == '#') {
        authEnd = i
        break
      }
    }
    if (authEnd <= authStart) return null
    var authority = trimmed.substring(authStart, authEnd)
    val atIdx = authority.lastIndexOf('@')
    if (atIdx >= 0) {
      authority = authority.substring(atIdx + 1)
    }

    val explicitPort =
      if (authority.startsWith("[")) {
        val closeIdx = authority.indexOf(']')
        if (closeIdx > 0 && closeIdx + 1 < authority.length && authority[closeIdx + 1] == ':') {
          authority.substring(closeIdx + 2).toIntOrNull()
        } else {
          null
        }
      } else {
        val colonIdx = authority.indexOf(':')
        if (colonIdx > 0 && colonIdx + 1 < authority.length) {
          authority.substring(colonIdx + 1).toIntOrNull()
        } else {
          null
        }
      }

    val defaultPort = if (scheme == "http") 80 else 443
    return if (explicitPort != null && explicitPort in 1..65535 && explicitPort != defaultPort) {
      "$scheme://$formattedHost:$explicitPort"
    } else {
      "$scheme://$formattedHost"
    }
  }

  /**
   * Builds the early document-start script that:
   * 1. Verifies `location.origin === expectedOrigin` as defense-in-depth.
   * 2. Executes validated scriptlets strictly once per document via `STATE_SYMBOL.executedScriptlets`.
   * 3. Installs or deduplicates a single `<style id="__obsidian_cosmetic_style">` element.
   * 4. Validates and inserts each sanitized CSS selector using `display: none !important`.
   * 5. Installs an idempotent, loop-safe `MutationObserver` and SPA navigation listener.
   */
  fun buildDocumentStartScript(
    hideSelectors: List<String>,
    expectedOrigin: String,
    scriptlets: List<ScriptletInvocation> = emptyList(),
    proceduralRules: List<ProceduralRuleSpec> = emptyList(),
    cspPolicies: List<String> = emptyList(),
    webSocketRules: List<WebSocketRuleSpec> = emptyList(),
    webSocketProtectionEnabled: Boolean = false,
  ): String {
    val sanitized = sanitizeList(hideSelectors)
    val validatedCsp = sanitizeCspPolicies(cspPolicies)
    val boundedWsRules = webSocketRules.take(WebSocketRuleIndex.MAX_JS_RULES_PER_PAGE)
    val selectorsJson = Json.encodeToString(sanitized)
    val proceduralJson = Json.encodeToString(proceduralRules.take(ProceduralCosmeticRuleIndex.MAX_RULES_PER_PAGE))
    val cspJson = Json.encodeToString(validatedCsp)
    val wsRulesJson = Json.encodeToString(boundedWsRules)
    val wsEnabledFlag = if (webSocketProtectionEnabled || boundedWsRules.isNotEmpty()) "true" else "false"
    val originJson = Json.encodeToString(expectedOrigin)
    val styleIdJson = Json.encodeToString(STYLE_ELEMENT_ID)
    val scriptletBlock = buildScriptletExecutionBlock(scriptlets)
    val wsGuardBlock =
      if (webSocketProtectionEnabled || boundedWsRules.isNotEmpty()) {
        buildWebSocketGuardBlock(wsRulesJson, wsEnabledFlag)
      } else {
        ""
      }

    return """
(() => {
  'use strict';
  const EXPECTED_ORIGIN = $originJson;
  if (typeof location === 'undefined' || location.origin !== EXPECTED_ORIGIN) {
    return;
  }
  if (typeof document === 'undefined') {
    return;
  }
  const STYLE_ID = $styleIdJson;
  const CSP_ATTR = 'data-obsidian-csp';
  const INITIAL_SELECTORS = $selectorsJson;
  const INITIAL_PROCEDURAL = $proceduralJson;
  const INITIAL_CSP_POLICIES = $cspJson;
  const BATCH_SIZE = $BATCH_SIZE;
  const MAX_DIRTY_TOKENS = 2048;
  const MAX_PROC_NODES = $MAX_PROCEDURAL_NODES_PER_RULE;
  const MAX_UPWARD_DEPTH = $MAX_PROCEDURAL_UPWARD_DEPTH;
  const PROC_THROTTLE_MS = $PROCEDURAL_THROTTLE_MS;
  const STATE_SYMBOL = Symbol.for('__obsidian_cosmetic_doc_state_v1');

  let state = document[STATE_SYMBOL];
  if (!state) {
    state = {
      applied: new Set(),
      appliedCsp: new Set(),
      pendingCsp: [],
      executedScriptlets: new Set(),
      procRules: [],
      procExecutedKeys: new Set(),
      procHidden: [],
      procHiddenSet: typeof WeakSet === 'function' ? new WeakSet() : null,
      procScheduled: false,
      procTimer: null,
      procLastRunMs: 0,
      pendingQueue: [],
      dirtyClasses: new Set(),
      dirtyIds: new Set(),
      isMutating: false,
      observerStarted: false,
      spaHooked: false,
      syncScheduled: false,
      disabled: false,
      lastHref: typeof location.href === 'string' ? location.href : ''
    };
    try {
      Object.defineProperty(document, STATE_SYMBOL, {
        value: state,
        configurable: false,
        enumerable: false,
        writable: false
      });
    } catch (_err) {
      return;
    }
  } else {
    state.disabled = false;
    if (!state.appliedCsp) state.appliedCsp = new Set();
    if (!state.pendingCsp) state.pendingCsp = [];
    if (!state.executedScriptlets) state.executedScriptlets = new Set();
    if (!state.procRules) state.procRules = [];
    if (!state.procExecutedKeys) state.procExecutedKeys = new Set();
    if (!state.procHidden) state.procHidden = [];
    if (!state.procHiddenSet && typeof WeakSet === 'function') state.procHiddenSet = new WeakSet();
  }

  function injectCspPolicies(policies) {
    if (!policies || policies.length === 0 || state.disabled) {
      return;
    }
    if (typeof location !== 'undefined' && location.origin !== EXPECTED_ORIGIN) {
      return;
    }
    const parent = document.head || document.documentElement;
    if (!parent) {
      for (let i = 0; i < policies.length; i += 1) {
        const p = policies[i];
        if (typeof p === 'string' && p.length > 0 && !state.appliedCsp.has(p) && state.pendingCsp.indexOf(p) === -1) {
          state.pendingCsp.push(p);
        }
      }
      return;
    }
    state.isMutating = true;
    try {
      for (let i = 0; i < policies.length; i += 1) {
        const policy = policies[i];
        if (typeof policy !== 'string' || policy.length === 0 || state.appliedCsp.has(policy)) {
          continue;
        }
        const meta = document.createElement('meta');
        meta.httpEquiv = 'Content-Security-Policy';
        meta.content = policy;
        meta.setAttribute(CSP_ATTR, '1');
        parent.appendChild(meta);
        state.appliedCsp.add(policy);
      }
    } finally {
      state.isMutating = false;
    }
  }

  if (INITIAL_CSP_POLICIES && INITIAL_CSP_POLICIES.length > 0) {
    injectCspPolicies(INITIAL_CSP_POLICIES);
  }

$wsGuardBlock

$scriptletBlock

  function isSelectorAllowed(selector) {
    if (typeof selector !== 'string' || selector.length === 0 || selector.length > ${CosmeticSelectorSanitizer.MAX_SELECTOR_LENGTH}) {
      return false;
    }
    if (typeof CSS !== 'undefined' && typeof CSS.supports === 'function') {
      try {
        return CSS.supports('selector(' + selector + ')');
      } catch (_err) {
        return false;
      }
    }
    return true;
  }

  function deduplicateAndGetStyleElement() {
    const existing = document.querySelectorAll ? document.querySelectorAll('#' + STYLE_ID) : null;
    if (existing && existing.length > 0) {
      const primary = existing[0];
      for (let i = 1; i < existing.length; i += 1) {
        const dup = existing[i];
        if (dup && dup.parentNode) {
          dup.parentNode.removeChild(dup);
        }
      }
      return primary;
    }
    const byId = document.getElementById ? document.getElementById(STYLE_ID) : null;
    return byId || null;
  }

  function insertSelectorsIntoStyle(styleEl, selectors) {
    if (!styleEl || !selectors || selectors.length === 0) {
      return;
    }
    const valid = [];
    for (let i = 0; i < selectors.length; i += 1) {
      const sel = selectors[i];
      if (!state.applied.has(sel) && isSelectorAllowed(sel)) {
        valid.push(sel);
      }
    }
    if (valid.length === 0) {
      return;
    }

    const sheet = styleEl.sheet;
    if (sheet && typeof sheet.insertRule === 'function') {
      for (let start = 0; start < valid.length; start += BATCH_SIZE) {
        const chunk = valid.slice(start, start + BATCH_SIZE);
        let batchOk = false;
        try {
          sheet.insertRule(
            chunk.join(', ') + ' { display: none !important; }',
            sheet.cssRules ? sheet.cssRules.length : 0
          );
          batchOk = true;
        } catch (_batchErr) {
          batchOk = false;
        }
        if (batchOk) {
          for (let j = 0; j < chunk.length; j += 1) {
            state.applied.add(chunk[j]);
          }
        } else {
          for (let j = 0; j < chunk.length; j += 1) {
            const single = chunk[j];
            try {
              sheet.insertRule(
                single + ' { display: none !important; }',
                sheet.cssRules ? sheet.cssRules.length : 0
              );
              state.applied.add(single);
            } catch (_singleErr) {
              // Skip unsupported selector without breaking valid rules.
            }
          }
        }
      }
      return;
    }

    // Fallback when CSSOM sheet is not attached in non-standard DOM environments.
    let cssText = '';
    for (let i = 0; i < valid.length; i += 1) {
      cssText += valid[i] + ' { display: none !important; }\n';
      state.applied.add(valid[i]);
    }
    if (cssText.length > 0) {
      styleEl.appendChild(document.createTextNode(cssText));
    }
  }

  function ensureStyleAttached(reapplyAll) {
    const parent = document.head || document.documentElement;
    if (!parent) {
      return null;
    }
    state.isMutating = true;
    try {
      let styleEl = deduplicateAndGetStyleElement();
      let created = false;
      if (!styleEl) {
        styleEl = document.createElement('style');
        styleEl.id = STYLE_ID;
        styleEl.type = 'text/css';
        styleEl.setAttribute('data-obsidian-cosmetic', '1');
        created = true;
      }
      if (!styleEl.parentNode || styleEl.parentNode !== parent) {
        parent.appendChild(styleEl);
      }
      if (created || reapplyAll) {
        const toRestore = Array.from(state.applied);
        state.applied.clear();
        if (toRestore.length > 0) {
          insertSelectorsIntoStyle(styleEl, toRestore);
        }
      }
      if (state.pendingQueue.length > 0) {
        const queued = state.pendingQueue.splice(0, state.pendingQueue.length);
        insertSelectorsIntoStyle(styleEl, queued);
      }
      if (state.pendingCsp && state.pendingCsp.length > 0) {
        const pendingPolicies = state.pendingCsp.splice(0, state.pendingCsp.length);
        injectCspPolicies(pendingPolicies);
      }
      return styleEl;
    } finally {
      state.isMutating = false;
    }
  }

  function queueSelectors(selectors) {
    if (!selectors || selectors.length === 0) {
      ensureStyleAttached(false);
      return;
    }
    const styleEl = ensureStyleAttached(false);
    if (!styleEl || !styleEl.parentNode) {
      for (let i = 0; i < selectors.length; i += 1) {
        if (!state.applied.has(selectors[i])) {
          state.pendingQueue.push(selectors[i]);
        }
      }
      return;
    }
    state.isMutating = true;
    try {
      insertSelectorsIntoStyle(styleEl, selectors);
    } finally {
      state.isMutating = false;
    }
  }

  function collectDirtyTokensFromNode(node) {
    if (!node || node.nodeType !== 1 || node.id === STYLE_ID) {
      return;
    }
    if (node.id && state.dirtyIds.size < MAX_DIRTY_TOKENS) {
      state.dirtyIds.add(String(node.id));
    }
    if (node.classList && node.classList.length > 0) {
      for (let i = 0; i < node.classList.length && state.dirtyClasses.size < MAX_DIRTY_TOKENS; i += 1) {
        const cls = node.classList[i];
        if (cls) {
          state.dirtyClasses.add(cls);
        }
      }
    }
    if (typeof node.querySelectorAll === 'function' &&
        (state.dirtyClasses.size < MAX_DIRTY_TOKENS || state.dirtyIds.size < MAX_DIRTY_TOKENS)) {
      const descendants = node.querySelectorAll('[id],[class]');
      const limit = Math.min(descendants.length, 512);
      for (let i = 0; i < limit; i += 1) {
        const el = descendants[i];
        if (!el || el.id === STYLE_ID) continue;
        if (el.id && state.dirtyIds.size < MAX_DIRTY_TOKENS) {
          state.dirtyIds.add(String(el.id));
        }
        if (el.classList) {
          for (let j = 0; j < el.classList.length && state.dirtyClasses.size < MAX_DIRTY_TOKENS; j += 1) {
            const cls = el.classList[j];
            if (cls) {
              state.dirtyClasses.add(cls);
            }
          }
        }
      }
    }
  }

  function isManagedObsidianNode(node) {
    if (!node) return false;
    if (node.id === STYLE_ID) return true;
    return typeof node.getAttribute === 'function' && node.getAttribute(CSP_ATTR) === '1';
  }

  function isStyleOnlyRecord(record) {
    if (!record) return true;
    if (isManagedObsidianNode(record.target)) return true;
    const added = record.addedNodes;
    const removed = record.removedNodes;
    if ((!added || added.length === 0) && (!removed || removed.length === 0)) {
      return true;
    }
    if (added) {
      for (let i = 0; i < added.length; i += 1) {
        if (!isManagedObsidianNode(added[i])) return false;
      }
    }
    if (removed) {
      for (let i = 0; i < removed.length; i += 1) {
        if (!isManagedObsidianNode(removed[i])) return false;
      }
    }
    return true;
  }

  function scheduleSync() {
    if (state.syncScheduled) return;
    state.syncScheduled = true;
    const run = () => {
      state.syncScheduled = false;
      if (typeof location !== 'undefined' && location.origin !== EXPECTED_ORIGIN) {
        return;
      }
      const existing = document.getElementById ? document.getElementById(STYLE_ID) : null;
      const dups = document.querySelectorAll ? document.querySelectorAll('#' + STYLE_ID) : null;
      if (!existing || (dups && dups.length > 1) || state.pendingQueue.length > 0) {
        ensureStyleAttached(!existing);
      }
    };
    if (typeof queueMicrotask === 'function') {
      queueMicrotask(run);
    } else {
      setTimeout(run, 0);
    }
  }

  function startObserverIfPossible() {
    if (state.observerStarted || typeof MutationObserver !== 'function') {
      return;
    }
    const target = document.documentElement || document;
    if (!target) {
      return;
    }
    state.observerStarted = true;
    const observer = new MutationObserver((records) => {
      if (state.disabled || state.isMutating) {
        return;
      }
      let sawContentMutation = false;
      let styleTouched = false;
      for (let i = 0; i < records.length; i += 1) {
        const rec = records[i];
        if (!isStyleOnlyRecord(rec)) {
          sawContentMutation = true;
          if (rec.addedNodes) {
            for (let j = 0; j < rec.addedNodes.length; j += 1) {
              collectDirtyTokensFromNode(rec.addedNodes[j]);
            }
          }
        } else {
          if (rec.removedNodes && rec.removedNodes.length > 0) {
            styleTouched = true;
          }
        }
      }
      const currentHref = typeof location.href === 'string' ? location.href : '';
      if (currentHref !== state.lastHref) {
        state.lastHref = currentHref;
        styleTouched = true;
      }
      if (!sawContentMutation && !styleTouched) {
        return;
      }
      if (styleTouched || !document.getElementById(STYLE_ID) || state.pendingQueue.length > 0) {
        scheduleSync();
      }
      if (sawContentMutation && state.procRules && state.procRules.length > 0) {
        scheduleProceduralPass(false);
      }
    });
    observer.observe(target, { childList: true, subtree: true });
    state.observer = observer;
  }

  function compileProceduralRegex(step) {
    if (!step || !step.isRegex) return null;
    if (Object.prototype.hasOwnProperty.call(step, '_re')) return step._re;
    let compiled = null;
    try {
      compiled = new RegExp(step.pattern || '', step.flags || '');
    } catch (_err) {
      compiled = null;
    }
    step._re = compiled;
    return compiled;
  }

  function matchesElementCss(el, selector) {
    if (!el || el.nodeType !== 1 || !selector) return false;
    try {
      if (typeof el.matches === 'function') return el.matches(selector);
      if (typeof el.webkitMatchesSelector === 'function') return el.webkitMatchesSelector(selector);
    } catch (_err) {}
    return false;
  }

  function queryElementsBounded(root, selector, maxCount) {
    if (!root || typeof root.querySelectorAll !== 'function' || !selector) return [];
    let list;
    try {
      list = root.querySelectorAll(selector);
    } catch (_err) {
      return [];
    }
    if (!list || !list.length) return [];
    const limit = Math.min(list.length, maxCount);
    const out = new Array(limit);
    for (let i = 0; i < limit; i += 1) {
      out[i] = list[i];
    }
    return out;
  }

  function isProtectedDomRoot(el) {
    return !el || el.nodeType !== 1 ||
      el === document.documentElement ||
      el === document.body ||
      el === document.head ||
      el.id === STYLE_ID;
  }

  function evalStepChain(candidates, steps, startIndex) {
    let current = candidates;
    for (let idx = startIndex; idx < steps.length; idx += 1) {
      if (!current || current.length === 0) return [];
      const step = steps[idx];
      const op = step.op;
      if (op === 'sub_query') {
        const next = [];
        const seen = typeof Set === 'function' ? new Set() : null;
        for (let c = 0; c < current.length && next.length < MAX_PROC_NODES; c += 1) {
          const found = queryElementsBounded(current[c], step.selector, 64);
          for (let f = 0; f < found.length && next.length < MAX_PROC_NODES; f += 1) {
            if (!seen || !seen.has(found[f])) {
              if (seen) seen.add(found[f]);
              next.push(found[f]);
            }
          }
        }
        current = next;
      } else if (op === 'has_text') {
        const re = step.isRegex ? compileProceduralRegex(step) : null;
        const next = [];
        for (let c = 0; c < current.length; c += 1) {
          const el = current[c];
          const txt = String((el && el.textContent) || '').slice(0, 16384);
          const matched = step.isRegex
            ? (re ? re.test(txt) : false)
            : (txt.indexOf(step.pattern || '') !== -1);
          if (matched) next.push(el);
        }
        current = next;
      } else if (op === 'upward') {
        const next = [];
        const seen = typeof Set === 'function' ? new Set() : null;
        const maxSteps = step.depth > 0 ? Math.min(step.depth, MAX_UPWARD_DEPTH) : MAX_UPWARD_DEPTH;
        for (let c = 0; c < current.length; c += 1) {
          let cur = current[c].parentElement || current[c].parentNode;
          for (let d = 1; d <= maxSteps && cur; d += 1) {
            if (isProtectedDomRoot(cur)) break;
            let hit = false;
            if (step.depth > 0) {
              hit = d === step.depth;
            } else if (step.nested && step.nested.length > 0) {
              const firstNested = step.nested[0];
              if (firstNested.op === 'query' || firstNested.op === 'sub_query') {
                if (matchesElementCss(cur, firstNested.selector)) {
                  hit = evalStepChain([cur], step.nested, 1).length > 0;
                }
              } else {
                hit = evalStepChain([cur], step.nested, 0).length > 0;
              }
            } else if (step.selector) {
              hit = matchesElementCss(cur, step.selector);
            }
            if (hit) {
              if (!seen || !seen.has(cur)) {
                if (seen) seen.add(cur);
                next.push(cur);
              }
              break;
            }
            cur = cur.parentElement || cur.parentNode;
          }
        }
        current = next;
      } else if (op === 'has') {
        const nested = step.nested || [];
        if (nested.length === 0) continue;
        const next = [];
        for (let c = 0; c < current.length; c += 1) {
          const el = current[c];
          const first = nested[0];
          let matched = false;
          if (first.op === 'query' || first.op === 'sub_query') {
            const desc = queryElementsBounded(el, first.selector, 64);
            matched = desc.length > 0 && evalStepChain(desc, nested, 1).length > 0;
          } else {
            matched = evalStepChain([el], nested, 0).length > 0;
          }
          if (matched) next.push(el);
        }
        current = next;
      } else if (op === 'not') {
        const nested = step.nested || [];
        if (nested.length === 0) continue;
        const next = [];
        for (let c = 0; c < current.length; c += 1) {
          const el = current[c];
          const first = nested[0];
          let excluded = false;
          if (first.op === 'query' || first.op === 'sub_query') {
            if (matchesElementCss(el, first.selector)) {
              excluded = evalStepChain([el], nested, 1).length > 0;
            }
          } else {
            excluded = evalStepChain([el], nested, 0).length > 0;
          }
          if (!excluded) next.push(el);
        }
        current = next;
      }
    }
    return current;
  }

  function hideProceduralElement(el) {
    if (isProtectedDomRoot(el)) return;
    if (state.procHiddenSet && state.procHiddenSet.has(el)) return;
    if (state.procHiddenSet) state.procHiddenSet.add(el);
    let prevDisplay = '';
    let prevPriority = '';
    let hadStyleAttr = false;
    try {
      hadStyleAttr = typeof el.hasAttribute === 'function' ? el.hasAttribute('style') : false;
      if (el.style) {
        if (typeof el.style.getPropertyValue === 'function') {
          prevDisplay = el.style.getPropertyValue('display') || '';
        }
        if (typeof el.style.getPropertyPriority === 'function') {
          prevPriority = el.style.getPropertyPriority('display') || '';
        }
        if (typeof el.style.setProperty === 'function') {
          el.style.setProperty('display', 'none', 'important');
        } else {
          el.style.display = 'none';
        }
      }
    } catch (_err) {
      return;
    }
    state.procHidden.push({
      el: el,
      hadStyleAttr: hadStyleAttr,
      prevDisplay: prevDisplay,
      prevPriority: prevPriority
    });
  }

  function runProceduralPass() {
    if (state.disabled || !state.procRules || state.procRules.length === 0) return;
    if (typeof location !== 'undefined' && location.origin !== EXPECTED_ORIGIN) return;
    state.procLastRunMs = Date.now();
    state.isMutating = true;
    try {
      for (let r = 0; r < state.procRules.length; r += 1) {
        const rule = state.procRules[r];
        if (!rule || !rule.steps || rule.steps.length === 0) continue;
        const firstStep = rule.steps[0];
        if (firstStep.op !== 'query' || !firstStep.selector) continue;
        const initialNodes = queryElementsBounded(document, firstStep.selector, MAX_PROC_NODES);
        if (initialNodes.length === 0) continue;
        const matched = evalStepChain(initialNodes, rule.steps, 1);
        for (let m = 0; m < matched.length; m += 1) {
          hideProceduralElement(matched[m]);
        }
      }
    } finally {
      state.isMutating = false;
    }
  }

  function scheduleProceduralPass(immediate) {
    if (state.disabled || !state.procRules || state.procRules.length === 0) return;
    if (immediate) {
      if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
        const onReady = () => {
          state.procScheduled = false;
          runProceduralPass();
        };
        onReady.__obsidianInternal = true;
        document.addEventListener('DOMContentLoaded', onReady, { once: true });
      } else {
        runProceduralPass();
      }
      return;
    }
    if (state.procScheduled) return;
    state.procScheduled = true;
    const elapsed = Date.now() - state.procLastRunMs;
    const delay = elapsed >= PROC_THROTTLE_MS ? 16 : (PROC_THROTTLE_MS - elapsed);
    const timerFn = typeof setTimeout === 'function' ? setTimeout : null;
    if (!timerFn) {
      state.procScheduled = false;
      runProceduralPass();
      return;
    }
    state.procTimer = timerFn(() => {
      state.procScheduled = false;
      state.procTimer = null;
      runProceduralPass();
    }, delay);
  }

  function addProceduralRules(rules) {
    if (!rules || rules.length === 0) return;
    let added = false;
    for (let i = 0; i < rules.length; i += 1) {
      const rule = rules[i];
      if (!rule || !rule.key || state.procExecutedKeys.has(rule.key)) continue;
      if (state.procRules.length >= ${ProceduralCosmeticRuleIndex.MAX_RULES_PER_PAGE}) break;
      state.procExecutedKeys.add(rule.key);
      state.procRules.push(rule);
      added = true;
    }
    if (added) {
      scheduleProceduralPass(true);
    }
  }

  function installSpaNavigationHooks() {
    if (state.spaHooked || typeof window === 'undefined' || typeof history === 'undefined') {
      return;
    }
    state.spaHooked = true;
    const onSpaNavigate = () => {
      state.lastHref = typeof location.href === 'string' ? location.href : '';
      scheduleSync();
      if (state.procRules && state.procRules.length > 0) {
        scheduleProceduralPass(false);
      }
    };
    onSpaNavigate.__obsidianInternal = true;
    try {
      const origPushState = history.pushState;
      if (typeof origPushState === 'function') {
        history.pushState = function () {
          const res = origPushState.apply(this, arguments);
          onSpaNavigate();
          return res;
        };
      }
      const origReplaceState = history.replaceState;
      if (typeof origReplaceState === 'function') {
        history.replaceState = function () {
          const res = origReplaceState.apply(this, arguments);
          onSpaNavigate();
          return res;
        };
      }
      window.addEventListener('popstate', onSpaNavigate);
    } catch (_err) {
      // Ignore if host locks History API prototype.
    }
  }

  state.applySelectors = queueSelectors;
  state.applyProceduralRules = addProceduralRules;
  queueSelectors(INITIAL_SELECTORS);
  startObserverIfPossible();
  installSpaNavigationHooks();
  if (INITIAL_PROCEDURAL && INITIAL_PROCEDURAL.length > 0) {
    addProceduralRules(INITIAL_PROCEDURAL);
  }
  if (typeof document.addEventListener === 'function' && document.readyState === 'loading') {
    const onDomLoaded = () => {
      ensureStyleAttached(false);
      if (state.procRules && state.procRules.length > 0) {
        runProceduralPass();
      }
    };
    onDomLoaded.__obsidianInternal = true;
    document.addEventListener('DOMContentLoaded', onDomLoaded, { once: true });
  }
})();
""".trimIndent()
  }

  /**
   * Builds a Kotlin-initiated script that applies additional validated selectors (e.g. generic
   * class/id matches or fallback initial hiding) into the single managed `<style>` element.
   */
  fun buildApplySelectorsScript(selectors: List<String>, expectedOrigin: String): String {
    val sanitized = sanitizeList(selectors)
    if (sanitized.isEmpty()) return ""
    val selectorsJson = Json.encodeToString(sanitized)
    val originJson = Json.encodeToString(expectedOrigin)
    val fullFallback = buildDocumentStartScript(sanitized, expectedOrigin)
    return """
(() => {
  'use strict';
  if (typeof location === 'undefined' || location.origin !== $originJson || typeof document === 'undefined') {
    return;
  }
  const st = document[Symbol.for('__obsidian_cosmetic_doc_state_v1')];
  if (st && typeof st.applySelectors === 'function') {
    st.disabled = false;
    st.applySelectors($selectorsJson);
    return;
  }
$fullFallback
})();
""".trimIndent()
  }

  /**
   * Builds a Kotlin-initiated cleanup script that disconnects the document's cosmetic
   * `MutationObserver`, clears procedural rules/timers, restores procedurally hidden elements, and
   * removes `__obsidian_cosmetic_style` when protection is paused.
   */
  fun buildDisableCleanupScript(expectedOrigin: String): String {
    val originJson = Json.encodeToString(expectedOrigin)
    val styleIdJson = Json.encodeToString(STYLE_ELEMENT_ID)
    return """
(() => {
  'use strict';
  if (typeof location === 'undefined' || location.origin !== $originJson) {
    return;
  }
  if (typeof document === 'undefined') {
    return;
  }
  const STYLE_ID = $styleIdJson;
  const STATE_SYMBOL = Symbol.for('__obsidian_cosmetic_doc_state_v1');
  const state = document[STATE_SYMBOL];
  if (state) {
    state.disabled = true;
    state.pendingQueue = [];
    state.dirtyClasses.clear();
    state.dirtyIds.clear();
    if (state.procTimer && typeof clearTimeout === 'function') {
      try { clearTimeout(state.procTimer); } catch (_err) {}
    }
    state.procTimer = null;
    state.procScheduled = false;
    if (state.procRules) state.procRules = [];
    if (state.procExecutedKeys && typeof state.procExecutedKeys.clear === 'function') {
      state.procExecutedKeys.clear();
    }
    if (state.procHidden && state.procHidden.length > 0) {
      state.isMutating = true;
      try {
        for (let i = 0; i < state.procHidden.length; i += 1) {
          const rec = state.procHidden[i];
          const el = rec && rec.el;
          if (!el || !el.style) continue;
          try {
            if (rec.prevDisplay && typeof el.style.setProperty === 'function') {
              el.style.setProperty('display', rec.prevDisplay, rec.prevPriority || '');
            } else if (typeof el.style.removeProperty === 'function') {
              el.style.removeProperty('display');
              if (!rec.hadStyleAttr && typeof el.getAttribute === 'function' && !el.getAttribute('style') && typeof el.removeAttribute === 'function') {
                el.removeAttribute('style');
              }
            } else {
              el.style.display = rec.prevDisplay || '';
            }
          } catch (_err) {}
        }
      } finally {
        state.isMutating = false;
      }
      state.procHidden = [];
      if (typeof WeakSet === 'function') state.procHiddenSet = new WeakSet();
    }
    if (state.observer && typeof state.observer.disconnect === 'function') {
      try { state.observer.disconnect(); } catch (_err) {}
      state.observerStarted = false;
      state.observer = null;
    }
  }
  const WS_SYMBOL = Symbol.for('__obsidian_ws_guard_v1');
  const rootObj = typeof globalThis !== 'undefined' ? globalThis : (typeof window !== 'undefined' ? window : null);
  const wsState = rootObj && rootObj[WS_SYMBOL];
  if (wsState) {
    wsState.enabled = false;
    wsState.rules = [];
  }
  const nodes = document.querySelectorAll ? document.querySelectorAll('#' + STYLE_ID + ', meta[data-obsidian-csp="1"]') : null;
  if (nodes && nodes.length > 0) {
    for (let i = 0; i < nodes.length; i += 1) {
      const node = nodes[i];
      if (node && node.parentNode) {
        node.parentNode.removeChild(node);
      }
    }
  } else {
    const byId = document.getElementById ? document.getElementById(STYLE_ID) : null;
    if (byId && byId.parentNode) {
      byId.parentNode.removeChild(byId);
    }
  }
})();
""".trimIndent()
  }

  /**
   * Builds a Kotlin-initiated read-only script that collects unique `class` and `id` tokens from
   * the current document (or incremental observer queue) without mutating webpage state.
   */
  fun buildDomScanScript(expectedOrigin: String, fullScan: Boolean): String {
    val originJson = Json.encodeToString(expectedOrigin)
    val styleIdJson = Json.encodeToString(STYLE_ELEMENT_ID)
    val fullFlag = if (fullScan) "true" else "false"

    return """
(() => {
  'use strict';
  if (typeof location === 'undefined' || location.origin !== $originJson) {
    return null;
  }
  if (typeof document === 'undefined') {
    return null;
  }
  const STYLE_ID = $styleIdJson;
  const STATE_SYMBOL = Symbol.for('__obsidian_cosmetic_doc_state_v1');
  const MAX_TOKENS = ${CosmeticSelectorSanitizer.MAX_DOM_TOKENS_PER_SCAN};
  const classSet = new Set();
  const idSet = new Set();
  const state = document[STATE_SYMBOL];

  if ($fullFlag || !state) {
    const nodes = document.querySelectorAll ? document.querySelectorAll('[id],[class]') : [];
    const limit = Math.min(nodes.length, MAX_TOKENS);
    for (let i = 0; i < limit; i += 1) {
      const el = nodes[i];
      if (!el || el.id === STYLE_ID) continue;
      if (el.id && idSet.size < MAX_TOKENS) {
        idSet.add(String(el.id));
      }
      if (el.classList) {
        for (let j = 0; j < el.classList.length && classSet.size < MAX_TOKENS; j += 1) {
          const cls = el.classList[j];
          if (cls) {
            classSet.add(cls);
          }
        }
      }
    }
    if (state) {
      state.dirtyClasses.clear();
      state.dirtyIds.clear();
    }
  } else {
    state.dirtyClasses.forEach((cls) => {
      if (classSet.size < MAX_TOKENS) classSet.add(cls);
    });
    state.dirtyIds.forEach((id) => {
      if (idSet.size < MAX_TOKENS) idSet.add(id);
    });
    state.dirtyClasses.clear();
    state.dirtyIds.clear();
  }

  return {
    origin: location.origin,
    href: location.href,
    classes: Array.from(classSet),
    ids: Array.from(idSet)
  };
})();
""".trimIndent()
  }

  /**
   * Builds an origin-locked, idempotent fallback script that runs validated [scriptlets] at most
   * once per document when `DOCUMENT_START_SCRIPT` was unavailable.
   */
  fun buildScriptletsScript(
    scriptlets: List<ScriptletInvocation>,
    expectedOrigin: String,
  ): String {
    val block = buildScriptletExecutionBlock(scriptlets)
    if (block.isEmpty()) return ""
    val originJson = Json.encodeToString(expectedOrigin)
    return """
(() => {
  'use strict';
  const EXPECTED_ORIGIN = $originJson;
  if (typeof location === 'undefined' || location.origin !== EXPECTED_ORIGIN) {
    return;
  }
  if (typeof document === 'undefined') {
    return;
  }
  const STATE_SYMBOL = Symbol.for('__obsidian_cosmetic_doc_state_v1');
  let state = document[STATE_SYMBOL];
  if (!state) {
    state = {
      applied: new Set(),
      executedScriptlets: new Set(),
      pendingQueue: [],
      dirtyClasses: new Set(),
      dirtyIds: new Set(),
      isMutating: false,
      observerStarted: false,
      spaHooked: false,
      syncScheduled: false,
      disabled: false,
      lastHref: typeof location.href === 'string' ? location.href : ''
    };
    try {
      Object.defineProperty(document, STATE_SYMBOL, {
        value: state,
        configurable: false,
        enumerable: false,
        writable: false
      });
    } catch (_err) {
      return;
    }
  } else {
    state.disabled = false;
    if (!state.executedScriptlets) {
      state.executedScriptlets = new Set();
    }
  }
$block
})();
""".trimIndent()
  }

  private fun buildScriptletExecutionBlock(scriptlets: List<ScriptletInvocation>): String {
    if (scriptlets.isEmpty()) return ""
    val sb = StringBuilder()
    val seen = HashSet<String>()
    for (invocation in scriptlets) {
      if (!seen.add(invocation.signature)) continue
      val body = ScriptletRegistry.buildInvocationBody(invocation.canonicalName, invocation.args) ?: continue
      val sigJson = Json.encodeToString(invocation.signature)
      sb.append("  if (!state.disabled && !state.executedScriptlets.has(").append(sigJson).append(")) {\n")
      sb.append("    state.executedScriptlets.add(").append(sigJson).append(");\n")
      sb.append("    (() => {\n")
      for (line in body.lines()) {
        sb.append("      ").append(line).append('\n')
      }
      sb.append("    })();\n")
      sb.append("  }\n")
    }
    return sb.toString().trimEnd()
  }

  private fun buildWebSocketGuardBlock(wsRulesJson: String, wsEnabledFlag: String): String {
    return """
  (() => {
    const WS_SYMBOL = Symbol.for('__obsidian_ws_guard_v1');
    const root = typeof globalThis !== 'undefined' ? globalThis : (typeof window !== 'undefined' ? window : null);
    if (!root || typeof root.WebSocket !== 'function') return;
    let wsState = root[WS_SYMBOL];
    const incomingRules = $wsRulesJson;
    if (!wsState) {
      wsState = {
        enabled: $wsEnabledFlag,
        rules: incomingRules,
        installed: false
      };
      try {
        Object.defineProperty(root, WS_SYMBOL, {
          value: wsState,
          configurable: false,
          enumerable: false,
          writable: false
        });
      } catch (_err) {
        return;
      }
    } else {
      wsState.enabled = $wsEnabledFlag;
      wsState.rules = incomingRules;
    }
    if (wsState.installed) return;
    wsState.installed = true;

    const MULTI_PART_SUFFIX = new Set([
      'co.uk', 'org.uk', 'me.uk', 'net.uk', 'ac.uk', 'gov.uk',
      'com.au', 'net.au', 'org.au', 'co.jp', 'ne.jp', 'or.jp',
      'com.br', 'org.br', 'com.cn', 'com.hk', 'com.tw', 'co.in',
      'co.nz', 'co.za', 'com.sg', 'co.kr', 'com.mx', 'com.ar',
      'github.io', 'pages.dev', 'workers.dev', 'cloudfront.net'
    ]);

    function getBaseDomainJs(host) {
      if (!host) return '';
      const clean = String(host).toLowerCase().replace(/^\[|\]$/g, '');
      if (!clean || clean === 'localhost') return clean;
      if (/^\d{1,3}(?:\.\d{1,3}){3}$/.test(clean) || clean.indexOf(':') !== -1) return clean;
      const parts = clean.split('.');
      if (parts.length <= 2) return clean;
      const tail2 = parts.slice(-2).join('.');
      if (MULTI_PART_SUFFIX.has(tail2) && parts.length >= 3) {
        return parts.slice(-3).join('.');
      }
      return tail2;
    }

    function compileRuleRe(text) {
      if (!text) return null;
      try {
        return new RegExp(text, 'i');
      } catch (_err) {
        return null;
      }
    }

    function shouldBlockWsUrl(targetHref) {
      if (!wsState.enabled || state.disabled) return false;
      let parsed;
      try {
        parsed = new URL(String(targetHref), typeof location !== 'undefined' ? location.href : undefined);
      } catch (_err) {
        return false;
      }
      const wsHost = String(parsed.hostname || '').toLowerCase().replace(/^\[|\]$/g, '');
      if (typeof location !== 'undefined' &&
          String(location.protocol || '').toLowerCase() === 'https:' &&
          String(parsed.protocol || '').toLowerCase() === 'ws:' &&
          wsHost !== 'localhost' && wsHost !== '127.0.0.1' && wsHost !== '::1') {
        return true;
      }
      const rules = wsState.rules;
      if (!rules || rules.length === 0) return false;
      const pageHost = typeof location !== 'undefined' ? String(location.hostname || '').toLowerCase() : '';
      const isThirdParty = pageHost ? getBaseDomainJs(wsHost) !== getBaseDomainJs(pageHost) : false;
      const afterAuth = (parsed.port ? ':' + parsed.port : '') + parsed.pathname + parsed.search + parsed.hash;

      let matchedBlock = false;
      let matchedException = false;
      for (let i = 0; i < rules.length; i += 1) {
        const r = rules[i];
        if (!r) continue;
        if (r.partyConstraint === '3p' && !isThirdParty) continue;
        if (r.partyConstraint === '1p' && isThirdParty) continue;
        let hit = false;
        if (r.matchType === 'any') {
          hit = true;
        } else if (r.matchType === 'host') {
          const h = String(r.pattern || '').toLowerCase();
          if (wsHost === h || wsHost.endsWith('.' + h)) {
            if (!r.suffixRegex) {
              hit = true;
            } else {
              if (!Object.prototype.hasOwnProperty.call(r, '_sre')) r._sre = compileRuleRe(r.suffixRegex);
              hit = Boolean(r._sre && r._sre.test(afterAuth));
            }
          }
        } else if (r.matchType === 'regex') {
          if (!Object.prototype.hasOwnProperty.call(r, '_re')) r._re = compileRuleRe(r.pattern);
          hit = Boolean(r._re && r._re.test(parsed.href));
        }
        if (!hit) continue;
        if (r.isException) {
          matchedException = true;
        } else if (r.important) {
          return true;
        } else {
          matchedBlock = true;
        }
      }
      return matchedBlock && !matchedException;
    }

    function createBlockedWebSocket(targetUrl) {
      const listeners = new Map();
      const dummy = {
        url: String(targetUrl),
        readyState: 3,
        CONNECTING: 0,
        OPEN: 1,
        CLOSING: 2,
        CLOSED: 3,
        protocol: '',
        extensions: '',
        bufferedAmount: 0,
        binaryType: 'blob',
        onopen: null,
        onerror: null,
        onclose: null,
        onmessage: null,
        send() {},
        close() {},
        addEventListener(type, fn) {
          if (typeof fn !== 'function') return;
          if (!listeners.has(type)) listeners.set(type, new Set());
          listeners.get(type).add(fn);
        },
        removeEventListener(type, fn) {
          if (listeners.has(type)) listeners.get(type).delete(fn);
        },
        dispatchEvent(ev) {
          if (!ev || !ev.type) return true;
          const propHandler = dummy['on' + ev.type];
          if (typeof propHandler === 'function') {
            try { propHandler.call(dummy, ev); } catch (_e) {}
          }
          const set = listeners.get(ev.type);
          if (set) {
            set.forEach((fn) => {
              try { fn.call(dummy, ev); } catch (_e) {}
            });
          }
          return true;
        }
      };
      const schedule = typeof setTimeout === 'function' ? setTimeout : (fn) => Promise.resolve().then(fn);
      schedule(() => {
        dummy.dispatchEvent({ type: 'error', target: dummy });
        dummy.dispatchEvent({ type: 'close', code: 1006, reason: 'Blocked by Obsidian', wasClean: false, target: dummy });
      }, 0);
      return dummy;
    }

    const OrigWebSocket = root.WebSocket;
    const WrappedWebSocket = function ObsidianWebSocket(url, protocols) {
      if (shouldBlockWsUrl(url)) {
        return createBlockedWebSocket(url);
      }
      return protocols !== undefined ? new OrigWebSocket(url, protocols) : new OrigWebSocket(url);
    };
    WrappedWebSocket.prototype = OrigWebSocket.prototype;
    WrappedWebSocket.CONNECTING = OrigWebSocket.CONNECTING !== undefined ? OrigWebSocket.CONNECTING : 0;
    WrappedWebSocket.OPEN = OrigWebSocket.OPEN !== undefined ? OrigWebSocket.OPEN : 1;
    WrappedWebSocket.CLOSING = OrigWebSocket.CLOSING !== undefined ? OrigWebSocket.CLOSING : 2;
    WrappedWebSocket.CLOSED = OrigWebSocket.CLOSED !== undefined ? OrigWebSocket.CLOSED : 3;
    try {
      Object.defineProperty(root, 'WebSocket', {
        value: WrappedWebSocket,
        configurable: true,
        writable: true
      });
    } catch (_err) {
      root.WebSocket = WrappedWebSocket;
    }
  })();
    """.trimIndent()
  }

  private fun sanitizeList(selectors: List<String>): List<String> {
    if (selectors.isEmpty()) return emptyList()
    val out = ArrayList<String>(selectors.size.coerceAtMost(CosmeticSelectorSanitizer.MAX_SELECTORS_PER_BATCH))
    val seen = HashSet<String>(selectors.size.coerceAtMost(CosmeticSelectorSanitizer.MAX_SELECTORS_PER_BATCH))
    for (raw in selectors) {
      if (out.size >= CosmeticSelectorSanitizer.MAX_SELECTORS_PER_BATCH) break
      val clean = CosmeticSelectorSanitizer.sanitizeCssSelector(raw) ?: continue
      if (seen.add(clean)) {
        out.add(clean)
      }
    }
    return out
  }

  private fun sanitizeCspPolicies(policies: List<String>): List<String> {
    if (policies.isEmpty()) return emptyList()
    val out = ArrayList<String>(policies.size.coerceAtMost(CspRuleIndex.MAX_ACTIVE_POLICIES_PER_PAGE))
    val seen = HashSet<String>(policies.size.coerceAtMost(CspRuleIndex.MAX_ACTIVE_POLICIES_PER_PAGE))
    for (raw in policies) {
      if (out.size >= CspRuleIndex.MAX_ACTIVE_POLICIES_PER_PAGE) break
      val validation = CspPolicyValidator.validateForMeta(raw)
      if (validation.status != CspValidationStatus.VALID_FOR_META) continue
      val clean = validation.normalizedPolicy ?: continue
      if (seen.add(clean)) {
        out.add(clean)
      }
    }
    return out
  }
}
