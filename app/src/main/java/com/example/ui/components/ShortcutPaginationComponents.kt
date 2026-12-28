package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.QuickAccessKind
import com.example.data.QuickAccessShortcut
import com.example.data.ShortcutEntity
import com.example.ui.ShortcutPagination
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import kotlin.math.abs

@Composable
fun ShortcutPageIndicator(
  pageCount: Int,
  currentPage: Int,
  currentPageOffsetFraction: Float,
  onSelectPage: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  val safeCount = pageCount.coerceAtLeast(1)
  val dotWindow =
    remember(safeCount, currentPage) {
      ShortcutPagination.computeDotWindow(
        pageCount = safeCount,
        selectedPage = currentPage,
      )
    }

  val slotWidth = 28.dp
  val slotWidthPx = with(LocalDensity.current) { slotWidth.toPx() }
  val visibleSlots = minOf(safeCount, ShortcutPagination.MAX_VISIBLE_DOTS)
  val containerWidth = slotWidth * visibleSlots

  val animatedWindowStart by
    animateFloatAsState(
      targetValue = dotWindow.startIndex.toFloat(),
      animationSpec =
        spring(
          dampingRatio = Spring.DampingRatioNoBouncy,
          stiffness = Spring.StiffnessMediumLow,
        ),
      label = "shortcut_dot_window_slide",
    )

  val continuousPagePosition =
    (currentPage + currentPageOffsetFraction).coerceIn(0f, (safeCount - 1).toFloat())

  Box(
    modifier =
      modifier
        .width(containerWidth)
        .height(BrowserDimensions.MinTouchTarget)
        .clipToBounds()
        .testTag("shortcut_pagination_indicator"),
    contentAlignment = Alignment.CenterStart,
  ) {
    Row(
      modifier =
        Modifier.graphicsLayer {
          translationX = (dotWindow.startIndex - animatedWindowStart) * slotWidthPx
        },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      for (pageIndex in dotWindow.visibleIndices) {
        key(pageIndex) {
          val pageCd = stringResource(R.string.cd_shortcut_page, pageIndex + 1, safeCount)
          val distanceFromActive = abs(continuousPagePosition - pageIndex).coerceIn(0f, 1.5f)
          val activeFraction = (1f - distanceFromActive).coerceIn(0f, 1f)
          val isEdgeOverflowDot =
            ((pageIndex == dotWindow.startIndex && dotWindow.hasLeadingOverflow) ||
              (pageIndex == dotWindow.endIndexInclusive && dotWindow.hasTrailingOverflow)) &&
              activeFraction < 0.5f

          val dotScale by
            animateFloatAsState(
              targetValue = if (isEdgeOverflowDot) 0.72f else 1f,
              animationSpec =
                spring(
                  dampingRatio = Spring.DampingRatioNoBouncy,
                  stiffness = Spring.StiffnessMedium,
                ),
              label = "dot_scale_$pageIndex",
            )
          val dotAlpha by
            animateFloatAsState(
              targetValue =
                when {
                  isEdgeOverflowDot -> 0.48f
                  activeFraction > 0.5f -> 1f
                  else -> 0.78f
                },
              animationSpec =
                spring(
                  dampingRatio = Spring.DampingRatioNoBouncy,
                  stiffness = Spring.StiffnessMedium,
                ),
              label = "dot_alpha_$pageIndex",
            )

          val dotWidth = lerpDp(7.dp, 20.dp, activeFraction)
          val dotColor = lerpColor(BrowserColors.TextMuted, BrowserColors.AccentPrimary, activeFraction)

          Box(
            modifier =
              Modifier.width(slotWidth)
                .height(BrowserDimensions.MinTouchTarget)
                .clip(RoundedCornerShape(BrowserDimensions.ChipRadius))
                .clickable(onClick = { onSelectPage(pageIndex) })
                .semantics {
                  role = Role.Tab
                  selected = (pageIndex == currentPage)
                  contentDescription = pageCd
                }
                .testTag("shortcut_pagination_dot_$pageIndex"),
            contentAlignment = Alignment.Center,
          ) {
            Box(
              modifier =
                Modifier.width(dotWidth)
                  .height(7.dp)
                  .graphicsLayer {
                    scaleX = dotScale
                    scaleY = dotScale
                    alpha = dotAlpha
                  }
                  .clip(CircleShape)
                  .background(dotColor),
            )
          }
        }
      }
    }
  }
}

@Composable
fun ShortcutOptionsDialog(
  shortcut: ShortcutEntity,
  canMoveEarlier: Boolean,
  canMoveLater: Boolean,
  onDismiss: () -> Unit,
  onOpenInNewTab: () -> Unit,
  onEdit: (title: String, url: String) -> Unit,
  onMoveEarlier: () -> Unit,
  onMoveLater: () -> Unit,
  onDelete: () -> Unit,
) {
  var isEditing by remember(shortcut.id) { mutableStateOf(false) }
  var editTitle by remember(shortcut.id) { mutableStateOf(shortcut.title) }
  var editUrl by remember(shortcut.id) { mutableStateOf(shortcut.url) }

  val fieldColors =
    OutlinedTextFieldDefaults.colors(
      focusedBorderColor = BrowserColors.AccentPrimary,
      unfocusedBorderColor = BrowserColors.BorderSubtle,
      focusedTextColor = BrowserColors.TextPrimary,
      unfocusedTextColor = BrowserColors.TextPrimary,
      focusedLabelColor = BrowserColors.AccentPrimary,
      unfocusedLabelColor = BrowserColors.TextSecondary,
      cursorColor = BrowserColors.AccentPrimary,
    )

  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier =
      Modifier.fillMaxWidth()
        .padding(horizontal = BrowserDimensions.Space24)
        .widthIn(max = 400.dp)
        .testTag(if (isEditing) "edit_shortcut_dialog" else "shortcut_options_dialog"),
    title = {
      Text(
        text = if (isEditing) stringResource(R.string.edit_shortcut_title) else shortcut.title,
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      if (isEditing) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
        ) {
          Text(
            text = stringResource(R.string.shortcut_name_label),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
          )
          OutlinedTextField(
            value = editTitle,
            onValueChange = { editTitle = it },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth().testTag("shortcut_title_input"),
          )
          Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
          Text(
            text = stringResource(R.string.shortcut_url_label),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
          )
          OutlinedTextField(
            value = editUrl,
            onValueChange = { editUrl = it },
            placeholder = { Text("https://example.com", color = BrowserColors.TextMuted) },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth().testTag("shortcut_url_input"),
          )
        }
      } else {
        Column(modifier = Modifier.fillMaxWidth()) {
          Text(
            text = shortcut.url,
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
          )
          Spacer(modifier = Modifier.height(BrowserDimensions.Space12))
          HorizontalDivider(color = BrowserColors.BorderSubtle)
          ShortcutDialogActionRow(
            icon = Icons.AutoMirrored.Rounded.OpenInNew,
            label = stringResource(R.string.open_in_new_tab),
            testTag = "shortcut_option_open_new_tab",
            onClick = onOpenInNewTab,
          )
          ShortcutDialogActionRow(
            icon = Icons.Rounded.Edit,
            label = stringResource(R.string.edit_shortcut),
            testTag = "shortcut_option_edit",
            onClick = { isEditing = true },
          )
          ShortcutDialogActionRow(
            icon = ObsidianIcons.ArrowBack,
            label = stringResource(R.string.shortcut_move_earlier),
            testTag = "shortcut_option_move_earlier",
            enabled = canMoveEarlier,
            onClick = onMoveEarlier,
          )
          ShortcutDialogActionRow(
            icon = ObsidianIcons.ArrowForward,
            label = stringResource(R.string.shortcut_move_later),
            testTag = "shortcut_option_move_later",
            enabled = canMoveLater,
            onClick = onMoveLater,
          )
          ShortcutDialogActionRow(
            icon = ObsidianIcons.Delete,
            label = stringResource(R.string.remove),
            tint = BrowserColors.DangerRed,
            testTag = "shortcut_option_remove",
            onClick = onDelete,
          )
        }
      }
    },
    confirmButton = {
      if (isEditing) {
        Button(
          onClick = { onEdit(editTitle, editUrl) },
          enabled = editTitle.isNotBlank() && editUrl.isNotBlank(),
          colors =
            ButtonDefaults.buttonColors(
              containerColor = BrowserColors.AccentPrimary,
              contentColor = BrowserColors.BackgroundPrimary,
            ),
          contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        ) {
          Text(stringResource(R.string.save), style = BrowserTypography.ButtonLabel)
        }
      } else {
        TextButton(onClick = onDismiss) {
          Text(
            text = stringResource(R.string.cancel),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.TextSecondary,
          )
        }
      }
    },
    dismissButton =
      if (isEditing) {
        {
          TextButton(onClick = onDismiss) {
            Text(
              text = stringResource(R.string.cancel),
              style = BrowserTypography.ButtonLabel,
              color = BrowserColors.TextSecondary,
            )
          }
        }
      } else {
        null
      },
  )
}

@Composable
private fun ShortcutDialogActionRow(
  icon: ImageVector,
  label: String,
  testTag: String,
  onClick: () -> Unit,
  enabled: Boolean = true,
  tint: Color = BrowserColors.TextPrimary,
) {
  val effectiveTint = if (enabled) tint else BrowserColors.IconDisabled
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .minimumInteractiveComponentSize()
        .clip(RoundedCornerShape(BrowserDimensions.Space12))
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = BrowserDimensions.Space8, vertical = BrowserDimensions.Space8)
        .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = effectiveTint,
      modifier = Modifier.size(22.dp),
    )
    Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
    Text(
      text = label,
      style = BrowserTypography.Body,
      color = effectiveTint,
    )
  }
}

@Composable
fun QuickAccessOptionsDialog(
  shortcut: QuickAccessShortcut,
  canMoveEarlier: Boolean,
  canMoveLater: Boolean,
  onDismiss: () -> Unit,
  onMoveEarlier: () -> Unit,
  onMoveLater: () -> Unit,
  onDelete: () -> Unit,
) {
  val displayTitle =
    when (shortcut.kind) {
      QuickAccessKind.BOOKMARKS -> stringResource(R.string.bookmarks)
      QuickAccessKind.HISTORY -> stringResource(R.string.history)
      QuickAccessKind.DOWNLOADS -> stringResource(R.string.downloads)
      QuickAccessKind.WEBSITE -> shortcut.title
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false),
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier =
      Modifier.fillMaxWidth()
        .padding(horizontal = BrowserDimensions.Space24)
        .widthIn(max = 400.dp)
        .testTag("quick_access_options_dialog"),
    title = {
      Text(
        text = displayTitle,
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Column(modifier = Modifier.fillMaxWidth()) {
        if (shortcut.kind == QuickAccessKind.WEBSITE && shortcut.target.isNotBlank()) {
          Text(
            text = shortcut.target,
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextSecondary,
          )
          Spacer(modifier = Modifier.height(BrowserDimensions.Space12))
        }
        HorizontalDivider(color = BrowserColors.BorderSubtle)
        ShortcutDialogActionRow(
          icon = ObsidianIcons.ArrowBack,
          label = stringResource(R.string.shortcut_move_earlier),
          testTag = "quick_access_option_move_earlier",
          enabled = canMoveEarlier,
          onClick = onMoveEarlier,
        )
        ShortcutDialogActionRow(
          icon = ObsidianIcons.ArrowForward,
          label = stringResource(R.string.shortcut_move_later),
          testTag = "quick_access_option_move_later",
          enabled = canMoveLater,
          onClick = onMoveLater,
        )
        ShortcutDialogActionRow(
          icon = ObsidianIcons.Delete,
          label = stringResource(R.string.remove),
          tint = BrowserColors.DangerRed,
          testTag = "quick_access_option_remove",
          onClick = onDelete,
        )
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text(
          text = stringResource(R.string.cancel),
          style = BrowserTypography.ButtonLabel,
          color = BrowserColors.TextSecondary,
        )
      }
    },
  )
}
