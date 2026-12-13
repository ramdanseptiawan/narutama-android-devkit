# Narutama DevKit — PTY WebSocket Frame Protocol (v1)

## 1. Overview

Endpoint: `wss://127.0.0.1:<port>/v1/terminals/{sessionId}/stream`

Required Headers on Upgrade:
- `Authorization: Bearer <keystore-backed-client-token>`
- `X-Narutama-Protocol: 1`

Browser `Origin` headers are rejected (`403 Forbidden`) to prevent cross-site WebSocket hijacking from local mobile browsers.

## 2. Control Frames (WebSocket Text Frames, UTF-8 JSON)

### Client → Server

1. **`hello`** (sent immediately upon connect/reconnect):
   ```json
   {"type": "hello", "protocol": 1, "sessionId": "term-01", "afterSeq": 123, "cols": 100, "rows": 32}
   ```
2. **`resize`** (propagated via `TIOCSWINSZ` + `SIGWINCH` to foreground process group):
   ```json
   {"type": "resize", "cols": 112, "rows": 36}
   ```
3. **`ack`** (flow-control / replay ring consumption acknowledgement):
   ```json
   {"type": "ack", "seq": 450}
   ```

### Server → Client

1. **`ready`**:
   ```json
   {"type": "ready", "protocol": 1, "sessionId": "term-01", "agentId": "codex", "pid": 18422, "currentSeq": 124}
   ```
2. **`snapshot-required`** (emitted when client `afterSeq` falls behind the 4 MiB bounded replay ring):
   ```json
   {"type": "snapshot-required", "oldestAvailableSeq": 210, "currentSeq": 520}
   ```
3. **`exit`**:
   ```json
   {"type": "exit", "exitCode": 0, "signal": null}
   ```
4. **`error`**:
   ```json
   {"type": "error", "code": "READ_ONLY_OBSERVER", "message": "Another writable client is attached", "recoverable": true}
   ```

## 3. Binary Data Frames (WebSocket Binary Frames)

Binary frames carry raw PTY bytes without line buffering or JSON escaping so UTF-8 multi-byte sequences split across reads and full-screen TUI alternate-screen escapes (`\x1b[?1049h`) remain intact.

| Direction | Byte 0 (Frame Tag) | Bytes 1..8 | Bytes 9..N |
|---|---|---|---|
| **Client → Server (stdin)** | `0x00` (`STDIN_DATA`) | Reserved (`0x00` × 8) or client seq | Raw input bytes (e.g., `0x03` for `Ctrl+C`, `0x1b` for `Esc`, bracketed paste `\x1b[200~...\x1b[201~`) |
| **Server → Client (stdout/pty)** | `0x01` (`PTY_OUTPUT`) | Unsigned 64-bit Big-Endian monotonic `seq` | Raw PTY output bytes (`<= 16384` bytes per frame) |

## 4. Security & Terminal Escape Sanitization

- **OSC 52 Clipboard Writes (`\x1b]52;...`)**: Strictly stripped/ignored by the client VT parser so untrusted agent output or `cat` of malicious repository files cannot silently read or overwrite the Android system clipboard.
- **OSC 8 Hyperlinks (`\x1b]8;;url\x07`)**: Only `https://` URLs are surfaced, and opening requires an explicit user confirmation tap.
- **Disconnect vs Stop**: Closing the WebSocket transitions client status to `Disconnected` while runtime session becomes `Detached` (process stays alive for rotation/reconnect). Terminating the process requires `POST /v1/terminals/{id}/stop`.
