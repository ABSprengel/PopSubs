# Architecture

The app is these source files under `app/src/main/java/io/github/absprengel/popsubs/`:

- `MainActivity.kt` — owns the app shell: file picking, the **playback clock**, the UI, the settings
  bottom sheet, and fullscreen mode.
- `SubtitleParser.kt` — pure VTT/SRT parsing plus the `SubtitleCue` model. Deliberately free of any
  Android UI dependency so it is unit-testable on the JVM; errors come back as `ParseError` values
  for `MainActivity` to turn into toasts. Also owns format detection (file name → MIME type →
  content sniffing).
- `OverlayService.kt` — a floating `WindowManager` overlay window that mirrors the current caption
  over other apps. Driven by `LocalBroadcastManager` broadcasts from `MainActivity`. Runs as a
  foreground service (`specialUse`) with a low-importance notification whose Stop action makes the
  service stop itself and broadcast `ACTION_OVERLAY_STOPPED`.
- `CueTimeline.kt` / `CaptionLines.kt` — which cues show when, and how a caption's lines are drawn
  and transitioned on each surface; see [below](#caption-lines-and-transitions).
- `Logging.kt` — one `logD(tag) { … }` inline helper, gated on `BuildConfig.DEBUG`. See
  [conventions.md](conventions.md).
- `AppSettings.kt` — `object` wrapping `SharedPreferences` ("popsubs_prefs"). Single source of
  truth for all user settings. Exposes typed **`Context` extension properties** (e.g.
  `captionTextColor`, `playbackSpeed`) imported by member-import into `MainActivity`/`OverlayService`.

## Playback clock (important)

There is no `MediaPlayer`. Playback is a `Handler` posting `updateRunnable` every 50 ms.
Position is derived from `System.nanoTime()`:

- **Media time** = `(nanoTime - startTimeNanos) / 1e6 * playbackSpeed` → `currentMediaMs()`.
- On play/seek/speed-change the clock is re-based via `rebaseClock()` so the current media
  position is preserved: `startTimeNanos = now - (pausedMs / speed) * 1e6`.
- `pausedElapsedTimeMillis` holds media-time position while paused.
- `CueTimeline` (pure, JVM-tested) maps a position to cues. It is a class built by
  `MainActivity.rebuildTimeline()` whenever the cues, pre-roll, post-roll or overlap limit change,
  never per tick. Construction computes each cue's shown window: **pre-roll** moves the start
  earlier (never below 0), then **overlap hand-over** splits any overlap up to `overlapLimitMs`
  between the two cues in proportion to their text length (equal characters per second), clamped
  to the contested interval. Longer overlaps, same-start cues and a cue wholly inside another stay
  stacked. **Post-roll** then only fills silence after a cue's shown end. `indexAt` gives the
  first shown cue's **index** (or -1), used for cue skipping; `linesAt` gives every shown cue's
  index, which `MainActivity.linesAt()` turns into caption lines; `seekTargetMs` gives the
  position at which a cue is shown, which is what `skipToCue` seeks to (hand-over can move a
  cue's window off its file start).
- Play at the end (position ≥ `durationMs + postRollMs`) restarts from 0.
- All position changes go through `seekTo()`, which keeps `currentCueIndex`, the clock, the slider,
  the caption and the overlay in sync. Add new seek affordances by calling it, not by poking
  `pausedElapsedTimeMillis` directly.
- `durationMs` is `maxOf { endTimeMs }`, **not** `last().endTimeMs` — cues are sorted by *start*
  time, so with overlapping cues the last one can end early.
- Parsing runs on `parseExecutor` (a single background thread) and posts results back via `handler`.

## Caption lines and transitions

A caption is a list of `CaptionLines.Line(key, text)`, one per shown cue, keyed by cue index.
`CaptionLines` renders it into a vertical `LinearLayout` as one TextView per line (layout
`caption_line.xml`), on all three surfaces: the in-app box (`captionLines`), fullscreen
(`captionLinesFullscreen`) and the overlay window's root (`overlayRoot`). Lines that stay are never
touched; a line enters by fading in while its height grows from 0, and leaves by fading out while
collapsing, so the others glide. Height rather than translation, because the overlay window is
wrap-content and anything translated outside it is clipped. Duration and curve come from
`transitionMs` / `transitionCurve`; `CaptionLines.curve()` maps the curve index to the CSS
easing béziers. `show(lines, animate = false)` is immediate and drops running transitions.

The overlay protocol carries the lines as parallel extras (`EXTRA_LINE_KEYS`, `EXTRA_LINE_TEXTS`)
plus `EXTRA_ANIMATE`. The overlay's `CaptionLines` hides the window content only once its last
line has finished leaving.

## Caption styling

`applyCaptionStyle()` sets text size/color on every line of the in-app and fullscreen captions
(fullscreen size is scaled ×1.6), the box color and three-line minimum height on the in-app box,
and the transition settings. The overlay is styled by broadcasting
`OverlayService.ACTION_UPDATE_STYLE` (extras: text size/color, box color, transition time and
curve) via `sendStyleUpdate()`; `OverlayService.applyStyle()` applies it and also reads
`AppSettings` on create.

## Fullscreen mode

In-activity overlay (`fullscreenContainer` in `activity_main.xml`), not a separate Activity, so it
reuses the running playback clock. Enter/exit toggles system bars via `WindowInsetsControllerCompat`
and shows a solid `fullscreenBgColor` background. Tapping toggles a small control bar (play/pause +
exit). Back exits fullscreen first (via `OnBackPressedCallback`).

**`MainActivity` has `android:configChanges="orientation|screenSize|screenLayout|keyboardHidden"`**
in the manifest so rotating into landscape does **not** recreate the activity and lose the playback
timeline. Keep this attribute.

Recreations it does *not* cover (locale, dark mode, font scale, process death) are handled instead
by `onSaveInstanceState`, which stores the file URI and the current position; `onCreate` restores
through that path rather than re-reading the `ACTION_VIEW` intent. The URI's read grant survives a
configuration change but not process death, so a restore from Recents after a kill reports a load
error — the same outcome as re-reading the intent would have had.

## Settings UI

A Material `BottomSheetDialog` inflating `res/layout/bottom_sheet_settings.xml`, opened from the
gear button. Sliders (text size, speed, pre/post-roll, overlap limit, transition time), a
transition-curve `ChipGroup`, a keep-screen switch, and color **swatch rows** built in code (`buildSwatchRow` / `makeSwatchDrawable`). Swatch palettes live in
`AppSettings` (`TEXT_COLOR_SWATCHES`, `BOX_COLOR_SWATCHES`, `BG_COLOR_SWATCHES`).

Adding a new setting: add key/default/accessor in `AppSettings`, a control in
`bottom_sheet_settings.xml`, wiring in `showSettingsSheet()`, and apply it where used. A timing
setting also calls `rebuildTimeline()`; an overlay-visible one also goes into `sendStyleUpdate()`.
