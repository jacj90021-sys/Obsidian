package com.example

import android.content.Context
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebView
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
import com.example.data.FilterListEntity
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.adblock.CosmeticInjectionController
import com.example.engine.adblock.CosmeticLookup
import com.example.engine.adblock.CosmeticResources
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.DocumentStartJsBridge
import com.example.engine.adblock.FilterListFetchResult
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListTransport
import com.example.engine.adblock.SyncOutcome
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Robolectric persistence, Room v2 -> v3 migration, FilterListManager concurrency, and
 * CosmeticInjectionController policy-enforcement lifecycle tests for P7.
 * Does NOT load `libobsidian_adblock.so` so native Host JVM tests never collide across classloaders.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdBlockSettingsPersistenceRobolectricTest {

  private class FakeTransport(
    private val handler: suspend (url: String) -> FilterListFetchResult,
  ) : FilterListTransport {
    var callCount: Int = 0

    override suspend fun fetch(
      sourceUrl: String,
      ifNoneMatch: String?,
      ifModifiedSince: String?,
      maxBytes: Long,
    ): FilterListFetchResult {
      callCount += 1
      return handler(sourceUrl)
    }
  }

  private class FakeScriptHandler(val script: String) : ScriptHandler {
    val removeCount = AtomicInteger(0)
    override fun remove() {
      removeCount.incrementAndGet()
    }
  }

  private class RecordingJsBridge : DocumentStartJsBridge {
    override val isDocumentStartSupported: Boolean = true
    val registeredHandlers = mutableListOf<FakeScriptHandler>()
    val evaluatedScripts = mutableListOf<String>()

    override fun addDocumentStartScript(
      webView: WebView,
      script: String,
      allowedOriginRules: Set<String>,
    ): ScriptHandler {
      return FakeScriptHandler(script).also { registeredHandlers.add(it) }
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

  private class FakeMainFrameRequest(private val rawUrl: String) : WebResourceRequest {
    override fun getUrl(): Uri = Uri.parse(rawUrl)
    override fun isForMainFrame(): Boolean = true
    override fun isRedirect(): Boolean = false
    override fun hasGesture(): Boolean = false
    override fun getMethod(): String = "GET"
    override fun getRequestHeaders(): Map<String, String> = emptyMap()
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
        callback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false
      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {}
    }

  @Test
  fun `database migration v2 to v3 preserves existing data and creates site_protection_policies`() =
    runTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val dbName = "migration_v2_v3_${System.nanoTime()}.db"
      val helperFactory = FrameworkSQLiteOpenHelperFactory()
      val callback =
        object : SupportSQLiteOpenHelper.Callback(2) {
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
              "INSERT INTO `bookmarks` (`title`, `url`, `createdAt`) VALUES ('ObsidianTest', 'https://example.org', 1234)"
            )
            db.execSQL(
              "INSERT INTO `filter_lists` (`id`, `displayName`, `sourceUrl`, `license`, `attribution`, `enabled`, `downloadStatus`, `lastUpdatedAt`, `lastAttemptAt`, `contentHash`, `sizeBytes`, `ruleCount`, `etag`, `lastModifiedHeader`, `fileName`, `lastError`, `sortOrder`) VALUES ('easylist', 'EasyList', 'https://easylist.to/easylist/easylist.txt', 'GPL-3.0-or-later', 'The EasyList authors', 1, 'READY', 5000, 5000, 'abc', 128, 4, null, null, 'easylist.txt', null, 0)"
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
      try {
        val dao = migratedDb.browserDao()
        assertEquals("ObsidianTest", dao.findBookmarkByUrl("https://example.org")?.title)
        assertEquals(4, dao.getFilterListById("easylist")?.ruleCount)

        val repo = BrowserRepository(dao, BrowserPreferences(context))
        val addedHost = repo.setSiteProtectionException("https://M.News.Example.com/story?id=1", false)
        assertEquals("m.news.example.com", addedHost)
        assertNull(repo.setSiteProtectionException("javascript:alert(1)", false))
        assertNull(repo.setSiteProtectionException("com", false))
        assertEquals(listOf("m.news.example.com"), dao.getSiteProtectionPolicies().map { it.hostname })
      } finally {
        migratedDb.close()
        context.deleteDatabase(dbName)
      }
    }

  @Test
  fun `global switch and site exceptions survive reopening repository and database`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "persist_reopen_${System.nanoTime()}.db"
    val prefs = BrowserPreferences(context)
    var db =
      Room.databaseBuilder(context, BrowserDatabase::class.java, dbName)
        .allowMainThreadQueries()
        .build()

    try {
      val repo1 = BrowserRepository(db.browserDao(), prefs)
      repo1.setAdBlockEnabled(false)
      repo1.setSiteProtectionException("https://docs.example.org/page", false)
      assertFalse(repo1.settings.first().adBlockEnabled)
      assertEquals(listOf("docs.example.org"), repo1.getSiteProtectionPolicies().map { it.hostname })

      db.close()

      // Reopen fresh DB & Preferences wrapper simulating app restart
      db =
        Room.databaseBuilder(context, BrowserDatabase::class.java, dbName)
          .allowMainThreadQueries()
          .build()
      val repo2 = BrowserRepository(db.browserDao(), BrowserPreferences(context))
      assertFalse(repo2.settings.first().adBlockEnabled)
      assertEquals(listOf("docs.example.org"), repo2.getSiteProtectionPolicies().map { it.hostname })

      // Restore defaults
      repo2.setAdBlockEnabled(true)
      repo2.clearSiteProtectionExceptions()
      assertTrue(repo2.settings.first().adBlockEnabled)
      assertTrue(repo2.getSiteProtectionPolicies().isEmpty())
    } finally {
      prefs.clearForTest()
      db.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun `user setListEnabled toggle mid-sync is preserved when sync writes back results`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val storageDir = Files.createTempDirectory("obsidian_p7_race").toFile()
    val fetchStarted = CompletableDeferred<Unit>()
    val allowFetchFinish = CompletableDeferred<Unit>()

    val transport = FakeTransport { url ->
      if (url.contains("easylist")) {
        fetchStarted.complete(Unit)
        allowFetchFinish.await()
      }
      FilterListFetchResult.Downloaded(
        "! Title: Test\n||ads.example.com^\n".toByteArray(StandardCharsets.UTF_8),
        "\"t1\"",
        null,
      )
    }

    try {
      val manager =
        FilterListManager(
          dao = db.browserDao(),
          storage = FilterListStorage(storageDir),
          adBlockRuntime = com.example.engine.adblock.AdBlockRuntime(),
          transport = transport,
          ioDispatcher = Dispatchers.Default,
          minRefreshIntervalMs = 0L,
        )

      val syncDeferred = async { manager.syncEnabledLists(force = true) }
      fetchStarted.await()

      // User disables EasyList while its download is in flight
      manager.setListEnabled(DefaultFilterLists.EASYLIST_ID, false)
      allowFetchFinish.complete(Unit)
      val outcome = syncDeferred.await() as SyncOutcome.Completed
      assertNotNull(outcome)

      val easyListRow = manager.getFilterLists().first { it.id == DefaultFilterLists.EASYLIST_ID }
      assertFalse("Mid-sync user disable must NOT be overwritten when fetch completes", easyListRow.enabled)
      assertEquals(FilterListEntity.STATUS_DISABLED, easyListRow.downloadStatus)
      assertFalse(manager.syncProgress.value.isRefreshing)
    } finally {
      allowFetchFinish.complete(Unit)
      db.close()
      storageDir.deleteRecursively()
    }
  }

  @Test
  fun `cosmetic controller clears active script handlers and injects cleanup script when policy disables`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val bridge = RecordingJsBridge()
    val globalEnabled = AtomicBoolean(true)
    val pausedHost = AtomicBoolean(false)
    val epochCounter = AtomicInteger(1)

    val lookup =
      object : CosmeticLookup {
        override val cacheEpoch: Int
          get() = epochCounter.get()

        override fun isProtectionEnabledFor(url: String): Boolean {
          if (!globalEnabled.get()) return false
          if (pausedHost.get() && url.contains("example.com")) return false
          return true
        }

        override fun getCosmeticResources(url: String): CosmeticResources {
          return if (isProtectionEnabledFor(url)) {
            CosmeticResources(listOf(".ad-banner"), emptyList(), genericHide = false)
          } else {
            CosmeticResources.EMPTY
          }
        }

        override fun getHiddenClassIdSelectors(
          classes: List<String>,
          ids: List<String>,
          exceptions: List<String>,
        ): List<String> = emptyList()
      }

    val direct = Executor { it.run() }
    val cosmeticController =
      CosmeticInjectionController(
        adBlockRuntime = null,
        cosmeticLookup = lookup,
        jsBridge = bridge,
        backgroundExecutor = direct,
        mainExecutor = direct,
        scheduleDelayedScan = null,
      )
    val webViewController = WebViewController(adBlockRuntime = null, cosmeticController = cosmeticController)

    try {
      val webView = webViewController.getOrCreateWebView(context, "tab-1", BrowserSettings(), false, noOpCallbacks)
      val client = Shadows.shadowOf(webView).webViewClient

      // 1. Active protection registers handler & applies CSS selector
      webViewController.loadUrl("tab-1", "https://www.example.com/article")
      assertEquals(1, bridge.registeredHandlers.size)
      assertTrue(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))
      assertTrue(cosmeticController.getAppliedSelectorsForTest("tab-1").contains(".ad-banner"))

      // 2. Per-site exception disables protection -> onPolicyChanged removes active handler & runs cleanup JS
      pausedHost.set(true)
      epochCounter.incrementAndGet()
      webViewController.onAdBlockPolicyChanged()

      assertEquals(1, bridge.registeredHandlers[0].removeCount.get())
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))
      assertTrue(cosmeticController.getAppliedSelectorsForTest("tab-1").isEmpty())
      assertTrue(bridge.evaluatedScripts.any { it.contains("__obsidian_cosmetic_style") && it.contains("disabled = true") })

      // Subsequent navigation on disabled site must NOT register document-start handlers
      client.shouldInterceptRequest(webView, FakeMainFrameRequest("https://www.example.com/next"))
      client.onPageStarted(webView, "https://www.example.com/next", null)
      assertEquals(1, bridge.registeredHandlers.size)

      // 3. Restoring site & disabling globally also prevents injection on any site
      pausedHost.set(false)
      globalEnabled.set(false)
      epochCounter.incrementAndGet()
      webViewController.onAdBlockPolicyChanged()
      webViewController.loadUrl("tab-1", "https://other.org/home")
      assertEquals(1, bridge.registeredHandlers.size)
      assertFalse(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))

      // 4. Re-enabling globally restores document-start registration cleanly
      globalEnabled.set(true)
      epochCounter.incrementAndGet()
      webViewController.onAdBlockPolicyChanged()
      webViewController.loadUrl("tab-1", "https://www.example.com/restored")
      assertEquals(2, bridge.registeredHandlers.size)
      assertTrue(cosmeticController.hasActiveScriptHandlerForTest("tab-1"))
    } finally {
      webViewController.destroyAll()
    }
  }
}
