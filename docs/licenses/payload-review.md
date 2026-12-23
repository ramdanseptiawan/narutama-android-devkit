# Runtime distribution review

## Decision

Keep the base preview local while redistribution is under review. The Apache license in the repository covers Narutama's original code. Each bundled component needs its own provenance and rights review. Follow the [release checklist](release-evidence.md) before publishing any binary.

| Input | Evidence | Status |
| --- | --- | --- |
| Historical `runtime-payload-v1` | Local archive SHA-256 matches the [release checksum](https://github.com/ramdanseptiawan/narutama-android-devkit/releases/tag/runtime-payload-v1). Native mappings include Antigravity, Claude and Codex. | Legacy asset retained with a warning. Excluded from automatic downloads. |
| Local base preview | The 216 file digests listed in its manifest matched the local inputs. The nested archive and native library names were checked for known agent paths. | Developer testing only. |
| Final signed distribution | Still needs a package inventory tied to the actual APK, upstream licenses, source obligations, signing identity and physical device results. | Pending. |

## Identifiers

- Historical ZIP SHA-256 `b0a117484a51a2e4401528fe158149eaa9f3451a0d7f0a40b72f8a0e2b576f1e`
- Local base payload version `60d2a0c27a9f8ba588973506fe6c63d730d38701be513afce452be1fa1232b5c`
- Local inner payload ZIP SHA-256 `d0df82b3ff71666c52010ee8a78f4b7d47c4c2cdf9b4cd746f565fb2d21331b0`

## Outstanding component review

| Local contents | Evidence still needed |
| --- | --- |
| Termux JDK 17.0.21.1 and 21.0.13.1 | Match upstream builds to source, patches and notices. |
| Android SDK platform 36 revision 2 and build tools | Establish origin and distribution permissions for each component, including ARM64 replacements. |
| Gradle 9.1.0 and Maven cache with 643 files including 308 POMs | Map coordinates to artifacts, origins and licenses. POM counts do not equal package counts. |
| Git, Python, native executables and shared libraries | Record versions, source archives, patches and applicable source distribution obligations. |
| Optional CLI tools | Keep separate from the base preview. Review individual provider terms before redistributing any binary. |

See [third-party notices](third-party-notices.md) for the initial inventory. File checksums alone cannot resolve these questions.
