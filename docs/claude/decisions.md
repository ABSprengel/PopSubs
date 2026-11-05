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

Not an endorsement: it is a confirmed defect, deferred. See [../TODO.md](../TODO.md) item 1 for the
measurement and the planned conversion.
