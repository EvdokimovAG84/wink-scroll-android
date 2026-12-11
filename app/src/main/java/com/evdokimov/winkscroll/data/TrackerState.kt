package com.evdokimov.winkscroll.data

import android.content.Context
import com.evdokimov.winkscroll.vision.ScrollCommand
import com.evdokimov.winkscroll.vision.TrackingStatus
import com.evdokimov.winkscroll.vision.WinkConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TrackerSnapshot(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val accessibilityReady: Boolean = false,
    val status: TrackingStatus = TrackingStatus.NoFace,
    val leftClosedScore: Float = 0f,
    val rightClosedScore: Float = 0f,
    val leftEar: Float = 0f,
    val rightEar: Float = 0f,
    val leftBlend: Float = -1f,
    val rightBlend: Float = -1f,
    val yawRatio: Float = 0f,
    val baselineLeftEar: Float = 0.28f,
    val baselineRightEar: Float = 0.28f,
    val scrollCount: Int = 0,
    val lastCommandLabel: String = "—",
    val errorMessage: String? = null,
)

object TrackerBus {
    private val _snapshot = MutableStateFlow(TrackerSnapshot())
    val snapshot: StateFlow<TrackerSnapshot> = _snapshot.asStateFlow()

    private val _config = MutableStateFlow(WinkConfig())
    val config: StateFlow<WinkConfig> = _config.asStateFlow()

    private val _overlayEnabled = MutableStateFlow(true)
    val overlayEnabled: StateFlow<Boolean> = _overlayEnabled.asStateFlow()

    fun updateSnapshot(transform: (TrackerSnapshot) -> TrackerSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }

    fun updateConfig(newConfig: WinkConfig, context: Context? = null) {
        _config.value = newConfig
        context?.let { saveConfig(it, newConfig, _overlayEnabled.value) }
    }

    fun setOverlayEnabled(enabled: Boolean, context: Context? = null) {
        _overlayEnabled.value = enabled
        context?.let { saveConfig(it, _config.value, enabled) }
    }

    fun loadConfig(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cfg = WinkConfig(
            minHoldMs = prefs.getLong("minHoldMs", 180L).coerceIn(80L, 600L),
            cooldownMs = prefs.getLong("cooldownMs", 1100L).coerceIn(400L, 3000L),
            closeThreshold = prefs.getFloat("closeThreshold", 0.60f).coerceIn(0.40f, 0.85f),
            openMaxThreshold = prefs.getFloat("openMaxThreshold", 0.34f).coerceIn(0.18f, 0.45f),
            swapEyes = prefs.getBoolean("swapEyes", false),
            rightWinkAction = runCatching {
                ScrollCommand.valueOf(prefs.getString("rightAction", ScrollCommand.NEXT_VIDEO.name)!!)
            }.getOrDefault(ScrollCommand.NEXT_VIDEO),
            leftWinkAction = runCatching {
                ScrollCommand.valueOf(prefs.getString("leftAction", ScrollCommand.DISABLED.name)!!)
            }.getOrDefault(ScrollCommand.DISABLED),
        )
        _config.value = cfg
        _overlayEnabled.value = prefs.getBoolean("overlayEnabled", true)
    }

    private fun saveConfig(context: Context, cfg: WinkConfig, overlay: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong("minHoldMs", cfg.minHoldMs)
            .putLong("cooldownMs", cfg.cooldownMs)
            .putFloat("closeThreshold", cfg.closeThreshold)
            .putFloat("openMaxThreshold", cfg.openMaxThreshold)
            .putBoolean("swapEyes", cfg.swapEyes)
            .putString("rightAction", cfg.rightWinkAction.name)
            .putString("leftAction", cfg.leftWinkAction.name)
            .putBoolean("overlayEnabled", overlay)
            .apply()
    }

    private const val PREFS_NAME = "wink_scroll_prefs"
}
