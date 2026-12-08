package com.example

import android.content.Context
import android.os.Looper
import android.webkit.WebView
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.ScriptHandler
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.data.SiteProtectionPolicyEntity
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.security.EffectiveFingerprintConfig
import com.example.engine.security.FingerprintPolicyResolver
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.FingerprintProtectionScriptBuilder
import com.example.engine.security.FingerprintProtectionSettings
import com.example.engine.security.FingerprintSeedProvider
import com.example.engine.security.SiteFingerprintOverride
import com.example.engine.security.WebRtcPolicy
import com.example.engine.security.WebViewPrivacyBridge
import com.example.ui.BrowserScreen
import com.example.ui.BrowserViewModel
import com.example.ui.SettingsScreen
import com.example.ui.theme.ObsidianBrowserTheme
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P21AntiFingerprintingTest {

  @get:Rule val composeRule = createComposeRule()

  private class FakeScriptHandler(
    val originRules: Set<String>,
    val script: String,
  ) : ScriptHandler {
    val removeCount = AtomicInteger(0)
    override fun remove() {
      removeCount.incrementAndGet()
    }
  }

  private class RecordingDocStartBridge(
    override val isDocumentStartSupported: Boolean = true,
  ) : DocumentStartJsBridge {
    val registeredHandlers = CopyOnWriteArrayList<FakeScriptHandler>()
    val evaluatedScripts = CopyOnWriteArrayList<String>()

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      return FakeScriptHandler(allowedOriginRules, script).also { registeredHandlers.add(it) }
    }

    override fun evaluateScript(
      webView: WebView,
      script: String,
      onResult: ((String?) -> Unit)?,
    ) {
      evaluatedScripts.add(script)
      onResult?.invoke("null")
    }
  }

  private class NoOpPrivacyBridge : WebViewPrivacyBridge {
    override val isAttributionBehaviorSupported: Boolean = true
    override val isPaymentRequestSupported: Boolean = true
    override val isMultiProfileSupported: Boolean = true
    override fun disableAttributionReporting(webSettings: android.webkit.WebSettings): Boolean = true
    override fun disablePaymentRequestAndInstruments(webSettings: android.webkit.WebSettings): Boolean = true
    override fun attachPrivateProfile(webView: WebView, profileName: String): Boolean = true
    override fun clearAndDeletePrivateProfile(profileName: String): Boolean = true
  }

  private val noOpCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) {}
      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) {}
      override fun onProgressChanged(tabId: String, progress: Int) {}
      override fun onTitleChanged(tabId: String, title: String) {}
      override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {}
      override fun onPageError(tabId: String, errorDescription: String) {}
      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {}
      override fun onDownloadRequested(
        systemDownloadId: Long,
        fileName: String,
        url: String,
        mimeType: String,
        contentLength: Long,
      ) {}
      override fun onShowFileChooser(
        callback: android.webkit.ValueCallback<Array<android.net.Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  private fun runNodeAssertionScript(jsBody: String) {
    val hasNode =
      try {
        val p = ProcessBuilder("node", "--version").start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
      } catch (_: Throwable) {
        false
      }
    assumeTrue("Node.js runtime unavailable in container", hasNode)

    val tmp = File.createTempFile("p21_antifp_v8_", ".js")
    try {
      tmp.writeText(jsBody, Charsets.UTF_8)
      val proc =
        ProcessBuilder("node", tmp.absolutePath)
          .redirectErrorStream(true)
          .start()
      assertTrue("Node harness timed out", proc.waitFor(15, TimeUnit.SECONDS))
      val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
      assertEquals("Node harness failed:\n$output", 0, proc.exitValue())
    } finally {
      tmp.delete()
    }
  }

  private fun waitForUiCondition(
    timeoutMillis: Long = 5_000L,
    condition: () -> Boolean,
  ) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (condition()) return
      Thread.sleep(15)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for UI condition", condition())
  }

  @Test
  fun test01_seedIsolationCrossOriginPrivateTabsAndBurnRotation() {
    val provider = FingerprintSeedProvider(SecureRandom())

    val normalTab1OriginA = provider.deriveSeedHex("tab-1", isPrivate = false, origin = "https://alpha.example")
    val normalTab2OriginA = provider.deriveSeedHex("tab-2", isPrivate = false, origin = "https://alpha.example")
    val normalTab1OriginB = provider.deriveSeedHex("tab-1", isPrivate = false, origin = "https://beta.example")
    val privateTab1OriginA = provider.deriveSeedHex("priv-1", isPrivate = true, origin = "https://alpha.example")
    val privateTab2OriginA = provider.deriveSeedHex("priv-2", isPrivate = true, origin = "https://alpha.example")

    assertEquals(16, normalTab1OriginA.length)
    assertEquals(normalTab1OriginA, normalTab2OriginA)
    assertNotEquals(normalTab1OriginA, normalTab1OriginB)
    assertNotEquals(normalTab1OriginA, privateTab1OriginA)
    assertNotEquals(privateTab1OriginA, privateTab2OriginA)
    assertTrue(provider.hasPrivateSaltForTest("priv-1"))

    // Closing private tab destroys its isolated salt; reopening same ID derives a fresh salt.
    provider.clearPrivateTab("priv-1")
    assertFalse(provider.hasPrivateSaltForTest("priv-1"))
    val privateTab1Reopened = provider.deriveSeedHex("priv-1", isPrivate = true, origin = "https://alpha.example")
    assertNotEquals(privateTab1OriginA, privateTab1Reopened)

    // Burn rotates normal salt AND clears all remaining private salts.
    provider.rotateNormalSaltAndClearPrivate()
    assertFalse(provider.hasPrivateSaltForTest("priv-1"))
    assertFalse(provider.hasPrivateSaltForTest("priv-2"))
    val postBurnNormalA = provider.deriveSeedHex("tab-1", isPrivate = false, origin = "https://alpha.example")
    assertNotEquals(normalTab1OriginA, postBurnNormalA)
  }

  @Test
  fun test02_policyResolutionCustomTogglesAndPerSiteSubdomainInheritance() {
    val standardSettings = FingerprintProtectionSettings(level = FingerprintProtectionLevel.STANDARD)
    val strictSettings = FingerprintProtectionSettings(level = FingerprintProtectionLevel.STRICT)
    val customAudioOnly =
      FingerprintProtectionSettings(
        level = FingerprintProtectionLevel.CUSTOM,
        canvasEnabled = false,
        webGlEnabled = false,
        audioEnabled = true,
        fontsEnabled = false,
        navigatorDeviceEnabled = false,
      )
    val customAllOff =
      FingerprintProtectionSettings(
        level = FingerprintProtectionLevel.CUSTOM,
        canvasEnabled = false,
        webGlEnabled = false,
        audioEnabled = false,
        fontsEnabled = false,
        navigatorDeviceEnabled = false,
      )

    val overrides =
      mapOf(
        "shop.example" to SiteFingerprintOverride.DISABLED,
        "bank.example" to SiteFingerprintOverride.STRICT,
      )

    // Subdomain inherits parent DISABLED override cleanly.
    val shopSub = FingerprintPolicyResolver.resolveForUrl("https://pay.shop.example/checkout", strictSettings, overrides)
    assertEquals("pay.shop.example", shopSub.normalizedHost)
    assertEquals("shop.example", shopSub.matchedPolicyHost)
    assertEquals(SiteFingerprintOverride.DISABLED, shopSub.overrideMode)
    assertFalse(shopSub.effectiveConfig.isAnyEnabled)

    // Subdomain inherits STRICT override even when global is STANDARD.
    val bankSub = FingerprintPolicyResolver.resolveForUrl("https://app.bank.example/", standardSettings, overrides)
    assertEquals(SiteFingerprintOverride.STRICT, bankSub.overrideMode)
    assertTrue(bankSub.effectiveConfig.strictMode)
    assertTrue(bankSub.effectiveConfig.isAnyEnabled)

    // Custom single-surface config stays exact; all-off reports !isAnyEnabled.
    val customResolved = FingerprintPolicyResolver.resolveForUrl("https://other.example/", customAudioOnly, overrides)
    assertEquals(SiteFingerprintOverride.DEFAULT, customResolved.overrideMode)
    assertFalse(customResolved.effectiveConfig.canvas)
    assertFalse(customResolved.effectiveConfig.webGl)
    assertTrue(customResolved.effectiveConfig.audio)
    assertFalse(customResolved.effectiveConfig.fonts)
    assertFalse(customResolved.effectiveConfig.navigatorDevice)
    assertTrue(customResolved.effectiveConfig.isAnyEnabled)

    val offResolved = FingerprintPolicyResolver.resolveForUrl("https://other.example/", customAllOff, overrides)
    assertFalse(offResolved.effectiveConfig.isAnyEnabled)

    // IP literals and single-label hosts do not parent-match arbitrary domains.
    val localIp = FingerprintPolicyResolver.resolveForUrl("http://192.168.1.10/status", standardSettings, overrides)
    assertNull(localIp.matchedPolicyHost)
    assertEquals(SiteFingerprintOverride.DEFAULT, localIp.overrideMode)
  }

  @Test
  fun test03_nodeV8CanvasDeterminismCrossOriginIsolationAndAlphaPreservation() {
    val provider = FingerprintSeedProvider(SecureRandom())
    val originA = "https://canvas-a.example"
    val originB = "https://canvas-b.example"
    val seedA = provider.deriveSeedHex("tab-1", isPrivate = false, origin = originA)
    val seedAPrivate = provider.deriveSeedHex("priv-1", isPrivate = true, origin = originA)
    val seedB = provider.deriveSeedHex("tab-1", isPrivate = false, origin = originB)

    val standardCfg =
      EffectiveFingerprintConfig(
        strictMode = false,
        canvas = true,
        webGl = false,
        audio = false,
        fonts = false,
        navigatorDevice = false,
      )
    val canvasOffCfg = standardCfg.copy(canvas = false)

    val scriptA = FingerprintProtectionScriptBuilder.buildDocumentStartScript(originA, seedA, standardCfg)
    val scriptAPrivate = FingerprintProtectionScriptBuilder.buildDocumentStartScript(originA, seedAPrivate, standardCfg)
    val scriptB = FingerprintProtectionScriptBuilder.buildDocumentStartScript(originB, seedB, standardCfg)
    val disableCanvas = FingerprintProtectionScriptBuilder.buildSetConfigScript(originA, seedA, canvasOffCfg)

    runNodeAssertionScript(
      """
      const assert = require('node:assert');
      const vm = require('node:vm');

      function runCanvasProbe(origin, scriptSrc, disableScript) {
        function makePixels(w, h) {
          const buf = new Uint8ClampedArray(w * h * 4);
          for (let y = 0; y < h; y++) {
            for (let x = 0; x < w; x++) {
              const i = (y * w + x) * 4;
              if (x < w / 2) {
                // Opaque colored region
                buf[i] = 120; buf[i + 1] = 180; buf[i + 2] = 60; buf[i + 3] = 255;
              } else {
                // Fully transparent region (alpha = 0 must remain untouched)
                buf[i] = 0; buf[i + 1] = 0; buf[i + 2] = 0; buf[i + 3] = 0;
              }
            }
          }
          return buf;
        }

        const backingWeak = new WeakMap();
        function FakeCtx2D(canvas) { this._canvas = canvas; }
        FakeCtx2D.prototype.getImageData = function (sx, sy, sw, sh) {
          const b = backingWeak.get(this._canvas);
          const copy = new Uint8ClampedArray(sw * sh * 4);
          copy.set(b.subarray(0, copy.length));
          return { width: sw, height: sh, data: copy };
        };
        FakeCtx2D.prototype.putImageData = function (img, dx, dy) {
          const b = backingWeak.get(this._canvas);
          b.set(img.data.subarray(0, b.length));
        };
        function FakeHTMLCanvasElement(w, h) {
          this.width = w;
          this.height = h;
          this._ctx2d = new FakeCtx2D(this);
          backingWeak.set(this, makePixels(w, h));
        }
        FakeHTMLCanvasElement.prototype.getContext = function (type) {
          return type === '2d' ? this._ctx2d : null;
        };
        FakeHTMLCanvasElement.prototype.toDataURL = function () {
          const b = backingWeak.get(this);
          return 'data:image/png;raw=' + Buffer.from(b).toString('hex');
        };
        FakeHTMLCanvasElement.prototype.toBlob = function (cb) {
          const b = backingWeak.get(this);
          cb({ size: b.length, hex: Buffer.from(b).toString('hex') });
        };

        function FakeOffscreenCanvas(w, h) {
          this.width = w;
          this.height = h;
          this._ctx2d = new FakeCtx2D(this);
          backingWeak.set(this, makePixels(w, h));
        }
        FakeOffscreenCanvas.prototype.getContext = function (type) {
          return type === '2d' ? this._ctx2d : null;
        };
        FakeOffscreenCanvas.prototype.convertToBlob = function () {
          const b = backingWeak.get(this);
          return Promise.resolve({ size: b.length, hex: Buffer.from(b).toString('hex') });
        };

        const sandbox = {
          location: { origin },
          CanvasRenderingContext2D: FakeCtx2D,
          HTMLCanvasElement: FakeHTMLCanvasElement,
          OffscreenCanvas: FakeOffscreenCanvas,
          document: {
            createElement(tag) {
              if (tag === 'canvas') return new FakeHTMLCanvasElement(32, 32);
              return {};
            }
          },
          Uint8ClampedArray, WeakMap, Map, Set, Promise, Object, Symbol, Math, Array, Buffer
        };
        sandbox.globalThis = sandbox;
        sandbox.window = sandbox;
        vm.createContext(sandbox);
        vm.runInContext(scriptSrc, sandbox);

        const c = new sandbox.HTMLCanvasElement(32, 32);
        const rawSnapshot = Buffer.from(backingWeak.get(c)).toString('hex');
        const url1 = c.toDataURL();
        const url2 = c.toDataURL();
        let blob1 = null;
        c.toBlob((b) => { blob1 = b.hex; });
        const img1 = c.getContext('2d').getImageData(0, 0, 32, 32);
        const img2 = c.getContext('2d').getImageData(0, 0, 32, 32);

        // Repeated calls in same session+origin are bit-identical
        assert.strictEqual(url1, url2);
        assert.strictEqual(Buffer.from(img1.data).toString('hex'), Buffer.from(img2.data).toString('hex'));
        // Live canvas buffer was NOT mutated!
        assert.strictEqual(Buffer.from(backingWeak.get(c)).toString('hex'), rawSnapshot);
        // Perturbation actually changed readback vs raw canvas
        assert.notStrictEqual(url1, 'data:image/png;raw=' + rawSnapshot);
        assert.notStrictEqual(blob1, rawSnapshot);
        // Fully transparent pixels (x >= 16) kept exact RGB=0, A=0 and alpha channel untouched everywhere
        for (let y = 0; y < 32; y++) {
          for (let x = 0; x < 32; x++) {
            const off = (y * 32 + x) * 4;
            if (x >= 16) {
              assert.strictEqual(img1.data[off], 0);
              assert.strictEqual(img1.data[off + 1], 0);
              assert.strictEqual(img1.data[off + 2], 0);
              assert.strictEqual(img1.data[off + 3], 0);
            } else {
              assert.strictEqual(img1.data[off + 3], 255);
            }
          }
        }

        // Tiny 1x1 hit-testing canvas remains completely untouched
        const tiny = new sandbox.HTMLCanvasElement(1, 1);
        const tinyRaw = Buffer.from(backingWeak.get(tiny)).toString('hex');
        assert.strictEqual(tiny.toDataURL(), 'data:image/png;raw=' + tinyRaw);

        // OffscreenCanvas.convertToBlob also perturbed consistently
        let offHex = null;
        const off = new sandbox.OffscreenCanvas(32, 32);
        off.convertToBlob().then((res) => { offHex = res.hex; });

        if (disableScript) {
          vm.runInContext(disableScript, sandbox);
          const unperturbed = c.toDataURL();
          assert.strictEqual(unperturbed, 'data:image/png;raw=' + rawSnapshot);
        }
        return { url1, blob1, imgHex: Buffer.from(img1.data).toString('hex'), rawSnapshot, offHexPromise: off.convertToBlob() };
      }

      (async () => {
        const resA = runCanvasProbe(${Json.encodeToString(originA)}, ${Json.encodeToString(scriptA)}, ${Json.encodeToString(disableCanvas)});
        const resA2 = runCanvasProbe(${Json.encodeToString(originA)}, ${Json.encodeToString(scriptA)}, null);
        const resAPriv = runCanvasProbe(${Json.encodeToString(originA)}, ${Json.encodeToString(scriptAPrivate)}, null);
        const resB = runCanvasProbe(${Json.encodeToString(originB)}, ${Json.encodeToString(scriptB)}, null);

        // Same origin + same seed -> identical across reloads
        assert.strictEqual(resA.url1, resA2.url1);
        assert.strictEqual(resA.imgHex, resA2.imgHex);
        // Same origin in Private tab vs Normal tab -> different hash
        assert.notStrictEqual(resA.url1, resAPriv.url1);
        assert.notStrictEqual(resA.imgHex, resAPriv.imgHex);
        // Unrelated origins A vs B -> different hash
        assert.notStrictEqual(resA.url1, resB.url1);
        assert.notStrictEqual(resA.imgHex, resB.imgHex);

        const offRes = await resA2.offHexPromise;
        assert.notStrictEqual(offRes.hex, resA2.rawSnapshot);
      })();
      """.trimIndent()
    )
  }

  @Test
  fun test04_nodeV8WebGlAndWebGl2ConsistencyAndExtensionSuppression() {
    val provider = FingerprintSeedProvider(SecureRandom())
    val origin = "https://webgl-test.example"
    val seed = provider.deriveSeedHex("tab-1", isPrivate = false, origin = origin)

    val standardCfg =
      EffectiveFingerprintConfig(
        strictMode = false,
        canvas = false,
        webGl = true,
        audio = false,
        fonts = false,
        navigatorDevice = false,
      )
    val strictCfg = standardCfg.copy(strictMode = true)
    val offCfg = standardCfg.copy(webGl = false)

    val stdScript = FingerprintProtectionScriptBuilder.buildDocumentStartScript(origin, seed, standardCfg)
    val switchStrict = FingerprintProtectionScriptBuilder.buildSetConfigScript(origin, seed, strictCfg)
    val switchOff = FingerprintProtectionScriptBuilder.buildSetConfigScript(origin, seed, offCfg)

    runNodeAssertionScript(
      """
      const assert = require('node:assert');
      const vm = require('node:vm');

      const dbgExt = { UNMASKED_VENDOR_WEBGL: 0x9245, UNMASKED_RENDERER_WEBGL: 0x9246 };
      function FakeWebGL() {}
      FakeWebGL.prototype.getSupportedExtensions = () => [
        'OES_texture_float', 'WEBGL_debug_renderer_info', 'WEBGL_debug_shaders', 'EXT_texture_filter_anisotropic'
      ];
      FakeWebGL.prototype.getExtension = (name) => {
        if (name === 'WEBGL_debug_renderer_info') return dbgExt;
        if (name === 'WEBGL_debug_shaders') return { getTranslatedShaderSource: () => '' };
        if (name === 'OES_texture_float') return {};
        return null;
      };
      FakeWebGL.prototype.getParameter = (p) => {
        if (p === 0x1F00) return 'Qualcomm';
        if (p === 0x1F01) return 'Adreno (TM) 740';
        if (p === 0x9245) return 'Qualcomm';
        if (p === 0x9246) return 'Adreno (TM) 740';
        if (p === 0x0D33) return 16384; // MAX_TEXTURE_SIZE
        if (p === 0x84E8) return 16384; // MAX_RENDERBUFFER_SIZE
        if (p === 0x846E) return new Float32Array([1, 8]); // ALIASED_LINE_WIDTH_RANGE
        return 32;
      };
      FakeWebGL.prototype.readPixels = (x, y, w, h, fmt, type, pixels) => {
        for (let i = 0; i < pixels.length; i += 4) {
          pixels[i] = 40; pixels[i + 1] = 80; pixels[i + 2] = 120; pixels[i + 3] = 255;
        }
      };

      function FakeWebGL2() {}
      FakeWebGL2.prototype = Object.create(FakeWebGL.prototype);
      FakeWebGL2.prototype.constructor = FakeWebGL2;

      const sandbox = {
        location: { origin: ${Json.encodeToString(origin)} },
        WebGLRenderingContext: FakeWebGL,
        WebGL2RenderingContext: FakeWebGL2,
        Float32Array, Uint8Array, Object, Symbol, Math, Array
      };
      sandbox.globalThis = sandbox;
      sandbox.window = sandbox;
      vm.createContext(sandbox);
      vm.runInContext(${Json.encodeToString(stdScript)}, sandbox);

      const gl = new sandbox.WebGLRenderingContext();
      const gl2 = new sandbox.WebGL2RenderingContext();

      // Standard mode: hides hardware SKU, preserves core extensions, caps conservatively
      assert.strictEqual(gl.getParameter(0x1F00), 'WebKit');
      assert.strictEqual(gl.getParameter(0x1F01), 'WebKit WebGL');
      const stdVendor = gl.getParameter(0x9245);
      const stdRenderer = gl.getParameter(0x9246);
      assert.ok(!stdVendor.includes('Qualcomm') && !stdRenderer.includes('Adreno'));
      assert.ok(!stdRenderer.includes('NVIDIA') && !stdRenderer.includes('Apple'));
      assert.strictEqual(gl.getParameter(0x0D33), 8192);
      assert.ok(gl.getSupportedExtensions().includes('OES_texture_float'));
      assert.ok(!gl.getSupportedExtensions().includes('WEBGL_debug_shaders'));
      assert.notStrictEqual(gl.getExtension('WEBGL_debug_renderer_info'), null);
      assert.strictEqual(gl2.getParameter(0x1F01), 'WebKit WebGL');

      // readPixels determinism
      const px1 = new Uint8Array(8 * 8 * 4);
      const px2 = new Uint8Array(8 * 8 * 4);
      gl.readPixels(0, 0, 8, 8, 0x1908, 0x1401, px1);
      gl.readPixels(0, 0, 8, 8, 0x1908, 0x1401, px2);
      assert.deepStrictEqual(px1, px2);
      let anyDiff = false;
      for (let i = 0; i < px1.length; i += 4) {
        if (px1[i] !== 40 || px1[i + 1] !== 80 || px1[i + 2] !== 120) anyDiff = true;
        assert.strictEqual(px1[i + 3], 255);
      }
      assert.ok(anyDiff);

      // Strict mode: suppresses WEBGL_debug_renderer_info extension & further caps limits
      vm.runInContext(${Json.encodeToString(switchStrict)}, sandbox);
      assert.ok(!gl.getSupportedExtensions().includes('WEBGL_debug_renderer_info'));
      assert.strictEqual(gl.getExtension('WEBGL_debug_renderer_info'), null);
      assert.strictEqual(gl.getParameter(0x9246), 'WebKit WebGL');
      assert.strictEqual(gl.getParameter(0x0D33), 4096);
      const lineRange = gl.getParameter(0x846E);
      assert.ok(lineRange[0] <= lineRange[1] && lineRange[1] === 1);

      // Off mode: restores native capabilities cleanly
      vm.runInContext(${Json.encodeToString(switchOff)}, sandbox);
      assert.strictEqual(gl.getParameter(0x9246), 'Adreno (TM) 740');
      assert.strictEqual(gl.getParameter(0x0D33), 16384);
      """.trimIndent()
    )
  }

  @Test
  fun test05_nodeV8AudioContextReadbackDeterminismAndSilencePreservation() {
    val provider = FingerprintSeedProvider(SecureRandom())
    val originA = "https://audio-a.example"
    val originB = "https://audio-b.example"
    val seedA = provider.deriveSeedHex("tab-1", isPrivate = false, origin = originA)
    val seedB = provider.deriveSeedHex("tab-1", isPrivate = false, origin = originB)

    val audioCfg =
      EffectiveFingerprintConfig(
        strictMode = false,
        canvas = false,
        webGl = false,
        audio = true,
        fonts = false,
        navigatorDevice = false,
      )
    val strictAudioCfg = audioCfg.copy(strictMode = true)

    val scriptA = FingerprintProtectionScriptBuilder.buildDocumentStartScript(originA, seedA, audioCfg)
    val scriptB = FingerprintProtectionScriptBuilder.buildDocumentStartScript(originB, seedB, audioCfg)
    val switchStrict = FingerprintProtectionScriptBuilder.buildSetConfigScript(originA, seedA, strictAudioCfg)

    runNodeAssertionScript(
      """
      const assert = require('node:assert');
      const vm = require('node:vm');

      function probeAudio(origin, scriptSrc, switchStrictSrc) {
        function FakeAudioBuffer(len) {
          this._ch = new Float32Array(len);
          for (let i = 0; i < len; i++) {
            this._ch[i] = i < 200 ? Math.sin(i * 0.1) * 0.5 : 0.0;
          }
        }
        FakeAudioBuffer.prototype.getChannelData = function (ch) { return this._ch; };
        FakeAudioBuffer.prototype.copyFromChannel = function (dest, ch, off = 0) {
          for (let i = 0; i < dest.length && off + i < this._ch.length; i++) dest[i] = this._ch[off + i];
        };

        function FakeAnalyser() {}
        FakeAnalyser.prototype.getFloatFrequencyData = (arr) => { arr.fill(-45.5); };
        FakeAnalyser.prototype.getByteFrequencyData = (arr) => { arr.fill(128); };

        function FakeBaseAudio() {}
        Object.defineProperty(FakeBaseAudio.prototype, 'baseLatency', {
          configurable: true,
          get() { return 0.0123456; }
        });
        Object.defineProperty(FakeBaseAudio.prototype, 'outputLatency', {
          configurable: true,
          get() { return 0.0246812; }
        });

        const sandbox = {
          location: { origin },
          AudioBuffer: FakeAudioBuffer,
          AnalyserNode: FakeAnalyser,
          BaseAudioContext: FakeBaseAudio,
          Float32Array, Uint8Array, WeakMap, Object, Symbol, Math
        };
        sandbox.globalThis = sandbox;
        sandbox.window = sandbox;
        vm.createContext(sandbox);
        vm.runInContext(scriptSrc, sandbox);

        const ab = new sandbox.AudioBuffer(512);
        const d1 = new Float32Array(ab.getChannelData(0));
        const d2 = new Float32Array(ab.getChannelData(0));
        const copied = new Float32Array(512);
        ab.copyFromChannel(copied, 0, 0);

        // Repeated calls MUST be identical (idempotent, no stacked noise)
        assert.deepStrictEqual(d1, d2);
        assert.deepStrictEqual(d1, copied);

        // Bounded micro-perturbation & silence preservation in Standard
        let maxDelta = 0;
        let nonZeroDiff = 0;
        for (let i = 0; i < 512; i++) {
          const orig = i < 200 ? Math.fround(Math.sin(i * 0.1) * 0.5) : 0.0;
          const diff = Math.abs(d1[i] - orig);
          if (diff > maxDelta) maxDelta = diff;
          if (i < 200 && diff > 0) nonZeroDiff++;
          if (i >= 200) assert.strictEqual(d1[i], 0);
        }
        assert.ok(nonZeroDiff > 0);
        assert.ok(maxDelta < 1e-4);

        const an = new sandbox.AnalyserNode();
        const f1 = new Float32Array(32);
        const f2 = new Float32Array(32);
        an.getFloatFrequencyData(f1);
        an.getFloatFrequencyData(f2);
        assert.deepStrictEqual(f1, f2);

        const ctx = new sandbox.BaseAudioContext();
        if (switchStrictSrc) {
          vm.runInContext(switchStrictSrc, sandbox);
          assert.strictEqual(ctx.baseLatency, 0.01);
          assert.strictEqual(ctx.outputLatency, 0.02);
        }
        return Array.from(d1);
      }

      const arrA = probeAudio(${Json.encodeToString(originA)}, ${Json.encodeToString(scriptA)}, ${Json.encodeToString(switchStrict)});
      const arrA2 = probeAudio(${Json.encodeToString(originA)}, ${Json.encodeToString(scriptA)}, null);
      const arrB = probeAudio(${Json.encodeToString(originB)}, ${Json.encodeToString(scriptB)}, null);
      assert.deepStrictEqual(arrA, arrA2);
      assert.notDeepStrictEqual(arrA, arrB);
      """.trimIndent()
    )
  }

  @Test
  fun test06_nodeV8FontMeasurementNavigatorScreenClientHintsAndMediaDevices() {
    val provider = FingerprintSeedProvider(SecureRandom())
    val origin = "https://env-probe.example"
    val seed = provider.deriveSeedHex("tab-1", isPrivate = false, origin = origin)

    val cfg =
      EffectiveFingerprintConfig(
        strictMode = false,
        canvas = false,
        webGl = false,
        audio = false,
        fonts = true,
        navigatorDevice = true,
      )
    val strictDesktopCfg = cfg.copy(strictMode = true)
    val stdScript =
      FingerprintProtectionScriptBuilder.buildDocumentStartScript(
        expectedOrigin = origin,
        seedHex = seed,
        config = cfg,
        isDesktopMode = false,
      )
    val strictScript =
      FingerprintProtectionScriptBuilder.buildSetConfigScript(
        expectedOrigin = origin,
        seedHex = seed,
        config = strictDesktopCfg,
        isDesktopMode = false,
      )

    runNodeAssertionScript(
      """
      const assert = require('node:assert');
      const vm = require('node:vm');

      class FakeTextMetrics {
        constructor(w) { this.width = w; this.actualBoundingBoxRight = w - 1; this.actualBoundingBoxAscent = 11; }
      }
      function FakeCtx2D() { this.font = '16px Roboto, sans-serif'; }
      FakeCtx2D.prototype.measureText = function (text) {
        return new FakeTextMetrics(text.length * 8.5);
      };
      function FakeFontFaceSet() {}
      FakeFontFaceSet.prototype.forEach = (cb) => {
        cb({ family: '"CustomWebFont"', status: 'loaded' });
      };
      FakeFontFaceSet.prototype.check = () => true;

      function FakeNavigator() {}
      Object.defineProperty(FakeNavigator.prototype, 'hardwareConcurrency', { configurable: true, get() { return 12; } });
      Object.defineProperty(FakeNavigator.prototype, 'deviceMemory', { configurable: true, get() { return 12; } });
      Object.defineProperty(FakeNavigator.prototype, 'platform', { configurable: true, get() { return 'Linux aarch64'; } });
      Object.defineProperty(FakeNavigator.prototype, 'plugins', { configurable: true, get() { return [{ name: 'MockPlugin' }]; } });
      Object.defineProperty(FakeNavigator.prototype, 'mimeTypes', { configurable: true, get() { return [{ type: 'app/mock' }]; } });
      const nav = new FakeNavigator();
      nav.maxTouchPoints = 5;
      nav.userAgentData = {
        brands: [{ brand: 'Chromium', version: '128' }],
        mobile: true,
        platform: 'Android',
        getHighEntropyValues: async (hints) => ({
          brands: [{ brand: 'Chromium', version: '128' }],
          mobile: true,
          model: 'Pixel 8 Pro',
          platform: 'Android',
          platformVersion: '14.0.0',
          uaFullVersion: '128.0.6613.127',
          architecture: 'arm',
          bitness: '64',
          fullVersionList: [{ brand: 'Chromium', version: '128.0.6613.127' }]
        })
      };
      let mockDevices = [
        { kind: 'audioinput', deviceId: 'hw-mic-1', groupId: 'g1', label: '' },
        { kind: 'audioinput', deviceId: 'hw-mic-2', groupId: 'g2', label: '' },
        { kind: 'videoinput', deviceId: 'hw-cam-1', groupId: 'g3', label: '' },
        { kind: 'audiooutput', deviceId: 'hw-spk-1', groupId: 'g4', label: '' }
      ];
      nav.mediaDevices = { enumerateDevices: async () => mockDevices };

      function FakeScreen() {}
      Object.defineProperty(FakeScreen.prototype, 'width', { configurable: true, get() { return 412; } });
      Object.defineProperty(FakeScreen.prototype, 'height', { configurable: true, get() { return 915; } });
      Object.defineProperty(FakeScreen.prototype, 'availWidth', { configurable: true, get() { return 392; } });
      Object.defineProperty(FakeScreen.prototype, 'availHeight', { configurable: true, get() { return 841; } });
      Object.defineProperty(FakeScreen.prototype, 'availLeft', { configurable: true, get() { return 20; } });
      Object.defineProperty(FakeScreen.prototype, 'availTop', { configurable: true, get() { return 28; } });
      Object.defineProperty(FakeScreen.prototype, 'colorDepth', { configurable: true, get() { return 30; } });
      Object.defineProperty(FakeScreen.prototype, 'pixelDepth', { configurable: true, get() { return 30; } });
      const scr = new FakeScreen();

      const sandbox = {
        location: { origin: ${Json.encodeToString(origin)} },
        CanvasRenderingContext2D: FakeCtx2D,
        FontFaceSet: FakeFontFaceSet,
        Navigator: FakeNavigator,
        navigator: nav,
        Screen: FakeScreen,
        screen: scr,
        innerWidth: 412,
        innerHeight: 820,
        devicePixelRatio: 2.625,
        Promise, Object, Symbol, Math, Array
      };
      sandbox.globalThis = sandbox;
      sandbox.window = sandbox;
      vm.createContext(sandbox);
      vm.runInContext(${Json.encodeToString(stdScript)}, sandbox);

      (async () => {
        const ctx = new sandbox.CanvasRenderingContext2D();
        const m1 = ctx.measureText('ObsidianTest');
        const m2 = ctx.measureText('ObsidianTest');
        assert.ok(m1 instanceof FakeTextMetrics);
        assert.strictEqual(m1.width, m2.width);
        const relDiff = Math.abs(m1.width - 102) / 102;
        assert.ok(relDiff < 0.002, 'measureText layout delta exceeded 0.2%: ' + relDiff);
        assert.strictEqual(m1.actualBoundingBoxAscent, 11);

        // Navigator hardware buckets + coherent mobile identity
        assert.strictEqual(nav.hardwareConcurrency, 8);
        assert.strictEqual(nav.deviceMemory, 4);
        assert.strictEqual(nav.platform, 'Linux armv81');
        assert.strictEqual(nav.maxTouchPoints, 5);

        // Client Hints low-entropy + high-entropy redaction
        assert.strictEqual(nav.userAgentData.mobile, true);
        assert.strictEqual(nav.userAgentData.platform, 'Android');
        const ch = await nav.userAgentData.getHighEntropyValues(['model', 'platformVersion', 'uaFullVersion']);
        assert.strictEqual(ch.model, '');
        assert.strictEqual(ch.platform, 'Android');
        assert.strictEqual(ch.mobile, true);
        assert.strictEqual(ch.platformVersion, '14.0.0');
        assert.strictEqual(ch.uaFullVersion, '128.0.0.0');

        // Screen normalization without altering CSS viewport dimensions
        assert.strictEqual(scr.availWidth, 412);
        assert.strictEqual(scr.availHeight, 915);
        assert.strictEqual(scr.availLeft, 0);
        assert.strictEqual(scr.availTop, 0);
        assert.strictEqual(scr.colorDepth, 24);
        assert.strictEqual(scr.pixelDepth, 24);
        assert.strictEqual(sandbox.innerWidth, 412);
        assert.strictEqual(sandbox.innerHeight, 820);
        assert.ok(scr.width >= sandbox.innerWidth);

        // MediaDevices: ungranted collapses duplicate devices & strips hardware IDs
        const ungranted = await nav.mediaDevices.enumerateDevices();
        assert.strictEqual(ungranted.length, 3);
        assert.ok(ungranted.every((d) => d.deviceId === '' && d.groupId === ''));

        // Switch to Strict: Font check restricts OS probe fonts, keeps web fonts, tightens buckets
        vm.runInContext(${Json.encodeToString(strictScript)}, sandbox);
        const fonts = new sandbox.FontFaceSet();
        assert.strictEqual(fonts.check('16px "CustomWebFont"'), true);
        assert.strictEqual(fonts.check('16px Roboto'), true);
        assert.strictEqual(fonts.check('14px/1.4 "Wingdings"'), false);
        assert.strictEqual(nav.hardwareConcurrency, 4);
        assert.strictEqual(nav.plugins.length, 0);
        assert.strictEqual(nav.mimeTypes.length, 0);
        const strictCh = await nav.userAgentData.getHighEntropyValues(['model', 'platformVersion', 'uaFullVersion']);
        assert.strictEqual(strictCh.platformVersion, '');
        assert.strictEqual(strictCh.uaFullVersion, '');
      })();
      """.trimIndent()
    )
  }

  @Test
  fun test07_nodeV8OriginLockIdempotenceAndPerformanceOverhead() {
    val provider = FingerprintSeedProvider(SecureRandom())
    val origin = "https://locked.example"
    val seed = provider.deriveSeedHex("tab-1", isPrivate = false, origin = origin)
    val cfg =
      EffectiveFingerprintConfig(
        strictMode = true,
        canvas = true,
        webGl = true,
        audio = true,
        fonts = true,
        navigatorDevice = true,
      )
    val script = FingerprintProtectionScriptBuilder.buildDocumentStartScript(origin, seed, cfg)
    val setConfig = FingerprintProtectionScriptBuilder.buildSetConfigScript(origin, seed, cfg.copy(canvas = false))

    runNodeAssertionScript(
      """
      const assert = require('node:assert');
      const vm = require('node:vm');

      // 1. Cross-origin mismatch MUST fail closed and not install guards
      function FakeNavWrong() {}
      Object.defineProperty(FakeNavWrong.prototype, 'hardwareConcurrency', { configurable: true, get() { return 12; } });
      const wrongBox = {
        location: { origin: 'https://other.example' },
        Navigator: FakeNavWrong,
        navigator: new FakeNavWrong(),
        Object, Symbol
      };
      wrongBox.globalThis = wrongBox;
      wrongBox.window = wrongBox;
      vm.createContext(wrongBox);
      vm.runInContext(${Json.encodeToString(script)}, wrongBox);
      assert.strictEqual(wrongBox.navigator.hardwareConcurrency, 12);
      assert.strictEqual(wrongBox[Symbol.for('__obsidian_fp_guard_v1')], undefined);

      // 2. Same-origin double injection + live reconfiguration is idempotent and low-overhead
      function FakeCtx2D() {}
      FakeCtx2D.prototype.getImageData = (sx, sy, sw, sh) => {
        const d = new Uint8ClampedArray(sw * sh * 4);
        d.fill(200);
        return { width: sw, height: sh, data: d };
      };
      FakeCtx2D.prototype.measureText = (t) => ({ width: t.length * 7.2 });
      function FakeNav() {}
      Object.defineProperty(FakeNav.prototype, 'hardwareConcurrency', { configurable: true, get() { return 12; } });

      const rightBox = {
        location: { origin: ${Json.encodeToString(origin)} },
        CanvasRenderingContext2D: FakeCtx2D,
        Navigator: FakeNav,
        navigator: new FakeNav(),
        Uint8ClampedArray, Object, Symbol, Math
      };
      rightBox.globalThis = rightBox;
      rightBox.window = rightBox;
      vm.createContext(rightBox);
      vm.runInContext(${Json.encodeToString(script)}, rightBox);
      const getImageBefore = rightBox.CanvasRenderingContext2D.prototype.getImageData;
      // Inject document-start script a second time
      vm.runInContext(${Json.encodeToString(script)}, rightBox);
      assert.strictEqual(rightBox.CanvasRenderingContext2D.prototype.getImageData, getImageBefore);
      assert.strictEqual(rightBox.navigator.hardwareConcurrency, 4);

      // Performance sanity: 1,000 protected readbacks + measureText calls complete comfortably
      const ctx = new rightBox.CanvasRenderingContext2D();
      const t0 = Date.now();
      for (let i = 0; i < 1000; i++) {
        ctx.getImageData(0, 0, 64, 64);
        ctx.measureText('PerfProbe');
      }
      const elapsedMs = Date.now() - t0;
      assert.ok(elapsedMs < 2000, 'Expected fast execution (<2000ms), got ' + elapsedMs + 'ms');

      // Live toggle canvas OFF
      vm.runInContext(${Json.encodeToString(setConfig)}, rightBox);
      assert.strictEqual(rightBox[Symbol.for('__obsidian_fp_guard_v1')].cfg.canvas, false);
      """.trimIndent()
    )
  }

  @Test
  fun test08_roomMigrationV4ToV5AndPerSitePolicyIndependence() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_v4_v5_${System.nanoTime()}.db"
    val helperFactory = FrameworkSQLiteOpenHelperFactory()
    val callback =
      object : SupportSQLiteOpenHelper.Callback(4) {
        override fun onCreate(db: SupportSQLiteDatabase) {
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `shortcuts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, `brandKey` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `isDefault` INTEGER NOT NULL)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `bookmarks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `url` TEXT NOT NULL, `visitedAt` INTEGER NOT NULL)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `downloads` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `systemDownloadId` INTEGER NOT NULL, `fileName` TEXT NOT NULL, `url` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `totalBytes` INTEGER NOT NULL, `status` TEXT NOT NULL, `localUri` TEXT, `createdAt` INTEGER NOT NULL)"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `saved_tabs` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `url` TEXT, `isActive` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `filter_lists` (`id` TEXT NOT NULL, `displayName` TEXT NOT NULL, `sourceUrl` TEXT NOT NULL, `license` TEXT NOT NULL, `attribution` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `downloadStatus` TEXT NOT NULL, `lastUpdatedAt` INTEGER, `lastAttemptAt` INTEGER, `contentHash` TEXT, `sizeBytes` INTEGER NOT NULL, `ruleCount` INTEGER NOT NULL, `etag` TEXT, `lastModifiedHeader` TEXT, `fileName` TEXT, `lastError` TEXT, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`id`))"
          )
          db.execSQL(
            "CREATE TABLE IF NOT EXISTS `site_protection_policies` (`hostname` TEXT NOT NULL, `protectionEnabled` INTEGER NOT NULL, `thirdPartyCookiesAllowed` INTEGER NOT NULL DEFAULT 0, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`hostname`))"
          )
          db.execSQL(
            "INSERT INTO `site_protection_policies` (`hostname`, `protectionEnabled`, `thirdPartyCookiesAllowed`, `updatedAt`) VALUES ('video.example', 1, 1, 1000)"
          )
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      }

    helperFactory.create(
      SupportSQLiteOpenHelper.Configuration.builder(context).name(dbName).callback(callback).build()
    ).writableDatabase.close()

    val migratedDb =
      Room.databaseBuilder(context, BrowserDatabase::class.java, dbName)
        .addMigrations(
          BrowserDatabase.MIGRATION_1_2,
          BrowserDatabase.MIGRATION_2_3,
          BrowserDatabase.MIGRATION_3_4,
          BrowserDatabase.MIGRATION_4_5,
        )
        .allowMainThreadQueries()
        .build()

    val prefs = BrowserPreferences(context)
    try {
      val dao = migratedDb.browserDao()
      val existing = dao.getSiteProtectionPolicy("video.example")
      assertNotNull(existing)
      assertTrue(existing!!.protectionEnabled)
      assertTrue(existing.thirdPartyCookiesAllowed)
      assertEquals(SiteProtectionPolicyEntity.FINGERPRINT_MODE_DEFAULT, existing.fingerprintMode)

      val repo = BrowserRepository(dao, prefs)
      // Setting fingerprintMode on existing row preserves thirdPartyCookiesAllowed!
      repo.setSiteFingerprintOverride("https://video.example/watch", SiteFingerprintOverride.DISABLED)
      val afterDisable = dao.getSiteProtectionPolicy("video.example")!!
      assertTrue(afterDisable.thirdPartyCookiesAllowed)
      assertEquals(SiteProtectionPolicyEntity.FINGERPRINT_MODE_DISABLED, afterDisable.fingerprintMode)

      // Clearing AdBlock exceptions does NOT wipe 3P cookie or fingerprint overrides!
      repo.clearSiteProtectionExceptions()
      assertNotNull(dao.getSiteProtectionPolicy("video.example"))

      // Only once 3P cookies AND fingerprintMode are back at defaults is the row deleted.
      repo.setSiteThirdPartyCookies("video.example", false)
      assertNotNull(dao.getSiteProtectionPolicy("video.example"))
      repo.setSiteFingerprintOverride("video.example", SiteFingerprintOverride.DEFAULT)
      assertNull(dao.getSiteProtectionPolicy("video.example"))
    } finally {
      prefs.clearForTest()
      migratedDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun test09_webViewControllerSeparateHandlerLifecyclePrivateCleanupAndBurn() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val docStartBridge = RecordingDocStartBridge(isDocumentStartSupported = true)
    val privacyBridge = NoOpPrivacyBridge()
    val controller =
      WebViewController(
        privacyBridge = privacyBridge,
        documentStartBridge = docStartBridge,
      )
    controller.setWebRtcPolicy(WebRtcPolicy.ALLOW)

    val normalTab = "norm-fp-1"
    val privateTab = "priv-fp-1"
    controller.getOrCreateWebView(
      context = context,
      tabId = normalTab,
      settings = BrowserSettings(webRtcPolicy = WebRtcPolicy.ALLOW),
      desktopMode = false,
      callbacks = noOpCallbacks,
      isPrivate = false,
    )
    controller.getOrCreateWebView(
      context = context,
      tabId = privateTab,
      settings = BrowserSettings(webRtcPolicy = WebRtcPolicy.ALLOW),
      desktopMode = false,
      callbacks = noOpCallbacks,
      isPrivate = true,
    )

    controller.loadUrl(normalTab, "https://site-a.example/page")
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    controller.loadUrl(privateTab, "https://site-a.example/page")
    Shadows.shadowOf(Looper.getMainLooper()).idle()

    // Anti-fingerprinting handler runs independently even when WebRtcPolicy == ALLOW!
    assertFalse(controller.hasActivePrivacyScriptHandlerForTest(normalTab))
    assertTrue(controller.hasActiveFingerprintScriptHandlerForTest(normalTab))
    assertTrue(controller.hasActiveFingerprintScriptHandlerForTest(privateTab))
    assertTrue(controller.hasPrivateFingerprintSaltForTest(privateTab))

    // Origin change swaps handler and removes previous ScriptHandler
    val prevTag = controller.getFingerprintScriptHandlerTagForTest(normalTab)
    controller.loadUrl(normalTab, "https://site-b.example/")
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertNotEquals(prevTag, controller.getFingerprintScriptHandlerTagForTest(normalTab))
    assertTrue(docStartBridge.registeredHandlers.any { it.removeCount.get() >= 1 })

    // Per-site DISABLED override removes handler and pushes disable config
    controller.setSiteFingerprintOverrides(mapOf("site-b.example" to SiteFingerprintOverride.DISABLED))
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertFalse(controller.hasActiveFingerprintScriptHandlerForTest(normalTab))
    assertTrue(docStartBridge.evaluatedScripts.any { it.contains("canvas:false") && it.contains("navigatorDevice:false") })

    // Restoring DEFAULT re-registers ScriptHandler cleanly
    controller.setSiteFingerprintOverrides(emptyMap())
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertTrue(controller.hasActiveFingerprintScriptHandlerForTest(normalTab))

    // Custom with all 5 toggles off disarms handler cleanly
    controller.setFingerprintSettings(
      FingerprintProtectionSettings(
        level = FingerprintProtectionLevel.CUSTOM,
        canvasEnabled = false,
        webGlEnabled = false,
        audioEnabled = false,
        fontsEnabled = false,
        navigatorDeviceEnabled = false,
      )
    )
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertFalse(controller.hasActiveFingerprintScriptHandlerForTest(normalTab))

    // Closing private tab destroys its private salt; Burn rotates normal salt
    val preBurnSeed = controller.getFingerprintSeedForTest(normalTab, "https://site-b.example")
    controller.destroyTab(privateTab)
    assertFalse(controller.hasPrivateFingerprintSaltForTest(privateTab))
    controller.burnAllWebData(context)
    val postBurnSeed = controller.getFingerprintSeedForTest(normalTab, "https://site-b.example")
    assertNotEquals(preBurnSeed, postBurnSeed)
  }

  @Test
  fun test10_settingsAndSiteDialogComposeUiPersistenceEndToEnd() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor(Runnable::run)
        .setTransactionExecutor(Runnable::run)
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()

    try {
      val dao = db.browserDao()
      val repository = BrowserRepository(dao, prefs)
      val docStartBridge = RecordingDocStartBridge(isDocumentStartSupported = true)
      val controller =
        WebViewController(
          privacyBridge = NoOpPrivacyBridge(),
          documentStartBridge = docStartBridge,
        )
      val viewModel =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repository,
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
          ),
        )[BrowserViewModel::class.java]

      Shadows.shadowOf(Looper.getMainLooper()).idle()

      val showSettings = mutableStateOf(true)
      composeRule.setContent {
        ObsidianBrowserTheme {
          if (showSettings.value) {
            SettingsScreen(
              viewModel = viewModel,
              onNavigateBack = {},
              onNavigateToAdBlockSettings = {},
            )
          } else {
            BrowserScreen(
              viewModel = viewModel,
              onNavigateToTabs = {},
              onNavigateToBookmarks = {},
              onNavigateToHistory = {},
              onNavigateToDownloads = {},
              onNavigateToSettings = {},
              onNavigateToAdBlockSettings = {},
            )
          }
        }
      }

      // 1. Open Privacy & Security category -> scroll to Anti-fingerprinting section & switch Standard -> Strict -> Custom
      composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_category_privacy_security"))
      composeRule.onNodeWithTag("settings_category_privacy_security").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasTestTag("antifp_level_custom"))
      composeRule.onNodeWithTag("antifp_level_standard").assertIsDisplayed()
      composeRule.onNodeWithTag("antifp_level_strict").performClick()
      waitForUiCondition {
        viewModel.uiState.value.settings.fingerprintProtectionLevel == FingerprintProtectionLevel.STRICT
      }

      composeRule.onNodeWithTag("antifp_level_custom").performClick()
      waitForUiCondition {
        viewModel.uiState.value.settings.fingerprintProtectionLevel == FingerprintProtectionLevel.CUSTOM
      }

      // Scroll to Custom toggles and turn Canvas OFF
      composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasTestTag("antifp_switch_navigator"))
      composeRule.onNodeWithTag("antifp_switch_canvas").assertIsOn()
      composeRule.onNodeWithTag("antifp_switch_canvas").performClick()
      waitForUiCondition {
        !viewModel.uiState.value.settings.fingerprintCanvasEnabled
      }
      composeRule.onNodeWithTag("antifp_switch_canvas").assertIsOff()

      val persisted = runBlocking { prefs.settingsFlow.first() }
      assertEquals(FingerprintProtectionLevel.CUSTOM, persisted.fingerprintProtectionLevel)
      assertFalse(persisted.fingerprintCanvasEnabled)
      assertTrue(persisted.fingerprintWebGlEnabled)

      // 2. Navigate tab and verify SiteProtectionDialog per-site Fingerprinting control
      showSettings.value = false
      viewModel.loadUrlInActiveTab("https://canvas-site.example/app")
      waitForUiCondition { viewModel.uiState.value.currentSiteHost == "canvas-site.example" }
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("overflow_menu_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("menu_site_protection").performScrollTo().assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("site_fp_status_text").performScrollTo().assertTextContains("4 of 5", substring = true)

      composeRule.onNodeWithTag("site_fp_mode_off").performScrollTo().assertIsDisplayed().performClick()
      waitForUiCondition {
        runBlocking {
          dao.getSiteProtectionPolicy("canvas-site.example")?.fingerprintMode ==
            SiteProtectionPolicyEntity.FINGERPRINT_MODE_DISABLED
        }
      }
      composeRule.onNodeWithTag("site_fp_status_text")
        .performScrollTo()
        .assertTextContains("turned off", substring = true, ignoreCase = true)

      composeRule.onNodeWithTag("site_fp_mode_strict").performScrollTo().assertIsDisplayed().performClick()
      waitForUiCondition {
        runBlocking {
          dao.getSiteProtectionPolicy("canvas-site.example")?.fingerprintMode ==
            SiteProtectionPolicyEntity.FINGERPRINT_MODE_STRICT
        }
      }
      composeRule.onNodeWithTag("site_fp_status_text")
        .performScrollTo()
        .assertTextContains("Strict", substring = true, ignoreCase = true)
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      db.close()
      runBlocking { prefs.clearForTest() }
    }
  }
}
