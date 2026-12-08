package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.data.SearchEngine
import com.example.engine.security.WebRtcPolicy
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun SearchEnginePickerDialog(
  selectedEngine: SearchEngine,
  onSelect: (SearchEngine) -> Unit,
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("search_engine_dialog"),
    title = {
      Text(
        text = stringResource(R.string.search_engine_dialog_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Column {
        SearchEngine.entries.forEach { engine ->
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { onSelect(engine) }
                .padding(vertical = BrowserDimensions.Space4)
                .testTag("search_engine_option_${engine.name.lowercase()}"),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            RadioButton(
              selected = selectedEngine == engine,
              onClick = { onSelect(engine) },
              colors =
                RadioButtonDefaults.colors(
                  selectedColor = BrowserColors.AccentPrimary,
                  unselectedColor = BrowserColors.TextSecondary,
                ),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
            Text(
              text = engine.displayName,
              style = BrowserTypography.Body,
              color = BrowserColors.TextPrimary,
            )
          }
        }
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

@Composable
fun WebRtcPolicyPickerDialog(
  selectedPolicy: WebRtcPolicy,
  onSelect: (WebRtcPolicy) -> Unit,
  onDismiss: () -> Unit,
) {
  val options =
    listOf(
      Triple(
        WebRtcPolicy.RESTRICT_LOCAL_IP,
        stringResource(R.string.setting_webrtc_restrict_local_ip),
        stringResource(R.string.setting_webrtc_restrict_local_ip_desc),
      ),
      Triple(
        WebRtcPolicy.DISABLED,
        stringResource(R.string.setting_webrtc_disabled),
        stringResource(R.string.setting_webrtc_disabled_desc),
      ),
      Triple(
        WebRtcPolicy.ALLOW,
        stringResource(R.string.setting_webrtc_allow),
        stringResource(R.string.setting_webrtc_allow_desc),
      ),
    )

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("webrtc_policy_dialog"),
    title = {
      Text(
        text = stringResource(R.string.setting_webrtc_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        options.forEach { (policy, title, subtitle) ->
          val tag =
            when (policy) {
              WebRtcPolicy.RESTRICT_LOCAL_IP -> "setting_webrtc_restrict_local_ip"
              WebRtcPolicy.DISABLED -> "setting_webrtc_disabled"
              WebRtcPolicy.ALLOW -> "setting_webrtc_allow"
            }
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clickable { onSelect(policy) }
                .padding(vertical = BrowserDimensions.Space8)
                .testTag(tag),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            RadioButton(
              selected = selectedPolicy == policy,
              onClick = { onSelect(policy) },
              colors =
                RadioButtonDefaults.colors(
                  selectedColor = BrowserColors.AccentPrimary,
                  unselectedColor = BrowserColors.TextSecondary,
                ),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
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
          }
        }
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

@Composable
fun OpenSourceNoticesDialog(onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("about_licenses_dialog"),
    title = {
      Text(
        text = stringResource(R.string.setting_about_licenses),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Text(
        text = stringResource(R.string.setting_about_licenses_body),
        style = BrowserTypography.Secondary,
        color = BrowserColors.TextSecondary,
        modifier = Modifier.verticalScroll(rememberScrollState()),
      )
    },
    confirmButton = {
      TextButton(onClick = onDismiss) {
        Text(
          text = stringResource(R.string.close),
          style = BrowserTypography.ButtonLabel,
          color = BrowserColors.AccentPrimary,
        )
      }
    },
  )
}
