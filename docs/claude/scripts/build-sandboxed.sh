#!/bin/sh
# Build inside the agent sandbox. Outside the sandbox this is unnecessary — plain
# `sh gradlew <task>` works, which is why this lives in docs/claude/scripts/ and not scripts/.
#
# Why the flags: on Linux the JVM derives java.io.tmpdir from the compiled-in default /tmp and
# ignores $TMPDIR, but the sandbox only permits writes under /tmp/claude*. Without these, the
# Kotlin compiler dies on
#     /tmp/kotlin-compiler-in-*.alive: Read-only file system
# They must be passed on every invocation; the Gradle daemon and the Kotlin compile daemon are
# separate JVMs, so both -D (Gradle) and -P (Kotlin) are required.
#
# Still required as of 2026-08-03 even with ~/.local/share/kotlin writable: without the flags the
# build fails on /tmp/kotlin-compiler-in-*.alive. Verified by running plain `gradlew` sandboxed.
#
# The other half of the fix is filesystem, not flags: ~/.gradle, ~/.cache/gradle and
# ~/.config/.android must be in sandbox.filesystem.allowWrite. See docs/claude/testing.md.

set -eu

cd "$(dirname "$0")/../../.."

# Default to a debug build; any arguments replace the task list entirely.
if [ "$#" -eq 0 ]; then
    set -- assembleDebug
fi

TMP="${TMPDIR:-/tmp}"

exec sh gradlew "$@" \
    -Pkotlin.daemon.jvmargs="-Djava.io.tmpdir=$TMP" \
    -Dorg.gradle.jvmargs="-Djava.io.tmpdir=$TMP"
