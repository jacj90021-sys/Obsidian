package com.example

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.webkit.Profile
import com.example.data.BookmarkEntity
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.data.DataClearCategory
import com.example.data.DataClearOverallStatus
import com.example.data.DataClearScreenOffOption
import com.example.data.DataClearTrigger
import com.example.data.DataClearWhenOption
import com.example.data.DataClearingPresets
import com.example.data.DownloadEntity
import com.example.data.FilterListEntity
import com.example.data.SearchEngine
import com.example.data.ShortcutEntity
import com.example.engine.AndroidDataClearingBackend
import com.example.engine.DataClearingBackend
import com.example.engine.DataClearingCoordinator
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.security.PrivateSessionCoordinator
import com.example.engine.security.WebViewPrivacyBridge
import com.example.ui.AutomaticDataClearingSettingsScreen
import com.example.ui.BrowserViewModel
import com.example.ui.DataClearingSettingsScreen
import com.example.ui.SettingsScreen
import com.example.ui.components.BurnConfirmDialog
import com.example.ui.theme.ObsidianBrowserTheme
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class P26DataClearingRobolectricTest {

  @get:Rule val composeRule = createComposeRule()

  private class InMemoryCookieManager : CookieManager() {
    private val cookiesByHost = ConcurrentHashMap<String, LinkedHashMap<String, String>>()
    private var acceptCookie = true

    override fun setAcceptCookie(accept: Boolean) {
      acceptCookie = accept
    }

    override fun acceptCookie(): Boolean = acceptCookie

    override fun setAcceptThirdPartyCookies(webview: WebView, accept: Boolean) {}

    override fun acceptThirdPartyCookies(webview: WebView): Boolean = false

    override fun setCookie(url: String, value: String?) {
      if (value == null) return
      val host = Uri.parse(url).host?.lowercase() ?: return
      val pair = value.substringBefore(';').trim()
      val eq = pair.indexOf('=')
      if (eq <= 0) return
      val name = pair.substring(0, eq).trim()
      val map = cookiesByHost.getOrPut(host) { LinkedHashMap() }
      synchronized(map) { map[name] = pair }
    }

    override fun setCookie(url: String, value: String?, callback: ValueCallback<Boolean>?) {
      setCookie(url, value)
      callback?.onReceiveValue(true)
    }

    override fun getCookie(url: String): String? {
      val host = Uri.parse(url).host?.lowercase() ?: return null
      val map = cookiesByHost[host] ?: return null
      synchronized(map) {
        if (map.isEmpty()) return null
        return map.values.joinToString("; ")
      }
    }

    override fun removeSessionCookies(callback: ValueCallback<Boolean>?) {
      callback?.onReceiveValue(true)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun removeSessionCookie() {
      removeSessionCookies(null)
    }

    override fun removeAllCookies(callback: ValueCallback<Boolean>?) {
      cookiesByHost.clear()
      callback?.onReceiveValue(true)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun removeAllCookie() {
      removeAllCookies(null)
    }

    override fun hasCookies(): Boolean = cookiesByHost.values.any { it.isNotEmpty() }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun removeExpiredCookie() = Unit

    override fun flush() = Unit
  }

  private class FakeProfileState(val name: String) {
    val cookieManager = InMemoryCookieManager()
  }

  private class FakePrivacyBridge : WebViewPrivacyBridge {
    val profiles =
      LinkedHashMap<String, FakeProfileState>().apply {
        put(Profile.DEFAULT_PROFILE_NAME, FakeProfileState(Profile.DEFAULT_PROFILE_NAME))
      }
    val deletedProfiles = CopyOnWriteArrayList<String>()

    override val isMultiProfileSupported: Boolean = true
    override val isAttributionBehaviorSupported: Boolean = true
    override val isPaymentRequestSupported: Boolean = true

    override fun disableAttributionReporting(webSettings: WebSettings): Boolean = true

    override fun disablePaymentRequestAndInstruments(webSettings: WebSettings): Boolean = true

    override fun attachPrivateProfile(webView: WebView, profileName: String): Boolean {
      if (!PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)) return false
      profiles.getOrPut(profileName) { FakeProfileState(profileName) }
      return true
    }

    override fun getProfileCookieManager(profileName: String): CookieManager? =
      profiles[profileName]?.cookieManager

    override fun getAllProfileNames(): Set<String> = profiles.keys.toSet()

    override fun clearAndDeletePrivateProfile(profileName: String): Boolean {
      if (
        profileName == Profile.DEFAULT_PROFILE_NAME ||
          !PrivateSessionCoordinator.isObsidianPrivateProfileName(profileName)
      ) {
        return false
      }
      profiles.remove(profileName)?.cookieManager?.removeAllCookies(null)
      deletedProfiles.add(profileName)
      return true
    }
  }

  private val noOpCallbacks =
    object : WebViewCallbacks {
      override fun onPageStarted(tabId: String, url: String) = Unit

      override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) = Unit

      override fun onProgressChanged(tabId: String, progress: Int) = Unit

      override fun onTitleChanged(tabId: String, title: String) = Unit

      override fun onNavigationStateChanged(
        tabId: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
      ) = Unit

      override fun onPageError(tabId: String, errorDescription: String) = Unit

      override fun onRendererProcessGone(tabId: String, didCrash: Boolean) = Unit

      override fun onDownloadRequested(
        systemDownloadId: Long,
        fileName: String,
        url: String,
        mimeType: String,
        contentLength: Long,
      ) = Unit

      override fun onShowFileChooser(
        callback: ValueCallback<Array<Uri>>,
        acceptTypes: Array<String>?,
        allowMultiple: Boolean,
      ): Boolean = false

      override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) = Unit
    }

  private fun waitForCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      composeRule.waitForIdle()
      if (predicate()) return
      Thread.sleep(15)
    }
    Shadows.shadowOf(Looper.getMainLooper()).idle()
    composeRule.waitForIdle()
    assertTrue("Timed out waiting for condition", predicate())
  }

  private fun resolveDataRoot(context: Context): File =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) context.dataDir
    else context.filesDir.parentFile!!

  @Test
  fun test01_selectiveCategories_privateSessionVsOpenTabs_andSavedDataPreservation() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbExecutor = Executors.newSingleThreadExecutor()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .setQueryExecutor(dbExecutor)
        .setTransactionExecutor(dbExecutor)
        .allowMainThreadQueries()
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()
    val privacyBridge = FakePrivacyBridge()
    val controller = WebViewController(AdBlockRuntime(), privacyBridge = privacyBridge)
    val backend = AndroidDataClearingBackend(Dispatchers.Unconfined, Dispatchers.Main.immediate)
    val engineAdapter = WebViewEngineAdapter(controller, clearingBackend = backend)
    val repo = BrowserRepository(db.browserDao(), prefs)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repo,
        engineController = engineAdapter,
        clearingBackend = backend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    try {
      // Seed preserved user data
      runBlocking {
        val dao = db.browserDao()
        dao.insertBookmark(BookmarkEntity(title = "Docs", url = "https://docs.example"))
        dao.insertShortcut(
          ShortcutEntity(title = "Google", url = "https://google.com", brandKey = "google", sortOrder = 0)
        )
        dao.upsertFilterList(
          FilterListEntity(
            id = "easylist",
            displayName = "EasyList",
            sourceUrl = "https://easylist.example/list.txt",
            license = "GPL-3.0-or-later OR CC-BY-SA-3.0",
            attribution = "EasyList",
            enabled = true,
            ruleCount = 123,
          )
        )
        repo.setSiteProtectionException("trusted.example", protectionEnabled = false)
        repo.setSearchEngine(SearchEngine.DUCKDUCKGO)
      }

      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
            engineController = engineAdapter,
            dataClearingCoordinator = coordinator,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      // Create regular + private tabs and seed history, storage, cache, downloads
      vm.loadUrlInActiveTab("https://regular1.example")
      vm.openInNewTab("https://regular2.example")
      vm.openNewPrivateTab("https://secret.example")
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      val regularCountBefore = vm.uiState.value.tabs.count { !it.isPrivate }
      val privateTabId = vm.uiState.value.tabs.first { it.isPrivate }.id
      val privProfile = controller.getPrivateProfileNameForTab(privateTabId)!!
      controller.getOrCreateWebView(
        context = context,
        tabId = privateTabId,
        settings = BrowserSettings(),
        desktopMode = false,
        callbacks = noOpCallbacks,
        isPrivate = true,
      )

      val dlFile = File(context.filesDir, "p26_dl/manual.pdf").apply {
        parentFile?.mkdirs()
        writeText("pdf-data")
      }
      val appCacheFile = File(context.cacheDir, "p26_cache/thumb.bin").apply {
        parentFile?.mkdirs()
        writeText("cached-thumb")
      }
      val storageDir = File(resolveDataRoot(context), "app_webview/Default/IndexedDB").apply {
        mkdirs()
        File(this, "db.sqlite").writeText("idb")
      }

      runBlocking {
        repo.recordHistory("Reg1", "https://regular1.example")
        repo.insertDownload(
          DownloadEntity(
            systemDownloadId = 777L,
            fileName = "manual.pdf",
            url = "https://example.com/manual.pdf",
            mimeType = "application/pdf",
            totalBytes = 8L,
            status = DownloadEntity.STATUS_COMPLETED,
            localUri = Uri.fromFile(dlFile).toString(),
          )
        )
      }
      waitForCondition {
        vm.uiState.value.history.isNotEmpty() && vm.uiState.value.downloads.isNotEmpty()
      }

      // 1. Clear PRIVATE_SESSION only: closes ONLY private tabs & wipes profile, keeps regular tabs + history + storage!
      vm.clearSingleCategory(context, DataClearCategory.PRIVATE_SESSION)
      waitForCondition { vm.uiState.value.dataClearing.lastResult?.trigger == DataClearTrigger.MANUAL_SINGLE_CATEGORY }

      assertTrue(vm.uiState.value.tabs.none { it.isPrivate })
      assertEquals(regularCountBefore, vm.uiState.value.tabs.count { !it.isPrivate })
      assertTrue(privProfile in privacyBridge.deletedProfiles)
      assertEquals(1, vm.uiState.value.history.size)
      assertTrue(storageDir.exists())
      assertTrue(appCacheFile.exists())

      // 2. Clear CACHE only: removes app cache while leaving history/tabs/storage intact
      vm.clearSingleCategory(context, DataClearCategory.CACHE)
      waitForCondition { DataClearCategory.CACHE in (vm.uiState.value.dataClearing.lastResult?.requestedCategories ?: emptySet()) }
      assertFalse(appCacheFile.exists())
      assertEquals(1, vm.uiState.value.history.size)
      assertTrue(storageDir.exists())

      // 3. Clear SITE_STORAGE only: removes IndexedDB while leaving history/tabs intact
      vm.clearSingleCategory(context, DataClearCategory.SITE_STORAGE)
      waitForCondition { DataClearCategory.SITE_STORAGE in (vm.uiState.value.dataClearing.lastResult?.requestedCategories ?: emptySet()) }
      assertFalse(storageDir.exists())
      assertEquals(1, vm.uiState.value.history.size)

      // 4. Fire clear (DEFAULT_FIRE_CATEGORIES): clears tabs, cookies/auth, site storage, cache, history, private session;
      //    preserves downloaded files, download records, bookmarks, shortcuts, filter lists, site policies, preferences.
      vm.clearWithConfiguredFireOptions(context)
      waitForCondition { vm.uiState.value.dataClearing.lastResult?.trigger == DataClearTrigger.FIRE_BUTTON }

      assertEquals(1, vm.uiState.value.tabs.size)
      assertTrue(vm.uiState.value.activeTab.isHomePage)
      assertTrue(runBlocking { repo.getSavedTabs().isEmpty() })
      assertTrue(vm.uiState.value.history.isEmpty())
      assertEquals(1, vm.uiState.value.downloads.size)
      assertTrue("Default Fire clear must keep downloaded files", dlFile.exists())

      // Saved user configuration preserved
      assertEquals(1, vm.uiState.value.bookmarks.size)
      assertEquals(1, vm.uiState.value.shortcuts.size)
      assertEquals(1, runBlocking { db.browserDao().observeFilterLists().first().size })
      assertEquals(1, vm.uiState.value.adBlock.siteExceptions.size)
      assertEquals(SearchEngine.DUCKDUCKGO, vm.uiState.value.settings.searchEngine)

      // 5. Explicit opt-in DOWNLOADED_FILES, then DOWNLOAD_RECORDS
      vm.clearSingleCategory(context, DataClearCategory.DOWNLOADED_FILES)
      waitForCondition {
        vm.uiState.value.dataClearing.lastResult?.requestedCategories == setOf(DataClearCategory.DOWNLOADED_FILES)
      }
      assertFalse(dlFile.exists())
      assertEquals(1, vm.uiState.value.downloads.size)

      vm.clearSingleCategory(context, DataClearCategory.DOWNLOAD_RECORDS)
      waitForCondition {
        vm.uiState.value.dataClearing.lastResult?.requestedCategories == setOf(DataClearCategory.DOWNLOAD_RECORDS) &&
          vm.uiState.value.downloads.isEmpty()
      }
      assertTrue(vm.uiState.value.downloads.isEmpty())
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      controller.destroyAll()
      db.close()
      dbExecutor.shutdownNow()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun test02_inFlightNavigationAndWritesBlockedDuringActiveClear_andFailuresPropagateHonestly() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbExecutor = Executors.newSingleThreadExecutor()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .setQueryExecutor(dbExecutor)
        .setTransactionExecutor(dbExecutor)
        .allowMainThreadQueries()
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()
    val controller = WebViewController(AdBlockRuntime())

    val clearStarted = CompletableDeferred<Unit>()
    val releaseClear = CompletableDeferred<Unit>()
    var failCache = false
    val backend =
      object : DataClearingBackend {
        override suspend fun clearCookiesAndSiteAuth(context: Context) {
          clearStarted.complete(Unit)
          releaseClear.await()
        }

        override suspend fun clearSiteStorage(context: Context) {}

        override suspend fun clearAppAndWebCache(context: Context) {
          if (failCache) throw IOException("Cache locked")
        }

        override suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>) {}
      }
    val engineAdapter = WebViewEngineAdapter(controller, clearingBackend = backend)
    val repo = BrowserRepository(db.browserDao(), prefs)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repo,
        engineController = engineAdapter,
        clearingBackend = backend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    try {
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
            engineController = engineAdapter,
            dataClearingCoordinator = coordinator,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      vm.loadUrlInActiveTab("https://initial.example")
      runBlocking { repo.recordHistory("Initial", "https://initial.example") }
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      // Start Fire clear and wait while backend is suspended inside COOKIES_AND_SITE_AUTH
      vm.clearSelectedCategories(
        context = context,
        categories =
          setOf(
            DataClearCategory.OPEN_TABS,
            DataClearCategory.COOKIES_AND_SITE_AUTH,
            DataClearCategory.BROWSING_HISTORY,
          ),
        trigger = DataClearTrigger.FIRE_BUTTON,
      )
      runBlocking { clearStarted.await() }
      assertTrue(vm.uiState.value.dataClearing.isClearing)
      assertTrue(controller.isDataClearingInProgress())

      // Attempt in-flight navigations and DB writes while clearing is active: all must be blocked
      vm.loadUrlInActiveTab("https://sneaky.example")
      vm.openInNewTab("https://sneaky-tab.example")
      vm.onPageFinished("fake-tab", "https://sneaky-finished.example", "Sneaky", false, false)
      vm.onDownloadRequested(888L, "sneaky.zip", "https://sneaky.example/a.zip", "application/zip", 10L)
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      // Release suspended clear
      releaseClear.complete(Unit)
      waitForCondition { !vm.uiState.value.dataClearing.isClearing }

      assertFalse(controller.isDataClearingInProgress())
      assertEquals(1, vm.uiState.value.tabs.size)
      assertTrue(vm.uiState.value.activeTab.isHomePage)
      assertTrue(runBlocking { repo.getSavedTabs().isEmpty() })
      assertTrue(vm.uiState.value.history.isEmpty())
      assertTrue(vm.uiState.value.downloads.isEmpty())
      assertEquals(DataClearOverallStatus.SUCCESS, vm.uiState.value.dataClearing.lastResult?.status)

      // Partial failure propagates honestly into ViewModel state and UI message
      failCache = true
      vm.clearSelectedCategories(
        context = context,
        categories = setOf(DataClearCategory.CACHE, DataClearCategory.BROWSING_HISTORY),
        trigger = DataClearTrigger.MANUAL_SELECTED,
      )
      waitForCondition {
        vm.uiState.value.dataClearing.lastResult?.status == DataClearOverallStatus.PARTIAL_FAILURE
      }
      val failureResult = vm.uiState.value.dataClearing.lastResult!!
      assertEquals(setOf(DataClearCategory.CACHE), failureResult.failedCategories)
      assertEquals(setOf(DataClearCategory.BROWSING_HISTORY), failureResult.succeededCategories)
      assertTrue(vm.uiState.value.statusMessage?.contains("Cache locked") == true)
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      controller.destroyAll()
      db.close()
      dbExecutor.shutdownNow()
      runBlocking { prefs.clearForTest() }
    }
  }

  @Test
  fun test03_composeUi_settingsRow_dataClearingScreen_andBurnDialogWarnings() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbExecutor = Executors.newSingleThreadExecutor()
    val db =
      Room.inMemoryDatabaseBuilder(context, BrowserDatabase::class.java)
        .setQueryExecutor(dbExecutor)
        .setTransactionExecutor(dbExecutor)
        .allowMainThreadQueries()
        .build()
    val prefs = BrowserPreferences(context)
    runBlocking { prefs.clearForTest() }
    val store = ViewModelStore()
    val controller = WebViewController(AdBlockRuntime())
    val failToggle = AtomicInteger(0)
    val backend =
      object : DataClearingBackend {
        override suspend fun clearCookiesAndSiteAuth(context: Context) {}
        override suspend fun clearSiteStorage(context: Context) {}
        override suspend fun clearAppAndWebCache(context: Context) {
          if (failToggle.get() > 0) throw IOException("Cache permission denied")
        }
        override suspend fun clearDownloadedFiles(context: Context, downloads: List<DownloadEntity>) {}
      }
    val engineAdapter = WebViewEngineAdapter(controller, clearingBackend = backend)
    val repo = BrowserRepository(db.browserDao(), prefs)
    val coordinator =
      DataClearingCoordinator(
        context = context,
        repository = repo,
        engineController = engineAdapter,
        clearingBackend = backend,
        ioDispatcher = Dispatchers.Unconfined,
      )

    try {
      runBlocking {
        repo.insertDownload(
          DownloadEntity(
            systemDownloadId = 555L,
            fileName = "iso.img",
            url = "https://example.com/iso.img",
            mimeType = "application/octet-stream",
            totalBytes = 1024L,
            status = DownloadEntity.STATUS_RUNNING,
          )
        )
      }
      val vm =
        ViewModelProvider(
          store,
          BrowserViewModel.Factory(
            repository = repo,
            webViewController = controller,
            ioDispatcher = Dispatchers.Unconfined,
            engineController = engineAdapter,
            dataClearingCoordinator = coordinator,
          ),
        )[BrowserViewModel::class.java]
      Shadows.shadowOf(Looper.getMainLooper()).idle()

      // 1. SettingsScreen displays "Data Clearing" navigation row
      val showDataClearing = androidx.compose.runtime.mutableStateOf(false)
      val showAutoClearing = androidx.compose.runtime.mutableStateOf(false)
      val showBurnDialogOnly = androidx.compose.runtime.mutableStateOf(false)
      composeRule.setContent {
        ObsidianBrowserTheme {
          when {
            showBurnDialogOnly.value ->
              BurnConfirmDialog(
                onDismiss = { showBurnDialogOnly.value = false },
                onConfirmBurn = {},
                selectedCategories = vm.uiState.value.settings.fireClearCategories,
                hasActiveDownloads = vm.uiState.value.hasActiveDownloads,
                onOpenDataClearingSettings = {},
              )
            showAutoClearing.value ->
              AutomaticDataClearingSettingsScreen(
                viewModel = vm,
                onNavigateBack = { showAutoClearing.value = false },
              )
            showDataClearing.value ->
              DataClearingSettingsScreen(
                viewModel = vm,
                onNavigateBack = { showDataClearing.value = false },
                onNavigateToAutomaticDataClearing = { showAutoClearing.value = true },
              )
            else ->
              SettingsScreen(
                viewModel = vm,
                onNavigateBack = {},
                onNavigateToDataClearingSettings = { showDataClearing.value = true },
              )
          }
        }
      }

      composeRule.waitForIdle()
      composeRule
        .onNodeWithTag("settings_list")
        .performScrollToNode(hasTestTag("settings_category_data_clearing"))
      composeRule.onNodeWithTag("settings_category_data_clearing").assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      composeRule
        .onNodeWithTag("settings_category_list")
        .performScrollToNode(hasTestTag("settings_data_clearing_row"))
      composeRule.onNodeWithTag("settings_data_clearing_row").assertIsDisplayed().performClick()
      waitForCondition { showDataClearing.value }

      // 2. Clean DataClearingSettingsScreen: NO main-screen checkbox clutter; clean rows only
      composeRule.onNodeWithTag("automatic_data_clearing_row").assertIsDisplayed()
      composeRule.onNodeWithTag("data_clearing_burn_fire_button").assertIsDisplayed()
      composeRule.onNodeWithTag("data_clearing_specific_row").assertIsDisplayed()
      composeRule.onNodeWithTag("data_clear_checkbox_open_tabs").assertDoesNotExist()

      // Open "Delete Specific Data" bottom sheet -> DOWNLOADED_FILES clear shows confirmation dialog
      composeRule.onNodeWithTag("data_clearing_specific_row").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("specific_data_clearing_sheet").assertIsDisplayed()
      composeRule
        .onNodeWithTag("specific_data_list")
        .performScrollToNode(hasTestTag("data_clear_now_downloaded_files"))
      composeRule.onNodeWithTag("data_clear_now_downloaded_files").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("confirm_delete_downloaded_files_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("confirm_delete_downloaded_files_button").performClick()
      waitForCondition {
        !vm.uiState.value.dataClearing.isClearing &&
          vm.uiState.value.dataClearing.lastResult?.requestedCategories == setOf(DataClearCategory.DOWNLOADED_FILES) &&
          composeRule.onAllNodesWithTag("specific_customize_fire_switch").fetchSemanticsNodes().isEmpty()
      }

      // Reopen sheet, toggle Customize Fire options -> check DOWNLOADED_FILES & test CACHE failure banner
      composeRule
        .onNodeWithTag("data_clearing_settings_list")
        .performScrollToNode(hasTestTag("data_clearing_specific_row"))
      composeRule.onNodeWithTag("data_clearing_specific_row").performClick()
      waitForCondition {
        composeRule.onAllNodesWithTag("specific_customize_fire_switch").fetchSemanticsNodes().size == 1
      }
      composeRule.onNodeWithTag("specific_customize_fire_switch").performClick()
      composeRule.waitForIdle()
      composeRule
        .onNodeWithTag("specific_data_list")
        .performScrollToNode(hasTestTag("data_clear_checkbox_downloaded_files"))
      composeRule.onNodeWithTag("data_clear_checkbox_downloaded_files").assertIsOff().performClick()
      waitForCondition {
        DataClearCategory.DOWNLOADED_FILES in vm.uiState.value.settings.fireClearCategories
      }

      failToggle.set(1)
      composeRule
        .onNodeWithTag("specific_data_list")
        .performScrollToNode(hasTestTag("data_clear_now_cache"))
      composeRule.onNodeWithTag("data_clear_now_cache").performClick()
      waitForCondition {
        vm.uiState.value.dataClearing.lastResult?.status == DataClearOverallStatus.FAILED
      }
      composeRule
        .onNodeWithTag("data_clearing_settings_list")
        .performScrollToNode(hasTestTag("data_clearing_last_result_banner"))
      composeRule.onNodeWithTag("data_clearing_last_result_banner").assertIsDisplayed()
      composeRule
        .onAllNodesWithText("Cache permission denied", substring = true)
        .onFirst()
        .assertIsDisplayed()

      // 3. Dedicated Automatic Data Clearing screen: clean master switch + 2 group switches + timing dialog
      composeRule
        .onNodeWithTag("data_clearing_settings_list")
        .performScrollToNode(hasTestTag("automatic_data_clearing_row"))
      composeRule.onNodeWithTag("automatic_data_clearing_row").performClick()
      waitForCondition { showAutoClearing.value }
      composeRule.waitForIdle()

      composeRule.onNodeWithTag("auto_clear_master_switch").performClick()
      waitForCondition { vm.uiState.value.settings.autoClearEnabled }
      composeRule.onNodeWithTag("auto_clear_switch_tabs").assertIsDisplayed().assertIsOn()
      composeRule.onNodeWithTag("auto_clear_switch_data").assertIsDisplayed().assertIsOn()

      // Toggling Tabs off leaves Site Data active and removes OPEN_TABS/PRIVATE_SESSION cleanly
      composeRule.onNodeWithTag("auto_clear_switch_tabs").performClick()
      waitForCondition {
        DataClearCategory.OPEN_TABS !in vm.uiState.value.settings.autoClearCategories &&
          DataClearCategory.COOKIES_AND_SITE_AUTH in vm.uiState.value.settings.autoClearCategories
      }
      composeRule.onNodeWithTag("auto_clear_switch_tabs").performClick()
      waitForCondition {
        DataClearCategory.OPEN_TABS in vm.uiState.value.settings.autoClearCategories
      }

      composeRule.onNodeWithTag("auto_clear_when_row").performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("auto_clear_when_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("auto_clear_when_option_app_exit_or_15_mins").performClick()
      waitForCondition {
        vm.uiState.value.settings.autoClearWhen == DataClearWhenOption.APP_EXIT_OR_15_MINS
      }

      // "Delete if…" dialog displays Off + all 9 screen-off options and updates autoClearScreenOff
      composeRule.onNodeWithTag("auto_clear_if_row").performScrollTo().assertIsDisplayed().performClick()
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("auto_clear_if_dialog").assertIsDisplayed()
      listOf(
        DataClearScreenOffOption.OFF to "Off",
        DataClearScreenOffOption.SCREEN_OFF to "Screen off",
        DataClearScreenOffOption.SCREEN_OFF_5_MINS to "Screen off for 5 minutes",
        DataClearScreenOffOption.SCREEN_OFF_10_MINS to "Screen off for 10 minutes",
        DataClearScreenOffOption.SCREEN_OFF_30_MINS to "Screen off for 30 minutes",
        DataClearScreenOffOption.SCREEN_OFF_1_HOUR to "Screen off for 1 hour",
        DataClearScreenOffOption.SCREEN_OFF_3_HOURS to "Screen off for 3 hours",
        DataClearScreenOffOption.SCREEN_OFF_6_HOURS to "Screen off for 6 hours",
        DataClearScreenOffOption.SCREEN_OFF_12_HOURS to "Screen off for 12 hours",
        DataClearScreenOffOption.SCREEN_OFF_1_DAY to "Screen off for 1 day",
      ).forEach { (option, label) ->
        composeRule
          .onNodeWithTag("auto_clear_if_option_${option.name.lowercase()}")
          .performScrollTo()
          .assertIsDisplayed()
          .assert(hasText(label))
      }
      composeRule.onNodeWithTag("auto_clear_if_option_screen_off_1_day").performScrollTo().performClick()
      waitForCondition {
        vm.uiState.value.settings.autoClearScreenOff == DataClearScreenOffOption.SCREEN_OFF_1_DAY
      }
      composeRule.onNodeWithTag("auto_clear_switch_downloaded_files").assertDoesNotExist()
      assertEquals(
        DataClearingPresets.AUTOMATIC_ELIGIBLE_CATEGORIES,
        DataClearingPresets.AUTOMATIC_ELIGIBLE_CATEGORIES.filter { it.allowedInAutomatic },
      )

      // 4. BurnConfirmDialog displays downloaded-files warning, sign-out note, and active-downloads warning
      showBurnDialogOnly.value = true
      composeRule.waitForIdle()
      composeRule.onNodeWithTag("burn_confirm_dialog").assertIsDisplayed()
      composeRule.onNodeWithTag("burn_downloaded_files_warning").assertIsDisplayed()
      composeRule.onNodeWithTag("burn_active_downloads_warning").assertIsDisplayed()
    } finally {
      store.clear()
      Shadows.shadowOf(Looper.getMainLooper()).idle()
      controller.destroyAll()
      db.close()
      dbExecutor.shutdownNow()
      runBlocking { prefs.clearForTest() }
    }
  }
}
