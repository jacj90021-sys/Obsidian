# Obsidian — Brave `adblock-rust` Research & Integration Audit (Phase 1)

> **Status:** Research & Integration Audit Only (No application code modified; no UI created).  
> **Scope:** Integrates Brave's official [`brave/adblock-rust`](https://github.com/brave/adblock-rust) engine into Obsidian (`com.aistudio.obsidianbrowser.kxmpzq`) while preserving Kotlin, Jetpack Compose, Android System WebView, and AndroidX WebKit (`1.18.0`).

---

## 1. Research Report with Source References

### 1.1 Existing Obsidian Project Audit (Verified in Repository)
- **Module & Architecture (`ARCHITECTURE.md`, `AGENTS.md`, `app/build.gradle.kts`):** Single `:app` Gradle module following MVVM with constructor injection in `ObsidianBrowserApp.kt`. `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36.1`, Java 11, Kotlin `2.2.10`.
- **ABI Configuration (`app/build.gradle.kts`):** No `ndk.abiFilters` currently configured; defaults to all standard Android ABIs (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`).
- **WebView Engine (`app/src/main/java/com/example/engine/WebViewController.kt`):**
  - Pools live per-tab `WebView` instances in `webViews: MutableMap<String, WebView>`.
  - Implements `WebViewClient` (`shouldOverrideUrlLoading`, `onPageStarted`, `onPageFinished`, `doUpdateVisitedHistory`, `onReceivedError`, `onRenderProcessGone`) and `WebChromeClient`.
  - **No** `shouldInterceptRequest`, **no** `ServiceWorkerControllerCompat`, **no** `addDocumentStartJavaScript`, and **no** filter-list engine exist today.
- **Data, Settings & Downloads (`data/`):**
  - **Room (`BrowserDatabase.kt`, `obsidian_browser.db`):** Stores `shortcuts`, `bookmarks`, `history`, `downloads`, and `saved_tabs`.
  - **DataStore (`BrowserPreferences.kt`):** Stores `SearchEngine` (`GOOGLE`, `DUCKDUCKGO`, `BING`, `BRAVE`), `javaScriptEnabled`, `darkWebContent`, `blockPopups`, `desktopModeDefault`, `hasSeededShortcuts`.
  - **Downloads (`WebViewController.kt`, `DownloadsScreen.kt`):** System `DownloadManager` handles user file downloads via `WebView.setDownloadListener`.
  - **Networking (`gradle/libs.versions.toml`, `app/build.gradle.kts`):** `okhttp:4.10.0` is declared in the version catalog but currently commented out in `app/build.gradle.kts`. `WorkManager` is not yet added.
- **Navigation (`navigation/BrowserNavHost.kt`):** Type-safe Navigation Compose `@Serializable` routes (`BrowserRoute`, `TabsRoute`, `BookmarksRoute`, `HistoryRoute`, `DownloadsRoute`, `SettingsRoute`).
- **Build Container Toolchain Audit:** Inspection of the AI Studio cloud container confirms `ANDROID_SDK_ROOT=/opt/android/sdk` contains `build-tools`, `cmdline-tools`, `platforms`, and `platform-tools`, with **no Android NDK, no CMake, and no Rust (`rustc` / `cargo` / `cargo-ndk`) installed** in this container.

### 1.2 Official Brave `adblock-rust` Research (Source References)
Verified against `https://github.com/brave/adblock-rust` (`v0.13.5`, commit `63a36712ee71be732447fd0fb3d6374f0d0003f4`):
- **Primary Crate Modules (`src/`):**
  - `src/lib.rs`: Crate root exposing `Engine`, `FilterSet`, `Request`, `BlockerResult`, `cosmetic_filter_cache`, `resources`, and `lists`.
  - `src/lists.rs` (`FilterSet`): Accumulates raw ABP, EasyList/EasyPrivacy, uBlock Origin, and `/etc/hosts` rules (`add_filter_list`) prior to compilation.
  - `src/filters/` (`NetworkFilter`, `CosmeticFilter`): Parses domain anchors (`||example.com^`), `$third-party`/`~third-party`, `$domain=`, `$important`, `@@` exceptions, `$redirect`/`$redirect-rule`, `$removeparam`, `$csp`, element-hiding selectors (`##`), unhide exceptions (`#@#`), and scriptlets (`##+js(...)`).
  - `src/optimizer.rs`: Deduplicates and optimizes filter patterns before compilation.
  - `src/blocker.rs` (`Blocker`, `BlockerResult`, `BlockerResult::should_block()`): Tokenizes alphanumeric substrings/domains into numeric buckets so each URL check scans only matching token buckets rather than the entire filter list. Evaluates `$important` override precedence over `@@` exceptions, surrogates (`redirect`), and query parameter stripping (`rewritten_url`).
  - `src/engine.rs` (`Engine`): High-level facade (`Engine::new_with_filter_set`, `Engine::new_with_list_text`, `check_network_request`, `url_cosmetic_resources`, `hidden_class_id_selectors`, `use_resources`, `serialize`, `deserialize`). Serializes compiled state directly using **FlatBuffers** (`flatbuffers = "25.12.19"`) binary format (~75% / ~45 MB memory reduction vs. heap structs on ~100k default rules). Note that `default` features enable `single-thread`, which disables `Send`/`Sync`; disabling `default-features` and enabling `["embedded-domain-resolver", "full-regex-handling"]` makes `Engine` `Send + Sync` for multi-threaded JNI access.
  - `src/request.rs` (`Request::new(url, source_url, request_type, method)`): Constructs normalized request descriptors using Public Suffix List parsing (`addr` crate via `embedded-domain-resolver` feature) for accurate 1P vs. 3P eTLD+1 comparison.
  - `src/cosmetic_filter_cache.rs` (`CosmeticFilterCache`, `UrlSpecificResources`): Resolves domain-specific and generic class/ID hide selectors, exceptions, and scriptlets for a target page URL.
  - `src/resources/` (`Resource`): Stores surrogate redirect payloads (no-op JS, 1x1 pixels) and uBO-compatible scriptlets (paired upstream with `brave/adblock-resources`).
- **Upstream Consumption & Android Native Build:**
  - `adblock-rust` is a Rust library crate (`crates.io/crates/adblock`, GitHub `brave/adblock-rust`), **not** a prebuilt Android AAR or Maven dependency.
  - Consuming it on Android requires a small Rust FFI/JNI crate (`brave/adblock-rust-ffi` uses `cxx` for C++; for Kotlin/Android, either a thin Rust `jni` crate or Mozilla **UniFFI** is standard) compiled via `cargo-ndk` + Android NDK into `.so` shared libraries (`aarch64-linux-android` -> `arm64-v8a`, `armv7-linux-androideabi` -> `armeabi-v7a`, `x86_64-linux-android` -> `x86_64`, API level >= `24`).

---

## 2. Android WebView Compatibility Matrix

| Capability | WebView Status | Mechanism & Technical Justification |
| :--- | :--- | :--- |
| **Network request interception (subresources & page)** | **Supported with limitations** | `WebViewClient.shouldInterceptRequest(view, WebResourceRequest)` runs on a Chromium background thread; returning a synthetic empty `WebResourceResponse` blocks the request. However, Chromium does not expose `blink::mojom::ResourceType` or nested frame ancestry directly. |
| **`WebResourceRequest` metadata (`url`, `method`, `isForMainFrame`, headers)** | **Supported with limitations** | Exposes `url`, `method`, `isForMainFrame`, `isRedirect`, `hasGesture`, and `requestHeaders` (`Referer`, `Accept`, `Sec-Fetch-Dest` when sent). Does **not** expose `POST` bodies or guaranteed `Origin`/`Referer` when stripped by `Referrer-Policy`. |
| **First-party vs. third-party classification** | **Requires a workaround** | `shouldInterceptRequest` runs off the UI thread (cannot call `view.url`). Obsidian must track per-tab `activeMainFrameUrl` in a `ConcurrentHashMap` (falling back to `requestHeaders["Referer"]`), then let `adblock-rust` (`Request::new` + `addr` PSL) compute eTLD+1 parity. Nested cross-origin iframes remain approximate if `Referer` is omitted. |
| **Resource type detection (`$script`, `$xhr`, `$image`, `$subdocument`)** | **Supported with limitations** | Must infer `request_type` heuristically from `isForMainFrame`, `Sec-Fetch-Dest`, `Accept`, and URL path extension because WebView omits Chromium's internal `ResourceType` enum. |
| **Main-frame navigation blocking / allowlisting** | **Fully supported** | `isForMainFrame == true` in `shouldInterceptRequest` (or `shouldOverrideUrlLoading`) reliably identifies top-level document loads for per-site allowlists and interstitial/block pages. |
| **Redirect handling (`$redirect` surrogates vs. HTTP 3xx)** | **Requires a workaround** | Surrogate `$redirect` rules (e.g., empty JS, `1x1` image) work by returning `WebResourceResponse(mime, "UTF-8", 200, "OK", corsHeaders, ByteArrayInputStream(...))` from `shouldInterceptRequest`. Server-side HTTP 301/302 chains trigger re-invocations of `shouldInterceptRequest` (`isRedirect == true`), whereas `$removeparam` on subresources cannot rewrite URLs natively in `shouldInterceptRequest`. |
| **Service Worker fetch interception** | **Fully supported** *(API level / WebView version gated)* | `ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(...)` + `ServiceWorkerClientCompat.shouldInterceptRequest` (guarded by `WebViewFeature.SERVICE_WORKER_BASIC_USAGE`) captures Service Worker network fetches that bypass `WebViewClient.shouldInterceptRequest`. Must be wired globally, not per-tab. |
| **Document-start JavaScript injection** | **Supported with limitations** | `WebViewCompat.addDocumentStartJavaScript(webView, script, allowedOriginRules)` (guarded by `WebViewFeature.DOCUMENT_START_SCRIPT`) injects JS before page scripts execute and returns a `ScriptHandler` for cleanup. Executes in the **main page world** (no Chrome extension isolated world), and `allowedOriginRules` is static per registration. Fallback `evaluateJavascript` on older WebViews runs too late (FOUC). |
| **Cosmetic filtering (CSS element hiding)** | **Requires a workaround** | WebView has **no** `cssOrigin: 'user'` stylesheet API. Selectors from `Engine::url_cosmetic_resources` must be injected via `addDocumentStartJavaScript` creating a `<style>` tag (plus debounced `MutationObserver` for dynamic nodes). Strict site `Content-Security-Policy` (`style-src` without `'unsafe-inline'`) can block `<style>` insertion, and page scripts can remove `<style>` nodes. |
| **Scriptlet injection (`##+js(...)`)** | **Supported with limitations** | Static, bundled surrogate scriptlets resolved via `adblock-rust` can be injected via `addDocumentStartJavaScript` IIFE. Runs in the main world (detectable by anti-adblock scripts inspecting `Function.prototype.toString` or DOM markers) and relies on `DOCUMENT_START_SCRIPT` support. |
| **HTTPS / TLS & Response-Header inspection (`$csp`, `Set-Cookie`, `$removeparam` subresources)** | **Not realistically supported through WebView** | `shouldInterceptRequest` runs *before* Chromium sends the request over TLS/HTTP and never returns the server's HTTP response to the app. Stripping/modifying response headers or subresource query params would require re-implementing HTTP transport in OkHttp (breaking WebView's HTTP cache, cookie jar parity, HTTP/3, and auth). |
| **CNAME uncloaking** | **Not realistically supported through WebView** | WebView does not expose Chromium's internal `HostResolver` / DNS CNAME chain. Blocking on Kotlin DNS lookups inside `shouldInterceptRequest` degrades page-load latency and ignores Chromium's proxy/DoH/cache state. |

---

## 3. Licensing & Dependency Report

### 3.1 Engine, Bindings & Filter-List Licenses
| Component / Asset | Upstream Source | Actual License | Obligations & Risk Assessment |
| :--- | :--- | :--- | :--- |
| **`adblock-rust` crate** | `github.com/brave/adblock-rust` | **MPL-2.0** | File-level weak copyleft. Separate Kotlin/Compose files in Obsidian may stay under Obsidian's license; any modified `.rs` files from `adblock-rust` (or new MPL-2.0 wrapper files if derived) must keep MPL-2.0 notices and source availability when distributed. |
| **`adblock-rust-ffi`** | `github.com/brave/adblock-rust-ffi` | **MPL-2.0** | Same MPL-2.0 file-level obligations if adapted. Writing our own Apache-2.0/MIT thin JNI/UniFFI crate that imports `adblock` purely as a Cargo dependency keeps only upstream `adblock` crates under MPL-2.0. |
| **`brave/adblock-resources`** | `github.com/brave/adblock-resources` | **MPL-2.0** | Compatible for bundling static scriptlet/surrogate resources inside APK assets; retain MPL-2.0 license notice. |
| **EasyList & EasyPrivacy** | `easylist.to` | **GPL-3.0+ / CC BY-SA 3.0** (dual) | Requires attribution (`"The EasyList authors"`) and ShareAlike on modified lists. Downloading upstream lists at runtime or including proper notice/source links satisfies CC BY-SA 3.0 without infecting Kotlin app code. |
| **uAssets (uBlock Origin lists)** | `github.com/uBlockOrigin/uAssets` | **GPL-3.0** *(core uBO lists)* | **Avoid statically bundling GPL-3.0 lists inside a non-GPL APK** to prevent copyleft ambiguity; consult legal review or rely on EasyList/EasyPrivacy + Brave/CC-compatible lists by default, or fetch user-selected lists at runtime as external data. |
| **Peter Lowe's Ad & Tracking List** | `pgl.yoyo.org` | **Custom Non-Commercial / McRae GPL** | Verify non-commercial restrictions before commercial distribution on Google Play. |
| **Rust transitive crates** (`flatbuffers`, `regex`, `addr`, `jni` / `uniffi`) | Crates.io | Primarily **Apache-2.0 / MIT / BSD-3-Clause** | Permissive; generate notice attribution with `cargo-about` / `cargo-license` prior to release. |

### 3.2 Distribution & Play Policy Compliance
1. **MPL-2.0 Corresponding Source:** Include an open-source licenses / acknowledgments notice (in Settings -> About/Licenses or repository `THIRD_PARTY_NOTICES.md`) linking to upstream `brave/adblock-rust` + exact git tag/commit and publishing any modified MPL-2.0 `.rs` files.
2. **Google Play Dynamic Code Loading (DCL):** Downloading filter-list text or serialized FlatBuffers **rule data** at runtime is compliant; **never** download executable `.so`, `.dex`, `.jar`, or arbitrary remote JS strings for `eval()`. Scriptlets must execute only audited, APK-bundled templates parameterized by rule data.

### 3.3 Proposed Android & Native Dependencies (Deferred Until P2/P8)
- **P2 (Native JNI/UniFFI):** Rust `adblock` crate (pin exact version tag), `jni` crate (or `uniffi`), `cargo-ndk` (build-time only; outputs `.so` into `jniLibs/`). Zero new JVM runtime libraries needed if using direct JNI.
- **P8 (List Updates):** Uncomment existing `libs.okhttp` (`okhttp:4.10.0` in `gradle/libs.versions.toml`) for conditional HTTP (`ETag` / `If-Modified-Since`) downloads + add `androidx.work:work-runtime-ktx` for background Wi-Fi list refreshes.

---

## 4. Minimal Proposed Obsidian Architecture

Reuses Obsidian's existing `engine/` and `data/` packages with zero speculative modules or redundant interfaces:

1. **`AdBlockBridge` (`engine/adblock/AdBlockBridge.kt`):** Thin `external fun` JNI bindings loading `System.loadLibrary("obsidian_adblock")` and marshaling `(handle: Long, url: String, sourceUrl: String, requestType: String)` and cosmetic selector queries across JNI.
2. **`AdBlockEngine` (`engine/adblock/AdBlockEngine.kt`):** Owns the native engine pointer (`AtomicLong` / thread-safe lifecycle), compiles/deserializes FlatBuffers `.dat` blobs off the main thread, and exposes fast `checkRequest(...)` and `cosmeticResources(url)` methods.
3. **`FilterListManager` (`data/FilterListManager.kt` or integrated into `BrowserRepository.kt`):** Loads bundled baseline lists from `assets/adblock/` on first run, caches compiled `.dat` binaries in `context.filesDir/adblock/`, and (in P8) refreshes remote lists via `OkHttp` + `WorkManager`.
4. **`AdBlockCoordinator` (`engine/adblock/AdBlockCoordinator.kt`):** Connects `AdBlockEngine` and cached per-site allowlists (`ConcurrentHashMap<String, Boolean>`) to `WebViewController.kt`:
   - Tracks `activeMainFrameUrlByTab: ConcurrentHashMap<String, String>` (safe for Chromium's background `shouldInterceptRequest` thread).
   - Evaluates `WebViewClient.shouldInterceptRequest` and `ServiceWorkerClientCompat.shouldInterceptRequest`, returning empty/surrogate `WebResourceResponse` when blocked and notifying `WebViewCallbacks` of blocked counts.
   - Registers CSP-safe `WebViewCompat.addDocumentStartJavaScript` cosmetic/scriptlet bootstrap when supported.
5. **`BlockingPreferences` (extends existing `BrowserPreferences.kt` & `BrowserDatabase.kt`):** Adds global `adBlockingEnabled` / `blockingLevel` (`STANDARD` / `AGGRESSIVE`) to DataStore and a `site_shield_exceptions` table in Room (`BrowserDatabase`).

---

## 5. Upstream Dependency Now vs. Fork Now — Recommendation

**Recommendation: Consume `brave/adblock-rust` as an upstream pinned dependency now — do NOT fork.**

**Technical Reasons:**
1. **Upstream exposes the needed surface directly:** `Engine::from_filter_set`, `check_network_request`, `url_cosmetic_resources`, `use_resources`, `serialize`/`deserialize`, and `embedded-domain-resolver` already cover 100% of Obsidian's WebView-compatible blocking capabilities.
2. **Android bindings belong outside `adblock-rust`:** Brave itself keeps FFI outside `adblock-rust` in `adblock-rust-ffi`. Keeping our JNI/UniFFI glue in a small standalone Rust wrapper crate (depending on upstream `adblock = { git = "...", tag = "..." }` or crates.io version) gives zero merge conflicts as Brave ships FlatBuffers memory optimizations and new filter syntax fixes.
3. **Lower licensing & maintenance burden:** Treating upstream `adblock-rust` as an unmodified pinned dependency avoids maintaining forked MPL-2.0 diffs; a fork is only justified later if Obsidian needs custom Android-specific WebView filter modifiers that cannot live in our Kotlin/JNI wrapper.

---

## 6. Incremental Implementation Plan (P1 – P9)

| Milestone | Exact Objective | Expected Files | Dependencies | Required Tests | Acceptance Criteria | Effort | Known Limitations |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **P1** *(Done here)* | Inspect project, audit `adblock-rust`, WebView & licenses | `ADBLOCK_INTEGRATION_AUDIT.md`, `TASKS.md` | None | N/A (Research only) | All 5 deliverables & 9 audit sections verified against repo & sources | 0.5 day | No code changes |
| **P2** | Build minimal Android-compatible `libobsidian_adblock.so` wrapping upstream `adblock-rust` | Rust wrapper crate (`Cargo.toml`, `src/lib.rs`) + prebuilt `app/src/main/jniLibs/<abi>/libobsidian_adblock.so` | Rust + `cargo-ndk` + NDK (external or CI build) + `adblock`, `jni` crates | Rust `cargo test` for FFI handle lifecycle, null/UTF-8 safety, network check | Compiles cleanly for `arm64-v8a`, `armeabi-v7a`, `x86_64` (`minSdk 24`); `compile_applet` succeeds | 1.5–2 days | AI Studio container lacks NDK/Rust; must commit built `.so` or provision toolchain |
| **P3** | Connect Kotlin JNI bridge & native lifecycle in Obsidian | `engine/adblock/AdBlockBridge.kt`, `engine/adblock/AdBlockEngine.kt` | P2 `.so` binaries | JVM unit / Robolectric tests (or host `.so` load / mocked bridge contract) | Engine initializes, parses in-memory rule array, returns block/allow/exception result, closes cleanly without leaks | 1 day | Host JVM tests on x86_64 Linux need either Linux host `.so` or interface seam around JNI calls |
| **P4** | Load a real baseline filter list & FlatBuffers cache | `assets/adblock/baseline.txt` (or `.dat`), `FilterListManager` | P3 | Unit/Robolectric test loading bundled list, verifying cold vs. `.dat` warm load time & memory | Compiles/deserializes real EasyList/EasyPrivacy subset off UI thread in <200 ms warm start | 1 day | Must verify license notice & asset size (<3 MB compressed) |
| **P5** | Test blocking, `@@` exceptions, `$important`, `$domain=`, 1P/3P | `engine/adblock/*`, test vectors in `app/src/test/` | P4 | Comprehensive JVM unit test suite derived from ABP/Brave edge cases | 100% pass rate on domain anchors, 1P vs 3P, `@@`, `$important`, malformed URLs | 1 day | ResourceType remains heuristic at WebView boundary |
| **P6** | Integrate network & Service Worker blocking with `WebViewController` | `WebViewController.kt`, `AdBlockCoordinator.kt`, `ObsidianBrowserApp.kt`, `BrowserTabState.kt`, `BrowserViewModel.kt` | P5 | Robolectric tests for `shouldInterceptRequest` block/allow/per-tab origin tracking + `compile_applet` | Blocks known tracker/ad subresources, forwards main page, updates tab blocked counter, zero crashes | 1.5–2 days | No response-header `$csp`, no CNAME uncloaking, heuristic `ResourceType` |
| **P7** | Cosmetic filtering & safe static scriptlets where supported | `AdBlockCoordinator.kt`, `WebViewController.kt`, bundled safe scriptlet JS | P6 (`androidx.webkit` `1.18.0` already present) | Robolectric test checking `DOCUMENT_START_SCRIPT` feature gate + manual emulator tests on `testcases.adguard.com` | Hides ad containers without FOUC on supported WebViews; gracefully falls back or skips on strict CSP | 1.5–2 days | Main-world JS exposure; strict CSP can block inline `<style>` |
| **P8** | Filter-list background updates, Room site exceptions & DataStore settings | `BrowserPreferences.kt`, `BrowserEntities.kt`, `BrowserDao.kt`, `BrowserDatabase.kt`, `BrowserRepository.kt`, `SettingsScreen.kt` (when UI approved) | P6, uncomment `libs.okhttp`, add `work-runtime-ktx` | Room migration test (`v1 -> v2`), DataStore test, WorkManager test with mocked HTTP ETag | Per-site allowlist persists across restarts; background updater hot-swaps engine atomically | 2 days | No UI until explicitly approved; Room schema migration required (`v1 -> v2`) |
| **P9** | Performance, memory & real-website compatibility testing | Test suite + docs (`ARCHITECTURE.md`, `TASKS.md`) | P2–P8 | `gradle :app:testDebugUnitTest`, `compile_applet`, benchmark & real-site QA matrix | <1 ms per `shouldInterceptRequest`, no OOM/renderer crash spikes, OAuth/YouTube/Reddit/Amazon intact | 1.5 days | Streaming emulator / physical device required for WebView GPU/RAM profiling |
