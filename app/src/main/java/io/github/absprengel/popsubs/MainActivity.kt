package io.github.absprengel.popsubs

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.util.Locale
import java.util.concurrent.Executors
import android.os.Build
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.slider.Slider
import com.google.android.material.slider.Slider.OnSliderTouchListener
import com.google.android.material.switchmaterial.SwitchMaterial
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup

// Settings accessors (extension properties on Context)
import io.github.absprengel.popsubs.AppSettings.captionTextSizeSp
import io.github.absprengel.popsubs.AppSettings.captionTextColor
import io.github.absprengel.popsubs.AppSettings.captionBoxColor
import io.github.absprengel.popsubs.AppSettings.playbackSpeed
import io.github.absprengel.popsubs.AppSettings.keepScreenOn
import io.github.absprengel.popsubs.AppSettings.preRollMs
import io.github.absprengel.popsubs.AppSettings.postRollMs
import io.github.absprengel.popsubs.AppSettings.fullscreenBgColor
import io.github.absprengel.popsubs.AppSettings.timeFormatIndex
import io.github.absprengel.popsubs.AppSettings.overlapLimitMs
import io.github.absprengel.popsubs.AppSettings.transitionMs
import io.github.absprengel.popsubs.AppSettings.transitionCurve

class MainActivity : AppCompatActivity() {

    // --- Constants ---
    companion object {
        /** Key of the single line a status placeholder is shown as; cue keys are indices ≥ 0. */
        private const val STATUS_LINE_KEY = -1
        private val TAG: String = MainActivity::class.java.simpleName

        private const val STATE_URI = "state_subtitle_uri"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_FULLSCREEN = "state_fullscreen"
    }

    private lateinit var overlayPermissionLauncher: ActivityResultLauncher<Intent>

    // --- UI Elements ---
    private lateinit var buttonSelectFile: MaterialButton
    private lateinit var buttonSettings: MaterialButton
    private lateinit var buttonFullscreen: MaterialButton
    private lateinit var textViewFilePath: TextView
    private lateinit var textViewCurrentTime: TextView
    private lateinit var captionLines: CaptionLines
    private lateinit var buttonPlayPause: MaterialButton
    private lateinit var buttonReset: MaterialButton
    private lateinit var buttonLaunchOverlay: MaterialButton
    private lateinit var sliderPlayback: Slider

    // Skip controls + seek buttons
    private lateinit var buttonPrevCue: MaterialButton
    private lateinit var buttonNextCue: MaterialButton
    private val seekButtons = mutableListOf<MaterialButton>()

    // Fullscreen UI
    private lateinit var fullscreenContainer: View
    private lateinit var captionLinesFullscreen: CaptionLines
    private lateinit var fullscreenControls: View
    private lateinit var buttonFsPlayPause: MaterialButton
    private lateinit var buttonFsPrev: MaterialButton
    private lateinit var buttonFsNext: MaterialButton
    private lateinit var buttonFsExit: MaterialButton

    // --- Subtitle Data ---
    private var subtitleCues: List<SubtitleCue> = emptyList()

    /** Which cues show when; rebuilt by [rebuildTimeline] whenever the cues or timing settings change. */
    private var timeline: CueTimeline = CueTimeline.EMPTY
    private var selectedFileUri: Uri? = null

    /** Latest end time across all cues — cues are sorted by *start*, so last() is not the end. */
    private var durationMs: Long = 0L

    // --- Playback & UI State ---
    private val handler = Handler(Looper.getMainLooper())
    private val parseExecutor = Executors.newSingleThreadExecutor()
    private var isPlaying = false
    private var startTimeNanos: Long = 0L
    private var pausedElapsedTimeMillis: Long = 0L
    private var currentCueIndex: Int = -1
    private var wasPlayingBeforeSeek = false
    // Starts false: nothing is shown over other apps until the user asks for it.
    private var isOverlayUIShown = false
    private var isFullscreen = false

    /** Last caption broadcast to the overlay, so we only broadcast on an actual change. */
    private var lastSentCaption: List<CaptionLines.Line>? = null

    /**
     * The caption for the current position, one line per cue, or empty when no cue is shown. Kept
     * separately from the views because those also carry status placeholders, which are not
     * captions — see [setStatusText]. This is the single source of truth for what the overlay
     * should show.
     */
    private var currentLines: List<CaptionLines.Line> = emptyList()

    /** A status placeholder, not a caption, is on screen; see [setStatusText]. */
    private var statusShown = true

    /**
     * Bumped by every [loadSubtitleFromUri]. A parse result carries the value it started with and
     * is dropped if a newer load has begun since, so it cannot install its cues or toast over the
     * file the user picked after it.
     */
    private var loadGeneration = 0

    /** Position to seek to once the restored file finishes parsing; see [onSaveInstanceState]. */
    private var pendingRestorePositionMs: Long? = null

    /** The overlay service asks for the current state once its own receiver is live. */
    private val overlayStateRequestReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            logD(TAG) { "Overlay requested current state." }
            sendStyleUpdate()
            lastSentCaption = null // force the caption through, unchanged or not
            sendSubtitleUpdate(currentLines)
        }
    }

    /**
     * The service stopped itself — the notification's stop button, or a failed start. Without
     * this the toggle would still read "Hide Overlay" over an overlay that is gone.
     */
    private val overlayStoppedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            logD(TAG) { "Overlay service stopped itself." }
            isOverlayUIShown = false
            lastSentCaption = null
            updateOverlayButtonState()
        }
    }

    /**
     * API 33+: the foreground-service notification, and its stop button, need this granted. The
     * service is already running by the time the answer comes back, so a grant re-posts it.
     */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            logD(TAG) { "POST_NOTIFICATIONS granted: $granted" }
            if (granted && isOverlayUIShown) {
                ContextCompat.startForegroundService(
                    this,
                    Intent(this, OverlayService::class.java)
                        .setAction(OverlayService.ACTION_REPOST_NOTIFICATION)
                )
            }
        }

    // --- File Selection Launcher ---
    private val selectSubtitleFileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.also { uri -> loadSubtitleFromUri(uri) }
        } else {
            Toast.makeText(this, R.string.toast_selection_cancelled, Toast.LENGTH_SHORT).show()
        }
    }

    // --- Activity Lifecycle ---
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main) // Uses layout with Material components
        setSupportActionBar(findViewById(R.id.toolbar))

        overlayPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (checkOverlayPermission()) {
                logD(TAG) { "Overlay perm granted post-settings." }
                startOverlayService()
            } else {
                Log.w(TAG, "Overlay perm not granted post-settings.")
                Toast.makeText(this, R.string.toast_overlay_permission_required, Toast.LENGTH_SHORT).show()
                // Permission refused, so no overlay is showing — keep the toggle honest.
                isOverlayUIShown = false
                updateOverlayButtonState()
            }
        }

        // Init UI Elements
        buttonSelectFile = findViewById(R.id.buttonSelectFile)
        buttonSettings = findViewById(R.id.buttonSettings)
        buttonFullscreen = findViewById(R.id.buttonFullscreen)
        textViewFilePath = findViewById(R.id.textViewFilePath)
        textViewCurrentTime = findViewById(R.id.textViewCurrentTime)
        captionLines = CaptionLines(findViewById(R.id.captionLines))
        buttonPlayPause = findViewById(R.id.buttonPlayPause)
        buttonReset = findViewById(R.id.buttonReset)
        buttonLaunchOverlay = findViewById(R.id.buttonLaunchOverlay)
        sliderPlayback = findViewById(R.id.sliderPlayback) // Use Slider ID

        buttonPrevCue = findViewById(R.id.buttonPrevCue)
        buttonNextCue = findViewById(R.id.buttonNextCue)

        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        captionLinesFullscreen = CaptionLines(findViewById(R.id.captionLinesFullscreen))
        fullscreenControls = findViewById(R.id.fullscreenControls)
        buttonFsPlayPause = findViewById(R.id.buttonFsPlayPause)
        buttonFsPrev = findViewById(R.id.buttonFsPrev)
        buttonFsNext = findViewById(R.id.buttonFsNext)
        buttonFsExit = findViewById(R.id.buttonFsExit)

        // Set Listeners
        buttonSelectFile.setOnClickListener { openFilePicker() }
        buttonSettings.setOnClickListener { showSettingsSheet() }
        buttonFullscreen.setOnClickListener { enterFullscreen() }
        buttonPlayPause.setOnClickListener { togglePlayPause() }
        buttonReset.setOnClickListener { resetPlayback() }
        buttonPrevCue.setOnClickListener { skipToCue(-1) }
        buttonNextCue.setOnClickListener { skipToCue(+1) }
        buttonFsPrev.setOnClickListener { skipToCue(-1) }
        buttonFsNext.setOnClickListener { skipToCue(+1) }
        listOf(
            R.id.buttonSeekM5s  to -5000L,
            R.id.buttonSeekM07s to  -700L,
            R.id.buttonSeekM01s to  -100L,
            R.id.buttonSeekP01s to   100L,
            R.id.buttonSeekP07s to   700L,
            R.id.buttonSeekP5s  to  5000L
        ).forEach { (id, delta) ->
            val btn = findViewById<MaterialButton>(id)
            btn.setOnClickListener { seekBy(delta) }
            seekButtons.add(btn)
        }
        buttonLaunchOverlay.setOnClickListener { setOverlayShown(!isOverlayUIShown) }
        setupSliderListener() // Setup listener for the Slider

        // Fullscreen listeners
        fullscreenContainer.setOnClickListener { toggleFullscreenControls() }
        buttonFsPlayPause.setOnClickListener { togglePlayPause() }
        buttonFsExit.setOnClickListener { exitFullscreen() }

        // Back button: leave fullscreen first if active
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    exitFullscreen()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        // Initial state
        buttonLaunchOverlay.isEnabled = false
        sliderPlayback.isEnabled = false
        setPlayButtonState(false) // Ensure correct initial icon
        updateOverlayButtonState()
        applyCaptionStyle()       // Apply saved caption look
        setStatusText(getString(R.string.caption_placeholder))

        LocalBroadcastManager.getInstance(this).registerReceiver(
            overlayStateRequestReceiver, IntentFilter(OverlayService.ACTION_REQUEST_STATE)
        )
        LocalBroadcastManager.getInstance(this).registerReceiver(
            overlayStoppedReceiver, IntentFilter(OverlayService.ACTION_OVERLAY_STOPPED)
        )

        // Fullscreen does not depend on a loaded file, so it comes back at once.
        if (savedInstanceState?.getBoolean(STATE_FULLSCREEN) == true) enterFullscreen()

        // A recreation the configChanges list does not cover (locale, dark mode, font scale)
        // delivers the same ACTION_VIEW intent again. Reloading from the intent would drop the
        // user back to 00:00, so a restored instance goes through the saved state instead, which
        // carries the position with it.
        val restoredUri = savedInstanceState?.getString(STATE_URI)
        if (restoredUri != null) {
            loadSubtitleFromUri(
                Uri.parse(restoredUri),
                restorePositionMs = savedInstanceState.getLong(STATE_POSITION_MS)
            )
        } else {
            handleViewIntent(intent)
        }
    }

    /**
     * Preserve the loaded file, the playback position and fullscreen across recreation. Nothing
     * else here is worth restoring: playback always resumes paused, and everything
     * user-configurable already lives in [AppSettings].
     *
     * The URI's read grant survives a configuration change, but not process death — a restore
     * from Recents after the process was killed will fail the load and report it as such, which
     * is the same outcome as reloading from the intent would have had.
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_FULLSCREEN, isFullscreen)
        selectedFileUri?.let {
            outState.putString(STATE_URI, it.toString())
            outState.putLong(
                STATE_POSITION_MS,
                if (isPlaying) currentMediaMs() else pausedElapsedTimeMillis
            )
        }
    }

    /**
     * launchMode is `singleTask`, so opening a second file always lands here rather than creating
     * another instance. That matters beyond tidiness: two live instances both register
     * [overlayStateRequestReceiver], so both answer the overlay's startup handshake, and the stale
     * one — which has no file — would answer with an empty caption. Which reply won was decided by
     * receiver registration order. Verified on a device: a file opened from a file manager while
     * PopSubs was running really did produce a second instance.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        intent.data?.let { loadSubtitleFromUri(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(updateRunnable)
        parseExecutor.shutdownNow()
        LocalBroadcastManager.getInstance(this).unregisterReceiver(overlayStateRequestReceiver)
        LocalBroadcastManager.getInstance(this).unregisterReceiver(overlayStoppedReceiver)
        // The playback clock lives in this activity, so an overlay outliving it would freeze on
        // its last caption. Foreground status protects it while backgrounded, not past this.
        stopOverlayService()
        // Ensure screen on flag is cleared if activity is destroyed
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        logD(TAG) { "onDestroy: Stopped service & cleared keep screen on flag." }
    }

    // --- Slider Setup ---
    private fun setupSliderListener() {
        sliderPlayback.setLabelFormatter { value -> formatTime(value.toLong()) }
        sliderPlayback.addOnChangeListener { _, value, fromUser ->
            if (fromUser) { textViewCurrentTime.text = formatTime(value.toLong()) }
        }
        sliderPlayback.addOnSliderTouchListener(object : OnSliderTouchListener {
            @SuppressLint("RestrictedApi")
            override fun onStartTrackingTouch(slider: Slider) {
                wasPlayingBeforeSeek = isPlaying
                if (isPlaying) { pausePlayback() }
                logD(TAG) { "Slider touch started." }
            }
            @SuppressLint("RestrictedApi")
            override fun onStopTrackingTouch(slider: Slider) {
                val seekToMillis = slider.value.toLong()
                logD(TAG) { "Seek finished via Slider at: $seekToMillis ms" }
                seekTo(seekToMillis)
                if (wasPlayingBeforeSeek) { startPlayback() }
                else { setPlayButtonState(false) } // Ensure icon is Play if not resuming
            }
        })
    }

    // --- File Handling & Parsing ---
    @SuppressLint("Range") private fun getFileName(uri: Uri): String? { var f: String? = null; try { contentResolver.query(uri, null, null, null, null)?.use { c -> if (c.moveToFirst()) { val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i != -1) f = c.getString(i) } } } catch (e: Exception) { Log.e(TAG, "getFileName error: $uri", e) }; if (f == null) { f = uri.path; val cut = f?.lastIndexOf('/'); if (cut != -1 && cut != null) { f = f?.substring(cut + 1) } }; return f }
    private fun openFilePicker() { val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }; selectSubtitleFileLauncher.launch(i) }

    /**
     * [restorePositionMs] is set only by the recreation path. Every load replaces the pending
     * position with its own, so a restore that is superseded before it finishes cannot hand its
     * position to the file opened after it.
     */
    private fun loadSubtitleFromUri(uri: Uri, restorePositionMs: Long? = null) {
        loadGeneration++
        pendingRestorePositionMs = restorePositionMs
        selectedFileUri = uri
        val fileName = getFileName(uri)
        resetPlayback()
        if (fileName == null) {
            Toast.makeText(this, R.string.toast_no_filename, Toast.LENGTH_SHORT).show()
            resetPlaybackStateOnError()
            textViewFilePath.text = getString(R.string.file_label_unknown)
            return
        }
        textViewFilePath.text = getString(R.string.file_label, fileName)
        // Extension first, then the provider's MIME type; content sniffing is the last resort and
        // happens on the background thread once the text has been read.
        val format = SubtitleParser.formatForFileName(fileName)
            ?: SubtitleParser.formatForMimeType(contentResolver.getType(uri))
        loadAndParseSubtitleFile(uri, format, fileName)
    }

    /**
     * Read + parse off the main thread (a content provider can be slow regardless of file size),
     * then apply the result back on the UI thread.
     */
    private fun loadAndParseSubtitleFile(uri: Uri, format: SubtitleParser.Format?, fileName: String) {
        logD(TAG) { "Loading subtitle file: $uri (format hint: $format)" }
        setStatusText(getString(R.string.caption_loading))
        // Drop the previous file's state now: the load is async, and leaving the transport live
        // would let the user start playing cues that are about to be replaced.
        subtitleCues = emptyList()
        rebuildTimeline()
        durationMs = 0L
        setControlsEnabled(false)
        val generation = loadGeneration
        parseExecutor.execute {
            val outcome: Result<Pair<SubtitleParser.Format, SubtitleParser.Result>> = runCatching {
                val text = contentResolver.openInputStream(uri)?.use { SubtitleParser.readText(it) }
                    ?: throw StreamUnavailableException()
                val resolved = format ?: SubtitleParser.detectFormat(text)
                    ?: throw UnsupportedFormatException()
                resolved to SubtitleParser.parse(text, resolved)
            }
            handler.post {
                if (isFinishing || isDestroyed) return@post
                if (generation != loadGeneration) {
                    logD(TAG) { "Discarding stale load of $fileName (superseded)." }
                    return@post
                }
                outcome.fold(
                    onSuccess = { (resolved, result) -> onSubtitlesParsed(resolved, result) },
                    onFailure = { e -> onSubtitleLoadFailed(e, fileName) }
                )
            }
        }
    }

    private class UnsupportedFormatException : Exception()
    private class StreamUnavailableException : Exception()

    private fun onSubtitlesParsed(format: SubtitleParser.Format, result: SubtitleParser.Result) {
        when (result.error) {
            SubtitleParser.ParseError.BAD_VTT_HEADER ->
                Toast.makeText(this, R.string.toast_bad_vtt_header, Toast.LENGTH_LONG).show()
            SubtitleParser.ParseError.FAILED ->
                Toast.makeText(this, R.string.toast_parse_error, Toast.LENGTH_LONG).show()
            null -> Unit
        }
        subtitleCues = result.cues
        rebuildTimeline()
        if (subtitleCues.isEmpty()) {
            if (result.error == null) {
                Toast.makeText(this, R.string.toast_no_cues, Toast.LENGTH_LONG).show()
            }
            resetPlaybackStateOnError()
            return
        }
        Toast.makeText(
            this,
            resources.getQuantityString(
                R.plurals.toast_cues_loaded, subtitleCues.size, format.name, subtitleCues.size
            ),
            Toast.LENGTH_SHORT
        ).show()

        durationMs = subtitleCues.maxOf { it.endTimeMs }
        setControlsEnabled(true)
        sliderPlayback.valueFrom = 0.0f
        sliderPlayback.valueTo = durationMs.toFloat()
        sliderPlayback.value = 0.0f
        setStatusText(getString(R.string.caption_ready))
        textViewCurrentTime.text = formatTime(0)
        setPlayButtonState(false)
        sendSubtitleUpdate(emptyList())

        // Restoring after a recreation: the file is back, now put the position back too. Position 0
        // needs no seek — and seeking there would replace the "[Ready to play]" placeholder with an
        // empty caption, which looks like the file failed to load.
        pendingRestorePositionMs?.let { position ->
            pendingRestorePositionMs = null
            if (position > 0L) seekTo(position.coerceIn(0L, durationMs))
        }
    }

    private fun onSubtitleLoadFailed(error: Throwable, fileName: String) {
        Log.e(TAG, "Load/parse error for $fileName", error)
        when (error) {
            is UnsupportedFormatException -> {
                Toast.makeText(this, getString(R.string.toast_not_subtitle, fileName), Toast.LENGTH_LONG).show()
                resetPlaybackStateOnError()
                textViewFilePath.text = getString(R.string.file_label_unsupported, fileName)
                return
            }
            is StreamUnavailableException ->
                Toast.makeText(this, R.string.toast_stream_failed, Toast.LENGTH_LONG).show()
            is SubtitleParser.FileTooLargeException -> Toast.makeText(
                this,
                getString(R.string.toast_file_too_large, fileName, error.limitBytes / (1024 * 1024)),
                Toast.LENGTH_LONG
            ).show()
            else -> {
                val message = error.message ?: error.javaClass.simpleName
                Toast.makeText(this, getString(R.string.toast_load_error, message), Toast.LENGTH_LONG).show()
            }
        }
        resetPlaybackStateOnError()
    }

    // --- Overlay Permission and Service Handling ---

    /** Show or hide the floating overlay, tearing the service down when it is switched off. */
    private fun setOverlayShown(shown: Boolean) {
        isOverlayUIShown = shown
        updateOverlayButtonState()
        if (shown) {
            logD(TAG) { "Overlay ON" }
            Toast.makeText(this, R.string.toast_overlay_shown, Toast.LENGTH_SHORT).show()
            handleLaunchOverlayClick()
            sendSubtitleUpdate(currentLines)
        } else {
            logD(TAG) { "Overlay OFF" }
            Toast.makeText(this, R.string.toast_overlay_hidden, Toast.LENGTH_SHORT).show()
            sendSubtitleUpdate(emptyList())
            stopOverlayService()
        }
    }

    private fun updateOverlayButtonState() {
        buttonLaunchOverlay.setText(if (isOverlayUIShown) R.string.hide_overlay else R.string.show_overlay)
    }

    private fun handleLaunchOverlayClick() { logD(TAG) { "Ensuring overlay service started." }; if (checkOverlayPermission()) startOverlayService() else requestOverlayPermission() }
    private fun checkOverlayPermission(): Boolean { val has = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(this) else true; logD(TAG) { "Overlay perm status: $has" }; return has }
    private fun requestOverlayPermission() { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) { logD(TAG) { "Requesting overlay perm." }; Toast.makeText(this, R.string.toast_overlay_permission_needed, Toast.LENGTH_LONG).show(); val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")); try { overlayPermissionLauncher.launch(i) } catch (e: Exception) { Log.e(TAG, "Can't launch overlay settings", e); Toast.makeText(this, R.string.toast_overlay_settings_failed, Toast.LENGTH_SHORT).show() } } }
    private fun startOverlayService() {
        if (!checkOverlayPermission()) { Log.w(TAG, "Start service denied (no perm)"); requestOverlayPermission(); return }
        logD(TAG) { "Starting OverlayService..." }
        try {
            requestNotificationPermissionIfNeeded()
            ContextCompat.startForegroundService(this, Intent(this, OverlayService::class.java))
            lastSentCaption = null // fresh service — let the next update through
            sendStyleUpdate()
        } catch (e: Exception) {
            Log.e(TAG, "Can't start OverlayService", e)
            Toast.makeText(this, R.string.toast_overlay_start_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Asked once per overlay start until granted or permanently denied; denial is harmless. */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val perm = android.Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) return
        notificationPermissionLauncher.launch(perm)
    }

    private fun stopOverlayService() {
        logD(TAG) { "Stopping OverlayService..." }
        stopService(Intent(this, OverlayService::class.java))
        lastSentCaption = null
    }

    /**
     * Push a caption to the overlay. Skipped when the lines are unchanged — the playback loop ticks
     * 20×/s and most ticks carry the same caption. [animate] is true only for changes that playback
     * itself produced; a seek or a state reply replaces the caption at once.
     */
    private fun sendSubtitleUpdate(lines: List<CaptionLines.Line>, animate: Boolean = false) {
        val toSend = if (isOverlayUIShown) lines else emptyList()
        if (toSend == lastSentCaption) return
        lastSentCaption = toSend
        logD(TAG) { "Broadcasting caption update: '${toSend.joinToString("\n") { it.text }}'" }
        val i = Intent(OverlayService.ACTION_UPDATE_SUBTITLE).apply {
            putExtra(OverlayService.EXTRA_LINE_KEYS, toSend.map { it.key }.toIntArray())
            putExtra(OverlayService.EXTRA_LINE_TEXTS, toSend.map { it.text }.toTypedArray())
            putExtra(OverlayService.EXTRA_ANIMATE, animate)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(i)
    }

    /** Broadcast the current caption style so the floating overlay restyles live. */
    private fun sendStyleUpdate() {
        val i = Intent(OverlayService.ACTION_UPDATE_STYLE).apply {
            putExtra(OverlayService.EXTRA_TEXT_SIZE, captionTextSizeSp)
            putExtra(OverlayService.EXTRA_TEXT_COLOR, captionTextColor)
            putExtra(OverlayService.EXTRA_BOX_COLOR, captionBoxColor)
            putExtra(OverlayService.EXTRA_TRANSITION_MS, transitionMs)
            putExtra(OverlayService.EXTRA_TRANSITION_CURVE, transitionCurve)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(i)
    }

    // --- Playback Control ---
    private fun togglePlayPause() { if (isPlaying) pausePlayback() else startPlayback() }

    /** Recompute the clock origin from the current media position + speed. */
    private fun rebaseClock() {
        val speed = playbackSpeed
        startTimeNanos = System.nanoTime() - ((pausedElapsedTimeMillis / speed) * 1_000_000.0).toLong()
    }

    /** Current media-time position in ms, taking playback speed into account. */
    private fun currentMediaMs(): Long {
        val speed = playbackSpeed
        return ((System.nanoTime() - startTimeNanos) / 1_000_000.0 * speed).toLong()
    }

    /** Apply the keep-screen-on window flag based on the user setting + playback state. */
    private fun applyKeepScreenFlag() {
        if (isPlaying && keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun startPlayback() {
        if (subtitleCues.isEmpty()) return
        // Play at the end starts over, as in a media player. Resuming from there finished again
        // on the next tick, so the button did nothing until Reset.
        if (pausedElapsedTimeMillis >= durationMs + postRollMs) {
            pausedElapsedTimeMillis = 0L
            currentCueIndex = -1
            if (!sliderPlayback.isPressed) sliderPlayback.value = 0.0f
        }
        isPlaying = true
        setPlayButtonState(true) // Set icon to Pause
        applyKeepScreenFlag()

        rebaseClock()
        val lines = linesAt(pausedElapsedTimeMillis)
        // Also replaces any status placeholder still on screen ("[Ready to play]"): once playing,
        // the views show captions, and updateRunnable only repaints when the lines change.
        setCaptionLines(lines, animate = false)
        sendSubtitleUpdate(lines)
        handler.post(updateRunnable)
    }

    private fun pausePlayback() {
        if (!isPlaying) return
        isPlaying = false
        setPlayButtonState(false) // Set icon to Play
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Update paused time only when actually pausing
        pausedElapsedTimeMillis = currentMediaMs()
        handler.removeCallbacks(updateRunnable)
    }

    /** Enable/disable everything that only makes sense once a file is loaded. */
    private fun setControlsEnabled(enabled: Boolean) {
        buttonPlayPause.isEnabled = enabled
        buttonReset.isEnabled = enabled
        buttonLaunchOverlay.isEnabled = enabled
        buttonPrevCue.isEnabled = enabled
        buttonNextCue.isEnabled = enabled
        seekButtons.forEach { it.isEnabled = enabled }
        sliderPlayback.isEnabled = enabled
    }

    private fun resetPlayback() {
        if (isPlaying) { handler.removeCallbacks(updateRunnable); isPlaying = false }
        pausedElapsedTimeMillis = 0L
        startTimeNanos = 0L
        currentCueIndex = -1
        val cuesLoaded = subtitleCues.isNotEmpty()
        setStatusText(getString(if (cuesLoaded) R.string.caption_ready else R.string.caption_select_file))
        textViewCurrentTime.text = formatTime(0)
        setPlayButtonState(false) // Set icon to Play
        setControlsEnabled(cuesLoaded)
        sliderPlayback.value = 0.0f // Reset Slider value
        sendSubtitleUpdate(emptyList()) // Clear the overlay text

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        logD(TAG) { "Playback reset, screen allowed to turn off." }
    }

    private fun resetPlaybackStateOnError() {
        subtitleCues = emptyList()
        selectedFileUri = null
        durationMs = 0L
        currentCueIndex = -1
        // Every failed load ends here — including the ones that never reach the parser. Drop any
        // pending restore with it, or the position would be applied to whatever is opened next.
        pendingRestorePositionMs = null
        setControlsEnabled(false)
        sliderPlayback.value = 0.0f // Reset Slider value
        setStatusText(getString(R.string.caption_error))
        textViewCurrentTime.text = formatTime(0)
        // textViewFilePath is left alone: every caller has already set it to name the file.
        sendSubtitleUpdate(emptyList())

        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        logD(TAG) { "Error state reset, screen allowed to turn off." }
    }

    private fun skipToCue(delta: Int) {
        if (subtitleCues.isEmpty()) return
        val now = if (isPlaying) currentMediaMs() else pausedElapsedTimeMillis
        // Both directions are derived from the current position rather than a stored index, so
        // skipping stays correct after a slider drag or a seek button.
        // Cue positions are the timeline's seek targets, not the file's start times: overlap
        // hand-over can move where a cue is actually shown.
        val target = if (delta > 0) {
            subtitleCues.indices.firstOrNull { timeline.seekTargetMs(it) > now } ?: -1
        } else {
            // Inside a cue, step to the one before it; in a gap, jump back to the cue that just
            // played. Deriving this from `now` alone would stick: seeking to a cue's start leaves
            // the clock just past that start, so it would keep resolving to the same cue.
            val inCue = findCueIndexForTime(now)
            if (inCue >= 0) inCue - 1
            else subtitleCues.indices.lastOrNull { timeline.seekTargetMs(it) < now } ?: -1
        }
        if (target < 0) return
        seekTo(timeline.seekTargetMs(target), target)
    }

    private fun seekBy(deltaMs: Long) {
        if (subtitleCues.isEmpty()) return
        val now = if (isPlaying) currentMediaMs() else pausedElapsedTimeMillis
        seekTo((now + deltaMs).coerceIn(0L, durationMs))
    }

    /**
     * Move the playback clock to [targetMs] and refresh every view that reflects position.
     * [cueIndex] is the already-known cue at that position, or null to look it up.
     */
    private fun seekTo(targetMs: Long, cueIndex: Int? = null) {
        pausedElapsedTimeMillis = targetMs
        currentCueIndex = cueIndex ?: findCueIndexForTime(targetMs)
        textViewCurrentTime.text = formatTime(targetMs)
        val lines = linesAt(targetMs)
        setCaptionLines(lines, animate = false)
        sendSubtitleUpdate(lines)
        rebaseClock()
        if (!sliderPlayback.isPressed) {
            sliderPlayback.value = targetMs.toFloat()
                .coerceIn(sliderPlayback.valueFrom, sliderPlayback.valueTo)
        }
        if (!isPlaying) setPlayButtonState(false)
    }

    // Helper function to change Play/Pause button icon and text (both windowed + fullscreen)
    private fun setPlayButtonState(playing: Boolean) {
        val label = getString(if (playing) R.string.pause else R.string.play)
        val iconRes = if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow
        buttonPlayPause.text = label
        buttonPlayPause.icon = ContextCompat.getDrawable(this, iconRes)
        buttonFsPlayPause.text = label
        buttonFsPlayPause.icon = ContextCompat.getDrawable(this, iconRes)
    }

    /** Update the caption in both the windowed view and the fullscreen view. */
    private fun setCaptionLines(lines: List<CaptionLines.Line>, animate: Boolean) {
        currentLines = lines
        statusShown = false
        captionLines.show(lines, animate)
        captionLinesFullscreen.show(lines, animate)
    }

    /**
     * Show an app-status placeholder ("[Ready to play]", "[Loading…]", …) in the in-app views.
     * Status is not caption content, so it never reaches the floating overlay: while a placeholder
     * is on screen there is no caption to show, and the overlay stays empty.
     */
    private fun setStatusText(text: String) {
        currentLines = emptyList()
        statusShown = true
        val status = listOf(CaptionLines.Line(STATUS_LINE_KEY, text))
        captionLines.show(status, animate = false)
        captionLinesFullscreen.show(status, animate = false)
    }

    // --- Subtitle Display Update Logic ---
    private val updateRunnable = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val elapsedMillis = currentMediaMs()
            textViewCurrentTime.text = formatTime(elapsedMillis)

            // Update Slider only if user isn't dragging it
            // Also check bounds to prevent crash if time slightly exceeds max due to timing
            if (!sliderPlayback.isPressed) {
                if (elapsedMillis.toFloat() >= sliderPlayback.valueFrom && elapsedMillis.toFloat() <= sliderPlayback.valueTo) {
                    sliderPlayback.value = elapsedMillis.toFloat()
                } else if (elapsedMillis.toFloat() > sliderPlayback.valueTo) {
                    // If time exceeded max, clamp slider value to max
                    sliderPlayback.value = sliderPlayback.valueTo
                }
            }

            if (subtitleCues.isEmpty()) { pausePlayback(); sendSubtitleUpdate(emptyList()); return } // Safety check

            currentCueIndex = findCueIndexForTime(elapsedMillis)
            val newLines = linesAt(elapsedMillis)
            if (currentLines != newLines) setCaptionLines(newLines, animate = true)
            sendSubtitleUpdate(newLines, animate = true) // no-ops unless the lines actually changed

            val endOfPlayback = durationMs + postRollMs
            if (elapsedMillis >= endOfPlayback) {
                // Call pausePlayback first to handle flags/state/button icon
                pausePlayback()
                // Set final UI state after pausing
                textViewCurrentTime.text = formatTime(endOfPlayback)
                if (!sliderPlayback.isPressed) { sliderPlayback.value = sliderPlayback.valueTo }
                setStatusText(getString(R.string.caption_finished))
                sendSubtitleUpdate(emptyList())
                return // Stop runnable
            }
            handler.postDelayed(this, 50) // Update ~20 times per second
        }
    }

    private fun findCueIndexForTime(elapsedMillis: Long): Int = timeline.indexAt(elapsedMillis)

    private fun linesAt(elapsedMillis: Long): List<CaptionLines.Line> =
        timeline.linesAt(elapsedMillis).map { CaptionLines.Line(it, subtitleCues[it].text) }

    /**
     * Rebuild [timeline] after the cues or a timing setting changed, and bring a paused caption
     * up to date with it; a playing one follows on the next tick.
     */
    private fun rebuildTimeline() {
        timeline = CueTimeline(subtitleCues, preRollMs, postRollMs, overlapLimitMs)
        if (!isPlaying && !statusShown && subtitleCues.isNotEmpty()) {
            val lines = linesAt(pausedElapsedTimeMillis)
            setCaptionLines(lines, animate = false)
            sendSubtitleUpdate(lines)
        }
    }

    // --- Format Time Logic ---
    private fun formatTime(millis: Long): String {
        val t = millis.coerceAtLeast(0)
        val ms = t % 1000
        val totalSec = t / 1000
        val s = totalSec % 60
        val m = (totalSec / 60) % 60
        val h = totalSec / 3600
        return when (timeFormatIndex) {
            AppSettings.TIME_FORMAT_MMSS    -> String.format(Locale.ROOT, "%02d:%02d", m + h * 60, s)
            AppSettings.TIME_FORMAT_HMMSSMS -> String.format(Locale.ROOT, "%d:%02d:%02d.%03d", h, m, s, ms)
            AppSettings.TIME_FORMAT_HMMSS   -> String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
            else                            -> String.format(Locale.ROOT, "%02d:%02d.%03d", m + h * 60, s, ms)
        }
    }

    // --- Caption Styling ---
    private fun applyCaptionStyle() {
        val size = captionTextSizeSp
        val textColor = captionTextColor
        captionLines.setLineStyle { line ->
            line.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            line.setTextColor(textColor)
        }
        // Fullscreen caption uses the same color, scaled up for presentation.
        captionLinesFullscreen.setLineStyle { line ->
            line.setTextSize(TypedValue.COMPLEX_UNIT_SP, size * 1.6f)
            line.setTextColor(textColor)
            line.setShadowLayer(4f, 2f, 2f, Color.BLACK)
        }
        val box = findViewById<LinearLayout>(R.id.captionLines)
        box.setBackgroundColor(captionBoxColor)
        // Room for three lines whatever is showing, so the controls below do not move as lines
        // come and go.
        val lineHeight = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, size) }.lineHeight
        box.minimumHeight = lineHeight * 3 + box.paddingTop + box.paddingBottom
        val interpolator = CaptionLines.curve(transitionCurve)
        listOf(captionLines, captionLinesFullscreen).forEach {
            it.durationMs = transitionMs
            it.interpolator = interpolator
        }
    }

    // --- Fullscreen Mode ---
    private fun enterFullscreen() {
        isFullscreen = true
        fullscreenContainer.setBackgroundColor(fullscreenBgColor)
        applyCaptionStyle()
        fullscreenControls.visibility = View.GONE
        fullscreenContainer.visibility = View.VISIBLE
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun exitFullscreen() {
        isFullscreen = false
        fullscreenContainer.visibility = View.GONE
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun toggleFullscreenControls() {
        fullscreenControls.visibility = if (fullscreenControls.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    // --- Settings Bottom Sheet ---
    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.bottom_sheet_settings, null)
        dialog.setContentView(view)

        val sliderTextSize = view.findViewById<Slider>(R.id.sliderTextSize)
        val labelTextSize = view.findViewById<TextView>(R.id.labelTextSize)
        val rowTextColor = view.findViewById<LinearLayout>(R.id.rowTextColor)
        val rowBoxColor = view.findViewById<LinearLayout>(R.id.rowBoxColor)
        val sliderSpeed = view.findViewById<Slider>(R.id.sliderSpeed)
        val labelSpeed = view.findViewById<TextView>(R.id.labelSpeed)
        val switchKeep = view.findViewById<SwitchMaterial>(R.id.switchKeepScreenOn)
        val sliderPreRoll = view.findViewById<Slider>(R.id.sliderPreRoll)
        val labelPreRoll = view.findViewById<TextView>(R.id.labelPreRoll)
        val sliderPostRoll = view.findViewById<Slider>(R.id.sliderPostRoll)
        val labelPostRoll = view.findViewById<TextView>(R.id.labelPostRoll)
        val sliderOverlap = view.findViewById<Slider>(R.id.sliderOverlapLimit)
        val labelOverlap = view.findViewById<TextView>(R.id.labelOverlapLimit)
        val sliderTransition = view.findViewById<Slider>(R.id.sliderTransition)
        val labelTransition = view.findViewById<TextView>(R.id.labelTransition)
        val chipGroupCurve = view.findViewById<ChipGroup>(R.id.chipGroupCurve)
        val radioGroupTimeFormat = view.findViewById<RadioGroup>(R.id.radioGroupTimeFormat)
        val textTimeFormatExample = view.findViewById<TextView>(R.id.textTimeFormatExample)
        val rowFsBg = view.findViewById<LinearLayout>(R.id.rowFullscreenBg)
        val buttonDone = view.findViewById<MaterialButton>(R.id.buttonSettingsDone)

        // Text size
        fun sizeLabel(value: Float) =
            getString(R.string.label_with_sp, getString(R.string.setting_text_size), value.toInt())
        fun speedLabel(value: Float) =
            getString(R.string.label_with_speed, getString(R.string.setting_playback_speed), value.toString())

        sliderTextSize.value = captionTextSizeSp.coerceIn(AppSettings.MIN_TEXT_SIZE, AppSettings.MAX_TEXT_SIZE)
        labelTextSize.text = sizeLabel(sliderTextSize.value)
        sliderTextSize.addOnChangeListener { _, value, _ ->
            captionTextSizeSp = value
            labelTextSize.text = sizeLabel(value)
            applyCaptionStyle(); sendStyleUpdate()
        }

        // Playback speed (capture position under old speed before applying)
        sliderSpeed.value = playbackSpeed.coerceIn(AppSettings.MIN_SPEED, AppSettings.MAX_SPEED)
        labelSpeed.text = speedLabel(sliderSpeed.value)
        sliderSpeed.addOnChangeListener { _, value, _ ->
            if (isPlaying) { pausedElapsedTimeMillis = currentMediaMs() }
            playbackSpeed = value
            if (isPlaying) { rebaseClock() }
            labelSpeed.text = speedLabel(value)
        }

        // Keep screen awake
        switchKeep.isChecked = keepScreenOn
        switchKeep.setOnCheckedChangeListener { _, checked ->
            keepScreenOn = checked
            applyKeepScreenFlag()
        }

        fun rollLabel(labelRes: Int, millis: Float) = getString(
            R.string.label_with_seconds, getString(labelRes), "%.1f".format(millis / 1000f)
        )

        // Pre-roll
        sliderPreRoll.value = preRollMs.toFloat().coerceIn(0f, AppSettings.MAX_ROLL_MS.toFloat())
        labelPreRoll.text = rollLabel(R.string.setting_pre_roll, sliderPreRoll.value)
        sliderPreRoll.addOnChangeListener { _, value, _ ->
            preRollMs = value.toLong()
            labelPreRoll.text = rollLabel(R.string.setting_pre_roll, value)
            rebuildTimeline()
        }

        // Post-roll
        sliderPostRoll.value = postRollMs.toFloat().coerceIn(0f, AppSettings.MAX_ROLL_MS.toFloat())
        labelPostRoll.text = rollLabel(R.string.setting_post_roll, sliderPostRoll.value)
        sliderPostRoll.addOnChangeListener { _, value, _ ->
            postRollMs = value.toLong()
            labelPostRoll.text = rollLabel(R.string.setting_post_roll, value)
            rebuildTimeline()
        }

        // Overlap hand-over
        sliderOverlap.value = overlapLimitMs.toFloat().coerceIn(0f, AppSettings.MAX_OVERLAP_LIMIT_MS.toFloat())
        labelOverlap.text = rollLabel(R.string.setting_overlap_limit, sliderOverlap.value)
        sliderOverlap.addOnChangeListener { _, value, _ ->
            overlapLimitMs = value.toLong()
            labelOverlap.text = rollLabel(R.string.setting_overlap_limit, value)
            rebuildTimeline()
        }

        // Line transition: duration and curve
        fun transitionLabel(millis: Float) = getString(
            R.string.label_with_seconds, getString(R.string.setting_transition), "%.2f".format(millis / 1000f)
        )
        sliderTransition.value = transitionMs.toFloat().coerceIn(0f, AppSettings.MAX_TRANSITION_MS.toFloat())
        labelTransition.text = transitionLabel(sliderTransition.value)
        sliderTransition.addOnChangeListener { _, value, _ ->
            transitionMs = value.toLong()
            labelTransition.text = transitionLabel(value)
            applyCaptionStyle(); sendStyleUpdate()
        }
        val curveChipIds = listOf(
            R.id.chipCurveLinear, R.id.chipCurveEaseIn, R.id.chipCurveEaseOut, R.id.chipCurveEaseInOut
        )
        chipGroupCurve.check(curveChipIds[transitionCurve.coerceIn(0, curveChipIds.lastIndex)])
        chipGroupCurve.setOnCheckedStateChangeListener { _, checkedIds ->
            val index = curveChipIds.indexOf(checkedIds.firstOrNull())
            if (index < 0) return@setOnCheckedStateChangeListener
            transitionCurve = index
            applyCaptionStyle(); sendStyleUpdate()
        }

        // Time format
        val radioIds = listOf(
            R.id.radioTimeMMSSms, R.id.radioTimeMMSS, R.id.radioTimeHMMSSms, R.id.radioTimeHMMSS
        )
        radioGroupTimeFormat.check(radioIds[timeFormatIndex.coerceIn(0, 3)])
        val sampleMs = 225678L // 3:45.678 / 0:03:45.678
        fun refreshExample() {
            val pos = if (subtitleCues.isNotEmpty()) {
                if (isPlaying) currentMediaMs() else pausedElapsedTimeMillis
            } else sampleMs
            textTimeFormatExample.text = getString(R.string.time_format_example, formatTime(pos))
        }
        refreshExample()
        radioGroupTimeFormat.setOnCheckedChangeListener { _, checkedId ->
            timeFormatIndex = radioIds.indexOf(checkedId).coerceAtLeast(0)
            refreshExample()
            textViewCurrentTime.text = formatTime(if (isPlaying) currentMediaMs() else pausedElapsedTimeMillis)
        }

        // Color swatch rows
        buildSwatchRow(rowTextColor, AppSettings.TEXT_COLOR_SWATCHES, captionTextColor) {
            captionTextColor = it; applyCaptionStyle(); sendStyleUpdate()
        }
        buildSwatchRow(rowBoxColor, AppSettings.BOX_COLOR_SWATCHES, captionBoxColor) {
            captionBoxColor = it; applyCaptionStyle(); sendStyleUpdate()
        }
        buildSwatchRow(rowFsBg, AppSettings.BG_COLOR_SWATCHES, fullscreenBgColor) {
            fullscreenBgColor = it
            if (isFullscreen) fullscreenContainer.setBackgroundColor(it)
        }

        buttonDone.setOnClickListener { dialog.dismiss() }

        // Open fully expanded (otherwise a tall sheet opens in the collapsed peek state,
        // showing the bottom of the content). Set before show(): before the sheet is laid
        // out the state is applied directly. Set afterwards, it settles through
        // ViewDragHelper, which ignores the system's remove/reduce animations setting.
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.setOnShowListener { view.scrollTo(0, 0) }
        dialog.show()
    }

    /** Populate a row with tappable color swatches; the selected one gets a highlight ring. */
    private fun buildSwatchRow(row: LinearLayout, colors: IntArray, current: Int, onPick: (Int) -> Unit) {
        row.removeAllViews()
        val density = resources.displayMetrics.density
        val size = (40 * density).toInt()
        val margin = (6 * density).toInt()
        colors.forEach { color ->
            val v = View(this)
            val lp = LinearLayout.LayoutParams(size, size)
            lp.marginEnd = margin
            v.layoutParams = lp
            v.background = makeSwatchDrawable(color, color == current)
            v.setOnClickListener {
                onPick(color)
                buildSwatchRow(row, colors, color, onPick) // refresh selection ring
            }
            row.addView(v)
        }
    }

    private fun makeSwatchDrawable(color: Int, selected: Boolean): GradientDrawable {
        val density = resources.displayMetrics.density
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = 8 * density
        d.setColor(color)
        val strokeW = ((if (selected) 3 else 1) * density).toInt()
        d.setStroke(strokeW, if (selected) Color.WHITE else Color.GRAY)
        return d
    }

} // End of MainActivity class
