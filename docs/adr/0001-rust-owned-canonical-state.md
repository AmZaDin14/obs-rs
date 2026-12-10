# Rust-owned canonical OBS state

`obs-core` owns the canonical client-side OBS state, applies incoming `obws` events internally, and pushes immutable state snapshots to Kotlin over `UniFFI`. High-frequency telemetry (audio peak meters and preview image frames) is emitted on separate listener callbacks so it never forces full-state serialization or screen-wide Compose recomposition.

## Consequences

- `ObsEventListener` drops raw `on_event` delta forwarding in favor of `on_state_snapshot`, `on_audio_meters`, `on_preview_frame`, and `on_stats`.
- All OBS state-reduction logic is unit-tested in Rust (`cargo test`) without Android or an emulator; Kotlin remains a thin `StateFlow` renderer.
