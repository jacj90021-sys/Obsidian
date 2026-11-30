# CURRENT_STATE.md — Obsidian Android Browser

## Project Snapshot
- **App:** Obsidian (`com.aistudio.obsidianbrowser.kxmpzq`)
- **Stack:** Kotlin + Jetpack Compose (Material 3 dark `#191B28` design system) + Android System WebView (`androidx.webkit:webkit:1.18.0`) + Room (`version = 5`) + DataStore + Rust `brave/adblock-rust` `0.13.5` JNI engine (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
- **Completed Milestones:** P1–P23 (WebView Privacy & Isolation) + **Chromium Extension Engine — Phase 1** (Remote Build Scaffolding & OBSIDIAN Engine Abstraction).

## Chromium Extension Engine — Phase 1 Summary
1. **Remote GCP Chromium Build, Pin & Bridge Infrastructure (`/chromium/`):**
   - Pinned upstream Chromium Android Stable `147.0.7727.137` (`M147`, `BSD-3-Clause`, `arm64-v8a`) in `/chromium/chromium.pin`.
   - Configured `/chromium/args.gn` with `enable_desktop_android_extensions = true`, `enable_guest_view = true`, `ffmpeg_branding = "Chromium"`, and `proprietary_codecs = false`.
   - Authored custom `dist_android_aar` template & documentation (`/chromium/bridge/BUILD.gn.template`, `/chromium/bridge/README.md`) solving `NativeLibraries.java`, `GEN_JNI.java`, `BuildConfig.class`, `.pak`/`icudtl.dat` asset, and `SandboxedProcessService` manifest constraints.
   - Added BSD-3-Clause-only patch governance (`/chromium/patches/`) and ephemeral GCP Spot VM build automation (`/chromium/scripts/cloud_spot_build.sh`, `/chromium/scripts/build_chromium_remote.sh`).
2. **OBSIDIAN Non-Destructive Engine Abstraction (`BrowserEngine.kt`, `WebViewEngineAdapter.kt`, `ChromiumEngineLoader.kt`):**
   - Routed `ObsidianBrowserApp`, `MainActivity`, `BrowserViewModel`, and `BrowserScreen` cleanly through `BrowserEngineController` while keeping `WebViewController` and all P1–P23 functionality untouched.
   - `ChromiumEngineLoader` checks runtime SPI (`com.obsidian.chromium.ObsidianChromiumEngineFactory`) and honestly reports `ArtifactNotBundled` until the remote GCP `.aar` is compiled and bundled.
3. **Phase 1 Deliverables:** `/CHROMIUM_INTEGRATION_REPORT.md`, `/CHROMIUM_BUILD_EVIDENCE.md`, `/CWS_INSTALLATION_TESTS.md`, `/CHROMIUM_LICENSE_AUDIT.md`, `/CHROMIUM_INTEGRATION_ARCHITECTURE.md`.

## P23 Key Architecture & Implemented Protections (Preserved Intact)
1. **Session-Scoped WebKit Profile Isolation (`PrivateSessionCoordinator.kt`, `CookieHardeningPolicy.kt`, `WebViewController.kt`, `PopupStagingCoordinator.kt`):** Concurrent private tabs share one ephemeral `Profile`; `MULTI_PROFILE` unsupported devices fail closed.
2. **Private Download Isolation & Room Exclusion:** Profile-scoped cookies, `"Private download"`, `setVisibleInDownloadsUi(false)`, in-memory transient records only.
3. **Final-Tab Cleanup & Startup Orphan Sweep:** `cleanupOrphanedPrivateProfiles()`, `tabsMutatedBeforeRestore` startup guard, and full burn isolation.

## Verified Build & Test Status
- **`compile_applet`:** Passed (`Build succeeded`).
- **`gradle :app:assembleDebug`:** Passed (`app/build/outputs/apk/debug/app-debug.apk`, `28,972,667` bytes, SHA-256 `a2354f2ded5dfcc23ae5a44d3f94824bd5b5a78be8cc9c0925ad7d422a1f0540`).
- **Full Unit, JVM, Node V8 & Robolectric/Compose Suite (`gradle :app:testDebugUnitTest --rerun --console=plain` with Robolectric mirror):**
  - **`38` test suites, `189` total tests: `158` executed & passed, `0` failed, `0` errors, `31` skipped.**
  - `ChromiumEngineIntegrationContractTest`: **`5/5` passed, `0` skipped**.
  - `P23PrivateBrowsingIsolationTest`: **`8/8` passed, `0` skipped**.
  - Skipped tests (`31`) are pre-existing host-JNI tests requiring `native/obsidian-adblock/target/release/libobsidian_adblock.so` (`rustc`/`cargo` absent in this container; prebuilt 3-ABI Android `.so` binaries remain in `app/src/main/jniLibs/`).
- **Shell Script Syntax (`bash -n`):** Passed (`cloud_spot_build.sh`, `build_chromium_remote.sh`).

## Honest Blockers (`BLOCKED`)
- **Remote GCP Chromium Compilation:** `BLOCKED` inside this container (requires external `GCP_PROJECT`, `ARTIFACT_BUCKET`, and ~75–95 GB transient VM disk).
- **Live CWS (`uBlock Origin Lite`) & SpawnDroid ARM64 Android 14 Runtime Checks:** `BLOCKED` (`NO_ADB` / no SpawnDroid device in container + unbuilt Chromium AAR).
- **Git Branching / Commit Recording:** `BLOCKED` (`NO_GIT` — `.git` absent in `/app/applet`).
