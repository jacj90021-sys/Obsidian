# UI_DESIGN_SYSTEM.md — Visual Design System Specification

## Color Tokens (`BrowserColors`)
- `BackgroundPrimary`: `#191B28` (Main canvas across homepage and all screens)
- `SurfacePrimary`: `#212434` (Bottom toolbar, headers, list cards, modal sheets/dialogs)
- `SurfaceElevated`: `#282C3F` (Address bar pill, navigation strip chips, Add tile, active tab cards)
- `SurfaceHover`: `#31364D` (Interactive hover/pressed surface)
- `BorderSubtle`: `#343950` (`1.dp` borders on pills, cards, chips, and bottom toolbar)
- `BorderFocused`: `#6C9BFF` (Focused address bar border)
- `TextPrimary`: `#F3F5FA`
- `TextSecondary`: `#A2A8C0`
- `TextMuted`: `#6B728E`
- `IconActive`: `#E6E9F4`
- `IconDisabled`: `#4F556E`
- `AccentPrimary`: `#6C9BFF`
- `AccentContainer`: `#253252`
- `FlameAccent`: `#FF7849`
- `FlameContainer`: `#3A2426`
- `SecureGreen`: `#4ADE80`
- `DangerRed`: `#FF5C6C`
- `ShortcutTileLight`: `#FFFFFF` (Brand logo tiles)
- `ShortcutTileDark`: `#262A3D` (Add tile & custom shortcuts)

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
- `ShortcutTile` + `BrandShortcutLogo`: 4-column grid tile rendering official Android Vector Drawables (`ic_brand_google`, `ic_brand_youtube`, `ic_brand_wikipedia`, `ic_brand_github`, `ic_brand_amazon`, `ic_brand_reddit`, `ic_brand_maps`), `Coil` favicons for custom shortcuts, and `Add`.
- `BrowserBottomBar`: Back `<`, Forward `>`, Home `⌂`, `TabCountIcon` `[N]`, Menu `☰`.
- `BrowserTopHeader` & `EmptyStateView`: Unified header and empty states across Tabs, Bookmarks, History, Downloads, Settings, Data Clearing, and Automatic Data Clearing screens.
- `BurnConfirmDialog`: Flame confirmation modal summarizing configured Fire categories, sign-out impact, downloaded-files deletion danger warning, active-downloads caution, and a direct link to Data Clearing settings.
