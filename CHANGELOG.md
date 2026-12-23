# Changelog

## Unreleased · Developer Preview

- APK builds now use an explicit local ARM64 payload or the repository's `.gradle/narutama-local-payload` directory. The old download URL and SHA-256 override properties no longer trigger downloads. Follow the [local build instructions](README.md#building-the-standalone-apk).
- Project trust review explains access to other workspaces.
- Independent offline test runs for Java/XML and Compose can start with separate app installations.
- Workspace dialogs, run target selection and template generation live in separate Kotlin files.

## 0.1.0-preview.1 · Source baseline

The source includes an ARM64 IDE, a PTY terminal, Git and optional AI integrations. See the [support matrix](docs/compatibility/support-matrix.md) for limitations. The installable public preview is pending review.
