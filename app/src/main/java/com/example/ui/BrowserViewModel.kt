package com.example.ui

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.webkit.ValueCallback
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.BookmarkEntity
import com.example.data.BrowserRepository
import com.example.data.BrowserSettings
import com.example.data.DataClearCategory
import com.example.data.DataClearResult
import com.example.data.DataClearScreenOffOption
import com.example.data.DataClearTrigger
import com.example.data.DataClearWhenOption
import com.example.data.DataClearingPresets
import com.example.data.DownloadEntity
import com.example.data.FilterListEntity
import com.example.data.HistoryEntity
import com.example.data.SavedTabEntity
import com.example.data.SearchEngine
import com.example.data.ShortcutEntity
import com.example.data.SiteProtectionPolicyEntity
import com.example.engine.AutomaticDataClearingManager
import com.example.engine.BrowserEngineCapabilities
import com.example.engine.BrowserEngineController
import com.example.engine.BrowserEngineKind
import com.example.engine.BrowserTabState
import com.example.engine.ChromiumEngineLoader
import com.example.engine.ChromiumRuntimeAvailability
import com.example.engine.DataClearingCoordinator
import com.example.engine.LoadUrlOutcome
import com.example.engine.UrlUtils
import com.example.engine.WebViewCallbacks
import com.example.engine.WebViewController
import com.example.engine.WebViewEngineAdapter
import com.example.engine.adblock.AdBlockPolicy
import com.example.engine.adblock.AdBlockPolicySnapshot
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.EngineLoadOutcome
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListSyncProgress
import com.example.engine.adblock.ListSyncStatus
import com.example.engine.adblock.ProtectionDisableReason
import com.example.engine.adblock.SiteProtectionStatus
import com.example.engine.adblock.SyncOutcome
import com.example.engine.security.DnsPrivacyMonitor
import com.example.engine.security.DnsPrivacyStatus
import com.example.engine.security.FingerprintPolicyResolver
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.HttpsOnlyWarningInfo
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.ResolvedSiteFingerprintPolicy
import com.example.engine.security.SafeBrowsingWarningInfo
import com.example.engine.security.SiteFingerprintOverride
import com.example.engine.security.SslErrorInfo
import com.example.engine.security.WebRtcPolicy
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AdBlockUiState(
  val globalEnabled: Boolean = true,
  val engineInitialized: Boolean = false,
  val cosmeticDocumentStartSupported: Boolean = false,
  val activeRuleSource: EngineRuleSource = EngineRuleSource.NONE,
  val filterLists: List<FilterListEntity> = emptyList(),
  val siteExceptions: List<SiteProtectionPolicyEntity> = emptyList(),
  val syncProgress: FilterListSyncProgress = FilterListSyncProgress(),
  val lastSyncMessage: String? = null,
  val lastSyncIsError: Boolean = false,
) {
  val enabledListCount: Int
    get() = filterLists.count { it.enabled }

  val totalActiveRules: Int
    get() = filterLists.filter { it.enabled }.sumOf { it.ruleCount }

  val lastSuccessfulUpdateAt: Long?
    get() = filterLists.mapNotNull { it.lastUpdatedAt }.maxOrNull()

  val isRefreshing: Boolean
    get() =
      syncProgress.isRefreshing ||
        filterLists.any { it.downloadStatus == FilterListEntity.STATUS_DOWNLOADING }

  val cosmeticAvailable: Boolean
    get() = globalEnabled && engineInitialized
}

data class DataClearingUiState(
  val isClearing: Boolean = false,
  val lastResult: DataClearResult? = null,
)

data class BrowserUiState(
  val tabs: List<BrowserTabState> = listOf(BrowserTabState()),
  val activeTabIndex: Int = 0,
  val shortcuts: List<ShortcutEntity> = emptyList(),
  val hasLoadedShortcuts: Boolean = false,
  val bookmarks: List<BookmarkEntity> = emptyList(),
  val history: List<HistoryEntity> = emptyList(),
  val downloads: List<DownloadEntity> = emptyList(),
  val settings: BrowserSettings = BrowserSettings(),
  val adBlock: AdBlockUiState = AdBlockUiState(),
  val dataClearing: DataClearingUiState = DataClearingUiState(),
  val addressInput: String = "",
  val isEditingAddress: Boolean = false,
  val findInPageVisible: Boolean = false,
  val findQuery: String = "",
  val findActiveMatch: Int = 0,
  val findTotalMatches: Int = 0,
  val pageZoomVisible: Boolean = false,
  val statusMessage: String? = null,
  val isSafeBrowsingSupported: Boolean = false,
  val isMultiProfileSupported: Boolean = false,
  val engineCapabilities: BrowserEngineCapabilities =
    BrowserEngineCapabilities(
      engineKind = BrowserEngineKind.WEBVIEW,
      engineName = "Android System WebView",
      engineVersion = "system",
      supportsWebExtensions = false,
      supportsChromeWebStore = false,
      supportsMultiProfilePrivateTabs = isMultiProfileSupported,
      chromiumAvailability =
        ChromiumRuntimeAvailability.ArtifactNotBundled(
          expectedFactoryClass = ChromiumEngineLoader.EXPECTED_FACTORY_CLASS,
          reason = "Chromium runtime is unbuilt and unavailable; running OBSIDIAN WebView engine.",
        ),
    ),
  val privateUnsupportedDialogVisible: Boolean = false,
  val dnsPrivacyStatus: DnsPrivacyStatus = DnsPrivacyStatus(),
  val sslWarningsByTab: Map<String, SslErrorInfo> = emptyMap(),
  val httpsOnlyWarningsByTab: Map<String, HttpsOnlyWarningInfo> = emptyMap(),
  val safeBrowsingWarningsByTab: Map<String, SafeBrowsingWarningInfo> = emptyMap(),
  val customView: android.view.View? = null,
  val customViewCallback: android.webkit.WebChromeClient.CustomViewCallback? = null,
) {
  val canOpenPrivateTab: Boolean
    get() = isMultiProfileSupported

  val hasActiveDownloads: Boolean
    get() = downloads.any { it.status == DownloadEntity.STATUS_RUNNING }

  val activePrivateTabCount: Int
    get() = tabs.count { it.isPrivate }
  val activeTab: BrowserTabState
    get() = tabs.getOrElse(activeTabIndex) { tabs.first() }

  val activeSslWarning: SslErrorInfo?
    get() = sslWarningsByTab[activeTab.id]

  val activeHttpsOnlyWarning: HttpsOnlyWarningInfo?
    get() = httpsOnlyWarningsByTab[activeTab.id]

  val activeSafeBrowsingWarning: SafeBrowsingWarningInfo?
    get() = safeBrowsingWarningsByTab[activeTab.id]

  val isCurrentPageBookmarked: Boolean
    get() {
      val currentUrl = activeTab.url ?: return false
      return bookmarks.any { it.url == currentUrl }
    }

  val currentSiteHost: String?
    get() = AdBlockPolicy.normalizeTargetHost(activeTab.url)

  val currentSiteProtection: SiteProtectionStatus
    get() {
      val snapshot =
        AdBlockPolicySnapshot(
          globalEnabled = adBlock.globalEnabled,
          sitePolicies = adBlock.siteExceptions.associate { it.hostname to it.protectionEnabled },
        )
      return AdBlockPolicy.resolveProtection(activeTab.url, snapshot)
    }

  val matchedThirdPartyCookieHost: String?
    get() {
      val host = currentSiteHost ?: return null
      val allowedHosts =
        adBlock.siteExceptions.asSequence().filter { it.thirdPartyCookiesAllowed }.map { it.hostname }.toSet()
      if (allowedHosts.isEmpty()) return null
      if (host in allowedHosts) return host
      val isIpV4 = host.all { it.isDigit() || it == '.' }
      val isIpV6 = host.contains(':')
      if (isIpV4 || isIpV6 || !host.contains('.')) return null
      val labels = host.split('.')
      for (i in 1 until labels.size - 1) {
        val candidate = labels.subList(i, labels.size).joinToString(".")
        if (candidate in allowedHosts) return candidate
      }
      return null
    }

  val currentSiteThirdPartyCookiesAllowed: Boolean
    get() = matchedThirdPartyCookieHost != null

  val currentSiteFingerprintPolicy: ResolvedSiteFingerprintPolicy
    get() {
      val overrideMap =
        adBlock.siteExceptions.associate {
          it.hostname to SiteFingerprintOverride.fromStorage(it.fingerprintMode)
        }
      return FingerprintPolicyResolver.resolveForUrl(
        urlOrHost = activeTab.url,
        settings = settings.toFingerprintProtectionSettings(),
        siteOverrides = overrideMap,
      )
    }

  val currentSiteFingerprintOverride: SiteFingerprintOverride
    get() = currentSiteFingerprintPolicy.overrideMode
}

class BrowserViewModel(
  private val repository: BrowserRepository,
  val webViewController: WebViewController,
  private val adBlockRuntime: AdBlockRuntime? = null,
  private val filterListManager: FilterListManager? = null,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val dnsPrivacyMonitor: DnsPrivacyMonitor? = null,
  val engineController: BrowserEngineController = WebViewEngineAdapter(webViewController),
  private val dataClearingCoordinator: DataClearingCoordinator? = null,
  private val automaticDataClearingManager: AutomaticDataClearingManager? = null,
) : ViewModel(), WebViewCallbacks {

  private val _uiState =
    MutableStateFlow(
      BrowserUiState(
        isSafeBrowsingSupported = engineController.isSafeBrowsingFeatureSupported,
        isMultiProfileSupported = engineController.isMultiProfileIsolationSupported,
        engineCapabilities = engineController.capabilities,
        dnsPrivacyStatus = dnsPrivacyMonitor?.statusFlow?.value ?: DnsPrivacyStatus(),
      )
    )
  val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

  private val _tabThumbnails = MutableStateFlow<Map<String, android.graphics.Bitmap>>(emptyMap())
  val tabThumbnails: StateFlow<Map<String, android.graphics.Bitmap>> = _tabThumbnails.asStateFlow()

  var pendingFileChooserCallback: ValueCallback<Array<Uri>>? = null
    private set

  @Volatile private var tabsMutatedBeforeRestore = false
  private val clearEpoch = AtomicLong(0L)
  private val isInitialClearPending = MutableStateFlow(automaticDataClearingManager != null)
  @Volatile private var fallbackCoordinator: DataClearingCoordinator? = null
  private var homeShortcutPageSaveJob: Job? = null
  @Volatile private var pendingShortcutPage: Int? = null

  private var onFileChooserRequested: ((Array<String>?, Boolean) -> Unit)? = null

  init {
    viewModelScope.launch {
      try {
        automaticDataClearingManager?.awaitPendingForegroundClear()
        withContext(ioDispatcher) { repository.consumePendingAutoClearNotice() }
        repository.ensureDefaultShortcuts()
        filterListManager?.ensureCatalogSeeded()
        restoreTabs()
      } finally {
        isInitialClearPending.value = false
      }
    }

    dataClearingCoordinator?.let { coordinator ->
      viewModelScope.launch {
        coordinator.isClearing.collect { clearing ->
          _uiState.update { state ->
            state.copy(dataClearing = state.dataClearing.copy(isClearing = clearing))
          }
        }
      }
      viewModelScope.launch {
        coordinator.clearingEvents.collect { result ->
          if (
            result.trigger == DataClearTrigger.AUTOMATIC_APP_EXIT ||
              result.trigger == DataClearTrigger.AUTOMATIC_BACKGROUND ||
              result.trigger == DataClearTrigger.AUTOMATIC_SCREEN_OFF
          ) {
            applyTabResetAfterExternalClear(result.succeededCategories)
            withContext(ioDispatcher) { repository.consumePendingAutoClearNotice() }
            _uiState.update { state ->
              state.copy(
                dataClearing = state.dataClearing.copy(lastResult = result),
              )
            }
          }
        }
      }
    }

    viewModelScope.launch {
      val autoClearRunningFlow =
        automaticDataClearingManager?.isAutoClearRunning ?: flowOf(false)
      val coordinatorClearingFlow =
        dataClearingCoordinator?.isClearing ?: flowOf(false)
      val hideHistoryDuringClearFlow =
        combine(
          isInitialClearPending,
          autoClearRunningFlow,
          coordinatorClearingFlow,
        ) { initialPending, autoRunning, coordinatorClearing ->
          initialPending || autoRunning || coordinatorClearing
        }

      combine(
        combine(
          repository.shortcuts,
          repository.bookmarks,
          repository.history,
          repository.downloads,
          repository.settings,
        ) { shortcuts, bookmarks, history, downloads, settings ->
          Quint(shortcuts, bookmarks, history, downloads, settings)
        },
        hideHistoryDuringClearFlow,
      ) { (shortcuts, bookmarks, history, downloads, settings), hideHistoryDuringClear ->
        val prevVersion = adBlockRuntime?.policyVersion
        adBlockRuntime?.setGlobalEnabled(settings.adBlockEnabled)
        adBlockRuntime?.updateNetworkPrivacySettings(
          webSocketProtection = settings.webSocketProtectionEnabled,
          dnsTrackerProtection = settings.dnsTrackerProtectionEnabled,
        )
        engineController.setWebRtcPolicy(settings.webRtcPolicy)
        engineController.setFingerprintSettings(settings.toFingerprintProtectionSettings())
        if (adBlockRuntime != null && adBlockRuntime.policyVersion != prevVersion) {
          engineController.onAdBlockPolicyChanged()
        }
        _uiState.value.tabs.forEach { tab ->
          engineController.syncTabHttpsMode(tab.id, settings.httpsUpgradeMode)
        }
        val effectiveHomePage =
          if (homeShortcutPageSaveJob?.isActive == true) {
            pendingShortcutPage ?: settings.homeShortcutPage
          } else {
            pendingShortcutPage = null
            settings.homeShortcutPage
          }
        val effectiveSettings =
          if (settings.homeShortcutPage == effectiveHomePage) settings
          else settings.copy(homeShortcutPage = effectiveHomePage)
        val visibleHistory = if (hideHistoryDuringClear) emptyList() else history
        _uiState.update { state ->
          state.copy(
            shortcuts = shortcuts,
            hasLoadedShortcuts = true,
            bookmarks = bookmarks,
            history = visibleHistory,
            downloads = downloads,
            settings = effectiveSettings,
            isSafeBrowsingSupported = engineController.isSafeBrowsingFeatureSupported,
            isMultiProfileSupported = engineController.isMultiProfileIsolationSupported,
            engineCapabilities = engineController.capabilities,
            adBlock = buildUpdatedAdBlockState(state.adBlock, globalEnabled = settings.adBlockEnabled),
          )
        }
      }.collect {}
    }

    dnsPrivacyMonitor?.let { monitor ->
      viewModelScope.launch {
        monitor.statusFlow.collect { dnsStatus ->
          _uiState.update { it.copy(dnsPrivacyStatus = dnsStatus) }
        }
      }
    }

    viewModelScope.launch {
      val listsFlow = filterListManager?.filterLists ?: flowOf(emptyList())
      val syncFlow = filterListManager?.syncProgress ?: flowOf(FilterListSyncProgress())
      combine(
        listsFlow,
        repository.siteProtectionPolicies,
        syncFlow,
      ) { lists, exceptions, syncProgress ->
        Triple(lists, exceptions, syncProgress)
      }.collect { (lists, exceptions, syncProgress) ->
        val policyMap = exceptions.associate { it.hostname to it.protectionEnabled }
        val cookieMap = exceptions.filter { it.thirdPartyCookiesAllowed }.associate { it.hostname to true }
        val fpOverrideMap =
          exceptions.associate {
            it.hostname to SiteFingerprintOverride.fromStorage(it.fingerprintMode)
          }
        engineController.setThirdPartyCookiePolicies(cookieMap)
        engineController.setSiteFingerprintOverrides(fpOverrideMap)
        val prevVersion = adBlockRuntime?.policyVersion
        adBlockRuntime?.setSitePolicies(policyMap)
        if (adBlockRuntime != null && adBlockRuntime.policyVersion != prevVersion) {
          engineController.onAdBlockPolicyChanged()
        }
        _uiState.update { state ->
          state.copy(
            adBlock =
              buildUpdatedAdBlockState(
                state.adBlock,
                filterLists = lists,
                siteExceptions = exceptions,
                syncProgress = syncProgress,
              )
          )
        }
      }
    }
  }

  private suspend fun restoreTabs() {
    val saved = repository.getSavedTabs()
    if (tabsMutatedBeforeRestore) return
    if (saved.isNotEmpty()) {
      val restoredTabs =
        saved.map { entity ->
          BrowserTabState(
            id = entity.id,
            title = entity.title,
            url = entity.url,
          )
        }
      val activeIdx = saved.indexOfFirst { it.isActive }.takeIf { it >= 0 } ?: 0
      val activeUrl = restoredTabs[activeIdx].url ?: ""
      _uiState.update { state ->
        if (tabsMutatedBeforeRestore) {
          state
        } else {
          state.copy(
            tabs = restoredTabs,
            activeTabIndex = activeIdx,
            addressInput = activeUrl,
          )
        }
      }
    } else if (!tabsMutatedBeforeRestore) {
      persistTabs()
    }
  }

  private fun persistTabs() {
    if (isDataClearingActive()) return
    val startEpoch = clearEpoch.get()
    val snapshot = _uiState.value
    val activeTabId = snapshot.tabs.getOrNull(snapshot.activeTabIndex)?.id
    val nonPrivateTabs = snapshot.tabs.filterNot { it.isPrivate }
    val entities =
      nonPrivateTabs.mapIndexed { index, tab ->
        SavedTabEntity(
          id = tab.id,
          title = tab.title,
          url = tab.url,
          isActive = tab.id == activeTabId || (index == 0 && nonPrivateTabs.none { it.id == activeTabId }),
          sortOrder = index,
        )
      }
    viewModelScope.launch(ioDispatcher) {
      if (!isDataClearingActive() && clearEpoch.get() == startEpoch) {
        repository.saveTabs(entities)
      }
    }
  }

  fun attachFileChooserLauncher(launcher: (Array<String>?, Boolean) -> Unit) {
    onFileChooserRequested = launcher
  }

  fun deliverFileChooserResult(uris: Array<Uri>?) {
    pendingFileChooserCallback?.onReceiveValue(uris)
    pendingFileChooserCallback = null
  }

  fun onAddressFocusChanged(focused: Boolean) {
    _uiState.update { state ->
      val nextInput =
        if (focused) {
          state.activeTab.url ?: ""
        } else {
          state.activeTab.url ?: ""
        }
      state.copy(
        isEditingAddress = focused,
        addressInput = nextInput,
      )
    }
  }

  fun onAddressInputChanged(input: String) {
    _uiState.update { it.copy(addressInput = input) }
  }

  fun submitAddress(rawInput: String = _uiState.value.addressInput) {
    if (isDataClearingActive()) return
    val resolved = UrlUtils.resolveInputToUrl(rawInput, _uiState.value.settings.searchEngine)
    if (resolved.isBlank()) return
    loadUrlInActiveTab(resolved)
    _uiState.update { it.copy(isEditingAddress = false) }
  }

  fun loadUrlInActiveTab(url: String) {
    if (isDataClearingActive()) return
    tabsMutatedBeforeRestore = true
    val normalized = UrlUtils.normalizeShortcutUrl(url)
    if (normalized.isBlank()) return
    hideCustomView()
    val currentTab = _uiState.value.activeTab
    engineController.syncTabHttpsMode(currentTab.id, _uiState.value.settings.httpsUpgradeMode)
    _uiState.value.safeBrowsingWarningsByTab[currentTab.id]?.let { pending ->
      engineController.resolveSafeBrowsingWarning(currentTab.id, pending.requestId, proceed = false)
    }
    when (val outcome = engineController.evaluateAndLoadUrl(currentTab.id, normalized)) {
      is LoadUrlOutcome.Allowed -> {
        val effectiveUrl = outcome.effectiveUrl
        updateTab(currentTab.id) {
          it.copy(
            url = effectiveUrl,
            title = UrlUtils.extractDisplayHost(effectiveUrl),
            isLoading = true,
            progress = 10,
            errorMessage = null,
            rendererCrashCount = 0,
          )
        }
        _uiState.update {
          it.copy(
            addressInput = effectiveUrl,
            isEditingAddress = false,
            findInPageVisible = false,
            findQuery = "",
            pageZoomVisible = false,
            sslWarningsByTab = it.sslWarningsByTab - currentTab.id,
            httpsOnlyWarningsByTab = it.httpsOnlyWarningsByTab - currentTab.id,
            safeBrowsingWarningsByTab = it.safeBrowsingWarningsByTab - currentTab.id,
          )
        }
        markAppUsedAsync()
        persistTabs()
      }
      is LoadUrlOutcome.Blocked -> {
        _uiState.update { it.copy(isEditingAddress = false) }
        val host = UrlUtils.extractDisplayHost(outcome.blockedUrl).ifBlank { outcome.blockedUrl }
        showStatus("Blocked navigation to $host")
      }
      is LoadUrlOutcome.BlockedUnsafeScheme -> {
        _uiState.update { it.copy(isEditingAddress = false) }
        showStatus("Blocked unsafe link (${outcome.scheme})")
      }
      is LoadUrlOutcome.ExternalHandled -> {
        _uiState.update { it.copy(isEditingAddress = false) }
      }
    }
  }

  fun openInNewTab(url: String? = null) {
    openNewTabInternal(url = url, approvedPopup = false, isPrivate = false)
  }

  fun dismissPrivateUnsupportedDialog() {
    _uiState.update { it.copy(privateUnsupportedDialogVisible = false) }
  }

  fun openPrivateUnsupportedInfo() {
    _uiState.update { it.copy(privateUnsupportedDialogVisible = true) }
  }

  fun openNewPrivateTab(url: String? = null) {
    openNewTabInternal(url = url, approvedPopup = false, isPrivate = true)
  }

  private fun openNewTabInternal(
    url: String? = null,
    approvedPopup: Boolean,
    isPrivate: Boolean,
  ) {
    if (isDataClearingActive()) return
    if (isPrivate && !engineController.isMultiProfileIsolationSupported) {
      _uiState.update {
        it.copy(
          isMultiProfileSupported = false,
          privateUnsupportedDialogVisible = true,
          statusMessage = "Private browsing is disabled: WebView profile isolation is unsupported on this device.",
        )
      }
      return
    }
    hideCustomView()
    tabsMutatedBeforeRestore = true
    val newTabId = UUID.randomUUID().toString()
    val normalized = url?.let { UrlUtils.normalizeShortcutUrl(it) }?.takeIf { it.isNotBlank() }
    val resolvedUrl =
      if (normalized != null) {
        if (approvedPopup) {
          engineController.markPopupTargetApproved(newTabId, normalized)
        }
        engineController.syncTabHttpsMode(newTabId, _uiState.value.settings.httpsUpgradeMode)
        when (val outcome = engineController.evaluateAndLoadUrl(newTabId, normalized)) {
          is LoadUrlOutcome.Allowed -> {
            if (approvedPopup) {
              engineController.markPopupTargetApproved(newTabId, outcome.effectiveUrl)
            }
            outcome.effectiveUrl
          }
          is LoadUrlOutcome.Blocked -> {
            val host = UrlUtils.extractDisplayHost(outcome.blockedUrl).ifBlank { outcome.blockedUrl }
            showStatus("Blocked navigation to $host")
            return
          }
          is LoadUrlOutcome.BlockedUnsafeScheme -> {
            showStatus("Blocked unsafe link (${outcome.scheme})")
            return
          }
          is LoadUrlOutcome.ExternalHandled -> return
        }
      } else {
        null
      }

    if (isPrivate) {
      val registeredProfile = engineController.registerPrivateTab(newTabId)
      if (registeredProfile == null) {
        _uiState.update {
          it.copy(
            isMultiProfileSupported = false,
            privateUnsupportedDialogVisible = true,
            statusMessage = "Private browsing is disabled: WebView profile isolation is unsupported on this device.",
          )
        }
        return
      }
    }

    captureActiveTabThumbnail()

    val newTab =
      BrowserTabState(
        id = newTabId,
        title = if (resolvedUrl == null) "Home" else UrlUtils.extractDisplayHost(resolvedUrl),
        url = resolvedUrl,
        isLoading = resolvedUrl != null,
        progress = if (resolvedUrl != null) 10 else 0,
        desktopMode = _uiState.value.settings.desktopModeDefault,
        isPrivate = isPrivate,
      )
    _uiState.update { state ->
      val updated = state.tabs + newTab
      state.copy(
        tabs = updated,
        activeTabIndex = updated.lastIndex,
        addressInput = resolvedUrl ?: "",
        isEditingAddress = false,
        findInPageVisible = false,
        pageZoomVisible = false,
      )
    }
    markAppUsedAsync()
    persistTabs()
  }

  fun handleExternalUrl(url: String) {
    val normalized = UrlUtils.normalizeShortcutUrl(url)
    if (normalized.isBlank()) return
    val active = _uiState.value.activeTab
    if (active.isHomePage) {
      loadUrlInActiveTab(normalized)
    } else {
      openInNewTab(normalized)
    }
  }

  fun captureActiveTabThumbnail() {
    val active = _uiState.value.activeTab
    if (active.isHomePage) {
      _tabThumbnails.update { if (active.id in it) it - active.id else it }
      return
    }
    val snapshot = engineController.captureTabThumbnail(active.id) ?: return
    _tabThumbnails.update { it + (active.id to snapshot) }
  }

  fun selectTab(tabId: String) {
    hideCustomView()
    captureActiveTabThumbnail()
    val index = _uiState.value.tabs.indexOfFirst { it.id == tabId }
    if (index >= 0) {
      val target = _uiState.value.tabs[index]
      _uiState.update {
        it.copy(
          activeTabIndex = index,
          addressInput = target.url ?: "",
          isEditingAddress = false,
          findInPageVisible = false,
          findQuery = "",
          pageZoomVisible = false,
        )
      }
      persistTabs()
    }
  }

  fun closeTab(tabId: String) {
    closeTabs(setOf(tabId))
  }

  fun closeTabs(tabIds: Set<String>) {
    if (tabIds.isEmpty()) return
    tabsMutatedBeforeRestore = true
    val currentState = _uiState.value
    if (currentState.activeTab.id in tabIds) {
      hideCustomView()
    }
    val closingAnyPrivate = currentState.tabs.any { it.id in tabIds && it.isPrivate }
    val otherPrivateRemaining = currentState.tabs.any { it.id !in tabIds && it.isPrivate }
    tabIds.forEach { engineController.destroyTab(it) }
    _tabThumbnails.update { it - tabIds }
    val clearedPrivateSession = closingAnyPrivate && !otherPrivateRemaining
    _uiState.update { state ->
      val nextSsl = state.sslWarningsByTab - tabIds
      val nextHttpsOnly = state.httpsOnlyWarningsByTab - tabIds
      val nextSafeBrowsing = state.safeBrowsingWarningsByTab - tabIds
      val nextStatus =
        if (clearedPrivateSession) "Private browsing data cleared"
        else state.statusMessage
      val remaining = state.tabs.filterNot { it.id in tabIds }
      if (remaining.isEmpty()) {
        val freshTab = BrowserTabState(desktopMode = state.settings.desktopModeDefault)
        state.copy(
          tabs = listOf(freshTab),
          activeTabIndex = 0,
          addressInput = "",
          isEditingAddress = false,
          findInPageVisible = false,
          pageZoomVisible = false,
          sslWarningsByTab = emptyMap(),
          httpsOnlyWarningsByTab = emptyMap(),
          safeBrowsingWarningsByTab = emptyMap(),
          statusMessage = nextStatus,
        )
      } else {
        val prevActiveId = state.activeTab.id
        val nextIndex =
          remaining.indexOfFirst { it.id == prevActiveId }.takeIf { it >= 0 }
            ?: state.activeTabIndex.coerceIn(remaining.indices)
        val nextActive = remaining[nextIndex]
        state.copy(
          tabs = remaining,
          activeTabIndex = nextIndex,
          addressInput = nextActive.url ?: "",
          isEditingAddress = false,
          findInPageVisible = false,
          pageZoomVisible = false,
          sslWarningsByTab = nextSsl,
          httpsOnlyWarningsByTab = nextHttpsOnly,
          safeBrowsingWarningsByTab = nextSafeBrowsing,
          statusMessage = nextStatus,
        )
      }
    }
    persistTabs()
  }

  fun closeAllTabsInMode(isPrivate: Boolean) {
    val idsToClose = _uiState.value.tabs.filter { it.isPrivate == isPrivate }.map { it.id }.toSet()
    if (idsToClose.isNotEmpty()) {
      closeTabs(idsToClose)
    }
  }

  fun closeAllTabs() {
    tabsMutatedBeforeRestore = true
    hideCustomView()
    _uiState.value.tabs.forEach { engineController.destroyTab(it.id) }
    _tabThumbnails.value = emptyMap()
    val fresh = BrowserTabState(desktopMode = _uiState.value.settings.desktopModeDefault)
    _uiState.update {
      it.copy(
        tabs = listOf(fresh),
        activeTabIndex = 0,
        addressInput = "",
        isEditingAddress = false,
        findInPageVisible = false,
        pageZoomVisible = false,
        sslWarningsByTab = emptyMap(),
        httpsOnlyWarningsByTab = emptyMap(),
        safeBrowsingWarningsByTab = emptyMap(),
      )
    }
    persistTabs()
  }

  fun navigateHome() {
    hideCustomView()
    val active = _uiState.value.activeTab
    engineController.stopLoading(active.id)
    engineController.clearFindMatches(active.id)
    engineController.resetTabToHome(active.id)
    _tabThumbnails.update { it - active.id }
    updateTab(active.id) {
      it.copy(
        title = "Home",
        url = null,
        isLoading = false,
        progress = 0,
        canGoBack = false,
        canGoForward = false,
        webViewGeneration = it.webViewGeneration + 1,
        errorMessage = null,
      )
    }
    _uiState.update {
      it.copy(
        addressInput = "",
        isEditingAddress = false,
        findInPageVisible = false,
        findQuery = "",
        pageZoomVisible = false,
        sslWarningsByTab = it.sslWarningsByTab - active.id,
        httpsOnlyWarningsByTab = it.httpsOnlyWarningsByTab - active.id,
        safeBrowsingWarningsByTab = it.safeBrowsingWarningsByTab - active.id,
      )
    }
    persistTabs()
  }

  fun toggleCurrentSiteThirdPartyCookies() {
    val state = _uiState.value
    val active = state.activeTab
    val currentHost = state.currentSiteHost ?: return
    val matchedHost = state.matchedThirdPartyCookieHost
    val currentAllowed = matchedHost != null
    val targetHost = matchedHost ?: currentHost
    val nextAllowed = !currentAllowed

    viewModelScope.launch(ioDispatcher) {
      repository.setSiteThirdPartyCookies(targetHost, nextAllowed)
      val policies = repository.getSiteProtectionPolicies()
      val cookieMap = policies.filter { it.thirdPartyCookiesAllowed }.associate { it.hostname to true }
      withContext(Dispatchers.Main) {
        engineController.setThirdPartyCookiePolicies(cookieMap)
        if (!active.isHomePage && engineController.hasTabView(active.id)) {
          engineController.reload(active.id)
        }
        showStatus(
          if (nextAllowed) "Third-party cookies allowed for $targetHost"
          else "Third-party cookies blocked for $targetHost"
        )
      }
    }
  }

  fun setCurrentSiteFingerprintOverride(override: SiteFingerprintOverride) {
    val state = _uiState.value
    val active = state.activeTab
    val resolved = state.currentSiteFingerprintPolicy
    val currentHost = resolved.normalizedHost ?: return
    val matchedPolicyHost = resolved.matchedPolicyHost
    val targetHost =
      if (override == SiteFingerprintOverride.DEFAULT && matchedPolicyHost != null) {
        matchedPolicyHost
      } else {
        currentHost
      }

    viewModelScope.launch(ioDispatcher) {
      repository.setSiteFingerprintOverride(targetHost, override)
      val policies = repository.getSiteProtectionPolicies()
      val fpMap =
        policies.associate {
          it.hostname to SiteFingerprintOverride.fromStorage(it.fingerprintMode)
        }
      withContext(Dispatchers.Main) {
        engineController.setSiteFingerprintOverrides(fpMap)
        if (!active.isHomePage && engineController.hasTabView(active.id)) {
          engineController.reload(active.id)
        }
        val msg =
          when (override) {
            SiteFingerprintOverride.DEFAULT ->
              "Anti-fingerprinting uses global setting for $targetHost"
            SiteFingerprintOverride.STRICT ->
              "Strict anti-fingerprinting enabled for $targetHost"
            SiteFingerprintOverride.DISABLED ->
              "Anti-fingerprinting disabled for $targetHost"
          }
        showStatus(msg)
      }
    }
  }

  fun goBack(dismissEditingOnly: Boolean = true): Boolean {
    val state = _uiState.value
    if (state.isEditingAddress) {
      onAddressFocusChanged(false)
      if (dismissEditingOnly) {
        return true
      }
    }
    if (state.pageZoomVisible) {
      closePageZoom()
      if (dismissEditingOnly) {
        return true
      }
    }
    if (state.findInPageVisible) {
      closeFindInPage()
      if (dismissEditingOnly) {
        return true
      }
    }
    val active = state.activeTab
    if (active.isHomePage) return false
    if (engineController.goBack(active.id)) {
      if (active.errorMessage != null) {
        updateTab(active.id) {
          it.copy(
            errorMessage = null,
            isLoading = true,
            progress = 10,
          )
        }
      }
      return true
    }
    navigateHome()
    return true
  }

  fun goForward() {
    val active = _uiState.value.activeTab
    if (!active.isHomePage) {
      engineController.goForward(active.id)
    }
  }

  fun reloadOrStop() {
    if (isDataClearingActive()) return
    val active = _uiState.value.activeTab
    if (active.isHomePage) return
    hideCustomView()
    if (active.isLoading) {
      engineController.stopLoading(active.id)
      updateTab(active.id) { it.copy(isLoading = false, progress = 0) }
    } else if (!engineController.hasTabView(active.id)) {
      updateTab(active.id) {
        it.copy(
          errorMessage = null,
          isLoading = true,
          progress = 10,
          rendererCrashCount = 0,
          webViewGeneration = it.webViewGeneration + 1,
        )
      }
    } else {
      updateTab(active.id) {
        it.copy(errorMessage = null, isLoading = true, progress = 10, rendererCrashCount = 0)
      }
      engineController.reload(active.id)
    }
  }

  fun toggleDesktopMode() {
    val active = _uiState.value.activeTab
    val nextDesktop = !active.desktopMode
    val currentSettings = _uiState.value.settings
    updateTab(active.id) { it.copy(desktopMode = nextDesktop) }
    engineController.setDesktopMode(
      tabId = active.id,
      settings = currentSettings,
      enabled = nextDesktop,
      reloadIfLoaded = !active.isHomePage,
    )
    showStatus(if (nextDesktop) "Desktop site enabled" else "Mobile site enabled")
  }

  fun toggleBookmarkCurrentPage() {
    val active = _uiState.value.activeTab
    val url = active.url ?: return
    viewModelScope.launch {
      val added = repository.toggleBookmark(active.title, url)
      showStatus(if (added) "Bookmarked" else "Bookmark removed")
    }
  }

  fun addBookmark(title: String, url: String) {
    val normalized = UrlUtils.normalizeShortcutUrl(url)
    if (normalized.isBlank()) return
    viewModelScope.launch {
      repository.addBookmark(title.ifBlank { UrlUtils.extractDisplayHost(normalized) }, normalized)
      showStatus("Bookmark added")
    }
  }

  fun deleteBookmark(id: Long) {
    viewModelScope.launch { repository.deleteBookmark(id) }
  }

  fun addShortcut(title: String, url: String) {
    val normalized = UrlUtils.normalizeShortcutUrl(url)
    if (title.isBlank() || normalized.isBlank()) return
    viewModelScope.launch {
      repository.addShortcut(title, normalized)
      val count = repository.shortcuts.first().size
      val targetPage = ShortcutPagination.pageIndexForShortcutIndex((count - 1).coerceAtLeast(0))
      setHomeShortcutPageInternal(targetPage)
      showStatus("Shortcut added")
    }
  }

  fun editShortcut(id: Long, title: String, url: String) {
    val normalized = UrlUtils.normalizeShortcutUrl(url)
    if (title.isBlank() || normalized.isBlank()) return
    viewModelScope.launch {
      if (repository.updateShortcut(id, title, normalized)) {
        showStatus("Shortcut updated")
      }
    }
  }

  fun moveShortcut(id: Long, delta: Int) {
    viewModelScope.launch {
      val newIndex = repository.moveShortcut(id, delta) ?: return@launch
      val targetPage = ShortcutPagination.pageIndexForShortcutIndex(newIndex)
      if (_uiState.value.settings.homeShortcutPage != targetPage) {
        setHomeShortcutPageInternal(targetPage)
      }
    }
  }

  fun reorderShortcut(fromIndex: Int, toIndex: Int) {
    viewModelScope.launch {
      if (repository.reorderShortcut(fromIndex, toIndex)) {
        val targetPage = ShortcutPagination.pageIndexForShortcutIndex(toIndex)
        if (_uiState.value.settings.homeShortcutPage != targetPage) {
          setHomeShortcutPageInternal(targetPage)
        }
      }
    }
  }

  fun setHomeShortcutPage(page: Int) {
    val safePage = page.coerceAtLeast(0)
    if (_uiState.value.settings.homeShortcutPage == safePage) return
    setHomeShortcutPageInternal(safePage)
  }

  private fun setHomeShortcutPageInternal(safePage: Int) {
    pendingShortcutPage = safePage
    _uiState.update { state ->
      if (state.settings.homeShortcutPage == safePage) state
      else state.copy(settings = state.settings.copy(homeShortcutPage = safePage))
    }
    homeShortcutPageSaveJob?.cancel()
    homeShortcutPageSaveJob =
      viewModelScope.launch {
        repository.setHomeShortcutPage(safePage)
        if (pendingShortcutPage == safePage) {
          pendingShortcutPage = null
        }
      }
  }

  fun deleteShortcut(id: Long) {
    viewModelScope.launch {
      repository.deleteShortcut(id)
      val remainingCount = repository.shortcuts.first().size
      val maxPage = (ShortcutPagination.pageCountForShortcuts(remainingCount) - 1).coerceAtLeast(0)
      if (_uiState.value.settings.homeShortcutPage > maxPage) {
        setHomeShortcutPageInternal(maxPage)
      }
      showStatus("Shortcut removed")
    }
  }

  fun addQuickAccessShortcut(title: String, url: String) {
    val cleanTitle = title.trim()
    val normalized = UrlUtils.normalizeShortcutUrl(url)
    if (cleanTitle.isBlank() || normalized.isBlank()) return
    viewModelScope.launch {
      repository.addQuickAccessShortcut(cleanTitle, normalized)
      showStatus("Shortcut added")
    }
  }

  fun moveQuickAccessShortcut(id: String, delta: Int) {
    viewModelScope.launch {
      repository.moveQuickAccessShortcut(id, delta)
    }
  }

  fun deleteQuickAccessShortcut(id: String) {
    viewModelScope.launch {
      repository.deleteQuickAccessShortcut(id)
      showStatus("Shortcut removed")
    }
  }

  fun deleteHistoryItem(id: Long) {
    viewModelScope.launch { repository.deleteHistoryItem(id) }
  }

  fun clearHistory() {
    viewModelScope.launch {
      repository.clearHistory()
      showStatus("History cleared")
    }
  }

  fun deleteDownload(id: Long) {
    viewModelScope.launch { repository.deleteDownload(id) }
  }

  fun refreshDownloadStatuses(context: Context) {
    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return
    val running = _uiState.value.downloads.filter { it.status == DownloadEntity.STATUS_RUNNING }
    if (running.isEmpty()) return

    viewModelScope.launch(ioDispatcher) {
      running.forEach { item ->
        val query = DownloadManager.Query().setFilterById(item.systemDownloadId)
        dm.query(query)?.use { cursor ->
          if (cursor.moveToFirst()) {
            val statusCol = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val totalCol = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val uriCol = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
            val sysStatus = if (statusCol >= 0) cursor.getInt(statusCol) else -1
            val totalBytes = if (totalCol >= 0) cursor.getLong(totalCol) else item.totalBytes
            val localUri = if (uriCol >= 0) cursor.getString(uriCol) else item.localUri
            val mappedStatus =
              when (sysStatus) {
                DownloadManager.STATUS_SUCCESSFUL -> DownloadEntity.STATUS_COMPLETED
                DownloadManager.STATUS_FAILED -> DownloadEntity.STATUS_FAILED
                else -> DownloadEntity.STATUS_RUNNING
              }
            if (mappedStatus != item.status || totalBytes != item.totalBytes) {
              repository.updateDownloadStatus(
                systemDownloadId = item.systemDownloadId,
                status = mappedStatus,
                totalBytes = totalBytes,
                localUri = localUri,
              )
            }
          }
        }
      }
    }
  }

  fun burnAllData(context: Context) {
    clearWithConfiguredFireOptions(context)
  }

  fun clearWithConfiguredFireOptions(context: Context) {
    val categories = _uiState.value.settings.fireClearCategories
    clearSelectedCategories(
      context = context,
      categories = categories,
      trigger = DataClearTrigger.FIRE_BUTTON,
    )
  }

  fun clearSingleCategory(context: Context, category: DataClearCategory) {
    clearSelectedCategories(
      context = context,
      categories = setOf(category),
      trigger = DataClearTrigger.MANUAL_SINGLE_CATEGORY,
    )
  }

  fun clearSelectedCategories(
    context: Context,
    categories: Set<DataClearCategory>,
    trigger: DataClearTrigger = DataClearTrigger.MANUAL_SELECTED,
  ) {
    if (categories.isEmpty()) {
      showStatus("Select at least one category to clear.")
      return
    }
    if (isDataClearingActive()) {
      showStatus("Data clearing is already in progress.")
      return
    }
    if (DataClearCategory.OPEN_TABS in categories || DataClearCategory.PRIVATE_SESSION in categories) {
      hideCustomView()
    }
    val coordinator = resolveCoordinator(context)
    viewModelScope.launch {
      val result =
        coordinator.clear(
          categories = categories,
          trigger = trigger,
          onBeforeClear = { targetCategories ->
            applyTabResetBeforeClear(targetCategories)
          },
        )
      _uiState.update { state ->
        state.copy(
          dataClearing = state.dataClearing.copy(lastResult = result),
          statusMessage = result.formatUserMessage(),
        )
      }
    }
  }

  fun setFireClearCategoryEnabled(category: DataClearCategory, enabled: Boolean) {
    val current = _uiState.value.settings.fireClearCategories
    val updated = if (enabled) current + category else current - category
    viewModelScope.launch(ioDispatcher) {
      repository.setFireClearCategories(updated)
    }
  }

  fun setAutoClearEnabled(enabled: Boolean) {
    if (!enabled) {
      automaticDataClearingManager?.cancelScheduledBackgroundClear()
      automaticDataClearingManager?.cancelScheduledScreenOffClear()
    }
    viewModelScope.launch(ioDispatcher) {
      repository.setAutoClearEnabled(enabled)
      if (enabled) {
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  fun setAutoClearTabsEnabled(enabled: Boolean) {
    val tabGroup = setOf(DataClearCategory.OPEN_TABS, DataClearCategory.PRIVATE_SESSION)
    val current = _uiState.value.settings.autoClearCategories
    val updated =
      DataClearingPresets.sanitizeAutomaticCategories(
        if (enabled) current + tabGroup else current - tabGroup
      )
    viewModelScope.launch(ioDispatcher) {
      repository.setAutoClearCategories(updated)
      if (updated.isEmpty()) {
        repository.setAutoClearEnabled(false)
      } else {
        repository.setAutoClearEnabled(true)
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  fun setAutoClearSiteDataEnabled(enabled: Boolean) {
    val dataGroup =
      setOf(
        DataClearCategory.COOKIES_AND_SITE_AUTH,
        DataClearCategory.SITE_STORAGE,
        DataClearCategory.CACHE,
        DataClearCategory.BROWSING_HISTORY,
      )
    val current = _uiState.value.settings.autoClearCategories
    val updated =
      DataClearingPresets.sanitizeAutomaticCategories(
        if (enabled) current + dataGroup else current - dataGroup
      )
    viewModelScope.launch(ioDispatcher) {
      repository.setAutoClearCategories(updated)
      if (updated.isEmpty()) {
        repository.setAutoClearEnabled(false)
      } else {
        repository.setAutoClearEnabled(true)
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  fun setAutoClearCategoryEnabled(category: DataClearCategory, enabled: Boolean) {
    if (!category.allowedInAutomatic) return
    val current = _uiState.value.settings.autoClearCategories
    val updated =
      DataClearingPresets.sanitizeAutomaticCategories(
        if (enabled) current + category else current - category
      )
    viewModelScope.launch(ioDispatcher) {
      repository.setAutoClearCategories(updated)
      if (updated.isNotEmpty() && _uiState.value.settings.autoClearEnabled) {
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  fun setAutoClearWhen(option: DataClearWhenOption) {
    viewModelScope.launch(ioDispatcher) {
      repository.setAutoClearWhen(option)
      if (_uiState.value.settings.autoClearEnabled) {
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  fun setAutoClearScreenOff(option: DataClearScreenOffOption) {
    if (option == DataClearScreenOffOption.OFF) {
      automaticDataClearingManager?.cancelScheduledScreenOffClear()
    }
    viewModelScope.launch(ioDispatcher) {
      repository.setAutoClearScreenOff(option)
      if (option != DataClearScreenOffOption.OFF && _uiState.value.settings.autoClearEnabled) {
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  private fun isDataClearingActive(): Boolean =
    _uiState.value.dataClearing.isClearing ||
      (dataClearingCoordinator?.isClearing?.value == true) ||
      (fallbackCoordinator?.isClearing?.value == true)

  private fun resolveCoordinator(context: Context): DataClearingCoordinator {
    dataClearingCoordinator?.let { return it }
    fallbackCoordinator?.let { return it }
    return DataClearingCoordinator(
      context = context.applicationContext,
      repository = repository,
      engineController = engineController,
      ioDispatcher = ioDispatcher,
    ).also { fallbackCoordinator = it }
  }

  private fun markAppUsedAsync() {
    val epoch = clearEpoch.get()
    viewModelScope.launch(ioDispatcher) {
      if (!isDataClearingActive() && clearEpoch.get() == epoch) {
        if (automaticDataClearingManager != null) {
          automaticDataClearingManager.markAppUsed()
        } else {
          repository.setAppUsedSinceLastClear(true)
        }
      }
    }
  }

  private fun applyTabResetBeforeClear(categories: Set<DataClearCategory>) {
    clearEpoch.incrementAndGet()
    tabsMutatedBeforeRestore = true
    hideCustomView()
    applyTabStateResetForCategories(categories)
  }

  private fun applyTabResetAfterExternalClear(categories: Set<DataClearCategory>) {
    clearEpoch.incrementAndGet()
    tabsMutatedBeforeRestore = true
    hideCustomView()
    applyTabStateResetForCategories(categories)
  }

  private fun applyTabStateResetForCategories(categories: Set<DataClearCategory>) {
    when {
      DataClearCategory.OPEN_TABS in categories -> {
        _tabThumbnails.value = emptyMap()
        val fresh = BrowserTabState(desktopMode = _uiState.value.settings.desktopModeDefault)
        _uiState.update { state ->
          state.copy(
            tabs = listOf(fresh),
            activeTabIndex = 0,
            addressInput = "",
            isEditingAddress = false,
            findInPageVisible = false,
            findQuery = "",
            findActiveMatch = 0,
            findTotalMatches = 0,
            sslWarningsByTab = emptyMap(),
            httpsOnlyWarningsByTab = emptyMap(),
            safeBrowsingWarningsByTab = emptyMap(),
          )
        }
      }
      DataClearCategory.PRIVATE_SESSION in categories -> {
        val removedIds = _uiState.value.tabs.filter { it.isPrivate }.map { it.id }.toSet()
        _tabThumbnails.update { it - removedIds }
        _uiState.update { state ->
          val removedPrivateIds = state.tabs.filter { it.isPrivate }.map { it.id }.toSet()
          if (removedPrivateIds.isEmpty()) return@update state
          val remaining = state.tabs.filterNot { it.isPrivate }
          val nextTabs =
            if (remaining.isEmpty()) {
              listOf(BrowserTabState(desktopMode = state.settings.desktopModeDefault))
            } else {
              remaining
            }
          val activeWasRemoved = state.activeTab.id in removedPrivateIds
          val nextIndex =
            if (activeWasRemoved) 0
            else state.activeTabIndex.coerceIn(nextTabs.indices)
          val nextActive = nextTabs[nextIndex]
          state.copy(
            tabs = nextTabs,
            activeTabIndex = nextIndex,
            addressInput = nextActive.url ?: "",
            isEditingAddress = false,
            findInPageVisible = if (activeWasRemoved) false else state.findInPageVisible,
            findQuery = if (activeWasRemoved) "" else state.findQuery,
            pageZoomVisible = if (activeWasRemoved) false else state.pageZoomVisible,
            sslWarningsByTab = state.sslWarningsByTab - removedPrivateIds,
            httpsOnlyWarningsByTab = state.httpsOnlyWarningsByTab - removedPrivateIds,
            safeBrowsingWarningsByTab = state.safeBrowsingWarningsByTab - removedPrivateIds,
          )
        }
      }
    }
  }

  fun openFindInPage() {
    if (_uiState.value.activeTab.isHomePage) return
    _uiState.update {
      it.copy(
        findInPageVisible = true,
        findQuery = "",
        findActiveMatch = 0,
        findTotalMatches = 0,
        pageZoomVisible = false,
      )
    }
  }

  fun updateFindQuery(query: String) {
    _uiState.update {
      it.copy(
        findQuery = query,
        findActiveMatch = 0,
        findTotalMatches = 0,
      )
    }
    engineController.findInPage(_uiState.value.activeTab.id, query)
  }

  fun findNext(forward: Boolean) {
    engineController.findNext(_uiState.value.activeTab.id, forward)
  }

  fun closeFindInPage() {
    engineController.clearFindMatches(_uiState.value.activeTab.id)
    _uiState.update {
      it.copy(findInPageVisible = false, findQuery = "", findActiveMatch = 0, findTotalMatches = 0)
    }
  }

  fun openPageZoom() {
    val active = _uiState.value.activeTab
    if (active.isHomePage) {
      showStatus("Open a web page to zoom")
      return
    }
    val hostZoom = if (active.isPrivate) {
      active.pageZoomPercent
    } else {
      engineController.getPageZoomForHost(active.url)
    }
    if (hostZoom != active.pageZoomPercent) {
      updateTab(active.id) { it.copy(pageZoomPercent = hostZoom) }
    }
    _uiState.update {
      it.copy(
        pageZoomVisible = true,
        findInPageVisible = false,
        findQuery = "",
        findActiveMatch = 0,
        findTotalMatches = 0,
        isEditingAddress = false,
      )
    }
  }

  fun closePageZoom() {
    _uiState.update { it.copy(pageZoomVisible = false) }
  }

  fun setPageZoom(percent: Int) {
    val state = _uiState.value
    val active = state.activeTab
    if (active.isHomePage) return
    val clamped = com.example.engine.PageZoomScriptBuilder.clampZoom(percent)
    updateTab(active.id) { it.copy(pageZoomPercent = clamped) }
    engineController.setPageZoom(active.id, clamped, jsEnabled = state.settings.javaScriptEnabled)
  }

  fun stepPageZoom(increase: Boolean) {
    val current = _uiState.value.activeTab.pageZoomPercent
    setPageZoom(com.example.engine.PageZoomScriptBuilder.stepZoom(current, increase))
  }

  fun resetPageZoom() {
    setPageZoom(com.example.engine.PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT)
  }

  fun setSearchEngine(engine: SearchEngine) {
    viewModelScope.launch { repository.setSearchEngine(engine) }
  }

  fun setJavaScriptEnabled(enabled: Boolean) {
    viewModelScope.launch { repository.setJavaScriptEnabled(enabled) }
  }

  fun setDarkWebContent(enabled: Boolean) {
    viewModelScope.launch { repository.setDarkWebContent(enabled) }
  }

  fun setBlockPopups(enabled: Boolean) {
    viewModelScope.launch { repository.setBlockPopups(enabled) }
  }

  fun setDesktopModeDefault(enabled: Boolean) {
    viewModelScope.launch { repository.setDesktopModeDefault(enabled) }
  }

  fun setHttpsOnlyModeEnabled(enabled: Boolean) {
    val mode = if (enabled) HttpsUpgradeMode.HTTPS_ONLY else HttpsUpgradeMode.STANDARD
    _uiState.value.tabs.forEach { engineController.syncTabHttpsMode(it.id, mode) }
    viewModelScope.launch { repository.setHttpsUpgradeMode(mode) }
  }

  fun setSafeBrowsingEnabled(enabled: Boolean) {
    viewModelScope.launch { repository.setSafeBrowsingEnabled(enabled) }
  }

  fun setWebRtcPolicy(policy: WebRtcPolicy) {
    engineController.setWebRtcPolicy(policy)
    viewModelScope.launch { repository.setWebRtcPolicy(policy) }
  }

  fun setWebSocketProtectionEnabled(enabled: Boolean) {
    val prevVersion = adBlockRuntime?.policyVersion
    adBlockRuntime?.updateNetworkPrivacySettings(webSocketProtection = enabled)
    if (adBlockRuntime != null && adBlockRuntime.policyVersion != prevVersion) {
      engineController.onAdBlockPolicyChanged()
    }
    viewModelScope.launch { repository.setWebSocketProtectionEnabled(enabled) }
  }

  fun setDnsTrackerProtectionEnabled(enabled: Boolean) {
    adBlockRuntime?.updateNetworkPrivacySettings(dnsTrackerProtection = enabled)
    viewModelScope.launch { repository.setDnsTrackerProtectionEnabled(enabled) }
  }

  fun setFingerprintProtectionLevel(level: FingerprintProtectionLevel) {
    val next =
      _uiState.value.settings.copy(fingerprintProtectionLevel = level)
        .toFingerprintProtectionSettings()
    engineController.setFingerprintSettings(next)
    viewModelScope.launch { repository.setFingerprintProtectionLevel(level) }
  }

  fun setFingerprintCanvasEnabled(enabled: Boolean) {
    val next =
      _uiState.value.settings.copy(fingerprintCanvasEnabled = enabled)
        .toFingerprintProtectionSettings()
    engineController.setFingerprintSettings(next)
    viewModelScope.launch { repository.setFingerprintCanvasEnabled(enabled) }
  }

  fun setFingerprintWebGlEnabled(enabled: Boolean) {
    val next =
      _uiState.value.settings.copy(fingerprintWebGlEnabled = enabled)
        .toFingerprintProtectionSettings()
    engineController.setFingerprintSettings(next)
    viewModelScope.launch { repository.setFingerprintWebGlEnabled(enabled) }
  }

  fun setFingerprintAudioEnabled(enabled: Boolean) {
    val next =
      _uiState.value.settings.copy(fingerprintAudioEnabled = enabled)
        .toFingerprintProtectionSettings()
    engineController.setFingerprintSettings(next)
    viewModelScope.launch { repository.setFingerprintAudioEnabled(enabled) }
  }

  fun setFingerprintFontEnabled(enabled: Boolean) {
    val next =
      _uiState.value.settings.copy(fingerprintFontEnabled = enabled)
        .toFingerprintProtectionSettings()
    engineController.setFingerprintSettings(next)
    viewModelScope.launch { repository.setFingerprintFontEnabled(enabled) }
  }

  fun setFingerprintNavigatorDeviceEnabled(enabled: Boolean) {
    val next =
      _uiState.value.settings.copy(fingerprintNavigatorDeviceEnabled = enabled)
        .toFingerprintProtectionSettings()
    engineController.setFingerprintSettings(next)
    viewModelScope.launch { repository.setFingerprintNavigatorDeviceEnabled(enabled) }
  }

  fun dismissSslWarningGoBack(tabId: String) {
    val warning = _uiState.value.sslWarningsByTab[tabId]
    _uiState.update { it.copy(sslWarningsByTab = it.sslWarningsByTab - tabId) }
    restoreTabAfterBlockedNavigation(tabId, blockedUrl = warning?.navigationUrl)
  }

  fun confirmSslWarningProceedUnsafe(tabId: String) {
    val info = _uiState.value.sslWarningsByTab[tabId] ?: return
    _uiState.update { it.copy(sslWarningsByTab = it.sslWarningsByTab - tabId) }
    updateTab(tabId) {
      it.copy(isLoading = true, progress = 10, errorMessage = null)
    }
    engineController.allowSslExceptionForTabSession(tabId, info)
  }

  fun dismissHttpsOnlyWarningGoBack(tabId: String) {
    val warning = _uiState.value.httpsOnlyWarningsByTab[tabId]
    _uiState.update { it.copy(httpsOnlyWarningsByTab = it.httpsOnlyWarningsByTab - tabId) }
    restoreTabAfterBlockedNavigation(
      tabId = tabId,
      blockedUrl = warning?.upgradedHttpsUrl ?: warning?.originalHttpUrl,
    )
  }

  fun confirmHttpsOnlyWarningProceedHttp(tabId: String) {
    val warning = _uiState.value.httpsOnlyWarningsByTab[tabId] ?: return
    _uiState.update {
      it.copy(
        httpsOnlyWarningsByTab = it.httpsOnlyWarningsByTab - tabId,
        addressInput =
          if (it.activeTab.id == tabId && !it.isEditingAddress) warning.originalHttpUrl
          else it.addressInput,
      )
    }
    updateTab(tabId) {
      it.copy(
        url = warning.originalHttpUrl,
        title = UrlUtils.extractDisplayHost(warning.originalHttpUrl),
        isLoading = true,
        progress = 10,
        errorMessage = null,
      )
    }
    engineController.allowHttpForTabSession(tabId, warning.originalHttpUrl)
    persistTabs()
  }

  fun dismissSafeBrowsingWarningBackToSafety(tabId: String) {
    val warning = _uiState.value.safeBrowsingWarningsByTab[tabId]
    _uiState.update { it.copy(safeBrowsingWarningsByTab = it.safeBrowsingWarningsByTab - tabId) }
    if (warning != null) {
      engineController.resolveSafeBrowsingWarning(tabId, warning.requestId, proceed = false)
    }
    restoreTabAfterBlockedNavigation(tabId, blockedUrl = warning?.url)
  }

  fun confirmSafeBrowsingWarningProceedUnsafe(tabId: String) {
    val warning = _uiState.value.safeBrowsingWarningsByTab[tabId] ?: return
    _uiState.update { it.copy(safeBrowsingWarningsByTab = it.safeBrowsingWarningsByTab - tabId) }
    updateTab(tabId) {
      it.copy(isLoading = true, progress = 10, errorMessage = null)
    }
    engineController.resolveSafeBrowsingWarning(tabId, warning.requestId, proceed = true)
  }

  private fun restoreTabAfterBlockedNavigation(tabId: String, blockedUrl: String?) {
    val committedUrl = engineController.getCommittedUrl(tabId)
    val safeCommittedUrl =
      committedUrl?.takeIf {
        it.isNotBlank() && it != "about:blank" && it != blockedUrl
      }
    if (safeCommittedUrl != null) {
      updateTab(tabId) {
        it.copy(
          url = safeCommittedUrl,
          title = UrlUtils.extractDisplayHost(safeCommittedUrl),
          isLoading = false,
          progress = 0,
          errorMessage = null,
        )
      }
      if (_uiState.value.activeTab.id == tabId && !_uiState.value.isEditingAddress) {
        _uiState.update { it.copy(addressInput = safeCommittedUrl) }
      }
      persistTabs()
      return
    }

    engineController.stopLoading(tabId)
    engineController.clearTabContext(tabId)
    updateTab(tabId) {
      it.copy(
        title = "Home",
        url = null,
        isLoading = false,
        progress = 0,
        canGoBack = false,
        canGoForward = false,
        errorMessage = null,
      )
    }
    if (_uiState.value.activeTab.id == tabId) {
      _uiState.update { it.copy(addressInput = "", isEditingAddress = false) }
    }
    persistTabs()
  }

  fun setGlobalAdBlockEnabled(enabled: Boolean) {
    adBlockRuntime?.setGlobalEnabled(enabled)
    engineController.onAdBlockPolicyChanged()
    _uiState.update { state ->
      state.copy(adBlock = buildUpdatedAdBlockState(state.adBlock, globalEnabled = enabled))
    }
    viewModelScope.launch(ioDispatcher) {
      repository.setAdBlockEnabled(enabled)
      if (enabled && filterListManager != null) {
        filterListManager.loadEngineFromStoredLists()
      }
      adBlockRuntime?.setGlobalEnabled(enabled)
      withContext(Dispatchers.Main) {
        engineController.onAdBlockPolicyChanged()
        _uiState.update { state ->
          state.copy(adBlock = buildUpdatedAdBlockState(state.adBlock, globalEnabled = enabled))
        }
      }
    }
    showStatus(if (enabled) "AdBlock protection enabled" else "AdBlock protection paused")
  }

  fun setFilterListEnabled(listId: String, enabled: Boolean) {
    val manager = filterListManager ?: return
    viewModelScope.launch(ioDispatcher) {
      val outcome = manager.setListEnabled(listId, enabled)
      withContext(Dispatchers.Main) {
        engineController.onAdBlockPolicyChanged()
        _uiState.update { state ->
          val feedback =
            when (outcome) {
              EngineLoadOutcome.DISABLED_ALL -> "All filter lists disabled; engine paused."
              EngineLoadOutcome.LOADED_DOWNLOADED_LISTS -> null
              EngineLoadOutcome.BASELINE_FALLBACK -> null
              EngineLoadOutcome.NATIVE_UNAVAILABLE -> null
            }
          state.copy(
            adBlock =
              buildUpdatedAdBlockState(
                state.adBlock,
                lastSyncMessage = feedback ?: state.adBlock.lastSyncMessage,
                lastSyncIsError = false,
              )
          )
        }
      }
    }
  }

  fun refreshFilterLists(force: Boolean = true) {
    val manager = filterListManager ?: return
    viewModelScope.launch(ioDispatcher) {
      val outcome = manager.syncEnabledLists(force = force)
      withContext(Dispatchers.Main) {
        if (outcome is SyncOutcome.Completed && outcome.engineReloaded) {
          engineController.onAdBlockPolicyChanged()
        }
        val (message, isError) =
          when (outcome) {
            SyncOutcome.SkippedConcurrent -> return@withContext
            SyncOutcome.NoEnabledLists -> "Enable at least one filter list to refresh." to false
            is SyncOutcome.Completed -> {
              val failedCount = outcome.results.count { it.status == ListSyncStatus.FAILED }
              val updatedCount = outcome.results.count { it.status == ListSyncStatus.UPDATED }
              when {
                outcome.allFailed -> {
                  val detail = outcome.results.firstOrNull { !it.error.isNullOrBlank() }?.error
                  (detail ?: "Offline or unable to reach filter-list servers.") to true
                }
                failedCount > 0 -> "Updated with $failedCount failed list(s)." to true
                updatedCount > 0 -> "Updated $updatedCount filter list(s)." to false
                else -> "Filter lists are up to date." to false
              }
            }
          }
        _uiState.update { state ->
          state.copy(
            adBlock =
              buildUpdatedAdBlockState(
                state.adBlock,
                lastSyncMessage = message,
                lastSyncIsError = isError,
              )
          )
        }
        showStatus(message)
      }
    }
  }

  fun toggleCurrentSiteProtection() {
    val state = _uiState.value
    val active = state.activeTab
    val resolution = state.currentSiteProtection
    val currentHost = resolution.normalizedHost ?: return

    val disabling = resolution.reason != ProtectionDisableReason.SITE_EXCEPTION
    val targetHost =
      if (disabling) currentHost else (resolution.matchedPolicyHost ?: currentHost)

    val updatedPoliciesMap = state.adBlock.siteExceptions.associate { it.hostname to it.protectionEnabled }.toMutableMap()
    if (disabling) {
      updatedPoliciesMap[targetHost] = false
    } else {
      updatedPoliciesMap.remove(targetHost)
    }
    adBlockRuntime?.setSitePolicies(updatedPoliciesMap)
    engineController.onAdBlockPolicyChanged()

    viewModelScope.launch(ioDispatcher) {
      if (disabling) {
        repository.setSiteProtectionException(targetHost, protectionEnabled = false)
      } else {
        repository.removeSiteProtectionException(targetHost)
      }
    }

    if (!active.isHomePage && engineController.hasTabView(active.id)) {
      engineController.reload(active.id)
    }
    showStatus(
      if (disabling) "Protection paused for $targetHost"
      else "Protection restored for $targetHost"
    )
  }

  fun addSiteException(
    rawInput: String,
    onValidationError: (String) -> Unit,
    onSuccess: (String) -> Unit,
  ) {
    val normalized = AdBlockPolicy.normalizeTargetHost(rawInput)
    if (normalized == null) {
      onValidationError("Enter a valid http(s) URL or hostname.")
      return
    }
    viewModelScope.launch(ioDispatcher) {
      repository.setSiteProtectionException(normalized, protectionEnabled = false)
      val latestPolicies = repository.getSiteProtectionPolicies().associate { it.hostname to it.protectionEnabled }
      adBlockRuntime?.setSitePolicies(latestPolicies)
      withContext(Dispatchers.Main) {
        engineController.onAdBlockPolicyChanged()
        showStatus("Protection paused for $normalized")
        onSuccess(normalized)
      }
    }
  }

  fun removeSiteException(hostname: String) {
    viewModelScope.launch(ioDispatcher) {
      repository.removeSiteProtectionException(hostname)
      val latestPolicies = repository.getSiteProtectionPolicies().associate { it.hostname to it.protectionEnabled }
      adBlockRuntime?.setSitePolicies(latestPolicies)
      withContext(Dispatchers.Main) {
        engineController.onAdBlockPolicyChanged()
        showStatus("Protection restored for $hostname")
      }
    }
  }

  fun clearAllSiteExceptions() {
    viewModelScope.launch(ioDispatcher) {
      repository.clearSiteProtectionExceptions()
      adBlockRuntime?.setSitePolicies(emptyMap())
      withContext(Dispatchers.Main) {
        engineController.onAdBlockPolicyChanged()
        showStatus("All site exceptions cleared")
      }
    }
  }

  fun consumeStatusMessage() {
    _uiState.update { it.copy(statusMessage = null) }
  }

  fun showStatus(message: String) {
    _uiState.update { it.copy(statusMessage = message) }
  }

  private fun buildUpdatedAdBlockState(
    current: AdBlockUiState,
    globalEnabled: Boolean = current.globalEnabled,
    filterLists: List<FilterListEntity> = current.filterLists,
    siteExceptions: List<SiteProtectionPolicyEntity> = current.siteExceptions,
    syncProgress: FilterListSyncProgress = current.syncProgress,
    lastSyncMessage: String? = current.lastSyncMessage,
    lastSyncIsError: Boolean = current.lastSyncIsError,
  ): AdBlockUiState {
    val engineInitialized = adBlockRuntime?.isInitialized == true
    val activeSource = adBlockRuntime?.activeRuleSource ?: EngineRuleSource.NONE
    val docStartSupported = webViewController.isCosmeticDocumentStartSupported
    return current.copy(
      globalEnabled = globalEnabled,
      engineInitialized = engineInitialized,
      cosmeticDocumentStartSupported = docStartSupported,
      activeRuleSource = activeSource,
      filterLists = filterLists,
      siteExceptions = siteExceptions,
      syncProgress = syncProgress,
      lastSyncMessage = lastSyncMessage,
      lastSyncIsError = lastSyncIsError,
    )
  }

  // WebViewCallbacks
  override fun onPageStarted(tabId: String, url: String) {
    if (isDataClearingActive()) return
    if (url.isNotBlank() && url != "about:blank") {
      markAppUsedAsync()
    }
    if (_uiState.value.activeTab.id == tabId && _uiState.value.customView != null) {
      hideCustomView()
    }
    updateTab(tabId) {
      val resolvedZoom = if (it.isPrivate) it.pageZoomPercent else engineController.getPageZoomForHost(url)
      it.copy(
        url = url,
        isLoading = true,
        progress = 15,
        errorMessage = null,
        pageZoomPercent = resolvedZoom,
      )
    }
    _uiState.update { state ->
      val existingSsl = state.sslWarningsByTab[tabId]
      val existingHttpsOnly = state.httpsOnlyWarningsByTab[tabId]
      val nextSsl =
        if (existingSsl != null && existingSsl.navigationUrl != url) state.sslWarningsByTab - tabId
        else state.sslWarningsByTab
      val nextHttpsOnly =
        if (
          existingHttpsOnly != null &&
            existingHttpsOnly.upgradedHttpsUrl != url &&
            existingHttpsOnly.originalHttpUrl != url
        ) {
          state.httpsOnlyWarningsByTab - tabId
        } else {
          state.httpsOnlyWarningsByTab
        }
      state.copy(
        addressInput =
          if (state.activeTab.id == tabId && !state.isEditingAddress) url else state.addressInput,
        sslWarningsByTab = nextSsl,
        httpsOnlyWarningsByTab = nextHttpsOnly,
      )
    }
  }

  override fun onUrlUpgraded(tabId: String, upgradedUrl: String) {
    updateTab(tabId) {
      it.copy(
        url = upgradedUrl,
        title = UrlUtils.extractDisplayHost(upgradedUrl),
      )
    }
    _uiState.update { state ->
      if (state.activeTab.id == tabId && !state.isEditingAddress) {
        state.copy(addressInput = upgradedUrl)
      } else {
        state
      }
    }
  }

  override fun onSslErrorWarning(info: SslErrorInfo) {
    updateTab(info.tabId) { it.copy(isLoading = false, progress = 0) }
    _uiState.update { state ->
      if (state.tabs.none { it.id == info.tabId }) return@update state
      state.copy(sslWarningsByTab = state.sslWarningsByTab + (info.tabId to info))
    }
  }

  override fun onHttpsOnlyWarning(info: HttpsOnlyWarningInfo) {
    updateTab(info.tabId) { it.copy(isLoading = false, progress = 0, errorMessage = null) }
    _uiState.update { state ->
      if (state.tabs.none { it.id == info.tabId }) return@update state
      state.copy(httpsOnlyWarningsByTab = state.httpsOnlyWarningsByTab + (info.tabId to info))
    }
  }

  override fun onSafeBrowsingWarning(info: SafeBrowsingWarningInfo) {
    updateTab(info.tabId) { it.copy(isLoading = false, progress = 0, errorMessage = null) }
    _uiState.update { state ->
      if (state.tabs.none { it.id == info.tabId }) return@update state
      state.copy(safeBrowsingWarningsByTab = state.safeBrowsingWarningsByTab + (info.tabId to info))
    }
  }

  override fun onPageFinished(
    tabId: String,
    url: String,
    title: String,
    canGoBack: Boolean,
    canGoForward: Boolean,
  ) {
    if (isDataClearingActive()) return
    val startEpoch = clearEpoch.get()
    updateTab(tabId) {
      val resolvedZoom = if (it.isPrivate) it.pageZoomPercent else engineController.getPageZoomForHost(url)
      it.copy(
        url = url,
        title = title,
        isLoading = false,
        progress = 100,
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        errorMessage = null,
        rendererCrashCount = 0,
        pageZoomPercent = resolvedZoom,
      )
    }
    if (_uiState.value.activeTab.id == tabId && !_uiState.value.isEditingAddress) {
      _uiState.update { it.copy(addressInput = url) }
    }
    val isPrivate = _uiState.value.tabs.firstOrNull { it.id == tabId }?.isPrivate == true
    if (!isPrivate) {
      viewModelScope.launch(ioDispatcher) {
        if (!isDataClearingActive() && clearEpoch.get() == startEpoch) {
          repository.recordHistory(title, url)
          if (automaticDataClearingManager != null) {
            automaticDataClearingManager.markAppUsed()
          } else {
            repository.setAppUsedSinceLastClear(true)
          }
        }
      }
    }
    persistTabs()
  }

  override fun onProgressChanged(tabId: String, progress: Int) {
    if (isDataClearingActive()) return
    updateTab(tabId) {
      it.copy(
        progress = progress,
        isLoading = progress in 1..99,
      )
    }
  }

  override fun onTitleChanged(tabId: String, title: String) {
    if (isDataClearingActive()) return
    updateTab(tabId) { it.copy(title = title) }
    persistTabs()
  }

  override fun onNavigationStateChanged(tabId: String, canGoBack: Boolean, canGoForward: Boolean) {
    updateTab(tabId) { it.copy(canGoBack = canGoBack, canGoForward = canGoForward) }
  }

  override fun onVisitedUrlChanged(
    tabId: String,
    url: String,
    canGoBack: Boolean,
    canGoForward: Boolean,
  ) {
    if (isDataClearingActive()) return
    if (url.isBlank() || url.equals("about:blank", ignoreCase = true)) {
      onNavigationStateChanged(tabId, canGoBack, canGoForward)
      return
    }
    updateTab(tabId) {
      it.copy(
        url = url,
        canGoBack = canGoBack,
        canGoForward = canGoForward,
        errorMessage = null,
      )
    }
    if (_uiState.value.activeTab.id == tabId && !_uiState.value.isEditingAddress) {
      _uiState.update { it.copy(addressInput = url) }
    }
  }

  override fun onPageError(tabId: String, errorDescription: String) {
    updateTab(tabId) {
      it.copy(isLoading = false, progress = 0, errorMessage = errorDescription)
    }
  }

  override fun onRendererProcessGone(tabId: String, didCrash: Boolean) {
    if (_uiState.value.activeTab.id == tabId) {
      hideCustomView()
    }
    updateTab(tabId) { tab ->
      val nextCrashes = tab.rendererCrashCount + 1
      if (nextCrashes >= 2 && (didCrash || !tab.isHomePage)) {
        tab.copy(
          isLoading = false,
          progress = 0,
          canGoBack = false,
          canGoForward = false,
          rendererCrashCount = nextCrashes,
          webViewGeneration = tab.webViewGeneration + 1,
          errorMessage = "The web page stopped responding. Tap Retry to reload.",
        )
      } else {
        tab.copy(
          isLoading = !tab.isHomePage,
          progress = if (tab.isHomePage) 0 else 10,
          canGoBack = false,
          canGoForward = false,
          rendererCrashCount = nextCrashes,
          webViewGeneration = tab.webViewGeneration + 1,
          errorMessage = null,
        )
      }
    }
  }

  override fun onDownloadRequested(
    systemDownloadId: Long,
    fileName: String,
    url: String,
    mimeType: String,
    contentLength: Long,
  ) {
    onDownloadRequested(
      tabId = _uiState.value.activeTab.id,
      isPrivate = _uiState.value.activeTab.isPrivate,
      systemDownloadId = systemDownloadId,
      fileName = fileName,
      url = url,
      mimeType = mimeType,
      contentLength = contentLength,
    )
  }

  override fun onDownloadRequested(
    tabId: String,
    isPrivate: Boolean,
    systemDownloadId: Long,
    fileName: String,
    url: String,
    mimeType: String,
    contentLength: Long,
  ) {
    if (isDataClearingActive()) return
    val tabIsPrivate =
      isPrivate || (_uiState.value.tabs.firstOrNull { it.id == tabId }?.isPrivate == true)
    if (tabIsPrivate) {
      // Never write private download URLs, filenames, or metadata into Room downloads history.
      showStatus("Private download started")
      return
    }
    val startEpoch = clearEpoch.get()
    viewModelScope.launch(ioDispatcher) {
      if (!isDataClearingActive() && clearEpoch.get() == startEpoch) {
        repository.insertDownload(
          DownloadEntity(
            systemDownloadId = systemDownloadId,
            fileName = fileName,
            url = url,
            mimeType = mimeType,
            totalBytes = contentLength,
            status = DownloadEntity.STATUS_RUNNING,
          )
        )
      }
    }
    showStatus("Downloading $fileName")
  }

  override fun onShowFileChooser(
    callback: ValueCallback<Array<Uri>>,
    acceptTypes: Array<String>?,
    allowMultiple: Boolean,
  ): Boolean {
    pendingFileChooserCallback?.onReceiveValue(null)
    pendingFileChooserCallback = callback
    val launcher = onFileChooserRequested ?: return false
    launcher(acceptTypes, allowMultiple)
    return true
  }

  override fun onFindMatchesUpdated(activeIndex: Int, totalMatches: Int) {
    _uiState.update { state ->
      if (!state.findInPageVisible || state.findQuery.isEmpty()) {
        state
      } else {
        state.copy(findActiveMatch = activeIndex, findTotalMatches = totalMatches)
      }
    }
  }

  override fun onCustomViewShown(
    view: android.view.View,
    callback: android.webkit.WebChromeClient.CustomViewCallback,
  ) {
    while (true) {
      val current = _uiState.value
      val displacedCallback =
        if (current.customViewCallback != null && current.customViewCallback !== callback) {
          current.customViewCallback
        } else {
          null
        }
      val next = current.copy(customView = view, customViewCallback = callback)
      if (_uiState.compareAndSet(current, next)) {
        displacedCallback?.onCustomViewHidden()
        return
      }
    }
  }

  override fun onCustomViewHidden() {
    _uiState.update { state ->
      if (state.customView == null && state.customViewCallback == null) {
        state
      } else {
        state.copy(customView = null, customViewCallback = null)
      }
    }
  }

  override fun onNavigationBlocked(
    tabId: String,
    blockedUrl: String,
    sourceUrl: String,
    matchedFilter: String?,
  ) {
    updateTab(tabId) {
      it.copy(isLoading = false, progress = 0)
    }
    val host = UrlUtils.extractDisplayHost(blockedUrl).ifBlank { blockedUrl }
    showStatus("Blocked navigation to $host")
  }

  override fun onPopupBlocked(tabId: String, blockedUrl: String?, reason: String) {
    val host = blockedUrl?.let { UrlUtils.extractDisplayHost(it) }?.takeIf { it.isNotBlank() }
    showStatus(if (host != null) "Blocked popup to $host" else "Blocked popup")
  }

  override fun onOpenNewTabRequested(openerTabId: String, url: String): Boolean {
    val openerIsPrivate = _uiState.value.tabs.firstOrNull { it.id == openerTabId }?.isPrivate == true
    if (openerIsPrivate && !engineController.isMultiProfileIsolationSupported) {
      _uiState.update {
        it.copy(
          isMultiProfileSupported = false,
          privateUnsupportedDialogVisible = true,
        )
      }
      return false
    }
    openNewTabInternal(url = url, approvedPopup = true, isPrivate = openerIsPrivate)
    return true
  }

  fun hideCustomView() {
    while (true) {
      val current = _uiState.value
      if (current.customView == null && current.customViewCallback == null) return
      val callback = current.customViewCallback
      val next = current.copy(customView = null, customViewCallback = null)
      if (_uiState.compareAndSet(current, next)) {
        callback?.onCustomViewHidden()
        return
      }
    }
  }

  private fun updateTab(tabId: String, transform: (BrowserTabState) -> BrowserTabState) {
    _uiState.update { state ->
      val updatedTabs = state.tabs.map { if (it.id == tabId) transform(it) else it }
      state.copy(tabs = updatedTabs)
    }
  }

  override fun onCleared() {
    hideCustomView()
    engineController.destroyAll()
    super.onCleared()
  }

  private data class Quint<A, B, C, D, E>(
    val a: A,
    val b: B,
    val c: C,
    val d: D,
    val e: E,
  )

  class Factory(
    private val repository: BrowserRepository,
    private val webViewController: WebViewController,
    private val adBlockRuntime: AdBlockRuntime? = null,
    private val filterListManager: FilterListManager? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dnsPrivacyMonitor: DnsPrivacyMonitor? = null,
    private val engineController: BrowserEngineController = WebViewEngineAdapter(webViewController),
    private val dataClearingCoordinator: DataClearingCoordinator? = null,
    private val automaticDataClearingManager: AutomaticDataClearingManager? = null,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return BrowserViewModel(
        repository = repository,
        webViewController = webViewController,
        adBlockRuntime = adBlockRuntime,
        filterListManager = filterListManager,
        ioDispatcher = ioDispatcher,
        dnsPrivacyMonitor = dnsPrivacyMonitor,
        engineController = engineController,
        dataClearingCoordinator = dataClearingCoordinator,
        automaticDataClearingManager = automaticDataClearingManager,
      ) as T
    }
  }
}
