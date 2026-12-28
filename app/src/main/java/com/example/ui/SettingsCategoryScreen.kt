package com.example.ui

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ChromeReaderMode
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoDelete
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Https
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Javascript
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SensorsOff
import androidx.compose.material.icons.rounded.WebAssetOff
import com.example.ui.components.ObsidianIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.webkit.WebViewCompat
import com.example.BuildConfig
import com.example.R
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.PrivateDnsMode
import com.example.engine.security.WebRtcPolicy
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.BurnConfirmDialog
import com.example.ui.components.OpenSourceNoticesDialog
import com.example.ui.components.SearchEnginePickerDialog
import com.example.ui.components.SettingsCard
import com.example.ui.components.SettingsCardDivider
import com.example.ui.components.SettingsIconBadge
import com.example.ui.components.SettingsNavigationRow
import com.example.ui.components.SettingsRadioRow
import com.example.ui.components.SettingsStatusRow
import com.example.ui.components.SettingsToggleRow
import com.example.ui.components.WebRtcPolicyPickerDialog
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import kotlinx.coroutines.launch

@Composable
fun SettingsCategoryScreen(
  category: SettingsCategory,
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
  onBurnCompleted: () -> Unit = onNavigateBack,
  onNavigateToAdBlockSettings: () -> Unit = {},
  onNavigateToFilterLists: () -> Unit = {},
  onNavigateToDataClearingSettings: () -> Unit = {},
  onNavigateToAutomaticDataClearing: () -> Unit = {},
  onNavigateToDownloads: () -> Unit = {},
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val settings = uiState.settings
  val adBlock = uiState.adBlock
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val snackbarHostState = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()

  var showSearchEngineDialog by remember { mutableStateOf(false) }
  var showWebRtcDialog by remember { mutableStateOf(false) }
  var showBurnDialog by remember { mutableStateOf(false) }
  var showLicensesDialog by remember { mutableStateOf(false) }
  var defaultBrowserSummary by remember { mutableStateOf(resolveDefaultBrowserSummary(context)) }

  val defaultBrowserLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      defaultBrowserSummary = resolveDefaultBrowserSummary(context)
    }

  DisposableEffect(lifecycleOwner, context) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        defaultBrowserSummary = resolveDefaultBrowserSummary(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val webViewVersionLabel =
    remember(context) {
      val version = WebViewCompat.getCurrentWebViewPackage(context)?.versionName
      if (!version.isNullOrBlank()) {
        context.getString(R.string.setting_about_engine_version, version)
      } else {
        context.getString(R.string.setting_about_engine_default)
      }
    }

  val layoutDirection = LocalLayoutDirection.current
  val navBarPadding = WindowInsets.navigationBars.asPaddingValues()

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    snackbarHost = {
      SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.navigationBarsPadding(),
      )
    },
    topBar = {
      BrowserTopHeader(
        title = stringResource(category.titleRes),
        onBackClick = onNavigateBack,
      )
    },
  ) { innerPadding ->
    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(MaterialTheme.colorScheme.background)
          .padding(top = innerPadding.calculateTopPadding()),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        modifier =
          Modifier.widthIn(max = 640.dp)
            .fillMaxSize()
            .testTag("settings_category_list"),
        contentPadding =
          PaddingValues(
            start = navBarPadding.calculateStartPadding(layoutDirection),
            end = navBarPadding.calculateEndPadding(layoutDirection),
            top = BrowserDimensions.Space4,
            bottom = BrowserDimensions.Space24 + navBarPadding.calculateBottomPadding(),
          ),
      ) {
        when (category) {
          SettingsCategory.GENERAL -> {
            item(key = "general_card") {
              SettingsCard {
                SettingsNavigationRow(
                  icon = Icons.Rounded.OpenInBrowser,
                  title = stringResource(R.string.setting_default_browser),
                  subtitle = defaultBrowserSummary,
                  onClick = {
                    openDefaultBrowserSettings(
                      context = context,
                      launchRoleIntent = { intent -> defaultBrowserLauncher.launch(intent) },
                      onUnavailable = {
                        scope.launch {
                          snackbarHostState.showSnackbar(
                            context.getString(R.string.default_browser_settings_unavailable)
                          )
                        }
                      },
                    )
                  },
                  modifier = Modifier.testTag("setting_default_browser_row"),
                )
                SettingsCardDivider()
                SettingsNavigationRow(
                  icon = ObsidianIcons.Search,
                  title = stringResource(R.string.search_engine),
                  subtitle = stringResource(R.string.setting_search_engine_desc),
                  valueText = settings.searchEngine.displayName,
                  onClick = { showSearchEngineDialog = true },
                  modifier = Modifier.testTag("setting_search_engine_row"),
                )
              }
            }
          }

          SettingsCategory.APPEARANCE_NAVIGATION -> {
            item(key = "appearance_card") {
              SettingsCard {
                SettingsToggleRow(
                  icon = Icons.Rounded.DarkMode,
                  title = stringResource(R.string.setting_dark_pages),
                  subtitle = stringResource(R.string.setting_dark_pages_desc),
                  checked = settings.darkWebContent,
                  onCheckedChange = viewModel::setDarkWebContent,
                  switchTestTag = "setting_dark_theme_switch",
                  modifier = Modifier.testTag("setting_dark_theme_row"),
                )
                SettingsCardDivider()
                SettingsToggleRow(
                  icon = Icons.Rounded.DesktopWindows,
                  title = stringResource(R.string.setting_desktop_default),
                  subtitle = stringResource(R.string.setting_desktop_default_desc),
                  checked = settings.desktopModeDefault,
                  onCheckedChange = viewModel::setDesktopModeDefault,
                  switchTestTag = "setting_desktop_default_switch",
                  modifier = Modifier.testTag("setting_desktop_default_row"),
                )
              }
            }
          }

          SettingsCategory.START_PAGE -> {
            item(key = "start_page_card") {
              SettingsCard {
                SettingsStatusRow(
                  icon = Icons.Rounded.GridView,
                  title = stringResource(R.string.setting_start_page_shortcuts_title),
                  subtitle = stringResource(R.string.setting_start_page_shortcuts_desc),
                  modifier = Modifier.testTag("setting_start_page_shortcuts_status"),
                )
                SettingsCardDivider()
                SettingsStatusRow(
                  icon = ObsidianIcons.Bookmark,
                  title = stringResource(R.string.setting_start_page_nav_strip_title),
                  subtitle = stringResource(R.string.setting_start_page_nav_strip_desc),
                  modifier = Modifier.testTag("setting_start_page_nav_strip_status"),
                )
              }
            }
          }

          SettingsCategory.ACCESSIBILITY_READING -> {
            item(key = "accessibility_card") {
              SettingsCard {
                SettingsStatusRow(
                  icon = Icons.Rounded.AccessibilityNew,
                  title = stringResource(R.string.setting_accessibility_text_title),
                  subtitle = stringResource(R.string.setting_accessibility_text_desc),
                  modifier = Modifier.testTag("setting_accessibility_text_status"),
                )
                SettingsCardDivider()
                SettingsStatusRow(
                  icon = Icons.AutoMirrored.Rounded.ChromeReaderMode,
                  title = stringResource(R.string.setting_accessibility_reading_title),
                  subtitle = stringResource(R.string.setting_accessibility_reading_desc),
                  modifier = Modifier.testTag("setting_accessibility_reader_status"),
                )
              }
            }
          }

          SettingsCategory.PRIVACY_SECURITY -> {
            item(key = "privacy_card") {
              SettingsCard {
                val httpsOnlyEnabled = settings.httpsUpgradeMode == HttpsUpgradeMode.HTTPS_ONLY
                SettingsToggleRow(
                  icon = Icons.Rounded.Https,
                  title = stringResource(R.string.setting_https_only),
                  subtitle =
                    stringResource(
                      if (httpsOnlyEnabled) R.string.setting_https_only_desc_on
                      else R.string.setting_https_only_desc_off
                    ),
                  checked = httpsOnlyEnabled,
                  onCheckedChange = viewModel::setHttpsOnlyModeEnabled,
                  switchTestTag = "setting_https_only_switch",
                  modifier = Modifier.testTag("setting_https_only_row"),
                )
                SettingsCardDivider()
                val safeBrowsingSupported = uiState.isSafeBrowsingSupported
                SettingsToggleRow(
                  icon = Icons.Rounded.GppGood,
                  title = stringResource(R.string.setting_safe_browsing),
                  subtitle =
                    stringResource(
                      if (safeBrowsingSupported) R.string.setting_safe_browsing_desc
                      else R.string.setting_safe_browsing_unavailable
                    ),
                  checked = safeBrowsingSupported && settings.safeBrowsingEnabled,
                  enabled = safeBrowsingSupported,
                  onCheckedChange = viewModel::setSafeBrowsingEnabled,
                  switchTestTag = "setting_safe_browsing_switch",
                  modifier = Modifier.testTag("setting_safe_browsing_row"),
                )
                SettingsCardDivider()
                SettingsStatusRow(
                  icon = Icons.Rounded.Lock,
                  title = stringResource(R.string.setting_mixed_content_title),
                  subtitle = stringResource(R.string.setting_mixed_content_desc),
                  trailingLabel = stringResource(R.string.always_blocked_badge),
                  trailingColor = BrowserColors.TextSecondary,
                  modifier = Modifier.testTag("setting_mixed_content_row"),
                )
                SettingsCardDivider()
                val webRtcSummary =
                  when (settings.webRtcPolicy) {
                    WebRtcPolicy.RESTRICT_LOCAL_IP ->
                      stringResource(R.string.setting_webrtc_desc_short_restrict)
                    WebRtcPolicy.DISABLED -> stringResource(R.string.setting_webrtc_desc_short_disabled)
                    WebRtcPolicy.ALLOW -> stringResource(R.string.setting_webrtc_desc_short_allow)
                  }
                SettingsNavigationRow(
                  icon = Icons.Rounded.SensorsOff,
                  title = stringResource(R.string.setting_webrtc_title),
                  subtitle = webRtcSummary,
                  onClick = { showWebRtcDialog = true },
                  modifier = Modifier.testTag("setting_webrtc_row"),
                )
              }
            }
            item(key = "antifp_spacer") {
              SettingsCardDivider(startIndent = false, modifier = Modifier.padding(vertical = BrowserDimensions.Space4))
            }
            item(key = "antifp_group") {
              SettingsCard {
                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .padding(
                        start = BrowserDimensions.Space16,
                        end = BrowserDimensions.Space16,
                        top = BrowserDimensions.Space12,
                        bottom = BrowserDimensions.Space4,
                      ),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  SettingsIconBadge(
                    icon = Icons.Rounded.Fingerprint,
                    iconTint = BrowserColors.IconSecondary,
                  )
                  Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
                  Text(
                    text = stringResource(R.string.antifp_section_title),
                    style = BrowserTypography.Body,
                    color = BrowserColors.TextPrimary,
                  )
                }
                SettingsRadioRow(
                  title = stringResource(R.string.antifp_level_standard),
                  subtitle = stringResource(R.string.antifp_level_standard_desc),
                  selected = settings.fingerprintProtectionLevel == FingerprintProtectionLevel.STANDARD,
                  onClick = { viewModel.setFingerprintProtectionLevel(FingerprintProtectionLevel.STANDARD) },
                  indentStart = true,
                  modifier = Modifier.testTag("antifp_level_standard"),
                )
                SettingsRadioRow(
                  title = stringResource(R.string.antifp_level_strict),
                  subtitle = stringResource(R.string.antifp_level_strict_desc),
                  selected = settings.fingerprintProtectionLevel == FingerprintProtectionLevel.STRICT,
                  onClick = { viewModel.setFingerprintProtectionLevel(FingerprintProtectionLevel.STRICT) },
                  indentStart = true,
                  modifier = Modifier.testTag("antifp_level_strict"),
                )
                SettingsRadioRow(
                  title = stringResource(R.string.antifp_level_custom),
                  subtitle = stringResource(R.string.antifp_level_custom_desc),
                  selected = settings.fingerprintProtectionLevel == FingerprintProtectionLevel.CUSTOM,
                  onClick = { viewModel.setFingerprintProtectionLevel(FingerprintProtectionLevel.CUSTOM) },
                  indentStart = true,
                  modifier = Modifier.testTag("antifp_level_custom"),
                )
                if (settings.fingerprintProtectionLevel == FingerprintProtectionLevel.CUSTOM) {
                  SettingsCardDivider()
                  SettingsToggleRow(
                    icon = null,
                    title = stringResource(R.string.antifp_surface_canvas),
                    subtitle = stringResource(R.string.antifp_surface_canvas_desc),
                    checked = settings.fingerprintCanvasEnabled,
                    onCheckedChange = viewModel::setFingerprintCanvasEnabled,
                    switchTestTag = "antifp_switch_canvas",
                    indentStart = true,
                  )
                  SettingsToggleRow(
                    icon = null,
                    title = stringResource(R.string.antifp_surface_webgl),
                    subtitle = stringResource(R.string.antifp_surface_webgl_desc),
                    checked = settings.fingerprintWebGlEnabled,
                    onCheckedChange = viewModel::setFingerprintWebGlEnabled,
                    switchTestTag = "antifp_switch_webgl",
                    indentStart = true,
                  )
                  SettingsToggleRow(
                    icon = null,
                    title = stringResource(R.string.antifp_surface_audio),
                    subtitle = stringResource(R.string.antifp_surface_audio_desc),
                    checked = settings.fingerprintAudioEnabled,
                    onCheckedChange = viewModel::setFingerprintAudioEnabled,
                    switchTestTag = "antifp_switch_audio",
                    indentStart = true,
                  )
                  SettingsToggleRow(
                    icon = null,
                    title = stringResource(R.string.antifp_surface_fonts),
                    subtitle = stringResource(R.string.antifp_surface_fonts_desc),
                    checked = settings.fingerprintFontEnabled,
                    onCheckedChange = viewModel::setFingerprintFontEnabled,
                    switchTestTag = "antifp_switch_fonts",
                    indentStart = true,
                  )
                  SettingsToggleRow(
                    icon = null,
                    title = stringResource(R.string.antifp_surface_navigator),
                    subtitle = stringResource(R.string.antifp_surface_navigator_desc),
                    checked = settings.fingerprintNavigatorDeviceEnabled,
                    onCheckedChange = viewModel::setFingerprintNavigatorDeviceEnabled,
                    switchTestTag = "antifp_switch_navigator",
                    indentStart = true,
                  )
                }
              }
            }
          }

          SettingsCategory.AD_TRACKER_BLOCKING -> {
            item(key = "adblock_card") {
              SettingsCard {
                SettingsNavigationRow(
                  icon = ObsidianIcons.ShieldCheck,
                  title = stringResource(R.string.setting_adblock_title),
                  subtitle =
                    if (adBlock.globalEnabled) {
                      stringResource(R.string.adblock_settings_subtitle_on, adBlock.enabledListCount)
                    } else {
                      stringResource(R.string.adblock_settings_subtitle_off)
                    },
                  onClick = onNavigateToAdBlockSettings,
                  modifier = Modifier.testTag("settings_adblock_row"),
                )
                SettingsCardDivider()
                val listSummary =
                  when {
                    adBlock.filterLists.isEmpty() -> stringResource(R.string.adblock_manage_lists)
                    !adBlock.globalEnabled ->
                      stringResource(
                        R.string.setting_filter_lists_desc_paused,
                        adBlock.enabledListCount,
                        adBlock.filterLists.size,
                      )
                    else ->
                      stringResource(
                        R.string.setting_filter_lists_desc_active,
                        adBlock.enabledListCount,
                        adBlock.filterLists.size,
                        formatSyncTimestamp(adBlock.lastSuccessfulUpdateAt),
                      )
                  }
                SettingsNavigationRow(
                  icon = Icons.Rounded.FilterList,
                  title = stringResource(R.string.adblock_filter_lists_title),
                  subtitle = listSummary,
                  onClick = onNavigateToFilterLists,
                  modifier = Modifier.testTag("settings_filter_lists_row"),
                )
                SettingsCardDivider()
                SettingsToggleRow(
                  icon = Icons.Rounded.Lan,
                  title = stringResource(R.string.setting_websocket_title),
                  subtitle = stringResource(R.string.setting_websocket_desc),
                  checked = settings.webSocketProtectionEnabled,
                  onCheckedChange = viewModel::setWebSocketProtectionEnabled,
                  switchTestTag = "setting_websocket_switch",
                  modifier = Modifier.testTag("setting_websocket_row"),
                )
                SettingsCardDivider()
                SettingsToggleRow(
                  icon = Icons.Rounded.Public,
                  title = stringResource(R.string.setting_dns_tracker_title),
                  subtitle = stringResource(R.string.setting_dns_tracker_desc),
                  checked = settings.dnsTrackerProtectionEnabled,
                  onCheckedChange = viewModel::setDnsTrackerProtectionEnabled,
                  switchTestTag = "setting_dns_tracker_switch",
                  modifier = Modifier.testTag("setting_dns_tracker_row"),
                )
              }
            }
          }

          SettingsCategory.DATA_CLEARING -> {
            item(key = "data_clearing_card") {
              SettingsCard {
                val autoSummary =
                  if (settings.autoClearEnabled) {
                    stringResource(
                      R.string.data_clearing_settings_on,
                      autoClearSummaryLabel(settings.autoClearWhen, settings.autoClearScreenOff),
                    )
                  } else {
                    stringResource(R.string.data_clearing_settings_off)
                  }
                SettingsNavigationRow(
                  icon = Icons.Rounded.CleaningServices,
                  title = stringResource(R.string.data_clearing_row_title),
                  subtitle = autoSummary,
                  onClick = onNavigateToDataClearingSettings,
                  modifier = Modifier.testTag("settings_data_clearing_row"),
                )
                SettingsCardDivider()
                val valueLabel =
                  if (settings.autoClearEnabled) {
                    autoClearSummaryLabel(settings.autoClearWhen, settings.autoClearScreenOff)
                  } else {
                    stringResource(R.string.data_clearing_auto_off)
                  }
                SettingsNavigationRow(
                  icon = Icons.Rounded.AutoDelete,
                  title = stringResource(R.string.setting_auto_clear_title),
                  subtitle = stringResource(R.string.setting_auto_clear_desc),
                  valueText = valueLabel,
                  onClick = onNavigateToAutomaticDataClearing,
                  modifier = Modifier.testTag("settings_auto_clear_row"),
                )
                SettingsCardDivider()
                SettingsNavigationRow(
                  icon = ObsidianIcons.Flame,
                  title = stringResource(R.string.burn_browsing_data),
                  subtitle = stringResource(R.string.setting_burn_data_desc),
                  showChevron = false,
                  iconTint = BrowserColors.FlameAccent,
                  titleColor = BrowserColors.FlameAccent,
                  onClick = { showBurnDialog = true },
                  modifier = Modifier.testTag("settings_burn_button"),
                )
              }
            }
          }

          SettingsCategory.PERMISSIONS_SITE_SETTINGS -> {
            item(key = "permissions_card") {
              SettingsCard {
                SettingsToggleRow(
                  icon = Icons.Rounded.Javascript,
                  title = stringResource(R.string.setting_javascript),
                  subtitle = stringResource(R.string.setting_javascript_desc),
                  checked = settings.javaScriptEnabled,
                  onCheckedChange = viewModel::setJavaScriptEnabled,
                  switchTestTag = "setting_javascript_switch",
                  modifier = Modifier.testTag("setting_javascript_row"),
                )
                SettingsCardDivider()
                SettingsToggleRow(
                  icon = Icons.Rounded.WebAssetOff,
                  title = stringResource(R.string.setting_block_popups),
                  subtitle = stringResource(R.string.setting_block_popups_desc),
                  checked = settings.blockPopups,
                  onCheckedChange = viewModel::setBlockPopups,
                  switchTestTag = "setting_block_popups_switch",
                  modifier = Modifier.testTag("setting_block_popups_row"),
                )
              }
            }
          }

          SettingsCategory.PASSWORDS_DOWNLOADS_STORAGE -> {
            item(key = "downloads_card") {
              SettingsCard {
                val downloadCount = uiState.downloads.size
                SettingsNavigationRow(
                  icon = ObsidianIcons.Download,
                  title = stringResource(R.string.setting_manage_downloads),
                  subtitle =
                    if (downloadCount > 0) {
                      stringResource(R.string.setting_manage_downloads_desc, downloadCount)
                    } else {
                      stringResource(R.string.setting_manage_downloads_empty)
                    },
                  onClick = onNavigateToDownloads,
                  modifier = Modifier.testTag("settings_downloads_row"),
                )
                SettingsCardDivider()
                SettingsNavigationRow(
                  icon = Icons.Rounded.FolderOpen,
                  title = stringResource(R.string.setting_system_downloads),
                  subtitle = stringResource(R.string.setting_system_downloads_desc),
                  onClick = {
                    val opened =
                      try {
                        context.startActivity(
                          Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                          }
                        )
                        true
                      } catch (_: ActivityNotFoundException) {
                        false
                      }
                    if (!opened) {
                      scope.launch {
                        snackbarHostState.showSnackbar(context.getString(R.string.downloads_unavailable))
                      }
                    }
                  },
                  modifier = Modifier.testTag("settings_system_downloads_row"),
                )
              }
            }
          }

          SettingsCategory.ADVANCED -> {
            item(key = "private_dns_card") {
              SettingsCard {
                val dnsStatus = uiState.dnsPrivacyStatus
                val privateDnsSubtitle =
                  when {
                    !dnsStatus.isConnected -> stringResource(R.string.setting_private_dns_disconnected)
                    dnsStatus.privateDnsMode == PrivateDnsMode.STRICT_HOSTNAME ->
                      stringResource(
                        R.string.setting_private_dns_strict,
                        dnsStatus.privateDnsServerName.orEmpty(),
                      )
                    dnsStatus.privateDnsMode == PrivateDnsMode.OPPORTUNISTIC ->
                      stringResource(R.string.setting_private_dns_opportunistic)
                    dnsStatus.privateDnsMode == PrivateDnsMode.OFF ->
                      stringResource(R.string.setting_private_dns_off)
                    else -> stringResource(R.string.setting_private_dns_unknown)
                  }
                SettingsStatusRow(
                  icon = Icons.Rounded.Dns,
                  title = stringResource(R.string.setting_private_dns_title),
                  subtitle = privateDnsSubtitle,
                  modifier = Modifier.testTag("setting_private_dns_status_row"),
                )
              }
            }
          }

          SettingsCategory.SYNC_BACKUP -> {
            item(key = "sync_backup_card") {
              SettingsCard {
                SettingsStatusRow(
                  icon = Icons.Rounded.CloudOff,
                  title = stringResource(R.string.setting_sync_local_only_title),
                  subtitle = stringResource(R.string.setting_sync_local_only_desc),
                  modifier = Modifier.testTag("setting_sync_backup_status"),
                )
              }
            }
          }

          SettingsCategory.ABOUT -> {
            item(key = "about_card") {
              SettingsCard {
                SettingsStatusRow(
                  icon = Icons.Rounded.Info,
                  title = stringResource(R.string.setting_about_version),
                  subtitle =
                    stringResource(
                      R.string.setting_about_version_value,
                      BuildConfig.VERSION_NAME,
                      BuildConfig.VERSION_CODE,
                    ),
                  modifier = Modifier.testTag("setting_about_version_row"),
                )
                SettingsCardDivider()
                SettingsStatusRow(
                  icon = Icons.Rounded.Code,
                  title = stringResource(R.string.setting_about_engine),
                  subtitle = webViewVersionLabel,
                  modifier = Modifier.testTag("setting_about_engine_row"),
                )
                SettingsCardDivider()
                SettingsNavigationRow(
                  icon = Icons.Rounded.Description,
                  title = stringResource(R.string.setting_about_licenses),
                  subtitle = stringResource(R.string.setting_about_licenses_desc),
                  onClick = { showLicensesDialog = true },
                  modifier = Modifier.testTag("setting_about_licenses_row"),
                )
              }
            }
          }
        }
      }
    }
  }

  if (showSearchEngineDialog) {
    SearchEnginePickerDialog(
      selectedEngine = settings.searchEngine,
      onSelect = { engine ->
        viewModel.setSearchEngine(engine)
        showSearchEngineDialog = false
      },
      onDismiss = { showSearchEngineDialog = false },
    )
  }

  if (showWebRtcDialog) {
    WebRtcPolicyPickerDialog(
      selectedPolicy = settings.webRtcPolicy,
      onSelect = { policy ->
        viewModel.setWebRtcPolicy(policy)
        showWebRtcDialog = false
      },
      onDismiss = { showWebRtcDialog = false },
    )
  }

  if (showBurnDialog) {
    BurnConfirmDialog(
      onDismiss = { showBurnDialog = false },
      onConfirmBurn = {
        showBurnDialog = false
        viewModel.clearWithConfiguredFireOptions(context)
        onBurnCompleted()
      },
      selectedCategories = settings.fireClearCategories,
      hasActiveDownloads = uiState.hasActiveDownloads,
      onOpenDataClearingSettings = onNavigateToDataClearingSettings,
    )
  }

  if (showLicensesDialog) {
    OpenSourceNoticesDialog(onDismiss = { showLicensesDialog = false })
  }
}
