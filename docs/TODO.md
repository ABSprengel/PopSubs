# PopSubs — open work

Open work only. What was already done, and how it was verified, is in the git history — start from
the commits of 2026-08-03, which is when most of this list was worked through on a device.

---

## 1. Make `OverlayService` a foreground service

**This is now a confirmed defect, not an open question.**

Measured on 2026-08-03: with the overlay up and PopSubs sent to the background, `logcat` recorded

```
OverlayService: OverlayService onDestroy
```

with **no** preceding `Overlay OFF` / `Stopping OverlayService...` from `MainActivity`, and no
`MainActivity.onDestroy`. Nothing in the app asked for the teardown — Android stopped the service
on its own, roughly a minute after backgrounding, exactly as the Android 8+ background execution
limits predict for a plain `startService()`. Holding `SYSTEM_ALERT_WINDOW` did not exempt it.

That was stock AOSP with no OEM battery management. Real Samsung/Xiaomi firmware will be more
aggressive, not less.

The conversion:

- `startForegroundService()` + `startForeground()` with a low-importance notification channel.
- Manifest: `FOREGROUND_SERVICE`, plus `FOREGROUND_SERVICE_SPECIAL_USE` and a
  `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE">` justification on API 34+.
- Put a **stop action** on the notification, and reconsider `MainActivity.onDestroy()` calling
  `stopOverlayService()` — a foreground overlay ought to outlive the activity, with the
  notification as the way out.
- Accept the UX cost: the persistent notification is unavoidable.

Deferred deliberately on 2026-08-03 — the measurement was that session's goal, the fix was not.
Until it lands, the limitation is documented in [../README.md](../README.md).

## 2. Verification Waydroid cannot provide

Waydroid answered more than expected, but two things still need real hardware:

- **How aggressively the service is killed** under OEM battery management (Samsung/Xiaomi), and
  whether a foreground service actually survives it once item 1 lands.
- **Rotation into landscape.** Waydroid was driven at a fixed 1920×1036, so `configChanges`
  handling of a genuine device rotation was never exercised.

## 3. Optional cleanups (low priority, no rush)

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
