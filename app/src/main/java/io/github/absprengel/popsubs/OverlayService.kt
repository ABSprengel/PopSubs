package io.github.absprengel.popsubs

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.pm.ServiceInfo
import android.widget.Toast
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager // Use LocalBroadcastManager
import io.github.absprengel.popsubs.AppSettings.captionTextSizeSp
import io.github.absprengel.popsubs.AppSettings.captionTextColor
import io.github.absprengel.popsubs.AppSettings.captionBoxColor

class OverlayService : Service() {

    companion object {
        // These constants MUST match the ones used in MainActivity
        const val ACTION_UPDATE_SUBTITLE = "io.github.absprengel.popsubs.UPDATE_SUBTITLE"
        const val EXTRA_SUBTITLE_TEXT = "subtitle_text"
        // Live caption styling broadcast
        const val ACTION_UPDATE_STYLE = "io.github.absprengel.popsubs.UPDATE_STYLE"

        /**
         * Sent by the service once it is up and listening, asking MainActivity to (re)send the
         * current caption + style. Service creation is dispatched through the main-thread queue,
         * so anything broadcast right after startService() would land before this receiver exists.
         */
        const val ACTION_REQUEST_STATE = "io.github.absprengel.popsubs.REQUEST_STATE"
        const val EXTRA_TEXT_SIZE = "text_size"
        const val EXTRA_TEXT_COLOR = "text_color"
        const val EXTRA_BOX_COLOR = "box_color"

        /** Start-command action sent by the notification's stop button. */
        const val ACTION_STOP = "io.github.absprengel.popsubs.STOP_OVERLAY"

        /**
         * Start-command action asking for the notification to be posted again. A notification
         * posted before POST_NOTIFICATIONS was granted is dropped, and nothing re-posts it.
         */
        const val ACTION_REPOST_NOTIFICATION = "io.github.absprengel.popsubs.REPOST_NOTIFICATION"

        /**
         * Broadcast when the service stops itself (stop button, or a failed start), so
         * MainActivity can drop its "overlay shown" flag. Not sent when MainActivity stopped it.
         */
        const val ACTION_OVERLAY_STOPPED = "io.github.absprengel.popsubs.OVERLAY_STOPPED"

        private const val NOTIFICATION_CHANNEL_ID = "overlay"
        private const val NOTIFICATION_ID = 1
        val TAG: String = OverlayService::class.java.simpleName
    }

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: View
    private lateinit var overlayRoot: LinearLayout
    private lateinit var textViewOverlaySubtitle: TextView
    private lateinit var params: WindowManager.LayoutParams

    // Listens for broadcasts from MainActivity containing subtitle text / style
    private val subtitleUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_UPDATE_SUBTITLE -> {
                    val subtitleText = intent.getStringExtra(EXTRA_SUBTITLE_TEXT) ?: ""
                    logD(TAG) { "Received subtitle broadcast: '$subtitleText'" }
                    updateSubtitleText(subtitleText)
                }
                ACTION_UPDATE_STYLE -> {
                    val size = intent.getFloatExtra(EXTRA_TEXT_SIZE, AppSettings.DEFAULT_TEXT_SIZE)
                    val textColor = intent.getIntExtra(EXTRA_TEXT_COLOR, AppSettings.DEFAULT_TEXT_COLOR)
                    val boxColor = intent.getIntExtra(EXTRA_BOX_COLOR, AppSettings.DEFAULT_BOX_COLOR)
                    applyStyle(size, textColor, boxColor)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        // Not using binding, so return null
        return null
    }

    override fun onCreate() {
        super.onCreate()
        logD(TAG) { "OverlayService onCreate" }

        // Must run within seconds of startForegroundService(), before anything that can fail.
        startInForeground()

        try {
            // Inflate the overlay layout
            overlayView = LayoutInflater.from(this).inflate(R.layout.overlay_layout, null)
            overlayRoot = overlayView.findViewById(R.id.overlayRoot)
            textViewOverlaySubtitle = overlayView.findViewById(R.id.textViewOverlaySubtitle)
            // Apply the saved caption style right away
            applyStyle(captionTextSizeSp, captionTextColor, captionBoxColor)

            // Get WindowManager service
            windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

            // Define layout parameters for the overlay window
            val layoutFlag: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE // Requires different permission handling potentially
            }

            params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, // Width
                WindowManager.LayoutParams.WRAP_CONTENT, // Height
                layoutFlag, // Type based on Android version
                // Flags: Not focusable, not touchable (for now), stays within screen bounds
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT // Allow background transparency
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL // Position: Bottom Center
                y = 100 // Offset from bottom edge (adjust as needed)
            }

            // Add the view to the window manager
            windowManager.addView(overlayView, params)
            logD(TAG) { "Overlay view added successfully." }

            // Register the broadcast receiver using LocalBroadcastManager
            val filter = IntentFilter(ACTION_UPDATE_SUBTITLE)
            filter.addAction(ACTION_UPDATE_STYLE)
            LocalBroadcastManager.getInstance(this).registerReceiver(subtitleUpdateReceiver, filter)
            logD(TAG) { "SubtitleUpdateReceiver registered." }

            // Now that we are listening, ask for the current caption/style.
            LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(ACTION_REQUEST_STATE))

        } catch (e: Exception) {
            // Catch potential errors during view inflation or adding to WindowManager
            Log.e(TAG, "Error during OverlayService onCreate", e)
            Toast.makeText(this, R.string.toast_overlay_start_failed, Toast.LENGTH_SHORT).show()
            stopSelfAndNotify()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        logD(TAG) { "OverlayService onStartCommand Received: ${intent?.action}" }
        when (intent?.action) {
            ACTION_STOP -> stopSelfAndNotify()
            ACTION_REPOST_NOTIFICATION -> startInForeground()
        }
        // Service is started, view is managed in onCreate/onDestroy
        // START_NOT_STICKY: If the service is killed, don't restart it automatically
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        logD(TAG) { "OverlayService onDestroy" }

        // Remove the overlay view from the window
        try {
            // Check if overlayView has been initialized before trying to remove it
            if (::overlayView.isInitialized && overlayView.isAttachedToWindow) {
                windowManager.removeView(overlayView)
                logD(TAG) { "Overlay view removed." }
            } else {
                logD(TAG) { "Overlay view not attached or not initialized, no removal needed." }
            }
        } catch (e: Exception) {
            // Catch errors during view removal (e.g., view already removed)
            Log.e(TAG, "Error removing overlay view", e)
        }

        // Unregister the broadcast receiver
        try {
            LocalBroadcastManager.getInstance(this).unregisterReceiver(subtitleUpdateReceiver)
            logD(TAG) { "SubtitleUpdateReceiver unregistered." }
        } catch (e: IllegalArgumentException) {
            // Can happen if receiver wasn't registered successfully or already unregistered
            Log.w(TAG, "Receiver possibly already unregistered or not registered.", e)
        }
    }

    /**
     * Foreground status is what keeps Android from stopping the service about a minute after
     * PopSubs is backgrounded; a plain started service is not exempt, overlay permission or not.
     */
    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    getString(R.string.notification_channel_overlay),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val immutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), immutable
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP), immutable
        )
        val notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_subtitles)
            .setContentTitle(getString(R.string.notification_overlay_title))
            .setContentText(getString(R.string.notification_overlay_text))
            .setContentIntent(openApp)
            .addAction(R.drawable.ic_close, getString(R.string.notification_action_stop), stop)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopSelfAndNotify() {
        LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(ACTION_OVERLAY_STOPPED))
        stopSelf()
    }

    // Apply caption text size / color and box background color to the overlay
    private fun applyStyle(sizeSp: Float, textColor: Int, boxColor: Int) {
        if (::textViewOverlaySubtitle.isInitialized) {
            textViewOverlaySubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            textViewOverlaySubtitle.setTextColor(textColor)
        }
        if (::overlayRoot.isInitialized) {
            overlayRoot.setBackgroundColor(boxColor)
        }
    }

    // *** THIS FUNCTION CONTAINS THE LOGIC TO HIDE/SHOW BASED ON TEXT ***
    // Function to update the text view in the overlay
    private fun updateSubtitleText(text: String) {
        // Check if views are initialized before accessing them
        // This prevents crashes if update is called before onCreate finishes or after onDestroy starts
        if (::textViewOverlaySubtitle.isInitialized && ::overlayView.isInitialized) {
            if (text.isBlank()) {
                // Hide the entire overlay view if the text is blank/empty
                // Check current visibility to avoid redundant calls
                if (overlayView.visibility != View.GONE) {
                    logD(TAG) { "Hiding overlay view (blank text received)." }
                    overlayView.visibility = View.GONE
                }
            } else {
                // Show the overlay view and set the text if text is not blank
                // Check current visibility to avoid redundant calls
                if (overlayView.visibility != View.VISIBLE) {
                    logD(TAG) { "Showing overlay view." }
                    overlayView.visibility = View.VISIBLE
                }
                textViewOverlaySubtitle.text = text
            }
        } else {
            Log.w(TAG, "Overlay views not initialized when trying to update text ('$text').")
        }
    }
}