package com.example.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.BrowserRepository
import com.example.data.DataClearCategory
import com.example.data.DataClearResult
import com.example.data.DataClearScreenOffOption
import com.example.data.DataClearTrigger
import com.example.data.DataClearWhenOption
import com.example.data.DataClearingPresets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
  private val pendingLifecycleClear = AtomicReference<CompletableDeferred<Unit>?>(null)
  private val activeLifecycleJobs = AtomicInteger(0)
  private val _isAutoClearRunning = MutableStateFlow(false)
  val isAutoClearRunning: StateFlow<Boolean> = _isAutoClearRunning.asStateFlow()
  private val _isPrivacyVeilActive = MutableStateFlow(false)
  val isPrivacyVeilActive: StateFlow<Boolean> = _isPrivacyVeilActive.asStateFlow()

  @Volatile private var cachedAutoClearEnabled: Boolean = false
  @Volatile private var cachedScreenOffOption: DataClearScreenOffOption = DataClearScreenOffOption.OFF
  @Volatile private var cachedAutoClearCategories: Set<DataClearCategory> = emptySet()
  @Volatile private var cachedAppUsed: Boolean = false
  @Volatile private var cachedScreenOffElapsedMs: Long = -1L

  fun updatePolicySnapshot(
    autoClearEnabled: Boolean,
    screenOffOption: DataClearScreenOffOption,
    categories: Set<DataClearCategory>,
  ) {
    cachedAutoClearEnabled = autoClearEnabled
    cachedScreenOffOption = screenOffOption
    cachedAutoClearCategories = DataClearingPresets.sanitizeAutomaticCategories(categories)
  }

  private fun shouldRaiseImmediateScreenOffVeil(): Boolean =
    cachedAutoClearEnabled &&
      cachedAppUsed &&
      cachedAutoClearCategories.isNotEmpty() &&
      cachedScreenOffOption == DataClearScreenOffOption.SCREEN_OFF

  private fun shouldRaiseDelayedScreenOffVeil(): Boolean {
    val startElapsed = cachedScreenOffElapsedMs
    if (
      !cachedAutoClearEnabled ||
        !cachedAppUsed ||
        cachedAutoClearCategories.isEmpty() ||
        cachedScreenOffOption == DataClearScreenOffOption.OFF ||
        startElapsed < 0L
    ) {
      return false
    }
    val now = clock()
    return now >= startElapsed && (now - startElapsed) >= cachedScreenOffOption.delayMs
  }

  suspend fun markAppUsed() {
    cachedAppUsed = true
    withContext(ioDispatcher) {
      if (!repository.isAppUsedSinceLastClear()) {
        repository.setAppUsedSinceLastClear(true)
      }
    }
  }

  fun launchForegroundCheck(scope: CoroutineScope, isColdLaunch: Boolean) {
    val raiseVeil = shouldRaiseDelayedScreenOffVeil()
    if (raiseVeil) {
      _isPrivacyVeilActive.value = true
    }
    val deferred = CompletableDeferred<Unit>()
    val previous = pendingLifecycleClear.getAndSet(deferred)
    previous?.complete(Unit)
    activeLifecycleJobs.incrementAndGet()
    _isAutoClearRunning.value = true
    scope.launch {
      try {
        onAppForegrounded(isColdLaunch = isColdLaunch)
      } finally {
        deferred.complete(Unit)
        pendingLifecycleClear.compareAndSet(deferred, null)
        if (activeLifecycleJobs.decrementAndGet() <= 0) {
          activeLifecycleJobs.set(0)
          _isAutoClearRunning.value = false
          _isPrivacyVeilActive.value = false
        }
      }
    }
  }

  fun launchExitClear(scope: CoroutineScope) {
    val deferred = CompletableDeferred<Unit>()
    val previous = pendingLifecycleClear.getAndSet(deferred)
    previous?.complete(Unit)
    activeLifecycleJobs.incrementAndGet()
    _isAutoClearRunning.value = true
    scope.launch {
      try {
        onAppExited()
      } finally {
        deferred.complete(Unit)
        pendingLifecycleClear.compareAndSet(deferred, null)
        if (activeLifecycleJobs.decrementAndGet() <= 0) {
          activeLifecycleJobs.set(0)
          _isAutoClearRunning.value = false
          _isPrivacyVeilActive.value = false
        }
      }
    }
  }

  fun launchScreenOff(scope: CoroutineScope) {
    if (shouldRaiseImmediateScreenOffVeil()) {
      _isPrivacyVeilActive.value = true
    }
    val deferred = CompletableDeferred<Unit>()
    val previous = pendingLifecycleClear.getAndSet(deferred)
    previous?.complete(Unit)
    activeLifecycleJobs.incrementAndGet()
    _isAutoClearRunning.value = true
    scope.launch {
      try {
        onScreenOff()
      } finally {
        deferred.complete(Unit)
        pendingLifecycleClear.compareAndSet(deferred, null)
        if (activeLifecycleJobs.decrementAndGet() <= 0) {
          activeLifecycleJobs.set(0)
          _isAutoClearRunning.value = false
          _isPrivacyVeilActive.value = false
        }
      }
    }
  }

  fun launchScreenOn(scope: CoroutineScope) {
    if (shouldRaiseDelayedScreenOffVeil()) {
      _isPrivacyVeilActive.value = true
    }
    val deferred = CompletableDeferred<Unit>()
    val previous = pendingLifecycleClear.getAndSet(deferred)
    previous?.complete(Unit)
    activeLifecycleJobs.incrementAndGet()
    _isAutoClearRunning.value = true
    scope.launch {
      try {
        onScreenOn()
      } finally {
        deferred.complete(Unit)
        pendingLifecycleClear.compareAndSet(deferred, null)
        if (activeLifecycleJobs.decrementAndGet() <= 0) {
          activeLifecycleJobs.set(0)
          _isAutoClearRunning.value = false
          _isPrivacyVeilActive.value = false
        }
      }
    }
  }

  suspend fun awaitPendingForegroundClear() {
    pendingLifecycleClear.get()?.await()
  }

  suspend fun resolveTaskRemovalCategories(): Set<DataClearCategory> {
    return withContext(ioDispatcher) {
      cancelScheduledBackgroundClear()
      cancelScheduledScreenOffClear()
      repository.setAppBackgroundedElapsedMs(null)
      repository.setAppScreenOffElapsedMs(null)
      val settings = repository.settings.first()
      val appUsed = repository.isAppUsedSinceLastClear()
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)
      if (!settings.autoClearEnabled || !appUsed || autoCategories.isEmpty()) {
        return@withContext emptySet()
      }
      autoCategories
    }
  }

  suspend fun clearDatabaseAndFilesForTaskRemoval(
    categories: Set<DataClearCategory>? = null,
  ): Set<DataClearCategory> {
    return withContext(ioDispatcher) {
      val targetCategories = categories ?: resolveTaskRemovalCategories()
      if (targetCategories.isEmpty()) {
        return@withContext emptySet()
      }
      coordinator.clearIoForTaskRemoval(targetCategories)
    }
  }

  fun clearWebStateOnMainForTaskRemoval(categories: Set<DataClearCategory>) {
    coordinator.clearMainWebForTaskRemoval(categories)
  }

  suspend fun onTaskRemoved(): DataClearResult? = onAppExited()

  suspend fun onAppForegrounded(isColdLaunch: Boolean): DataClearResult? {
    return lifecycleMutex.withLock {
      cancelScheduledBackgroundClear()
      cancelScheduledScreenOffClear()
      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val backgroundedElapsedMs =
        withContext(ioDispatcher) { repository.getAppBackgroundedElapsedMs() }
      val screenOffElapsedMs =
        withContext(ioDispatcher) { repository.getAppScreenOffElapsedMs() }
      withContext(ioDispatcher) {
        repository.setAppBackgroundedElapsedMs(null)
        repository.setAppScreenOffElapsedMs(null)
      }

      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)
      updatePolicySnapshot(
        autoClearEnabled = settings.autoClearEnabled,
        screenOffOption = settings.autoClearScreenOff,
        categories = autoCategories,
      )
      cachedAppUsed = appUsed
      cachedScreenOffElapsedMs = -1L

      if (!settings.autoClearEnabled || !appUsed || autoCategories.isEmpty()) {
        return@withLock null
      }

      val now = clock()
      val shouldClearOnColdExit = isColdLaunch
      val shouldClearOnScreenOffTimeout =
        settings.autoClearScreenOff != DataClearScreenOffOption.OFF &&
          screenOffElapsedMs >= 0L &&
          now >= screenOffElapsedMs &&
          (now - screenOffElapsedMs) >= settings.autoClearScreenOff.delayMs
      val shouldClearOnTimeout =
        settings.autoClearWhen != DataClearWhenOption.APP_EXIT_ONLY &&
          backgroundedElapsedMs >= 0L &&
          now >= backgroundedElapsedMs &&
          (now - backgroundedElapsedMs) >= settings.autoClearWhen.delayMs

      if (!shouldClearOnColdExit && !shouldClearOnScreenOffTimeout && !shouldClearOnTimeout) {
        return@withLock null
      }

      val trigger =
        when {
          shouldClearOnColdExit -> DataClearTrigger.AUTOMATIC_APP_EXIT
          shouldClearOnScreenOffTimeout -> DataClearTrigger.AUTOMATIC_SCREEN_OFF
          else -> DataClearTrigger.AUTOMATIC_BACKGROUND
        }

      if (trigger == DataClearTrigger.AUTOMATIC_SCREEN_OFF) {
        _isPrivacyVeilActive.value = true
      }
      val result =
        try {
          coordinator.clear(categories = autoCategories, trigger = trigger)
        } finally {
          if (trigger == DataClearTrigger.AUTOMATIC_SCREEN_OFF && activeLifecycleJobs.get() <= 0) {
            _isPrivacyVeilActive.value = false
          }
        }
      if (result.succeededCategories.isNotEmpty()) {
        cachedAppUsed = false
        withContext(ioDispatcher) {
          repository.setAppUsedSinceLastClear(false)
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

  suspend fun onScreenOff(): DataClearResult? {
    return lifecycleMutex.withLock {
      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)
      val screenOffOption = settings.autoClearScreenOff
      updatePolicySnapshot(
        autoClearEnabled = settings.autoClearEnabled,
        screenOffOption = screenOffOption,
        categories = autoCategories,
      )
      cachedAppUsed = appUsed

      if (
        !settings.autoClearEnabled ||
          !appUsed ||
          autoCategories.isEmpty() ||
          screenOffOption == DataClearScreenOffOption.OFF
      ) {
        cachedScreenOffElapsedMs = -1L
        withContext(ioDispatcher) { repository.setAppScreenOffElapsedMs(null) }
        cancelScheduledScreenOffClear()
        return@withLock null
      }

      if (screenOffOption == DataClearScreenOffOption.SCREEN_OFF) {
        _isPrivacyVeilActive.value = true
        cachedScreenOffElapsedMs = -1L
        cancelScheduledBackgroundClear()
        cancelScheduledScreenOffClear()
        withContext(ioDispatcher) {
          repository.setAppBackgroundedElapsedMs(null)
          repository.setAppScreenOffElapsedMs(null)
        }
        val result =
          try {
            coordinator.clear(
              categories = autoCategories,
              trigger = DataClearTrigger.AUTOMATIC_SCREEN_OFF,
            )
          } finally {
            if (activeLifecycleJobs.get() <= 0) {
              _isPrivacyVeilActive.value = false
            }
          }
        if (result.succeededCategories.isNotEmpty()) {
          cachedAppUsed = false
          withContext(ioDispatcher) {
            repository.setAppUsedSinceLastClear(false)
          }
        }
        return@withLock result
      }

      val now = clock()
      cachedScreenOffElapsedMs = now
      withContext(ioDispatcher) { repository.setAppScreenOffElapsedMs(now) }
      scheduleScreenOffClear(screenOffOption.delayMs)
      null
    }
  }

  suspend fun onScreenOn(): DataClearResult? {
    return lifecycleMutex.withLock {
      cancelScheduledScreenOffClear()
      val settings = withContext(ioDispatcher) { repository.settings.first() }
      val appUsed = withContext(ioDispatcher) { repository.isAppUsedSinceLastClear() }
      val screenOffElapsedMs =
        withContext(ioDispatcher) { repository.getAppScreenOffElapsedMs() }
      cachedScreenOffElapsedMs = -1L
      withContext(ioDispatcher) { repository.setAppScreenOffElapsedMs(null) }
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(settings.autoClearCategories)
      val screenOffOption = settings.autoClearScreenOff
      updatePolicySnapshot(
        autoClearEnabled = settings.autoClearEnabled,
        screenOffOption = screenOffOption,
        categories = autoCategories,
      )
      cachedAppUsed = appUsed

      if (
        !settings.autoClearEnabled ||
          !appUsed ||
          autoCategories.isEmpty() ||
          screenOffOption == DataClearScreenOffOption.OFF ||
          screenOffElapsedMs < 0L
      ) {
        return@withLock null
      }

      val now = clock()
      if (now < screenOffElapsedMs || (now - screenOffElapsedMs) < screenOffOption.delayMs) {
        return@withLock null
      }

      _isPrivacyVeilActive.value = true
      cancelScheduledBackgroundClear()
      withContext(ioDispatcher) { repository.setAppBackgroundedElapsedMs(null) }
      val result =
        try {
          coordinator.clear(
            categories = autoCategories,
            trigger = DataClearTrigger.AUTOMATIC_SCREEN_OFF,
          )
        } finally {
          if (activeLifecycleJobs.get() <= 0) {
            _isPrivacyVeilActive.value = false
          }
        }
      if (result.succeededCategories.isNotEmpty()) {
        cachedAppUsed = false
        withContext(ioDispatcher) {
          repository.setAppUsedSinceLastClear(false)
        }
      }
      result
    }
  }

  suspend fun onAppExited(): DataClearResult? {
    return lifecycleMutex.withLock {
      cancelScheduledBackgroundClear()
      cancelScheduledScreenOffClear()
      withContext(ioDispatcher) {
        repository.setAppBackgroundedElapsedMs(null)
        repository.setAppScreenOffElapsedMs(null)
      }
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
        }
      }
      result
    }
  }

  suspend fun executeBackgroundWorker(
    workerId: String,
    isScreenOffWork: Boolean = false,
  ): DataClearResult? {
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
      if (isScreenOffWork && settings.autoClearScreenOff == DataClearScreenOffOption.OFF) {
        return@withLock null
      }

      val trigger =
        if (isScreenOffWork) {
          DataClearTrigger.AUTOMATIC_SCREEN_OFF
        } else {
          DataClearTrigger.AUTOMATIC_BACKGROUND
        }
      val result =
        coordinator.clear(
          categories = autoCategories,
          trigger = trigger,
        )
      if (result.succeededCategories.isNotEmpty()) {
        withContext(ioDispatcher) {
          repository.setAppUsedSinceLastClear(false)
          repository.setAppBackgroundedElapsedMs(null)
          repository.setAppScreenOffElapsedMs(null)
        }
      }
      result
    }
  }

  fun cancelScheduledBackgroundClear() {
    val workManager = getWorkManagerOrNull(context) ?: return
    workManager.cancelUniqueWork(WORK_NAME)
  }

  fun cancelScheduledScreenOffClear() {
    val workManager = getWorkManagerOrNull(context) ?: return
    workManager.cancelUniqueWork(SCREEN_OFF_WORK_NAME)
  }

  private fun scheduleBackgroundClear(delayMs: Long) {
    val workManager = getWorkManagerOrNull(context) ?: return
    val request =
      OneTimeWorkRequestBuilder<DataClearingWorker>()
        .setInputData(workDataOf(DataClearingWorker.KEY_WORK_REASON to DataClearingWorker.REASON_BACKGROUND))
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

  private fun scheduleScreenOffClear(delayMs: Long) {
    val workManager = getWorkManagerOrNull(context) ?: return
    val request =
      OneTimeWorkRequestBuilder<DataClearingWorker>()
        .setInputData(workDataOf(DataClearingWorker.KEY_WORK_REASON to DataClearingWorker.REASON_SCREEN_OFF))
        .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        .addTag(SCREEN_OFF_WORK_NAME)
        .build()
    workManager.enqueueUniqueWork(
      SCREEN_OFF_WORK_NAME,
      ExistingWorkPolicy.REPLACE,
      request,
    )
    Log.i(TAG, "Scheduled automatic screen-off data clearing in ${delayMs}ms")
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
    const val SCREEN_OFF_WORK_NAME = "obsidian_auto_screen_off_data_clearing"
    private const val TAG = "ObsidianAutoClear"
  }
}
