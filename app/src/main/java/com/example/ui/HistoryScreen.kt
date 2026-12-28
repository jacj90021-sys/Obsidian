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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Public
import com.example.ui.components.ObsidianIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.HistoryEntity
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.EmptyStateView
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import java.text.DateFormat
import java.util.Date

@Composable
fun HistoryScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.history),
        onBackClick = onNavigateBack,
        actionIcon = if (uiState.history.isNotEmpty()) Icons.Rounded.DeleteSweep else null,
        actionContentDescription = stringResource(R.string.cd_clear_history),
        onActionClick = { viewModel.clearHistory() },
      )
    },
  ) { innerPadding ->
    if (uiState.history.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding),
        contentAlignment = Alignment.Center,
      ) {
        EmptyStateView(
          icon = ObsidianIcons.History,
          title = stringResource(R.string.no_history_title),
          subtitle = stringResource(R.string.no_history_subtitle),
        )
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize().padding(innerPadding).testTag("history_list"),
        contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
      ) {
        items(items = uiState.history, key = { it.id }) { entry ->
          HistoryRow(
            entry = entry,
            onClick = {
              viewModel.loadUrlInActiveTab(entry.url)
              onNavigateBack()
            },
            onDelete = { viewModel.deleteHistoryItem(entry.id) },
          )
        }
      }
    }
  }
}

@Composable
private fun HistoryRow(
  entry: HistoryEntity,
  onClick: () -> Unit,
  onDelete: () -> Unit,
) {
  val timeLabel = remember(entry.visitedAt) {
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.visitedAt))
  }

  Surface(
    modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = BrowserColors.SurfacePrimary,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Rounded.Public,
        contentDescription = null,
        tint = BrowserColors.TextSecondary,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = entry.title,
          style = BrowserTypography.Body,
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = "${entry.url} • $timeLabel",
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        onClick = onDelete,
        modifier = Modifier.minimumInteractiveComponentSize(),
      ) {
        Icon(
          imageVector = ObsidianIcons.Delete,
          contentDescription = stringResource(R.string.remove),
          tint = BrowserColors.TextSecondary,
          modifier = Modifier.size(BrowserDimensions.StandardIconSize),
        )
      }
    }
  }
}
