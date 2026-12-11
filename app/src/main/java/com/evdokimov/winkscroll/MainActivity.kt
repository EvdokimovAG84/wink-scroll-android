package com.evdokimov.winkscroll

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.evdokimov.winkscroll.data.TrackerBus
import com.evdokimov.winkscroll.service.TikTokScrollAccessibilityService
import com.evdokimov.winkscroll.service.WinkTrackerService
import com.evdokimov.winkscroll.vision.ScrollCommand
import com.evdokimov.winkscroll.vision.TrackingStatus
import com.evdokimov.winkscroll.vision.WinkConfig

private val AppColors = darkColorScheme(
    primary = Color(0xFF00E5FF),
    secondary = Color(0xFFFF2E63),
    background = Color(0xFF0D1017),
    surface = Color(0xFF161B26),
    onPrimary = Color(0xFF071318),
    onBackground = Color(0xFFF3F6FC),
    onSurface = Color(0xFFF3F6FC),
)

class MainActivity : ComponentActivity() {

    private var hasCameraPerm by mutableStateOf(false)
    private var hasNotifPerm by mutableStateOf(false)
    private var hasOverlayPerm by mutableStateOf(false)
    private var accessibilityEnabled by mutableStateOf(false)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshPermissions() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TrackerBus.loadConfig(this)
        refreshPermissions()

        setContent {
            MaterialTheme(colorScheme = AppColors) {
                WinkScrollScreen(
                    hasCamera = hasCameraPerm,
                    hasNotif = hasNotifPerm,
                    hasOverlay = hasOverlayPerm,
                    accessibilityEnabled = accessibilityEnabled,
                    onRequestPerms = ::requestRuntimePermissions,
                    onOpenAccessibility = ::openAccessibilitySettings,
                    onOpenAppDetails = ::openAppInfoSettings,
                    onOpenOverlay = ::openOverlaySettings,
                    onOpenTikTok = ::launchTikTok,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        hasCameraPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasNotifPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        hasOverlayPerm = Settings.canDrawOverlays(this)
        accessibilityEnabled = isAccessibilityServiceEnabled()
        TrackerBus.updateSnapshot { it.copy(accessibilityReady = accessibilityEnabled) }
    }

    private fun requestRuntimePermissions() {
        val list = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permLauncher.launch(list.toTypedArray())
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        if (TikTokScrollAccessibilityService.instance != null) return true
        val expected = ComponentName(this, TikTokScrollAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openAppInfoSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"),
            )
        )
    }

    private fun openOverlaySettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName"),
            )
        )
    }

    private fun launchTikTok() {
        val pkgs = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
        for (pkg in pkgs) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                startActivity(intent)
                return
            }
        }
        Toast.makeText(this, "TikTok не найден — открой любое приложение вручную", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WinkScrollScreen(
    hasCamera: Boolean,
    hasNotif: Boolean,
    hasOverlay: Boolean,
    accessibilityEnabled: Boolean,
    onRequestPerms: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenTikTok: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snap by TrackerBus.snapshot.collectAsState()
    val cfg by TrackerBus.config.collectAsState()
    val overlayEnabled by TrackerBus.overlayEnabled.collectAsState()

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner, snap.isRunning) {
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    WinkTrackerService.pendingSurfaceProvider = previewView.surfaceProvider
                    WinkTrackerService.instance?.attachPreviewSurface(previewView.surfaceProvider)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    WinkTrackerService.pendingSurfaceProvider = null
                    WinkTrackerService.instance?.attachPreviewSurface(null)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        if (snap.isRunning) {
            WinkTrackerService.pendingSurfaceProvider = previewView.surfaceProvider
            WinkTrackerService.instance?.attachPreviewSurface(previewView.surfaceProvider)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            WinkTrackerService.pendingSurfaceProvider = null
            WinkTrackerService.instance?.attachPreviewSurface(null)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1017))
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "WinkScroll",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
        )
        Text(
            text = "Листание TikTok подмигиванием (OnePlus 13 / Android 15)",
            fontSize = 13.sp,
            color = Color(0xFF94A3B8),
        )

        // Live Monitor & Preview Card
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF161B26)),
            shape = RoundedCornerShape(18.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 104.dp, height = 136.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.5.dp, Color(0xFF283246), RoundedCornerShape(14.dp))
                            .background(Color(0xFF090B10)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (snap.isRunning && hasCamera) {
                            AndroidView(
                                factory = { previewView },
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text("Камера\nвыкл.", color = Color(0xFF64748B), fontSize = 12.sp)
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = formatStatus(snap.status, snap.isRunning, snap.isPaused),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor(snap.status, snap.isRunning, snap.isPaused),
                        )
                        Text(
                            text = "Свайпов: ${snap.scrollCount}  •  ${snap.lastCommandLabel}",
                            fontSize = 12.sp,
                            color = Color(0xFFCBD5E1),
                        )

                        EyeMeter("Левый глаз", snap.leftClosedScore, cfg.closeThreshold)
                        EyeMeter("Правый глаз", snap.rightClosedScore, cfg.closeThreshold)
                        Text(
                            text = "yaw=%.2f • EAR L=%.2f R=%.2f".format(snap.yawRatio, snap.leftEar, snap.rightEar),
                            fontSize = 11.sp,
                            color = Color(0xFF64748B),
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { WinkTrackerService.instance?.recalibrate() },
                                enabled = snap.isRunning,
                            ) {
                                Text("Калибровка", fontSize = 12.sp)
                            }
                        }
                    }
                }

                snap.errorMessage?.let { err ->
                    Text(text = err, color = Color(0xFFFF6B6B), fontSize = 12.sp)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            if (!hasCamera || !hasNotif) {
                                onRequestPerms()
                            } else if (snap.isRunning) {
                                WinkTrackerService.stop(context)
                            } else {
                                WinkTrackerService.start(context)
                            }
                        },
                        modifier = Modifier.weight(1f).height(48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (snap.isRunning) Color(0xFFFF2E63) else Color(0xFF00E5FF),
                            contentColor = if (snap.isRunning) Color.White else Color(0xFF061318),
                        ),
                    ) {
                        Text(
                            text = if (snap.isRunning) "Остановить" else "Старт трекинга",
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    OutlinedButton(
                        onClick = onOpenTikTok,
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text("TikTok ↗")
                    }
                }
            }
        }

        // Permissions Checklist
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF161B26)),
            shape = RoundedCornerShape(18.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Разрешения", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)

                PermRow(
                    title = "1. Камера и уведомления",
                    ok = hasCamera && hasNotif,
                    btnLabel = if (hasCamera && hasNotif) "Готово" else "Разрешить",
                    onClick = onRequestPerms,
                )
                PermRow(
                    title = "2. Спец. возможности (свайпы)",
                    ok = accessibilityEnabled,
                    btnLabel = if (accessibilityEnabled) "Включено" else "Открыть",
                    onClick = onOpenAccessibility,
                )
                if (!accessibilityEnabled) {
                    Text(
                        text = "OnePlus 13 / Android 15: если пункт «WinkScroll» серый — сначала нажми кнопку ниже → меню ⋮ вверху → «Разрешить доступ к ограниченным настройкам».",
                        fontSize = 12.sp,
                        color = Color(0xFFFBBF24),
                    )
                    OutlinedButton(onClick = onOpenAppDetails) {
                        Text("Сведения о приложении (⋮)", fontSize = 12.sp)
                    }
                }
                PermRow(
                    title = "3. Плавающий статус-индикатор",
                    ok = hasOverlay,
                    btnLabel = if (hasOverlay) "Разрешено" else "Настроить",
                    onClick = onOpenOverlay,
                )
            }
        }

        // Gestures & Sensitivity Card
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF161B26)),
            shape = RoundedCornerShape(18.dp),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Жесты и чувствительность", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)

                Text("Правый глаз:", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                CommandChips(
                    selected = cfg.rightWinkAction,
                    onSelect = { cmd -> TrackerBus.updateConfig(cfg.copy(rightWinkAction = cmd), context) },
                )

                Text("Левый глаз:", fontSize = 13.sp, color = Color(0xFFCBD5E1))
                CommandChips(
                    selected = cfg.leftWinkAction,
                    onSelect = { cmd -> TrackerBus.updateConfig(cfg.copy(leftWinkAction = cmd), context) },
                )

                Text("Время удержания подмигивания: ${cfg.minHoldMs} мс", fontSize = 13.sp)
                Slider(
                    value = cfg.minHoldMs.toFloat(),
                    onValueChange = {
                        val ms = (it / 20f).toInt() * 20L
                        TrackerBus.updateConfig(cfg.copy(minHoldMs = ms.coerceIn(100L, 400L)), context)
                    },
                    valueRange = 100f..400f,
                )

                Text("Порог закрытия глаза: ${(cfg.closeThreshold * 100).toInt()}%", fontSize = 13.sp)
                Slider(
                    value = cfg.closeThreshold,
                    onValueChange = {
                        TrackerBus.updateConfig(cfg.copy(closeThreshold = it.coerceIn(0.42f, 0.80f)), context)
                    },
                    valueRange = 0.42f..0.80f,
                )

                Text("Пауза после свайпа: ${cfg.cooldownMs} мс", fontSize = 13.sp)
                Slider(
                    value = cfg.cooldownMs.toFloat(),
                    onValueChange = {
                        val ms = (it / 100f).toInt() * 100L
                        TrackerBus.updateConfig(cfg.copy(cooldownMs = ms.coerceIn(500L, 2500L)), context)
                    },
                    valueRange = 500f..2500f,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Инвертировать глаза (лево ↔ право)", fontSize = 13.sp)
                    Switch(
                        checked = cfg.swapEyes,
                        onCheckedChange = { TrackerBus.updateConfig(cfg.copy(swapEyes = it), context) },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Плавающий индикатор поверх TikTok", fontSize = 13.sp)
                    Switch(
                        checked = overlayEnabled,
                        onCheckedChange = { TrackerBus.setOverlayEnabled(it, context) },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun EyeMeter(label: String, score: Float, threshold: Float) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, fontSize = 11.sp, color = Color(0xFF94A3B8))
            Text("${(score * 100).toInt()}%", fontSize = 11.sp, color = Color.White)
        }
        LinearProgressIndicator(
            progress = { score.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = if (score >= threshold) Color(0xFFFF2E63) else Color(0xFF00E5FF),
            trackColor = Color(0xFF283246),
        )
    }
}

@Composable
private fun PermRow(title: String, ok: Boolean, btnLabel: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = (if (ok) "✅ " else "⚪ ") + title,
            fontSize = 13.sp,
            color = if (ok) Color(0xFF86EFAC) else Color.White,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = onClick) {
            Text(btnLabel, fontSize = 12.sp)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommandChips(selected: ScrollCommand, onSelect: (ScrollCommand) -> Unit) {
    val items = listOf(
        ScrollCommand.NEXT_VIDEO to "Следующее",
        ScrollCommand.PREV_VIDEO to "Предыдущее",
        ScrollCommand.LIKE_DOUBLE_TAP to "Лайк ❤️",
        ScrollCommand.DISABLED to "Откл.",
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (cmd, label) ->
            FilterChip(
                selected = selected == cmd,
                onClick = { onSelect(cmd) },
                label = { Text(label, fontSize = 12.sp) },
            )
        }
    }
}

private fun formatStatus(status: TrackingStatus, running: Boolean, paused: Boolean): String {
    if (!running) return "Остановлен"
    if (paused) return "⏸️ На паузе"
    return when (status) {
        is TrackingStatus.NoFace -> "😶 Лицо не найдено"
        is TrackingStatus.HeadTurned -> "↩️ Голова повёрнута"
        is TrackingStatus.Calibrating -> "⏳ Калибровка ${(status.progress * 100).toInt()}%"
        is TrackingStatus.Ready -> "👁️ Готов к подмигиванию"
        is TrackingStatus.WinkHolding -> "😉 Удержание ${(status.progress * 100).toInt()}%"
        is TrackingStatus.Triggered -> "⚡ Сработал: ${status.side}"
        is TrackingStatus.CooldownWaitOpen -> "🕒 Открой оба глаза"
    }
}

private fun statusColor(status: TrackingStatus, running: Boolean, paused: Boolean): Color {
    if (!running) return Color(0xFF94A3B8)
    if (paused) return Color(0xFFFBBF24)
    return when (status) {
        is TrackingStatus.Ready -> Color(0xFF4ADE80)
        is TrackingStatus.WinkHolding, is TrackingStatus.Triggered -> Color(0xFFFF2E63)
        is TrackingStatus.Calibrating -> Color(0xFF00E5FF)
        else -> Color(0xFFFBBF24)
    }
}
