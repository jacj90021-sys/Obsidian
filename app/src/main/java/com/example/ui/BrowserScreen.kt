package com.example.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.example.engine.security.EffectiveFingerprintConfig
import com.example.engine.security.SiteFingerprintOverride
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.engine.adblock.ProtectionDisableReason
import com.example.ui.components.AddShortcutDialog
import com.example.ui.components.BrowserAddressTopBar
import com.example.ui.components.BrowserBottomBar
import com.example.ui.components.BurnConfirmDialog
import com.example.ui.components.FindInPageBar
import com.example.ui.components.HttpsOnlyWarningDialog
import com.example.ui.components.PrivateIsolationUnsupportedDialog
import com.example.ui.components.SafeBrowsingWarningDialog
import com.example.ui.components.SslWarningDialog
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
  viewModel: BrowserViewModel,
  onNavigateToTabs: () -> Unit,
  onNavigateToBookmarks: () -> Unit,
  onNavigateToHistory: () -> Unit,
  onNavigateToDownloads: () -> Unit,
  onNavigateToSettings: () -> Unit,
  onNavigateToAdBlockSettings: () -> Unit = {},
  onNavigateToDataClearingSettings: () -> Unit = {},
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val activeTab = uiState.activeTab
  val context = LocalContext.current
  val focusManager = LocalFocusManager.current
  val snackbarHostState = remember { SnackbarHostState() }

  var showOverflowMenu by remember { mutableStateOf(false) }
  var showBottomMenuSheet by remember { mutableStateOf(false) }
  var showAddShortcutDialog by remember { mutableStateOf(false) }
  var showBurnConfirmDialog by remember { mutableStateOf(false) }
  var showSiteProtectionDialog by remember { mutableStateOf(false) }

  val voiceSearchLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode == Activity.RESULT_OK) {
        val spoken =
          result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) {
          viewModel.submitAddress(spoken)
        }
      }
    }

  val fileChooserSingleLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      viewModel.deliverFileChooserResult(uri?.let { arrayOf(it) })
    }

  val fileChooserMultiLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      viewModel.deliverFileChooserResult(if (uris.isEmpty()) null else uris.toTypedArray())
    }

  DisposableEffect(viewModel) {
    viewModel.attachFileChooserLauncher { acceptTypes, allowMultiple ->
      val mimeTypes =
        acceptTypes?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.toTypedArray()
          ?: arrayOf("*/*")
      if (allowMultiple) {
        fileChooserMultiLauncher.launch(mimeTypes)
      } else {
        fileChooserSingleLauncher.launch(mimeTypes)
      }
    }
    onDispose {
      viewModel.hideCustomView()
    }
  }

  LaunchedEffect(uiState.statusMessage) {
    val msg = uiState.statusMessage ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(msg)
    viewModel.consumeStatusMessage()
  }

  BackHandler(
    enabled =
      uiState.customView == null &&
        (!activeTab.isHomePage || uiState.isEditingAddress || uiState.findInPageVisible)
  ) {
    val handled = viewModel.goBack()
    if (!handled) {
      focusManager.clearFocus()
    }
  }

  Box(modifier = Modifier.fillMaxSize()) {
  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    topBar = {
      Column(modifier = Modifier.fillMaxWidth().background(BrowserColors.BackgroundPrimary)) {
        Box(modifier = Modifier.fillMaxWidth()) {
          BrowserAddressTopBar(
            addressInput = uiState.addressInput,
            currentUrl = activeTab.url,
            isEditing = uiState.isEditingAddress,
            isLoading = activeTab.isLoading,
            onAddressChange = viewModel::onAddressInputChanged,
            onFocusChange = viewModel::onAddressFocusChanged,
            onSubmit = {
              viewModel.submitAddress()
              focusManager.clearFocus()
            },
            onVoiceSearchClick = {
              val intent =
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                  putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                  )
                  putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.search_or_type_url))
                }
              try {
                voiceSearchLauncher.launch(intent)
              } catch (_: Exception) {
                viewModel.showStatus(context.getString(R.string.voice_search_unavailable))
              }
            },
            onReloadOrStopClick = viewModel::reloadOrStop,
            onBurnClick = { showBurnConfirmDialog = true },
            onOverflowClick = { showOverflowMenu = true },
            isPrivate = activeTab.isPrivate,
          )

          Box(modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp)) {
            DropdownMenu(
              expanded = showOverflowMenu,
              onDismissRequest = { showOverflowMenu = false },
              containerColor = BrowserColors.SurfacePrimary,
            ) {
              DropdownMenuItem(
                text = { Text(stringResource(R.string.open_new_tab), color = BrowserColors.TextPrimary) },
                leadingIcon = {
                  Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, tint = BrowserColors.TextSecondary)
                },
                onClick = {
                  showOverflowMenu = false
                  viewModel.openInNewTab()
                },
              )
              DropdownMenuItem(
                text = {
                  Column {
                    Text(
                      text = stringResource(R.string.open_private_tab),
                      color =
                        if (uiState.canOpenPrivateTab) BrowserColors.TextPrimary
                        else BrowserColors.TextMuted,
                    )
                    if (!uiState.canOpenPrivateTab) {
                      Text(
                        text = stringResource(R.string.private_browsing_unavailable_short),
                        style = BrowserTypography.ShortcutLabel,
                        color = BrowserColors.FlameAccent,
                      )
                    }
                  }
                },
                leadingIcon = {
                  Icon(
                    Icons.Outlined.VisibilityOff,
                    null,
                    tint =
                      if (uiState.canOpenPrivateTab) BrowserColors.AccentPrimary
                      else BrowserColors.IconDisabled,
                  )
                },
                enabled = uiState.canOpenPrivateTab,
                onClick = {
                  showOverflowMenu = false
                  viewModel.openNewPrivateTab()
                },
                modifier = Modifier.testTag("menu_open_private_tab"),
              )
              if (!activeTab.isHomePage) {
                DropdownMenuItem(
                  text = {
                    Text(
                      stringResource(
                        if (uiState.isCurrentPageBookmarked) R.string.remove_bookmark
                        else R.string.bookmark_page
                      ),
                      color = BrowserColors.TextPrimary,
                    )
                  },
                  leadingIcon = {
                    Icon(
                      if (uiState.isCurrentPageBookmarked) Icons.Outlined.BookmarkAdded
                      else Icons.Outlined.BookmarkAdd,
                      null,
                      tint =
                        if (uiState.isCurrentPageBookmarked) BrowserColors.AccentPrimary
                        else BrowserColors.TextSecondary,
                    )
                  },
                  onClick = {
                    showOverflowMenu = false
                    viewModel.toggleBookmarkCurrentPage()
                  },
                )
                DropdownMenuItem(
                  text = {
                    Text(
                      stringResource(
                        if (activeTab.desktopMode) R.string.mobile_site else R.string.desktop_site
                      ),
                      color = BrowserColors.TextPrimary,
                    )
                  },
                  leadingIcon = {
                    Icon(
                      Icons.Outlined.DesktopWindows,
                      null,
                      tint =
                        if (activeTab.desktopMode) BrowserColors.AccentPrimary
                        else BrowserColors.TextSecondary,
                    )
                  },
                  onClick = {
                    showOverflowMenu = false
                    viewModel.toggleDesktopMode()
                  },
                )
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.find_in_page), color = BrowserColors.TextPrimary) },
                  leadingIcon = {
                    Icon(Icons.Outlined.FindInPage, null, tint = BrowserColors.TextSecondary)
                  },
                  onClick = {
                    showOverflowMenu = false
                    viewModel.openFindInPage()
                  },
                )
                DropdownMenuItem(
                  text = { Text(stringResource(R.string.share), color = BrowserColors.TextPrimary) },
                  leadingIcon = {
                    Icon(Icons.Outlined.Share, null, tint = BrowserColors.TextSecondary)
                  },
                  onClick = {
                    showOverflowMenu = false
                    val shareUrl = activeTab.url ?: return@DropdownMenuItem
                    val shareIntent =
                      Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                        putExtra(Intent.EXTRA_TEXT, shareUrl)
                      }
                    context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share)))
                  },
                )
              }
              if (!activeTab.isHomePage && uiState.currentSiteHost != null) {
                val siteStatus = uiState.currentSiteProtection
                DropdownMenuItem(
                  text = {
                    Column {
                      Text(
                        text = stringResource(R.string.adblock_site_protection_menu),
                        color = BrowserColors.TextPrimary,
                      )
                      Text(
                        text =
                          when {
                            !uiState.adBlock.globalEnabled ->
                              "${uiState.currentSiteHost} · ${stringResource(R.string.adblock_status_globally_paused)}"
                            siteStatus.effectiveEnabled ->
                              "${uiState.currentSiteHost} · ${stringResource(R.string.adblock_status_protected)}"
                            else ->
                              "${uiState.currentSiteHost} · ${stringResource(R.string.adblock_status_paused)}"
                          },
                        style = BrowserTypography.ShortcutLabel,
                        color =
                          if (siteStatus.effectiveEnabled) BrowserColors.SecureGreen
                          else BrowserColors.FlameAccent,
                      )
                    }
                  },
                  leadingIcon = {
                    Icon(
                      imageVector =
                        if (siteStatus.effectiveEnabled) Icons.Rounded.Shield
                        else Icons.Outlined.Shield,
                      contentDescription = null,
                      tint =
                        if (siteStatus.effectiveEnabled) BrowserColors.SecureGreen
                        else BrowserColors.FlameAccent,
                    )
                  },
                  onClick = {
                    showOverflowMenu = false
                    showSiteProtectionDialog = true
                  },
                  modifier = Modifier.testTag("menu_site_protection"),
                )
              } else {
                DropdownMenuItem(
                  text = {
                    Text(
                      stringResource(R.string.adblock_protection),
                      color = BrowserColors.TextPrimary,
                    )
                  },
                  leadingIcon = {
                    Icon(
                      imageVector =
                        if (uiState.adBlock.globalEnabled) Icons.Rounded.Shield
                        else Icons.Outlined.Shield,
                      contentDescription = null,
                      tint =
                        if (uiState.adBlock.globalEnabled) BrowserColors.SecureGreen
                        else BrowserColors.FlameAccent,
                    )
                  },
                  onClick = {
                    showOverflowMenu = false
                    onNavigateToAdBlockSettings()
                  },
                  modifier = Modifier.testTag("menu_adblock_settings"),
                )
              }
              DropdownMenuItem(
                text = { Text(stringResource(R.string.downloads), color = BrowserColors.TextPrimary) },
                leadingIcon = {
                  Icon(Icons.Outlined.Download, null, tint = BrowserColors.TextSecondary)
                },
                onClick = {
                  showOverflowMenu = false
                  onNavigateToDownloads()
                },
              )
              DropdownMenuItem(
                text = { Text(stringResource(R.string.settings), color = BrowserColors.TextPrimary) },
                leadingIcon = {
                  Icon(Icons.Outlined.Settings, null, tint = BrowserColors.TextSecondary)
                },
                onClick = {
                  showOverflowMenu = false
                  onNavigateToSettings()
                },
              )
            }
          }
        }

        if (!activeTab.isHomePage && activeTab.isLoading && activeTab.progress in 1..99) {
          LinearProgressIndicator(
            progress = { activeTab.progress / 100f },
            modifier = Modifier.fillMaxWidth().height(BrowserDimensions.ProgressBarHeight),
            color = BrowserColors.AccentPrimary,
            trackColor = BrowserColors.SurfacePrimary,
          )
        }

        if (uiState.findInPageVisible) {
          FindInPageBar(
            query = uiState.findQuery,
            activeMatch = uiState.findActiveMatch,
            totalMatches = uiState.findTotalMatches,
            onQueryChange = viewModel::updateFindQuery,
            onPrevClick = { viewModel.findNext(false) },
            onNextClick = { viewModel.findNext(true) },
            onCloseClick = viewModel::closeFindInPage,
          )
        }
      }
    },
    bottomBar = {
      BrowserBottomBar(
        canGoBack = !activeTab.isHomePage || activeTab.canGoBack,
        canGoForward = !activeTab.isHomePage && activeTab.canGoForward,
        tabCount = uiState.tabs.size,
        onBackClick = {
          focusManager.clearFocus()
          viewModel.goBack()
        },
        onForwardClick = {
          focusManager.clearFocus()
          viewModel.goForward()
        },
        onHomeClick = {
          focusManager.clearFocus()
          viewModel.navigateHome()
        },
        onTabsClick = onNavigateToTabs,
        onMenuClick = { showBottomMenuSheet = true },
      )
    },
  ) { innerPadding ->
    Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      if (activeTab.isHomePage) {
        HomePageContent(
          shortcuts = uiState.shortcuts,
          onShortcutClick = viewModel::loadUrlInActiveTab,
          onOpenInNewTab =
            if (activeTab.isPrivate) viewModel::openNewPrivateTab else viewModel::openInNewTab,
          onDeleteShortcut = viewModel::deleteShortcut,
          onAddShortcutClick = { showAddShortcutDialog = true },
          onBookmarksClick = onNavigateToBookmarks,
          onHistoryClick = onNavigateToHistory,
          isPrivate = activeTab.isPrivate,
        )
      } else {
        val pageErrorMessage = activeTab.errorMessage
        if (pageErrorMessage != null) {
          Surface(
            modifier = Modifier.fillMaxSize().testTag("page_error_overlay"),
            color = BrowserColors.BackgroundPrimary,
          ) {
            Column(
              modifier = Modifier.fillMaxSize().padding(BrowserDimensions.Space32),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Icon(
                imageVector = Icons.Rounded.WifiOff,
                contentDescription = null,
                tint = BrowserColors.TextSecondary,
                modifier = Modifier.size(48.dp),
              )
              Spacer(modifier = Modifier.height(BrowserDimensions.Space16))
              Text(
                text = stringResource(R.string.page_load_error_title),
                style = BrowserTypography.ScreenTitle,
                color = BrowserColors.TextPrimary,
              )
              Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
              Text(
                text = pageErrorMessage,
                style = BrowserTypography.Secondary,
                color = BrowserColors.TextSecondary,
                textAlign = TextAlign.Center,
              )
              Spacer(modifier = Modifier.height(BrowserDimensions.Space24))
              Button(
                onClick = viewModel::reloadOrStop,
                colors =
                  ButtonDefaults.buttonColors(
                    containerColor = BrowserColors.AccentPrimary,
                    contentColor = BrowserColors.BackgroundPrimary,
                  ),
              ) {
                Text(stringResource(R.string.retry), style = BrowserTypography.ButtonLabel)
              }
            }
          }
        } else {
          key(activeTab.id, activeTab.webViewGeneration) {
          AndroidView(
            modifier = Modifier.fillMaxSize().testTag("browser_webview"),
            factory = { ctx ->
              val tabView =
                viewModel.engineController.getOrCreateTabView(
                  context = ctx,
                  tabId = activeTab.id,
                  settings = uiState.settings,
                  desktopMode = activeTab.desktopMode,
                  callbacks = viewModel,
                  isPrivate = activeTab.isPrivate,
                )
              val targetUrl = activeTab.url
              val currentWebUrl = (tabView as? WebView)?.url ?: viewModel.engineController.getCommittedUrl(activeTab.id)
              if (!targetUrl.isNullOrBlank() && currentWebUrl.isNullOrBlank()) {
                viewModel.engineController.loadUrl(activeTab.id, targetUrl)
              }
              tabView
            },
            update = { tabView ->
              viewModel.engineController.applySettings(
                tabId = activeTab.id,
                tabView = tabView,
                settings = uiState.settings,
                desktopMode = activeTab.desktopMode,
              )
            },
          )
          }
        }
      }
    }
  }

  if (showBottomMenuSheet) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
      onDismissRequest = { showBottomMenuSheet = false },
      sheetState = sheetState,
      containerColor = BrowserColors.SurfacePrimary,
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = BrowserDimensions.ScreenHorizontalPadding)
            .padding(bottom = BrowserDimensions.Space20),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space4),
      ) {
        if (!activeTab.isHomePage) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = BrowserDimensions.Space8),
            horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
          ) {
            QuickSheetActionCard(
              icon =
                if (uiState.isCurrentPageBookmarked) Icons.Outlined.BookmarkAdded
                else Icons.Outlined.BookmarkAdd,
              label =
                stringResource(
                  if (uiState.isCurrentPageBookmarked) R.string.bookmarked else R.string.bookmark
                ),
              highlighted = uiState.isCurrentPageBookmarked,
              onClick = {
                showBottomMenuSheet = false
                viewModel.toggleBookmarkCurrentPage()
              },
              modifier = Modifier.weight(1f),
            )
            QuickSheetActionCard(
              icon = Icons.Outlined.DesktopWindows,
              label = stringResource(R.string.desktop),
              highlighted = activeTab.desktopMode,
              onClick = {
                showBottomMenuSheet = false
                viewModel.toggleDesktopMode()
              },
              modifier = Modifier.weight(1f),
            )
            QuickSheetActionCard(
              icon = Icons.Outlined.Share,
              label = stringResource(R.string.share),
              highlighted = false,
              onClick = {
                showBottomMenuSheet = false
                val shareUrl = activeTab.url ?: return@QuickSheetActionCard
                val shareIntent =
                  Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                    putExtra(Intent.EXTRA_TEXT, shareUrl)
                  }
                context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share)))
              },
              modifier = Modifier.weight(1f),
            )
          }
          HorizontalDivider(color = BrowserColors.BorderSubtle)
          Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
        }

        MenuSheetRow(
          icon = Icons.AutoMirrored.Outlined.OpenInNew,
          label = stringResource(R.string.open_new_tab),
          onClick = {
            showBottomMenuSheet = false
            viewModel.openInNewTab()
          },
        )
        MenuSheetRow(
          icon = Icons.Outlined.VisibilityOff,
          label = stringResource(R.string.open_private_tab),
          subtitle =
            if (uiState.canOpenPrivateTab) null
            else stringResource(R.string.private_browsing_unavailable_short),
          tint =
            if (uiState.canOpenPrivateTab) BrowserColors.AccentPrimary
            else BrowserColors.IconDisabled,
          enabled = uiState.canOpenPrivateTab,
          onClick = {
            showBottomMenuSheet = false
            viewModel.openNewPrivateTab()
          },
          modifier = Modifier.testTag("sheet_open_private_tab"),
        )
        if (!activeTab.isHomePage && uiState.currentSiteHost != null) {
          val siteStatus = uiState.currentSiteProtection
          MenuSheetRow(
            icon =
              if (siteStatus.effectiveEnabled) Icons.Rounded.Shield
              else Icons.Outlined.Shield,
            label =
              when {
                !uiState.adBlock.globalEnabled ->
                  "${uiState.currentSiteHost} · ${stringResource(R.string.adblock_status_globally_paused)}"
                siteStatus.effectiveEnabled ->
                  "${uiState.currentSiteHost} · ${stringResource(R.string.adblock_status_protected)}"
                else ->
                  "${uiState.currentSiteHost} · ${stringResource(R.string.adblock_status_paused)}"
              },
            tint =
              if (siteStatus.effectiveEnabled) BrowserColors.SecureGreen
              else BrowserColors.FlameAccent,
            onClick = {
              showBottomMenuSheet = false
              showSiteProtectionDialog = true
            },
            modifier = Modifier.testTag("sheet_site_protection_row"),
          )
        }
        MenuSheetRow(
          icon = Icons.Outlined.Bookmarks,
          label = stringResource(R.string.bookmarks),
          onClick = {
            showBottomMenuSheet = false
            onNavigateToBookmarks()
          },
        )
        MenuSheetRow(
          icon = Icons.Outlined.History,
          label = stringResource(R.string.history),
          onClick = {
            showBottomMenuSheet = false
            onNavigateToHistory()
          },
        )
        MenuSheetRow(
          icon = Icons.Outlined.Download,
          label = stringResource(R.string.downloads),
          onClick = {
            showBottomMenuSheet = false
            onNavigateToDownloads()
          },
        )
        if (!activeTab.isHomePage) {
          MenuSheetRow(
            icon = Icons.Outlined.FindInPage,
            label = stringResource(R.string.find_in_page),
            onClick = {
              showBottomMenuSheet = false
              viewModel.openFindInPage()
            },
          )
        }
        MenuSheetRow(
          icon = Icons.Outlined.Shield,
          label = stringResource(R.string.adblock_protection),
          tint =
            if (uiState.adBlock.globalEnabled) BrowserColors.SecureGreen
            else BrowserColors.FlameAccent,
          onClick = {
            showBottomMenuSheet = false
            onNavigateToAdBlockSettings()
          },
          modifier = Modifier.testTag("sheet_adblock_settings_row"),
        )
        MenuSheetRow(
          icon = Icons.Outlined.LocalFireDepartment,
          label = stringResource(R.string.burn_browsing_data),
          tint = BrowserColors.FlameAccent,
          onClick = {
            showBottomMenuSheet = false
            showBurnConfirmDialog = true
          },
        )
        MenuSheetRow(
          icon = Icons.Outlined.Settings,
          label = stringResource(R.string.settings),
          onClick = {
            showBottomMenuSheet = false
            onNavigateToSettings()
          },
        )
      }
    }
  }

  if (showAddShortcutDialog) {
    AddShortcutDialog(
      onDismiss = { showAddShortcutDialog = false },
      onConfirm = { title, url ->
        viewModel.addShortcut(title, url)
        showAddShortcutDialog = false
      },
    )
  }

  if (showBurnConfirmDialog) {
    BurnConfirmDialog(
      onDismiss = { showBurnConfirmDialog = false },
      onConfirmBurn = {
        showBurnConfirmDialog = false
        viewModel.clearWithConfiguredFireOptions(context)
      },
      selectedCategories = uiState.settings.fireClearCategories,
      hasActiveDownloads = uiState.hasActiveDownloads,
      onOpenDataClearingSettings = onNavigateToDataClearingSettings,
    )
  }

  if (showSiteProtectionDialog && uiState.currentSiteHost != null) {
    val fpPolicy = uiState.currentSiteFingerprintPolicy
    SiteProtectionDialog(
      host = uiState.currentSiteHost!!,
      globalEnabled = uiState.adBlock.globalEnabled,
      effectiveEnabled = uiState.currentSiteProtection.effectiveEnabled,
      disableReason = uiState.currentSiteProtection.reason,
      matchedPolicyHost = uiState.currentSiteProtection.matchedPolicyHost,
      thirdPartyCookiesAllowed = uiState.currentSiteThirdPartyCookiesAllowed,
      fingerprintOverride = fpPolicy.overrideMode,
      effectiveFingerprintConfig = fpPolicy.effectiveConfig,
      onToggleSiteProtection = {
        showSiteProtectionDialog = false
        viewModel.toggleCurrentSiteProtection()
      },
      onToggleThirdPartyCookies = {
        viewModel.toggleCurrentSiteThirdPartyCookies()
      },
      onSelectFingerprintOverride = { override ->
        viewModel.setCurrentSiteFingerprintOverride(override)
      },
      onOpenAdBlockSettings = {
        showSiteProtectionDialog = false
        onNavigateToAdBlockSettings()
      },
      onDismiss = { showSiteProtectionDialog = false },
    )
  }

  uiState.activeSslWarning?.let { sslWarning ->
    SslWarningDialog(
      info = sslWarning,
      onGoBackToSafety = { viewModel.dismissSslWarningGoBack(sslWarning.tabId) },
      onProceedUnsafe = { viewModel.confirmSslWarningProceedUnsafe(sslWarning.tabId) },
    )
  }

  uiState.activeHttpsOnlyWarning?.let { httpsWarning ->
    HttpsOnlyWarningDialog(
      warning = httpsWarning,
      onGoBack = { viewModel.dismissHttpsOnlyWarningGoBack(httpsWarning.tabId) },
      onContinueOverHttp = { viewModel.confirmHttpsOnlyWarningProceedHttp(httpsWarning.tabId) },
    )
  }

  uiState.activeSafeBrowsingWarning?.let { safeBrowsingWarning ->
    SafeBrowsingWarningDialog(
      warning = safeBrowsingWarning,
      onBackToSafety = {
        viewModel.dismissSafeBrowsingWarningBackToSafety(safeBrowsingWarning.tabId)
      },
      onProceedUnsafe = {
        viewModel.confirmSafeBrowsingWarningProceedUnsafe(safeBrowsingWarning.tabId)
      },
    )
  }

  if (uiState.privateUnsupportedDialogVisible) {
    PrivateIsolationUnsupportedDialog(onDismiss = viewModel::dismissPrivateUnsupportedDialog)
  }

  val customView = uiState.customView
  if (customView != null) {
    BackHandler(enabled = true) {
      viewModel.hideCustomView()
    }
    key(customView) {
      DisposableEffect(customView) {
        val window = context.findActivity()?.window
        val insetsController = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insetsController?.apply {
          systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
          hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
          insetsController?.show(WindowInsetsCompat.Type.systemBars())
          (customView.parent as? ViewGroup)?.removeView(customView)
        }
      }
      val overlayInteraction = remember { MutableInteractionSource() }
      Box(
        modifier =
          Modifier.fillMaxSize()
            .zIndex(100f)
            .background(androidx.compose.ui.graphics.Color.Black)
            .clickable(interactionSource = overlayInteraction, indication = null) {}
            .testTag("fullscreen_custom_view_container"),
        contentAlignment = Alignment.Center,
      ) {
        AndroidView(
          modifier = Modifier.fillMaxSize().testTag("fullscreen_custom_view"),
          factory = { _ ->
            (customView.parent as? ViewGroup)?.removeView(customView)
            customView
          },
          onRelease = { view ->
            (view.parent as? ViewGroup)?.removeView(view)
          },
        )
      }
    }
  }
  }
}

private tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

@Composable
private fun QuickSheetActionCard(
  icon: ImageVector,
  label: String,
  highlighted: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    modifier = modifier.height(68.dp),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = if (highlighted) BrowserColors.AccentContainer else BrowserColors.SurfaceElevated,
    border =
      BorderStroke(
        BrowserDimensions.BorderWidth,
        if (highlighted) BrowserColors.AccentPrimary else BrowserColors.BorderSubtle,
      ),
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = if (highlighted) BrowserColors.AccentPrimary else BrowserColors.IconActive,
        modifier = Modifier.size(22.dp),
      )
      Spacer(modifier = Modifier.height(BrowserDimensions.Space4))
      Text(
        text = label,
        style = BrowserTypography.ShortcutLabel,
        color = BrowserColors.TextPrimary,
        maxLines = 1,
      )
    }
  }
}

@Composable
private fun MenuSheetRow(
  icon: ImageVector,
  label: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  enabled: Boolean = true,
  tint: androidx.compose.ui.graphics.Color = BrowserColors.IconActive,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .height(if (subtitle != null) 56.dp else 48.dp)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = BrowserDimensions.Space8),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    Spacer(modifier = Modifier.width(BrowserDimensions.Space16))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = label,
        style = BrowserTypography.Body,
        color = if (enabled) BrowserColors.TextPrimary else BrowserColors.TextMuted,
      )
      if (subtitle != null) {
        Text(
          text = subtitle,
          style = BrowserTypography.ShortcutLabel,
          color = BrowserColors.FlameAccent,
        )
      }
    }
  }
}

@Composable
private fun SiteProtectionDialog(
  host: String,
  globalEnabled: Boolean,
  effectiveEnabled: Boolean,
  disableReason: ProtectionDisableReason,
  matchedPolicyHost: String?,
  thirdPartyCookiesAllowed: Boolean,
  fingerprintOverride: SiteFingerprintOverride,
  effectiveFingerprintConfig: EffectiveFingerprintConfig,
  onToggleSiteProtection: () -> Unit,
  onToggleThirdPartyCookies: () -> Unit,
  onSelectFingerprintOverride: (SiteFingerprintOverride) -> Unit,
  onOpenAdBlockSettings: () -> Unit,
  onDismiss: () -> Unit,
) {
  val statusText =
    when {
      !globalEnabled -> stringResource(R.string.adblock_status_globally_paused)
      effectiveEnabled -> stringResource(R.string.adblock_status_protected)
      else -> stringResource(R.string.adblock_status_paused)
    }
  val statusColor = if (effectiveEnabled) BrowserColors.SecureGreen else BrowserColors.FlameAccent

  val enabledSurfaceCount =
    listOf(
      effectiveFingerprintConfig.canvas,
      effectiveFingerprintConfig.webGl,
      effectiveFingerprintConfig.audio,
      effectiveFingerprintConfig.fonts,
      effectiveFingerprintConfig.navigatorDevice,
    ).count { it }
  val fpStatusDescription =
    when {
      !effectiveFingerprintConfig.isAnyEnabled -> stringResource(R.string.site_fp_status_disabled)
      effectiveFingerprintConfig.strictMode -> stringResource(R.string.site_fp_status_strict)
      enabledSurfaceCount == 5 -> stringResource(R.string.site_fp_status_standard)
      else -> stringResource(R.string.site_fp_status_custom, enabledSurfaceCount)
    }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    icon = {
      Icon(
        imageVector = if (effectiveEnabled) Icons.Rounded.Shield else Icons.Outlined.Shield,
        contentDescription = null,
        tint = statusColor,
        modifier = Modifier.size(30.dp),
      )
    },
    title = {
      Text(
        text = host,
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
        textAlign = TextAlign.Center,
      )
    },
    text = {
      Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
      ) {
        StatusBadge(
          text = statusText,
          color = statusColor,
          modifier = Modifier.testTag("site_protection_dialog_status"),
        )
        Text(
          text =
            when {
              !globalEnabled ->
                "Global AdBlock protection is paused across all websites. Resume global protection in AdBlock settings to re-enable blocking."
              disableReason == ProtectionDisableReason.SITE_EXCEPTION && matchedPolicyHost != null ->
                "AdBlock network and cosmetic filtering are paused for $matchedPolicyHost and its subdomains."
              else ->
                "AdBlock is filtering matching ads/trackers and hiding promotional page elements on $host."
            },
          style = BrowserTypography.Secondary,
          color = BrowserColors.TextSecondary,
        )
        HorizontalDivider(color = BrowserColors.BorderSubtle)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.third_party_cookies_title),
              style = BrowserTypography.Body,
              color = BrowserColors.TextPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
              text = if (thirdPartyCookiesAllowed) stringResource(R.string.third_party_cookies_allowed) else stringResource(R.string.third_party_cookies_blocked),
              style = BrowserTypography.Secondary,
              color = if (thirdPartyCookiesAllowed) BrowserColors.SecureGreen else BrowserColors.TextSecondary,
            )
          }
          Switch(
            checked = thirdPartyCookiesAllowed,
            onCheckedChange = { onToggleThirdPartyCookies() },
            modifier = Modifier.testTag("third_party_cookies_switch"),
          )
        }
        HorizontalDivider(color = BrowserColors.BorderSubtle)
        Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8)) {
          Text(
            text = stringResource(R.string.site_fp_title),
            style = BrowserTypography.Body,
            color = BrowserColors.TextPrimary,
          )
          Text(
            text = fpStatusDescription,
            style = BrowserTypography.Secondary,
            color =
              if (effectiveFingerprintConfig.isAnyEnabled) BrowserColors.SecureGreen
              else BrowserColors.FlameAccent,
            modifier = Modifier.testTag("site_fp_status_text"),
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
          ) {
            SiteFpModeChip(
              label = stringResource(R.string.site_fp_mode_default),
              selected = fingerprintOverride == SiteFingerprintOverride.DEFAULT,
              onClick = { onSelectFingerprintOverride(SiteFingerprintOverride.DEFAULT) },
              modifier = Modifier.weight(1f).testTag("site_fp_mode_default"),
            )
            SiteFpModeChip(
              label = stringResource(R.string.site_fp_mode_strict),
              selected = fingerprintOverride == SiteFingerprintOverride.STRICT,
              onClick = { onSelectFingerprintOverride(SiteFingerprintOverride.STRICT) },
              modifier = Modifier.weight(1f).testTag("site_fp_mode_strict"),
            )
            SiteFpModeChip(
              label = stringResource(R.string.site_fp_mode_off),
              selected = fingerprintOverride == SiteFingerprintOverride.DISABLED,
              onClick = { onSelectFingerprintOverride(SiteFingerprintOverride.DISABLED) },
              modifier = Modifier.weight(1f).testTag("site_fp_mode_off"),
            )
          }
        }
      }
    },
    confirmButton = {
      if (globalEnabled) {
        Button(
          onClick = onToggleSiteProtection,
          colors =
            ButtonDefaults.buttonColors(
              containerColor =
                if (effectiveEnabled) BrowserColors.FlameAccent else BrowserColors.AccentPrimary,
              contentColor = BrowserColors.BackgroundPrimary,
            ),
          modifier = Modifier.testTag("site_protection_toggle_button"),
        ) {
          Text(
            text =
              stringResource(
                if (effectiveEnabled) R.string.adblock_pause_for_site
                else R.string.adblock_restore_for_site
              ),
            style = BrowserTypography.ButtonLabel,
          )
        }
      } else {
        Button(
          onClick = onOpenAdBlockSettings,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = BrowserColors.AccentPrimary,
              contentColor = BrowserColors.BackgroundPrimary,
            ),
          modifier = Modifier.testTag("site_protection_open_settings_button"),
        ) {
          Text(stringResource(R.string.adblock_protection), style = BrowserTypography.ButtonLabel)
        }
      }
    },
    dismissButton = {
      Row {
        if (globalEnabled) {
          TextButton(
            onClick = onOpenAdBlockSettings,
            modifier = Modifier.testTag("site_protection_open_settings_button"),
          ) {
            Text(
              text = stringResource(R.string.settings),
              style = BrowserTypography.ButtonLabel,
              color = BrowserColors.AccentPrimary,
            )
          }
        }
        TextButton(onClick = onDismiss) {
          Text(
            text = stringResource(R.string.cancel),
            style = BrowserTypography.ButtonLabel,
            color = BrowserColors.TextSecondary,
          )
        }
      }
    },
  )
}

@Composable
private fun SiteFpModeChip(
  label: String,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    onClick = onClick,
    shape = RoundedCornerShape(BrowserDimensions.ChipRadius),
    color = if (selected) BrowserColors.AccentContainer else BrowserColors.SurfaceElevated,
    border =
      BorderStroke(
        BrowserDimensions.BorderWidth,
        if (selected) BrowserColors.AccentPrimary else BrowserColors.BorderSubtle,
      ),
    modifier = modifier.minimumInteractiveComponentSize(),
  ) {
    Box(
      modifier = Modifier.fillMaxWidth().padding(vertical = BrowserDimensions.Space12, horizontal = BrowserDimensions.Space4),
      contentAlignment = Alignment.Center,
    ) {
      Text(
        text = label,
        style = BrowserTypography.Secondary,
        color = if (selected) BrowserColors.AccentPrimary else BrowserColors.TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
