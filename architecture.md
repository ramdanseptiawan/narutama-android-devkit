# Narutama Android DevKit — Software Architecture

> Local Android builds and multi-provider AI terminals on unrooted Android ARM64.

> Implementation update. The APK requires the embedded ARM64 toolchain and starts its bridge automatically. The external Termux Companion and Sandbox descriptions below are historical.

| Metadata | Value |
|---|---|
| Version | 1.0 draft |
| Date | 2026-12-11 |
| Status | Proposed architecture / implementation blueprint; not device-tested |
| Companion | [prd.md](prd.md) |
| Reference device | Samsung Galaxy S23 Ultra, ARM64, unrooted |

## 1. Architecture drivers

The system must run Gradle, Android SDK tools and real AI coding CLI processes locally, without root. Android application sandbox, ABI and libc compatibility, process lifecycle, foreground service restrictions, provider auth, executable distribution and licensing are first-class constraints. A beautiful APK UI does not resolve them.

The initial architecture is an independent Android APK with a Termux companion runtime. Termux owns the workspace and process execution; Narutama owns presentation, local metadata, orchestration and user-facing decisions. A small auditable runtime bridge runs within Termux and exposes narrow authenticated local operations. A standalone runtime is a separately gated R&D stream. No backend is required for the core product.

## 2. ADR summary

| ADR | Decision | Rationale / trade-off |
|---|---|---|
| 001 | Companion runtime, Termux native first | Proven general approach; no root; additional onboarding and separate UID |
| 002 | Termux home is canonical workspace | POSIX filesystem, executable permissions, Git behavior; UI accesses via bridge, not direct path |
| 003 | Explicit RUN_COMMAND for bootstrap/launch | Documented Termux integration; not a streaming PTY protocol |
| 004 | Custom local authenticated bridge for PTY/files/jobs | Real-time UX; creates local security surface requiring review |
| 005 | PTY for terminal; pipes for managed build | TUI requires terminal semantics; build log/job control benefits from separate structured stream |
| 006 | Version-pinned toolchain and adapter manifests | Reproducibility; upkeep cost; no automatic upstream latest |
| 007 | BYOA/BYOK provider-native login | No Narutama proxy for account/credentials; provider quirks remain |
| 008 | No mandatory backend or telemetry | Offline-friendly, privacy; update registry can be static |
| 009 | Kotlin/Compose modular app; Go bridge candidate | Native UX, compact portable runtime process; verify Go/Bionic/PTY behavior on device |
| 010 | No unsupported security bypass | Never disable SELinux, root, or lower target SDK merely to bypass platform restrictions |
| 011 | GitHub release/direct install initially | Dynamic executable and installer policy review required before Play Store |
| 012 | Explicit trust model; no claimed hard agent sandbox | All processes under Termux UID can potentially access that UID's files |
| 013 | Separate app and project SDK versions | DevKit target follows current distribution rules; fixture may use older pinned AGP/SDK |

Alternatives rejected for MVP: building everything in app-private files with `ProcessBuilder` (UID and exec restrictions); proot as mandatory default (overhead and compatibility issues); shared `/sdcard` as active build root (filesystem semantics); remote build as requirement (contradicts product goal); full Termux fork before licensing and execution review.

## 3. System context

```mermaid
flowchart LR
    U[Developer] --> A[Narutama APK]
    U --> T[Termux app]
    A -->|Explicit RUN_COMMAND with user permission| T
    A <-->|Authenticated local bridge| R[DevKit runtime bridge]
    T --> R
    R --> W[(Canonical workspace in Termux home)]
    R --> G[Gradle / JDK / SDK / ARM64 AAPT2]
    R --> P[PTY manager]
    P --> C[Codex / Claude / agy / shell]
    C -->|Direct TLS / provider auth| AI[External AI providers]
    G -->|Dependencies| M[Google Maven / Maven Central]
    R -->|Git| V[Remote Git repositories]
    G --> W
    A -->|User-confirmed install| OS[Android package installer]
    A -. Optional signed manifests .-> REG[Static release registry]
```

Trust boundaries: Android app UID versus Termux UID; local IPC endpoint versus other apps on device; local source versus external AI providers and Git/dependency services. Localhost alone is not a trust boundary. Narutama cannot directly read `/data/data/com.termux/files/home` via ordinary `File` APIs.

## 4. Runtime modes and capability matrix

| Capability | Companion native (default) | Companion + PRoot (optional) | Standalone (R&D) |
|---|---|---|---|
| Root | No | No | Must remain no-root |
| Gradle build | Candidate native Termux | Prefer native build outside PRoot | Not validated |
| AI agents | Per-adapter native compatibility | Fallback for specific agent after tests | Not validated |
| Workspace | Termux private home | Explicitly mounted canonical workspace if compatible | App-managed private files |
| PTY | Bridge in Termux | Bridge spawning PRoot launcher | Native library/JNI candidate |
| Hard isolation | No per-project isolation | No; PRoot is not security sandbox | OS UID isolation only; design required |
| Distribution | Separate Termux setup | Additional distro downloads | Depends on OS/license/policy feasibility |

Runtime capability negotiation returns `fileAccess`, `pty`, `resize`, `cancelJob`, `agentSandbox`, `sdkProfiles`, `artifactExport`, `bridgeProtocolVersion`, and `verifiedAgents`. UI hides or disables unsupported features with explanation. Do not infer sandbox from presence of a binary.

## 5. Android app architecture

### 5.1 Technology stack (proposed)

| Layer | Choice |
|---|---|
| Language / UI | Kotlin, Jetpack Compose, Material 3, adaptive layout |
| Architecture | MVVM + repository/use cases, immutable UI state, unidirectional data flow |
| DI | Hilt |
| Async | Coroutines, Flow, lifecycle-aware collection |
| Storage | Room for metadata; DataStore for preferences; Android Keystore for pairing encryption keys |
| IPC client | OkHttp local authenticated TLS HTTP/WebSocket candidate; no global cleartext enable |
| Editor | Sora Editor via AndroidView candidate, license review required |
| Terminal | Independently licensed VT/ANSI renderer with Compose integration; Termux components only after GPL review |
| File import/export | SAF, ContentResolver, FileProvider for staged APK |
| Background | Android lifecycle services where permitted; Termux owns executing processes |
| CI | Gradle, Android lint, unit tests, instrumented tests, runtime tests, SBOM |

Choose `minSdk=31` (Android 12) as initial proposal; `compileSdk` and `targetSdk` of DevKit APK chosen according to current SDK availability and distribution requirements. Host compatibility is tested independently of the projects users build. Never equate device Android version with project targetSdk.

### 5.2 Modules

```text
narutama-android-devkit/
├── prd.md
├── architecture.md
├── app/                         # Main activity, navigation, DI wiring
├── core/
│   ├── model/                   # Domain types, capabilities, errors
│   ├── common/                  # Utilities, logging interfaces
│   ├── database/                # Room entities, DAOs, migrations
│   ├── preferences/             # DataStore
│   ├── security/                # Pairing secret encryption, trust UX
│   ├── runtime-api/             # RuntimeBackend interface and protocol models
│   ├── runtime-termux/          # Intent launcher, pairing and bridge client
│   ├── filesystem/              # Runtime file and SAF abstractions
│   ├── editor/                  # Editor component and state
│   ├── terminal/                # Renderer, key mapping, byte transport
│   └── designsystem/            # Adaptive components
├── feature/
│   ├── onboarding/
│   ├── home/
│   ├── projects/
│   ├── workspace/
│   ├── environment/
│   ├── build/
│   ├── agents/
│   ├── terminal/
│   ├── git/
│   └── settings/
├── runtime/
│   ├── bridge/                  # Go service candidate
│   │   ├── cmd/devkitd/
│   │   └── internal/{auth,fs,pty,jobs,git,tools,registry,artifacts}/
│   ├── bootstrap/               # Auditable installer scripts
│   ├── adapters/                # codex, claude, agy, opencode, shell
│   └── profiles/                # Toolchain compatibility manifests
├── protocol/                    # OpenAPI/JSON schema + WS protocol
├── templates/                   # Versioned Java/XML, Kotlin/Compose fixtures
├── registry/                    # Signed manifests and public verification key
├── tests/{fixtures,device,security}/
├── docs/{setup,compatibility,security,licenses}/
└── .github/workflows/
```

Dependency rule: feature modules depend on core contracts, not concrete Termux implementation; `app` wires implementations. Runtime adapters must not depend on Android UI. Domain models use Kotlin standard library, no Android framework dependency where possible. Feature viewmodels expose `StateFlow<UiState>` and one-shot effects for platform intents. Long-running job truth belongs to runtime, not ViewModel.

### 5.3 Contracts (illustrative Kotlin)

```kotlin
interface RuntimeBackend {
    suspend fun capabilities(): RuntimeCapabilities
    suspend fun doctor(): DoctorReport
    suspend fun listFiles(projectId: String, relativePath: String): List<FileEntry>
    suspend fun readFile(projectId: String, path: String): FileSnapshot
    suspend fun writeFile(projectId: String, path: String,
                          bytes: ByteArray, expectedRevision: String): FileRevision
    suspend fun startBuild(request: BuildRequest): JobId
    suspend fun jobStatus(id: JobId): JobSnapshot
    fun observeJob(id: JobId, afterSequence: Long): Flow<JobEvent>
    suspend fun cancelJob(id: JobId): CancelResult
    suspend fun startTerminal(request: TerminalRequest): TerminalId
    suspend fun attachTerminal(id: TerminalId): TerminalConnection
    suspend fun stopTerminal(id: TerminalId)
}
```

Implementations: `TermuxBridgeBackend`, `FakeRuntimeBackend` for UI tests, future `StandaloneBackend`. `BuildRequest` carries project ID, approved task enum, profile ID, variant, resource settings and idempotency key. Arbitrary commands belong to explicit user terminal, not build API. `TerminalConnection` is a closeable duplex stream; closing connection does not imply killing process.

## 6. Runtime integration and onboarding

### 6.1 Termux requirements

Install a supported Termux release from the official GitHub/F-Droid channel and record actual version/signing identity. If Termux plugins are used, signatures must be compatible with the installed distribution. User grants `com.termux.permission.RUN_COMMAND` and explicitly enables `allow-external-apps=true` in Termux configuration. Explain breadth of permission: it allows eligible authorized callers to run commands in Termux; do not enable it silently. App only declares package visibility for the known companion, not broad `QUERY_ALL_PACKAGES`.

### 6.2 Bootstrap flow

```mermaid
sequenceDiagram
    actor U as User
    participant A as Narutama APK
    participant T as Termux
    participant B as devkitd
    U->>A: Begin environment setup
    A->>A: Check ABI, storage, installed companion
    A-->>U: Show permissions and reviewed bootstrap instructions
    U->>T: Authorize and install bootstrap
    A->>T: Explicit RUN_COMMAND (fixed bootstrap path)
    T->>B: Start bridge under Termux UID
    B-->>U: Display one-time pairing data / identity
    U->>A: Confirm pairing through trusted setup UI
    A->>B: Authenticated handshake
    A->>B: Doctor + install approved profile
    B-->>A: Progress events and validated report
    A-->>U: Ready or actionable failure
```

Bootstrap starts manually if needed; companion can use explicit intent after permission/setup. Pin expected bootstrap path; avoid shell concatenation of user input. No arbitrary intent received by Narutama can launch a shell command. RUN_COMMAND PendingIntent callbacks can return exit/output for finite commands; they do not create a direct reusable PTY stream. For fallback foreground terminal launch, Termux provides its own UI and system lifecycle restrictions may require a user tap.

Illustrative Android intent snippet (verify exact constants on pinned Termux release):

```kotlin
val intent = Intent("com.termux.RUN_COMMAND").apply {
    setClassName("com.termux", "com.termux.app.RunCommandService")
    putExtra("com.termux.RUN_COMMAND_PATH",
        "/data/data/com.termux/files/home/.narutama/bin/devkit-launch")
    putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("start"))
    putExtra("com.termux.RUN_COMMAND_WORKDIR",
        "/data/data/com.termux/files/home/.narutama")
    putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
}
// Called from user-visible activity after permission checks; handle restrictions/errors.
context.startService(intent)
```

Manifest candidate:

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="com.termux.permission.RUN_COMMAND" />
<queries><package android:name="com.termux" /></queries>
```

Do not assume a background service starts on every Android/One UI version. Test `startService` from visible UI and show manual recovery. For result PendingIntent, use explicit non-exported receiver, unique nonce/requestCode, minimal mutability required by Termux fill-in mechanism, validate expected callback state and sender where platform permits; never accept command strings from returned extras. Bridge status is authoritative for managed jobs.

### 6.3 Runtime directory layout

```text
$HOME/.narutama/
├── bin/                    # audited launcher and bridge
├── state/                  # private bridge state, 0700
│   ├── pairing/            # identity keys / allowlisted clients
│   ├── jobs/               # job metadata and bounded logs
│   └── manifests/          # installed versions and validation results
├── sdk/                    # Android SDK platform/build-tools
├── tools/                  # versioned native tools and JDK profiles if needed
├── agents/                 # adapter manifests; provider auth locations separate
├── cache/                  # verified downloads, temp files
└── projects/<uuid>/         # canonical POSIX workspace
```

`$HOME` and `$PREFIX` resolved by Termux runtime, not hardcoded in general path logic. Gradle caches can use a dedicated `$HOME/.narutama/cache/gradle`; provider-specific credential directories are intentionally excluded from project file APIs and exports. Permissions protect against other Android UIDs, not hostile processes under Termux's own UID.

### 6.4 Installer lifecycle

State: `NotInstalled → Downloading → Verifying → Installing → Validating → Ready`, with `Failed`, `Interrupted`, `RepairRequired`, `UpdateAvailable`. Acquire lock per component, check free disk, stage downloads, verify signed registry/provenance/hash, run installer with explicit approval, execute health probes, switch version pointer only when validated. Preserve prior usable pin where possible; if package manager upgrades shared packages, rollback may not be possible and must be disclosed. Avoid `curl | sh` from unverified URLs. Bootstrapping initial trust uses reviewed script/release signed artifact, not a registry key downloaded from the same arbitrary endpoint without a trust anchor.

## 7. Local bridge architecture and protocol

### 7.1 Transport and security

Proposed transport: `127.0.0.1:<ephemeral-port>` TLS HTTP + WebSocket. Bridge generates private key/cert locally and displays public-key fingerprint and high-entropy one-time pairing secret via trusted Termux setup. APK receives endpoint/fingerprint/pairing input from explicit user interaction, validates pinned certificate before sending secrets, performs challenge and enrolls client credential. Tokens are random ≥256-bit, revocable, scoped and stored encrypted on app side using a Keystore-backed key. One-time secret expires (candidate 5 minutes) and is single-use; no token in URL, logs, command-line arguments or clipboard by default. Re-pair if identity is lost/changed; never trust replacement silently.

Threat: other Android apps can connect to loopback, scan ports, or send requests; require auth before every operation and WS upgrade. Disable wildcard binds, CORS, browser origins by default, HTTP debug endpoints and unsolicited discovery. Rate limit auth and bound request size. Use TLS pinning even on loopback; do not disable hostname/cert validation globally. Request IDs and idempotency keys guard duplicate job submission; sequence numbers guard event replay. Test actual Android networking restrictions. Unix socket with peer UID verification is an alternative only if cross-UID access is shown to work reliably; not assumed.

Bridge cannot protect itself from malicious code sharing Termux UID. Document this explicitly; never store production secrets alongside untrusted agent sessions. Bridge start/stop and revoke are visible to user; stop when idle if no jobs/sessions. No remote listener by default.

### 7.2 API surface (draft v1)

All paths below are loopback-only and authenticated except a minimal rate-limited pairing handshake. Version incompatibility fails closed. JSON body for control, streaming bytes for files and terminal. API schemas should be formalized under `protocol/` before coding.

| Method | Endpoint | Purpose |
|---|---|---|
| POST | `/v1/pair` | Enroll client after pinned TLS and one-time challenge |
| GET | `/v1/capabilities` | Protocol/version/runtime capability negotiation |
| POST | `/v1/doctor` | Start diagnostic job |
| GET | `/v1/tools` | Profiles and installed tool status |
| POST | `/v1/tools/install` | Approved manifest-based install job |
| POST | `/v1/projects` | Create template / approved clone job |
| POST | `/v1/projects/import` | Stream ZIP to staged validated extraction |
| GET | `/v1/projects/{id}/files?path=...` | List relative paths |
| GET | `/v1/projects/{id}/file?path=...` | Read bytes, revision ETag |
| PUT | `/v1/projects/{id}/file?path=...` | Conditional write (`If-Match`) |
| POST | `/v1/projects/{id}/file-actions` | Typed create/rename/delete; no shell interpolation |
| GET | `/v1/projects/{id}/git/status` | Structured status |
| GET | `/v1/projects/{id}/git/diff` | Bounded diff |
| POST | `/v1/builds` | Managed build request |
| GET | `/v1/jobs/{id}` | Snapshot |
| GET/WS | `/v1/jobs/{id}/events?after=...` | Replay + live events |
| POST | `/v1/jobs/{id}/cancel` | Cancel managed job |
| POST | `/v1/terminals` | Start approved adapter or explicit shell |
| WS | `/v1/terminals/{id}/stream` | PTY duplex channel |
| POST | `/v1/terminals/{id}/stop` | Stop owned process group |
| GET | `/v1/artifacts/{id}` | Stream verified artifact |
| POST | `/v1/clients/revoke` | Revoke pairing, close associated sessions |

Example build request:

```json
{
  "projectId": "7a99432c-3b24-4f75-b1c5-72e91b789c3d",
  "profileId": "agp87-api35-arm64",
  "task": "ASSEMBLE_DEBUG",
  "module": ":app",
  "options": {"maxHeapMiB": 2048, "workers": 2, "offline": false},
  "idempotencyKey": "4d6c1a59-73a8-4b8e-b720-a164c81eabcb"
}
```

Response `202 Accepted` with job ID. Example event:

```json
{"seq":42,"jobId":"job-018","type":"LOG","stream":"stderr","message":"Resource linking failed","timestamp":"2026-12-11T13:00:00Z"}
```

Error schema: `code`, `message`, `recoverable`, `requestId`, optional `details` (redacted). Status mapping: 400 invalid, 401 unauthorized, 403 forbidden path/capability, 404 absent, 409 conflict/busy, 412 stale revision, 413 size limit, 429 rate/resource limit, 503 runtime unavailable. Avoid exposing absolute credential paths or full command environment.

### 7.3 Job state machine

```mermaid
stateDiagram-v2
    [*] --> Queued
    Queued --> Running
    Queued --> Cancelled
    Running --> Succeeded
    Running --> Failed
    Running --> Cancelling
    Running --> Interrupted
    Cancelling --> Cancelled
    Cancelling --> Interrupted
    Cancelling --> Succeeded: completed before signal
    Cancelling --> Failed: failed before signal
```

Persist transitions and exit status atomically. At startup reconcile runtime process identities, start time and known process group; never signal a reused PID blindly. If status cannot be recovered mark `Interrupted`; do not restart commands automatically. Cancel by graceful interrupt followed by bounded TERM/KILL escalation of owned process group; descendants escaping group may remain, report limitation. Managed builds lock canonical workspace; arbitrary shell/agent can bypass cooperative locks, so UI warns and detects file changes. Global build concurrency default 1. Download/install and build locks avoid changing toolchain during a managed build.

## 8. Workspace and filesystem consistency

Canonical source lives under runtime project root; APK persists only metadata and bounded editor recovery drafts in its own UID. SAF import copies data into runtime through authenticated streams; SAF URI permissions are kept only when needed. Termux DocumentsProvider may be used for user-directed import/export, not assumed to provide POSIX paths or robust direct Gradle access. Shared storage is for import/export, never default working tree.

- Resolve project UUID to internal registered root; reject absolute paths, `..`, NUL, unsupported encoding and symlink traversal outside project. Use descriptor-relative operations with no-follow semantics (or platform-equivalent safe root APIs) to avoid TOCTOU; string-prefix check alone insufficient. Reject unsupported symlinks when safe resolution unavailable.
- ZIP extraction into staging; enforce file count, uncompressed byte cap, compression ratio, reject symlink/hardlink/special entries, traversal, duplicate/colliding paths. Promote only after full validation. Initial caps candidate: 20k entries, 1 GiB uncompressed, adjust user-confirmed import policy.
- File writes use same-directory temp file, preserve relevant mode bits, compare expected content hash/revision under bridge lock, atomic rename. External same-UID writer can race; detect post-write discrepancy, do not promise transactional isolation across all processes. Use atomic save where editor and runtime cooperate.
- Text editor default file size cap 2 MiB, user-visible large file mode/read-only. Binary files not treated as UTF-8 text. Preserve encoding/newline policy and report unsupported encodings.
- Watch file changes using runtime filesystem notifications with periodic reconciliation; debounce Git status, refresh on resume. AI and Gradle can generate thousands of changes; exclude build/cache dirs from editor watch by default.
- On editor save conflict return 412 with current revision; user can reload, view diff, save as or explicitly overwrite. Unsaved draft never silently overwrites source changed by AI.

## 9. Android build engine

### 9.1 Candidate toolchain

Official AGP 8.7 compatibility lists Gradle 8.9, JDK 17 and max API 35. Use baseline profile `agp87-api35-arm64`: AGP 8.7.3, Gradle wrapper 8.9, JDK 17, compileSdk 35, SDK Build Tools 35.0.0 and an ARM64 AAPT2 version proven to handle fixture resources. Kotlin/Compose plugin versions must be pinned and matched in template (e.g. Kotlin 2.0.21 with matching Compose compiler plugin as a candidate, not tested). Secondary profile JDK 21 / Gradle 8.10.2 only after validation. Never install the newest SDK blindly.

Android SDK manager/platform files and Gradle dependencies can be host-independent Java/data components, while AAPT2, AIDL, zipalign, NDK tools and some plugin dependencies contain native executables. Resolve each by ABI, libc, upstream version and actual execution. SDK distribution/license acceptance is user-directed. Detect architecture with `uname -m` and `file`/ELF inspection when available, but execute version probe and fixture build as decisive tests. Avoid replacing all official tools with unknown binaries. Termux packages vary by repository and time; check package availability instead of assuming `pkg install android-sdk` works.

### 9.2 Configuration management

Bridge constructs controlled environment: `JAVA_HOME`, `ANDROID_HOME`, optionally `ANDROID_SDK_ROOT` for compatibility (same path), `GRADLE_USER_HOME`, `PATH`, `LANG`, temp directory. Check actual `java -version`, wrapper distro, `gradle --version`, SDK platform `android.jar`, AAPT2 version and permissions. Use profile-level Gradle properties in dedicated user home or explicit project property for AAPT2; avoid modifying tracked files. Only create/update untracked `local.properties` after preserving unrelated entries; warn if tracked. Never overwrite user project-wide settings silently.

Illustrative generated profile properties:

```properties
android.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
org.gradle.daemon=false
org.gradle.parallel=false
org.gradle.workers.max=2
org.gradle.vfs.watch=false
kotlin.compiler.execution.strategy=in-process
```

Actual AAPT2 path resolved and verified at runtime. `android.aapt2FromMavenOverride` behavior is AGP-version-specific; confirm with fixture and build logs. Do not assume AGP 8.x automatically uses ARM64 AAPT2. Gradle may still create single-use JVM daemon despite `--no-daemon`; process supervision must account for it. If wrapper native integration fails, offer explicitly approved compatible Termux Gradle alternative, not silent wrapper substitution. Respect wrapper checksum and verify trusted wrapper JAR before execution.

### 9.3 Build pipeline

```mermaid
flowchart TD
    A[User selects task] --> B[Trust + profile + resource preflight]
    B --> C{Compatible?}
    C -->|No| D[Actionable diagnostic]
    C -->|Yes| E[Acquire managed build lock]
    E --> F[Prepare environment + artifact baseline]
    F --> G[Spawn Gradle with argv and cwd]
    G --> H[Capture stdout/stderr, exit and cancellation]
    H --> I{Exit 0?}
    I -->|No| J[Classify error / preserve raw log]
    I -->|Yes| K[Discover and verify artifacts]
    K --> L[Persist job and artifact metadata]
    J --> M[Release lock]
    L --> M
```

For managed tasks invoke fixed argv, e.g. `./gradlew :app:assembleDebug --no-daemon --console=plain --max-workers=2`; validate module name and task enum, use `exec.CommandContext` or equivalent with explicit working directory, never shell interpolation. User may run custom tasks in a trusted terminal. Build execution itself is arbitrary code: trust prompt before first run or after trust-relevant changes. Offline mode adds `--offline` only on explicit selection; first build usually needs internet. No dependency repository credential extraction.

Resource policy: initial max heap 2 GiB, workers 2, one managed build globally, dynamic warning based on available memory, thermal status and disk. Do not claim precise OS-enforced RAM/CPU quotas under Termux. Provide low-resource profile (1 GiB/1 worker) and user override. Monitor actual process group where possible; OS can terminate app or subprocesses independently. Thermal throttling or low battery triggers warning/offer pause or cancel, not hidden termination. Keep wake locks only if justified and bounded, never force persistent background execution.

### 9.4 Diagnostics and artifacts

Classifier maps observed patterns to error categories: `AAPT2_ABI`, `AAPT2_LINK`, `JDK_MISMATCH`, `SDK_MISSING`, `GRADLE_NATIVE`, `DEPENDENCY_NETWORK`, `OUT_OF_MEMORY`, `STORAGE_FULL`, `KOTLIN_COMPILE`, `MANIFEST_MERGE`, `SIGNING`, `UNKNOWN`. Preserve raw log with size cap, line references and confidence; no automatic destructive fix. Offer AI explanation with user preview and secret redaction. Avoid changing AGP/Gradle versions automatically based on a guessed error.

Artifact discovery: prefer AGP output metadata when present, restrict to expected build outputs, compare pre/post manifest (hash/stat and variant); a successful up-to-date Gradle run may legitimately reuse output, mark `reused` only with verified task success and matching project/variant; do not label old unrelated APK as new. Resolve path safely, validate regular file, calculate size/SHA-256 and verify APK signature when compatible apksigner is available. AAB is exported for distribution; cannot install directly with package installer. Multi-output/split APKs marked unsupported for single APK install unless validated install-multiple path implemented.

APK export streams to user-selected SAF destination or APK-side staging cache. Verify hash after copy, share via narrowly configured FileProvider `content://` URI and Android system installer with explicit user consent. If install permission needed, explain settings; no silent installs. Release signing P1: keystore selected by user, excluded from workspace export and AI context; pass passwords via narrowly scoped secure input/file where supported, never command args/logs; remove temp credentials, document same-UID limits. Prefer separate trusted signing session, no active AI agent. Do not offer guarantee of key secrecy against arbitrary same-UID code.

## 10. AI adapter architecture

### 10.1 Provider strategies

| Agent ID | Command | Installation strategy candidate | Auth | Compatibility state |
|---|---|---|---|---|
| `codex` | `codex` | Audited native community port or verified upstream musl binary if compatible | Provider-native account/API flow | Experimental until test |
| `claude-code` | `claude` | Audited loader/compatibility layer; optional separate PRoot profile | Provider-native account/API flow | Experimental until test |
| `antigravity` | `agy` | Audited native compatibility layer, no root patches; PRoot only if validated | Provider-native Google login | Experimental until test |
| `opencode` | `opencode` | Compatible upstream release or audited port | Selected provider credentials | P1 candidate |
| `shell` | runtime shell | Termux package | None | Baseline |

Community repositories are evidence of possible implementations, not vendor support or guaranteed success. No auto-install based solely on this document. Review upstream terms, port modifications, checksums, release pin, source provenance, network endpoints and credential handling. Prefer upstream unmodified assets when possible. Stop if an agent needs root, unavailable syscall, unsupported sandbox, prohibited redistribution or login circumvention. Remote SSH alternative can be explored later with user consent, not silently fallback to cloud.

### 10.2 Adapter interface

```go
// Contract sketch; not compiled implementation.
type AgentAdapter interface {
    ID() string
    Probe(ctx context.Context) (AgentCapabilities, error)
    InstallPlan(ctx context.Context, pin string) (InstallPlan, error)
    LaunchSpec(ctx context.Context, project Project, mode LaunchMode) (ProcessSpec, error)
    AuthInstructions(ctx context.Context) (AuthInstructions, error)
    UninstallPlan(ctx context.Context) (InstallPlan, error)
}
```

`ProcessSpec`: executable absolute resolved path, argv array, canonical cwd, filtered env, PTY requirement, known capabilities, version, resource hints. Adapters use fixed launchers; no arbitrary remote command definitions. Registry selects allowlisted adapter implementation, not downloaded script text without review. `Probe` checks actual command/version, startup, supported features, and whether approval/sandbox is functioning. Auth state `Unknown/NeedsLogin/Ready/Expired/Unsupported` derived from official supported signals or user-confirmed terminal workflow, never parse private tokens. Do not guarantee a uniform `--login` flag; use each version's documented flow.

Illustrative manifest (placeholders deliberately not installable):

```json
{
  "schemaVersion": 1,
  "agentId": "codex",
  "adapterId": "codex-native",
  "channel": "experimental",
  "version": "REPLACE_WITH_TESTED_PIN",
  "abi": "arm64-v8a",
  "runtime": "termux-native",
  "artifacts": [],
  "requiresPty": true,
  "auth": "provider-native",
  "capabilities": {"sandboxVerified": false, "resumeVerified": false},
  "status": "untested"
}
```

### 10.3 Account security

Provider login opens official browser flow as supported by CLI, device code or terminal prompt where applicable. Do not intercept OAuth access/refresh tokens, emulate provider web auth, bypass usage limits or hardcode client secrets. Ensure localhost redirect conflicts and browser return behavior tested on each pin. If API key needed, prefer native CLI supported secure entry/config; no plaintext in Room or diagnostics. Secrets from app UI, if unavoidable, use secure input and a narrowly scoped credential transfer after explicit consent; no clipboard or command line logging. Provider credentials may live within runtime and are accessible to same-UID programs; disclose. Logout invokes provider-supported logout/removal after user confirmation, not arbitrary credential deletion. Narutama cannot revoke provider-side tokens without provider support.

### 10.4 AI and build workflow

```mermaid
sequenceDiagram
    actor U as User
    participant A as Narutama UI
    participant B as Bridge / PTY
    participant C as Agent CLI
    participant W as Workspace
    participant G as Gradle
    U->>A: Choose agent and approve workspace
    A->>B: Start terminal(project, adapter)
    B->>C: Spawn CLI in project cwd
    U->>A: Enter prompt
    A->>B: PTY input bytes
    B->>C: Forward bytes
    C->>W: Read/edit source (provider approval as available)
    C->>G: Run build if permitted by user/agent policy
    G-->>C: Exit/log output
    C-->>B: ANSI terminal output
    B-->>A: Stream terminal bytes
    A->>B: Refresh Git diff
    B-->>A: Changed files
    U->>A: Review and request managed verification build
```

AI can run shell/Gradle itself under same UID, outside Narutama managed job APIs. No fake command approval proxy: rely on agent-supported permissions and report their limitations. Experimental ports may lack upstream sandbox support; fail closed for managed launch if required safety capability fails. User may manually use their own terminal outside DevKit; never configure unrestricted modes automatically. Auto-fix P1 can provide a redacted log with explicit approval, at most 2 iterations by default, stop on repeat fingerprint or new high-risk operation. Agent output is untrusted and cannot silently trigger app actions, network requests or shell commands from UI. File diff and explicit commit required for controlled workflows; no auto-push. Checkpoint via optional user-approved Git branch/commit or selective backup, never `git reset --hard` as default recovery.

## 11. Embedded terminal architecture

### 11.1 PTY versus build streams

TUI programs rely on PTY, terminal dimensions, raw/canonical modes, cursor movement, colors, alternate screen and signals. `ProcessBuilder` with stdout/stderr pipes is insufficient for faithful terminal UI. Bridge runs PTY allocation using a vetted Android-compatible native/Go PTY implementation (e.g. Go PTY library candidate, validate Bionic behavior) with session leader/controlling tty, foreground process group and `TERM=xterm-256color` when renderer supports it. Spawn in runtime not APK UID. Resize using `TIOCSWINSZ` or equivalent, let foreground group receive SIGWINCH. Ctrl+C sends byte 0x03 through terminal; explicit Stop separately signals owned group. Support Ctrl+D, Esc, arrows, Tab, Home/End, paste, unicode and alternate screen.

### 11.2 Data protocol

WS control JSON plus binary frame payload (formalize frame format before implementation). One writable client per session; optional read-only observers P1. Binary PTY byte stream must preserve order and raw bytes, not JSON line conversion. UTF-8 decoder/parser retains state across chunks. Frame size and output queues bounded; use backpressure, never silently lose live terminal bytes. Control messages `hello`, `resize`, `ack`, `exit`, `error`, `snapshot-required`.

```json
{"type":"resize","cols":100,"rows":30}
```

```json
{"type":"hello","protocol":1,"sessionId":"term-01","afterSeq":123}
```

Each server output frame has monotonic sequence, payload bytes; client acknowledges consumed sequence. Keep bounded replay ring (candidate 4 MiB) and terminal state strategy. If replay window exceeded, require terminal snapshot/full redraw or explicit new attach with warning; raw truncated bytes are not a valid reconstructable ANSI screen. Server-side VT snapshot is optional additional engineering; MVP can mark lost history and offer safe reconnect/redraw where supported. Do not send Ctrl+L automatically to arbitrary programs. Termux foreground session fallback remains available.

Session state: `Starting`, `Running`, `Detached`, `Exited`, `Interrupted`; separate client connection status `Connected/Reconnecting/Disconnected`. On UI rotation or process recreation, attach to same session if runtime alive. Stop button is different from close tab; confirm if active process. Persist metadata only, not terminal input or provider login transcript by default. In-memory scrollback configurable; user explicitly exports after preview. Disable unsafe terminal escape behaviors (e.g. OSC 52 clipboard write), sanitize hyperlinks and require user tap. Bracketed paste where supported and warn on multiline command paste in shell.

## 12. Git and project trust

Git operations use vetted argv, `--` path separator where applicable, `git status --porcelain=v2 -z` or machine-readable output, bounded diff. For clone allow HTTPS initially; validate URL scheme, disallow `ext::`, local arbitrary paths and unsafe remote helpers in managed clone. Disable recursive submodules by default; ask before downloading them. Avoid automatically executing repo hooks, filters or external diff commands in managed UI; use appropriate safe config and review remaining Git trust risks. Project execution trust is distinct from permission to read files. Changes to wrapper/build scripts can trigger trust reminder before managed build. Existing credentials remain in user-controlled Git mechanisms; no secret in remote URL logs. SSH and push are P1 with explicit review. AI arbitrary shell is not restricted by managed Git API.

## 13. Data model and persistence

Room (APK side) contains metadata only; runtime authoritative for files, jobs, processes and installed profile state. Local DB migrations and reconciliation on startup; use UUIDs cross-boundary. Timestamps UTC epoch milliseconds; display local timezone.

| Entity | Key fields |
|---|---|
| `RuntimeConnection` | id, backendType, endpoint, fingerprint, protocolVersion, lastSeen, status; credential reference only |
| `Project` | id, runtimeId, displayName, relativeRootId, templateId, trustState, createdAt, lastOpenedAt |
| `ToolchainProfile` | id, manifestVersion, jdk, gradle, agp, sdk, buildTools, aapt2Version, verificationState |
| `InstalledComponent` | id, runtimeId, type, version, manifestDigest, state, lastDoctorAt |
| `AgentInstallation` | id, runtimeId, agentId, adapterId, version, capabilityJson, status, authState |
| `BuildJob` | id, projectId, profileId, task, status, startedAt, finishedAt, exitCode, lastSeq, errorCode |
| `Artifact` | id, jobId, projectId, variant, type, relativeRef, sizeBytes, sha256, verificationState, reused |
| `TerminalSession` | id, projectId, agentId, runtimeSessionId, status, createdAt, lastAttachedAt |
| `EditorDraft` | id, projectId, relativePath, baseRevision, encryptedOrPrivateDraftRef, updatedAt |
| `DoctorCheck` | id, runtimeId, componentId, status, sanitizedMessage, checkedAt |

FK: projects → jobs/sessions/drafts; jobs → artifacts. Index projects.lastOpenedAt, jobs(projectId, startedAt), sessions(projectId, status). Project removal metadata vs delete canonical files separate explicit choices. Runtime bridge durable state via SQLite or atomic JSON journal (SQLite preferred if vetted build support; atomic file store acceptable early). No passwords, keystore bytes, API keys, prompts or terminal keystrokes in Room. Android backup rules exclude pairing material, drafts and runtime endpoints if privacy-sensitive. User-selected export excludes credentials. On app reinstall require re-pair; Termux uninstall can destroy workspace, warn and provide export beforehand.

## 14. Android lifecycle, permissions and resource handling

- Android process death: ViewModel is not job owner. Runtime owns child processes and writes persistent state; app reconnects and reconciles. No promise of execution after force-stop/reboot/OS kill. On reboot mark stale jobs interrupted; no auto-restart side effects.
- Foreground service choice must match actual use and platform rules. Android 15+ limits some FGS types such as dataSync; do not mislabel arbitrary terminal compute as dataSync or assume specialUse permitted. Validate Termux lifecycle independently; app may remain visible while running. WorkManager for deferrable metadata tasks, not interactive PTY/continuous build.
- Request notifications if needed for user-visible running state. No broad storage permission by default: SAF/FileProvider. `REQUEST_INSTALL_PACKAGES` only if justified by distribution policy and user-confirmed install flow; fallback export/open via system file manager. No root, accessibility automation, overlay, contacts, location or microphone permissions for core product.
- Use thermal API where available, ActivityManager memory hints and filesystem free space. S23 Ultra variants differ; measure actual RAM and OS behavior. Wakelock opt-in/bounded if tested; avoid automatic battery optimization exemption requests as default.
- DeX: adaptive Compose layout, mouse hover, right-click only as convenience, window resize propagates PTY dimensions; no fixed screen assumptions.

## 15. Security threat model

| Threat | Impact | Mitigation / residual risk |
|---|---|---|
| Malicious repository/build plugin | Arbitrary code under Termux UID | Read-only before trust, review wrapper/scripts, explicit build; no hard isolation |
| Prompt injection in repo/log | Agent follows attacker instructions | Treat as untrusted, provider approval, user diff review, no automatic privileged UI actions |
| Community CLI compromise | Source/token theft | Pinned verified assets, audit patches, SBOM, no automatic unrestricted install; residual same-UID risk |
| Localhost hijack or hostile app | Remote command via bridge | Pinned TLS, pairing auth, narrow typed API, rate limits, no wildcard bind |
| Path traversal / symlink race | Read/write outside project | Safe descriptor-relative resolution, reject unsupported symlinks, archive validation |
| Secret leakage | Account/signing compromise | Native auth, no logs/telemetry, redaction, separate signing, preview export; same-UID limitation |
| Command injection | Unexpected command execution | Typed requests, validated IDs/argv, no shell concat; explicit terminal intentionally arbitrary |
| Replay/duplicate job | Double build/install | Idempotency, state checks, session nonces; no auto rerun |
| ANSI escape injection | Clipboard/UI manipulation | Renderer restricts OSC clipboard/link actions, limit output, user-confirmed links |
| Resource exhaustion | Crash, heat, data loss | Bounded logs/requests/cache, concurrency, thermal/storage warnings, cancellation |
| Stale artifact | Wrong APK installed | Match verified job and variant, hash copy, explicit install selection |
| Unsigned update/downgrade | Supply chain compromise | Signed registry, trusted public key, pinned versions, rollback policy, reject unexpected downgrade |

Security boundary: app-level bridge authorization governs other Android UIDs, but same-UID Termux processes can access files/keys and may tamper with runtime. No marketing claim of a hardened sandbox without independent validation. A malicious user-approved repo or agent may modify its workspace or read other Termux files. Production signing/account use should be evaluated accordingly; sensitive work may be better suited to an isolated desktop/server environment.

## 16. Registry and optional backend

No backend service, cloud database or inference proxy needed for MVP. Static HTTPS registry (e.g. signed GitHub Release assets or static Narutama endpoint) distributes compatibility manifests, revocations and changelogs. APK embeds trusted public verification key; verify detached signature over canonical manifest bytes (Ed25519 candidate), content hash, version, expiry/rollback policy; key rotation requires signed transition or APK update. Offline use existing verified cached manifests; warn if stale and disable new risky installs rather than breaking existing project access. Do not distribute third-party executables absent rights. Package manager signature validation remains separate. Registry entry includes upstream URL, release tag/commit, ABI/libc, SHA-256, license, dependencies, adapter ID, compatibility result and tested device/OS. `experimental` and `stable` separate; no silent upgrade. Registry compromise with signing key is residual risk; protect signing in CI release process.

Optional future services: public docs, opt-in anonymized crash reporting, license validation for Pro, remote runner explicitly chosen. No client source/prompt upload by default; AI providers receive content directly from CLI. Never relay account credentials via backend.

## 17. Observability and performance

Local structured events: timestamp, component, event name, severity, job/session/request ID, sanitized error code, duration. Log rotation max 20 MiB/job, 200 MiB total (configurable), terminal ring 4 MiB candidate, 10k scrollback lines. Redact bearer tokens, authorization headers, URL credentials, common API key patterns and secret file paths; redaction best-effort, preview export and allow user to remove lines. Avoid raw terminal transcript by default. Metrics local: setup step duration, build cold/warm, peak memory estimate, CPU/thermal state, success/interrupt counts, bridge latency, auth startup result. No background analytics upload. Benchmarks separate cold dependency download vs cold build after provisioning vs warm incremental. Record device variant, OS, profile, agent version, thermal and network conditions.

## 18. Testing and release gates

| Test suite | Scenarios |
|---|---|
| JVM unit | State reducers, compatibility parser, job transitions, diagnostic classifier, URL/path validation |
| Runtime unit | Manifest verification, safe FS, ZIP limits, idempotency, cancellation, auth and stream framing |
| Integration | Fake bridge protocol mismatch, replay, reconnect, concurrent edit, stale artifact, TLS identity change |
| Android instrumentation | Onboarding permissions, SAF import/export, editor lifecycle, Compose UI/DeX resize, installer handoff |
| Real device | Clean Termux, Java/XML and Kotlin/Compose build, APK install/launch, each agent login/read/edit/build/stop |
| Adversarial | Auth bypass, command injection, archive traversal, symlink race, terminal escape, malicious registry, giant logs |
| Resilience | Network loss, low disk, process death, rotate, lock, background kill, revoke permission, corrupted download |
| License / policy | SBOM, attribution, redistribution rights, target API, installer/dynamic-code/FGS review |

### 18.1 Device matrix (initial plan)

| Device/OS | Role | Status |
|---|---|---|
| Samsung S23 Ultra actual Android/One UI | Primary certified reference | Not tested |
| Another ARM64 Android 12/13, 6 GB | Minimum boundary candidate | Not tested |
| ARM64 Android 15+ | FGS/background/security behavior | Not tested |
| S23 Ultra DeX with keyboard/mouse | Adaptive UI / PTY | Not tested |
| x86_64 emulator | UI/fake bridge only; not proof of native ARM64 build | Not tested |

### 18.2 Feasibility spikes (perform before feature implementation)

- S0: inventory ABI/OS, verify unrooted Termux and commands; record install channel and disk/RAM.
- S1: install pinned SDK/JDK/Gradle and ARM64 AAPT2, build 2 fixtures, install APK and launch, 10 repetitions. Test offline cached build and cancellation.
- S2: independent `codex`, `claude`, `agy` startup/auth/tool use and provider approval capability. Do not enter real credentials into unreviewed ports; use consented low-risk test account/fixture only. Capture versions and failures.
- S3: independent APK starts fixed Termux bridge through documented permission; prove private workspace access through authenticated bridge, not direct file access.
- S4: PTY roundtrip, resize, ANSI alternate screen, Ctrl+C, Unicode, output flood, screen rotation, reconnect, stop process group; verify agent TUI.
- S5: threat tests against bridge and workspace APIs, Android background restrictions and policy/licensing review. If bridge fails, deliver alpha with Termux UI fallback and no embedded-terminal claim.
- S6: standalone feasibility separate branch; test allowed package/native library execution architecture on current target SDK. No production dependency until pass.

### 18.3 CI/CD

PR checks: Android lint, Kotlin tests, build debug APK on supported desktop CI host; Go tests/race where supported, protocol contract, secret scanning, dependency review, license/SBOM. CI desktop build only proves APK compilation, not on-device build runtime. Runtime ARM64 artifacts built using verified Android NDK/compatible toolchain where appropriate and tested on actual unrooted Android; avoid assuming generic Linux ARM64 equals Android. Signed GitHub releases include APK, checksum, release notes, tested matrix, bootstrap source/provenance, known issues. Protect signing keys; no secrets in repo. Stable promotion requires human review and reference device test. No unverified automatic publication.

## 19. Standalone runtime research

Android 10+ restricts execution of native files in writable app home for apps targeting API 29+. A plain APK that downloads JDK/Gradle/native CLI to `filesDir` and calls `chmod +x`/`execve()` is not a generally valid architecture. APK-packaged native libraries, Android-compatible JNI and permitted install-time native executables are research options; they do not automatically solve full POSIX shell/JDK/toolchain execution, child process, package paths or redistribution restrictions. Also Google Play restricts downloaded executable code; review policy independently of OS technical feasibility. Do not lower targetSdk simply to circumvent security, root the phone or assume PRoot fixes exec restrictions.

Standalone go/no-go: prove runtime with modern target, no root, no unsupported bypass, native JDK/Gradle/AAPT2 and all claimed CLI, terminal PTY, update mechanism, license compliance and distribution policy. If impossible, retain independent APK + companion as product; consider user-managed remote runner only as optional future feature. If forking Termux, GPLv3 obligations and component-specific licenses must be reviewed before distribution, including modified source and notices. Do not promise proprietary bundled runtime until counsel/review.

## 20. Implementation order and ownership

| Phase | Work package | Exit artifact |
|---|---|---|
| P0 | Runtime feasibility | Reproducible bootstrap notes, tested pins and fixture APK |
| P1 | Companion integration | Intent/permission spike, pairing and typed API skeleton |
| P2 | Files/project | Import/create/clone, conditional writes, Git diff |
| P3 | Build | Managed job state, logs, artifacts, install/export |
| P4 | AI PTY | Renderer, duplex WS, provider adapter and native auth UX |
| P5 | Quality | Security tests, diagnostics, recovery, DeX, performance |
| P6 | GA | Three provider gates or explicitly narrowed support, licenses, signed release |
| P7 | Research | Standalone execution and optional additional runtimes |

Suggested first implementation tickets: `RT-001` inventory/fixture, `RT-002` pin manifest, `RT-003` bootstrap doctor, `IPC-001` pairing POC, `IPC-002` file API, `BLD-001` job runner, `PTY-001` raw duplex POC, `AI-001..003` individual CLI adapter spikes, `UI-001` Compose shell, `SEC-001` threat tests. Do not parallelize UI assumptions ahead of the runtime proof.

## 21. Open risks and decisions

1. Exact native AAPT2/JDK/SDK availability and version compatibility unknown until S23 test. Build may fail at Gradle native services, AIDL, KSP or other executable dependencies even after AAPT2 override.
2. Agent ports may change, fail auth, lack upstream sandbox, or require unsupported syscalls; community README claims not proof. No root fallback.
3. Local TLS bridge and PTY backend are proposed implementation, not existing Termux API; security and lifecycle must be validated.
4. No strong per-project sandbox in Termux; user trust workflow mitigates but does not eliminate risk.
5. License and Play Store rules may require scope/distribution changes; independent legal and policy review pending.
6. Standalone runtime feasibility unresolved. Proposed Go bridge, terminal renderer, API profile and minimum Android version are architectural decisions subject to spikes.
7. No real device results, performance measurements or provider accounts were used in authoring this document.

## 22. References

Official references (reviewed as design inputs, 2026-12-11):

- Termux upstream: https://github.com/termux/termux-app
- RUN_COMMAND intent, permission and callbacks: https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent
- Termux DocumentsProvider: https://github.com/termux/termux-app/blob/master/app/src/main/java/com/termux/filepicker/TermuxDocumentsProvider.java
- Termux licensing: https://github.com/termux/termux-app/blob/master/LICENSE.md
- Android 10 executable restrictions: https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission
- AGP 8.7 compatibility: https://developer.android.com/build/releases/agp-8-7-0-release-notes
- JDK/Android build: https://developer.android.com/build/jdks
- Foreground service restrictions: https://developer.android.com/develop/background-work/services/fgs/timeout
- Play Device and Network Abuse: https://support.google.com/googleplay/android-developer/answer/16559646
- Claude Code overview: https://code.claude.com/docs/en/overview

Community candidates (audit and test before use; not official support guarantees):

- https://github.com/SunIsAlex/codex-termux
- https://github.com/Aarstad/codex-termux
- https://github.com/Aarstad/claude-code-termux-musl
- https://github.com/Aarstad/agy-termux-musl

---
End of architecture. All code snippets, APIs, thresholds and version profiles are proposed implementation details unless explicitly identified as upstream-documented behavior; none are claimed production-tested.
