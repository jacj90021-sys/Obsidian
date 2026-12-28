package com.example.engine

import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lightweight task-watcher service that allows Obsidian to detect when the user removes
 * the browser task from Recents (swipe-to-close) and clear configured data immediately
 * on exit rather than deferring cleanup until the next app launch.
 */
class TaskRemovalWatcherService : Service() {

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

  override fun onTaskRemoved(rootIntent: Intent?) {
    val host = applicationContext as? ObsidianDataClearingHost
    if (host != null && host.isDataClearingInitialized) {
      val manager = host.automaticDataClearingManager
      val categoriesToClear =
        runBlocking(Dispatchers.IO) {
          withTimeoutOrNull(CHECK_TIMEOUT_MS) {
            manager.resolveTaskRemovalCategories()
          }
        }.orEmpty()
      if (categoriesToClear.isNotEmpty()) {
        manager.clearWebStateOnMainForTaskRemoval(categoriesToClear)
        runBlocking(Dispatchers.IO) {
          withTimeoutOrNull(EXIT_CLEAR_TIMEOUT_MS) {
            manager.clearDatabaseAndFilesForTaskRemoval(categoriesToClear)
          }
        }
      }
    }
    stopSelf()
    super.onTaskRemoved(rootIntent)
  }

  companion object {
    private const val CHECK_TIMEOUT_MS = 500L
    private const val EXIT_CLEAR_TIMEOUT_MS = 1_500L
  }
}
