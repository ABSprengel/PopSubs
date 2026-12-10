# PopSubs — project guide for Claude

PopSubs (a.k.a. "Simple VTT Player") is a **subtitle-only** Android player forked from a
subtitle+video app. It plays `.vtt` / `.srt` files on a timer — there is **no media/video
playback**. Captions can be shown in-app, as a floating overlay over other apps, or in a
fullscreen presentation mode.

Kotlin, single module `app`, namespace `io.github.absprengel.popsubs`.

## Where things are documented

- [docs/claude/index.md](docs/claude/index.md) — map of the docs below.
- [docs/claude/testing.md](docs/claude/testing.md) — build, run, test, SDK and signing setup.
- [docs/claude/architecture.md](docs/claude/architecture.md) — the source files, the playback
  clock, caption styling, fullscreen, settings UI.
- [docs/claude/conventions.md](docs/claude/conventions.md) — gotchas that have already caused
  bugs. **Read this before changing parsing, the overlay, or settings.**
- [docs/claude/decisions.md](docs/claude/decisions.md) — decisions with their dates and rejected
  alternatives.
- `docs/claude/history.local.md` — untracked, so it may be absent: what happened, and what has actually been
  verified on a device rather than only reasoned about.
- `docs/claude/session.local.md` — running scratch, absent between sessions.
- [docs/claude/scripts/build-sandboxed.sh](docs/claude/scripts/build-sandboxed.sh) — `gradlew`
  wrapper required when building from inside the agent sandbox; unnecessary outside it.
- [scripts/release.sh](scripts/release.sh) — builds and signs the release APK; prompts for the
  keystore password, which is never stored anywhere.
- [docs/TODO.md](docs/TODO.md) — open work, committed and human-facing.
- [README.md](README.md) — user-facing description and feature list.

Entry points: `MainActivity.kt` (app shell + playback clock), `SubtitleParser.kt` (parsing,
JVM-testable), `OverlayService.kt` (floating overlay), `AppSettings.kt` (all user settings).
