# P22 — Architecture Gaps: Android System WebView vs Brave & Firefox

> **Purpose:** Explains the exact structural reasons behind the `PARTIAL`, `MISSING`, and `BLOCKED` classifications in `P22_PRIVACY_PARITY_AUDIT.md`, distinguishing **hard Android System WebView platform boundaries** from **fixable Kotlin / Manifest / Room / WebView gaps**, without duplicating P1–P21 architecture.

---

## 1. Engine Comparison Overview

| Architectural Dimension | Brave (Android) | Firefox (Android / Fenix) | Obsidian (Current Architecture) |
| --- | --- | --- | --- |
| **Rendering / JS Engine** | Forked **Chromium Blink/V8** compiled in-app (`chrome/android`) | **GeckoView** (SpiderMonkey + Gecko) bundled in-app | System **Android WebView APK** (`android.webkit.WebView` + `androidx.webkit:1.18.0`) |
| **Network Stack Control** | Full C++ `NetworkService`, `URLLoaderFactory`, `HostResolver` | Full C++ **Necko** (`nsIHttpChannel`, `nsIWebSocketChannel`, TRR DoH) | Callback hooks only (`shouldOverrideUrlLoading`, `shouldInterceptRequest`, `ServiceWorkerClientCompat`) + selective `HttpURLConnection` for `$removeparam` |
| **Multi-Realm JS Guards** | Compiled into Blink C++ (`ContentSettings` / `BraveFarbling`); covers `Window`, `iframe`, `Worker`, `Worklet`, `ServiceWorker` | Compiled into Gecko/SpiderMonkey (`nsRFPService`); covers all JS realms | `WebViewCompat.addDocumentStartJavaScript` injects into **Document `Window` scopes only** |
| **Cookie & Storage Partitioning** | Double-keyed partitioning + **Brave Ephemeral Storage** | **Total Cookie Protection (dFPI)** per-first-party cookie/storage jars | Single binary `setAcceptThirdPartyCookies(true/false)` + Chromium native defaults + `ProfileStore` `MULTI_PROFILE` for private tabs |
| **DNS & CNAME Resolution** | Embedded DoH + `HostResolver` CNAME inspection pre-blocking | Built-in DoH/TRR + ODoH | Passive `ConnectivityManager` Private DNS observation (`DnsPrivacyMonitor`) + pre-`openConnection()` `TrackerDomainGuard` on rewritten hops |

---

## 2. Eight Deep Architectural Gaps Verified in Source

### Gap A: Main-World `DOCUMENT_START_SCRIPT` vs Workers, Worklets & Sandboxed Iframes
- **Where in Obsidian:** `WebViewController.kt` (`privacyScriptHandlers`, `fingerprintScriptHandlers`), `CosmeticInjectionController.kt`, `WebRtcPrivacyPolicy.kt:55`, `FingerprintProtectionScriptBuilder.kt:42`, `CosmeticScriptBuilder.kt`.
- **Root Cause:**
  1. `WebViewCompat.addDocumentStartJavaScript` injects scripts strictly into **Document `Window` realms**; **`DedicatedWorker`**, **`SharedWorker`**, **`ServiceWorker`**, and **`AudioWorklet`** never execute `DOCUMENT_START_SCRIPT`.
     - As a result, a tracker spawning `new Worker(...)` can read unspoofed `navigator.hardwareConcurrency`, `deviceMemory`, `platform`, `userAgentData`, call `OffscreenCanvas` / `WebGL` without P21 farbling, or open raw `new WebSocket(...)` bypassing P20's JS `WebSocket` hook.
  2. Every Obsidian document-start script checks `if (location.origin !== EXPECTED_ORIGIN) return;`. While intentional to prevent cross-origin seed leakage across top-level navigations, **`<iframe sandbox="allow-scripts">` (without `allow-same-origin`) has `location.origin === "null"`**, causing Obsidian's P18 scriptlets, P20 WebRTC/WebSocket wrappers, and P21 anti-fingerprinting guards to **abort immediately and leave sandboxed iframes completely unprotected**.
- **Actionability:**
  - *Partially actionable:* `window.Worker` / `window.SharedWorker` can be wrapped carefully inside `DOCUMENT_START_SCRIPT` (e.g., prepping Blob workers or blocking untrusted workers in `Strict` mode), and sandboxed `null`-origin iframe handling can be analyzed carefully without leaking parent seeds; **background `ServiceWorker` and `AudioWorklet` JS contexts remain `BLOCKED`** by Android System WebView.

### Gap B: Selective `SubresourceRewriteTransport` Boundary vs Native WebView Requests
- **Where in Obsidian:** `WebViewRequestInterceptor.kt:75-171`, `WebViewController.kt:733-771`, `SubresourceRewriteTransport.kt`.
- **Root Cause:** By intentional P15/P17/P19 design (avoiding full MITM proxying of Chromium's HTTP stack), `shouldInterceptRequest` returns `null` for **all main-frame navigations** and **all allowed subresources without `$removeparam`**.
  - Consequently, Obsidian's `TrackerDomainGuard.checkBeforeConnect`, `CookieHardeningPolicy.evaluateSetCookie`, `RequestClassifier.trimRefererOriginIfCrossSite`, and `X-Client-Data` / `X-Requested-With` header stripping **execute ONLY on `$removeparam`-rewritten `GET`/`HEAD` subresources** (~1% of requests), never on standard native WebView subresources or main frames.
  - Furthermore, `HttpUrlConnectionSubresourceTransport` uses JVM `HttpURLConnection`, whose TCP keep-alive pool and TLS `SSLSessionContext` are **global across origins** rather than partitioned by `NetworkIsolationKey`.
- **Actionability:**
  - Expanding `shouldInterceptRequest` to proxy *all* traffic via `HttpURLConnection` is **anti-recommended** (breaks Chromium HTTP/3, QUIC, Brotli, `POST` bodies, `NetworkIsolationKey`, range streaming, and cert pinning). Native request-header mutation and native socket pooling stay **`BLOCKED`** on System WebView; **what IS actionable** is calling `WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webSettings, emptySet())` on native WebView `WebSettings` and partitioning/scoping `HttpURLConnection` `SSLContext`/pooling or `Connection: close` for rewritten cross-site hops.

### Gap C: Main-Frame Passthrough & HTTP Response Header Mutability (`$csp`, HTTPS Subresources)
- **Where in Obsidian:** `WebViewController.kt:739-764`, `CspRuleIndex.kt`, `HttpsUpgradeManager.kt:131-133`.
- **Root Cause:** Native WebView `shouldInterceptRequest` provides no mechanism to inspect or append HTTP response headers (like `Content-Security-Policy` or `Set-Cookie`) while letting Chromium handle TLS, redirects, `307`/`308` `POST` preservation, HTTP auth, downloads, and back/forward history.
  - Therefore `$csp` relies on injecting `<meta http-equiv="Content-Security-Policy">` via `DOCUMENT_START_SCRIPT`, making `frame-ancestors` and `sandbox` permanently **`BLOCKED`** (`UNSUPPORTED_HEADER_ONLY`).
  - Similarly, `HttpsUpgradeManager` skips subresources (`!isForMainFrame`) because upgrading subresource URLs inside `shouldInterceptRequest` would require executing arbitrary subresource HTTP/POST requests in Kotlin instead of Chromium's `URLLoader`.

### Gap D: Cookie & Storage Isolation Ceiling vs dFPI & Ephemeral Storage
- **Where in Obsidian:** `WebViewController.kt:223-247, 498-503, 1079`, `CookieHardeningPolicy.kt:148-241`.
- **Root Cause:**
  1. Android's `CookieManager` exposes only a global or per-`Profile` cookie jar with a binary `setAcceptThirdPartyCookies(webView, boolean)` switch. Neither **Firefox Total Cookie Protection (dFPI)** nor **Brave Ephemeral Third-Party Storage** can be built on top of `CookieManager` / `WebStorage` Java APIs (`BLOCKED`).
  2. When a device's WebView APK lacks `WebViewFeature.MULTI_PROFILE` (pre-Chromium ~121), `AndroidWebKitPrivacyBridge.attachPrivateProfile` returns `false`, and Private Tabs **silently share cookies, `localStorage`, `IndexedDB`, and HTTP cache with Normal Tabs**.
  3. **OS `DownloadManager` Cross-Profile Leak:** `WebViewController.kt:1079` queries `CookieManager.getInstance().getCookie(url)` unconditionally inside `DownloadListener`, ignoring `isPrivateTabs[tabId]` and `ProfileStore.getInstance().getProfile("obsidian_private_$tabId").cookieManager`.

### Gap E: DNS, CNAME Uncloaking & Network-State Observability
- **Where in Obsidian:** `DnsPrivacyMonitor.kt`, `TrackerDomainGuard.kt`.
- **Root Cause:** Android System WebView runs Chromium's `NetworkService` with OS `getaddrinfo()` / Android 9+ Private DNS (DoT) underneath. There is no Java/NDK callback to inspect CNAME DNS chains before socket connection or configure custom DoH resolvers inside WebView (`BLOCKED`). `DnsPrivacyMonitor` is purely observational, and `TrackerDomainGuard` protects only `$removeparam`-rewritten `HttpURLConnection` hops (without CNAME uncloaking).

### Gap F: Unwired Bounce Tracking Hook (`MainFrameRedirectTracker.hasThirdPartyBounceInChain`)
- **Where in Obsidian:** `MainFrameRedirectTracker.kt:61-63, 79-85`.
- **Root Cause:** P19/P20 built bounce-chain tracking (`sawThirdPartyHop`, `hasThirdPartyBounceInChain`), **verified to have 0 callers via `grep` across `app/src/main/java`**. Obsidian neither debounces known redirect wrappers nor purges cookies/site storage (`WebStorageCompat.deleteBrowsingDataForSite`) for third-party bounce domains. This is a clean **`MISSING`** (directly implementable) gap.

### Gap G: Manifest, Backup, Telemetry & WebView Hardening Omissions
- **Where in Obsidian:**
  - `app/src/main/AndroidManifest.xml:10, 19` (`allowBackup="true"`, `usesCleartextTraffic="true"`, missing `MetricsOptOut`).
  - `app/src/main/res/xml/backup_rules.xml` & `data_extraction_rules.xml` (uncommented/blank sample files — zero DB/DataStore exclusions).
  - `app/src/main/java/com/example/engine/WebViewController.kt:1237-1255` (missing `allowFileAccess = false`, `allowContentAccess = false`, `setRequestedWithHeaderOriginAllowList`).
  - `app/src/main/java/com/example/ui/BrowserViewModel.kt:828-850, 1434-1454` (`burnAllData` omits `clearDownloads()`; private downloads persist in Room `downloads`).
  - `app/build.gradle.kts:47` (`isMinifyEnabled = false`).
- **Impact:** Even strong in-memory/WebView privacy protections are weakened if `obsidian_browser.db` (history, bookmarks, downloads, tabs, site policies) backs up to cloud storage by default, WebView reports usage metrics to Google, private downloads write unencrypted metadata to Room, or older Android API 24–29 WebViews allow `file://` access on main tabs. **All of these are 100% fixable without architectural disruption.**

### Gap H: Missing WebGPU (`navigator.gpu`) & Incomplete P21 Surfaces
- **Where in Obsidian:** `FingerprintProtectionScriptBuilder.kt`.
- **Root Cause:** P21 implemented 5 strong surfaces (Canvas, WebGL/2, AudioContext, Font `measureText`/check, Navigator/Client Hints/Screen `avail*`), but omitted **WebGPU (`navigator.gpu`)**, Timezone, `screen.width`/`height`/`DPR`, `AudioContext.sampleRate`/`maxChannelCount`, `getShaderPrecisionFormat`/float `readPixels`, `navigator.languages`/`connection`/`getBattery`/`webdriver`, and `isPointInPath`. Most of these (except Blink C++ font whitelisting and HTTP `Sec-CH-UA*` headers) are directly implementable in `FingerprintProtectionScriptBuilder`.

---

## 3. Summary Decision Boundary: WebView-Achievable vs Engine-Fork Only

| Achievable Cleanly on Current Architecture (P23+ Candidates) | Requires Replacing System WebView (GeckoView / Chromium Fork) |
| --- | --- |
| Manifest `MetricsOptOut`, backup `<exclude>` rules, `allowFileAccess=false`, `allowContentAccess=false`, `REQUESTED_WITH_HEADER_ALLOW_LIST` | CNAME DNS uncloaking & custom in-app DoH inside Chromium sockets |
| `DownloadManager` private profile cookie isolation, private download Room exclusion, `burnAllData` `clearDownloads()`, startup orphan `ProfileStore` sweep, `FLAG_SECURE`, IME incognito, biometric lock | Total Cookie Protection (dFPI) custom 3P cookie jars & Brave Ephemeral 3P Storage |
| Wire `MainFrameRedirectTracker.hasThirdPartyBounceInChain` -> `WebStorageCompat.deleteBrowsingDataForSite` + redirect debouncing | HTTP-header `$csp` (`frame-ancestors`, `sandbox`), HTTP `Sec-CH-UA-*` header stripping, & header sanitization on un-rewritten native requests |
| **WebGPU (`navigator.gpu`)** guard + missing JS FP surfaces (Timezone, `screen`/`DPR` Strict, `sampleRate`, `getShaderPrecisionFormat`, `navigator.*`, `isPointInPath`, `Worker` shim evaluation) | `ServiceWorker` & `AudioWorklet` background realm JS/farbling injection |
| Share/Copy URL query param stripping, additional filter lists (Cookie/Annoyances/URL params), custom lists UI, blocked counters, `no-fetch-if`/`no-xhr-if`/`xml-prune`, SmartBlock surrogates | Chromium C++ `webrtc_ip_handling_policy`, Blink `FontCache` system-font allowlist, & WebSocket frame inspection |
| Valid-HTTPS Certificate Viewer, `MUTE_AUDIO`, per-site permission prompt & Autoplay/Media UI, `usesCleartextTraffic` review | `POST` subresource body inspection/rewriting & Chromium `NetworkIsolationKey` override |
