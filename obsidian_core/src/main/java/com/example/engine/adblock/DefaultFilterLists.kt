package com.example.engine.adblock

import com.example.data.FilterListEntity

data class FilterListDescriptor(
  val id: String,
  val displayName: String,
  val description: String,
  val sourceUrl: String,
  val license: String,
  val attribution: String,
  val defaultEnabled: Boolean,
  val expectedRefreshHours: Int,
  val sortOrder: Int,
)

/**
 * Initial production filter-list catalog for Obsidian Browser.
 *
 * Selected lists are fetched at runtime as plain-text rule data (never bundled executable code
 * and never compiled into native binaries):
 * - **EasyList**: Official primary ad-blocking filter list (`https://easylist.to/easylist/easylist.txt`).
 *   Maintained by The EasyList Authors; dual-licensed under GPL-3.0-or-later and CC BY-SA 3.0.
 * - **EasyPrivacy**: Official tracker-blocking companion list (`https://easylist.to/easylist/easyprivacy.txt`).
 *   Maintained by The EasyList Authors; dual-licensed under GPL-3.0-or-later and CC BY-SA 3.0.
 *
 * Excluded lists:
 * - **Peter Lowe's Ad and Tracking Server List**: Excluded due to restrictive/non-commercial
 *   redistribution terms unsuitable for general browser distribution.
 */
object DefaultFilterLists {
  const val EASYLIST_ID = "easylist"
  const val EASYPRIVACY_ID = "easyprivacy"

  private const val EASYLIST_LICENSE = "GPL-3.0-or-later OR CC-BY-SA-3.0 (https://easylist.to/pages/licence.html)"
  private const val EASYLIST_ATTRIBUTION = "The EasyList authors (https://easylist.to/)"

  val ALL: List<FilterListDescriptor> =
    listOf(
      FilterListDescriptor(
        id = EASYLIST_ID,
        displayName = "EasyList",
        description = "Blocks display ads, pop-ups, and intrusive promotional page elements.",
        sourceUrl = "https://easylist.to/easylist/easylist.txt",
        license = EASYLIST_LICENSE,
        attribution = EASYLIST_ATTRIBUTION,
        defaultEnabled = true,
        expectedRefreshHours = 96,
        sortOrder = 0,
      ),
      FilterListDescriptor(
        id = EASYPRIVACY_ID,
        displayName = "EasyPrivacy",
        description = "Blocks third-party trackers, analytics scripts, and tracking beacons.",
        sourceUrl = "https://easylist.to/easylist/easyprivacy.txt",
        license = EASYLIST_LICENSE,
        attribution = EASYLIST_ATTRIBUTION,
        defaultEnabled = true,
        expectedRefreshHours = 96,
        sortOrder = 1,
      ),
    )

  fun descriptionForId(id: String): String {
    return ALL.firstOrNull { it.id == id }?.description
      ?: "Network and element-hiding filter rules."
  }

  fun toInitialEntities(): List<FilterListEntity> =
    ALL.map { descriptor ->
      FilterListEntity(
        id = descriptor.id,
        displayName = descriptor.displayName,
        sourceUrl = descriptor.sourceUrl,
        license = descriptor.license,
        attribution = descriptor.attribution,
        enabled = descriptor.defaultEnabled,
        downloadStatus = FilterListEntity.STATUS_PENDING,
        sortOrder = descriptor.sortOrder,
      )
    }
}
