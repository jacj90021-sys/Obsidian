package com.example

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.SearchEngine
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.WebRtcPolicy
import com.example.ui.BrowserViewModel
import com.example.ui.SettingsCategory
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class P28SettingsRedesignRobolectricTest {

  @get:Rule val composeRule = createEmptyComposeRule()

  private fun waitForCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (predicate()) return
      Thread.sleep(20)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for condition", predicate())
  }

  private fun openSettingsFromBrowser() {
    composeRule.onNodeWithTag("overflow_menu_button").performClick()
    waitForCondition {
      composeRule.onAllNodesWithText("Settings").fetchSemanticsNodes().size == 1
    }
    composeRule.onNodeWithText("Settings").performScrollTo().performClick()
    waitForCondition {
      composeRule.onAllNodesWithTag("settings_list").fetchSemanticsNodes().size == 1
    }
  }

  private fun openCategoryFromSettings(categoryTag: String, expectedToolbarTitle: String) {
    composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag(categoryTag))
    composeRule.waitForIdle()
    composeRule.onNodeWithTag(categoryTag).assertIsDisplayed().performClick()
    waitForCondition {
      composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
    }
    composeRule.onNodeWithTag("header_title").assertTextEquals(expectedToolbarTitle)
    composeRule.onNodeWithTag("header_back_button").assertIsDisplayed()
  }

  private fun navigateBackFromCategory() {
    composeRule.onNodeWithTag("header_back_button").performClick()
    waitForCondition {
      composeRule.onAllNodesWithTag("settings_list").fetchSemanticsNodes().size == 1
    }
  }

  @Test
  fun test01_mainSettingsShowsOnly12CategoriesInOrder_andAllSettingsPersistAcrossRestart() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    val dao = BrowserDatabase.getInstance(app).browserDao()
    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
    }

    val controller1 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity1 = controller1.get()
      val vm1 = ViewModelProvider(activity1)[BrowserViewModel::class.java]
      waitForCondition {
        vm1.uiState.value.hasLoadedShortcuts &&
          composeRule.onAllNodesWithTag("overflow_menu_button").fetchSemanticsNodes().size == 1
      }

      openSettingsFromBrowser()
      composeRule.onNodeWithTag("header_title").assertTextEquals("Settings")

      // Main Settings screen displays ONLY the category list (never internal setting controls directly)
      assertEquals(0, composeRule.onAllNodesWithTag("setting_default_browser_row").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithTag("setting_https_only_row").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithTag("settings_adblock_row").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithTag("setting_javascript_row").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("Password manager").fetchSemanticsNodes().size)
      assertEquals(0, composeRule.onAllNodesWithText("Autofill").fetchSemanticsNodes().size)

      // Verify all 12 required categories appear in exact order on the main Settings screen
      val expectedOrder =
        listOf(
          "settings_category_general" to "General",
          "settings_category_appearance_navigation" to "Appearance & Navigation",
          "settings_category_start_page" to "Start Page",
          "settings_category_accessibility_reading" to "Accessibility & Reading",
          "settings_category_privacy_security" to "Privacy & Security",
          "settings_category_ad_tracker_blocking" to "Ad & Tracker Blocking",
          "settings_category_data_clearing" to "Data Clearing",
          "settings_category_permissions_site_settings" to "Permissions & Site Settings",
          "settings_category_passwords_downloads_storage" to "Passwords, Downloads & Storage",
          "settings_category_advanced" to "Advanced",
          "settings_category_sync_backup" to "Sync & Backup",
          "settings_category_about" to "About OBSIDIAN",
        )
      expectedOrder.forEach { (tag, title) ->
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
        composeRule.onNodeWithText(title).assertIsDisplayed()
      }

      // 1. General category -> Search engine dialog -> switch to DuckDuckGo -> Back
      openCategoryFromSettings("settings_category_general", "General")
      composeRule.onNodeWithTag("setting_default_browser_row").assertIsDisplayed()
      composeRule.onNodeWithTag("setting_search_engine_row").assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("search_engine_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("search_engine_option_duckduckgo").performClick()
      waitForCondition { vm1.uiState.value.settings.searchEngine == SearchEngine.DUCKDUCKGO }
      composeRule.onNodeWithText("DuckDuckGo").assertIsDisplayed()
      navigateBackFromCategory()

      // 2. Appearance & Navigation -> Dark theme + Desktop default -> Back
      openCategoryFromSettings("settings_category_appearance_navigation", "Appearance & Navigation")
      composeRule.onNodeWithTag("setting_dark_theme_switch").assertIsOff().performClick()
      waitForCondition { vm1.uiState.value.settings.darkWebContent }
      composeRule.onNodeWithTag("setting_dark_theme_switch").assertIsOn()
      composeRule.onNodeWithTag("setting_desktop_default_switch").assertIsOff().performClick()
      waitForCondition { vm1.uiState.value.settings.desktopModeDefault }
      navigateBackFromCategory()

      // 5. Privacy & Security -> HTTPS-Only + WebRTC + Anti-fingerprinting -> Back
      openCategoryFromSettings("settings_category_privacy_security", "Privacy & Security")
      composeRule.onNodeWithTag("setting_https_only_switch").assertIsOff().performClick()
      waitForCondition { vm1.uiState.value.settings.httpsUpgradeMode == HttpsUpgradeMode.HTTPS_ONLY }
      composeRule.onNodeWithTag("setting_webrtc_row").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("webrtc_policy_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("setting_webrtc_disabled").performClick()
      waitForCondition { vm1.uiState.value.settings.webRtcPolicy == WebRtcPolicy.DISABLED }
      composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasTestTag("antifp_level_custom"))
      composeRule.onNodeWithTag("antifp_level_custom").performClick()
      waitForCondition {
        vm1.uiState.value.settings.fingerprintProtectionLevel == FingerprintProtectionLevel.CUSTOM
      }
      composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasTestTag("antifp_switch_navigator"))
      composeRule.onNodeWithTag("antifp_switch_navigator").assertIsOn().performClick()
      waitForCondition { !vm1.uiState.value.settings.fingerprintNavigatorDeviceEnabled }
      navigateBackFromCategory()

      // 6. Ad & Tracker Blocking -> WebSocket + DNS tracker gate -> Back
      openCategoryFromSettings("settings_category_ad_tracker_blocking", "Ad & Tracker Blocking")
      composeRule.onNodeWithTag("setting_websocket_switch").assertIsOn().performClick()
      waitForCondition { !vm1.uiState.value.settings.webSocketProtectionEnabled }
      composeRule.onNodeWithTag("setting_dns_tracker_switch").assertIsOn().performClick()
      waitForCondition { !vm1.uiState.value.settings.dnsTrackerProtectionEnabled }
      navigateBackFromCategory()

      // 8. Permissions & Site Settings -> JavaScript + Block pop-ups -> Back
      openCategoryFromSettings("settings_category_permissions_site_settings", "Permissions & Site Settings")
      composeRule.onNodeWithTag("setting_javascript_switch").assertIsOn().performClick()
      waitForCondition { !vm1.uiState.value.settings.javaScriptEnabled }
      composeRule.onNodeWithTag("setting_block_popups_switch").assertIsOn().performClick()
      waitForCondition { !vm1.uiState.value.settings.blockPopups }
      navigateBackFromCategory()

      // 12. About OBSIDIAN -> Open-source notices dialog -> Back
      openCategoryFromSettings("settings_category_about", "About OBSIDIAN")
      composeRule.onNodeWithTag("setting_about_version_row").assertIsDisplayed()
      composeRule.onNodeWithTag("setting_about_engine_row").assertIsDisplayed()
      composeRule.onNodeWithTag("setting_about_licenses_row").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("about_licenses_dialog").assertIsDisplayed()
      composeRule.onNodeWithText("Close").performClick()
      composeRule.waitForIdle()
      navigateBackFromCategory()
    } finally {
      controller1.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // Restart Activity and verify all settings persisted cleanly
    val controller2 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity2 = controller2.get()
      val vm2 = ViewModelProvider(activity2)[BrowserViewModel::class.java]
      waitForCondition {
        vm2.uiState.value.settings.searchEngine == SearchEngine.DUCKDUCKGO
      }
      val persisted = runBlocking { prefs.settingsFlow.first() }
      assertEquals(SearchEngine.DUCKDUCKGO, persisted.searchEngine)
      assertTrue(persisted.darkWebContent)
      assertEquals(HttpsUpgradeMode.HTTPS_ONLY, persisted.httpsUpgradeMode)
      assertEquals(WebRtcPolicy.DISABLED, persisted.webRtcPolicy)
      assertEquals(FingerprintProtectionLevel.CUSTOM, persisted.fingerprintProtectionLevel)
      assertFalse(persisted.fingerprintNavigatorDeviceEnabled)
      assertTrue(persisted.desktopModeDefault)
      assertFalse(persisted.javaScriptEnabled)
      assertFalse(persisted.blockPopups)
      assertFalse(persisted.webSocketProtectionEnabled)
      assertFalse(persisted.dnsTrackerProtectionEnabled)
    } finally {
      controller2.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }

  @Test
  fun test02_everyOneOf12CategoriesOpensSeparateScreenWithToolbarAndIsolatedSettings() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    val dao = BrowserDatabase.getInstance(app).browserDao()
    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
    }

    val expectedCategoryContents =
      mapOf(
        SettingsCategory.GENERAL to
          Pair("General", listOf("setting_default_browser_row", "setting_search_engine_row")),
        SettingsCategory.APPEARANCE_NAVIGATION to
          Pair("Appearance & Navigation", listOf("setting_dark_theme_row", "setting_desktop_default_row")),
        SettingsCategory.START_PAGE to
          Pair("Start Page", listOf("setting_start_page_shortcuts_status", "setting_start_page_nav_strip_status")),
        SettingsCategory.ACCESSIBILITY_READING to
          Pair("Accessibility & Reading", listOf("setting_accessibility_text_status", "setting_accessibility_reader_status")),
        SettingsCategory.PRIVACY_SECURITY to
          Pair(
            "Privacy & Security",
            listOf(
              "setting_https_only_row",
              "setting_safe_browsing_row",
              "setting_mixed_content_row",
              "setting_webrtc_row",
              "antifp_level_standard",
              "antifp_level_strict",
              "antifp_level_custom",
            ),
          ),
        SettingsCategory.AD_TRACKER_BLOCKING to
          Pair(
            "Ad & Tracker Blocking",
            listOf(
              "settings_adblock_row",
              "settings_filter_lists_row",
              "setting_websocket_row",
              "setting_dns_tracker_row",
            ),
          ),
        SettingsCategory.DATA_CLEARING to
          Pair("Data Clearing", listOf("settings_data_clearing_row", "settings_auto_clear_row", "settings_burn_button")),
        SettingsCategory.PERMISSIONS_SITE_SETTINGS to
          Pair("Permissions & Site Settings", listOf("setting_javascript_row", "setting_block_popups_row")),
        SettingsCategory.PASSWORDS_DOWNLOADS_STORAGE to
          Pair("Passwords, Downloads & Storage", listOf("settings_downloads_row", "settings_system_downloads_row")),
        SettingsCategory.ADVANCED to
          Pair("Advanced", listOf("setting_private_dns_status_row")),
        SettingsCategory.SYNC_BACKUP to
          Pair("Sync & Backup", listOf("setting_sync_backup_status")),
        SettingsCategory.ABOUT to
          Pair("About OBSIDIAN", listOf("setting_about_version_row", "setting_about_engine_row", "setting_about_licenses_row")),
      )

    val allKnownSettingTags = expectedCategoryContents.values.flatMap { it.second }.toSet()

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity = controller.get()
      val vm = ViewModelProvider(activity)[BrowserViewModel::class.java]
      waitForCondition {
        vm.uiState.value.hasLoadedShortcuts &&
          composeRule.onAllNodesWithTag("overflow_menu_button").fetchSemanticsNodes().size == 1
      }

      openSettingsFromBrowser()

      SettingsCategory.entries.forEach { category ->
        val (expectedTitle, expectedTags) = expectedCategoryContents.getValue(category)
        openCategoryFromSettings(category.testTag, expectedTitle)

        // Confirm every expected setting for this category is present
        expectedTags.forEach { tag ->
          composeRule.onNodeWithTag("settings_category_list").performScrollToNode(hasTestTag(tag))
          composeRule.waitForIdle()
          composeRule.onNodeWithTag(tag).assertIsDisplayed()
        }

        // Confirm settings belonging to OTHER categories do NOT appear on this category screen
        val otherTags = allKnownSettingTags - expectedTags.toSet()
        otherTags.forEach { unrelatedTag ->
          assertEquals(
            "Setting '$unrelatedTag' must not appear inside category '$expectedTitle'",
            0,
            composeRule.onAllNodesWithTag(unrelatedTag).fetchSemanticsNodes().size,
          )
        }

        // Return to the main Settings category list
        navigateBackFromCategory()
      }
    } finally {
      controller.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }

  @Test
  fun test03_allSubpageRoutesAndBurnDialogWorkFromCategoryScreens() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val prefs = BrowserPreferences(app)
    val dao = BrowserDatabase.getInstance(app).browserDao()
    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
    }

    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val activity = controller.get()
      val vm = ViewModelProvider(activity)[BrowserViewModel::class.java]
      waitForCondition {
        vm.uiState.value.hasLoadedShortcuts &&
          composeRule.onAllNodesWithTag("overflow_menu_button").fetchSemanticsNodes().size == 1
      }

      openSettingsFromBrowser()

      // Category: Ad & Tracker Blocking -> AdBlockSettingsScreen -> Back -> FilterListsScreen -> Back -> Main Settings
      openCategoryFromSettings("settings_category_ad_tracker_blocking", "Ad & Tracker Blocking")
      composeRule.onNodeWithTag("settings_adblock_row").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("adblock_settings_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("header_back_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }

      composeRule.onNodeWithTag("settings_filter_lists_row").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("filter_lists_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("header_back_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }
      navigateBackFromCategory()

      // Category: Data Clearing -> DataClearingSettingsScreen -> Back -> AutomaticDataClearing -> Back -> Burn dialog -> Back
      openCategoryFromSettings("settings_category_data_clearing", "Data Clearing")
      composeRule.onNodeWithTag("settings_data_clearing_row").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("data_clearing_settings_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("header_back_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }

      composeRule.onNodeWithTag("settings_auto_clear_row").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("automatic_data_clearing_list").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("header_back_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }

      composeRule.onNodeWithTag("settings_burn_button").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("burn_confirm_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("burn_cancel_button").performClick()
      composeRule.waitForIdle()
      navigateBackFromCategory()

      // Category: Passwords, Downloads & Storage -> DownloadsScreen -> Back -> Main Settings
      openCategoryFromSettings("settings_category_passwords_downloads_storage", "Passwords, Downloads & Storage")
      composeRule.onNodeWithTag("settings_downloads_row").performClick()
      waitForCondition {
        composeRule.onAllNodesWithText("No downloads yet").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("header_back_button").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("settings_category_list").fetchSemanticsNodes().size == 1
      }
      navigateBackFromCategory()
    } finally {
      controller.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }
}
