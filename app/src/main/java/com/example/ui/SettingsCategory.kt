package com.example.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R

enum class SettingsCategory(
  val id: String,
  @param:StringRes val titleRes: Int,
  @param:StringRes val subtitleRes: Int,
  val icon: ImageVector,
  val testTag: String,
) {
  GENERAL(
    id = "general",
    titleRes = R.string.settings_section_general,
    subtitleRes = R.string.settings_category_general_desc,
    icon = Icons.Outlined.Tune,
    testTag = "settings_category_general",
  ),
  APPEARANCE_NAVIGATION(
    id = "appearance_navigation",
    titleRes = R.string.settings_section_appearance_navigation,
    subtitleRes = R.string.settings_category_appearance_navigation_desc,
    icon = Icons.Outlined.Palette,
    testTag = "settings_category_appearance_navigation",
  ),
  START_PAGE(
    id = "start_page",
    titleRes = R.string.settings_section_start_page,
    subtitleRes = R.string.settings_category_start_page_desc,
    icon = Icons.Outlined.Home,
    testTag = "settings_category_start_page",
  ),
  ACCESSIBILITY_READING(
    id = "accessibility_reading",
    titleRes = R.string.settings_section_accessibility_reading,
    subtitleRes = R.string.settings_category_accessibility_reading_desc,
    icon = Icons.Outlined.AccessibilityNew,
    testTag = "settings_category_accessibility_reading",
  ),
  PRIVACY_SECURITY(
    id = "privacy_security",
    titleRes = R.string.settings_section_privacy_security,
    subtitleRes = R.string.settings_category_privacy_security_desc,
    icon = Icons.Outlined.Security,
    testTag = "settings_category_privacy_security",
  ),
  AD_TRACKER_BLOCKING(
    id = "ad_tracker_blocking",
    titleRes = R.string.settings_section_ad_tracker_blocking,
    subtitleRes = R.string.settings_category_ad_tracker_blocking_desc,
    icon = Icons.Outlined.Shield,
    testTag = "settings_category_ad_tracker_blocking",
  ),
  DATA_CLEARING(
    id = "data_clearing",
    titleRes = R.string.settings_section_data_clearing,
    subtitleRes = R.string.settings_category_data_clearing_desc,
    icon = Icons.Outlined.CleaningServices,
    testTag = "settings_category_data_clearing",
  ),
  PERMISSIONS_SITE_SETTINGS(
    id = "permissions_site_settings",
    titleRes = R.string.settings_section_permissions_site_settings,
    subtitleRes = R.string.settings_category_permissions_site_settings_desc,
    icon = Icons.Outlined.AdminPanelSettings,
    testTag = "settings_category_permissions_site_settings",
  ),
  PASSWORDS_DOWNLOADS_STORAGE(
    id = "passwords_downloads_storage",
    titleRes = R.string.settings_section_passwords_downloads_storage,
    subtitleRes = R.string.settings_category_passwords_downloads_storage_desc,
    icon = Icons.Outlined.Download,
    testTag = "settings_category_passwords_downloads_storage",
  ),
  ADVANCED(
    id = "advanced",
    titleRes = R.string.settings_section_advanced,
    subtitleRes = R.string.settings_category_advanced_desc,
    icon = Icons.Outlined.Build,
    testTag = "settings_category_advanced",
  ),
  SYNC_BACKUP(
    id = "sync_backup",
    titleRes = R.string.settings_section_sync_backup,
    subtitleRes = R.string.settings_category_sync_backup_desc,
    icon = Icons.Outlined.Sync,
    testTag = "settings_category_sync_backup",
  ),
  ABOUT(
    id = "about",
    titleRes = R.string.settings_section_about,
    subtitleRes = R.string.settings_category_about_desc,
    icon = Icons.Outlined.Info,
    testTag = "settings_category_about",
  );

  companion object {
    fun fromId(id: String): SettingsCategory = entries.firstOrNull { it.id == id } ?: GENERAL
  }
}
