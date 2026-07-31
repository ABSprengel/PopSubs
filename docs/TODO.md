# PopSubs — open work

Carried over from the review of 2026-07-31. The rest of that review is already fixed and
committed; what follows is everything still outstanding, roughly in the order worth doing.

---

## 1. Verify the two unexercised fixes on a device

**Status:** blocked on hardware — the dev box has no working emulator or attached device, so the
fixes below were reasoned through and compile, but nobody has actually tapped the buttons. Treat
them as unverified.

### 1a. Overlay startup handshake

`OverlayService.onCreate` now broadcasts `ACTION_REQUEST_STATE` once its receiver is registered,
and `MainActivity.overlayStateRequestReceiver` replies with the style + current caption.

The bug being fixed: `Service.onCreate` is dispatched through the main-thread message queue, so a
broadcast sent immediately after `startService()` always arrives *before* the service is
listening — it was silently dropped, and the new caption de-duplication then cached it as
"already sent" so it never self-corrected.

Check:
- Load a file, pause mid-cue, tap **Show Overlay** → the correct caption appears at once. It must
  never show a blank box, and never the old `[Subtitle Overlay]` placeholder.
- Toggle the overlay off and on several times.
- First-run path: revoke *Draw over other apps*, then grant it mid-flow and confirm the overlay
  comes up populated.

### 1b. Prev-cue during playback

`skipToCue(-1)` is now anchored on `findCueIndexForTime(now)` rather than a bare
`indexOfLast { startTimeMs < now }`.

The bug being fixed: `seekTo()` calls `rebaseClock()`, which leaves the clock a few ms *past* the
cue start, so the naive comparison kept resolving to the same cue — you could never walk backwards
while playing.

Check: press ⏮ repeatedly during playback and confirm it steps back one cue per press, both
windowed and in fullscreen.

### 1c. General smoke pass

- Open a file from a file manager (`ACTION_VIEW`), including while PopSubs is already running.
- Load a short file straight after a long one, then drag the seek slider (slider range handling).
- Open the settings sheet and move every slider; check the labels read correctly.
- Load an SRT saved with a UTF-8 BOM and confirm the **first** cue is present.

---

## 2. Decide whether `OverlayService` must be a foreground service

**This is the one real functional unknown left.**

`OverlayService` is started with a plain `startService()` and returns `START_NOT_STICKY`. Under
Android 8+ background execution limits, a plain started service is stopped shortly after the app
leaves the foreground — which is exactly the situation the overlay exists for (captions over a
video playing in another app). Holding `SYSTEM_ALERT_WINDOW` raises process importance but is not
a documented exemption from that limit.

Related: `MainActivity.onDestroy()` calls `stopOverlayService()`, so if the system destroys the
activity while the user is in another app, the overlay disappears regardless.

Plan:
1. **Measure first.** Start the overlay, switch to another app, and leave it for 5–10 minutes on a
   real device (ideally one with aggressive OEM battery management — Samsung/Xiaomi are the usual
   offenders). Watch `adb logcat` for the service being torn down.
2. If it survives, do nothing and record the finding here — no notification, no extra permissions.
3. If it dies, convert to a foreground service:
   - `startForegroundService()` + `startForeground()` with a low-importance notification channel.
   - Manifest: `FOREGROUND_SERVICE`, plus `FOREGROUND_SERVICE_SPECIAL_USE` and a
     `<property android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE">` justification on
     API 34+.
   - Reconsider tearing the service down in `MainActivity.onDestroy()` — a foreground overlay
     probably ought to outlive the activity, with the notification carrying a stop action.
   - Note the UX cost: a persistent notification is unavoidable, so this is worth doing only if
     step 1 shows it is actually needed.

---

## 3. Decide on the `com.example` applicationId

`applicationId` is still `com.example.simplevttplayer`. `com.example.*` is reserved by convention
and rejected by Google Play, and it does not match the project name.

This is a decision, not a straightforward fix — changing `applicationId` means existing sideloaded
installs will not upgrade. Users would end up with a second app and lose their settings.

- **(a) Leave it.** Fine if PopSubs stays a GitHub-Releases-only app forever.
- **(b) Rename now**, while the user base is small. `namespace` can change independently of
  `applicationId`; only the latter affects install identity. Would want a release note telling
  people to uninstall the old build first.

---

## 4. Optional cleanups (low priority, no rush)

- **Repo size.** The old release APKs were untracked, but ~4.8 MB of blobs (×3 commits) remain in
  history. Shrinking the repo needs a history rewrite (`git filter-repo`) plus a force-push —
  disruptive to any existing clone, and only worth it if the repo size becomes a nuisance.
- **Release logging.** `isMinifyEnabled = false`, so the chatty `Log.d` calls in the playback loop
  and overlay ship in release builds. Either enable minification with a log-stripping ProGuard rule
  or gate them behind `BuildConfig.DEBUG`.
- **Placeholder text in the overlay.** `[Ready to play]`, `[Playback finished]`, `[Loading…]` and
  `[Error loading file]` are pushed to the floating overlay as if they were caption content.
  Pre-existing behaviour; arguably the overlay should show nothing for these.
- **Activity recreation.** `handleViewIntent(intent)` runs in `onCreate` without a
  `savedInstanceState == null` guard, so a recreation not covered by `configChanges` (locale
  change, dark-mode toggle, font-scale change) re-loads the file and resets playback position.
