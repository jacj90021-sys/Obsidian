package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FontDownload
import androidx.compose.material.icons.outlined.GppGood
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Https
import androidx.compose.material.icons.outlined.Javascript
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.SearchEngine
import com.example.engine.security.FingerprintProtectionLevel
import com.example.engine.security.HttpsUpgradeMode
import com.example.engine.security.PrivateDnsMode
import com.example.engine.security.WebRtcPolicy
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.BurnConfirmDialog
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun SettingsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
  onNavigateToAdBlockSettings: () -> Unit = {},
  onNavigateToDataClearingSettings: () -> Unit = {},
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val settings = uiState.settings
  val adBlock = uiState.adBlock
  val context = LocalContext.current
  var showBurnDialog by remember { mutableStateOf(false) }

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.settings),
        onBackClick = onNavigateBack,
      )
    },
  ) { innerPadding ->
    LazyColumn(
      modifier = Modifier.fillMaxSize().padding(innerPadding).testTag("settings_list"),
      contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
      verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space16),
    ) {
      item {
        SectionHeader(title = stringResource(R.string.search_engine))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            SearchEngine.entries.forEach { engine ->
              Row(
                modifier =
                  Modifier.fillMaxWidth()
                    .height(48.dp)
                    .clickable { viewModel.setSearchEngine(engine) }
                    .padding(horizontal = BrowserDimensions.Space12),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  imageVector = Icons.Outlined.Search,
                  contentDescription = null,
                  tint = BrowserColors.TextSecondary,
                  modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
                Text(
                  text = engine.displayName,
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                  modifier = Modifier.weight(1f),
                )
                RadioButton(
                  selected = settings.searchEngine == engine,
                  onClick = { viewModel.setSearchEngine(engine) },
                  colors =
                    RadioButtonDefaults.colors(
                      selectedColor = BrowserColors.AccentPrimary,
                      unselectedColor = BrowserColors.TextSecondary,
                    ),
                )
              }
            }
          }
        }
      }

      item {
        SectionHeader(title = stringResource(R.string.adblock_protection))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          onClick = onNavigateToAdBlockSettings,
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
          modifier = Modifier.fillMaxWidth().testTag("settings_adblock_row"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.Shield,
              contentDescription = null,
              tint =
                if (adBlock.globalEnabled) BrowserColors.SecureGreen
                else BrowserColors.FlameAccent,
              modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.adblock_settings_title),
                style = BrowserTypography.SectionTitle,
                color = BrowserColors.TextPrimary,
              )
              Text(
                text =
                  if (adBlock.globalEnabled) {
                    stringResource(R.string.adblock_settings_subtitle_on, adBlock.enabledListCount)
                  } else {
                    stringResource(R.string.adblock_settings_subtitle_off)
                  },
                style = BrowserTypography.Secondary,
                color = BrowserColors.TextSecondary,
              )
            }
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
              contentDescription = stringResource(R.string.adblock_settings_title),
              tint = BrowserColors.TextSecondary,
            )
          }
        }
      }

      item {
        val httpsOnlyEnabled = settings.httpsUpgradeMode == HttpsUpgradeMode.HTTPS_ONLY
        val safeBrowsingSupported = uiState.isSafeBrowsingSupported
        SectionHeader(title = stringResource(R.string.security_settings))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            SettingsToggleRow(
              icon = Icons.Outlined.Https,
              title = stringResource(R.string.setting_https_only),
              subtitle =
                stringResource(
                  if (httpsOnlyEnabled) R.string.setting_https_only_desc_on
                  else R.string.setting_https_only_desc_off
                ),
              checked = httpsOnlyEnabled,
              onCheckedChange = viewModel::setHttpsOnlyModeEnabled,
              switchTestTag = "setting_https_only_switch",
            )
            HorizontalDivider(color = BrowserColors.BorderSubtle)
            SettingsToggleRow(
              icon = Icons.Outlined.GppGood,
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
            )
            HorizontalDivider(color = BrowserColors.BorderSubtle)
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .padding(horizontal = BrowserDimensions.Space12, vertical = BrowserDimensions.Space12)
                  .testTag("setting_mixed_content_row"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = BrowserColors.SecureGreen,
                modifier = Modifier.size(22.dp),
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.setting_mixed_content_title),
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                )
                Text(
                  text = stringResource(R.string.setting_mixed_content_desc),
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextSecondary,
                )
              }
              Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
              Text(
                text = stringResource(R.string.always_blocked_badge),
                style = BrowserTypography.ShortcutLabel,
                color = BrowserColors.SecureGreen,
              )
            }
          }
        }
      }

      item {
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
        SectionHeader(title = stringResource(R.string.network_privacy_settings))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            SettingsToggleRow(
              icon = Icons.Outlined.Lan,
              title = stringResource(R.string.setting_websocket_title),
              subtitle = stringResource(R.string.setting_websocket_desc),
              checked = settings.webSocketProtectionEnabled,
              onCheckedChange = viewModel::setWebSocketProtectionEnabled,
              switchTestTag = "setting_websocket_switch",
            )
            HorizontalDivider(color = BrowserColors.BorderSubtle)
            SettingsToggleRow(
              icon = Icons.Outlined.Public,
              title = stringResource(R.string.setting_dns_tracker_title),
              subtitle = stringResource(R.string.setting_dns_tracker_desc),
              checked = settings.dnsTrackerProtectionEnabled,
              onCheckedChange = viewModel::setDnsTrackerProtectionEnabled,
              switchTestTag = "setting_dns_tracker_switch",
            )
            HorizontalDivider(color = BrowserColors.BorderSubtle)
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .padding(horizontal = BrowserDimensions.Space12, vertical = BrowserDimensions.Space12)
                  .testTag("setting_private_dns_status_row"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Icon(
                imageVector = Icons.Outlined.Dns,
                contentDescription = null,
                tint =
                  if (
                    dnsStatus.isConnected &&
                      (dnsStatus.privateDnsMode == PrivateDnsMode.STRICT_HOSTNAME ||
                        dnsStatus.privateDnsMode == PrivateDnsMode.OPPORTUNISTIC)
                  ) {
                    BrowserColors.SecureGreen
                  } else {
                    BrowserColors.TextSecondary
                  },
                modifier = Modifier.size(22.dp),
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.setting_private_dns_title),
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                )
                Text(
                  text = privateDnsSubtitle,
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextSecondary,
                )
              }
            }
            HorizontalDivider(color = BrowserColors.BorderSubtle)
            Column(
              modifier =
                Modifier.fillMaxWidth()
                  .padding(
                    start = BrowserDimensions.Space12,
                    end = BrowserDimensions.Space12,
                    top = BrowserDimensions.Space12,
                    bottom = BrowserDimensions.Space8,
                  ),
            ) {
              Text(
                text = stringResource(R.string.setting_webrtc_title),
                style = BrowserTypography.Body,
                color = BrowserColors.TextPrimary,
              )
              Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
              WebRtcPolicyRow(
                title = stringResource(R.string.setting_webrtc_restrict_local_ip),
                subtitle = stringResource(R.string.setting_webrtc_restrict_local_ip_desc),
                selected = settings.webRtcPolicy == WebRtcPolicy.RESTRICT_LOCAL_IP,
                onClick = { viewModel.setWebRtcPolicy(WebRtcPolicy.RESTRICT_LOCAL_IP) },
                testTag = "setting_webrtc_restrict_local_ip",
              )
              WebRtcPolicyRow(
                title = stringResource(R.string.setting_webrtc_disabled),
                subtitle = stringResource(R.string.setting_webrtc_disabled_desc),
                selected = settings.webRtcPolicy == WebRtcPolicy.DISABLED,
                onClick = { viewModel.setWebRtcPolicy(WebRtcPolicy.DISABLED) },
                testTag = "setting_webrtc_disabled",
              )
              WebRtcPolicyRow(
                title = stringResource(R.string.setting_webrtc_allow),
                subtitle = stringResource(R.string.setting_webrtc_allow_desc),
                selected = settings.webRtcPolicy == WebRtcPolicy.ALLOW,
                onClick = { viewModel.setWebRtcPolicy(WebRtcPolicy.ALLOW) },
                testTag = "setting_webrtc_allow",
              )
            }
          }
        }
      }

      item {
        SectionHeader(title = stringResource(R.string.antifp_section_title))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            Column(
              modifier =
                Modifier.fillMaxWidth().padding(
                  horizontal = BrowserDimensions.Space12,
                  vertical = BrowserDimensions.Space8,
                )
            ) {
              WebRtcPolicyRow(
                title = stringResource(R.string.antifp_level_standard),
                subtitle = stringResource(R.string.antifp_level_standard_desc),
                selected = settings.fingerprintProtectionLevel == FingerprintProtectionLevel.STANDARD,
                onClick = { viewModel.setFingerprintProtectionLevel(FingerprintProtectionLevel.STANDARD) },
                testTag = "antifp_level_standard",
              )
              WebRtcPolicyRow(
                title = stringResource(R.string.antifp_level_strict),
                subtitle = stringResource(R.string.antifp_level_strict_desc),
                selected = settings.fingerprintProtectionLevel == FingerprintProtectionLevel.STRICT,
                onClick = { viewModel.setFingerprintProtectionLevel(FingerprintProtectionLevel.STRICT) },
                testTag = "antifp_level_strict",
              )
              WebRtcPolicyRow(
                title = stringResource(R.string.antifp_level_custom),
                subtitle = stringResource(R.string.antifp_level_custom_desc),
                selected = settings.fingerprintProtectionLevel == FingerprintProtectionLevel.CUSTOM,
                onClick = { viewModel.setFingerprintProtectionLevel(FingerprintProtectionLevel.CUSTOM) },
                testTag = "antifp_level_custom",
              )
            }
            if (settings.fingerprintProtectionLevel == FingerprintProtectionLevel.CUSTOM) {
              HorizontalDivider(
                color = BrowserColors.BorderSubtle,
                modifier = Modifier.padding(horizontal = BrowserDimensions.Space12),
              )
              SettingsToggleRow(
                icon = Icons.Outlined.Brush,
                title = stringResource(R.string.antifp_surface_canvas),
                subtitle = stringResource(R.string.antifp_surface_canvas_desc),
                checked = settings.fingerprintCanvasEnabled,
                onCheckedChange = viewModel::setFingerprintCanvasEnabled,
                switchTestTag = "antifp_switch_canvas",
              )
              SettingsToggleRow(
                icon = Icons.Outlined.ViewInAr,
                title = stringResource(R.string.antifp_surface_webgl),
                subtitle = stringResource(R.string.antifp_surface_webgl_desc),
                checked = settings.fingerprintWebGlEnabled,
                onCheckedChange = viewModel::setFingerprintWebGlEnabled,
                switchTestTag = "antifp_switch_webgl",
              )
              SettingsToggleRow(
                icon = Icons.Outlined.GraphicEq,
                title = stringResource(R.string.antifp_surface_audio),
                subtitle = stringResource(R.string.antifp_surface_audio_desc),
                checked = settings.fingerprintAudioEnabled,
                onCheckedChange = viewModel::setFingerprintAudioEnabled,
                switchTestTag = "antifp_switch_audio",
              )
              SettingsToggleRow(
                icon = Icons.Outlined.FontDownload,
                title = stringResource(R.string.antifp_surface_fonts),
                subtitle = stringResource(R.string.antifp_surface_fonts_desc),
                checked = settings.fingerprintFontEnabled,
                onCheckedChange = viewModel::setFingerprintFontEnabled,
                switchTestTag = "antifp_switch_fonts",
              )
              SettingsToggleRow(
                icon = Icons.Outlined.Devices,
                title = stringResource(R.string.antifp_surface_navigator),
                subtitle = stringResource(R.string.antifp_surface_navigator_desc),
                checked = settings.fingerprintNavigatorDeviceEnabled,
                onCheckedChange = viewModel::setFingerprintNavigatorDeviceEnabled,
                switchTestTag = "antifp_switch_navigator",
              )
            }
          }
        }
      }

      item {
        SectionHeader(title = stringResource(R.string.browsing_controls))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        ) {
          Column(modifier = Modifier.fillMaxWidth()) {
            SettingsToggleRow(
              icon = Icons.Outlined.DarkMode,
              title = stringResource(R.string.setting_dark_pages),
              subtitle = stringResource(R.string.setting_dark_pages_desc),
              checked = settings.darkWebContent,
              onCheckedChange = viewModel::setDarkWebContent,
            )
            SettingsToggleRow(
              icon = Icons.Outlined.Javascript,
              title = stringResource(R.string.setting_javascript),
              subtitle = stringResource(R.string.setting_javascript_desc),
              checked = settings.javaScriptEnabled,
              onCheckedChange = viewModel::setJavaScriptEnabled,
            )
            SettingsToggleRow(
              icon = Icons.Outlined.Shield,
              title = stringResource(R.string.setting_block_popups),
              subtitle = stringResource(R.string.setting_block_popups_desc),
              checked = settings.blockPopups,
              onCheckedChange = viewModel::setBlockPopups,
            )
            SettingsToggleRow(
              icon = Icons.Outlined.DesktopWindows,
              title = stringResource(R.string.setting_desktop_default),
              subtitle = stringResource(R.string.setting_desktop_default_desc),
              checked = settings.desktopModeDefault,
              onCheckedChange = viewModel::setDesktopModeDefault,
            )
          }
        }
      }

      item {
        SectionHeader(title = stringResource(R.string.privacy_data))
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        val autoSummary =
          if (settings.autoClearEnabled) {
            stringResource(R.string.data_clearing_settings_on, autoClearWhenLabel(settings.autoClearWhen))
          } else {
            stringResource(R.string.data_clearing_settings_off)
          }
        Surface(
          onClick = onNavigateToDataClearingSettings,
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
          modifier = Modifier.fillMaxWidth().testTag("settings_data_clearing_row"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.CleaningServices,
              contentDescription = null,
              tint = BrowserColors.AccentPrimary,
              modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.data_clearing_row_title),
                style = BrowserTypography.SectionTitle,
                color = BrowserColors.TextPrimary,
              )
              Text(
                text = autoSummary,
                style = BrowserTypography.Secondary,
                color = BrowserColors.TextSecondary,
              )
            }
            Icon(
              imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
              contentDescription = stringResource(R.string.data_clearing_row_title),
              tint = BrowserColors.TextSecondary,
            )
          }
        }
        Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
        Surface(
          onClick = { showBurnDialog = true },
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.FlameContainer,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.FlameAccent),
          modifier = Modifier.fillMaxWidth().testTag("settings_burn_button"),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.LocalFireDepartment,
              contentDescription = null,
              tint = BrowserColors.FlameAccent,
              modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.burn_browsing_data),
                style = BrowserTypography.SectionTitle,
                color = BrowserColors.TextPrimary,
              )
              Text(
                text = stringResource(R.string.burn_dialog_message),
                style = BrowserTypography.Secondary,
                color = BrowserColors.TextSecondary,
              )
            }
          }
        }
      }
    }
  }

  if (showBurnDialog) {
    BurnConfirmDialog(
      onDismiss = { showBurnDialog = false },
      onConfirmBurn = {
        showBurnDialog = false
        viewModel.clearWithConfiguredFireOptions(context)
        onNavigateBack()
      },
      selectedCategories = settings.fireClearCategories,
      hasActiveDownloads = uiState.hasActiveDownloads,
      onOpenDataClearingSettings = onNavigateToDataClearingSettings,
    )
  }
}

@Composable
private fun SectionHeader(title: String) {
  Text(
    text = title,
    style = BrowserTypography.SectionTitle,
    color = BrowserColors.AccentPrimary,
  )
}

@Composable
private fun SettingsToggleRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  enabled: Boolean = true,
  switchTestTag: String? = null,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clickable(enabled = enabled) { onCheckedChange(!checked) }
        .padding(horizontal = BrowserDimensions.Space12, vertical = BrowserDimensions.Space12),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = if (enabled) BrowserColors.TextSecondary else BrowserColors.IconDisabled,
      modifier = Modifier.size(22.dp),
    )
    Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = BrowserTypography.Body,
        color = if (enabled) BrowserColors.TextPrimary else BrowserColors.TextMuted,
      )
      Text(
        text = subtitle,
        style = BrowserTypography.Secondary,
        color = if (enabled) BrowserColors.TextSecondary else BrowserColors.TextMuted,
      )
    }
    Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      enabled = enabled,
      modifier = if (switchTestTag != null) Modifier.testTag(switchTestTag) else Modifier,
      colors =
        SwitchDefaults.colors(
          checkedThumbColor = BrowserColors.BackgroundPrimary,
          checkedTrackColor = BrowserColors.AccentPrimary,
          uncheckedThumbColor = BrowserColors.TextSecondary,
          uncheckedTrackColor = BrowserColors.SurfaceElevated,
          uncheckedBorderColor = BrowserColors.BorderSubtle,
        ),
    )
  }
}

@Composable
private fun WebRtcPolicyRow(
  title: String,
  subtitle: String,
  selected: Boolean,
  onClick: () -> Unit,
  testTag: String,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clickable(onClick = onClick)
        .padding(vertical = BrowserDimensions.Space8)
        .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = BrowserTypography.Body,
        color = BrowserColors.TextPrimary,
      )
      Text(
        text = subtitle,
        style = BrowserTypography.Secondary,
        color = BrowserColors.TextSecondary,
      )
    }
    Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
    RadioButton(
      selected = selected,
      onClick = onClick,
      colors =
        RadioButtonDefaults.colors(
          selectedColor = BrowserColors.AccentPrimary,
          unselectedColor = BrowserColors.TextSecondary,
        ),
    )
  }
}
