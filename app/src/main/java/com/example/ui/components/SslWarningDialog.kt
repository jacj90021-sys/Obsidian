package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.engine.security.HttpsOnlyBlockReason
import com.example.engine.security.HttpsOnlyWarningInfo
import com.example.engine.security.SafeBrowsingWarningInfo
import com.example.engine.security.SslErrorInfo
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun SslWarningDialog(
  info: SslErrorInfo,
  onGoBackToSafety: () -> Unit,
  onProceedUnsafe: () -> Unit,
) {
  var showAdvanced by remember(info.tabId, info.navigationUrl, info.sha256Fingerprint) {
    mutableStateOf(false)
  }
  var acknowledgedRisk by remember(info.tabId, info.navigationUrl, info.sha256Fingerprint) {
    mutableStateOf(false)
  }

  AlertDialog(
    onDismissRequest = onGoBackToSafety,
    properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("ssl_warning_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Rounded.GppBad,
        contentDescription = stringResource(R.string.ssl_warning_title),
        tint = BrowserColors.DangerRed,
        modifier = Modifier.size(34.dp),
      )
    },
    title = {
      Text(
        text = stringResource(R.string.ssl_warning_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
        textAlign = TextAlign.Center,
      )
    },
    text = {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .heightIn(max = 360.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
      ) {
        Text(
          text =
            stringResource(
              R.string.ssl_warning_subtitle,
              info.host.ifBlank { info.navigationUrl },
            ),
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )

        Surface(
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfaceElevated,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
          modifier = Modifier.fillMaxWidth().testTag("ssl_certificate_details_card"),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
            verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
          ) {
            Text(
              text = stringResource(R.string.ssl_warning_cert_details),
              style = BrowserTypography.SectionTitle,
              color = BrowserColors.TextPrimary,
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_host_label),
              value = info.host.ifBlank { info.navigationUrl },
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_issue_label),
              value = info.errorCategories.joinToString(", "),
              highlightDanger = true,
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_issued_to_label),
              value = info.issuedToName,
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_issuer_label),
              value = info.issuerName,
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_valid_from_label),
              value = info.validFrom,
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_valid_until_label),
              value = info.validUntil,
            )
            CertDetailRow(
              label = stringResource(R.string.ssl_warning_fingerprint_label),
              value = info.sha256Fingerprint,
              monospace = true,
            )
          }
        }

        TextButton(
          onClick = { showAdvanced = !showAdvanced },
          modifier = Modifier.testTag("ssl_warning_advanced_toggle"),
        ) {
          Text(
            text = stringResource(R.string.ssl_warning_advanced),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.TextSecondary,
          )
        }

        if (showAdvanced) {
          Surface(
            shape = RoundedCornerShape(BrowserDimensions.CardRadius),
            color = BrowserColors.FlameContainer,
            border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.DangerRed),
            modifier = Modifier.fillMaxWidth(),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
              verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                  Modifier.fillMaxWidth()
                    .clickable { acknowledgedRisk = !acknowledgedRisk },
              ) {
                Checkbox(
                  checked = acknowledgedRisk,
                  onCheckedChange = { acknowledgedRisk = it },
                  colors =
                    CheckboxDefaults.colors(
                      checkedColor = BrowserColors.DangerRed,
                      uncheckedColor = BrowserColors.TextSecondary,
                      checkmarkColor = BrowserColors.BackgroundPrimary,
                    ),
                  modifier = Modifier.testTag("ssl_warning_confirm_checkbox"),
                )
                Spacer(modifier = Modifier.width(BrowserDimensions.Space4))
                Text(
                  text = stringResource(R.string.ssl_warning_override_ack),
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextPrimary,
                )
              }
              TextButton(
                onClick = onProceedUnsafe,
                enabled = acknowledgedRisk,
                modifier = Modifier.fillMaxWidth().testTag("ssl_warning_proceed_button"),
              ) {
                Text(
                  text = stringResource(R.string.ssl_warning_proceed_unsafe),
                  style = BrowserTypography.ButtonLabel,
                  color =
                    if (acknowledgedRisk) BrowserColors.DangerRed
                    else BrowserColors.TextMuted,
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onGoBackToSafety,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        modifier = Modifier.testTag("ssl_warning_back_button"),
      ) {
        Text(
          text = stringResource(R.string.ssl_warning_back_to_safety),
          style = BrowserTypography.ButtonLabel,
        )
      }
    },
  )
}

@Composable
fun HttpsOnlyWarningDialog(
  warning: HttpsOnlyWarningInfo,
  onGoBack: () -> Unit,
  onContinueOverHttp: () -> Unit,
) {
  val bodyText =
    when (warning.reason) {
      HttpsOnlyBlockReason.CONNECTION_UNAVAILABLE ->
        stringResource(R.string.https_only_warning_unavailable_desc, warning.host)
      HttpsOnlyBlockReason.DOWNGRADE_REDIRECT ->
        stringResource(R.string.https_only_warning_downgrade_desc, warning.host)
    }

  AlertDialog(
    onDismissRequest = onGoBack,
    properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("https_only_warning_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Rounded.LockOpen,
        contentDescription = stringResource(R.string.https_only_warning_title),
        tint = BrowserColors.FlameAccent,
        modifier = Modifier.size(34.dp),
      )
    },
    title = {
      Text(
        text = stringResource(R.string.https_only_warning_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
        textAlign = TextAlign.Center,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8)) {
        Text(
          text = bodyText,
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
        Text(
          text = warning.originalHttpUrl,
          style = BrowserTypography.ShortcutLabel,
          color = BrowserColors.TextMuted,
        )
      }
    },
    confirmButton = {
      Button(
        onClick = onGoBack,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        modifier = Modifier.testTag("https_only_back_button"),
      ) {
        Text(
          text = stringResource(R.string.https_only_go_back),
          style = BrowserTypography.ButtonLabel,
        )
      }
    },
    dismissButton = {
      TextButton(
        onClick = onContinueOverHttp,
        modifier = Modifier.testTag("https_only_proceed_button"),
      ) {
        Text(
          text = stringResource(R.string.https_only_continue_http),
          style = BrowserTypography.ButtonLabel,
          color = BrowserColors.FlameAccent,
        )
      }
    },
  )
}

@Composable
fun SafeBrowsingWarningDialog(
  warning: SafeBrowsingWarningInfo,
  onBackToSafety: () -> Unit,
  onProceedUnsafe: () -> Unit,
) {
  var showAdvanced by remember(warning.tabId, warning.requestId) { mutableStateOf(false) }
  var acknowledgedRisk by remember(warning.tabId, warning.requestId) { mutableStateOf(false) }

  AlertDialog(
    onDismissRequest = onBackToSafety,
    properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false),
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("safe_browsing_warning_dialog"),
    icon = {
      Icon(
        imageVector = Icons.Rounded.Warning,
        contentDescription = stringResource(R.string.safe_browsing_warning_title),
        tint = BrowserColors.DangerRed,
        modifier = Modifier.size(34.dp),
      )
    },
    title = {
      Text(
        text = stringResource(R.string.safe_browsing_warning_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
        textAlign = TextAlign.Center,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12)) {
        Text(
          text =
            stringResource(
              R.string.safe_browsing_warning_subtitle,
              warning.host.ifBlank { warning.url },
              warning.threatLabel,
            ),
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
        if (warning.canProceedWithOverride) {
          HorizontalDivider(color = BrowserColors.BorderSubtle)
          TextButton(
            onClick = { showAdvanced = !showAdvanced },
            modifier = Modifier.testTag("safe_browsing_advanced_toggle"),
          ) {
            Text(
              text = stringResource(R.string.ssl_warning_advanced),
              style = BrowserTypography.ButtonLabel,
              color = BrowserColors.TextSecondary,
            )
          }
          if (showAdvanced) {
            Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8)) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                  Modifier.fillMaxWidth()
                    .clickable { acknowledgedRisk = !acknowledgedRisk },
              ) {
                Checkbox(
                  checked = acknowledgedRisk,
                  onCheckedChange = { acknowledgedRisk = it },
                  colors =
                    CheckboxDefaults.colors(
                      checkedColor = BrowserColors.DangerRed,
                      uncheckedColor = BrowserColors.TextSecondary,
                      checkmarkColor = BrowserColors.BackgroundPrimary,
                    ),
                  modifier = Modifier.testTag("safe_browsing_confirm_checkbox"),
                )
                Spacer(modifier = Modifier.width(BrowserDimensions.Space4))
                Text(
                  text = stringResource(R.string.safe_browsing_override_ack),
                  style = BrowserTypography.Secondary,
                  color = BrowserColors.TextPrimary,
                )
              }
              TextButton(
                onClick = onProceedUnsafe,
                enabled = acknowledgedRisk,
                modifier = Modifier.fillMaxWidth().testTag("safe_browsing_proceed_button"),
              ) {
                Text(
                  text = stringResource(R.string.safe_browsing_proceed_unsafe),
                  style = BrowserTypography.ButtonLabel,
                  color =
                    if (acknowledgedRisk) BrowserColors.DangerRed
                    else BrowserColors.TextMuted,
                )
              }
            }
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onBackToSafety,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        modifier = Modifier.testTag("safe_browsing_back_button"),
      ) {
        Text(
          text = stringResource(R.string.safe_browsing_back_to_safety),
          style = BrowserTypography.ButtonLabel,
        )
      }
    },
  )
}

@Composable
private fun CertDetailRow(
  label: String,
  value: String,
  highlightDanger: Boolean = false,
  monospace: Boolean = false,
) {
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Text(
      text = label,
      style = BrowserTypography.ShortcutLabel,
      color = BrowserColors.TextMuted,
    )
    Text(
      text = value,
      style =
        if (monospace) {
          BrowserTypography.ShortcutLabel.copy(
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            lineHeight = 15.sp,
          )
        } else {
          BrowserTypography.Secondary
        },
      color = if (highlightDanger) BrowserColors.DangerRed else BrowserColors.TextPrimary,
    )
  }
}
