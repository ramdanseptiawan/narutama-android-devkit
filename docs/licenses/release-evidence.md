# Standalone APK release evidence

Build and sign the APK using the [release instructions](../../README.md#4-16-kb-elf-page-alignment--signing-android-1516-ready). Then run `runtime/standalone/release_evidence.py` against the final APK. It checks ELF and ZIP alignment for ARM64 native libraries, verifies the APK signature with Android Build Tools, and emits `SHA256SUMS` plus an SPDX 2.3 file inventory. The inventory includes files in the embedded runtime archive as well as the native libraries in the APK. License fields use `NOASSERTION` until reviewed. Newly packaged payloads also include `assets/narutama-embedded/manifest.json` with SHA-256 digests for package inputs and component groups.

Before making a public release, record the following for the exact APK and runtime payload:

- Component name, resolved version, upstream source URL and commit or upstream artifact identifier. Cover app dependencies merged into DEX, native shared-library dependencies, the JDK, Gradle, Android SDK and build tools, bundled Maven artifacts, optional agent CLIs, and redistributed userland tools.
- Upstream SHA-256, the upstream signing identity and signature verification result where available, plus the packaging recipe or modifications that produced the distributed bytes. A matching digest verifies a known input. Retain the record establishing where that digest came from.
- Applicable license, notices and redistribution terms for the exact version. Include corresponding source, patches, or a source offer wherever the terms require them. Use [Third-Party Notices](third-party-notices.md) as the starting inventory and resolve unknown redistribution terms before including that component.
- Reviewed package-level SBOM and provenance record, alongside the generated file inventory. Publish checksums for both the final APK and any separately distributed payload ZIP.
- Device smoke evidence and the APK signing certificate fingerprint from the verification command. Record the git tag and packaging inputs so another maintainer can reconstruct the unsigned artifact, including the base payload and optional toolchain inputs.

Run the evidence tool again after repackaging or signing changes. Verify the published APK bytes against the recorded checksum.
