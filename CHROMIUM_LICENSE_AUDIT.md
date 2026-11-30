# CHROMIUM_LICENSE_AUDIT.md — OBSIDIAN Phase 1 License Compliance Audit

## 1. Audit Summary
Phase 1 establishes clean, verifiable license compliance across **OBSIDIAN**:
- Upstream Chromium base: **`BSD-3-Clause`** (pinned tag `147.0.7727.137`, `https://chromium.googlesource.com/chromium/src.git`).
- Media codec configuration in `/chromium/args.gn`: **`ffmpeg_branding = "Chromium"`** and **`proprietary_codecs = false`** (excludes patented H.264/HEVC/AAC FFmpeg configurations).
- Existing OBSIDIAN Rust adblock engine (`native/obsidian-adblock/`, `brave/adblock-rust` `0.13.5`): **`MPL-2.0`** (notice preserved in `/native/obsidian-adblock/NOTICE`).
- Filter lists (`EasyList` + `EasyPrivacy`): Downloaded cleanly at runtime by user configuration under **`GPL-3.0-or-later OR CC-BY-SA-3.0`** as data only (never statically compiled or bundled inside the APK).
- Strictly prohibited sources: **`GPL-2.0-only`** (Vanadium / Android Titanium Browser) and **`GPL-3.0`** browser shells (Aerium / Omni Browser) are explicitly barred from OBSIDIAN and rejected by `/chromium/scripts/build_chromium_remote.sh` and `ChromiumEngineIntegrationContractTest`.

## 2. Component & Dependency License Matrix

| Component | Source / Pin | License | Mode in OBSIDIAN Phase 1 | Compliance Verification |
| :--- | :--- | :--- | :--- | :--- |
| Upstream Chromium Core + Desktop Android Extensions | `chromium.googlesource.com/chromium/src.git` @ `147.0.7727.137` | `BSD-3-Clause` | Pinned in `/chromium/chromium.pin` (not yet compiled in container) | Automated check in `ChromiumEngineIntegrationContractTest` & `build_chromium_remote.sh` |
| Chromium FFmpeg Build Branding | `/chromium/args.gn` | `LGPL-2.1+` / `BSD` (clean Chromium subset) | `ffmpeg_branding = "Chromium"`, `proprietary_codecs = false` | Asserted in `ChromiumEngineIntegrationContractTest` |
| Chromium Patches Directory | `/chromium/patches/series` | `BSD-3-Clause` | Blueprint `.spec` entries only (0 copyleft files) | Verified clean (`0` GPL files / `0` Vanadium/Aerium patches) |
| Extension Compatibility Reference (`Ultimatum`) | `gonzazoid/Ultimatum` | `BSD-3-Clause` | Reference only in Phase 1; any Phase 2 CWS header patch must be individually audited & cleanly re-implemented/attributed | Enforced by `/chromium/patches/README.md` |
| Titanium Browser / GrapheneOS Vanadium | `jqssun/android-titanium-browser`, `GrapheneOS/Vanadium` | `GPL-2.0` / `GPL-2.0-only` | **EXCLUDED / PROHIBITED** | Guarded by `build_chromium_remote.sh` & unit contract test |
| Aerium / Omni Browser | `aerium-browser/aerium-browser-core`, `REBEL-ROOT/omni-browser` | `GPL-3.0` | **EXCLUDED / PROHIBITED** | Guarded by `build_chromium_remote.sh` & unit contract test |
| Lemur Browser / Kiwi Next | Proprietary binaries | Proprietary | **EXCLUDED / PROHIBITED** | Zero closed binaries or decompiled assets |
| OBSIDIAN Engine Bridge & App | `app/src/main/java/com/example/engine/` | Project license (`BSD-3-Clause` compatible) | Active Kotlin SPI + WebView adapter | Compiled & tested inside `:app` |
| Native AdBlock (`libobsidian_adblock.so`) | `brave/adblock-rust` `0.13.5` | `MPL-2.0` | Unchanged prebuilt 3-ABI `.so` + `NOTICE` | Notice intact in `native/obsidian-adblock/NOTICE` |

## 3. Enforcement Controls Added in Phase 1
1. **`ChromiumEngineIntegrationContractTest.chromiumPinAndArgsGn_complyWithBsdLicenseAndDesktopExtensionsPolicy`:** Fails `:app:testDebugUnitTest` if `/chromium/chromium.pin`, `/chromium/args.gn`, or `/chromium/patches/series` introduces `proprietary_codecs = true`, `ffmpeg_branding = "Chrome"`, `Vanadium`, `android-titanium-browser`, `aerium-browser`, or `omni-browser`.
2. **`/chromium/scripts/build_chromium_remote.sh` (`verify_bsd_compliance`):** Fails before invoking `fetch` or `autoninja` if prohibited codec flags or GPL repository markers exist in `/chromium/`.

## 4. Open License Notice Obligations for Phase 2 (When Chromium Binary Ships)
- Generate and bundle Chromium's generated `about:credits` / `LICENSES` HTML attribution output from `chromium/src` into OBSIDIAN's legal/licenses credits viewer once the remote GCP Chromium engine AAR is built and integrated into `:app`.
