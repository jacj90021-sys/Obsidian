package com.example

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.BookmarkEntity
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.DataClearCategory
import com.example.data.DataClearOverallStatus
import com.example.data.DataClearTrigger
import com.example.data.DataClearingPresets
import com.example.data.DownloadEntity
import com.example.data.SavedTabEntity
import com.example.data.ShortcutEntity
import com.example.engine.AndroidDataClearingBackend
import com.example.engine.DataClearingBackend
import com.example.engine.DataClearingCoordinator
import com.example.engine.WebViewController
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.AdBlockRuntime
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DataClearingCoordinatorTest {
  private lateinit var context: Context
  private lateinit var db: BrowserDatabase
  private lateinit var prefs: BrowserPreferences
  private lateinit var repository: BrowserRepository
  private lateinit var webViewController: WebViewController
  private val dbExecutor = Executors.newSingleThreadExecutor()

  @Before
  fun setUp() = runTest {
    context = ApplicationProvider.getApplicationContext()
    db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .setQueryExecutor(dbExecutor)
        .setTransactionExecutor(dbExecutor)
        .allowMainThreadQueries()
        .build()
    prefs = BrowserPreferences(context)
    prefs.clearForTest()
    repository = BrowserRepository(db.browserDao(), prefs)
    webViewController = WebViewController(AdBlockRuntime())
  }

  @After
  fun tearDown() = runTest {
    webViewController.destroyAll()
    db.close()
    dbExecutor.shutdownNow()
    prefs.clearForTest()
  }

  private fun resolveDataRoot(): File {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      context.dataDir
    } else {
      context.filesDir.parentFile!!
    }
  }

  @Test
  fun siteStorageClear_deletesIndexedDbAndLocalStorage_butPreservesCookiesUnlessSelected() = runTest {
    val defaultWebViewDir = File(resolveDataRoot(), "app_webview/Default").apply { mkdirs() }
    val localStorageDir = File(defaultWebViewDir, "Local Storage").apply { mkdirs() }
    val indexedDbDir = File(defaultWebViewDir, "IndexedDB").apply { mkdirs() }
    val sessionStorageDir = File(defaultWebViewDir, "Session Storage").apply { mkdirs() }
    File(localStorageDir, "leveldb.ldb").writeText("ls-data")
    File(indexedDbDir, "idb.sqlite").writeText("idb-data")
    File(sessionStorageDir, "session.ldb").writeText("ss-data")
    val cookiesFile = File(defaultWebViewDir, "Cookies").apply { writeText("session=abc") }

    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = AndroidDataClearingBackend(Dispatchers.Unconfined, Dispatchers.Main.immediate))
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = AndroidDataClearingBackend(Dispatchers.Unconfined, Dispatchers.Main.immediate),
        ioDispatcher = Dispatchers.Unconfined,
      )

    val result =
      coordinator.clear(
        categories = setOf(DataClearCategory.SITE_STORAGE),
        trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
      )

    assertEquals(DataClearOverallStatus.SUCCESS, result.status)
    assertFalse(localStorageDir.exists())
    assertFalse(indexedDbDir.exists())
    assertFalse(sessionStorageDir.exists())
    assertTrue("Cookies file must be preserved when only SITE_STORAGE is cleared", cookiesFile.exists())
  }

  @Test
  fun cacheClear_cleansCacheDirWhilePreservingWebViewDirAndAdBlockLists() = runTest {
    val appCacheFile = File(context.cacheDir, "image_cache/pic.bin").apply {
      parentFile?.mkdirs()
      writeText("cached")
    }
    val webViewCacheDir = File(context.cacheDir, "WebView/Cache").apply {
      mkdirs()
      File(this, "index").writeText("wv-index")
    }
    val chromiumCacheDir = File(context.cacheDir, "org.chromium.android_webview/ShaderCache").apply {
      mkdirs()
      File(this, "shader").writeText("shader")
    }
    val adblockListFile = File(context.filesDir, "adblock/lists/easylist.txt").apply {
      parentFile?.mkdirs()
      writeText("||ads.example.com^")
    }

    val backend = AndroidDataClearingBackend(Dispatchers.Unconfined, Dispatchers.Main.immediate)
    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = backend)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = backend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    val result =
      coordinator.clear(
        categories = setOf(DataClearCategory.CACHE),
        trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
      )

    assertTrue(result.isSuccess)
    assertFalse(appCacheFile.exists())
    assertTrue("WebView cache root must be preserved", webViewCacheDir.exists())
    assertTrue("Chromium WebView cache root must be preserved", chromiumCacheDir.exists())
    assertTrue("AdBlock filter list must be preserved", adblockListFile.exists())
  }

  @Test
  fun defaultFire_preservesDownloadedFilesRecordsAndSavedData_whileOptInDeletesFiles() = runTest {
    val downloadedFile = File(context.filesDir, "downloads_test/report.pdf").apply {
      parentFile?.mkdirs()
      writeText("pdf-bytes")
    }
    val dao = db.browserDao()
    dao.insertBookmark(BookmarkEntity(title = "Saved", url = "https://saved.example"))
    dao.insertShortcut(ShortcutEntity(title = "GitHub", url = "https://github.com", brandKey = "github", sortOrder = 0))
    dao.insertDownload(
      DownloadEntity(
        systemDownloadId = 101L,
        fileName = "report.pdf",
        url = "https://example.com/report.pdf",
        mimeType = "application/pdf",
        totalBytes = 9L,
        status = DownloadEntity.STATUS_COMPLETED,
        localUri = android.net.Uri.fromFile(downloadedFile).toString(),
      )
    )
    repository.saveTabs(listOf(SavedTabEntity(id = "tab-1", title = "Page", url = "https://example.com", isActive = true, sortOrder = 0)))
    repository.recordHistory("Page", "https://example.com")

    val backend = AndroidDataClearingBackend(Dispatchers.Unconfined, Dispatchers.Main.immediate)
    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = backend)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = backend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    val fireResult =
      coordinator.clear(
        categories = DataClearingPresets.DEFAULT_FIRE_CATEGORIES,
        trigger = DataClearTrigger.FIRE_BUTTON,
      )
    assertTrue(
      "Expected default Fire clear to succeed but got: ${fireResult.outcomes.joinToString { "${it.category}=${it.succeeded}(${it.message})" }}",
      fireResult.isSuccess,
    )
    assertTrue(repository.getSavedTabs().isEmpty())
    assertTrue(repository.history.first().isEmpty())
    assertEquals(1, repository.bookmarks.first().size)
    assertEquals(1, repository.shortcuts.first().size)
    assertEquals(1, repository.downloads.first().size)
    assertTrue("Fire button must preserve downloaded files by default", downloadedFile.exists())

    // Explicit opt-in for DOWNLOADED_FILES deletes the tracked file while keeping download record if DOWNLOAD_RECORDS unselected
    val fileClearResult =
      coordinator.clear(
        categories = setOf(DataClearCategory.DOWNLOADED_FILES),
        trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
      )
    assertTrue("Expected DOWNLOADED_FILES clear to succeed but got: ${fileClearResult.formatUserMessage()}", fileClearResult.isSuccess)
    assertFalse("Explicit opt-in must delete tracked downloaded file", downloadedFile.exists())
    assertEquals(1, repository.downloads.first().size)

    // Clearing DOWNLOAD_RECORDS removes Room download rows
    val recordClearResult =
      coordinator.clear(
        categories = setOf(DataClearCategory.DOWNLOAD_RECORDS),
        trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
      )
    assertTrue("Expected DOWNLOAD_RECORDS clear to succeed but got: ${recordClearResult.formatUserMessage()}", recordClearResult.isSuccess)
    assertTrue(repository.downloads.first().isEmpty())
  }

  @Test
  fun partialAndCompleteFailures_reportHonestOutcomes_andNeverHangLockOrGuard() = runTest {
    repository.recordHistory("Example", "https://example.com")
    val failingCacheBackend =
      object : DataClearingBackend {
        override suspend fun clearCookiesAndSiteAuth(context: Context) {}
        override suspend fun clearSiteStorage(context: Context) {}
        override suspend fun clearAppAndWebCache(context: Context) {
          throw IOException("Simulated cache I/O failure")
        }
        override suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>) {
          throw IOException("Simulated file deletion failure")
        }
      }

    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = failingCacheBackend)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = failingCacheBackend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    val partial =
      coordinator.clear(
        categories =
          setOf(
            DataClearCategory.COOKIES_AND_SITE_AUTH,
            DataClearCategory.CACHE,
            DataClearCategory.BROWSING_HISTORY,
          ),
        trigger = DataClearTrigger.MANUAL_SELECTED,
      )

    assertEquals(DataClearOverallStatus.PARTIAL_FAILURE, partial.status)
    assertEquals(setOf(DataClearCategory.CACHE), partial.failedCategories)
    assertEquals(
      setOf(DataClearCategory.COOKIES_AND_SITE_AUTH, DataClearCategory.BROWSING_HISTORY),
      partial.succeededCategories,
    )
    assertTrue(repository.history.first().isEmpty())
    assertTrue(partial.formatUserMessage().contains("Failed"))
    assertFalse(coordinator.isClearing.value)
    assertFalse(webViewController.isDataClearingInProgress())

    val fullFail =
      coordinator.clear(
        categories = setOf(DataClearCategory.DOWNLOADED_FILES),
        trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
      )
    assertEquals(DataClearOverallStatus.FAILED, fullFail.status)
    assertTrue(fullFail.formatUserMessage().contains("Simulated file deletion failure"))
  }

  @Test
  fun concurrentClearRequests_areSerializedByMutex_andAlwaysReleaseGuard() = runTest {
    val activeCount = AtomicInteger(0)
    val maxOverlap = AtomicInteger(0)
    val slowBackend =
      object : DataClearingBackend {
        override suspend fun clearCookiesAndSiteAuth(context: Context) {
          val concurrent = activeCount.incrementAndGet()
          maxOverlap.set(maxOf(maxOverlap.get(), concurrent))
          delay(40)
          activeCount.decrementAndGet()
        }
        override suspend fun clearSiteStorage(context: Context) {}
        override suspend fun clearAppAndWebCache(context: Context) {}
        override suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>) {}
      }

    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = slowBackend)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = slowBackend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    val first =
      async {
        coordinator.clear(
          categories = setOf(DataClearCategory.COOKIES_AND_SITE_AUTH),
          trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
        )
      }
    val second =
      async {
        coordinator.clear(
          categories = setOf(DataClearCategory.COOKIES_AND_SITE_AUTH),
          trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
        )
      }

    val results = awaitAll(first, second)
    assertTrue(results.all { it.isSuccess })
    assertEquals(1, maxOverlap.get())
    assertFalse(coordinator.isClearing.value)
    assertFalse(webViewController.isDataClearingInProgress())
  }
}
