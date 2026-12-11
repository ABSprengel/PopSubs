# Conventions / gotchas

Each of these exists because the alternative broke something. Changing one should be deliberate.

- **File contents are read only through `SubtitleParser.readText`**, which refuses anything over
  `MAX_FILE_BYTES`. A video opened through the catch-all MIME filter used to be read whole until
  the heap ran out (`OutOfMemoryError`, observed on Waydroid 2026-12-10).
- **Both** parsers must strip the UTF-8 BOM (`"﻿"`) — it is not stripped by `BufferedReader`, and
  leaving it in made SRT's leading index read as `"﻿1"`, silently dropping the whole first cue.
  There are regression tests for this; keep them passing.
- Keep-screen-on is gated by the `keepScreenOn` setting via `applyKeepScreenFlag()` — do not
  re-add unconditional `FLAG_KEEP_SCREEN_ON`.
- Overlay ↔ activity communication is `LocalBroadcastManager` only (actions on `OverlayService`).
  `sendSubtitleUpdate()` de-duplicates against `lastSentCaption` — the playback loop calls it 20×/s
  and most ticks carry the same lines. Reset `lastSentCaption` whenever the service restarts.
- **Startup handshake:** `Service.onCreate` is dispatched through the main-thread queue, so anything
  broadcast right after `startService()` arrives *before* `OverlayService` has registered its
  receiver and is lost. The service therefore broadcasts `ACTION_REQUEST_STATE` once it is
  listening, and `MainActivity.overlayStateRequestReceiver` replies with the style + current
  caption. Don't rely on a post-`startService()` broadcast landing on its own.
- **One activity instance, always.** `MainActivity` is `launchMode="singleTask"`. Two live
  instances both register `overlayStateRequestReceiver` and both answer the handshake, the stale
  one with an empty caption — the overlay then shows whichever reply landed last. Don't relax the
  launch mode; route second files through `onNewIntent`.
- **Captions and status placeholders are different things.** `setCaptionLines()` is for real cue
  lines and updates `currentLines`, which is what the overlay mirrors. `setStatusText()` is for
  `[Ready to play]` / `[Loading…]` / `[Playback finished]` / `[Error loading file]`: in-app views
  only, shown instantly as a single line keyed `STATUS_LINE_KEY`, and it clears `currentLines`.
  Never read the caption back out of the views — that is the bug this replaced.
- **Only playback animates a caption change.** The playback loop passes `animate = true`; seeks,
  playback start, status text, a timeline rebuild and the overlay's state reply pass `false`, so a
  scrub never shows fades of captions that no longer belong to the position.
- **A caption line's identity is its cue index**, not its text. `CaptionLines` keeps a line that
  stays on screen untouched while others enter or leave; keying by text would re-animate a line
  whenever a neighbour with equal text came or went, and keying by position would blink the first
  line when a second stacks on.
- **The overlay hides only after its last line has left.** `CaptionLines`' empty callback sets
  `overlayView` `GONE`; hiding it directly on an empty caption cuts the fade-out off.
- **Never build a `CueTimeline` per tick.** Construction compares cue pairs; it is rebuilt in
  `rebuildTimeline()`, which every timing setting's listener and every cue load must call.
- **Debug logging goes through `logD(TAG) { … }`** (`Logging.kt`), not `Log.d`. Release builds have
  `isMinifyEnabled = false`, so there is no ProGuard pass to strip logs, and the playback loop runs
  20×/s. `Log.w`/`Log.e` on real error paths stay as they are. This is why
  `buildFeatures { buildConfig = true }` is set — AGP 8 does not generate `BuildConfig` otherwise.
- **The playback position survives recreation.** `onSaveInstanceState` carries the file URI,
  position and fullscreen flag; `onCreate` restores through that path instead of re-reading the
  `ACTION_VIEW` intent. Fullscreen is re-entered at once, since it does not need a loaded file.
  If you add state worth keeping across a locale/dark-mode/font-scale change, it goes there.
- **Every file load goes through `loadSubtitleFromUri`**, which bumps `loadGeneration`; a parse
  result whose generation is stale is dropped. The restore position is that function's argument,
  not a field set beside the call, so a superseded restore cannot seek the next file.
- `isOverlayUIShown` starts **false** and tracks whether an overlay is actually up; toggling it off
  stops the service. Keep the flag and the real service state in agreement: any path where the
  service stops *itself* goes through `stopSelfAndNotify()`, which broadcasts
  `ACTION_OVERLAY_STOPPED` so `MainActivity` drops the flag.
- `OverlayService` is started with `startForegroundService()`, so `startForeground()` is the first
  thing `onCreate` does, ahead of anything that can throw — missing the deadline crashes the app.
- On API 33+ the `POST_NOTIFICATIONS` prompt is answered *after* the service has posted its
  notification, and a notification posted without the permission is dropped for good. The grant
  callback therefore sends `ACTION_REPOST_NOTIFICATION`; without it a first-run overlay has no
  notification and no Stop button (observed on Waydroid 2026-12-10).
- `MainActivity.onDestroy()` still stops the overlay. The playback clock lives in the activity, so
  an overlay outliving it would freeze on its last caption.
- **Motion follows the system's animation scales.** Every animation in the app is a framework one
  that already honours "Remove animations", except anything settling through `ViewDragHelper`.
  So the settings sheet's `BottomSheetBehavior` state is set *before* `dialog.show()`, where it
  applies without a settle; don't move it back into the show listener.
- **Scrolling content in a `BottomSheetDialog` is a `NestedScrollView`, never a `ScrollView`.**
  A plain `ScrollView` does not report nested scrolls, so the sheet takes every downward drag as
  a drag of the sheet and closes it instead of scrolling back up (observed on Waydroid 2026-12-11:
  a slow 200 px swipe from the bottom closed the settings sheet before, scrolled it after).
- New user-facing strings go in `res/values/strings.xml` (don't hardcode in layouts).
- All position changes go through `seekTo()` — see
  [architecture.md](architecture.md#playback-clock-important).
- Keep `android:configChanges` on `MainActivity` — see
  [architecture.md](architecture.md#fullscreen-mode).
