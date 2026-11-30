package com.example

import android.content.Context
import android.view.View
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.engine.BrowserEngineCapabilities
import com.example.engine.BrowserEngineController
import com.example.engine.BrowserEngineKind
import com.example.engine.ChromiumEngineLoader
import com.example.engine.ChromiumEngineProviderFactory
import com.example.engine.ChromiumRuntimeAvailability
import com.example.engine.LoadUrlOutcome
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.security.DnsPrivacyStatus
import com.example.engine.security.FingerprintProtectionSettings
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.SiteFingerprintOverride
import com.example.engine.security.SslErrorInfo
import com.example.engine.security.WebRtcPolicy
import com.example.ui.BrowserViewModel
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChromiumEngineIntegrationContractTest {

  private class FakeChromiumEngineController(
    private val context: Context,
  ) : BrowserEngineController {
    val loadedUrls = mutableListOf<String>()
    var backCalled = false
    var forwardCalled = false
    var burnCalled = false
    var destroyedAll = false

    override val capabilities: BrowserEngineCapabilities =
      BrowserEngineCapabilities(
        engineKind = BrowserEngineKind.CHROMIUM,
        engineName = "Chromium Desktop Android Extensions (Contract Test)",
        engineVersion = ChromiumEngineLoader.PINNED_CHROMIUM_VERSION,
        supportsWebExtensions = true,
        supportsChromeWebStore = true,
        supportsMultiProfilePrivateTabs = true,
        chromiumAvailability =
          ChromiumRuntimeAvailability.Available(
            chromiumVersion = ChromiumEngineLoader.PINNED_CHROMIUM_VERSION,
            supportsDesktopAndroidExtensions = true,
          ),
      )

    override val isMultiProfileIsolationSupported: Boolean = true
    override val isSafeBrowsingFeatureSupported: Boolean = true

    override fun cleanupOrphanedPrivateProfiles(): Int = 0
    override fun ensureSafeBrowsingInitialized(context: Context) {}
    override fun onNetworkEnvironmentChanged(status: DnsPrivacyStatus) {}
    override fun isThirdPartyCookiesAllowed(host: String?): Boolean = false
    override fun setThirdPartyCookiePolicies(policies: Map<String, Boolean>) {}
    override fun onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs: Boolean) {}
    override fun setWebRtcPolicy(policy: WebRtcPolicy) {}
    override fun setFingerprintSettings(settings: FingerprintProtectionSettings) {}
    override fun setSiteFingerprintOverrides(overrides: Map<String, SiteFingerprintOverride>) {}
    override fun registerPrivateTab(tabId: String): String = "chromium_incognito_$tabId"
    override fun markPopupTargetApproved(tabId: String, url: String) {}
    override fun syncTabHttpsMode(tabId: String, mode: HttpsUpgradeMode) {}

    override fun evaluateAndLoadUrl(tabId: String, url: String): LoadUrlOutcome {
      loadedUrls += url
      return LoadUrlOutcome.Allowed(url)
    }

    override fun loadUrl(tabId: String, url: String): String {
      loadedUrls += url
      return url
    }

    override fun getOrCreateTabView(
      context: Context,
      tabId: String,
      settings: BrowserSettings,
      desktopMode: Boolean,
      callbacks: WebViewCallbacks,
      isPrivate: Boolean,
    ): View = View(this.context)

    override fun applySettings(
      tabId: String,
      tabView: View,
      settings: BrowserSettings,
      desktopMode: Boolean,
    ) {}

    override fun hasTabView(tabId: String): Boolean = true

    override fun goBack(tabId: String): Boolean {
      backCalled = true
      return true
    }

    override fun goForward(tabId: String): Boolean {
      forwardCalled = true
      return true
    }

    override fun reload(tabId: String) {}
    override fun stopLoading(tabId: String) {}
    override fun clearTabContext(tabId: String) {}
    override fun destroyTab(tabId: String) {}

    override fun destroyAll() {
      destroyedAll = true
    }

    override fun burnAllWebData(context: Context) {
      burnCalled = true
    }

    override fun findInPage(tabId: String, query: String) {}
    override fun findNext(tabId: String, forward: Boolean) {}
    override fun clearFindMatches(tabId: String) {}
    override fun allowSslExceptionForTabSession(tabId: String, info: SslErrorInfo) {}
    override fun allowHttpForTabSession(tabId: String, httpUrl: String) {}
    override fun resolveSafeBrowsingWarning(tabId: String, requestId: Long, proceed: Boolean) {}
    override fun getCommittedUrl(tabId: String): String? = loadedUrls.lastOrNull()
  }

  class TestChromiumFactory : ChromiumEngineProviderFactory {
    override fun createEngine(context: Context): BrowserEngineController =
      FakeChromiumEngineController(context)
  }

  private fun locateChromiumDir(): File {
    var cursor: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    while (cursor != null) {
      val candidate = File(cursor, "chromium")
      if (File(candidate, "chromium.pin").isFile) {
        return candidate
      }
      cursor = cursor.parentFile
    }
    throw AssertionError("Unable to locate /chromium directory from ${System.getProperty("user.dir")}")
  }

  @Test
  fun loader_withoutChromiumRuntime_returnsWebViewFallbackWithHonestStatus() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val webViewController = WebViewController(AdBlockRuntime())
    val selection = ChromiumEngineLoader.resolveEngine(context, webViewController)

    assertTrue(selection.controller is WebViewEngineAdapter)
    assertEquals(BrowserEngineKind.WEBVIEW, selection.controller.capabilities.engineKind)
    assertFalse(selection.controller.capabilities.supportsWebExtensions)
    assertFalse(selection.controller.capabilities.supportsChromeWebStore)
    val availability = selection.chromiumAvailability as ChromiumRuntimeAvailability.ArtifactNotBundled
    assertTrue(availability.reason.contains("unbuilt", ignoreCase = true))
    assertTrue(availability.reason.contains("unavailable", ignoreCase = true))
  }

  @Test
  fun loader_withNonProviderFactoryClass_fallsBackSafelyToWebView() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val webViewController = WebViewController(AdBlockRuntime())
    val selection =
      ChromiumEngineLoader.resolveEngine(
        context = context,
        webViewFallback = webViewController,
        factoryClassName = java.lang.String::class.java.name,
      )

    assertTrue(selection.controller is WebViewEngineAdapter)
    assertEquals(BrowserEngineKind.WEBVIEW, selection.controller.capabilities.engineKind)
    assertTrue(selection.chromiumAvailability is ChromiumRuntimeAvailability.InitializationFailed)
  }

  @Test
  fun loader_withChromiumFactorySpi_activatesChromiumControllerCleanly() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val webViewController = WebViewController(AdBlockRuntime())
    val selection =
      ChromiumEngineLoader.resolveEngine(
        context = context,
        webViewFallback = webViewController,
        factoryClassName = TestChromiumFactory::class.java.name,
      )

    assertEquals(BrowserEngineKind.CHROMIUM, selection.controller.capabilities.engineKind)
    assertTrue(selection.controller.capabilities.supportsWebExtensions)
    assertTrue(selection.controller.capabilities.supportsChromeWebStore)
    assertTrue(selection.chromiumAvailability is ChromiumRuntimeAvailability.Available)
  }

  @Test
  fun application_and_viewModel_delegateCleanlyAcrossEngineAbstraction() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    assertEquals(BrowserEngineKind.WEBVIEW, app.engineController.capabilities.engineKind)

    val dbExecutor = Executors.newSingleThreadExecutor()
    val db =
      Room.inMemoryDatabaseBuilder(app, BrowserDatabase::class.java)
        .setQueryExecutor(dbExecutor)
        .setTransactionExecutor(dbExecutor)
        .allowMainThreadQueries()
        .build()
    val store = ViewModelStore()
    try {
      val repo = BrowserRepository(db.browserDao(), BrowserPreferences(app))
      val webViewController = WebViewController(AdBlockRuntime())
      val fakeEngine = FakeChromiumEngineController(app)
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = webViewController,
            ioDispatcher = Dispatchers.Unconfined,
            engineController = fakeEngine,
          ),
        )[BrowserViewModel::class.java]

      assertEquals(BrowserEngineKind.CHROMIUM, vm.uiState.value.engineCapabilities.engineKind)

      vm.loadUrlInActiveTab("https://chromewebstore.google.com/")
      Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      assertTrue(fakeEngine.loadedUrls.contains("https://chromewebstore.google.com/"))

      assertTrue(vm.goBack())
      assertTrue(fakeEngine.backCalled)

      vm.goForward()
      assertTrue(fakeEngine.forwardCalled)

      vm.burnAllData(app)
      assertTrue(fakeEngine.burnCalled)

      store.clear()
      assertTrue(fakeEngine.destroyedAll)
    } finally {
      store.clear()
      db.close()
      dbExecutor.shutdownNow()
    }
  }

  @Test
  fun chromiumPinAndArgsGn_complyWithBsdLicenseAndDesktopExtensionsPolicy() {
    val chromiumDir = locateChromiumDir()
    val pinText = File(chromiumDir, "chromium.pin").readText()
    val argsText = File(chromiumDir, "args.gn").readText()
    val seriesText = File(chromiumDir, "patches/series").readText()

    assertTrue(pinText.contains("CHROMIUM_VERSION=147.0.7727.137"))
    assertTrue(pinText.contains("CHROMIUM_LICENSE=BSD-3-Clause"))
    assertTrue(argsText.contains("target_os = \"android\""))
    assertTrue(argsText.contains("target_cpu = \"arm64\""))
    assertTrue(argsText.contains("default_min_sdk_version = 24"))
    assertTrue(argsText.contains("is_desktop_android = true"))
    assertTrue(argsText.contains("enable_desktop_android_extensions = true"))
    assertTrue(argsText.contains("ffmpeg_branding = \"Chromium\""))
    assertTrue(argsText.contains("proprietary_codecs = false"))

    val combinedActiveLines =
      listOf(pinText, argsText, seriesText)
        .flatMap { it.lineSequence().map(String::trim).filter { line -> line.isNotEmpty() && !line.startsWith("#") }.toList() }
        .joinToString("\n")
    val prohibitedMarkers =
      listOf(
        "proprietary_codecs = true",
        "ffmpeg_branding = \"Chrome\"",
        "android-titanium-browser",
        "Vanadium",
        "aerium-browser",
        "omni-browser",
      )
    prohibitedMarkers.forEach { marker ->
      assertFalse("Unexpected prohibited marker: $marker", combinedActiveLines.contains(marker))
    }
  }

  @Test
  fun patchSeriesAndDiffs_existWithValidUnifiedDiffFormatAndBsdLicense() {
    val chromiumDir = locateChromiumDir()
    val patchesDir = File(chromiumDir, "patches")
    val seriesLines =
      File(patchesDir, "series")
        .readLines()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") }

    assertEquals(
      listOf(
        "0001-phone-extension-toolbar-and-webui-viewport.patch",
        "0002-cws-desktop-ua-and-devtools-context-menu.patch",
        "0003-android-extension-runtime-stability.patch",
      ),
      seriesLines,
    )

    seriesLines.forEach { patchName ->
      assertFalse(patchName.endsWith(".spec"))
      val patchFile = File(patchesDir, patchName)
      assertTrue("Missing patch file: $patchName", patchFile.isFile)
      val content = patchFile.readText()
      assertTrue("$patchName must declare BSD-3-Clause license", content.contains("License: BSD-3-Clause"))
      assertTrue(
        "$patchName must target pinned M147 base",
        content.contains("Upstream-Base: chromium 147.0.7727.137"),
      )
      assertTrue("$patchName missing git diff header", content.contains("diff --git "))
      assertTrue("$patchName missing old-file header", content.contains("\n--- a/"))
      assertTrue("$patchName missing new-file header", content.contains("\n+++ b/"))
      assertTrue("$patchName missing unified diff hunk", content.contains("\n@@ "))
      assertFalse(content.contains("GPL-2.0"))
      assertFalse(content.contains("GPL-3.0"))
      assertFalse(content.contains("proprietary_codecs = true"))
    }

    val cwsPatch = File(patchesDir, "0002-cws-desktop-ua-and-devtools-context-menu.patch").readText()
    assertTrue(cwsPatch.contains("DomainIs(\"chromewebstore.google.com\")"))
    assertFalse(cwsPatch.contains("extension_id") && cwsPatch.contains("webstore_private_api.cc"))
  }

  @Test
  fun bridgeTemplate_specifiesChromePublicApkHostArchitectureInsteadOfDistAar() {
    val chromiumDir = locateChromiumDir()
    val buildGn = File(File(chromiumDir, "bridge"), "BUILD.gn.template").readText()
    val activeBuildGn =
      buildGn
        .lineSequence()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .joinToString("\n")
    val bridgeReadme = File(File(chromiumDir, "bridge"), "README.md").readText()

    assertFalse(activeBuildGn.contains("dist_android_aar"))
    assertFalse(activeBuildGn.contains("dist_aar("))
    assertTrue(buildGn.contains("//chrome/android:chrome_public_apk"))
    assertTrue(activeBuildGn.contains("//chrome/browser/ui/android/extensions:java"))
    assertTrue(activeBuildGn.contains("//chrome/browser/ui/android/toolbar:java"))
    assertTrue(activeBuildGn.contains("//components/thinwebview:factory_java"))
    assertTrue(activeBuildGn.contains("ObsidianChromiumEngineFactory"))
    assertTrue(bridgeReadme.contains("Architecture B"))
  }
}

