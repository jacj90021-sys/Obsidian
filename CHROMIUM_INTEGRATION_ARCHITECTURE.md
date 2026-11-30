# CHROMIUM_INTEGRATION_ARCHITECTURE.md — OBSIDIAN Phase 1 Engine Architecture

## 1. Architectural Objective
Integrate genuine upstream Chromium Desktop Android Extension support (`enable_desktop_android_extensions = true`) directly into the existing **OBSIDIAN** (`com.aistudio.obsidianbrowser.kxmpzq`) application without replacing OBSIDIAN's Kotlin/Jetpack Compose UI, dark `#191B28` design system, Room/DataStore persistence, P1–P23 WebView privacy features, or shipping a separate browser APK/repository.

## 2. Why Upstream `dist_aar` Cannot Be Used Naively
Upstream Chromium's `dist_aar` GN template (`//build/config/android/rules.gni`) targets small standalone libraries such as Cronet (`//components/cronet/android:cronet_maven_module`). Applying stock `dist_aar` directly to `chrome_public_apk` fails due to five concrete Chromium Android build constraints:
1. **`org/chromium/build/NativeLibraries.java` Generation:** Chromium's native library loader (`LibraryLoader`) requires GN-generated `NativeLibraries` metadata matching the linked `.so` binary name (`libchrome.so`) and CPU architecture.
2. **Final `GEN_JNI.java` Registration:** Upstream Chromium splits per-component JNI stubs (`J/N.java`) and merges them at final binary link time via `generate_jni_registration`. Missing or mismatched `GEN_JNI` tables trigger `UnsatisfiedLinkError` on native initialization.
3. **`org.chromium.build.BuildConfig` Collisions:** Upstream Chromium compiles a placeholder `org/chromium/build/BuildConfig.class` expecting R8/final APK generation to replace it. Exporting that placeholder inside an `.aar` collides with Gradle's `BuildConfig` or forces broken feature flags; custom AAR packaging must filter `org/chromium/build/BuildConfig*.class` with `jar_excluded_patterns`.
4. **Uncompressed `.pak` / ICU / V8 Snapshot Assets:** Chromium requires `icudtl.dat`, `v8_context_snapshot_64.bin`, `chrome_100_percent.pak`, `resources.pak`, and locale `.pak` assets inside the APK `assets/` directory with compression disabled (`noCompress`), otherwise browser startup aborts immediately.
5. **Multi-Process Service Declarations:** Chromium browser tabs depend on sandboxed and privileged child process services (`SandboxedProcessService0..N`, `PrivilegedProcessService0..N`) merged into OBSIDIAN's `AndroidManifest.xml` under `com.aistudio.obsidianbrowser.kxmpzq`.

To handle these cleanly in Phase 2 remote GCP compilation, `/chromium/bridge/BUILD.gn.template` documents a custom `dist_android_aar` wrapper target (`//chrome/android/obsidian_engine:obsidian_chromium_engine_aar`) alongside explicit manifest/asset packaging rules.

## 3. Two-Layer Integration Inside OBSIDIAN `:app`

### 3.1 Kotlin Engine Abstraction & WebView Fallback (Implemented in Phase 1)
All OBSIDIAN UI and ViewModel orchestration now passes through `com.example.engine.BrowserEngineController` rather than calling `WebViewController` directly:

```text
ObsidianBrowserApp
 ├── AdBlockRuntime / FilterListManager / DnsPrivacyMonitor
 ├── WebViewController (preserved intact for P1–P23 + fallback)
 └── ChromiumEngineLoader.resolveEngine(...)
       ├── [When remote Chromium AAR is bundled]
       │     └── Class.forName("com.obsidian.chromium.ObsidianChromiumEngineFactory")
       │           └── ChromiumEngineController (M147 147.0.7727.137 + Desktop Extensions)
       └── [When Chromium AAR is not bundled — current container state]
             └── WebViewEngineAdapter(webViewController)
                   ├── engineKind = BrowserEngineKind.WEBVIEW
                   ├── supportsWebExtensions = false
                   ├── supportsChromeWebStore = false
                   └── chromiumAvailability = ArtifactNotBundled(...)

BrowserViewModel & BrowserScreen
 └── Holds engineController: BrowserEngineController (default WebViewEngineAdapter)
       ├── BrowserUiState.engineCapabilities (honest capability & availability state)
       ├── Tab navigation / reload / find / back / forward / burn / private isolation
       └── AndroidView { engineController.getOrCreateTabView(...) } inside existing Compose chrome
```

### 3.2 Remote Chromium Engine Build & SPI Contract (`/chromium/`)
- **`/chromium/chromium.pin`:** Pins upstream Chromium Stable `147.0.7727.137` (`M147`, `BSD-3-Clause`, `arm64-v8a`).
- **`/chromium/args.gn`:** Enables `enable_desktop_android_extensions = true`, `enable_guest_view = true`, `enable_platform_apps = false`, `ffmpeg_branding = "Chromium"`, `proprietary_codecs = false`, and release symbol stripping (`symbol_level = 0`, `blink_symbol_level = 0`, `v8_symbol_level = 0`).
- **`/chromium/bridge/BUILD.gn.template` & `/chromium/bridge/README.md`:** Defines the custom JNI registration, `BuildConfig` exclusion, asset bundling, and `com.obsidian.chromium.ObsidianChromiumEngineFactory` Java SPI entrypoint (`ChromiumEngineProviderFactory`).
- **`/chromium/scripts/cloud_spot_build.sh` & `/chromium/scripts/build_chromium_remote.sh`:** Automates ephemeral GCP Spot VM provisioning, shallow `fetch --no-history android`, BSD license gate checks, `gn gen`, `autoninja`, SHA-256 verification, and VM teardown.

## 4. Upstream Chromium Extension Runtime Plan (Phase 2 Wiring)
Once the remote GCP Chromium engine AAR is built and bundled:
- **Official CWS Flow:** `chrome/browser/extensions/api/webstore_private/webstore_private_api.cc` handles `"Add to Chrome"` requests from `https://chromewebstore.google.com/`, verifies signed CRX3 archives via `CrxInstaller`, and triggers upstream `ExtensionInstallPrompt` / `ExtensionInstallDialogView` permission prompts before installation.
- **Toolbar Action & Popup Hosting:** Upstream `ExtensionActionsBridge` (`chrome/browser/ui/android/extensions/`) and `ExtensionActionPopup` expose installed extension actions (`BrowserEngineController.getInstalledExtensionActions(tabId)`) to OBSIDIAN's native Jetpack Compose bar and anchor extension popups inside OBSIDIAN's tab viewport.
- **Preservation of P1–P23:** Nothing from P1–P23 was deleted or migrated in Phase 1; `WebViewController` remains active and regression-free as OBSIDIAN's current runtime engine and fallback path.
