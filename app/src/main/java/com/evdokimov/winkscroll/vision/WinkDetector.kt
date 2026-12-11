package com.evdokimov.winkscroll.vision

enum class WinkSide {
    LEFT,
    RIGHT,
}

enum class ScrollCommand {
    NEXT_VIDEO,
    PREV_VIDEO,
    LIKE_DOUBLE_TAP,
    DISABLED,
}

data class WinkConfig(
    val minHoldMs: Long = 180L,
    val cooldownMs: Long = 1100L,
    val closeThreshold: Float = 0.60f,
    val openMaxThreshold: Float = 0.34f,
    val maxYawRatio: Float = 0.30f,
    val swapEyes: Boolean = false,
    val rightWinkAction: ScrollCommand = ScrollCommand.NEXT_VIDEO,
    val leftWinkAction: ScrollCommand = ScrollCommand.DISABLED,
)

data class EyeFrameSample(
    val timestampMs: Long,
    val faceDetected: Boolean,
    val leftEar: Float = 0.28f,
    val rightEar: Float = 0.28f,
    val leftBlinkBlendshape: Float = -1f,
    val rightBlinkBlendshape: Float = -1f,
    val yawRatio: Float = 0f,
)

sealed interface TrackingStatus {
    data object NoFace : TrackingStatus
    data object HeadTurned : TrackingStatus
    data class Calibrating(val progress: Float) : TrackingStatus
    data object Ready : TrackingStatus
    data class WinkHolding(val side: WinkSide, val progress: Float) : TrackingStatus
    data class Triggered(val side: WinkSide, val command: ScrollCommand) : TrackingStatus
    data object CooldownWaitOpen : TrackingStatus
}

data class WinkEvaluation(
    val status: TrackingStatus,
    val leftClosedScore: Float,
    val rightClosedScore: Float,
    val baselineLeftEar: Float,
    val baselineRightEar: Float,
    val leftEar: Float = 0f,
    val rightEar: Float = 0f,
    val leftBlend: Float = -1f,
    val rightBlend: Float = -1f,
    val yawRatio: Float = 0f,
    val triggeredCommand: ScrollCommand? = null,
)

/**
 * Finite-state machine that distinguishes intentional single-eye winks
 * from natural bilateral blinks, head turns, and squints.
 */
class WinkDetector(
    private var config: WinkConfig = WinkConfig(),
) {
    private enum class State {
        IDLE,
        CANDIDATE,
        WAIT_OPEN,
    }

    private var state: State = State.IDLE
    private var candidateSide: WinkSide? = null
    private var candidateStartMs: Long = 0L
    private var lastTriggerMs: Long = -10_000L

    private var leftBaselineEar: Float = DEFAULT_EAR
    private var rightBaselineEar: Float = DEFAULT_EAR
    private var calibrationSamples: Int = 0

    fun updateConfig(newConfig: WinkConfig) {
        config = newConfig
    }

    fun resetCalibration() {
        calibrationSamples = 0
        leftBaselineEar = DEFAULT_EAR
        rightBaselineEar = DEFAULT_EAR
        state = State.IDLE
        candidateSide = null
    }

    fun processFrame(sample: EyeFrameSample): WinkEvaluation {
        if (!sample.faceDetected) {
            state = State.IDLE
            candidateSide = null
            return evalResult(sample, TrackingStatus.NoFace, 0f, 0f)
        }

        if (kotlin.math.abs(sample.yawRatio) > config.maxYawRatio) {
            if (state == State.CANDIDATE) {
                state = State.IDLE
                candidateSide = null
            }
            return evalResult(sample, TrackingStatus.HeadTurned, 0f, 0f)
        }

        val rawLeftEar = if (config.swapEyes) sample.rightEar else sample.leftEar
        val rawRightEar = if (config.swapEyes) sample.leftEar else sample.rightEar
        val rawLeftBlend = if (config.swapEyes) sample.rightBlinkBlendshape else sample.leftBlinkBlendshape
        val rawRightBlend = if (config.swapEyes) sample.leftBlinkBlendshape else sample.rightBlinkBlendshape

        // Auto-calibrate baseline EAR only when both eyes are reliably open
        val blendIndicatesOpen = (rawLeftBlend < 0f || rawLeftBlend < 0.26f) &&
            (rawRightBlend < 0f || rawRightBlend < 0.26f)
        val earLooksPhysiological = rawLeftEar in 0.16f..0.48f && rawRightEar in 0.16f..0.48f
        if (blendIndicatesOpen && earLooksPhysiological && kotlin.math.abs(sample.yawRatio) < 0.16f) {
            if (calibrationSamples < CALIBRATION_TARGET) {
                calibrationSamples++
                val w = 1f / calibrationSamples
                leftBaselineEar = if (calibrationSamples == 1) rawLeftEar else leftBaselineEar + w * (rawLeftEar - leftBaselineEar)
                rightBaselineEar = if (calibrationSamples == 1) rawRightEar else rightBaselineEar + w * (rawRightEar - rightBaselineEar)
            } else {
                // Slow adaptation for changing lighting/glasses angle
                leftBaselineEar = 0.985f * leftBaselineEar + 0.015f * rawLeftEar
                rightBaselineEar = 0.985f * rightBaselineEar + 0.015f * rawRightEar
            }
            leftBaselineEar = leftBaselineEar.coerceIn(0.18f, 0.42f)
            rightBaselineEar = rightBaselineEar.coerceIn(0.18f, 0.42f)
        }

        val leftScore = computeClosedScore(rawLeftEar, leftBaselineEar, rawLeftBlend)
        val rightScore = computeClosedScore(rawRightEar, rightBaselineEar, rawRightBlend)

        if (calibrationSamples < CALIBRATION_MIN_READY) {
            return evalResult(
                sample,
                TrackingStatus.Calibrating(calibrationSamples.toFloat() / CALIBRATION_MIN_READY),
                leftScore,
                rightScore,
            )
        }

        val rightWinkActive = rightScore >= config.closeThreshold && leftScore <= config.openMaxThreshold
        val leftWinkActive = leftScore >= config.closeThreshold && rightScore <= config.openMaxThreshold
        val bothOpen = leftScore <= config.openMaxThreshold && rightScore <= config.openMaxThreshold

        // Strict mutual exclusion: normal bilateral blink keeps both scores high -> neither is active
        val activeSide: WinkSide? = when {
            rightWinkActive && !leftWinkActive -> WinkSide.RIGHT
            leftWinkActive && !rightWinkActive -> WinkSide.LEFT
            else -> null
        }

        return when (state) {
            State.WAIT_OPEN -> {
                val cooldownDone = (sample.timestampMs - lastTriggerMs) >= config.cooldownMs
                if (bothOpen && cooldownDone) {
                    state = State.IDLE
                    evalResult(sample, TrackingStatus.Ready, leftScore, rightScore)
                } else {
                    evalResult(sample, TrackingStatus.CooldownWaitOpen, leftScore, rightScore)
                }
            }

            State.IDLE -> {
                if (activeSide != null && commandFor(activeSide) != ScrollCommand.DISABLED) {
                    state = State.CANDIDATE
                    candidateSide = activeSide
                    candidateStartMs = sample.timestampMs
                    evalResult(sample, TrackingStatus.WinkHolding(activeSide, 0f), leftScore, rightScore)
                } else {
                    evalResult(sample, TrackingStatus.Ready, leftScore, rightScore)
                }
            }

            State.CANDIDATE -> {
                if (activeSide != candidateSide || activeSide == null) {
                    // Cancelled: eye opened early or turned into a bilateral blink
                    state = State.IDLE
                    candidateSide = null
                    evalResult(sample, TrackingStatus.Ready, leftScore, rightScore)
                } else {
                    val heldMs = sample.timestampMs - candidateStartMs
                    val progress = (heldMs.toFloat() / config.minHoldMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                    if (heldMs >= config.minHoldMs) {
                        val cmd = commandFor(activeSide)
                        lastTriggerMs = sample.timestampMs
                        state = State.WAIT_OPEN
                        candidateSide = null
                        if (cmd != ScrollCommand.DISABLED) {
                            evalResult(
                                sample,
                                TrackingStatus.Triggered(activeSide, cmd),
                                leftScore,
                                rightScore,
                                triggeredCommand = cmd,
                            )
                        } else {
                            evalResult(sample, TrackingStatus.CooldownWaitOpen, leftScore, rightScore)
                        }
                    } else {
                        evalResult(sample, TrackingStatus.WinkHolding(activeSide, progress), leftScore, rightScore)
                    }
                }
            }
        }
    }

    private fun commandFor(side: WinkSide): ScrollCommand = when (side) {
        WinkSide.RIGHT -> config.rightWinkAction
        WinkSide.LEFT -> config.leftWinkAction
    }

    private fun computeClosedScore(ear: Float, baselineEar: Float, blinkBlend: Float): Float {
        val earClosure = ((baselineEar - ear) / (baselineEar * 0.52f)).coerceIn(0f, 1f)
        return if (blinkBlend >= 0f) {
            (0.62f * blinkBlend.coerceIn(0f, 1f) + 0.38f * earClosure).coerceIn(0f, 1f)
        } else {
            earClosure
        }
    }

    private fun evalResult(
        sample: EyeFrameSample,
        status: TrackingStatus,
        leftScore: Float,
        rightScore: Float,
        triggeredCommand: ScrollCommand? = null,
    ) = WinkEvaluation(
        status = status,
        leftClosedScore = leftScore,
        rightClosedScore = rightScore,
        baselineLeftEar = leftBaselineEar,
        baselineRightEar = rightBaselineEar,
        leftEar = sample.leftEar,
        rightEar = sample.rightEar,
        leftBlend = sample.leftBlinkBlendshape,
        rightBlend = sample.rightBlinkBlendshape,
        yawRatio = sample.yawRatio,
        triggeredCommand = triggeredCommand,
    )

    companion object {
        private const val DEFAULT_EAR = 0.28f
        private const val CALIBRATION_MIN_READY = 10
        private const val CALIBRATION_TARGET = 25
    }
}
