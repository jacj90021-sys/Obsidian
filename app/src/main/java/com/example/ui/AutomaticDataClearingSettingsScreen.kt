package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.DataClearCategory
import com.example.data.DataClearWhenOption
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.SettingsGroupDivider
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.components.SettingsToggleRow
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun AutomaticDataClearingSettingsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val settings = uiState.settings
  var showAutoWhenDialog by remember { mutableStateOf(false) }

  val tabsEnabled =
    DataClearCategory.OPEN_TABS in settings.autoClearCategories ||
      DataClearCategory.PRIVATE_SESSION in settings.autoClearCategories
  val siteDataEnabled =
    DataClearCategory.COOKIES_AND_SITE_AUTH in settings.autoClearCategories ||
      DataClearCategory.SITE_STORAGE in settings.autoClearCategories ||
      DataClearCategory.CACHE in settings.autoClearCategories ||
      DataClearCategory.BROWSING_HISTORY in settings.autoClearCategories

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.auto_clear_section),
        onBackClick = onNavigateBack,
      )
    },
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding),
      contentAlignment = Alignment.TopCenter,
    ) {
      LazyColumn(
        modifier =
          Modifier.widthIn(max = 640.dp)
            .fillMaxSize()
            .navigationBarsPadding()
            .testTag("automatic_data_clearing_list"),
        contentPadding = PaddingValues(bottom = BrowserDimensions.Space24),
      ) {
        item(key = "master") {
          SettingsToggleRow(
            icon = Icons.Outlined.AutoDelete,
            title = stringResource(R.string.auto_clear_master_title),
            subtitle = stringResource(R.string.auto_clear_master_desc),
            checked = settings.autoClearEnabled,
            onCheckedChange = viewModel::setAutoClearEnabled,
            switchTestTag = "auto_clear_master_switch",
          )
        }

        item(key = "options") {
          AnimatedVisibility(visible = settings.autoClearEnabled) {
            Column(modifier = Modifier.fillMaxWidth()) {
              SettingsGroupDivider()
              SettingsSectionHeader(
                title = stringResource(R.string.auto_clear_categories_title),
              )
              SettingsToggleRow(
                icon = Icons.Outlined.Tab,
                title = stringResource(R.string.auto_clear_tabs_title),
                subtitle = stringResource(R.string.auto_clear_tabs_desc),
                checked = tabsEnabled,
                onCheckedChange = viewModel::setAutoClearTabsEnabled,
                switchTestTag = "auto_clear_switch_tabs",
              )
              SettingsToggleRow(
                icon = Icons.Outlined.Cookie,
                title = stringResource(R.string.auto_clear_data_title),
                subtitle = stringResource(R.string.auto_clear_data_desc),
                checked = siteDataEnabled,
                onCheckedChange = viewModel::setAutoClearSiteDataEnabled,
                switchTestTag = "auto_clear_switch_data",
              )
              SettingsGroupDivider()
              Row(
                modifier =
                  Modifier.fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { showAutoWhenDialog = true }
                    .padding(
                      horizontal = BrowserDimensions.ScreenHorizontalPadding,
                      vertical = BrowserDimensions.Space12,
                    )
                    .testTag("auto_clear_when_row"),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Icon(
                  imageVector = Icons.Outlined.Schedule,
                  contentDescription = null,
                  tint = BrowserColors.IconSecondary,
                  modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = stringResource(R.string.auto_clear_when_title),
                    style = BrowserTypography.Body,
                    color = BrowserColors.TextPrimary,
                  )
                  Text(
                    text = autoClearWhenLabel(settings.autoClearWhen),
                    style = BrowserTypography.Secondary,
                    color = BrowserColors.AccentPrimary,
                    modifier = Modifier.testTag("auto_clear_when_value"),
                  )
                }
                Icon(
                  imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                  contentDescription = stringResource(R.string.auto_clear_when_title),
                  tint = BrowserColors.TextMuted,
                  modifier = Modifier.size(20.dp),
                )
              }
              SettingsGroupDivider()
              Text(
                text = stringResource(R.string.auto_clear_files_excluded_note),
                style = BrowserTypography.Secondary,
                color = BrowserColors.TextMuted,
                modifier =
                  Modifier.fillMaxWidth()
                    .padding(
                      horizontal = BrowserDimensions.ScreenHorizontalPadding,
                      vertical = BrowserDimensions.Space12,
                    ),
              )
            }
          }
        }
      }
    }
  }

  if (showAutoWhenDialog) {
    AlertDialog(
      onDismissRequest = { showAutoWhenDialog = false },
      containerColor = BrowserColors.SurfacePrimary,
      shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
      title = {
        Text(
          text = stringResource(R.string.auto_clear_when_dialog_title),
          style = BrowserTypography.ScreenTitle,
          color = BrowserColors.TextPrimary,
        )
      },
      text = {
        Column {
          DataClearWhenOption.entries.forEach { option ->
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clickable {
                    viewModel.setAutoClearWhen(option)
                    showAutoWhenDialog = false
                  }
                  .padding(vertical = BrowserDimensions.Space4)
                  .testTag("auto_clear_when_option_${option.name.lowercase()}"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              RadioButton(
                selected = settings.autoClearWhen == option,
                onClick = {
                  viewModel.setAutoClearWhen(option)
                  showAutoWhenDialog = false
                },
                colors =
                  RadioButtonDefaults.colors(
                    selectedColor = BrowserColors.AccentPrimary,
                    unselectedColor = BrowserColors.TextSecondary,
                  ),
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
              Text(
                text = autoClearWhenLabel(option),
                style = BrowserTypography.Body,
                color = BrowserColors.TextPrimary,
              )
            }
          }
        }
      },
      confirmButton = {
        TextButton(onClick = { showAutoWhenDialog = false }) {
          Text(
            text = stringResource(R.string.cancel),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.TextSecondary,
          )
        }
      },
      modifier = Modifier.testTag("auto_clear_when_dialog"),
    )
  }
}
