package com.example.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.R
import com.example.ui.components.ObsidianIcons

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
    icon = Icons.Rounded.Tune,
    testTag = "settings_category_general",
  ),
  APPEARANCE_NAVIGATION(
    id = "appearance_navigation",
    titleRes = R.string.settings_section_appearance_navigation,
    subtitleRes = R.string.settings_category_appearance_navigation_desc,
    icon = Icons.Rounded.Palette,
    testTag = "settings_category_appearance_navigation",
  ),
  START_PAGE(
    id = "start_page",
    titleRes = R.string.settings_section_start_page,
    subtitleRes = R.string.settings_category_start_page_desc,
    icon = ObsidianIcons.Home,
    testTag = "settings_category_start_page",
  ),
  ACCESSIBILITY_READING(
    id = "accessibility_reading",
    titleRes = R.string.settings_section_accessibility_reading,
    subtitleRes = R.string.settings_category_accessibility_reading_desc,
    icon = Icons.Rounded.AccessibilityNew,
    testTag = "settings_category_accessibility_reading",
  ),
  PRIVACY_SECURITY(
    id = "privacy_security",
    titleRes = R.string.settings_section_privacy_security,
    subtitleRes = R.string.settings_category_privacy_security_desc,
    icon = Icons.Rounded.Security,
    testTag = "settings_category_privacy_security",
  ),
  AD_TRACKER_BLOCKING(
    id = "ad_tracker_blocking",
    titleRes = R.string.settings_section_ad_tracker_blocking,
    subtitleRes = R.string.settings_category_ad_tracker_blocking_desc,
    icon = ObsidianIcons.ShieldCheck,
    testTag = "settings_category_ad_tracker_blocking",
  ),
  DATA_CLEARING(
    id = "data_clearing",
    titleRes = R.string.settings_section_data_clearing,
    subtitleRes = R.string.settings_category_data_clearing_desc,
    icon = Icons.Rounded.CleaningServices,
    testTag = "settings_category_data_clearing",
  ),
  PERMISSIONS_SITE_SETTINGS(
    id = "permissions_site_settings",
    titleRes = R.string.settings_section_permissions_site_settings,
    subtitleRes = R.string.settings_category_permissions_site_settings_desc,
    icon = Icons.Rounded.AdminPanelSettings,
    testTag = "settings_category_permissions_site_settings",
  ),
  PASSWORDS_DOWNLOADS_STORAGE(
    id = "passwords_downloads_storage",
    titleRes = R.string.settings_section_passwords_downloads_storage,
    subtitleRes = R.string.settings_category_passwords_downloads_storage_desc,
    icon = ObsidianIcons.Download,
    testTag = "settings_category_passwords_downloads_storage",
  ),
  ADVANCED(
    id = "advanced",
    titleRes = R.string.settings_section_advanced,
    subtitleRes = R.string.settings_category_advanced_desc,
    icon = Icons.Rounded.Build,
    testTag = "settings_category_advanced",
  ),
  SYNC_BACKUP(
    id = "sync_backup",
    titleRes = R.string.settings_section_sync_backup,
    subtitleRes = R.string.settings_category_sync_backup_desc,
    icon = Icons.Rounded.Sync,
    testTag = "settings_category_sync_backup",
  ),
  ABOUT(
    id = "about",
    titleRes = R.string.settings_section_about,
    subtitleRes = R.string.settings_category_about_desc,
    icon = Icons.Rounded.Info,
    testTag = "settings_category_about",
  );

  companion object {
    fun fromId(id: String): SettingsCategory = entries.firstOrNull { it.id == id } ?: GENERAL
  }
}
