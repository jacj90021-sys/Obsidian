package com.example

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.ShortcutEntity
import com.example.ui.BrowserViewModel
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
class P25ShortcutRestartRobolectricTest {

  @get:Rule val composeRule = createEmptyComposeRule()

  private fun sampleShortcuts(count: Int): List<ShortcutEntity> =
    (1..count).map { idx ->
      ShortcutEntity(
        id = 0L,
        title = "Site $idx",
        url = "https://site$idx.example.com",
        brandKey = "custom",
        sortOrder = idx - 1,
        isDefault = false,
      )
    }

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

  @Test
  fun appRestart_and_navigationHome_restorePersistedShortcutPage() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    val dao = BrowserDatabase.getInstance(app).browserDao()
    val prefs = BrowserPreferences(app)

    runBlocking {
      prefs.clearForTest()
      dao.clearTabs()
      dao.clearHistory()
      dao.observeShortcuts().first().forEach { dao.deleteShortcutById(it.id) }
      prefs.markShortcutsSeeded()
      dao.insertShortcuts(sampleShortcuts(28))
      prefs.setHomeShortcutPage(2)
    }

    // 1. Launch MainActivity -> must restore persisted Page 2 (Site 25..28)
    val controller1 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val vm1 = ViewModelProvider(controller1.get())[BrowserViewModel::class.java]
      waitForCondition {
        vm1.uiState.value.hasLoadedShortcuts &&
          vm1.uiState.value.shortcuts.size == 28 &&
          composeRule.onAllNodesWithTag("shortcut_pagination_dot_2").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("shortcut_pagination_dot_2").assertIsSelected()
      composeRule.onNodeWithText("Site 25").assertIsDisplayed()

      // 2. Navigate away from Home to a webpage, then tap Home -> Page 2 remains restored
      vm1.loadUrlInActiveTab("https://example.org")
      waitForCondition { !vm1.uiState.value.activeTab.isHomePage }
      vm1.navigateHome()
      waitForCondition {
        vm1.uiState.value.activeTab.isHomePage &&
          composeRule.onAllNodesWithTag("shortcut_pagination_dot_2").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("shortcut_pagination_dot_2").assertIsSelected()
      composeRule.onNodeWithText("Site 25").assertIsDisplayed()

      // 3. Navigate via dot tap to Page 1 -> persisted in DataStore
      composeRule.onNodeWithTag("shortcut_pagination_dot_1").performClick()
      waitForCondition {
        runBlocking { prefs.settingsFlow.first().homeShortcutPage } == 1
      }
      composeRule.onNodeWithText("Site 13").assertIsDisplayed()
    } finally {
      controller1.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // 4. Restart MainActivity -> Page 1 is restored automatically
    val controller2 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val vm2 = ViewModelProvider(controller2.get())[BrowserViewModel::class.java]
      waitForCondition {
        vm2.uiState.value.hasLoadedShortcuts &&
          composeRule.onAllNodesWithTag("shortcut_pagination_dot_1").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()
      composeRule.onNodeWithText("Site 13").assertIsDisplayed()
    } finally {
      controller2.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // 5. Set 12 shortcuts + saved Page 1 (automatically created empty Page 2) -> restart restores empty Page 2
    runBlocking {
      dao.observeShortcuts().first().forEach { dao.deleteShortcutById(it.id) }
      dao.insertShortcuts(sampleShortcuts(12))
      prefs.setHomeShortcutPage(1)
    }
    val controller3 = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val vm3 = ViewModelProvider(controller3.get())[BrowserViewModel::class.java]
      waitForCondition {
        vm3.uiState.value.hasLoadedShortcuts &&
          vm3.uiState.value.shortcuts.size == 12 &&
          composeRule.onAllNodesWithTag("shortcut_pagination_dot_1").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("shortcut_pagination_dot_1").assertIsSelected()
      composeRule.onNodeWithTag("shortcut_grid_page_1").assertIsDisplayed()
      composeRule.onNodeWithTag("shortcut_tile_add").assertIsDisplayed()
    } finally {
      controller3.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      runBlocking {
        prefs.clearForTest()
        dao.observeShortcuts().first().forEach { dao.deleteShortcutById(it.id) }
        dao.clearTabs()
      }
    }
  }
}
