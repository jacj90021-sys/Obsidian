# P22 — Complete Privacy Feature Parity Audit (Brave / Firefox / Obsidian)

> **Audit Scope:** Read-only source-code, configuration, test-suite, and architecture audit of **Obsidian Browser** (`com.aistudio.obsidianbrowser.kxmpzq`, completed through milestone **P21**) compared against **Brave Browser (Android Shields)** and **Firefox for Android (Fenix / GeckoView)**. Zero Kotlin, Rust, Manifest, or Gradle production files were modified during P22.

---

## 1. Executive Summary & Verification Snapshot

Obsidian implements a substantial, well-structured privacy and adblocking stack on top of **Android System WebView (Blink)**, **AndroidX WebKit (`1.18.0`)**, and a pinned **`brave/adblock-rust` `0.13.5` JNI engine** (`native/obsidian-adblock/`). Core P1–P21 capabilities—EasyList/EasyPrivacy filtering, selective `$removeparam` subresource transport, `$document`/`$elemhide`/`$genericblock` exceptions, `$popup`/`$popunder` staging, `#?#` procedural selectors, 12 clean-room scriptlets, `<meta>` `$csp`, HTTPS-First upgrades, fail-closed SSL/Safe Browsing dialogs, 3-mode JS WebRTC IP redaction, WebSocket blocking, P21 standard/strict per-origin JS anti-fingerprinting, and WebKit `MULTI_PROFILE` private tabs—are cleanly separated from Compose UI and backed by automated JVM, Node.js V8, local `HttpServer`, and Robolectric SDK 36 tests.

At the same time, direct source inspection reveals **three distinct classes of genuine parity gaps** against Brave and Firefox for Android:

1. **Actionable Obsidian Code, Manifest & Rule-Engine Gaps (`MISSING` / `PARTIAL`):**
   - **Dead bounce-tracking hook:** `MainFrameRedirectTracker.hasThirdPartyBounceInChain(tabId)` (`MainFrameRedirectTracker.kt:61`) tracks third-party bounce chains per tab, **but has zero callers** anywhere in production code—Obsidian performs no bounce debouncing and no bounce-tracker site-data purging.
   - **Private Tab & Burn OS-level leaks:**
     - `DownloadListener` (`WebViewController.kt:1067-1099`) reads cookies from the global `CookieManager.getInstance().getCookie(url)` rather than the private tab's `ProfileStore` cookie jar, and records private downloads permanently in Room `downloads`.
     - `burnAllData` (`BrowserViewModel.kt:828-850`) clears Room `history`, cookies, cache, form data, and `WebStorage`, but **does not purge Room `downloads`**, does not use `WebStorageCompat.deleteBrowsingData()`, and offers no per-site data clearing, Clear-on-Exit, or Forgetful Browsing.
     - `AndroidManifest.xml` has `android:allowBackup="true"` paired with template sample `backup_rules.xml` / `data_extraction_rules.xml` containing **zero `<exclude>` rules** for `obsidian_browser.db` or `browser_preferences`.
     - `AndroidManifest.xml` omits `<meta-data android:name="android.webkit.WebView.MetricsOptOut" android:value="true" />`, leaving WebView diagnostic/usage telemetry enabled for users with OS Usage & Diagnostics active.
     - Private tabs lack `WindowManager.LayoutParams.FLAG_SECURE` (Recents thumbnail/screenshot protection), IME incognito opt-out, and optional biometric lock.
   - **WebView `WebSettings` omissions available in Android/WebKit `1.18.0`:**
     - Main-tab `WebSettings` (`WebViewController.kt:1237-1255`) does not explicitly set `allowFileAccess = false` or `allowContentAccess = false` (only `PopupStagingCoordinator` sets them).
     - `WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST` / `WebSettingsCompat.setRequestedWithHeaderOriginAllowList` is not configured, allowing native WebView requests to emit `X-Requested-With: com.aistudio.obsidianbrowser.kxmpzq` where still active.
     - No `MUTE_AUDIO` tab audio control or site permission UI (`onPermissionRequest` silently delegates to `super`, denying camera/mic/location without user choice or per-site grants).
   - **WebGPU & JS Fingerprinting Surfaces:**
     - **WebGPU (`navigator.gpu`, `GPUAdapter`, `requestAdapter`, `requestAdapterInfo`) is completely unguarded (`MISSING`).**
     - Missing JS protections for `screen.width`/`height`/`devicePixelRatio`, Timezone (`Intl.DateTimeFormat`, `getTimezoneOffset`), `navigator.connection`/`getBattery()`/`webdriver`/`maxTouchPoints`/`storage.estimate()`, WebGL `getShaderPrecisionFormat` & non-`UNSIGNED_BYTE` `readPixels`, `AudioDestinationNode.maxChannelCount`/`sampleRate`, DOM `getBoundingClientRect` font enumeration, and `DedicatedWorker`/`SharedWorker` constructor wrapping.
   - **Filter Catalog, Scriptlets, Surrogates & Share Stripping:**
     - Default catalog contains **only EasyList + EasyPrivacy** (no Cookie/Annoyance lists, uBO tracking/badware lists, regional lists, custom list URLs, or custom rules).
     - **6 surrogates** vs Brave/Firefox SmartBlock catalog (~30+); **12 scriptlets** vs 40+; **12 procedural selector operators** (omits `:style()`, `:remove()`, `:matches-css()`, `:xpath()`, etc.).
     - Share URL / Copy Link passes raw `activeTab.url` without stripping tracking parameters (`utm_*`, `fbclid`, `gclid`).
     - No blocked-tracker counter badge in `BrowserScreen` / `SiteProtectionDialog`, and no TLS certificate inspector dialog for HTTPS pages.

2. **Hybrid Transport Boundary Gaps:**
   - Network-level `TrackerDomainGuard.checkBeforeConnect`, `CookieHardeningPolicy.evaluateSetCookie`, `RequestClassifier.trimRefererOriginIfCrossSite`, and `X-Client-Data` stripping **only execute on `$removeparam`-rewritten `GET`/`HEAD` HTTP(S) subresources** routed via `HttpUrlConnectionSubresourceTransport`. Standard WebView main frames, un-rewritten subresources, and `POST`/`WebSocket` traffic run natively on Chromium WebView and do not pass through those Kotlin filters.

3. **Platform-Blocked Android System WebView Boundaries (`BLOCKED`):**
   - `ServiceWorker` background execution context, HTTP response header `$csp` (`frame-ancestors`, `sandbox`), CNAME DNS uncloaking on Chromium sockets, custom in-app DoH/DoT resolver for WebView, C++ `webrtc_ip_handling_policy`, post-handshake WebSocket frame inspection, HTTP Client Hint (`Sec-CH-UA-*`) header suppression on native WebView connections, true per-first-party double-keyed third-party cookie jars (Total Cookie Protection / dFPI), Brave Ephemeral 3P Storage, and Blink C++ font-visibility whitelists cannot be built via `android.webkit.WebView` / `androidx.webkit:webkit:1.18.0` APIs and require either Chromium/GeckoView engine ownership or an invasive local MITM proxy (which Obsidian intentionally avoids).

### Verification Status Executed During P22
- **`compile_applet`**: Succeeded (`Build succeeded - the applet is compiled`).
- **`gradle :app:testDebugUnitTest --rerun --console=plain` (with Robolectric Maven mirror)**: `36` suites, **`176` total tests (`145` executed & passed, `31` host-JNI tests skipped via `assumeTrue`, `0` failed, `0` errors)** — host-JNI skips occur because `rustc`/`cargo` and host Linux `native/obsidian-adblock/target/release/libobsidian_adblock.so` are absent in this container snapshot while 3-ABI Bionic `.so` binaries remain packaged in `app/src/main/jniLibs/`.
- **Live Device / Streaming Emulator Runtime (`UNVERIFIED` / `BLOCKED` in container):** No `adb` device or Android emulator exists in this container, so Blink runtime behaviors (`ProfileStore`, `ATTRIBUTION_REGISTRATION_BEHAVIOR`, `DOCUMENT_START_SCRIPT` in iframes, real WebGL/WebGPU/Audio readbacks, Chromium storage/network partitioning) are classified honestly as `UNVERIFIED` (runtime) or `NATIVE` where delegated to Chromium defaults.
- **Git Status Blocker:** No `.git` directory exists in `/app/applet`; commits/pushes must happen externally via AI Studio export/GitHub flow.

---

## 2. Classification Definitions

| Status | Meaning |
| --- | --- |
| **`COMPLETE`** | Implemented across all intended surfaces with automated JVM/Node V8/Robolectric verification and no material parity gap for Android WebView scope. |
| **`PARTIAL`** | Implemented and verified for a core subset of surfaces/rules, with concrete documented gaps against Brave / Firefox for Android. |
| **`MISSING`** | Absent from Obsidian codebase, manifest, or UI and **actionable** within Kotlin / Jetpack Compose / WebView / `androidx.webkit` / Rust JNI without replacing System WebView. |
| **`NATIVE`** | Delegated to underlying Android System WebView / Chromium default behavior without explicit Obsidian enforcement or override. |
| **`BLOCKED`** | Blocked by Android System WebView / `androidx.webkit:webkit:1.18.0` API constraints (requires a custom Chromium/GeckoView engine fork or unsafe MITM proxy). |
| **`UNVERIFIED`** | Requires physical Android hardware / live Blink ART WebView execution (or host Linux Rust `.so` compilation) not executable inside this headless container. |

---

## 3. Detailed 25-Category Parity Audit

### Category 1: Ad Blocking and Filter-List Compatibility — **`PARTIAL`**
- **Verified Implementation:**
  - Native Rust engine (`native/obsidian-adblock/src/lib.rs`, `surrogates.rs`, pinned `brave/adblock-rust` `0.13.5` commit `63a36712ee71be732447fd0fb3d6374f0d0003f4` with `embedded-domain-resolver`, `full-regex-handling`, `css-validation`).
  - Prebuilt stripped 3-ABI `.so` (`arm64-v8a`, `armeabi-v7a`, `x86_64`) wrapped by `AdBlockBridge.kt` & `AdBlockRuntime.kt` (`ReentrantReadWriteLock`, zero-downtime swap).
  - Filter list catalog & sync: `DefaultFilterLists.kt` (`EasyList` + `EasyPrivacy`), `FilterListManager.kt`, `FilterListValidator.kt` (15 MiB limit, no ELF/DEX/ZIP DCL, atomic swap), `FilterListUpdateWorker.kt` (24h WorkManager refresh), `FilterListsScreen.kt`.
  - Exceptions & page rules: `PageExceptionIndex.kt` (`$document`/`$doc`, `$elemhide`/`$ehide`, `$genericblock`, `$badfilter`), `AdBlockPolicy.kt` (per-site exceptions in Room v5 `site_protection_policies`).
  - Cosmetics & scriptlets: `CosmeticInjectionController.kt`, `CosmeticScriptBuilder.kt` (`##`, `#@#`, `$generichide`, Phase-2 DOM class/id scan, SPA history hooks), `ProceduralCosmeticEngine.kt` (`#?#`, `#@?#`, `:has-text`, `:-abp-contains`, `:upward`, `:has`, `:not`), `ScriptletRegistry.kt` (12 scriptlets: `no-op`, `set-constant`, `prevent-eval`, `aopr`, `aopw`, `acs`, `aeld`, `json-prune`, `nostif`, `nosiif`, `nowoif`, `nowebrtc`).
  - Surrogates: 6 static resources in `surrogates.rs` + `SurrogateResponseBuilder.kt` (strict MIME/UTF-8/CORS checks).
- **Brave & Firefox Comparison:**
  - **Brave:** Uses `adblock-rust` natively in C++ with default regional/cookie/annoyances/Brave-specific filter lists, custom filter lists & custom user rules, ~30+ built-in JS/media surrogates, 40+ scriptlets, procedural `:style()`/`:remove()` actions, HTTP `$csp` headers, and per-tab blocked-tracker counters.
  - **Firefox (Fenix):** Ships Disconnect Tracking Protection lists (Standard/Strict/Custom) plus WebCompat **SmartBlock** shims for broken analytics/social embeds; relies on extensions (e.g., uBlock Origin on Android) for full ABP/uBO cosmetic & custom-list parity.
- **Missing Behaviors & Gaps:**
  1. **Default & Custom Filter Lists (`MISSING`):** `DefaultFilterLists.kt` only includes EasyList & EasyPrivacy; lacks Fanboy Cookie/Annoyances, uBlock tracking/badware/quick-fixes, regional lists, custom list subscription URLs, and user-editable custom rules.
  2. **Surrogate Catalog (`PARTIAL`):** Only 6 generic noop/transparent pixel files (`surrogates.rs`); lacks SmartBlock/Brave shims (`google-analytics`, `googletagmanager`, `scorecardresearch`, `amazon-apstag`, `criteo`, `noop-vmap`, etc.), causing occasional site breakage when tracker scripts are hard-blocked.
  3. **Scriptlets (`PARTIAL`):** 12 allowlisted clean-room scriptlets vs uBO/Brave's broader library (missing `set-cookie`, `remove-cookie`, `href-sanitizer`, `no-fetch-if`, `no-xhr-if`, `xml-prune`, `m3u-prune`, `adjust-setTimeout`, `abort-on-stack-trace`, and user-supplied scriptlets).
  4. **Procedural CSS (`PARTIAL`):** `ProceduralCosmeticEngine.kt:38-41` intentionally omits `:style()`, `:remove()`, `:remove-attr()`, `:remove-class()`, `:matches-css()`, `:matches-attr()`, `:matches-path()`, `:matches-prop()`, `:xpath()`, `:min-text-length()`, `:watch-attr()`.
  5. **HTTP `$csp` Header Injection (`BLOCKED`):** Uses `<meta>` injection via `DOCUMENT_START_SCRIPT` (`CspRuleIndex.kt`); HTTP-header-only directives `frame-ancestors` & `sandbox` are excluded (`UNSUPPORTED_HEADER_ONLY`).
  6. **Blocked Telemetry Counter UI (`MISSING`):** `WebViewRequestInterceptor` and `CosmeticInjectionController` do not accumulate per-tab or lifetime blocked counts, and `SiteProtectionDialog` / `BrowserScreen` shows no blocked count badge.
- **Do Not Rebuild:** Do not modify/replace `adblock-rust` JNI integration, `FilterListManager`, `PageExceptionIndex`, `ProceduralCosmeticEngine` existing operators, or the 12 validated scriptlets.
- **Feasibility & Verification:** Adding curated filter-list descriptors, custom list UI, blocked counters, additional clean-room surrogates, and safe scriptlets (`no-fetch-if`, `no-xhr-if`, `xml-prune`, `href-sanitizer`, `:style()` subset) is fully feasible in Kotlin/Rust; requires JVM/Node V8 tests + ARM64 ART runtime verification (`UNVERIFIED` on device currently).

---

### Category 2: Network Request Protection — **`PARTIAL`**
- **Verified Implementation:**
  - `WebViewRequestInterceptor.kt` (`shouldInterceptRequest` subresource blocking returning synthetic `200 OK` empty `WebResourceResponse` with `Cache-Control: no-store`, `$redirect` surrogates, and selective `$removeparam` transport routing).
  - `NavigationFilter.kt` (`document` blocking, unsafe scheme blocking `javascript:`/`vbscript:`/`data:`/`blob:`, `intent:` `S.browser_fallback_url` extraction, ungestured subframe external-scheme blocking in `WebViewController.kt:544`).
  - `PopupRuleIndex.kt` & `PopupStagingCoordinator.kt` (`$popup`/`$popunder` inspection inside locked-down staging `WebView` with subresources blocked).
  - `RequestClassifier.kt` (`Sec-Fetch-Dest`, `Sec-Fetch-Site` `cross-site`/`same-origin` inference when `Referer` is absent).
  - `CookieHardeningPolicy.kt` disables `ATTRIBUTION_REGISTRATION_BEHAVIOR` and `PAYMENT_REQUEST` via `WebSettingsCompat`.
- **Brave & Firefox Comparison:**
  - **Brave:** Intercepts every request inside Chromium's `NetworkService` / `URLLoaderFactory` (main frame, subresources, XHR, fetch, beacons, WebSockets, downloads), cancels blocked requests with `ERR_BLOCKED_BY_CLIENT`, strips `X-Client-Data` and privacy headers globally, disables Privacy Sandbox (Topics/FLEDGE/Attribution/Shared Storage), and controls speculative prefetch.
  - **Firefox:** Intercepts via GeckoView `nsIContentPolicy` / `WebExtension` / ETP channel classifiers across all network channels and disables Topics/Attribution telemetry.
- **Missing Behaviors & Gaps:**
  1. **Un-rewritten Native Subresource & Main-Frame Header Hygiene (`BLOCKED` / `PARTIAL`):** Because `WebViewController.kt:739-764` returns `null` for main-frame navigations and `WebViewRequestInterceptor.kt:120` returns `null` for `Allow` decisions, `TrackerDomainGuard`, `CookieHardeningPolicy`, `Referer` trimming, and `X-Client-Data` stripping **do not apply to normal native WebView connections**—only to `$removeparam`-rewritten `GET`/`HEAD` subresources.
  2. **`X-Requested-With` App Package Header Leak (`MISSING`):** `WebViewController.kt` never configures `WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webSettings, emptySet())` (`WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST` in `webkit:1.18.0`), allowing WebView providers that still send it to leak `X-Requested-With: com.aistudio.obsidianbrowser.kxmpzq` on native WebView requests.
  3. **Privacy Sandbox & Speculative Prefetch (`PARTIAL` / `NATIVE`):** `ATTRIBUTION_REGISTRATION_BEHAVIOR` is disabled (`CookieHardeningPolicy.kt:187`), but Topics/Protected Audience/Shared Storage/prefetch/prerender policies rely on Chromium defaults (`NATIVE`).
  4. **Ping (`<a ping>`) & `sendBeacon` (`PARTIAL`):** `RequestClassifier` classifies `ping` when `Sec-Fetch-Dest: ping`, and `SubresourceRewriteTransport` skips `POST` (`sendBeacon`) because `WebResourceRequest` omits request bodies (`BLOCKED` for `POST` body rewriting/inspection).
- **Do Not Rebuild:** Keep main-frame `shouldInterceptRequest` `null` passthrough (preserves P12/P15/P17/P19 redirects, POST bodies, downloads, history).
- **Feasibility & Verification:** `setRequestedWithHeaderOriginAllowList(emptySet())` is directly actionable in Kotlin (`webkit:1.18.0`); header stripping on native un-rewritten requests is `BLOCKED` by WebView API.

---

### Category 3: WebSocket Protection — **`PARTIAL`**
- **Verified Implementation:**
  - `WebSocketRuleIndex.kt` (`$websocket`, `@@...$websocket`, `$important`, `$badfilter`, `$domain=`, `$3p`/`$1p`).
  - `WebViewRequestInterceptor.kt` returns `403` fail-closed on `ws://`/`wss://` and `Upgrade: websocket` requests matched by `$websocket` rules or mixed `ws://` on `https://` pages (loopback exempted).
  - `CosmeticScriptBuilder.kt:1200-1286` wraps `window.WebSocket` in origin-locked `DOCUMENT_START_SCRIPT`, matching URL rules and dispatching async `error` + `close(1006)` events.
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Intercept WebSocket upgrades inside browser network stack (`URLLoader`/`nsIWebSocketChannel`), covering page windows, iframes, and all worker scopes uniformly.
- **Missing Behaviors & Gaps:**
  1. **Worker-Scope WebSockets (`MISSING` / `BLOCKED`):** `DedicatedWorker`, `SharedWorker`, and `ServiceWorker` do not run `DOCUMENT_START_SCRIPT`, so `new WebSocket()` inside workers bypasses `CosmeticScriptBuilder`'s JS wrapper (whether Chromium WebView routes worker/page WebSocket handshakes through `shouldInterceptRequest` varies by WebView build and is `UNVERIFIED` on live ART).
  2. **Post-Handshake Frame Inspection (`BLOCKED`):** Android System WebView provides no API to inspect or filter individual WebSocket frames after connection upgrade.
- **Do Not Rebuild:** Keep `WebSocketRuleIndex`, `WebViewRequestInterceptor` `403` gating, and `CosmeticScriptBuilder` `window.WebSocket` hook.
- **Feasibility & Verification:** Live Chromium handshake routing through `shouldInterceptRequest` is `UNVERIFIED` without physical device; `DedicatedWorker` shimming at `window` creation is partially actionable.

---

### Category 4: HTTPS Upgrades — **`PARTIAL`**
- **Verified Implementation:**
  - `HttpsUpgradeManager.kt` (`STANDARD` auto-fallback on HTTPS transport error/clean downgrade redirect; `HTTPS_ONLY` with `HttpsOnlyWarningDialog`; tab+host scoped grants; excludes private/loopback/link-local IPs and `.localhost`; catches HTTPS->HTTP `307`/`308` POST downgrade redirects in `HTTPS_ONLY`).
  - `WebViewController.kt:1249` enforces `WebSettings.MIXED_CONTENT_NEVER_ALLOW` unconditionally.
- **Brave & Firefox Comparison:**
  - **Brave:** Supports Chromium HTTPS-Upgrades (upgrades main-frame AND opportunistic subresources + HTTPS DNS RR discovery), with Strict/Standard modes and fail-closed cert error behavior.
  - **Firefox:** Supports HTTPS-Only mode globally or Private-only (upgrades main-frame AND subresources, with exception grants).
- **Missing Behaviors & Gaps:**
  1. **Subresource Opportunistic Upgrade on HTTP Pages (`MISSING`):** `HttpsUpgradeManager.evaluatePageNavigation` (`HttpsUpgradeManager.kt:131-133`) returns `ContinueNormal` immediately when `!isForMainFrame`. If a user grants a temporary HTTP exception on a top-level page, subresources on that page load over HTTP rather than attempting HTTPS first (though on HTTPS pages `MIXED_CONTENT_NEVER_ALLOW` blocks HTTP subresources outright).
  2. **Private-Only HTTPS-Only Mode & Persistent Site Exceptions (`MISSING`):** Only global `STANDARD`/`HTTPS_ONLY` exists (no "HTTPS-Only in Private Tabs" or persisted per-site HTTP allowlist with warning visibility).
  3. **DNS HTTPS/SVCB RR Hinting (`BLOCKED`):** Requires Chromium DNS resolver integration unavailable in WebView.
- **Do Not Rebuild:** Keep `HttpsUpgradeManager` and `MIXED_CONTENT_NEVER_ALLOW` untouched.
- **Feasibility & Verification:** Private-tab `HTTPS_ONLY` default is trivially actionable in Kotlin; main-frame upgrade flow verified in `HttpsUpgradeManagerTest` (10/10) and `WebViewSecurityRobolectricTest` (6/6).

---

### Category 5: DNS and CNAME Tracking Protection — **`PARTIAL`**
- **Verified Implementation:**
  - `DnsPrivacyMonitor.kt` monitors default network changes and Android 9+ Private DNS DoT state (`STRICT_HOSTNAME`, `OPPORTUNISTIC`, `OFF`, `UNKNOWN`, `networkEpoch`), triggering `WebViewController.onNetworkEnvironmentChanged` and surfacing live OS Private DNS status in `SettingsScreen.kt`.
  - `TrackerDomainGuard.kt` blocks tracker domains **before** `HttpURLConnection` `openConnection()` / DNS resolution for `$removeparam`-rewritten subresources (`SubresourceRewriteTransport.kt:159-165`), and `CosmeticScriptBuilder` blocks JS `WebSocket` before `new WebSocket`.
- **Brave & Firefox Comparison:**
  - **Brave:** Performs **CNAME uncloaking** via Chromium's DNS-over-HTTPS / `HostResolver` before rule evaluation (catching first-party subdomain cloaks like `metrics.site.com -> tracker.com`) and supports configurable in-app DoH resolvers.
  - **Firefox:** Built-in **DNS-over-HTTPS (DoH / TRR)** resolver inside Gecko/Necko (`Default`, `Increased`, `Max Protection`) plus ODoH/ECH integration.
- **Missing Behaviors & Gaps:**
  1. **CNAME Uncloaking (`BLOCKED` on native WebView / `MISSING` on rewrite transport):** Android WebView exposes no hook into Chromium's DNS `HostResolver` or CNAME records; additionally, `TrackerDomainGuard.kt` performs zero DoH/CNAME resolution even on `$removeparam` transport hops.
  2. **In-App DoH / DoT Resolver (`BLOCKED` for WebView):** WebView has no custom DNS resolver API; encrypted DNS depends solely on Android OS Private DNS settings (`NATIVE` OS DoT inheritance, `UNVERIFIED` on device).
- **Do Not Rebuild:** Keep `DnsPrivacyMonitor` and `TrackerDomainGuard` fail-closed pre-connect logic.
- **Feasibility & Verification:** Full WebView DoH/CNAME uncloaking is `BLOCKED` by System WebView without OS VPN (`VpnService`) or custom Chromium network stack; DoH JSON lookup could optionally enrich `TrackerDomainGuard` on rewritten hops, but main WebView traffic stays OS-resolved.

---

### Category 6: WebRTC Privacy — **`PARTIAL`**
- **Verified Implementation:**
  - `WebRtcPrivacyPolicy.kt` (`RESTRICT_LOCAL_IP` default, `DISABLED`, `ALLOW`), origin-locked `DOCUMENT_START_SCRIPT` in `WebViewController.privacyScriptHandlers` (kept independent of AdBlock `$document` exemptions).
  - `RESTRICT_LOCAL_IP` filters host, RFC1918, loopback, link-local, CGNAT, and `.local` mDNS ICE candidates, redacts private `raddr`/`relatedAddress` in SDP & stats, while preserving STUN/TURN `srflx`/`relay`.
  - `DISABLED` stubs `RTCPeerConnection`/`RTCDataChannel`, rejects `getUserMedia`, and denies `RESOURCE_AUDIO_CAPTURE`/`RESOURCE_VIDEO_CAPTURE` in `WebChromeClient.onPermissionRequest` (`WebViewController.kt:1044-1055`).
  - `ScriptletRegistry` supports `nowebrtc` filter rules.
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Enforce WebRTC IP handling inside Chromium C++ (`disable_non_proxied_udp` / `default_public_interface_only`) and Gecko `media.peerconnection.ice.default_address_only` / `no_host`, preventing local OS socket enumeration at the C++ ICE agent level before SDP/ICE generation.
- **Missing Behaviors & Gaps:**
  1. **Chromium C++ `webrtc_ip_handling_policy` (`BLOCKED`):** WebView exposes no Java/`WebSettingsCompat` control for Chromium's internal ICE agent; under `RESTRICT_LOCAL_IP`, C++ ICE sockets still bind local interfaces at OS level (only JS observers are redacted). (Setting `DISABLED` stops JS from instantiating `RTCPeerConnection`.)
  2. **Sandboxed `about:blank` / Opaque-Origin Frame Scope (`PARTIAL`):** Origin lock `location.origin !== EXPECTED_ORIGIN` (`WebRtcPrivacyPolicy.kt:55`) skips frames whose `location.origin === 'null'` unless WebView resolves parent origin cleanly (`UNVERIFIED` on device).
  3. **Public IP / STUN Leak Without VPN (`BLOCKED` / WebRTC inherent):** `srflx` STUN reveals public WAN IP unless `DISABLED` is selected (`media.peerconnection.ice.proxy_only` requires browser proxy).
- **Do Not Rebuild:** Keep `WebRtcPrivacyPolicy` 3-mode logic & `privacyScriptHandlers` isolation.

---

### Category 7: Cookie Isolation — **`PARTIAL`**
- **Verified Implementation:**
  - Third-party cookies blocked globally by default (`WebViewController.kt:141, 223-246`), overridable per site in Room `site_protection_policies` (`thirdPartyCookiesAllowed`), and unconditionally forced `false` in Private Tabs (`isThirdPartyCookiesAllowedForTab`).
  - `CookieHardeningPolicy.evaluateSetCookie` (`CookieHardeningPolicy.kt:32-142`) enforces `SameSite=None; Secure`, HTTPS-only `__Secure-`/`__Host-`, and rejects cross-registrable-domain / bare public-suffix `Domain=` cookie tossing.
  - Per-tab private WebKit `ProfileStore` isolation (`obsidian_private_$tabId`) when `MULTI_PROFILE` is supported (`CookieHardeningPolicy.kt:208-241`).
- **Brave & Firefox Comparison:**
  - **Brave:** Implements Chromium Network-Partitioned Storage & **Ephemeral Third-Party Storage** + CHIPS (`Partitioned`), plus strips tracking cookies via SugarCoat/Brave protections and caps JS `document.cookie` expiration at 7 days (like Safari/Brave C++ cap).
  - **Firefox:** Ships **Total Cookie Protection (dFPI)** by default across all sites—giving every top-level site its own isolated third-party cookie jar so cross-site logins/embeds work without cross-site tracking.
- **Missing Behaviors & Gaps:**
  1. **Total Cookie Protection / dFPI Cookie Jars (`BLOCKED`):** Android `CookieManager` is a single jar per WebKit `Profile` with only a binary `setAcceptThirdPartyCookies(webView, boolean)` flag; when enabled for compatibility, 3P cookies are shared across sites unless servers send CHIPS `Partitioned`.
  2. **Cookie Hardening Boundary (`PARTIAL`):** `CookieHardeningPolicy.evaluateSetCookie` only filters `$removeparam`-rewritten subresources (`SubresourceRewriteTransport.kt:198-206`), NOT normal WebView HTTP `Set-Cookie` headers (`BLOCKED` without proxying).
  3. **JS `document.cookie` Expiry Cap & `CookieStore` API (`MISSING`):** Brave caps `document.cookie` Max-Age/Expires (7 days) to curb Safari/Chrome CNAME/first-party JS tracking cookies; Obsidian has no `document.cookie` / `window.cookieStore` setter clamping.
  4. **`DownloadManager` Profile Cookie Leak (`MISSING` Bug/Gap):** `WebViewController.kt:1079` calls `CookieManager.getInstance().getCookie(url)` for downloads even inside Private Tabs instead of checking `isPrivateTabs[tabId]` / `Profile.cookieManager`.
- **Do Not Rebuild:** Keep P13-B per-site 3P cookie UI/Room separation and `CookieHardeningPolicy`.

---

### Category 8: Third-Party Storage Partitioning — **`NATIVE`** *(with **`BLOCKED`** / **`MISSING`** parity gaps)*
- **Verified Implementation:**
  - Obsidian enables standard `domStorageEnabled = true` and `databaseEnabled = true` (`WebViewController.kt:1239-1241`) and relies on Chromium WebView's built-in **Storage Partitioning** (shipped in Chromium 115+, keying `localStorage`, `sessionStorage`, `IndexedDB`, `CacheStorage`, `BroadcastChannel`, `SharedWorker` by storage key `(top-level site, frame origin)`).
  - Private tabs use per-tab WebKit `ProfileStore` (`obsidian_private_$tabId`) when `MULTI_PROFILE` is supported (`CookieHardeningPolicy.kt:208`).
- **Brave & Firefox Comparison:**
  - **Brave:** Combines Chromium storage partitioning with **Brave Ephemeral Storage** (grants temporary in-memory/ephemeral 3P `localStorage`/`IndexedDB`/cookies even while blocking persistent 3P storage, wiping them 30s after the last top-level tab for that site closes).
  - **Firefox:** Enforces **State Partitioning (dFPI)** across cookies, `localStorage`, `IndexedDB`, `Cache`, workers, and Service Workers.
- **Missing Behaviors & Gaps:**
  1. **Brave-Style Ephemeral Third-Party Storage (`BLOCKED`):** WebView exposes no API to intercept `localStorage`/`IndexedDB` on third-party origins with tab-lifetime ephemeral backing stores.
  2. **Older WebView APK Providers (`UNVERIFIED`):** Devices running WebView < Chromium 115 lack Chromium's native storage partitioning; runtime verification on-device is `UNVERIFIED`.
  3. **No UI/Diagnostic Visibility:** Settings do not indicate whether storage partitioning or `MULTI_PROFILE` is active on the user's current WebView APK (except `isMultiProfileSupported` inside Settings/Tabs).

---

### Category 9: Network-State Partitioning — **`NATIVE`** *(with **`PARTIAL`** rewrite-transport gap)*
- **Verified Implementation:**
  - Native WebView traffic uses Chromium's network stack (modern Chromium WebView enables `SplitCacheByNetworkIsolationKey` and `PartitionConnectionsByNetworkIsolationKey` by default—HTTP cache, DNS cache, TLS session tickets, H2/H3 socket pools partitioned by `(top-level site, frame site)`).
  - On OS network/DNS changes, `DnsPrivacyMonitor` advances `networkEpoch` (`WebViewController.onNetworkEnvironmentChanged`).
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Full network-state partitioning across HTTP cache, DNS cache, connection pools, HSTS state, OCSP, and alt-svc caches; Brave also mitigates HSTS supercookies and disables network prediction/prefetch by default.
- **Missing Behaviors & Gaps:**
  1. **`SubresourceRewriteTransport` Connection Pool Sharing (`PARTIAL`):** `HttpUrlConnectionSubresourceTransport` uses JVM `HttpURLConnection`, whose default HTTP/HTTPS keep-alive connection pool and `SSLSessionContext` are **process-wide**, not partitioned by `topLevelPageUrl` (`SubresourceRewriteTransport.kt`).
  2. **Speculative Loading / Connection Pre-warming (`NATIVE`):** `androidx.webkit:webkit:1.18.0` supports profile prefetch/prerender APIs (unused by Obsidian—good default), while Chromium internal `<link rel="prefetch">` / predictor behavior is `NATIVE` & `UNVERIFIED` on device.
  3. **HSTS Supercookie / Cache Clear on Network Switch (`PARTIAL`):** `onNetworkEnvironmentChanged` only clears `recentBlockedPageStartedUrls` (`WebViewController.kt:388-391`); does not flush WebView HTTP cache or idle socket pools.

---

### Category 10: Bounce Tracking Protection — **`MISSING`**
- **Verified Implementation:**
  - `MainFrameRedirectTracker.kt:61-63` records `sawThirdPartyHop` and exposes `fun hasThirdPartyBounceInChain(tabId: String): Boolean`, **which has ZERO callers across the entire `app/src/main/java` codebase** (verified via `grep`).
  - `MainFrameRedirectTracker` currently enforces only hop limits (`12`), cycle limits (`3`), `$removeparam` rewrite deduplication (`16`), and last HTTP method (`GET`/`POST`).
- **Brave & Firefox Comparison:**
  - **Brave:** Implements **Debouncing** (extracts destination URL from known bounce-tracker query/path patterns before navigating, bypassing the intermediate hop) + **Unlinkable Bouncing** (isolates temporary bounce storage).
  - **Firefox:** Implements **Bounce Tracking Protection** (stateful bounce detection that automatically purges cookies & site data for non-interacted redirector domains via a periodic sweeper).
- **Missing Behaviors & Gaps:**
  1. **Stateful Bounce Storage Purging (`MISSING`):** Never calls `WebStorageCompat.deleteBrowsingDataForSite()` (`webkit:1.18.0`) or clears cookies/storage for detected non-interacted third-party bounce domains despite `hasThirdPartyBounceInChain` already stubbed.
  2. **URL Debouncing (`MISSING`):** No pattern-based debouncing rules (e.g., skipping intermediary redirect wrappers like `l.facebook.com`, `out.reddit.com`, `t.co` where applicable when destination URL is embedded).
- **Do Not Rebuild:** Reuse `MainFrameRedirectTracker` (`sawThirdPartyHop` / `redirectHops`) rather than creating a second redirect state machine.
- **Feasibility & Verification:** **Highly actionable in Kotlin** using `MainFrameRedirectTracker` (extend to retain bounced 3P hosts + user-interaction/prior-cookie checks) paired with `WebStorageCompat.deleteBrowsingDataForSite` and `NavigationFilter` debouncing.

---

### Category 11: Tracking Parameter Removal — **`PARTIAL`**
- **Verified Implementation:**
  - Native `adblock-rust` `$removeparam` evaluation + strict same-origin/query-subsequence `UrlRewriteValidator.kt`.
  - Enforced on top-level `GET` navigations (`NavigationFilter.kt`, `WebViewController.evaluateAndLoadUrl` & `shouldOverrideUrlLoading`) and `$third-party`/`$1p` `GET`/`HEAD` HTTP(S) subresources & Service Workers (`SubresourceRewriteTransport.kt`, recovering `Sec-Fetch-Site: cross-site` via `RequestClassifier.kt`).
- **Brave & Firefox Comparison:**
  - **Brave:** Applies Brave's dedicated curated query-parameter stripping rules globally (covering `fbclid`, `gclid`, `mc_cid`, `yclid`, `utm_*`, etc.) across navigations, subresources, and **"Copy clean link" / Share**.
  - **Firefox:** Applies Query Parameter Stripping (Strict / Private Browsing) and **"Copy Without Site Tracking"** using Mozilla's `strip-on-share` list.
- **Missing Behaviors & Gaps:**
  1. **Dedicated Query-Stripping Filter List (`MISSING`):** Only EasyPrivacy's subset of `$removeparam` rules is loaded; Brave/AdGuard URL Tracking Protection parameter lists are not included in `DefaultFilterLists.kt`.
  2. **Clean Share / Copy Link Stripping (`MISSING`):** `BrowserScreen.kt` Share intent (`Intent.ACTION_SEND`) and clipboard URL copy transmit raw URLs without parameter sanitization.
  3. **`POST` Form / Beacon Query Stripping (`BLOCKED`):** `WebResourceRequest` omits `POST` bodies (`SubresourceRewriteTransport` safely leaves `POST` on native WebView).

---

### Category 12: Canvas Fingerprinting — **`PARTIAL`**
- **Verified Implementation:**
  - `FingerprintProtectionScriptBuilder.kt:128-347` wraps `CanvasRenderingContext2D.getImageData`, `HTMLCanvasElement.toDataURL`, `HTMLCanvasElement.toBlob`, and `OffscreenCanvas.convertToBlob` in main-world `DOCUMENT_START_SCRIPT` using deterministic per-origin/per-session/per-private-tab SHA-256 pixel farbling (`±1` standard / `±2` strict), guarding `<16px` and `alpha === 0` pixels and cloning to avoid mutating visible canvas contents.
- **Brave & Firefox Comparison:**
  - **Brave:** Implements C++ Blink canvas farbling across documents, **all Web Workers (`DedicatedWorker`, `SharedWorker`, `ServiceWorker`), iframes (including sandboxed)**, `OffscreenCanvas`, `WebGL`, and `isPointInPath`.
  - **Firefox:** Randomizes/blocks canvas readbacks with site permission prompt (`privacy.resistFingerprinting` / ETP known fingerprinters) across documents and workers.
- **Missing Behaviors & Gaps:**
  1. **Worker `OffscreenCanvas` (`MISSING` / `BLOCKED`):** Workers bypass `DOCUMENT_START_SCRIPT`; `OffscreenCanvas.convertToBlob` / `getImageData` inside `DedicatedWorker` or `SharedWorker` is unfarbled unless `Worker` creation is wrapped or intercepted.
  2. **Opaque-Origin Sandboxed Iframes (`PARTIAL`):** `FingerprintProtectionScriptBuilder.kt:42` aborts immediately if `location.origin !== EXPECTED_ORIGIN`—any `<iframe sandbox="allow-scripts">` (`location.origin === "null"`) gets **zero** P21 farbling!
  3. **`isPointInPath` / `isPointInStroke` & `ImageBitmap` / `transferToImageBitmap` (`MISSING`):** Winding-rule path readbacks and `OffscreenCanvas.transferToImageBitmap()` -> `ImageBitmapRenderingContext` paths are unwrapped.

---

### Category 13: WebGL and WebGL2 Fingerprinting — **`PARTIAL`**
- **Verified Implementation:**
  - `FingerprintProtectionScriptBuilder.kt:349-498` wraps `WebGLRenderingContext` & `WebGL2RenderingContext`: `VENDOR`/`RENDERER`, `UNMASKED_VENDOR_WEBGL`/`UNMASKED_RENDERER_WEBGL`, downward capability clamping (`MAX_TEXTURE_SIZE`, `MAX_VERTEX_ATTRIBS`, etc.), `ALIASED_*_RANGE`, `WEBGL_debug_shaders` & Strict `WEBGL_debug_renderer_info` / `EXT_disjoint_timer_query*` hiding, and 1-byte RGBA `readPixels` farbling.
- **Brave & Firefox Comparison:**
  - **Brave:** C++ Blink WebGL/WebGL2 farbling covers parameter noise, `getShaderPrecisionFormat`, `readPixels` (including WebGL2 PBO/typed arrays), `UNMASKED_*` neutralization, and worker WebGL across frames/workers.
  - **Firefox:** RFP normalizes WebGL strings (`Mozilla`), capabilities, extensions, and `readPixels` at Gecko C++ level.
- **Missing Behaviors & Gaps:**
  1. **`getShaderPrecisionFormat`, `getContextAttributes`, `getBufferSubData` (`MISSING`):** Still return native GPU driver precision ranges and attributes.
  2. **Non-`UNSIGNED_BYTE` / `PIXEL_PACK_BUFFER` `readPixels` (`PARTIAL`):** Line `486` (`if (pixels.BYTES_PER_ELEMENT !== 1) return`) skips `Float32Array` / `Uint16Array` / `Uint32Array` WebGL2 texture readbacks and WebGL2 PBO (`number` offset) `readPixels`.
  3. **Worker-Scope WebGL (`MISSING` / `BLOCKED`) & Sandboxed `null`-origin Frames (`PARTIAL`)**.

---

### Category 14: WebGPU Fingerprinting — **`MISSING`**
- **Verified Implementation:**
  - **None.** `grep` confirms zero references to `gpu`, `navigator.gpu`, `GPUAdapter`, `requestAdapter`, or `GPUDevice` anywhere in `app/src/main/java/`.
- **Brave & Firefox Comparison:**
  - **Brave:** Protects/farbles WebGPU (`navigator.gpu.requestAdapter()`, `GPUAdapter.info`, `features`, `limits`, buffer readbacks) in Chromium Blink C++ under Fingerprinting Shields.
  - **Firefox:** Controls/gates WebGPU exposure behind RFP/platform flags (`dom.webgpu.enabled`).
- **Missing Behaviors & Gaps:**
  1. **Zero `navigator.gpu` / `GPUAdapter` Protection (`MISSING`):** On modern Android System WebView builds with WebGPU enabled (Android 12+ Vulkan), sites can read raw GPU vendor/architecture/device IDs (`GPUAdapterInfo`), hardware limits, and supported features directly via `navigator.gpu.requestAdapter()`, bypassing WebGL protections! (Whether WebGPU is active on a given device's WebView APK is `UNVERIFIED` in this container.)
- **Feasibility & Verification:** Actionable immediately via `FingerprintProtectionScriptBuilder` (`DOCUMENT_START_SCRIPT`) to generalize `GPUAdapter.info`, clamp `limits`/filter debug `features`, or return `null` in `Strict` mode; test via Node V8 mock + device verification.

---

### Category 15: Audio Fingerprinting — **`PARTIAL`**
- **Verified Implementation:**
  - `FingerprintProtectionScriptBuilder.kt:500-664` perturbs `AudioBuffer.getChannelData`/`copyFromChannel` (WeakMap-idempotent), `AnalyserNode.getFloat*`/`getByte*` readbacks, and `Strict` `baseLatency`/`outputLatency` quantization while preserving live audio playback.
- **Brave & Firefox Comparison:**
  - **Brave:** C++ WebAudio farbling adds deterministic per-session noise inside `AudioBuffer` / `OfflineAudioContext` rendering pipelines and `AnalyserNode` across all realms (including `AudioWorklet` timing/buffers).
  - **Firefox:** RFP standardizes audio channel layouts, sample rate/latency constants, and adds noise/blocks silent offline audio fingerprinting.
- **Missing Behaviors & Gaps:**
  1. **`AudioContext.sampleRate` & `AudioDestinationNode.maxChannelCount` (`MISSING`):** Hardware DAC sample rate (`44100` vs `48000` vs `96000`) and speaker/headphone `maxChannelCount` remain exposed.
  2. **Oscillator / DynamicsCompressor Offline Graph Timing & `AudioWorklet` (`PARTIAL` / `BLOCKED`):** `AudioWorkletGlobalScope` runs off main thread without `DOCUMENT_START_SCRIPT`; main-thread `AudioBuffer` coverage catches standard DynamicsCompressor/OfflineAudioContext fingerprints, though `getOutputTimestamp()` / `state` timing is unwrapped.
  3. **Omitted in Sandboxed `null`-origin Iframes (`PARTIAL`)**.

---

### Category 16: Font Fingerprinting — **`PARTIAL`**
- **Verified Implementation:**
  - `FingerprintProtectionScriptBuilder.kt:666-760` perturbs `CanvasRenderingContext2D.measureText` (`width`, `actualBoundingBoxRight`) by deterministic font-hash sub-pixel factor (`<= 0.08%`) and restricts `FontFaceSet.prototype.check` in `Strict` mode to generic CSS families, core Android fonts (`Roboto`, `Noto`, `Droid`), and loaded `@font-face` rules.
- **Brave & Firefox Comparison:**
  - **Brave:** Restricts Blink's C++ system font visibility to a curated OS allowlist + per-eTLD+1 **farbling of system font enumeration** and `measureText`/`getBoundingClientRect` randomization.
  - **Firefox:** Enforces `font.system.whitelist` at Gecko layout level so un-allowlisted locally installed fonts never resolve in CSS `font-family` measurement spans.
- **Missing Behaviors & Gaps:**
  1. **DOM Layout Span Font Enumeration (`BLOCKED` / `MISSING`):** Measuring `<span style="font-family: 'CustomFont', monospace">` via `offsetWidth`/`offsetHeight`/`getBoundingClientRect()`/`Range.getClientRects()` is **unprotected** (WebView hides Blink C++ `FontCache` system-font filtering, and `measureText` wrappers don't cover CSS DOM layout geometry).
  2. **Additional `TextMetrics` Fields & `queryLocalFonts()` (`MISSING`):** `actualBoundingBoxLeft`, `actualBoundingBoxAscent`, `actualBoundingBoxDescent`, `fontBoundingBoxAscent`/`Descent`, and `window.queryLocalFonts` are not wrapped.

---

### Category 17: Navigator and Client Hints — **`PARTIAL`**
- **Verified Implementation:**
  - `FingerprintProtectionScriptBuilder.kt:762-884` normalizes `hardwareConcurrency` (2/4/8 or 4 in Strict), `deviceMemory` (2/4), `platform` (`Linux armv81` or `Linux x86_64`), `Strict` empty `plugins`/`mimeTypes`, and `navigator.userAgentData` (`mobile`, `platform`, `getHighEntropyValues` redacting `model`, `wow64`, `platformVersion`, `uaFullVersion`, `fullVersionList`).
- **Brave & Firefox Comparison:**
  - **Brave:** Reduces UA & HTTP `Sec-CH-UA-*` Client Hints at Chromium `NetworkService` level (suppressing `Sec-CH-UA-Model`, `Platform-Version`, `Bitness`, `Full-Version-List`), caps `hardwareConcurrency`/`deviceMemory`, omits `plugins`, spoofs/neutralizes Battery/NetworkInfo/Keyboard/Languages in Strict mode, and covers Workers.
  - **Firefox:** Spoofs desktop/generic UA & OS strings (`RFP`), zeroes plugins, disables `NetworkInformation`/`Battery`/`DeviceMemory`/`UserAgentData`, and standardizes `navigator.languages` (`en-US`).
- **Missing Behaviors & Gaps:**
  1. **HTTP `Sec-CH-UA-*` Client Hint Headers & Low/High-Entropy Header Negotiation (`BLOCKED`):** Chromium WebView emits HTTP `Sec-CH-UA*` headers before JS runs and responds to `Accept-CH` server headers natively; Obsidian only wraps JS `navigator.userAgentData`.
  2. **`X-Requested-With` Header (`MISSING`):** WebView's `WebSettingsCompat.setRequestedWithHeaderOriginAllowList` (`webkit:1.18.0`) is not set to `emptySet()`.
  3. **Native `User-Agent` Mobile String & `wv` Token (`PARTIAL`):** `WebViewController.kt:1254` sets `userAgentString = null` in mobile mode—on WebView builds prior to full UA reduction, `navigator.userAgent` and HTTP `User-Agent` expose `; wv)` (advertising Android WebView) plus device model and OS build version!
  4. **Additional Navigator Surfaces (`MISSING`):** Missing JS protection for `navigator.languages` (system locale list leaks), `navigator.connection` (`NetworkInformation` downlink/rtt/effectiveType), `navigator.getBattery()`, `navigator.maxTouchPoints`, `navigator.webdriver`, `navigator.keyboard`, `navigator.storage.estimate()`, and Worker `WorkerNavigator`.

---

### Category 18: Screen and Device Fingerprinting — **`PARTIAL`**
- **Verified Implementation:**
  - `FingerprintProtectionScriptBuilder.kt:922-949` normalizes `screen.availWidth = width`, `screen.availHeight = height`, `availLeft = 0`, `availTop = 0`, `colorDepth = 24`, `pixelDepth = 24`, leaving `innerWidth`/`innerHeight`/`devicePixelRatio` intact for responsive layouts.
- **Brave & Firefox Comparison:**
  - **Brave:** Spoofs `avail*`/`screenX`/`screenY`/`outerWidth`/`outerHeight`, standardizes/farbles screen bounds in Strict mode, limits sensor APIs (`DeviceOrientation`/`Motion` behind Shields/permissions).
  - **Firefox:** RFP rounds screen/window dimensions to standardized buckets (`200x100` step / viewport matching), forces `devicePixelRatio` = `1`/`2`, **spoofs Timezone to UTC (`Intl.DateTimeFormat`, `Date.getTimezoneOffset`)**, disables Gamepad/Sensors, and normalizes CSS media queries (`prefers-reduced-motion`, `color-gamut`).
- **Missing Behaviors & Gaps:**
  1. **`screen.width`, `screen.height`, `window.outerWidth`, `window.outerHeight`, `window.screenX`/`Y`, `window.devicePixelRatio`, `screen.orientation` (`MISSING`):** Exact physical screen resolution & pixel ratio remain exposed (unlike Firefox RFP or Brave Strict).
  2. **Timezone & Locale Fingerprinting (`MISSING`):** `Intl.DateTimeFormat().resolvedOptions().timeZone` and `Date.prototype.getTimezoneOffset()` reveal exact user timezone (note: Brave intentionally preserves timezone by default for web compatibility, whereas Firefox RFP normalizes to UTC—should be opt-in/Strict if added).
  3. **Device Sensors & Hardware APIs (`MISSING`):** `DeviceMotionEvent`, `DeviceOrientationEvent`, `AbsoluteOrientationSensor`, `Gamepad` (`navigator.getGamepads()`), and `matchMedia` high-entropy queries (`pointer`, `hover`, `color-gamut`, `hdr`) have no JS guards.

---

### Category 19: Worker and Service Worker Protection — **`PARTIAL`**
- **Verified Implementation:**
  - `ServiceWorkerRequestInterceptor.kt` installs process-wide `ServiceWorkerClientCompat` once at startup (`ObsidianBrowserApp.kt:64-67`) gated by `SERVICE_WORKER_BASIC_USAGE && SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST`, routing Service Worker fetches through `WebViewRequestInterceptor` (network blocking, 6 surrogates, `$removeparam` rewrite transport, 3P cookie policy).
  - Private tabs receive separate `ProfileStore` profiles (`obsidian_private_$tabId`) when `MULTI_PROFILE` is supported (`CookieHardeningPolicy.kt:208`).
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Isolate Workers & Service Workers per storage partition key (dFPI / Ephemeral Storage), inject fingerprinting/WebSocket/cookie shields inside worker threads, and ensure Private browsing isolates or disables persistent Service Workers cleanly.
- **Missing Behaviors & Gaps:**
  1. **No JS Protections Inside Workers (`BLOCKED` for `ServiceWorker`/`AudioWorklet`, `MISSING` mitigation for `DedicatedWorker`):** `WebViewCompat.addDocumentStartJavaScript` injects ONLY into Document `Window` scopes. Inside `DedicatedWorker`, `SharedWorker`, and `ServiceWorker`, scripts bypass P18 scriptlets, P20 `WebSocket` JS wrapper, and P21 Canvas/WebGL/Navigator farbling. (`Window.Worker` / `SharedWorker` could optionally be wrapped or restricted in `Strict` mode for blob/same-origin shimming, while `ServiceWorker` runs background-only.)
  2. **Service Worker Context & Privacy Blind Spots (`PARTIAL`):** `ServiceWorkerControllerCompat` is a process-wide singleton omitting `tabId`, `topLevelPageUrl`, and `isPrivate`. Consequently, `$domain=`/`$third-party` filtering relies solely on HTTP `Referer`/`Origin` headers (falling back conservatively when omitted), and `ServiceWorkerRequestInterceptor.evaluateServiceWorkerRequest` queries normal `webViewController::isThirdPartyCookiesAllowed` (`ObsidianBrowserApp.kt:66`) rather than knowing if the Service Worker belongs to a private tab!
  3. **Legacy WebViews Without `MULTI_PROFILE` (`BLOCKED`):** On devices lacking `MULTI_PROFILE`, Service Worker registrations in Private Tabs share storage with Normal Tabs.

---

### Category 20: Referrer Protection — **`PARTIAL`**
- **Verified Implementation:**
  - `RequestClassifier.trimRefererOriginIfCrossSite` (`RequestClassifier.kt`) trims cross-site `Referer` headers to `scheme://origin/` inside `HttpUrlConnectionSubresourceTransport` (P20).
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Apply cross-site referrer trimming (`strict-origin-when-cross-origin` / `same-origin` strict mode) globally across Chromium/Gecko HTTP requests AND `document.referrer` / ping / CSP transitions; Brave also caps cross-origin referrer length/granularity and supports stricter cross-site stripping.
- **Missing Behaviors & Gaps:**
  1. **Applies Only to `$removeparam`-Rewritten Subresources (`PARTIAL`):** Normal native WebView main-frame navigations and un-rewritten subresources rely strictly on Chromium WebView's default `strict-origin-when-cross-origin` policy (`NATIVE`)—`trimRefererOriginIfCrossSite` never executes on them (`BLOCKED` to mutate headers on `shouldInterceptRequest` `null` passthrough).
  2. **No `document.referrer` Hardening or `<meta name="referrer">` / Strict Cross-Site Option (`MISSING`):** Users cannot enable Strict Referrer stripping (`no-referrer-when-downgrade` / omit cross-site `Referer` / strip `document.referrer` cross-origin in `DOCUMENT_START_SCRIPT`).

---

### Category 21: Private Browsing Isolation — **`PARTIAL`**
- **Verified Implementation:**
  - `BrowserTabState.isPrivate` + UI (`TabsScreen.kt:80-93, 195-203`, `BrowserScreen.kt` menu/bottom sheet).
  - Excluded from Room `saved_tabs` (`BrowserViewModel.kt:326`) and `history` (`BrowserViewModel.kt:1377-1380`).
  - Forced 3P cookies off (`WebViewController.kt:228, 238`), isolated per-tab `FingerprintSeedProvider` salts torn down on tab close/renderer crash/Burn/destroyAll (`FingerprintProtectionPolicy.kt:200-255`), and per-tab WebKit `MULTI_PROFILE` (`obsidian_private_$tabId`) created/deleted via `ProfileStore` (`CookieHardeningPolicy.kt:208-241`, `WebViewController.kt:498-503, 960-965, 1582-1587, 1622-1626`).
- **Brave & Firefox Comparison:**
  - **Brave:** Off-the-record incognito Chromium Profile (`Profile` OTR in memory, separate cookie/storage/HTTP cache/ServiceWorker/download session, `FLAG_SECURE`, incognito keyboard flag, optional private lock).
  - **Firefox:** Private Browsing GeckoContext (separate in-memory containers, ETP Strict defaults, `FLAG_SECURE` screenshot blocking, **Biometric/PIN lock for Private Tabs**, IME incognito mode, isolated downloads metadata).
- **Missing Behaviors & Gaps:**
  1. **`DownloadManager` Profile Cookie & Room Metadata Leak (`MISSING` Bug/Gap):**
     - `WebViewController.kt:1079` calls `CookieManager.getInstance().getCookie(url)` (the normal profile's `CookieManager`), **not** `ProfileStore.getInstance().getProfile("obsidian_private_$tabId").cookieManager`. Authenticated downloads in Private Tabs fail or leak normal session cookies!
     - `BrowserViewModel.kt:1434-1454` logs every download into Room `downloads` permanently, even from Private Tabs.
  2. **Graceful Degradation Warning When `MULTI_PROFILE` Is Unsupported (`PARTIAL`):** On WebView APKs without `WebViewFeature.MULTI_PROFILE`, `attachPrivateProfile` returns `false` and the Private Tab silently shares normal `CookieManager`/`WebStorage`/HTTP cache with normal tabs (`TabsScreen` allows creating them without a prominent inline warning dialog).
  3. **Android Recents / Screenshot Protection (`FLAG_SECURE`) (`MISSING`):** `MainActivity` does not toggle `WindowManager.LayoutParams.FLAG_SECURE` when a Private Tab is active or visible in Recents.
  4. **Biometric Private-Tab Lock & Incognito Keyboard (`MISSING`):** No `IME_FLAG_NO_PERSONALIZED_LEARNING` on address/search `TextField` in Private Tabs, and no biometric/device-credential lock for Private Tabs (unlike Firefox).
  5. **Strict-by-Default Escalation Option (`MISSING`):** Firefox applies ETP Strict / HTTPS-Only defaults automatically in Private Browsing; Obsidian keeps global settings identical across Normal and Private tabs (except forcing 3P cookies off and rotating FP salt).

---

### Category 22: Site Data Cleanup — **`PARTIAL`**
- **Verified Implementation:**
  - One-tap Flame Burn (`BrowserViewModel.burnAllData`, `WebViewController.burnAllWebData`): clears `CookieManager.removeAllCookies` + `flush()`, `WebStorage.deleteAllData()`, `WebViewDatabase.clearHttpAuthUsernamePassword()`, `webView.clearHistory()`, `webView.clearCache(true)`, `webView.clearFormData()`, Room `history`, resets tabs, rotates `FingerprintSeedProvider`, deletes active private WebKit profiles.
  - History screen supports deleting individual items and clearing all history.
- **Brave & Firefox Comparison:**
  - **Brave:** Granular Clear Browsing Data (time range + selective checkboxes for history, cookies/site data, cache, downloads, permissions), **Forgetful Browsing / Auto-shred site data** (per-site or global clear-on-tab-close), **Clear Data on Exit**, and OS backup exclusion for sensitive browser DBs.
  - **Firefox:** Delete Browsing Data on Quit (granular categories), per-site Storage & Cookies inspector/cleaner, `allowBackup` hardened.
- **Missing Behaviors & Gaps:**
  1. **Burn Does Not Clear Room `downloads` (`MISSING`):** `BrowserViewModel.kt:828-834` calls `repository.clearHistory()` but **never calls `repository.clearDownloads()`**—download URLs and filenames persist in `obsidian_browser.db` after Burn! (Also `site_protection_policies` remain, which may be intended for exceptions—should be a user-selectable option or explicitly documented.)
  2. **Legacy WebStorage Clear vs `WebStorageCompat.deleteBrowsingData` (`PARTIAL`):** Uses `WebStorage.getInstance().deleteAllData()` rather than `WebStorageCompat.getInstance().deleteBrowsingData` (`webkit:1.18.0`), and never clears orphaned `obsidian_private_*` profiles left behind after a process kill (`ProfileStore.getAllProfileNames()` sweep at startup).
  3. **Per-Site Cookie/Storage Viewer & Clear (`MISSING`):** Does not expose `WebStorageCompat.deleteBrowsingDataForSite()` (`webkit:1.18.0`) in `SiteProtectionDialog` or Settings.
  4. **Clear on Exit / Auto-Shred / Forgetful Browsing (`MISSING`):** No "Clear data when app closes" or "Forget site data on tab close" automation.
  5. **Android Auto-Backup Data Leakage (`MISSING`):** `AndroidManifest.xml:10` sets `android:allowBackup="true"` while `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` are **empty template comments**, exposing Room `obsidian_browser.db` (history, bookmarks, downloads, tabs, site policies) and DataStore preferences to Google Drive cloud backup & USB device transfer!

---

### Category 23: Permission Protection — **`PARTIAL`** *(Strict fail-closed default, **`MISSING`** granular site permissions & media/autoplay controls)*
- **Verified Implementation:**
  - `AndroidManifest.xml` follows least-privilege permissions (`INTERNET`, `ACCESS_NETWORK_STATE` only—zero `CAMERA`, `RECORD_AUDIO`, `ACCESS_FINE_LOCATION`, `BLUETOOTH_*`, `READ_EXTERNAL_STORAGE`).
  - `WebChromeClient.onPermissionRequest` (`WebViewController.kt:1042-1057`) explicitly denies `RESOURCE_AUDIO_CAPTURE`/`RESOURCE_VIDEO_CAPTURE` when `WebRtcPolicy.DISABLED`, and delegates otherwise to `super.onPermissionRequest` (system WebView default denies); `onGeolocationPermissionsShowPrompt` is unimplemented (denies silently).
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Provide per-site permission prompts (Ask / Allow / Block / Ephemeral) for Camera, Microphone, Location, Notifications, **Autoplay**, **Protected Media ID (DRM/EME)**, **MIDI**, **Clipboard**, and **Device Motion/Orientation sensors**, plus per-site management UI and tab audio mute.
- **Missing Behaviors & Gaps:**
  1. **No Per-Site Permission Prompt or Management UI (`MISSING`):** Sites needing Geolocation, Protected Media ID (DRM playback), or Camera/Mic (when user wants video calls) are silently denied without user prompt or Room permission store.
  2. **Autoplay & Tab Audio Muting (`MISSING`):** `WebSettings.mediaPlaybackRequiresUserGesture` is left at WebView default (`NATIVE` `true`) with no per-site toggle; `WebViewCompat.setAudioMuted` (`WebViewFeature.MUTE_AUDIO` in `webkit:1.18.0`) is unused.
  3. **Unprompted Web Sensors / Clipboard / DRM Controls (`MISSING`):** No JS/WebSettings guard for `Permissions-Policy` / `DeviceOrientation` / `Clipboard.readText()` / `RESOURCE_PROTECTED_MEDIA_ID` preferences.

---

### Category 24: HTTPS Certificate and Connection Security — **`PARTIAL`** *(Strong main-frame SSL/Safe Browsing, **`MISSING`** Cert Viewer & Manifest network hardening)*
- **Verified Implementation:**
  - `WebViewController.onReceivedSslError` (`WebViewController.kt:857-879`) fails closed immediately (`handle.cancel()`), computes SHA-256 fingerprint + issuer/subject/UTC validity via `SslErrorInfo.kt`, requires `"Advanced"` + risk checkbox in `SslWarningDialog`, and scopes overrides strictly in memory to `(tabId, host, primaryError, sha256)` (`ScopedSslExceptionStore`).
  - `WebViewSecurityBridge.kt` enables `WebViewCompat.startSafeBrowsing` + `SafeBrowsingWarningDialog`; `MIXED_CONTENT_NEVER_ALLOW` is unconditional; `SubresourceRewriteTransport` uses platform default TLS verifier + strict downgrade rejection.
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Strict fail-closed TLS, Safe Browsing (Brave proxies lookup prefixes privately; Firefox uses Google/telemetry-minimized lists), **in-app TLS Certificate Viewer** accessible from the address-bar lock/shield icon, and strict `usesCleartextTraffic` / `NetworkSecurityConfig` hygiene.
- **Missing Behaviors & Gaps:**
  1. **In-Page TLS Certificate Inspector (`MISSING`):** Tapping the address-bar lock icon on valid HTTPS sites does not display certificate issuer, validity, or SHA-256 fingerprint (`SslErrorInfo` only runs on broken certs).
  2. **`android:usesCleartextTraffic="true"` Blanket Flag (`PARTIAL`):** Enabled globally in `AndroidManifest.xml:19` to allow explicit HTTP fallbacks in WebView, rather than enforcing a tighter `NetworkSecurityConfig` (Wait: note WebView HTTP navigation requires cleartext allowance unless local `NetworkSecurityConfig` dynamically scopes it, which Android `network_security_config.xml` can only restrict statically—still worth documenting explicitly!).
  3. **CRLSet / OCSP Stapling / Custom CA Policies (`NATIVE`):** Delegated entirely to Chromium & Android OS TrustManager (`UNVERIFIED` on device).

---

### Category 25: Browser Security and Compatibility — **`PARTIAL`**
- **Verified Implementation:**
  - Renderer crash isolation & loop guard (`onRenderProcessGone`, `webViewGeneration` recreation).
  - Unsafe top-level scheme blocking (`javascript:`, `vbscript:`, `data:`, `blob:`) & ungestured external-intent defense (`NavigationFilter.kt`, `WebViewController.kt`).
  - Locked-down `PopupStagingCoordinator` (JS off, file/content access off, multiple windows off, subresources blocked, 2.5s watchdog).
  - `FilterListValidator` anti-DCL checks (rejects ELF/DEX/ZIP/HTML/binary payloads).
  - `proguard-rules.pro` keeps JNI exports, `WebViewClientCompat`, `ServiceWorkerClientCompat`.
- **Brave & Firefox Comparison:**
  - **Brave & Firefox:** Opt out of Google WebView usage telemetry (N/A for custom engines, mandatory opt-out for WebView-based browsers!), harden file/content URI access, control phishing/malware protections without Google identifier leaks, provide safe custom-scheme / intent chooser UX, and ship minified/shrunk release builds (`isMinifyEnabled = true`).
- **Missing Behaviors & Gaps:**
  1. **Missing WebView Telemetry Opt-Out (`MISSING`):** `AndroidManifest.xml` omits `<meta-data android:name="android.webkit.WebView.MetricsOptOut" android:value="true" />`, allowing Android System WebView to upload pseudonymous usage statistics (with package name on popular allowlisted apps) to Google when system Usage & Diagnostics is enabled.
  2. **Main-Tab `allowFileAccess` & `allowContentAccess` Not Explicitly Disabled (`MISSING`):** `WebViewController.applySettings` (`WebViewController.kt:1237-1255`) relies on OS defaults (`allowContentAccess` defaults `true` on all APIs; `allowFileAccess` defaults `true` on API 24–29!) instead of explicitly setting `allowFileAccess = false` and `allowContentAccess = false` like `PopupStagingCoordinator.kt:108-109`.
  3. **Release Build R8 Minification Disabled (`PARTIAL`):** `app/build.gradle.kts:47` sets `isMinifyEnabled = false` on `release`, leaving dead/debug symbols unstripped in release builds (`assembleRelease` also fails signing unless `KEYSTORE_PATH` is supplied).
  4. **Safe Browsing & Download MIME/File Security (`NATIVE` / `PARTIAL`):** `WebViewSafeBrowsing` uses Google Safe Browsing API inside WebView APK (`NATIVE`); `DownloadListener` directly enqueues `URLUtil.guessFileName` to public Downloads via OS `DownloadManager` without warning on executable/APK MIME types or isolating private downloads.
