#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_CFG="$(mktemp -d /tmp/obs-e2e-XXXXXX)"
OBS_PID=""

cleanup() {
    if [[ -n "$OBS_PID" ]] && kill -0 "$OBS_PID" 2>/dev/null; then
        kill "$OBS_PID" 2>/dev/null || true
        wait "$OBS_PID" 2>/dev/null || true
    fi
    rm -rf "$TMP_CFG"
}
trap cleanup EXIT

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export PATH="$ANDROID_HOME/platform-tools:$PATH"

if [[ -d "$HOME/.config/obs-studio" ]]; then
    cp -r "$HOME/.config/obs-studio" "$TMP_CFG/obs-studio"
fi
mkdir -p "$TMP_CFG/obs-studio/plugin_config/obs-websocket"
cat > "$TMP_CFG/obs-studio/plugin_config/obs-websocket/config.json" <<'EOF'
{
  "alerts_enabled": false,
  "auth_required": true,
  "first_load": false,
  "server_enabled": true,
  "server_password": "obse2etest",
  "server_port": 4455
}
EOF

echo "==> Starting isolated OBS Studio (ws://127.0.0.1:4455)"
XDG_CONFIG_HOME="$TMP_CFG" obs --multi --disable-missing-files-check --minimize-to-tray >"$TMP_CFG/obs.log" 2>&1 &
OBS_PID=$!

for _ in $(seq 1 20); do
    if ss -tln | grep -q ':4455 '; then
        break
    fi
    sleep 1
done

if ! ss -tln | grep -q ':4455 '; then
    echo "ERROR: OBS WebSocket failed to listen on 4455" >&2
    tail -n 30 "$TMP_CFG/obs.log" >&2 || true
    exit 1
fi

SERIAL="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
if [[ -z "$SERIAL" ]]; then
    echo "ERROR: No online adb device/emulator found (start medium_phone first)." >&2
    exit 1
fi

echo "==> Installing debug APK on $SERIAL and launching OBS Control"
adb -s "$SERIAL" install -r "$ROOT_DIR/android/app/build/outputs/apk/debug/app-debug.apk"
adb -s "$SERIAL" shell am start -n id.my.amzadin14.obs/.MainActivity
echo "OBS WebSocket ready for $SERIAL at ws://10.0.2.2:4455 (password: obse2etest). Press Enter to stop OBS and clean up."
read -r
