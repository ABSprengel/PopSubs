# Decisions

Each entry: what was decided, when, why, and what was rejected. Append; do not rewrite history.

## 2026-08-03 — `applicationId` renamed to `io.github.absprengel.popsubs`

`com.example.*` is reserved by convention and rejected by Google Play, and it did not match the
project name. Both `namespace` and `applicationId` moved, and the Kotlin source tree with them
(`app/src/{main,test,androidTest}/java/io/github/absprengel/popsubs/`). The hand-namespaced
broadcast action strings in `OverlayService` moved too — they are `LocalBroadcastManager`-only, so
nothing outside the app depended on the old values.

Chosen over reverse-DNS of the user's email domain (`proton.me` is not a domain they control) and
over changing `applicationId` alone while leaving the package at `com.example` (smaller diff, but
the wrong name stays visible in every source file).

**Accepted cost:** `applicationId` is install identity, so existing sideloaded installs do not
upgrade — users must uninstall the old build, and settings do not carry over. Called out in the
README's install section.

## 2026-08-03 — `MainActivity` is `launchMode="singleTask"`

Standard launch mode let a file opened from a file manager create a *second* `MainActivity` while
one was already running. Both instances register `overlayStateRequestReceiver`, so both answer the
overlay's startup handshake — and the stale instance, which has no file, answers with an empty
caption. Whether the overlay ended up populated or blank came down to receiver registration order.

Observed on a device, not theorised: `dumpsys activity activities` showed two `ActivityRecord`s in
the same task, and `logcat` showed the handshake being answered twice.

`singleTask` routes the second file through `onNewIntent`, which the code already handled.
Rejected: de-duplicating inside the receiver (treats the symptom, and two live instances fighting
over one overlay is wrong regardless).

## 2026-08-03 — `DEFAULT_POST_ROLL` raised from 0 to 700 ms

The floating overlay hides itself whenever the caption is empty, so with no post-roll it vanishes
and reappears in every gap between cues — visible flicker on ordinary dialogue.

Rejected: a separate hide-delay inside `OverlayService`. Post-roll already does exactly this, via
`findCueIndexForTime()`, and it feeds the in-app view and the overlay from the same computation. A
second timing knob would let the two views disagree about what the current caption is.

Changing only the default keeps the setting fully user-adjustable, including back to 0.

## 2026-08-03 — `OverlayService` stays a plain started service *for now*

Not an endorsement: it is a confirmed defect, deferred. Measured that day on Waydroid (stock AOSP, no OEM battery management): with the overlay up and PopSubs backgrounded, `logcat` showed `OverlayService onDestroy` with no preceding `Overlay OFF` / `Stopping OverlayService...` and no `MainActivity.onDestroy`, roughly a minute after backgrounding. Holding `SYSTEM_ALERT_WINDOW` did not exempt it.
Superseded by the 2026-12-10 entry below.

## 2026-12-10 — `OverlayService` is a foreground service

Replaces the 2026-08-03 deferral. `startForegroundService()` + `startForeground()` with type `specialUse` and a `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` justification, a low-importance notification channel, and a Stop action on the notification.
`POST_NOTIFICATIONS` is requested on API 33+ at overlay start; a denial only hides the notification, and a grant re-posts it.
Verified on Waydroid (API 33) the same day: the service stayed foreground for 150 s with PopSubs behind another app and captions kept updating, where the plain service had been stopped after about a minute; Stop removed the overlay and reset the toggle.

`MainActivity.onDestroy()` keeps stopping the service, contrary to the earlier TODO suggestion that the overlay should outlive the activity: the playback clock is a `Handler` loop in the activity, so a surviving overlay would show a frozen caption.
Making it outlive the activity means moving the clock into the service first.

Rejected: bumping `androidx.core` to get `ServiceCompat.startForeground(…, type)` (a dependency bump for one call; a `Build.VERSION` branch does the same).

**Accepted cost:** a persistent notification whenever the overlay is up.

## 2026-12-10 — Release signing moved out of Gradle; password typed per build

The keystore password had been stored in `local.properties` and was read by an earlier Claude session, so the key was rolled.
Gradle now has no release signingConfig: `assembleRelease` produces an unsigned APK, and `scripts/release.sh` signs it with `apksigner`, which prompts for the password on the terminal.
`local.properties` keeps only `signing.storeFile` and `signing.keyAlias`.
Debug builds are unchanged (AGP debug keystore, no password).

Rejected: prompting from inside Gradle (the daemon has no console, `System.console()` is null); passing the password as an env var or `-P` property (it lands in the process environment or shell history); Android Studio's signing wizard (not scriptable, and the project is built from the CLI).

**Accepted cost:** an APK signed with the new key cannot update an install signed with the old one.
Not harmless, as checked on 2026-12-10: GitHub release v2.0 does carry an APK signed with the old key (certificate SHA-256 `195aad3b…faa2a`, CN=ASprengel), while v2.1 is signed with the new one (`7e53ca79…0f88`, CN=ABSprengel).
v2.0 installs therefore cannot update to v2.1 in place; the v2.1 release notes tell users to uninstall first, and their settings do not carry over.
v1.x has a different `applicationId` and was never upgradable to 2.x anyway.

## 2026-12-11 — Overlap hand-over by reading speed; per-line caption transitions

The user asked for an option to stop pre-/post-roll producing stacked captions below a settable time, for text position transitions, and for fades with configurable time and curve.

**Overlap.** One setting, `overlapLimitMs` (default 300 ms, 0 = off): any two cues whose shown windows overlap for at most that long are handed over instead of stacked, whether the overlap comes from pre-roll or from the file's own timing.
Who gives way follows the user's answer (2026-12-11), "based on the character over displayed time of the lines", given instead of the two fixed alternatives offered ("the next line waits", "the current line is cut").
The formula is Claude's reading of that answer, not a stated requirement: the contested time is split so both cues get the same characters per second, which places the boundary at the pair's combined span divided in proportion to text length, clamped to the contested interval.
Consequence worth knowing: with a large pre-roll and limit, a short cue before a long one can leave the screen before its own file start, and a short cue after a long one can appear after its file start.
Cue skipping therefore seeks to `CueTimeline.seekTargetMs`, the file start moved into the cue's shown window, rather than to the file start.
Longer overlaps, same-start cues and a cue lying wholly inside another stay stacked, since those are simultaneous captions; a cue has one window, so splitting a containment would lose the outer cue's tail.
Post-roll keeps its 2026-08-03 role and only fills silence, so it never stacks and needs no limit.
Pre-roll is clamped at 0, so the first cue does not gain reading time that is never on screen.

Rejected: making padding never stack unconditionally (pre-roll would then do nothing in dense dialogue, which is where a read-ahead matters most); a separate tolerance only for file overlaps (two knobs for one symptom).

**Transitions.** "Text position transition" was clarified by the user (2026-12-11) as the remaining lines gliding when a line stacks on or leaves, not a slide-in effect and not a movable overlay.
Each cue is its own TextView, keyed by cue index; a line enters by fading in while its height grows from 0 and leaves by fading out while collapsing.
Animating height rather than translation is what keeps it working in the overlay's wrap-content window, which clips anything translated outside it.
One duration (0–1 s, 0 = instant, default 0.25 s) and one curve (linear or the CSS ease-in / ease-out / ease-in-out béziers, default ease-in-out) apply to both entering and leaving.
`ValueAnimator` follows the system animator scale; transitions run in wall time, not playback time.

Rejected: a separate "None / Fade / Slide" style setting (duration 0 already means none, and the slide was not what was asked); a crossfade of the whole caption in one TextView (a line that stays would blink whenever a second line stacked on or left); `LayoutTransition` (its bounds animation fights the overlay window's instant resize).

The overlay's box background follows the most opaque line, so a caption appearing from nothing or leaving for nothing fades with its box; without this, the box's padding showed as an empty bar for the whole transition (seen on Waydroid, 2026-12-11).

**Accepted cost:** while one line replaces another, both are briefly in the layout, so the overlay box grows by up to a line during the transition, and its background dips to about half opacity at the crossing, where no line is settled. The box width changes when the widest line has gone, without a transition.
