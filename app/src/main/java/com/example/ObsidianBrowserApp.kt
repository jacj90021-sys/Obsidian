package com.example

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.BrowserDatabase
import com.example.data.BrowserPreferences
import com.example.data.BrowserRepository
import com.example.engine.AutomaticDataClearingManager
import com.example.engine.BrowserEngineController
import com.example.engine.ChromiumEngineLoader
import com.example.engine.ChromiumRuntimeAvailability
import com.example.engine.DataClearingCoordinator
import com.example.engine.ObsidianDataClearingHost
import com.example.engine.TaskRemovalWatcherService
import com.example.engine.WebViewController
import com.example.engine.adblock.AdBlockBridge
import com.example.engine.adblock.AdBlockRuntime
import com.example.engine.adblock.BaselineFilterRules
import com.example.engine.adblock.EngineLoadOutcome
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.FilterListManager
import com.example.engine.adblock.FilterListStorage
import com.example.engine.adblock.FilterListUpdateScheduler
import com.example.engine.adblock.ObsidianWorkerHost
import com.example.engine.adblock.ServiceWorkerRequestInterceptor
import com.example.engine.security.DnsPrivacyMonitor
import com.example.engine.security.SiteFingerprintOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class ObsidianBrowserApp : Application(), ObsidianWorkerHost, ObsidianDataClearingHost {
  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  lateinit var repository: BrowserRepository
    private set

  lateinit var webViewController: WebViewController
    private set

  lateinit var engineController: BrowserEngineController
    private set

  override lateinit var adBlockRuntime: AdBlockRuntime
    private set

  override lateinit var filterListManager: FilterListManager
    private set

  lateinit var dnsPrivacyMonitor: DnsPrivacyMonitor
    private set

  lateinit var dataClearingCoordinator: DataClearingCoordinator
    private set

  override lateinit var automaticDataClearingManager: AutomaticDataClearingManager
    private set

  override val isFilterListManagerInitialized: Boolean
    get() = ::filterListManager.isInitialized

  override val isDataClearingInitialized: Boolean
    get() = ::automaticDataClearingManager.isInitialized

  private var createdActivityCount = 0
  private var startedActivityCount = 0
  private var isActivityChangingConfigurations = false
  private var hasHandledColdLaunchForeground = false
  private var exitedToNoActivities = false
  private var handledForegroundInOnCreate = false
  private var screenStateReceiver: BroadcastReceiver? = null
  @Volatile private var latestAutoClearEnabled = false

  override fun onCreate() {
    super.onCreate()
    val database = BrowserDatabase.getInstance(this)
    val dao = database.browserDao()
    val preferences = BrowserPreferences(this)
    repository = BrowserRepository(dao, preferences)
    adBlockRuntime = AdBlockRuntime()
    webViewController = WebViewController(adBlockRuntime)
    val engineSelection = ChromiumEngineLoader.resolveEngine(this, webViewController)
    engineController = engineSelection.controller
    dataClearingCoordinator =
      DataClearingCoordinator(
        context = this,
        repository = repository,
        engineController = engineController,
      )
    automaticDataClearingManager =
      AutomaticDataClearingManager(
        context = this,
        repository = repository,
        coordinator = dataClearingCoordinator,
      )
    registerScreenStateReceiver()
    registerActivityLifecycleCallbacks(
      object : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
          createdActivityCount += 1
          if (createdActivityCount == 1 && !isActivityChangingConfigurations) {
            val isExitOrColdLaunch = !hasHandledColdLaunchForeground || exitedToNoActivities
            hasHandledColdLaunchForeground = true
            exitedToNoActivities = false
            handledForegroundInOnCreate = true
            automaticDataClearingManager.launchForegroundCheck(
              scope = applicationScope,
              isColdLaunch = isExitOrColdLaunch,
            )
          }
        }

        override fun onActivityStarted(activity: Activity) {
          startedActivityCount += 1
          if (startedActivityCount == 1) {
            engineController.onAppForegroundChanged(true)
          }
          syncTaskRemovalWatcher(latestAutoClearEnabled)
          if (startedActivityCount == 1 && !isActivityChangingConfigurations) {
            if (handledForegroundInOnCreate) {
              handledForegroundInOnCreate = false
            } else {
              val isExitOrColdLaunch = !hasHandledColdLaunchForeground || exitedToNoActivities
              hasHandledColdLaunchForeground = true
              exitedToNoActivities = false
              automaticDataClearingManager.launchForegroundCheck(
                scope = applicationScope,
                isColdLaunch = isExitOrColdLaunch,
              )
            }
          }
          handledForegroundInOnCreate = false
          isActivityChangingConfigurations = false
        }

        override fun onActivityResumed(activity: Activity) {}

        override fun onActivityPaused(activity: Activity) {}

        override fun onActivityStopped(activity: Activity) {
          isActivityChangingConfigurations = activity.isChangingConfigurations
          startedActivityCount = (startedActivityCount - 1).coerceAtLeast(0)
          if (startedActivityCount == 0 && !isActivityChangingConfigurations) {
            engineController.onAppForegroundChanged(false)
            applicationScope.launch {
              automaticDataClearingManager.onAppBackgrounded()
            }
          }
        }

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

        override fun onActivityDestroyed(activity: Activity) {
          val changingConfig = activity.isChangingConfigurations
          createdActivityCount = (createdActivityCount - 1).coerceAtLeast(0)
          if (createdActivityCount == 0 && !changingConfig) {
            exitedToNoActivities = true
            automaticDataClearingManager.launchExitClear(applicationScope)
            stopTaskRemovalWatcher()
          }
        }
      }
    )

    when (val availability = engineSelection.chromiumAvailability) {
      is ChromiumRuntimeAvailability.Available ->
        Log.i(TAG, "Loaded Chromium engine ${availability.chromiumVersion} (extensions=${availability.supportsDesktopAndroidExtensions})")
      is ChromiumRuntimeAvailability.ArtifactNotBundled ->
        Log.i(TAG, "Chromium runtime unbuilt/unavailable (${availability.expectedFactoryClass}); using OBSIDIAN WebView engine")
      is ChromiumRuntimeAvailability.InitializationFailed ->
        Log.w(TAG, "Chromium engine init failed (${availability.errorClass}); fell back to WebView: ${availability.message}")
    }
    val removedOrphanProfiles = engineController.cleanupOrphanedPrivateProfiles()
    if (removedOrphanProfiles > 0) {
      Log.i(TAG, "Removed $removedOrphanProfiles orphaned private WebKit profile(s) on startup")
    }
    dnsPrivacyMonitor = DnsPrivacyMonitor(this)
    dnsPrivacyMonitor.addNetworkTransitionListener { status ->
      engineController.onNetworkEnvironmentChanged(status)
    }
    dnsPrivacyMonitor.start()
    ServiceWorkerRequestInterceptor.installIfSupported(
      adBlockRuntime = adBlockRuntime,
      thirdPartyCookiePolicy = engineController::isThirdPartyCookiesAllowed,
    )
    filterListManager =
      FilterListManager(
        dao = dao,
        storage = FilterListStorage(this),
        adBlockRuntime = adBlockRuntime,
      )
    adBlockRuntime.addReloadListener {
      engineController.onAdBlockPolicyChanged(clearActiveDomOnDisabledTabs = false)
    }

    // Load baseline fallback immediately so early WebView checks stay deterministic, then apply
    // persisted global/site policies and stored production filter lists off the main thread.
    val created =
      adBlockRuntime.tryInitialize(
        rulesText = BaselineFilterRules.RULES,
        source = EngineRuleSource.BASELINE_FALLBACK,
      )
    if (created) {
      Log.i(
        TAG,
        "Loaded native adblock library=${AdBlockBridge.isLibraryLoaded}, fallback=${BaselineFilterRules.FIXTURE_ID}",
      )
    } else if (adBlockRuntime.lastInitError != null) {
      Log.w(TAG, "Native adblock initialization deferred: ${adBlockRuntime.lastInitError?.message}")
    }

    FilterListUpdateScheduler.schedulePeriodicUpdates(this)
    applicationScope.launch {
      val initialSettings = repository.settings.first()
      latestAutoClearEnabled = initialSettings.autoClearEnabled
      syncTaskRemovalWatcher(initialSettings.autoClearEnabled)
      if (initialSettings.safeBrowsingEnabled) {
        engineController.ensureSafeBrowsingInitialized(this@ObsidianBrowserApp)
      }
      val initialPolicyEntities = repository.getSiteProtectionPolicies()
      val initialPolicies = initialPolicyEntities.associate { it.hostname to it.protectionEnabled }
      val initialFpOverrides =
        initialPolicyEntities.associate {
          it.hostname to SiteFingerprintOverride.fromStorage(it.fingerprintMode)
        }
      adBlockRuntime.updatePolicySnapshot(
        globalEnabled = initialSettings.adBlockEnabled,
        sitePolicies = initialPolicies,
      )
      adBlockRuntime.updateNetworkPrivacySettings(
        webSocketProtection = initialSettings.webSocketProtectionEnabled,
        dnsTrackerProtection = initialSettings.dnsTrackerProtectionEnabled,
      )
      engineController.setWebRtcPolicy(initialSettings.webRtcPolicy)
      engineController.setFingerprintSettings(initialSettings.toFingerprintProtectionSettings())
      engineController.setSiteFingerprintOverrides(initialFpOverrides)
      engineController.onAdBlockPolicyChanged()

      filterListManager.ensureCatalogSeeded()
      when (filterListManager.loadEngineFromStoredLists()) {
        EngineLoadOutcome.LOADED_DOWNLOADED_LISTS -> {
          Log.i(TAG, "Reloaded adblock engine from persisted filter lists=${adBlockRuntime.activeListIds}")
        }
        EngineLoadOutcome.BASELINE_FALLBACK -> {
          if (initialSettings.adBlockEnabled) {
            FilterListUpdateScheduler.enqueueBootstrapSyncIfNeeded(this@ObsidianBrowserApp)
          }
        }
        EngineLoadOutcome.DISABLED_ALL -> {
          Log.i(TAG, "All filter lists disabled; adblock runtime inactive.")
        }
        EngineLoadOutcome.NATIVE_UNAVAILABLE -> {
          Log.w(TAG, "Adblock stored list load deferred: native library unavailable.")
        }
      }

      applicationScope.launch {
        repository.settings
          .map {
            Triple(
              it.autoClearEnabled,
              it.autoClearScreenOff,
              it.autoClearCategories,
            )
          }
          .distinctUntilChanged()
          .collect { (enabled, screenOffOption, categories) ->
            latestAutoClearEnabled = enabled
            automaticDataClearingManager.updatePolicySnapshot(
              autoClearEnabled = enabled,
              screenOffOption = screenOffOption,
              categories = categories,
            )
            syncTaskRemovalWatcher(enabled)
          }
      }

      combine(
        repository.settings.map {
          Triple(
            it.adBlockEnabled,
            it.webSocketProtectionEnabled,
            it.dnsTrackerProtectionEnabled,
          )
        }.distinctUntilChanged(),
        repository.siteProtectionPolicies,
      ) { (globalEnabled, wsEnabled, dnsEnabled), policyEntities ->
        Triple(globalEnabled, wsEnabled, dnsEnabled) to
          policyEntities.associate { it.hostname to it.protectionEnabled }
      }.collect { (flags, sitePoliciesMap) ->
        val (globalEnabled, wsEnabled, dnsEnabled) = flags
        val prevVersion = adBlockRuntime.policyVersion
        adBlockRuntime.updatePolicySnapshot(
          globalEnabled = globalEnabled,
          sitePolicies = sitePoliciesMap,
        )
        adBlockRuntime.updateNetworkPrivacySettings(
          webSocketProtection = wsEnabled,
          dnsTrackerProtection = dnsEnabled,
        )
        if (adBlockRuntime.policyVersion != prevVersion) {
          engineController.onAdBlockPolicyChanged()
        }
      }
    }
  }

  private fun syncTaskRemovalWatcher(autoClearEnabled: Boolean) {
    if (!autoClearEnabled) {
      stopTaskRemovalWatcher()
      return
    }
    if (startedActivityCount <= 0) return
    try {
      startService(Intent(this, TaskRemovalWatcherService::class.java))
    } catch (_: RuntimeException) {
      // Ignore if OS restricts starting service during background transition; foreground launch handles it.
    }
  }

  private fun stopTaskRemovalWatcher() {
    try {
      stopService(Intent(this, TaskRemovalWatcherService::class.java))
    } catch (_: RuntimeException) {
      // Ignore if already stopped.
    }
  }

  private fun registerScreenStateReceiver() {
    if (screenStateReceiver != null) return
    val receiver =
      object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
          when (intent?.action) {
            Intent.ACTION_SCREEN_OFF ->
              automaticDataClearingManager.launchScreenOff(applicationScope)
            Intent.ACTION_SCREEN_ON ->
              automaticDataClearingManager.launchScreenOn(applicationScope)
          }
        }
      }
    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_SCREEN_ON)
      }
    ContextCompat.registerReceiver(
      this,
      receiver,
      filter,
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    screenStateReceiver = receiver
  }

  override fun onTerminate() {
    screenStateReceiver?.let { receiver ->
      runCatching { unregisterReceiver(receiver) }
    }
    screenStateReceiver = null
    dnsPrivacyMonitor.stop()
    applicationScope.cancel()
    adBlockRuntime.shutdown()
    super.onTerminate()
  }

  companion object {
    private const val TAG = "ObsidianAdBlock"
  }
}
