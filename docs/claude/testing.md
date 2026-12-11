# Build, run, test

- Kotlin, single module `app`. `compileSdk`/`targetSdk` = 35, `minSdk` = 21.
- Namespace / applicationId: `io.github.absprengel.popsubs` (renamed 2026-08-03, see
  [decisions.md](decisions.md)).

```bash
sh gradlew assembleDebug        # build (`./gradlew` works too)
sh gradlew testDebugUnitTest    # unit tests (JVM, SubtitleParser)
sh gradlew lintDebug            # Android lint; fails the build on any error
sh gradlew --stop               # stop the Gradle daemon (the java process that lingers after a build)
```

**From inside the agent sandbox, use [scripts/build-sandboxed.sh](scripts/build-sandboxed.sh)
instead** — `docs/claude/scripts/build-sandboxed.sh clean assembleDebug`. It takes the same task
list and adds the `java.io.tmpdir` flags a sandboxed build needs (see below). Outside the sandbox
the plain `gradlew` lines above are correct and the script is unnecessary.

Java processes staying resident after a build are normal — they are what make rebuilds fast. There
are two, and `--stop` only ends the first:

- the **Gradle daemon** (`GradleDaemon`), stopped by `sh gradlew --stop`;
- the **Kotlin compile daemon** (`KotlinCompileDaemon`), which is started separately and holds
  itself open with `--daemon-autoshutdownIdleSeconds=7200`, i.e. two hours. It is not affected by
  `--stop`; either wait it out or `pkill -f KotlinCompileDaemon`.

Lint warnings left on purpose: `UseKtx` (style only), `InflateParams` (a `null` root is right for
the overlay window and the settings sheet), `ImplicitSamInstance` on `stopService` (it matches by
component, not identity), `MonochromeLauncherIcon` (themed icon not made), and the dependency-version
warnings, which are an upgrade decision. `MergeRootFrame` (`activity_main.xml`), `Overdraw` (the
overlay box's own background) and `VectorPath` were found already present on `master` on
2026-12-11 and are not yet decided on. Anything else lint reports is new.

`testOptions.unitTests.isReturnDefaultValues` is on so `android.util.Log` stubs don't throw — keep
it if you add anything to `SubtitleParser`.

## Android SDK on this box

The system SDK is incomplete. A writable one lives at `~/Android/Sdk` and is referenced by
`local.properties` (`sdk.dir=/home/anton/Android/Sdk`). `local.properties` is gitignored.

## Release signing

Set up in [README.md](../../README.md#setup--build), which is authoritative.
The part that matters here: Gradle has **no release signingConfig, by design**.
`assembleRelease` yields `app-release-unsigned.apk`, and `scripts/release.sh` signs it with `apksigner`, which prompts for the password.
**Never put a keystore password into `local.properties`, an env var, or the build** — not even "temporarily for a test"; see [decisions.md](decisions.md).
To exercise the script without the real key, point `RELEASE_PROPERTIES` at a properties file naming a throwaway keystore and pipe its password on stdin; `--no-build` skips Gradle.

## Driving Waydroid over adb

Waydroid on this box has adbd enabled, so the whole verification loop can be scripted. The session
must be started by the user (it needs their graphical session): `waydroid session start`, or
`waydroid show-full-ui`. `waydroid status` should then read `RUNNING`.

adb and Gradle both fight the agent sandbox, but for two different reasons, so one fix does not
cover both:

- **adb is a network-namespace problem, not an allowlist one.** The sandbox gets its own network
  namespace, so its `127.0.0.1` is not the host's. A sandboxed `adb` cannot see an adb server
  already running on the host — it reports "daemon not running" and forks its own *inside* the
  namespace, and that throwaway server cannot route to `192.168.240.112` either. Pre-starting the
  server unsandboxed does **not** help; this was tested. Neither does a network allowlist entry:
  `192.168.240.112` is already in the sandbox's `allowedHosts` and `ip route get` still answers
  *Network is unreachable*, because egress is proxied for HTTP/HTTPS while adb is raw TCP on 5555.
  The only thing that works is leaving the sandbox — see below.
- **Gradle is filesystem, not network**, and it is solved — builds now run fully sandboxed. See
  below for what it took.
- **A sandboxed Gradle cannot download anything, and `sandbox.network.allowedDomains` does not
  change that.** The sandbox's egress goes through a proxy announced in the `*_PROXY` variables,
  which the JVM ignores; Gradle resolves DNS directly and gets no answer. Measured 2026-12-10 in one
  sandboxed call: `curl` to `repo.maven.apache.org` through the proxy got 200 with that host allowed,
  while `getent hosts` found nothing. A missing dependency fails as `Could not GET … >
  repo.maven.apache.org` — a DNS failure, not a refused host. Fetch it once outside the sandbox
  (`sh gradlew testDebugUnitTest`, then `sh gradlew --stop`); the cache serves sandboxed builds
  afterwards. Not tried: passing the proxy to Gradle as `-Dhttps.proxyHost`/`Port`, which would also
  need its per-session credentials.

### The `excludedCommands` exclusion (2026-08-03)

`sandbox.excludedCommands` in `.claude/settings.local.json` lists command patterns that run
**outside** the sandbox with no per-call prompt. Patterns use `Bash()` permission-rule syntax. The
entry is a single line:

```json
"excludedCommands": ["adb:*"]
```

So **every** `adb` subcommand runs unsandboxed, `adb shell` included — the whole loop below works
without a `dangerouslyDisableSandbox` override. A narrower list (individual verbs: `adb install:*`,
`adb shell am start:*`, …) was tried first and rejected as not worth the friction, since the
verification loop needs `appops`, `content`, `am start`, `input`, `settings put` and `push` anyway.
The accepted cost: this grants arbitrary command execution on the Waydroid instance.

If an `adb` command reports **`no devices/emulators found`**, suspect the sandbox before suspecting
the device — that is the signature of a sandboxed adb forking its own server inside the netns. It
should not happen while `adb:*` is excluded; if it does, the exclusion is missing or not in effect
(sandbox policy is read at session start). `adb devices` confirms which it is.

Not verified: how the prefix pattern treats a chained command (`adb install x.apk && …`). Issue
them one at a time.

### Building inside the sandbox (2026-08-03)

Verified working — a full `clean assembleDebug` completes with no `dangerouslyDisableSandbox`. It
took four separate fixes, found one at a time because each only surfaced after the previous one
was cleared:

1. **`~/.cache/gradle`**, not `~/.gradle`. This box relocates the Gradle *and* Android homes
   XDG-style while leaving `GRADLE_USER_HOME` / `ANDROID_SDK_HOME` / `ANDROID_USER_HOME` unset, so
   nothing in the environment advertises it. Symptom:
   `~/.cache/gradle/caches/journal-1/journal-1.lock (Read-only file system)`.
2. **`~/.config/.android`** — the debug keystore lives there, not in `~/.android`. AGP reports
   `Unable to create debug keystore in … because it is not writable`, which is misleading: the
   keystore already exists, and what it needs write access for is `debug.keystore.lock` beside it.
3. **`java.io.tmpdir`**, which is *not* a settings fix. On Linux the JVM ignores `$TMPDIR` for this,
   so the Kotlin compiler writes to `/tmp` while the sandbox only permits `/tmp/claude*`. Symptom:
   `/tmp/kotlin-compiler-in-*.alive: Read-only file system`. Handled by
   [scripts/build-sandboxed.sh](scripts/build-sandboxed.sh), which passes both `-D` (Gradle daemon)
   and `-P` (Kotlin compile daemon) — they are separate JVMs and need it separately. Adding `/tmp`
   to `allowWrite` would also work; it was rejected as too broad for a world-writable directory.

So `sandbox.filesystem.allowWrite` must contain `~/.cache/gradle`, `~/.config/.android` and
`~/.local/share/kotlin` (plus `~/.gradle`, which is harmless but does nothing here), and builds
must go through the script.

**Testing a sandbox fix requires stopping the daemons first** (`sh gradlew --stop` and killing
`KotlinCompileDaemon`). A daemon started outside the sandbox keeps working when a sandboxed client
connects to it, so the build passes without ever exercising the sandboxed write path — a false
green. Verify with `pgrep -af "[G]radleDaemon|[K]otlinCompileDaemon"`, **run unsandboxed** — the
sandbox has its own PID namespace (5 visible processes vs 407 on the host), so a sandboxed `pgrep`
or `ps` reports no daemons no matter how many are running. Checking from inside the sandbox is
itself a false green.

4. **`~/.local/share/kotlin`** — without it the Kotlin compile daemon cannot start
   (`kotlin-daemon-client-*.tmp: Read-only file system` → `Could not connect to Kotlin compile
   daemon` → `Using fallback strategy: Compile without Kotlin daemon`) and Gradle silently
   compiles in-process instead. Builds still succeed, so this is easy to miss: the visible symptom
   is only an `exception:` prefix on Kotlin warnings that is absent outside the sandbox. With the
   entry added, the fallback message is gone.

**`Timeout waiting to lock journal cache … in use by another Gradle instance`** means a Gradle
daemon started *outside* the sandbox is alive, even an idle one. Gradle asks the holder to release
the lock over loopback, which cannot cross the sandbox's network namespace, so every sandboxed build
waits a minute and fails. It is not a concurrent build to wait out: stop that daemon with
`sh gradlew --stop` run outside the sandbox (observed 2026-12-10). Check for one with the unsandboxed
`pgrep` described above.

Remaining noise, harmless: `Unable to initialize metrics, ensure ~/.android is writable`. That is
`~/.android`, *not* `~/.config/.android` — an analytics file, unrelated to the keystore.

**Sandboxed builds cannot reuse daemons.** The sandbox tears down its PID namespace when the
command exits, so both the Gradle and Kotlin daemons die with it — `pgrep` (unsandboxed) finds
none after a sandboxed build, while an unsandboxed build leaves one running. Every sandboxed build
therefore pays full daemon startup, and Gradle accumulates `N stopped Daemons could not be reused`
registrations. Nothing to fix; it is the cost of building in the sandbox. Build from outside it if
a tight edit-compile loop matters.

```bash
adb connect 192.168.240.112:5555                       # usually already connected
adb uninstall io.github.absprengel.popsubs             # only if a release-signed build is installed
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell appops set io.github.absprengel.popsubs SYSTEM_ALERT_WINDOW allow   # overlay permission
adb logcat -s MainActivity:V OverlayService:V AndroidRuntime:E                # run in background
```

**A debug build cannot replace a release-signed one.** If the device holds a release APK, `install`
fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE: … signatures do not match`, and neither `-r` nor
`-d` overrides it — only `adb uninstall` first, **which deletes the app's on-device settings**. Ask
before doing that; the settings are usually the state a previous device pass left behind.

Opening a subtitle file needs a `content://` URI — the manifest's `ACTION_VIEW` filters are
`scheme="content"` only, so `file://` will not match. Push a fixture, let MediaStore index it, then
read its id back:

```bash
adb push fixture.vtt /sdcard/Download/
adb shell content call --uri content://media/external/file --method scan_file --arg /sdcard/Download/fixture.vtt
adb shell content query --uri content://media/external/file \
    --projection _id:_display_name --where "_display_name=\\'fixture.vtt\\'"
adb shell am start -a android.intent.action.VIEW -d content://media/external/file/<id> \
    -t text/vtt --grant-read-uri-permission -n io.github.absprengel.popsubs/.MainActivity
```

Notes from doing this:

- **Read state from `logcat`, not `uiautomator dump`.** Dumps take seconds and stall while the
  overlay window is up; the caption broadcasts are logged on every change and are far easier to
  assert on — **but only while the overlay is shown.** `sendSubtitleUpdate` substitutes `""` when
  `isOverlayUIShown` is false and then dedupes against the last value
  ([MainActivity.kt](../../app/src/main/java/io/github/absprengel/popsubs/MainActivity.kt) ~line
  494), so with the overlay off a whole file plays back and logs *one* `Broadcasting caption
  update: ''` line and nothing else. That is not a bug and not a stalled clock. **Tap SHOW OVERLAY
  before asserting on captions in the log**; otherwise assert on a screenshot.
- **Cue timings will not match the file — subtract the post-roll first.** `postRollMs` (default
  `700`, [AppSettings.kt](../../app/src/main/java/io/github/absprengel/popsubs/AppSettings.kt))
  holds the last cue up past its end time so the overlay does not flicker across short gaps
  ([MainActivity.kt](../../app/src/main/java/io/github/absprengel/popsubs/MainActivity.kt) ~line
  740). A 3.0 s cue followed by a 1.0 s gap therefore measures ~3.7 s visible + ~0.3 s blank, and
  playback ends at `last cue end + postRollMs`, not at the last cue end. Measured 2026-08-03:
  3.663 s / 0.305 s, and `[Playback finished]` at `00:12.700` for a file ending at 12.000. Both are
  the feature, not drift — don't go hunting a clock bug.
- `adb shell input tap` needs current coordinates — **the layout moves** when the caption text size
  changes, so re-screenshot after touching settings rather than reusing coordinates.
- The overlay is deliberately hidden whenever the caption is empty, so a screenshot taken in a gap
  between cues shows nothing. Pause *inside* a cue before asserting the overlay is visible.
- Overlays are suppressed over some Settings screens by the system. Test "over another app"
  against something ordinary, e.g. `com.android.deskclock`.
- Force a recreation (to exercise the `onSaveInstanceState` path) with
  `adb shell settings put system font_scale 1.15`, then set it back to `1.0`.

## What to actually verify

`SubtitleParser` (parsing, markup, encodings, the size cap) and `CueTimeline` (which caption shows
when, overlap hand-over) are the JVM-testable units. `CueTimeline`'s overlap rules have a mutation
check, [scripts/mutate-timeline.sh](scripts/mutate-timeline.sh), which breaks each rule in turn and
expects `CueTimelineTest` to go red for every one; run it after changing the timeline or its tests.

Caption transitions (`CaptionLines`) are device-only. Waydroid's `animator_duration_scale` was
observed at `0` (2026-12-11), which makes every transition jump to its end: check it with
`adb shell settings get global animator_duration_scale` before reading a missing fade as a bug, and
put the old value back afterwards. A fade is too short for `screencap`; record with
`adb shell screenrecord --time-limit 5 /sdcard/x.mp4`, pull it, and tile frames of the caption area
with `ffmpeg` (`crop=…,select='gt(scene\,0.0005)',tile=5x8`). In the log, the overlay's
`Hiding overlay view` follows the empty caption by the transition time.

The BOM-stripping regression tests live with the parser (see
[conventions.md](conventions.md)). Everything else — the playback clock, the overlay handshake,
fullscreen rotation — is only observable on a device or emulator; changes there need a real run,
not a green test suite.
