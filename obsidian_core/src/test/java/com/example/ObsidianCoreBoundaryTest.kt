package com.example

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.SearchEngine
import com.example.engine.BrowserEngineKind
import com.example.engine.ChromiumEngineLoader
import com.example.engine.ChromiumRuntimeAvailability
import com.example.engine.WebViewController
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListUpdateWorker
import com.example.engine.adblock.ObsidianWorkerHost
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ObsidianCoreBoundaryTest {

  private class FakeWorkerHostContext(
    base: Context,
    override val adBlockRuntime: AdBlockRuntime,
    override val filterListManager: FilterListManager,
  ) : ContextWrapper(base), ObsidianWorkerHost {
    override val isFilterListManagerInitialized: Boolean = true
    override fun getApplicationContext(): Context = this
  }

  @Test
  fun databaseSingleton_preservesObsidianBrowserDbIdentityAndVersion5() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val first = BrowserDatabase.getInstance(context)
    val second = BrowserDatabase.getInstance(context)

    assertSame(first, second)
    assertEquals("obsidian_browser.db", first.openHelper.databaseName)
    assertEquals(5, first.openHelper.writableDatabase.version)
  }

  @Test
  fun browserPreferences_persistsSettingsInObsidianCoreStandalone() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val prefs = BrowserPreferences(context)
    prefs.clearForTest()
    try {
      prefs.setSearchEngine(SearchEngine.DUCKDUCKGO)
      prefs.setAdBlockEnabled(false)

      val loaded = prefs.settingsFlow.first()
      assertEquals(SearchEngine.DUCKDUCKGO, loaded.searchEngine)
      assertEquals(false, loaded.adBlockEnabled)
      val dsFile = File(context.filesDir, "datastore/browser_preferences.preferences_pb")
      assertTrue("Expected browser_preferences DataStore file", dsFile.exists())
    } finally {
      prefs.clearForTest()
    }
  }

  @Test
  fun chromiumEngineLoader_resolvesWebViewFallbackWithoutAppModule() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = WebViewController(AdBlockRuntime())
    val selection = ChromiumEngineLoader.resolveEngine(context, controller)

    assertTrue(selection.controller is WebViewEngineAdapter)
    assertEquals(BrowserEngineKind.WEBVIEW, selection.controller.capabilities.engineKind)
    assertTrue(selection.chromiumAvailability is ChromiumRuntimeAvailability.ArtifactNotBundled)
  }

  @Test
  fun filterListUpdateWorker_resolvesObsidianWorkerHostWithoutAppDependency() = runTest {
    val base = ApplicationProvider.getApplicationContext<Context>()
    val db = BrowserDatabase.getInstance(base)
    val runtime = AdBlockRuntime()
    val manager = FilterListManager(dao = db.browserDao(), storage = FilterListStorage(base), adBlockRuntime = runtime)
    val hostContext = FakeWorkerHostContext(base, runtime, manager)

    val worker = TestListenableWorkerBuilder<FilterListUpdateWorker>(hostContext).build()
    val result = worker.doWork()
    assertEquals(ListenableWorker.Result.success(), result)
  }
}
