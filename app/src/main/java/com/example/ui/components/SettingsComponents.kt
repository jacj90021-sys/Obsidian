package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun SettingsSectionHeader(
  title: String,
  modifier: Modifier = Modifier,
) {
  Text(
    text = title,
    style =
      BrowserTypography.Secondary.copy(
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.2.sp,
      ),
    color = BrowserColors.AccentPrimary,
    modifier =
      modifier
        .fillMaxWidth()
        .padding(
          start = BrowserDimensions.ScreenHorizontalPadding,
          end = BrowserDimensions.ScreenHorizontalPadding,
          top = 10.dp,
          bottom = 4.dp,
        ),
  )
}

@Composable
fun SettingsGroupDivider(modifier: Modifier = Modifier) {
  HorizontalDivider(
    modifier = modifier.padding(vertical = 2.dp),
    thickness = 0.8.dp,
    color = BrowserColors.BorderSubtle.copy(alpha = 0.6f),
  )
}

@Composable
fun SettingsNavigationRow(
  icon: ImageVector,
  title: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  valueText: String? = null,
  showChevron: Boolean = true,
  enabled: Boolean = true,
  iconTint: Color? = null,
  titleColor: Color? = null,
  chevronContentDescription: String? = null,
) {
  val resolvedIconTint =
    when {
      !enabled -> BrowserColors.IconDisabled
      iconTint != null -> iconTint
      else -> BrowserColors.IconSecondary
    }
  val resolvedTitleColor =
    when {
      !enabled -> BrowserColors.TextMuted
      titleColor != null -> titleColor
      else -> BrowserColors.TextPrimary
    }
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(
          horizontal = BrowserDimensions.ScreenHorizontalPadding,
          vertical = 8.dp,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = resolvedIconTint,
      modifier = Modifier.size(22.dp),
    )
    Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = BrowserTypography.Body,
        color = resolvedTitleColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          style = BrowserTypography.Secondary,
          color = if (enabled) BrowserColors.TextSecondary else BrowserColors.TextMuted,
        )
      }
    }
    if (!valueText.isNullOrBlank()) {
      Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
      Text(
        text = valueText,
        style = BrowserTypography.Secondary,
        color = if (enabled) BrowserColors.TextSecondary else BrowserColors.TextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
    if (showChevron) {
      Spacer(modifier = Modifier.width(BrowserDimensions.Space4))
      Icon(
        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
        contentDescription = chevronContentDescription ?: title,
        tint = BrowserColors.TextMuted,
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
fun SettingsToggleRow(
  icon: ImageVector?,
  title: String,
  subtitle: String? = null,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  switchTestTag: String? = null,
  indentStart: Boolean = false,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clickable(enabled = enabled) { onCheckedChange(!checked) }
        .padding(
          start = if (indentStart) 54.dp else BrowserDimensions.ScreenHorizontalPadding,
          end = BrowserDimensions.ScreenHorizontalPadding,
          top = 8.dp,
          bottom = 8.dp,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (enabled) BrowserColors.IconSecondary else BrowserColors.IconDisabled,
        modifier = Modifier.size(22.dp),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
    }
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = BrowserTypography.Body,
        color = if (enabled) BrowserColors.TextPrimary else BrowserColors.TextMuted,
      )
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          style = BrowserTypography.Secondary,
          color = if (enabled) BrowserColors.TextSecondary else BrowserColors.TextMuted,
        )
      }
    }
    Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      enabled = enabled,
      modifier =
        Modifier.minimumInteractiveComponentSize().let { base ->
          if (switchTestTag != null) base.testTag(switchTestTag) else base
        },
      colors =
        SwitchDefaults.colors(
          checkedThumbColor = BrowserColors.BackgroundPrimary,
          checkedTrackColor = BrowserColors.AccentPrimary,
          uncheckedThumbColor = BrowserColors.TextSecondary,
          uncheckedTrackColor = BrowserColors.SurfaceElevated,
          uncheckedBorderColor = BrowserColors.BorderSubtle,
          disabledCheckedThumbColor = BrowserColors.BackgroundPrimary,
          disabledCheckedTrackColor = BrowserColors.IconDisabled,
          disabledUncheckedThumbColor = BrowserColors.IconDisabled,
          disabledUncheckedTrackColor = BrowserColors.SurfaceElevated,
          disabledUncheckedBorderColor = BrowserColors.BorderSubtle,
        ),
    )
  }
}

@Composable
fun SettingsStatusRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
  trailingLabel: String? = null,
  trailingColor: Color = BrowserColors.TextSecondary,
  iconTint: Color? = null,
  onClick: (() -> Unit)? = null,
) {
  val baseModifier =
    modifier
      .fillMaxWidth()
      .heightIn(min = 52.dp)
      .let { if (onClick != null) it.clickable(onClick = onClick) else it }
      .padding(
        horizontal = BrowserDimensions.ScreenHorizontalPadding,
        vertical = 10.dp,
      )
  Row(
    modifier = baseModifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = iconTint ?: BrowserColors.IconSecondary,
      modifier = Modifier.size(22.dp),
    )
    Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = BrowserTypography.Body,
        color = BrowserColors.TextPrimary,
      )
      Text(
        text = subtitle,
        style = BrowserTypography.Secondary,
        color = BrowserColors.TextSecondary,
      )
    }
    if (!trailingLabel.isNullOrBlank()) {
      Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
      Text(
        text = trailingLabel,
        style = BrowserTypography.ShortcutLabel,
        color = trailingColor,
        maxLines = 1,
      )
    }
  }
}

@Composable
fun SettingsRadioRow(
  title: String,
  subtitle: String?,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  indentStart: Boolean = false,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clickable(onClick = onClick)
        .padding(
          start = if (indentStart) 54.dp else BrowserDimensions.ScreenHorizontalPadding,
          end = BrowserDimensions.ScreenHorizontalPadding,
          top = 8.dp,
          bottom = 8.dp,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = BrowserTypography.Body,
        color = BrowserColors.TextPrimary,
      )
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
      }
    }
    Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
    RadioButton(
      selected = selected,
      onClick = onClick,
      colors =
        RadioButtonDefaults.colors(
          selectedColor = BrowserColors.AccentPrimary,
          unselectedColor = BrowserColors.TextSecondary,
        ),
    )
  }
}
