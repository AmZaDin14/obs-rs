# OBS Control (`obs-rs`)

[![CI](https://github.com/AmZaDin14/obs-rs/actions/workflows/ci.yml/badge.svg)](https://github.com/AmZaDin14/obs-rs/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A local-first Android remote control for **OBS Studio 28+** (WebSocket v5) built with **Jetpack Compose Material You** and a **Rust core** (`obs-core` over `obws` + UniFFI).

Designed for live presentations and event videotron switching: fast scene cuts, Studio Mode **TAKE**, live Preview/Program thumbnails, expandable Source Groups, locked Audio Mixer faders, and focus-independent OBS Image Slide Show controls.

## Features

- **Scene Switching & Studio Mode** — Switch **Program Scene** directly or stage a **Preview Scene** and execute **TAKE** with a **Transition** picker.
- **Live Preview & Program Snapshots** — Periodic JPEG snapshots of both Preview and Program outputs.
- **OBS Image Slide Show Controls** — Advance (**Next**), step back (**Previous**), or **Restart** (with 1-tap confirmation) any `slideshow` / `slideshow_v2` source directly from the **Sources** pane or the **Sticky Slide Bar** (auto-targets the active Program or Preview Slide Show, with a selector when multiple are visible). Works regardless of which window is focused on the OBS host.
- **Sources & Expandable Groups** — Toggle Scene Item visibility across top-level sources and nested Groups.
- **Audio Mixer** — Cubic dB volume faders, mute toggles, live peak meters, and **Mixer Lock** to prevent accidental drags during a live event.
- **Saved Hosts & QR Quick-Connect** — Save multiple OBS hosts with credentials encrypted via Android Keystore (AES-GCM), auto-reconnect on drop, or scan OBS Studio's WebSocket QR code directly.
- **Event-Ready Ergonomics** — Keep-Awake toggle, **Scene Collection** switcher, and responsive 2-pane landscape layout for tablets/phones.

## Architecture

- **`rust/obs-core/`** — Owns the canonical OBS WebSocket v5 connection, state snapshot, and event loop ([ADR-0001](docs/adr/0001-rust-owned-canonical-state.md)), using plain `ws://` LAN transport only ([ADR-0002](docs/adr/0002-plain-ws-transport-only.md)).
- **`rust/uniffi-bindgen/`** — Generates Kotlin bindings from `libobs_core.so`.
- **`android/app/`** — Jetpack Compose Material You UI (`id.my.amzadin14.obs`, minSdk 26 / Android 8.0+).

See [GLOSSARY.md](GLOSSARY.md) for canonical domain terminology and [CODING_STANDARDS.md](CODING_STANDARDS.md) for engineering conventions.

## OBS Studio Setup

1. Open **OBS Studio 28+** → **Tools → WebSocket Server Settings**.
2. Check **Enable WebSocket server** (default port `4455`) and set a server password.
3. Ensure your Android device and OBS host are on the same LAN.
4. In **OBS Control**, tap **Scan QR** (click **Show Connect Info** in OBS) or enter `host:4455` + password manually.

## Building Locally

### Prerequisites

- Rust toolchain (`rustup target add aarch64-linux-android`) + [`cargo-ndk`](https://github.com/bbqsrc/cargo-ndk)
- Android SDK + NDK (e.g. NDK 27+) with `ANDROID_HOME` set
- JDK 17+

### Commands

```bash
# Full verification gate (static checks, Rust clippy/tests, UniFFI build, Android unit tests & lint)
./scripts/check.sh

# Build & verify signed release APK (arm64-v8a)
./scripts/release.sh

# Install local git pre-commit hook (runs ./scripts/check.sh --fast)
./scripts/install-hooks.sh
```

### Release Signing

By default, local release builds fall back to the Android debug keystore so contributors can build out of the box. To sign release APKs with your own release keystore, create a gitignored `android/keystore.properties` (or export `OBS_RS_STORE_FILE`, `OBS_RS_STORE_PASSWORD`, `OBS_RS_KEY_ALIAS`, `OBS_RS_KEY_PASSWORD`):

```properties
storeFile=/path/to/obs-rs-release.jks
storePassword=your-store-password
keyAlias=obs-rs
keyPassword=your-key-password
```

## License

[MIT](LICENSE)
