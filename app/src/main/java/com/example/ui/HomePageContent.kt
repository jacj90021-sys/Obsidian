package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ShortcutEntity
import com.example.ui.components.HorizontalNavStrip
import com.example.ui.components.ShortcutTile
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun HomePageContent(
  shortcuts: List<ShortcutEntity>,
  onShortcutClick: (String) -> Unit,
  onOpenInNewTab: (String) -> Unit,
  onDeleteShortcut: (Long) -> Unit,
  onAddShortcutClick: () -> Unit,
  onBookmarksClick: () -> Unit,
  onHistoryClick: () -> Unit,
  modifier: Modifier = Modifier,
  isPrivate: Boolean = false,
) {
  var selectedShortcutForOptions by remember { mutableStateOf<ShortcutEntity?>(null) }

  Box(
    modifier = modifier.fillMaxSize().background(BrowserColors.BackgroundPrimary),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier.fillMaxSize().widthIn(max = 560.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      HorizontalNavStrip(
        onBookmarksClick = onBookmarksClick,
        onHistoryClick = onHistoryClick,
        onAddShortcutClick = onAddShortcutClick,
      )

      if (isPrivate) {
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .padding(
                horizontal = BrowserDimensions.ScreenHorizontalPadding,
                vertical = BrowserDimensions.Space8,
              )
              .testTag("private_home_info_card"),
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfaceElevated,
          border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.AccentPrimary.copy(alpha = 0.65f)),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
            verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space4),
          ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(
                imageVector = Icons.Outlined.VisibilityOff,
                contentDescription = null,
                tint = BrowserColors.AccentPrimary,
                modifier = Modifier.size(18.dp),
              )
              Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
              Text(
                text = stringResource(R.string.private_session_title),
                style = BrowserTypography.SectionTitle,
                color = BrowserColors.AccentPrimary,
              )
            }
            Text(
              text = stringResource(R.string.private_session_lifetime_desc),
              style = BrowserTypography.Secondary,
              color = BrowserColors.TextPrimary,
            )
            Text(
              text = stringResource(R.string.private_session_network_disclaimer),
              style = BrowserTypography.ShortcutLabel,
              color = BrowserColors.TextSecondary,
            )
          }
        }
      } else {
        Spacer(modifier = Modifier.height(BrowserDimensions.Space16))
      }

      LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        modifier = Modifier.fillMaxWidth().weight(1f).testTag("shortcut_grid"),
        contentPadding =
          PaddingValues(
            horizontal = BrowserDimensions.ScreenHorizontalPadding,
            vertical = BrowserDimensions.Space12,
          ),
        horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space20),
      ) {
        itemsIndexed(
          items = shortcuts,
          key = { index, item ->
            if (item.id != 0L) item.id else "shortcut_${item.brandKey}_$index"
          },
        ) { _, shortcut ->
          ShortcutTile(
            title = shortcut.title,
            brandKey = shortcut.brandKey,
            url = shortcut.url,
            onClick = { onShortcutClick(shortcut.url) },
            onLongClick = { selectedShortcutForOptions = shortcut },
            modifier = Modifier.testTag("shortcut_tile_${shortcut.brandKey}_${shortcut.id}"),
          )
        }
        item(key = "add_tile") {
          ShortcutTile(
            title = stringResource(R.string.add),
            brandKey = "add",
            onClick = onAddShortcutClick,
            modifier = Modifier.testTag("shortcut_tile_add"),
          )
        }
      }
    }
  }

  selectedShortcutForOptions?.let { shortcut ->
    AlertDialog(
      onDismissRequest = { selectedShortcutForOptions = null },
      containerColor = BrowserColors.SurfacePrimary,
      title = {
        Text(
          text = shortcut.title,
          style = BrowserTypography.ScreenTitle,
          color = BrowserColors.TextPrimary,
        )
      },
      text = {
        Text(
          text = shortcut.url,
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
      },
      confirmButton = {
        Button(
          onClick = {
            onOpenInNewTab(shortcut.url)
            selectedShortcutForOptions = null
          },
          colors =
            ButtonDefaults.buttonColors(
              containerColor = BrowserColors.AccentPrimary,
              contentColor = BrowserColors.BackgroundPrimary,
            ),
        ) {
          Text(stringResource(R.string.open_in_new_tab), style = BrowserTypography.ButtonLabel)
        }
      },
      dismissButton = {
        TextButton(
          onClick = {
            onDeleteShortcut(shortcut.id)
            selectedShortcutForOptions = null
          }
        ) {
          Text(
            text = stringResource(R.string.remove),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.DangerRed,
          )
        }
      },
    )
  }
}
