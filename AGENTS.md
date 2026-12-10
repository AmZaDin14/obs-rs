## Agent skills

### Issue tracker

Local markdown files under `.scratch/<feature-slug>/`. See `docs/agents/issue-tracker.md`.

### Triage labels

Default five canonical roles (`needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context (`GLOSSARY.md` + `docs/adr/` at the repo root). See `docs/agents/domain.md`.

### Build, check & review

- Verification gate (Rust clippy/tests, `ADR-0002`/`GLOSSARY.md`/broadcast-token checks, UniFFI build, Android unit tests & lint): `./scripts/check.sh`
- Signed release APK build & verification: `./scripts/release.sh`
- Git pre-commit hook setup: `./scripts/install-hooks.sh`
- After changing Compose UI, render affected `@Preview`s with `android preview render` (start `android sidecar run compose-preview` if not running)
- Review standards: `CODING_STANDARDS.md`
