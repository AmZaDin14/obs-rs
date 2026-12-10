#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
if [[ -z "${JAVA_HOME:-}" ]]; then
    JDK_CANDIDATE="$(ls -d "$HOME"/.jdks/jdk-21* 2>/dev/null | sort -V | tail -n 1 || true)"
    if [[ -n "$JDK_CANDIDATE" ]]; then
        export JAVA_HOME="$JDK_CANDIDATE"
    fi
fi

"$ROOT_DIR/scripts/check.sh"

echo "==> Building release APK"
(
    cd "$ROOT_DIR/android"
    ./gradlew :app:assembleRelease --no-daemon
)

APK_PATH="$ROOT_DIR/android/app/build/outputs/apk/release/app-release.apk"
APKSIGNER="$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
if [[ -z "$APKSIGNER" ]]; then
    echo "ERROR: apksigner not found under $ANDROID_HOME/build-tools" >&2
    exit 1
fi

echo "==> Verifying APK signature ($APK_PATH)"
"$APKSIGNER" verify --verbose "$APK_PATH"
ls -lh "$APK_PATH"
