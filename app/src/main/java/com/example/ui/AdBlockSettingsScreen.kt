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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.SiteProtectionPolicyEntity
import com.example.engine.adblock.EngineRuleSource
import com.example.engine.adblock.ProtectionDisableReason
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.EmptyStateView
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

@Composable
fun AdBlockSettingsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
  onNavigateToFilterLists: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val adBlock = uiState.adBlock
  var showAddSiteDialog by remember { mutableStateOf(false) }
  var showClearExceptionsDialog by remember { mutableStateOf(false) }

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.adblock_protection),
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
            .testTag("adblock_settings_list"),
        contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space16),
      ) {
        item {
          GlobalProtectionCard(
            uiState = uiState,
            onToggleGlobal = viewModel::setGlobalAdBlockEnabled,
          )
        }

        item {
          FilterListsEntryCard(
            adBlock = adBlock,
            onClick = onNavigateToFilterLists,
          )
        }

        item {
          val adBlockExceptions = adBlock.siteExceptions.filter { !it.protectionEnabled }
          Row(
            modifier = Modifier.fillMaxWidth().testTag("adblock_site_exceptions_header"),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.adblock_site_exceptions_title),
                style = BrowserTypography.SectionTitle,
                color = BrowserColors.AccentPrimary,
              )
              Spacer(modifier = Modifier.height(2.dp))
              Text(
                text = stringResource(R.string.adblock_site_exceptions_rule),
                style = BrowserTypography.Secondary,
                color = BrowserColors.TextSecondary,
              )
            }
            if (adBlockExceptions.isNotEmpty()) {
              TextButton(
                onClick = { showClearExceptionsDialog = true },
                modifier =
                  Modifier.minimumInteractiveComponentSize()
                    .testTag("clear_site_exceptions_button"),
              ) {
                Text(
                  text = stringResource(R.string.adblock_clear_exceptions),
                  style = BrowserTypography.ButtonLabel,
                  color = BrowserColors.DangerRed,
                )
              }
            }
            TextButton(
              onClick = { showAddSiteDialog = true },
              modifier =
                Modifier.minimumInteractiveComponentSize()
                  .testTag("add_site_exception_button"),
            ) {
              Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = BrowserColors.AccentPrimary,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space4))
              Text(
                text = stringResource(R.string.adblock_add_site_exception),
                style = BrowserTypography.ButtonLabel,
                color = BrowserColors.AccentPrimary,
              )
            }
          }
        }

        val adBlockExceptions = adBlock.siteExceptions.filter { !it.protectionEnabled }
        if (adBlockExceptions.isEmpty()) {
          item {
            Surface(
              modifier = Modifier.fillMaxWidth().testTag("site_exceptions_empty_state"),
              shape = RoundedCornerShape(BrowserDimensions.CardRadius),
              color = BrowserColors.SurfacePrimary,
              border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
            ) {
              EmptyStateView(
                icon = Icons.Outlined.Public,
                title = stringResource(R.string.adblock_no_exceptions_title),
                subtitle = stringResource(R.string.adblock_no_exceptions_subtitle),
              )
            }
          }
        } else {
          items(
            items = adBlockExceptions,
            key = { it.hostname },
          ) { policy ->
            SiteExceptionRow(
              policy = policy,
              globalEnabled = adBlock.globalEnabled,
              onRemove = { viewModel.removeSiteException(policy.hostname) },
            )
          }
        }
      }
    }
  }

  if (showAddSiteDialog) {
    AddSiteExceptionDialog(
      onDismiss = { showAddSiteDialog = false },
      onSubmit = { rawInput, onValidationError ->
        viewModel.addSiteException(
          rawInput = rawInput,
          onValidationError = onValidationError,
          onSuccess = { showAddSiteDialog = false },
        )
      },
    )
  }

  if (showClearExceptionsDialog) {
    AlertDialog(
      onDismissRequest = { showClearExceptionsDialog = false },
      containerColor = BrowserColors.SurfacePrimary,
      shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
      title = {
        Text(
          text = stringResource(R.string.adblock_clear_exceptions_title),
          style = BrowserTypography.ScreenTitle,
          color = BrowserColors.TextPrimary,
        )
      },
      text = {
        Text(
          text = stringResource(R.string.adblock_clear_exceptions_message),
          style = BrowserTypography.Body,
          color = BrowserColors.TextSecondary,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showClearExceptionsDialog = false
            viewModel.clearAllSiteExceptions()
          },
          colors =
            ButtonDefaults.buttonColors(
              containerColor = BrowserColors.DangerRed,
              contentColor = BrowserColors.BackgroundPrimary,
            ),
          modifier = Modifier.testTag("confirm_clear_site_exceptions"),
        ) {
          Text(stringResource(R.string.adblock_clear_exceptions), style = BrowserTypography.ButtonLabel)
        }
      },
      dismissButton = {
        TextButton(onClick = { showClearExceptionsDialog = false }) {
          Text(
            text = stringResource(R.string.cancel),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.TextSecondary,
          )
        }
      },
    )
  }
}

@Composable
private fun GlobalProtectionCard(
  uiState: BrowserUiState,
  onToggleGlobal: (Boolean) -> Unit,
) {
  val adBlock = uiState.adBlock
  val isEnabled = adBlock.globalEnabled
  val statusText =
    if (isEnabled) stringResource(R.string.adblock_status_protected)
    else stringResource(R.string.adblock_status_paused)
  val statusColor = if (isEnabled) BrowserColors.SecureGreen else BrowserColors.FlameAccent

  Surface(
    modifier = Modifier.fillMaxWidth().testTag("adblock_global_card"),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = BrowserColors.SurfacePrimary,
    border =
      BorderStroke(
        BrowserDimensions.BorderWidth,
        if (isEnabled) BrowserColors.BorderSubtle else BrowserColors.FlameAccent.copy(alpha = 0.6f),
      ),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
      verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Surface(
          modifier = Modifier.size(40.dp),
          shape = RoundedCornerShape(12.dp),
          color = if (isEnabled) BrowserColors.AccentContainer else BrowserColors.FlameContainer,
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = if (isEnabled) Icons.Rounded.Shield else Icons.Outlined.Shield,
              contentDescription = null,
              tint = statusColor,
              modifier = Modifier.size(22.dp),
            )
          }
        }
        Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.adblock_global_title),
            style = BrowserTypography.SectionTitle,
            color = BrowserColors.TextPrimary,
          )
          Spacer(modifier = Modifier.height(2.dp))
          StatusBadge(
            text = statusText,
            color = statusColor,
            modifier = Modifier.testTag("adblock_global_status_badge"),
          )
        }
        Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
        Switch(
          checked = isEnabled,
          onCheckedChange = onToggleGlobal,
          modifier =
            Modifier.minimumInteractiveComponentSize()
              .semantics { stateDescription = statusText }
              .testTag("adblock_global_switch"),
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

      Text(
        text =
          stringResource(
            if (isEnabled) R.string.adblock_global_desc_enabled
            else R.string.adblock_global_desc_disabled
          ),
        style = BrowserTypography.Secondary,
        color = BrowserColors.TextSecondary,
        modifier = Modifier.testTag("adblock_global_explanation"),
      )

      HorizontalDivider(color = BrowserColors.BorderSubtle)

      Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8)) {
        val currentHost = uiState.currentSiteHost
        if (currentHost != null) {
          val siteStatus = uiState.currentSiteProtection
          val siteStatusLabel =
            when {
              !adBlock.globalEnabled -> stringResource(R.string.adblock_status_globally_paused)
              siteStatus.reason == ProtectionDisableReason.SITE_EXCEPTION ->
                stringResource(R.string.adblock_status_paused)
              else -> stringResource(R.string.adblock_status_protected)
            }
          val siteStatusColor =
            if (siteStatus.effectiveEnabled) BrowserColors.SecureGreen else BrowserColors.FlameAccent
          SummaryStatusRow(
            label = "Current site ($currentHost)",
            value = siteStatusLabel,
            valueColor = siteStatusColor,
          )
        }

        val listsLabel =
          if (adBlock.filterLists.isEmpty()) "Initializing catalog…"
          else "${adBlock.enabledListCount} of ${adBlock.filterLists.size} enabled"
        SummaryStatusRow(label = "Filter lists", value = listsLabel)

        val engineValue =
          when {
            !isEnabled -> "Paused (network & cosmetic stopped)"
            adBlock.enabledListCount == 0 -> "No enabled filter lists"
            adBlock.engineInitialized &&
              adBlock.activeRuleSource == EngineRuleSource.DOWNLOADED_LISTS &&
              adBlock.totalActiveRules > 0 -> "${formatCount(adBlock.totalActiveRules)} rules active"
            adBlock.engineInitialized &&
              adBlock.activeRuleSource == EngineRuleSource.BASELINE_FALLBACK ->
              "Baseline fallback active"
            adBlock.engineInitialized -> "Engine active"
            else -> "Pending initialization"
          }
        SummaryStatusRow(label = "Blocking engine", value = engineValue)

        val cosmeticValue =
          when {
            !isEnabled -> "Paused"
            !adBlock.engineInitialized || adBlock.enabledListCount == 0 -> "Inactive"
            adBlock.cosmeticDocumentStartSupported -> "Active (document-start + DOM)"
            else -> "Active (post-load DOM fallback)"
          }
        SummaryStatusRow(label = "Cosmetic element hiding", value = cosmeticValue)

        SummaryStatusRow(
          label = "Last filter update",
          value = formatSyncTimestamp(adBlock.lastSuccessfulUpdateAt),
        )

        if (adBlock.isRefreshing) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(top = BrowserDimensions.Space4),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
          ) {
            CircularProgressIndicator(
              modifier = Modifier.size(14.dp),
              strokeWidth = 2.dp,
              color = BrowserColors.AccentPrimary,
            )
            Text(
              text = stringResource(R.string.adblock_refreshing_lists),
              style = BrowserTypography.Secondary,
              color = BrowserColors.AccentPrimary,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun FilterListsEntryCard(
  adBlock: AdBlockUiState,
  onClick: () -> Unit,
) {
  val subtitle =
    when {
      adBlock.isRefreshing -> stringResource(R.string.adblock_refreshing_lists)
      adBlock.filterLists.isEmpty() -> stringResource(R.string.adblock_manage_lists)
      else ->
        "${adBlock.enabledListCount} of ${adBlock.filterLists.size} enabled · Updated ${formatSyncTimestamp(adBlock.lastSuccessfulUpdateAt)}"
    }

  Surface(
    onClick = onClick,
    modifier =
      Modifier.fillMaxWidth()
        .heightIn(min = 64.dp)
        .testTag("adblock_manage_lists_card"),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = BrowserColors.SurfacePrimary,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space16),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Outlined.FilterList,
        contentDescription = null,
        tint = BrowserColors.AccentPrimary,
        modifier = Modifier.size(22.dp),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.adblock_filter_lists_title),
          style = BrowserTypography.SectionTitle,
          color = BrowserColors.TextPrimary,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = subtitle,
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = stringResource(R.string.adblock_manage_lists),
        tint = BrowserColors.TextSecondary,
      )
    }
  }
}

@Composable
private fun SiteExceptionRow(
  policy: SiteProtectionPolicyEntity,
  globalEnabled: Boolean,
  onRemove: () -> Unit,
) {
  Surface(
    modifier =
      Modifier.fillMaxWidth()
        .testTag("site_exception_row_${policy.hostname}"),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = BrowserColors.SurfacePrimary,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
  ) {
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .heightIn(min = 56.dp)
          .padding(start = BrowserDimensions.Space16, end = BrowserDimensions.Space8),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.Outlined.Public,
        contentDescription = null,
        tint = BrowserColors.FlameAccent,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
      Column(
        modifier = Modifier.weight(1f).padding(vertical = BrowserDimensions.Space12),
      ) {
        Text(
          text = policy.hostname,
          style = BrowserTypography.Body,
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text =
            if (globalEnabled) stringResource(R.string.adblock_includes_subdomains)
            else "${stringResource(R.string.adblock_includes_subdomains)} · ${stringResource(R.string.adblock_status_globally_paused)}",
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      IconButton(
        onClick = onRemove,
        modifier =
          Modifier.minimumInteractiveComponentSize()
            .testTag("remove_site_exception_${policy.hostname}"),
      ) {
        Icon(
          imageVector = Icons.Rounded.Close,
          contentDescription = stringResource(R.string.cd_remove_site_exception),
          tint = BrowserColors.TextSecondary,
        )
      }
    }
  }
}

@Composable
private fun AddSiteExceptionDialog(
  onDismiss: () -> Unit,
  onSubmit: (rawInput: String, onValidationError: (String) -> Unit) -> Unit,
) {
  var rawInput by remember { mutableStateOf("") }
  var validationError by remember { mutableStateOf<String?>(null) }

  val fieldColors =
    OutlinedTextFieldDefaults.colors(
      focusedBorderColor = BrowserColors.AccentPrimary,
      unfocusedBorderColor = BrowserColors.BorderSubtle,
      errorBorderColor = BrowserColors.DangerRed,
      focusedTextColor = BrowserColors.TextPrimary,
      unfocusedTextColor = BrowserColors.TextPrimary,
      focusedLabelColor = BrowserColors.AccentPrimary,
      unfocusedLabelColor = BrowserColors.TextSecondary,
      cursorColor = BrowserColors.AccentPrimary,
    )

  val attemptSubmit = {
    onSubmit(rawInput) { err -> validationError = err }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    title = {
      Text(
        text = stringResource(R.string.adblock_add_exception_dialog_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8)) {
        Text(
          text = stringResource(R.string.adblock_site_exceptions_rule),
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
        OutlinedTextField(
          value = rawInput,
          onValueChange = {
            rawInput = it
            validationError = null
          },
          label = { Text(stringResource(R.string.shortcut_url_label)) },
          placeholder = {
            Text(stringResource(R.string.adblock_add_exception_hint), color = BrowserColors.TextMuted)
          },
          isError = validationError != null,
          singleLine = true,
          keyboardOptions =
            KeyboardOptions(
              keyboardType = KeyboardType.Uri,
              imeAction = ImeAction.Done,
            ),
          keyboardActions = KeyboardActions(onDone = { attemptSubmit() }),
          colors = fieldColors,
          modifier = Modifier.fillMaxWidth().testTag("site_exception_input"),
        )
        if (validationError != null) {
          Text(
            text = validationError!!,
            style = BrowserTypography.Secondary,
            color = BrowserColors.DangerRed,
            modifier = Modifier.testTag("site_exception_error"),
          )
        }
      }
    },
    confirmButton = {
      Button(
        onClick = attemptSubmit,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        modifier = Modifier.testTag("confirm_add_site_exception"),
      ) {
        Text(stringResource(R.string.adblock_add_exception_confirm), style = BrowserTypography.ButtonLabel)
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("cancel_add_site_exception"),
      ) {
        Text(
          text = stringResource(R.string.cancel),
          style = BrowserTypography.ButtonLabel,
          color = BrowserColors.TextSecondary,
        )
      }
    },
  )
}

@Composable
internal fun StatusBadge(
  text: String,
  color: Color,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier.semantics(mergeDescendants = true) {},
    shape = RoundedCornerShape(BrowserDimensions.ChipRadius),
    color = color.copy(alpha = 0.14f),
    border = BorderStroke(BrowserDimensions.BorderWidth, color.copy(alpha = 0.4f)),
  ) {
    Text(
      text = text,
      style = BrowserTypography.ShortcutLabel,
      color = color,
      maxLines = 1,
      modifier = Modifier.padding(horizontal = BrowserDimensions.Space8, vertical = 2.dp),
    )
  }
}

@Composable
private fun SummaryStatusRow(
  label: String,
  value: String,
  valueColor: Color = BrowserColors.TextPrimary,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = label,
      style = BrowserTypography.Secondary,
      color = BrowserColors.TextSecondary,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f).padding(end = BrowserDimensions.Space8),
    )
    Text(
      text = value,
      style = BrowserTypography.Secondary,
      color = valueColor,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

internal fun formatSyncTimestamp(timestampMs: Long?): String {
  if (timestampMs == null || timestampMs <= 0L) return "Never updated"
  return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timestampMs))
}

internal fun formatCount(count: Int): String {
  return NumberFormat.getIntegerInstance().format(count)
}
