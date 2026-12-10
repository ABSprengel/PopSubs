# PopSubs — open work

Open work only. What was already done, and how it was verified, is in the git history — start from
the commits of 2026-08-03, which is when most of this list was worked through on a device.

---

## 1. Verification Waydroid cannot provide

Waydroid answered more than expected, but these still need real hardware or a newer emulator:

- **Whether the foreground overlay survives** OEM battery management (Samsung/Xiaomi).
- **The API 34+ foreground-service type check.** Waydroid is API 33, so the `specialUse` type and
  its manifest property were never enforced in a test run.
- **Rotation into landscape.** Waydroid was driven at a fixed 1920×1036, so `configChanges`
  handling of a genuine device rotation was never exercised.

## 2. Optional cleanups (low priority, no rush)

- **Loads have no request token.** `loadAndParseSubtitleFile` posts its result back unconditionally,
  so opening a second file while the first parse is still in flight lets the first result install
  its cues anyway. Pre-existing; the window is small (parsing is fast and the picker takes seconds),
  but the restore path now issues a load automatically at `onCreate`. Fix would be a monotonically
  increasing load id, compared before applying the result.
- **`isFullscreen` is not restored.** `onSaveInstanceState` carries the file URI and position but not
  the fullscreen flag, so a locale/dark-mode/font-scale change drops the user back to the windowed
  view. One more boolean, plus re-entering fullscreen after the restore completes.
- **Repo size.** ~4.8 MB of old release-APK blobs (×3 commits) remain in history. Shrinking it
  needs `git filter-repo` plus a force-push — disruptive to any existing clone, and only worth it
  if the size becomes a nuisance.
- **`TYPE_PHONE` deprecation.** `OverlayService.kt` still carries the pre-API-26 branch, which emits
  a deprecation warning on every build. `minSdk` is 21, so the branch is still reachable; it can
  only go when `minSdk` reaches 26.
