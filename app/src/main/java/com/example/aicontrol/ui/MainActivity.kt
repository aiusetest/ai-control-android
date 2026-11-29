package com.example.aicontrol.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.aicontrol.a11y.A11yService
import com.example.aicontrol.capture.CaptureCoordinator
import com.example.aicontrol.capture.ScreenCaptureService
import com.example.aicontrol.core.Logger
import com.example.aicontrol.data.AppGraph
import com.example.aicontrol.data.Settings
import com.example.aicontrol.overlay.OverlayService
import com.example.aicontrol.ui.theme.AiControlTheme
import kotlin.math.roundToInt

/**
 * 主界面：设置（Base URL / API Key / 开关）、权限引导、一键启动。
 * 只做配置与入口，运行时入口是悬浮窗（docs/02 §13）。
 */
class MainActivity : ComponentActivity() {

    private var consentLauncher: ActivityResultLauncher<Intent>? = null
    private val TAG = "main"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        AppGraph.init(this)
        consentLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                startService(Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_CONSENT
                    putExtra("resultCode", result.resultCode)
                    putExtra("data", result.data)
                })
            } else {
                Logger.w(TAG, "capture consent denied")
            }
        }
        setContent {
            AiControlTheme {
                var s by remember { mutableStateOf(AppGraph.settings()) }
                var status by remember { mutableStateOf("就绪") }
                val onStatus: (String) -> Unit = { status = it }
                MainScreen(
                    settings = s,
                    status = status,
                    a11yOn = A11yService.isConnected,
                    captureNeeded = CaptureCoordinator.needsConsent && !CaptureCoordinator.hasSource(),
                    overlayAllowed = OverlayService.canDraw(this),
                    onSettings = {
                        s = it
                        AppGraph.settingsStore.save(it)
                        onStatus("已保存")
                    },
                    onOpenA11y = { openAccessibilitySettings() },
                    onRequestCapture = { requestCaptureConsent() },
                    onRequestOverlay = { requestOverlayPermission() },
                    onStart = {
                        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
                        OverlayService.start(this)
                        AppGraph.startRun("从主界面启动的演示任务")
                    },
                    onStop = { AppGraph.stopRun() }
                )
            }
        }
    }

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    private fun requestOverlayPermission() {
        val intent = OverlayService.settingsIntent(this)
        if (intent.action.isNullOrBlank()) return
        runCatching { startActivity(intent) }
    }

    private fun requestCaptureConsent() {
        if (!CaptureCoordinator.needsConsent) {
            finishWithToast("Android 11+ 无需额外授权")
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val intent = mpm?.createScreenCaptureIntent()
        if (intent == null) {
            finishWithToast("当前系统不支持屏幕捕获授权")
            return
        }
        runCatching { consentLauncher?.launch(intent) }
    }

    private fun finishWithToast(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun MainScreen(
    settings: Settings,
    status: String,
    a11yOn: Boolean,
    captureNeeded: Boolean,
    overlayAllowed: Boolean,
    onSettings: (Settings) -> Unit,
    onOpenA11y: () -> Unit,
    onRequestCapture: () -> Unit,
    onRequestOverlay: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    var advanced by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("AI 控屏", style = MaterialTheme.typography.headlineSmall)
        Text("状态：$status", style = MaterialTheme.typography.bodyMedium)

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("准备工作", style = MaterialTheme.typography.titleSmall)
                ReadyRow("无障碍读屏服务", a11yOn, onOpenA11y, "去开启")
                ReadyRow("屏幕悬浮窗", overlayAllowed, onRequestOverlay, "去授权")
                if (captureNeeded) {
                    ReadyRow("屏幕捕获授权（Android 10）", false, onRequestCapture, "去授权")
                }
            }
        }

        OutlinedTextField(
            value = settings.baseUrl,
            onValueChange = { onSettings(settings.copy(baseUrl = it.trim())) },
            label = { Text("Base URL（OpenAI 兼容）") },
            placeholder = { Text("https://api.deepseek.com/v1") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = settings.apiKey,
            onValueChange = { onSettings(settings.copy(apiKey = it.trim())) },
            label = { Text("API Key（本机加密保存）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = settings.model,
            onValueChange = { onSettings(settings.copy(model = it.trim())) },
            label = { Text("模型名") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Switch(
                checked = settings.useTools,
                onCheckedChange = { onSettings(settings.copy(useTools = it)) }
            )
            Spacer(Modifier.height(8.dp))
            Text("使用 tools 调用（关掉则走 JSON 模式）")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onStart, modifier = Modifier.weight(1f)) { Text("开始任务") }
            Button(onClick = onStop, modifier = Modifier.weight(1f)) { Text("停止") }
        }

        TextButtonRow("高级设置", advanced) { advanced = !advanced }

        if (advanced) {
            AdvSlider("单次任务最多步数", settings.maxSteps.toFloat(), 5f, 100f, 1f) {
                onSettings(settings.copy(maxSteps = it.roundToInt()))
            }
            AdvSlider("单次任务时长上限（分钟）", settings.maxMinutes.toFloat(), 1f, 30f, 1f) {
                onSettings(settings.copy(maxMinutes = it.roundToInt()))
            }
            AdvSlider("单次任务花费上限（元）", settings.maxCostCny.toFloat(), 0.5f, 20f, 0.5f) {
                onSettings(settings.copy(maxCostCny = it.toDouble()))
            }
            AdvSlider("截图压缩长边（px）", settings.imageMaxSide.toFloat(), 640f, 1568f, 32f) {
                onSettings(settings.copy(imageMaxSide = it.roundToInt()))
            }
            AdvSlider("截图最小间隔（ms）", settings.minIntervalMs.toFloat(), 0f, 1000f, 50f) {
                onSettings(settings.copy(minIntervalMs = it.roundToInt().toLong()))
            }
            AdvSlider("动作后停顿（ms）", settings.gestureDelayMs.toFloat(), 0f, 1500f, 50f) {
                onSettings(settings.copy(gestureDelayMs = it.roundToInt().toLong()))
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Switch(
                    checked = settings.clientSideOcr,
                    onCheckedChange = { onSettings(settings.copy(clientSideOcr = it)) }
                )
                Spacer(Modifier.height(8.dp))
                Text("本地 OCR（ML Kit，关闭则完全靠截图）")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ReadyRow(label: String, ok: Boolean, onClick: () -> Unit, action: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Text("${label}：${if (ok) "已就绪" else "未就绪"}")
        if (!ok) {
            androidx.compose.material3.TextButton(onClick = onClick) { Text(action) }
        }
    }
}

@Composable
private fun TextButtonRow(label: String, expanded: Boolean, onClick: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick) {
        Text(if (expanded) "$label ▲" else "$label ▼")
    }
}

@Composable
private fun AdvSlider(label: String, value: Float, min: Float, max: Float, steps: Float, onChange: (Float) -> Unit) {
    Column {
        Text("$label：${value.roundToInt()}")
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = min..max,
            steps = ((max - min) / steps).roundToInt() - 1
        )
    }
}
