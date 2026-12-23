# Contributing to Narutama

Start with the [quick start](README.md#quick-start). JDK 17, Android SDK 36 and Python 3.12 cover the standard checks. You can work on the editor, build diagnostics and most UI code without packaging an ARM64 runtime.

## Small first contributions

| Area | Task | How to check it |
| --- | --- | --- |
| Build diagnostics | Add a real, redacted Kotlin compiler diagnostic to the location parser tests. | Run `./gradlew :core:common:test` and verify the path, line and column. |
| Editor | Cover symbol search in a mixed Java and Kotlin project. | Run `./gradlew :core:editor:testDebugUnitTest`. |
| Device testing | Try one template on a physical 6 GB ARM64 phone. | Follow the [device protocol](docs/compatibility/device-validation.md) and report the payload version, page size and first build result. |

Check open issues before starting larger changes. Describe the user-visible problem, proposed scope and how you will test it. For sensitive reports use the [security policy](SECURITY.md).

## Pull requests

1. Fork the repository and branch from the latest `main`. Keep changes focused on one problem.
2. Add a regression test where practical. Run the [CI commands](README.md#code-quality--verification) and list any checks you could not run.
3. Include before and after screenshots for UI changes. Label emulator results separately from physical device results.
4. Review the diff for credentials, personal paths, signing files, caches and proprietary binaries. Keep payloads outside Git. Document new dependencies and their licenses.
5. Submit a pull request describing the behavior and remaining limitations.

Contributed code follows the project's [Apache 2.0 license](LICENSE). Respect the [community guidelines](CODE_OF_CONDUCT.md).
