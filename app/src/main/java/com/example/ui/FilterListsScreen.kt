package com.example.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FilterList
import com.example.ui.components.ObsidianIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.FilterListEntity
import com.example.engine.adblock.DefaultFilterLists
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.EmptyStateView
import com.example.ui.components.SettingsGroupDivider
import com.example.ui.components.SettingsSectionHeader
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import java.util.Locale

@Composable
fun FilterListsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val adBlock = uiState.adBlock
  val canRefresh = !adBlock.isRefreshing && adBlock.enabledListCount > 0

  val layoutDirection = LocalLayoutDirection.current
  val navBarPadding = WindowInsets.navigationBars.asPaddingValues()

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.adblock_filter_lists_title),
        onBackClick = onNavigateBack,
        actionIcon = ObsidianIcons.Reload,
        actionContentDescription = stringResource(R.string.cd_refresh_filter_lists),
        onActionClick = {
          if (canRefresh) {
            viewModel.refreshFilterLists(force = true)
          }
        },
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
            .testTag("filter_lists_list"),
        contentPadding =
          PaddingValues(
            start = navBarPadding.calculateStartPadding(layoutDirection),
            end = navBarPadding.calculateEndPadding(layoutDirection),
            bottom = BrowserDimensions.Space24 + navBarPadding.calculateBottomPadding(),
          ),
      ) {
        item(key = "status_summary") {
          FilterListsStatusSection(
            adBlock = adBlock,
            canRefresh = canRefresh,
            onRefreshClick = { viewModel.refreshFilterLists(force = true) },
          )
        }

        item(key = "divider_lists") { SettingsGroupDivider() }
        item(key = "section_lists") {
          SettingsSectionHeader(title = stringResource(R.string.adblock_filter_lists_title))
        }

        if (adBlock.filterLists.isEmpty()) {
          item(key = "empty") {
            Box(
              modifier =
                Modifier.fillMaxWidth()
                  .padding(horizontal = BrowserDimensions.ScreenHorizontalPadding)
                  .testTag("filter_lists_empty_state"),
            ) {
              EmptyStateView(
                icon = Icons.Rounded.FilterList,
                title = stringResource(R.string.adblock_no_lists_title),
                subtitle = stringResource(R.string.adblock_no_lists_subtitle),
              )
            }
          }
        } else {
          items(
            items = adBlock.filterLists,
            key = { it.id },
          ) { item ->
            FilterListItemSection(
              item = item,
              onToggleEnabled = { enabled -> viewModel.setFilterListEnabled(item.id, enabled) },
            )
            SettingsGroupDivider()
          }
        }
      }
    }
  }
}

@Composable
private fun FilterListsStatusSection(
  adBlock: AdBlockUiState,
  canRefresh: Boolean,
  onRefreshClick: () -> Unit,
) {
  Surface(
    modifier =
      Modifier.fillMaxWidth()
        .padding(
          horizontal = BrowserDimensions.ScreenHorizontalPadding,
          vertical = BrowserDimensions.Space12,
        )
        .testTag("filter_lists_status_card"),
    shape = RoundedCornerShape(12.dp),
    color = BrowserColors.SurfacePrimary,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
      verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "Update status",
          style = BrowserTypography.Body,
          color = BrowserColors.TextPrimary,
        )
        Text(
          text = "${adBlock.enabledListCount} of ${adBlock.filterLists.size} enabled",
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
      }

      if (adBlock.isRefreshing) {
        val total = adBlock.syncProgress.totalCount.coerceAtLeast(1)
        val completed = adBlock.syncProgress.completedCount.coerceIn(0, total)
        LinearProgressIndicator(
          progress = { completed.toFloat() / total.toFloat() },
          modifier = Modifier.fillMaxWidth().testTag("filter_lists_progress"),
          color = BrowserColors.AccentPrimary,
          trackColor = BrowserColors.SurfaceElevated,
        )
        Text(
          text =
            "Updating ${completed}/${adBlock.syncProgress.totalCount.coerceAtLeast(adBlock.enabledListCount)} enabled lists…",
          style = BrowserTypography.Secondary,
          color = BrowserColors.AccentPrimary,
        )
      } else {
        if (!adBlock.lastSyncMessage.isNullOrBlank()) {
          Text(
            text = adBlock.lastSyncMessage,
            style = BrowserTypography.Secondary,
            color = if (adBlock.lastSyncIsError) BrowserColors.DangerRed else BrowserColors.SecureGreen,
            modifier = Modifier.testTag("filter_lists_sync_feedback"),
          )
        }
        val summaryLine =
          when {
            !adBlock.globalEnabled ->
              "Global protection is paused. List selections are saved and will apply when protection resumes."
            adBlock.enabledListCount == 0 ->
              "All filter lists are disabled. Enable a list below to activate blocking."
            else ->
              "Last updated: ${formatSyncTimestamp(adBlock.lastSuccessfulUpdateAt)} · Background refresh every 24h"
          }
        Text(
          text = summaryLine,
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
      }

      Button(
        onClick = onRefreshClick,
        enabled = canRefresh,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
            disabledContainerColor = BrowserColors.SurfaceElevated,
            disabledContentColor = BrowserColors.TextMuted,
          ),
        modifier =
          Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("filter_lists_refresh_button"),
      ) {
        Icon(
          imageVector = ObsidianIcons.Reload,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
        Text(
          text =
            if (adBlock.isRefreshing) stringResource(R.string.adblock_refreshing_lists)
            else stringResource(R.string.adblock_refresh_lists),
          style = BrowserTypography.ButtonLabel,
        )
      }
    }
  }
}

@Composable
private fun FilterListItemSection(
  item: FilterListEntity,
  onToggleEnabled: (Boolean) -> Unit,
) {
  val (statusLabel, statusColor) = resolveListStatusDisplay(item)

  Column(
    modifier =
      Modifier.fillMaxWidth()
        .padding(
          horizontal = BrowserDimensions.ScreenHorizontalPadding,
          vertical = BrowserDimensions.Space12,
        )
        .testTag("filter_list_card_${item.id}"),
    verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Column(modifier = Modifier.weight(1f)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
        ) {
          Text(
            text = item.displayName,
            style = BrowserTypography.Body,
            color = BrowserColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          StatusBadge(
            text = statusLabel,
            color = statusColor,
            modifier = Modifier.testTag("filter_list_status_${item.id}"),
          )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
          text = DefaultFilterLists.descriptionForId(item.id),
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
      }
      Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
      Switch(
        checked = item.enabled,
        onCheckedChange = onToggleEnabled,
        modifier =
          Modifier.minimumInteractiveComponentSize()
            .semantics { stateDescription = statusLabel }
            .testTag("filter_list_switch_${item.id}"),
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

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      MetadataRow(
        label = "Rules",
        value = if (item.ruleCount > 0) formatCount(item.ruleCount) else "Not downloaded",
      )
      MetadataRow(
        label = "Size",
        value = if (item.sizeBytes > 0L) formatByteSize(item.sizeBytes) else "—",
      )
      MetadataRow(
        label = "Last updated",
        value = formatSyncTimestamp(item.lastUpdatedAt),
      )
      if (item.lastAttemptAt != null) {
        MetadataRow(
          label = "Last checked",
          value = formatSyncTimestamp(item.lastAttemptAt),
        )
      }
    }

    val lastError = item.lastError
    if (!lastError.isNullOrBlank()) {
      Surface(
        modifier = Modifier.fillMaxWidth().testTag("filter_list_error_${item.id}"),
        shape = RoundedCornerShape(10.dp),
        color = BrowserColors.FlameContainer,
        border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.DangerRed.copy(alpha = 0.5f)),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
          verticalAlignment = Alignment.Top,
          horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
        ) {
          Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = BrowserColors.DangerRed,
            modifier = Modifier.size(20.dp),
          )
          Text(
            text = lastError,
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextPrimary,
          )
        }
      }
    }

    Text(
      text = "${item.attribution} · ${item.license}",
      style = BrowserTypography.ShortcutLabel,
      color = BrowserColors.TextMuted,
    )
  }
}

@Composable
private fun MetadataRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = BrowserTypography.Secondary,
      color = BrowserColors.TextSecondary,
    )
    Text(
      text = value,
      style = BrowserTypography.Secondary,
      color = BrowserColors.TextPrimary,
    )
  }
}

@Composable
private fun resolveListStatusDisplay(item: FilterListEntity): Pair<String, Color> {
  if (!item.enabled) {
    return "Disabled" to BrowserColors.TextSecondary
  }
  return when (item.downloadStatus) {
    FilterListEntity.STATUS_READY -> "Ready" to BrowserColors.SecureGreen
    FilterListEntity.STATUS_UNCHANGED -> "Up to date" to BrowserColors.SecureGreen
    FilterListEntity.STATUS_DOWNLOADING -> "Updating…" to BrowserColors.AccentPrimary
    FilterListEntity.STATUS_FAILED -> "Update failed" to BrowserColors.DangerRed
    FilterListEntity.STATUS_PENDING -> "Pending sync" to BrowserColors.FlameAccent
    else -> item.downloadStatus to BrowserColors.TextSecondary
  }
}

internal fun formatByteSize(bytes: Long): String {
  if (bytes < 1024L) return "$bytes B"
  val kb = bytes / 1024.0
  if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
  val mb = kb / 1024.0
  return String.format(Locale.US, "%.2f MB", mb)
}
