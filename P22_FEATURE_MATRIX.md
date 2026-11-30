# P22 — Privacy Feature Parity Matrix (Brave / Firefox / Obsidian)

> **Audit Basis:** Verified directly against Obsidian P1–P21 source code, `AndroidManifest.xml`, `native/obsidian-adblock/`, and automated test results (`36` suites, `176` total: `145` passed, `31` host-JNI skipped via `assumeTrue`, `0` failed; `compile_applet` succeeded).

---

## 1. Status Taxonomy

- **`COMPLETE`**: Fully implemented and verified across JVM/Node V8/Robolectric tests within Android WebView capability scope (note: live hardware WebView runtime remains `UNVERIFIED` in headless container).
- **`PARTIAL`**: Core capability implemented and verified, with specific documented gaps vs Brave / Firefox for Android.
- **`MISSING`**: Absent from Obsidian and actionable in Kotlin / Compose / WebView / `androidx.webkit` / Rust JNI / Manifest without replacing System WebView.
- **`NATIVE`**: Relies on underlying Android System WebView (Chromium/Blink) default runtime without explicit Obsidian enforcement.
- **`BLOCKED`**: Blocked by Android System WebView / `androidx.webkit:webkit:1.18.0` API boundaries (requires Chromium/GeckoView fork or unsafe MITM proxy).
- **`UNVERIFIED`**: Live behavior cannot be verified inside this headless container (missing `adb`/emulator or host Linux `libobsidian_adblock.so`).

---

## 2. 25-Category Summary Matrix

| # | Category | Brave (Android Shields) | Firefox (Android / GeckoView) | Obsidian (P1–P21) | Obsidian Category Status | Primary Verified Gap / Boundary |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | Ad blocking & filter-list compatibility | Native `adblock-rust` + multi-lists + ~30 surrogates + 40+ scriptlets | ETP Disconnect lists + SmartBlock shims (full rules via extensions) | `adblock-rust` 0.13.5 JNI + EasyList/EasyPrivacy + `#?#` + 12 scriptlets + 6 surrogates + `<meta>` `$csp` | `PARTIAL` | Only 2 default lists, no custom lists/rules, 6 surrogates, 12 scriptlets, no `:style()`/`:remove()`, no counter badge |
| 2 | Network request protection | Full `NetworkService` interception + header hygiene + Privacy Sandbox off | `nsIContentPolicy` / Necko channel blocking + telemetry opt-outs | `shouldInterceptRequest` subresource block/surrogate/`$removeparam` + `NavigationFilter` + Attribution/Payment off | `PARTIAL` | Native `Allow` & main frames bypass `TrackerDomainGuard` & header rules; `X-Requested-With` not stripped; Topics/prefetch `NATIVE` |
| 3 | WebSocket protection | Full network-stack `$websocket` across window & workers | Necko WebSocket channel blocking across window & workers | `WebSocketRuleIndex` + `403` handshake/mixed check + `DOCUMENT_START_SCRIPT` `window.WebSocket` | `PARTIAL` | Worker-scope `WebSocket` unguarded by JS; live Chromium routing `UNVERIFIED`; post-handshake frames `BLOCKED` |
| 4 | HTTPS upgrades | Strict/Standard Chromium HTTPS-Upgrades (main + subresources + SVCB) | HTTPS-Only (global or Private-only, main + subresources) | `HttpsUpgradeManager` (`STANDARD` / `HTTPS_ONLY`) + `MIXED_CONTENT_NEVER_ALLOW` + POST downgrade check | `PARTIAL` | Subresources on HTTP-granted pages not upgraded; no Private-only HTTPS-Only; HTTPS DNS RR `BLOCKED` |
| 5 | DNS & CNAME tracking protection | DoH resolver + **CNAME uncloaking** before block decisions | In-app DoH/TRR (`Default` / `Increased` / `Max`) | Passive OS Private DNS monitor (`DnsPrivacyMonitor`) + pre-connect `TrackerDomainGuard` on rewritten hops | `PARTIAL` | **CNAME uncloaking** & in-app DoH `BLOCKED` on WebView sockets; `TrackerDomainGuard` only guards `$removeparam` hops |
| 6 | WebRTC privacy | C++ `webrtc_ip_handling_policy` (`disable_non_proxied_udp`) | Gecko `media.peerconnection.ice` IP policies | 3-mode `DOCUMENT_START_SCRIPT` candidate/SDP/stats redaction + `DISABLED` permission denial + `nowebrtc` | `PARTIAL` | C++ ICE socket gathering policy `BLOCKED` in WebView; sandboxed `null`-origin iframe bypass (`PARTIAL`) |
| 7 | Cookie isolation | Partitioned cookies + Ephemeral 3P Storage + 7-day JS cap | Total Cookie Protection (dFPI per-1P cookie jars) | Global 3P cookies off + per-site allow + `CookieHardeningPolicy` on rewritten hops + `MULTI_PROFILE` private tabs | `PARTIAL` | **Total Cookie Protection (dFPI)** `BLOCKED`; no 7-day `document.cookie` cap; `DownloadManager` reads default `CookieManager` |
| 8 | Third-party storage partitioning | Chromium storage partitioning + **Brave Ephemeral Storage** | Gecko dFPI storage partitioning (LS/IDB/Cache/Workers) | Chromium WebView default storage partitioning (`NATIVE`) + per-tab `MULTI_PROFILE` private profiles | `NATIVE` | Ephemeral 3P storage `BLOCKED`; legacy WebView <115 behavior `UNVERIFIED` |
| 9 | Network-state partitioning | Full Chromium `NetworkIsolationKey` cache/DNS/socket split | Gecko partition-keyed cache, DNS, connections, HSTS | Chromium WebView native network partitioning (`NATIVE`) + `networkEpoch` tracking | `NATIVE` | `SubresourceRewriteTransport` shares JVM `HttpURLConnection` pool across sites (`PARTIAL`) |
| 10 | Bounce tracking protection | **Debouncing** + **Unlinkable Bouncing** ephemeral isolation | **Bounce Tracking Protection** stateful storage purge | `MainFrameRedirectTracker.hasThirdPartyBounceInChain` implemented (`:61`) with **ZERO callers** | `MISSING` | Hook is dead/unwired; zero redirect debouncing and zero bounce-domain storage purging |
| 11 | Tracking parameter removal | Curated Brave query-strip list + nav/subresource + **Copy clean link** | Firefox Query Param Stripping + **Copy Without Site Tracking** | `adblock-rust` `$removeparam` + `UrlRewriteValidator` + top-level GET + `SubresourceRewriteTransport` `GET`/`HEAD` | `PARTIAL` | No dedicated URL-tracking list in `DefaultFilterLists`; no **Share/Copy URL param stripping**; `POST` bodies `BLOCKED` |
| 12 | Canvas fingerprinting | C++ Blink farbling across windows, workers, iframes, `isPointInPath` | RFP/ETP canvas randomization/prompt across windows & workers | Main-world `DOCUMENT_START_SCRIPT` (`toDataURL`, `toBlob`, `convertToBlob`, `getImageData`) per-origin SHA-256 | `PARTIAL` | Workers (`OffscreenCanvas`) & `isPointInPath`/`transferToImageBitmap` uncovered; sandboxed `null`-origin frames skipped |
| 13 | WebGL & WebGL2 fingerprinting | C++ WebGL param/precision/`readPixels` farbling across realms | RFP WebGL metadata normalization & extension filtering | `WebGL`/`WebGL2` `getParameter`, caps, debug extension hiding, 1-byte `readPixels` farbling | `PARTIAL` | Missing `getShaderPrecisionFormat`/`getContextAttributes`/float/PBO `readPixels`; worker WebGL & `null`-origin frames |
| 14 | WebGPU fingerprinting | C++ Blink WebGPU adapter/limits/features farbling | RFP / `dom.webgpu.enabled` platform gating | **Zero implementation** (`navigator.gpu` / `GPUAdapter` absent) | `MISSING` | Completely unprotected if device WebView APK enables WebGPU |
| 15 | Audio fingerprinting | C++ Blink `AudioBuffer`/`OfflineAudioContext`/`AnalyserNode` farbling | RFP standardized audio params + noise | `AudioBuffer.getChannelData`/`copyFromChannel`, `AnalyserNode`, Strict latency quantization | `PARTIAL` | Missing `sampleRate`/`maxChannelCount` normalization; `AudioWorklet` & `null`-origin frames uncovered |
| 16 | Font fingerprinting | C++ Blink font allowlist + farbled font enumeration + `measureText` | Gecko `font.system.whitelist` + metric protections | `measureText` (`width`, `actualBoundingBoxRight`) + Strict `FontFaceSet.check` | `PARTIAL` | CSS DOM span `offsetWidth`/`getBoundingClientRect` font enumeration `BLOCKED`/`MISSING`; extra `TextMetrics` & `queryLocalFonts` missing |
| 17 | Navigator & Client Hints | HTTP & JS Client Hint reduction + capped hardware/Battery/NetInfo | RFP generic desktop UA + zeroed hints/plugins/Battery | JS `hardwareConcurrency`, `deviceMemory`, `platform`, `plugins`, `userAgentData` | `PARTIAL` | HTTP `Sec-CH-UA*` headers `BLOCKED`; `REQUESTED_WITH_HEADER_ALLOW_LIST` (`X-Requested-With`) unused; mobile `; wv)` UA; missing `languages`/`connection`/`getBattery`/`webdriver` |
| 18 | Screen & device fingerprinting | `avail*`/coords spoofing + Strict screen bounds + sensor gating | RFP bucketed `screen.*`/DPR + **UTC timezone** + sensors off | `screen.avail*` + `24`-bit color depth (`innerWidth`/`DPR` intact) | `PARTIAL` | `screen.width`/`height`/`outerWidth`/`DPR`/`orientation`, **Timezone** (`Intl`/`getTimezoneOffset`), `DeviceMotion`/`Gamepad`/`matchMedia` uncovered |
| 19 | Worker & Service Worker protection | Partitioned workers + C++ worker shields + incognito SW isolation | dFPI-partitioned workers + private browsing SW isolation | Process-global `ServiceWorkerRequestInterceptor` (block/surrogate/`$removeparam`) + `MULTI_PROFILE` | `PARTIAL` | No JS shields in `Dedicated`/`Shared`/`ServiceWorker`; SW client lacks `tabId`/`topLevelPageUrl`/`isPrivate`; legacy WebView without `MULTI_PROFILE` shares SW storage |
| 20 | Referrer protection | Global cross-origin referrer trimming + strict modes | Global `strict-origin-when-cross-origin` + ETP Strict trimming | `trimRefererOriginIfCrossSite` on **`$removeparam` rewritten subresources only** | `PARTIAL` | Un-rewritten requests rely on Chromium `NATIVE` defaults; no `document.referrer` or Strict referrer toggle |
| 21 | Private browsing isolation | True OTR Chromium Profile + isolated downloads + `FLAG_SECURE` + lock | Separate Gecko private context + **Biometric lock** + `FLAG_SECURE` + ETP Strict | Room exclusions + forced 3P cookies off + private FP salt + `MULTI_PROFILE` (`obsidian_private_$tabId`) | `PARTIAL` | `DownloadManager` reads normal `CookieManager` & logs private downloads in Room; no `FLAG_SECURE`, IME incognito flag, biometric lock, or legacy-WebView warning |
| 22 | Site data cleanup | Granular Clear Data + **Forgetful Browsing** + **Clear on Exit** | Clear on Quit + per-site storage cleaner + backup hardened | One-tap Flame Burn (`WebStorage`, `CookieManager`, `clearHistory`, cache, private profiles) + History delete | `PARTIAL` | Burn misses Room **`downloads`**; `allowBackup="true"` with empty XML exclusion rules leaks `obsidian_browser.db`; no per-site data clear (`deleteBrowsingDataForSite`), Clear-on-Exit, or startup orphan profile sweep |
| 23 | Permission protection | Per-site prompts & controls (Mic/Cam/Geo/Autoplay/DRM/Sensors/Mute) | Per-site prompts + Autoplay block + EME/DRM/Location controls | Minimal Manifest (`INTERNET`/`ACCESS_NETWORK_STATE`) + WebRTC `DISABLED` mic/cam denial; `super` silent deny | `PARTIAL` | No user prompt/per-site grants (Geo/Cam/Mic/DRM fail silently); no Autoplay control, `MUTE_AUDIO`, or Sensor/Clipboard permission gates |
| 24 | HTTPS certificate & connection security | Fail-closed TLS + Safe Browsing proxy + **Cert Viewer** | Fail-closed TLS + Safe Browsing + **Cert Viewer** | Fail-closed SSL + SHA-256 `SslWarningDialog` + Safe Browsing dialog + `MIXED_CONTENT_NEVER_ALLOW` | `PARTIAL` | Missing **in-page TLS Certificate Inspector** for valid HTTPS; `usesCleartextTraffic="true"` blanket manifest flag; OCSP/CT `NATIVE` |
| 25 | Browser security & compatibility | Custom Chromium sandbox + no Google WebView telemetry + R8/ProGuard | Custom Gecko sandbox + telemetry toggles + crash recovery | `onRenderProcessGone` + unsafe-scheme & popup staging + anti-DCL validator + ProGuard keep rules | `PARTIAL` | Missing `android.webkit.WebView.MetricsOptOut` manifest tag; main tabs don't set `allowFileAccess=false`/`allowContentAccess=false`; `isMinifyEnabled = false` in release |

**25-Category Summary Count:**
- `COMPLETE`: **0**
- `PARTIAL`: **21** *(Categories 1, 2, 3, 4, 5, 6, 7, 11, 12, 13, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25)*
- `MISSING`: **2** *(Category 10: Bounce tracking protection; Category 14: WebGPU fingerprinting)*
- `NATIVE`: **2** *(Category 8: Third-party storage partitioning; Category 9: Network-state partitioning — both with documented `BLOCKED`/`PARTIAL` caveats and `UNVERIFIED` live runtime)*

---

## 3. Granular Sub-Capability Matrix (82 Capabilities)

| Cat | Sub-Capability | Status | Obsidian Reference / Root Cause |
| --- | --- | --- | --- |
| 1 | `adblock-rust` network blocking (`@@`, `$important`, `$badfilter`, `$3p`, `$domain=`) | `COMPLETE` | `native/obsidian-adblock/src/lib.rs`, `AdBlockRuntime.kt` |
| 1 | Default EasyList + EasyPrivacy auto-updates (24h WorkManager, SHA-256/ETag, no-DCL) | `COMPLETE` | `DefaultFilterLists.kt`, `FilterListManager.kt`, `FilterListUpdateWorker.kt` |
| 1 | Cookie/Annoyances/uBO/Regional default lists, custom list URLs & custom user rules | `MISSING` | `DefaultFilterLists.kt` has only 2 lists; no custom subscription/editor UI |
| 1 | Standard CSS `##`, `#@#`, `$generichide` + DOM class/id Phase-2 hiding | `COMPLETE` | `CosmeticInjectionController.kt`, `CosmeticScriptBuilder.kt` |
| 1 | Extended procedural `#?#` (`:has-text`, `:-abp-contains`, `:upward`, `:has`, `:not`) | `COMPLETE` | `ProceduralCosmeticEngine.kt` |
| 1 | Cosmetic actions (`:style()`, `:remove()`, `:remove-attr()`, `:matches-css()`, `:xpath()`) | `MISSING` | Explicitly rejected in `ProceduralCosmeticEngine.kt:38-41` |
| 1 | Clean-room scriptlets (12 implemented: `no-op`, `set-constant`, `aopr`, `aopw`, `acs`, `aeld`, `json-prune`, etc.) | `COMPLETE` | `ScriptletRegistry.kt:70-84` |
| 1 | Extended scriptlets (`set-cookie`, `remove-cookie`, `href-sanitizer`, `no-fetch-if`, `no-xhr-if`, `xml-prune`) | `MISSING` | Rejected as unsupported in `ScriptletRegistry.kt:54-55` |
| 1 | Surrogates (`noopjs`, `noopcss`, `noophtml`, `nooptxt`, 1x1 GIF, 2x2 PNG) | `PARTIAL` | `surrogates.rs`, `SurrogateResponseBuilder.kt` (missing SmartBlock/GA/GTM shims) |
| 1 | Page-level `$document`, `$elemhide`, `$genericblock` exceptions | `COMPLETE` | `PageExceptionIndex.kt`, `AdBlockRuntime.kt` |
| 1 | AdBlock blocked request counter / telemetry badge in UI | `MISSING` | Not tracked or shown in `SiteProtectionDialog` / `BrowserScreen` |
| 1 | HTTP-header `$csp` (`frame-ancestors`, `sandbox`, pre-parser enforcement) | `BLOCKED` | `CspRuleIndex.kt:36-37`; `<meta>`-only via `DOCUMENT_START_SCRIPT` |
| 2 | Subresource `shouldInterceptRequest` blocking (`200 OK` empty response) | `COMPLETE` | `WebViewRequestInterceptor.kt` |
| 2 | Top-level navigation blocking, `$popup`/`$popunder` staging, `intent:` fallback check | `COMPLETE` | `NavigationFilter.kt`, `PopupStagingCoordinator.kt` |
| 2 | `ATTRIBUTION_REGISTRATION_BEHAVIOR` & `PAYMENT_REQUEST` disabled | `COMPLETE` | `CookieHardeningPolicy.kt:184-206` |
| 2 | Header hygiene (`TrackerDomainGuard`, `CookieHardeningPolicy`, `Referer`) on **all** subresources | `BLOCKED` | Only executes on `$removeparam` rewritten subresources (`WebViewController.kt:739-770`) |
| 2 | `X-Requested-With` header allowlist restriction (`REQUESTED_WITH_HEADER_ALLOW_LIST`) | `MISSING` | `WebSettingsCompat.setRequestedWithHeaderOriginAllowList` not called |
| 2 | Privacy Sandbox Topics / FLEDGE / Shared Storage explicit toggles | `BLOCKED` | No AndroidX WebKit / `WebSettings` Java APIs |
| 2 | `POST` body request inspection & parameter rewriting | `BLOCKED` | Android `WebResourceRequest` omits request body streams |
| 3 | `$websocket` rule evaluation, mixed `ws://` `403`, & `window.WebSocket` hook | `COMPLETE` | `WebSocketRuleIndex.kt`, `WebViewRequestInterceptor.kt`, `CosmeticScriptBuilder.kt` |
| 3 | Worker-scope `WebSocket` JS interception | `MISSING` | `DOCUMENT_START_SCRIPT` does not run in `Worker` realms |
| 3 | Post-handshake WebSocket frame payload inspection | `BLOCKED` | Unsupported by Android System WebView APIs |
| 4 | Main-frame HTTPS-First (`STANDARD` & `HTTPS_ONLY`) + POST downgrade block | `COMPLETE` | `HttpsUpgradeManager.kt` |
| 4 | Unconditional `MIXED_CONTENT_NEVER_ALLOW` on HTTPS pages | `COMPLETE` | `WebViewController.kt:1249` |
| 4 | Opportunistic HTTP->HTTPS upgrade for subresources on HTTP-granted pages | `MISSING` | `HttpsUpgradeManager.kt:131-133` skips `!isForMainFrame` |
| 4 | Private-Browsing-only HTTPS-Only option & persistent per-site HTTP allowlist | `MISSING` | Only global `STANDARD`/`HTTPS_ONLY` toggle in `BrowserPreferences` |
| 5 | OS Private DNS (DoT) monitoring & `networkEpoch` transition flush | `COMPLETE` | `DnsPrivacyMonitor.kt` |
| 5 | Pre-DNS `TrackerDomainGuard` on `$removeparam` rewritten transport | `COMPLETE` | `TrackerDomainGuard.kt`, `SubresourceRewriteTransport.kt:159` |
| 5 | Pre-DNS CNAME uncloaking & custom in-app DoH for WebView sockets | `BLOCKED` | WebView hides Chromium `HostResolver` / socket stack |
| 6 | 3-mode WebRTC JS candidate/SDP/stats IP redaction + `DISABLED` mic/cam denial | `COMPLETE` | `WebRtcPrivacyPolicy.kt`, `WebViewController.kt:1044-1055` |
| 6 | Chromium C++ `webrtc_ip_handling_policy` ICE socket restriction | `BLOCKED` | Not exposed via `WebSettings` or `WebSettingsCompat` |
| 6 | Sandboxed `null`-origin iframe protection for WebRTC / P21 scripts | `PARTIAL` | `location.origin !== EXPECTED_ORIGIN` guard skips `null` origins |
| 7 | Default 3P cookies off + per-site allow + private tab forced 3P cookies off | `COMPLETE` | `WebViewController.kt:204-247` |
| 7 | `CookieHardeningPolicy` (`SameSite=None; Secure`, `__Host-`/`__Secure-`, domain-toss guard) | `PARTIAL` | Runs only on rewritten subresources (`SubresourceRewriteTransport.kt:198`) |
| 7 | Total Cookie Protection (dFPI per-1P cookie jars) | `BLOCKED` | Single `CookieManager` jar per WebKit `Profile` |
| 7 | JS `document.cookie` / `CookieStore` lifetime capping (7-day cap) | `MISSING` | No JS cookie-expiry wrapper in `DOCUMENT_START_SCRIPT` |
| 7 | Private-tab `DownloadManager` isolated `Profile.cookieManager` lookup | `MISSING` | `WebViewController.kt:1079` reads default `CookieManager.getInstance()` |
| 8 | Chromium storage partitioning (`localStorage`, `IndexedDB`, `CacheStorage`) | `NATIVE` | Handled natively by Chromium 115+ WebView (device runtime `UNVERIFIED`) |
| 8 | Ephemeral third-party storage (tab-lifetime memory backing & auto-clear) | `BLOCKED` | No WebView Java/WebKit hook for ephemeral 3P DOM storage |
| 9 | Chromium network-state partitioning (`NetworkIsolationKey` cache/sockets/DNS) | `NATIVE` | Handled natively by modern Chromium WebView (device runtime `UNVERIFIED`) |
| 9 | Top-level-site partitioned connection pool in `SubresourceRewriteTransport` | `MISSING` | `HttpURLConnection` shares global JVM keep-alive & TLS session pool |
| 10 | Stateful third-party bounce storage purging (`hasThirdPartyBounceInChain`) | `MISSING` | `MainFrameRedirectTracker.kt:61` has **0 callers**; never purges storage |
| 10 | Bounce-tracker URL debouncing (bypass intermediary redirectors) | `MISSING` | No debouncing rule list or redirect extraction |
| 11 | `$removeparam` on top-level GET + `GET`/`HEAD` subresources + SW (`Sec-Fetch-Site`) | `COMPLETE` | `UrlRewriteValidator.kt`, `SubresourceRewriteTransport.kt` |
| 11 | Curated URL Tracking Parameter filter list beyond EasyPrivacy | `MISSING` | Excluded from `DefaultFilterLists.kt` |
| 11 | Tracking parameter stripping on Share / Copy Link | `MISSING` | `BrowserScreen.kt` shares raw `activeTab.url` |
| 12 | Main-world Canvas `toDataURL`/`toBlob`/`convertToBlob`/`getImageData` farbling | `COMPLETE` | `FingerprintProtectionScriptBuilder.kt:128-347` |
| 12 | `isPointInPath`/`isPointInStroke` & `transferToImageBitmap` farbling | `MISSING` | Unwrapped in `FingerprintProtectionScriptBuilder.kt` |
| 12 | Worker-scope `OffscreenCanvas` protection | `MISSING` | Workers bypass `DOCUMENT_START_SCRIPT` |
| 13 | WebGL/WebGL2 `getParameter` masking, cap clamping, Strict extension hiding, RGBA `readPixels` | `COMPLETE` | `FingerprintProtectionScriptBuilder.kt:349-498` |
| 13 | WebGL `getShaderPrecisionFormat` & non-1-byte / PBO `readPixels` | `MISSING` | `BYTES_PER_ELEMENT !== 1` skipped (`:486`); precision method unwrapped |
| 14 | WebGPU (`navigator.gpu`, `GPUAdapter.info`, `limits`, `features`) protection | `MISSING` | Zero WebGPU defenses in `FingerprintProtectionScriptBuilder.kt` |
| 15 | Audio `getChannelData`/`copyFromChannel`/`AnalyserNode` & Strict latency quantization | `COMPLETE` | `FingerprintProtectionScriptBuilder.kt:500-664` |
| 15 | `AudioContext.sampleRate`, `AudioDestinationNode.maxChannelCount` & `AudioWorklet` | `PARTIAL` | `sampleRate`/`maxChannelCount` unwrapped; `AudioWorklet` off-document |
| 16 | Canvas `measureText` perturbation & Strict `FontFaceSet.check` allowlist | `COMPLETE` | `FingerprintProtectionScriptBuilder.kt:666-760` |
| 16 | Blink CSS DOM font-enumeration (`offsetWidth`/`getBoundingClientRect` font whitelist) | `BLOCKED` | WebView exposes no Blink `FontCache` whitelist API |
| 16 | Extended `TextMetrics` (`actualBoundingBoxLeft`/`Ascent`/`Descent`) & `queryLocalFonts` | `MISSING` | Unwrapped in `FingerprintProtectionScriptBuilder.kt` |
| 17 | JS `hardwareConcurrency`, `deviceMemory`, `platform`, Strict `plugins`, `userAgentData` | `COMPLETE` | `FingerprintProtectionScriptBuilder.kt:762-884` |
| 17 | HTTP Client Hints (`Sec-CH-UA*`) suppression on native WebView requests | `BLOCKED` | No WebView Java API to filter Chromium Client Hint HTTP headers |
| 17 | Mobile `User-Agent` `; wv)` / OS build reduction | `PARTIAL` | `webSettings.userAgentString = null` delegates to WebView default |
| 17 | JS `navigator.languages`, `connection`, `getBattery`, `webdriver`, `maxTouchPoints`, `storage.estimate` | `MISSING` | Unwrapped in `FingerprintProtectionScriptBuilder.kt` |
| 18 | `screen.availWidth`/`availHeight`/`availLeft`/`availTop`/`colorDepth`/`pixelDepth` | `COMPLETE` | `FingerprintProtectionScriptBuilder.kt:922-949` |
| 18 | `screen.width`/`height`, `outerWidth`/`height`, `devicePixelRatio`, `orientation`, `matchMedia` | `MISSING` | Intentionally left raw in P21; no Strict normalization mode |
| 18 | Timezone (`Intl.DateTimeFormat`, `getTimezoneOffset`) & Device Sensors/Gamepad guards | `MISSING` | Unwrapped in `FingerprintProtectionScriptBuilder.kt` |
| 19 | Process-global `ServiceWorkerRequestInterceptor` (`block`/`surrogate`/`$removeparam`) | `COMPLETE` | `ServiceWorkerRequestInterceptor.kt` |
| 19 | Service Worker `tabId`/`topLevelPageUrl`/`isPrivate` binding | `BLOCKED` | `ServiceWorkerClientCompat` omits WebView/tab/profile context |
| 19 | Worker-scope JS protection (`DedicatedWorker`/`SharedWorker`/`ServiceWorker`) | `BLOCKED` | `DOCUMENT_START_SCRIPT` applies to Document `Window` only (Window `Worker` wrapper `MISSING`) |
| 20 | Cross-site `Referer` trimming on `$removeparam` rewritten subresources | `COMPLETE` | `RequestClassifier.trimRefererOriginIfCrossSite`, `SubresourceRewriteTransport.kt` |
| 20 | Strict `document.referrer` / native WebView cross-site `Referer` stripping toggle | `PARTIAL` | Native traffic uses Chromium `NATIVE` defaults; no JS/UI toggle |
| 21 | Private tab Room exclusion (`saved_tabs`, `history`), forced 3P cookies off, FP salt | `COMPLETE` | `BrowserViewModel.kt`, `WebViewController.kt`, `FingerprintProtectionPolicy.kt` |
| 21 | Per-tab `MULTI_PROFILE` (`ProfileStore`) isolation on supported WebViews | `COMPLETE` | `CookieHardeningPolicy.kt:208-241` (`UNVERIFIED` on live device) |
| 21 | Private-tab isolation on WebViews lacking `MULTI_PROFILE` | `BLOCKED` | Silently falls back to shared global `CookieManager`/`WebStorage` |
| 21 | Private-tab download exclusion from Room `downloads` + isolated cookie lookup | `MISSING` | Logs to Room `downloads`; uses `CookieManager.getInstance()` |
| 21 | `FLAG_SECURE` Recents/screenshot block, IME incognito flag & biometric private lock | `MISSING` | Not wired in `MainActivity` / `BrowserScreen` / `TabsScreen` |
| 22 | Flame Burn (`CookieManager`, `WebStorage`, HTTP auth, cache, Room `history`, tabs, FP salt) | `COMPLETE` | `BrowserViewModel.kt:828-850`, `WebViewController.kt:1590-1627` |
| 22 | Burn cleanup of Room `downloads` + `WebStorageCompat.deleteBrowsingData` + startup orphan sweep | `MISSING` | `burnAllData` omits `clearDownloads()`; uses legacy `WebStorage.deleteAllData` |
| 22 | Granular per-site data clear (`deleteBrowsingDataForSite`), Clear-on-Exit, Forgetful Browsing | `MISSING` | `WebStorageCompat.deleteBrowsingDataForSite` unused |
| 22 | Android Auto-Backup `<exclude>` rules for `obsidian_browser.db` & `browser_preferences` | `MISSING` | `AndroidManifest.xml:10` `allowBackup="true"` with blank XML rule files |
| 23 | Minimal Manifest perms (`INTERNET`, `ACCESS_NETWORK_STATE`) & WebRTC `DISABLED` mic/cam block | `COMPLETE` | `AndroidManifest.xml:5-6`, `WebViewController.kt:1044-1055` |
| 23 | Per-site permission prompt & UI (Camera, Mic, Location, DRM/EME, Notifications) | `MISSING` | Silent fail-closed `super.onPermissionRequest`; no Geo prompt |
| 23 | Per-site Autoplay control & `WebViewFeature.MUTE_AUDIO` tab mute | `MISSING` | Not wired in `WebViewController` or tab UI |
| 24 | Fail-closed SSL error handling, SHA-256 `SslWarningDialog` & Safe Browsing warning UI | `COMPLETE` | `WebViewController.kt:857-894`, `SslErrorInfo.kt`, `WebViewSecurityBridge.kt` |
| 24 | In-page TLS Certificate Viewer for valid HTTPS connections | `MISSING` | Lock icon opens `SiteProtectionDialog`, no certificate chain details |
| 24 | `android:usesCleartextTraffic="true"` blanket manifest policy | `PARTIAL` | Enables HTTP across entire app process for WebView fallback |
| 25 | Renderer crash recovery, locked-down popup staging & anti-DCL filter validation | `COMPLETE` | `WebViewController.kt:942-981`, `PopupStagingCoordinator.kt`, `FilterListValidator.kt` |
| 25 | WebView usage-statistics telemetry opt-out (`android.webkit.WebView.MetricsOptOut`) | `MISSING` | Absent from `AndroidManifest.xml` |
| 25 | Explicit `allowFileAccess = false` & `allowContentAccess = false` on main tab `WebView` | `MISSING` | `WebViewController.kt:1237-1255` leaves OS defaults (`true` on API 24–29 / content) |
| 25 | Live Android ART / Blink hardware & WebView APK verification (`adb` / emulator) | `UNVERIFIED` | Headless container has no attached `adb` device or emulator |
| 25 | Host Linux JNI execution of 31 `assumeTrue`-gated integration tests | `UNVERIFIED` | Host `libobsidian_adblock.so` & `rustc` absent in container snapshot |

**Granular 82-Capability Status Breakdown:**
- `COMPLETE`: **31**
- `PARTIAL`: **7**
- `MISSING`: **29**
- `NATIVE`: **2**
- `BLOCKED`: **11**
- `UNVERIFIED`: **2** *(plus runtime unverified caveats noted explicitly for `COMPLETE`/`NATIVE` WebView items)*
*(Total = 31 + 7 + 29 + 2 + 11 + 2 = **82 capabilities**)*

---

## 4. Prioritized Actionable Backlog (For Future P23+ Planning)

### Tier 1 — High-Impact Privacy & Security Fixes (Zero Architecture Risk)
1. **Harden Manifest & Backup Rules:** Add `<meta-data android:name="android.webkit.WebView.MetricsOptOut" android:value="true" />` and `<exclude>` rules for `obsidian_browser.db` & DataStore in `backup_rules.xml` / `data_extraction_rules.xml` (or set `allowBackup="false"`).
2. **Fix Private Tab Leaks & `FLAG_SECURE`:** Fix `DownloadListener` to read `ProfileStore` cookie jar on private tabs and exclude private downloads from persistent Room `downloads` (or wipe on tab close/Burn); apply `FLAG_SECURE` when active tab `isPrivate` and IME `IME_FLAG_NO_PERSONALIZED_LEARNING`; warn clearly when `MULTI_PROFILE` is unsupported.
3. **Fix Burn Downloads & Orphan Profiles:** Purge Room `downloads` in `burnAllData`, switch to `WebStorageCompat.deleteBrowsingData`, sweep orphaned `obsidian_private_*` profiles at startup, and wire `WebStorageCompat.deleteBrowsingDataForSite` for per-site clearing & Clear-on-Exit.
4. **Hardening `WebSettings`:** Explicitly set `allowFileAccess = false`, `allowContentAccess = false`, and `WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webSettings, emptySet())` when `REQUESTED_WITH_HEADER_ALLOW_LIST` is supported.
5. **Wire Dead `MainFrameRedirectTracker.hasThirdPartyBounceInChain`:** Implement Bounce Tracking storage purging (`WebStorageCompat.deleteBrowsingDataForSite`) for non-interacted third-party bounce domains + optional debouncing.

### Tier 2 — WebView-Achievable Privacy Parity Improvements
6. **Add WebGPU (`navigator.gpu`) & Remaining JS Fingerprinting Shields:** Guard `navigator.gpu.requestAdapter` / `GPUAdapter.info`/`limits`/`features`; close P21 gaps (`screen.width`/`height`/`DPR` in Strict, `Intl.DateTimeFormat`/Timezone in Strict, `sampleRate`/`maxChannelCount`, `getShaderPrecisionFormat`/float `readPixels`, `navigator.languages`/`connection`/`getBattery`/`webdriver`, `isPointInPath`, sandboxed/worker wrappers where feasible).
7. **Share URL Tracking Param Stripping & URL Parameter List:** Strip tracking query params (`utm_*`, `fbclid`, `gclid`, etc.) on Share/Copy Link using `UrlRewriteValidator` + optional dedicated URL-tracking filter list in `DefaultFilterLists`.
8. **Expand AdBlock Compatibility & UI:** Add curated Cookie/Annoyances/Regional lists + custom list subscription URLs + blocked counter badge + `no-fetch-if`/`no-xhr-if`/`xml-prune`/`href-sanitizer` scriptlets + SmartBlock/GA/GTM clean-room surrogates.
9. **Certificate Viewer & Permission/Audio Controls:** Add valid-HTTPS TLS Certificate Inspector dialog on lock tap, `MUTE_AUDIO` tab mute, and explicit per-site permission UI (`Location`, `Camera`, `Mic`, `Protected Media ID`).
