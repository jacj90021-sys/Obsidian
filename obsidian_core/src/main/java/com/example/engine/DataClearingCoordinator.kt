package com.example.engine

import android.content.Context
import com.example.data.BrowserRepository
import com.example.data.CategoryClearOutcome
import com.example.data.DataClearCategory
import com.example.data.DataClearResult
import com.example.data.DataClearTrigger
import com.example.data.DataClearingPresets
import com.example.data.WebDataClearOutcome
import com.example.data.WebDataClearRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class DataClearingCoordinator(
  private val context: Context,
  private val repository: BrowserRepository,
  private val engineController: BrowserEngineController,
  private val clearingBackend: DataClearingBackend = AndroidDataClearingBackend(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val clearingMutex = Mutex()

  private val _isClearing = MutableStateFlow(false)
  val isClearing: StateFlow<Boolean> = _isClearing.asStateFlow()

  private val _lastResult = MutableStateFlow<DataClearResult?>(null)
  val lastResult: StateFlow<DataClearResult?> = _lastResult.asStateFlow()

  private val _clearingEvents = MutableSharedFlow<DataClearResult>(extraBufferCapacity = 8)
  val clearingEvents: SharedFlow<DataClearResult> = _clearingEvents.asSharedFlow()

  suspend fun clear(
    categories: Set<DataClearCategory>,
    trigger: DataClearTrigger,
    onBeforeClear: (Set<DataClearCategory>) -> Unit = {},
  ): DataClearResult {
    val sanitizedCategories =
      if (
        trigger == DataClearTrigger.AUTOMATIC_APP_EXIT ||
          trigger == DataClearTrigger.AUTOMATIC_BACKGROUND ||
          trigger == DataClearTrigger.AUTOMATIC_SCREEN_OFF
      ) {
        DataClearingPresets.sanitizeAutomaticCategories(categories)
      } else {
        categories.toSet()
      }

    if (sanitizedCategories.isEmpty()) {
      val emptyResult =
        DataClearResult(
          trigger = trigger,
          requestedCategories = emptySet(),
          outcomes = emptyList(),
        )
      _lastResult.value = emptyResult
      _clearingEvents.tryEmit(emptyResult)
      return emptyResult
    }

    return clearingMutex.withLock {
      _isClearing.value = true
      engineController.setDataClearingInProgress(true)
      try {
        onBeforeClear(sanitizedCategories)
        val outcomesByCategory = linkedMapOf<DataClearCategory, CategoryClearOutcome>()

        val webRequest = WebDataClearRequest.fromCategories(sanitizedCategories)
        val hasWebCategory =
          webRequest.closeTabs ||
            webRequest.clearCookiesAndSiteAuth ||
            webRequest.clearSiteStorage ||
            webRequest.clearCache ||
            webRequest.clearBrowsingHistory ||
            webRequest.clearPrivateSession

        val webOutcome =
          if (hasWebCategory) {
            try {
              engineController.clearWebData(context, webRequest)
            } catch (ce: CancellationException) {
              throw ce
            } catch (t: Throwable) {
              val msg = t.message ?: t::class.java.simpleName
              val failedWeb = buildMap {
                if (webRequest.closeTabs) put(DataClearCategory.OPEN_TABS, msg)
                if (webRequest.clearCookiesAndSiteAuth) {
                  put(DataClearCategory.COOKIES_AND_SITE_AUTH, msg)
                }
                if (webRequest.clearSiteStorage) put(DataClearCategory.SITE_STORAGE, msg)
                if (webRequest.clearCache) put(DataClearCategory.CACHE, msg)
                if (webRequest.clearBrowsingHistory) put(DataClearCategory.BROWSING_HISTORY, msg)
                if (webRequest.clearPrivateSession) put(DataClearCategory.PRIVATE_SESSION, msg)
              }
              WebDataClearOutcome(failures = failedWeb)
            }
          } else {
            WebDataClearOutcome()
          }

        if (DataClearCategory.OPEN_TABS in sanitizedCategories) {
          val engineError = webOutcome.failures[DataClearCategory.OPEN_TABS]
          val roomOutcome =
            runClearingStep(DataClearCategory.OPEN_TABS, preFailure = engineError) {
              withContext(ioDispatcher) { repository.clearSavedTabs() }
            }
          outcomesByCategory[DataClearCategory.OPEN_TABS] = roomOutcome
        }

        if (DataClearCategory.COOKIES_AND_SITE_AUTH in sanitizedCategories) {
          val error = webOutcome.failures[DataClearCategory.COOKIES_AND_SITE_AUTH]
          outcomesByCategory[DataClearCategory.COOKIES_AND_SITE_AUTH] =
            CategoryClearOutcome(
              category = DataClearCategory.COOKIES_AND_SITE_AUTH,
              succeeded = error == null && DataClearCategory.COOKIES_AND_SITE_AUTH in webOutcome.clearedCategories,
              message = error,
            )
        }

        if (DataClearCategory.SITE_STORAGE in sanitizedCategories) {
          val error = webOutcome.failures[DataClearCategory.SITE_STORAGE]
          outcomesByCategory[DataClearCategory.SITE_STORAGE] =
            CategoryClearOutcome(
              category = DataClearCategory.SITE_STORAGE,
              succeeded = error == null && DataClearCategory.SITE_STORAGE in webOutcome.clearedCategories,
              message = error,
            )
        }

        if (DataClearCategory.CACHE in sanitizedCategories) {
          val error = webOutcome.failures[DataClearCategory.CACHE]
          outcomesByCategory[DataClearCategory.CACHE] =
            CategoryClearOutcome(
              category = DataClearCategory.CACHE,
              succeeded = error == null && DataClearCategory.CACHE in webOutcome.clearedCategories,
              message = error,
            )
        }

        if (DataClearCategory.BROWSING_HISTORY in sanitizedCategories) {
          val engineError = webOutcome.failures[DataClearCategory.BROWSING_HISTORY]
          val roomOutcome =
            runClearingStep(DataClearCategory.BROWSING_HISTORY, preFailure = engineError) {
              withContext(ioDispatcher) { repository.clearHistory() }
            }
          outcomesByCategory[DataClearCategory.BROWSING_HISTORY] = roomOutcome
        }

        if (DataClearCategory.PRIVATE_SESSION in sanitizedCategories) {
          val error = webOutcome.failures[DataClearCategory.PRIVATE_SESSION]
          outcomesByCategory[DataClearCategory.PRIVATE_SESSION] =
            CategoryClearOutcome(
              category = DataClearCategory.PRIVATE_SESSION,
              succeeded = error == null && DataClearCategory.PRIVATE_SESSION in webOutcome.clearedCategories,
              message = error,
            )
        }

        // Delete downloaded files BEFORE removing Room download metadata so localUri &
        // systemDownloadId remain available during file deletion.
        if (DataClearCategory.DOWNLOADED_FILES in sanitizedCategories) {
          val filesOutcome =
            runClearingStep(DataClearCategory.DOWNLOADED_FILES) {
              val downloads = withContext(ioDispatcher) { repository.getDownloadsSnapshot() }
              clearingBackend.clearDownloadedFiles(context, downloads)
            }
          outcomesByCategory[DataClearCategory.DOWNLOADED_FILES] = filesOutcome
        }

        if (DataClearCategory.DOWNLOAD_RECORDS in sanitizedCategories) {
          val recordsOutcome =
            runClearingStep(DataClearCategory.DOWNLOAD_RECORDS) {
              withContext(ioDispatcher) { repository.clearDownloads() }
            }
          outcomesByCategory[DataClearCategory.DOWNLOAD_RECORDS] = recordsOutcome
        }

        val orderedOutcomes =
          DataClearCategory.entries.mapNotNull { category -> outcomesByCategory[category] }
        val result =
          DataClearResult(
            trigger = trigger,
            requestedCategories = sanitizedCategories,
            outcomes = orderedOutcomes,
          )

        if (
          result.succeededCategories.isNotEmpty() &&
            (trigger == DataClearTrigger.FIRE_BUTTON ||
              trigger == DataClearTrigger.AUTOMATIC_APP_EXIT ||
              trigger == DataClearTrigger.AUTOMATIC_BACKGROUND ||
              trigger == DataClearTrigger.AUTOMATIC_SCREEN_OFF)
        ) {
          try {
            withContext(ioDispatcher) { repository.setAppUsedSinceLastClear(false) }
          } catch (_: Throwable) {
            // Non-fatal lifecycle tracking update.
          }
        }

        _lastResult.value = result
        _clearingEvents.tryEmit(result)
        result
      } finally {
        engineController.setDataClearingInProgress(false)
        _isClearing.value = false
      }
    }
  }

  suspend fun clearIoForTaskRemoval(categories: Set<DataClearCategory>): Set<DataClearCategory> {
    val sanitizedCategories = DataClearingPresets.sanitizeAutomaticCategories(categories)
    if (sanitizedCategories.isEmpty()) return emptySet()
    val cleared = linkedSetOf<DataClearCategory>()
    withContext(ioDispatcher) {
      if (DataClearCategory.OPEN_TABS in sanitizedCategories) {
        runCatching { repository.clearSavedTabs() }.onSuccess { cleared += DataClearCategory.OPEN_TABS }
      }
      if (DataClearCategory.BROWSING_HISTORY in sanitizedCategories) {
        runCatching { repository.clearHistory() }.onSuccess { cleared += DataClearCategory.BROWSING_HISTORY }
      }
      if (DataClearCategory.SITE_STORAGE in sanitizedCategories) {
        runCatching { clearingBackend.clearSiteStorageFilesOnly(context) }
          .onSuccess { cleared += DataClearCategory.SITE_STORAGE }
      }
      if (DataClearCategory.CACHE in sanitizedCategories) {
        runCatching { clearingBackend.clearAppAndWebCache(context) }
          .onSuccess { cleared += DataClearCategory.CACHE }
      }
      if (DataClearCategory.DOWNLOAD_RECORDS in sanitizedCategories) {
        runCatching { repository.clearDownloads() }
          .onSuccess { cleared += DataClearCategory.DOWNLOAD_RECORDS }
      }
      if (DataClearCategory.COOKIES_AND_SITE_AUTH in sanitizedCategories) {
        cleared += DataClearCategory.COOKIES_AND_SITE_AUTH
      }
      if (DataClearCategory.PRIVATE_SESSION in sanitizedCategories) {
        cleared += DataClearCategory.PRIVATE_SESSION
      }
      runCatching { repository.setAppUsedSinceLastClear(false) }
    }
    return cleared
  }

  fun clearMainWebForTaskRemoval(categories: Set<DataClearCategory>) {
    val sanitizedCategories = DataClearingPresets.sanitizeAutomaticCategories(categories)
    if (sanitizedCategories.isEmpty()) return
    val webRequest = WebDataClearRequest.fromCategories(sanitizedCategories)
    engineController.setDataClearingInProgress(true)
    try {
      runCatching { engineController.prepareDataClearing(webRequest) }
      runCatching { clearingBackend.clearCookiesAndSiteStorageOnMainSync(context, webRequest) }
    } finally {
      engineController.setDataClearingInProgress(false)
    }
  }

  private suspend inline fun runClearingStep(
    category: DataClearCategory,
    preFailure: String? = null,
    block: suspend () -> Unit,
  ): CategoryClearOutcome {
    if (preFailure != null) {
      return CategoryClearOutcome(category = category, succeeded = false, message = preFailure)
    }
    return try {
      block()
      CategoryClearOutcome(category = category, succeeded = true)
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      CategoryClearOutcome(
        category = category,
        succeeded = false,
        message = t.message ?: t::class.java.simpleName,
      )
    }
  }
}
