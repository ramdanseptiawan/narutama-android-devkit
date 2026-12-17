# Developer Preview milestones

| Milestone | Exit evidence |
|---|---|
| v0.1 Runtime stabilization | ARM64 local builds, PTY, Strict Offline, repeated builds and cancellation verified across reference devices. Interrupted jobs recover on app restart and leave the next build usable. |
| v0.2 Release engineering | Signed APK install and signed AAB verification on reference hardware. Rebuildable tagged APK and payload, reviewed component SBOM and redistribution records, and reproducible device evidence. |
| v0.3 Developer experience | Kotlin LSP diagnostics, completions and navigation validated against reference projects and under memory pressure. Versioned toolchain resolution and rollback preserve project pins. |
| v0.4 Agent workflows | Checkpoints, explicit approval of sensitive operations, and diff review validated across supported providers. Profile capture covers CPU, memory, temperature, storage, and Gradle child processes. |
| v1.0 Production release | Verified compatibility profiles, published device benchmarks, redistribution evidence, and an independent security review. |

The [compatibility matrix](support-matrix.md) tracks the evidence that exists today. The current [threat model](../security/threat-model-and-trust.md) describes the shared UID and what a separate-UID runtime must prove.

## Versioned toolchain packages

The packager, Maven seeder, and agent bundler generate `assets/narutama-embedded/manifest.json` with the payload version, ABI, archive and native-file SHA-256 digests, and content digests for component groups. A Maven-only update leaves the JDK group digest intact. Record the upstream version, minimum API level, supported page sizes, and source URL or commit during release review. Use the existing `registry/registry-v1.json` profiles for JDK, Gradle, AGP, and SDK compatibility. Resolve project pins before switching the active payload, and keep the previous verified payload until the new combination has passed its runtime probes.

Package native executables through the existing APK native-library mechanism. Gradle distributions and SDK data can evolve separately where their launcher and executable dependencies permit it. Introduce component-level switching after resolving native compatibility, cache separation, offline fallback, and rollback on the reference devices.
