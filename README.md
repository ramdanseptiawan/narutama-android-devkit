# Narutama Android DevKit — v1.0

> **AI-Powered Android Development, on Android (ARM64 · No Root · Local-First)**

Narutama Android DevKit is an adaptive Kotlin + Jetpack Compose mobile IDE that enables developers to create, clone, edit, build, inspect Git diffs, and run real multi-provider AI coding CLIs (`agy` Google Antigravity, `codex`, `claude`, `opencode`, and POSIX `bash`) directly on unrooted Android ARM64 devices—from phone portrait mode up to full multi-pane Samsung DeX and tablets.

---

## Key Capabilities Delivered in v1.0

1. **Obsidian Forge Adaptive UI/UX (Phone, Foldable, Tablet & Samsung DeX)**
   - **Material 3 Adaptive `NavigationSuiteScaffold`**: Automatic bottom navigation bar on phones and left navigation rail on tablets/foldables/DeX, with full edge-to-edge system bar & IME keyboard inset handling.
   - **Desktop-Class Multi-Pane Workspace (`>= 720.dp`)**: Collapsible Project File Tree + Multi-Tab Syntax-Highlighted Code Editor + Draggable Resizable Side Dock (AI PTY Terminal / Managed Build Console / Unified Git Diff Viewer) + Hardware Keyboard Shortcuts (`Ctrl+S`, `Ctrl+P`, `Ctrl+Shift+B`, `Ctrl+\``).
   - **Three High-Contrast Developer Themes**: *Obsidian Forge (Dark IDE)*, *Daylight Studio (Light)*, and *AMOLED Midnight (True Black)*.

2. **Clean-Room Embedded VT100/ANSI PTY Terminal (`:core:terminal`)**
   - Independently implemented Apache-2.0 VT100/ANSI emulator (zero GPLv3 bundling conflict) supporting 16/256/TrueColor SGR, cursor positioning, `?1049h` alternate screen buffer for full-screen TUIs, stateful streaming UTF-8 chunk decoding, dynamic `TIOCSWINSZ` resize propagation, multiline paste confirmation, and **OSC 52 clipboard injection blocking**.
   - Tactile mobile **Developer Accessory Bar** (`CTRL` latch, `ESC`, `TAB`, `^C`, `^D`, arrows, `/`, `-`, `Paste`) + honest foreground Termux fallback.

3. **Syntax-Highlighted Code Editor with 412 Conflict Protection (`:core:editor`)**
   - Supports **Kotlin, Java, XML, Gradle (`.kts`/`.gradle`/`.toml`), JSON, Markdown, and Shell** with synchronized line-number gutter, 80-step Undo/Redo history, Find & Replace, mobile symbol strip, 512 KiB bounded crash-recovery drafts, and conditional `If-Match` revision writes (`HTTP 412` external edit banner when an AI CLI modifies an open file).

4. **Managed ARM64 Gradle Build Engine & 12-Category Diagnostic Classifier (`:feature:build`)**
   - Certified baseline profile `agp87-api35-arm64` (JDK 17, Gradle 8.9, AGP 8.7.3, API 35, non-invasive `-Pandroid.aapt2FromMavenOverride`, `--no-daemon`, 2 GiB / 2-worker resource budget + 1 GiB Low-Resource profile).
   - Classifies build failures (`AAPT2_ABI`, `AAPT2_LINK`, `JDK_MISMATCH`, `SDK_MISSING`, `OUT_OF_MEMORY`, `STORAGE_FULL`, `DEPENDENCY_NETWORK`, `GRADLE_NATIVE`, `MANIFEST_MERGE`, `SIGNING`, `KOTLIN_COMPILE`, `UNKNOWN`) and supports **consented, secret-redacted AI error forwarding** capped at 2 iterations (`AI-10`).
   - SHA-256 verified APK staging & explicit Android Package Installer handoff via narrowly scoped `FileProvider`.

5. **Companion Loopback Pinned-TLS Bridge (`runtime/bridge/cmd/devkitd`) + Interactive Local Sandbox**
   - Go daemon binding strictly to `127.0.0.1:<port>` with TLS 1.3 self-signed ECDSA P-256 cert pinning, 5-minute single-use pairing secret, Android Keystore AES-256-GCM token storage, browser `Origin` rejection, and descriptor-safe path confinement.
   - Built-in **Interactive Local Sandbox** (`SANDBOX_SIMULATION`, clearly badged) allows testing templates, editing, 412 conflict resolution, Git diffs, build diagnostics, and interactive AI PTY workflows immediately on any Android device or emulator before pairing Termux.

6. **V1.0 Standalone Runtime R&D Gate Evaluator (`:core:security`)**
   - Live on-device technical and policy audit documenting Android 10+ (API 29+) SELinux `W^X` restrictions on writable `filesDir` and GPLv3/CLI redistribution rules—retaining the compliant, no-root Companion architecture per `prd.md` §6 V1.0 & `architecture.md` §19.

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
│   ├── runtime-termux/          # TermuxCompanionLauncher, TermuxBridgeBackend, SimulatedSandboxBackend
│   ├── filesystem/              # Sanitized SAF ZIP export & SHA-256 verified APK installer handoff
│   ├── editor/                  # Multi-language syntax highlighter & conflict-aware Compose editor
│   ├── terminal/                # Clean-room VT100/ANSI buffer & accessory bar renderer
│   └── designsystem/            # Obsidian Forge theme, badges, telemetry bar & DeX split pane
├── feature/
│   ├── onboarding/              # 4-step preflight, audited bootstrap review, TLS pairing & doctor gate
│   ├── home/                    # Telemetry dashboard, quick actions, workspaces & V1.0 R&D report
│   ├── projects/                # Template wizard, HTTPS clone guard, SAF ZIP import & Trust Gate
│   ├── workspace/               # Adaptive Phone tabs / Tablet & Samsung DeX multi-pane IDE
│   ├── environment/             # Toolchain profiles, executable doctor & component provenance
│   ├── build/                   # Managed Gradle console, diagnostic cards & verified artifacts
│   ├── agents/                  # BYOA/BYOK AI CLI cards (agy, codex, claude, opencode, bash)
│   ├── terminal/                # Multi-session PTY switcher & Termux foreground fallback
│   ├── git/                     # Branch status, build-script modification warning & unified diff viewer
│   └── settings/                # Themes, editor/terminal tuning, 1 GiB/2 GiB budget & privacy controls
├── protocol/                    # OpenAPI 3.1 REST schema + binary/JSON WebSocket PTY protocol spec
├── runtime/                     # Go devkitd loopback TLS bridge + audited Termux bootstrap scripts
├── registry/                    # Version-pinned compatibility & adapter manifests (registry-v1.json)
├── templates/                   # Certified Kotlin/Compose & Java/XML fixture manifest
└── docs/                        # Threat model, compatibility matrix, V1.0 R&D gate & license notices
```

## Building & Running Tests

```powershell
# Run all JVM & adversarial security unit tests across modules
.\gradlew.bat test

# Assemble the Narutama Android DevKit v1.0 Debug APK
.\gradlew.bat :app:assembleDebug
```

### Standalone APK for ARM64

The standalone build packages the executable runtime and Android build tools in one APK. It builds Android projects on the device. Gradle can download project dependencies as needed.

Prepare an input directory with the verified ARM64 `jniLibs/arm64-v8a` tools and the JDK, Gradle, SDK, and optional Maven archives accepted by `runtime/standalone/package_dev_payload.py`. Run the packager with `--help` for input paths and then pass its output directory to Gradle.

```powershell
.\gradlew.bat "-PnarutamaEmbeddedPayload=$payloadDirectory" :app:assembleDebug
```

The local development build installs as `id.narutama.devkit.standalone`. Its bundled profile uses OpenJDK 17, Gradle 9.1.0, Android Gradle Plugin 9.0.1, and Android SDK 36.

To include Antigravity CLI, Codex CLI, and Claude Code, add the agent payload before assembling the APK. The bundler uses verified, pinned ARM64 downloads. The resulting APK provides `agy`, `codex`, and `claude` in the project terminal and the Agents screen.

```powershell
python runtime/standalone/bundle_agent_clis.py --base $payloadDirectory --clang $ndkClang --cache $agentCache --output $payloadWithAgents
.\gradlew.bat "-PnarutamaEmbeddedPayload=$payloadWithAgents" :app:assembleDebug
```

Set `$ndkClang` to the Android NDK's `clang.exe`. The bundle uses [Antigravity CLI from wallentx](https://github.com/wallentx/antigravity-cli-termux), [Codex CLI from wallentx](https://github.com/wallentx/codex-termux), and the [Claude Code on Android](https://github.com/ferrumclaudepilgrim/claude-code-android) glibc loader approach with Anthropic's original ARM64 executable. The standalone runtime uses Android's active DNS servers. Antigravity requires an ARM CPU with LSE atomics.

To sign in, run `agy login --no-browser` or `codex login --device-auth` in the project shell, or launch `claude` and follow its sign-in prompts. Provider authentication and responses require internet access. Update the bundled CLI versions by rebuilding the APK.

Open **AI CLI → OpenAI-compatible Agent → Configure** to enter your provider's base URL, model ID, and API key. The standalone runtime sends Chat Completions requests to the configured endpoint. Launch `api-agent` from the project terminal's agent strip. Use `/add <project file>` to include a file with your next prompt and `/clear` to reset the session context.

Use 16 KB-aligned executables and shared libraries. The packager accepts replacements through `--native-overrides`. To finish a standalone APK, prepare its uncompressed native entries, run SDK `zipalign -P 16`, and sign it with SDK `apksigner`.

```powershell
python runtime/standalone/align_native_apk.py prepare app/build/outputs/apk/debug/app-debug.apk narutama-unsigned.apk
zipalign -P 16 -f 4 narutama-unsigned.apk narutama-aligned.apk
apksigner sign --ks <keystore> --out Narutama-Standalone-ARM64.apk narutama-aligned.apk
python runtime/standalone/align_native_apk.py verify Narutama-Standalone-ARM64.apk
apksigner verify Narutama-Standalone-ARM64.apk
```
