package com.example.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import com.example.engine.security.EffectiveFingerprintConfig
import com.example.engine.security.SiteFingerprintOverride
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkAdded
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FindInPage
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tab
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.BrowserSettings
import com.example.engine.BrowserEngineController
import com.example.engine.WebViewCallbacks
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
  var addShortcutInitialTitle by remember { mutableStateOf("") }
  var addShortcutInitialUrl by remember { mutableStateOf("") }
  var showBurnConfirmDialog by remember { mutableStateOf(false) }
  var showSiteProtectionDialog by remember { mutableStateOf(false) }
  val comingSoonText = stringResource(R.string.coming_soon)
  val showComingSoonToast: () -> Unit = {
    Toast.makeText(context, comingSoonText, Toast.LENGTH_SHORT).show()
  }
  val openAddShortcutForCurrentContext: () -> Unit = {
    if (!activeTab.isHomePage && !activeTab.url.isNullOrBlank()) {
      addShortcutInitialTitle = activeTab.title
      addShortcutInitialUrl = activeTab.url.orEmpty()
    } else {
      addShortcutInitialTitle = ""
      addShortcutInitialUrl = ""
    }
    showAddShortcutDialog = true
  }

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

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
  val screenMaxHeight = maxHeight
  val screenMaxWidth = maxWidth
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
            onOverflowClick = {
              showBottomMenuSheet = false
              showOverflowMenu = true
            },
            isPrivate = activeTab.isPrivate,
          )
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
        onMenuClick = {
          showOverflowMenu = false
          showBottomMenuSheet = true
        },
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
          onAddShortcutClick = {
            addShortcutInitialTitle = ""
            addShortcutInitialUrl = ""
            showAddShortcutDialog = true
          },
          onBookmarksClick = onNavigateToBookmarks,
          onHistoryClick = onNavigateToHistory,
          isPrivate = activeTab.isPrivate,
          hasLoadedShortcuts = uiState.hasLoadedShortcuts,
          currentPage = uiState.settings.homeShortcutPage,
          onPageChanged = viewModel::setHomeShortcutPage,
          onEditShortcut = viewModel::editShortcut,
          onMoveShortcut = viewModel::moveShortcut,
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
          BrowserWebViewPane(
            tabId = activeTab.id,
            targetUrl = activeTab.url,
            webViewGeneration = activeTab.webViewGeneration,
            desktopMode = activeTab.desktopMode,
            isPrivate = activeTab.isPrivate,
            settings = uiState.settings,
            engineController = viewModel.engineController,
            callbacks = viewModel,
          )
        }
      }
    }
  }

  BrowserOverflowMenuPopup(
    visible = showOverflowMenu,
    screenMaxWidth = screenMaxWidth,
    screenMaxHeight = screenMaxHeight,
    canGoBack = !activeTab.isHomePage || activeTab.canGoBack,
    canGoForward = !activeTab.isHomePage && activeTab.canGoForward,
    isHomePage = activeTab.isHomePage,
    isLoading = activeTab.isLoading,
    isBookmarked = uiState.isCurrentPageBookmarked,
    canOpenPrivateTab = uiState.canOpenPrivateTab,
    isDesktopMode = activeTab.desktopMode,
    currentSiteHost = uiState.currentSiteHost,
    adBlockGlobalEnabled = uiState.adBlock.globalEnabled,
    siteProtectionEnabled = uiState.currentSiteProtection.effectiveEnabled,
    onDismiss = { showOverflowMenu = false },
    onBackClick = {
      showOverflowMenu = false
      viewModel.goBack()
    },
    onForwardClick = {
      showOverflowMenu = false
      viewModel.goForward()
    },
    onBookmarkClick = {
      showOverflowMenu = false
      viewModel.toggleBookmarkCurrentPage()
    },
    onDownloadToolbarClick = {
      showOverflowMenu = false
      onNavigateToDownloads()
    },
    onReloadClick = {
      showOverflowMenu = false
      viewModel.reloadOrStop()
    },
    onNewTabClick = {
      showOverflowMenu = false
      viewModel.openInNewTab()
    },
    onNewIncognitoTabClick = {
      showOverflowMenu = false
      viewModel.openNewPrivateTab()
    },
    onMoveTabToGroupClick = {
      showOverflowMenu = false
      showComingSoonToast()
    },
    onHistoryClick = {
      showOverflowMenu = false
      onNavigateToHistory()
    },
    onDeleteBrowsingDataClick = {
      showOverflowMenu = false
      onNavigateToDataClearingSettings()
    },
    onSiteControlsClick = {
      showOverflowMenu = false
      if (!activeTab.isHomePage && uiState.currentSiteHost != null) {
        showSiteProtectionDialog = true
      } else {
        onNavigateToAdBlockSettings()
      }
    },
    onDownloadsClick = {
      showOverflowMenu = false
      onNavigateToDownloads()
    },
    onBookmarksClick = {
      showOverflowMenu = false
      onNavigateToBookmarks()
    },
    onRecentTabsClick = {
      showOverflowMenu = false
      showComingSoonToast()
    },
    onZoomClick = {
      showOverflowMenu = false
      showComingSoonToast()
    },
    onShareClick = {
      showOverflowMenu = false
      val shareUrl = activeTab.url
      if (!activeTab.isHomePage && !shareUrl.isNullOrBlank()) {
        val shareIntent =
          Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
            putExtra(Intent.EXTRA_TEXT, shareUrl)
          }
        context.startActivity(Intent.createChooser(shareIntent, context.getString(R.string.share)))
      } else {
        showComingSoonToast()
      }
    },
    onFindInPageClick = {
      showOverflowMenu = false
      if (!activeTab.isHomePage) {
        viewModel.openFindInPage()
      } else {
        showComingSoonToast()
      }
    },
    onTranslateClick = {
      showOverflowMenu = false
      showComingSoonToast()
    },
    onReadingModeClick = {
      showOverflowMenu = false
      showComingSoonToast()
    },
    onInstallShortcutClick = {
      showOverflowMenu = false
      openAddShortcutForCurrentContext()
    },
    onDesktopSiteToggle = {
      showOverflowMenu = false
      viewModel.toggleDesktopMode()
    },
    onSettingsClick = {
      showOverflowMenu = false
      onNavigateToSettings()
    },
    onHelpFeedbackClick = {
      showOverflowMenu = false
      showComingSoonToast()
    },
  )

  BrowserToolsBottomSheet(
    visible = showBottomMenuSheet,
    screenMaxHeight = screenMaxHeight,
    isDesktopMode = activeTab.desktopMode,
    onDismiss = { showBottomMenuSheet = false },
    onStoreClick = showComingSoonToast,
    onAddExtensionClick = showComingSoonToast,
    onFindClick = {
      showBottomMenuSheet = false
      if (!activeTab.isHomePage) {
        viewModel.openFindInPage()
      } else {
        showComingSoonToast()
      }
    },
    onTranslateClick = {
      showBottomMenuSheet = false
      showComingSoonToast()
    },
    onAddHomeClick = {
      showBottomMenuSheet = false
      openAddShortcutForCurrentContext()
    },
    onNewTabClick = {
      showBottomMenuSheet = false
      viewModel.openInNewTab()
    },
    onDesktopSiteClick = {
      showBottomMenuSheet = false
      viewModel.toggleDesktopMode()
    },
    onAutoPlayClick = {
      showBottomMenuSheet = false
      showComingSoonToast()
    },
    onZoomClick = {
      showBottomMenuSheet = false
      showComingSoonToast()
    },
    onInspectClick = {
      showBottomMenuSheet = false
      showComingSoonToast()
    },
  )

  if (showAddShortcutDialog) {
    AddShortcutDialog(
      onDismiss = { showAddShortcutDialog = false },
      onConfirm = { title, url ->
        viewModel.addShortcut(title, url)
        showAddShortcutDialog = false
      },
      initialTitle = addShortcutInitialTitle,
      initialUrl = addShortcutInitialUrl,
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

@Composable
private fun BrowserWebViewPane(
  tabId: String,
  targetUrl: String?,
  webViewGeneration: Int,
  desktopMode: Boolean,
  isPrivate: Boolean,
  settings: BrowserSettings,
  engineController: BrowserEngineController,
  callbacks: WebViewCallbacks,
) {
  key(tabId, webViewGeneration) {
    var lastAppliedConfig by remember {
      mutableStateOf<Triple<String, BrowserSettings, Boolean>?>(null)
    }
    AndroidView(
      modifier = Modifier.fillMaxSize().testTag("browser_webview"),
      factory = { ctx ->
        val tabView =
          engineController.getOrCreateTabView(
            context = ctx,
            tabId = tabId,
            settings = settings,
            desktopMode = desktopMode,
            callbacks = callbacks,
            isPrivate = isPrivate,
          )
        lastAppliedConfig = Triple(tabId, settings, desktopMode)
        val currentWebUrl =
          (tabView as? WebView)?.url ?: engineController.getCommittedUrl(tabId)
        if (!targetUrl.isNullOrBlank() && currentWebUrl.isNullOrBlank()) {
          engineController.loadUrl(tabId, targetUrl)
        }
        tabView
      },
      update = { tabView ->
        val currentConfig = Triple(tabId, settings, desktopMode)
        if (lastAppliedConfig != currentConfig) {
          lastAppliedConfig = currentConfig
          engineController.applySettings(
            tabId = tabId,
            tabView = tabView,
            settings = settings,
            desktopMode = desktopMode,
          )
        }
      },
    )
  }
}

private tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

@Composable
private fun BrowserOverflowMenuPopup(
  visible: Boolean,
  screenMaxWidth: Dp,
  screenMaxHeight: Dp,
  canGoBack: Boolean,
  canGoForward: Boolean,
  isHomePage: Boolean,
  isLoading: Boolean,
  isBookmarked: Boolean,
  canOpenPrivateTab: Boolean,
  isDesktopMode: Boolean,
  currentSiteHost: String?,
  adBlockGlobalEnabled: Boolean,
  siteProtectionEnabled: Boolean,
  onDismiss: () -> Unit,
  onBackClick: () -> Unit,
  onForwardClick: () -> Unit,
  onBookmarkClick: () -> Unit,
  onDownloadToolbarClick: () -> Unit,
  onReloadClick: () -> Unit,
  onNewTabClick: () -> Unit,
  onNewIncognitoTabClick: () -> Unit,
  onMoveTabToGroupClick: () -> Unit,
  onHistoryClick: () -> Unit,
  onDeleteBrowsingDataClick: () -> Unit,
  onSiteControlsClick: () -> Unit,
  onDownloadsClick: () -> Unit,
  onBookmarksClick: () -> Unit,
  onRecentTabsClick: () -> Unit,
  onZoomClick: () -> Unit,
  onShareClick: () -> Unit,
  onFindInPageClick: () -> Unit,
  onTranslateClick: () -> Unit,
  onReadingModeClick: () -> Unit,
  onInstallShortcutClick: () -> Unit,
  onDesktopSiteToggle: () -> Unit,
  onSettingsClick: () -> Unit,
  onHelpFeedbackClick: () -> Unit,
) {
  var isMounted by remember { mutableStateOf(visible) }
  if (visible && !isMounted) {
    isMounted = true
  }
  val animProgress = remember { Animatable(if (visible) 1f else 0f) }

  LaunchedEffect(visible) {
    if (visible) {
      isMounted = true
      animProgress.animateTo(
        targetValue = 1f,
        animationSpec =
          tween(durationMillis = 165, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)),
      )
    } else if (isMounted) {
      animProgress.animateTo(
        targetValue = 0f,
        animationSpec = tween(durationMillis = 110, easing = FastOutLinearInEasing),
      )
      isMounted = false
    }
  }

  if (!isMounted) return

  val density = LocalDensity.current
  val statusBarTopPx = WindowInsets.statusBars.getTop(density)
  val anchorOffsetYPx = statusBarTopPx + with(density) { 48.dp.roundToPx() }
  val menuWidth = 276.dp.coerceAtMost((screenMaxWidth - 16.dp).coerceAtLeast(220.dp))
  val menuMaxHeight = (screenMaxHeight * 0.80f).coerceAtLeast(240.dp)
  val hasActiveSiteControls = !isHomePage && currentSiteHost != null

  val popupPositionProvider =
    remember(anchorOffsetYPx) {
      object : PopupPositionProvider {
        override fun calculatePosition(
          anchorBounds: IntRect,
          windowSize: IntSize,
          layoutDirection: LayoutDirection,
          popupContentSize: IntSize,
        ): IntOffset {
          val x =
            if (layoutDirection == LayoutDirection.Ltr) {
              (windowSize.width - popupContentSize.width).coerceAtLeast(0)
            } else {
              0
            }
          val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
          val y = (anchorBounds.top + anchorOffsetYPx).coerceIn(0, maxY)
          return IntOffset(x, y)
        }
      }
    }

  Popup(
    popupPositionProvider = popupPositionProvider,
    onDismissRequest = {
      if (visible) {
        onDismiss()
      }
    },
    properties =
      PopupProperties(
        focusable = visible,
        dismissOnBackPress = visible,
        dismissOnClickOutside = visible,
        clippingEnabled = true,
      ),
  ) {
    val menuContainerColor =
      if (BrowserColors.isDark) BrowserColors.SurfacePrimary else BrowserColors.BackgroundPrimary

    // Transparent padding preserves room for the 12.dp drop shadow inside the PopupWindow bounds
    Box(
      modifier =
        Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 16.dp)
    ) {
      Surface(
        shape = RoundedCornerShape(28.dp),
        color = menuContainerColor,
        shadowElevation = 12.dp,
        tonalElevation = 0.dp,
        border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        modifier =
          Modifier.width(menuWidth)
            .heightIn(max = menuMaxHeight)
            .graphicsLayer {
              val p = animProgress.value
              val scale = 0.92f + (0.08f * p)
              scaleX = scale
              scaleY = scale
              translationY = -8.dp.toPx() * (1f - p)
              alpha = (p * 1.4f).coerceIn(0f, 1f)
              transformOrigin = TransformOrigin(1f, 0f)
            }
            .testTag("overflow_menu_popup"),
      ) {
      Column(modifier = Modifier.fillMaxWidth()) {
        // Sticky top action row: 5 round buttons
        Row(
          modifier =
            Modifier.fillMaxWidth()
              .padding(horizontal = 12.dp, vertical = 8.dp)
              .testTag("overflow_menu_action_row"),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
        ) {
          OverflowActionCircleButton(
            icon = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.cd_back),
            enabled = canGoBack,
            onClick = onBackClick,
            modifier = Modifier.testTag("menu_action_back"),
          )
          OverflowActionCircleButton(
            icon = Icons.AutoMirrored.Rounded.ArrowForward,
            contentDescription = stringResource(R.string.cd_forward),
            enabled = canGoForward,
            onClick = onForwardClick,
            modifier = Modifier.testTag("menu_action_forward"),
          )
          OverflowActionCircleButton(
            icon =
              if (isBookmarked) Icons.Outlined.BookmarkAdded
              else Icons.Outlined.BookmarkAdd,
            contentDescription =
              stringResource(
                if (isBookmarked) R.string.remove_bookmark else R.string.bookmark_page
              ),
            enabled = !isHomePage,
            highlighted = isBookmarked,
            onClick = onBookmarkClick,
            modifier = Modifier.testTag("menu_action_bookmark"),
          )
          OverflowActionCircleButton(
            icon = Icons.Outlined.Download,
            contentDescription = stringResource(R.string.downloads),
            enabled = true,
            onClick = onDownloadToolbarClick,
            modifier = Modifier.testTag("menu_action_download"),
          )
          OverflowActionCircleButton(
            icon = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
            contentDescription =
              stringResource(if (isLoading) R.string.cd_stop_loading else R.string.action_reload),
            enabled = !isHomePage,
            onClick = onReloadClick,
            modifier = Modifier.testTag("menu_action_reload"),
          )
        }

        HorizontalDivider(thickness = 0.5.dp, color = BrowserColors.BorderSubtle)

        Column(
          modifier =
            Modifier.fillMaxWidth()
              .weight(1f, fill = false)
              .verticalScroll(rememberScrollState())
              .padding(vertical = 4.dp)
              .testTag("overflow_menu_scroll")
        ) {
          // Group 1
          OverflowMenuRow(
            icon = Icons.AutoMirrored.Outlined.OpenInNew,
            label = stringResource(R.string.menu_new_tab),
            onClick = onNewTabClick,
            modifier = Modifier.testTag("menu_new_tab"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.VisibilityOff,
            label = stringResource(R.string.menu_incognito_tab),
            subtitle =
              if (canOpenPrivateTab) null
              else stringResource(R.string.private_browsing_unavailable_short),
            iconTint =
              if (canOpenPrivateTab) BrowserColors.AccentPrimary
              else BrowserColors.IconDisabled,
            enabled = canOpenPrivateTab,
            onClick = onNewIncognitoTabClick,
            modifier = Modifier.testTag("menu_open_private_tab"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.Tab,
            label = stringResource(R.string.menu_move_tab_to_group),
            onClick = onMoveTabToGroupClick,
            modifier = Modifier.testTag("menu_move_tab_to_group"),
          )

          HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = BrowserColors.BorderSubtle,
          )

          // Group 2
          OverflowMenuRow(
            icon = Icons.Outlined.History,
            label = stringResource(R.string.history),
            onClick = onHistoryClick,
            modifier = Modifier.testTag("menu_history"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.DeleteOutline,
            label = stringResource(R.string.menu_delete_browsing_data),
            onClick = onDeleteBrowsingDataClick,
            modifier = Modifier.testTag("menu_delete_browsing_data"),
          )
          OverflowMenuRow(
            icon =
              if (hasActiveSiteControls) {
                if (siteProtectionEnabled) Icons.Rounded.Shield else Icons.Outlined.Shield
              } else {
                if (adBlockGlobalEnabled) Icons.Rounded.Shield else Icons.Outlined.Shield
              },
            label = stringResource(R.string.menu_site_controls),
            subtitle =
              if (hasActiveSiteControls) {
                when {
                  !adBlockGlobalEnabled ->
                    "$currentSiteHost · ${stringResource(R.string.adblock_status_globally_paused)}"
                  siteProtectionEnabled ->
                    "$currentSiteHost · ${stringResource(R.string.adblock_status_protected)}"
                  else ->
                    "$currentSiteHost · ${stringResource(R.string.adblock_status_paused)}"
                }
              } else {
                null
              },
            subtitleColor =
              if (siteProtectionEnabled) BrowserColors.SecureGreen
              else BrowserColors.FlameAccent,
            iconTint =
              if (hasActiveSiteControls) {
                if (siteProtectionEnabled) BrowserColors.SecureGreen else BrowserColors.FlameAccent
              } else {
                if (adBlockGlobalEnabled) BrowserColors.SecureGreen else BrowserColors.FlameAccent
              },
            onClick = onSiteControlsClick,
            modifier =
              Modifier.testTag(
                if (hasActiveSiteControls) "menu_site_protection" else "menu_adblock_settings"
              ),
          )

          HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = BrowserColors.BorderSubtle,
          )

          // Group 3
          OverflowMenuRow(
            icon = Icons.Outlined.Download,
            label = stringResource(R.string.downloads),
            onClick = onDownloadsClick,
            modifier = Modifier.testTag("menu_downloads"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.Bookmarks,
            label = stringResource(R.string.bookmarks),
            onClick = onBookmarksClick,
            modifier = Modifier.testTag("menu_bookmarks"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.History,
            label = stringResource(R.string.menu_recent_tabs),
            onClick = onRecentTabsClick,
            modifier = Modifier.testTag("menu_recent_tabs"),
          )

          HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = BrowserColors.BorderSubtle,
          )

          // Group 4
          OverflowMenuRow(
            icon = Icons.Outlined.ZoomIn,
            label = stringResource(R.string.menu_zoom),
            onClick = onZoomClick,
            modifier = Modifier.testTag("menu_zoom"),
          )

          HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = BrowserColors.BorderSubtle,
          )

          // Group 5
          OverflowMenuRow(
            icon = Icons.Outlined.Share,
            label = stringResource(R.string.share),
            enabled = !isHomePage,
            onClick = onShareClick,
            modifier = Modifier.testTag("menu_share"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.FindInPage,
            label = stringResource(R.string.find_in_page),
            enabled = !isHomePage,
            onClick = onFindInPageClick,
            modifier = Modifier.testTag("menu_find_in_page"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.Translate,
            label = stringResource(R.string.menu_translate),
            onClick = onTranslateClick,
            modifier = Modifier.testTag("menu_translate"),
          )
          OverflowMenuRow(
            icon = Icons.AutoMirrored.Outlined.ChromeReaderMode,
            label = stringResource(R.string.menu_reading_mode),
            onClick = onReadingModeClick,
            modifier = Modifier.testTag("menu_reading_mode"),
          )
          OverflowMenuRow(
            icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
            label = stringResource(R.string.menu_install_shortcut),
            onClick = onInstallShortcutClick,
            modifier = Modifier.testTag("menu_install_shortcut"),
          )
          OverflowMenuRow(
            icon = Icons.Outlined.DesktopWindows,
            label = stringResource(R.string.desktop_site),
            iconTint =
              if (isDesktopMode) BrowserColors.AccentPrimary else BrowserColors.IconActive,
            onClick = onDesktopSiteToggle,
            trailingContent = {
              Checkbox(
                checked = isDesktopMode,
                onCheckedChange = { onDesktopSiteToggle() },
                colors =
                  CheckboxDefaults.colors(
                    checkedColor = BrowserColors.AccentPrimary,
                    uncheckedColor = BrowserColors.IconSecondary,
                    checkmarkColor = BrowserColors.BackgroundPrimary,
                  ),
                modifier = Modifier.testTag("menu_desktop_site_checkbox"),
              )
            },
            modifier = Modifier.testTag("menu_desktop_site"),
          )

          HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            thickness = 0.5.dp,
            color = BrowserColors.BorderSubtle,
          )

          // Group 6
          OverflowMenuRow(
            icon = Icons.Outlined.Settings,
            label = stringResource(R.string.settings),
            onClick = onSettingsClick,
            modifier = Modifier.testTag("menu_settings"),
          )
          OverflowMenuRow(
            icon = Icons.AutoMirrored.Outlined.HelpOutline,
            label = stringResource(R.string.menu_help_feedback),
            onClick = onHelpFeedbackClick,
            modifier = Modifier.testTag("menu_help_feedback"),
          )
          }
        }
      }
    }
  }
}

@Composable
private fun OverflowActionCircleButton(
  icon: ImageVector,
  contentDescription: String,
  enabled: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  highlighted: Boolean = false,
) {
  Box(
    modifier =
      modifier
        .size(48.dp)
        .clip(CircleShape)
        .clickable(enabled = enabled, onClick = onClick),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier =
        Modifier.size(40.dp)
          .clip(CircleShape)
          .background(
            when {
              highlighted -> BrowserColors.AccentContainer
              enabled -> BrowserColors.SurfaceElevated
              else -> BrowserColors.SurfaceElevated.copy(alpha = 0.5f)
            }
          ),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint =
          when {
            !enabled -> BrowserColors.IconDisabled
            highlighted -> BrowserColors.AccentPrimary
            else -> BrowserColors.IconActive
          },
        modifier = Modifier.size(20.dp),
      )
    }
  }
}

@Composable
private fun OverflowMenuRow(
  icon: ImageVector,
  label: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  subtitle: String? = null,
  subtitleColor: Color = BrowserColors.TextSecondary,
  enabled: Boolean = true,
  iconTint: Color = BrowserColors.IconActive,
  trailingContent: (@Composable () -> Unit)? = null,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      imageVector = icon,
      contentDescription = null,
      tint = if (enabled) iconTint else BrowserColors.IconDisabled,
      modifier = Modifier.size(24.dp),
    )
    Spacer(modifier = Modifier.width(16.dp))
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = label,
        style = BrowserTypography.Body,
        color = if (enabled) BrowserColors.TextPrimary else BrowserColors.TextMuted,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (subtitle != null) {
        Text(
          text = subtitle,
          style = BrowserTypography.ShortcutLabel,
          color = subtitleColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    if (trailingContent != null) {
      Spacer(modifier = Modifier.width(8.dp))
      trailingContent()
    }
  }
}

@Composable
private fun BrowserToolsBottomSheet(
  visible: Boolean,
  screenMaxHeight: Dp,
  isDesktopMode: Boolean,
  onDismiss: () -> Unit,
  onStoreClick: () -> Unit,
  onAddExtensionClick: () -> Unit,
  onFindClick: () -> Unit,
  onTranslateClick: () -> Unit,
  onAddHomeClick: () -> Unit,
  onNewTabClick: () -> Unit,
  onDesktopSiteClick: () -> Unit,
  onAutoPlayClick: () -> Unit,
  onZoomClick: () -> Unit,
  onInspectClick: () -> Unit,
) {
  var isMounted by remember { mutableStateOf(visible) }
  if (visible && !isMounted) {
    isMounted = true
  }
  var isExpanded by remember { mutableStateOf(false) }
  val animProgress = remember { Animatable(if (visible) 1f else 0f) }
  val dragOffset = remember { Animatable(0f) }
  val scope = rememberCoroutineScope()

  LaunchedEffect(visible) {
    if (visible) {
      isExpanded = false
      dragOffset.snapTo(0f)
      isMounted = true
      animProgress.animateTo(
        targetValue = 1f,
        animationSpec =
          tween(durationMillis = 200, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)),
      )
    } else if (isMounted) {
      animProgress.animateTo(
        targetValue = 0f,
        animationSpec = tween(durationMillis = 150, easing = FastOutLinearInEasing),
      )
      dragOffset.snapTo(0f)
      isMounted = false
    }
  }

  if (!isMounted) return

  if (visible) {
    BackHandler(onBack = onDismiss)
  }

  val density = LocalDensity.current
  val halfSheetMaxHeight = (screenMaxHeight * 0.45f).coerceAtLeast(220.dp)
  val expandedSheetMaxHeight = (screenMaxHeight * 0.85f).coerceAtLeast(halfSheetMaxHeight)
  var measuredHeightPx by remember {
    mutableFloatStateOf(with(density) { halfSheetMaxHeight.toPx() })
  }
  val dismissThresholdPx = with(density) { 68.dp.toPx() }
  val expandThresholdPx = with(density) { 40.dp.toPx() }
  var gestureDeltaPx by remember { mutableFloatStateOf(0f) }
  val dragState =
    rememberDraggableState { delta ->
      gestureDeltaPx += delta
      scope.launch {
        dragOffset.snapTo((dragOffset.value + delta).coerceAtLeast(0f))
      }
    }

  val scrimInteraction = remember { MutableInteractionSource() }

  Box(modifier = Modifier.fillMaxSize().zIndex(45f)) {
    Box(
      modifier =
        Modifier.fillMaxSize()
          .drawBehind { drawRect(Color.Black.copy(alpha = 0.36f * animProgress.value)) }
          .then(
            if (visible) {
              Modifier.clickable(
                interactionSource = scrimInteraction,
                indication = null,
                onClick = onDismiss,
              )
            } else {
              Modifier
            }
          )
          .testTag("bottom_tools_sheet_scrim")
    )

    val sheetContainerColor =
      if (BrowserColors.isDark) BrowserColors.SurfacePrimary else BrowserColors.BackgroundPrimary

    Surface(
      shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
      color = sheetContainerColor,
      shadowElevation = 12.dp,
      tonalElevation = 0.dp,
      border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
      modifier =
        Modifier.align(Alignment.BottomCenter)
          .fillMaxWidth()
          .widthIn(max = 600.dp)
          .heightIn(max = if (isExpanded) expandedSheetMaxHeight else halfSheetMaxHeight)
          .onSizeChanged { size ->
            if (size.height > 0) measuredHeightPx = size.height.toFloat()
          }
          .graphicsLayer {
            val baseOffset = (1f - animProgress.value) * measuredHeightPx
            translationY = (baseOffset + dragOffset.value).coerceAtLeast(0f)
          }
          // Block pointer events on headers, spacers, and padding inside the sheet from falling through to the scrim
          .pointerInput(Unit) {
            awaitPointerEventScope {
              while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                event.changes.forEach { change ->
                  if (change.changedToUp() && !change.isConsumed) {
                    change.consume()
                  }
                }
              }
            }
          }
          .testTag("bottom_tools_sheet"),
    ) {
      Column(
        modifier =
          Modifier.fillMaxWidth()
            .navigationBarsPadding(),
      ) {
        // Drag handle area — responsive 1:1 finger tracking with spring snap
        Box(
          modifier =
            Modifier.fillMaxWidth()
              .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStarted = { gestureDeltaPx = 0f },
                onDragStopped = { velocity ->
                  val currentOffset = dragOffset.value
                  val totalDrag = gestureDeltaPx
                  when {
                    totalDrag < -expandThresholdPx || velocity < -550f -> {
                      isExpanded = true
                      scope.launch {
                        dragOffset.animateTo(
                          0f,
                          spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                          ),
                        )
                      }
                    }
                    isExpanded &&
                      (totalDrag > expandThresholdPx || velocity > 550f) &&
                      currentOffset <= dismissThresholdPx -> {
                      isExpanded = false
                      scope.launch {
                        dragOffset.animateTo(
                          0f,
                          spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                          ),
                        )
                      }
                    }
                    currentOffset > dismissThresholdPx || velocity > 650f -> {
                      onDismiss()
                    }
                    else -> {
                      scope.launch {
                        dragOffset.animateTo(
                          0f,
                          spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium,
                          ),
                        )
                      }
                    }
                  }
                },
              )
              .padding(top = 10.dp, bottom = 6.dp)
              .testTag("sheet_drag_handle"),
          contentAlignment = Alignment.Center,
        ) {
          Box(
            modifier =
              Modifier.size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(BrowserColors.TextMuted.copy(alpha = 0.4f))
          )
        }

        Column(
          modifier =
            Modifier.fillMaxWidth()
              .verticalScroll(rememberScrollState())
              .padding(horizontal = 16.dp)
              .padding(bottom = 12.dp),
        ) {
          // Extensions header row
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.extensions),
              style = BrowserTypography.SectionTitle,
              color = BrowserColors.TextPrimary,
            )
            Box(
              modifier = Modifier.minimumInteractiveComponentSize(),
              contentAlignment = Alignment.CenterEnd,
            ) {
              Surface(
                onClick = onStoreClick,
                shape = RoundedCornerShape(50),
                color = BrowserColors.SurfaceElevated,
                border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
                modifier = Modifier.testTag("sheet_extensions_store_pill"),
              ) {
                Text(
                  text = stringResource(R.string.extensions_store_pill),
                  style = BrowserTypography.ShortcutLabel.copy(fontWeight = FontWeight.Medium),
                  color = BrowserColors.AccentPrimary,
                  modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
              }
            }
          }

          Spacer(modifier = Modifier.height(6.dp))

          // Extensions horizontal strip
          LazyRow(
            modifier = Modifier.fillMaxWidth().testTag("sheet_extensions_row"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
          ) {
            item(key = "add_extension") {
              Column(
                modifier =
                  Modifier.width(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onAddExtensionClick)
                    .padding(vertical = 2.dp)
                    .testTag("sheet_extension_add_item"),
                horizontalAlignment = Alignment.CenterHorizontally,
              ) {
                Box(
                  modifier =
                    Modifier.size(48.dp)
                      .clip(RoundedCornerShape(14.dp))
                      .background(BrowserColors.SurfaceElevated),
                  contentAlignment = Alignment.Center,
                ) {
                  Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.extensions_add_placeholder),
                    tint = BrowserColors.IconActive,
                    modifier = Modifier.size(22.dp),
                  )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = stringResource(R.string.extensions_add_placeholder),
                  style = BrowserTypography.ShortcutLabel.copy(fontSize = 11.sp),
                  color = BrowserColors.TextSecondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  textAlign = TextAlign.Center,
                )
              }
            }
          }

          HorizontalDivider(
            modifier = Modifier.padding(vertical = 10.dp),
            color = BrowserColors.BorderSubtle,
          )

          Text(
            text = stringResource(R.string.page_tools),
            style = BrowserTypography.SectionTitle,
            color = BrowserColors.TextPrimary,
          )

          Spacer(modifier = Modifier.height(10.dp))

          // 5-column Page Tools grid
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            PageToolGridItem(
              icon = Icons.Outlined.FindInPage,
              label = stringResource(R.string.tool_find),
              highlighted = false,
              onClick = onFindClick,
              modifier = Modifier.weight(1f).testTag("tool_find"),
            )
            PageToolGridItem(
              icon = Icons.Outlined.Translate,
              label = stringResource(R.string.tool_translate),
              highlighted = false,
              onClick = onTranslateClick,
              modifier = Modifier.weight(1f).testTag("tool_translate"),
            )
            PageToolGridItem(
              icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
              label = stringResource(R.string.tool_add_home),
              highlighted = false,
              onClick = onAddHomeClick,
              modifier = Modifier.weight(1f).testTag("tool_add_home"),
            )
            PageToolGridItem(
              icon = Icons.AutoMirrored.Outlined.OpenInNew,
              label = stringResource(R.string.tool_new_tab),
              highlighted = false,
              onClick = onNewTabClick,
              modifier = Modifier.weight(1f).testTag("tool_new_tab"),
            )
            PageToolGridItem(
              icon = Icons.Outlined.DesktopWindows,
              label = stringResource(R.string.tool_desktop_site),
              highlighted = isDesktopMode,
              onClick = onDesktopSiteClick,
              modifier = Modifier.weight(1f).testTag("tool_desktop_site"),
            )
          }

          Spacer(modifier = Modifier.height(8.dp))

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            PageToolGridItem(
              icon = Icons.Outlined.PlayCircle,
              label = stringResource(R.string.tool_auto_play),
              highlighted = false,
              onClick = onAutoPlayClick,
              modifier = Modifier.weight(1f).testTag("tool_auto_play"),
            )
            PageToolGridItem(
              icon = Icons.Outlined.ZoomIn,
              label = stringResource(R.string.tool_zoom),
              highlighted = false,
              onClick = onZoomClick,
              modifier = Modifier.weight(1f).testTag("tool_zoom"),
            )
            PageToolGridItem(
              icon = Icons.Outlined.Code,
              label = stringResource(R.string.tool_inspect),
              highlighted = false,
              onClick = onInspectClick,
              modifier = Modifier.weight(1f).testTag("tool_inspect"),
            )
            Spacer(modifier = Modifier.weight(1f))
            Spacer(modifier = Modifier.weight(1f))
          }
        }
      }
    }
  }
}

@Composable
private fun PageToolGridItem(
  icon: ImageVector,
  label: String,
  highlighted: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier =
      modifier
        .minimumInteractiveComponentSize()
        .clip(RoundedCornerShape(12.dp))
        .clickable(onClick = onClick)
        .padding(vertical = 4.dp, horizontal = 2.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      modifier =
        Modifier.size(48.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(
            if (highlighted) BrowserColors.AccentContainer else BrowserColors.SurfaceElevated
          ),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = label,
        tint = if (highlighted) BrowserColors.AccentPrimary else BrowserColors.IconActive,
        modifier = Modifier.size(22.dp),
      )
    }
    Spacer(modifier = Modifier.height(5.dp))
    Text(
      text = label,
      style = BrowserTypography.ShortcutLabel.copy(fontSize = 11.sp),
      color = if (highlighted) BrowserColors.AccentPrimary else BrowserColors.TextSecondary,
      maxLines = 2,
      lineHeight = 13.sp,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center,
    )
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
