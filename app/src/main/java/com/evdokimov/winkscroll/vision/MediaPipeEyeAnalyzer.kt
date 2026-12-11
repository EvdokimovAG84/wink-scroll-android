package com.evdokimov.winkscroll.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX ImageAnalysis analyzer powered by MediaPipe FaceLandmarker (LIVE_STREAM).
 * Manually rotates the camera frame to upright orientation so landmarks, yaw, and saved
 * diagnostic snapshots always share the exact same upright coordinate system.
 */
class MediaPipeEyeAnalyzer(
    context: Context,
    private val onSample: (EyeFrameSample) -> Unit,
    private val onError: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private var landmarker: FaceLandmarker? = null
    private var rawBitmap: Bitmap? = null
    private var uprightBitmap: Bitmap? = null
    private var lastSubmittedMs: Long = 0L

    private val diagLock = Any()
    private var lastFrameForDiag: Bitmap? = null
    private var lastLandmarksForDiag: List<Point2f>? = null
    private var lastRotDeg: Int = 0
    private var lastDiagSaveMs: Long = 0L

    private val rightEyePaint = Paint().apply {
        color = Color.CYAN
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val leftEyePaint = Paint().apply {
        color = Color.MAGENTA
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val facePaint = Paint().apply {
        color = Color.YELLOW
        style = Paint.Style.FILL
        isAntiAlias = true
    }
    private val bgPaint = Paint().apply {
        color = 0xAA000000.toInt()
        style = Paint.Style.FILL
    }
    private val textPaint = Paint().apply {
        color = Color.WHITE
        textSize = 20f
        isAntiAlias = true
    }

    init {
        try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .build()
            val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setMinFaceDetectionConfidence(0.45f)
                .setMinFacePresenceConfidence(0.45f)
                .setMinTrackingConfidence(0.45f)
                .setOutputFaceBlendshapes(true)
                .setResultListener { result, _ -> handleResult(result) }
                .setErrorListener { e ->
                    Log.e(TAG, "MediaPipe error: ${e.message}")
                    onError(e.message ?: "Ошибка MediaPipe")
                }
                .build()
            landmarker = FaceLandmarker.createFromOptions(context, options)
            Log.i(TAG, "MediaPipe FaceLandmarker initialized")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to init FaceLandmarker", t)
            onError("Не удалось загрузить нейросеть лица: ${t.message}")
        }
    }

    override fun analyze(imageProxy: ImageProxy) {
        try {
            if (closed.get()) return
            val engine = landmarker ?: return

            val now = SystemClock.uptimeMillis()
            if (now - lastSubmittedMs < MIN_FRAME_INTERVAL_MS) return
            lastSubmittedMs = now

            val rotDeg = imageProxy.imageInfo.rotationDegrees
            val raw = copyRgbaToBitmap(imageProxy) ?: return
            val upright = rotateToUpright(raw, rotDeg)

            synchronized(diagLock) {
                lastRotDeg = rotDeg
                lastFrameForDiag?.recycle()
                lastFrameForDiag = upright.copy(Bitmap.Config.ARGB_8888, true)
            }

            // Image is already upright, so MediaPipe receives 0-degree rotation
            val mpImage = BitmapImageBuilder(upright).build()
            val imageOptions = ImageProcessingOptions.builder()
                .setRotationDegrees(0)
                .build()
            engine.detectAsync(mpImage, imageOptions, now)
        } catch (t: Throwable) {
            Log.e(TAG, "Analyze error", t)
            onError("Ошибка анализа кадра: ${t.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun rotateToUpright(src: Bitmap, rotDeg: Int): Bitmap {
        if (rotDeg == 0) return src
        val m = Matrix().apply { postRotate(rotDeg.toFloat()) }
        val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false)
        uprightBitmap?.recycle()
        uprightBitmap = rotated
        return rotated
    }

    private fun copyRgbaToBitmap(imageProxy: ImageProxy): Bitmap? {
        val plane = imageProxy.planes.firstOrNull() ?: return null
        val w = imageProxy.width
        val h = imageProxy.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        var bmp = rawBitmap
        if (bmp == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            rawBitmap = bmp
        }

        val buffer = plane.buffer
        buffer.rewind()
        if (rowStride == w * pixelStride) {
            bmp.copyPixelsFromBuffer(buffer)
        } else {
            val rowBytes = w * 4
            val rowBuf = ByteArray(rowStride)
            val packed = ByteArray(rowBytes * h)
            for (y in 0 until h) {
                val remaining = buffer.remaining()
                val toRead = minOf(rowStride, remaining)
                buffer.get(rowBuf, 0, toRead)
                System.arraycopy(rowBuf, 0, packed, y * rowBytes, minOf(rowBytes, toRead))
            }
            bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(packed))
        }
        return bmp
    }

    private fun handleResult(result: FaceLandmarkerResult) {
        if (closed.get()) return
        val ts = SystemClock.uptimeMillis()
        val landmarksList = result.faceLandmarks()
        if (landmarksList.isNullOrEmpty() || landmarksList[0].size < 468) {
            synchronized(diagLock) { lastLandmarksForDiag = null }
            onSample(EyeFrameSample(timestampMs = ts, faceDetected = false))
            return
        }

        val lm = landmarksList[0]
        fun pt(idx: Int) = Point2f(lm[idx].x(), lm[idx].y())

        synchronized(diagLock) {
            lastLandmarksForDiag = lm.map { Point2f(it.x(), it.y()) }
        }

        val rightEar = EyeMath.computeEar(
            outerCorner = pt(33),
            upperOuter = pt(160),
            upperInner = pt(158),
            innerCorner = pt(133),
            lowerInner = pt(153),
            lowerOuter = pt(144),
        )
        val leftEar = EyeMath.computeEar(
            outerCorner = pt(263),
            upperOuter = pt(387),
            upperInner = pt(385),
            innerCorner = pt(362),
            lowerInner = pt(380),
            lowerOuter = pt(373),
        )
        val yawRatio = EyeMath.computeYawRatio(
            noseTip = pt(1),
            leftCheek = pt(234),
            rightCheek = pt(454),
        )

        var leftBlink = -1f
        var rightBlink = -1f
        val blendOpt = result.faceBlendshapes()
        if (blendOpt.isPresent && blendOpt.get().isNotEmpty()) {
            for (cat in blendOpt.get()[0]) {
                when (cat.categoryName()) {
                    "eyeBlinkLeft" -> leftBlink = cat.score()
                    "eyeBlinkRight" -> rightBlink = cat.score()
                }
            }
        }

        onSample(
            EyeFrameSample(
                timestampMs = ts,
                faceDetected = true,
                leftEar = leftEar,
                rightEar = rightEar,
                leftBlinkBlendshape = leftBlink,
                rightBlinkBlendshape = rightBlink,
                yawRatio = yawRatio,
            )
        )
    }

    fun maybeSaveDiagnosticFrame(eval: WinkEvaluation, force: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastDiagSaveMs < DIAG_INTERVAL_MS) return

        val snapshot: Bitmap
        val pts: List<Point2f>?
        val rot: Int
        synchronized(diagLock) {
            val frame = lastFrameForDiag ?: return
            snapshot = frame.copy(Bitmap.Config.ARGB_8888, true)
            pts = lastLandmarksForDiag
            rot = lastRotDeg
            lastDiagSaveMs = now
        }

        try {
            val canvas = Canvas(snapshot)
            val w = snapshot.width.toFloat()
            val h = snapshot.height.toFloat()

            if (pts != null && pts.size >= 468) {
                // Draw vertical EAR chords so any mismatched indices are immediately obvious
                canvas.drawLine(pts[160].x * w, pts[160].y * h, pts[144].x * w, pts[144].y * h, rightEyePaint)
                canvas.drawLine(pts[158].x * w, pts[158].y * h, pts[153].x * w, pts[153].y * h, rightEyePaint)
                canvas.drawLine(pts[387].x * w, pts[387].y * h, pts[373].x * w, pts[373].y * h, leftEyePaint)
                canvas.drawLine(pts[385].x * w, pts[385].y * h, pts[380].x * w, pts[380].y * h, leftEyePaint)
                for (i in intArrayOf(33, 160, 158, 133, 153, 144)) {
                    canvas.drawCircle(pts[i].x * w, pts[i].y * h, 3.5f, rightEyePaint)
                }
                for (i in intArrayOf(362, 385, 387, 263, 373, 380)) {
                    canvas.drawCircle(pts[i].x * w, pts[i].y * h, 3.5f, leftEyePaint)
                }
                for (i in intArrayOf(1, 234, 454)) {
                    canvas.drawCircle(pts[i].x * w, pts[i].y * h, 4.5f, facePaint)
                }
            }

            canvas.drawRect(0f, 0f, w, 92f, bgPaint)
            val l1 = String.format(
                Locale.US,
                "st=%s rot=%d yaw=%.2f",
                eval.status::class.simpleName,
                rot,
                eval.yawRatio,
            )
            val l2 = String.format(
                Locale.US,
                "L: s=%.2f ear=%.2f b=%.2f (0=%.2f)",
                eval.leftClosedScore,
                eval.leftEar,
                eval.leftBlend,
                eval.baselineLeftEar,
            )
            val l3 = String.format(
                Locale.US,
                "R: s=%.2f ear=%.2f b=%.2f (0=%.2f)",
                eval.rightClosedScore,
                eval.rightEar,
                eval.rightBlend,
                eval.baselineRightEar,
            )
            canvas.drawText(l1, 10f, 24f, textPaint)
            canvas.drawText(l2, 10f, 50f, textPaint)
            canvas.drawText(l3, 10f, 76f, textPaint)

            val diagDir = File(appContext.getExternalFilesDir(null), "diag").apply { mkdirs() }
            val tmp = File(diagDir, "latest_frame.tmp")
            val out = File(diagDir, "latest_frame.jpg")
            FileOutputStream(tmp).use { fos ->
                snapshot.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Diag frame save failed: ${t.message}")
        } finally {
            snapshot.recycle()
        }
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            landmarker?.close()
            landmarker = null
            rawBitmap?.recycle()
            rawBitmap = null
            uprightBitmap?.recycle()
            uprightBitmap = null
            synchronized(diagLock) {
                lastFrameForDiag?.recycle()
                lastFrameForDiag = null
            }
        }
    }

    companion object {
        private const val TAG = "WinkDebug"
        private const val MODEL_ASSET = "face_landmarker.task"
        private const val MIN_FRAME_INTERVAL_MS = 50L
        private const val DIAG_INTERVAL_MS = 450L
    }
}
