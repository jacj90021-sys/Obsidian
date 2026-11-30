package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
  entities = [
    ShortcutEntity::class,
    BookmarkEntity::class,
    HistoryEntity::class,
    DownloadEntity::class,
    SavedTabEntity::class,
    FilterListEntity::class,
    SiteProtectionPolicyEntity::class,
  ],
  version = 5,
  exportSchema = false,
)
abstract class BrowserDatabase : RoomDatabase() {
  abstract fun browserDao(): BrowserDao

  companion object {
    @Volatile private var instance: BrowserDatabase? = null

    val MIGRATION_1_2: Migration =
      object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `filter_lists` (
              `id` TEXT NOT NULL,
              `displayName` TEXT NOT NULL,
              `sourceUrl` TEXT NOT NULL,
              `license` TEXT NOT NULL,
              `attribution` TEXT NOT NULL,
              `enabled` INTEGER NOT NULL,
              `downloadStatus` TEXT NOT NULL,
              `lastUpdatedAt` INTEGER,
              `lastAttemptAt` INTEGER,
              `contentHash` TEXT,
              `sizeBytes` INTEGER NOT NULL,
              `ruleCount` INTEGER NOT NULL,
              `etag` TEXT,
              `lastModifiedHeader` TEXT,
              `fileName` TEXT,
              `lastError` TEXT,
              `sortOrder` INTEGER NOT NULL,
              PRIMARY KEY(`id`)
            )
            """.trimIndent()
          )
        }
      }

    val MIGRATION_2_3: Migration =
      object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `site_protection_policies` (
              `hostname` TEXT NOT NULL,
              `protectionEnabled` INTEGER NOT NULL,
              `updatedAt` INTEGER NOT NULL,
              PRIMARY KEY(`hostname`)
            )
            """.trimIndent()
          )
        }
      }

    val MIGRATION_3_4: Migration =
      object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            ALTER TABLE `site_protection_policies` ADD COLUMN `thirdPartyCookiesAllowed` INTEGER NOT NULL DEFAULT 0
            """.trimIndent()
          )
        }
      }

    val MIGRATION_4_5: Migration =
      object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL(
            """
            ALTER TABLE `site_protection_policies` ADD COLUMN `fingerprintMode` TEXT NOT NULL DEFAULT 'DEFAULT'
            """.trimIndent()
          )
        }
      }

    fun getInstance(context: Context): BrowserDatabase {
      return instance
        ?: synchronized(this) {
          instance
            ?: Room.databaseBuilder(
                context.applicationContext,
                BrowserDatabase::class.java,
                "obsidian_browser.db",
              )
              .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
              .build()
              .also { instance = it }
        }
    }
  }
}
