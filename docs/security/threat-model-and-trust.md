# Security Threat Model, Trust Boundaries & Privacy Policy

## 1. Trust Boundaries

1. **Standalone Android App UID**:
   - The current standalone APK runs the Kotlin backend in the app process. Gradle, Git, shell, and agent CLI child processes share the Narutama app UID and can access files available to that UID. The execution trust gate controls whether Narutama starts these tools for a project. It does not create a per-project kernel sandbox.
2. **Legacy Android App UID vs. Termux Companion UID**:
   - Narutama APK runs in its own isolated Android application sandbox and stores bridge tokens encrypted via **Android Keystore (`AES/GCM/NoPadding`, 256-bit)**.
   - Termux (`com.termux`) owns canonical project files (`~/.narutama/projects/<uuid>`) and child processes (`gradle`, `git`, `agy`, `codex`, `claude`).
3. **Legacy Bridge Loopback IPC Boundary (`127.0.0.1`)**:
   - Other installed Android apps share the device network namespace and can probe localhost ports.
   - `devkitd` binds strictly to `127.0.0.1`, enforces TLS 1.3 with SHA-256 leaf certificate pinning, requires a single-use expiring pairing secret to enroll, rejects any HTTP/WS request carrying a browser `Origin` header (`403 Forbidden`), and requires a 256-bit `Bearer` token on every operation.
4. **Legacy Runtime UID**:
   - Processes spawned inside Termux share the Termux Linux UID. PRoot is a filesystem layout shim, **not** a kernel security sandbox. Users are explicitly warned before granting per-project execution trust (`SEC-01`) and advised never to store production signing keystores inside active AI agent workspaces.

## 2. Mitigated Adversarial Vectors

- **Path Traversal & Zip-Slip**: Blocked by `SafePathValidator` and `ArchiveSecurityValidator` (rejects `..`, NUL bytes, absolute paths, symlinks, >20,000 entries, >1 GiB uncompressed payloads, and >100:1 decompression bombs).
- **Command Injection**: Managed Gradle builds and Git operations use fixed allowlisted enums and `exec` argv arrays without shell concatenation.
- **Git Clone Exploitation**: Managed clone permits `https://` only, rejecting `ext::`, `file://`, leading-dash options, and embedded URL credentials.
- **Terminal Escape Injection**: Clean-room `VtAnsiTerminalBuffer` strips and counts `OSC 52` clipboard read/write escapes and warns before multiline shell pastes.
- **Secret Leakage**: `SecretRedactor` scrubs Bearer tokens, OpenAI/Anthropic/Google/GitHub keys, PEM keys, URL userinfo, and keystore password properties prior to log export or AI error forwarding.
