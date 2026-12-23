# Narutama technical overview

[Back to the project](../README.md) · [Tested configurations](compatibility/support-matrix.md)

## System Architecture

Narutama targets Android API 36 with a minimum of API 31. The release packaging procedure stores executable ARM64 libraries uncompressed with **16 KiB ELF and ZIP alignment**. The runtime resolves executables in the installer-managed `nativeLibraryDir` and extracts data such as JDK modules, Gradle jars, SDK files, and seeded Maven artifacts into app-private storage.

![Narutama Android DevKit System Architecture](assets/architecture-overview.png)

### Runtime & Execution Topology

```mermaid
flowchart LR
    Dev["Developer<br/>(Phone · Foldable · Tablet · DeX)"] --> UI["Jetpack Compose Adaptive UI<br/>(Material 3)"]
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
- **Verified On-Device Companion Packs**: Optional AI CLI packs (`id.narutama.devkit.pack.<id>`) are fetched over HTTPS from pinned URLs, verified against SHA-256 and 16 KB ELF alignment, signed locally with a device-unique PKCS12 key encrypted in Android Keystore (`CompanionPackKeyVault`), and validated by `CompanionToolingPackVerifier`.

---

## Technology Stack & Runtime Profile

| Layer | Technology / Pinned Version |
|---|---|
| **Host Application** | Kotlin `2.3.20`, Jetpack Compose BOM `2026.03.01`, Material 3 Adaptive, `minSdk = 31`, `targetSdk = 36` |
| **Build System** | Gradle `9.1.0` with `build-logic` convention plugins (`narutama.*`), Configuration Cache enabled |
| **Native Bridge** | Source-built via CMake/NDK: C/JNI POSIX PTY (`libnarutama_pty.so`), `jvm-launcher.c` → `libnarutama_jvm_launcher.so` (Bionic MTE-off), `agent-launcher.c` → `libnarutama_cli_launcher.so` (glibc 2.44 + FD 198 live DNS) |
| **Bundled Build Profile** | OpenJDK `17`, Gradle `9.1.0`, Android Gradle Plugin `9.0.1`, Android SDK `36`, ARM64 `aapt2` & `libsqlitejdbc.so` |
| **AI Providers (BYOA / BYOK)** | `agy` (Google Antigravity), `claude` (Claude Code), `codex` (OpenAI Codex), `opencode`, in-process `api-agent` (OkHttp), POSIX `bash` |
| **Persistence & Security** | SQLite WAL (10-table versioned schema v2 + indices), Jetpack DataStore, Android Keystore AES-GCM, 16 KB ELF Page Alignment (`arm64-v8a`) |

---

## Repository Structure

```text
narutama-android-devkit/
├── app/                         # Adaptive Compose shell, domain controllers (Editor/Git/Terminal), BuildService, Wireless ADB
├── build-logic/                 # Gradle convention plugins (Android/Compose/JVM) & CC-safe embedded payload tasks
├── core/
│   ├── model/                   # Pure Kotlin domain contracts & Job/Terminal state machines
│   ├── common/                  # SecretRedactor, SafePathValidator, BuildDiagnosticClassifier, GradlePhaseTracker
│   ├── security/                # Keystore AES-GCM vault, PinnedLoopbackTls, Zip-Slip guard, R&D gate
│   ├── database/                # SQLite WAL 10-table versioned metadata store, migrations & startup job reconciliation
│   ├── preferences/             # DataStore preferences (themes, resource budgets, zero-telemetry default)
│   ├── runtime-api/             # RuntimeBackend & duplex TerminalConnection contracts
│   ├── runtime-termux/          # In-process StandaloneRuntimeBackend, JNI C PTY, OpenAI agent & telemetry
│   ├── filesystem/              # Sanitized SAF ZIP export & SHA-256 verified APK staging/handoff
│   ├── editor/                  # Multi-language code editor & HTTP 412 conflict protection
│   ├── terminal/                # Clean-room VT100/ANSI emulator, accessory bar & OAuth link helper
│   └── designsystem/            # Obsidian Forge themes, typography, telemetry bar & DeX split pane
├── feature/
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
