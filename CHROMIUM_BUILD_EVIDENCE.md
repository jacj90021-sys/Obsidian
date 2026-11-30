# CHROMIUM_BUILD_EVIDENCE.md — OBSIDIAN Phase 1 Build & Verification Evidence

## 1. Repository & Git Checkpoint State
- **Workspace Path:** `/app/applet` (`com.aistudio.obsidianbrowser.kxmpzq`)
- **Git Commit / Branch Creation:** **`BLOCKED`** — `/app/applet` contains no `.git` directory (`NO_GIT` in container workspace snapshot), so `git rev-parse HEAD` and `git checkout -b` could not execute. All Phase 1 changes were applied non-destructively inside `/app/applet` while preserving existing P1–P23 WebView implementation intact.

## 2. Verified Local Builds & Artifacts (`PASS`)

### 2.1 AI Studio Applet Build (`compile_applet`)
- **Result:** **`PASS`** (`Build succeeded - the applet is compiled`)

### 2.2 OBSIDIAN Debug APK (`gradle :app:assembleDebug`)
- **Result:** **`PASS`** (`BUILD SUCCESSFUL`)
- **Artifact:** `app/build/outputs/apk/debug/app-debug.apk`
- **Size:** `28,972,667` bytes
- **SHA-256:** `a2354f2ded5dfcc23ae5a44d3f94824bd5b5a78be8cc9c0925ad7d422a1f0540`
- **Packaging Note:** Packages OBSIDIAN's P1–P23 Compose app, Rust `libobsidian_adblock.so` (`arm64-v8a`, `armeabi-v7a`, `x86_64`), and Phase 1 `BrowserEngineController` / `ChromiumEngineLoader` / `WebViewEngineAdapter` engine layer. Because the remote GCP Chromium `.aar` is not yet built/bundled, `ChromiumEngineLoader` accurately resolves to `WebViewEngineAdapter` at runtime.

### 2.3 Full Unit, JVM & Robolectric Suite (`gradle :app:testDebugUnitTest --rerun --console=plain`)
- **Environment Flags:** `JAVA_TOOL_OPTIONS="-Drobolectric.dependency.repo.url=https://maven-central.storage-download.googleapis.com/maven2"`
- **Result:** **`PASS`** (`BUILD SUCCESSFUL in 1m 43s`)
- **Suite Totals (parsed from `app/build/test-results/testDebugUnitTest/TEST-*.xml`):**
  - **Total Suites:** `38`
  - **Total Test Cases:** `189`
  - **Executed & Passed:** `158` (`0` failures, `0` errors)
  - **Skipped:** `31` (pre-existing host-JNI tests gated via `assumeTrue` when host Linux `native/obsidian-adblock/target/release/libobsidian_adblock.so` / `rustc` / `cargo` are absent in this container)
- **Phase 1 New Contract Suite (`com.example.ChromiumEngineIntegrationContractTest`):** **`5/5` passed, `0` skipped, `0` failed**
  1. `loader_withoutBundledChromiumAar_returnsWebViewFallbackWithHonestStatus` — `PASS`
  2. `loader_withNonProviderFactoryClass_fallsBackSafelyToWebView` — `PASS`
  3. `loader_withChromiumFactorySpi_activatesChromiumControllerCleanly` — `PASS`
  4. `application_and_viewModel_delegateCleanlyAcrossEngineAbstraction` — `PASS`
  5. `chromiumPinAndArgsGn_complyWithBsdLicenseAndDesktopExtensionsPolicy` — `PASS`
- **P23 Private Browsing Isolation Regression Suite (`com.example.P23PrivateBrowsingIsolationTest`):** **`8/8` passed, `0` skipped, `0` failed**

### 2.4 Chromium Build Script Validation (`bash -n`)
- **Command:** `bash -n chromium/scripts/cloud_spot_build.sh && bash -n chromium/scripts/build_chromium_remote.sh`
- **Result:** **`PASS`** (exit code `0`)

## 3. Remote Chromium C++ Engine Compilation (`BLOCKED`)
- **Target Pinned:** Chromium `147.0.7727.137` (`M147` Stable, `BSD-3-Clause`, `arm64-v8a`)
- **Target Output:** `obsidian-chromium-engine-arm64.aar` (`chrome/android/obsidian_engine:obsidian_chromium_engine_aar`)
- **Status:** **`BLOCKED`**
- **Blocker Cause:** Remote Google Cloud execution requires external `GCP_PROJECT` credentials, `gcloud` authentication, and a target `ARTIFACT_BUCKET` (`gs://...`) plus ~75–95 GB transient build disk outside the local AI Studio container.
- **Prepared Deliverables Ready for Remote Execution:**
  - `/chromium/chromium.pin`
  - `/chromium/args.gn`
  - `/chromium/patches/series` & `/chromium/patches/README.md`
  - `/chromium/bridge/BUILD.gn.template` & `/chromium/bridge/README.md`
  - `/chromium/scripts/cloud_spot_build.sh`
  - `/chromium/scripts/build_chromium_remote.sh`
