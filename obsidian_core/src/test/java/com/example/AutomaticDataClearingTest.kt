package com.example

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.DataClearCategory
import com.example.data.DataClearScreenOffOption
import com.example.data.DataClearTrigger
import com.example.data.DataClearWhenOption
import com.example.data.DownloadEntity
import com.example.data.SavedTabEntity
import com.example.engine.AutomaticDataClearingManager
import com.example.engine.DataClearingBackend
import com.example.engine.DataClearingCoordinator
import com.example.engine.DataClearingWorker
import com.example.engine.ObsidianDataClearingHost
import com.example.engine.WebViewController
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.AdBlockRuntime
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutomaticDataClearingTest {
  private lateinit var context: Context
  private lateinit var db: BrowserDatabase
  private lateinit var prefs: BrowserPreferences
  private lateinit var repository: BrowserRepository
  private lateinit var webViewController: WebViewController
  private val dbExecutor = Executors.newSingleThreadExecutor()

  private var fakeElapsedMs = 1_000L

  private class FakeClearingHostContext(
    base: Context,
    override val automaticDataClearingManager: AutomaticDataClearingManager,
  ) : ContextWrapper(base), ObsidianDataClearingHost {
    override val isDataClearingInitialized: Boolean = true
    override fun getApplicationContext(): Context = this
  }

  private val noOpBackend =
    object : DataClearingBackend {
      override suspend fun clearCookiesAndSiteAuth(context: Context) {}
      override suspend fun clearSiteStorage(context: Context) {}
      override suspend fun clearAppAndWebCache(context: Context) {}
      override suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>) {
        throw AssertionError("DOWNLOADED_FILES must never be cleared automatically")
      }
    }

  @Before
  fun setUp() = runTest {
    context = ApplicationProvider.getApplicationContext()
    WorkManagerTestInitHelper.initializeTestWorkManager(
      context,
      Configuration.Builder().build(),
    )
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
    fakeElapsedMs = 1_000L
  }

  @After
  fun tearDown() = runTest {
    WorkManager.getInstance(context).cancelAllWork()
    webViewController.destroyAll()
    db.close()
    dbExecutor.shutdownNow()
    prefs.clearForTest()
  }

  private fun createManager(): AutomaticDataClearingManager {
    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = noOpBackend)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = noOpBackend,
        ioDispatcher = Dispatchers.Unconfined,
      )
    return AutomaticDataClearingManager(
      context = context,
      repository = repository,
      coordinator = coordinator,
      clock = { fakeElapsedMs },
      ioDispatcher = Dispatchers.Unconfined,
    )
  }

  @Test
  fun coldLaunch_clearsConfiguredDataWhenEnabledAndAppWasUsed_andResetsFlag() = runTest {
    val manager = createManager()
    repository.setAutoClearEnabled(true)
    repository.setAutoClearWhen(DataClearWhenOption.APP_EXIT_ONLY)
    // Even if DOWNLOADED_FILES were passed, sanitizer must strip it from automatic clearing
    repository.setAutoClearCategories(
      setOf(
        DataClearCategory.OPEN_TABS,
        DataClearCategory.BROWSING_HISTORY,
        DataClearCategory.DOWNLOADED_FILES,
      )
    )
    repository.recordHistory("Example", "https://example.com")
    repository.saveTabs(listOf(SavedTabEntity("t1", "Example", "https://example.com", true, 0)))
    repository.setAppUsedSinceLastClear(true)

    val result = manager.onAppForegrounded(isColdLaunch = true)

    assertNotNull(result)
    assertEquals(DataClearTrigger.AUTOMATIC_APP_EXIT, result!!.trigger)
    assertFalse(DataClearCategory.DOWNLOADED_FILES in result.requestedCategories)
    assertTrue(repository.history.first().isEmpty())
    assertTrue(repository.getSavedTabs().isEmpty())
    assertFalse(repository.isAppUsedSinceLastClear())
    assertNull(repository.consumePendingAutoClearNotice())

    // Second cold launch without browsing must not trigger again
    val secondResult = manager.onAppForegrounded(isColdLaunch = true)
    assertNull(secondResult)
  }

  @Test
  fun backgroundInactivityTimeout_schedulesWorkerAndRespectsElapsedThreshold() = runTest {
    val manager = createManager()
    repository.setAutoClearEnabled(true)
    repository.setAutoClearWhen(DataClearWhenOption.APP_EXIT_OR_5_MINS)
    repository.setAutoClearCategories(setOf(DataClearCategory.BROWSING_HISTORY))
    repository.recordHistory("Visited", "https://visited.example")
    manager.markAppUsed()

    fakeElapsedMs = 10_000L
    manager.onAppBackgrounded()

    val scheduled =
      WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(AutomaticDataClearingManager.WORK_NAME)
        .get()
    assertEquals(1, scheduled.size)
    assertEquals(WorkInfo.State.ENQUEUED, scheduled.first().state)

    // Warm return after only 1 minute (< 5 minutes) must cancel worker and NOT clear
    fakeElapsedMs = 70_000L
    val earlyReturn = manager.onAppForegrounded(isColdLaunch = false)
    assertNull(earlyReturn)
    assertEquals(1, repository.history.first().size)
    val afterEarlyCancel =
      WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(AutomaticDataClearingManager.WORK_NAME)
        .get()
    assertTrue(afterEarlyCancel.all { it.state == WorkInfo.State.CANCELLED })

    // Background again, then warm return after >= 5 minutes must clear
    fakeElapsedMs = 100_000L
    manager.onAppBackgrounded()
    fakeElapsedMs = 405_000L
    val expiredReturn = manager.onAppForegrounded(isColdLaunch = false)
    assertNotNull(expiredReturn)
    assertEquals(DataClearTrigger.AUTOMATIC_BACKGROUND, expiredReturn!!.trigger)
    assertTrue(repository.history.first().isEmpty())
  }

  @Test
  fun dataClearingWorker_executesOncePerWorkerId_andPersistsCompletionNotice() = runTest {
    val manager = createManager()
    repository.setAutoClearEnabled(true)
    repository.setAutoClearWhen(DataClearWhenOption.APP_EXIT_OR_15_MINS)
    repository.setAutoClearCategories(
      setOf(DataClearCategory.OPEN_TABS, DataClearCategory.BROWSING_HISTORY)
    )
    repository.recordHistory("WorkerPage", "https://worker.example")
    repository.saveTabs(listOf(SavedTabEntity("tab-w", "WorkerPage", "https://worker.example", true, 0)))
    manager.markAppUsed()

    val hostContext = FakeClearingHostContext(context, manager)
    val workerId = UUID.randomUUID()
    val worker =
      TestListenableWorkerBuilder<DataClearingWorker>(hostContext)
        .setId(workerId)
        .build()

    val workResult = worker.doWork()
    assertEquals(ListenableWorker.Result.success(), workResult)
    assertTrue(repository.history.first().isEmpty())
    assertTrue(repository.getSavedTabs().isEmpty())
    assertFalse(repository.isAppUsedSinceLastClear())
    assertNull(repository.consumePendingAutoClearNotice())

    // Re-running same worker ID after simulated process restart is idempotent
    repository.recordHistory("NewAfterClear", "https://new.example")
    manager.markAppUsed()
    val duplicateRun =
      TestListenableWorkerBuilder<DataClearingWorker>(hostContext)
        .setId(workerId)
        .build()
        .doWork()
    assertEquals(ListenableWorker.Result.success(), duplicateRun)
    assertEquals(1, repository.history.first().size)
  }

  @Test
  fun appExit_clearsImmediately_andMarkAppUsedWorksAfterFireButtonReset() = runTest {
    val adapter = WebViewEngineAdapter(webViewController, clearingBackend = noOpBackend)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repository,
        engineController = adapter,
        clearingBackend = noOpBackend,
        ioDispatcher = Dispatchers.Unconfined,
      )
    val manager =
      AutomaticDataClearingManager(
        context = context,
        repository = repository,
        coordinator = coordinator,
        clock = { fakeElapsedMs },
        ioDispatcher = Dispatchers.Unconfined,
      )

    repository.setAutoClearEnabled(true)
    repository.setAutoClearWhen(DataClearWhenOption.APP_EXIT_ONLY)
    repository.setAutoClearCategories(setOf(DataClearCategory.OPEN_TABS, DataClearCategory.BROWSING_HISTORY))
    repository.recordHistory("BeforeExit", "https://before-exit.example")
    repository.saveTabs(listOf(SavedTabEntity("t1", "BeforeExit", "https://before-exit.example", true, 0)))
    manager.markAppUsed()

    // Simulate Back-button / finish() exit while process stays alive
    val exitResult = manager.onAppExited()
    assertNotNull(exitResult)
    assertEquals(DataClearTrigger.AUTOMATIC_APP_EXIT, exitResult!!.trigger)
    assertTrue(repository.history.first().isEmpty())
    assertTrue(repository.getSavedTabs().isEmpty())
    assertFalse(repository.isAppUsedSinceLastClear())

    // Browse again, then clear via Fire Button (resets appUsedSinceLastClear in coordinator directly)
    manager.markAppUsed()
    assertTrue(repository.isAppUsedSinceLastClear())
    coordinator.clear(
      categories = setOf(DataClearCategory.BROWSING_HISTORY),
      trigger = DataClearTrigger.FIRE_BUTTON,
    )
    assertFalse(repository.isAppUsedSinceLastClear())

    // Browse a third time and close app again -> markAppUsed() MUST still write true and trigger exit clear
    repository.recordHistory("ThirdSession", "https://third.example")
    manager.markAppUsed()
    assertTrue(repository.isAppUsedSinceLastClear())
    val secondExitResult = manager.onAppExited()
    assertNotNull(secondExitResult)
    assertTrue(repository.history.first().isEmpty())
  }

  @Test
  fun screenOff_immediate_clearsConfiguredDataImmediatelyAndResetsAppUsed() = runTest {
    val manager = createManager()
    repository.setAutoClearEnabled(true)
    repository.setAutoClearScreenOff(DataClearScreenOffOption.SCREEN_OFF)
    repository.setAutoClearCategories(
      setOf(DataClearCategory.OPEN_TABS, DataClearCategory.BROWSING_HISTORY)
    )
    repository.recordHistory("ScreenOffSite", "https://screenoff.example")
    repository.saveTabs(listOf(SavedTabEntity("t-so", "ScreenOffSite", "https://screenoff.example", true, 0)))
    manager.markAppUsed()

    val result = manager.onScreenOff()

    assertNotNull(result)
    assertEquals(DataClearTrigger.AUTOMATIC_SCREEN_OFF, result!!.trigger)
    assertTrue(repository.history.first().isEmpty())
    assertTrue(repository.getSavedTabs().isEmpty())
    assertFalse(repository.isAppUsedSinceLastClear())

    // Turning screen off again without browsing must not trigger clearing
    assertNull(manager.onScreenOff())
  }

  @Test
  fun screenOff_timedDuration_schedulesWorker_cancelsOnEarlyScreenOn_andClearsAfterThreshold() = runTest {
    val manager = createManager()
    repository.setAutoClearEnabled(true)
    repository.setAutoClearScreenOff(DataClearScreenOffOption.SCREEN_OFF_10_MINS)
    repository.setAutoClearCategories(setOf(DataClearCategory.BROWSING_HISTORY))
    repository.recordHistory("TimedScreenOff", "https://timed-screenoff.example")
    manager.markAppUsed()

    // Verify all requested durations match exact millisecond values
    assertEquals(0L, DataClearScreenOffOption.SCREEN_OFF.delayMs)
    assertEquals(5L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_5_MINS.delayMs)
    assertEquals(10L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_10_MINS.delayMs)
    assertEquals(30L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_30_MINS.delayMs)
    assertEquals(60L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_1_HOUR.delayMs)
    assertEquals(3L * 60L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_3_HOURS.delayMs)
    assertEquals(6L * 60L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_6_HOURS.delayMs)
    assertEquals(12L * 60L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_12_HOURS.delayMs)
    assertEquals(24L * 60L * 60_000L, DataClearScreenOffOption.SCREEN_OFF_1_DAY.delayMs)

    fakeElapsedMs = 5_000L
    assertNull(manager.onScreenOff())

    val scheduled =
      WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(AutomaticDataClearingManager.SCREEN_OFF_WORK_NAME)
        .get()
    assertEquals(1, scheduled.size)
    assertEquals(WorkInfo.State.ENQUEUED, scheduled.first().state)

    // Screen turns back on after 3 minutes (< 10 minutes) -> cancels worker and keeps history
    fakeElapsedMs = 185_000L
    assertNull(manager.onScreenOn())
    assertEquals(1, repository.history.first().size)
    val afterCancel =
      WorkManager.getInstance(context)
        .getWorkInfosForUniqueWork(AutomaticDataClearingManager.SCREEN_OFF_WORK_NAME)
        .get()
    assertTrue(afterCancel.all { it.state == WorkInfo.State.CANCELLED })

    // Screen off again, then screen turns on >= 10 minutes later -> clears immediately
    fakeElapsedMs = 200_000L
    assertNull(manager.onScreenOff())
    fakeElapsedMs = 805_000L
    val clearedOnWake = manager.onScreenOn()
    assertNotNull(clearedOnWake)
    assertEquals(DataClearTrigger.AUTOMATIC_SCREEN_OFF, clearedOnWake!!.trigger)
    assertTrue(repository.history.first().isEmpty())
    assertFalse(repository.isAppUsedSinceLastClear())

    // Also verify DataClearingWorker with REASON_SCREEN_OFF clears when triggered while screen stays off
    repository.setAutoClearScreenOff(DataClearScreenOffOption.SCREEN_OFF_1_DAY)
    repository.recordHistory("WorkerScreenOff", "https://worker-screenoff.example")
    manager.markAppUsed()
    val hostContext = FakeClearingHostContext(context, manager)
    val worker =
      TestListenableWorkerBuilder<DataClearingWorker>(hostContext)
        .setInputData(workDataOf(DataClearingWorker.KEY_WORK_REASON to DataClearingWorker.REASON_SCREEN_OFF))
        .build()
    assertEquals(ListenableWorker.Result.success(), worker.doWork())
    assertTrue(repository.history.first().isEmpty())
  }
}
