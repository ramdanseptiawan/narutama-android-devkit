<div align="center">

# Narutama Android DevKit

**Build Android apps directly on Android**

*Developer Preview · Android 12+ · ARM64 · No root*

[![Code Quality](https://github.com/ramdanseptiawan/narutama-android-devkit/actions/workflows/checks.yml/badge.svg?branch=main)](https://github.com/ramdanseptiawan/narutama-android-devkit/actions/workflows/checks.yml?query=branch%3Amain)
[![License](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

[Bahasa Indonesia](docs/README.id.md) · [Quick start](#quick-start) · [Device results](docs/compatibility/support-matrix.md) · [Contribute](CONTRIBUTING.md) · [Security](SECURITY.md)

</div>

Narutama is an open-source mobile IDE for ARM64 Android phones and tablets. Create a Kotlin/Compose or Java/XML project, edit its source, build an APK and launch it on the same device. The workbench includes Git, a terminal and optional AI tools.

![On-device project editing and build demo](docs/assets/narutama-live-demo.gif)

## Quick start

**Developer Preview 0.1.0-preview.1** is available as source. The legacy GitHub release labelled `runtime-payload-v1` is a toolchain archive under redistribution review. It is not an installable app. Gradle no longer downloads it.

1. Install JDK 17 and Android SDK 36 with Build Tools 36.0.0. Set `ANDROID_HOME` or configure the SDK in Android Studio.
2. Clone the repository and run the first checks without a runtime payload.

   ```sh
   git clone https://github.com/ramdanseptiawan/narutama-android-devkit.git
   cd narutama-android-devkit
   ./gradlew :core:model:test :core:common:test
   ```

3. For the full IDE, [prepare a local ARM64 payload and build the APK](#building-the-standalone-apk). Install on a test device, create a Java/XML project, change the text in MainActivity and run a debug build. No AI account is needed.

### What works today

| Workflow | Evidence |
| --- | --- |
| Create, build and open Java/XML and Compose projects | [Galaxy S23 Ultra and ARM64 emulator results](docs/compatibility/device-validation.md) |
| Edit files, inspect build errors, run a terminal and use Git | [Workbench features](docs/technical-overview.md#key-capabilities) |
| First offline build on an Android 15 emulator with pre-seeded dependencies | [Java/XML 116.68 s · Compose 110.41 s](docs/compatibility/device-validation.md#independent-offline-builds-on-23-december-2026) |
| Review the base runtime before distribution | [Component review and digests](docs/licenses/payload-review.md) |

## Device requirements and limitations

- Android 12 or later, ARM64. Aim for 8 GB RAM and at least 6 GB free internal storage. The 6 GB RAM target still needs physical device testing.
- Offline builds require a prepared JDK, SDK, Gradle and Maven cache. Missing dependencies may need a network connection. See [device evidence](docs/compatibility/device-validation.md) for the exact scope.
- **Only enable execution for projects you trust.** Gradle, Git, terminals and AI tools can access other projects and files under the same app identity. Keep unfamiliar code read-only and production signing keys outside the workspace.
- Browser sign-in requires your own OAuth client IDs. Native AI tools are optional and subject to provider terms.

## Roadmap and contributions

The immediate goals are reproducible offline builds, a reviewed runtime distribution and testing on lower-memory phones. Start with [contributor tasks](CONTRIBUTING.md), the [milestones](docs/compatibility/engineering-milestones.md) or the [technical overview](docs/technical-overview.md). See the [changelog](CHANGELOG.md) for build changes.

## Interface Preview

### On-Device Screenshots (Samsung Galaxy S23 Ultra · `v0.1.0-preview.1`)

**Mobile IDE Studio — Code Editor, Project Explorer, JNI PTY Terminal & Build Console**
![Narutama Mobile IDE Studio on Samsung Galaxy S23 Ultra](docs/assets/screenshots/s23-ultra-ide-studio.png)

**Projects Hub, On-Device AI CLI Packs, Environment & Settings**
![Narutama Projects Hub, AI CLI Agents, Companion Packs, and Settings on Samsung Galaxy S23 Ultra](docs/assets/screenshots/s23-ultra-hub-agents-settings.png)

<details>
<summary><strong>View Design Mockups (Tablet / Samsung DeX Layout &amp; Design System)</strong></summary>

<br>

> *Note: The images below are early design mockups (`design/previews/`), not live device captures. Labels and version numbers may differ from the current Developer Preview.*

**Tablet & Samsung DeX Multi-Pane Workbench Concept (`>= 720.dp`)**
![Tablet and Samsung DeX Multi-Pane IDE Mockup](design/previews/04-tablet-dex-ide.png)

**Obsidian Forge Design System**
![Obsidian Forge Design System Mockup](design/previews/01-design-system.png)

</details>

---

## Building the Standalone APK

### Prerequisites
- **JDK 17**
- **Android SDK 36** (including `build-tools` for `zipalign` and `apksigner`)
- **Python 3.12+** (for payload packaging, offline Maven seeding, and alignment verification)
- **Android NDK and CMake** for the app's native libraries (`libnarutama_pty.so`, `libnarutama_jvm_launcher.so`, and `libnarutama_cli_launcher.so`). Locally pre-bundling optional native AI CLIs also uses the NDK's `clang`.

### 1. Debug Build with a Local ARM64 Payload
Use a directory containing `assets/narutama-embedded/` and `jniLibs/arm64-v8a/`. Set `narutamaEmbeddedPayload` in local.properties or pass the flag below. Relative paths resolve from the repository root. With neither setting, Gradle checks only `.gradle/narutama-local-payload`. Missing inputs stop APK packaging. To remove pre-bundled AI tools from a local copy, follow the [payload preparation steps](docs/licenses/release-evidence.md#developer-preview-release-procedure).

```sh
./gradlew :app:assembleDebug -PnarutamaEmbeddedPayload=/path/to/local-payload
```

The standalone build installs under application ID `id.narutama.devkit.standalone` with OpenJDK 17, Gradle 9.1.0, AGP 9.0.1, and Android SDK 36.

For a local base preview on macOS or Linux, set `ANDROID_HOME`, prepare the Gradle cache and use an ARM64 payload without optional AI CLIs. Run `runtime/standalone/local-preview.sh /path/to/base-payload`. The script builds offline, signs with the standard Android debug key, checks 16 KiB alignment and produces an APK, SHA-256 and SPDX inventory under `build/previews/`. Keep this debug build local while [redistribution review](docs/licenses/payload-review.md) is pending.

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

### 3. Optional Native AI CLIs (`agy`, `codex`, `claude`)

#### Recommended: In-App Download & Install (On-Device Companion APK)
To keep optional tools out of the base APK, open the **Agents** tab inside Narutama and tap **Download & Install** on `codex`, `claude`, or `agy`. Narutama downloads the pinned ARM64 binary directly from upstream (plus `glibc 2.44` where required), verifies SHA-256 and 16 KB ELF alignment, packages and signs it locally on-device with an Android Keystore-backed key into a companion APK (`id.narutama.devkit.pack.<id>`), and opens the Android installer so it runs under SELinux W^X without root.

#### Optional Local Pre-Bundling
To embed verified, version-pinned ARM64 AI CLI binaries prior to assembling a local APK:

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
- **Redistribution note:** AI CLI binaries (`agy`, `claude`, `codex`) are **not** licensed under Apache-2.0, whether downloaded directly on-device from upstream or pre-bundled locally. Build pre-bundled APKs for personal/local use only unless you have verified upstream redistribution rights (see [`docs/licenses/third-party-notices.md`](docs/licenses/third-party-notices.md) and [`docs/licenses/release-evidence.md`](docs/licenses/release-evidence.md)).
- To prepare a preview payload without provider-native CLI binaries, use [the release procedure](docs/licenses/release-evidence.md#developer-preview-release-procedure).

### 4. 16 KB ELF Page Alignment & Signing (Android 15/16 Ready)
Build the unsigned release variant using a reviewed payload directory. Prepare uncompressed native libraries, align the APK, and sign with your release key:

```sh
./gradlew :app:assembleRelease -PnarutamaEmbeddedPayload=/path/to/reviewed-payload
build_tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/36.0.0"
python3 runtime/standalone/align_native_apk.py prepare app/build/outputs/apk/release/app-release-unsigned.apk narutama-unsigned.apk
"$build_tools/zipalign" -P 16 -f 4 narutama-unsigned.apk narutama-aligned.apk
"$build_tools/apksigner" sign --ks /path/to/release.jks --ks-key-alias YOUR_ALIAS \
  --out Narutama-Standalone-ARM64.apk narutama-aligned.apk
python3 runtime/standalone/align_native_apk.py verify Narutama-Standalone-ARM64.apk
"$build_tools/zipalign" -c -P 16 4 Narutama-Standalone-ARM64.apk
python3 runtime/standalone/release_evidence.py --base-preview Narutama-Standalone-ARM64.apk \
  --build-tools "$build_tools" --output release-evidence
```

Review the [release evidence and redistribution checklist](docs/licenses/release-evidence.md) before distributing an APK.

---

## Configuring AI Coding Agents

- **Provider-native CLIs via in-app companion pack or local bundle (BYOA)**:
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
| [Architecture Blueprint (`architecture.md`)](architecture.md) | Architecture generations and design decisions |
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

Redistributions and derivative works must retain the copyright notice and the attribution statement in [`NOTICE`](NOTICE). Third-party libraries, bundled fonts, and standalone ARM64 runtime components retain their respective upstream licenses, and optional AI coding CLIs downloaded on-device or bundled locally remain governed by their respective upstream terms, as listed in [`docs/licenses/third-party-notices.md`](docs/licenses/third-party-notices.md).
