# docs/claude — map

- [architecture.md](architecture.md) — the source files and how they fit together: playback
  clock, caption styling, fullscreen mode, settings UI.
- [conventions.md](conventions.md) — rules and gotchas, each one because the alternative broke
  something. Read before touching parsing, the overlay, or settings.
- [testing.md](testing.md) — build and test commands, the Android SDK arrangement on this box,
  driving Waydroid over adb, and the release-signing setup.
- [decisions.md](decisions.md) — what was decided, when, why, and what was rejected.
- `history.local.md` — untracked, so it may be absent: what happened, and what was actually verified on a device.
- `session.md` — running scratch, not present between sessions.
- [scripts/build-sandboxed.sh](scripts/build-sandboxed.sh) — `gradlew` wrapper for building from
  inside the agent sandbox. Not needed outside it; see [testing.md](testing.md).

Not here: the open work list lives in [../TODO.md](../TODO.md), which *is* committed — it is for
anyone working on the project, not just Claude.

Not here either: user-facing description, features and setup live in [../../README.md](../../README.md),
which is committed — this folder is not (see `.git/info/exclude`). Where these files restate
something the README also covers, **the README is authoritative**; a disagreement means the copy
here is stale.
