package com.example.engine

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.engine.adblock.AdBlockRuntime
import kotlinx.coroutines.CancellationException

interface ObsidianDataClearingHost {
  val isDataClearingInitialized: Boolean
  val automaticDataClearingManager: AutomaticDataClearingManager
}

class DataClearingWorker(
  appContext: Context,
  workerParams: WorkerParameters,
) : CoroutineWorker(appContext, workerParams) {

  override suspend fun doWork(): Result {
    val manager = resolveManager()
    val isScreenOffWork =
      inputData.getString(KEY_WORK_REASON) == REASON_SCREEN_OFF
    return try {
      val outcome = manager.executeBackgroundWorker(id.toString(), isScreenOffWork = isScreenOffWork)
      if (outcome == null || outcome.succeededCategories.isNotEmpty()) {
        Result.success()
      } else {
        Log.w(TAG, "Automatic background data clear failed: ${outcome.formatUserMessage()}")
        Result.failure()
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      Log.e(TAG, "Unexpected error during automatic background data clearing", t)
      Result.failure()
    }
  }

  private fun resolveManager(): AutomaticDataClearingManager {
    val host = applicationContext as? ObsidianDataClearingHost
    if (host != null && host.isDataClearingInitialized) {
      return host.automaticDataClearingManager
    }
    val dao = BrowserDatabase.getInstance(applicationContext).browserDao()
    val preferences = BrowserPreferences(applicationContext)
    val repository = BrowserRepository(dao, preferences)
    val engine = WebViewEngineAdapter(WebViewController(AdBlockRuntime()))
    val coordinator =
      DataClearingCoordinator(
        context = applicationContext,
        repository = repository,
        engineController = engine,
      )
    return AutomaticDataClearingManager(
      context = applicationContext,
      repository = repository,
      coordinator = coordinator,
    )
  }

  companion object {
    const val KEY_WORK_REASON = "work_reason"
    const val REASON_BACKGROUND = "background"
    const val REASON_SCREEN_OFF = "screen_off"
    private const val TAG = "ObsidianClearWorker"
  }
}
