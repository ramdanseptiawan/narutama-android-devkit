#!/data/data/com.termux/files/usr/bin/bash
# Narutama Android DevKit — Audited No-Root Termux Bootstrap (v1.0)
# Usage: Review this file first, then run `bash bootstrap-termux.sh` inside Termux.
set -euo pipefail
umask 077

echo "=== Narutama Android DevKit Companion Bootstrap ==="
ARCH="$(uname -m)"
if [ "$ARCH" != "aarch64" ]; then
  echo "[ERROR] Unsupported host ABI '$ARCH'. Narutama Companion requires ARM64 (aarch64)." >&2
  exit 1
fi

NARUTAMA_HOME="$HOME/.narutama"
mkdir -p "$NARUTAMA_HOME"/{bin,state/pairing,state/jobs,state/manifests,sdk,tools,agents,cache/gradle,projects}
chmod 700 "$NARUTAMA_HOME" "$NARUTAMA_HOME/state"

echo "[1/3] Installing verified Termux toolchain packages (git, openjdk-17, aapt2, golang, openssl-tool)..."
pkg update -y
pkg install -y git openjdk-17 aapt2 golang openssl-tool

echo "[2/3] Verifying executable toolchain health probes..."
java -version
aapt2 version
git --version

TERMUX_PROPS="$HOME/.termux/termux.properties"
mkdir -p "$HOME/.termux"
if ! grep -q "^allow-external-apps=true" "$TERMUX_PROPS" 2>/dev/null; then
  echo ""
  echo "[ACTION REQUIRED] To allow Narutama APK to launch devkit-launch via RUN_COMMAND:"
  echo "  Enable 'allow-external-apps=true' in $TERMUX_PROPS and run 'termux-reload-settings'."
  echo "  Note: Only grant com.termux.permission.RUN_COMMAND to trusted companion apps."
fi

echo "[3/3] Bootstrap complete. Canonical workspace directory: $NARUTAMA_HOME/projects"
