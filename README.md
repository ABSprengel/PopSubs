# PopSubs - Standalone Android Subtitle Player (VTT/SRT)

> **This is a fork** of the original [PopSubs by RyuReyhan](https://github.com/RyuReyhan/PopSubs).
>
> **Heads up:** this fork is **completely AI-assisted** — I honestly don't really know what I'm
> doing here 😅. It builds and runs for me, but treat it accordingly. See the [License](#license)
> below (short version: do whatever you want, no promises).

## Description

PopSubs is an Android application for displaying WebVTT (`.vtt`) and SubRip (`.srt`) subtitle files in a **floating overlay window**, independent of any specific video player. It acts as a **standalone subtitle player**, making it useful when watching videos from sources lacking built-in subtitle support, or when you simply have a separate subtitle file you want to display on your screen.

## What this fork adds

On top of the original, this fork adds:

* **Fixed / tidied main-screen button layout.**
* **Settings bottom sheet** (gear icon) to configure captions and playback, with everything saved between launches.
* **Caption styling:** adjustable text size, text color, and caption box color — applied to the in-app view, the floating overlay, and fullscreen.
* **Playback speed** control (0.5×–2.0×).
* **Timing padding:** show captions earlier (pre-roll) and keep them on screen longer (post-roll).
* **Overlap hand-over:** two lines overlapping for less than a set time (sloppy file timing, or pre-roll reaching into the previous line) are shown one after the other instead of stacked, with the shared time split by text length so both read at the same speed.
* **Line transitions:** caption lines fade in and out, and the remaining lines glide into place when one stacks on or leaves; duration (0–1 s, 0 = instant) and curve (linear, ease in, ease out, ease in-out) are configurable. Follows the system's "remove animations" setting.
* **Keep-screen-awake** is now an on/off setting.
* **Fullscreen presentation mode** (works in landscape) that shows only the caption over a solid, user-chosen background color.
* **Open from other apps:** tap a `.vtt` or `.srt` file in any file manager to open it directly in PopSubs.
* **Skip prev/next cue** buttons to jump between subtitle blocks (also available in fullscreen).
* **Seek buttons** (±5s, ±0.7s, ±0.1s) for quick fine-grained position adjustment.
* **Configurable time format:** choose between `MM:SS.mmm`, `MM:SS`, `H:MM:SS.mmm`, or `H:MM:SS` in Settings.

## Motivation

This project was inspired by the lack of a simple, dedicated **standalone subtitle player for Android** similar to popular desktop applications like **Penguin Subtitle Player**. The goal was to create a lightweight **Android app** focused solely on loading a `.vtt` or `.srt` file and displaying the timed text in a configurable overlay, providing a functional equivalent for mobile users needing such a tool.

## Features

* **Load subtitle files:** Select `.vtt` and `.srt` files via the in-app file picker, or open them directly from any file manager.
* **VTT/SRT parsing:** Supports both WebVTT and SubRip formats with robust timing and text extraction.
* **Playback controls:** Play/Pause, Reset, seek slider, skip prev/next cue buttons, and fine-grained seek buttons (±5s, ±0.7s, ±0.1s).
* **Adjustable speed:** 0.5×–2.0× playback speed.
* **Configurable time format:** `MM:SS.mmm`, `MM:SS`, `H:MM:SS.mmm`, or `H:MM:SS` — with a live example in Settings.
* **Configurable captions:** Text size, text color, caption box color, pre-roll/post-roll timing padding, overlap hand-over, and line transitions.
* **Keep screen awake:** Optional setting that prevents the screen from sleeping during active playback.
* **Fullscreen mode:** A distraction-free fullscreen/landscape view showing captions over a solid background color.
* **Floating overlay window:** Displays the current subtitle text in a system overlay that floats above other applications (similar in concept to the **Penguin Subtitle Player** overlay).
* **Overlay toggle:** Easily hide or show the floating overlay using a button in the main app.

## Setup & Build

There are two ways to get the app:

1.  **Build from Source (Recommended for Developers):**
    * Clone this repository.
    * Open the project in a recent version of Android Studio, or run `sh gradlew assembleDebug`
      (the checked-in `gradlew` is not marked executable, so invoke it via `sh`).
    * Run on an Android device or emulator (API 21+).
    * Unit tests: `sh gradlew testDebugUnitTest` (covers the VTT/SRT parsers and caption timing).

    Debug builds need no extra setup and no password; they are signed with Android's standard debug key.

    `sh gradlew assembleRelease` always produces an **unsigned** release APK.
    To get a signed one, run `bash scripts/release.sh`: it builds the release APK, asks for the keystore password, signs it with `apksigner`, and writes `app/build/outputs/apk/release/app-release.apk`.
    It needs these two keys in `local.properties` (gitignored; never commit it or the keystore):

    ```properties
    signing.storeFile=/absolute/path/to/keystore.jks   # or a path relative to the repo root
    signing.keyAlias=…
    ```

    The password is never stored: don't add it to `local.properties` or the build files.
    To create a keystore: `keytool -genkeypair -v -keystore app/popsubs.jks -storetype PKCS12 -alias popsubs -keyalg RSA -keysize 4096 -validity 10000`.

2.  **Download Pre-built APK (easiest):**
    * Go to the **[Releases page](../../releases/latest)** and download `app-release.apk`.
    * On your Android device, open the downloaded file to install it.
    * If prompted, enable **"Install from unknown sources"** (or *"Install unknown apps"*) for your browser/file manager in Settings → Security.

    > **Upgrading from v1.2 or earlier:** the app's package name changed from
    > `com.example.simplevttplayer` to `io.github.absprengel.popsubs`, so Android treats the new
    > build as a different app and will not upgrade the old one in place. **Uninstall the old
    > PopSubs first.** Your settings are stored per-package and do not carry over.

## Usage

1.  Launch PopSubs, or tap a `.vtt` / `.srt` file in your file manager to open it directly.
2.  Use **Play/Pause**, **Reset**, the seek **slider**, **⏮/⏭** cue buttons, and the **±** seek buttons to control playback.
3.  Tap the **gear** icon to open Settings (caption size/colors, playback speed, time format, screen-awake, timing padding, fullscreen background).
4.  Tap the **fullscreen** icon for a distraction-free caption view; tap the screen for controls, press Back to exit.
5.  Tap **Show Overlay** (grant permission if needed) to float the subtitles over other apps; **Hide Overlay**, or **Stop** in its notification, removes them.

## Known Issues / Limitations

* Captions are shown as plain text: styling markup (VTT voice/class tags, `<i>`, `<font>`, SRT `{\an8}` positioning) is stripped rather than rendered, and cue positioning is ignored.
* Playback is simulated; **not** synchronized with external video/audio players.
* Basic error handling for malformed files.
* Overlay cannot be repositioned, and fullscreen backgrounds are solid colors only.
* While the floating overlay is up, Android shows a persistent "Captions are floating" notification.
  It is what keeps the overlay alive while you are in another app; its **Stop** button hides the
  overlay. On Android 13+ PopSubs asks for notification permission the first time you show the
  overlay — declining it hides the notification but not the overlay.
* The overlay ends when PopSubs itself is closed (swiped from Recents), since the caption timer runs
  inside the app. Aggressive OEM battery savers may still stop it; this is untested on real phones.
* The overlay hides itself whenever no caption is active. Long silences therefore make it vanish
  and reappear; raising the **post-roll** padding in Settings bridges the short gaps (it defaults
  to 0.7 s for that reason).

## License

Do whatever you want with it — use it, change it, ship it, sell it, no need to ask.
It comes with **no warranty and no promises**; if it breaks, you get to keep both pieces.

This fork is released into the public domain under [The Unlicense](LICENSE). The original project
belongs to [RyuReyhan](https://github.com/RyuReyhan/PopSubs) — please respect the original author's
terms for anything upstream.

## Keywords

Android, Subtitle Player, VTT Player, SRT Player, Standalone Subtitle Player, Floating Subtitles, Overlay Subtitles, Subtitle Overlay App, Penguin Subtitle Player Alternative, PopSubs
