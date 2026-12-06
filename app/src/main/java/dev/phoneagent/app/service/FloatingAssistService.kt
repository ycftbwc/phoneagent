package dev.phoneagent.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.phoneagent.app.MainActivity
import dev.phoneagent.app.PhoneAgentApplication
import dev.phoneagent.app.VoiceLaunchExtras
import dev.phoneagent.app.voice.VoiceConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingAssistService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null

    private var windowManager: WindowManager? = null
    private var pillView: FrameLayout? = null
    private var pillIcon: ImageView? = null
    private var pillBackground: GradientDrawable? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            removeOverlay()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val container = (application as PhoneAgentApplication).container
        startForegroundCompat(isLive = container.voiceController.isLiveActive())

        if (!hasOverlayPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        ensureOverlayView()
        observeVoiceState()

        if (action == ACTION_TOGGLE_VOICE) {
            handlePillTap()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        stateJob?.cancel()
        stateJob = null
        serviceScope.cancel()
        removeOverlay()
        super.onDestroy()
    }

    private fun startForegroundCompat(isLive: Boolean) {
        val notification = buildNotification(isLive)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun observeVoiceState() {
        if (stateJob?.isActive == true) return
        val container = (application as PhoneAgentApplication).container
        stateJob = serviceScope.launch {
            container.voiceController.state.collect { voiceState ->
                updatePillAppearance(voiceState.connectionState)
                val isLive = voiceState.connectionState == VoiceConnectionState.LIVE ||
                    voiceState.connectionState == VoiceConnectionState.CONNECTING
                updateNotification(isLive)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureOverlayView() {
        if (pillView != null) return
        if (!Settings.canDrawOverlays(this)) return
        val wm = windowManager ?: return

        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val pillSizePx = (50f * density).toInt()
        val edgeMarginPx = (8f * density).toInt()
        val borderWidthPx = (2f * density).toInt().coerceAtLeast(2)
        val iconPaddingPx = (12f * density).toInt()
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(COLOR_PILL_BG)
            setStroke(borderWidthPx, COLOR_CYAN)
        }
        pillBackground = bg

        val icon = ImageView(this).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(COLOR_CYAN)
            setPadding(iconPaddingPx, iconPaddingPx, iconPaddingPx, iconPaddingPx)
            contentDescription = "PhoneAgent Voice Pill"
        }
        pillIcon = icon

        val container = FrameLayout(this).apply {
            background = bg
            elevation = 8f * density
            addView(
                icon,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        val params = WindowManager.LayoutParams(
            pillSizePx,
            pillSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - pillSizePx - edgeMarginPx).coerceAtLeast(0)
            y = (screenHeight / 3).coerceAtLeast(0)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        container.setOnTouchListener { v, event ->
            val currentParams = layoutParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = currentParams.x
                    initialY = currentParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val metrics = resources.displayMetrics
                        val maxX = (metrics.widthPixels - pillSizePx).coerceAtLeast(0)
                        val maxY = (metrics.heightPixels - pillSizePx).coerceAtLeast(0)
                        currentParams.x = (initialX + dx.toInt()).coerceIn(0, maxX)
                        currentParams.y = (initialY + dy.toInt()).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(v, currentParams) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        v.performClick()
                        handlePillTap()
                    } else {
                        val metrics = resources.displayMetrics
                        val midX = (metrics.widthPixels - pillSizePx) / 2
                        currentParams.x = if (currentParams.x < midX) {
                            edgeMarginPx
                        } else {
                            (metrics.widthPixels - pillSizePx - edgeMarginPx).coerceAtLeast(0)
                        }
                        runCatching { wm.updateViewLayout(v, currentParams) }
                    }
                    true
                }

                else -> false
            }
        }

        if (Settings.canDrawOverlays(this)) {
            runCatching {
                wm.addView(container, params)
                pillView = container
                layoutParams = params
                val voiceController = (application as PhoneAgentApplication).container.voiceController
                updatePillAppearance(voiceController.state.value.connectionState)
            }
        }
    }

    private fun removeOverlay() {
        val view = pillView ?: return
        runCatching { windowManager?.removeView(view) }
        pillView = null
        pillIcon = null
        pillBackground = null
        layoutParams = null
    }

    private fun handlePillTap() {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(VoiceLaunchExtras.EXTRA_AUTO_START_VOICE, true)
                putExtra(VoiceLaunchExtras.EXTRA_LAUNCH_SOURCE, "floating_pill")
            }
            startActivity(intent)
            return
        }
        val container = (application as PhoneAgentApplication).container
        container.voiceController.toggleSession()
    }

    private fun updatePillAppearance(connectionState: VoiceConnectionState) {
        val borderPx = (2f * resources.displayMetrics.density).toInt().coerceAtLeast(2)
        val accentColor = when (connectionState) {
            VoiceConnectionState.LIVE -> COLOR_EMERALD
            VoiceConnectionState.CONNECTING -> COLOR_AMBER
            VoiceConnectionState.ERROR -> COLOR_ROSE
            VoiceConnectionState.IDLE -> COLOR_CYAN
        }
        pillBackground?.setStroke(borderPx, accentColor)
        pillIcon?.setColorFilter(accentColor)
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "PhoneAgent Floating Pill",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Quick 1-tap floating mic pill for Gemini Live voice"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(isLive: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(isLive))
    }

    private fun buildNotification(isLive: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            11,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPillIntent = PendingIntent.getService(
            this,
            12,
            Intent(this, FloatingAssistService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val statusText = if (isLive) {
            "Voice Live active — tap pill to stop"
        } else {
            "Tap floating mic pill for 1-tap Voice Live"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PhoneAgent Floating Pill")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Stop Pill", stopPillIntent)
            .build()
    }

    companion object {
        const val ACTION_START = "dev.phoneagent.app.service.FLOATING_START"
        const val ACTION_STOP = "dev.phoneagent.app.service.FLOATING_STOP"
        const val ACTION_TOGGLE_VOICE = "dev.phoneagent.app.service.FLOATING_TOGGLE_VOICE"

        private const val CHANNEL_ID = "phoneagent_floating_pill"
        private const val NOTIFICATION_ID = 4202

        private val COLOR_PILL_BG = Color.parseColor("#E60E1624")
        private val COLOR_CYAN = Color.parseColor("#38BDF8")
        private val COLOR_EMERALD = Color.parseColor("#34D399")
        private val COLOR_AMBER = Color.parseColor("#FBBF24")
        private val COLOR_ROSE = Color.parseColor("#FB7185")

        fun hasOverlayPermission(context: Context): Boolean =
            Settings.canDrawOverlays(context)

        fun overlayPermissionIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )

        fun start(context: Context) {
            if (!hasOverlayPermission(context)) return
            val intent = Intent(context, FloatingAssistService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingAssistService::class.java))
        }
    }
}
