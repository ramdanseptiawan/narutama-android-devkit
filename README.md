<div align="center">

# Narutama Android DevKit

**AI-Powered Android Development, Directly on Android**

*Pure Kotlin In-Process ARM64 Runtime · No Root · 16 KB ELF Page-Aligned · Offline-First*

[![CodeFactor](https://www.codefactor.io/repository/github/ramdanseptiawan/narutama-android-devkit/badge)](https://www.codefactor.io/repository/github/ramdanseptiawan/narutama-android-devkit)
[![Code Quality](https://github.com/ramdanseptiawan/narutama-android-devkit/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/ramdanseptiawan/narutama-android-devkit/actions/workflows/checks.yml?query=branch%3Amain)
![Platform](https://img.shields.io/badge/Android-12--16%20(API%2031--36)-3DDC84?logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%2016%20KB%20ELF-0EA5E9)
![Kotlin](https://img.shields.io/badge/Kotlin-2.3.20%20%7C%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Gradle](https://img.shields.io/badge/Toolchain-JDK%2017%20%7C%20Gradle%209.1%20%7C%20AGP%209.0.1-02303A?logo=gradle&logoColor=white)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

[Overview](#overview) · [Download & Specs](#download--system-requirements) · [Architecture](#system-architecture) · [Key Capabilities](#key-capabilities) · [Interface Preview](#interface-preview) · [Building](#building-the-standalone-apk) · [License](#license--attribution)

</div>

---

## Overview

**Narutama Android DevKit** is a Developer Preview of an adaptive Kotlin and Jetpack Compose mobile IDE that enables developers to create, clone, edit, compile, inspect Git diffs, deploy, and collaborate with real multi-provider AI coding CLIs—directly on **unrooted ARM64 Android devices** across phones, foldables, tablets, and Samsung DeX.

Unlike bridge-based mobile coding tools that depend on external companion apps or loopback HTTP/WebSocket daemons, Narutama ships a **pure Kotlin in-process standalone runtime** (`StandaloneRuntimeBackend`) backed by a 16 KB-aligned JNI POSIX PTY bridge (`libnarutama_pty.so`), an offline-first ARM64 Gradle build engine, and W^X-compliant native launchers for OpenJDK HotSpot and glibc-linked AI CLIs (`agy`, `claude`, `codex`, `opencode`, in-process `api-agent`, and POSIX `bash`).

---

## Download & System Requirements

Pre-built ARM64 standalone APKs, runtime payloads, and checksums are published under **[GitHub Releases](https://github.com/ramdanseptiawan/narutama-android-devkit/releases)**.

> **Current Release Status:** Only the pinned base runtime payload ([`runtime-payload-v1`](https://github.com/ramdanseptiawan/narutama-android-devkit/releases/tag/runtime-payload-v1) — `narutama-arm64-payload-v1.zip`, ~1.03 GB) is currently published on GitHub Releases. A release-signed standalone APK is pending final signing and [redistribution review](docs/licenses/release-evidence.md); in the meantime, build the APK locally using the [instructions below](#building-the-standalone-apk).

| Requirement | Minimum | Recommended / Reference Hardware |
|---|---|---|
| **Architecture** | `arm64-v8a` (64-bit ARM) | ARMv8.1+ with LSE atomics (`HWCAP_ATOMICS`, required for `agy`) |
| **Android OS** | Android 12 (API 31) · No Root | Android 14–16 (API 34–36, 16 KB page-size ready) |
| **Memory (RAM)** | 6 GB RAM (enable `1 GiB / 1 worker` budget in Settings) | 8–12 GB+ RAM (e.g., **Samsung Galaxy S23 Ultra** Phone & Samsung DeX) |
| **Free Storage** | 4 GB free internal storage | 6 GB+ free (standalone JDK 17, SDK 36, Gradle & local Maven cache) |
| **Network** | Fully offline after first cache warm for bundled templates | Internet required only for BYOA/BYOK cloud LLMs, Git remotes, or new dependencies |

> **Verify download integrity before using:**
> ```sh
> # Runtime payload (currently published)
> shasum -a 256 -c narutama-arm64-payload-v1.zip.sha256
>
> # Standalone APK (when published)
> shasum -a 256 -c Narutama-Standalone-ARM64-v<version>.apk.sha256
> ```

---

## Interface Preview

### Tablet & Samsung DeX Multi-Pane Workbench (`>= 720.dp`)
![Tablet and Samsung DeX Multi-Pane IDE](design/previews/04-tablet-dex-ide.png)

### Adaptive Phone Studio (`< 720.dp`)
![Adaptive Mobile IDE on Phone](design/previews/03-mobile-ide-phone.png)

<details>
<summary><strong>View Additional Previews (Design System, Projects Hub & AI Agents)</strong></summary>

<br>

**Obsidian Forge Design System**
![Obsidian Forge Design System](design/previews/01-design-system.png)

**Projects Hub**
![Projects Hub](design/previews/02-projects-phone.png)

**AI Agents, Toolchain Environment & Settings**
![Agents, Environment, and Settings](design/previews/05-agents-env-settings.png)

</details>

---

## System Architecture

Narutama operates strictly within Android 12–16 (`targetSdk = 36`) SELinux W^X and process-isolation rules. Executable ARM64 binaries are packaged uncompressed and **16 KB ELF page-aligned** inside `jniLibs/arm64-v8a` so Android's package installer maps them directly into read-only, `execve()`-permitted `nativeLibraryDir`, while pure data payloads (OpenJDK modules, Gradle jars, Android SDK 36, and pre-seeded Maven artifacts) extract atomically into app-private storage.

![Narutama Android DevKit System Architecture](docs/assets/architecture-overview.png)

### Runtime & Execution Topology

```mermaid
flowchart LR
    Dev["Developer<br/>(Phone · Foldable · Tablet · DeX)"] --> UI["Jetpack Compose Adaptive UI<br/>(Material 3 · Navigation 3)"]
    UI --> Backend["StandaloneRuntimeBackend<br/>(In-Process Kotlin · Zero IPC Bridge)"]

    subgraph Sandbox["Narutama App Sandbox (Single UID · ARM64 · targetSdk 36 · No Root)"]
        Backend --> Workspace["Canonical POSIX Workspace<br/>(filesDir/embedded-devkit/projects)"]
        Backend --> Vault["Security & Trust Layer<br/>(Keystore AES-GCM · Trust Gate · SQLite WAL)"]
        Backend --> BuildEng["StandaloneBuildEngine<br/>(6-Stage Tracker · 12-Category Diagnostics)"]
        Backend --> PtyJNI["libnarutama_pty.so<br/>(16 KB JNI POSIX PTY · TIOCSWINSZ)"]
        Backend --> ApiAgent["api-agent<br/>(In-Process Kotlin OkHttp)"]
        Backend --> GitEng["Git Engine & Checkpoints<br/>(Hunk Diff · refs/narutama/checkpoints)"]

        BuildEng --> JvmLaunch["jvm-launcher.c<br/>(Bionic MTE-Off · Dynamic -Xmx)"]
        JvmLaunch --> Gradle["OpenJDK 17 · Gradle 9.1 · AGP 9.0.1<br/>SDK 36 · ARM64 AAPT2 · SQLite JDBC"]
        Gradle --> MavenCache["Offline-First Bundled & Local<br/>Maven Cache (offline-maven.gradle)"]

        PtyJNI --> AgentLaunch["agent-launcher.c<br/>(glibc 2.44 Loader · FD 198 Live DNS)"]
        AgentLaunch --> CLIs["AI Coding CLIs & Shell<br/>(agy · claude · codex · opencode · bash)"]
    end

    Backend <-->|"Loopback TLS 1.3 (No Root)"| LocalADB["On-Device Wireless ADB<br/>(127.0.0.1 adbd)"]
    LocalADB -->|"Verified APK Install & Target Logcat"| TargetApp["Built Android App"]

    CLIs -->|"Direct BYOA / BYOK Auth"| CloudAI["External or Local LLM Endpoints"]
    ApiAgent -->|"HTTPS / Localhost Ollama"| CloudAI
    Gradle -.->|"Auto-Warm on Cache Miss Only"| RemoteMaven["Google Maven / Maven Central"]
    GitEng <-->|"HTTPS Keystore ASKPASS / SSH"| RemoteGit["Remote Git Hosts"]
```

### Modular Dependency Architecture

Strict unidirectional module boundaries isolate UI features from runtime implementation details: `:feature:*` modules depend exclusively on `:core:runtime-api` contracts and shared core primitives—never directly on `:core:runtime-termux` internals.

```mermaid
flowchart TB
    App[":app<br/>Adaptive Shell · SplashScreen · BuildService · FileProvider"]

    subgraph Features["Feature Modules (:feature:*)"]
        FProj[":feature:projects"]
        FWork[":feature:workspace"]
        FBuild[":feature:build"]
        FAgents[":feature:agents"]
        FTerm[":feature:terminal"]
        FGit[":feature:git"]
        FEnv[":feature:environment"]
        FSet[":feature:settings"]
        FHome[":feature:home"]
    end

    subgraph CoreUI["Core UI & Workbench (:core:*)"]
        CDesign[":core:designsystem"]
        CEditor[":core:editor"]
        CTerm[":core:terminal"]
    end

    subgraph CoreDomain["Core Contracts, Security & Persistence"]
        CRuntimeApi[":core:runtime-api"]
        CModel[":core:model"]
        CCommon[":core:common"]
        CSec[":core:security"]
        CDb[":core:database"]
        CPref[":core:preferences"]
        CFs[":core:filesystem"]
    end

    subgraph RuntimeImpl["In-Process Runtime & JNI Implementation"]
        CRuntimeImpl[":core:runtime-termux<br/>StandaloneRuntimeBackend · JNI PTY · BuildEngine"]
    end

    App --> Features
    App --> RuntimeImpl
    App --> CoreDomain

    Features --> CoreUI
    Features --> CRuntimeApi
    Features --> CModel
    Features --> CCommon

    CoreUI --> CModel
    CoreUI --> CCommon

    RuntimeImpl --> CRuntimeApi
    RuntimeImpl --> CModel
    RuntimeImpl --> CCommon
    RuntimeImpl --> CSec
    RuntimeImpl --> CFs
```

### Offline-First Build & Local Deployment Pipeline

```mermaid
sequenceDiagram
    actor Dev as Developer
    participant UI as Build Console (:feature:build)
    participant Eng as StandaloneBuildEngine
    participant Cache as Local & Bundled Maven Cache
    participant Net as Remote Maven (Opt-In)
    participant Deploy as FileProvider / Loopback Wireless ADB

    Dev->>UI: Run Gradle Task (e.g. :app:assembleDebug)
    UI->>Eng: Verify Project Trust & Acquire Build Lock
    Eng->>Cache: Pass 1: Execute Gradle --offline (offline-maven.gradle)
    alt All Dependencies Cached
        Cache-->>Eng: Resolve Artifacts Offline
    else Cache Miss & Strict Offline OFF
        Eng->>Net: Pass 2: Auto-Warm Missing Dependencies Online
        Net-->>Cache: Persist into Local Maven / Gradle Cache
    end
    Eng-->>UI: Stream 6-Stage Progress & 12-Category Diagnostics
    alt Build Succeeded
        Eng->>Deploy: Verify APK Contents & SHA-256 Digest
        Deploy-->>Dev: 1-Tap Wireless ADB Install + Logcat (or System Installer Handoff)
    else Build Failed
        UI-->>Dev: Clickable File:Line Jump & Secret-Redacted AI-10 Error Forwarding
    end
```

---

## Key Capabilities

### 1. Adaptive Obsidian Forge UI/UX (Phone, Foldable, Tablet & Samsung DeX)
- **Material 3 Adaptive Navigation**: Automatically transitions between a compact bottom navigation layout on phones (`< 720.dp`) and a desktop-class navigation rail with multi-pane workbench on tablets, foldables, and Samsung DeX (`>= 720.dp`), with full edge-to-edge system bar and IME inset handling.
- **Multi-Pane Studio Workspace**: Collapsible project explorer, multi-tab code editor, draggable resizable side dock (AI PTY Terminal / Managed Build Console / Unified Git Diff Viewer), and hardware keyboard shortcuts (`Ctrl+S`, `Ctrl+P`, `Ctrl+Shift+B`, `Ctrl+\``).
- **Three High-Contrast Developer Themes**: *Obsidian Forge* (Dark IDE), *Daylight Studio* (Light), and *AMOLED Midnight* (True Black), with English and Indonesian (`values-in`) localization support.

### 2. Clean-Room VT100/ANSI PTY Terminal (`:core:terminal`)
- **Apache-2.0 Clean-Room Emulator**: Independently implemented VT100/ANSI terminal engine (zero GPLv3 conflict) supporting 16/256/24-bit TrueColor SGR, TUI cursor and scroll regions (`DECSTBM`, `DECCKM` `?1h`/`?1l`, `?1049h` alternate screen, `CSI E/F/d/P/@/X/L/M/S/T`, `ESC 7/8/M`), streaming UTF-8 decoding, and dynamic `TIOCSWINSZ` resize propagation.
- **Security & Mobile Ergonomics**: Blocks `OSC 52` clipboard injection, confirms multiline pastes (`Paste` / `Paste & Enter`), provides a developer accessory bar (`↵ Enter`, `Paste`, `Copy`, `CTRL`, `↑ ↓ ← →`), and auto-detects OAuth **Login URLs** (`Open` / `Copy URL`) and **Device Auth Codes** (`Copy Code: XXXX-XXXX`) for `agy`, `codex`, and `claude`.

### 3. Conflict-Aware Code Editor (`:core:editor`)
- **Multi-Language Support**: Kotlin, Java, XML, Gradle (`.kts` / `.gradle` / `.toml`), JSON, Markdown, and Shell with synchronized line numbers, 80-step Undo/Redo history, Find & Replace, mobile symbol strip, and bounded 512 KiB crash-recovery drafts.
- **HTTP 412 External Edit Guard**: Uses conditional `If-Match` revision checks to surface a non-destructive external modification banner whenever an AI CLI modifies an open file on disk.

### 4. Offline-First ARM64 Gradle Build Engine & Diagnostics (`:feature:build`)
- **Auto-Warm Offline Cache**: Executes `--offline` first using the bundled offline Maven repository (`NARUTAMA_MAVEN_REPO`) and persistent local caches injected globally via `offline-maven.gradle`. On a cache miss (with Strict Offline disabled), Narutama fetches only missing artifacts and caches them so subsequent builds remain 100% offline.
- **Automatic Gradle JDK selection** follows `toolchainVersion` in `gradle/gradle-daemon-jvm.properties`. Without a project requirement, Automatic tries the primary JDK (17) first, then another working bundled JDK. A manually selected version must match any project requirement. Before each build, Narutama repairs launcher links and checks each JDK with `java -version`. Each runtime payload uses a separate daemon registry so updates can reuse dependency caches safely.
- **ARM64 Native Tooling Fixes**: Bundles OpenJDK 17, Gradle 9.1.0, AGP 9.0.1, Android SDK 36, ARM64 AAPT2 override, dynamic `-Xmx` heap management with Bionic MTE disabled (`jvm-launcher.c`), and ARM64 SQLite JDBC patching (`android-sqlite.gradle`) for KSP/Room compilation.
- **12-Category Diagnostic Classifier & AI-10**: Classifies build failures (`AAPT2_ABI`, `AAPT2_LINK`, `JDK_MISMATCH`, `SDK_MISSING`, `OUT_OF_MEMORY`, `STORAGE_FULL`, `DEPENDENCY_NETWORK`, `GRADLE_NATIVE`, `MANIFEST_MERGE`, `SIGNING`, `KOTLIN_COMPILE`, `UNKNOWN`) and supports consented, secret-redacted error forwarding to AI agents (capped at 2 iterations).
- **Verified APK Deployment & Cache Management**: Verifies APK integrity and SHA-256 digests before handing off via scoped `FileProvider` or loopback-restricted Wireless ADB, and includes a safe **Clear All Build Caches** control in Settings.

### 5. Security & Trust Boundaries
- **Explicit Project Trust Gate**: Cloned repositories and imported folders open in `UNTRUSTED_READ_ONLY` mode—allowing browsing and diff inspection while blocking Gradle execution and AI CLI spawning until explicitly trusted. Modifications to Gradle build scripts trigger re-validation banners.
- **Hardware-Backed Credential Vault**: Git PATs and BYOK API keys are encrypted via Android Keystore AES-GCM (`KeystorePairingVault`), never written in plaintext to workspace files or SQLite, and automatically scrubbed by `SecretRedactor` prior to any diagnostic export or AI handoff.
- **Loopback-Restricted Wireless ADB**: Local deployment and target Logcat strictly bind to loopback (`127.0.0.1`) with user-authorized pairing.

---

## Technology Stack & Runtime Profile

| Layer | Technology / Pinned Version |
|---|---|
| **Host Application** | Kotlin `2.3.20`, Jetpack Compose BOM `2026.03.01`, Material 3 Adaptive, Navigation 3 (`1.0.1`), `minSdk = 31`, `targetSdk = 36` |
| **Native Bridge** | C/JNI POSIX PTY (`libnarutama_pty.so`), `jvm-launcher.c` (Bionic MTE-off), `agent-launcher.c` (glibc 2.44 + FD 198 live DNS) |
| **Bundled Build Profile** | OpenJDK `17`, Gradle `9.1.0`, Android Gradle Plugin `9.0.1`, Android SDK `36`, ARM64 `aapt2` & `libsqlitejdbc.so` |
| **AI Providers (BYOA / BYOK)** | `agy` (Google Antigravity), `claude` (Claude Code), `codex` (OpenAI Codex), `opencode`, in-process `api-agent` (OkHttp), POSIX `bash` |
| **Persistence & Security** | SQLite WAL (10-table metadata store), Jetpack DataStore, Android Keystore AES-GCM, 16 KB ELF Page Alignment (`arm64-v8a`) |

---

## Repository Structure

```text
narutama-android-devkit/
├── app/                         # Adaptive Compose shell, ViewModels, BuildService, Wireless ADB, FileProvider
├── core/
│   ├── model/                   # Pure Kotlin domain contracts & Job/Terminal state machines
│   ├── common/                  # SecretRedactor, SafePathValidator, BuildDiagnosticClassifier, GradlePhaseTracker
│   ├── security/                # Keystore AES-GCM vault, PinnedLoopbackTls, Zip-Slip guard, R&D gate
│   ├── database/                # SQLite WAL 10-table metadata store & startup job reconciliation
│   ├── preferences/             # DataStore preferences (themes, resource budgets, zero-telemetry default)
│   ├── runtime-api/             # RuntimeBackend & duplex TerminalConnection contracts
│   ├── runtime-termux/          # In-process StandaloneRuntimeBackend, JNI C PTY, OpenAI agent & telemetry
│   ├── filesystem/              # Sanitized SAF ZIP export & SHA-256 verified APK staging/handoff
│   ├── editor/                  # Multi-language code editor & HTTP 412 conflict protection
│   ├── terminal/                # Clean-room VT100/ANSI emulator, accessory bar & OAuth link helper
│   └── designsystem/            # Obsidian Forge themes, typography, telemetry bar & DeX split pane
├── feature/
│   ├── home/                    # Telemetry dashboard, quick actions & workspaces
│   ├── projects/                # Templates, HTTPS clone, folder import & execution trust controls
│   ├── workspace/               # Adaptive Phone tabs / Tablet & Samsung DeX multi-pane studio
│   ├── environment/             # Toolchain profiles, executable doctor & component provenance
│   ├── build/                   # Managed Gradle console, 6-stage progress, diagnostics & verified APKs
│   ├── agents/                  # BYOA/BYOK AI CLI cards (agy, codex, claude, opencode, api-agent, bash)
│   ├── terminal/                # Multi-session PTY switcher
│   ├── git/                     # Branch status, hunk diff viewer, checkpoints & build-script guard
│   └── settings/                # Themes, editor/terminal tuning, RAM budget, cache cleaner & privacy
├── protocol/                    # OpenAPI 3.1 REST schema & binary/JSON WebSocket PTY spec
├── runtime/
│   ├── standalone/              # ARM64 payload packager, offline Maven seeder, CLI bundler & 16 KB aligner
│   ├── device/                  # On-device ARM64 smoke verification script (arm64-smoke.sh)
│   └── bridge/                  # Bridge protocol regression tests & legacy reference utilities
├── registry/                    # Version-pinned compatibility & adapter manifests (registry-v1.json)
├── templates/                   # Certified Kotlin/Compose & Java/XML project template manifests
├── design/previews/             # High-resolution UI/UX previews for Phone, Tablet & Samsung DeX
└── docs/                        # Architecture assets, threat model, design tokens, compatibility & licenses
```

---

## Building the Standalone APK

### Prerequisites
- **JDK 17**
- **Android SDK 36** (including `build-tools` for `zipalign` and `apksigner`)
- **Python 3.12+** (for payload packaging, offline Maven seeding, and alignment verification)
- **Android NDK** (`clang` — required only when bundling custom native AI CLI loaders)

### 1. Standard Debug Build (Auto-Downloaded Pinned Payload)
By default, `:app:assembleDebug` automatically downloads and SHA-256 verifies the pinned ARM64 runtime payload from GitHub Releases if no local payload is configured via `-PnarutamaEmbeddedPayload` or `local.properties`:

```sh
./gradlew :app:assembleDebug
```

The standalone build installs under application ID `id.narutama.devkit.standalone` with OpenJDK 17, Gradle 9.1.0, AGP 9.0.1, and Android SDK 36.

### 2. Custom ARM64 Payload & Offline-First Maven Seeding
To build a custom ARM64 payload from scratch, use `runtime/standalone/package_dev_payload.py --help`. To pre-seed an offline Maven repository for clean offline template builds:

1. Build both generated template examples online using Gradle 9.1.0 and a dedicated Gradle user home. Include release tasks to cache AGP’s release lint dependencies:
   ```sh
   gradle -g /path/to/fixture-gradle-home -p /path/to/generated-example \
     :app:assembleDebug :app:assembleRelease :app:bundleRelease
   ```
2. Merge the cached Maven artifacts into the ARM64 payload and assemble the APK:
   ```sh
   python3 runtime/standalone/seed_offline_maven.py \
     --base /path/to/arm64-payload \
     --gradle-user-home /path/to/fixture-gradle-home \
     --output /path/to/arm64-payload-offline

   ./gradlew :app:assembleDebug -PnarutamaEmbeddedPayload=/path/to/arm64-payload-offline
   ```

> **Verification Tip:** Use a dedicated Gradle cache containing only public template dependencies, and validate both templates in **Strict Offline** mode on a clean ARM64 installation before distribution.

### 3. Bundling Native AI CLIs (`agy`, `codex`, `claude`)
To embed verified, version-pinned ARM64 AI CLI binaries prior to assembling the APK:

```powershell
python runtime/standalone/bundle_agent_clis.py `
  --base $payloadDirectory `
  --clang $ndkClang `
  --cache $agentCache `
  --output $payloadWithAgents

.\gradlew.bat "-PnarutamaEmbeddedPayload=$payloadWithAgents" :app:assembleDebug
```

- Set `$ndkClang` to the Android NDK's `clang` / `clang.exe`.
- The bundle integrates [Antigravity CLI (`wallentx/antigravity-cli-termux`)](https://github.com/wallentx/antigravity-cli-termux), [Codex CLI (`wallentx/codex-termux`)](https://github.com/wallentx/codex-termux), and the [Claude Code on Android (`ferrumclaudepilgrim/claude-code-android`)](https://github.com/ferrumclaudepilgrim/claude-code-android) glibc loader approach with Anthropic's original ARM64 binary.
- Antigravity CLI requires an ARM64 CPU with LSE atomics (`HWCAP_ATOMICS`).
- **Redistribution note:** Bundled AI CLI binaries (`agy`, `claude`, `codex`) are **not** licensed under Apache-2.0. Build these bundles for personal/local use only unless you have verified upstream redistribution rights (see [`docs/licenses/third-party-notices.md`](docs/licenses/third-party-notices.md) and [`docs/licenses/release-evidence.md`](docs/licenses/release-evidence.md)).

### 4. 16 KB ELF Page Alignment & Signing (Android 15/16 Ready)
Prepare uncompressed native libraries, align to 16 KB page boundaries (`zipalign -P 16`), sign with `apksigner`, and verify before release:

```sh
python3 runtime/standalone/align_native_apk.py prepare app/build/outputs/apk/debug/app-debug.apk narutama-unsigned.apk
zipalign -P 16 -f 4 narutama-unsigned.apk narutama-aligned.apk
apksigner sign --ks <keystore> --out Narutama-Standalone-ARM64.apk narutama-aligned.apk
python3 runtime/standalone/align_native_apk.py verify Narutama-Standalone-ARM64.apk
apksigner verify Narutama-Standalone-ARM64.apk
python3 runtime/standalone/release_evidence.py Narutama-Standalone-ARM64.apk \
  --build-tools "$ANDROID_HOME/build-tools/36.0.0" --output release-evidence
```

Review the [release evidence and redistribution checklist](docs/licenses/release-evidence.md) before distributing an APK.

---

## Configuring AI Coding Agents

- **Provider-Native CLIs (BYOA)**:
  - Google Antigravity: run `agy login --no-browser`
  - OpenAI Codex: run `codex login --device-auth`
  - Anthropic Claude Code: run `claude` and follow the interactive sign-in prompt
  - Narutama's terminal automatically highlights login URLs and 1-tap device codes.
- **In-Process OpenAI-Compatible Agent (`api-agent`)**:
  - Open **AI CLI → OpenAI-compatible Agent → Configure** to set your base URL, model ID, and API key.
  - Supports HTTPS cloud providers as well as local loopback endpoints (e.g., `http://127.0.0.1:11434/v1` for offline LLMs).
  - Runs in-process in Kotlin over OkHttp using native Android DNS/TLS. Use `/add <project file>` to attach context and `/clear` to reset the session.

---

## Browser Sign-In for Private Git Repositories

To enable browser sign-in in the Clone dialog, add your registered application's public client ID to `local.properties` or pass it with `-P` when building.

```properties
narutamaGitHubOAuthClientId=YOUR_GITHUB_CLIENT_ID
narutamaGitLabOAuthClientId=YOUR_GITLAB_APPLICATION_ID
```

- **GitHub.com** requires a [GitHub OAuth App](https://github.com/settings/developers) with device flow enabled. Narutama requests the `repo` scope for private repositories. The device flow does not use the callback URL.
- **GitLab.com** requires a [public GitLab OAuth application](https://gitlab.com/-/user_settings/applications) with **Confidential** cleared, the `read_repository` scope, and the exact redirect URI `id.narutama.devkit.standalone://git-oauth/gitlab`. Sign-in grants clone and pull access. Use a PAT with `write_repository` for push.

For GitLab, paste the HTTPS URL and select **Clone Read-Only**. When GitLab requires authorization, Narutama opens the browser. Approve access to return to Narutama and continue the clone automatically. For GitHub, select **Sign in to GitHub**, enter the one-time code in the browser, then return and select **Clone Read-Only**. OAuth credentials are stored in the Android Keystore-backed vault. The APK only needs client IDs. Keep client secrets out of the build.

---

## Code Quality & Verification

Continuous integration ([`.github/workflows/checks.yml`](.github/workflows/checks.yml)) validates Android unit tests, Android Lint, and Python runtime regression suites on every push and pull request. CodeFactor tracks ongoing maintainability metrics on `main`.

Run the complete verification suite locally with JDK 17, Android SDK 36, and Python 3.12:

```sh
./gradlew :core:model:test :core:common:test testDebugUnitTest lintDebug :app:compileDebugAndroidTestKotlin --continue
python3 -B -m unittest discover -s runtime/bridge -v
python3 -B -m unittest discover -s runtime/standalone -v
```

Inspect module-level Android Lint reports at `<module>/build/reports/lint-results-debug.html`. Run the [ARM64 smoke suite](docs/compatibility/device-validation.md) on a dedicated Android device to verify the embedded runtime, repeated offline builds, and installation of the resulting APKs.

---

## Documentation

| Document | Description |
|---|---|
| [Architecture Blueprint (`architecture.md`)](architecture.md) | Comprehensive v1.0 shipped architecture, v2.0 evolution, and ADRs 001–022 |
| [Product Requirements (`prd.md`)](prd.md) | Product specifications, mobile IDE benchmarks, and milestone roadmap |
| [Design System (`docs/design/DESIGN.md`)](docs/design/DESIGN.md) | Obsidian Forge OKLCH tokens, typography, and accessibility standards |
| [Threat Model & Trust (`docs/security/threat-model-and-trust.md`)](docs/security/threat-model-and-trust.md) | Security boundaries, trust gates, and credential isolation model |
| [Compatibility Matrix (`docs/compatibility/support-matrix.md`)](docs/compatibility/support-matrix.md) | Honest Compatibility Policy and runtime verification matrix |
| [Engineering milestones](docs/compatibility/engineering-milestones.md) | Release gates and sequencing for runtime, toolchains, and developer workflows |
| [Third-Party Notices (`docs/licenses/third-party-notices.md`)](docs/licenses/third-party-notices.md) | Open-source licenses and bundled component attributions |
| [Release Evidence Checklist (`docs/licenses/release-evidence.md`)](docs/licenses/release-evidence.md) | Pre-release SBOM, signing, and redistribution verification checklist |

---

## License & Attribution

Narutama Android DevKit is licensed under the **[Apache License 2.0](LICENSE)** — Copyright 2026 **Ramdan Septiawan**.

Redistributions and derivative works must retain the copyright notice and the attribution statement in [`NOTICE`](NOTICE). Third-party libraries, bundled fonts, and standalone ARM64 runtime components retain their respective upstream licenses as listed in [`docs/licenses/third-party-notices.md`](docs/licenses/third-party-notices.md).
