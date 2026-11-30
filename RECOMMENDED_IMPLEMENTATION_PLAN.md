# RECOMMENDED_IMPLEMENTATION_PLAN.md — Phased Architecture, Cloud Pipeline & Final Decisions

**Scope:** Research-backed implementation blueprint derived strictly from verified code inspections and cloud-build benchmarks. **No implementation has been started yet.**

---

## 1. Final Architectural Decisions (Questions A–H)

| Question | Clear Engineering Decision |
| :--- | :--- |
| **A. Can OBSIDIAN achieve genuine Chrome Web Store "Add to Chrome" installation?** | **Yes.** By compiling Chromium's `//chrome` + `//extensions` subsystem (`ENABLE_DESKTOP_ANDROID_EXTENSIONS = true`, `chrome.webstorePrivate`, `ExtensionInstallPrompt`, `CrxInstaller`) into Obsidian's browser engine with desktop UA/client-hint handling for `chromewebstore.google.com`, users click the original **"Add to Chrome"** button, inspect genuine Chromium permission prompts, verify CRX3 signatures, and run MV3 (and optionally patched MV2) extensions with toolbar popups (`ExtensionActionPopup`). |
| **B. Which engine implementation is the best foundation?** | **Upstream Chromium (`chromium.googlesource.com`, M145+ track with `enable_desktop_android_extensions = true`, BSD-3-Clause) + selective BSD-3-Clause compatibility patches modeled on / audited from `gonzazoid/Ultimatum` (plus read-only `kiwibrowser` reference).** Reject Titanium (`GPL-2.0-only` Vanadium), Aerium (`GPL-3.0` core), Candy/Omni (GeckoView `.xpi` only), and Lemur/Quetta (closed source). |
| **C. Can we preserve our existing Kotlin/Compose interface?** | **Yes.** Obsidian's `#191B28` Jetpack Compose UI, `BrowserNavHost`, Room database (`bookmarks`, `history`, `shortcuts`, `downloads`, `filter_lists`, `site_protection_policies`), DataStore settings, `DnsPrivacyMonitor`, `PrivateSessionCoordinator` model, and Rust `libobsidian_adblock.so` can all be retained behind a refactored `BrowserEngineController` abstraction. |
| **D. Can we avoid a 100 GB local build environment?** | **Yes.** Separating the codebase into (1) a lightweight GitHub patch repo (`obsidian-chromium-engine`) built remotely into a prebuilt **`arm64-v8a` AAR** (`~100–150 MB`) and (2) the existing Gradle `:app` keeps local/AI Studio workspace usage under **2 GB** with ~45-second Android builds. |
| **E. Can we build remotely without unreasonable costs?** | **Yes.** Disabling local builds in favor of **ephemeral Google Compute Engine Spot VMs (`n2-highcpu-32` or `c3-highcpu-44` + 150 GB `pd-ssd`, deleted after upload)** costs **~$1.00–$1.90 per clean Chromium release build** (`<$0.50` incremental) and **$0/month idle**, whereas free GitHub Actions runners fail on both the ~50 GB disk ceiling and 6-hour timeout wall. |
| **F. What is the minimum viable migration?** | Build an `arm64-v8a` upstream Chromium engine target (`enable_desktop_android_extensions = true` + CWS desktop UA patch + `ExtensionActionsBridge`/`ExtensionActionPopup`) packaged as a single prebuilt engine module, wire tab rendering (`WebContents` view), URL navigation, CWS install prompt, and extension toolbar popup into `BrowserScreen`, while disabling `WebView` tab creation cleanly. |
| **G. What functionality would we lose or need to rewrite?** | **Lost permanently:** Zero Obsidian features are permanently lost (`libobsidian_adblock.so`, P12–P23 policies, and Compose UI survive). **Must rewrite:** Every `android.webkit.WebView`-coupled hook (`WebViewController`, `PopupStagingCoordinator`, `WebViewRequestInterceptor`, `ServiceWorkerRequestInterceptor`, `SubresourceRewriteTransport`, `CosmeticInjectionController`, `WebRtcPrivacyPolicy` JS shim, `FingerprintProtectionScriptBuilder` JS shim, `HttpsUpgradeManager` interceptors, and `CookieManager`/`ProfileStore` calls) must be reimplemented over Chromium C++/Mojo/OTR-Profile APIs. **Honest extension limits:** Unpatched upstream supports MV3 only (MV2 requires maintaining MV2 keep-alive patches like Ultimatum); desktop-host APIs (`chrome.nativeMessaging`, multi-monitor desktop window positioning) remain unsupported on Android. |
| **H. What should the first implementation phase accomplish?** | **Phase 1 (Remote Engine Spike & CWS Proof — No Obsidian UI Risk):** Stand up the reproducible GCP Spot VM builder, pin a recent Chromium release (`chromium.pin`), compile with `enable_desktop_android_extensions = true` + CWS desktop UA rule for `arm64-v8a`, and prove on an Android device/emulator that `chromewebstore.google.com` shows **"Add to Chrome"**, invokes `webstorePrivate` + `ExtensionInstallPrompt`, installs an MV3 extension (`uBlock Origin Lite`), opens its toolbar `ExtensionActionPopup`, and exports the minimal `.aar`/native package contract before modifying Obsidian `:app`. |

---

## 2. Phased Implementation Roadmap (5 Controlled Phases)

### Phase 1 — Remote Cloud Chromium Engine Pipeline & CWS Feasibility Proof *(Weeks 1–2)*
- **Repo:** Create a separate `obsidian-chromium-engine` repository containing `chromium.pin`, `args.gn` (`target_cpu = "arm64"`, `symbol_level = 0`, `enable_desktop_android_extensions = true`, `enable_guest_view = true`, `ffmpeg_branding = "Chromium"`), BSD-3-Clause patch series, and GCP Spot VM provisioning script (`gcloud compute instances create ... --provisioning-model=SPOT --instance-termination-action=DELETE`).
- **Verification Gate (Mandatory):** Boot compiled binary on real ARM64 Android hardware; prove:
  1. `chromewebstore.google.com` renders native **"Add to Chrome"** (without manual hacks failing).
  2. `ExtensionInstallPrompt` shows real permissions & installs CRX3.
  3. MV3 service worker + `declarativeNetRequest` + `ExtensionActionPopup` execute cleanly.
  4. Decide MV3-only (low maintenance, tracks Chromium updates cleanly) vs. maintaining BSD-3-Clause MV2 patches (`Ultimatum` style, higher rebase tax every 4 weeks).

### Phase 2 — Engine Bridge & AAR Export Contract *(Weeks 3–5)*
- Build thin Java/JNI bridge module (`com.obsidian.engine`) inside the Chromium tree exposing:
  - `ObsidianEngineLifecycle` (`initApplicationContext`, `Profile` normal + `PrimaryOTRProfile` creation/destruction on private-session close & Burn).
  - `ObsidianTabHost` (`WebContents` view embeddable in Compose `AndroidView`, navigation state callbacks, find-in-page, fullscreen video, `DownloadDelegate`, `PermissionDelegate`).
  - `ObsidianExtensionHost` (`ExtensionActionsBridge` state flow for active extensions, toolbar action buttons, `ExtensionActionPopup` anchor sheet/popover, `chrome://extensions` opener, and `"Allow in Incognito"` binding).
- Implement custom GN `dist_aar` packaging (`classes.jar`, `libmonochrome_64.so` / native libs, `icudtl.dat`, `*.pak`, service manifest declarations) -> publish **`obsidian-chromium-engine-arm64.aar`** as a GitHub Release artifact.

### Phase 3 — OBSIDIAN `:app` Engine Abstraction & Compose UI Integration *(Weeks 6–7)*
- Refactor `BrowserViewModel` and `BrowserScreen` to talk to a `BrowserEngineController` interface rather than `WebViewController` directly.
- Wire `obsidian-chromium-engine-arm64.aar` in `:app/build.gradle.kts` (`abiFilters += "arm64-v8a"`).
- Add Extension toolbar action strip / extension drawer & popup sheet in Obsidian's dark `#191B28` M3 theme without altering Obsidian's clean homepage (`AGENTS.md`).
- Connect Chromium `PrimaryOTRProfile` lifecycle cleanly to Obsidian's P23 `PrivateSessionCoordinator` (preserving Room `saved_tabs`/`history`/`downloads` exclusion and Burn guarantees).

### Phase 4 — Migrate P12–P21 Privacy & Rust AdBlock Hooks to Chromium Native C++ *(Weeks 8–10)*
- Port `AdBlockRuntime` (`libobsidian_adblock.so`) JNI calls into Chromium's `ContentBrowserClient` / `URLLoaderThrottle` (`OnBeforeRequest`, `OnHeadersReceived` enabling true `$csp` HTTP header injection + `$websocket` + `$removeparam`) and `NavigationThrottle` (`$popup`/`$document`/307-308 redirects).
- Migrate P21 `FingerprintProtectionScriptBuilder` + P18 cosmetic/scriptlets to Chromium renderer isolated-world/page-world injection (`RenderFrameObserver::DidCreateScriptContext`), extending coverage to `Worker`/iframe scopes.
- Switch WebRTC IP protection to Chromium's native C++ `WebRTCIPHandlingPolicy` preference (`RESTRICT_LOCAL_IP` -> `default_public_interface_only`, `DISABLED` -> `disable_non_proxied_udp` + media prompt denial), and wire P12 HTTPS-First & TLS cert dialogs to Chromium's native SSL/HTTPS handlers.

### Phase 5 — Compatibility QA, Security Audit & Release Packaging *(Weeks 11–12)*
- Test top CWS extensions across categories on ARM64 hardware: **uBlock Origin Lite (MV3)**, **Bitwarden**, **Dark Reader**, **Tampermonkey**, **SponsorBlock**, **SingleFile**.
- Verify private mode isolation (extensions disabled in OTR by default, zero leakage to normal profile cookies/ServiceWorkers/cache/Room DB, Burn clears everything).
- Produce final license attribution bundle (`BSD-3-Clause` Chromium/Ultimatum notices + `MPL-2.0` `obsidian-adblock` `NOTICE` + runtime EasyList/EasyPrivacy credits).

---

## 3. Critical Open Risks / Unverified Items Flagged Explicitly
1. **Live CWS Mobile Compatibility Drift:** Google periodically updates `chromewebstore.google.com` frontend UA/feature checks; automated domain UA + `Sec-CH-UA` headers for `chromewebstore.google.com` must be verified against live CWS at Phase 1 before Phase 2 starts.
2. **AAR Multi-Process & Resource ID Isolation (`R.java` Merging):** Merging Chromium's generated Android resources (`.pak` + Android XML string/layout IDs) cleanly into Obsidian's AGP 9.1.1 `:app` Gradle build is non-trivial (requires package-ID/manifest merger verification in Phase 2, with Option B `ComposeView`-inside-Chromium fallback ready if needed).
3. **Ongoing Chromium Rebase Cost:** Chromium ships major milestones every ~4 weeks. Keeping patches minimal (leveraging upstream `ENABLE_DESKTOP_ANDROID_EXTENSIONS` rather than invasive Kiwi-era forks) is mandatory so a single engineer/cloud pipeline can rebase within hours rather than weeks.
