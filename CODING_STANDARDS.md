# Coding Standards

Review-time standards for `obs-rs` (mechanical checks live in `scripts/check.sh`).

## Android / Jetpack Compose

- **Focused screen files:** Keep top-level `ObsControlScreen.kt` as the scaffold/navigation shell; place individual tabs, cards, and sheets in dedicated files (`ScenesPane.kt`, `SourcesPane.kt`, `AudioMixerPane.kt`, `LivePreviewCard.kt`, `HostSheets.kt`, `SettingsSheet.kt`).
- **Grouped screen callbacks:** When a top-level composable needs more than 6 action lambdas, group them into an `@Immutable` actions holder (e.g. `ObsDeckActions`).
- **Cross-layer math parity:** `ObsAudioMath.kt` mirrors `obs-core`'s cubic fader (`mul = pos^3`) and dB conversion in pure Kotlin so JVM unit tests and Compose `@Preview`s run without loading `libobs_core.so`. Any formula change in `rust/obs-core/src/lib.rs` must update `ObsAudioMath.kt` and `ObsAudioMathTest.kt` in the same change.
- **UI & accessibility:** Use Material vector icons only, `>= 48.dp` touch targets, `>= 8.dp` gaps, `>= 4.5:1` contrast on fixed broadcast tokens (`Program`, `Preview`, `Warning`) in both light and dark themes, and descriptive semantics on icon-only controls.
