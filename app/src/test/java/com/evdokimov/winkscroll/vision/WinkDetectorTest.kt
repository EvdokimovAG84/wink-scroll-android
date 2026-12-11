package com.evdokimov.winkscroll.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WinkDetectorTest {

    private fun openFrame(ts: Long) = EyeFrameSample(
        timestampMs = ts,
        faceDetected = true,
        leftEar = 0.30f,
        rightEar = 0.30f,
        leftBlinkBlendshape = 0.05f,
        rightBlinkBlendshape = 0.05f,
        yawRatio = 0.0f,
    )

    private fun calibrate(detector: WinkDetector, startTs: Long = 0L): Long {
        var t = startTs
        repeat(12) {
            detector.processFrame(openFrame(t))
            t += 50L
        }
        return t
    }

    @Test
    fun `natural bilateral blink must never trigger scroll`() {
        val detector = WinkDetector()
        var t = calibrate(detector)

        // Both eyes close for 250 ms (longer than minHoldMs)
        repeat(6) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.11f,
                    rightEar = 0.11f,
                    leftBlinkBlendshape = 0.90f,
                    rightBlinkBlendshape = 0.90f,
                )
            )
            assertNull("Bilateral blink must not fire at $t", res.triggeredCommand)
            t += 50L
        }
    }

    @Test
    fun `short flick wink shorter than minHoldMs does not trigger`() {
        val detector = WinkDetector(WinkConfig(minHoldMs = 180L))
        var t = calibrate(detector)

        // Hold right wink only for 100 ms (< 180 ms)
        repeat(3) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.30f,
                    rightEar = 0.11f,
                    leftBlinkBlendshape = 0.06f,
                    rightBlinkBlendshape = 0.88f,
                )
            )
            assertNull(res.triggeredCommand)
            t += 50L
        }
        // Re-open
        val reopen = detector.processFrame(openFrame(t))
        assertNull(reopen.triggeredCommand)
    }

    @Test
    fun `intentional right wink fires NEXT_VIDEO once and respects wait-open and cooldown`() {
        val detector = WinkDetector(WinkConfig(minHoldMs = 180L, cooldownMs = 1000L))
        var t = calibrate(detector)

        var firedCount = 0
        // Hold right wink for 450 ms (should fire ONCE around +200 ms and NOT repeat while held!)
        repeat(10) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.30f,
                    rightEar = 0.10f,
                    leftBlinkBlendshape = 0.05f,
                    rightBlinkBlendshape = 0.92f,
                )
            )
            if (res.triggeredCommand != null) {
                assertEquals(ScrollCommand.NEXT_VIDEO, res.triggeredCommand)
                firedCount++
            }
            t += 50L
        }
        assertEquals(1, firedCount)

        // Reopen both eyes during cooldown -> should still wait before next trigger
        detector.processFrame(openFrame(t))
        t += 200L

        // Try second wink too soon (< 1000 ms after first trigger)
        repeat(6) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.30f,
                    rightEar = 0.10f,
                    leftBlinkBlendshape = 0.05f,
                    rightBlinkBlendshape = 0.92f,
                )
            )
            assertNull("Must block re-trigger during cooldown", res.triggeredCommand)
            t += 50L
        }

        // Open both eyes and wait past cooldown
        t += 900L
        val ready = detector.processFrame(openFrame(t))
        assertEquals(TrackingStatus.Ready, ready.status)
        t += 50L

        // Left wink should now fire PREV_VIDEO when enabled in config
        detector.updateConfig(WinkConfig(minHoldMs = 180L, cooldownMs = 1000L, leftWinkAction = ScrollCommand.PREV_VIDEO))
        var leftFired = false
        repeat(6) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.10f,
                    rightEar = 0.30f,
                    leftBlinkBlendshape = 0.92f,
                    rightBlinkBlendshape = 0.05f,
                )
            )
            if (res.triggeredCommand == ScrollCommand.PREV_VIDEO) {
                leftFired = true
            }
            t += 50L
        }
        assertTrue(leftFired)
    }

    @Test
    fun `turned head pauses wink detection safely`() {
        val detector = WinkDetector(WinkConfig(minHoldMs = 150L, maxYawRatio = 0.24f))
        var t = calibrate(detector)

        repeat(6) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.30f,
                    rightEar = 0.10f,
                    leftBlinkBlendshape = 0.05f,
                    rightBlinkBlendshape = 0.92f,
                    yawRatio = 0.34f,
                )
            )
            assertNull(res.triggeredCommand)
            assertEquals(TrackingStatus.HeadTurned, res.status)
            t += 50L
        }
    }

    @Test
    fun `real OnePlus 13 telemetry right wink fires despite left cheek-squint blendshape bleed`() {
        val detector = WinkDetector()
        var t = 0L
        // Calibrate using real observed open-eye values from latest_frame.jpg
        repeat(12) {
            detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.22f,
                    rightEar = 0.21f,
                    leftBlinkBlendshape = 0.21f,
                    rightBlinkBlendshape = 0.20f,
                    yawRatio = -0.05f,
                )
            )
            t += 50L
        }

        // Simulated natural bilateral blink even with asymmetrical blink timing
        repeat(6) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.06f,
                    rightEar = 0.04f,
                    leftBlinkBlendshape = 0.78f,
                    rightBlinkBlendshape = 0.81f,
                    yawRatio = -0.02f,
                )
            )
            assertNull("Bilateral blink must NEVER fire", res.triggeredCommand)
            t += 50L
        }

        // Observed wink frame: right EAR=0.09 (closed), left EAR=0.19 (open vs 0.21 baseline) with b=0.58 bleed
        var fired = false
        repeat(6) {
            val res = detector.processFrame(
                EyeFrameSample(
                    timestampMs = t,
                    faceDetected = true,
                    leftEar = 0.19f,
                    rightEar = 0.09f,
                    leftBlinkBlendshape = 0.58f,
                    rightBlinkBlendshape = 0.46f,
                    yawRatio = -0.05f,
                )
            )
            if (res.triggeredCommand == ScrollCommand.NEXT_VIDEO) fired = true
            t += 50L
        }
        assertTrue("Right wink must fire even with left blendshape bleed", fired)
    }
}
