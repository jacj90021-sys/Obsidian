package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.engine.BrowserTabState
import com.example.engine.UrlUtils
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.PrivateIsolationUnsupportedDialog
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun TabsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.tabs_count_title, uiState.tabs.size),
        onBackClick = onNavigateBack,
        actionIcon = Icons.Outlined.DeleteSweep,
        actionContentDescription = stringResource(R.string.cd_close_all_tabs),
        onActionClick = {
          viewModel.closeAllTabs()
          onNavigateBack()
        },
      )
    },
    floatingActionButton = {
      Column(
        modifier = Modifier.navigationBarsPadding(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
      ) {
        Surface(
          onClick = {
            if (uiState.canOpenPrivateTab) {
              viewModel.openNewPrivateTab()
              onNavigateBack()
            }
          },
          enabled = uiState.canOpenPrivateTab,
          shape = RoundedCornerShape(14.dp),
          color =
            if (uiState.canOpenPrivateTab) BrowserColors.SurfaceElevated
            else BrowserColors.SurfacePrimary,
          border =
            BorderStroke(
              BrowserDimensions.BorderWidth,
              if (uiState.canOpenPrivateTab) BrowserColors.AccentPrimary.copy(alpha = 0.7f)
              else BrowserColors.BorderSubtle,
            ),
          shadowElevation = if (uiState.canOpenPrivateTab) 6.dp else 0.dp,
          modifier = Modifier.size(48.dp).testTag("new_private_tab_fab"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Outlined.VisibilityOff,
              contentDescription = stringResource(R.string.cd_new_private_tab),
              tint =
                if (uiState.canOpenPrivateTab) BrowserColors.AccentPrimary
                else BrowserColors.IconDisabled,
            )
          }
        }
        FloatingActionButton(
          onClick = {
            viewModel.openInNewTab()
            onNavigateBack()
          },
          containerColor = BrowserColors.AccentPrimary,
          contentColor = BrowserColors.BackgroundPrimary,
          modifier = Modifier.testTag("new_tab_fab"),
        ) {
          Icon(imageVector = Icons.Rounded.Add, contentDescription = stringResource(R.string.cd_new_tab))
        }
      }
    },
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      if (!uiState.canOpenPrivateTab) {
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .padding(
                start = BrowserDimensions.ScreenHorizontalPadding,
                end = BrowserDimensions.ScreenHorizontalPadding,
                top = BrowserDimensions.Space12,
              )
              .testTag("private_browsing_unavailable_banner"),
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.FlameAccent.copy(alpha = 0.7f)),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Outlined.VisibilityOff,
              contentDescription = null,
              tint = BrowserColors.FlameAccent,
              modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
            Text(
              text = stringResource(R.string.private_browsing_unavailable_banner),
              style = BrowserTypography.Secondary,
              color = BrowserColors.TextSecondary,
              modifier = Modifier.weight(1f),
            )
            TextButton(
              onClick = viewModel::openPrivateUnsupportedInfo,
              modifier = Modifier.testTag("private_unavailable_details_button"),
            ) {
              Text(
                text = stringResource(R.string.private_browsing_details),
                style = BrowserTypography.ButtonLabel,
                color = BrowserColors.AccentPrimary,
              )
            }
          }
        }
      }

      LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 156.dp),
        modifier = Modifier.fillMaxWidth().weight(1f).testTag("tabs_grid"),
        contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
      ) {
        itemsIndexed(items = uiState.tabs, key = { _, tab -> tab.id }) { index, tab ->
          TabCard(
            tab = tab,
            isActive = index == uiState.activeTabIndex,
            onSelect = {
              viewModel.selectTab(tab.id)
              onNavigateBack()
            },
            onClose = { viewModel.closeTab(tab.id) },
          )
        }
      }
    }
  }

  if (uiState.privateUnsupportedDialogVisible) {
    PrivateIsolationUnsupportedDialog(onDismiss = viewModel::dismissPrivateUnsupportedDialog)
  }
}

@Composable
private fun TabCard(
  tab: BrowserTabState,
  isActive: Boolean,
  onSelect: () -> Unit,
  onClose: () -> Unit,
) {
  Surface(
    modifier =
      Modifier.fillMaxWidth()
        .height(148.dp)
        .clickable(onClick = onSelect)
        .testTag("tab_card_${tab.id}"),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = if (isActive) BrowserColors.SurfaceElevated else BrowserColors.SurfacePrimary,
    border =
      BorderStroke(
        width = if (isActive) 1.5.dp else BrowserDimensions.BorderWidth,
        color = if (isActive) BrowserColors.AccentPrimary else BrowserColors.BorderSubtle,
      ),
  ) {
    Column(modifier = Modifier.fillMaxSize().padding(BrowserDimensions.Space12)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Icon(
          imageVector =
            when {
              tab.isPrivate -> Icons.Outlined.VisibilityOff
              tab.isHomePage -> Icons.Outlined.Tab
              else -> Icons.Outlined.Language
            },
          contentDescription = null,
          tint =
            if (isActive || tab.isPrivate) BrowserColors.AccentPrimary
            else BrowserColors.TextSecondary,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
        Text(
          text = if (tab.isHomePage) stringResource(R.string.home_tab_title) else tab.title,
          style = BrowserTypography.SectionTitle,
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        IconButton(
          onClick = onClose,
          modifier = Modifier.size(32.dp).testTag("close_tab_${tab.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = stringResource(R.string.cd_close_tab),
            tint = BrowserColors.TextSecondary,
            modifier = Modifier.size(18.dp),
          )
        }
      }

      Spacer(modifier = Modifier.height(BrowserDimensions.Space12))

      Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomStart) {
        Column {
          if (tab.isPrivate) {
            Text(
              text = stringResource(R.string.private_tab_badge),
              style = BrowserTypography.ShortcutLabel,
              color = BrowserColors.AccentPrimary,
              modifier = Modifier.testTag("tab_private_badge_${tab.id}"),
            )
            Spacer(modifier = Modifier.height(2.dp))
          }
          Text(
            text =
              if (tab.isHomePage) stringResource(R.string.search_or_type_url)
              else UrlUtils.extractDisplayHost(tab.url),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}
