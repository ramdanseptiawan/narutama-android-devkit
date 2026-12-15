# Narutama Android DevKit — v1.0

[![CodeFactor](https://www.codefactor.io/repository/github/ramdanseptiawan/narutama-android-devkit/badge)](https://www.codefactor.io/repository/github/ramdanseptiawan/narutama-android-devkit)
[![Code Quality](https://github.com/ramdanseptiawan/narutama-android-devkit/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/ramdanseptiawan/narutama-android-devkit/actions/workflows/checks.yml?query=branch%3Amain)

> **AI-Powered Android Development, on Android (ARM64 · No Root · Offline-First · Pure Kotlin In-Process Runtime)**

Narutama Android DevKit is an adaptive Kotlin + Jetpack Compose mobile IDE that enables developers to create, clone, edit, build, inspect Git diffs, and run real multi-provider AI coding CLIs (`agy` Google Antigravity, `codex`, `claude`, `opencode`, in-process `api-agent`, and POSIX `bash`) directly on unrooted Android ARM64 devices—from phone portrait mode up to full multi-pane Samsung DeX and tablets.

The app opens **Projects**. Import an Android project folder, clone a Git repository, or create a new project from a template. The APK runs a **pure Kotlin in-process standalone runtime** (`StandaloneRuntimeBackend`) with a 16 KB-aligned JNI POSIX PTY helper (`libnarutama_pty.so`)—zero Python bridge cold-start or loopback HTTP/TLS overhead.

---

## Key Capabilities Delivered in v1.0

1. **Obsidian Forge Adaptive UI/UX (Phone, Foldable, Tablet & Samsung DeX)**
   - **Material 3 Adaptive `NavigationSuiteScaffold`**: Automatic bottom navigation bar on phones and left navigation rail on tablets/foldables/DeX, with full edge-to-edge system bar & IME keyboard inset handling.
   - **Desktop-Class Multi-Pane Workspace (`>= 720.dp`)**: Collapsible Project File Tree + Multi-Tab Syntax-Highlighted Code Editor + Draggable Resizable Side Dock (AI PTY Terminal / Managed Build Console / Unified Git Diff Viewer) + Hardware Keyboard Shortcuts (`Ctrl+S`, `Ctrl+P`, `Ctrl+Shift+B`, `Ctrl+\``).
   - **Three High-Contrast Developer Themes**: *Obsidian Forge (Dark IDE)*, *Daylight Studio (Light)*, and *AMOLED Midnight (True Black)*.

2. **Clean-Room Embedded VT100/ANSI PTY Terminal (`:core:terminal`)**
   - Independently implemented Apache-2.0 VT100/ANSI emulator (zero GPLv3 bundling conflict) supporting 16/256/TrueColor SGR, full TUI cursor & scroll region sequences (`DECSTBM`, `DECCKM` `?1h`/`?1l` Application Cursor Keys, `?1049h` alternate screen, `CSI E/F/d/P/@/X/L/M/S/T`, `ESC 7/8/M`), stateful streaming UTF-8 decoding, dynamic `TIOCSWINSZ` resize propagation, selectable output (`SelectionContainer`), multiline paste confirmation (`Paste` / `Paste & Enter`), and **OSC 52 clipboard injection blocking**.
   - AI-Agent-ready **Developer Accessory Bar & Login Helper**: front-loaded `↵ Enter`, `Paste`, `Copy`, `CTRL`, `↑ ↓ ← →` arrows, hardware keyboard arrow/Enter support, plus automatic clickable **Login URL** (`Open` / `Copy URL`) and 1-tap **Device Auth Code** (`Copy Code: XXXX-XXXX`) banner for `agy`, `codex`, and `claude`.

3. **Syntax-Highlighted Code Editor with 412 Conflict Protection (`:core:editor`)**
   - Supports **Kotlin, Java, XML, Gradle (`.kts`/`.gradle`/`.toml`), JSON, Markdown, and Shell** with synchronized line-number gutter, 80-step Undo/Redo history, Find & Replace, mobile symbol strip, 512 KiB bounded crash-recovery drafts, and conditional `If-Match` revision writes (`HTTP 412` external edit banner when an AI CLI modifies an open file).

4. **Offline-First ARM64 Gradle Build Engine & 12-Category Diagnostic Classifier (`:feature:build`)**
   - **Offline-First with Auto-Warm Cache (Default):** Runs Gradle `--offline` first using the bundled offline Maven repository (`NARUTAMA_MAVEN_REPO`) and persistent local Maven/Gradle caches injected globally via `offline-maven.gradle` for all projects (templates, Git clones, and folder imports). When a new project or newly added dependency misses the local cache, Narutama automatically fetches only the missing libraries online and caches them so all subsequent builds succeed offline.
   - **Strict Offline Mode & Cache Management:** Toggle **Strict Offline** in the build console or Settings (with automatic fallback to the bundled Gradle runtime when a project wrapper is uncached), and use **Settings → Storage & Build Caches → Clear All Build Caches** to safely reclaim Gradle, Maven, temp build, and stale toolchain storage without touching projects or Git repos.
   - The bundled project profile uses JDK 17 (plus optional multi-JDK), Gradle 9.1, AGP 9.0.1, Android SDK 36, ARM64 AAPT2 override, dynamic `-Xmx` heap support in `jvm-launcher.c`, and KSP + JavaCompile ARM64 SQLite JDBC patching (`android-sqlite.gradle`).
   - Classifies build failures (`AAPT2_ABI`, `AAPT2_LINK`, `JDK_MISMATCH`, `SDK_MISSING`, `OUT_OF_MEMORY`, `STORAGE_FULL`, `DEPENDENCY_NETWORK`, `GRADLE_NATIVE`, `MANIFEST_MERGE`, `SIGNING`, `KOTLIN_COMPILE`, `UNKNOWN`) and supports **consented, secret-redacted AI error forwarding** capped at 2 iterations (`AI-10`).
   - SHA-256 verified APK staging & explicit Android Package Installer handoff via narrowly scoped `FileProvider`.


---

## Repository Structure

```text
├── app/                         # Adaptive Compose shell, ViewModel orchestration, FileProvider
├── core/
│   ├── model/                   # Pure Kotlin domain contracts & Job state machine
│   ├── common/                  # SecretRedactor, SafePathValidator, BuildDiagnosticClassifier
│   ├── security/                # Keystore AES-GCM vault, PinnedLoopbackTls, Zip-Slip validator, R&D gate
│   ├── database/                # SQLite WAL 10-table metadata store & startup job reconciliation
│   ├── preferences/             # DataStore preferences (themes, resource budget, zero-telemetry default)
│   ├── runtime-api/             # RuntimeBackend & duplex TerminalConnection interfaces
│   ├── runtime-termux/          # In-process Kotlin StandaloneRuntimeBackend, JNI C PTY, OpenAI agent & telemetry
│   ├── filesystem/              # Sanitized SAF ZIP export & SHA-256 verified APK installer handoff
│   ├── editor/                  # Multi-language syntax highlighter & conflict-aware Compose editor
│   ├── terminal/                # Clean-room VT100/ANSI buffer & accessory bar renderer
│   └── designsystem/            # Obsidian Forge theme, badges, telemetry bar & DeX split pane
├── feature/
│   ├── home/                    # Telemetry dashboard, quick actions, and workspaces
│   ├── projects/                # Templates, HTTPS clone, folder import, and execution trust
│   ├── workspace/               # Adaptive Phone tabs / Tablet & Samsung DeX multi-pane IDE
│   ├── environment/             # Toolchain profiles, executable doctor & component provenance
│   ├── build/                   # Managed Gradle console, diagnostic cards & verified artifacts
│   ├── agents/                  # BYOA/BYOK AI CLI cards (agy, codex, claude, opencode, bash)
│   ├── terminal/                # Multi-session PTY switcher
│   ├── git/                     # Branch status, build-script modification warning & unified diff viewer
│   └── settings/                # Themes, editor/terminal tuning, 1 GiB/2 GiB budget & privacy controls
├── protocol/                    # OpenAPI 3.1 REST schema + binary/JSON WebSocket PTY protocol spec
├── runtime/                     # Embedded Python bridge and Standalone packager
├── registry/                    # Version-pinned compatibility & adapter manifests (registry-v1.json)
├── templates/                   # Certified Kotlin/Compose & Java/XML fixture manifest
└── docs/                        # Threat model, compatibility matrix, V1.0 R&D gate & license notices
```

## Code Quality

CodeFactor reports the grade from its latest analysis of `main`. The GitHub Actions badge shows whether Android unit tests, Android Lint, and Python regression suites passed. Pull requests run the same checks. To reproduce them locally, use JDK 17, Android SDK 36, and Python 3.12.

```sh
./gradlew :core:model:test :core:common:test testDebugUnitTest lintDebug --continue
python3 -B -m unittest discover -s runtime/bridge -v
python3 -B -m unittest discover -s runtime/standalone -v
```

Open `<module>/build/reports/lint-results-debug.html` to inspect findings for each Android module. A passing run can still include lint warnings.

## Building the App

### Standalone APK for ARM64

The Standalone build packages the executable runtime and Android build tools in one APK. It starts the runtime automatically when opened. It builds Android projects on the device. Gradle can download project dependencies as needed.

Prepare the verified ARM64 JDK, Gradle, SDK and native tools using `runtime/standalone/package_dev_payload.py`. Run the packager with `--help` for input paths. APK packaging checks the toolchain archive and its native mappings.

For an offline first build, build both generated examples once with networking enabled using Gradle 9.1.0 and a dedicated Gradle user home. Run `gradle -g /path/to/fixture-gradle-home -p /path/to/generated-example :app:assembleDebug` once for each example. Add the resulting artifacts to the existing ARM64 payload as a Maven repository.

```sh
python3 runtime/standalone/seed_offline_maven.py \
  --base /path/to/arm64-payload \
  --gradle-user-home /path/to/fixture-gradle-home \
  --output /path/to/arm64-payload-offline
./gradlew :app:assembleDebug -PnarutamaEmbeddedPayload=/path/to/arm64-payload-offline
```

The seed tool preserves existing payload artifacts, copies the cached Maven metadata and files, and updates the runtime version so Android extracts the new seed. Verify both examples in Strict Offline on a clean Android ARM64 installation before distributing the APK. Use a cache dedicated to these public examples so the payload includes only their build dependencies.
The local development build installs as `id.narutama.devkit.standalone`. Its bundled profile uses OpenJDK 17, Gradle 9.1.0, Android Gradle Plugin 9.0.1, and Android SDK 36.

To include Antigravity CLI, Codex CLI, and Claude Code, add the agent payload before assembling the APK. The bundler uses verified, pinned ARM64 downloads. The resulting APK provides `agy`, `codex`, and `claude` in the project terminal and the Agents screen.

```powershell
python runtime/standalone/bundle_agent_clis.py --base $payloadDirectory --clang $ndkClang --cache $agentCache --output $payloadWithAgents
.\gradlew.bat "-PnarutamaEmbeddedPayload=$payloadWithAgents" :app:assembleDebug
```

Set `$ndkClang` to the Android NDK's `clang.exe`. The bundle uses [Antigravity CLI from wallentx](https://github.com/wallentx/antigravity-cli-termux), [Codex CLI from wallentx](https://github.com/wallentx/codex-termux), and the [Claude Code on Android](https://github.com/ferrumclaudepilgrim/claude-code-android) glibc loader approach with Anthropic's original ARM64 executable. The standalone runtime uses Android's active DNS servers. Antigravity requires an ARM CPU with LSE atomics.

To sign in, run `agy login --no-browser` or `codex login --device-auth` in the project shell, or launch `claude` and follow its sign-in prompts. Provider authentication and responses require internet access. Update the bundled CLI versions by rebuilding the APK.

Open **AI CLI → OpenAI-compatible Agent → Configure** to enter your provider's base URL, model ID, and API key (supports HTTPS endpoints and local loopback HTTP endpoints such as `http://127.0.0.1:11434/v1` for offline LLMs). Launch `api-agent` from the project terminal's agent strip—it runs in-process in Kotlin over OkHttp with native Android DNS/TLS. Use `/add <project file>` to include a file with your next prompt and `/clear` to reset the session context.

Use 16 KB-aligned executables and shared libraries. The packager accepts replacements through `--native-overrides`. To finish a standalone APK, prepare its uncompressed native entries, run SDK `zipalign -P 16`, and sign it with SDK `apksigner`.

```powershell
python runtime/standalone/align_native_apk.py prepare app/build/outputs/apk/debug/app-debug.apk narutama-unsigned.apk
zipalign -P 16 -f 4 narutama-unsigned.apk narutama-aligned.apk
apksigner sign --ks <keystore> --out Narutama-Standalone-ARM64.apk narutama-aligned.apk
python runtime/standalone/align_native_apk.py verify Narutama-Standalone-ARM64.apk
apksigner verify Narutama-Standalone-ARM64.apk
```
