package com.example.engine

/**
 * Emulates Chromium's `prefs.viewport_meta_enabled = false` behavior in Android System WebView.
 *
 * Brave/Chrome Android toggles `NavigationController.setUseDesktopUserAgent`, which disables
 * `<meta name="viewport">` so Blink lays out pages at a wide desktop width instead of the phone's
 * ~390px CSS width. Android WebView has no public API for `viewport_meta_enabled = false`, so
 * `useWideViewPort` alone is ignored by responsive websites that include a mobile viewport meta
 * tag. This script overrides `<meta name="viewport">` to a desktop layout width at document-start
 * and keeps it locked against SPA rewrites while desktop mode is active.
 */
object DesktopViewportScriptBuilder {

  const val DESKTOP_VIEWPORT_WIDTH_PX = 1280
  private const val SYMBOL_NAME = "__obsidian_desktop_vp__"

  fun buildEnableScript(widthPx: Int = DESKTOP_VIEWPORT_WIDTH_PX): String =
    """
(() => {
  'use strict';
  if (typeof window === 'undefined' || typeof document === 'undefined') return;
  if (window.top !== window) return;
  const proto = (typeof location !== 'undefined' && location.protocol) || '';
  if (proto !== 'http:' && proto !== 'https:') return;

  const targetContent = 'width=$widthPx';
  const ORIG_ATTR = 'data-obsidian-orig-vp';
  const CREATED_ATTR = 'data-obsidian-created-vp';
  const sym = Symbol.for('$SYMBOL_NAME');

  function applyToMeta(meta) {
    if (!meta || meta.nodeType !== 1) return;
    const name = (meta.getAttribute('name') || '').toLowerCase();
    if (name !== 'viewport') return;
    const current = meta.getAttribute('content') || '';
    if (!meta.hasAttribute(ORIG_ATTR) && !meta.hasAttribute(CREATED_ATTR)) {
      meta.setAttribute(ORIG_ATTR, current);
    }
    if (current !== targetContent) {
      meta.setAttribute('content', targetContent);
    }
  }

  function ensureObserver() {
    const state = window[sym];
    if (!state || !state.enabled || state.observer || typeof MutationObserver !== 'function') return;
    const root = document.documentElement;
    if (!root) return;
    const observer = new MutationObserver((mutations) => {
      if (!state.enabled) return;
      for (let i = 0; i < mutations.length; i += 1) {
        const mut = mutations[i];
        if (mut.type === 'attributes' && mut.attributeName === 'content') {
          applyToMeta(mut.target);
        } else if (mut.type === 'childList') {
          for (let j = 0; j < mut.addedNodes.length; j += 1) {
            const node = mut.addedNodes[j];
            if (!node || node.nodeType !== 1) continue;
            if ((node.tagName || '').toUpperCase() === 'META') {
              applyToMeta(node);
            } else if (typeof node.querySelectorAll === 'function') {
              const nested = node.querySelectorAll('meta[name]');
              for (let k = 0; k < nested.length; k += 1) {
                applyToMeta(nested[k]);
              }
            }
          }
        }
      }
    });
    observer.observe(root, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ['content'],
    });
    state.observer = observer;
  }

  function enforceViewport() {
    const state = window[sym];
    if (!state || !state.enabled) return;
    ensureObserver();
    const metas = document.querySelectorAll('meta[name]');
    let found = false;
    for (let i = 0; i < metas.length; i += 1) {
      const m = metas[i];
      if ((m.getAttribute('name') || '').toLowerCase() === 'viewport') {
        found = true;
        applyToMeta(m);
      }
    }
    if (!found) {
      const parent = document.head || document.documentElement;
      if (parent) {
        const meta = document.createElement('meta');
        meta.setAttribute('name', 'viewport');
        meta.setAttribute('content', targetContent);
        meta.setAttribute(CREATED_ATTR, '1');
        parent.insertBefore(meta, parent.firstChild);
      }
    }
  }

  let state = window[sym];
  if (!state) {
    state = { enabled: true, observer: null, targetContent: targetContent };
    window[sym] = state;
  } else {
    state.enabled = true;
    state.targetContent = targetContent;
  }

  enforceViewport();

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', enforceViewport, { once: true });
    window.addEventListener('load', enforceViewport, { once: true });
  }
})();
""".trimIndent()

  fun buildDisableScript(): String =
    """
(() => {
  'use strict';
  if (typeof window === 'undefined' || typeof document === 'undefined') return;
  if (window.top !== window) return;
  const sym = Symbol.for('$SYMBOL_NAME');
  const state = window[sym];
  if (state) {
    state.enabled = false;
    if (state.observer) {
      try { state.observer.disconnect(); } catch (_err) {}
      state.observer = null;
    }
  }
  const metas = document.querySelectorAll('meta[name]');
  for (let i = 0; i < metas.length; i += 1) {
    const m = metas[i];
    if ((m.getAttribute('name') || '').toLowerCase() !== 'viewport') continue;
    if (m.hasAttribute('data-obsidian-created-vp')) {
      m.remove();
    } else if (m.hasAttribute('data-obsidian-orig-vp')) {
      m.setAttribute('content', m.getAttribute('data-obsidian-orig-vp') || '');
      m.removeAttribute('data-obsidian-orig-vp');
    }
  }
})();
""".trimIndent()
}
