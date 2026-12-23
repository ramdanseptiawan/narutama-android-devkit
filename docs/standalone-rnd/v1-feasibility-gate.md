# V1.0 Standalone Runtime R&D Feasibility Gate Report

> Historical assessment. The current APK packages and starts an embedded runtime for Standalone builds. See the [current build instructions](../../README.md#building-the-standalone-apk).

Per `prd.md` §6 (`V1.0 R&D`) and `architecture.md` §19:
> *"Exit gate: Eksekusi sah pada target SDK modern, lisensi dan distribusi lulus; jika gagal tetap companion."*

## Gate Findings

1. **OS Technical Gate (`targetSdk = 36`, Android 10+ W^X SELinux Policy) — NO-GO for Downloaded Binaries**:
   - On Android 10+ for apps targeting API 29+, SELinux prevents `execve()` on any binary downloaded into writable app-private storage (`Context.getFilesDir()`).
   - Per **ADR-010**, Narutama refuses to lower `targetSdk` to API 28 or require root/SELinux bypasses.
   - Packaging fixed JNI `.so` helpers inside `nativeLibraryDir` at install time is technically permitted, but cannot support user-updatable JDK 17/21 distributions, Android SDK build-tools, Gradle wrappers, and fast-moving third-party AI CLIs (`codex`, `claude`, `agy`).

2. **Legal & Distribution Policy Gate — NO-GO for Bundling**:
   - Termux runtime packages and core scripts carry **GPLv3** obligations, while proprietary AI CLIs prohibit unauthorized binary redistribution inside third-party APKs.
   - Google Play Device and Network Abuse policy prohibits downloading executable native binaries on demand.

## Architectural Decision for v1.0 Release

Narutama v1.0 ships with the **Independent Companion Architecture** (`Narutama APK` + user-installed `Termux` paired over loopback pinned TLS 1.3, plus the built-in `Interactive Local Sandbox` for zero-setup exploration), accompanied by an in-app live **V1.0 Standalone Runtime R&D Gate Inspector** on the Home Dashboard.
