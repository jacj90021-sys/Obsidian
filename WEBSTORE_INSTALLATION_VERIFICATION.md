# WEBSTORE_INSTALLATION_VERIFICATION.md — Chrome Web Store Mechanics & Compatibility

**Requirement:** Verify genuinely how Android Chromium builds support clicking the **original "Add to Chrome" button** on `https://chromewebstore.google.com/`, displaying genuine permission prompts, validating CRX3 signatures, and running MV2/MV3 extensions—without custom fake downloaders.

---

## 1. End-to-End Chrome Web Store Installation Architecture

In Chromium (`//chrome`), installing directly from `https://chromewebstore.google.com/` is NOT a simple `.crx` HTTP download—it is an orchestrated browser-to-store JavaScript/C++ handshake:

```
chromewebstore.google.com DOM ("Add to Chrome" click)
  │
  ▼ Calls privileged API (allowed ONLY for Chrome Web Store origins via _api_features.json)
chrome.webstorePrivate.beginInstallWithManifest3(...)
  │  (chrome/browser/extensions/api/webstore_private/webstore_private_api.cc)
  ▼
1. Browser process verifies store origin & manifest JSON
2. Displays native ExtensionInstallPrompt / ExtensionInstallDialog
   showing exact requested permissions (host access, tabs, webRequest, etc.)
  │  User taps "Add extension"
  ▼
chrome.webstorePrivate.completeInstall(...)
  │
  ▼
WebstoreInstaller / ExtensionDownloader
  │  Fetches signed .crx (CRX3 protobuf) from Google's CWS CDN (clients2.google.com)
  ▼
CrxInstaller + crx_file::Verify(...) (components/crx_file/)
  │  Verifies CRX3 header + SHA-256 + RSA/ECDSA signatures + Web Store publisher proof
  ▼
SandboxedUnpacker -> ExtensionService::AddExtension() -> ExtensionRegistry
```

### Why Standard Chrome for Android & WebView Fail at Step 0
1. **Store Compatibility Gate:** `chromewebstore.google.com` inspects User-Agent, `Sec-CH-UA-Mobile`, `Sec-CH-UA-Platform`, viewport width (`>= 600dp` or Desktop mode), and checks for presence of **`chrome.webstorePrivate`** in the renderer's extension bindings (`extensions/renderer/`).
2. **Engine Strip-Out:** In Android System WebView and stock Chrome for Android, `chrome.webstorePrivate` does not exist (`ENABLE_EXTENSIONS` / `ENABLE_DESKTOP_ANDROID_EXTENSIONS` is false), so the store renders `"Available on Chrome"` / `"Switch to Chrome"` or prompts desktop sync rather than `"Add to Chrome"`.

---

## 2. How Titanium, Aerium & Ultimatum Enable Genuine "Add to Chrome"

| Mechanism Step | Titanium (`android-titanium-browser`) | Aerium (`aerium-browser-core`) | Ultimatum (`gonzazoid/Ultimatum`) / Upstream `desktop_android` |
| :--- | :--- | :--- | :--- |
| **CWS Store Button Activation** | Requires user to toggle **"Desktop site"** on `chromewebstore.google.com` (documented explicitly in Titanium README) so CWS serves desktop DOM + calls `webstorePrivate`. | Uses Chromium's desktop/extension bindings + store compatibility adjustments (`patches/`) so CWS serves `"Add to Chrome"`. | Compiles with `enable_desktop_android_extensions = true` + desktop UA/store-header compatibility so `"Add to Chrome"` invokes `webstorePrivate`. |
| **Desktop Mode Required?** | **Yes** (or automatic domain rule for `chromewebstore.google.com` forcing desktop UA + `Sec-CH-UA-Mobile: ?0` + `Sec-CH-UA-Platform: "Linux"`/`"Windows"` or ChromeOS-compatible desktop Chromium headers). | **No manual toggle if patched per-domain** (or auto-desktop mode on `chromewebstore.google.com`); Chromium `android_desktop` without patching requires >=600dp width or Desktop site toggle. | Desktop site / patched CWS UA rule ensures CWS exposes `"Add to Chrome"` even on <600dp phone screens. |
| **CRX3 Signature & Integrity Verification** | Standard Chromium `crx_file::Verify` + `CrxInstaller` (CRX3 signatures verified; verified contents + publisher key enforcement active for CWS). | Standard Chromium `CrxInstaller` + `crx_file::Verify` against CWS packages. | Standard Chromium `CrxInstaller` CRX3 verification (`chrome/browser/extensions/crx_installer.cc`). |
| **Permission Approval Dialog** | Native Chromium **`ExtensionInstallPrompt`** bridged to Android dialog UI. | Native `ExtensionInstallPrompt` bridged to UI (`bridge/` / `api/`). | Native `ExtensionInstallPrompt` / `ExtensionInstallDialogView` Android UI. |
| **Extension Auto-Updates** | Standard Chromium `ExtensionUpdater` polling CWS `update2/crx` endpoint (same mechanism as desktop Chromium). | Standard Chromium `ExtensionUpdater` against CWS. | Standard Chromium `ExtensionUpdater`. |

**Critical Security Conclusion for Obsidian:** Because `CrxInstaller` validates CRX3 signatures and Web Store proofs natively inside C++ (`components/crx_file`), **Obsidian does NOT weaken security checks** (`g_enable_publisher_key_verification` remains `true`) when installing from the Chrome Web Store. Local sideloading of arbitrary `.crx`/unpacked folders can remain cleanly isolated behind `chrome://extensions` Developer Mode (just like desktop Chrome and Titanium).

---

## 3. Runtime Capabilities & Honest Limitations

### 3.1 Manifest V3 (MV3) Background Service Workers & APIs
- **MV3 Service Workers:** Supported natively in upstream `ENABLE_DESKTOP_ANDROID_EXTENSIONS` (`//extensions/browser/service_worker/`). **Caveat:** Android OS background process eviction (LMKD / Doze) can kill extension renderer/worker processes earlier than on desktop, so Chromium's event-driven wakeups (`ServiceWorkerTaskQueue`, `alarms`, `webNavigation`, `declarativeNetRequest`) are substantially more resilient on mobile than MV2 persistent background pages.
- **`declarativeNetRequest` (`uBlock Origin Lite`, AdGuard MV3):** Runs natively in Chromium's C++ network stack without waking a JS worker on every subresource — **verified working** in Aerium (`uBlock Origin Lite` explicitly verified) and Chromium `desktop_android`.

### 3.2 Manifest V2 (MV2) Status (`uBlock Origin` Full, Legacy Extensions)
- **Important Reality Check:** Upstream Chromium M138–M142+ permanently phased out MV2 extensions (`ExtensionManifestV2Unsupported` / removal of MV2 flags).
  - **Vanilla `ENABLE_DESKTOP_ANDROID_EXTENSIONS` supports MV3 only.**
  - Supporting **MV2** (`uBlock Origin` classic, Violentmonkey MV2, etc.) on modern M145+ Chromium requires **custom source patches** preserving MV2 loading and `webRequestBlocking` (which **Titanium** and **Ultimatum** explicitly maintain, whereas **Aerium** highlights MV3 `uBlock Origin Lite`).

### 3.3 Genuine Per-Feature Compatibility Audit (Do Not Overclaim)
| Extension Capability | Status on Patched Chromium Android (`ENABLE_DESKTOP_ANDROID_EXTENSIONS`) | Technical Notes & Verification |
| :--- | :--- | :--- |
| **Chrome Web Store `"Add to Chrome"`** | **Supported** | Requires `chrome.webstorePrivate` compiled in + automatic desktop UA/width override for `chromewebstore.google.com`. |
| **Permission Prompt (`ExtensionInstallPrompt`)** | **Supported** | Driven natively by C++ `ExtensionInstallPrompt` -> Android modal dialog. |
| **Toolbar Icon & Popup (`chrome.action`)** | **Supported (with UI wiring)** | Upstream `ExtensionActionsBridge` + `ExtensionActionPopup.java` (must handle mobile touch & soft-keyboard bounds). |
| **Content Scripts & Page Injection** | **Supported** | Standard Blink `ScriptInjection` / `UserScriptLoader` per isolated world. |
| **MV3 `declarativeNetRequest` & Service Workers** | **Supported** | Native C++ DNR engine + event-driven service worker lifecycle. |
| **MV2 `webRequestBlocking` (`uBlock Origin`)** | **Only with custom MV2 patches** | Works in Titanium/Ultimatum; **not** in unpatched M142+ upstream Chromium. |
| **Extension Popups / Options Tabs (`chrome-extension://`)** | **Supported** | Rendered in Chromium `WebContents` tabs (`ExtensionTabUtil` must map Obsidian tabs). |
| **Context Menus (`chrome.contextMenus`)** | **Requires Android menu bridge** | Must hook into Obsidian/Chromium link & page long-press context menu (Ultimatum/Kiwi patched this explicitly). |
| **`chrome.windows` / Multi-window desktop assumptions** | **Partial / Emulated** | Extensions assuming multi-monitor screen coordinates or `chrome.windows.create({type: "popup"})` require mobile tab/sheet fallback. |
| **`chrome.nativeMessaging` / `chrome.downloads.open` desktop helpers** | **Unsupported on Android** | Android sandbox forbids arbitrary desktop native host binaries (e.g., KeePassXC native desktop bridge fails unless using HTTP/local-socket variants). |
| **Private / Incognito Extension Gating** | **Supported natively** | Extensions run **disabled by default** in Off-The-Record `Profile`, toggled per-extension via `"Allow in Incognito"` (`util::IsIncognitoEnabled`). |
