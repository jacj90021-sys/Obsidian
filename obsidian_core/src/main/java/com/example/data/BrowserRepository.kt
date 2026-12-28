package com.example.data

import com.example.engine.adblock.AdBlockPolicy
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.SiteFingerprintOverride
import com.example.engine.security.WebRtcPolicy
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

class BrowserRepository(
  private val dao: BrowserDao,
  private val preferences: BrowserPreferences,
) {
  val shortcuts: Flow<List<ShortcutEntity>> = dao.observeShortcuts()
  val bookmarks: Flow<List<BookmarkEntity>> = dao.observeBookmarks()
  val history: Flow<List<HistoryEntity>> = dao.observeHistory()
  val downloads: Flow<List<DownloadEntity>> = dao.observeDownloads()
  val settings: Flow<BrowserSettings> = preferences.settingsFlow
  val siteProtectionPolicies: Flow<List<SiteProtectionPolicyEntity>> =
    dao.observeSiteProtectionPolicies()

  suspend fun ensureDefaultShortcuts() {
    val currentSettings = preferences.settingsFlow.first()
    if (!currentSettings.hasSeededShortcuts && dao.countShortcuts() == 0) {
      dao.insertShortcuts(defaultShortcuts())
      preferences.markShortcutsSeeded()
    }
  }

  suspend fun addShortcut(title: String, url: String) {
    val nextOrder = dao.maxShortcutOrder() + 1
    dao.insertShortcut(
      ShortcutEntity(
        title = title.trim(),
        url = url.trim(),
        brandKey = "custom",
        sortOrder = nextOrder,
        isDefault = false,
      )
    )
  }

  suspend fun deleteShortcut(id: Long) {
    dao.deleteShortcutById(id)
  }

  suspend fun updateShortcut(id: Long, title: String, url: String): Boolean {
    val cleanTitle = title.trim()
    val cleanUrl = url.trim()
    if (cleanTitle.isBlank() || cleanUrl.isBlank()) return false
    val existing = dao.observeShortcuts().first().firstOrNull { it.id == id } ?: return false
    dao.insertShortcut(existing.copy(title = cleanTitle, url = cleanUrl))
    return true
  }

  suspend fun moveShortcut(id: Long, delta: Int): Int? {
    if (delta == 0) return null
    val current = dao.observeShortcuts().first().toMutableList()
    val fromIndex = current.indexOfFirst { it.id == id }
    if (fromIndex < 0) return null
    val toIndex = (fromIndex + delta).coerceIn(0, current.lastIndex)
    if (fromIndex == toIndex) return null
    val item = current.removeAt(fromIndex)
    current.add(toIndex, item)
    val reindexed = current.mapIndexed { index, shortcut -> shortcut.copy(sortOrder = index) }
    dao.insertShortcuts(reindexed)
    return toIndex
  }

  suspend fun reorderShortcut(fromIndex: Int, toIndex: Int): Boolean {
    val current = dao.observeShortcuts().first().toMutableList()
    if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) {
      return false
    }
    val item = current.removeAt(fromIndex)
    current.add(toIndex, item)
    val reindexed = current.mapIndexed { index, shortcut -> shortcut.copy(sortOrder = index) }
    dao.insertShortcuts(reindexed)
    return true
  }

  suspend fun setHomeShortcutPage(page: Int) = preferences.setHomeShortcutPage(page)

  suspend fun addQuickAccessShortcut(title: String, url: String) {
    val cleanTitle = title.trim()
    val cleanUrl = url.trim()
    if (cleanTitle.isBlank() || cleanUrl.isBlank()) return
    preferences.updateQuickAccessShortcuts { current ->
      current +
        QuickAccessShortcut(
          id = UUID.randomUUID().toString(),
          title = cleanTitle,
          target = cleanUrl,
          kind = QuickAccessKind.WEBSITE,
        )
    }
  }

  suspend fun deleteQuickAccessShortcut(id: String) {
    preferences.updateQuickAccessShortcuts { current ->
      current.filterNot { it.id == id }
    }
  }

  suspend fun moveQuickAccessShortcut(id: String, delta: Int): Int? {
    if (delta == 0) return null
    var movedTo: Int? = null
    preferences.updateQuickAccessShortcuts { current ->
      val mutable = current.toMutableList()
      val fromIndex = mutable.indexOfFirst { it.id == id }
      if (fromIndex < 0) return@updateQuickAccessShortcuts current
      val toIndex = (fromIndex + delta).coerceIn(0, mutable.lastIndex)
      if (fromIndex == toIndex) return@updateQuickAccessShortcuts current
      val item = mutable.removeAt(fromIndex)
      mutable.add(toIndex, item)
      movedTo = toIndex
      mutable
    }
    return movedTo
  }

  suspend fun toggleBookmark(title: String, url: String): Boolean {
    val existing = dao.findBookmarkByUrl(url)
    return if (existing != null) {
      dao.deleteBookmarkByUrl(url)
      false
    } else {
      dao.insertBookmark(BookmarkEntity(title = title.ifBlank { url }, url = url))
      true
    }
  }

  suspend fun addBookmark(title: String, url: String) {
    val existing = dao.findBookmarkByUrl(url)
    if (existing == null) {
      dao.insertBookmark(BookmarkEntity(title = title.ifBlank { url }, url = url))
    }
  }

  suspend fun deleteBookmark(id: Long) = dao.deleteBookmarkById(id)

  suspend fun recordHistory(title: String, url: String) {
    if (url.isBlank() || url == "about:blank") return
    dao.insertHistory(
      HistoryEntity(
        title = title.ifBlank { url },
        url = url,
        visitedAt = System.currentTimeMillis(),
      )
    )
  }

  suspend fun deleteHistoryItem(id: Long) = dao.deleteHistoryById(id)

  suspend fun clearHistory() = dao.clearHistory()

  suspend fun insertDownload(download: DownloadEntity): Long = dao.insertDownload(download)

  suspend fun updateDownloadStatus(
    systemDownloadId: Long,
    status: String,
    totalBytes: Long,
    localUri: String?,
  ) = dao.updateDownloadStatus(systemDownloadId, status, totalBytes, localUri)

  suspend fun deleteDownload(id: Long) = dao.deleteDownloadById(id)

  suspend fun clearDownloads() = dao.clearDownloads()

  suspend fun getSavedTabs(): List<SavedTabEntity> = dao.getSavedTabs()

  suspend fun clearSavedTabs() = dao.clearTabs()

  suspend fun getDownloadsSnapshot(): List<DownloadEntity> = dao.observeDownloads().first()

  suspend fun saveTabs(tabs: List<SavedTabEntity>) {
    dao.clearTabs()
    if (tabs.isNotEmpty()) {
      dao.upsertTabs(tabs)
    }
  }

  suspend fun setSearchEngine(engine: SearchEngine) = preferences.setSearchEngine(engine)

  suspend fun setJavaScriptEnabled(enabled: Boolean) = preferences.setJavaScriptEnabled(enabled)

  suspend fun setDarkWebContent(enabled: Boolean) = preferences.setDarkWebContent(enabled)

  suspend fun setBlockPopups(enabled: Boolean) = preferences.setBlockPopups(enabled)

  suspend fun setDesktopModeDefault(enabled: Boolean) = preferences.setDesktopModeDefault(enabled)

  suspend fun setAdBlockEnabled(enabled: Boolean) = preferences.setAdBlockEnabled(enabled)

  suspend fun setHttpsUpgradeMode(mode: HttpsUpgradeMode) = preferences.setHttpsUpgradeMode(mode)

  suspend fun setSafeBrowsingEnabled(enabled: Boolean) =
    preferences.setSafeBrowsingEnabled(enabled)

  suspend fun setWebRtcPolicy(policy: WebRtcPolicy) = preferences.setWebRtcPolicy(policy)

  suspend fun setWebSocketProtectionEnabled(enabled: Boolean) =
    preferences.setWebSocketProtectionEnabled(enabled)

  suspend fun setDnsTrackerProtectionEnabled(enabled: Boolean) =
    preferences.setDnsTrackerProtectionEnabled(enabled)

  suspend fun setFingerprintProtectionLevel(level: FingerprintProtectionLevel) =
    preferences.setFingerprintProtectionLevel(level)

  suspend fun setFingerprintCanvasEnabled(enabled: Boolean) =
    preferences.setFingerprintCanvasEnabled(enabled)

  suspend fun setFingerprintWebGlEnabled(enabled: Boolean) =
    preferences.setFingerprintWebGlEnabled(enabled)

  suspend fun setFingerprintAudioEnabled(enabled: Boolean) =
    preferences.setFingerprintAudioEnabled(enabled)

  suspend fun setFingerprintFontEnabled(enabled: Boolean) =
    preferences.setFingerprintFontEnabled(enabled)

  suspend fun setFingerprintNavigatorDeviceEnabled(enabled: Boolean) =
    preferences.setFingerprintNavigatorDeviceEnabled(enabled)

  suspend fun setFireClearCategories(categories: Set<DataClearCategory>) =
    preferences.setFireClearCategories(categories)

  suspend fun setAutoClearEnabled(enabled: Boolean) = preferences.setAutoClearEnabled(enabled)

  suspend fun setAutoClearCategories(categories: Set<DataClearCategory>) =
    preferences.setAutoClearCategories(categories)

  suspend fun setAutoClearWhen(option: DataClearWhenOption) =
    preferences.setAutoClearWhen(option)

  suspend fun setAutoClearScreenOff(option: DataClearScreenOffOption) =
    preferences.setAutoClearScreenOff(option)

  suspend fun isAppUsedSinceLastClear(): Boolean = preferences.isAppUsedSinceLastClear()

  suspend fun setAppUsedSinceLastClear(used: Boolean) = preferences.setAppUsedSinceLastClear(used)

  suspend fun getAppBackgroundedElapsedMs(): Long = preferences.getAppBackgroundedElapsedMs()

  suspend fun setAppBackgroundedElapsedMs(elapsedMs: Long?) =
    preferences.setAppBackgroundedElapsedMs(elapsedMs)

  suspend fun getAppScreenOffElapsedMs(): Long = preferences.getAppScreenOffElapsedMs()

  suspend fun setAppScreenOffElapsedMs(elapsedMs: Long?) =
    preferences.setAppScreenOffElapsedMs(elapsedMs)

  suspend fun getLastExecutedClearWorkerId(): String = preferences.getLastExecutedClearWorkerId()

  suspend fun setLastExecutedClearWorkerId(workerId: String) =
    preferences.setLastExecutedClearWorkerId(workerId)

  suspend fun setPendingAutoClearNotice(notice: String?) =
    preferences.setPendingAutoClearNotice(notice)

  suspend fun consumePendingAutoClearNotice(): String? =
    preferences.consumePendingAutoClearNotice()

  suspend fun getSiteProtectionPolicies(): List<SiteProtectionPolicyEntity> =
    dao.getSiteProtectionPolicies()

  private fun isRowDefault(entity: SiteProtectionPolicyEntity): Boolean =
    entity.protectionEnabled &&
      !entity.thirdPartyCookiesAllowed &&
      entity.fingerprintMode == SiteProtectionPolicyEntity.FINGERPRINT_MODE_DEFAULT

  /**
   * Persists or removes a per-site AdBlock exception after strictly normalizing [hostOrUrl].
   * When [protectionEnabled] is `true`, clears the AdBlock exception and deletes the row if all
   * other per-site privacy overrides are back at defaults; when `false`, stores the paused
   * exception in Room. Returns `null` if [hostOrUrl] is invalid, uses an unsupported scheme, or is
   * a bare public suffix.
   */
  suspend fun setSiteProtectionException(hostOrUrl: String, protectionEnabled: Boolean): String? {
    val normalized = AdBlockPolicy.normalizeTargetHost(hostOrUrl) ?: return null
    val existing = dao.getSiteProtectionPolicy(normalized)
    if (existing != null) {
      val updated =
        existing.copy(
          protectionEnabled = protectionEnabled,
          updatedAt = System.currentTimeMillis(),
        )
      if (isRowDefault(updated)) {
        dao.deleteSiteProtectionPolicy(normalized)
      } else {
        dao.upsertSiteProtectionPolicy(updated)
      }
    } else if (!protectionEnabled) {
      dao.upsertSiteProtectionPolicy(
        SiteProtectionPolicyEntity(
          hostname = normalized,
          protectionEnabled = false,
          thirdPartyCookiesAllowed = false,
          fingerprintMode = SiteProtectionPolicyEntity.FINGERPRINT_MODE_DEFAULT,
          updatedAt = System.currentTimeMillis(),
        )
      )
    }
    return normalized
  }

  suspend fun setSiteThirdPartyCookies(hostOrUrl: String, allowed: Boolean): String? {
    val normalized = AdBlockPolicy.normalizeTargetHost(hostOrUrl) ?: return null
    val existing = dao.getSiteProtectionPolicy(normalized)
    if (existing != null) {
      val updated =
        existing.copy(
          thirdPartyCookiesAllowed = allowed,
          updatedAt = System.currentTimeMillis(),
        )
      if (isRowDefault(updated)) {
        dao.deleteSiteProtectionPolicy(normalized)
      } else {
        dao.upsertSiteProtectionPolicy(updated)
      }
    } else if (allowed) {
      dao.upsertSiteProtectionPolicy(
        SiteProtectionPolicyEntity(
          hostname = normalized,
          protectionEnabled = true,
          thirdPartyCookiesAllowed = true,
          fingerprintMode = SiteProtectionPolicyEntity.FINGERPRINT_MODE_DEFAULT,
          updatedAt = System.currentTimeMillis(),
        )
      )
    }
    return normalized
  }

  suspend fun setSiteFingerprintOverride(
    hostOrUrl: String,
    override: SiteFingerprintOverride,
  ): String? {
    val normalized = AdBlockPolicy.normalizeTargetHost(hostOrUrl) ?: return null
    val existing = dao.getSiteProtectionPolicy(normalized)
    if (existing != null) {
      val updated =
        existing.copy(
          fingerprintMode = override.storageValue,
          updatedAt = System.currentTimeMillis(),
        )
      if (isRowDefault(updated)) {
        dao.deleteSiteProtectionPolicy(normalized)
      } else {
        dao.upsertSiteProtectionPolicy(updated)
      }
    } else if (override != SiteFingerprintOverride.DEFAULT) {
      dao.upsertSiteProtectionPolicy(
        SiteProtectionPolicyEntity(
          hostname = normalized,
          protectionEnabled = true,
          thirdPartyCookiesAllowed = false,
          fingerprintMode = override.storageValue,
          updatedAt = System.currentTimeMillis(),
        )
      )
    }
    return normalized
  }

  suspend fun removeSiteProtectionException(hostOrUrl: String): Boolean {
    val normalized = AdBlockPolicy.normalizeTargetHost(hostOrUrl) ?: return false
    val existing = dao.getSiteProtectionPolicy(normalized) ?: return true
    val updated =
      existing.copy(
        protectionEnabled = true,
        updatedAt = System.currentTimeMillis(),
      )
    if (isRowDefault(updated)) {
      dao.deleteSiteProtectionPolicy(normalized)
    } else {
      dao.upsertSiteProtectionPolicy(updated)
    }
    return true
  }

  suspend fun clearSiteProtectionExceptions() {
    val policies = dao.getSiteProtectionPolicies()
    val now = System.currentTimeMillis()
    policies.forEach { policy ->
      val updated = policy.copy(protectionEnabled = true, updatedAt = now)
      if (isRowDefault(updated)) {
        dao.deleteSiteProtectionPolicy(policy.hostname)
      } else if (!policy.protectionEnabled) {
        dao.upsertSiteProtectionPolicy(updated)
      }
    }
  }

  companion object {
    fun defaultShortcuts(): List<ShortcutEntity> =
      listOf(
        ShortcutEntity(
          title = "Google",
          url = "https://www.google.com",
          brandKey = "google",
          sortOrder = 0,
          isDefault = true,
        ),
        ShortcutEntity(
          title = "YouTube",
          url = "https://m.youtube.com",
          brandKey = "youtube",
          sortOrder = 1,
          isDefault = true,
        ),
        ShortcutEntity(
          title = "Wikipedia",
          url = "https://www.wikipedia.org",
          brandKey = "wikipedia",
          sortOrder = 2,
          isDefault = true,
        ),
        ShortcutEntity(
          title = "GitHub",
          url = "https://github.com",
          brandKey = "github",
          sortOrder = 3,
          isDefault = true,
        ),
        ShortcutEntity(
          title = "Amazon",
          url = "https://www.amazon.com",
          brandKey = "amazon",
          sortOrder = 4,
          isDefault = true,
        ),
        ShortcutEntity(
          title = "Reddit",
          url = "https://www.reddit.com",
          brandKey = "reddit",
          sortOrder = 5,
          isDefault = true,
        ),
        ShortcutEntity(
          title = "Maps",
          url = "https://maps.google.com",
          brandKey = "maps",
          sortOrder = 6,
          isDefault = true,
        ),
      )
  }
}
