# LICENSE_AUDIT.md — Open-Source Licensing, Redistribution & Compatibility Audit

**Critical Principle:** Chromium patches carry binding legal obligations. Choosing a copyleft patch base (GPL-2.0-only or GPL-3.0) legally governs **how the entire Obsidian browser APK and Kotlin/Compose source code must be distributed**.

---

## 1. License Matrix Across Evaluated Repositories & OBSIDIAN Components

| Project / Component | Verified License | Derivative / Copyleft Scope | Can OBSIDIAN Stay Proprietary / Permissive? | Binary Redistribution Allowed? | Legal Compatibility & Verdict |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Upstream Chromium** (`chromium.googlesource.com`) | **BSD-3-Clause** (+ component notices: MIT, LGPL, Apache-2.0, MPL-2.0, etc.) | **Permissive** (BSD attribution notices required; LGPL components permit dynamic/library compliance; check codecs separately) | **Yes** | **Yes** (must include `ABOUT`/`LICENSES` credits) | **Safe & Clean Foundation.** |
| **Ultimatum** (`gonzazoid/Ultimatum`) | **BSD-3-Clause** | **Permissive** (retain copyright & disclaimer in source/credits) | **Yes** | **Yes** | **Legally Safe for Patch Reuse** (provided no third-party GPL files are bundled inside specific patches—audit per-file headers before cherry-picking!). |
| **Kiwi Browser** (`kiwibrowser/src.next`, `chromium_extension_patches`) | **BSD-3-Clause** (Copyright Kiwi Browser Authors / Geometry OU) | **Permissive** (attribution required) | **Yes** | **Yes** | **Legally Safe** (archival/stale technical status is the blocker, not license). |
| **Titanium Browser** (`jqssun/android-titanium-browser`) | **GPL-2.0** | **Strong Copyleft** (entire combined browser work must be GPL-2.0) | **No** (Obsidian APK + Kotlin/Compose UI would have to be released as GPL-2.0 source) | Only with full corresponding source code offer | **Copyleft Contamination Risk** if Obsidian wants non-GPL distribution. |
| **GrapheneOS Vanadium** *(Titanium's base)* | **GPL-2.0-only** (`LICENSE.GPL-2.0`, `LICENSE.WebView-note`, `LICENSE.Apache-2.0-note`, `LICENSE.FTL-note`) | **Strict GPLv2-Only Copyleft** | **No** — AND **GPL-2.0-only is legally INCOMPATIBLE with GPL-3.0!** | Only under GPL-2.0-only with full source | **Avoid.** Cannot legally be combined with EasyList/EasyPrivacy GPL-3.0 code or Aerium GPL-3.0 code. |
| **Aerium Browser Core** (`aerium-browser/aerium-browser-core`) | **GPL-3.0** (with proprietary `aerium-UI` & trademark restrictions held by Aerium's owners) | **Strong Copyleft (GPLv3)** | **No!** Third-party adopters linking `aerium-browser-core` into Obsidian **must license Obsidian under GPLv3** (Aerium authors can keep their UI closed only because *they* own the copyright and control both sides). | Only if Obsidian is released under GPLv3 with complete installation & source info (plus Tivoization clause) | **Trap for Unwary Third Parties.** Do **not** assume Aerium's core-UI split allows Obsidian to remain closed source! |
| **Candy Browser** (`sk2andy/candy-browser`) | **MPL-2.0** (uses Mozilla **GeckoView**, MPL-2.0) | Weak file-level copyleft | **Yes** (modified MPL files must stay public; new files can be proprietary) | Yes (with MPL file notices) | **Legally friendly, technically disqualified** (GeckoView, no CWS). |
| **Omni Browser** (`REBEL-ROOT/omni-browser`) | **GPL-3.0** + `TRADEMARK.md` | **Strong Copyleft (GPLv3)** | **No** | Only under GPLv3 without Omni branding | Disqualified (GeckoView + GPLv3). |
| **Lemur Browser** (`lemurbrowser.com`) | **Proprietary / Closed Source** | Closed | N/A | **No** | Disqualified. |
| **Obsidian `libobsidian_adblock.so`** (`brave/adblock-rust` `0.13.5`) | **MPL-2.0** (`native/obsidian-adblock/NOTICE`) | File-level copyleft | **Yes** (modifications to `obsidian-adblock` stay MPL-2.0; compatible with BSD-3-Clause Android app, and GPL-compatible under MPL-2.0 Sec. 3.3) | Yes (retain `NOTICE`) | **Clean & Compatible.** |
| **EasyList / EasyPrivacy Lists** | **Dual-licensed `GPL-3.0-or-later OR CC-BY-SA-3.0`** | Downloaded at runtime as **plain-text data rules** (not compiled into APK binaries) | **Yes** (data files fetched at runtime with attribution in UI/docs; see `DefaultFilterLists.kt`) | Runtime download preserves separation | **Clean** (already architected safely in Obsidian P5). |

---

## 2. Critical Legal & Patent Traps Identified

### Trap 1: Aerium's Core/UI Split Does NOT Exempt Third-Party Adopters from GPLv3
Aerium Browser's README notes that `aerium-browser-core` is GPLv3 while `aerium-UI` is private. Legally, the copyright owner of GPLv3 code is not bound by their own GPL license when combining their own private UI with their own core. **Obsidian is a third party.** If Obsidian compiles, links, or packages `aerium-browser-core` (`api/`, `bridge/`, `patches/`) with Obsidian's Kotlin/Compose UI into a single Android APK, GPLv3 Sections 5 & 6 trigger **for the entire combined program**, requiring Obsidian to disclose its complete source code (including build scripts & installation/signing flexibility rules per GPLv3) under GPLv3.

### Trap 2: GPL-2.0-only (Vanadium) + GPL-3.0 Incompatibility
GrapheneOS's Vanadium patches are explicitly **`GPL-2.0-only`** (`no "or later"` clause). You cannot legally mix `GPL-2.0-only` code (from Vanadium/Titanium) with `GPL-3.0` code (from Aerium, Omni, or GPLv3 dependencies) in the same binary.

### Trap 3: Chromium Media Codecs (`proprietary_codecs = true` / `ffmpeg_branding = "Chrome"`)
Both Ultimatum (`args.gn`) and desktop Chrome builds enable `proprietary_codecs = true` and `ffmpeg_branding = "Chrome"` (bundling H.264/HEVC/AAC decoders/demuxers inside `ffmpeg`).
- **Legal Notice:** Distributing proprietary H.264/AAC codec binaries in commercial or wide public APKs triggers **MPEG LA / Via LA patent licensing obligations** unless:
  1. Built with `proprietary_codecs = false` + `ffmpeg_branding = "Chromium"` (VP8/VP9/AV1/Opus/Vorbis) + Android OS `MediaCodec` hardware decoding passthrough where permitted, OR
  2. Built using Cisco's **OpenH264** binary exemption terms or appropriate patent licensing.

### Trap 4: Google Play Store & Chromium Trademarks / Google API Keys
- Rebranded Chromium builds **must strip Google Chrome trademarks, package IDs, and official Google Sync/Safe Browsing API keys** (Obsidian already uses `com.aistudio.obsidianbrowser.kxmpzq`). Note that Google Play Store apps distributed commercially must also adhere to Google Play's **Device and Network Abuse** / **WebView vs bundled engine** and **Data Safety** disclosures (e.g., declaring Chrome Web Store queries / extension updater network calls).

---

## 3. Cleanest Legal Architecture Recommendation
1. **Use ONLY Upstream Chromium (`BSD-3-Clause`) + strictly audited `BSD-3-Clause` patches** (such as clean-room implementations or verified BSD-3-Clause files from `gonzazoid/Ultimatum` / `kiwibrowser`, checking every file's license header before import).
2. **Never copy files or `.patch` sets from Titanium/Vanadium (`GPL-2.0-only`) or Aerium (`GPL-3.0`)** unless Obsidian commits to open-sourcing the entire application under that exact matching GPL version.
3. Retain Obsidian's existing **MPL-2.0** Rust `libobsidian_adblock.so` (preserving `/native/obsidian-adblock/NOTICE`) and runtime **EasyList/EasyPrivacy** attribution.
4. Default engine builds to `ffmpeg_branding = "Chromium"` / OS `MediaCodec` rather than `ffmpeg_branding = "Chrome"` unless codec patent coverage is secured.
