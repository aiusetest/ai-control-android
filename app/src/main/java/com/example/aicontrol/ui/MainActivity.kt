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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.aicontrol.a11y.A11yService
import com.example.aicontrol.agent.AgentListener
import com.example.aicontrol.agent.RunState
import com.example.aicontrol.agent.StopReason
import com.example.aicontrol.capture.CaptureCoordinator
import com.example.aicontrol.capture.ScreenCaptureService
import com.example.aicontrol.core.Logger
import com.example.aicontrol.data.AppGraph
import com.example.aicontrol.data.Settings
import com.example.aicontrol.overlay.OverlayService
import com.example.aicontrol.ui.theme.AiControlTheme
import com.example.aicontrol.ui.theme.TextMode
import com.example.aicontrol.ui.theme.formatColorHex
import com.example.aicontrol.ui.theme.parseColorHex
import kotlin.math.roundToInt

/**
 * 主界面：任务指令、设置（Base URL / API Key / 配色）、权限引导、一键启动。
 * 运行时入口同时在悬浮窗（docs/02 §13）。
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
            var s by remember { mutableStateOf(AppGraph.settings()) }
            var status by remember { mutableStateOf("就绪") }
            var goal by remember { mutableStateOf("") }
            var askQuestion by remember { mutableStateOf<String?>(null) }

            // 引擎事件 → 界面状态（修「状态永远停在就绪」）。
            DisposableEffect(Unit) {
                val listener = object : AgentListener {
                    override fun onState(state: RunState, step: Int, detail: String) {
                        status = if (step > 0) "${stateLabel(state)} · 第${step}步 ${detail}".trim()
                        else stateLabel(state)
                    }

                    override fun onStep(step: Int, actionKey: String, ok: Boolean, detail: String) {
                        status = "第${step}步 ${actionKey}：${if (ok) "成功" else "失败 $detail"}"
                    }

                    override fun onStop(reason: StopReason, summary: String) {
                        status = "已结束（${reasonLabel(reason)}）：$summary"
                    }

                    override fun onAskUser(question: String) {
                        askQuestion = question
                    }
                }
                AppGraph.addListener(listener)
                onDispose { AppGraph.removeListener(listener) }
            }

            AiControlTheme(
                textMode = TextMode.parse(s.textMode),
                customText = s.customTextColor
            ) {
                MainScreen(
                    settings = s,
                    status = status,
                    goal = goal,
                    lastGoal = AppGraph.lastGoal,
                    a11yOn = A11yService.isConnected,
                    captureNeeded = CaptureCoordinator.needsConsent && !CaptureCoordinator.hasSource(),
                    overlayAllowed = OverlayService.canDraw(this),
                    onGoal = { goal = it },
                    onSettings = {
                        s = it
                        AppGraph.settingsStore.save(it)
                        status = "已保存"
                    },
                    onOpenA11y = { openAccessibilitySettings() },
                    onRequestCapture = { requestCaptureConsent() },
                    onRequestOverlay = { requestOverlayPermission() },
                    onStart = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
                        }
                        OverlayService.start(this)
                        if (goal.isBlank()) status = "未填写指令，将自动判断当前界面的主要任务"
                        AppGraph.startRun(goal)
                        goal = AppGraph.lastGoal
                    },
                    onStop = { AppGraph.stopRun() }
                )

                askQuestion?.let { q ->
                    AlertDialog(
                        onDismissRequest = { askQuestion = null },
                        title = { Text("需要你确认") },
                        text = { Text(q) },
                        confirmButton = {
                            TextButton(onClick = {
                                askQuestion = null
                                AppGraph.resumeFromUser()
                            }) { Text("确认继续") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                askQuestion = null
                                AppGraph.stopRun()
                            }) { Text("放弃任务") }
                        }
                    )
                }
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

private fun stateLabel(state: RunState): String = when (state) {
    RunState.IDLE -> "空闲"
    RunState.PREPARING -> "准备中"
    RunState.WAITING_CAPTURE -> "等待屏幕授权"
    RunState.WAITING_USER -> "等待确认"
    RunState.RUNNING -> "运行中"
    RunState.PAUSED -> "已暂停"
    RunState.STOPPING -> "正在停止"
    RunState.DONE -> "已结束"
}

private fun reasonLabel(reason: StopReason): String = when (reason) {
    StopReason.STEP_LIMIT -> "步数用尽"
    StopReason.TIME_LIMIT -> "超时"
    StopReason.COST_LIMIT -> "花费超限"
    StopReason.USER_STOP -> "你中止了任务"
    StopReason.LOOP -> "检测到循环"
    StopReason.ERROR -> "出错"
    StopReason.NO_API_KEY -> "未配置 API Key"
    StopReason.COMPLETED -> "任务完成"
}

private fun modeLabel(mode: TextMode): String = when (mode) {
    TextMode.SYSTEM -> "跟随系统"
    TextMode.LIGHT -> "浅色"
    TextMode.DARK -> "深色"
    TextMode.CUSTOM -> "自定义"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    settings: Settings,
    status: String,
    goal: String,
    lastGoal: String,
    a11yOn: Boolean,
    captureNeeded: Boolean,
    overlayAllowed: Boolean,
    onGoal: (String) -> Unit,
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
        if (lastGoal.isNotBlank()) {
            TextButton(onClick = { onGoal(lastGoal) }) {
                Text("上次指令：$lastGoal")
            }
        }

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
            value = goal,
            onValueChange = onGoal,
            label = { Text("任务指令（给 AI 的目标）") },
            placeholder = { Text("例如：打开设置，把屏幕亮度调到 50%") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = settings.baseUrl,
            onValueChange = { onSettings(settings.copy(baseUrl = it)) },
            label = { Text("Base URL（OpenAI 兼容）") },
            placeholder = { Text("https://api.deepseek.com/v1") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = settings.apiKey,
            onValueChange = { onSettings(settings.copy(apiKey = it)) },
            label = { Text("API Key（本机加密保存）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = settings.model,
            onValueChange = { onSettings(settings.copy(model = it)) },
            label = { Text("模型名") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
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

        TextColorSection(settings, onSettings)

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
            Row(verticalAlignment = Alignment.CenterVertically) {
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

/** 界面文字颜色：跟随系统 / 浅色 / 深色 / 自定义。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TextColorSection(settings: Settings, onSettings: (Settings) -> Unit) {
    val current = TextMode.parse(settings.textMode)
    Text("界面文字颜色", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextMode.entries.forEach { mode ->
            FilterChip(
                selected = current == mode,
                onClick = { onSettings(settings.copy(textMode = mode.name.lowercase())) },
                label = { Text(modeLabel(mode)) }
            )
        }
    }
    if (current == TextMode.CUSTOM) {
        var raw by remember { mutableStateOf(formatColorHex(settings.customTextColor)) }
        val parsed = parseColorHex(raw)
        OutlinedTextField(
            value = raw,
            onValueChange = {
                raw = it
                parseColorHex(it)?.let { color -> onSettings(settings.copy(customTextColor = color)) }
            },
            label = { Text("自定义文字色 #RRGGBB") },
            isError = parsed == null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (parsed == null) {
            Text("格式应为 #RRGGBB，例如 #1A1C1E", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ReadyRow(label: String, ok: Boolean, onClick: () -> Unit, action: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("${label}：${if (ok) "已就绪" else "未就绪"}")
        if (!ok) {
            TextButton(onClick = onClick) { Text(action) }
        }
    }
}

@Composable
private fun TextButtonRow(label: String, expanded: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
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
