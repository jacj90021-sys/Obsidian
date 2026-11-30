package com.example

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.data.DataClearCategory
import com.example.data.DataClearWhenOption
import com.example.data.SavedTabEntity
import com.example.ui.BrowserViewModel
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P26AppLifecycleDataClearingRobolectricTest {

  private fun waitForCondition(
    timeoutMs: Long = 5_000L,
    diagnostics: () -> String = { "" },
    predicate: () -> Boolean,
  ) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      if (predicate()) return
      Thread.sleep(20)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    assertTrue("Timed out waiting for condition: ${diagnostics()}", predicate())
  }

  @Test
  fun coldLaunch_clearsBeforeRestoreTabs_andBackExitClearsBeforeRelaunchInSameProcess() {
    val app = ApplicationProvider.getApplicationContext<ObsidianBrowserApp>()
    runBlocking {
      app.repository.clearDownloads()
      app.repository.clearHistory()
      app.repository.clearSavedTabs()
      app.repository.setAutoClearEnabled(true)
      app.repository.setAutoClearWhen(DataClearWhenOption.APP_EXIT_ONLY)
      app.repository.setAutoClearCategories(
        setOf(DataClearCategory.OPEN_TABS, DataClearCategory.BROWSING_HISTORY)
      )
      app.repository.saveTabs(
        listOf(
          SavedTabEntity(
            id = "stale-tab",
            title = "Stale",
            url = "https://stale.example.com",
            isActive = true,
            sortOrder = 0,
          )
        )
      )
      app.repository.recordHistory("Stale", "https://stale.example.com")
      app.repository.setAppUsedSinceLastClear(true)
    }

    // 1. Cold launch must trigger onActivityCreated foreground clearing BEFORE BrowserViewModel.restoreTabs().
    val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
    val firstActivity = firstController.get()
    val firstVm = ViewModelProvider(firstActivity)[BrowserViewModel::class.java]

    waitForCondition(
      diagnostics = {
        runBlocking {
          "savedTabs=${app.repository.getSavedTabs().map { it.url }}, history=${app.repository.history.first().size}, appUsed=${app.repository.isAppUsedSinceLastClear()}, isClearing=${app.dataClearingCoordinator.isClearing.value}, lastResult=${app.dataClearingCoordinator.lastResult.value}, tabs=${firstVm.uiState.value.tabs.map { it.url }}"
        }
      }
    ) {
      runBlocking {
        app.repository.getSavedTabs().none { !it.url.isNullOrBlank() } &&
          app.repository.history.first().isEmpty() &&
          !app.repository.isAppUsedSinceLastClear()
      } && firstVm.uiState.value.tabs.size == 1 && firstVm.uiState.value.activeTab.isHomePage
    }

    assertEquals(1, firstVm.uiState.value.tabs.size)
    assertTrue(firstVm.uiState.value.activeTab.isHomePage)

    // 2. Browse again, then simulate Back-button exit (Activity destroyed in same Application process).
    firstVm.loadUrlInActiveTab("https://visited-after-launch.example.com")
    runBlocking {
      app.repository.recordHistory("Visited", "https://visited-after-launch.example.com")
    }
    waitForCondition {
      runBlocking {
        app.repository.isAppUsedSinceLastClear() && app.repository.getSavedTabs().isNotEmpty()
      }
    }

    firstController.pause().stop().destroy()

    // Exit clearing must wipe saved tabs, history, and reset appUsedSinceLastClear in the living process.
    waitForCondition {
      runBlocking {
        app.repository.getSavedTabs().isEmpty() &&
          app.repository.history.first().isEmpty() &&
          !app.repository.isAppUsedSinceLastClear()
      }
    }

    // 3. Reopening MainActivity in the same Application process must start on a fresh Home tab.
    val secondController = Robolectric.buildActivity(MainActivity::class.java).setup()
    try {
      val secondActivity = secondController.get()
      val secondVm = ViewModelProvider(secondActivity)[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      assertEquals(1, secondVm.uiState.value.tabs.size)
      assertTrue(secondVm.uiState.value.activeTab.isHomePage)
      assertFalse(runBlocking { app.repository.isAppUsedSinceLastClear() })
      assertTrue(runBlocking { app.repository.history.first().isEmpty() })
    } finally {
      secondController.pause().stop().destroy()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
  }
}
