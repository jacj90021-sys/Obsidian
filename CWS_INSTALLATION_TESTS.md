# CWS_INSTALLATION_TESTS.md — Chrome Web Store & Runtime Verification Ledger

## 1. Classification Standard
- **`PASS`**: Executed cleanly against the actual target runtime and verified with observed output.
- **`FAIL`**: Executed against the target runtime and observed a failure.
- **`BLOCKED`**: Cannot be executed in the current environment due to concrete infrastructure or prerequisite hardware/artifact blockers.
- **`NOT TESTED`**: Intentionally deferred beyond current milestone scope.

No simulated UI or synthetic installer was constructed or counted as `PASS`.

## 2. Local Phase 1 Contract & Fallback Verification (`PASS`)

| Check ID | Scope | Classification | Verified Evidence |
| :--- | :--- | :--- | :--- |
| `LOC-01` | Absence of Chromium AAR resolves to `WebViewEngineAdapter` (`ArtifactNotBundled`, `supportsWebExtensions = false`, `supportsChromeWebStore = false`) | **`PASS`** | `ChromiumEngineIntegrationContractTest.loader_withoutBundledChromiumAar_returnsWebViewFallbackWithHonestStatus` |
| `LOC-02` | Corrupt/invalid SPI factory class fails closed back to `WebViewEngineAdapter` | **`PASS`** | `ChromiumEngineIntegrationContractTest.loader_withNonProviderFactoryClass_fallsBackSafelyToWebView` |
| `LOC-03` | Compliant `ChromiumEngineProviderFactory` SPI activates `BrowserEngineKind.CHROMIUM` cleanly | **`PASS`** | `ChromiumEngineIntegrationContractTest.loader_withChromiumFactorySpi_activatesChromiumControllerCleanly` |
| `LOC-04` | `ObsidianBrowserApp` & `BrowserViewModel` delegate tab loads, back, forward, burn, and teardown through `BrowserEngineController` | **`PASS`** | `ChromiumEngineIntegrationContractTest.application_and_viewModel_delegateCleanlyAcrossEngineAbstraction` |
| `LOC-05` | Pinned `/chromium/chromium.pin`, `/chromium/args.gn`, and `/chromium/patches/series` satisfy `BSD-3-Clause`, `enable_desktop_android_extensions = true`, `arm64`, `ffmpeg_branding = "Chromium"`, `proprietary_codecs = false` | **`PASS`** | `ChromiumEngineIntegrationContractTest.chromiumPinAndArgsGn_complyWithBsdLicenseAndDesktopExtensionsPolicy` |

## 3. SpawnDroid ARM64 Android 14 & Live Chrome Web Store Matrix (`BLOCKED`)
**Hardware & Engine Blockers:**
1. **`NO_ADB` / No SpawnDroid Device in Container:** `adb`, Android emulators, and SpawnDroid ARM64 Android 14 test hosts do not exist inside the AI Studio server container.
2. **Remote Chromium Engine AAR Not Yet Built:** Compiling upstream Chromium M147 (`147.0.7727.137`) requires remote Google Cloud VM execution (`cloud_spot_build.sh`), which is `BLOCKED` pending `GCP_PROJECT` and `ARTIFACT_BUCKET` credentials.

| Step | Chrome Web Store / Extension Verification Case | Target Environment | Classification | Exact Blocker |
| :--- | :--- | :--- | :--- | :--- |
| `CWS-01` | Open official Chrome Web Store (`https://chromewebstore.google.com/`) inside OBSIDIAN | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt (`ArtifactNotBundled`) + `NO_ADB` / no SpawnDroid host |
| `CWS-02` | Navigate to official `uBlock Origin Lite` CWS listing inside OBSIDIAN | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` / no SpawnDroid host |
| `CWS-03` | Render and tap genuine `"Add to Chrome"` button (desktop UA / Client Hints compatibility) | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + Phase 2 `0001-cws-desktop-ua-compatibility` patch unapplied |
| `CWS-04` | Trigger Chromium `webstorePrivate` API install handshake inside OBSIDIAN | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-05` | Present genuine Chromium `ExtensionInstallPrompt` / `ExtensionInstallDialogView` permission dialog | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-06` | Complete official signed CRX3 verification and unpacking via `CrxInstaller` | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-07` | Register installed extension in Chromium `ExtensionService` profile storage | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-08` | Expose extension action icon/badge via `ExtensionActionsBridge` to OBSIDIAN toolbar | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + Phase 2 `0002-extension-actions-bridge-observer` wiring |
| `CWS-09` | Open genuine `ExtensionActionPopup` HTML UI for `uBlock Origin Lite` | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-10` | Execute MV3 background service worker lifecycle inside OBSIDIAN | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-11` | Verify active `declarativeNetRequest` / content-script ad blocking from installed extension | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-12` | Verify installed extension persistence across OBSIDIAN app force-stop and cold relaunch | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | Remote Chromium AAR unbuilt + `NO_ADB` |
| `CWS-13` | Regression check on SpawnDroid Android 14 confirming homepage, navigation bar, tabs, bookmarks, and P1–P23 WebView fallback remain intact | SpawnDroid ARM64 Android 14 | **`BLOCKED`** | `NO_ADB` / no SpawnDroid ARM64 Android 14 runtime access in container |
