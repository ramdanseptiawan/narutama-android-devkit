#!/data/data/com.termux/files/usr/bin/bash
# Narutama Android DevKit — Full ARM64 SDK, Build-Tools & AI CLI Provisioner
# Run inside Termux (recommended: Official GitHub/F-Droid Termux using packages-cf.termux.dev)
set -euo pipefail

NARUTAMA_HOME="$HOME/.narutama"
SDK_ROOT="$NARUTAMA_HOME/sdk"
mkdir -p "$SDK_ROOT/cmdline-tools" "$NARUTAMA_HOME/cache"

echo "=== [1/3] Installing Native ARM64 JDK, Gradle, AAPT2 & Node.js LTS ==="
pkg update -y
pkg install -y git unzip curl aapt2 gradle nodejs-lts
pkg install -y openjdk-17 || pkg install -y openjdk-21

echo "=== [2/3] Installing Android SDK 37.2 and the API 35 compatibility platform ==="
CMDLINE_ZIP="$NARUTAMA_HOME/cache/commandlinetools-linux.zip"
if [ ! -x "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" ]; then
  # Keep the Java-based SDK Manager available on Termux ARM64.
  curl -fL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o "$CMDLINE_ZIP"
  rm -rf "$SDK_ROOT/cmdline-tools/latest" "$SDK_ROOT/cmdline-tools/cmdline-tools"
  unzip -q "$CMDLINE_ZIP" -d "$SDK_ROOT/cmdline-tools"
  mv "$SDK_ROOT/cmdline-tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"
fi

export ANDROID_HOME="$SDK_ROOT"
export ANDROID_SDK_ROOT="$SDK_ROOT"
yes | "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_ROOT" --licenses >/dev/null || true
"$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK_ROOT" \
  "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" \
  "platforms;android-35" "build-tools;35.0.0"

echo "=== [3/3] AI Coding CLI Installation Commands (BYOA/BYOK) ==="
echo "Run whichever official/audited AI CLI you wish to install:"
echo "  • Claude Code : npm install -g @anthropic-ai/claude-code"
echo "  • Codex CLI   : npm install -g @openai/codex"
echo "  • OpenCode    : npm install -g opencode-ai"
echo "  • Antigravity : Experimental community musl shim (see prd.md §16: github.com/Aarstad/agy-termux-musl)"
echo ""
echo "[READY] Restart devkitd or tap Run Debug inside Narutama DevKit!"
