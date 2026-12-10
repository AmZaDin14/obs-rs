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

echo "==> Checking ADR-0002 (no TLS crates in obs-core)"
if grep -qE '(^|[[:space:]"'\''])(rustls|native-tls)([[:space:]"'\''=]|$)' "$ROOT_DIR/rust/obs-core/Cargo.toml" "$ROOT_DIR/rust/Cargo.lock"; then
    echo "ERROR: TLS crate (rustls/native-tls) found; violates docs/adr/0002-plain-ws-transport-only.md" >&2
    exit 1
fi

echo "==> Checking GLOSSARY.md avoided terms in source"
if grep -rnE 'Active Scene|Live Scene|Host Profile' "$ROOT_DIR/android/app/src/main/kotlin/id" "$ROOT_DIR/rust/obs-core/src"; then
    echo "ERROR: Avoided glossary term found in source; see GLOSSARY.md" >&2
    exit 1
fi

echo "==> Checking broadcast token contrast (no translucent .copy() on fixed broadcast tokens)"
if grep -rnE 'broadcast\.(previewGreen|programRed|warningAmber)\.copy\(' "$ROOT_DIR/android/app/src/main/kotlin/id"; then
    echo "ERROR: Do not apply .copy() to fixed broadcast tokens; pair solid tokens with onPreviewGreen/onProgramRed/onWarningAmber" >&2
    exit 1
fi

echo "==> Checking Rust/Android version parity"
RUST_VERSION="$(sed -nE 's/^version = "([^"]+)"/\1/p' "$ROOT_DIR/rust/obs-core/Cargo.toml" | head -n 1)"
ANDROID_VERSION="$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)"/\1/p' "$ROOT_DIR/android/app/build.gradle.kts" | head -n 1)"
if [[ -z "$RUST_VERSION" || "$RUST_VERSION" != "$ANDROID_VERSION" ]]; then
    echo "ERROR: Version mismatch: rust/obs-core/Cargo.toml ($RUST_VERSION) != android/app/build.gradle.kts ($ANDROID_VERSION)" >&2
    exit 1
fi

if [[ "${1:-}" == "--fast" ]]; then
    echo "==> Fast static checks passed."
    exit 0
fi

if [[ -z "${CARGO_TARGET_DIR:-}" ]]; then
    GIT_COMMON_DIR="$(git -C "$ROOT_DIR" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
    GIT_DIR="$(git -C "$ROOT_DIR" rev-parse --path-format=absolute --git-dir 2>/dev/null || true)"
    if [[ -n "$GIT_COMMON_DIR" && "$GIT_COMMON_DIR" != "$GIT_DIR" ]]; then
        export CARGO_TARGET_DIR="$(dirname "$GIT_COMMON_DIR")/rust/target"
    fi
fi

echo "==> Running Rust clippy & tests"
(
    cd "$ROOT_DIR/rust"
    cargo clippy --workspace --all-targets -- -D warnings
    cargo test --workspace
)

echo "==> Building Rust native libraries & UniFFI bindings"
"$ROOT_DIR/scripts/build-rust.sh"

echo "==> Running Android unit tests & lint"
(
    cd "$ROOT_DIR/android"
    ./gradlew :app:testDebugUnitTest :app:lintDebug --no-daemon
)

echo "==> All checks passed."
