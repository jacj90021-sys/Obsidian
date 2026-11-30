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
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.BookmarkEntity
import com.example.ui.components.BrowserTopHeader
import com.example.ui.components.EmptyStateView
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun BookmarksScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  var showAddDialog by remember { mutableStateOf(false) }

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      BrowserTopHeader(
        title = stringResource(R.string.bookmarks),
        onBackClick = onNavigateBack,
        actionIcon = Icons.Rounded.Add,
        actionContentDescription = stringResource(R.string.cd_add_bookmark),
        onActionClick = { showAddDialog = true },
      )
    },
  ) { innerPadding ->
    if (uiState.bookmarks.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize().padding(innerPadding),
        contentAlignment = Alignment.Center,
      ) {
        EmptyStateView(
          icon = Icons.Outlined.Bookmarks,
          title = stringResource(R.string.no_bookmarks_title),
          subtitle = stringResource(R.string.no_bookmarks_subtitle),
        )
      }
    } else {
      LazyColumn(
        modifier = Modifier.fillMaxSize().padding(innerPadding).testTag("bookmarks_list"),
        contentPadding = PaddingValues(BrowserDimensions.ScreenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
      ) {
        items(items = uiState.bookmarks, key = { it.id }) { bookmark ->
          BookmarkRow(
            bookmark = bookmark,
            onClick = {
              viewModel.loadUrlInActiveTab(bookmark.url)
              onNavigateBack()
            },
            onDelete = { viewModel.deleteBookmark(bookmark.id) },
          )
        }
      }
    }
  }

  if (showAddDialog) {
    AddBookmarkDialog(
      initialTitle = if (uiState.activeTab.isHomePage) "" else uiState.activeTab.title,
      initialUrl = uiState.activeTab.url ?: "",
      onDismiss = { showAddDialog = false },
      onSave = { title, url ->
        viewModel.addBookmark(title, url)
        showAddDialog = false
      },
    )
  }
}

@Composable
private fun BookmarkRow(
  bookmark: BookmarkEntity,
  onClick: () -> Unit,
  onDelete: () -> Unit,
) {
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
        imageVector = Icons.Outlined.BookmarkBorder,
        contentDescription = null,
        tint = BrowserColors.AccentPrimary,
        modifier = Modifier.size(22.dp),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space12))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = bookmark.title,
          style = BrowserTypography.Body,
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
          text = bookmark.url,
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
          imageVector = Icons.Outlined.DeleteOutline,
          contentDescription = stringResource(R.string.remove),
          tint = BrowserColors.TextSecondary,
        )
      }
    }
  }
}

@Composable
private fun AddBookmarkDialog(
  initialTitle: String,
  initialUrl: String,
  onDismiss: () -> Unit,
  onSave: (String, String) -> Unit,
) {
  var title by remember { mutableStateOf(initialTitle) }
  var url by remember { mutableStateOf(initialUrl) }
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
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    title = {
      Text(
        text = stringResource(R.string.add_bookmark_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12)) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          label = { Text(stringResource(R.string.shortcut_name_label)) },
          singleLine = true,
          colors = fieldColors,
          modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
          value = url,
          onValueChange = { url = it },
          label = { Text(stringResource(R.string.shortcut_url_label)) },
          singleLine = true,
          colors = fieldColors,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onSave(title, url) },
        enabled = url.isNotBlank(),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
      ) {
        Text(stringResource(R.string.save), style = BrowserTypography.ButtonLabel)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text(
          stringResource(R.string.cancel),
          style = BrowserTypography.ButtonLabel,
          color = BrowserColors.TextSecondary,
        )
      }
    },
  )
}
