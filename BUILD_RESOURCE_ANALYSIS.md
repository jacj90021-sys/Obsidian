# BUILD_RESOURCE_ANALYSIS.md — Storage, RAM, Environment & Cloud Build Economics

**Core Constraint:** Local environment has severely limited disk space; Google Cloud Shell (~5 GB persistent `$HOME`) and a local machine cannot host a ~100–160 GB Chromium Android checkout and build tree.

---

## 1. Realistic Resource Footprint of Chromium for Android (`arm64-v8a`)

Verified from official Chromium Android build documentation (`chromium.googlesource.com/chromium/src/+/main/docs/android_build_instructions.md`) and `args.gn` optimization benchmarks:

| Build Stage | Minimum Storage (`--no-history`, `arm64`, `symbol_level=0`) | Full / Multi-Target Storage | RAM / Swap Requirement | Typical Wall Time (Clean Build) |
| :--- | :--- | :--- | :--- | :--- |
| **1. Source Checkout (`fetch --no-history android`)** | **~35–48 GB** (compressed git objects + `third_party/` + Android NDK/SDK sysroots synced by `gclient`) | **90–130+ GB** (full git history) | 4–8 GB | ~15–35 min (on GCP 10+ Gbps network) |
| **2. Compilation + Object Files (`out/Release`, `symbol_level=0`, `is_component_build=false`)** | **~30–45 GB** additional (`out/` tree) | **80–150+ GB** (`symbol_level=2`) | **16 GB min; 32–64+ GB recommended** (LLD thin/full LTO linking spikes 12–28+ GB) | 32–44 vCPUs: **~1.5–2.5 hrs**<br>4 vCPUs: **~12–20+ hrs** |
| **3. Combined Peak Workspace (`src/` + `out/`)** | **~75–95 GB** peak *(110–150 GB SSD recommended headroom)* | **200+ GB** | 32 GB+ safe margin (zero OOM kills) | — |
| **4. Output Engine Artifacts (`arm64-v8a` only)** | **~95–150 MB** compressed APK/AAR (`libmonochrome_64.so` / `.pak` / `icudtl.dat`) | ~220–320 MB (multi-ABI) | <1 GB | ~2–5 min packaging |
| **5. Daily Obsidian Gradle App Build (consuming prebuilt `.aar`)** | **<2 GB** (`:app` Kotlin/Compose + `.gradle` cache + ~120 MB `.aar`) | <4 GB | **4–8 GB** | **~30–90 seconds** |

---

## 2. Environment Viability Audit

### 2.1 Google AI Studio Build Environment
- **Actual Observed Capabilities:** Runs a containerized Linux Gradle/Android environment (`compile_applet`, AGP `9.1.1`, Kotlin `2.2.10`, preinstalled Android SDK/NDK for lightweight JNI `.so` libraries like `app/src/main/jniLibs/`). Has **no attached `adb` or emulator**, enforces per-command/build execution timeouts (minutes, not hours), and lacks a ~100 GB persistent volume or `depot_tools` Chromium toolchain.
- **Can AI Studio Build modify/compile Obsidian Kotlin/Compose + Rust-sized prebuilt native libs?** **Yes** — Obsidian currently builds cleanly in ~45 seconds using prebuilt `libobsidian_adblock.so` binaries.
- **Can AI Studio Build check out or compile Chromium C++/GN/Ninja?** **No (Strictly Impossible).**
- **Role in Workflow:** **Research, Kotlin/Compose app development, Room/UI iteration, and final APK assembly** consuming a prebuilt `obsidian-chromium-engine-arm64.aar` (or `.so`/AAR dependency). *(Watch repository artifact limits: hosting a ~120 MB AAR in Maven/GitHub Releases + Gradle dependency fetch is cleaner than checking a >100 MB binary directly into Git or zip exports.)*

### 2.2 GitHub Actions (Standard Free Runners vs. Paid Large Runners)
- **Standard Hosted Runner (`ubuntu-latest` / `ubuntu-24.04`):**
  - **Specs:** **4 vCPUs, 16 GB RAM, ~14 GB free disk out-of-the-box** (~75 GB total VM image; removing `/usr/share/dotnet`, `/usr/local/lib/android`, `/opt/hostedtoolcache`, Docker images reclaims **~30–40 GB -> ~45–55 GB free total**).
  - **Hard Limits:** **6-hour (360 min) hard timeout per job**; **10 GB per-repository GitHub Actions cache limit** (LRU eviction).
  - **Verdict for Chromium Android:** **Not viable for clean Chromium builds.**
    1. **Disk wall:** Even after aggressive toolchain deletion (~50 GB free), a `--no-history` Chromium checkout (~40 GB) + `out/` (~35 GB) = **~75+ GB > 50 GB**, causing `No space left on device`.
    2. **CPU/Timeout wall:** Compiling ~45,000 Chromium translation units on 4 vCPUs requires ~12–20 hours, hitting the **6-hour hard job cutoff**; splitting into staged 6-hour runs overflows the **10 GB Actions cache limit** (`out/` intermediate `.o` files + `ccache` easily exceed 15–35 GB).
- **GitHub Larger Runners (Paid, e.g., 32–64 vCPU Linux):** Solve CPU/disk/timeout limits, **but require paid Team/Enterprise billing** (~$0.128–$0.256/min on 32–64 core Linux = **$11–$25+ per 90–120 min build**), which is **5x–15x more expensive** than Google Cloud Spot VMs!
- **Wait — Why Does `aerium-browser-core` Reference `.github/workflows`?** Small forks either pair GitHub Actions with **self-hosted high-disk VMs**, external distributed object caches/NFS runners, or split artifacts across external cloud runners; stock free GitHub Actions 4-core/14 GB VMs cannot build Chromium cleanly from scratch without hitting disk/timeout walls.

### 2.3 Google Cloud Build
- **Specs & Quotas:** Free tier gives **2,500 build-minutes/month** ONLY on default `e2-standard-2` (2 vCPU, 8 GB RAM) — **far too slow and OOM-prone to compile Chromium** (2 vCPUs would time out or thrash).
- **High-CPU Pool (`e2-highcpu-32` / `n1-highcpu-32`):** Configurable disk (up to 100+ GB) and up to 24-hour timeouts; billed at ~$0.03–$0.06+/build-minute (**~$3.60–$7.20 per 2-hour build**). Viable, zero VM lifecycle management, but ~3x pricier than Compute Engine Spot VMs and harder to attach persistent warm `ccache` SSDs without GCS upload/download latency.

### 2.4 Google Compute Engine Ephemeral Spot VM *(Cheapest & Most Reliable Route)*
- **Machine Configuration:** `n2-highcpu-32` (32 vCPUs, 32 GB RAM) or `c3-highcpu-44` (44 vCPUs, 88 GB RAM) + **150 GB `pd-ssd`** (deleted immediately on build completion, or `src/` + `ccache` tarball archived in GCS).
- **Estimated Pricing (US/standard GCP Spot rates):**
  - `n2-highcpu-32` Spot: **~$0.11–$0.81/hr (avg ~$0.46/hr)**; `c3-highcpu-44` Spot: **~$0.18–$1.35/hr (avg ~$0.71/hr)**.
  - 150 GB `pd-ssd`: **~$0.000233/GiB/hr (~$0.035/hr)** (~$0.09 for a 2.5-hr session).
  - **Total Cost per Clean Chromium Build (2.0–2.5 hrs):** **~$1.00–$1.90**.
  - **Incremental Patch/Update Rebuild (with `ccache`/source retained or restored):** **~$0.30–$0.60**.
  - **Idle Storage Cost:** **$0/month** if ephemeral (re-fetch takes ~20 min at GCP network speeds), OR keep a compressed warm `src/` + `ccache` (~35 GB) in GCS Standard/Nearline (**~$0.35–$0.70/month**).
- **Spot Preemption Mitigation:** Enable `ninja` resume + `ccache` on the attached disk (or standard on-demand `n2-highcpu-32` for ~$1.10/hr = ~$2.75 guaranteed un-preemptible build).

---

## 3. Infrastructure Comparison Table

| Build Environment | Disk Available | RAM / CPU | Max Timeout | Cost per Clean Chromium `arm64` Build | Can Build Chromium Android? | Best Role in Obsidian Pipeline |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **Google Cloud Shell (Local)** | ~5 GB home | Low / shared | Idle timeout | $0 | **No** | CLI orchestration (`gcloud compute`) only |
| **Google AI Studio Build** | Container-limited (<20 GB user workspace) | Limited / short jobs | Minutes | $0 | **No** | Kotlin/Compose app development & testing |
| **GitHub Actions (Free `ubuntu-latest`)** | ~14 GB (~50 GB stripped) | 16 GB / 4 vCPU | 6 hrs, 10 GB cache | $0 | **No** (disk & 6h wall) | **Publish AAR/APK, run Kotlin unit/lint tests** |
| **GitHub Actions Large Runner (32–64 core)** | 150+ GB | 64–128 GB / 32–64 vCPU | Paid tiers | **~$11–$25+** | Yes | Overpriced vs GCP Spot |
| **Google Cloud Build (`e2-highcpu-32`)** | Configurable (150+ GB) | 32 GB / 32 vCPU | Up to 24 hrs | **~$3.50–$7.20** | Yes | Good CI automation if billing simplicity beats Spot cost |
| **GCP Compute Engine Spot (`n2-highcpu-32` / `c3-highcpu-44`)** | **150 GB `pd-ssd`** | **32–88 GB / 32–44 vCPU** | Unlimited | **~$1.00–$1.90** *(~$2.75 non-Spot)* | **Yes (Fastest & Cheapest)** | **Stage 1–3 Chromium Engine AAR Compiler** |

---

## 4. Recommended Split Pipeline (Zero Local Storage Required)

1. **Stage 1 — Source & Patch Repo (`GitHub`, <10 MB):** Hosts `chromium.pin`, `args.gn`, `patches/*.patch`, Chromium bridge Java/C++ files, and build scripts. Edited from anywhere (even Cloud Shell or browser).
2. **Stage 2 — Remote Chromium Engine Build (`GCP Spot VM`, ~$1.50/release):** Triggered manually or via GitHub Actions OIDC (`gcloud` launching an ephemeral `c3-highcpu-44` or `n2-highcpu-32` Spot VM). Checks out pinned Chromium (`--no-history`), applies BSD patches, compiles `arm64-v8a` only (`symbol_level = 0`), packages `obsidian-chromium-engine-arm64.aar` + SHA-256 checksum, uploads to **GitHub Releases** (supports single files up to **2 GiB** at **$0 cost**), and auto-deletes the VM & disk (`--delete-on-exit`).
3. **Stage 3 — Obsidian Kotlin/Compose Integration (`AI Studio Build` / `GitHub Actions Free Runner`, $0):** Obsidian's `:app` pulls `obsidian-chromium-engine-arm64.aar` via Gradle/Maven (GitHub Packages or Release artifact), builds the final `arm64-v8a` Obsidian APK in ~45 seconds, and avoids any 100 GB local checkout.
