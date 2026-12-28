package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoDelete
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.FolderDelete
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import com.example.ui.components.ObsidianIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.DataClearCategory
import com.example.data.DataClearOverallStatus
import com.example.data.DataClearScreenOffOption
import com.example.data.DataClearTrigger
import com.example.data.DataClearWhenOption
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.BurnConfirmDialog
import com.example.ui.components.SettingsCard
import com.example.ui.components.SettingsCardDivider
import com.example.ui.components.SettingsIconBadge
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataClearingSettingsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
  onNavigateToAutomaticDataClearing: () -> Unit = {},
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val settings = uiState.settings
  val dataClearing = uiState.dataClearing
  val context = LocalContext.current

  var showBurnDialog by remember { mutableStateOf(false) }
  var showSpecificSheet by remember { mutableStateOf(false) }
  var customizeFireMode by remember { mutableStateOf(false) }
  var pendingDownloadedFilesCategories by remember { mutableStateOf<Set<DataClearCategory>?>(null) }

  LaunchedEffect(uiState.statusMessage) {
    if (uiState.statusMessage != null) {
      viewModel.consumeStatusMessage()
    }
  }

  val autoSubtitle =
    if (settings.autoClearEnabled) {
      autoClearSummaryLabel(settings.autoClearWhen, settings.autoClearScreenOff)
    } else {
      stringResource(R.string.data_clearing_auto_off)
    }

  val layoutDirection = LocalLayoutDirection.current
  val navBarPadding = WindowInsets.navigationBars.asPaddingValues()

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.data_clearing_title),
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
            .testTag("data_clearing_settings_list"),
        contentPadding =
          PaddingValues(
            start = navBarPadding.calculateStartPadding(layoutDirection),
            end = navBarPadding.calculateEndPadding(layoutDirection),
            top = BrowserDimensions.Space4,
            bottom = BrowserDimensions.Space24 + navBarPadding.calculateBottomPadding(),
          ),
      ) {
        item(key = "intro") {
          Text(
            text = stringResource(R.string.data_clearing_description),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
            modifier =
              Modifier.fillMaxWidth()
                .padding(
                  horizontal = BrowserDimensions.Space16,
                  vertical = BrowserDimensions.Space8,
                ),
          )
        }

        if (dataClearing.isClearing) {
          item(key = "progress") {
            Surface(
              shape = RoundedCornerShape(BrowserDimensions.CardRadius),
              color = BrowserColors.SurfacePrimary,
              modifier =
                Modifier.fillMaxWidth()
                  .padding(vertical = BrowserDimensions.Space8)
                  .testTag("data_clearing_progress_banner"),
            ) {
              Column(
                modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
                verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
              ) {
                Text(
                  text = stringResource(R.string.data_clearing_in_progress),
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                )
                LinearProgressIndicator(
                  modifier = Modifier.fillMaxWidth(),
                  color = BrowserColors.AccentPrimary,
                  trackColor = BrowserColors.SurfaceElevated,
                )
              }
            }
          }
        }

        item(key = "section_actions") {
          SettingsSectionHeader(title = stringResource(R.string.data_clearing_title))
        }

        item(key = "actions_card") {
          SettingsCard {
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clickable(enabled = !dataClearing.isClearing) {
                    onNavigateToAutomaticDataClearing()
                  }
                  .padding(
                    horizontal = BrowserDimensions.Space16,
                    vertical = 10.dp,
                  )
                  .testTag("automatic_data_clearing_row"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              SettingsIconBadge(
                icon = Icons.Rounded.AutoDelete,
                iconTint = BrowserColors.IconSecondary,
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.auto_clear_section),
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                )
                Text(
                  text = autoSubtitle,
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextSecondary,
                  modifier = Modifier.testTag("automatic_data_clearing_status"),
                )
              }
              Icon(
                imageVector = ObsidianIcons.ChevronRight,
                contentDescription = stringResource(R.string.auto_clear_section),
                tint = BrowserColors.TextMuted,
                modifier = Modifier.size(20.dp),
              )
            }
            SettingsCardDivider()
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clickable(enabled = !dataClearing.isClearing) { showBurnDialog = true }
                  .padding(
                    horizontal = BrowserDimensions.Space16,
                    vertical = 12.dp,
                  )
                  .testTag("data_clearing_burn_fire_button"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              SettingsIconBadge(
                icon = ObsidianIcons.Flame,
                iconTint = BrowserColors.FlameAccent,
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.data_clearing_burn_fire),
                  style = BrowserTypography.Body,
                  color = BrowserColors.FlameAccent,
                )
                Text(
                  text = stringResource(R.string.data_clearing_burn_fire_desc),
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextSecondary,
                )
              }
            }
            SettingsCardDivider()
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clickable(enabled = !dataClearing.isClearing) { showSpecificSheet = true }
                  .padding(
                    horizontal = BrowserDimensions.Space16,
                    vertical = 12.dp,
                  )
                  .testTag("data_clearing_specific_row"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              SettingsIconBadge(
                icon = Icons.Rounded.Tune,
                iconTint = BrowserColors.IconSecondary,
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = stringResource(R.string.data_clearing_specific_title),
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                )
                Text(
                  text = stringResource(R.string.data_clearing_specific_desc),
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextSecondary,
                )
              }
              Icon(
                imageVector = ObsidianIcons.ChevronRight,
                contentDescription = stringResource(R.string.data_clearing_specific_title),
                tint = BrowserColors.TextMuted,
                modifier = Modifier.size(20.dp),
              )
            }
          }
        }

        dataClearing.lastResult?.let { result ->
          item(key = "last_result") {
            val bannerColor =
              when (result.status) {
                DataClearOverallStatus.SUCCESS -> BrowserColors.SecureGreen
                DataClearOverallStatus.PARTIAL_FAILURE -> BrowserColors.FlameAccent
                DataClearOverallStatus.FAILED -> BrowserColors.DangerRed
              }
            Surface(
              shape = RoundedCornerShape(BrowserDimensions.CardRadius),
              color = bannerColor.copy(alpha = 0.08f),
              modifier =
                Modifier.fillMaxWidth()
                  .padding(vertical = BrowserDimensions.Space12)
                  .testTag("data_clearing_last_result_banner"),
            ) {
              Text(
                text = result.formatUserMessage(),
                style = BrowserTypography.Secondary,
                color = bannerColor,
                modifier = Modifier.padding(BrowserDimensions.Space12),
              )
            }
          }
        }

        item(key = "preserved_note") {
          Text(
            text = stringResource(R.string.data_clearing_preserved_note),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextMuted,
            modifier =
              Modifier.fillMaxWidth()
                .padding(
                  horizontal = BrowserDimensions.Space16,
                  vertical = BrowserDimensions.Space12,
                ),
          )
        }
      }
    }
  }

  if (showSpecificSheet) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { showSpecificSheet = false },
      sheetState = sheetState,
      containerColor = BrowserColors.SurfacePrimary,
      modifier = Modifier.testTag("specific_data_clearing_sheet"),
    ) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .padding(horizontal = BrowserDimensions.ScreenHorizontalPadding)
            .padding(bottom = BrowserDimensions.Space24),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.data_clearing_specific_sheet_title),
            style = BrowserTypography.ScreenTitle,
            color = BrowserColors.TextPrimary,
            modifier = Modifier.weight(1f),
          )
          Text(
            text = stringResource(R.string.data_clearing_customize_fire_toggle),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
          )
          Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
          Switch(
            checked = customizeFireMode,
            onCheckedChange = { customizeFireMode = it },
            modifier = Modifier.testTag("specific_customize_fire_switch"),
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

        HorizontalDivider(color = BrowserColors.BorderSubtle.copy(alpha = 0.6f))

        LazyColumn(
          modifier = Modifier.fillMaxWidth().weight(1f, fill = false).testTag("specific_data_list"),
          verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space4),
        ) {
          items(
            items = DataClearCategory.entries,
            key = { it.name },
          ) { category ->
            val key = category.name.lowercase()
            val checked = category in settings.fireClearCategories
            Row(
              modifier =
                Modifier.fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clickable(enabled = !dataClearing.isClearing) {
                    if (customizeFireMode) {
                      viewModel.setFireClearCategoryEnabled(category, !checked)
                    } else if (category == DataClearCategory.DOWNLOADED_FILES) {
                      pendingDownloadedFilesCategories = setOf(category)
                    } else {
                      viewModel.clearSingleCategory(context, category)
                      showSpecificSheet = false
                    }
                  }
                  .padding(vertical = BrowserDimensions.Space8)
                  .testTag("specific_data_row_$key"),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              if (customizeFireMode) {
                Checkbox(
                  checked = checked,
                  onCheckedChange = { isChecked ->
                    viewModel.setFireClearCategoryEnabled(category, isChecked)
                  },
                  enabled = !dataClearing.isClearing,
                  modifier = Modifier.testTag("data_clear_checkbox_$key"),
                  colors =
                    CheckboxDefaults.colors(
                      checkedColor =
                        if (category == DataClearCategory.DOWNLOADED_FILES) BrowserColors.DangerRed
                        else BrowserColors.AccentPrimary,
                      uncheckedColor = BrowserColors.TextSecondary,
                      checkmarkColor = BrowserColors.BackgroundPrimary,
                    ),
                )
              } else {
                Icon(
                  imageVector = categoryIcon(category),
                  contentDescription = null,
                  tint =
                    if (category == DataClearCategory.DOWNLOADED_FILES) BrowserColors.DangerRed
                    else BrowserColors.IconSecondary,
                  modifier = Modifier.size(BrowserDimensions.StandardIconSize),
                )
              }
              Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = categoryTitle(category),
                  style = BrowserTypography.Body,
                  color = BrowserColors.TextPrimary,
                )
                Text(
                  text = categoryDescription(category),
                  style = BrowserTypography.Secondary,
                  color =
                    if (category == DataClearCategory.DOWNLOADED_FILES) BrowserColors.FlameAccent
                    else BrowserColors.TextSecondary,
                )
              }
              Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
              TextButton(
                onClick = {
                  if (category == DataClearCategory.DOWNLOADED_FILES) {
                    pendingDownloadedFilesCategories = setOf(category)
                  } else {
                    viewModel.clearSingleCategory(context, category)
                    showSpecificSheet = false
                  }
                },
                enabled = !dataClearing.isClearing,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("data_clear_now_$key"),
              ) {
                Text(
                  text = stringResource(R.string.data_clearing_clear_now),
                  style = BrowserTypography.ButtonLabel,
                  color =
                    if (category == DataClearCategory.DOWNLOADED_FILES) BrowserColors.DangerRed
                    else BrowserColors.AccentPrimary,
                )
              }
            }
          }
        }

        if (customizeFireMode) {
          Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
          Button(
            onClick = {
              val selected = settings.fireClearCategories
              if (DataClearCategory.DOWNLOADED_FILES in selected) {
                pendingDownloadedFilesCategories = selected
              } else {
                viewModel.clearSelectedCategories(
                  context = context,
                  categories = selected,
                  trigger = DataClearTrigger.MANUAL_SELECTED,
                )
                showSpecificSheet = false
              }
            },
            enabled = !dataClearing.isClearing && settings.fireClearCategories.isNotEmpty(),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = BrowserColors.AccentPrimary,
                contentColor = BrowserColors.BackgroundPrimary,
              ),
            modifier = Modifier.fillMaxWidth().testTag("data_clearing_clear_selected_button"),
          ) {
            Text(
              text = stringResource(R.string.data_clearing_clear_selected, settings.fireClearCategories.size),
              style = BrowserTypography.ButtonLabel,
            )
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
      },
      selectedCategories = settings.fireClearCategories,
      hasActiveDownloads = uiState.hasActiveDownloads,
    )
  }

  pendingDownloadedFilesCategories?.let { categoriesToClear ->
    AlertDialog(
      onDismissRequest = { pendingDownloadedFilesCategories = null },
      containerColor = BrowserColors.SurfacePrimary,
      shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
      icon = {
        Icon(
          imageVector = Icons.Rounded.FolderDelete,
          contentDescription = null,
          tint = BrowserColors.DangerRed,
          modifier = Modifier.size(30.dp),
        )
      },
      title = {
        Text(
          text = stringResource(R.string.data_clear_files_confirm_title),
          style = BrowserTypography.ScreenTitle,
          color = BrowserColors.TextPrimary,
        )
      },
      text = {
        Text(
          text = stringResource(R.string.data_clear_files_confirm_message),
          style = BrowserTypography.Body,
          color = BrowserColors.TextSecondary,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            pendingDownloadedFilesCategories = null
            showSpecificSheet = false
            viewModel.clearSelectedCategories(
              context = context,
              categories = categoriesToClear,
              trigger =
                if (categoriesToClear.size == 1) DataClearTrigger.MANUAL_SINGLE_CATEGORY
                else DataClearTrigger.MANUAL_SELECTED,
            )
          },
          colors =
            ButtonDefaults.buttonColors(
              containerColor = BrowserColors.DangerRed,
              contentColor = BrowserColors.BackgroundPrimary,
            ),
          modifier = Modifier.testTag("confirm_delete_downloaded_files_button"),
        ) {
          Text(
            text = stringResource(R.string.data_clear_files_confirm_action),
            style = BrowserTypography.ButtonLabel,
          )
        }
      },
      dismissButton = {
        TextButton(onClick = { pendingDownloadedFilesCategories = null }) {
          Text(
            text = stringResource(R.string.cancel),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.TextSecondary,
          )
        }
      },
      modifier = Modifier.testTag("confirm_delete_downloaded_files_dialog"),
    )
  }
}

@Composable
private fun categoryTitle(category: DataClearCategory): String =
  when (category) {
    DataClearCategory.OPEN_TABS -> stringResource(R.string.data_clear_cat_open_tabs)
    DataClearCategory.COOKIES_AND_SITE_AUTH -> stringResource(R.string.data_clear_cat_cookies)
    DataClearCategory.SITE_STORAGE -> stringResource(R.string.data_clear_cat_site_storage)
    DataClearCategory.CACHE -> stringResource(R.string.data_clear_cat_cache)
    DataClearCategory.BROWSING_HISTORY -> stringResource(R.string.data_clear_cat_history)
    DataClearCategory.PRIVATE_SESSION -> stringResource(R.string.data_clear_cat_private)
    DataClearCategory.DOWNLOAD_RECORDS -> stringResource(R.string.data_clear_cat_download_records)
    DataClearCategory.DOWNLOADED_FILES -> stringResource(R.string.data_clear_cat_downloaded_files)
  }

@Composable
private fun categoryDescription(category: DataClearCategory): String =
  when (category) {
    DataClearCategory.OPEN_TABS -> stringResource(R.string.data_clear_cat_open_tabs_desc)
    DataClearCategory.COOKIES_AND_SITE_AUTH -> stringResource(R.string.data_clear_cat_cookies_desc)
    DataClearCategory.SITE_STORAGE -> stringResource(R.string.data_clear_cat_site_storage_desc)
    DataClearCategory.CACHE -> stringResource(R.string.data_clear_cat_cache_desc)
    DataClearCategory.BROWSING_HISTORY -> stringResource(R.string.data_clear_cat_history_desc)
    DataClearCategory.PRIVATE_SESSION -> stringResource(R.string.data_clear_cat_private_desc)
    DataClearCategory.DOWNLOAD_RECORDS ->
      stringResource(R.string.data_clear_cat_download_records_desc)
    DataClearCategory.DOWNLOADED_FILES ->
      stringResource(R.string.data_clear_cat_downloaded_files_desc)
  }

private fun categoryIcon(category: DataClearCategory): ImageVector =
  when (category) {
    DataClearCategory.OPEN_TABS -> Icons.Rounded.Tab
    DataClearCategory.COOKIES_AND_SITE_AUTH -> Icons.Rounded.Cookie
    DataClearCategory.SITE_STORAGE -> Icons.Rounded.Storage
    DataClearCategory.CACHE -> Icons.Rounded.Cached
    DataClearCategory.BROWSING_HISTORY -> ObsidianIcons.History
    DataClearCategory.PRIVATE_SESSION -> Icons.Rounded.VisibilityOff
    DataClearCategory.DOWNLOAD_RECORDS -> ObsidianIcons.Delete
    DataClearCategory.DOWNLOADED_FILES -> Icons.Rounded.FolderDelete
  }

@Composable
fun autoClearWhenLabel(option: DataClearWhenOption): String =
  when (option) {
    DataClearWhenOption.APP_EXIT_ONLY -> stringResource(R.string.auto_clear_when_exit_only)
    DataClearWhenOption.APP_EXIT_OR_5_MINS -> stringResource(R.string.auto_clear_when_5_mins)
    DataClearWhenOption.APP_EXIT_OR_15_MINS -> stringResource(R.string.auto_clear_when_15_mins)
    DataClearWhenOption.APP_EXIT_OR_30_MINS -> stringResource(R.string.auto_clear_when_30_mins)
    DataClearWhenOption.APP_EXIT_OR_60_MINS -> stringResource(R.string.auto_clear_when_60_mins)
  }

@Composable
fun autoClearScreenOffLabel(option: DataClearScreenOffOption): String =
  when (option) {
    DataClearScreenOffOption.OFF -> stringResource(R.string.auto_clear_screen_off_never)
    DataClearScreenOffOption.SCREEN_OFF -> stringResource(R.string.auto_clear_screen_off_immediate)
    DataClearScreenOffOption.SCREEN_OFF_5_MINS -> stringResource(R.string.auto_clear_screen_off_5_mins)
    DataClearScreenOffOption.SCREEN_OFF_10_MINS -> stringResource(R.string.auto_clear_screen_off_10_mins)
    DataClearScreenOffOption.SCREEN_OFF_30_MINS -> stringResource(R.string.auto_clear_screen_off_30_mins)
    DataClearScreenOffOption.SCREEN_OFF_1_HOUR -> stringResource(R.string.auto_clear_screen_off_1_hour)
    DataClearScreenOffOption.SCREEN_OFF_3_HOURS -> stringResource(R.string.auto_clear_screen_off_3_hours)
    DataClearScreenOffOption.SCREEN_OFF_6_HOURS -> stringResource(R.string.auto_clear_screen_off_6_hours)
    DataClearScreenOffOption.SCREEN_OFF_12_HOURS -> stringResource(R.string.auto_clear_screen_off_12_hours)
    DataClearScreenOffOption.SCREEN_OFF_1_DAY -> stringResource(R.string.auto_clear_screen_off_1_day)
  }

@Composable
fun autoClearSummaryLabel(
  whenOption: DataClearWhenOption,
  screenOffOption: DataClearScreenOffOption,
): String {
  val whenLabel = autoClearWhenLabel(whenOption)
  return if (screenOffOption == DataClearScreenOffOption.OFF) {
    whenLabel
  } else {
    "$whenLabel · ${autoClearScreenOffLabel(screenOffOption)}"
  }
}
