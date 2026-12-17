# Developer Preview Compatibility Policy & Support Matrix

Narutama follows an **Honest Compatibility Policy**: capabilities are labeled `Verified`, `Candidate`, `Experimental`, `Untested`, or `Unavailable` based on actual runtime verification—never marketing assumptions.

| Component / Capability | Profile / Pin | Status | Notes |
|---|---|---|---|
| DevKit Host APK | `minSdk 31`, `targetSdk 36` | **Verified (Compile & JVM Gate)** | Adaptive Compose UI for Phone, Tablet, Foldable & Samsung DeX (16 KB page-aligned native libs) |
| Primary Standalone Profile | `agp90-api36-arm64` | **Candidate** | Bundled JDK 17 · Gradle 9.1.0 · AGP 9.0.1 · SDK 36 · ARM64 AAPT2 override · Pre-seeded offline Maven cache |
| Legacy Project Profile | `agp87-api35-arm64` | **Candidate** | JDK 17 · Gradle 8.9 · AGP 8.7.3 · SDK 35 · ARM64 AAPT2 override |
| Secondary Project Profile | `agp87-jdk21-arm64` | **Experimental** | JDK 21 · Gradle 8.10.2 · AGP 8.7.3 |
| Bundled POSIX Shell (`bash`) | Standalone runtime | **Candidate** | Local PTY shell |
| Google Antigravity CLI (`agy`) | `agy-arm64-compat` | **Experimental** | Provider-native Google login (BYOA), no root |
| OpenAI Codex CLI (`codex`) | `codex-native-arm64` | **Candidate** | Audited ARM64 port, BYOA/BYOK, no Linux Landlock on Android |
| Anthropic Claude Code (`claude`) | `claude-code-termux` | **Experimental** | Native Node/loader or optional PRoot fallback |
| OpenCode (`opencode`) | `opencode-multi-provider` | **Candidate (P1)** | Direct TLS to user-selected provider |
| Standalone Embedded Runtime | ARM64 APK with embedded payload | **Candidate** | Runs the Kotlin backend in the app process. Build, shell and CLI child processes share the app UID. |

The standalone generator uses the primary profile for new Compose and Java/XML projects. Their historical template IDs stay stable. A project's existing Gradle files determine its build requirements.


Promote a runtime profile to **Verified** after retaining the APK or payload digest, Android build fingerprint, ABI, page size, fixture revision, and passing [ARM64 device evidence](device-validation.md). Track each tested combination and date. Keep 4 KiB and 16 KiB device results separate.


The primary profile passed the [device smoke suite](device-validation.md) on a Galaxy S23 Ultra with 4 KiB pages and an Android 15 ARM64 emulator with 16 KiB pages using the recorded, release-seeded payload. These runs cover the Java/XML and Compose fixtures, PTY, and signed APK/AAB generation. The physical run also covers cancellation and rebuilding.
