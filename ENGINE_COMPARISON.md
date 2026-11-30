# ENGINE_COMPARISON.md — Detailed Analysis of Chromium & Alternative Extension Engines

**Methodology:** Evaluated every specified repository plus upstream Chromium (`android_desktop` / `ENABLE_DESKTOP_ANDROID_EXTENSIONS`) and discovered community forks (`Ultimatum`, `ElixirBrowser`, `Mises`, `wchen342`). Distinctions are strictly maintained between verified source architecture, experimentally tested behavior, and unverified/closed-source claims.

---

## 1. Comprehensive Project Comparison Matrix

| Project | Source URL | Engine & Base | Latest Verified Track | Last Activity Status | MV2 | MV3 | Genuine CWS Install | Reusable SDK / AAR? | License |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Upstream Chromium (`desktop_android`)** | `chromium.googlesource.com/chromium/src` | Pure Chromium (`//chrome` + `//extensions`) | M135–M147+ | **Active daily** (Google / Igalia, Bug `356905053`) | **Removed** (M138–142+ deprecation) | **Yes** (`service_worker` + DNR) | Experimental (needs desktop width/UA compat) | **No** (builds `chrome_public_apk`; custom GN template required for AAR) | **BSD-3-Clause** (+ 3P notices) |
| **Ultimatum** | `github.com/gonzazoid/Ultimatum` | Upstream Chromium + custom Android patches | M134 → **M147.0.7727.93** | **Active** (2025–2026) | **Yes** (patched) | **Yes** | **Yes** (`enable_desktop_android_extensions = true`) | **No** (outputs APK; source patches reusable under BSD-3-Clause) | **BSD-3-Clause** |
| **Titanium Browser** | `github.com/jqssun/android-titanium-browser` | GrapheneOS **Vanadium** + Chromium + `android-titanium-extension` | Modern M140–150+ track | **Active** (2025–2026) | **Yes** | **Yes** | **Yes** (with "Desktop site" mode; Edge/Opera via companion ext) | **No** (tightly coupled browser build scripts `build.sh` / `patches/`) | **GPL-2.0** (Vanadium **GPL-2.0-only**) |
| **Aerium Browser Core** | `github.com/aerium-browser/aerium-browser-core` | Pure Chromium (`chromium.pin`) + `patches/` + `api/` + `bridge/` | Latest upstream Chromium track | **Active** (2025–2026) | **Unknown / MV3-first** (uBO Lite highlighted) | **Yes** | **Yes** | **Partial architectural split** (`api/` + `bridge/` for its private UI, **not** an unencumbered Maven SDK) | **GPL-3.0** (`aerium-UI` is private) |
| **Elixir Browser** | `github.com/SF-FLAM/ElixirBrowser` | Independent Chromium fork (Kiwi-inspired) | **M144.0.7559.76** | **Active** (2026 builds; solo dev) | Partial/unspecified | **Yes** | **Yes** | **No** (standalone browser APK) | Open source (solo fork; verify file headers) |
| **Kiwi Browser** | `github.com/kiwibrowser/src.next` & `chromium_extension_patches` | Chromium + Kiwi extension patches | ~M132 max | **Archived Jan 2025** | **Yes** | **Yes** | **Yes** | **No** (patches deeply bound to older `chrome/android/`) | **BSD-3-Clause** |
| **Mises Browser Core** | `github.com/mises-id/mises-browser-core` | Kiwi-lineage Chromium fork (`mises-browser-chromium`) | ~M105 core mirrors | Stale Chromium base / Web3 focused | **Yes** | Partial (dated) | **Yes** | **No** | Mixed **GPL-3.0 / MPL-2.0 / BSD-3-Clause** |
| **`wchen342` Patches** | `github.com/wchen342/chromium-android-extension` | Chromium (`ungoogled-chromium` lineage) | **88.0.4324.182** | **Unmaintained (2021)** | **Yes** | No | Legacy | **No** (obsolete patch `series`) | Open source patch series |
| **Candy Browser** | `github.com/sk2andy/candy-browser` | **Mozilla GeckoView** + optional System WebView | GeckoView mobile | **Active** | GeckoWebExt | GeckoWebExt | **No** (Mozilla `.xpi` only) | Uses Mozilla `geckoview` AAR (not Chromium) | **MPL-2.0** |
| **Omni Browser** | `github.com/REBEL-ROOT/omni-browser` | **Mozilla GeckoView** | GeckoView mobile | **Active** | GeckoWebExt | GeckoWebExt | **No** (curated `.xpi` only) | Uses Mozilla `geckoview` AAR | **GPL-3.0** + `TRADEMARK.md` |
| **Lemur Browser** | `lemurbrowser.com` | Closed-source Chromium | Commercial releases | Closed commercial | **Yes** | **Yes** | **Yes** | **No** (closed binaries only) | **Proprietary** |

---

## 2. Deep-Dive Architectural Inspection of Priority Targets

### 2.1 Titanium Browser (`jqssun/android-titanium-browser`)
- **Structure & Build Files Verified:** Root scripts `build.sh`, `common.sh`, `args.gn`, generic + subproject `patches/` (`subprojects_patches/**/*.patch`), plus companion extension repository `jqssun/android-titanium-extension`.
- **How It Works:** Pulls Chromium via `depot_tools` / `gclient`, applies **GrapheneOS Vanadium** security/hardening patches, strips/adapts Trichrome/UI strings (`Vanadium` -> `Titanium`), and enables Chrome extension loading (`chrome://extensions`, Developer Mode unpacked folders via Android SAF, local `.crx`/`.zip`, CWS via "Desktop site"). Advanced utilities (Opera/Edge store bridging, external download manager integration, enhanced dark mode) are offloaded to the companion `android-titanium-extension`.
- **Can Titanium's Extension Subsystem Be Separated from Its Browser App?**
  - **No, not as a clean standalone library.** Its extension integration consists of Chromium source patches and Vanadium build adaptations compiled into Chromium's APK target. Extracting only extension C++ patches is entangled with Vanadium patches (**GPL-2.0-only**).
- **Suitability for Obsidian:** **Low for direct reuse due to GPL-2.0-only copyleft**, though strong proof that modern Vanadium/Chromium builds support MV2 + MV3 + CWS on Android.

### 2.2 Aerium Browser Core (`aerium-browser/aerium-browser-core`)
- **Structure & Build Files Verified:** `chromium.pin` (upstream commit/tag pin on `chromium.googlesource.com`), `patches/` (modular 1-feature-per-patch series), `defaults/`, `api/` (UI contract interfaces), `bridge/` (engine-side JNI/Java communication bridge), `build.sh`, and `.github/workflows/` (automated Linux CI builds with GitHub artifact attestations `gh attestation verify`).
- **Can Aerium's `api/` and `bridge/` Actually Be Reused Independently of Aerium UI?**
  - **Architecturally: Partially as a design pattern; Practically/Legally: No for a closed/permissive Obsidian app.**
  - *Technical nuance:* `aerium-browser-core` proves a **core/UI split** is viable—compiling Chromium with its own `api/` + `bridge/` so a separate frontend (`aerium-UI`) sits cleanly atop the patched Chromium build. **However:**
    1. Aerium's `api/` and `bridge/` do **not** implement the `android.webkit.WebView` API—they define Aerium's custom contract built directly into its patched Chromium tree.
    2. Because `aerium-UI` is private/closed source, exact runtime wiring between `aerium-UI` and `bridge/` is **unverified externally**, and adopting `api/`/`bridge/` still forces Obsidian's UI layer to rewrite WebView calls to Aerium's API.
    3. Crucially, `aerium-browser-core` is licensed under **GPLv3**: incorporating `aerium-browser-core`'s patches, `api/`, or `bridge/` into Obsidian legally requires releasing Obsidian's entire derivative work under GPLv3 (the Aerium authors can keep `aerium-UI` private only because they hold copyright on both sides).
- **Conclusion:** Aerium validates the **exact Engine-Core-vs-UI architectural split** Obsidian should adopt—but Obsidian must build its own **BSD-3-Clause** core/bridge rather than importing Aerium's GPLv3 core.

### 2.3 Upstream Chromium `ENABLE_DESKTOP_ANDROID_EXTENSIONS` + `gonzazoid/Ultimatum`
- **Upstream Directories Verified (`chromium.googlesource.com`):**
  - `extensions/docs/buildflags.md`: Defines `ENABLE_EXTENSIONS_CORE` (shared cross-platform + Desktop Android) and `ENABLE_DESKTOP_ANDROID_EXTENSIONS` (`enable_desktop_android_extensions = true` in `args.gn`).
  - `chrome/browser/ui/android/extensions/`: Houses native/Java integration (`extension_actions_bridge.cc/.h/.java`, `ExtensionsMenuDelegateAndroid`), **`org/chromium/chrome/browser/toolbar/extensions/ExtensionActionPopup.java`** (toolbar action popups with touch-event handling), and `ExtensionInstallDialog` flows.
- **Ultimatum (`gonzazoid/Ultimatum`) Verification:**
  - Verified `args.gn`:
    ```gn
    target_os = "android"
    target_cpu = "arm64"
    is_debug = false
    is_component_build = false
    symbol_level = 0
    blink_symbol_level = 0
    v8_symbol_level = 0
    ffmpeg_branding = "Chrome" # Warning: audit patent implications vs "Chromium"
    proprietary_codecs = true
    enable_desktop_android_extensions = true
    enable_guest_view = true
    enable_platform_apps = false
    ```
  - Actively maintained (tracked up to M147.0.7727.93), **BSD-3-Clause**, compiles real extensions (uBlock Origin, Tampermonkey, Violentmonkey, MetaMask) with popup and context-menu patches layered cleanly atop upstream `enable_desktop_android_extensions = true`.
- **Kiwi Browser (`kiwibrowser/src.next` & `chromium_extension_patches`):**
  - **BSD-3-Clause**, historically pioneered CWS + MV2/MV3 on Android via patching `profile_extra_parts`, `ExtensionService`, and Java `chrome/android` views, **archived Jan 2025** (~M132) when maintaining standalone rebases became unsustainable after Microsoft absorbed Kiwi's extension engineering into Edge Canary (`Extension install by id`). Still useful strictly as a read-only reference for CWS UX details, **not** as an active engine base.

### 2.4 Candy Browser, Omni Browser & Lemur Browser
- **Candy Browser (`sk2andy/candy-browser`, MPL-2.0)** and **Omni Browser (`REBEL-ROOT/omni-browser`, GPLv3):** Built on **Mozilla GeckoView** (Candy optionally falls back to System WebView). They cannot load `.crx` packages, cannot run `chrome.webstorePrivate`, and cannot install extensions from the Chrome Web Store ("Add to Chrome"). Disqualified under Section 1 requirements.
- **Lemur Browser (`lemurbrowser.com`):** Commercial closed-source Chromium app (`STARLAB.QLY` / `Chongqing Aosiman Front-line Technology`). Cannot inspect, legally extract, or depend upon its binaries.

---

## 4. Comparing the 4 Engine Integration Architectures (Options A–D)

### Option A: Integrate Extension-Enabled Chromium Behind Existing OBSIDIAN Compose UI *(Preferred — Hybrid AAR Split)*
- **Mechanism:** Maintain a separate remote-compiled Chromium repository (`obsidian-chromium-engine`, BSD-3-Clause) using upstream Chromium (`enable_desktop_android_extensions = true`) + targeted Ultimatum/BSD compatibility patches. Expose a thin **Java/Kotlin Engine Bridge module** inside `//chrome/android/` (or `//components/...`) wrapping `Profile` (Normal + `PrimaryOTRProfile`), `Tab` / `WebContents` + `CompositorViewHolder`/`ThinWebView`, `ExtensionActionsBridge`, `ExtensionActionPopup`, and `ExtensionInstallPrompt`. Export a versioned **`obsidian-chromium-engine-arm64.aar`** via a custom GN `dist_aar` packaging rule (`.jar`/classes + JNI `.so` + `icudtl.dat`/`*.pak` assets + merged `AndroidManifest.xml` sandboxed/privileged service declarations).
- **Pros:** Preserves Obsidian's `#191B28` Jetpack Compose UI, Room database, DataStore, Navigation Compose, and Rust `libobsidian_adblock.so`; keeps local & AI Studio development fast (<1 min Gradle builds).
- **Cons / Honest Engineering Difficulty:** **High initial engine-bridge engineering (~4–8 weeks).** Chromium is NOT designed as a library AAR out of the box—multi-process IPC services (`SandboxedProcessService`), `base::android::InitApplicationContext`, Chromium `.pak` resource IDs (`R.java` / `ResourceBundle`), and popup window attachment require explicit lifecycle & manifest wiring.

### Option B: Fork a Chromium Browser App (`chrome_public_apk`) and Port OBSIDIAN UI Into It
- **Mechanism:** Start with Ultimatum or Chromium's `chrome_public_apk` and rewrite `ChromeTabbedActivity` / toolbar / homepage / tabs to embed Obsidian's Compose UI (`ComposeView` inside `ChromeActivity`) and Room tables.
- **Pros:** Zero custom AAR extraction risk; Chrome Web Store dialogs, omnibox, multi-process sandboxing, downloads, and extension popups (`ExtensionActionPopup`) work natively out of the box inside `ChromeTabbedActivity`.
- **Cons:** Forces every UI/Kotlin tweak to live inside a Chromium GN/Ninja build system (or maintain a heavy Chromium Gradle hybrid), invalidating Obsidian's clean `:app`-only Android Gradle setup and breaking compatibility with lightweight environments like AI Studio Build.

### Option C: Reuse an Existing Prebuilt Chromium Engine or Third-Party SDK
- **Verdict:** **Fails.** No open-source, permissively licensed prebuilt Android Chromium AAR with Chrome Extension support exists. `Android System WebView` lacks `//chrome`/`//extensions`; `WebLayer` was deleted; `GeckoView` is Firefox-only; closed-source browsers (`Lemur`, `Quetta`, `Edge Canary`) distribute APKs only.

### Option D: Build Own Chromium Engine Using Old Open-Source Extension Patches (`Kiwi` / `wchen342`)
- **Verdict:** **Fails for M88 (`wchen342`) and M132 (`Kiwi`).** Rebasing legacy pre-`ENABLE_DESKTOP_ANDROID_EXTENSIONS` patches onto M145+ Chromium requires rewriting thousands of lines across refactored `ExtensionService`, `Profile`, and Views/Android bridges—far costlier than adopting upstream M145+ `ENABLE_DESKTOP_ANDROID_EXTENSIONS` + Ultimatum's BSD-3-Clause deltas.

### Architecture Verdict
**Recommend Option A** (upstream `ENABLE_DESKTOP_ANDROID_EXTENSIONS` + BSD-3-Clause Ultimatum patches compiled into a standalone **`obsidian-chromium-engine-arm64.aar`** consumed by Obsidian's existing Gradle `:app`), **with a clean Phase 1 spike** proving out `chrome_public_apk` CWS/MV3 execution first before finalizing AAR packaging (`ExtensionActionsBridge` + `ThinWebView`/`CompositorViewHolder` export). If AAR resource/IPC extraction hits unacceptable Chromium GN coupling, **Option B** (embedding Obsidian's Jetpack Compose modules into `chrome_public_apk`) serves as the exact fallback.
