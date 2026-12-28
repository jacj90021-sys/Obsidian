package com.example.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.engine.BrowserTabState
import com.example.engine.UrlUtils
import com.example.ui.components.EmptyStateView
import com.example.ui.components.ObsidianIcons
import com.example.ui.components.PrivateIsolationUnsupportedDialog
import com.example.ui.components.TabCountIcon
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography
import kotlin.math.abs
import kotlinx.coroutines.launch

@Composable
fun TabsScreen(
  viewModel: BrowserViewModel,
  onNavigateBack: () -> Unit,
) {
  val uiState by viewModel.uiState.collectAsStateWithLifecycle()
  val tabThumbnails by viewModel.tabThumbnails.collectAsStateWithLifecycle()
  val activeTabId = uiState.activeTab.id
  val normalTabs = remember(uiState.tabs) { uiState.tabs.filterNot { it.isPrivate } }
  val privateTabs = remember(uiState.tabs) { uiState.tabs.filter { it.isPrivate } }

  val initialPage = if (uiState.activeTab.isPrivate && uiState.canOpenPrivateTab) 1 else 0
  val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { 2 })
  val scope = rememberCoroutineScope()

  var isSearchVisible by remember { mutableStateOf(false) }
  var searchQuery by remember { mutableStateOf("") }
  var isSelectionMode by remember { mutableStateOf(false) }
  var selectedTabIds by remember { mutableStateOf(setOf<String>()) }
  var showOverflowMenu by remember { mutableStateOf(false) }

  val viewingPrivatePane = pagerState.currentPage == 1
  val currentPaneTabs = if (viewingPrivatePane) privateTabs else normalTabs

  LaunchedEffect(uiState.tabs) {
    val validIds = uiState.tabs.map { it.id }.toSet()
    selectedTabIds = selectedTabIds.intersect(validIds)
    if (isSelectionMode && currentPaneTabs.isEmpty()) {
      isSelectionMode = false
      selectedTabIds = emptySet()
    }
  }

  LaunchedEffect(pagerState.currentPage) {
    if (isSelectionMode) {
      isSelectionMode = false
      selectedTabIds = emptySet()
    }
  }

  BackHandler(enabled = isSelectionMode || isSearchVisible) {
    when {
      isSelectionMode -> {
        isSelectionMode = false
        selectedTabIds = emptySet()
      }
      isSearchVisible -> {
        isSearchVisible = false
        searchQuery = ""
      }
    }
  }

  Scaffold(
    containerColor = BrowserColors.BackgroundPrimary,
    topBar = {
      Column(modifier = Modifier.fillMaxWidth().background(BrowserColors.BackgroundPrimary)) {
        AnimatedContent(
          targetState = isSelectionMode,
          transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
          label = "tabs_header_mode",
        ) { selectionActive ->
          if (selectionActive) {
            val allCurrentSelected =
              currentPaneTabs.isNotEmpty() && currentPaneTabs.all { it.id in selectedTabIds }
            TabsSelectionTopBar(
              selectedCount = selectedTabIds.size,
              allSelected = allCurrentSelected,
              onCloseSelection = {
                isSelectionMode = false
                selectedTabIds = emptySet()
              },
              onToggleSelectAll = {
                selectedTabIds =
                  if (allCurrentSelected) emptySet()
                  else currentPaneTabs.map { it.id }.toSet()
              },
              onCloseSelected = {
                val toClose = selectedTabIds
                isSelectionMode = false
                selectedTabIds = emptySet()
                val closesAll = toClose.containsAll(uiState.tabs.map { it.id })
                viewModel.closeTabs(toClose)
                if (closesAll) {
                  onNavigateBack()
                }
              },
            )
          } else {
            TabsSwitcherTopBar(
              normalCount = normalTabs.size,
              privateCount = privateTabs.size,
              canOpenPrivateTab = uiState.canOpenPrivateTab,
              isPrivatePaneSelected = viewingPrivatePane,
              isSearchVisible = isSearchVisible,
              showOverflowMenu = showOverflowMenu,
              canSelectTabs = currentPaneTabs.isNotEmpty(),
              canCloseOtherTabs = currentPaneTabs.size > 1,
              canCloseAllTabs = currentPaneTabs.isNotEmpty(),
              onBackClick = onNavigateBack,
              onSelectNormalPane = {
                scope.launch { pagerState.animateScrollToPage(0) }
              },
              onSelectPrivatePane = {
                if (uiState.canOpenPrivateTab) {
                  scope.launch { pagerState.animateScrollToPage(1) }
                } else {
                  viewModel.openPrivateUnsupportedInfo()
                }
              },
              onToggleSearch = {
                val next = !isSearchVisible
                isSearchVisible = next
                if (!next) searchQuery = ""
              },
              onToggleOverflow = { showOverflowMenu = !showOverflowMenu },
              onDismissOverflow = { showOverflowMenu = false },
              onMenuNewTab = {
                showOverflowMenu = false
                viewModel.openInNewTab()
                onNavigateBack()
              },
              onMenuNewPrivateTab = {
                showOverflowMenu = false
                if (uiState.canOpenPrivateTab) {
                  viewModel.openNewPrivateTab()
                  onNavigateBack()
                }
              },
              onMenuSelectTabs = {
                showOverflowMenu = false
                isSelectionMode = true
                selectedTabIds = emptySet()
              },
              onMenuCloseOtherTabs = {
                showOverflowMenu = false
                val keepId =
                  currentPaneTabs.firstOrNull { it.id == activeTabId }?.id
                    ?: currentPaneTabs.firstOrNull()?.id
                val toClose = currentPaneTabs.filter { it.id != keepId }.map { it.id }.toSet()
                viewModel.closeTabs(toClose)
              },
              onMenuCloseAllInPane = {
                showOverflowMenu = false
                if (!viewingPrivatePane && privateTabs.isEmpty()) {
                  viewModel.closeAllTabs()
                  onNavigateBack()
                } else {
                  viewModel.closeAllTabsInMode(isPrivate = viewingPrivatePane)
                  if (viewingPrivatePane) {
                    scope.launch { pagerState.animateScrollToPage(0) }
                  }
                }
              },
            )
          }
        }

        AnimatedVisibility(
          visible = isSearchVisible && !isSelectionMode,
          enter = expandVertically(tween(180)) + fadeIn(tween(150)),
          exit = shrinkVertically(tween(140)) + fadeOut(tween(110)),
        ) {
          TabsSearchBar(
            query = searchQuery,
            onQueryChange = { searchQuery = it },
            onClear = { searchQuery = "" },
          )
        }

        HorizontalDivider(
          color = BrowserColors.BorderSubtle.copy(alpha = 0.65f),
          thickness = 0.8.dp,
        )
      }
    },
    floatingActionButton = {
      // Keep bottom-right Incognito button and + button preserved as requested
      Column(
        modifier = Modifier.navigationBarsPadding(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
      ) {
        Surface(
          onClick = {
            if (uiState.canOpenPrivateTab) {
              viewModel.openNewPrivateTab()
              onNavigateBack()
            }
          },
          enabled = uiState.canOpenPrivateTab,
          shape = RoundedCornerShape(14.dp),
          color =
            if (uiState.canOpenPrivateTab) BrowserColors.IncognitoContainer
            else BrowserColors.SurfacePrimary,
          border =
            BorderStroke(
              BrowserDimensions.BorderWidth,
              if (uiState.canOpenPrivateTab) BrowserColors.IncognitoAccent.copy(alpha = 0.7f)
              else BrowserColors.BorderSubtle,
            ),
          shadowElevation = if (uiState.canOpenPrivateTab) 6.dp else 0.dp,
          modifier = Modifier.size(48.dp).testTag("new_private_tab_fab"),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = ObsidianIcons.Incognito,
              contentDescription = stringResource(R.string.cd_new_private_tab),
              tint =
                if (uiState.canOpenPrivateTab) BrowserColors.IncognitoAccent
                else BrowserColors.IconDisabled,
              modifier = Modifier.size(24.dp),
            )
          }
        }
        FloatingActionButton(
          onClick = {
            viewModel.openInNewTab()
            onNavigateBack()
          },
          containerColor = BrowserColors.AccentPrimary,
          contentColor = BrowserColors.BackgroundPrimary,
          modifier = Modifier.testTag("new_tab_fab"),
        ) {
          Icon(
            imageVector = ObsidianIcons.Add,
            contentDescription = stringResource(R.string.cd_new_tab),
            modifier = Modifier.size(24.dp),
          )
        }
      }
    },
  ) { innerPadding ->
    Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
      if (!uiState.canOpenPrivateTab) {
        Surface(
          modifier =
            Modifier.fillMaxWidth()
              .padding(
                start = BrowserDimensions.ScreenHorizontalPadding,
                end = BrowserDimensions.ScreenHorizontalPadding,
                top = BrowserDimensions.Space12,
              )
              .testTag("private_browsing_unavailable_banner"),
          shape = RoundedCornerShape(BrowserDimensions.CardRadius),
          color = BrowserColors.SurfacePrimary,
          border =
            BorderStroke(
              BrowserDimensions.BorderWidth,
              BrowserColors.FlameAccent.copy(alpha = 0.7f),
            ),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(BrowserDimensions.Space12),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Rounded.VisibilityOff,
              contentDescription = null,
              tint = BrowserColors.FlameAccent,
              modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
            Text(
              text = stringResource(R.string.private_browsing_unavailable_banner),
              style = BrowserTypography.Secondary,
              color = BrowserColors.TextSecondary,
              modifier = Modifier.weight(1f),
            )
            TextButton(
              onClick = viewModel::openPrivateUnsupportedInfo,
              modifier = Modifier.testTag("private_unavailable_details_button"),
            ) {
              Text(
                text = stringResource(R.string.private_browsing_details),
                style = BrowserTypography.ButtonLabel,
                color = BrowserColors.AccentPrimary,
              )
            }
          }
        }
      }

      HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxWidth().weight(1f),
        beyondViewportPageCount = 1,
      ) { pageIndex ->
        val isPrivatePage = pageIndex == 1
        val rawTabs = if (isPrivatePage) privateTabs else normalTabs
        val trimmedQuery = searchQuery.trim()
        val filteredTabs =
          remember(rawTabs, trimmedQuery) {
            if (trimmedQuery.isEmpty()) rawTabs
            else {
              rawTabs.filter { tab ->
                tab.title.contains(trimmedQuery, ignoreCase = true) ||
                  (tab.url?.contains(trimmedQuery, ignoreCase = true) == true)
              }
            }
          }

        if (filteredTabs.isEmpty()) {
          Box(
            modifier = Modifier.fillMaxSize().padding(bottom = 84.dp),
            contentAlignment = Alignment.Center,
          ) {
            when {
              trimmedQuery.isNotEmpty() -> {
                EmptyStateView(
                  icon = ObsidianIcons.Search,
                  title = stringResource(R.string.tabs_search_empty_title),
                  subtitle = stringResource(R.string.tabs_search_empty_subtitle),
                )
              }
              isPrivatePage -> {
                Column(
                  modifier = Modifier.padding(BrowserDimensions.Space32),
                  horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                  Surface(
                    modifier = Modifier.size(68.dp),
                    shape = CircleShape,
                    color = BrowserColors.IncognitoContainer,
                    border =
                      BorderStroke(
                        BrowserDimensions.BorderWidth,
                        BrowserColors.IncognitoAccent.copy(alpha = 0.4f),
                      ),
                  ) {
                    Box(contentAlignment = Alignment.Center) {
                      Icon(
                        imageVector = ObsidianIcons.Incognito,
                        contentDescription = null,
                        tint = BrowserColors.IncognitoAccent,
                        modifier = Modifier.size(34.dp),
                      )
                    }
                  }
                  Spacer(modifier = Modifier.height(BrowserDimensions.Space16))
                  Text(
                    text = stringResource(R.string.tabs_empty_private_title),
                    style = BrowserTypography.SectionTitle,
                    color = BrowserColors.TextPrimary,
                    textAlign = TextAlign.Center,
                  )
                  Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
                  Text(
                    text = stringResource(R.string.tabs_empty_private_subtitle),
                    style = BrowserTypography.Secondary,
                    color = BrowserColors.TextSecondary,
                    textAlign = TextAlign.Center,
                  )
                }
              }
              else -> {
                EmptyStateView(
                  icon = ObsidianIcons.Home,
                  title = stringResource(R.string.tabs_empty_normal_title),
                  subtitle = stringResource(R.string.tabs_empty_normal_subtitle),
                )
              }
            }
          }
        } else {
          val isCurrentGrid = pagerState.currentPage == pageIndex
          LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 160.dp),
            modifier =
              Modifier.fillMaxSize()
                .testTag(if (isCurrentGrid) "tabs_grid" else "tabs_grid_inactive_$pageIndex"),
            contentPadding =
              PaddingValues(
                start = BrowserDimensions.Space12,
                end = BrowserDimensions.Space12,
                top = BrowserDimensions.Space12,
                bottom = 148.dp,
              ),
            horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
            verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space12),
          ) {
            items(
              items = filteredTabs,
              key = { it.id },
              contentType = { "tab_card" },
            ) { tab ->
              val isActive = tab.id == activeTabId
              val isSelected = tab.id in selectedTabIds
              Box(modifier = Modifier.animateItem()) {
                BraveTabGridCard(
                  tab = tab,
                  isActive = isActive,
                  isSelectionMode = isSelectionMode,
                  isSelected = isSelected,
                  thumbnail = tabThumbnails[tab.id],
                  onClick = {
                    if (isSelectionMode) {
                      selectedTabIds =
                        if (isSelected) selectedTabIds - tab.id else selectedTabIds + tab.id
                    } else {
                      viewModel.selectTab(tab.id)
                      onNavigateBack()
                    }
                  },
                  onLongClick = {
                    isSelectionMode = true
                    selectedTabIds = selectedTabIds + tab.id
                  },
                  onClose = { viewModel.closeTab(tab.id) },
                )
              }
            }
          }
        }
      }
    }
  }

  if (uiState.privateUnsupportedDialogVisible) {
    PrivateIsolationUnsupportedDialog(onDismiss = viewModel::dismissPrivateUnsupportedDialog)
  }
}

@Composable
private fun TabsSwitcherTopBar(
  normalCount: Int,
  privateCount: Int,
  canOpenPrivateTab: Boolean,
  isPrivatePaneSelected: Boolean,
  isSearchVisible: Boolean,
  showOverflowMenu: Boolean,
  canSelectTabs: Boolean,
  canCloseOtherTabs: Boolean,
  canCloseAllTabs: Boolean,
  onBackClick: () -> Unit,
  onSelectNormalPane: () -> Unit,
  onSelectPrivatePane: () -> Unit,
  onToggleSearch: () -> Unit,
  onToggleOverflow: () -> Unit,
  onDismissOverflow: () -> Unit,
  onMenuNewTab: () -> Unit,
  onMenuNewPrivateTab: () -> Unit,
  onMenuSelectTabs: () -> Unit,
  onMenuCloseOtherTabs: () -> Unit,
  onMenuCloseAllInPane: () -> Unit,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .statusBarsPadding()
        .height(BrowserDimensions.TopHeaderHeight)
        .padding(horizontal = BrowserDimensions.Space4),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(
      onClick = onBackClick,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("header_back_button"),
    ) {
      Icon(
        imageVector = ObsidianIcons.ArrowBack,
        contentDescription = stringResource(R.string.cd_back),
        tint = BrowserColors.IconActive,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
    }

    // Brave-style centered Normal / Private segmented switcher
    Box(
      modifier = Modifier.weight(1f),
      contentAlignment = Alignment.Center,
    ) {
      Surface(
        shape = RoundedCornerShape(50),
        color = BrowserColors.SurfacePrimary,
        border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
        modifier = Modifier.testTag("tabs_mode_switcher"),
      ) {
        Row(
          modifier = Modifier.padding(3.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
          val normalSelected = !isPrivatePaneSelected
          Surface(
            onClick = onSelectNormalPane,
            shape = RoundedCornerShape(50),
            color = if (normalSelected) BrowserColors.SurfaceElevated else BrowserColors.SurfacePrimary,
            border =
              if (normalSelected) {
                BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.AccentPrimary.copy(alpha = 0.45f))
              } else {
                null
              },
            modifier = Modifier.height(36.dp).testTag("tabs_mode_normal"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              TabCountIcon(
                count = normalCount.coerceAtLeast(0),
                tint = if (normalSelected) BrowserColors.AccentPrimary else BrowserColors.TextSecondary,
              )
              Text(
                text = stringResource(R.string.tabs_mode_normal_label),
                style = BrowserTypography.ButtonLabel.copy(fontSize = 13.sp),
                color = if (normalSelected) BrowserColors.TextPrimary else BrowserColors.TextSecondary,
                maxLines = 1,
              )
            }
          }

          val privateSelected = isPrivatePaneSelected
          Surface(
            onClick = onSelectPrivatePane,
            shape = RoundedCornerShape(50),
            color =
              if (privateSelected) BrowserColors.IncognitoContainer
              else BrowserColors.SurfacePrimary,
            border =
              if (privateSelected) {
                BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.IncognitoAccent.copy(alpha = 0.55f))
              } else {
                null
              },
            modifier = Modifier.height(36.dp).testTag("tabs_mode_private"),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
              Icon(
                imageVector = ObsidianIcons.Incognito,
                contentDescription = stringResource(R.string.tabs_mode_private_label),
                tint =
                  when {
                    !canOpenPrivateTab -> BrowserColors.IconDisabled
                    privateSelected -> BrowserColors.IncognitoAccent
                    else -> BrowserColors.TextSecondary
                  },
                modifier = Modifier.size(20.dp),
              )
              if (privateCount > 0) {
                Text(
                  text = privateCount.toString(),
                  style = BrowserTypography.ButtonLabel.copy(fontSize = 13.sp),
                  color =
                    if (privateSelected) BrowserColors.IncognitoAccent
                    else BrowserColors.TextSecondary,
                  maxLines = 1,
                )
              }
            }
          }
        }
      }
    }

    IconButton(
      onClick = onToggleSearch,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("tabs_search_button"),
    ) {
      Icon(
        imageVector = ObsidianIcons.Search,
        contentDescription = stringResource(R.string.cd_search_tabs),
        tint = if (isSearchVisible) BrowserColors.AccentPrimary else BrowserColors.IconActive,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
    }

    Box {
      IconButton(
        onClick = onToggleOverflow,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("tabs_overflow_button"),
      ) {
        Icon(
          imageVector = ObsidianIcons.MoreVert,
          contentDescription = stringResource(R.string.cd_more_options),
          tint = BrowserColors.IconActive,
          modifier = Modifier.size(BrowserDimensions.StandardIconSize),
        )
      }

      DropdownMenu(
        expanded = showOverflowMenu,
        onDismissRequest = onDismissOverflow,
        containerColor = BrowserColors.SurfacePrimary,
        modifier = Modifier.testTag("tabs_overflow_menu"),
      ) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.menu_new_tab), color = BrowserColors.TextPrimary) },
          leadingIcon = {
            Icon(
              imageVector = ObsidianIcons.NewTab,
              contentDescription = null,
              tint = BrowserColors.IconActive,
              modifier = Modifier.size(BrowserDimensions.StandardIconSize),
            )
          },
          onClick = onMenuNewTab,
          modifier = Modifier.testTag("tabs_menu_new_tab"),
        )
        DropdownMenuItem(
          text = {
            Text(
              text = stringResource(R.string.menu_incognito_tab),
              color =
                if (canOpenPrivateTab) BrowserColors.TextPrimary else BrowserColors.TextMuted,
            )
          },
          leadingIcon = {
            Icon(
              imageVector = ObsidianIcons.Incognito,
              contentDescription = null,
              tint =
                if (canOpenPrivateTab) BrowserColors.IncognitoAccent
                else BrowserColors.IconDisabled,
              modifier = Modifier.size(BrowserDimensions.StandardIconSize),
            )
          },
          enabled = canOpenPrivateTab,
          onClick = onMenuNewPrivateTab,
          modifier = Modifier.testTag("tabs_menu_new_private_tab"),
        )
        HorizontalDivider(color = BrowserColors.BorderSubtle)
        DropdownMenuItem(
          text = {
            Text(
              text = stringResource(R.string.tabs_menu_select_tabs),
              color = if (canSelectTabs) BrowserColors.TextPrimary else BrowserColors.TextMuted,
            )
          },
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.CheckBox,
              contentDescription = null,
              tint = if (canSelectTabs) BrowserColors.IconActive else BrowserColors.IconDisabled,
              modifier = Modifier.size(BrowserDimensions.StandardIconSize),
            )
          },
          enabled = canSelectTabs,
          onClick = onMenuSelectTabs,
          modifier = Modifier.testTag("tabs_menu_select_tabs"),
        )
        DropdownMenuItem(
          text = {
            Text(
              text = stringResource(R.string.tabs_menu_close_other_tabs),
              color = if (canCloseOtherTabs) BrowserColors.TextPrimary else BrowserColors.TextMuted,
            )
          },
          leadingIcon = {
            Icon(
              imageVector = ObsidianIcons.Close,
              contentDescription = null,
              tint = if (canCloseOtherTabs) BrowserColors.IconActive else BrowserColors.IconDisabled,
              modifier = Modifier.size(BrowserDimensions.StandardIconSize),
            )
          },
          enabled = canCloseOtherTabs,
          onClick = onMenuCloseOtherTabs,
          modifier = Modifier.testTag("tabs_menu_close_others"),
        )
        DropdownMenuItem(
          text = {
            Text(
              text =
                stringResource(
                  if (isPrivatePaneSelected) R.string.tabs_menu_close_all_private
                  else R.string.tabs_menu_close_all_normal
                ),
              color = if (canCloseAllTabs) BrowserColors.DangerRed else BrowserColors.TextMuted,
            )
          },
          leadingIcon = {
            Icon(
              imageVector = Icons.Rounded.DeleteSweep,
              contentDescription = null,
              tint = if (canCloseAllTabs) BrowserColors.DangerRed else BrowserColors.IconDisabled,
              modifier = Modifier.size(BrowserDimensions.StandardIconSize),
            )
          },
          enabled = canCloseAllTabs,
          onClick = onMenuCloseAllInPane,
          modifier = Modifier.testTag("tabs_menu_close_all"),
        )
      }
    }
  }
}

@Composable
private fun TabsSelectionTopBar(
  selectedCount: Int,
  allSelected: Boolean,
  onCloseSelection: () -> Unit,
  onToggleSelectAll: () -> Unit,
  onCloseSelected: () -> Unit,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .statusBarsPadding()
        .height(BrowserDimensions.TopHeaderHeight)
        .padding(horizontal = BrowserDimensions.Space4)
        .testTag("tabs_selection_bar"),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(
      onClick = onCloseSelection,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("tabs_selection_close"),
    ) {
      Icon(
        imageVector = ObsidianIcons.Close,
        contentDescription = stringResource(R.string.cd_exit_selection),
        tint = BrowserColors.IconActive,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
    }
    Spacer(modifier = Modifier.width(BrowserDimensions.Space4))
    Text(
      text = stringResource(R.string.tabs_selected_count, selectedCount),
      style = BrowserTypography.ScreenTitle,
      color = BrowserColors.TextPrimary,
      modifier = Modifier.weight(1f),
    )
    IconButton(
      onClick = onToggleSelectAll,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("tabs_selection_select_all"),
    ) {
      Icon(
        imageVector = Icons.Rounded.SelectAll,
        contentDescription = stringResource(R.string.cd_select_all_tabs),
        tint = if (allSelected) BrowserColors.AccentPrimary else BrowserColors.IconActive,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
    }
    IconButton(
      onClick = onCloseSelected,
      enabled = selectedCount > 0,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("tabs_selection_close_selected"),
    ) {
      Icon(
        imageVector = Icons.Rounded.DeleteSweep,
        contentDescription = stringResource(R.string.cd_close_selected_tabs),
        tint = if (selectedCount > 0) BrowserColors.DangerRed else BrowserColors.IconDisabled,
        modifier = Modifier.size(BrowserDimensions.StandardIconSize),
      )
    }
  }
}

@Composable
private fun TabsSearchBar(
  query: String,
  onQueryChange: (String) -> Unit,
  onClear: () -> Unit,
) {
  Surface(
    modifier =
      Modifier.fillMaxWidth()
        .padding(
          horizontal = BrowserDimensions.ScreenHorizontalPadding,
          vertical = BrowserDimensions.Space8,
        ),
    shape = RoundedCornerShape(BrowserDimensions.AddressBarRadius),
    color = BrowserColors.SurfaceElevated,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().height(42.dp).padding(horizontal = BrowserDimensions.Space12),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = ObsidianIcons.Search,
        contentDescription = null,
        tint = BrowserColors.TextSecondary,
        modifier = Modifier.size(20.dp),
      )
      Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
      Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        if (query.isEmpty()) {
          Text(
            text = stringResource(R.string.tabs_search_hint),
            style = BrowserTypography.Secondary,
            color = BrowserColors.TextMuted,
          )
        }
        BasicTextField(
          value = query,
          onValueChange = onQueryChange,
          singleLine = true,
          textStyle = BrowserTypography.Body.copy(color = BrowserColors.TextPrimary, fontSize = 14.sp),
          cursorBrush = SolidColor(BrowserColors.AccentPrimary),
          modifier = Modifier.fillMaxWidth().testTag("tabs_search_input"),
        )
      }
      if (query.isNotEmpty()) {
        IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
          Icon(
            imageVector = ObsidianIcons.Close,
            contentDescription = stringResource(R.string.cd_clear_address),
            tint = BrowserColors.TextSecondary,
            modifier = Modifier.size(18.dp),
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BraveTabGridCard(
  tab: BrowserTabState,
  isActive: Boolean,
  isSelectionMode: Boolean,
  isSelected: Boolean,
  thumbnail: Bitmap?,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
  onClose: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  val swipeOffset = remember(tab.id) { Animatable(0f) }
  var cardWidthPx by remember { mutableFloatStateOf(0f) }

  val accentColor =
    if (tab.isPrivate) BrowserColors.IncognitoAccent else BrowserColors.AccentPrimary
  val headerContainerColor =
    when {
      isSelected && tab.isPrivate -> BrowserColors.IncognitoContainer
      isSelected -> BrowserColors.AccentContainer
      tab.isPrivate -> BrowserColors.IncognitoContainer.copy(alpha = 0.45f)
      isActive -> BrowserColors.SurfaceElevated
      else -> BrowserColors.SurfacePrimary
    }
  val borderColor =
    when {
      isSelected -> accentColor
      isActive -> accentColor
      tab.isPrivate -> BrowserColors.IncognitoAccent.copy(alpha = 0.4f)
      else -> BrowserColors.BorderSubtle
    }
  val borderWidth = if (isActive || isSelected) 2.dp else BrowserDimensions.BorderWidth

  val swipeDragState =
    rememberDraggableState { delta ->
      scope.launch { swipeOffset.snapTo(swipeOffset.value + delta) }
    }

  Surface(
    modifier =
      Modifier.fillMaxWidth()
        .aspectRatio(0.76f)
        .onSizeChanged { cardWidthPx = it.width.toFloat() }
        .graphicsLayer {
          val offsetX = swipeOffset.value
          val dismissFraction =
            if (cardWidthPx > 0f) (abs(offsetX) / cardWidthPx).coerceIn(0f, 1f) else 0f
          translationX = offsetX
          alpha = (1f - (dismissFraction * 0.75f)).coerceIn(0.2f, 1f)
          rotationZ = (offsetX / 48f).coerceIn(-6f, 6f)
        }
        .then(
          if (!isSelectionMode) {
            Modifier.draggable(
              state = swipeDragState,
              orientation = Orientation.Horizontal,
              onDragStopped = { velocity ->
                val threshold = (cardWidthPx * 0.40f).coerceAtLeast(120f)
                if (abs(swipeOffset.value) > threshold || abs(velocity) > 1200f) {
                  val target = if (swipeOffset.value >= 0f) cardWidthPx * 1.2f else -cardWidthPx * 1.2f
                  swipeOffset.animateTo(target, tween(140))
                  onClose()
                } else {
                  swipeOffset.animateTo(
                    0f,
                    spring(
                      dampingRatio = Spring.DampingRatioNoBouncy,
                      stiffness = Spring.StiffnessMedium,
                    ),
                  )
                }
              },
            )
          } else {
            Modifier
          }
        )
        .clip(RoundedCornerShape(BrowserDimensions.CardRadius))
        .combinedClickable(
          onClick = onClick,
          onLongClick = onLongClick,
        )
        .testTag("tab_card_${tab.id}"),
    shape = RoundedCornerShape(BrowserDimensions.CardRadius),
    color = BrowserColors.BackgroundPrimary,
    border = BorderStroke(borderWidth, borderColor),
    shadowElevation = if (isActive || isSelected) 4.dp else 1.dp,
  ) {
    Column(modifier = Modifier.fillMaxSize()) {
      // Chromium/Brave Card Header Strip (favicon + single-line title + close/check)
      Row(
        modifier =
          Modifier.fillMaxWidth()
            .height(38.dp)
            .background(headerContainerColor)
            .padding(start = BrowserDimensions.Space8, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        TabCardFavicon(tab = tab)
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text =
            when {
              tab.isHomePage && tab.isPrivate ->
                stringResource(R.string.private_session_active_badge)
              tab.isHomePage -> stringResource(R.string.home_tab_title)
              else -> tab.title
            },
          style = BrowserTypography.Secondary.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        if (isSelectionMode) {
          Box(
            modifier = Modifier.size(36.dp),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector =
                if (isSelected) Icons.Rounded.CheckCircle
                else Icons.Rounded.RadioButtonUnchecked,
              contentDescription = null,
              tint = if (isSelected) accentColor else BrowserColors.TextSecondary,
              modifier = Modifier.size(20.dp),
            )
          }
        } else {
          IconButton(
            onClick = onClose,
            modifier = Modifier.size(36.dp).testTag("close_tab_${tab.id}"),
          ) {
            Icon(
              imageVector = ObsidianIcons.Close,
              contentDescription = stringResource(R.string.cd_close_tab),
              tint = BrowserColors.TextSecondary,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }

      HorizontalDivider(
        color = BrowserColors.BorderSubtle.copy(alpha = 0.6f),
        thickness = 0.6.dp,
      )

      // Brave/Chromium Tab Preview Body
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .weight(1f)
            .background(BrowserColors.SurfacePrimary),
      ) {
        val cachedThumbnail = remember(thumbnail) { thumbnail?.asImageBitmap() }
        when {
          cachedThumbnail != null && !tab.isHomePage -> {
            Image(
              bitmap = cachedThumbnail,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              alignment = Alignment.TopCenter,
              modifier = Modifier.fillMaxSize(),
            )
          }
          tab.isHomePage -> {
            TabHomeMiniPreview(isPrivate = tab.isPrivate)
          }
          else -> {
            TabFallbackWebPreview(tab = tab)
          }
        }

        if (tab.isPrivate) {
          Surface(
            modifier =
              Modifier.align(Alignment.BottomStart)
                .padding(BrowserDimensions.Space8)
                .testTag("tab_private_badge_${tab.id}"),
            shape = RoundedCornerShape(50),
            color = BrowserColors.IncognitoContainer,
            border =
              BorderStroke(
                0.8.dp,
                BrowserColors.IncognitoAccent.copy(alpha = 0.5f),
              ),
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
              Icon(
                imageVector = ObsidianIcons.Incognito,
                contentDescription = null,
                tint = BrowserColors.IncognitoAccent,
                modifier = Modifier.size(12.dp),
              )
              Text(
                text = stringResource(R.string.private_tab_badge),
                style = BrowserTypography.ShortcutLabel.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                color = BrowserColors.IncognitoAccent,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TabCardFavicon(tab: BrowserTabState) {
  val host = remember(tab.url) { UrlUtils.extractDisplayHost(tab.url) }
  var loadFailed by remember(tab.url) { mutableStateOf(tab.isHomePage || host.isBlank()) }

  when {
    tab.isHomePage && tab.isPrivate -> {
      Icon(
        imageVector = ObsidianIcons.Incognito,
        contentDescription = null,
        tint = BrowserColors.IncognitoAccent,
        modifier = Modifier.size(16.dp),
      )
    }
    tab.isHomePage -> {
      Icon(
        imageVector = ObsidianIcons.Home,
        contentDescription = null,
        tint = BrowserColors.AccentPrimary,
        modifier = Modifier.size(16.dp),
      )
    }
    !loadFailed && host.isNotBlank() -> {
      AsyncImage(
        model = "https://icons.duckduckgo.com/ip3/$host.ico",
        contentDescription = null,
        contentScale = ContentScale.Fit,
        onError = { loadFailed = true },
        modifier = Modifier.size(16.dp).clip(RoundedCornerShape(4.dp)),
      )
    }
    tab.isPrivate -> {
      Icon(
        imageVector = ObsidianIcons.Incognito,
        contentDescription = null,
        tint = BrowserColors.IncognitoAccent,
        modifier = Modifier.size(16.dp),
      )
    }
    else -> {
      Icon(
        imageVector = Icons.Rounded.Language,
        contentDescription = null,
        tint = BrowserColors.TextSecondary,
        modifier = Modifier.size(16.dp),
      )
    }
  }
}

@Composable
private fun TabHomeMiniPreview(isPrivate: Boolean) {
  if (isPrivate) {
    Box(
      modifier = Modifier.fillMaxSize().background(BrowserColors.BackgroundPrimary),
      contentAlignment = Alignment.Center,
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
          modifier = Modifier.size(48.dp),
          shape = CircleShape,
          color = BrowserColors.IncognitoContainer,
          border = BorderStroke(1.dp, BrowserColors.IncognitoAccent.copy(alpha = 0.4f)),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = ObsidianIcons.Incognito,
              contentDescription = null,
              tint = BrowserColors.IncognitoAccent,
              modifier = Modifier.size(24.dp),
            )
          }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
          text = stringResource(R.string.private_session_active_badge),
          style = BrowserTypography.Secondary.copy(fontWeight = FontWeight.Medium),
          color = BrowserColors.TextSecondary,
        )
      }
    }
  } else {
    Column(
      modifier =
        Modifier.fillMaxSize()
          .background(BrowserColors.BackgroundPrimary)
          .padding(BrowserDimensions.Space12),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      // Minimalist miniature homepage preview
      Box(
        modifier =
          Modifier.fillMaxWidth(0.85f)
            .height(22.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(BrowserColors.SurfaceElevated),
      )
      Spacer(modifier = Modifier.height(14.dp))
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(2) {
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(4) {
              Box(
                modifier =
                  Modifier.size(20.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(BrowserColors.SurfaceElevated),
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun TabFallbackWebPreview(tab: BrowserTabState) {
  val host = remember(tab.url) { UrlUtils.extractDisplayHost(tab.url).ifBlank { tab.title } }
  val monogram = host.firstOrNull()?.uppercaseChar()?.toString() ?: "W"

  Column(
    modifier =
      Modifier.fillMaxSize()
        .background(BrowserColors.BackgroundPrimary)
        .padding(BrowserDimensions.Space12),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Surface(
      modifier = Modifier.size(46.dp),
      shape = RoundedCornerShape(14.dp),
      color =
        if (tab.isPrivate) BrowserColors.IncognitoContainer else BrowserColors.SurfaceElevated,
      border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Text(
          text = monogram,
          style = BrowserTypography.ScreenTitle,
          color =
            if (tab.isPrivate) BrowserColors.IncognitoAccent else BrowserColors.AccentPrimary,
        )
      }
    }
    Spacer(modifier = Modifier.height(10.dp))
    Text(
      text = host,
      style = BrowserTypography.Secondary.copy(fontSize = 12.sp),
      color = BrowserColors.TextSecondary,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center,
    )
  }
}
