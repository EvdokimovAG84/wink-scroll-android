package com.evdokimov.winkscroll.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.evdokimov.winkscroll.MainActivity
import com.evdokimov.winkscroll.R
import com.evdokimov.winkscroll.data.TrackerBus
import com.evdokimov.winkscroll.vision.EyeFrameSample
import com.evdokimov.winkscroll.vision.MediaPipeEyeAnalyzer
import com.evdokimov.winkscroll.vision.ScrollCommand
import com.evdokimov.winkscroll.vision.TrackingStatus
import com.evdokimov.winkscroll.vision.WinkDetector
import com.evdokimov.winkscroll.vision.WinkEvaluation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Foreground camera service running CameraX + MediaPipe Eye Landmarker + WinkDetector FSM,
 * dispatching swipes via TikTokScrollAccessibilityService and updating an optional floating HUD pill.
 */
class WinkTrackerService : LifecycleService() {

    private lateinit var analysisExecutor: ExecutorService
    private lateinit var detector: WinkDetector
    private var analyzer: MediaPipeEyeAnalyzer? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null

    private var windowManager: WindowManager? = null
    private var pillView: TextView? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var pillBg: GradientDrawable? = null

    @Volatile
    private var isPaused: Boolean = false
    private var lastLogMs: Long = 0L
    private var lastLoggedState: String = ""

    override fun onCreate() {
        super.onCreate()
        instance = this
        TrackerBus.loadConfig(this)
        detector = WinkDetector(TrackerBus.config.value)
        analysisExecutor = Executors.newSingleThreadExecutor()
        windowManager = getSystemService(WindowManager::class.java)

        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        lifecycleScope.launch {
            TrackerBus.config.collectLatest { cfg ->
                detector.updateConfig(cfg)
            }
        }
        lifecycleScope.launch {
            TrackerBus.overlayEnabled.collectLatest { enabled ->
                if (enabled) showFloatingPill() else hideFloatingPill()
            }
        }

        TrackerBus.updateSnapshot {
            it.copy(
                isRunning = true,
                isPaused = false,
                accessibilityReady = TikTokScrollAccessibilityService.instance != null,
                errorMessage = null,
            )
        }
        startCamera()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_TOGGLE_PAUSE -> togglePause()
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RECALIBRATE -> detector.resetCalibration()
        }
        return START_STICKY
    }

    fun attachPreviewSurface(surfaceProvider: Preview.SurfaceProvider?) {
        val preview = previewUseCase
        if (preview != null) {
            preview.setSurfaceProvider(surfaceProvider)
        }
    }

    fun recalibrate() {
        detector.resetCalibration()
    }

    fun togglePause() {
        isPaused = !isPaused
        TrackerBus.updateSnapshot { it.copy(isPaused = isPaused) }
        updateNotification()
        refreshPillText(TrackerBus.snapshot.value.status)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(480, 640),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        )
                    )
                    .build()

                val imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                val eyeAnalyzer = MediaPipeEyeAnalyzer(
                    context = applicationContext,
                    onSample = ::onEyeSample,
                    onError = { msg ->
                        TrackerBus.updateSnapshot { it.copy(errorMessage = msg) }
                    },
                )
                analyzer = eyeAnalyzer
                imageAnalysis.setAnalyzer(analysisExecutor, eyeAnalyzer)

                val preview = Preview.Builder().build().also {
                    pendingSurfaceProvider?.let { sp -> it.setSurfaceProvider(sp) }
                }
                previewUseCase = preview

                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    imageAnalysis,
                )
            } catch (t: Throwable) {
                TrackerBus.updateSnapshot {
                    it.copy(errorMessage = "Ошибка камеры: ${t.message}")
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onEyeSample(sample: EyeFrameSample) {
        if (isPaused) return
        val eval: WinkEvaluation = detector.processFrame(sample)
        val cmd = eval.triggeredCommand
        analyzer?.maybeSaveDiagnosticFrame(eval, force = cmd != null)

        val now = SystemClock.uptimeMillis()
        val stateName = eval.status::class.simpleName ?: "Unknown"
        if (cmd != null || stateName != lastLoggedState || now - lastLogMs >= 500L) {
            lastLogMs = now
            lastLoggedState = stateName
            val line = String.format(
                Locale.US,
                "st=%s yaw=%.2f L[s=%.2f e=%.2f b=%.2f] R[s=%.2f e=%.2f b=%.2f]",
                stateName,
                eval.yawRatio,
                eval.leftClosedScore,
                eval.leftEar,
                eval.leftBlend,
                eval.rightClosedScore,
                eval.rightEar,
                eval.rightBlend,
            )
            Log.i("WinkDebug", line)
            appendDiagLog(line)
        }

        if (cmd != null) {
            val dispatched = TikTokScrollAccessibilityService.instance?.performScroll(cmd) == true
            val cmdMsg = "TRIGGER cmd=$cmd dispatched=$dispatched acc=${TikTokScrollAccessibilityService.instance != null}"
            Log.i("WinkDebug", cmdMsg)
            appendDiagLog(cmdMsg)
            val cmdLabel = when (cmd) {
                ScrollCommand.NEXT_VIDEO -> if (dispatched) "⏭️ Следующее видео" else "⚠️ Включи Спец. возможности"
                ScrollCommand.PREV_VIDEO -> if (dispatched) "⏮️ Предыдущее видео" else "⚠️ Включи Спец. возможности"
                ScrollCommand.LIKE_DOUBLE_TAP -> if (dispatched) "❤️ Лайк" else "⚠️ Включи Спец. возможности"
                ScrollCommand.DISABLED -> "—"
            }
            TrackerBus.updateSnapshot { snap ->
                snap.copy(
                    status = eval.status,
                    leftClosedScore = eval.leftClosedScore,
                    rightClosedScore = eval.rightClosedScore,
                    leftEar = eval.leftEar,
                    rightEar = eval.rightEar,
                    leftBlend = eval.leftBlend,
                    rightBlend = eval.rightBlend,
                    yawRatio = eval.yawRatio,
                    baselineLeftEar = eval.baselineLeftEar,
                    baselineRightEar = eval.baselineRightEar,
                    scrollCount = if (dispatched) snap.scrollCount + 1 else snap.scrollCount,
                    lastCommandLabel = cmdLabel,
                    accessibilityReady = TikTokScrollAccessibilityService.instance != null,
                )
            }
        } else {
            TrackerBus.updateSnapshot { snap ->
                snap.copy(
                    status = eval.status,
                    leftClosedScore = eval.leftClosedScore,
                    rightClosedScore = eval.rightClosedScore,
                    leftEar = eval.leftEar,
                    rightEar = eval.rightEar,
                    leftBlend = eval.leftBlend,
                    rightBlend = eval.rightBlend,
                    yawRatio = eval.yawRatio,
                    baselineLeftEar = eval.baselineLeftEar,
                    baselineRightEar = eval.baselineRightEar,
                    accessibilityReady = TikTokScrollAccessibilityService.instance != null,
                )
            }
        }
        pillView?.post { refreshPillText(eval.status) }
    }

    private fun appendDiagLog(msg: String) {
        try {
            val diagDir = File(getExternalFilesDir(null), "diag").apply { mkdirs() }
            val logFile = File(diagDir, "events.log")
            if (logFile.exists() && logFile.length() > 180_000L) {
                logFile.writeText("--- rotated ---\n")
            }
            val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            logFile.appendText("$ts $msg\n")
        } catch (_: Throwable) {
        }
    }

    private fun showFloatingPill() {
        if (pillView != null || !Settings.canDrawOverlays(this)) return
        val wm = windowManager ?: return

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 48f
            setColor(0xCC121622.toInt())
            setStroke(2, 0xFF00E5FF.toInt())
        }
        pillBg = bg

        val tv = TextView(this).apply {
            text = "👁️ Калибровка..."
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(28, 14, 28, 14)
            background = bg
        }

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 140
        }

        var downRawX = 0f
        var downRawY = 0f
        var origX = 0
        var origY = 0
        var dragged = false

        tv.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    origX = lp.x
                    origY = lp.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) {
                        dragged = true
                        lp.x = (origX - dx).coerceAtLeast(0)
                        lp.y = (origY + dy).coerceAtLeast(0)
                        wm.updateViewLayout(tv, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) togglePause()
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(tv, lp)
            pillView = tv
            pillParams = lp
        }
    }

    private fun hideFloatingPill() {
        val tv = pillView ?: return
        runCatching { windowManager?.removeView(tv) }
        pillView = null
        pillParams = null
    }

    private fun refreshPillText(status: TrackingStatus) {
        val tv = pillView ?: return
        val bg = pillBg
        if (isPaused) {
            tv.text = "⏸️ Пауза (тап)"
            bg?.setStroke(2, 0xFFFFB300.toInt())
            return
        }
        when (status) {
            is TrackingStatus.NoFace -> {
                tv.text = "😶 Лицо не видно"
                bg?.setStroke(2, 0xFF757575.toInt())
            }
            is TrackingStatus.HeadTurned -> {
                tv.text = "↩️ Повёрнута голова"
                bg?.setStroke(2, 0xFFFFB300.toInt())
            }
            is TrackingStatus.Calibrating -> {
                tv.text = "⏳ Калибровка ${(status.progress * 100).toInt()}%"
                bg?.setStroke(2, 0xFF00E5FF.toInt())
            }
            is TrackingStatus.Ready -> {
                tv.text = "👁️ Готов"
                bg?.setStroke(2, 0xFF00E676.toInt())
            }
            is TrackingStatus.WinkHolding -> {
                tv.text = "😉 ${(status.progress * 100).toInt()}%"
                bg?.setStroke(3, 0xFFFF2E63.toInt())
            }
            is TrackingStatus.Triggered -> {
                tv.text = "⚡ Свайп!"
                bg?.setStroke(3, 0xFF00E5FF.toInt())
            }
            is TrackingStatus.CooldownWaitOpen -> {
                tv.text = "🕒 Открой глаза"
                bg?.setStroke(2, 0xFF7C4DFF.toInt())
            }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            "WinkScroll трекинг",
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pausePi = PendingIntent.getService(
            this,
            2,
            Intent(this, WinkTrackerService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopPi = PendingIntent.getService(
            this,
            3,
            Intent(this, WinkTrackerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseTitle = if (isPaused) "Возобновить" else "Пауза"
        val statusText = if (isPaused) "На паузе — тапни для запуска" else "Отслеживаю подмигивания"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("WinkScroll")
            .setContentText(statusText)
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(0, pauseTitle, pausePi)
            .addAction(0, "Стоп", stopPi)
            .build()
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification())
    }

    override fun onDestroy() {
        hideFloatingPill()
        previewUseCase?.setSurfaceProvider(null)
        cameraProvider?.unbindAll()
        analyzer?.close()
        analysisExecutor.shutdownNow()
        if (instance === this) instance = null
        TrackerBus.updateSnapshot {
            it.copy(isRunning = false, isPaused = false, status = TrackingStatus.NoFace)
        }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "wink_scroll_tracker"
        const val NOTIF_ID = 1001
        const val ACTION_TOGGLE_PAUSE = "com.evdokimov.winkscroll.TOGGLE_PAUSE"
        const val ACTION_STOP = "com.evdokimov.winkscroll.STOP"
        const val ACTION_RECALIBRATE = "com.evdokimov.winkscroll.RECALIBRATE"

        @Volatile
        var instance: WinkTrackerService? = null
            private set

        @Volatile
        var pendingSurfaceProvider: Preview.SurfaceProvider? = null

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, WinkTrackerService::class.java),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WinkTrackerService::class.java))
        }
    }
}
