# Narutama Android DevKit — Software Architecture (v2.0 Blueprint)

> Architecture versions describe design milestones. The app version is `0.1.0-preview.1`. See the [support matrix](docs/compatibility/support-matrix.md) for verified behavior.

> **Pure Kotlin In-Process ARM64 Runtime, Flicker-Free TUI/Canvas Studio, Localhost Wireless ADB, and Human-in-the-Loop AI Engineering on Unrooted Android.**

| Metadata | Value |
|---|---|
| Version | 2.0 (v1.0 Implemented Architecture + v1.1–v2.0 Target Evolution) |
| Date | 2026-12-15 |
| Status | v1.0 Standalone In-Process Active; v1.1–v2.0 Architecture Specified |
| Companion | [prd.md](prd.md) |
| Reference targets | Android 12–16 (`minSdk = 31`, `targetSdk = 36`), `arm64-v8a`, 16 KB ELF Page Alignment, No Root |

---

## 1. Architecture drivers & v1.0 -> v2.0 evolution

Narutama must execute OpenJDK, Gradle, Android SDK native tools (`aapt2`, `aidl`, `zipalign`), Git, and real multi-provider AI coding CLIs (`agy`, `claude`, `codex`, `opencode`, and in-process `api-agent`) directly on unrooted ARM64 Android devices under strict Android 12–16 OS constraints:
1. **SELinux W^X (`targetSdk = 36`):** Writable directories (`filesDir`, `cacheDir`) cannot directly `execve()` downloaded ELF binaries. Executables must reside in verified install-time `nativeLibraryDir` (`lib*.so`) with **16 KB ELF page alignment** (`-Wl,-z,max-page-size=16384`).
2. **Bionic vs. glibc / HotSpot ABI:** OpenJDK HotSpot requires disabling Bionic MTE heap pointer tagging (`mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE)`), while glibc-linked upstream AI CLIs (`claude`, `agy`) require a self-contained `ld-linux-aarch64.so.1` loader with descriptor-injected Android DNS configuration (`/proc/self/fd/198`).
3. **Android 15/16 Process & Thermal Governance:** Android's *Phantom Process Killer* (`SIGKILL` when background child processes exceed system thresholds), strict `specialUse` Foreground Service limits, and mobile thermal envelopes require active process supervision and adaptive worker/heap scaling.
4. **120Hz Mobile & DeX Craftsmanship:** Large source files (10,000+ lines) and high-frequency React-Ink/Ratatui TUI redraws overwhelm naive Compose text primitives unless backed by virtualized Canvas rendering, incremental Tree-sitter AST parsing, and **DEC Mode `2026` Synchronized Output**.

### Architectural Shift from Initial v1.0 Draft to Implemented v1.0 & Target v2.0
- **Historical Draft (2026-12-11):** Proposed an external Termux Companion app communicating with Narutama over a loopback HTTP/WebSocket bridge (`devkitd`).
- **Architecture v1.0:** The app uses a **Pure Kotlin In-Process Standalone Architecture** (`StandaloneRuntimeBackend` + `EmbeddedRuntime` + `libnarutama_pty.so` + `jvm-launcher.c` + `agent-launcher.c` + `offline-maven.gradle`), eliminating external app setup and loopback TLS bridge cold-start overhead.
- **v1.1–v2.0 Target Evolution:** Strips residual legacy Python 3.14 payload bloat, adds essential ARM64 CLI userland (`rg`, `fd`, `jq`, `curl`, `ssh`), introduces **Signed Companion Tooling Pack APKs** for W^X-compliant modular CLI updates, upgrades `:core:editor` to virtualized Canvas + Tree-sitter + tiered LSP, upgrades `:core:terminal` to Canvas Cell-Grid + DEC Mode `2026`, integrates **Localhost Wireless ADB (`libadb-android`)** for no-root target-app Logcat & 1-tap APK run, and introduces an **ACP/MCP Workspace Broker** with multi-hunk Git checkpoints.

---

## 2. ADR summary (Historical preserved + v1.0/v2.0 decisions)

Historical ADRs (`001`–`013`) are preserved for architectural lineage per ADR lifecycle discipline; superseded decisions explicitly reference their replacement.

| ADR | Status | Decision | Rationale / Trade-off |
|---|---|---|---|
| **001** | Superseded by **014** | Companion runtime, Termux native first | Originally chosen before W^X-compliant `nativeLibraryDir` standalone packaging was proven. Retained only as optional fallback contract in `:core:runtime-api`. |
| **002** | Superseded by **014** | Termux home is canonical workspace | Replaced in Standalone mode by app-private POSIX workspace `$filesDir/embedded-devkit/projects/<uuid>`. |
| **003** | Superseded by **014** | Explicit `RUN_COMMAND` for bootstrap/launch | Unnecessary in Standalone mode where processes spawn directly under Narutama's UID. |
| **004** | Superseded by **014** | Custom local HTTP/WS bridge (`devkitd`) | Replaced by zero-IPC in-process Kotlin `StandaloneRuntimeBackend` + direct JNI PTY file descriptors. |
| **005** | **Accepted** | PTY for interactive terminal; pipes for managed build | TUI agents require `termios`/`TIOCSWINSZ`/`SIGWINCH`; managed Gradle builds benefit from structured stdout/stderr classification and job locks. |
| **006** | **Accepted** | Version-pinned toolchain and adapter manifests | Deterministic SHA-256 verification and reproducible builds across ARM64 devices. |
| **007** | **Accepted** | BYOA/BYOK provider-native login | Zero Narutama credential proxy; users authenticate directly with Google, Anthropic, OpenAI, or local Ollama endpoints. |
| **008** | **Accepted** | No mandatory backend or telemetry | Local-first, offline-first operation; telemetry off by default. |
| **009** | Partially Superseded by **014** | Kotlin/Compose modular app; external Go/Python bridge | Modular Kotlin/Compose app retained; external Python/Go bridge superseded by in-process Kotlin + C JNI (`libnarutama_pty.so`). |
| **010** | **Accepted** | No unsupported security bypass | Never require root, disable SELinux, or lower `targetSdk` below modern Android requirements (`targetSdk = 36`). |
| **011** | **Accepted** | Signed GitHub Release / direct distribution first | Allows full bundled ARM64 SDK/JDK toolchain while Play Store policy & modular pack compliance are audited independently. |
| **012** | **Accepted** | Explicit trust model; honest same-UID disclosure | Cloned/imported repos open `UNTRUSTED_READ_ONLY`; UI discloses that in-UID CLI processes share runtime workspace access. |
| **013** | **Accepted** | Separate DevKit APK SDK and user project SDK | DevKit targets API 36; user projects can target any configured SDK platform cached in the toolchain. |
| **014** | **Accepted (Implemented v1.0)** | Pure Kotlin In-Process Standalone Runtime + JNI POSIX PTY | Packages 16 KB-aligned ARM64 binaries (`libnarutama_*.so`) in `jniLibs/arm64-v8a`, symlinked via `native.tsv`, orchestrated directly by `StandaloneRuntimeBackend` and `libnarutama_pty.so`. Eliminates bridge cold-start and IPC serialization. |
| **015** | **Accepted (v1.1)** | Strip Legacy CPython 3.14 & Bundle Core ARM64 CLI Userland | Removes dead `libnarutama_python.so` + `devkitd.py` (-35+ MiB) and bundles 16 KB-aligned `rg` (ripgrep), `fd`, `jq`, `patch`, `diff`, `curl`, and `openssh` required by modern AI CLI tool loops, plus `java -jar` support in `jvm-launcher.c`. |
| **016** | **Accepted (v1.2)** | Virtualized Canvas Code Editor (`sora-editor` + `android-tree-sitter`) & Tiered Intelligence | Replaces full-string Compose `BasicTextField` + regex highlighter with a virtualized Canvas buffer and incremental Tree-sitter ASTs for 120fps editing on 10k+ line files, paired with an auto-suspending out-of-process LSP on 8+ GB RAM devices. |
| **017** | **Accepted (v1.1/v1.2)** | Canvas Cell-Grid Terminal with DEC Mode `2026` Synchronized Output | Buffers TUI frames atomically between `CSI ? 2026 h` and `CSI ? 2026 l` (inspired by Ghostty) and renders fixed-metric monospace cells on Canvas to eliminate TUI flicker and box-drawing gaps. |
| **018** | **Accepted (v1.2)** | Localhost Wireless Debugging (`libadb-android`) for Target Logcat & 1-Tap Run | Connects to Android 11+ on-device `adbd` over loopback TLS 1.3 without root or PC, unlocking target-app PID Logcat, clickable crash stacktraces, and silent `pm install -r` debug deployment. |
| **019** | **Accepted (v1.2/v1.3)** | Streaming Agentic `api-agent` v2, Local MCP/ACP Broker & Multi-Hunk Git Checkpoints | Upgrades built-in `api-agent` to SSE streaming + tool-calling, creates lightweight pre-agent Git refs (`refs/narutama/checkpoints/*`) for hunk-level Accept/Discard review (inspired by Zed ACP), and exposes an opt-in local MCP/ACP server to PTY agents. |
| **020** | **Accepted (v2.0)** | W^X-Compliant Signed Companion Tooling Pack APKs | Distributes fast-moving AI CLIs and extra JDKs (e.g. JDK 21) as separate same-certificate companion APKs whose verified read-only `nativeLibraryDir` binaries are executed directly without violating Android 10–16 W^X rules. |
| **021** | **Accepted (v1.2)** | Android 15/16 Phantom Process Killer Probe, ADPF Governor & Bounded FGS | Detects child-process restrictions in Doctor, dynamically throttles Gradle workers on `OnThermalStatusChangedListener`/`onTrimMemory`, and bounds `BuildService` wake locks with notification Cancel/Install actions. |
| **022** | **Accepted (v1.1)** | Obsidian Forge v3 OKLCH Design System, Bundled Fonts & Bespoke Brand Assets | Bundles *Plus Jakarta Sans* + *JetBrains Mono*, formalizes OKLCH semantic tokens (`DESIGN.md`) for human and AI consistency, replaces `"Narutama Standalone"` with `"Narutama"`, and ships a custom `<adaptive-icon>` + `<monochrome>` + `core-splashscreen`. |

---

## 3. System context (v1.0 Implemented + v2.0 Target Additions)

```mermaid
flowchart LR
    Dev["Developer (Phone / Tablet / Samsung DeX)"] --> UI["Narutama Compose Adaptive UI"]
    UI --> Backend["StandaloneRuntimeBackend (In-Process Kotlin)"]

    subgraph AppUID["Narutama App Sandbox (ARM64 · targetSdk 36 · No Root)"]
        Backend --> FS["Canonical POSIX Workspace (filesDir/embedded-devkit)"]
        Backend --> BuildEng["StandaloneBuildEngine + ADPF Governor"]
        Backend --> PtyJNI["libnarutama_pty.so (JNI POSIX PTY)"]
        Backend --> ApiAgent["api-agent v2 (SSE + Tool-Calling)"]
        Backend --> McpBroker["Local MCP / ACP Workspace Broker (v1.3)"]

        BuildEng --> JvmLaunch["jvm-launcher.c (Bionic MTE-off + -jar)"]
        JvmLaunch --> Gradle["Gradle 9.1 + AGP 9.0.1 + ARM64 AAPT2"]
        Gradle --> MavenCache["Offline-First Bundled & Local Maven Cache"]

        PtyJNI --> AgentLaunch["agent-launcher.c (glibc 2.44 + FD 198 DNS)"]
        AgentLaunch --> CLIs["agy / claude / codex / opencode + rg/jq/git/ssh"]
        CLIs <--> McpBroker
    end

    PackAPK["Signed Companion Tooling Pack APKs (v2.0 nativeLibraryDir)"] -.->|"Verified read-only ELF exec"| AgentLaunch
    PackAPK -.->|"Optional JDK 21+"| JvmLaunch

    Backend <-->|"TLS 1.3 Loopback (No Root)"| LocalADB["Android On-Device Wireless adbd (v1.2)"]
    LocalADB -->|"pm install -r & shell:logcat"| TargetApp["Built Target Android App"]

    CLIs -->|"Direct Provider Auth (BYOA/BYOK)"| CloudAI["External / Local LLM Endpoints"]
    Gradle -.->|"Auto-Warm on Cache Miss Only"| RemoteMaven["Google Maven / Maven Central"]
    Backend <-->|"HTTPS Keystore ASKPASS / Ed25519 SSH"| RemoteGit["Remote Git Hosts"]
```

### Trust Boundaries
1. **Untrusted Project Boundary:** Imported folders, ZIP archives, and cloned Git repositories remain in `TrustState.UNTRUSTED_READ_ONLY` until explicitly trusted. Untrusted projects allow code browsing and diff inspection but block Gradle execution, Gradle Sync, and AI CLI spawning. Build-script modifications (`build.gradle*`, `settings.gradle*`, `gradle/wrapper/*`) trigger re-validation banners.
2. **Same-UID Runtime Boundary:** Processes spawned via `ProcessBuilder` or `libnarutama_pty.so` run under Narutama's Linux UID. `KeystorePairingVault` protects Git PATs, BYOK API keys, and signing credentials via Android Keystore AES-GCM hardware-backed keys, never writing plaintext secrets into workspace files or Room tables.
3. **Companion Pack Signature Boundary (v2.0):** External Tooling Pack APKs are resolved via `PackageManager.GET_SIGNING_CERTIFICATES` and accepted **only** if their SHA-256 signing certificate matches Narutama's own release certificate before resolving any executable path inside the pack's `nativeLibraryDir`.
4. **Localhost Wireless ADB Boundary (v1.2):** Loopback ADB pairing (`localhost:<port>`) requires explicit user initiation with Android's 6-digit pairing code. Once paired, ADB commands are strictly scoped to target-package installation (`pm install`), activity launch (`am start`), and PID-filtered `logcat` reading.

---

## 4. Module architecture & dependency graph

```text
narutama-android-devkit/
├── prd.md                           # Product requirements, research matrix & v1.1-v2.0 tasklist
├── architecture.md                  # System architecture & ADRs 001-022
├── docs/
│   ├── design/DESIGN.md             # [v1.1] Obsidian Forge v3 OKLCH tokens, typography & anti-slop rules
│   ├── compatibility/               # Certified device & AGP/JDK matrix
│   ├── licenses/                    # Apache-2.0 + bundled OSS notices (OpenJDK, Git, glibc, rg, fonts)
│   └── security/                    # Threat model & trust boundaries
├── app/                             # Adaptive shell, SplashScreen, Staged Extractor UI, BuildService, FileProvider
├── core/
│   ├── model/                       # Pure Kotlin domain contracts, Job/Terminal state machines, Diff hunks
│   ├── common/                      # SafePathValidator, SecretRedactor, BuildDiagnosticClassifier, BuildLogLocation
│   ├── security/                    # Keystore AES-GCM vault, GIT_ASKPASS helper, Pack cert verifier, Zip-Slip guard
│   ├── database/                    # SQLite WAL metadata store & startup job/checkpoint reconciliation
│   ├── preferences/                 # DataStore preferences (theme, font ligatures, haptics, resource budget)
│   ├── runtime-api/                 # RuntimeBackend, TerminalConnection, WirelessAdbController interfaces
│   ├── runtime-termux/              # StandaloneRuntimeBackend, StandaloneBuildEngine, JNI PTY, Wireless ADB, MCP/LSP hosts
│   ├── filesystem/                  # Sanitized SAF ZIP export & SHA-256 verified APK installer handoff
│   ├── editor/                      # [v1.2] Virtualized Canvas / sora-editor + android-tree-sitter + inline diff gutter
│   ├── terminal/                    # [v1.2] Clean-room VT100/ANSI + DEC 2026 + Canvas Cell-Grid + Smart Modifier Bar
│   └── designsystem/                # [v1.1] Obsidian Forge v3 tokens, Plus Jakarta Sans + JetBrains Mono, haptics, split-pane
├── feature/
│   ├── projects/                    # Consolidated Studio Hub (Telemetry, Continue Workspace, Templates, Clone/Import)
│   ├── workspace/                   # Adaptive Phone (Workbench + Split-Peek) / DeX Multi-Pane + Command Palette (Ctrl+K)
│   ├── environment/                 # Toolchain profiles, Executable + Phantom Process Doctor, Companion Packs
│   ├── build/                       # 6-Stage Build Pipeline, AI-10 redactor, Target Logcat, Verified Artifacts
│   ├── agents/                      # BYOA/BYOK AI CLI manager (agy, claude, codex, opencode, api-agent v2, bash)
│   ├── terminal/                    # Multi-session PTY switcher, @mention context picker & clickable file:line
│   ├── git/                         # Auto-checkpoints, Hunk-by-Hunk Accept/Discard, SSH/PAT auth, Stash & Conflict UI
│   └── settings/                    # Theme swatches, typography/ligatures, haptics, RAM/daemon governor, EN/ID locale
└── runtime/
    └── standalone/                  # Payload packagers, 16 KB ELF verifier, jvm-launcher.c, agent-launcher.c, Gradle init scripts
```

**Strict Dependency Rules:**
- `:feature:*` modules depend only on `:core:model`, `:core:common`, `:core:designsystem`, `:core:editor`, `:core:terminal`, and `:core:runtime-api` contracts — never directly on `:core:runtime-termux` internals.
- `:feature:home` is consolidated into `:feature:projects` (`ADR-022` / `UX-02`) to eliminate dead navigation routes while preserving quick-resume and recent-artifact cards on wide and compact layouts.

---

## 5. Standalone native runtime & W^X execution architecture

### 5.1 Install-Time 16 KB ELF Packaging & Extraction Pipeline (`EmbeddedRuntime`)

Because Android 10+ blocks `execve()` on files extracted into writable `filesDir`, Narutama splits its runtime payload into two coordinated layers packaged inside the APK (and optional Companion Tooling Packs in v2.0):

1. **Executable & Shared ELF Layer (`jniLibs/arm64-v8a/libnarutama_*.so`):**
   - Stored uncompressed and **16 KB page-aligned** (`zipalign -P 16`, verified by `align_native_apk.py`) inside the APK so Android's package installer maps them directly into read-only, `execve()`-permitted `applicationInfo.nativeLibraryDir`.
   - Includes `libnarutama_pty.so` (JNI PTY bridge), `libnarutama_jvm_runner.so` (`jvm-launcher.c`), `libnarutama_agent_launcher.so` (`agent-launcher.c`), `libnarutama_aapt2.so`, SDK native build-tools, `git`, `bash`, `openssl`, `glibc 2.44` libraries, and **[v1.1]** `rg`, `fd`, `jq`, `patch`, `diff`, `curl`, `ssh`, `ssh-keygen`.
2. **Data & Classpath Archive Layer (`assets/narutama-embedded/payload.zip` + `native.tsv`):**
   - Contains pure data files: OpenJDK modules/jars, Gradle 9.1 distribution jars, Android SDK 36 `android.jar` & data, pre-seeded offline Maven artifacts (`maven/`), CA certificates, and Gradle init scripts (`offline-maven.gradle`, `android-sqlite.gradle`).
   - **[v1.1 Slimming (`ADR-015`)]:** `libnarutama_python.so`, Python 3.14 `stdlib`, `devkitd.py`, and `openai_agent.py` are completely removed from `package_dev_payload.py`, `bundle_agent_clis.py`, and `app/build.gradle.kts`.
   - **[v1.1 Staged Extraction (`UX-01`)]:** `EmbeddedRuntime.prepareRuntimeConfig(onProgress)` checks `StatFs.availableBytes` against required uncompressed size plus a 512 MiB safety margin before streaming extraction, emitting structured progress phases (`PREFLIGHT -> EXTRACT_JDK -> EXTRACT_SDK -> EXTRACT_MAVEN -> LINK_NATIVE_SYMLINKS -> READY`) and writing the SHA-256 `.ready` marker atomically at completion.

### 5.2 HotSpot Bionic Launcher (`jvm-launcher.c` v2)

`jvm-launcher.c` solves two Android-specific JVM obstacles in-process via `dlopen("libjvm.so")`:
- Calls `mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE)` before loading HotSpot so tagged heap pointers on ARMv9/MTE devices (e.g., Pixel 8/9, S24/S25, Android 14–16) do not fault inside JVM compressed oops / JIT codegen.
- Injects `-Djdk.lang.Process.launchMechanism=FORK`, `-Dorg.gradle.native=false`, `-Dorg.gradle.vfs.watch=false`, and dynamic `-Xmx` via `NARUTAMA_JVM_XMX`.
- **[v1.1 Upgrade (`RT-02`)]:** Adds full `-jar <jarfile>` resolution by opening the target ZIP central directory (or delegating via `sun.launcher.LauncherHelper.checkAndLoadMain`), extracting `Main-Class` (and `Class-Path` manifest entries) from `META-INF/MANIFEST.MF`, setting `-Djava.class.path=<jarfile>`, and invoking `main` cleanly.

### 5.3 Foreign glibc AI CLI Loader (`agent-launcher.c`)

Upstream ARM64 Linux binaries such as Anthropic's `claude` and `agy` link against `glibc` rather than Android Bionic, and hardcode `/etc/resolv.conf` which does not exist on Android:
- At build time, `bundle_agent_clis.py` binary-patches `glibc 2.44`'s `libc.so.6` string table in-place (preserving exact ELF offsets) to redirect `resolv.conf` -> `/proc/self/fd/198` and `nsswitch.conf` -> `/proc/self/fd/199`.
- At runtime, `EmbeddedRuntime` registers a `ConnectivityManager.NetworkCallback` that atomically updates `$stateDir/resolv.conf` whenever Wi-Fi/cellular DNS servers change.
- Before `execv(ld-linux-aarch64.so.1, ...)`, `agent-launcher.c` opens the live `resolv.conf` onto FD `198` and `nsswitch.conf` onto FD `199`, verifies `HWCAP_ATOMICS` (ARMv8.1 LSE) for Go/Rust runtimes that require it, and sets `GODEBUG=netdns=cgo` where appropriate.

### 5.4 W^X-Compliant Companion Tooling Packs (v2.0 `ADR-020`)

```mermaid
sequenceDiagram
    actor U as Developer
    participant Core as Narutama Studio APK
    participant PM as Android PackageManager
    participant Pack as Narutama Agent/JDK Pack APK

    U->>Pack: Install signed update APK (e.g. id.narutama.devkit.pack.agents)
    Core->>PM: queryIntentActivities / getPackageInfo(GET_SIGNING_CERTIFICATES)
    PM-->>Core: Pack signing cert + applicationInfo.nativeLibraryDir
    Core->>Core: Verify SHA-256 signing cert == Core release cert
    alt Certificate Verified
        Core->>Core: Verify 16 KB ELF headers & version manifest
        Core->>Core: Symlink bin/{agy,claude,codex,opencode} -> Pack nativeLibraryDir/lib*.so
        Core-->>U: Updated CLIs active immediately (zero core SDK re-extraction)
    else Certificate Mismatch
        Core-->>U: Reject untrusted pack & log security warning
    end
```

This satisfies Android 10–16 SELinux W^X (`apk_data_file` / `system_lib_file` execute domains) without downloading raw executables into writable storage.

---

## 6. Offline-first Gradle build engine & OS resource governance

### 6.1 Offline-First Auto-Warm Pipeline (`StandaloneBuildEngine`)

1. **Repository Injection (`offline-maven.gradle`):** Appends two fallback Maven directories after the project's repositories. Gradle can resolve a module from its original repository or Gradle cache before trying metadata from the local bundle:
   - `NARUTAMA_LOCAL_MAVEN_CACHE` (`$home/cache/maven`) — mutable local mirror persisted across clean builds.
   - `NARUTAMA_MAVEN_REPO` (`$toolchain/maven`) — read-only pre-seeded AndroidX/Compose/AGP Maven bundle.
2. **SQLite Native Patch (`android-sqlite.gradle`):** Injects ARM64 `libsqlitejdbc.so` (`NARUTAMA_SQLITE_NATIVE_336`) into KSP, KAPT, and `JavaCompile` worker JVMs so Room schema verification succeeds on Android ARM64 hosts.
3. **Two-Pass Auto-Warm Execution:** Runs `--offline` first when the Gradle wrapper is cached. If a new dependency triggers a recognized cache-miss line and *Strict Offline* is disabled, `StandaloneBuildEngine` automatically re-runs once online to populate the local cache, making subsequent builds 100% offline.

### 6.2 Structured Build Phase Parser & Adaptive Governor (v1.2 `RT-04..07`, `MUX-04`)

- **6-Stage Progress State Machine:** Streams Gradle task execution lines (`> Configure project`, `> Task :*:ksp*`, `> Task :*:compile*Kotlin`, `> Task :*:process*Resources` / `merge*Resources`, `> Task :*:dexBuilder*` / `mergeDex*`, `> Task :*:package*` / `sign*`) into structured `JobEventType.PHASE` events with per-phase elapsed timers and historical duration deltas stored in SQLite.
- **ADPF Thermal & Memory Governor:**
  - Observes `PowerManager.OnThermalStatusChangedListener`: when thermal status reaches `THERMAL_STATUS_MODERATE` or higher, caps upcoming builds to `--max-workers=1` and warns before starting concurrent daemon + AI sessions.
  - Observes `ComponentCallbacks2.onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)`: gracefully stops idle Gradle daemons (`--stop`) and pauses out-of-process LSP indexing before Android's LMK kills the foreground session.
- **Phantom Process Killer Doctor Probe (`RT-04`):** Queries Android version and checks whether child processes risk termination by Android 12–16 `PhantomProcessList` (exit code `137` / `SIGKILL` without OOM signature). Surfaces a 1-tap deep-link to `Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS` guiding the user to enable *"Disable child process restrictions"*.
- **Hardened `BuildService` (`RT-06`):** Acquires `PARTIAL_WAKE_LOCK` with an explicit upper timeout (`30 * 60 * 1000L`), uses Narutama's monochrome vector notification icon, updates notification subtext with the active Gradle task, and exposes `PendingIntent` actions for **`Cancel Build`** and **`Install APK`**.

---

## 7. Terminal v2: Canvas cell-grid, DEC Mode 2026 & mobile ergonomics (`:core:terminal`)

### 7.1 Flicker-Free Synchronized Output (`ADR-017`)

Modern AI CLI TUIs (`claude`, `codex`, `agy`, `opencode`) clear and redraw multi-line regions dozens of times per second. Rendering intermediate byte chunks causes visible screen tearing.

```mermaid
stateDiagram-v2
    [*] --> LiveRender
    LiveRender --> FrameBuffering: Receive CSI ? 2026 h
    FrameBuffering --> FrameBuffering: Mutate primaryGrid / alternateGrid silently
    FrameBuffering --> AtomicCommit: Receive CSI ? 2026 l
    FrameBuffering --> AtomicCommit: 100ms watchdog timeout (safety flush)
    AtomicCommit --> LiveRender: Publish immutable TerminalGridSnapshot
```

- **Protocol Additions in `VtAnsiTerminalBuffer`:**
  - `DECSET / DECRST 2026` (`?2026h` / `?2026l`): Suspends UI snapshot emission while updating internal cell buffers; flushes atomically on `?2026l` or after a 100 ms safety timer so stalled programs never freeze output.
  - `DECSET / DECRST 2004` (`?2004h` / `?2004l`): Wraps pasted text in `\u001B[200~ ... \u001B[201~` when requested by the active TUI/shell so multiline prompts paste into Claude/Codex input boxes instead of executing line-by-line prematurely.
  - Full SGR support: `1` (bold), `2` (dim), `3` (italic), `4` (underline), `7` (inverse video — critical for TUI selection bars!), `9` (strikethrough), 256-color, and 24-bit TrueColor, while keeping `OSC 52` clipboard writes strictly blocked.
- **Canvas Cell-Grid Renderer:** Replaces per-row Compose `Text` inside `LazyColumn` with a dedicated Compose `Canvas` (backed by pre-measured *JetBrains Mono* glyph metrics `cellWidthPx x cellHeightPx` and procedural pixel-aligned drawing for Unicode box-drawing block `U+2500..U+257F` and block elements `U+2580..U+259F`). This guarantees zero vertical/horizontal seams on TUI panels and 120fps scrolling.
- **Smart Link & `File:Line` Overlay (`MUX-06`):** Matches both web URLs / OAuth device codes (`XXXX-XXXX`) and workspace-relative `path/to/File.kt:line[:col]` references, routing taps directly to `AdaptiveIdeWorkspaceScreen` jump-to-source.

### 7.2 Mobile Modifier State Machine & Touch Gestures (`MUX-01..03`)

- **3-State Modifier Keys (`CTRL`, `ALT`):** `OFF -> LATCHED (single tap) -> LOCKED (double tap) -> OFF`. Latched modifiers apply to the next key event (software keyboard or terminal key) and auto-reset; locked modifiers persist for Emacs/Readline chords (`Ctrl+X Ctrl+C`).
- **Accessory Bar Horizontal Scrub:** Dragging horizontally across the accessory bar translates pointer delta (`dx / 18.dp`) into repeated cursor arrow bytes (`ESC [ D` / `ESC [ C`, or `ESC O D` / `ESC O C` when `DECCKM` is active) accompanied by subtle `CLOCK_TICK` haptics.
- **Debounced Pinch-to-Zoom:** `detectTransformGestures` scales terminal font size dynamically and debounces `NativePty.resizePty(fd, pid, cols, rows)` (`TIOCSWINSZ` + `SIGWINCH`) by 150 ms.

---

## 8. Editor v2 & tiered code intelligence (`:core:editor`)

### 8.1 Virtualized Canvas Editor + Incremental Tree-sitter (`ADR-016`)

Compose's single-buffer `BasicTextField` recomposes and re-tokenizes the entire string on every keystroke (`O(N)` layout cost). Editor v2 transitions `:core:editor` to a virtualized line/rope architecture (`sora-editor` wrapped cleanly behind `NarutamaCodeEditor`'s Compose state contract):
- **Incremental AST Highlighting (`android-tree-sitter`):** Reparses only edited syntax tree nodes in sub-millisecond time for Kotlin, Java, XML, Gradle KTS, TOML, JSON, Markdown, and Bash.
- **Visual Micro-UX Signals (`MUX-05`):**
  - 2.dp inline Git diff bars in the line gutter (`emerald` added, `cyan` modified, `coral` deleted marker) computed asynchronously against `HEAD`.
  - Sticky scope header pinning the enclosing `class` / `@Composable fun` declaration at the top of the viewport.
  - Inline diagnostic squiggles mapped directly from `BuildDiagnosticClassifier` / Kotlin compiler locations and Tiered Intelligence.
  - Preservation of Narutama's signature **HTTP 412 External Modification Banner** (`Discard Draft` / `Save Copy` / `Review Diff vs Disk`) whenever an AI CLI edits an open buffer on disk.

### 8.2 Tiered Intelligence Architecture (`IDE-08`)

To respect mobile RAM constraints (6 GB vs 12+ GB devices), code intelligence is split into two tiers:
1. **Tier 1 — Zero-JVM In-Process Index (Always On, All Devices):** Background coroutine indexer powered by Tree-sitter + lightweight XML/TOML parsers that indexes project declarations (`class`, `interface`, `object`, `fun`, `val`), `res/values/*.xml` (`R.string.*`, `R.color.*`), `res/drawable/*` (`R.drawable.*`), and `gradle/libs.versions.toml` keys. Powers instant `< 50 ms` *Go to Symbol*, *Quick Outline*, and basic identifier completion with `< 25 MB` RAM overhead.
2. **Tier 2 — Out-of-Process Memory-Capped LSP (Opt-In on >= 8 GB RAM, v2.0):** Spawns a dedicated low-heap language server child process (`-Xmx512m`) communicating via JSON-RPC over stdio pipes. Automatically suspended (`SIGSTOP` or graceful shutdown) by `StandaloneBuildEngine` whenever a Gradle build starts on memory-constrained devices, then resumed post-build.

---

## 9. Closed-loop Wireless ADB architecture (v1.2 `ADR-018`)

On unrooted Android, standard apps cannot read another app's `logcat` (restricted since Android 4.1) or silently update a debug APK without modal system installer prompts. Android 11+ (`API 30+`) built-in **Wireless Debugging** provides an official, user-authorized local solution:

```mermaid
sequenceDiagram
    actor U as Developer
    participant UI as Narutama Build & Logcat Panel
    participant Notif as Pairing Notification Action
    participant ADB as LocalWirelessAdbManager (TLS 1.3)
    participant Daemon as Android System adbd (127.0.0.1)

    U->>UI: Tap "Pair Wireless ADB" -> Opens Developer Options (Split-Screen / Notification)
    Notif-->>U: Persistent Reply Notification ("Enter 6-digit Pairing Code & Port")
    U->>Notif: Submit code + pairing port
    Notif->>ADB: pair("127.0.0.1", pairingPort, code)
    ADB->>Daemon: SPAKE2+ / TLS 1.3 Pairing Handshake (RSA key stored in app-private vault)
    Daemon-->>ADB: Paired! Connect on debug port
    ADB->>Daemon: connect("127.0.0.1", debugPort)
    U->>UI: Tap "Run"
    UI->>ADB: Stream staged verified APK -> pm install -r -t & am start -n pkg/.MainActivity
    ADB->>Daemon: Open shell:logcat --pid=<targetPid>
    Daemon-->>UI: Real-time Target Logcat + Clickable Crash Stacktraces -> Editor Line Jump
```

- **Graceful Fallback:** When Wireless ADB is disconnected (e.g., offline in airplane mode without Wi-Fi loopback enabled), Narutama seamlessly falls back to its existing `FileProvider` system package installer handoff and self-UID/exported diagnostics.

---

## 10. Human-in-the-loop AI engineering & local MCP/ACP broker (`ADR-019`)

### 10.1 Streaming Agentic `api-agent` v2 (`OpenAiTerminalSession` Upgrade)

Upgrades the built-in Kotlin OkHttp agent into a full streaming tool-use engine:
- **Multi-Provider Adapter Profiles:** Native support for OpenAI Chat/Responses SSE, Google Gemini (`generativelanguage.googleapis.com` / OpenAI-compat endpoint), Anthropic Messages API, OpenRouter, and local loopback engines (`http://127.0.0.1:11434/v1` Ollama / `llama-server`).
- **Typed Workspace Tool Registry:**
  - Read-only tools (auto-approved in trusted workspace): `list_files`, `read_file`, `search_in_files` (backed by `SafePathValidator`), `get_build_diagnostics`, `get_git_diff`.
  - Mutating / execution tools (require explicit user confirmation prompt `[y/N/diff]` in session): `edit_file`, `create_file`, `run_gradle_task`.

### 10.2 Pre-Agent Git Checkpoints & Multi-Hunk Interactive Diff Review (`IDE-04`)

Inspired by **Zed's Agent Diff Review**, Narutama prevents uncontrolled multi-file agent edits from trapping the developer:
1. **Non-Intrusive Git Snapshot:** Before an AI session applies edits (or via 1-tap *Checkpoint*), `StandaloneRuntimeBackend` creates a hidden Git tree object (`git write-tree` / `git commit-tree` stored under `refs/narutama/checkpoints/<epoch>-<agentId>`) without polluting the user's branch commit log or requiring a clean working tree.
2. **Hunk-Granular Staging & Rejection:** `GitDiff` parses unified diffs into addressable hunks (`@@ -a,b +c,d @@`). Users can **Accept (Stage) Hunk** (`git apply --cached`), **Discard Hunk** (`git apply --reverse`), or open the hunk in `:core:editor`. **Recover to branch** creates a local branch at the selected checkpoint while preserving HEAD, the index, and working files. The user can switch branches through the Git menu after saving or stashing their edits.

### 10.3 Opt-In Local MCP / ACP Workspace Server (v1.3 `IDE-07`)

When launching `claude`, `codex`, `agy`, or `opencode`, Narutama can optionally pass a temporary per-session Unix domain socket or bearer-authenticated `127.0.0.1` MCP endpoint exposing structured IDE context:
- `narutama.get_project_model`: Modules, variants, `compileSdk`, AGP/Gradle versions.
- `narutama.get_latest_build_diagnostics`: Secret-redacted structured compiler errors with file/line/column.
- `narutama.get_target_logcat`: Secret-redacted recent `E/` and `FATAL EXCEPTION` entries from Wireless ADB.
- `narutama.create_checkpoint`: Allows the external CLI agent to checkpoint before performing a large refactor.

---

## 11. UI/UX, micro-UX motion & brand architecture (`:core:designsystem` v3)

### 11.1 Adaptive Layout Tiers & Portrait Split-Peek

| Viewport Class | Navigation Chrome | Workspace Topology |
|---|---|---|
| **Compact Phone (`< 720.dp`)** | Bottom Nav on Hub screens; auto-hidden inside active Studio Workspace (+96.dp vertical code height) | Top Single-Row Project Header + Primary Pane (Editor/Files/Build/Git) + **[v1.3] Draggable Bottom Split-Peek Sheet (0% collapsed / 35% peek / 85% expanded)** for watching PTY/Build live while editing code + Bottom Workbench Dock |
| **Foldable Half-Opened / Book** | 64.dp Left Activity Rail | Hinge-aware (`WindowLayoutInfo`) dual-pane split avoiding crease occlusion |
| **Tablet & Samsung DeX (`>= 720.dp`)** | 64.dp Left Activity Rail + **[v1.3] 24.dp Bottom IDE Status Bar** | Top Command Header (`Ctrl+K` Omnibox) + Collapsible File Tree (`236.dp`) + Multi-Tab Editor + Haptic-Detent Adjustable Right Dock (`AI PTY / Build & Logcat / Git Diff`) |

### 11.2 Design Engineering Token & Motion Rules (`DESIGN.md` / `ADR-022`)

1. **Typography Pairing:**
   - **UI / Display / Labels:** *Plus Jakarta Sans* (`Regular 400`, `Medium 500`, `SemiBold 600`, `Bold 700`) — geometric clarity, Indonesian design provenance, crisp numerals (`tnum`).
   - **Code / Terminal / Hashes / Telemetry:** *JetBrains Mono* (`Regular 400`, `Medium 500`, `Bold 700`) — tall x-height for small mobile screens, seamless box-drawing alignment, optional coding ligatures.
2. **OKLCH-Calibrated Semantic Palette (Signal Only, Zero Slop):**
   - Core surfaces remain low-glare neutral obsidian (`#0A0D12` / `#11161F`), pure OLED black (`#000000` / `#080B10`), or high-contrast paper (`#F5F7FB` / `#FFFFFF`).
   - Chromatic hues are strictly reserved for semantic signals (WCAG AA >= 4.5:1 verified across all 3 themes):
     - `cyanFocus`: Active focus, primary cursor, current match.
     - `emeraldVerified`: Trusted workspace, `Run`, passing Doctor check, Git `+` addition.
     - `amberWarning`: Untrusted read-only state, dirty file dot `●`, `HTTP 412` conflict, thermal/RAM warning.
     - `coralError`: Build/Doctor failure, `Stop/Cancel`, destructive action, Git `-` deletion.
     - `violetGit`: Git branch pills, commit hashes, checkpoint refs, diff `@@` headers.
3. **Micro-Motion & Haptic Specification:**
   - Panel/dialog entrance: `150–180 ms` cubic-bezier `(0.2, 0.0, 0, 1.0)`, scale `0.96f -> 1.0f` + alpha `0f -> 1f` (never `scale(0f)`).
   - Interactive press feedback: `0.98f` scale over `90 ms` when `AnimatorDurationScale > 0`.
   - Haptics (user-togglable): `CLOCK_TICK` on terminal extra keys, cursor scrub ticks, and split-pane 50% snap detent; `CONFIRM` on build/commit success; `REJECT` on 412 conflict or build error.
4. **Brand Assets:**
   - Android `<adaptive-icon>` (`mipmap-anydpi-v26/ic_launcher.xml`): Precision geometric **"N-Anvil"** monogram (cyan + emerald forge spark on layered obsidian slate, plus crisp single-path `<monochrome>` layer for Android 13+ themed launchers) paired with `Theme.Narutama.Starting` (`androidx.core:core-splashscreen`).

---

## 12. Security threat model (Updated for v2.0 Capabilities)

| Threat | Vector | Architectural Mitigation |
|---|---|---|
| **Malicious cloned repo / Gradle plugin** | Arbitrary code in `build.gradle.kts` or wrapper JAR | Default `UNTRUSTED_READ_ONLY` opens files without executing Gradle/Sync/AI; re-prompts trust when Git diff modifies build scripts (`SEC-01`). |
| **Prompt injection in repo / build log** | Untrusted comments or logs trick AI CLI into destructive edits or exfiltration | `SecretRedactor` scrubs logs before AI forwarding. Checkpoints under `refs/narutama/checkpoints/*` can be recovered on a separate branch. Hunk review lets the user choose which changes to stage. |
| **Terminal escape & clipboard hijacking** | Malicious CLI output emits `OSC 52` or deceptive links | `VtAnsiTerminalBuffer` drops `OSC 52` permanently and increments counter; multiline pastes require confirmation; URLs require explicit tap. |
| **Spoofed Companion Tooling Pack APK** | Third-party APK impersonates `id.narutama.devkit.pack.*` to inject Trojan ELF binary | `PackageManager.GET_SIGNING_CERTIFICATES` enforces exact SHA-256 certificate match against Narutama's own signing key before linking any binary (`ADR-020`). |
| **Plaintext Git PAT / API key exposure** | Token saved in `.git/config` or leaked into exported ZIP/diagnostics | Tokens stored in Android Keystore (`KeystorePairingVault`) and supplied via ephemeral `GIT_ASKPASS` IPC; `SecretRedactor` and sanitized ZIP exporter exclude all credential stores. |
| **Localhost Wireless ADB misuse** | Other local processes attempt unauthorized ADB commands | Private RSA keypair generated inside `filesDir` (`0600`, backup-excluded); ADB client binds strictly to loopback during active studio session and scopes commands to active project package. |
| **Local MCP / ACP unauthorized caller** | Unrelated app on device probes localhost MCP port | Prefer app-private Unix domain socket (`0700` dir) or ephemeral 256-bit per-session bearer token injected solely into the approved child PTY environment. |

---

## 13. Verification, benchmarks & CI/CD release gates

| Verification Layer | Automated & Device Checks |
|---|---|
| **Unit & Protocol Tests** | Job state machine, `SafePathValidator`, `SecretRedactor`, `BuildDiagnosticClassifier`, `VtAnsiTerminalBuffer` (including DEC Mode `2026`, `?2004h`, `DECCKM`, `OSC 52` blocking), hunk diff parser, and checkpoint ref manager. |
| **Native & ELF Packaging Gates** | `verifyEmbeddedRuntimePayload` + `align_native_apk.py verify`: asserts zero legacy Python bloat, 16 KB ELF segment alignment (`p_align >= 0x4000`) across all `libnarutama_*.so`, valid SHA-256 manifests, and complete OSS license notices. |
| **UI, Accessibility & Performance** | Compose UI tests across `360.dp` Phone, Foldable, and `1280.dp` DeX viewports; WCAG AA contrast assertions across all 3 themes; editor 5,000-line scroll frame-time benchmark (`< 8.3 ms`); terminal TUI flood test without ANR or tearing. |
| **On-Device Hardware Matrix** | 1. **Samsung Galaxy S23 Ultra (Phone + DeX):** Offline-first Compose build, Wireless ADB 1-tap run + Target Logcat stacktrace jump, `agy`/`claude`/`codex`/`api-agent` session + hunk diff rollback.<br>2. **6 GB RAM ARM64 Device:** Low-RAM governor (`1 GiB / 1 worker`), thermal throttling recovery.<br>3. **Android 15/16 16 KB Page-Size Kernel:** Cold extraction, HotSpot `jvm-launcher.c` (`-jar` & Gradle), `glibc 2.44` agent loader, and Phantom Process Killer Doctor probe. |

---

## 14. References

- Android 10+ W^X Behavior Changes: https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission
- Android 15/16 16 KB Page Sizes: https://developer.android.com/guide/practices/page-sizes
- Android ADPF & Thermal APIs: https://developer.android.com/games/optimize/adpf
- Android Foreground Service Types & Timeouts: https://developer.android.com/develop/background-work/services/fgs/timeout
- Ghostty Synchronized Output (`DEC 2026`): https://ghostty.org/docs
- Agent Client Protocol (ACP): https://agentclientprotocol.com
- Model Context Protocol (MCP): https://modelcontextprotocol.io
- Rosemoe `sora-editor`: https://github.com/Rosemoe/sora-editor
- `libadb-android`: https://github.com/MuntashirAkon/libadb-android
- AndroidIDE Architecture: https://github.com/AndroidIDEOfficial/AndroidIDE
