package com.example.engine.security

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Generates origin-locked, idempotent, toggleable JavaScript defenses for the core WebView
 * fingerprinting surfaces covered in P21:
 * - Canvas (`HTMLCanvasElement.toDataURL`, `toBlob`, `OffscreenCanvas.convertToBlob`,
 *   `CanvasRenderingContext2D.getImageData`)
 * - WebGL & WebGL2 (`getParameter`, `getSupportedExtensions`, `getExtension`, `readPixels`)
 * - AudioContext & OfflineAudioContext (`AudioBuffer.getChannelData`, `copyFromChannel`,
 *   `AnalyserNode` readbacks, latency quantization)
 * - Font & Text Measurement (`CanvasRenderingContext2D.measureText`, strict `document.fonts.check`)
 * - Navigator, Hardware, Client Hints, Screen & MediaDevices (`hardwareConcurrency`, `deviceMemory`,
 *   `platform`, `plugins`/`mimeTypes`, `userAgentData.getHighEntropyValues`, `screen.avail*` /
 *   color depths without mutating CSS viewport dimensions, ungranted `enumerateDevices`)
 *
 * All scripts:
 * - Are guarded by `location.origin === EXPECTED_ORIGIN` so seeds never cross origins.
 * - Use `Symbol.for('__obsidian_fp_guard_v1')` for idempotence across reinjections.
 * - Support live reconfiguration / disabling via [buildSetConfigScript].
 */
object FingerprintProtectionScriptBuilder {
  private const val SYMBOL_NAME = "__obsidian_fp_guard_v1"

  fun buildDocumentStartScript(
    expectedOrigin: String,
    seedHex: String,
    config: EffectiveFingerprintConfig,
    isDesktopMode: Boolean = false,
  ): String {
    val originJson = Json.encodeToString(expectedOrigin)
    val seedParts = splitSeedHex(seedHex)
    val desktopFlag = if (isDesktopMode) "true" else "false"
    val cfgObj = configJsonObject(config)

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
      seedLo: ${seedParts.first},
      seedHi: ${seedParts.second},
      desktop: $desktopFlag,
      cfg: $cfgObj,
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
    state.seedLo = ${seedParts.first};
    state.seedHi = ${seedParts.second};
    state.desktop = $desktopFlag;
    state.cfg = $cfgObj;
  }

  if (state.installed) {
    return;
  }
  state.installed = true;

  function mix32(a, b, c, d) {
    let h = (state.seedLo ^ (a | 0)) >>> 0;
    h = Math.imul(h ^ (b | 0), 0x85ebca6b) >>> 0;
    h = Math.imul(h ^ (c | 0), 0xc2b2ae35) >>> 0;
    h = Math.imul(h ^ (d | 0) ^ state.seedHi, 0x27d4eb2f) >>> 0;
    h ^= h >>> 16;
    return h >>> 0;
  }

  function hashString32(str, init) {
    let h = (state.seedLo ^ (init | 0) ^ 0x811c9dc5) >>> 0;
    if (typeof str === 'string') {
      for (let i = 0; i < str.length; i += 1) {
        h ^= str.charCodeAt(i);
        h = Math.imul(h, 0x01000193) >>> 0;
      }
    }
    return h >>> 0;
  }

  function wrapGetter(target, prop, resolver) {
    if (!target) return;
    let desc = null;
    try {
      desc = Object.getOwnPropertyDescriptor(target, prop);
    } catch (_err) {}
    const origGet = desc && typeof desc.get === 'function' ? desc.get : null;
    const hasOwn = desc && Object.prototype.hasOwnProperty.call(desc, 'value');
    const origVal = hasOwn ? desc.value : undefined;
    if (desc && desc.configurable === false) {
      return;
    }
    try {
      Object.defineProperty(target, prop, {
        configurable: true,
        enumerable: desc ? Boolean(desc.enumerable) : true,
        get: function () {
          let nativeVal;
          try {
            nativeVal = origGet ? origGet.call(this) : origVal;
          } catch (_err) {
            nativeVal = origVal;
          }
          return resolver.call(this, nativeVal);
        }
      });
    } catch (_err) {}
  }

  // -------------------------------------------------------------------------
  // 1. Canvas Protection (bounded deterministic pixel readback farbling)
  // -------------------------------------------------------------------------
  function perturbRgbaBuffer(data, width, height, strict, opTag) {
    if (!data || typeof data.length !== 'number') return;
    const totalPixels = (data.length / 4) | 0;
    if (totalPixels < 16 || width <= 0 || height <= 0) return;

    const maxSamples = strict ? 192 : 96;
    const maxProbes = Math.min(totalPixels, maxSamples * 6);
    const mag = strict ? 2 : 1;
    let modified = 0;
    let nonZeroCandidate = -1;

    for (let step = 0; step < maxProbes && modified < maxSamples; step += 1) {
      const rnd = mix32(width, height, opTag, step);
      const px = rnd % totalPixels;
      const off = px * 4;
      const alpha = data[off + 3];
      if (alpha === 0) continue;
      nonZeroCandidate = off;
      const ch = (rnd >>> 8) % 3;
      const dir = ((rnd >>> 10) & 1) === 0 ? 1 : -1;
      const idx = off + ch;
      const cur = data[idx];
      let next;
      if (cur <= mag - 1 && dir < 0) {
        next = cur + mag;
      } else if (cur >= 256 - mag && dir > 0) {
        next = cur - mag;
      } else {
        next = cur + dir * mag;
      }
      if (next !== cur) {
        data[idx] = next < 0 ? 0 : (next > 255 ? 255 : next);
        modified += 1;
      }
    }

    if (modified === 0 && nonZeroCandidate >= 0) {
      const ch = (state.seedLo & 3) % 3;
      const idx = nonZeroCandidate + ch;
      data[idx] = data[idx] >= 254 ? data[idx] - mag : data[idx] + mag;
    }
  }

  const CanvasCtx2DProto = typeof root.CanvasRenderingContext2D === 'function'
    ? root.CanvasRenderingContext2D.prototype
    : null;
  const HtmlCanvasProto = typeof root.HTMLCanvasElement === 'function'
    ? root.HTMLCanvasElement.prototype
    : null;

  const origGetImageData = CanvasCtx2DProto && typeof CanvasCtx2DProto.getImageData === 'function'
    ? CanvasCtx2DProto.getImageData
    : null;
  const origPutImageData = CanvasCtx2DProto && typeof CanvasCtx2DProto.putImageData === 'function'
    ? CanvasCtx2DProto.putImageData
    : null;
  const origMeasureText = CanvasCtx2DProto && typeof CanvasCtx2DProto.measureText === 'function'
    ? CanvasCtx2DProto.measureText
    : null;
  const origGetContext = HtmlCanvasProto && typeof HtmlCanvasProto.getContext === 'function'
    ? HtmlCanvasProto.getContext
    : null;
  const origToDataURL = HtmlCanvasProto && typeof HtmlCanvasProto.toDataURL === 'function'
    ? HtmlCanvasProto.toDataURL
    : null;
  const origToBlob = HtmlCanvasProto && typeof HtmlCanvasProto.toBlob === 'function'
    ? HtmlCanvasProto.toBlob
    : null;
  const origCreateElement = typeof root.document !== 'undefined' &&
    typeof root.document.createElement === 'function'
    ? root.document.createElement.bind(root.document)
    : null;

  function buildPerturbedCanvasClone(canvas, opTag) {
    if (!canvas || !origCreateElement || !origGetContext || !origGetImageData || !origPutImageData) {
      return null;
    }
    const w = canvas.width | 0;
    const h = canvas.height | 0;
    if (w <= 0 || h <= 0 || w * h < 16) {
      return null;
    }
    const clone = origCreateElement('canvas');
    if (!clone) return null;
    clone.width = w;
    clone.height = h;
    const cloneCtx = origGetContext.call(clone, '2d');
    if (!cloneCtx) return null;

    const src2d = origGetContext.call(canvas, '2d');
    if (src2d) {
      const imgData = origGetImageData.call(src2d, 0, 0, w, h);
      if (!imgData || !imgData.data) return null;
      perturbRgbaBuffer(imgData.data, w, h, state.cfg.strict, opTag);
      origPutImageData.call(cloneCtx, imgData, 0, 0);
      return clone;
    }

    if (typeof cloneCtx.drawImage === 'function') {
      cloneCtx.drawImage(canvas, 0, 0);
      const imgData = origGetImageData.call(cloneCtx, 0, 0, w, h);
      if (!imgData || !imgData.data) return null;
      perturbRgbaBuffer(imgData.data, w, h, state.cfg.strict, opTag);
      origPutImageData.call(cloneCtx, imgData, 0, 0);
      return clone;
    }
    return null;
  }

  if (CanvasCtx2DProto && origGetImageData) {
    try {
      Object.defineProperty(CanvasCtx2DProto, 'getImageData', {
        configurable: true,
        writable: true,
        value: function getImageData(sx, sy, sw, sh) {
          const imageData = origGetImageData.apply(this, arguments);
          if (state.cfg.canvas && imageData && imageData.data) {
            const w = imageData.width || sw || 0;
            const h = imageData.height || sh || 0;
            perturbRgbaBuffer(imageData.data, w, h, state.cfg.strict, 0x47494D44);
          }
          return imageData;
        }
      });
    } catch (_err) {}
  }

  if (HtmlCanvasProto && origToDataURL) {
    try {
      Object.defineProperty(HtmlCanvasProto, 'toDataURL', {
        configurable: true,
        writable: true,
        value: function toDataURL() {
          if (!state.cfg.canvas) {
            return origToDataURL.apply(this, arguments);
          }
          try {
            const clone = buildPerturbedCanvasClone(this, 0x54445552);
            if (clone) {
              return origToDataURL.apply(clone, arguments);
            }
          } catch (err) {
            if (err && err.name === 'SecurityError') {
              throw err;
            }
          }
          return origToDataURL.apply(this, arguments);
        }
      });
    } catch (_err) {}
  }

  if (HtmlCanvasProto && origToBlob) {
    try {
      Object.defineProperty(HtmlCanvasProto, 'toBlob', {
        configurable: true,
        writable: true,
        value: function toBlob(callback, type, quality) {
          if (!state.cfg.canvas) {
            return origToBlob.apply(this, arguments);
          }
          try {
            const clone = buildPerturbedCanvasClone(this, 0x54445552);
            if (clone) {
              return origToBlob.apply(clone, arguments);
            }
          } catch (err) {
            if (err && err.name === 'SecurityError') {
              throw err;
            }
          }
          return origToBlob.apply(this, arguments);
        }
      });
    } catch (_err) {}
  }

  const OffscreenProto = typeof root.OffscreenCanvas === 'function'
    ? root.OffscreenCanvas.prototype
    : null;
  if (OffscreenProto && typeof OffscreenProto.convertToBlob === 'function') {
    const origConvertToBlob = OffscreenProto.convertToBlob;
    try {
      Object.defineProperty(OffscreenProto, 'convertToBlob', {
        configurable: true,
        writable: true,
        value: function convertToBlob() {
          if (!state.cfg.canvas || !origGetContext || !origGetImageData || !origPutImageData) {
            return origConvertToBlob.apply(this, arguments);
          }
          try {
            const w = this.width | 0;
            const h = this.height | 0;
            if (w > 0 && h > 0 && w * h >= 16 && typeof root.OffscreenCanvas === 'function') {
              const src2d = this.getContext('2d');
              if (src2d && typeof src2d.getImageData === 'function') {
                const raw = src2d.getImageData(0, 0, w, h);
                if (raw && raw.data) {
                  perturbRgbaBuffer(raw.data, w, h, state.cfg.strict, 0x54445552);
                  const clone = new root.OffscreenCanvas(w, h);
                  const c2d = clone.getContext('2d');
                  if (c2d && typeof c2d.putImageData === 'function') {
                    c2d.putImageData(raw, 0, 0);
                    return origConvertToBlob.apply(clone, arguments);
                  }
                }
              }
            }
          } catch (err) {
            if (err && err.name === 'SecurityError') {
              throw err;
            }
          }
          return origConvertToBlob.apply(this, arguments);
        }
      });
    } catch (_err) {}
  }

  // -------------------------------------------------------------------------
  // 2. WebGL & WebGL2 Protection (consistent conservative generalization + readPixels)
  // -------------------------------------------------------------------------
  function wrapWebGlPrototype(glProto) {
    if (!glProto) return;

    const origGetParameter = typeof glProto.getParameter === 'function'
      ? glProto.getParameter
      : null;
    const origGetSupportedExtensions = typeof glProto.getSupportedExtensions === 'function'
      ? glProto.getSupportedExtensions
      : null;
    const origGetExtension = typeof glProto.getExtension === 'function'
      ? glProto.getExtension
      : null;
    const origReadPixels = typeof glProto.readPixels === 'function'
      ? glProto.readPixels
      : null;

    if (origGetSupportedExtensions) {
      try {
        Object.defineProperty(glProto, 'getSupportedExtensions', {
          configurable: true,
          writable: true,
          value: function getSupportedExtensions() {
            const exts = origGetSupportedExtensions.call(this);
            if (!state.cfg.webGl || !Array.isArray(exts)) {
              return exts;
            }
            if (!state.cfg.strict) {
              return exts.filter((e) => e !== 'WEBGL_debug_shaders');
            }
            return exts.filter((e) =>
              e !== 'WEBGL_debug_renderer_info' &&
              e !== 'WEBGL_debug_shaders' &&
              e !== 'EXT_disjoint_timer_query' &&
              e !== 'EXT_disjoint_timer_query_webgl2'
            );
          }
        });
      } catch (_err) {}
    }

    if (origGetExtension) {
      try {
        Object.defineProperty(glProto, 'getExtension', {
          configurable: true,
          writable: true,
          value: function getExtension(name) {
            if (state.cfg.webGl && typeof name === 'string') {
              const lower = name.toLowerCase();
              if (lower === 'webgl_debug_shaders') {
                return null;
              }
              if (state.cfg.strict && (
                lower === 'webgl_debug_renderer_info' ||
                lower === 'ext_disjoint_timer_query' ||
                lower === 'ext_disjoint_timer_query_webgl2'
              )) {
                return null;
              }
            }
            return origGetExtension.call(this, name);
          }
        });
      } catch (_err) {}
    }

    if (origGetParameter) {
      try {
        Object.defineProperty(glProto, 'getParameter', {
          configurable: true,
          writable: true,
          value: function getParameter(pname) {
            const val = origGetParameter.call(this, pname);
            if (!state.cfg.webGl) return val;

            // VENDOR (0x1F00) & RENDERER (0x1F01)
            if (pname === 0x1F00) return 'WebKit';
            if (pname === 0x1F01) return 'WebKit WebGL';

            // WEBGL_debug_renderer_info: UNMASKED_VENDOR_WEBGL (0x9245) & UNMASKED_RENDERER_WEBGL (0x9246)
            if (pname === 0x9245) {
              if (val === null || val === undefined) return val;
              return (state.cfg.strict || state.desktop) ? 'WebKit' : 'Google Inc. (Android)';
            }
            if (pname === 0x9246) {
              if (val === null || val === undefined) return val;
              return (state.cfg.strict || state.desktop)
                ? 'WebKit WebGL'
                : 'ANGLE (Android, OpenGL ES)';
            }

            // Conservative downward capability bucketing (never exceeds native hardware value)
            if (typeof val === 'number' && val > 0) {
              if (pname === 0x0D33 || pname === 0x84E8 || pname === 0x851C) {
                const cap = state.cfg.strict ? 4096 : 8192;
                return val < cap ? val : cap;
              }
              if (pname === 0x8872 || pname === 0x8B4C) {
                const cap = 16;
                return val < cap ? val : cap;
              }
              if (pname === 0x8B4D) {
                const cap = 32;
                return val < cap ? val : cap;
              }
            }

            if (state.cfg.strict && val && typeof val.length === 'number' && val.length === 2) {
              // ALIASED_LINE_WIDTH_RANGE (0x846E) & ALIASED_POINT_SIZE_RANGE (0x846D)
              if (pname === 0x846E && val[0] <= 1 && val[1] > 1) {
                return typeof Float32Array === 'function'
                  ? new Float32Array([val[0], 1])
                  : [val[0], 1];
              }
              if (pname === 0x846D && val[0] <= 64 && val[1] > 64) {
                return typeof Float32Array === 'function'
                  ? new Float32Array([val[0], 64])
                  : [val[0], 64];
              }
            }
            return val;
          }
        });
      } catch (_err) {}
    }

    if (origReadPixels) {
      try {
        Object.defineProperty(glProto, 'readPixels', {
          configurable: true,
          writable: true,
          value: function readPixels(x, y, width, height, format, type, pixels) {
            origReadPixels.apply(this, arguments);
            if (!state.cfg.webGl) return;
            if (!pixels || typeof pixels.length !== 'number' || pixels.length < 64) return;
            if (pixels.BYTES_PER_ELEMENT !== 1) return;
            const w = width | 0;
            const h = height | 0;
            if (w * h < 16) return;
            perturbRgbaBuffer(pixels, w, h, state.cfg.strict, 0x57474C52);
          }
        });
      } catch (_err) {}
    }
  }

  wrapWebGlPrototype(typeof root.WebGLRenderingContext === 'function' ? root.WebGLRenderingContext.prototype : null);
  wrapWebGlPrototype(typeof root.WebGL2RenderingContext === 'function' ? root.WebGL2RenderingContext.prototype : null);

  // -------------------------------------------------------------------------
  // 3. AudioContext & OfflineAudioContext Protection (readback only, playback untouched)
  // -------------------------------------------------------------------------
  const perturbedAudioChannels = typeof WeakMap === 'function' ? new WeakMap() : null;
  const cachedAudioChannelViews = typeof WeakMap === 'function' ? new WeakMap() : null;

  function perturbAudioArrayDeterministic(buf, channelIndex) {
    if (!buf || typeof buf.length !== 'number' || buf.length === 0) return;
    const len = buf.length;
    const maxSamples = Math.min(len, state.cfg.strict ? 128 : 64);
    const scale = state.cfg.strict ? 5e-6 : 1e-6;
    for (let step = 0; step < maxSamples; step += 1) {
      const rnd = mix32(len, channelIndex | 0, step, 0x41554449);
      const idx = rnd % len;
      const sample = buf[idx];
      if (!state.cfg.strict && sample === 0) {
        continue;
      }
      const frac = (((rnd >>> 8) & 0xFF) + 1) / 256.0;
      const sign = ((rnd >>> 16) & 1) === 0 ? 1 : -1;
      buf[idx] = sample + sign * frac * scale;
    }
  }

  const AudioBufProto = typeof root.AudioBuffer === 'function' ? root.AudioBuffer.prototype : null;
  if (AudioBufProto && typeof AudioBufProto.getChannelData === 'function') {
    const origGetChannelData = AudioBufProto.getChannelData;
    const origCopyFromChannel = typeof AudioBufProto.copyFromChannel === 'function'
      ? AudioBufProto.copyFromChannel
      : null;

    function ensureChannelPerturbed(audioBuf, channelNum) {
      const ch = channelNum | 0;
      const data = origGetChannelData.call(audioBuf, ch);
      if (!state.cfg.audio || !data) return data;

      if (perturbedAudioChannels) {
        let chSet = perturbedAudioChannels.get(audioBuf);
        if (!chSet) {
          chSet = {};
          perturbedAudioChannels.set(audioBuf, chSet);
        }
        if (chSet[ch]) {
          return cachedAudioChannelViews && cachedAudioChannelViews.get(audioBuf) &&
            cachedAudioChannelViews.get(audioBuf)[ch]
            ? cachedAudioChannelViews.get(audioBuf)[ch]
            : data;
        }
        chSet[ch] = true;
        perturbAudioArrayDeterministic(data, ch);
        if (cachedAudioChannelViews) {
          let map = cachedAudioChannelViews.get(audioBuf);
          if (!map) {
            map = {};
            cachedAudioChannelViews.set(audioBuf, map);
          }
          map[ch] = data;
        }
      }
      return data;
    }

    try {
      Object.defineProperty(AudioBufProto, 'getChannelData', {
        configurable: true,
        writable: true,
        value: function getChannelData(channel) {
          return ensureChannelPerturbed(this, channel);
        }
      });
    } catch (_err) {}

    if (origCopyFromChannel) {
      try {
        Object.defineProperty(AudioBufProto, 'copyFromChannel', {
          configurable: true,
          writable: true,
          value: function copyFromChannel(destination, channelNumber, bufferOffset) {
            if (!state.cfg.audio || !destination) {
              return origCopyFromChannel.apply(this, arguments);
            }
            const perturbed = ensureChannelPerturbed(this, channelNumber);
            if (perturbed && typeof perturbed.length === 'number') {
              const offset = (bufferOffset | 0) < 0 ? 0 : (bufferOffset | 0);
              const count = Math.min(destination.length, Math.max(0, perturbed.length - offset));
              for (let i = 0; i < count; i += 1) {
                destination[i] = perturbed[offset + i];
              }
              return;
            }
            return origCopyFromChannel.apply(this, arguments);
          }
        });
      } catch (_err) {}
    }
  }

  const AnalyserProto = typeof root.AnalyserNode === 'function' ? root.AnalyserNode.prototype : null;
  if (AnalyserProto) {
    function wrapAnalyserFloat(methodName, tag) {
      const orig = AnalyserProto[methodName];
      if (typeof orig !== 'function') return;
      try {
        Object.defineProperty(AnalyserProto, methodName, {
          configurable: true,
          writable: true,
          value: function (array) {
            orig.apply(this, arguments);
            if (!state.cfg.audio || !array || !array.length) return;
            const n = Math.min(array.length, 32);
            for (let step = 0; step < n; step += 1) {
              const rnd = mix32(array.length, tag, step, 0x414E4C59);
              const idx = rnd % array.length;
              const sign = ((rnd >>> 8) & 1) === 0 ? 1 : -1;
              array[idx] = array[idx] + sign * (state.cfg.strict ? 2e-4 : 5e-5);
            }
          }
        });
      } catch (_err) {}
    }

    function wrapAnalyserByte(methodName, tag) {
      const orig = AnalyserProto[methodName];
      if (typeof orig !== 'function') return;
      try {
        Object.defineProperty(AnalyserProto, methodName, {
          configurable: true,
          writable: true,
          value: function (array) {
            orig.apply(this, arguments);
            if (!state.cfg.audio || !array || !array.length) return;
            const n = Math.min(array.length, 16);
            for (let step = 0; step < n; step += 1) {
              const rnd = mix32(array.length, tag, step, 0x414E4C42);
              const idx = rnd % array.length;
              const cur = array[idx];
              if (cur === 0 && !state.cfg.strict) continue;
              const sign = ((rnd >>> 8) & 1) === 0 ? 1 : -1;
              const next = cur + sign;
              array[idx] = next < 0 ? 0 : (next > 255 ? 255 : next);
            }
          }
        });
      } catch (_err) {}
    }

    wrapAnalyserFloat('getFloatFrequencyData', 1);
    wrapAnalyserFloat('getFloatTimeDomainData', 2);
    wrapAnalyserByte('getByteFrequencyData', 3);
    wrapAnalyserByte('getByteTimeDomainData', 4);
  }

  const BaseAudioProto = typeof root.BaseAudioContext === 'function'
    ? root.BaseAudioContext.prototype
    : (typeof root.AudioContext === 'function' ? root.AudioContext.prototype : null);
  if (BaseAudioProto) {
    wrapGetter(BaseAudioProto, 'baseLatency', function (nativeVal) {
      if (!state.cfg.audio || !state.cfg.strict || typeof nativeVal !== 'number') return nativeVal;
      return Math.round(nativeVal * 100) / 100;
    });
    wrapGetter(BaseAudioProto, 'outputLatency', function (nativeVal) {
      if (!state.cfg.audio || !state.cfg.strict || typeof nativeVal !== 'number') return nativeVal;
      return Math.round(nativeVal * 100) / 100;
    });
  }

  // -------------------------------------------------------------------------
  // 4. Font & Text Measurement Protection (non-breaking)
  // -------------------------------------------------------------------------
  if (CanvasCtx2DProto && origMeasureText) {
    try {
      Object.defineProperty(CanvasCtx2DProto, 'measureText', {
        configurable: true,
        writable: true,
        value: function measureText(text) {
          const metrics = origMeasureText.apply(this, arguments);
          if (!state.cfg.fonts || !metrics || typeof metrics.width !== 'number') {
            return metrics;
          }
          const fontStr = typeof this.font === 'string' ? this.font : '';
          const h = hashString32(fontStr, 0x464F4E54);
          const span = state.cfg.strict ? 0.0008 : 0.0003;
          const unit = ((h % 1000) / 1000.0) * 2.0 - 1.0;
          const factor = 1.0 + unit * span;
          const w = metrics.width;
          if (!(w > 0)) return metrics;
          try {
            Object.defineProperty(metrics, 'width', {
              value: w * factor,
              configurable: true,
              enumerable: true,
              writable: true
            });
            if (typeof metrics.actualBoundingBoxRight === 'number') {
              Object.defineProperty(metrics, 'actualBoundingBoxRight', {
                value: metrics.actualBoundingBoxRight * factor,
                configurable: true,
                enumerable: true,
                writable: true
              });
            }
          } catch (_err) {}
          return metrics;
        }
      });
    } catch (_err) {}
  }

  const FontFaceSetProto = typeof root.FontFaceSet === 'function' ? root.FontFaceSet.prototype : null;
  if (FontFaceSetProto && typeof FontFaceSetProto.check === 'function') {
    const origFontCheck = FontFaceSetProto.check;
    const SAFE_GENERIC_OR_ANDROID_FONTS = {
      'sans-serif': true,
      'serif': true,
      'monospace': true,
      'cursive': true,
      'fantasy': true,
      'system-ui': true,
      'ui-sans-serif': true,
      'ui-serif': true,
      'ui-monospace': true,
      'emoji': true,
      'math': true,
      'roboto': true,
      'noto sans': true,
      'noto serif': true,
      'noto color emoji': true,
      'droid sans': true,
      'droid serif': true,
      'droid sans mono': true
    };
    try {
      Object.defineProperty(FontFaceSetProto, 'check', {
        configurable: true,
        writable: true,
        value: function check(fontSpec) {
          const allowed = origFontCheck.apply(this, arguments);
          if (!state.cfg.fonts || !state.cfg.strict || !allowed) {
            return allowed;
          }
          if (typeof fontSpec !== 'string') return allowed;
          const sizeMatch = /\b\d+(?:\.\d+)?(?:px|pt|em|rem|ex|ch|%)(?:\s*\/\s*[\d.\w%-]+)?\s+(.+)$/i.exec(fontSpec);
          const rawList = sizeMatch ? sizeMatch[1] : fontSpec;
          const families = rawList
            .split(',')
            .map((f) => f.trim().replace(/^["']|["']$/g, '').toLowerCase())
            .filter(Boolean);
          if (families.length === 0) return allowed;
          const loaded = [];
          try {
            this.forEach((face) => {
              if (face && typeof face.family === 'string' && face.status === 'loaded') {
                loaded.push(face.family.replace(/^["']|["']$/g, '').toLowerCase());
              }
            });
          } catch (_err) {}
          return families.some((fam) => SAFE_GENERIC_OR_ANDROID_FONTS[fam] || loaded.indexOf(fam) !== -1);
        }
      });
    } catch (_err) {}
  }

  // -------------------------------------------------------------------------
  // 5. Navigator, Client Hints, Screen & MediaDevices Protection
  // -------------------------------------------------------------------------
  const NavProto = typeof root.Navigator === 'function'
    ? root.Navigator.prototype
    : (typeof root.navigator === 'object' ? root.navigator : null);

  if (NavProto) {
    wrapGetter(NavProto, 'hardwareConcurrency', function (nativeVal) {
      if (!state.cfg.navigatorDevice || typeof nativeVal !== 'number') return nativeVal;
      if (state.cfg.strict) return 4;
      if (nativeVal <= 2) return 2;
      if (nativeVal <= 6) return 4;
      return 8;
    });

    if ('deviceMemory' in NavProto || (typeof root.navigator === 'object' && root.navigator && 'deviceMemory' in root.navigator)) {
      wrapGetter(NavProto, 'deviceMemory', function (nativeVal) {
        if (!state.cfg.navigatorDevice || typeof nativeVal !== 'number') return nativeVal;
        return nativeVal <= 2 ? 2 : 4;
      });
    }

    wrapGetter(NavProto, 'platform', function (nativeVal) {
      if (!state.cfg.navigatorDevice || typeof nativeVal !== 'string') return nativeVal;
      if (state.desktop) return 'Linux x86_64';
      const lower = nativeVal.toLowerCase();
      if (lower.indexOf('linux') !== -1 || lower.indexOf('arm') !== -1 || lower.indexOf('aarch') !== -1) {
        return 'Linux armv81';
      }
      return nativeVal;
    });

    const EMPTY_LIST = Object.freeze({
      length: 0,
      item: function () { return null; },
      namedItem: function () { return null; },
      refresh: function () {},
      [Symbol.iterator]: function* () {}
    });

    if ('plugins' in NavProto) {
      wrapGetter(NavProto, 'plugins', function (nativeVal) {
        if (!state.cfg.navigatorDevice || !state.cfg.strict) return nativeVal;
        return EMPTY_LIST;
      });
    }
    if ('mimeTypes' in NavProto) {
      wrapGetter(NavProto, 'mimeTypes', function (nativeVal) {
        if (!state.cfg.navigatorDevice || !state.cfg.strict) return nativeVal;
        return EMPTY_LIST;
      });
    }
  }

  // Client Hints (NavigatorUAData high-entropy reduction while keeping mobile coherence)
  const navObj = typeof root.navigator !== 'undefined' ? root.navigator : null;
  if (navObj && navObj.userAgentData) {
    const uad = navObj.userAgentData;
    const uadProtoRaw = Object.getPrototypeOf(uad);
    const uadProto = (uadProtoRaw && uadProtoRaw !== Object.prototype) ? uadProtoRaw : uad;
    const uadMobileTarget = (Object.prototype.hasOwnProperty.call(uad, 'mobile') || uadProto === uad) ? uad : uadProto;
    wrapGetter(uadMobileTarget, 'mobile', function (nativeVal) {
      if (!state.cfg.navigatorDevice) return nativeVal;
      return !state.desktop;
    });
    const uadPlatformTarget = (Object.prototype.hasOwnProperty.call(uad, 'platform') || uadProto === uad) ? uad : uadProto;
    wrapGetter(uadPlatformTarget, 'platform', function (nativeVal) {
      if (!state.cfg.navigatorDevice) return nativeVal;
      return state.desktop ? 'Linux' : 'Android';
    });
    if (typeof uad.getHighEntropyValues === 'function') {
      const origGetHigh = uad.getHighEntropyValues;
      const uadMethodTarget = (Object.prototype.hasOwnProperty.call(uad, 'getHighEntropyValues') || uadProto === uad)
        ? uad
        : uadProto;
      try {
        Object.defineProperty(uadMethodTarget, 'getHighEntropyValues', {
          configurable: true,
          writable: true,
          value: function getHighEntropyValues(hints) {
            return Promise.resolve(origGetHigh.apply(this, arguments)).then((res) => {
              if (!state.cfg.navigatorDevice || !res || typeof res !== 'object') {
                return res;
              }
              const copy = Object.assign({}, res);
              if ('model' in copy) copy.model = '';
              if ('wow64' in copy) copy.wow64 = false;
              if ('platform' in copy) copy.platform = state.desktop ? 'Linux' : 'Android';
              if ('mobile' in copy) copy.mobile = !state.desktop;
              if (state.desktop) {
                if ('architecture' in copy) copy.architecture = 'x86';
                if ('bitness' in copy) copy.bitness = '64';
                if ('formFactors' in copy) copy.formFactors = ['Desktop'];
              }
              if ('platformVersion' in copy) {
                if (state.cfg.strict) {
                  copy.platformVersion = '';
                } else if (typeof copy.platformVersion === 'string') {
                  const major = copy.platformVersion.split('.')[0];
                  copy.platformVersion = major ? major + '.0.0' : '';
                }
              }
              if ('uaFullVersion' in copy && typeof copy.uaFullVersion === 'string') {
                if (state.cfg.strict) {
                  copy.uaFullVersion = '';
                } else {
                  const major = copy.uaFullVersion.split('.')[0];
                  copy.uaFullVersion = major ? major + '.0.0.0' : '';
                }
              }
              if ('fullVersionList' in copy && Array.isArray(copy.fullVersionList)) {
                copy.fullVersionList = state.cfg.strict
                  ? []
                  : copy.fullVersionList.map((b) => ({
                      brand: b && b.brand ? b.brand : 'Chromium',
                      version: b && typeof b.version === 'string'
                        ? (b.version.split('.')[0] || '128') + '.0.0.0'
                        : '128.0.0.0'
                    }));
              }
              return copy;
            });
          }
        });
      } catch (_err) {}
    }
  }

  // MediaDevices.enumerateDevices protection (collapse ungranted hardware device fingerprinting)
  if (navObj && navObj.mediaDevices && typeof navObj.mediaDevices.enumerateDevices === 'function') {
    const origEnumDevices = navObj.mediaDevices.enumerateDevices.bind(navObj.mediaDevices);
    try {
      Object.defineProperty(navObj.mediaDevices, 'enumerateDevices', {
        configurable: true,
        writable: true,
        value: function enumerateDevices() {
          return Promise.resolve(origEnumDevices()).then((devices) => {
            if (!state.cfg.navigatorDevice || !Array.isArray(devices)) return devices;
            const anyGranted = devices.some((d) => d && typeof d.label === 'string' && d.label.length > 0);
            if (anyGranted && !state.cfg.strict) {
              return devices;
            }
            const seenKinds = {};
            const out = [];
            for (let i = 0; i < devices.length; i += 1) {
              const d = devices[i];
              if (!d || typeof d.kind !== 'string') continue;
              if (state.cfg.strict && d.kind === 'audiooutput') continue;
              if (seenKinds[d.kind]) continue;
              seenKinds[d.kind] = true;
              out.push({
                deviceId: '',
                groupId: '',
                kind: d.kind,
                label: ''
              });
            }
            return out;
          });
        }
      });
    } catch (_err) {}
  }

  // Screen normalization without altering CSS viewport dimensions (window.innerWidth / innerHeight)
  const ScreenProto = typeof root.Screen === 'function'
    ? root.Screen.prototype
    : (typeof root.screen === 'object' ? root.screen : null);
  if (ScreenProto) {
    wrapGetter(ScreenProto, 'availWidth', function (nativeVal) {
      if (!state.cfg.navigatorDevice) return nativeVal;
      const w = typeof this.width === 'number' ? this.width : nativeVal;
      return w;
    });
    wrapGetter(ScreenProto, 'availHeight', function (nativeVal) {
      if (!state.cfg.navigatorDevice) return nativeVal;
      const h = typeof this.height === 'number' ? this.height : nativeVal;
      return h;
    });
    wrapGetter(ScreenProto, 'availLeft', function (nativeVal) {
      return state.cfg.navigatorDevice ? 0 : nativeVal;
    });
    wrapGetter(ScreenProto, 'availTop', function (nativeVal) {
      return state.cfg.navigatorDevice ? 0 : nativeVal;
    });
    wrapGetter(ScreenProto, 'colorDepth', function (nativeVal) {
      return state.cfg.navigatorDevice ? 24 : nativeVal;
    });
    wrapGetter(ScreenProto, 'pixelDepth', function (nativeVal) {
      return state.cfg.navigatorDevice ? 24 : nativeVal;
    });
  }
})();
""".trimIndent()
  }

  fun buildSetConfigScript(
    expectedOrigin: String,
    seedHex: String,
    config: EffectiveFingerprintConfig,
    isDesktopMode: Boolean = false,
  ): String {
    val originJson = Json.encodeToString(expectedOrigin)
    val seedParts = splitSeedHex(seedHex)
    val desktopFlag = if (isDesktopMode) "true" else "false"
    val cfgObj = configJsonObject(config)
    return """
(() => {
  'use strict';
  if (typeof location === 'undefined' || location.origin !== $originJson) return;
  const root = typeof globalThis !== 'undefined' ? globalThis : window;
  const st = root[Symbol.for('$SYMBOL_NAME')];
  if (st) {
    st.seedLo = ${seedParts.first};
    st.seedHi = ${seedParts.second};
    st.desktop = $desktopFlag;
    st.cfg = $cfgObj;
  }
})();
""".trimIndent()
  }

  private fun configJsonObject(config: EffectiveFingerprintConfig): String {
    return "{strict:${config.strictMode},canvas:${config.canvas},webGl:${config.webGl},audio:${config.audio},fonts:${config.fonts},navigatorDevice:${config.navigatorDevice}}"
  }

  private fun splitSeedHex(seedHex: String): Pair<String, String> {
    val clean = seedHex.trim().lowercase().padEnd(16, '0').take(16)
    val hiHex = clean.substring(0, 8)
    val loHex = clean.substring(8, 16)
    val hiVal = hiHex.toLongOrNull(16) ?: 0x13579BDFabcdef01L and 0xFFFFFFFFL
    val loVal = loHex.toLongOrNull(16) ?: 0x2468ACE0L
    return "(0x${loVal.toString(16)} >>> 0)" to "(0x${hiVal.toString(16)} >>> 0)"
  }
}
