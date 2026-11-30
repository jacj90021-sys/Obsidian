package com.example

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.BrowserDatabase
import com.example.data.FilterListEntity
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.DefaultFilterLists
import com.example.engine.adblock.EngineLoadOutcome
import com.example.engine.adblock.FilterListFetchResult
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListTransport
import com.example.engine.adblock.FilterListUpdateScheduler
import com.example.engine.adblock.FilterListUpdateWorker
import com.example.engine.adblock.ListSyncStatus
import com.example.engine.adblock.SyncOutcome
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FilterListPersistenceRobolectricTest {

  private class FakeTransport(
    private val handler: suspend (url: String, etag: String?) -> FilterListFetchResult,
  ) : FilterListTransport {
    var callCount: Int = 0

    override suspend fun fetch(
      sourceUrl: String,
      ifNoneMatch: String?,
      ifModifiedSince: String?,
      maxBytes: Long,
    ): FilterListFetchResult {
      callCount += 1
      return handler(sourceUrl, ifNoneMatch)
    }
  }

  @Test
  fun `database migration v1 to v2 creates filter_lists while preserving existing browser data`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_test_${System.nanoTime()}.db"
    val helperFactory = FrameworkSQLiteOpenHelperFactory()
    val callback =
      object : SupportSQLiteOpenHelper.Callback(1) {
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
            "INSERT INTO `bookmarks` (`title`, `url`, `createdAt`) VALUES ('GitHub', 'https://github.com', 1000)"
          )
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
      }

    val openHelper =
      helperFactory.create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
          .name(dbName)
          .callback(callback)
          .build()
      )
    val v1Db = openHelper.writableDatabase
    v1Db.close()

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
      runTest {
        val dao = migratedDb.browserDao()
        val preserved = dao.findBookmarkByUrl("https://github.com")
        assertNotNull(preserved)
        assertEquals("GitHub", preserved?.title)

        dao.insertFilterListsIfMissing(DefaultFilterLists.toInitialEntities())
        val lists = dao.getFilterLists()
        assertEquals(2, lists.size)
        assertEquals(listOf("easylist", "easyprivacy"), lists.map { it.id })
      }
    } finally {
      migratedDb.close()
      context.deleteDatabase(dbName)
    }
  }

  @Test
  fun `enabled config, unchanged hash, failed update recovery, offline startup, and duplicate sync protection work end-to-end`() =
    runTest {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val db =
        Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
          .allowMainThreadQueries()
          .build()
      val storageDir = Files.createTempDirectory("obsidian_mgr_test").toFile()

      var failMode = false
      var currentTime = 1_000_000L
      val easyListPayload = "! Title: EasyList\n||ads.example.com^\n".toByteArray(StandardCharsets.UTF_8)
      val easyPrivacyPayload = "! Title: EasyPrivacy\n||tracker.example.net^\n".toByteArray(StandardCharsets.UTF_8)

      val transport = FakeTransport { url, _ ->
        if (failMode) {
          FilterListFetchResult.Failed("Simulated offline 503", httpStatusCode = 503, retryable = true)
        } else if (url.contains("easyprivacy")) {
          FilterListFetchResult.Downloaded(easyPrivacyPayload, "\"ep1\"", null)
        } else {
          FilterListFetchResult.Downloaded(easyListPayload, "\"el1\"", null)
        }
      }

      try {
        val storage = FilterListStorage(storageDir)
        val runtime = AdBlockRuntime()
        val manager =
          FilterListManager(
            dao = db.browserDao(),
            storage = storage,
            adBlockRuntime = runtime,
            transport = transport,
            ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            minRefreshIntervalMs = 0L,
            clockMillis = { currentTime },
          )

        // Initial startup without downloaded lists stays safe cleanly
        val initialLoad = manager.loadEngineFromStoredLists()
        assertEquals(EngineLoadOutcome.NATIVE_UNAVAILABLE, initialLoad)

        // First successful sync downloads both enabled lists and records exact metadata
        val firstSync = manager.syncEnabledLists(force = true) as SyncOutcome.Completed
        assertEquals(2, firstSync.results.size)
        assertTrue(firstSync.results.all { it.status == ListSyncStatus.UPDATED })
        assertTrue(storage.exists(DefaultFilterLists.EASYLIST_ID))
        assertTrue(storage.exists(DefaultFilterLists.EASYPRIVACY_ID))

        val storedMeta = manager.getFilterLists().associateBy { it.id }
        val elMeta = storedMeta[DefaultFilterLists.EASYLIST_ID]!!
        assertEquals(FilterListEntity.STATUS_READY, elMeta.downloadStatus)
        assertEquals(1, elMeta.ruleCount)
        assertEquals(easyListPayload.size.toLong(), elMeta.sizeBytes)
        assertEquals(1_000_000L, elMeta.lastUpdatedAt)
        val originalHash = elMeta.contentHash
        assertNotNull(originalHash)

        // Second sync with identical payload detects unchanged SHA-256 without overwriting
        currentTime = 2_000_000L
        val secondSync = manager.syncEnabledLists(force = true) as SyncOutcome.Completed
        assertTrue(secondSync.results.all { it.status == ListSyncStatus.UNCHANGED })
        assertEquals(FilterListEntity.STATUS_UNCHANGED, manager.getFilterLists().first().downloadStatus)

        // Failed subsequent sync MUST preserve last known-good file, hash, size, ruleCount, and lastUpdatedAt
        failMode = true
        currentTime = 3_000_000L
        val failedSync = manager.syncEnabledLists(force = true) as SyncOutcome.Completed
        assertTrue(failedSync.allFailed)
        assertTrue(failedSync.hasRetryableFailure)

        val recoveredEl = manager.getFilterLists().first { it.id == DefaultFilterLists.EASYLIST_ID }
        assertEquals(FilterListEntity.STATUS_FAILED, recoveredEl.downloadStatus)
        assertEquals(originalHash, recoveredEl.contentHash)
        assertEquals(1, recoveredEl.ruleCount)
        assertEquals(2_000_000L, recoveredEl.lastUpdatedAt)
        assertEquals(1, storage.readValidated(DefaultFilterLists.EASYLIST_ID)?.ruleCount)

        // Toggle EasyPrivacy disabled -> survives catalog reseeding on restart
        manager.setListEnabled(DefaultFilterLists.EASYPRIVACY_ID, false)
        manager.ensureCatalogSeeded()
        val afterRestartMeta = manager.getFilterLists().associateBy { it.id }
        assertEquals(false, afterRestartMeta[DefaultFilterLists.EASYPRIVACY_ID]?.enabled)
        assertEquals(true, afterRestartMeta[DefaultFilterLists.EASYLIST_ID]?.enabled)
      } finally {
        db.close()
        storageDir.deleteRecursively()
      }
    }

  @Test
  fun `prevents duplicate concurrent downloads and cleans up safely on cancellation`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    val storageDir = Files.createTempDirectory("obsidian_concurrent_test").toFile()
    val gate = CompletableDeferred<Unit>()
    val started = CompletableDeferred<Unit>()

    val blockingTransport = FakeTransport { _, _ ->
      started.complete(Unit)
      gate.await()
      FilterListFetchResult.Downloaded(
        "! Title: EasyList\n||ads.example.com^\n".toByteArray(StandardCharsets.UTF_8),
        null,
        null,
      )
    }

    try {
      val manager =
        FilterListManager(
          dao = db.browserDao(),
          storage = FilterListStorage(storageDir),
          adBlockRuntime = AdBlockRuntime(),
          transport = blockingTransport,
          ioDispatcher = kotlinx.coroutines.Dispatchers.Default,
          minRefreshIntervalMs = 0L,
        )

      val firstJob = async { manager.syncEnabledLists(force = true) }
      started.await()

      // Concurrent trigger while download is active MUST immediately return SkippedConcurrent
      val secondOutcome = manager.syncEnabledLists(force = true)
      assertEquals(SyncOutcome.SkippedConcurrent, secondOutcome)

      // Cancel first job mid-flight and verify safe cleanup without leaving STATUS_DOWNLOADING stuck
      firstJob.cancel(CancellationException("user cancelled"))
      try {
        firstJob.await()
      } catch (_: CancellationException) {
        // Expected
      }
      val rows = manager.getFilterLists()
      assertTrue(rows.none { it.downloadStatus == FilterListEntity.STATUS_DOWNLOADING })
      assertNull(rows.first().contentHash)
    } finally {
      gate.complete(Unit)
      db.close()
      storageDir.deleteRecursively()
    }
  }

  @Test
  fun `WorkManager scheduler enqueues unique network-constrained periodic update and worker handles success cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val config =
      Configuration.Builder()
        .setMinimumLoggingLevel(Log.DEBUG)
        .setExecutor(SynchronousExecutor())
        .build()
    WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
    val workManager = WorkManager.getInstance(context)

    FilterListUpdateScheduler.schedulePeriodicUpdates(context)
    // Scheduling again with KEEP must not create duplicate periodic entries
    FilterListUpdateScheduler.schedulePeriodicUpdates(context)

    val infos = workManager.getWorkInfosForUniqueWork(FilterListUpdateScheduler.PERIODIC_WORK_NAME).get()
    assertEquals(1, infos.size)
    val periodic = infos.first()
    assertEquals(WorkInfo.State.ENQUEUED, periodic.state)
    assertEquals(NetworkType.CONNECTED, periodic.constraints.requiredNetworkType)
    assertEquals(
      TimeUnit.HOURS.toMillis(FilterListUpdateScheduler.UPDATE_INTERVAL_HOURS),
      periodic.periodicityInfo?.repeatIntervalMillis,
    )

    // Verify worker builds and gracefully succeeds if no lists enabled or skips gracefully
    val db = BrowserDatabase.getInstance(context)
    runTest {
      db.browserDao().insertFilterListsIfMissing(DefaultFilterLists.toInitialEntities())
      DefaultFilterLists.ALL.forEach { db.browserDao().updateFilterListEnabled(it.id, false) }
    }
    val worker = TestListenableWorkerBuilder<FilterListUpdateWorker>(context).build()
    val result = runBlockingWorker(worker)
    assertEquals(ListenableWorker.Result.success(), result)
  }

  private fun runBlockingWorker(worker: FilterListUpdateWorker): ListenableWorker.Result {
    return kotlinx.coroutines.runBlocking { worker.doWork() }
  }
}
