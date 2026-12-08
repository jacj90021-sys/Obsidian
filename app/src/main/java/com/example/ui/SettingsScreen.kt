package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Scaffold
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
import com.example.R
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.SettingsGroupDivider
import com.example.ui.components.SettingsNavigationRow
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions

@Composable
fun SettingsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
  onNavigateToCategory: ((SettingsCategory) -> Unit)? = null,
  onNavigateToAdBlockSettings: () -> Unit = {},
  onNavigateToFilterLists: () -> Unit = {},
  onNavigateToDataClearingSettings: () -> Unit = {},
  onNavigateToAutomaticDataClearing: () -> Unit = {},
  onNavigateToDownloads: () -> Unit = {},
) {
  var standaloneCategory by remember { mutableStateOf<SettingsCategory?>(null) }

  if (onNavigateToCategory == null && standaloneCategory != null) {
    val activeCategory = standaloneCategory!!
    BackHandler { standaloneCategory = null }
    SettingsCategoryScreen(
      category = activeCategory,
      viewModel = viewModel,
      onNavigateBack = { standaloneCategory = null },
      onBurnCompleted = onNavigateBack,
      onNavigateToAdBlockSettings = onNavigateToAdBlockSettings,
      onNavigateToFilterLists = onNavigateToFilterLists,
      onNavigateToDataClearingSettings = onNavigateToDataClearingSettings,
      onNavigateToAutomaticDataClearing = onNavigateToAutomaticDataClearing,
      onNavigateToDownloads = onNavigateToDownloads,
    )
    return
  }

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.settings),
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
            .testTag("settings_list"),
        contentPadding = PaddingValues(vertical = BrowserDimensions.Space8),
      ) {
        items(
          items = SettingsCategory.entries,
          key = { category -> category.id },
        ) { category ->
          SettingsNavigationRow(
            icon = category.icon,
            title = stringResource(category.titleRes),
            subtitle = stringResource(category.subtitleRes),
            onClick = {
              if (onNavigateToCategory != null) {
                onNavigateToCategory(category)
              } else {
                standaloneCategory = category
              }
            },
            modifier = Modifier.testTag(category.testTag),
          )
          if (
            category == SettingsCategory.ACCESSIBILITY_READING ||
              category == SettingsCategory.DATA_CLEARING ||
              category == SettingsCategory.SYNC_BACKUP
          ) {
            SettingsGroupDivider()
          }
        }
      }
    }
  }
}
