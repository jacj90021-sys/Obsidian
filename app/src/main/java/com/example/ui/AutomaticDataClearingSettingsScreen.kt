package com.example.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Cookie
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
    LazyColumn(
      modifier =
        Modifier.fillMaxSize()
          .padding(innerPadding)
          .testTag("automatic_data_clearing_list"),
      contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
      verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
    ) {
      item(key = "master") {
        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        ) {
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { viewModel.setAutoClearEnabled(!settings.autoClearEnabled) }
                .padding(horizontal = BrowserDimensions.Space16, vertical = BrowserDimensions.Space12),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.AutoDelete,
              contentDescription = null,
              tint =
                if (settings.autoClearEnabled) BrowserColors.AccentPrimary
                else BrowserColors.TextSecondary,
              modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
            Text(
              text = stringResource(R.string.auto_clear_master_title),
              style = BrowserTypography.Body,
              color = BrowserColors.TextPrimary,
              modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
            Switch(
              checked = settings.autoClearEnabled,
              onCheckedChange = viewModel::setAutoClearEnabled,
              modifier = Modifier.testTag("auto_clear_master_switch"),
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
      }

      item(key = "options") {
        AnimatedVisibility(visible = settings.autoClearEnabled) {
          Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12)) {
            Surface(
              shape = RoundedCornerShape(BrowserDimensions.CardRadius),
              color = BrowserColors.SurfacePrimary,
              border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
            ) {
              Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .minimumInteractiveComponentSize()
                      .clickable { viewModel.setAutoClearTabsEnabled(!tabsEnabled) }
                      .padding(horizontal = BrowserDimensions.Space16, vertical = BrowserDimensions.Space12),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = Icons.Outlined.Tab,
                    contentDescription = null,
                    tint = BrowserColors.TextSecondary,
                    modifier = Modifier.size(22.dp),
                  )
                  Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = stringResource(R.string.auto_clear_tabs_title),
                      style = BrowserTypography.Body,
                      color = BrowserColors.TextPrimary,
                    )
                    Text(
                      text = stringResource(R.string.auto_clear_tabs_desc),
                      style = BrowserTypography.Secondary,
                      color = BrowserColors.TextSecondary,
                    )
                  }
                  Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
                  Switch(
                    checked = tabsEnabled,
                    onCheckedChange = viewModel::setAutoClearTabsEnabled,
                    modifier = Modifier.testTag("auto_clear_switch_tabs"),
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

                HorizontalDivider(color = BrowserColors.BorderSubtle)

                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .minimumInteractiveComponentSize()
                      .clickable { viewModel.setAutoClearSiteDataEnabled(!siteDataEnabled) }
                      .padding(horizontal = BrowserDimensions.Space16, vertical = BrowserDimensions.Space12),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = Icons.Outlined.Cookie,
                    contentDescription = null,
                    tint = BrowserColors.TextSecondary,
                    modifier = Modifier.size(22.dp),
                  )
                  Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
                  Column(modifier = Modifier.weight(1f)) {
                    Text(
                      text = stringResource(R.string.auto_clear_data_title),
                      style = BrowserTypography.Body,
                      color = BrowserColors.TextPrimary,
                    )
                    Text(
                      text = stringResource(R.string.auto_clear_data_desc),
                      style = BrowserTypography.Secondary,
                      color = BrowserColors.TextSecondary,
                    )
                  }
                  Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
                  Switch(
                    checked = siteDataEnabled,
                    onCheckedChange = viewModel::setAutoClearSiteDataEnabled,
                    modifier = Modifier.testTag("auto_clear_switch_data"),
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

                HorizontalDivider(color = BrowserColors.BorderSubtle)

                Row(
                  modifier =
                    Modifier.fillMaxWidth()
                      .minimumInteractiveComponentSize()
                      .clickable { showAutoWhenDialog = true }
                      .padding(horizontal = BrowserDimensions.Space16, vertical = BrowserDimensions.Space12)
                      .testTag("auto_clear_when_row"),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Icon(
                    imageVector = Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = BrowserColors.TextSecondary,
                    modifier = Modifier.size(22.dp),
                  )
                  Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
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
                }
              }
            }

            Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
            Text(
              text = stringResource(R.string.auto_clear_files_excluded_note),
              style = BrowserTypography.ShortcutLabel,
              color = BrowserColors.TextMuted,
            )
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
