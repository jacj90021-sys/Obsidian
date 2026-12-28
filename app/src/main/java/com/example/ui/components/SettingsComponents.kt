package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.2.sp,
      ),
    color = BrowserColors.TextSecondary,
    modifier =
      modifier
        .fillMaxWidth()
        .padding(
          start = BrowserDimensions.ScreenHorizontalPadding,
          end = BrowserDimensions.ScreenHorizontalPadding,
          top = 18.dp,
          bottom = 6.dp,
        ),
  )
}

@Composable
fun SettingsGroupDivider(modifier: Modifier = Modifier) {
  HorizontalDivider(
    modifier = modifier.padding(vertical = 6.dp),
    thickness = 0.5.dp,
    color = BrowserColors.BorderSubtle.copy(alpha = 0.55f),
  )
}

/**
 * Minimal flat container for grouped settings rows — sits directly on the screen
 * background without card borders or tinted boxes, matching classic minimal browser settings.
 */
@Composable
fun SettingsCard(
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
) {
  Column(modifier = modifier.fillMaxWidth(), content = content)
}

@Composable
fun SettingsCardDivider(
  modifier: Modifier = Modifier,
  startIndent: Boolean = true,
) {
  HorizontalDivider(
    modifier =
      modifier.padding(
        start = if (startIndent) 56.dp else BrowserDimensions.Space16,
        end = BrowserDimensions.Space16,
      ),
    thickness = 0.5.dp,
    color = BrowserColors.BorderSubtle.copy(alpha = 0.45f),
  )
}

/**
 * Bare monochrome icon slot aligned to the 24dp keyline (16dp padding + 24dp icon + 16dp gap = 56dp).
 */
@Composable
fun SettingsIconBadge(
  icon: ImageVector,
  iconTint: Color,
  @Suppress("UNUSED_PARAMETER") containerColor: Color = Color.Transparent,
) {
  Box(
    modifier = Modifier.size(24.dp),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = iconTint,
      modifier = Modifier.size(24.dp),
    )
  }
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
  @Suppress("UNUSED_PARAMETER") iconContainerColor: Color? = null,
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
  val hasSubtitle = !subtitle.isNullOrBlank()
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = if (hasSubtitle) 60.dp else 52.dp)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(
          horizontal = BrowserDimensions.Space16,
          vertical = if (hasSubtitle) 12.dp else 10.dp,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    SettingsIconBadge(
      icon = icon,
      iconTint = resolvedIconTint,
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
      if (hasSubtitle) {
        Text(
          text = subtitle,
          style = BrowserTypography.Secondary,
          color = if (enabled) BrowserColors.TextSecondary else BrowserColors.TextMuted,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(top = 2.dp),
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
        imageVector = ObsidianIcons.ChevronRight,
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
  iconTint: Color? = null,
  @Suppress("UNUSED_PARAMETER") iconContainerColor: Color? = null,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)
        .clickable(enabled = enabled) { onCheckedChange(!checked) }
        .padding(
          start = if (indentStart) 56.dp else BrowserDimensions.Space16,
          end = BrowserDimensions.Space16,
          top = 10.dp,
          bottom = 10.dp,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) {
      SettingsIconBadge(
        icon = icon,
        iconTint =
          when {
            !enabled -> BrowserColors.IconDisabled
            iconTint != null -> iconTint
            else -> BrowserColors.IconSecondary
          },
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
          modifier = Modifier.padding(top = 2.dp),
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
  @Suppress("UNUSED_PARAMETER") iconContainerColor: Color? = null,
  onClick: (() -> Unit)? = null,
) {
  val baseModifier =
    modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .let { if (onClick != null) it.clickable(onClick = onClick) else it }
      .padding(
        horizontal = BrowserDimensions.Space16,
        vertical = 12.dp,
      )
  Row(
    modifier = baseModifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    SettingsIconBadge(
      icon = icon,
      iconTint = iconTint ?: BrowserColors.IconSecondary,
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
        modifier = Modifier.padding(top = 2.dp),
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
          start = if (indentStart) 56.dp else BrowserDimensions.Space16,
          end = BrowserDimensions.Space16,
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
          modifier = Modifier.padding(top = 2.dp),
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
