package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.engine.BrowserEngineKind
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.ObsidianWorkerHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ObsidianModuleBoundaryTest {

  @Test
  fun appApplication_implementsObsidianWorkerHostAndSharesSingleCoreInstances() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    assertTrue(app is ObsidianWorkerHost)
    val host: ObsidianWorkerHost = app

    assertSame(app.adBlockRuntime, host.adBlockRuntime)
    assertSame(app.filterListManager, host.filterListManager)
    assertTrue(host.isFilterListManagerInitialized)
  }

  @Test
  fun appModule_keepsWebViewEngineActiveAndPreservesApplicationIdAndSingleDb() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()

    assertEquals("com.aistudio.obsidianbrowser.kxmpzq", app.packageName)
    assertTrue(app.engineController is WebViewEngineAdapter)
    assertEquals(BrowserEngineKind.WEBVIEW, app.engineController.capabilities.engineKind)

    val singletonDb = BrowserDatabase.getInstance(app)
    assertEquals("obsidian_browser.db", singletonDb.openHelper.databaseName)
    assertEquals(5, singletonDb.openHelper.writableDatabase.version)
    assertSame(singletonDb, BrowserDatabase.getInstance(app))
  }
}
