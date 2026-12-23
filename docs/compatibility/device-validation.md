# ARM64 device validation

Run on a dedicated ARM64 Android test device. Use a pinned checkout, JDK 17, Python 3.11 or newer, SDK Build Tools 36.0.0, a standalone payload seeded with both debug and release dependencies, and an authorized USB ADB connection. If the base payload lacks release lint dependencies, re-seed the same payload configured for the DevKit build using the [offline Maven instructions](../../README.md#2-custom-arm64-payload--offline-first-maven-seeding) and set `ORG_GRADLE_PROJECT_narutamaEmbeddedPayload` to the seeded directory. The smoke suite installs the DevKit and instrumentation under the separate `id.narutama.devkit.standalone.validation` application ID for the active Android user. It installs, opens and uninstalls two generated fixture apps. It also signs a release APK and AAB with a disposable key, verifies both signatures, and installs and opens the signed APK.

```sh
adb devices -l
runtime/device/arm64-smoke.sh DEVICE_SERIAL /tmp/narutama-arm64-report 2
```

The instrumentation creates a fresh Gradle home, checks the native PTY shell, and builds Java/XML and Compose fixtures in Strict Offline mode. For each fixture it records the first build, repeated warm builds and a source change followed by an incremental build. Compose shares the cache populated by Java and is labeled as a new project. The test also cancels a fixture task after Gradle logs that it has started, waits for the Gradle process to exit, and rebuilds the same project. The runner retains timings, job status, APK signature and installation results, device snapshots before and after the suite, and RSS process samples taken about every three seconds. RSS includes shared pages and the sampling interval can miss short-lived peaks. Follow the command with a repeat run from a new report directory to compare behavior across clean caches.

CI compiles the instrumentation with the JVM and lint checks. The manually dispatched **ARM64 Device Smoke** workflow runs on a dedicated self-hosted runner with label `narutama-arm64-device` and repository variable `NARUTAMA_TEST_DEVICE_SERIAL`. Configure the runner with the same SDK, JDK and pinned payload. Connect only a test device and run on `main`. Report files are uploaded even when the run fails.

## Independent first builds

Select `cold_offline` in the manual device workflow or run the command below. Use a dedicated ARM64 test device with a single Android user. Remove any wired network, enable airplane mode and disable Wi-Fi before starting. Set `ANDROID_HOME` and put `adb` on your path. Use a fresh report directory.

```sh
export ORG_GRADLE_PROJECT_narutamaEmbeddedPayload=/absolute/path/to/seeded-payload
runtime/device/cold-offline.sh DEVICE_SERIAL /tmp/narutama-first-build
```

The script refuses to replace existing validation packages. For each template it installs a fresh validation app and test APK, runs one Strict Offline debug build, verifies the generated signature, installs and launches the fixture, then removes the test packages. The second template gets a separate app data directory and Gradle cache. Reports include APK digests, device details, individual CSV timings and Android launch results. Build time excludes runtime extraction, project creation and installation. A successful activity launch does not confirm the rendered UI or the public signing key.

## Benchmark protocol

- Start with a Galaxy S23 Ultra. Repeat on an Android phone with 6 GB RAM and a device whose recorded page size is 16,384 bytes. On the Lenovo AMD A8 and a modern laptop, use the same fixture commits and matching Gradle, AGP, JDK and SDK versions to establish desktop baselines.
- Run Java/XML and Compose, then add pinned Room/KSP, Retrofit, multi-module and R8 release fixtures. Use the same heap cap, worker count and Gradle daemon setting on comparable runs. Record settings alongside APK and payload SHA-256 digests.
- Use an empty Gradle home for a cold build. Measure warm runs with the same sources and caches, and make a documented source edit for the incremental run. Repeat with the network disconnected over USB ADB to prove offline operation independently of Gradle's `--offline` flag.
- Report elapsed seconds per run and the median, build successes over attempts, offline successes over attempts, peak memory of the app and runtime children in MiB, battery delta in percentage points, temperature in °C, installed app and extracted runtime size in MiB, and remaining process count. Retain raw samples. Before/after snapshots are useful for cleanup checks. Use Perfetto or regularly sampled process memory to measure peaks.
- Run repeated builds and test cancellation during compilation, immediate rebuild after cancellation, and force-stop followed by app restart. Inspect for leftover Java or AAPT2 processes and verify the next offline build. Test release APK signing and installation and AAB verification with a disposable test key.
- Record APK and toolchain digests, fixture revision, model, Android build, page size, RAM, ambient conditions, charge state, and application settings. Publish measurements only from actual runs and review the raw reports before sharing them.

The managed Gradle client has a 30-minute limit across the offline pass and optional online retry. This limit covers the Gradle process started by DevKit. Detached descendants and deliberately enabled Gradle daemons require separate validation.


## Emulator validation on 17 December 2026

An ARM64 Android 15 emulator with 16 KiB pages and approximately 6 GiB of RAM passed the native PTY check, six Strict Offline debug builds, and two Strict Offline signed release builds. Java/XML took 70.3 seconds cold, 13.7 seconds warm, and 26.7 seconds after a source edit. Compose took 121.6 seconds for the first build in its new workspace, 23.6 seconds warm, and 27.4 seconds after a source edit. Both debug APKs and the signed release APK installed and opened. The signed AAB passed host-side and in-app signature verification using a disposable test key.

The successful run used the existing verified local payload with 72 additional Maven artifacts for release lint. Payload version `0611b5fb8cae7115fb7c644c71077e4ae2b4f9b7c2d9c846dd79646759681282`. The physical-device benchmark matrix and stress measurements remain pending.

## Galaxy S23 Ultra validation on 17 December 2026

The SM-S918B physical device with 4 KiB pages ran the same seeded payload as the emulator validation. All eleven Strict Offline builds succeeded, and the intentional cancellation reached `CANCELLED` with the active Gradle process gone. The subsequent build completed in 23.0 seconds. The two debug APKs and the signed release APK installed and opened. The signed AAB passed verification with the disposable test key.

| Fixture | First build | Warm runs | Incremental |
|---|---:|---:|---:|
| Java/XML | 121.0 s with a fresh Gradle home | 29.4 s, 26.6 s | 26.7 s |
| Compose | 182.0 s in a new project with the shared cache | 34.8 s, 33.4 s | 54.8 s |

Java release signing completed in 46.4 seconds for the APK and 46.2 seconds for the AAB, including the build. Peak sampled combined RSS for the app and its same-UID processes was 2,135 MiB across 224 samples. The extracted runtime used 1,188,959 KiB on disk. Battery temperature rose from 37.7 °C to 40.2 °C while the phone was powered, so this run does not establish battery consumption per build.

## Independent offline builds on 23 December 2026

An ARM64 Android 15 emulator configured with 6 GB RAM (6,149,216 KiB reported) and 16 KiB pages ran a local developer build. Airplane mode was enabled, Wi-Fi and mobile data were disabled. Each template started with a new validation app installation, an empty Gradle home and the same [pre-seeded runtime](../licenses/payload-review.md). The test verified each output with `apksigner`, installed it and launched MainActivity.

| Fixture | First debug build | Android cold launch | Activity status |
| --- | ---: | ---: | --- |
| Java/XML | 116.680 s | 2.571 s | OK |
| Kotlin/Compose | 110.414 s | 5.608 s | OK |

These are single observations. Build timings exclude extracting the runtime, installing the app and launching the activity. The validation APK was built during development before the editor revision memory optimization. This run does not establish performance on a physical 6 GB phone or validate the final signed release.

<details>
<summary>Test identity and SHA-256 digests</summary>

Device fingerprint `google/sdk_gphone16k_arm64/emu64a16k:15/AE3A.240806.041/12890756:user/dev-keys`

| Artifact | SHA-256 |
| --- | --- |
| Validation APK | `275bb26ee331ad451be3ec7609609dc6ed11d2ce1dd3b6e03957da915351fac3` |
| Instrumentation APK | `b232b1bad8f6e50130b16f9eddb46d61493a8a4e438aa10208bedc7703cd8d18` |
| Java/XML output | `16d5e747b52d6c42948f7889a42e2bb40d318f7e78bef0445923beec78e19442` |
| Compose output | `bf073ca9e99b07068b06e344c2a22f09f05acb94fc32d3623e08b3ddc041db23` |

The file-level SPDX inventory for the validation APK recorded 13,993 entries including nested payload files. The base preview check found no known provider CLI paths.

</details>
