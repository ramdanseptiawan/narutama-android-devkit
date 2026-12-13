#!/data/data/com.termux/files/usr/bin/bash
# Narutama S23 Ultra full provisioning (GitHub Termux, packages-cf.termux.dev)
set -uo pipefail
umask 077

NARUTAMA_HOME="$HOME/.narutama"
PAIR_DIR="$NARUTAMA_HOME/state/pairing"
mkdir -p "$NARUTAMA_HOME/bin" "$PAIR_DIR" "$NARUTAMA_HOME/projects" "$HOME/.termux"
chmod 700 "$NARUTAMA_HOME" "$NARUTAMA_HOME/state" "$PAIR_DIR"

# Allow RUN_COMMAND from Narutama APK
if ! grep -q "^allow-external-apps=true" "$HOME/.termux/termux.properties" 2>/dev/null; then
  echo "allow-external-apps=true" >> "$HOME/.termux/termux.properties"
  termux-reload-settings 2>/dev/null || true
fi

echo "[1/4] Installing core toolchain (python openssl git jdk gradle aapt2 nodejs)..."
yes | pkg update -y -o Dpkg::Options::="--force-confold" || true
pkg install -y python openssl-tool git unzip curl aapt2 gradle nodejs-lts
pkg install -y openjdk-17 || pkg install -y openjdk-21

echo "[2/4] Fetching devkitd.py over USB loopback..."
curl --noproxy '*' -fsSL http://127.0.0.1:18765/devkitd.py -o "$NARUTAMA_HOME/bin/devkitd.py"
chmod 700 "$NARUTAMA_HOME/bin/devkitd.py"

if [ -f "$NARUTAMA_HOME/state/devkitd.pid" ]; then
  kill "$(cat "$NARUTAMA_HOME/state/devkitd.pid")" 2>/dev/null || true
  sleep 1
fi
rm -f "$PAIR_DIR/current_pair.json"

echo "[3/4] Starting devkitd on 127.0.0.1:49152..."
termux-wake-lock 2>/dev/null || true
nohup python3 "$NARUTAMA_HOME/bin/devkitd.py" --port 49152 >"$NARUTAMA_HOME/state/devkitd.log" 2>&1 &
echo $! >"$NARUTAMA_HOME/state/devkitd.pid"
for i in 1 2 3 4 5 6 7 8; do
  [ -f "$PAIR_DIR/current_pair.json" ] && break
  sleep 1
done
cat "$NARUTAMA_HOME/state/devkitd.log"
if [ -f "$PAIR_DIR/current_pair.json" ]; then
  curl --noproxy '*' -fsSL -X POST -H "Content-Type: application/json" \
    --data-binary @"$PAIR_DIR/current_pair.json" http://127.0.0.1:18765/pair-ready >/dev/null
  echo "[4/4] SUCCESS: devkitd LIVE. Android SDK: run 'bash ~/narutama-sdk.sh' next."
fi
