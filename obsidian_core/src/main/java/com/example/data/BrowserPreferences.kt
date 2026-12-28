package com.example.data

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.FingerprintProtectionSettings
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.WebRtcPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val dataStoreLock = Any()
private val dataStoresByPath = mutableMapOf<String, DataStore<Preferences>>()

private fun getOrCreatePreferencesDataStore(context: Context): DataStore<Preferences> {
  val appContext = context.applicationContext ?: context
  val file = appContext.preferencesDataStoreFile("browser_preferences")
  val key = file.canonicalPath
  synchronized(dataStoreLock) {
    return dataStoresByPath.getOrPut(key) {
      PreferenceDataStoreFactory.create(produceFile = { file })
    }
  }
}

enum class SearchEngine(
  val displayName: String,
  val searchUrlPrefix: String,
) {
  GOOGLE("Google", "https://www.google.com/search?q="),
  DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q="),
  BING("Bing", "https://www.bing.com/search?q="),
  BRAVE("Brave", "https://search.brave.com/search?q="),
}

@Serializable
enum class QuickAccessKind {
  BOOKMARKS,
  HISTORY,
  DOWNLOADS,
  WEBSITE,
}

@Serializable
data class QuickAccessShortcut(
  val id: String,
  val title: String,
  val target: String,
  val kind: QuickAccessKind = QuickAccessKind.WEBSITE,
)

object QuickAccessDefaults {
  const val ID_BOOKMARKS = "bookmarks"
  const val ID_HISTORY = "history"
  const val ID_DOWNLOADS = "downloads"

  fun defaultItems(): List<QuickAccessShortcut> =
    listOf(
      QuickAccessShortcut(
        id = ID_BOOKMARKS,
        title = "Bookmarks",
        target = "obsidian://bookmarks",
        kind = QuickAccessKind.BOOKMARKS,
      ),
      QuickAccessShortcut(
        id = ID_HISTORY,
        title = "History",
        target = "obsidian://history",
        kind = QuickAccessKind.HISTORY,
      ),
      QuickAccessShortcut(
        id = ID_DOWNLOADS,
        title = "Downloads",
        target = "obsidian://downloads",
        kind = QuickAccessKind.DOWNLOADS,
      ),
    )

  private val json = Json { ignoreUnknownKeys = true }

  fun encode(items: List<QuickAccessShortcut>): String = json.encodeToString(items)

  fun decode(raw: String?): List<QuickAccessShortcut> {
    if (raw == null) return defaultItems()
    return runCatching { json.decodeFromString<List<QuickAccessShortcut>>(raw) }
      .getOrElse { defaultItems() }
  }
}

data class BrowserSettings(
  val searchEngine: SearchEngine = SearchEngine.GOOGLE,
  val javaScriptEnabled: Boolean = true,
  val darkWebContent: Boolean = false,
  val blockPopups: Boolean = true,
  val desktopModeDefault: Boolean = false,
  val hasSeededShortcuts: Boolean = false,
  val adBlockEnabled: Boolean = true,
  val httpsUpgradeMode: HttpsUpgradeMode = HttpsUpgradeMode.STANDARD,
  val safeBrowsingEnabled: Boolean = true,
  val webRtcPolicy: WebRtcPolicy = WebRtcPolicy.RESTRICT_LOCAL_IP,
  val webSocketProtectionEnabled: Boolean = true,
  val dnsTrackerProtectionEnabled: Boolean = true,
  val fingerprintProtectionLevel: FingerprintProtectionLevel = FingerprintProtectionLevel.STANDARD,
  val fingerprintCanvasEnabled: Boolean = true,
  val fingerprintWebGlEnabled: Boolean = true,
  val fingerprintAudioEnabled: Boolean = true,
  val fingerprintFontEnabled: Boolean = true,
  val fingerprintNavigatorDeviceEnabled: Boolean = true,
  val fireClearCategories: Set<DataClearCategory> = DataClearingPresets.DEFAULT_FIRE_CATEGORIES,
  val autoClearEnabled: Boolean = false,
  val autoClearCategories: Set<DataClearCategory> = DataClearingPresets.DEFAULT_AUTO_CLEAR_CATEGORIES,
  val autoClearWhen: DataClearWhenOption = DataClearWhenOption.APP_EXIT_ONLY,
  val autoClearScreenOff: DataClearScreenOffOption = DataClearScreenOffOption.OFF,
  val homeShortcutPage: Int = 0,
  val quickAccessShortcuts: List<QuickAccessShortcut> = QuickAccessDefaults.defaultItems(),
) {
  fun toFingerprintProtectionSettings(): FingerprintProtectionSettings =
    FingerprintProtectionSettings(
      level = fingerprintProtectionLevel,
      canvasEnabled = fingerprintCanvasEnabled,
      webGlEnabled = fingerprintWebGlEnabled,
      audioEnabled = fingerprintAudioEnabled,
      fontsEnabled = fingerprintFontEnabled,
      navigatorDeviceEnabled = fingerprintNavigatorDeviceEnabled,
    )
}

class BrowserPreferences(private val context: Context) {
  private val dataStore: DataStore<Preferences> by lazy {
    getOrCreatePreferencesDataStore(context)
  }

  private object Keys {
    val SEARCH_ENGINE = stringPreferencesKey("search_engine")
    val JAVASCRIPT_ENABLED = booleanPreferencesKey("javascript_enabled")
    val DARK_WEB_CONTENT = booleanPreferencesKey("dark_web_content")
    val BLOCK_POPUPS = booleanPreferencesKey("block_popups")
    val DESKTOP_MODE_DEFAULT = booleanPreferencesKey("desktop_mode_default")
    val HAS_SEEDED_SHORTCUTS = booleanPreferencesKey("has_seeded_shortcuts")
    val ADBLOCK_ENABLED = booleanPreferencesKey("adblock_enabled")
    val HTTPS_UPGRADE_MODE = stringPreferencesKey("https_upgrade_mode")
    val SAFE_BROWSING_ENABLED = booleanPreferencesKey("safe_browsing_enabled")
    val WEBRTC_POLICY = stringPreferencesKey("webrtc_policy")
    val WEBSOCKET_PROTECTION_ENABLED = booleanPreferencesKey("websocket_protection_enabled")
    val DNS_TRACKER_PROTECTION_ENABLED = booleanPreferencesKey("dns_tracker_protection_enabled")
    val FINGERPRINT_PROTECTION_LEVEL = stringPreferencesKey("fingerprint_protection_level")
    val FP_CANVAS_ENABLED = booleanPreferencesKey("fp_canvas_enabled")
    val FP_WEBGL_ENABLED = booleanPreferencesKey("fp_webgl_enabled")
    val FP_AUDIO_ENABLED = booleanPreferencesKey("fp_audio_enabled")
    val FP_FONT_ENABLED = booleanPreferencesKey("fp_font_enabled")
    val FP_NAVIGATOR_DEVICE_ENABLED = booleanPreferencesKey("fp_navigator_device_enabled")
    val FIRE_CLEAR_CATEGORIES = stringSetPreferencesKey("fire_clear_categories")
    val AUTO_CLEAR_ENABLED = booleanPreferencesKey("auto_clear_enabled")
    val AUTO_CLEAR_CATEGORIES = stringSetPreferencesKey("auto_clear_categories")
    val AUTO_CLEAR_WHEN = stringPreferencesKey("auto_clear_when")
    val AUTO_CLEAR_SCREEN_OFF = stringPreferencesKey("auto_clear_screen_off")
    val APP_USED_SINCE_LAST_CLEAR = booleanPreferencesKey("app_used_since_last_clear")
    val APP_BACKGROUNDED_ELAPSED_MS = longPreferencesKey("app_backgrounded_elapsed_ms")
    val APP_SCREEN_OFF_ELAPSED_MS = longPreferencesKey("app_screen_off_elapsed_ms")
    val LAST_EXECUTED_CLEAR_WORKER_ID = stringPreferencesKey("last_executed_clear_worker_id")
    val PENDING_AUTO_CLEAR_NOTICE = stringPreferencesKey("pending_auto_clear_notice")
    val HOME_SHORTCUT_PAGE = intPreferencesKey("home_shortcut_page")
    val QUICK_ACCESS_ITEMS = stringPreferencesKey("quick_access_items")
  }

  val settingsFlow: Flow<BrowserSettings> =
    dataStore.data.map { prefs ->
      val engineName = prefs[Keys.SEARCH_ENGINE] ?: SearchEngine.GOOGLE.name
      val searchEngine =
        SearchEngine.entries.firstOrNull { it.name == engineName } ?: SearchEngine.GOOGLE
      val httpsModeName = prefs[Keys.HTTPS_UPGRADE_MODE] ?: HttpsUpgradeMode.STANDARD.name
      val httpsUpgradeMode =
        HttpsUpgradeMode.entries.firstOrNull { it.name == httpsModeName }
          ?: HttpsUpgradeMode.STANDARD
      val webRtcPolicyName = prefs[Keys.WEBRTC_POLICY] ?: WebRtcPolicy.RESTRICT_LOCAL_IP.name
      val webRtcPolicy =
        WebRtcPolicy.entries.firstOrNull { it.name == webRtcPolicyName }
          ?: WebRtcPolicy.RESTRICT_LOCAL_IP
      val fpLevelName =
        prefs[Keys.FINGERPRINT_PROTECTION_LEVEL] ?: FingerprintProtectionLevel.STANDARD.name
      val fingerprintLevel =
        FingerprintProtectionLevel.entries.firstOrNull { it.name == fpLevelName }
          ?: FingerprintProtectionLevel.STANDARD
      val fireCategories =
        DataClearingPresets.decodeCategories(
          prefs[Keys.FIRE_CLEAR_CATEGORIES],
          DataClearingPresets.DEFAULT_FIRE_CATEGORIES,
        )
      val autoCategories =
        DataClearingPresets.sanitizeAutomaticCategories(
          DataClearingPresets.decodeCategories(
            prefs[Keys.AUTO_CLEAR_CATEGORIES],
            DataClearingPresets.DEFAULT_AUTO_CLEAR_CATEGORIES,
          )
        )
      val autoClearWhenName = prefs[Keys.AUTO_CLEAR_WHEN] ?: DataClearWhenOption.APP_EXIT_ONLY.name
      val autoClearWhen =
        DataClearWhenOption.entries.firstOrNull { it.name == autoClearWhenName }
          ?: DataClearWhenOption.APP_EXIT_ONLY
      val autoClearScreenOffName =
        prefs[Keys.AUTO_CLEAR_SCREEN_OFF] ?: DataClearScreenOffOption.OFF.name
      val autoClearScreenOff =
        DataClearScreenOffOption.entries.firstOrNull { it.name == autoClearScreenOffName }
          ?: DataClearScreenOffOption.OFF
      BrowserSettings(
        searchEngine = searchEngine,
        javaScriptEnabled = prefs[Keys.JAVASCRIPT_ENABLED] ?: true,
        darkWebContent = prefs[Keys.DARK_WEB_CONTENT] ?: false,
        blockPopups = prefs[Keys.BLOCK_POPUPS] ?: true,
        desktopModeDefault = prefs[Keys.DESKTOP_MODE_DEFAULT] ?: false,
        hasSeededShortcuts = prefs[Keys.HAS_SEEDED_SHORTCUTS] ?: false,
        adBlockEnabled = prefs[Keys.ADBLOCK_ENABLED] ?: true,
        httpsUpgradeMode = httpsUpgradeMode,
        safeBrowsingEnabled = prefs[Keys.SAFE_BROWSING_ENABLED] ?: true,
        webRtcPolicy = webRtcPolicy,
        webSocketProtectionEnabled = prefs[Keys.WEBSOCKET_PROTECTION_ENABLED] ?: true,
        dnsTrackerProtectionEnabled = prefs[Keys.DNS_TRACKER_PROTECTION_ENABLED] ?: true,
        fingerprintProtectionLevel = fingerprintLevel,
        fingerprintCanvasEnabled = prefs[Keys.FP_CANVAS_ENABLED] ?: true,
        fingerprintWebGlEnabled = prefs[Keys.FP_WEBGL_ENABLED] ?: true,
        fingerprintAudioEnabled = prefs[Keys.FP_AUDIO_ENABLED] ?: true,
        fingerprintFontEnabled = prefs[Keys.FP_FONT_ENABLED] ?: true,
        fingerprintNavigatorDeviceEnabled = prefs[Keys.FP_NAVIGATOR_DEVICE_ENABLED] ?: true,
        fireClearCategories = fireCategories,
        autoClearEnabled = prefs[Keys.AUTO_CLEAR_ENABLED] ?: false,
        autoClearCategories = autoCategories,
        autoClearWhen = autoClearWhen,
        autoClearScreenOff = autoClearScreenOff,
        homeShortcutPage = (prefs[Keys.HOME_SHORTCUT_PAGE] ?: 0).coerceAtLeast(0),
        quickAccessShortcuts = QuickAccessDefaults.decode(prefs[Keys.QUICK_ACCESS_ITEMS]),
      )
    }

  suspend fun setSearchEngine(engine: SearchEngine) {
    dataStore.edit { it[Keys.SEARCH_ENGINE] = engine.name }
  }

  suspend fun setJavaScriptEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.JAVASCRIPT_ENABLED] = enabled }
  }

  suspend fun setDarkWebContent(enabled: Boolean) {
    dataStore.edit { it[Keys.DARK_WEB_CONTENT] = enabled }
  }

  suspend fun setBlockPopups(enabled: Boolean) {
    dataStore.edit { it[Keys.BLOCK_POPUPS] = enabled }
  }

  suspend fun setDesktopModeDefault(enabled: Boolean) {
    dataStore.edit { it[Keys.DESKTOP_MODE_DEFAULT] = enabled }
  }

  suspend fun markShortcutsSeeded() {
    dataStore.edit { it[Keys.HAS_SEEDED_SHORTCUTS] = true }
  }

  suspend fun setAdBlockEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.ADBLOCK_ENABLED] = enabled }
  }

  suspend fun setHttpsUpgradeMode(mode: HttpsUpgradeMode) {
    dataStore.edit { it[Keys.HTTPS_UPGRADE_MODE] = mode.name }
  }

  suspend fun setSafeBrowsingEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.SAFE_BROWSING_ENABLED] = enabled }
  }

  suspend fun setWebRtcPolicy(policy: WebRtcPolicy) {
    dataStore.edit { it[Keys.WEBRTC_POLICY] = policy.name }
  }

  suspend fun setWebSocketProtectionEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.WEBSOCKET_PROTECTION_ENABLED] = enabled }
  }

  suspend fun setDnsTrackerProtectionEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.DNS_TRACKER_PROTECTION_ENABLED] = enabled }
  }

  suspend fun setFingerprintProtectionLevel(level: FingerprintProtectionLevel) {
    dataStore.edit { it[Keys.FINGERPRINT_PROTECTION_LEVEL] = level.name }
  }

  suspend fun setFingerprintCanvasEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.FP_CANVAS_ENABLED] = enabled }
  }

  suspend fun setFingerprintWebGlEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.FP_WEBGL_ENABLED] = enabled }
  }

  suspend fun setFingerprintAudioEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.FP_AUDIO_ENABLED] = enabled }
  }

  suspend fun setFingerprintFontEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.FP_FONT_ENABLED] = enabled }
  }

  suspend fun setFingerprintNavigatorDeviceEnabled(enabled: Boolean) {
    dataStore.edit { it[Keys.FP_NAVIGATOR_DEVICE_ENABLED] = enabled }
  }

  suspend fun setFireClearCategories(categories: Set<DataClearCategory>) {
    dataStore.edit {
      it[Keys.FIRE_CLEAR_CATEGORIES] = DataClearingPresets.encodeCategories(categories)
    }
  }

  suspend fun setAutoClearEnabled(enabled: Boolean) {
    dataStore.edit { prefs ->
      prefs[Keys.AUTO_CLEAR_ENABLED] = enabled
      if (enabled && prefs[Keys.AUTO_CLEAR_CATEGORIES].isNullOrEmpty()) {
        prefs[Keys.AUTO_CLEAR_CATEGORIES] =
          DataClearingPresets.encodeCategories(DataClearingPresets.DEFAULT_AUTO_CLEAR_CATEGORIES)
      }
      if (!enabled) {
        prefs.remove(Keys.APP_BACKGROUNDED_ELAPSED_MS)
        prefs.remove(Keys.APP_SCREEN_OFF_ELAPSED_MS)
      }
    }
  }

  suspend fun setAutoClearCategories(categories: Set<DataClearCategory>) {
    val sanitized = DataClearingPresets.sanitizeAutomaticCategories(categories)
    dataStore.edit {
      it[Keys.AUTO_CLEAR_CATEGORIES] = DataClearingPresets.encodeCategories(sanitized)
    }
  }

  suspend fun setAutoClearWhen(option: DataClearWhenOption) {
    dataStore.edit { it[Keys.AUTO_CLEAR_WHEN] = option.name }
  }

  suspend fun setAutoClearScreenOff(option: DataClearScreenOffOption) {
    dataStore.edit { prefs ->
      prefs[Keys.AUTO_CLEAR_SCREEN_OFF] = option.name
      if (option == DataClearScreenOffOption.OFF) {
        prefs.remove(Keys.APP_SCREEN_OFF_ELAPSED_MS)
      }
    }
  }

  suspend fun isAppUsedSinceLastClear(): Boolean =
    dataStore.data.first()[Keys.APP_USED_SINCE_LAST_CLEAR] ?: false

  suspend fun setAppUsedSinceLastClear(used: Boolean) {
    dataStore.edit { it[Keys.APP_USED_SINCE_LAST_CLEAR] = used }
  }

  suspend fun getAppBackgroundedElapsedMs(): Long =
    dataStore.data.first()[Keys.APP_BACKGROUNDED_ELAPSED_MS] ?: -1L

  suspend fun setAppBackgroundedElapsedMs(elapsedMs: Long?) {
    dataStore.edit { prefs ->
      if (elapsedMs == null || elapsedMs < 0L) {
        prefs.remove(Keys.APP_BACKGROUNDED_ELAPSED_MS)
      } else {
        prefs[Keys.APP_BACKGROUNDED_ELAPSED_MS] = elapsedMs
      }
    }
  }

  suspend fun getAppScreenOffElapsedMs(): Long =
    dataStore.data.first()[Keys.APP_SCREEN_OFF_ELAPSED_MS] ?: -1L

  suspend fun setAppScreenOffElapsedMs(elapsedMs: Long?) {
    dataStore.edit { prefs ->
      if (elapsedMs == null || elapsedMs < 0L) {
        prefs.remove(Keys.APP_SCREEN_OFF_ELAPSED_MS)
      } else {
        prefs[Keys.APP_SCREEN_OFF_ELAPSED_MS] = elapsedMs
      }
    }
  }

  suspend fun getLastExecutedClearWorkerId(): String =
    dataStore.data.first()[Keys.LAST_EXECUTED_CLEAR_WORKER_ID] ?: ""

  suspend fun setLastExecutedClearWorkerId(workerId: String) {
    dataStore.edit { it[Keys.LAST_EXECUTED_CLEAR_WORKER_ID] = workerId }
  }

  suspend fun setPendingAutoClearNotice(notice: String?) {
    dataStore.edit { prefs ->
      if (notice.isNullOrBlank()) {
        prefs.remove(Keys.PENDING_AUTO_CLEAR_NOTICE)
      } else {
        prefs[Keys.PENDING_AUTO_CLEAR_NOTICE] = notice
      }
    }
  }

  suspend fun consumePendingAutoClearNotice(): String? {
    var consumed: String? = null
    dataStore.edit { prefs ->
      consumed = prefs[Keys.PENDING_AUTO_CLEAR_NOTICE]
      prefs.remove(Keys.PENDING_AUTO_CLEAR_NOTICE)
    }
    return consumed
  }

  suspend fun setHomeShortcutPage(page: Int) {
    dataStore.edit { it[Keys.HOME_SHORTCUT_PAGE] = page.coerceAtLeast(0) }
  }

  suspend fun setQuickAccessShortcuts(items: List<QuickAccessShortcut>) {
    dataStore.edit { it[Keys.QUICK_ACCESS_ITEMS] = QuickAccessDefaults.encode(items) }
  }

  suspend fun updateQuickAccessShortcuts(
    transform: (List<QuickAccessShortcut>) -> List<QuickAccessShortcut>,
  ) {
    dataStore.edit { prefs ->
      val current = QuickAccessDefaults.decode(prefs[Keys.QUICK_ACCESS_ITEMS])
      prefs[Keys.QUICK_ACCESS_ITEMS] = QuickAccessDefaults.encode(transform(current))
    }
  }

  @VisibleForTesting
  suspend fun clearForTest() {
    dataStore.edit { it.clear() }
  }
}
