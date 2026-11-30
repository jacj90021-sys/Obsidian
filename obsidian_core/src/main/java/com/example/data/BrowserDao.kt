package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface BrowserDao {
  // Shortcuts
  @Query("SELECT * FROM shortcuts ORDER BY sortOrder ASC, id ASC")
  fun observeShortcuts(): Flow<List<ShortcutEntity>>

  @Query("SELECT COUNT(*) FROM shortcuts")
  suspend fun countShortcuts(): Int

  @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM shortcuts")
  suspend fun maxShortcutOrder(): Int

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertShortcuts(items: List<ShortcutEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertShortcut(item: ShortcutEntity)

  @Query("DELETE FROM shortcuts WHERE id = :id")
  suspend fun deleteShortcutById(id: Long)

  // Bookmarks
  @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
  fun observeBookmarks(): Flow<List<BookmarkEntity>>

  @Query("SELECT * FROM bookmarks WHERE url = :url LIMIT 1")
  suspend fun findBookmarkByUrl(url: String): BookmarkEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertBookmark(bookmark: BookmarkEntity)

  @Query("DELETE FROM bookmarks WHERE id = :id")
  suspend fun deleteBookmarkById(id: Long)

  @Query("DELETE FROM bookmarks WHERE url = :url")
  suspend fun deleteBookmarkByUrl(url: String)

  // History
  @Query("SELECT * FROM history ORDER BY visitedAt DESC LIMIT 500")
  fun observeHistory(): Flow<List<HistoryEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertHistory(entry: HistoryEntity)

  @Query("DELETE FROM history WHERE id = :id")
  suspend fun deleteHistoryById(id: Long)

  @Query("DELETE FROM history")
  suspend fun clearHistory()

  // Downloads
  @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
  fun observeDownloads(): Flow<List<DownloadEntity>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertDownload(download: DownloadEntity): Long

  @Query("UPDATE downloads SET status = :status, totalBytes = :totalBytes, localUri = :localUri WHERE systemDownloadId = :systemDownloadId")
  suspend fun updateDownloadStatus(
    systemDownloadId: Long,
    status: String,
    totalBytes: Long,
    localUri: String?,
  )

  @Query("DELETE FROM downloads WHERE id = :id")
  suspend fun deleteDownloadById(id: Long)

  @Query("DELETE FROM downloads")
  suspend fun clearDownloads()

  // Tabs
  @Query("SELECT * FROM saved_tabs ORDER BY sortOrder ASC")
  suspend fun getSavedTabs(): List<SavedTabEntity>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTab(tab: SavedTabEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertTabs(tabs: List<SavedTabEntity>)

  @Query("DELETE FROM saved_tabs WHERE id = :id")
  suspend fun deleteTabById(id: String)

  @Query("DELETE FROM saved_tabs")
  suspend fun clearTabs()

  // Filter lists
  @Query("SELECT * FROM filter_lists ORDER BY sortOrder ASC, id ASC")
  fun observeFilterLists(): Flow<List<FilterListEntity>>

  @Query("SELECT * FROM filter_lists ORDER BY sortOrder ASC, id ASC")
  suspend fun getFilterLists(): List<FilterListEntity>

  @Query("SELECT * FROM filter_lists WHERE id = :id LIMIT 1")
  suspend fun getFilterListById(id: String): FilterListEntity?

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertFilterListsIfMissing(lists: List<FilterListEntity>)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertFilterList(list: FilterListEntity)

  @Query("UPDATE filter_lists SET enabled = :enabled WHERE id = :id")
  suspend fun updateFilterListEnabled(id: String, enabled: Boolean)

  // Site protection policies
  @Query("SELECT * FROM site_protection_policies ORDER BY hostname ASC")
  fun observeSiteProtectionPolicies(): Flow<List<SiteProtectionPolicyEntity>>

  @Query("SELECT * FROM site_protection_policies ORDER BY hostname ASC")
  suspend fun getSiteProtectionPolicies(): List<SiteProtectionPolicyEntity>

  @Query("SELECT * FROM site_protection_policies WHERE hostname = :hostname LIMIT 1")
  suspend fun getSiteProtectionPolicy(hostname: String): SiteProtectionPolicyEntity?

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertSiteProtectionPolicy(policy: SiteProtectionPolicyEntity)

  @Query("DELETE FROM site_protection_policies WHERE hostname = :hostname")
  suspend fun deleteSiteProtectionPolicy(hostname: String)

  @Query("DELETE FROM site_protection_policies")
  suspend fun clearSiteProtectionPolicies()
}
