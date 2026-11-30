package com.example.engine.adblock

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import java.util.concurrent.TimeUnit

/**
 * Configures unique, non-concurrent WorkManager schedules for automatic background filter-list
 * updates using network constraints and exponential backoff.
 */
object FilterListUpdateScheduler {
  const val PERIODIC_WORK_NAME = "obsidian_filter_list_periodic_update"
  const val BOOTSTRAP_WORK_NAME = "obsidian_filter_list_bootstrap_update"
  const val UPDATE_INTERVAL_HOURS = 24L

  fun schedulePeriodicUpdates(context: Context) {
    val workManager = getWorkManagerOrNull(context) ?: return
    val constraints =
      Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    val request =
      PeriodicWorkRequestBuilder<FilterListUpdateWorker>(
          UPDATE_INTERVAL_HOURS,
          TimeUnit.HOURS,
        )
        .setConstraints(constraints)
        .setBackoffCriteria(
          BackoffPolicy.EXPONENTIAL,
          WorkRequest.MIN_BACKOFF_MILLIS,
          TimeUnit.MILLISECONDS,
        )
        .build()

    workManager.enqueueUniquePeriodicWork(
      PERIODIC_WORK_NAME,
      ExistingPeriodicWorkPolicy.KEEP,
      request,
    )
  }

  fun enqueueBootstrapSyncIfNeeded(context: Context) {
    val workManager = getWorkManagerOrNull(context) ?: return
    val constraints =
      Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    val request =
      OneTimeWorkRequestBuilder<FilterListUpdateWorker>()
        .setConstraints(constraints)
        .setBackoffCriteria(
          BackoffPolicy.EXPONENTIAL,
          WorkRequest.MIN_BACKOFF_MILLIS,
          TimeUnit.MILLISECONDS,
        )
        .build()

    workManager.enqueueUniqueWork(
      BOOTSTRAP_WORK_NAME,
      ExistingWorkPolicy.KEEP,
      request,
    )
  }

  private fun getWorkManagerOrNull(context: Context): WorkManager? {
    return try {
      WorkManager.getInstance(context.applicationContext)
    } catch (_: IllegalStateException) {
      null
    }
  }
}
