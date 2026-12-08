# AGENTS.md — Development Rules & Coding Agent Behavior

## Project Identity
- **Project:** Obsidian — Native Android Browser
- **Language:** Kotlin exclusively
- **UI Framework:** Jetpack Compose with Material 3 light-first (`#FFFFFF` default) and `#191B28` dark custom design system
- **Browser Engine:** Android System WebView (Blink) + AndroidX WebKit

## Core Architectural & Code Rules
1. Keep responsibilities strictly separated across `ui`, `engine`, `data`, `navigation`, and `ui/theme`.
2. Never place browser WebView logic or Room/DataStore database calls inside `@Composable` functions.
3. Avoid unnecessary abstraction layers (do not add per-table repository interfaces, factories, or speculative packages unless solving a genuine problem).
4. Reuse existing design tokens (`BrowserColors`, `BrowserTypography`, `BrowserDimensions`) and shared components (`BrowserComponents.kt`, `BrowserBrandIcons.kt`) across every screen.
5. Maintain `testTag` modifiers (`snake_case`) and non-null `contentDescription` attributes for interactive components.
6. Ensure minimum `48.dp` touch targets and proper `WindowInsets` (`statusBarsPadding`, `navigationBarsPadding`) for edge-to-edge rendering.

## Visual & Homepage Governance
- Default to clean white (`#FFFFFF`) across the homepage and all screens, switching to the `#191B28` dark visual palette when the user enables **Dark theme** in Settings.
- Keep the homepage clean on solid `BrowserColors.BackgroundPrimary` without wallpaper.
- Never display `"Speed Dial"` or `"New Tab"` labels on the homepage.
- Preserve the homepage element inventory:
  - Top address/search bar with search and microphone icons, flame burn control, and overflow menu.
  - Horizontal navigation strip with Bookmarks, History, and circular Add button.
  - Eight initial shortcut tiles in exact order: Google, YouTube, Wikipedia, GitHub, Amazon, Reddit, Maps, Add.
  - Bottom toolbar with Back, Forward, Home, Tabs count badge, and Menu.

## Verification & Documentation Discipline
- Compile with `compile_applet` and run JVM/Robolectric tests with `gradle :app:testDebugUnitTest`.
- Never claim tests passed without executing them.
- Keep `AGENTS.md`, `PROJECT.md`, `ARCHITECTURE.md`, `UI_DESIGN_SYSTEM.md`, and `TASKS.md` accurate to the implemented codebase.
