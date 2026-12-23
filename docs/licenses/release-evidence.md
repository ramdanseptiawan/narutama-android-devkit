# Standalone APK release evidence

Build and sign the APK using the [release instructions](../../README.md#4-16-kb-elf-page-alignment--signing-android-1516-ready). Then run `runtime/standalone/release_evidence.py --base-preview` against the final APK. It checks ELF and ZIP alignment for ARM64 native libraries, verifies the APK signature with Android Build Tools, and emits `SHA256SUMS` plus an SPDX 2.3 file inventory. The inventory includes files in the embedded runtime archive as well as the native libraries in the APK. License fields use `NOASSERTION` until reviewed. Newly packaged payloads also include `assets/narutama-embedded/manifest.json` with SHA-256 digests for package inputs and component groups.

For a base preview, use the following command. The extra check rejects known bundled AI CLI paths in the final APK and nested payload. It cannot establish permission to redistribute the remaining components. See the [payload review](payload-review.md).

```sh
python3 runtime/standalone/release_evidence.py --base-preview /path/to/signed.apk \
  --build-tools "$ANDROID_HOME/build-tools/36.0.0" --output /path/to/new-evidence
```

Before making a public release, record the following for the exact APK and runtime payload:

- Component name, resolved version, upstream source URL and commit or upstream artifact identifier. Cover app dependencies merged into DEX, native shared-library dependencies, the JDK, Gradle, Android SDK and build tools, bundled Maven artifacts, optional agent CLIs, and redistributed userland tools.
- Upstream SHA-256, the upstream signing identity and signature verification result where available, plus the packaging recipe or modifications that produced the distributed bytes. A matching digest verifies a known input. Retain the record establishing where that digest came from.
- Applicable license, notices and redistribution terms for the exact version. Include corresponding source, patches, or a source offer wherever the terms require them. Use [Third-Party Notices](third-party-notices.md) as the starting inventory and resolve unknown redistribution terms before including that component.
- Reviewed package-level SBOM and provenance record, alongside the generated file inventory. Publish checksums for both the final APK and any separately distributed payload ZIP.
- Device smoke evidence and the APK signing certificate fingerprint from the verification command. Record the git tag and packaging inputs so another maintainer can reconstruct the unsigned artifact, including the base payload and optional toolchain inputs.

Run the evidence tool again after repackaging or signing changes. Verify the published APK bytes against the recorded checksum.

## Developer Preview release procedure

1. Review the existing `runtime-payload-v1` download and the proposed preview payload as separate artifacts. Keep each checksum and inventory with its review. Confirm what can ship, including the exact SDK, build tools, JDK, native libraries, and Maven inputs. Record the distribution decision for the existing asset. Publish a new versioned payload if its contents must change, and update the pinned URL and digest together.
2. To prepare a local candidate without the optional provider-native AI CLIs from an existing payload, run the command below. It refreshes the payload version and manifest. Review the remaining components before distribution.

   ```sh
   python3 runtime/standalone/strip_agent_clis.py \
     --base /path/to/local-payload --output /path/to/preview-payload
   ```

3. Use the [unsigned release build and signing instructions](../../README.md#4-16-kb-elf-page-alignment--signing-android-1516-ready). Keep the release key under the maintainer's control and record its certificate fingerprint. Configure public GitHub and GitLab client IDs at build time if browser sign-in will be advertised.
4. Install the signed preview on a clean device or emulator. Create, edit, build, install, and open each template independently. If claiming a first build without a network, use a clean install and disconnect before the first launch for each template. Check a device with 4 KiB pages and one with 16 KiB pages. Record the APK digest, payload version, and device results. Repeat the [ARM64 smoke suite](../compatibility/device-validation.md) with the same payload for the automated PTY, Gradle, and cancellation checks.
5. Create a GitHub prerelease from the reviewed commit. Include device results, known limitations, installation instructions, the APK, SHA-256 checksums, and the reviewed component inventory. Download the uploaded APK and compare its digest with the signed candidate before announcing availability.
