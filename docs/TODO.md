# PopSubs — open work

Open work only. What was already done, and how it was verified, is in the git history — start from
the commits of 2026-08-03, which is when most of this list was worked through on a device.

---

## 1. Verification Waydroid cannot provide

Waydroid answered more than expected, but these still need real hardware or a newer emulator:

- **Whether the foreground overlay survives** OEM battery management (Samsung/Xiaomi).
- **Rotation into landscape.** Waydroid was driven at a fixed 1920×1036, so `configChanges`
  handling of a genuine device rotation was never exercised.

## 2. Optional cleanups (low priority, no rush)

- **Dependencies are behind.** The Android Gradle Plugin is a major version behind (a 9.x line
  exists, plus an 8.9 patch release), and so are `core-ktx`, `appcompat`, `material`, `activity`,
  `constraintlayout` and the instrumented-test libraries. `sh gradlew lintDebug` lists the current
  versions under `GradleDependency` / `AndroidGradlePluginVersion`. Upgrading needs Gradle run
  outside the agent sandbox (it cannot download from inside) and a device pass afterwards; the AGP
  major step may need build-script changes. Found in the 2026-12-10 lint pass.

- **The overlay is drawn at 80% opacity on Android 12+.** The system clamps any window that lets
  touches through (`FLAG_NOT_TOUCHABLE`) to an alpha of 0.8 and logs `setting alpha to 0,80 to let
  touches pass through` (observed 2026-12-10, Android 16). So a fully opaque caption box is not
  reachable from the colour settings. Keeping touches passing through is probably worth more than
  full opacity; it would only change if the overlay became touchable (e.g. draggable).

- **Repo size.** ~4.8 MB of old release-APK blobs (×3 commits) remain in history. Shrinking it
  needs `git filter-repo` plus a force-push — disruptive to any existing clone, and only worth it
  if the size becomes a nuisance.
- **`TYPE_PHONE` deprecation.** `OverlayService.kt` still carries the pre-API-26 branch, which emits
  a deprecation warning on every build. `minSdk` is 21, so the branch is still reachable; it can
  only go when `minSdk` reaches 26.
