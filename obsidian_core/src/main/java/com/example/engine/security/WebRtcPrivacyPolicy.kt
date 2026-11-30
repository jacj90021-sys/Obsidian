package com.example.engine.security

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class WebRtcPolicy(
  val jsMode: String,
) {
  /**
   * Default P20 privacy mode: restricts local LAN, RFC1918, loopback, link-local, CGNAT, and
   * `.local` mDNS host ICE candidates and SDP lines at the JS/WebRTC API boundary while allowing
   * STUN/TURN `srflx` and `relay` connections for real-time audio/video sites.
   */
  RESTRICT_LOCAL_IP("restrict_local_ip"),

  /**
   * Strictest WebRTC privacy mode: neutralizes `RTCPeerConnection` / `RTCDataChannel`, rejects
   * `getUserMedia`, and denies WebRTC capture permission requests in `WebChromeClient`.
   */
  DISABLED("disabled"),

  /**
   * Standard browser WebRTC behavior (filter-list `##+js(nowebrtc)` scriptlets still apply when matched).
   */
  ALLOW("allow"),
}

/**
 * Generates origin-locked, toggleable WebRTC privacy protection JavaScript for `DOCUMENT_START_SCRIPT`
 * and live policy updates.
 *
 * Scope note: Android System WebView does not expose Chromium's C++ `webrtc_ip_handling_policy`
 * preference via `android.webkit.WebSettings` or `androidx.webkit.WebSettingsCompat`.
 * - [WebRtcPolicy.RESTRICT_LOCAL_IP] suppresses JS-observable host/private/mDNS ICE candidates and
 *   redacts local IPs from SDP/stats while preserving end-of-candidates signaling and STUN/TURN.
 * - [WebRtcPolicy.DISABLED] disables WebRTC JS constructors and media capture APIs completely so
 *   native ICE socket gathering is never initiated by webpage scripts.
 */
object WebRtcPrivacyScriptBuilder {
  private val SYMBOL_NAME = "__obsidian_webrtc_privacy_v1"

  fun buildDocumentStartScript(
    policy: WebRtcPolicy,
    expectedOrigin: String,
    blockMixedWebSocket: Boolean = true,
  ): String {
    val originJson = Json.encodeToString(expectedOrigin)
    val modeJson = Json.encodeToString(policy.jsMode)
    val mixedWsFlag = if (blockMixedWebSocket) "true" else "false"

    return """
(() => {
  'use strict';
  const EXPECTED_ORIGIN = $originJson;
  if (typeof location === 'undefined' || location.origin !== EXPECTED_ORIGIN) {
    return;
  }
  const STATE_KEY = Symbol.for('$SYMBOL_NAME');
  const root = typeof globalThis !== 'undefined' ? globalThis : window;
  let state = root[STATE_KEY];
  if (!state) {
    state = {
      mode: $modeJson,
      blockMixedWs: $mixedWsFlag,
      installed: false
    };
    try {
      Object.defineProperty(root, STATE_KEY, {
        value: state,
        configurable: false,
        enumerable: false,
        writable: false
      });
    } catch (_err) {
      return;
    }
  } else {
    state.mode = $modeJson;
    state.blockMixedWs = $mixedWsFlag;
  }

  if (state.installed) {
    return;
  }
  state.installed = true;

  function isPrivateOrLocalIp(ip) {
    if (typeof ip !== 'string' || !ip) return false;
    const raw = ip.trim().toLowerCase();
    if (!raw) return false;
    if (raw.endsWith('.local') || raw === 'localhost') return true;

    // IPv4 check
    const v4Match = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(raw);
    if (v4Match) {
      const a = Number(v4Match[1]);
      const b = Number(v4Match[2]);
      const c = Number(v4Match[3]);
      const d = Number(v4Match[4]);
      if (a > 255 || b > 255 || c > 255 || d > 255) return false;
      if (a === 0 || a === 10 || a === 127) return true;
      if (a === 169 && b === 254) return true;
      if (a === 172 && b >= 16 && b <= 31) return true;
      if (a === 192 && b === 168) return true;
      if (a === 100 && b >= 64 && b <= 127) return true;
      return false;
    }

    // IPv6 check (remove zone index if any)
    const v6 = raw.split('%')[0];
    if (v6.indexOf(':') !== -1) {
      if (v6 === '::' || v6 === '::1' || v6 === '0:0:0:0:0:0:0:1') return true;
      if (/^fe[89ab][0-9a-f]?:/i.test(v6)) return true;
      if (/^f[cd][0-9a-f]{0,2}:/i.test(v6)) return true;
      if (v6.indexOf('::ffff:') === 0) {
        return isPrivateOrLocalIp(v6.slice(7));
      }
    }
    return false;
  }

  function isBlockedIceCandidate(candidateObj) {
    if (!candidateObj) return false;
    const candStr = typeof candidateObj.candidate === 'string' ? candidateObj.candidate : '';
    const candType = typeof candidateObj.type === 'string' ? candidateObj.type.toLowerCase() : '';
    const addr = typeof candidateObj.address === 'string' ? candidateObj.address : '';
    if (candType === 'host') return true;
    if (addr && isPrivateOrLocalIp(addr)) return true;
    if (!candStr) return false;
    if (/\btyp\s+host\b/i.test(candStr)) return true;
    if (/[a-z0-9-]+\.local\b/i.test(candStr)) return true;
    const parts = candStr.trim().split(/\s+/);
    if (parts.length >= 5 && isPrivateOrLocalIp(parts[4])) {
      return true;
    }
    return false;
  }

  function sanitizeCandidateString(candStr) {
    if (typeof candStr !== 'string' || !candStr) return candStr;
    return candStr.replace(/(\braddr\s+)(\S+)/gi, function (_, prefix, raddr) {
      if (isPrivateOrLocalIp(raddr)) {
        return prefix + (raddr.indexOf(':') !== -1 ? '::' : '0.0.0.0');
      }
      return prefix + raddr;
    });
  }

  function sanitizeIceCandidateEvent(ev) {
    if (!ev || !ev.candidate) return ev;
    const cand = ev.candidate;
    const rawStr = typeof cand.candidate === 'string' ? cand.candidate : '';
    const cleanStr = sanitizeCandidateString(rawStr);
    const hasPrivateRel = typeof cand.relatedAddress === 'string' && isPrivateOrLocalIp(cand.relatedAddress);
    if (cleanStr === rawStr && !hasPrivateRel) {
      return ev;
    }
    const cleanCand = Object.assign({}, cand, {
      candidate: cleanStr,
      relatedAddress: hasPrivateRel
        ? (cand.relatedAddress.indexOf(':') !== -1 ? '::' : '0.0.0.0')
        : cand.relatedAddress
    });
    return {
      candidate: cleanCand,
      url: ev.url,
      type: ev.type || 'icecandidate'
    };
  }

  function sanitizeSdpText(sdp) {
    if (typeof sdp !== 'string' || !sdp) return sdp;
    const lines = sdp.split(/\r?\n/);
    const kept = [];
    for (let i = 0; i < lines.length; i += 1) {
      let line = lines[i];
      if (/^a=candidate:/i.test(line)) {
        if (isBlockedIceCandidate({ candidate: line })) {
          continue;
        }
        line = sanitizeCandidateString(line);
      } else if (/^c=IN\s+IP([46])\s+(\S+)/i.test(line)) {
        const m = /^c=IN\s+IP([46])\s+(\S+)/i.exec(line);
        if (m && isPrivateOrLocalIp(m[2])) {
          line = 'c=IN IP' + m[1] + ' ' + (m[1] === '4' ? '0.0.0.0' : '::');
        }
      } else if (/^o=(\S+)\s+(\S+)\s+(\S+)\s+IN\s+IP([46])\s+(\S+)/i.test(line)) {
        const m = /^o=(\S+)\s+(\S+)\s+(\S+)\s+IN\s+IP([46])\s+(\S+)/i.exec(line);
        if (m && isPrivateOrLocalIp(m[5])) {
          line = 'o=' + m[1] + ' ' + m[2] + ' ' + m[3] + ' IN IP' + m[4] + ' ' + (m[4] === '4' ? '0.0.0.0' : '::');
        }
      }
      kept.push(line);
    }
    return kept.join('\r\n');
  }

  function sanitizeSessionDescription(desc) {
    if (!desc || typeof desc.sdp !== 'string') return desc;
    const cleanSdp = sanitizeSdpText(desc.sdp);
    if (cleanSdp === desc.sdp) return desc;
    return {
      type: desc.type,
      sdp: cleanSdp
    };
  }

  function wrapPeerConnectionConstructor(origCtor) {
    if (typeof origCtor !== 'function') return null;
    const wrappedCtor = function ObsidianRTCPeerConnection(config, constraints) {
      if (state.mode === 'disabled') {
        const err = typeof DOMException === 'function'
          ? new DOMException('WebRTC is disabled by Obsidian privacy settings.', 'NotAllowedError')
          : new Error('WebRTC is disabled by Obsidian privacy settings.');
        throw err;
      }

      const pc = new origCtor(config, constraints);
      if (state.mode === 'allow') {
        return pc;
      }

      let userOnIceCandidate = null;
      const listenerMap = typeof WeakMap === 'function' ? new WeakMap() : null;

      try {
        const origDesc = Object.getOwnPropertyDescriptor(origCtor.prototype, 'onicecandidate');
        Object.defineProperty(pc, 'onicecandidate', {
          configurable: true,
          enumerable: true,
          get() {
            return userOnIceCandidate;
          },
          set(fn) {
            userOnIceCandidate = typeof fn === 'function' ? fn : null;
            const adapter = userOnIceCandidate
              ? function (ev) {
                  if (state.mode === 'restrict_local_ip' && ev && ev.candidate) {
                    if (isBlockedIceCandidate(ev.candidate)) {
                      return;
                    }
                    return userOnIceCandidate.call(this, sanitizeIceCandidateEvent(ev));
                  }
                  return userOnIceCandidate.call(this, ev);
                }
              : null;
            if (origDesc && typeof origDesc.set === 'function') {
              origDesc.set.call(pc, adapter);
            } else {
              pc.__obsidian_inner_onicecandidate = adapter;
            }
          }
        });
      } catch (_err) {}

      if (typeof pc.addEventListener === 'function') {
        const origAdd = pc.addEventListener.bind(pc);
        const origRemove = typeof pc.removeEventListener === 'function' ? pc.removeEventListener.bind(pc) : null;
        pc.addEventListener = function (type, listener, options) {
          if (type === 'icecandidate' && typeof listener === 'function' && state.mode === 'restrict_local_ip') {
            const wrapped = function (ev) {
              if (state.mode === 'restrict_local_ip' && ev && ev.candidate) {
                if (isBlockedIceCandidate(ev.candidate)) {
                  return;
                }
                return listener.call(this, sanitizeIceCandidateEvent(ev));
              }
              return listener.call(this, ev);
            };
            if (listenerMap) listenerMap.set(listener, wrapped);
            return origAdd(type, wrapped, options);
          }
          return origAdd(type, listener, options);
        };
        if (origRemove) {
          pc.removeEventListener = function (type, listener, options) {
            const mapped = listenerMap && listenerMap.get(listener);
            return origRemove(type, mapped || listener, options);
          };
        }
      }

      if (typeof pc.createOffer === 'function') {
        const origCreateOffer = pc.createOffer.bind(pc);
        pc.createOffer = function () {
          return Promise.resolve(origCreateOffer.apply(this, arguments)).then((desc) => {
            return state.mode === 'restrict_local_ip' ? sanitizeSessionDescription(desc) : desc;
          });
        };
      }

      if (typeof pc.createAnswer === 'function') {
        const origCreateAnswer = pc.createAnswer.bind(pc);
        pc.createAnswer = function () {
          return Promise.resolve(origCreateAnswer.apply(this, arguments)).then((desc) => {
            return state.mode === 'restrict_local_ip' ? sanitizeSessionDescription(desc) : desc;
          });
        };
      }

      if (typeof pc.setLocalDescription === 'function') {
        const origSetLocal = pc.setLocalDescription.bind(pc);
        pc.setLocalDescription = function (desc) {
          if (state.mode === 'restrict_local_ip' && desc) {
            return origSetLocal(sanitizeSessionDescription(desc));
          }
          return origSetLocal.apply(this, arguments);
        };
      }

      const descProps = ['localDescription', 'currentLocalDescription', 'pendingLocalDescription'];
      for (let i = 0; i < descProps.length; i += 1) {
        const prop = descProps[i];
        try {
          const pd = Object.getOwnPropertyDescriptor(origCtor.prototype, prop);
          if (pd && typeof pd.get === 'function') {
            Object.defineProperty(pc, prop, {
              configurable: true,
              enumerable: true,
              get() {
                const raw = pd.get.call(pc);
                return state.mode === 'restrict_local_ip' ? sanitizeSessionDescription(raw) : raw;
              }
            });
          }
        } catch (_err) {}
      }

      if (typeof pc.getStats === 'function') {
        const origGetStats = pc.getStats.bind(pc);
        pc.getStats = function () {
          return Promise.resolve(origGetStats.apply(this, arguments)).then((report) => {
            if (state.mode !== 'restrict_local_ip' || !report || typeof report.forEach !== 'function') {
              return report;
            }
            const safeEntries = [];
            report.forEach((stat, key) => {
              if (!stat) return;
              if (stat.type === 'local-candidate' &&
                  (stat.candidateType === 'host' || isPrivateOrLocalIp(stat.address || stat.ip || ''))) {
                return;
              }
              safeEntries.push([key, stat]);
            });
            return new Map(safeEntries);
          });
        };
      }

      return pc;
    };
    wrappedCtor.prototype = origCtor.prototype;
    return wrappedCtor;
  }

  const rtcNames = ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection'];
  for (let i = 0; i < rtcNames.length; i += 1) {
    const name = rtcNames[i];
    const orig = root[name];
    if (typeof orig === 'function') {
      const wrapped = wrapPeerConnectionConstructor(orig);
      if (wrapped) {
        try {
          Object.defineProperty(root, name, {
            value: wrapped,
            configurable: true,
            writable: true
          });
        } catch (_err) {
          root[name] = wrapped;
        }
      }
    }
  }

  if (typeof root.RTCDataChannel === 'function') {
    const OrigDC = root.RTCDataChannel;
    root.RTCDataChannel = function () {
      if (state.mode === 'disabled') {
        throw new Error('RTCDataChannel is disabled by Obsidian privacy settings.');
      }
      return Reflect.construct(OrigDC, arguments);
    };
    root.RTCDataChannel.prototype = OrigDC.prototype;
  }

  if (typeof navigator !== 'undefined') {
    if (navigator.mediaDevices && typeof navigator.mediaDevices.getUserMedia === 'function') {
      const origGum = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
      try {
        Object.defineProperty(navigator.mediaDevices, 'getUserMedia', {
          configurable: true,
          writable: true,
          value: function () {
            if (state.mode === 'disabled') {
              const err = typeof DOMException === 'function'
                ? new DOMException('Media capture disabled by Obsidian WebRTC privacy settings.', 'NotAllowedError')
                : new Error('Media capture disabled.');
              return Promise.reject(err);
            }
            return origGum.apply(this, arguments);
          }
        });
      } catch (_err) {}
    }
    const legacyGum = ['getUserMedia', 'webkitGetUserMedia', 'mozGetUserMedia'];
    for (let i = 0; i < legacyGum.length; i += 1) {
      const name = legacyGum[i];
      if (typeof navigator[name] === 'function') {
        const origLegacy = navigator[name].bind(navigator);
        try {
          navigator[name] = function (constraints, successCb, errorCb) {
            if (state.mode === 'disabled') {
              if (typeof errorCb === 'function') {
                errorCb(new Error('WebRTC disabled by Obsidian privacy settings.'));
              }
              return;
            }
            return origLegacy(constraints, successCb, errorCb);
          };
        } catch (_err) {}
      }
    }
  }
})();
""".trimIndent()
  }

  fun buildSetModeScript(policy: WebRtcPolicy, expectedOrigin: String): String {
    val originJson = Json.encodeToString(expectedOrigin)
    val modeJson = Json.encodeToString(policy.jsMode)
    return """
(() => {
  'use strict';
  if (typeof location === 'undefined' || location.origin !== $originJson) return;
  const root = typeof globalThis !== 'undefined' ? globalThis : window;
  const st = root[Symbol.for('$SYMBOL_NAME')];
  if (st) {
    st.mode = $modeJson;
  }
})();
""".trimIndent()
  }
}
