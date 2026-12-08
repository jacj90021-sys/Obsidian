# UI_DESIGN_SYSTEM.md — Visual Design System Specification

## Color Tokens (`BrowserColors` via `LocalBrowserColors`)
- **Light Theme (Default, `darkWebContent = false`):**
  - `BackgroundPrimary`: `#FFFFFF` (Main white canvas across homepage and all screens)
  - `SurfacePrimary`: `#F5F7FB` (Bottom toolbar, headers, list cards, modal sheets/dialogs)
  - `SurfaceElevated`: `#EBEEF5` (Address bar pill, navigation strip chips, active tab cards)
  - `SurfaceHover`: `#E0E5F0`, `BorderSubtle`: `#D5DCE9`, `BorderFocused`: `#2563EB`
  - `TextPrimary`: `#141724`, `TextSecondary`: `#525A72`, `TextMuted`: `#8C95AD`
  - `IconActive`: `#1E2438`, `IconDisabled`: `#B3BACB`
  - `AccentPrimary`: `#2563EB`, `AccentContainer`: `#E4ECFF`, `FlameAccent`: `#E65322`, `FlameContainer`: `#FFEFE9`
  - `SecureGreen`: `#15803D`, `DangerRed`: `#DC2626`
  - `ShortcutTileLight`: `#FFFFFF`, `ShortcutTileDark`: `#F0F3F9`, `ShortcutTileBrandBorder`: `#D5DCE9`
- **Dark Theme (`darkWebContent = true` in Settings -> Dark theme):**
  - `BackgroundPrimary`: `#191B28`, `SurfacePrimary`: `#212434`, `SurfaceElevated`: `#282C3F`, `SurfaceHover`: `#31364D`
  - `BorderSubtle`: `#343950`, `BorderFocused`: `#6C9BFF`
  - `TextPrimary`: `#F3F5FA`, `TextSecondary`: `#A2A8C0`, `TextMuted`: `#6B728E`
  - `IconActive`: `#E6E9F4`, `IconDisabled`: `#4F556E`
  - `AccentPrimary`: `#6C9BFF`, `AccentContainer`: `#253252`, `FlameAccent`: `#FF7849`, `FlameContainer`: `#3A2426`
  - `SecureGreen`: `#4ADE80`, `DangerRed`: `#FF5C6C`
  - `ShortcutTileLight`: `#FFFFFF`, `ShortcutTileDark`: `#262A3D`, `ShortcutTileBrandBorder`: `#FFFFFF`

## Typography (`BrowserTypography` — Roboto)
- `ScreenTitle`: `20.sp` SemiBold / `26.sp` line height
- `SectionTitle`: `15.sp` SemiBold / `20.sp` line height
- `Body`: `15.sp` Regular / `22.sp` line height
- `Secondary`: `13.sp` Regular / `18.sp` line height
- `ButtonLabel`: `14.sp` Medium / `18.sp` line height
- `ShortcutLabel`: `12.sp` Regular / `16.sp` line height
- `AddressBar`: `15.sp` Regular / `20.sp` line height
- `TabBadge`: `11.sp` Bold / `12.sp` line height

## Spacing & Dimensions (`BrowserDimensions`)
- **Spacing Scale:** `4.dp`, `8.dp`, `12.dp`, `16.dp`, `20.dp`, `24.dp`, `32.dp`
- **Horizontal Screen Margin:** `16.dp`
- **Minimum Touch Target:** `48.dp` on all buttons and icon controls
- **Radii:** Address bar `26.dp`, Bottom bar top corners `18.dp`, Shortcut tiles & cards `16.dp`, Chips `20.dp`, Dialogs `24.dp`
- **Component Sizes:** Address bar `46.dp` height, Bottom bar `56.dp` height, Top header `56.dp` height, Shortcut tile `60.dp`, Circular add button `36.dp` visual inside `48.dp` touch target

## Reusable Components
- `BrowserAddressTopBar`: Search/HTTPS icon, URL/search input, voice mic / reload / clear button, custom `ic_flame` burn icon, Overflow menu icon.
- `HorizontalNavStrip`: Bookmarks chip, History chip, Circular Add shortcut button.
- `ShortcutTile` + `BrandShortcutLogo`: 4-column x max-3-row (`12`/page) paginated grid tile rendering official Android Vector Drawables (`ic_brand_google`, `ic_brand_youtube`, `ic_brand_wikipedia`, `ic_brand_github`, `ic_brand_amazon`, `ic_brand_reddit`, `ic_brand_maps`), `Coil` favicons for custom shortcuts, and trailing `Add` (moving onto the automatically created empty next page whenever a page fills all `12` shortcut slots).
- `ShortcutPageIndicator` + `ShortcutOptionsDialog`: Centered horizontal pagination indicator (`<= 5` visible `28.dp` x `48.dp` tappable slots with spring-animated sliding window, pill-width/color active indicator, and edge-overflow scaling/alpha) plus unified dark `AlertDialog` for Open in new tab, Edit, Move earlier/later, and Remove actions.
- `BrowserBottomBar`: Back `<`, Forward `>`, Home `⌂`, `TabCountIcon` `[N]`, Menu `☰`.
- `BrowserTopHeader` & `EmptyStateView`: Unified flat header (`BackgroundPrimary` with `0.8.dp` hairline divider) and empty states across Tabs, Bookmarks, History, Downloads, Settings, Data Clearing, and Automatic Data Clearing screens.
- `SettingsComponents` & `SettingsDialogs`: Restrained flat Material 3 Settings hierarchy (`SettingsSectionHeader` in `AccentPrimary` `13.sp` SemiBold, `SettingsGroupDivider`, `SettingsNavigationRow`, `SettingsToggleRow`, `SettingsStatusRow`, `SettingsRadioRow` with `22.dp` outlined icons, `48.dp` minimum touch targets, `widthIn(max = 640.dp)` wide-screen centering, and picker/notices dialogs).
- `BurnConfirmDialog`: Flame confirmation modal summarizing configured Fire categories, sign-out impact, downloaded-files deletion danger warning, active-downloads caution, and a direct link to Data Clearing settings.
