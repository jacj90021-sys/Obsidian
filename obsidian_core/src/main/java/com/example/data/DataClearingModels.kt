package com.example.data

enum class DataClearCategory(
  val displayLabel: String,
  val isOptInOnly: Boolean = false,
  val allowedInAutomatic: Boolean = true,
) {
  OPEN_TABS("Open tabs"),
  COOKIES_AND_SITE_AUTH("Cookies & site authentication"),
  SITE_STORAGE("Site storage (IndexedDB, Local Storage & forms)"),
  CACHE("Cached web & app files"),
  BROWSING_HISTORY("Browsing history"),
  PRIVATE_SESSION("Private browsing session"),
  DOWNLOAD_RECORDS("Download history records", isOptInOnly = true, allowedInAutomatic = true),
  DOWNLOADED_FILES("Downloaded files on device", isOptInOnly = true, allowedInAutomatic = false),
}

enum class DataClearWhenOption(val delayMs: Long) {
  APP_EXIT_ONLY(0L),
  APP_EXIT_OR_5_MINS(5L * 60_000L),
  APP_EXIT_OR_15_MINS(15L * 60_000L),
  APP_EXIT_OR_30_MINS(30L * 60_000L),
  APP_EXIT_OR_60_MINS(60L * 60_000L),
}

enum class DataClearScreenOffOption(val delayMs: Long) {
  OFF(-1L),
  SCREEN_OFF(0L),
  SCREEN_OFF_5_MINS(5L * 60_000L),
  SCREEN_OFF_10_MINS(10L * 60_000L),
  SCREEN_OFF_30_MINS(30L * 60_000L),
  SCREEN_OFF_1_HOUR(60L * 60_000L),
  SCREEN_OFF_3_HOURS(3L * 60L * 60_000L),
  SCREEN_OFF_6_HOURS(6L * 60L * 60_000L),
  SCREEN_OFF_12_HOURS(12L * 60L * 60_000L),
  SCREEN_OFF_1_DAY(24L * 60L * 60_000L),
}

enum class DataClearTrigger {
  FIRE_BUTTON,
  MANUAL_SELECTED,
  MANUAL_SINGLE_CATEGORY,
  AUTOMATIC_APP_EXIT,
  AUTOMATIC_BACKGROUND,
  AUTOMATIC_SCREEN_OFF,
}

enum class DataClearOverallStatus {
  SUCCESS,
  PARTIAL_FAILURE,
  FAILED,
}

data class CategoryClearOutcome(
  val category: DataClearCategory,
  val succeeded: Boolean,
  val message: String? = null,
)

data class DataClearResult(
  val trigger: DataClearTrigger,
  val requestedCategories: Set<DataClearCategory>,
  val outcomes: List<CategoryClearOutcome>,
  val timestampMs: Long = System.currentTimeMillis(),
) {
  val succeededCategories: Set<DataClearCategory> =
    outcomes.asSequence().filter { it.succeeded }.map { it.category }.toSet()

  val failedCategories: Set<DataClearCategory> =
    outcomes.asSequence().filterNot { it.succeeded }.map { it.category }.toSet()

  val status: DataClearOverallStatus =
    when {
      outcomes.isEmpty() -> DataClearOverallStatus.FAILED
      failedCategories.isEmpty() -> DataClearOverallStatus.SUCCESS
      succeededCategories.isEmpty() -> DataClearOverallStatus.FAILED
      else -> DataClearOverallStatus.PARTIAL_FAILURE
    }

  val isSuccess: Boolean
    get() = status == DataClearOverallStatus.SUCCESS

  fun formatUserMessage(): String {
    if (outcomes.isEmpty()) return "No data categories were selected to clear."
    return when (status) {
      DataClearOverallStatus.SUCCESS -> {
        if (outcomes.size == 1) {
          val single = outcomes.first().category
          when (single) {
            DataClearCategory.OPEN_TABS -> "All open tabs closed"
            DataClearCategory.COOKIES_AND_SITE_AUTH -> "Cookies & site auth cleared"
            DataClearCategory.SITE_STORAGE -> "Site storage cleared"
            DataClearCategory.CACHE -> "Web & app cache cleared"
            DataClearCategory.BROWSING_HISTORY -> "Browsing history cleared"
            DataClearCategory.PRIVATE_SESSION -> "Private browsing data cleared"
            DataClearCategory.DOWNLOAD_RECORDS -> "Download history cleared"
            DataClearCategory.DOWNLOADED_FILES -> "Downloaded files deleted"
          }
        } else if (requestedCategories.containsAll(DataClearingPresets.DEFAULT_FIRE_CATEGORIES)) {
          val extras = mutableListOf<String>()
          if (DataClearCategory.DOWNLOAD_RECORDS in requestedCategories) extras += "download history"
          if (DataClearCategory.DOWNLOADED_FILES in requestedCategories) extras += "downloaded files"
          if (extras.isEmpty()) {
            "Tabs, cookies, site storage, cache & history cleared"
          } else {
            "Browsing data & ${extras.joinToString(" & ")} cleared"
          }
        } else {
          "Cleared ${succeededCategories.size} selected data categories"
        }
      }
      DataClearOverallStatus.PARTIAL_FAILURE -> {
        val firstError = outcomes.firstOrNull { !it.succeeded && !it.message.isNullOrBlank() }?.message
        val failedNames = failedCategories.joinToString(", ") { it.displayLabel }
        if (firstError != null) {
          "Cleared ${succeededCategories.size} of ${outcomes.size} categories. Failed: $failedNames ($firstError)"
        } else {
          "Cleared ${succeededCategories.size} of ${outcomes.size} categories. Failed: $failedNames"
        }
      }
      DataClearOverallStatus.FAILED -> {
        val firstError = outcomes.firstOrNull { !it.message.isNullOrBlank() }?.message
        val failedNames = failedCategories.joinToString(", ") { it.displayLabel }
        if (firstError != null) {
          "Failed to clear $failedNames ($firstError)"
        } else {
          "Failed to clear $failedNames"
        }
      }
    }
  }
}

object DataClearingPresets {
  val DEFAULT_FIRE_CATEGORIES: Set<DataClearCategory> =
    setOf(
      DataClearCategory.OPEN_TABS,
      DataClearCategory.COOKIES_AND_SITE_AUTH,
      DataClearCategory.SITE_STORAGE,
      DataClearCategory.CACHE,
      DataClearCategory.BROWSING_HISTORY,
      DataClearCategory.PRIVATE_SESSION,
    )

  val DEFAULT_AUTO_CLEAR_CATEGORIES: Set<DataClearCategory> = DEFAULT_FIRE_CATEGORIES

  val AUTOMATIC_ELIGIBLE_CATEGORIES: List<DataClearCategory> =
    DataClearCategory.entries.filter { it.allowedInAutomatic }

  val ALL_WEB_CATEGORIES: Set<DataClearCategory> =
    setOf(
      DataClearCategory.OPEN_TABS,
      DataClearCategory.COOKIES_AND_SITE_AUTH,
      DataClearCategory.SITE_STORAGE,
      DataClearCategory.CACHE,
      DataClearCategory.BROWSING_HISTORY,
      DataClearCategory.PRIVATE_SESSION,
    )

  fun sanitizeAutomaticCategories(categories: Set<DataClearCategory>): Set<DataClearCategory> =
    categories.filterTo(linkedSetOf()) { it.allowedInAutomatic }

  fun encodeCategories(categories: Set<DataClearCategory>): Set<String> =
    categories.mapTo(linkedSetOf()) { it.name }

  fun decodeCategories(raw: Set<String>?, fallback: Set<DataClearCategory>): Set<DataClearCategory> {
    if (raw == null) return fallback
    return raw.mapNotNullTo(linkedSetOf()) { name ->
      DataClearCategory.entries.firstOrNull { it.name == name }
    }
  }
}

data class WebDataClearRequest(
  val closeTabs: Boolean,
  val clearCookiesAndSiteAuth: Boolean,
  val clearSiteStorage: Boolean,
  val clearCache: Boolean,
  val clearBrowsingHistory: Boolean,
  val clearPrivateSession: Boolean,
) {
  val coversAllWebCategories: Boolean
    get() =
      closeTabs &&
        clearCookiesAndSiteAuth &&
        clearSiteStorage &&
        clearCache &&
        clearBrowsingHistory &&
        clearPrivateSession

  companion object {
    fun fromCategories(categories: Set<DataClearCategory>): WebDataClearRequest =
      WebDataClearRequest(
        closeTabs = DataClearCategory.OPEN_TABS in categories,
        clearCookiesAndSiteAuth = DataClearCategory.COOKIES_AND_SITE_AUTH in categories,
        clearSiteStorage = DataClearCategory.SITE_STORAGE in categories,
        clearCache = DataClearCategory.CACHE in categories,
        clearBrowsingHistory = DataClearCategory.BROWSING_HISTORY in categories,
        clearPrivateSession = DataClearCategory.PRIVATE_SESSION in categories,
      )
  }
}

data class WebDataClearOutcome(
  val clearedCategories: Set<DataClearCategory> = emptySet(),
  val failures: Map<DataClearCategory, String> = emptyMap(),
)
