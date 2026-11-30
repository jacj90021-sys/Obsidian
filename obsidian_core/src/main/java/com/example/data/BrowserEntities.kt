package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "shortcuts")
data class ShortcutEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val title: String,
  val url: String,
  val brandKey: String,
  val sortOrder: Int,
  val isDefault: Boolean = false,
)

@Entity(tableName = "bookmarks")
data class BookmarkEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val title: String,
  val url: String,
  val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "history")
data class HistoryEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val title: String,
  val url: String,
  val visitedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "downloads")
data class DownloadEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val systemDownloadId: Long,
  val fileName: String,
  val url: String,
  val mimeType: String,
  val totalBytes: Long = -1L,
  val status: String = STATUS_RUNNING,
  val localUri: String? = null,
  val createdAt: Long = System.currentTimeMillis(),
) {
  companion object {
    const val STATUS_RUNNING = "RUNNING"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_FAILED = "FAILED"
  }
}

@Entity(tableName = "saved_tabs")
data class SavedTabEntity(
  @PrimaryKey val id: String,
  val title: String,
  val url: String?,
  val isActive: Boolean,
  val sortOrder: Int,
  val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "filter_lists")
data class FilterListEntity(
  @PrimaryKey val id: String,
  val displayName: String,
  val sourceUrl: String,
  val license: String,
  val attribution: String,
  val enabled: Boolean = true,
  val downloadStatus: String = STATUS_PENDING,
  val lastUpdatedAt: Long? = null,
  val lastAttemptAt: Long? = null,
  val contentHash: String? = null,
  val sizeBytes: Long = 0L,
  val ruleCount: Int = 0,
  val etag: String? = null,
  val lastModifiedHeader: String? = null,
  val fileName: String? = null,
  val lastError: String? = null,
  val sortOrder: Int = 0,
) {
  companion object {
    const val STATUS_PENDING = "PENDING"
    const val STATUS_DOWNLOADING = "DOWNLOADING"
    const val STATUS_READY = "READY"
    const val STATUS_UNCHANGED = "UNCHANGED"
    const val STATUS_FAILED = "FAILED"
    const val STATUS_DISABLED = "DISABLED"
  }
}

@Entity(tableName = "site_protection_policies")
data class SiteProtectionPolicyEntity(
  @PrimaryKey val hostname: String,
  val protectionEnabled: Boolean = false,
  val thirdPartyCookiesAllowed: Boolean = false,
  val fingerprintMode: String = FINGERPRINT_MODE_DEFAULT,
  val updatedAt: Long = System.currentTimeMillis(),
) {
  companion object {
    const val FINGERPRINT_MODE_DEFAULT = "DEFAULT"
    const val FINGERPRINT_MODE_DISABLED = "DISABLED"
    const val FINGERPRINT_MODE_STRICT = "STRICT"
  }
}
