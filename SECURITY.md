# Security reporting

Report suspected security problems affecting the current preview privately. Use **Report a vulnerability** in [GitHub Security](https://github.com/ramdanseptiawan/narutama-android-devkit/security) when available. If unavailable, open an issue titled “Private contact requested” and ask the maintainer to arrange a private channel. Leave all technical details out of that issue.

In private, include the commit or APK checksum, Android version, relevant trust settings, expected behavior, observed impact and minimal reproduction using disposable data. Remove tokens, keys, account details and private repository contents. Rotate any exposed credentials.

## Running projects

Gradle plugins, wrappers, Git, shells and agent tools share the app's Android identity. Execution can expose files belonging to other workspaces. Keep unfamiliar imports read-only. Use a separate test environment and disposable signing keys when evaluating projects. Review what you share with remote AI providers.

See the [threat model](docs/security/threat-model-and-trust.md) and [release review](docs/licenses/release-evidence.md). Historical runtime archives have separate review status from the source tree.
