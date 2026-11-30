package com.example.engine.adblock

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.BrowserDatabase
import kotlinx.coroutines.CancellationException

/**
 * Host contract implemented by the browser [android.app.Application] (e.g. `ObsidianBrowserApp`
 * or a future Chromium-backed `SplitChromeApplication`) so WorkManager workers reuse the active
 * singleton [AdBlockRuntime] and [FilterListManager] without duplicating lifecycle state.
 */
interface ObsidianWorkerHost {
  val adBlockRuntime: AdBlockRuntime
  val isFilterListManagerInitialized: Boolean
  val filterListManager: FilterListManager
}

/**
 * WorkManager background worker that periodically updates enabled filter lists as plain-text data
 * and triggers a safe zero-gap [AdBlockRuntime] reload when rule contents change.
 */
class FilterListUpdateWorker(
  appContext: Context,
  workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

  override suspend fun doWork(): Result {
    val force = inputData.getBoolean(KEY_FORCE_REFRESH, false)
    val manager = resolveManager()
    return try {
      when (val outcome = manager.syncEnabledLists(force = force)) {
        SyncOutcome.SkippedConcurrent,
        SyncOutcome.NoEnabledLists -> Result.success()

        is SyncOutcome.Completed -> {
          if (outcome.allFailed && outcome.hasRetryableFailure && runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Log.w(TAG, "Filter list update failed transiently; scheduling backoff retry.")
            Result.retry()
          } else {
            Result.success()
          }
        }
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      Log.e(TAG, "Unexpected error during filter list update worker execution", t)
      if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
    }
  }

  private fun resolveManager(): FilterListManager {
    val host = applicationContext as? ObsidianWorkerHost
    if (host != null && host.isFilterListManagerInitialized) {
      return host.filterListManager
    }
    val dao = BrowserDatabase.getInstance(applicationContext).browserDao()
    val storage = FilterListStorage(applicationContext)
    val runtime = host?.adBlockRuntime ?: AdBlockRuntime()
    return FilterListManager(
      dao = dao,
      storage = storage,
      adBlockRuntime = runtime,
    )
  }

  companion object {
    const val KEY_FORCE_REFRESH = "force_refresh"
    const val MAX_RETRY_ATTEMPTS = 3
    private const val TAG = "ObsidianFilterWorker"
  }
}
