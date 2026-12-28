package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DataClearCategory
import com.example.data.DataClearingPresets
import com.example.data.QuickAccessDefaults
import com.example.data.QuickAccessKind
import com.example.data.QuickAccessShortcut
import com.example.engine.PageZoomScriptBuilder
import com.example.engine.UrlUtils
import com.example.ui.theme.BrowserColors
import com.example.ui.theme.BrowserDimensions
import com.example.ui.theme.BrowserTypography

@Composable
fun BrowserAddressTopBar(
  addressInput: String,
  currentUrl: String?,
  isEditing: Boolean,
  isLoading: Boolean,
  onAddressChange: (String) -> Unit,
  onFocusChange: (Boolean) -> Unit,
  onSubmit: () -> Unit,
  onVoiceSearchClick: () -> Unit,
  onReloadOrStopClick: () -> Unit,
  onBurnClick: () -> Unit,
  onOverflowClick: () -> Unit,
  modifier: Modifier = Modifier,
  isPrivate: Boolean = false,
) {
  val isHomePage = currentUrl.isNullOrBlank()
  val displayText =
    when {
      isEditing -> addressInput
      isHomePage -> ""
      else -> UrlUtils.extractDisplayHost(currentUrl)
    }
  val isSecure = UrlUtils.isSecureUrl(currentUrl)

  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(
          start = BrowserDimensions.ScreenHorizontalPadding,
          end = BrowserDimensions.Space8,
          top = BrowserDimensions.Space8,
          bottom = BrowserDimensions.Space8,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Surface(
      modifier =
        Modifier.weight(1f)
          .height(BrowserDimensions.AddressBarHeight)
          .testTag("address_bar_pill"),
      shape = RoundedCornerShape(BrowserDimensions.AddressBarRadius),
      color =
        if (isPrivate && !isEditing) BrowserColors.IncognitoContainer.copy(alpha = 0.55f)
        else BrowserColors.SurfaceElevated,
      border =
        BorderStroke(
          BrowserDimensions.BorderWidth,
          when {
            isEditing -> BrowserColors.BorderFocused
            isPrivate -> BrowserColors.IncognitoAccent.copy(alpha = 0.65f)
            else -> BrowserColors.BorderSubtle
          },
        ),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = BrowserDimensions.Space12),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (isPrivate) {
          Icon(
            imageVector = ObsidianIcons.Incognito,
            contentDescription = stringResource(R.string.private_session_cd_indicator),
            tint = BrowserColors.IncognitoAccent,
            modifier = Modifier.size(20.dp).testTag("private_mode_indicator"),
          )
          Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
        }
        Icon(
          imageVector =
            if (!isEditing && !isHomePage && isSecure) Icons.Rounded.Lock
            else ObsidianIcons.Search,
          contentDescription = null,
          tint =
            if (!isEditing && !isHomePage && isSecure) BrowserColors.SecureGreen
            else BrowserColors.TextSecondary,
          modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(BrowserDimensions.Space8))

        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
          if (displayText.isEmpty()) {
            Text(
              text = stringResource(R.string.search_or_type_url),
              style = BrowserTypography.AddressBar,
              color = BrowserColors.TextSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
          BasicTextField(
            value = displayText,
            onValueChange = onAddressChange,
            singleLine = true,
            textStyle = BrowserTypography.AddressBar.copy(color = BrowserColors.TextPrimary),
            cursorBrush = SolidColor(BrowserColors.AccentPrimary),
            keyboardOptions =
              KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Go,
              ),
            keyboardActions = KeyboardActions(onGo = { onSubmit() }),
            modifier =
              Modifier.fillMaxWidth()
                .onFocusChanged { onFocusChange(it.isFocused) }
                .testTag("address_bar_input"),
          )
        }

        when {
          isEditing && addressInput.isNotEmpty() -> {
            IconButton(
              onClick = { onAddressChange("") },
              modifier = Modifier.size(36.dp).testTag("address_clear_button"),
            ) {
              Icon(
                imageVector = ObsidianIcons.Close,
                contentDescription = stringResource(R.string.cd_clear_address),
                tint = BrowserColors.TextSecondary,
                modifier = Modifier.size(20.dp),
              )
            }
          }
          !isHomePage && !isEditing -> {
            IconButton(
              onClick = onReloadOrStopClick,
              modifier = Modifier.size(36.dp).testTag("address_reload_button"),
            ) {
              Icon(
                imageVector = if (isLoading) ObsidianIcons.Close else ObsidianIcons.Reload,
                contentDescription =
                  stringResource(
                    if (isLoading) R.string.cd_stop_loading else R.string.cd_reload_page
                  ),
                tint = BrowserColors.TextSecondary,
                modifier = Modifier.size(22.dp),
              )
            }
          }
          else -> {
            IconButton(
              onClick = onVoiceSearchClick,
              modifier = Modifier.size(36.dp).testTag("voice_search_button"),
            ) {
              Icon(
                imageVector = ObsidianIcons.Mic,
                contentDescription = stringResource(R.string.cd_voice_search),
                tint = BrowserColors.TextSecondary,
                modifier = Modifier.size(22.dp),
              )
            }
          }
        }
      }
    }

    IconButton(
      onClick = onBurnClick,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("flame_burn_button"),
    ) {
      Icon(
        imageVector = ObsidianIcons.Flame,
        contentDescription = stringResource(R.string.cd_burn_data),
        tint = BrowserColors.TextSecondary,
        modifier = Modifier.size(BrowserDimensions.TopIconSize),
      )
    }

    IconButton(
      onClick = onOverflowClick,
      modifier = Modifier.minimumInteractiveComponentSize().testTag("overflow_menu_button"),
    ) {
      Icon(
        imageVector = ObsidianIcons.MoreVert,
        contentDescription = stringResource(R.string.cd_more_options),
        tint = BrowserColors.IconActive,
        modifier = Modifier.size(BrowserDimensions.TopIconSize),
      )
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HorizontalNavStrip(
  onBookmarksClick: () -> Unit,
  onHistoryClick: () -> Unit,
  onAddShortcutClick: () -> Unit,
  modifier: Modifier = Modifier,
  items: List<QuickAccessShortcut> = QuickAccessDefaults.defaultItems(),
  onDownloadsClick: () -> Unit = {},
  onWebsiteClick: (String) -> Unit = {},
  onItemLongClick: (QuickAccessShortcut) -> Unit = {},
) {
  val listState = rememberLazyListState()
  var previousItemCount by remember { mutableStateOf(items.size) }

  LaunchedEffect(items.size) {
    if (items.size > previousItemCount && items.isNotEmpty()) {
      listState.animateScrollToItem(items.lastIndex)
    }
    previousItemCount = items.size
  }

  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .padding(vertical = BrowserDimensions.Space8),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    LazyRow(
      state = listState,
      flingBehavior = ScrollableDefaults.flingBehavior(),
      contentPadding =
        PaddingValues(
          start = BrowserDimensions.ScreenHorizontalPadding,
          end = BrowserDimensions.Space4,
        ),
      horizontalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8),
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier.weight(1f).clipToBounds().testTag("quick_access_scroll_row"),
    ) {
      items(
        items = items,
        key = { item -> item.id },
      ) { item ->
        val icon =
          when (item.kind) {
            QuickAccessKind.BOOKMARKS -> ObsidianIcons.BookmarkStar
            QuickAccessKind.HISTORY -> ObsidianIcons.History
            QuickAccessKind.DOWNLOADS -> ObsidianIcons.Download
            QuickAccessKind.WEBSITE -> Icons.Rounded.Public
          }
        val label =
          when (item.kind) {
            QuickAccessKind.BOOKMARKS -> stringResource(R.string.bookmarks)
            QuickAccessKind.HISTORY -> stringResource(R.string.history)
            QuickAccessKind.DOWNLOADS -> stringResource(R.string.downloads)
            QuickAccessKind.WEBSITE -> item.title
          }
        val tag =
          when (item.kind) {
            QuickAccessKind.BOOKMARKS -> "nav_strip_bookmarks"
            QuickAccessKind.HISTORY -> "nav_strip_history"
            QuickAccessKind.DOWNLOADS -> "nav_strip_downloads"
            QuickAccessKind.WEBSITE -> "nav_strip_custom_${item.id}"
          }
        val clickAction: () -> Unit =
          when (item.kind) {
            QuickAccessKind.BOOKMARKS -> onBookmarksClick
            QuickAccessKind.HISTORY -> onHistoryClick
            QuickAccessKind.DOWNLOADS -> onDownloadsClick
            QuickAccessKind.WEBSITE -> { { onWebsiteClick(item.target) } }
          }
        NavStripChip(
          icon = icon,
          label = label,
          onClick = clickAction,
          onLongClick = { onItemLongClick(item) },
          modifier =
            Modifier.animateItem(
                fadeInSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                placementSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                fadeOutSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
              )
              .testTag(tag),
        )
      }
    }
    Box(
      modifier =
        Modifier.padding(
          start = BrowserDimensions.Space4,
          end = BrowserDimensions.ScreenHorizontalPadding,
        ),
      contentAlignment = Alignment.Center,
    ) {
      Surface(
        onClick = onAddShortcutClick,
        modifier =
          Modifier.minimumInteractiveComponentSize()
            .size(BrowserDimensions.QuickNavAddButtonSize)
            .testTag("nav_strip_add_button"),
        shape = CircleShape,
        color = BrowserColors.SurfaceElevated,
        border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = ObsidianIcons.Add,
            contentDescription = stringResource(R.string.cd_add_shortcut),
            tint = BrowserColors.IconActive,
            modifier = Modifier.size(20.dp),
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NavStripChip(
  icon: ImageVector,
  label: String,
  onClick: () -> Unit,
  onLongClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val pressScale by
    animateFloatAsState(
      targetValue = if (isPressed) 0.95f else 1f,
      animationSpec =
        spring(
          dampingRatio = Spring.DampingRatioMediumBouncy,
          stiffness = Spring.StiffnessMedium,
        ),
      label = "quick_access_chip_press_scale",
    )

  Surface(
    modifier =
      modifier
        .height(38.dp)
        .graphicsLayer {
          scaleX = pressScale
          scaleY = pressScale
        }
        .clip(RoundedCornerShape(BrowserDimensions.ChipRadius))
        .combinedClickable(
          interactionSource = interactionSource,
          indication = LocalIndication.current,
          onClick = onClick,
          onLongClick = onLongClick,
        ),
    shape = RoundedCornerShape(BrowserDimensions.ChipRadius),
    color = BrowserColors.SurfaceElevated,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
  ) {
    Row(
      modifier = Modifier.padding(horizontal = BrowserDimensions.Space12),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = BrowserColors.TextSecondary,
        modifier = Modifier.size(BrowserDimensions.ChipIconSize),
      )
      Text(
        text = label,
        style = BrowserTypography.Secondary,
        color = BrowserColors.TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShortcutTile(
  title: String,
  brandKey: String,
  url: String = "",
  onClick: () -> Unit,
  onLongClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val isAddTile = brandKey == "add"
  val isBrandLight =
    brandKey.lowercase() in setOf("google", "youtube", "wikipedia", "github", "amazon", "reddit", "maps")
  val tileColor =
    if (isBrandLight) BrowserColors.ShortcutTileLight else BrowserColors.ShortcutTileDark
  val borderColor =
    if (isBrandLight) BrowserColors.ShortcutTileBrandBorder else BrowserColors.BorderSubtle

  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val pressScale by
    animateFloatAsState(
      targetValue = if (isPressed) 0.94f else 1f,
      animationSpec =
        spring(
          dampingRatio = Spring.DampingRatioMediumBouncy,
          stiffness = Spring.StiffnessMedium,
        ),
      label = "shortcut_tile_press_scale",
    )

  Column(
    modifier =
      modifier
        .graphicsLayer {
          scaleX = pressScale
          scaleY = pressScale
        }
        .clip(RoundedCornerShape(BrowserDimensions.ShortcutTileRadius))
        .combinedClickable(
          interactionSource = interactionSource,
          indication = LocalIndication.current,
          onClick = onClick,
          onLongClick = onLongClick,
        )
        .padding(vertical = BrowserDimensions.Space4),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Surface(
      modifier = Modifier.size(BrowserDimensions.ShortcutTileSize),
      shape = RoundedCornerShape(BrowserDimensions.ShortcutTileRadius),
      color = tileColor,
      border = BorderStroke(BrowserDimensions.BorderWidth, borderColor),
      shadowElevation = if (isBrandLight) 2.dp else 0.dp,
    ) {
      Box(contentAlignment = Alignment.Center) {
        BrandShortcutLogo(brandKey = brandKey, title = title, url = url)
      }
    }
    Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
    Text(
      text = title,
      style = BrowserTypography.ShortcutLabel,
      color = if (isAddTile) BrowserColors.TextSecondary else BrowserColors.TextPrimary,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
fun BrowserBottomBar(
  canGoBack: Boolean,
  canGoForward: Boolean,
  tabCount: Int,
  onBackClick: () -> Unit,
  onForwardClick: () -> Unit,
  onHomeClick: () -> Unit,
  onTabsClick: () -> Unit,
  onMenuClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape =
      RoundedCornerShape(
        topStart = BrowserDimensions.BottomBarTopRadius,
        topEnd = BrowserDimensions.BottomBarTopRadius,
      ),
    color = BrowserColors.SurfacePrimary,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
  ) {
    Row(
      modifier =
        Modifier.fillMaxWidth()
          .navigationBarsPadding()
          .height(BrowserDimensions.BottomBarHeight)
          .padding(horizontal = BrowserDimensions.Space8),
      horizontalArrangement = Arrangement.SpaceEvenly,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      IconButton(
        onClick = onBackClick,
        enabled = canGoBack,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("bottom_back_button"),
      ) {
        Icon(
          imageVector = ObsidianIcons.ChevronLeft,
          contentDescription = stringResource(R.string.cd_back),
          tint = if (canGoBack) BrowserColors.IconActive else BrowserColors.IconDisabled,
          modifier = Modifier.size(BrowserDimensions.BottomIconSize),
        )
      }

      IconButton(
        onClick = onForwardClick,
        enabled = canGoForward,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("bottom_forward_button"),
      ) {
        Icon(
          imageVector = ObsidianIcons.ChevronRight,
          contentDescription = stringResource(R.string.cd_forward),
          tint = if (canGoForward) BrowserColors.IconActive else BrowserColors.IconDisabled,
          modifier = Modifier.size(BrowserDimensions.BottomIconSize),
        )
      }

      IconButton(
        onClick = onHomeClick,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("bottom_home_button"),
      ) {
        Icon(
          imageVector = ObsidianIcons.Home,
          contentDescription = stringResource(R.string.cd_home),
          tint = BrowserColors.IconActive,
          modifier = Modifier.size(BrowserDimensions.BottomIconSize),
        )
      }

      IconButton(
        onClick = onTabsClick,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("bottom_tabs_button"),
      ) {
        TabCountIcon(count = tabCount, tint = BrowserColors.IconActive)
      }

      IconButton(
        onClick = onMenuClick,
        modifier = Modifier.minimumInteractiveComponentSize().testTag("bottom_menu_button"),
      ) {
        Icon(
          imageVector = ObsidianIcons.Menu,
          contentDescription = stringResource(R.string.cd_menu),
          tint = BrowserColors.IconActive,
          modifier = Modifier.size(BrowserDimensions.BottomIconSize),
        )
      }
    }
  }
}

@Composable
fun BrowserTopHeader(
  title: String,
  onBackClick: () -> Unit,
  actionIcon: ImageVector? = null,
  actionContentDescription: String? = null,
  onActionClick: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  Column(modifier = modifier.fillMaxWidth()) {
    Surface(
      modifier = Modifier.fillMaxWidth(),
      color = BrowserColors.BackgroundPrimary,
    ) {
      Row(
        modifier =
          Modifier.fillMaxWidth()
            .statusBarsPadding()
            .height(BrowserDimensions.TopHeaderHeight)
            .padding(horizontal = BrowserDimensions.Space8),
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
        Spacer(modifier = Modifier.width(BrowserDimensions.Space4))
        Text(
          text = title,
          style = BrowserTypography.ScreenTitle,
          color = BrowserColors.TextPrimary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f).testTag("header_title"),
        )
        if (actionIcon != null && onActionClick != null) {
          IconButton(
            onClick = onActionClick,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("header_action_button"),
          ) {
            Icon(
              imageVector = actionIcon,
              contentDescription = actionContentDescription,
              tint = BrowserColors.IconActive,
              modifier = Modifier.size(BrowserDimensions.StandardIconSize),
            )
          }
        }
      }
    }
    androidx.compose.material3.HorizontalDivider(
      color = BrowserColors.BorderSubtle.copy(alpha = 0.65f),
      thickness = 0.8.dp,
    )
  }
}

@Composable
fun EmptyStateView(
  icon: ImageVector,
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.fillMaxWidth().padding(BrowserDimensions.Space32),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center,
  ) {
    Surface(
      modifier = Modifier.size(64.dp),
      shape = CircleShape,
      color = BrowserColors.SurfaceElevated,
      border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
    ) {
      Box(contentAlignment = Alignment.Center) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = BrowserColors.TextSecondary,
          modifier = Modifier.size(28.dp),
        )
      }
    }
    Spacer(modifier = Modifier.height(BrowserDimensions.Space16))
    Text(
      text = title,
      style = BrowserTypography.SectionTitle,
      color = BrowserColors.TextPrimary,
      textAlign = TextAlign.Center,
    )
    Spacer(modifier = Modifier.height(BrowserDimensions.Space8))
    Text(
      text = subtitle,
      style = BrowserTypography.Secondary,
      color = BrowserColors.TextSecondary,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
fun FindInPageBar(
  query: String,
  activeMatch: Int,
  totalMatches: Int,
  onQueryChange: (String) -> Unit,
  onPrevClick: () -> Unit,
  onNextClick: () -> Unit,
  onCloseClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val focusRequester = remember { FocusRequester() }
  val keyboardController = LocalSoftwareKeyboardController.current
  val hasQuery = query.isNotEmpty()
  val hasMatches = totalMatches > 0

  LaunchedEffect(Unit) {
    focusRequester.requestFocus()
    keyboardController?.show()
  }

  Surface(
    modifier = modifier.fillMaxWidth().testTag("find_in_page_bar"),
    color = BrowserColors.SurfacePrimary,
  ) {
    Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
      Row(
        modifier =
          Modifier.fillMaxWidth()
            .height(56.dp)
            .padding(start = BrowserDimensions.Space16, end = BrowserDimensions.Space4),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        BasicTextField(
          value = query,
          onValueChange = onQueryChange,
          singleLine = true,
          textStyle = BrowserTypography.Body.copy(color = BrowserColors.TextPrimary),
          cursorBrush = SolidColor(BrowserColors.AccentPrimary),
          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
          keyboardActions =
            KeyboardActions(
              onSearch = {
                if (hasQuery && hasMatches) {
                  onNextClick()
                }
                keyboardController?.hide()
              }
            ),
          modifier =
            Modifier.weight(1f)
              .padding(vertical = 8.dp)
              .focusRequester(focusRequester)
              .testTag("find_query_input"),
          decorationBox = { inner ->
            if (!hasQuery) {
              Text(
                text = stringResource(R.string.find_in_page_hint),
                style = BrowserTypography.Body,
                color = BrowserColors.TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
            inner()
          },
        )
        if (hasQuery) {
          Text(
            text =
              if (hasMatches) {
                stringResource(R.string.find_match_count, activeMatch, totalMatches)
              } else {
                stringResource(R.string.find_match_count, 0, 0)
              },
            style = BrowserTypography.Secondary.copy(fontFeatureSettings = "tnum"),
            color = if (hasMatches) BrowserColors.TextSecondary else BrowserColors.DangerRed,
            maxLines = 1,
            modifier =
              Modifier.padding(horizontal = BrowserDimensions.Space8).testTag("find_status"),
          )
        }
        Box(
          modifier =
            Modifier.width(1.dp)
              .height(24.dp)
              .background(BrowserColors.BorderSubtle),
        )
        IconButton(
          onClick = onPrevClick,
          enabled = hasMatches,
          modifier = Modifier.testTag("find_prev_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.KeyboardArrowUp,
            contentDescription = stringResource(R.string.cd_previous_match),
            tint = if (hasMatches) BrowserColors.IconActive else BrowserColors.IconDisabled,
          )
        }
        IconButton(
          onClick = onNextClick,
          enabled = hasMatches,
          modifier = Modifier.testTag("find_next_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = stringResource(R.string.cd_next_match),
            tint = if (hasMatches) BrowserColors.IconActive else BrowserColors.IconDisabled,
          )
        }
        IconButton(
          onClick = {
            keyboardController?.hide()
            onCloseClick()
          },
          modifier = Modifier.testTag("find_close_button"),
        ) {
          Icon(
            imageVector = ObsidianIcons.Close,
            contentDescription = stringResource(R.string.cd_close_find),
            tint = BrowserColors.IconActive,
            modifier = Modifier.size(BrowserDimensions.StandardIconSize),
          )
        }
      }
      HorizontalDivider(
        thickness = BrowserDimensions.BorderWidth,
        color = BrowserColors.BorderSubtle,
      )
    }
  }
}

@Composable
fun PageZoomBar(
  zoomPercent: Int,
  onZoomChange: (Int) -> Unit,
  onDecreaseClick: () -> Unit,
  onIncreaseClick: () -> Unit,
  onResetClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val clamped = PageZoomScriptBuilder.clampZoom(zoomPercent)
  val presets = PageZoomScriptBuilder.ZOOM_PRESETS
  val presetIndex = PageZoomScriptBuilder.nearestPresetIndex(clamped)
  val canDecrease = clamped > PageZoomScriptBuilder.PAGE_ZOOM_MIN
  val canIncrease = clamped < PageZoomScriptBuilder.PAGE_ZOOM_MAX
  val isDefaultZoom = clamped == PageZoomScriptBuilder.PAGE_ZOOM_DEFAULT

  Surface(
    modifier = modifier.fillMaxWidth().testTag("page_zoom_bar"),
    shape = RoundedCornerShape(24.dp),
    color = BrowserColors.SurfacePrimary,
    border = BorderStroke(BrowserDimensions.BorderWidth, BrowserColors.BorderSubtle),
    shadowElevation = 6.dp,
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .padding(
            start = BrowserDimensions.Space16,
            end = BrowserDimensions.Space8,
            top = BrowserDimensions.Space8,
            bottom = BrowserDimensions.Space8,
          ),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = stringResource(R.string.page_zoom_title),
          style = BrowserTypography.SectionTitle,
          color = BrowserColors.TextPrimary,
        )
        Spacer(modifier = Modifier.width(BrowserDimensions.Space8))
        Text(
          text = stringResource(R.string.page_zoom_percent, clamped),
          style =
            BrowserTypography.Body.copy(
              fontWeight = FontWeight.SemiBold,
              fontFeatureSettings = "tnum",
            ),
          color = if (isDefaultZoom) BrowserColors.TextSecondary else BrowserColors.AccentPrimary,
          modifier = Modifier.testTag("page_zoom_value_text"),
        )
        Spacer(modifier = Modifier.weight(1f))
        TextButton(
          onClick = onResetClick,
          enabled = !isDefaultZoom,
          modifier =
            Modifier.minimumInteractiveComponentSize()
              .testTag("page_zoom_reset_button"),
        ) {
          Text(
            text = stringResource(R.string.page_zoom_reset),
            style = BrowserTypography.ButtonLabel,
            color = if (isDefaultZoom) BrowserColors.TextMuted else BrowserColors.AccentPrimary,
          )
        }
      }
      Row(
        modifier = Modifier.fillMaxWidth().padding(end = BrowserDimensions.Space8),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        IconButton(
          onClick = onDecreaseClick,
          enabled = canDecrease,
          modifier = Modifier.testTag("page_zoom_decrease_button"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Remove,
            contentDescription = stringResource(R.string.cd_zoom_out),
            tint = if (canDecrease) BrowserColors.IconActive else BrowserColors.IconDisabled,
          )
        }
        Slider(
          value = presetIndex.toFloat(),
          onValueChange = { rawIndex ->
            val idx = rawIndex.toInt().coerceIn(0, presets.lastIndex)
            val nextPercent = presets[idx]
            if (nextPercent != clamped) {
              onZoomChange(nextPercent)
            }
          },
          valueRange = 0f..presets.lastIndex.toFloat(),
          steps = (presets.size - 2).coerceAtLeast(0),
          colors =
            SliderDefaults.colors(
              thumbColor = BrowserColors.AccentPrimary,
              activeTrackColor = BrowserColors.AccentPrimary,
              inactiveTrackColor = BrowserColors.BorderSubtle,
              activeTickColor = BrowserColors.BackgroundPrimary.copy(alpha = 0.5f),
              inactiveTickColor = BrowserColors.TextMuted.copy(alpha = 0.45f),
            ),
          modifier = Modifier.weight(1f).testTag("page_zoom_slider"),
        )
        IconButton(
          onClick = onIncreaseClick,
          enabled = canIncrease,
          modifier = Modifier.testTag("page_zoom_increase_button"),
        ) {
          Icon(
            imageVector = ObsidianIcons.Add,
            contentDescription = stringResource(R.string.cd_zoom_in),
            tint = if (canIncrease) BrowserColors.IconActive else BrowserColors.IconDisabled,
          )
        }
      }
    }
  }
}

@Composable
fun AddShortcutDialog(
  onDismiss: () -> Unit,
  onConfirm: (title: String, url: String) -> Unit,
  dialogTitle: String = stringResource(R.string.add_shortcut_title),
  initialTitle: String = "",
  initialUrl: String = "",
) {
  var title by remember(initialTitle) { mutableStateOf(initialTitle) }
  var url by remember(initialUrl) { mutableStateOf(initialUrl) }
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
        text = dialogTitle,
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
          modifier = Modifier.fillMaxWidth().testTag("shortcut_title_input"),
        )
        OutlinedTextField(
          value = url,
          onValueChange = { url = it },
          label = { Text(stringResource(R.string.shortcut_url_label)) },
          placeholder = { Text("https://example.com", color = BrowserColors.TextMuted) },
          singleLine = true,
          colors = fieldColors,
          modifier = Modifier.fillMaxWidth().testTag("shortcut_url_input"),
        )
      }
    },
    confirmButton = {
      Button(
        onClick = { onConfirm(title, url) },
        enabled = title.isNotBlank() && url.isNotBlank(),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
      ) {
        Text(stringResource(R.string.save), style = BrowserTypography.ButtonLabel)
      }
    },
    dismissButton = {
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
fun BurnConfirmDialog(
  onDismiss: () -> Unit,
  onConfirmBurn: () -> Unit,
  selectedCategories: Set<DataClearCategory> = DataClearingPresets.DEFAULT_FIRE_CATEGORIES,
  hasActiveDownloads: Boolean = false,
  onOpenDataClearingSettings: (() -> Unit)? = null,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    modifier = Modifier.testTag("burn_confirm_dialog"),
    icon = {
      Icon(
        imageVector = ObsidianIcons.Flame,
        contentDescription = null,
        tint = BrowserColors.FlameAccent,
        modifier = Modifier.size(32.dp),
      )
    },
    title = {
      Text(
        text = stringResource(R.string.burn_dialog_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(BrowserDimensions.Space8)) {
        if (selectedCategories.isEmpty()) {
          Text(
            text = stringResource(R.string.burn_dialog_nothing_selected),
            style = BrowserTypography.Body,
            color = BrowserColors.FlameAccent,
          )
        } else {
          val summaryText =
            if (selectedCategories == DataClearingPresets.DEFAULT_FIRE_CATEGORIES) {
              stringResource(R.string.burn_dialog_message)
            } else {
              val names =
                DataClearCategory.entries
                  .filter { it in selectedCategories }
                  .joinToString(", ") { it.displayLabel }
              "Deletes: $names."
            }
          Text(
            text = summaryText,
            style = BrowserTypography.Body,
            color = BrowserColors.TextSecondary,
          )
          if (DataClearCategory.COOKIES_AND_SITE_AUTH in selectedCategories) {
            Text(
              text = stringResource(R.string.burn_dialog_sign_out_warning),
              style = BrowserTypography.Secondary,
              color = BrowserColors.TextSecondary,
            )
          }
          if (DataClearCategory.DOWNLOADED_FILES in selectedCategories) {
            Text(
              text = stringResource(R.string.burn_dialog_downloaded_files_warning),
              style = BrowserTypography.Secondary,
              color = BrowserColors.DangerRed,
              modifier = Modifier.testTag("burn_downloaded_files_warning"),
            )
          }
          if (hasActiveDownloads) {
            Text(
              text = stringResource(R.string.burn_dialog_active_downloads_warning),
              style = BrowserTypography.Secondary,
              color = BrowserColors.FlameAccent,
              modifier = Modifier.testTag("burn_active_downloads_warning"),
            )
          }
        }
        if (onOpenDataClearingSettings != null) {
          TextButton(
            onClick = {
              onDismiss()
              onOpenDataClearingSettings()
            },
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            modifier = Modifier.testTag("burn_customize_button"),
          ) {
            Text(
              text = stringResource(R.string.data_clearing_customize_link),
              style = BrowserTypography.ButtonLabel,
              color = BrowserColors.AccentPrimary,
            )
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = onConfirmBurn,
        enabled = selectedCategories.isNotEmpty(),
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.FlameAccent,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        modifier = Modifier.testTag("burn_confirm_button"),
      ) {
        Text(stringResource(R.string.burn_now), style = BrowserTypography.ButtonLabel)
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("burn_cancel_button"),
      ) {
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
fun PrivateIsolationUnsupportedDialog(
  onDismiss: () -> Unit,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = BrowserColors.SurfacePrimary,
    shape = RoundedCornerShape(BrowserDimensions.DialogRadius),
    icon = {
      Icon(
        imageVector = Icons.Rounded.VisibilityOff,
        contentDescription = null,
        tint = BrowserColors.FlameAccent,
        modifier = Modifier.size(30.dp),
      )
    },
    title = {
      Text(
        text = stringResource(R.string.private_browsing_unavailable_title),
        style = BrowserTypography.ScreenTitle,
        color = BrowserColors.TextPrimary,
        textAlign = TextAlign.Center,
      )
    },
    text = {
      Text(
        text = stringResource(R.string.private_browsing_unavailable_desc),
        style = BrowserTypography.Body,
        color = BrowserColors.TextSecondary,
      )
    },
    confirmButton = {
      Button(
        onClick = onDismiss,
        colors =
          ButtonDefaults.buttonColors(
            containerColor = BrowserColors.AccentPrimary,
            contentColor = BrowserColors.BackgroundPrimary,
          ),
        modifier = Modifier.testTag("private_unsupported_ok_button"),
      ) {
        Text(stringResource(R.string.ok), style = BrowserTypography.ButtonLabel)
      }
    },
    modifier = Modifier.testTag("private_unsupported_dialog"),
  )
}
