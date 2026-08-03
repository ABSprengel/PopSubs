package io.github.absprengel.popsubs

import android.util.Log

/**
 * Debug-only logging.
 *
 * Release builds run with `isMinifyEnabled = false`, so there is no ProGuard pass to strip
 * `Log.d` calls — they, and the string interpolation that feeds them, would otherwise ship and
 * run in release. That matters most in the playback loop, which ticks 20×/s, and in the overlay,
 * which logs every broadcast it receives. Taking the message as a lambda means it is not even
 * built unless the log is actually emitted.
 *
 * `Log.w` / `Log.e` are deliberately left as they are: they fire on real error paths and are
 * worth having in a release bug report.
 */
internal inline fun logD(tag: String, message: () -> String) {
    if (BuildConfig.DEBUG) Log.d(tag, message())
}
