# OBSIDIAN — Chromium Extension Engine Integration: Deep Technical Research

**Scope & Status:** Pure technical research and architectural feasibility assessment only. No source code, Gradle configuration, Manifest, or WebView implementation in Obsidian has been modified.

---

## 1. Executive Summary & Core Technical Verdict

**Yes — Obsidian can integrate genuine Chrome Web Store ("Add to Chrome") extension support while retaining its existing Kotlin/Jetpack Compose UI, Room database, DataStore preferences, and Rust `adblock-rust` (`0.13.5`) engine, WITHOUT requiring a 100 GB local Chromium build setup.**

However, engineering evidence strictly eliminates every "easy" shortcut:
1. **Android System WebView (`android.webkit.WebView` + `androidx.webkit:webkit:1.18.0`) cannot run Chrome Extensions.** `//android_webview` strips the `//chrome` embedder layer, `Profile`, `ExtensionSystem`, `ExtensionService`, and `chrome.webstorePrivate`.
2. **No official or open-source drop-in `.aar` SDK exists.** Google deprecated and removed `WebLayer`; neither **Aerium Browser Core** (`aerium-browser-core`), **Titanium Browser** (`android-titanium-browser`), **Ultimatum**, nor **Kiwi Browser** ships an embeddable Maven AAR library.
3. **Candy Browser** and **Omni Browser** are **GeckoView (Firefox engine)** browsers, not Chromium; they run Mozilla-signed `.xpi` add-ons, not Chrome Web Store `.crx` extensions. **Lemur Browser** is proprietary/closed-source and non-reusable. **Kiwi Browser** was officially archived in January 2025.
4. **Upstream Chromium itself now builds desktop-grade extensions on Android (`ENABLE_DESKTOP_ANDROID_EXTENSIONS`, Chromium Bug `356905053`)** alongside active BSD-3-Clause downstream forks (**`gonzazoid/Ultimatum`**) and GPL forks (**`jqssun/android-titanium-browser`**, **`aerium-browser/aerium-browser-core`**).

The only technically sound, legally clean, storage-minimal architecture for Obsidian is:
- **Upstream Chromium (`ENABLE_DESKTOP_ANDROID_EXTENSIONS`) + selective BSD-3-Clause compatibility patches (Ultimatum / Kiwi reference)** compiled **remotely on ephemeral Google Compute Engine Spot VMs (~$1.15–$1.90/build, ~$0/month idle)** into a versioned prebuilt engine artifact (`obsidian-chromium-engine.aar` for `arm64-v8a`), consumed by Obsidian's existing Kotlin/Jetpack Compose `:app` via an `EngineController` abstraction.

---

## 2. Audit of the Existing OBSIDIAN Android Codebase

*(Verified directly from `/app`, `/gradle/libs.versions.toml`, `/ARCHITECTURE.md`, and `/PROJECT.md` on disk.)*

### 2.1 Platform, Toolchain & Dependency Inventory
| Layer | Verified Implementation in Workspace |
| :--- | :--- |
| **Application ID & SDK** | `com.aistudio.obsidianbrowser.kxmpzq` (`namespace = "com.example"`), `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1` (`/app/build.gradle.kts`) |
| **Build & Language** | AGP `9.1.1`, Kotlin `2.2.10`, KSP `2.3.5`, Java 11 bytecode target, single `:app` module (`/settings.gradle.kts`, `/gradle/libs.versions.toml`) |
| **UI Framework** | Jetpack Compose BOM `2024.09.00`, Material 3 custom dark `#191B28` theme (`ui/theme/*`), type-safe `@Serializable` Navigation Compose (`navigation/BrowserNavHost.kt`), `coil-compose:2.7.0` |
| **Persistence & Background** | Room `2.7.0` (`BrowserDatabase` v5: `shortcuts`, `bookmarks`, `history`, `downloads`, `saved_tabs`, `filter_lists`, `site_protection_policies`), DataStore Preferences `1.1.7`, WorkManager `2.12.0` |
| **Browser Rendering Engine** | Android System WebView + `androidx.webkit:webkit:1.18.0` via per-tab `WebView` pool (`engine/WebViewController.kt`) and locked-down staging WebViews (`engine/PopupStagingCoordinator.kt`) |
| **Native JNI AdBlock Core** | Rust crate `/native/obsidian-adblock/` wrapping `brave/adblock-rust` `0.13.5` (pinned `63a36712ee71be732447fd0fb3d6374f0d0003f4`) + custom `surrogates.rs`; prebuilt `.so` in `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/libobsidian_adblock.so`, bridged via `engine/adblock/AdBlockBridge.kt` |
| **Privacy & Security Subsystems** | P12 (`HttpsUpgradeManager`, `SslErrorInfo`, `WebViewSecurityBridge`), P13–P19 (`AdBlockRuntime`, `WebViewRequestInterceptor`, `ServiceWorkerRequestInterceptor`, `SubresourceRewriteTransport`, `CosmeticInjectionController`, `ScriptletRegistry`, `CspRuleIndex`, `NavigationFilter`, `MainFrameRedirectTracker`, `ProceduralCosmeticEngine`), P20 (`WebSocketRuleIndex`, `WebRtcPrivacyPolicy`, `DnsPrivacyMonitor`, `TrackerDomainGuard`, `CookieHardeningPolicy`), P21 (`FingerprintProtectionPolicy`, `FingerprintProtectionScriptBuilder`), P23 (`PrivateSessionCoordinator` session-scoped `MULTI_PROFILE`) |

### 2.2 What Depends on `android.webkit.WebView` vs. What Is Decoupled
- **Decoupled & Directly Retainable (~55–60% of codebase):**
  - All Jetpack Compose screens (`HomePageContent`, `TabsScreen`, `BookmarksScreen`, `HistoryScreen`, `DownloadsScreen`, `SettingsScreen`, `AdBlockSettingsScreen`, `FilterListsScreen`), `ui/components/*`, `ui/theme/*`, and `BrowserNavHost`.
  - Entire Room schema (`BrowserDatabase`, `BrowserDao`, `BrowserEntities`) and `BrowserRepository` + `BrowserPreferences`.
  - Pure-Kotlin policy/filter state machines: `UrlUtils`, `AdBlockPolicy`, `FilterListManager`/`Storage`/`Downloader`/`Validator`, `NativeAdBlockEngine` (`libobsidian_adblock.so`), `DnsPrivacyMonitor`, `PrivateSessionCoordinator` state machine, and `BrowserViewModel` UI state orchestration (once decoupled from direct `android.webkit.WebView` callbacks).
- **Coupled Directly to `android.webkit.WebView` / `androidx.webkit`:**
  - `WebViewController.kt` (creates `WebView`, `WebViewClientCompat`, `WebChromeClient`, `DownloadListener`, `WebSettingsCompat`, `WebViewCompat.addDocumentStartJavaScript`, `ProfileStore`).
  - `PopupStagingCoordinator.kt` (offscreen `WebView` staging).
  - `BrowserScreen.kt` (hosts `AndroidView(factory = { webViewController.getOrCreateWebView(...) })` and `customView` overlay).
  - `ServiceWorkerRequestInterceptor.kt` (`ServiceWorkerControllerCompat`), `WebViewSecurityBridge.kt`, and JS-shim injectors (`CosmeticInjectionController`, `WebRtcPrivacyPolicy`, `FingerprintProtectionScriptBuilder`).

---

## 3. Why Android System WebView Cannot Support Chrome Extensions

In Chromium's source tree (`//src`), target boundaries are strict:

| Chromium Target | Underlying Layer | Extension Support | Architectural Reason |
| :--- | :--- | :--- | :--- |
| **`//android_webview`** (`SystemWebView`) | `//content` + `//components` (minimal) | **None** | Excludes `//chrome` layer entirely; no `Profile`, no `ExtensionSystem`, no `ExtensionService`, no extension renderer IPC or `chrome-extension://` scheme handler (`AwContentBrowserClient`). |
| **`content_shell_apk`** | `//content/shell` | **None** | Minimal Blink/Content harness lacking `//chrome` profile, permissions UI, and `//extensions`. |
| **`weblayer`** *(Deprecated)* | `//weblayer` | **None (Removed)** | Explicitly barred arbitrary extensions; deprecated and removed from upstream Chromium. |
| **`chrome_public_apk`** (Mobile default) | `//chrome/android` | **Compiled Out** | Standard mobile Chrome builds with `enable_extensions = false` and `enable_desktop_android_extensions = false`; `!BUILDFLAG(IS_ANDROID)` guards exclude desktop extension subsystems. |
| **`chrome_public_apk` + Extensions** (`ENABLE_DESKTOP_ANDROID_EXTENSIONS` / Fork) | `//chrome` + `//extensions` + `//chrome/browser/ui/android/extensions` | **Supported** | Compiles `//extensions/browser`, `//extensions/renderer`, `ExtensionService`, `CrxInstaller`, `webstorePrivate`, `ExtensionActionsBridge`, and `ExtensionActionPopup`. |

**Critical Consequence:** Adding genuine Chrome extensions to Obsidian **requires replacing `WebView` with a `//chrome` + `//extensions`-compiled Chromium engine** at the browser-tab rendering layer (while Obsidian can optionally keep `WebView` unused or fallback-only, though keeping two browser engines hurts APK size; per user instructions WebView is not deleted during this research phase).

---

## 4. Field Survey of Open-Source & Commercial Projects

Every candidate identified in the brief plus newly discovered upstream/community projects was verified by source architecture, build system, engine base, MV2/MV3 capability, and license:

| Project | Repo / URL | Engine & Last Verified Activity | Upstream Chromium | License | Genuine CWS "Add to Chrome" | Status Verdict for Obsidian |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Upstream Chromium Desktop Android** | `chromium.googlesource.com/chromium/src` (Bug `356905053`) | Chromium **active daily** (2025–2026) | M135–M147+ (`main`) | **BSD-3-Clause** | Experimental / CWS desktop UA/width check; MV3 only | **Cleanest upstream extension runtime (`ENABLE_EXTENSIONS_CORE`)** |
| **Ultimatum** | `github.com/gonzazoid/Ultimatum` | Chromium (**active**, tracked through M134 → M147.0.7727.93) | M147+ | **BSD-3-Clause** | **Yes** (`enable_desktop_android_extensions = true`, popup/UI/CWS/MV2+MV3 patches) | **Best BSD-3-Clause reference & patch source** |
| **Titanium Browser** | `github.com/jqssun/android-titanium-browser` (+ `android-titanium-extension`) | Vanadium/Chromium (**active** 2025–2026, v140–150+ track) | Vanadium / modern M140+ | **GPL-2.0** (Vanadium **GPL-2.0-only**) | **Yes** (with Desktop Site mode; MV2 + MV3; companion extension for Edge/Opera) | **Strong product, but GPL-2.0-only Vanadium copyleft** |
| **Aerium Browser Core** | `github.com/aerium-browser/aerium-browser-core` | Pure Chromium (`chromium.pin`, **active** 2025–2026) | Latest pinned upstream | **GPL-3.0** (`aerium-UI` is private) | **Yes** (CWS, Edge, Opera, `.crx`; toolbar & popups; MV3 uBO Lite verified) | **Clean core/UI split pattern, but GPL-3.0 copyleft** |
| **Elixir Browser** | `github.com/SF-FLAM/ElixirBrowser` | Chromium (**active**, v144.0.7559.76 builds in 2026) | M144+ | Open source (solo Chromium fork; verify file headers before reuse) | **Yes** (Kiwi-inspired CWS & MV3) | Reference only (solo bus factor) |
| **Kiwi Browser** | `github.com/kiwibrowser/src.next` & `chromium_extension_patches` | Chromium (~M132 max) | M132 | **BSD-3-Clause** | **Yes** (legacy Kiwi extensions + DevTools) | **Archived Jan 2025**; logic migrated to Edge Canary |
| **Mises Browser Core** | `github.com/mises-id/mises-browser-core` | Chromium (M105+ mirror lineage) | Legacy (~M105 mirror) | Mixed **GPL-3.0 / MPL-2.0 / BSD-3-Clause** | **Yes** (Kiwi-lineage Web3 extensions) | Too outdated & Web3-entangled |
| **`wchen342/chromium-android-extension`** | `github.com/wchen342/chromium-android-extension` | Chromium **88.0.4324.182** | M88 (2021) | Open source patch series | M88 era only | **Obsolete & insecure** (CVE risk) |
| **Candy Browser** | `github.com/sk2andy/candy-browser` | **Mozilla GeckoView** + optional System WebView (**active**) | N/A (GeckoView) | **MPL-2.0** | **No** (Mozilla `.xpi` only) | **Disqualified** (not Chromium / no CWS) |
| **Omni Browser** | `github.com/REBEL-ROOT/omni-browser` | **Mozilla GeckoView** (**active**) | N/A (GeckoView) | **GPL-3.0** + Trademark | **No** (GeckoView `.xpi` only) | **Disqualified** (not Chromium / no CWS) |
| **Lemur Browser** | `lemurbrowser.com` | Chromium (closed source) | Proprietary Chromium | **Proprietary** | **Yes** (in closed binary) | **Disqualified** (zero public source) |
| **Edge Canary / Quetta / Yandex** | Commercial Android APKs | Chromium (closed source) | Proprietary | **Proprietary** | Edge (`Install by ID`), Quetta/Yandex (CWS) | **Disqualified** (closed source) |

*(Detailed file/directory/architecture evidence for each candidate is documented in `/ENGINE_COMPARISON.md`.)*

---

## 5. High-Level Architectural Recommendation

**Recommended Strategy:** **Path A/Hybrid — Build a BSD-3-Clause Prebuilt Engine AAR (`obsidian-chromium-engine`) in Remote Cloud Spot VMs, Integrated Behind Obsidian's Existing Kotlin/Compose UI.**

1. **Preserve Obsidian's Kotlin/Compose UI & Data Stack:** Retain Obsidian's Jetpack Compose screens (`#191B28`), Room database, DataStore preferences, `FilterListManager`, `DnsPrivacyMonitor`, `PrivateSessionCoordinator` logic, and Rust `libobsidian_adblock.so`.
2. **Introduce a `BrowserEngine` Interface:** Abstract `WebViewController` behind an engine interface in Obsidian `:app`, migrating `WebView` tabs to Chromium `WebContents` + `ExtensionActionsBridge` + `ExtensionActionPopup` surfaces packaged inside a prebuilt `obsidian-chromium-engine.aar` (built from **upstream Chromium `ENABLE_DESKTOP_ANDROID_EXTENSIONS = true`** + permissive **BSD-3-Clause** compatibility patches from `gonzazoid/Ultimatum` / `kiwibrowser` where needed — **avoiding GPLv2/GPLv3 viral obligations** from Titanium/Vanadium and Aerium).
3. **Avoid 100 GB Local Builds:** Use an ephemeral **Google Compute Engine Spot VM** (`n2-highcpu-32` / `c3-highcpu-44`, 150 GB `pd-ssd`, ~$1.15–$1.90 per clean build, ~$0/month idle) + GitHub Releases / GCS artifact publishing for the `arm64-v8a` engine AAR (`obsidian-chromium-engine-arm64.aar`). Daily Obsidian UI/Kotlin development stays inside lightweight Gradle / AI Studio Build in <1 minute.

### Direct Answers to Executive Decision Questions (A–H)
- **A. Can OBSIDIAN achieve genuine Chrome Web Store "Add to Chrome" installation?** **Yes**, using Chromium's native `//extensions` + `chrome.webstorePrivate` + `ExtensionInstallPrompt` + `CrxInstaller` (with CWS desktop UA / viewport compatibility, verified in `WEBSTORE_INSTALLATION_VERIFICATION.md`).
- **B. Which engine implementation is the best foundation?** **Upstream Chromium (`ENABLE_DESKTOP_ANDROID_EXTENSIONS = true`, `ENABLE_EXTENSIONS_CORE`) augmented with selective BSD-3-Clause patches (Ultimatum/Kiwi)** — NOT Titanium (GPL-2.0-only Vanadium), NOT Aerium (GPL-3.0 + private UI), NOT Candy/Omni (GeckoView).
- **C. Can we preserve our existing Kotlin/Compose interface?** **Yes.** UI, navigation, `#191B28` design system, Room bookmarks/history/downloads/site policies, and DataStore settings are retained and wired to the new engine module via a clean Kotlin/JNI bridge.
- **D. Can we avoid a 100 GB local build environment?** **Yes.** Prebuilt engine AARs generated on disposable cloud Spot VMs mean local/AI Studio machines never hold Chromium's `src/` or `out/` trees.
- **E. Can we build remotely without unreasonable costs?** **Yes.** ~**$1.20–$2.00 per clean Chromium release build** and **<$0.50 per incremental build** on GCP Spot VMs (`n2-highcpu-32`/`c3-highcpu-44`), eliminating GitHub Actions' 14 GB/45 GB disk and 6-hour timeout walls.
- **F. What is the minimum viable migration?** Compile an `arm64-v8a` Chromium engine target with `enable_desktop_android_extensions = true`, package `WebContents` tab rendering + `ExtensionActionsBridge` + `ExtensionActionPopup` + `ExtensionInstallDialog` into an AAR, and swap `WebViewController` for `ChromiumEngineController` in `BrowserScreen`.
- **G. What functionality would we lose or need to rewrite?** All `android.webkit.WebView`-specific hooks (`WebViewRequestInterceptor`, `ServiceWorkerRequestInterceptor`, `SubresourceRewriteTransport`, `CosmeticInjectionController`, `WebRtcPrivacyPolicy` JS shim, `FingerprintProtectionScriptBuilder` JS shim, `HttpsUpgradeManager` navigation interceptor, `WebViewPrivacyBridge`) must be **rewritten against native Chromium C++/Mojo/ContentSettings/OTR Profile APIs** (most become *stronger* at the C++ layer). Custom `WebView` staging (`PopupStagingCoordinator`) is replaced by native Chromium popup blocking & tab creation.
- **H. What should the first implementation phase accomplish?** Provision the reproducible cloud build pipeline (GCP Spot VM script + `chromium.pin` + `args.gn` with `enable_desktop_android_extensions = true`), verify an `arm64-v8a` Chromium APK/AAR boots `WebContents`, opens `chromewebstore.google.com`, executes `webstorePrivate.beginInstallWithManifest3`, and installs/runs an MV3 extension popup (`uBlock Origin Lite`) before touching Obsidian's production Kotlin screens.
