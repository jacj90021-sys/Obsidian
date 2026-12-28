package com.example.ui

import android.app.DownloadManager
import android.content.Intent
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
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import com.example.ui.components.ObsidianIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.DownloadEntity
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.EmptyStateView
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun DownloadsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current

  LaunchedEffect(Unit) {
    viewModel.refreshDownloadStatuses(context)
  }

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.downloads),
        onBackClick = onNavigateBack,
        actionIcon = Icons.Rounded.FolderOpen,
        actionContentDescription = stringResource(R.string.cd_open_system_downloads),
        onActionClick = {
          val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
          try {
            context.startActivity(intent)
          } catch (_: Exception) {
            viewModel.showStatus(context.getString(R.string.downloads_unavailable))
          }
        },
      )
    },
  ) { innerPadding ->
    if (uiState.downloads.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding),
        contentAlignment = Alignment.Center,
      ) {
        EmptyStateView(
          icon = ObsidianIcons.Download,
          title = stringResource(R.string.no_downloads_title),
          subtitle = stringResource(R.string.no_downloads_subtitle),
        )
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize().padding(innerPadding).testTag("downloads_list"),
        contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
      ) {
        items(items = uiState.downloads, key = { it.id }) { download ->
          DownloadRow(
            download = download,
            onClick = {
              val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
              try {
                context.startActivity(intent)
              } catch (_: Exception) {
                viewModel.showStatus(context.getString(R.string.downloads_unavailable))
              }
            },
            onDelete = { viewModel.deleteDownload(download.id) },
          )
        }
      }
    }
  }
}

@Composable
private fun DownloadRow(
  download: DownloadEntity,
  onClick: () -> Unit,
  onDelete: () -> Unit,
) {
  val statusColor =
    when (download.status) {
      DownloadEntity.STATUS_COMPLETED -> BrowserColors.SecureGreen
      DownloadEntity.STATUS_FAILED -> BrowserColors.DangerRed
      else -> BrowserColors.AccentPrimary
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
        imageVector = Icons.Rounded.Description,
        contentDescription = null,
        tint = statusColor,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = download.fileName,
          style = BrowserTypography.Body,
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = "${download.status.lowercase().replaceFirstChar { it.uppercase() }} • ${download.url}",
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
