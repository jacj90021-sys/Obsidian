package com.example.engine.adblock

import com.example.data.BrowserDao
import com.example.data.FilterListEntity
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class EngineLoadOutcome {
  LOADED_DOWNLOADED_LISTS,
  BASELINE_FALLBACK,
  DISABLED_ALL,
  NATIVE_UNAVAILABLE,
}

enum class ListSyncStatus {
  UPDATED,
  UNCHANGED,
  SKIPPED_FRESH,
  FAILED,
}

data class ListSyncItemResult(
  val listId: String,
  val status: ListSyncStatus,
  val ruleCount: Int = 0,
  val sizeBytes: Long = 0L,
  val error: String? = null,
  val retryable: Boolean = false,
)

sealed class SyncOutcome {
  data object SkippedConcurrent : SyncOutcome()

  data object NoEnabledLists : SyncOutcome()

  data class Completed(
    val results: List<ListSyncItemResult>,
    val engineReloaded: Boolean,
    val loadedFromDownloadedLists: Boolean,
  ) : SyncOutcome() {
    val hasRetryableFailure: Boolean
      get() = results.any { it.status == ListSyncStatus.FAILED && it.retryable }

    val allFailed: Boolean
      get() = results.isNotEmpty() && results.all { it.status == ListSyncStatus.FAILED }
  }
}

data class FilterListSyncProgress(
  val isRefreshing: Boolean = false,
  val activeListId: String? = null,
  val completedCount: Int = 0,
  val totalCount: Int = 0,
  val lastOutcome: SyncOutcome? = null,
  val lastCompletedAt: Long? = null,
)

/**
 * Production coordinator for filter-list persistence, HTTPS updates, validation, atomic storage,
 * and zero-downtime reloading of [AdBlockRuntime].
 *
 * Baseline migration policy:
 * - [BaselineFilterRules] remains an explicit initial-install fallback until at least one real
 *   enabled filter list has been downloaded and validated locally.
 * - Once one or more enabled real filter lists are stored locally, [AdBlockRuntime] loads **only**
 *   those real downloaded lists (never mixing test fixture rules into production lists).
 * - If all lists are disabled by configuration, [AdBlockRuntime] is cleanly shut down.
 * - On any download, validation, or reload failure, last known-good stored lists and any active
 *   native engine remain completely intact.
 */
class FilterListManager(
  private val dao: BrowserDao,
  private val storage: FilterListStorage,
  private val adBlockRuntime: AdBlockRuntime,
  private val transport: FilterListTransport = HttpsFilterListTransport(),
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val minRefreshIntervalMs: Long = DEFAULT_MIN_REFRESH_INTERVAL_MS,
  private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
  private val syncMutex = Mutex()
  private val configMutex = Mutex()
  private val engineReloadMutex = Mutex()

  private val _syncProgress = MutableStateFlow(FilterListSyncProgress())
  val syncProgress: StateFlow<FilterListSyncProgress> = _syncProgress.asStateFlow()

  val filterLists: Flow<List<FilterListEntity>> = dao.observeFilterLists()

  suspend fun ensureCatalogSeeded() =
    withContext(ioDispatcher) {
      configMutex.withLock {
        dao.insertFilterListsIfMissing(DefaultFilterLists.toInitialEntities())
      }
    }

  suspend fun getFilterLists(): List<FilterListEntity> =
    withContext(ioDispatcher) {
      ensureCatalogSeeded()
      dao.getFilterLists()
    }

  suspend fun setListEnabled(id: String, enabled: Boolean): EngineLoadOutcome =
    withContext(ioDispatcher) {
      ensureCatalogSeeded()
      configMutex.withLock {
        val existing = dao.getFilterListById(id) ?: return@withLock
        val updatedStatus =
          if (!enabled) {
            FilterListEntity.STATUS_DISABLED
          } else if (storage.readValidated(id) != null) {
            FilterListEntity.STATUS_READY
          } else {
            FilterListEntity.STATUS_PENDING
          }
        dao.upsertFilterList(existing.copy(enabled = enabled, downloadStatus = updatedStatus))
      }
      loadEngineFromStoredLists()
    }

  /**
   * Loads active [AdBlockRuntime] rules from locally stored validated lists, or preserves/applies
   * the documented [BaselineFilterRules] fallback when no downloaded lists exist yet.
   */
  suspend fun loadEngineFromStoredLists(): EngineLoadOutcome =
    withContext(ioDispatcher) {
      ensureCatalogSeeded()
      engineReloadMutex.withLock {
        val allLists = dao.getFilterLists()
        val enabledLists = allLists.filter { it.enabled }

        if (enabledLists.isEmpty()) {
          adBlockRuntime.shutdown()
          return@withLock EngineLoadOutcome.DISABLED_ALL
        }

        val storedContents = loadValidatedStoredContents(enabledLists)
        val combined = FilterListCombiner.combine(storedContents)
        if (combined != null) {
          val loaded =
            adBlockRuntime.tryReinitialize(
              rulesText = combined.combinedText,
              source = EngineRuleSource.DOWNLOADED_LISTS,
              listIds = combined.listIds,
            )
          return@withLock if (loaded) {
            EngineLoadOutcome.LOADED_DOWNLOADED_LISTS
          } else {
            EngineLoadOutcome.NATIVE_UNAVAILABLE
          }
        }

        val fallbackReady =
          when {
            adBlockRuntime.isInitialized &&
              adBlockRuntime.activeRuleSource == EngineRuleSource.BASELINE_FALLBACK -> true
            !AdBlockBridge.isLibraryLoaded && adBlockRuntime.lastInitError is UnsatisfiedLinkError -> false
            else ->
              adBlockRuntime.tryReinitialize(
                rulesText = BaselineFilterRules.RULES,
                source = EngineRuleSource.BASELINE_FALLBACK,
              )
          }
        if (fallbackReady) {
          EngineLoadOutcome.BASELINE_FALLBACK
        } else {
          EngineLoadOutcome.NATIVE_UNAVAILABLE
        }
      }
    }

  /**
   * Synchronizes all enabled filter lists from their configured HTTPS URLs.
   * Prevents duplicate concurrent sync runs via non-blocking [Mutex.tryLock], and preserves
   * concurrent user enable/disable configuration changes across awaits.
   */
  suspend fun syncEnabledLists(force: Boolean = false): SyncOutcome {
    if (!syncMutex.tryLock()) {
      return SyncOutcome.SkippedConcurrent
    }
    var finalOutcome: SyncOutcome? = null
    try {
      return withContext(ioDispatcher) {
        ensureCatalogSeeded()
        val initialLists = dao.getFilterLists()
        val enabledLists = initialLists.filter { it.enabled }
        if (enabledLists.isEmpty()) {
          engineReloadMutex.withLock { adBlockRuntime.shutdown() }
          finalOutcome = SyncOutcome.NoEnabledLists
          return@withContext SyncOutcome.NoEnabledLists
        }

        _syncProgress.value =
          FilterListSyncProgress(
            isRefreshing = true,
            activeListId = enabledLists.firstOrNull()?.id,
            completedCount = 0,
            totalCount = enabledLists.size,
            lastOutcome = _syncProgress.value.lastOutcome,
            lastCompletedAt = _syncProgress.value.lastCompletedAt,
          )

        val itemResults = mutableListOf<ListSyncItemResult>()
        var anyContentChanged = false

        enabledLists.forEachIndexed { index, initialItem ->
          val item = configMutex.withLock { dao.getFilterListById(initialItem.id) } ?: initialItem
          val now = clockMillis()
          val storedValid = storage.readValidated(item.id)
          val isFresh =
            !force &&
              storedValid != null &&
              item.lastUpdatedAt != null &&
              minRefreshIntervalMs > 0L &&
              (now - item.lastUpdatedAt) < minRefreshIntervalMs

          if (isFresh) {
            itemResults.add(
              ListSyncItemResult(
                listId = item.id,
                status = ListSyncStatus.SKIPPED_FRESH,
                ruleCount = storedValid.ruleCount,
                sizeBytes = storedValid.sizeBytes,
              )
            )
            _syncProgress.value =
              _syncProgress.value.copy(
                activeListId = item.id,
                completedCount = index + 1,
              )
            return@forEachIndexed
          }

          _syncProgress.value =
            _syncProgress.value.copy(
              activeListId = item.id,
              completedCount = index,
            )

          configMutex.withLock {
            val latest = dao.getFilterListById(item.id) ?: item
            dao.upsertFilterList(
              latest.copy(
                downloadStatus = FilterListEntity.STATUS_DOWNLOADING,
                lastAttemptAt = now,
              )
            )
          }

          try {
            val ifNoneMatch = if (storedValid != null) item.etag else null
            val ifModified = if (storedValid != null) item.lastModifiedHeader else null
            when (
              val fetchResult =
                transport.fetch(
                  sourceUrl = item.sourceUrl,
                  ifNoneMatch = ifNoneMatch,
                  ifModifiedSince = ifModified,
                  maxBytes = FilterListValidator.MAX_LIST_SIZE_BYTES,
                )
            ) {
              is FilterListFetchResult.NotModified -> {
                if (storedValid != null) {
                  configMutex.withLock {
                    val latest = dao.getFilterListById(item.id) ?: item
                    dao.upsertFilterList(
                      latest.copy(
                        downloadStatus =
                          if (latest.enabled) FilterListEntity.STATUS_UNCHANGED
                          else FilterListEntity.STATUS_DISABLED,
                        lastUpdatedAt = now,
                        lastAttemptAt = now,
                        etag = fetchResult.etag ?: latest.etag,
                        lastModifiedHeader = fetchResult.lastModified ?: latest.lastModifiedHeader,
                        sizeBytes = storedValid.sizeBytes,
                        ruleCount = storedValid.ruleCount,
                        contentHash = storedValid.contentHash,
                        fileName = "${latest.id}.txt",
                        lastError = null,
                      )
                    )
                  }
                  itemResults.add(
                    ListSyncItemResult(
                      listId = item.id,
                      status = ListSyncStatus.UNCHANGED,
                      ruleCount = storedValid.ruleCount,
                      sizeBytes = storedValid.sizeBytes,
                    )
                  )
                } else {
                  val reason = "Server returned 304 Not Modified but local file is missing."
                  configMutex.withLock {
                    val latest = dao.getFilterListById(item.id) ?: item
                    dao.upsertFilterList(
                      latest.copy(
                        downloadStatus = FilterListEntity.STATUS_FAILED,
                        lastAttemptAt = now,
                        lastError = reason,
                      )
                    )
                  }
                  itemResults.add(
                    ListSyncItemResult(
                      listId = item.id,
                      status = ListSyncStatus.FAILED,
                      error = reason,
                      retryable = true,
                    )
                  )
                }
              }

              is FilterListFetchResult.Downloaded -> {
                when (val validation = FilterListValidator.validate(fetchResult.bytes)) {
                  is FilterListValidationResult.Invalid -> {
                    configMutex.withLock {
                      val latest = dao.getFilterListById(item.id) ?: item
                      dao.upsertFilterList(
                        latest.copy(
                          downloadStatus = FilterListEntity.STATUS_FAILED,
                          lastAttemptAt = now,
                          lastError = validation.reason,
                        )
                      )
                    }
                    itemResults.add(
                      ListSyncItemResult(
                        listId = item.id,
                        status = ListSyncStatus.FAILED,
                        error = validation.reason,
                        retryable = false,
                      )
                    )
                  }

                  is FilterListValidationResult.Valid -> {
                    val valid = validation.list
                    if (valid.contentHash == item.contentHash && storedValid != null) {
                      configMutex.withLock {
                        val latest = dao.getFilterListById(item.id) ?: item
                        dao.upsertFilterList(
                          latest.copy(
                            downloadStatus =
                              if (latest.enabled) FilterListEntity.STATUS_UNCHANGED
                              else FilterListEntity.STATUS_DISABLED,
                            lastUpdatedAt = now,
                            lastAttemptAt = now,
                            etag = fetchResult.etag ?: latest.etag,
                            lastModifiedHeader = fetchResult.lastModified ?: latest.lastModifiedHeader,
                            sizeBytes = valid.sizeBytes,
                            ruleCount = valid.ruleCount,
                            contentHash = valid.contentHash,
                            fileName = "${latest.id}.txt",
                            lastError = null,
                          )
                        )
                      }
                      itemResults.add(
                        ListSyncItemResult(
                          listId = item.id,
                          status = ListSyncStatus.UNCHANGED,
                          ruleCount = valid.ruleCount,
                          sizeBytes = valid.sizeBytes,
                        )
                      )
                    } else {
                      storage.writeAtomic(item.id, fetchResult.bytes)
                      configMutex.withLock {
                        val latest = dao.getFilterListById(item.id) ?: item
                        dao.upsertFilterList(
                          latest.copy(
                            downloadStatus =
                              if (latest.enabled) FilterListEntity.STATUS_READY
                              else FilterListEntity.STATUS_DISABLED,
                            lastUpdatedAt = now,
                            lastAttemptAt = now,
                            contentHash = valid.contentHash,
                            sizeBytes = valid.sizeBytes,
                            ruleCount = valid.ruleCount,
                            etag = fetchResult.etag,
                            lastModifiedHeader = fetchResult.lastModified,
                            fileName = "${latest.id}.txt",
                            lastError = null,
                          )
                        )
                      }
                      anyContentChanged = true
                      itemResults.add(
                        ListSyncItemResult(
                          listId = item.id,
                          status = ListSyncStatus.UPDATED,
                          ruleCount = valid.ruleCount,
                          sizeBytes = valid.sizeBytes,
                        )
                      )
                    }
                  }
                }
              }

              is FilterListFetchResult.Failed -> {
                configMutex.withLock {
                  val latest = dao.getFilterListById(item.id) ?: item
                  dao.upsertFilterList(
                    latest.copy(
                      downloadStatus = FilterListEntity.STATUS_FAILED,
                      lastAttemptAt = now,
                      lastError = fetchResult.reason,
                    )
                  )
                }
                itemResults.add(
                  ListSyncItemResult(
                    listId = item.id,
                    status = ListSyncStatus.FAILED,
                    error = fetchResult.reason,
                    retryable = fetchResult.retryable,
                  )
                )
              }
            }
          } catch (ce: CancellationException) {
            withContext(NonCancellable) {
              configMutex.withLock {
                val latest = dao.getFilterListById(item.id)
                if (latest != null && latest.downloadStatus == FilterListEntity.STATUS_DOWNLOADING) {
                  val restoredStatus =
                    when {
                      !latest.enabled -> FilterListEntity.STATUS_DISABLED
                      storage.readValidated(latest.id) != null -> FilterListEntity.STATUS_READY
                      else -> FilterListEntity.STATUS_PENDING
                    }
                  dao.upsertFilterList(
                    latest.copy(
                      downloadStatus = restoredStatus,
                      lastAttemptAt = now,
                    )
                  )
                }
              }
            }
            throw ce
          }

          _syncProgress.value =
            _syncProgress.value.copy(
              activeListId = item.id,
              completedCount = index + 1,
            )
        }

        val engineReloaded =
          engineReloadMutex.withLock {
            val currentEnabled = dao.getFilterLists().filter { it.enabled }
            if (currentEnabled.isEmpty()) {
              adBlockRuntime.shutdown()
              false
            } else {
              val storedContents = loadValidatedStoredContents(currentEnabled)
              val combined = FilterListCombiner.combine(storedContents)
              val needsReload =
                combined != null &&
                  (anyContentChanged ||
                    adBlockRuntime.activeRuleSource != EngineRuleSource.DOWNLOADED_LISTS ||
                    adBlockRuntime.activeListIds != combined.listIds)

              if (needsReload) {
                adBlockRuntime.tryReinitialize(
                  rulesText = combined!!.combinedText,
                  source = EngineRuleSource.DOWNLOADED_LISTS,
                  listIds = combined.listIds,
                )
              } else {
                false
              }
            }
          }

        val completed =
          SyncOutcome.Completed(
            results = itemResults,
            engineReloaded = engineReloaded,
            loadedFromDownloadedLists =
              adBlockRuntime.activeRuleSource == EngineRuleSource.DOWNLOADED_LISTS &&
                adBlockRuntime.isInitialized,
          )
        finalOutcome = completed
        completed
      }
    } finally {
      _syncProgress.value =
        FilterListSyncProgress(
          isRefreshing = false,
          activeListId = null,
          completedCount = _syncProgress.value.completedCount,
          totalCount = _syncProgress.value.totalCount,
          lastOutcome = finalOutcome ?: _syncProgress.value.lastOutcome,
          lastCompletedAt = if (finalOutcome != null) clockMillis() else _syncProgress.value.lastCompletedAt,
        )
      syncMutex.unlock()
    }
  }

  private fun loadValidatedStoredContents(
    enabledLists: List<FilterListEntity>
  ): List<StoredFilterListContent> {
    val result = mutableListOf<StoredFilterListContent>()
    for (item in enabledLists) {
      val validated = storage.readValidated(item.id) ?: continue
      result.add(
        StoredFilterListContent(
          id = item.id,
          text = validated.text,
          ruleCount = validated.ruleCount,
        )
      )
    }
    return result
  }

  companion object {
    val DEFAULT_MIN_REFRESH_INTERVAL_MS: Long = TimeUnit.HOURS.toMillis(24)
  }
}
