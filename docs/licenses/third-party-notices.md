# Third-Party Open-Source Notices

## Application & Clean-Room Core
- **Narutama Android DevKit, Clean-Room VT100/ANSI Terminal Buffer & Code Editor** — Original implementation in this repository, licensed under **Apache License 2.0**.
- **AndroidX Jetpack Compose, Material 3, Material Icons Extended, Adaptive Navigation Suite, Navigation 3, WindowManager, Activity Compose, Core SplashScreen, Lifecycle, DataStore, Core KTX** — Copyright The Android Open Source Project, licensed under **Apache License 2.0**.
- **Kotlin Standard Library, Coroutines & Serialization** — Copyright JetBrains s.r.o., licensed under **Apache License 2.0**.
- **OkHttp** — Copyright Square, Inc., licensed under **Apache License 2.0**.
- **XZ for Java (`org.tukaani:xz` 1.10)** — Licensed under the **BSD Zero Clause License (0BSD)**; used to decompress upstream `glibc` `.deb` archives during on-device companion APK builds.
- **Sora Editor (`io.github.rosemoe:editor`)** — Copyright Rosemoe, licensed under **GNU Lesser General Public License v2.1 (LGPL-2.1)**.

## Bundled Typography ([SIL OFL 1.1](../../core/designsystem/src/main/assets/licenses/fonts-OFL.txt))
- **Plus Jakarta Sans** — Copyright 2020 The Plus Jakarta Sans Project Authors, licensed under **SIL Open Font License 1.1 (OFL-1.1)**.
- **JetBrains Mono** — Copyright 2020 The JetBrains Mono Project Authors, licensed under **SIL Open Font License 1.1 (OFL-1.1)**.

## Standalone ARM64 Runtime & CLI Userland
- **OpenJDK 17 (ARM64 Bionic build)** — Licensed under **GPLv2 with the Classpath Exception (GPLv2+CPE)**.
- **Gradle Build Tool** — Licensed under **Apache License 2.0**.
- **Git & OpenSSL** — Git licensed under **GPLv2**; OpenSSL licensed under **Apache License 2.0**.
- **GNU Bash** — Licensed under **GPLv3** (distributed as standalone executable in `nativeLibraryDir` with upstream source provenance).
- **GNU C Library (`glibc 2.44` loader for Linux ARM64 CLIs)** — Licensed under **LGPLv2.1+**.
- **Optional Bundled AI Agent Userland (`rg` ripgrep, `fd`, `jq`, `patch`, `diff`, `curl`, `openssh`)** — `ripgrep` (MIT / Unlicense), `fd` (MIT / Apache-2.0), `jq` (MIT), `curl` (MIT-derivative), `OpenSSH` (BSD), `GNU patch/diffutils` (GPLv3).
- **SQLite JDBC ARM64 (`libsqlitejdbc.so`)** — Bundled with upstream `sqlite-jdbc-LICENSE` (Apache License 2.0).
- **Android SDK 36 & Build Tools (`android.jar`, ARM64 `aapt2`)** — AOSP components are licensed under **Apache License 2.0**; Google-distributed SDK packages are governed by the **Android Software Development Kit License Agreement**. Verify upstream redistribution terms before publishing pre-bundled APK releases.

## Optional AI Coding CLIs (Not Covered by Apache-2.0)
Whether installed on-device via the in-app **Agents** tab (**Download & Install**, which fetches pinned binaries directly from upstream and packages a local companion APK `id.narutama.devkit.pack.<id>` without Narutama redistributing them) or pre-bundled locally via `runtime/standalone/bundle_agent_clis.py`, these binaries are **not** licensed under Apache-2.0 and remain subject to their respective upstream terms (`claude` and `agy` also fetch `glibc 2.44` from `termux-glibc`, licensed under **LGPLv2.1+**):
- **Google Antigravity CLI (`agy`)** — Subject to Google terms of service / upstream license (integrated via `wallentx/antigravity-cli-termux` packaging).
- **Anthropic Claude Code (`claude`)** — Proprietary binary; subject to Anthropic's commercial/consumer terms of service. Do not redistribute without authorization from Anthropic.
- **OpenAI Codex (`codex`)** — Subject to OpenAI's upstream license and terms (integrated via `wallentx/codex-termux` packaging).

## Test Dependencies (Not Shipped in Release APKs)
- **JUnit 4** — Licensed under **Eclipse Public License 1.0 (EPL-1.0)**.
- **AndroidX Test (`core`, `ext:junit`, `runner`, `espresso-core`)** — Licensed under **Apache License 2.0**.

> Before publishing a standalone APK or runtime payload publicly, complete the [Standalone APK Release Evidence Checklist](release-evidence.md) to verify source-offer obligations (for GPLv2/GPLv3/LGPLv2.1 components) and redistribution rights for every bundled artifact.
