# OBSIDIAN Chromium Patch Governance & License Rules

## Permitted Sources
- Upstream Chromium (`https://chromium.googlesource.com/chromium/src.git`, pinned `147.0.7727.137`, `BSD-3-Clause`).
- Original OBSIDIAN clean-room patches authored inside `/chromium/patches/`.
- Individually audited `BSD-3-Clause` reference behaviors ONLY where necessary and re-implemented or attributed cleanly under `BSD-3-Clause`.

## Strictly Prohibited Sources
- **Zero** code or patches from `jqssun/android-titanium-browser` (`GPL-2.0`) or GrapheneOS Vanadium (`GPL-2.0-only`).
- **Zero** code or patches from `aerium-browser/aerium-browser-core` or `REBEL-ROOT/omni-browser` (`GPL-3.0`).
- **Zero** proprietary binaries or decompiled code from Kiwi Next / Lemur Browser.
- **Zero** `proprietary_codecs = true` / `ffmpeg_branding = "Chrome"` flags in `args.gn`.

## Clean-Room P24 Audit Against Reference Implementations
- **`gonzazoid/Ultimatum` (`BSD-3-Clause`, `ultimatum_android_147.0.7727.93`, commit `3544b64752`):**
  - Confirms `chrome_public_apk` packaging with `enable_desktop_android_extensions = true` and highlights real phone gaps in M147 (`ToolbarManager` `(ToolbarTablet)` cast, missing `extension_toolbar_container_stub` in `toolbar_phone.xml`, touch DevTools gate, CWS mobile UA).
  - **Explicitly rejected:** Ultimatum's `webstore_private_api.cc` auto-accept install bypass (unnecessary because M147 ships `ExtensionInstallDialogViewAndroid` / `ModalDialogManager`), blanket `management_policy.cc` bypasses, substring URL matching, and `ffmpeg_branding = "Chrome"` / `proprietary_codecs = true`.
- **`aerium-browser/aerium-browser-core` (`GPL-3.0-only`, Chromium `159.0.8154.35`, commit `1be5a656a08a`):**
  - **License-incompatible (read-only architectural reference; ZERO code copied).** Proves `chrome_public_apk` host integration via `@ServiceImpl` / `ServiceLoaderUtil` (no `.aar` build exists) and identifies `chrome://extensions` mobile viewport responsiveness plus extension-process background survival considerations.
- **`jqssun/android-titanium-browser` (`GPL-2.0` + Vanadium `GPL-2.0-only` submodule `ff04c5bbe8a5`):**
  - **License-incompatible (read-only architectural reference; ZERO code copied).** Corroborates `is_desktop_android = true` in `chrome_public_apk` and highlights M147 `tabs_api.cc` null `TabListInterface` and `chrome_paths.cc` read-only `DIR_EXTERNAL_EXTENSIONS` hazards.

## Verified `git apply --check` M147 (`147.0.7727.137`) Patch Series
1. **`0001-phone-extension-toolbar-and-webui-viewport.patch` (Clean-room `BSD-3-Clause`):**
   - Removes the `(ToolbarTablet)` cast in `ToolbarManager.java` so `ExtensionToolbarCoordinator.maybeCreate` accepts `ToolbarPhone` (`ViewGroup`), adds `extension_toolbar_container_stub` to `toolbar_phone.xml`, and adds responsive viewport/width CSS rules (`@media (max-width: 599px)`) to `chrome://extensions`.
2. **`0002-cws-desktop-ua-and-devtools-context-menu.patch` (Clean-room `BSD-3-Clause`):**
   - Rewrites mobile Android HTTP `User-Agent` headers to `(X11; Linux x86_64)` in `net/url_request/url_request_http_job.cc` strictly when `request_info_.url.DomainIs("chromewebstore.google.com")` (derived from live `GetUserAgent()`, zero `net/DEPS` additions), and removes hardware keyboard/pointer gates from `ChromeContextMenuPopulator.shouldShowDeveloperMenu()`.
3. **`0003-android-extension-runtime-stability.patch` (Clean-room `BSD-3-Clause`):**
   - Guards `TabListInterface* tab_list` null dereferences in `chrome/browser/extensions/api/tabs/tabs_api.cc` (`TabsQueryFunction`) and routes `chrome::DIR_EXTERNAL_EXTENSIONS` on `BUILDFLAG(IS_ANDROID)` to writable `chrome::DIR_USER_DATA`.

*Note: All three patches passed `git apply --check` against fetched upstream `147.0.7727.137` sources; full compilation and on-device ART runtime execution remain unverified until compiled outside the 12 GiB RAM AI Studio container. Upstream `TODO(crbug.com/461981075)` popup/command/menu methods in `ExtensionActionDelegateAndroid` also remain unimplemented pending live Chromium runtime build & test.*
