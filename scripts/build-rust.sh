#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust"
JNI_DIR="$ROOT_DIR/android/app/src/main/jniLibs"
DEBUG_JNI_DIR="$ROOT_DIR/android/app/src/debug/jniLibs"
KOTLIN_OUT="$ROOT_DIR/android/app/src/main/kotlin"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
if [[ -z "${ANDROID_NDK_HOME:-}" ]] && [[ -d "$ANDROID_HOME/ndk" ]]; then
    ANDROID_NDK_HOME="$(ls -d "$ANDROID_HOME/ndk"/* | sort -V | tail -n 1)"
    export ANDROID_NDK_HOME
fi

if [[ -z "${CARGO_TARGET_DIR:-}" ]]; then
    GIT_COMMON_DIR="$(git -C "$ROOT_DIR" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
    GIT_DIR="$(git -C "$ROOT_DIR" rev-parse --path-format=absolute --git-dir 2>/dev/null || true)"
    if [[ -n "$GIT_COMMON_DIR" && "$GIT_COMMON_DIR" != "$GIT_DIR" ]]; then
        export CARGO_TARGET_DIR="$(dirname "$GIT_COMMON_DIR")/rust/target"
    fi
fi
TARGET_DIR="${CARGO_TARGET_DIR:-$RUST_DIR/target}"

cd "$RUST_DIR"

cargo ndk -t arm64-v8a --platform 26 -o "$JNI_DIR" build --release -p obs-core

# Build x86_64 into debug-only jniLibs when target is installed (for KVM AVD testing).
if rustup target list --installed | grep -qx "x86_64-linux-android"; then
    cargo ndk -t x86_64 --platform 26 -o "$DEBUG_JNI_DIR" build --release -p obs-core
fi

# Build unstripped host cdylib so UniFFI metadata symbols are preserved for bindgen.
cargo build -p obs-core

cargo run -p uniffi-bindgen -- generate \
    --library "$TARGET_DIR/debug/libobs_core.so" \
    --language kotlin \
    --out-dir "$KOTLIN_OUT"
