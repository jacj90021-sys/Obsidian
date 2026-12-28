package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.SettingsGroupDivider
import com.example.ui.components.SettingsNavigationRow
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions

private val GROUP_BREAK_INDICES = setOf(3, 7)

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

  val layoutDirection = LocalLayoutDirection.current
  val navBarPadding = WindowInsets.navigationBars.asPaddingValues()

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.settings),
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
            .testTag("settings_list"),
        contentPadding =
          PaddingValues(
            start = navBarPadding.calculateStartPadding(layoutDirection),
            end = navBarPadding.calculateEndPadding(layoutDirection),
            top = BrowserDimensions.Space4,
            bottom = BrowserDimensions.Space24 + navBarPadding.calculateBottomPadding(),
          ),
      ) {
        itemsIndexed(
          items = SettingsCategory.entries,
          key = { _, category -> category.id },
        ) { index, category ->
          SettingsNavigationRow(
            icon = category.icon,
            iconTint = BrowserColors.IconSecondary,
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
          if (index in GROUP_BREAK_INDICES) {
            SettingsGroupDivider()
          }
        }
        item(key = "settings_bottom_spacer") {
          Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
        }
      }
    }
  }
}
