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


## 3. Standalone execution and signing

- The standalone backend requires execution trust for workspace writes, project Git commands after import, Gradle builds, shells and agent terminals. Read-only workspaces show an empty Git diff and a read-only status. Revoking trust requests cancellation of the project build and stops its managed terminal sessions. Revocation cannot undo previous actions or guarantee termination of detached processes. The editor skips symbolic links in file listings and searches. These checks do not isolate processes that share the app UID. Managed Gradle, Git, and runtime probes pass explicit toolchain environment variables and a small set of inherited Android runtime paths. This reduces accidental credential inheritance. Processes with the app UID retain the access described above.
- Keep production signing keys outside project directories and agent workspaces. App-managed signing runs after Gradle, passes passwords only to the signer, and stages the key temporarily in app-private storage. Narutama removes the file when signing ends and checks for leftover signing files during runtime initialization. A signed APK or AAB is published to the artifact list only after verification.
- Project-configured Gradle signing gives the build scripts access to any signing inputs you configure. Use a trusted build and keep production keys on a dedicated signing machine when a workspace or running agent cannot be trusted with those keys.

## 4. Runtime isolation investigation

A service with `android:isolatedProcess="true"` has a separate UID and communicates through the Service API. A prototype must prove that it can start the packaged executables, consume explicitly brokered inputs, and produce APKs without broad filesystem grants. Directly reusing the current private workspaces, caches, and network configuration would require a new storage and transport design. [Android service manifest reference](https://developer.android.com/guide/topics/manifest/service-element)

A separately installed runtime companion could own the projects and build caches under its own UID. Use authenticated Binder calls and narrowly scoped input/output transfers. Keep credential storage and signing in the host. Test cold and offline builds, cancellation, migration, and Android 12 through the target OS range before choosing a boundary. A companion isolates host credentials from the runtime UID only if IPC and file access enforce that boundary. Workspaces inside one companion still share its UID.
