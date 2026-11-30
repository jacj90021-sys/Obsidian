package com.example.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.BrowserRepository
import com.example.data.DataClearResult
import com.example.data.DataClearTrigger
import com.example.data.DataClearWhenOption
import com.example.data.DataClearingPresets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AutomaticDataClearingManager(
  private val context: Context,
  private val repository: BrowserRepository,
  private val coordinator: DataClearingCoordinator,
  private val clock: () -> Long = { SystemClock.elapsedRealtime() },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val lifecycleMutex = Mutex()
  private val pendingForegroundCheck = AtomicReference<CompletableDeferred<Unit>?>(null)

  suspend fun markAppUsed() {
    withContext(ioDispatcher) {
      if (!repository.isAppUsedSinceLastClear()) {
        repository.setAppUsedSinceLastClear(true)
      }
    }
  }

  fun launchForegroundCheck(scope: CoroutineScope, isColdLaunch: Boolean) {
    val deferred = CompletableDeferred<Unit>()
    val previous = pendingForegroundCheck.getAndSet(deferred)
    previous?.complete(Unit)
    scope.launch {
      try {
        onAppForegrounded(isColdLaunch = isColdLaunch)
      } finally {
        deferred.complete(Unit)
        pendingForegroundCheck.compareAndSet(deferred, null)
      }
    }
  }

  suspend fun awaitPendingForegroundClear() {
    pendingForegroundCheck.get()?.await()
  }

  suspend fun onAppForegrounded(isColdLaunch: Boolean): DataClearResult? {
    return lifecycleMutex.withLock {
      cancelScheduledBackgroundClear()
      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val backgroundedElapsedMs =
        withContext(ioDispatcher) { repository.getAppBackgroundedElapsedMs() }
      withContext(ioDispatcher) { repository.setAppBackgroundedElapsedMs(null) }

      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)

      if (!settings.autoClearEnabled || !appUsed || autoCategories.isEmpty()) {
        return@withLock null
      }

      val shouldClearOnColdExit = isColdLaunch
      val shouldClearOnTimeout =
        settings.autoClearWhen != DataClearWhenOption.APP_EXIT_ONLY &&
          backgroundedElapsedMs >= 0L &&
          (clock() - backgroundedElapsedMs) >= settings.autoClearWhen.delayMs

      if (!shouldClearOnColdExit && !shouldClearOnTimeout) {
        return@withLock null
      }

      val trigger =
        if (shouldClearOnColdExit) {
          DataClearTrigger.AUTOMATIC_APP_EXIT
        } else {
          DataClearTrigger.AUTOMATIC_BACKGROUND
        }

      val result = coordinator.clear(categories = autoCategories, trigger = trigger)
      if (result.succeededCategories.isNotEmpty()) {
        withContext(ioDispatcher) {
          repository.setAppUsedSinceLastClear(false)
          repository.setPendingAutoClearNotice(result.formatUserMessage())
        }
      }
      result
    }
  }

  suspend fun onAppBackgrounded() {
    lifecycleMutex.withLock {
      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)

      if (!settings.autoClearEnabled || !appUsed || autoCategories.isEmpty()) {
        withContext(ioDispatcher) { repository.setAppBackgroundedElapsedMs(null) }
        cancelScheduledBackgroundClear()
        return@withLock
      }

      withContext(ioDispatcher) { repository.setAppBackgroundedElapsedMs(clock()) }
      if (settings.autoClearWhen != DataClearWhenOption.APP_EXIT_ONLY) {
        scheduleBackgroundClear(settings.autoClearWhen.delayMs)
      }
    }
  }

  suspend fun onAppExited(): DataClearResult? {
    return lifecycleMutex.withLock {
      cancelScheduledBackgroundClear()
      withContext(ioDispatcher) { repository.setAppBackgroundedElapsedMs(null) }
      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)

      if (!settings.autoClearEnabled || !appUsed || autoCategories.isEmpty()) {
        return@withLock null
      }

      val result =
        coordinator.clear(
          categories = autoCategories,
          trigger = DataClearTrigger.AUTOMATIC_APP_EXIT,
        )
      if (result.succeededCategories.isNotEmpty()) {
        withContext(ioDispatcher) {
          repository.setAppUsedSinceLastClear(false)
          repository.setPendingAutoClearNotice(result.formatUserMessage())
        }
      }
      result
    }
  }

  suspend fun executeBackgroundWorker(workerId: String): DataClearResult? {
    return lifecycleMutex.withLock {
      val lastWorkerId = withContext(ioDispatcher) { repository.getLastExecutedClearWorkerId() }
      if (lastWorkerId == workerId) {
        return@withLock null
      }
      withContext(ioDispatcher) { repository.setLastExecutedClearWorkerId(workerId) }

      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)

      if (!settings.autoClearEnabled || !appUsed || autoCategories.isEmpty()) {
        return@withLock null
      }

      val result =
        coordinator.clear(
          categories = autoCategories,
          trigger = DataClearTrigger.AUTOMATIC_BACKGROUND,
        )
      if (result.succeededCategories.isNotEmpty()) {
        withContext(ioDispatcher) {
          repository.setAppUsedSinceLastClear(false)
          repository.setAppBackgroundedElapsedMs(null)
          repository.setPendingAutoClearNotice(result.formatUserMessage())
        }
      }
      result
    }
  }

  fun cancelScheduledBackgroundClear() {
    val workManager = getWorkManagerOrNull(context) ?: return
    workManager.cancelUniqueWork(WORK_NAME)
  }

  private fun scheduleBackgroundClear(delayMs: Long) {
    val workManager = getWorkManagerOrNull(context) ?: return
    val request =
      OneTimeWorkRequestBuilder<DataClearingWorker>()
        .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        .addTag(WORK_NAME)
        .build()
    workManager.enqueueUniqueWork(
      WORK_NAME,
      ExistingWorkPolicy.REPLACE,
      request,
    )
    Log.i(TAG, "Scheduled automatic background data clearing in ${delayMs}ms")
  }

  private fun getWorkManagerOrNull(context: Context): WorkManager? {
    return try {
      WorkManager.getInstance(context.applicationContext)
    } catch (_: IllegalStateException) {
      null
    }
  }

  companion object {
    const val WORK_NAME = "obsidian_auto_data_clearing"
    private const val TAG = "ObsidianAutoClear"
  }
}
