package com.evdokimov.winkscroll.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX ImageAnalysis analyzer powered by MediaPipe FaceLandmarker (LIVE_STREAM).
 * Computes exact per-eye EAR + ARKit eyeBlink blendshapes + head yaw at ~20 FPS.
 */
class MediaPipeEyeAnalyzer(
    context: Context,
    private val onSample: (EyeFrameSample) -> Unit,
    private val onError: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val closed = AtomicBoolean(false)
    private var landmarker: FaceLandmarker? = null
    private var reusableBitmap: Bitmap? = null
    private var lastSubmittedMs: Long = 0L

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
                .setErrorListener { e -> onError(e.message ?: "Ошибка MediaPipe") }
                .build()
            landmarker = FaceLandmarker.createFromOptions(context, options)
        } catch (t: Throwable) {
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

            val bitmap = copyRgbaToBitmap(imageProxy) ?: return
            val mpImage = BitmapImageBuilder(bitmap).build()
            val imageOptions = ImageProcessingOptions.builder()
                .setRotationDegrees(imageProxy.imageInfo.rotationDegrees)
                .build()
            engine.detectAsync(mpImage, imageOptions, now)
        } catch (t: Throwable) {
            onError("Ошибка анализа кадра: ${t.message}")
        } finally {
            imageProxy.close()
        }
    }

    private fun copyRgbaToBitmap(imageProxy: ImageProxy): Bitmap? {
        val plane = imageProxy.planes.firstOrNull() ?: return null
        val w = imageProxy.width
        val h = imageProxy.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride // 4 for RGBA_8888

        var bmp = reusableBitmap
        if (bmp == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            reusableBitmap = bmp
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
        if (landmarksList.isNullOrEmpty()) {
            onSample(EyeFrameSample(timestampMs = ts, faceDetected = false))
            return
        }

        val lm = landmarksList[0]
        if (lm.size < 468) {
            onSample(EyeFrameSample(timestampMs = ts, faceDetected = false))
            return
        }

        fun pt(idx: Int) = Point2f(lm[idx].x(), lm[idx].y())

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
            lowerInner = pt(373),
            lowerOuter = pt(380),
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

    fun close() {
        if (closed.compareAndSet(false, true)) {
            landmarker?.close()
            landmarker = null
            reusableBitmap?.recycle()
            reusableBitmap = null
        }
    }

    companion object {
        private const val MODEL_ASSET = "face_landmarker.task"
        private const val MIN_FRAME_INTERVAL_MS = 50L // ~20 FPS for cool battery usage
    }
}
