package com.example.aicontrol.action

import com.example.aicontrol.a11y.A11yService
import com.example.aicontrol.capture.CaptureHub
import com.example.aicontrol.core.Logger
import com.example.aicontrol.data.Settings
import com.example.aicontrol.percept.ObservationMath
import kotlinx.coroutines.delay

/** 单步执行结果。 */
data class ExecResult(
    val ok: Boolean,
    val code: Int = 0,
    val detail: String = ""
) {
    val isError: Boolean get() = !ok

    companion object {
        fun ok(detail: String = "ok") = ExecResult(true, 0, detail)
        fun err(code: Int, detail: String) = ExecResult(false, code, detail)

        const val NO_ACTION = 1
        const val NOT_CONNECTED = 20
        const val UNKNOWN_TYPE = 22
        const val COORD_OUT_OF_BOUNDS = 24
        const val NODE_NOT_FOUND = 25
        const val NOT_EDITABLE = 26
        const val GLOBAL_FAILED = 27
        const val APP_NOT_FOUND = 30
        const val SECURE_WINDOW = 41

        /** 通用动作失败（手势/点击/输入等执行未成功）。 */
        const val ACTION_FAILED = 12
    }
}

/**
 * 动作执行器：把模型给出的 [ActionEnvelope] 落到无障碍/系统层。
 * 坐标铁律：模型坐标是图像空间，这里一律 ÷scale 还原到设备空间（docs/02 §5.6）。
 */
class ActionExecutor(
    private val settings: () -> Settings,
    private val hub: () -> CaptureHub?
) {

    suspend fun execute(envelope: ActionEnvelope): ExecResult {
        val s = settings()
        if (envelope is ActionEnvelope.Unknown) {
            return ExecResult.err(ExecResult.UNKNOWN_TYPE, "未知动作类型: ${envelope.raw.take(120)}")
        }
        if (!A11yService.isConnected) {
            return ExecResult.err(ExecResult.NOT_CONNECTED, "无障碍服务未连接")
        }
        val result = when (envelope) {
            is ActionEnvelope.TapNode -> tapNode(envelope.nodeId)
            is ActionEnvelope.Tap -> tap(envelope.x, envelope.y)
            is ActionEnvelope.LongPress -> longPress(envelope.x, envelope.y, envelope.durationMs)
            is ActionEnvelope.LongPressNode -> longPressNode(envelope.nodeId, envelope.durationMs)
            is ActionEnvelope.Swipe -> swipePoints(envelope.points, envelope.durationMs)
            is ActionEnvelope.SwipeDirection -> swipeDir(envelope.dir, envelope.nodeId)
            is ActionEnvelope.Scroll -> scroll(envelope.dir, envelope.nodeId)
            is ActionEnvelope.SetText -> setText(envelope.nodeId, envelope.text)
            is ActionEnvelope.ClearText -> clearText(envelope.nodeId)
            is ActionEnvelope.PressKey -> pressKey(envelope.key)
            is ActionEnvelope.Global -> global(envelope.action)
            is ActionEnvelope.LaunchApp -> launch(envelope.pkg)
            is ActionEnvelope.OpenUrl -> openUrl(envelope.url)
            is ActionEnvelope.Wait -> { delay(envelope.ms.coerceIn(0, 5000)); ExecResult.ok("等待 ${envelope.ms}ms") }
            is ActionEnvelope.Observe -> ExecResult.ok("observe")
            is ActionEnvelope.AskUser -> ExecResult.ok("已请求人工确认")
            is ActionEnvelope.Finish -> ExecResult.ok("finish: ${envelope.reason}")
            is ActionEnvelope.Unknown -> ExecResult.err(ExecResult.UNKNOWN_TYPE, "unknown")
        }
        if (s.gestureDelayMs > 0L && result.ok) delay(s.gestureDelayMs)
        return result
    }

    private fun node(id: Int?) = if (id == null) null else runCatching { A11yService.walkTree().nodes[id] }.getOrNull()

    private fun tapNode(id: Int?): ExecResult {
        if (id == null) return ExecResult.err(ExecResult.UNKNOWN_TYPE, "缺少 node_id")
        val n = node(id) ?: return ExecResult.err(ExecResult.NODE_NOT_FOUND, "节点 $id 不在当前树")
        if (!A11yService.tapNode(n, 0L)) return ExecResult.err(ExecResult.ACTION_FAILED, "节点 $id 点击失败")
        return ExecResult.ok("tap_node $id")
    }

    private fun longPressNode(id: Int?, durationMs: Long): ExecResult {
        if (id == null) return ExecResult.err(ExecResult.UNKNOWN_TYPE, "缺少 node_id")
        val n = node(id) ?: return ExecResult.err(ExecResult.NODE_NOT_FOUND, "节点 $id 不在当前树")
        if (!A11yService.longPressNode(n, 0L)) return ExecResult.err(ExecResult.ACTION_FAILED, "节点 $id 长按失败")
        return ExecResult.ok("long_press_node $id ${durationMs}ms")
    }

    private fun tap(x: Int, y: Int): ExecResult = tapDevicePoint(x, y)

    private fun longPress(x: Int, y: Int, durationMs: Long): ExecResult {
        val (dx, dy) = toDevice(x, y) ?: return coordinateError(x, y)
        return if (A11yService.longPressAt(dx, dy, durationMs.coerceIn(200, 5000), 0L)) {
            ExecResult.ok("long_press ($dx,$dy) ${durationMs}ms")
        } else {
            ExecResult.err(ExecResult.ACTION_FAILED, "手势执行失败")
        }
    }

    private fun tapDevicePoint(x: Int, y: Int): ExecResult {
        val (dx, dy) = toDevice(x, y) ?: return coordinateError(x, y)
        return if (A11yService.tapAt(dx, dy, 0L)) ExecResult.ok("tap ($dx,$dy)") else ExecResult.err(ExecResult.ACTION_FAILED, "手势执行失败")
    }

    private fun swipePoints(points: List<Pair<Int, Int>>, durationMs: Long): ExecResult {
        if (points.size < 2) return ExecResult.err(ExecResult.UNKNOWN_TYPE, "swipe 至少需要 2 个点")
        val device = ArrayList<Pair<Float, Float>>(points.size)
        for (p in points) {
            val (dx, dy) = toDevice(p.first, p.second) ?: return coordinateError(p.first, p.second)
            device.add(dx.toFloat() to dy.toFloat())
        }
        val ok = A11yService.swipePath(device, durationMs.coerceIn(80, 5000), 0L)
        return if (ok) ExecResult.ok("swipe ${points.size}点") else ExecResult.err(ExecResult.ACTION_FAILED, "手势执行失败")
    }

    private fun swipeDir(dir: String, nodeId: Int?): ExecResult {
        val h = hub() ?: return ExecResult.err(ExecResult.NOT_CONNECTED, "截图枢纽未初始化")
        if (h.imageWidth <= 0 || h.imageHeight <= 0) return ExecResult.err(42, "尚无截图尺寸")
        val cx = h.imageWidth / 2
        val cy = h.imageHeight / 2
        val margin = minOf(h.imageWidth, h.imageHeight) / 4
        val from = when (dir) {
            "left" -> (cx + margin) to cy
            "right" -> (cx - margin) to cy
            "up" -> cx to (cy + margin)
            "down" -> cx to (cy - margin)
            else -> return ExecResult.err(ExecResult.UNKNOWN_TYPE, "direction 只支持 left/right/up/down")
        }
        val toPoint = when (dir) {
            "left" -> (cx - margin) to cy
            "right" -> (cx + margin) to cy
            "up" -> cx to (cy - margin)
            else -> cx to (cy + margin)
        }
        return swipePoints(listOf(from, toPoint), 300L)
    }

    private fun scroll(dir: String, nodeId: Int?): ExecResult {
        val n = node(nodeId)
            ?: runCatching { A11yService.walkTree().nodes.values.firstOrNull { it.isScrollable } }.getOrNull()
        if (n == null) return ExecResult.err(ExecResult.NODE_NOT_FOUND, "未找到可滚动节点")
        val forward = !(dir == "up" || dir == "left" || dir == "backward")
        return if (A11yService.scrollNode(n, forward)) ExecResult.ok("scroll $dir") else ExecResult.err(ExecResult.ACTION_FAILED, "scroll 失败")
    }

    private fun setText(nodeId: Int?, text: String): ExecResult {
        if (text.isEmpty()) return ExecResult.err(ExecResult.UNKNOWN_TYPE, "text 不能为空")
        val n = node(nodeId)
            ?: runCatching { A11yService.walkTree().nodes.values.firstOrNull { it.isEditable } }.getOrNull()
            ?: return ExecResult.err(ExecResult.NOT_EDITABLE, "未找到可编辑节点（先点击输入框）")
        val ok = A11yService.setTextNode(n, text, 0L)
        return if (ok) ExecResult.ok("set_text ${text.length}字符") else ExecResult.err(ExecResult.ACTION_FAILED, "文本写入失败")
    }

    private fun clearText(nodeId: Int?): ExecResult {
        val n = node(nodeId)
            ?: runCatching { A11yService.walkTree().nodes.values.firstOrNull { it.isEditable } }.getOrNull()
            ?: return ExecResult.err(ExecResult.NOT_EDITABLE, "未找到可编辑节点")
        return if (A11yService.clearNode(n)) ExecResult.ok("clear_text") else ExecResult.err(ExecResult.ACTION_FAILED, "清空失败")
    }

    private fun pressKey(key: String): ExecResult {
        val action = when (key.lowercase()) {
            "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
            "notification" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> 1 /* GLOBAL_ACTION_QUICK_SETTINGS */
            else -> return ExecResult.err(ExecResult.UNKNOWN_TYPE, "press_key 仅支持 back/home/recents/notification/quick_settings")
        }
        return if (A11yService.doGlobalAction(action)) ExecResult.ok("press_key $key") else ExecResult.err(ExecResult.ACTION_FAILED, "系统键失败")
    }

    private fun global(action: String): ExecResult {
        val ga = when (action.lowercase()) {
            "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "power_dialog" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "dismiss_notification" -> 2 /* GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE */
            "lock_screen" -> 3 /* GLOBAL_ACTION_LOCK_SCREEN */
            else -> return ExecResult.err(ExecResult.UNKNOWN_TYPE, "global 仅支持 back/home/recents/notifications/power_dialog")
        }
        return if (A11yService.doGlobalAction(ga)) ExecResult.ok("global $action") else ExecResult.err(ExecResult.ACTION_FAILED, "系统动作失败")
    }

    private fun launch(pkg: String): ExecResult =
        if (A11yService.launchPackage(pkg)) ExecResult.ok("launch $pkg") else ExecResult.err(ExecResult.APP_NOT_FOUND, "应用未启动: $pkg")

    private fun openUrl(url: String): ExecResult =
        if (A11yService.openUrl(url)) ExecResult.ok("open_url") else ExecResult.err(ExecResult.ACTION_FAILED, "打开链接失败")

    private fun toDevice(x: Int, y: Int): Pair<Int, Int>? {
        val h = hub() ?: return null
        val w = h.imageWidth
        val ht = h.imageHeight
        if (w <= 0 || ht <= 0 || h.scale <= 0) return null
        if (x < 0 || y < 0 || x > w || y > ht) return null
        val scale = h.scale
        return ObservationMath.toDevice(x, scale) to ObservationMath.toDevice(y, scale)
    }

    private fun coordinateError(x: Int, y: Int): ExecResult =
        ExecResult.err(ExecResult.COORD_OUT_OF_BOUNDS, "坐标($x,$y)越界或无缩放信息")

    companion object {
        private const val TAG = "exec"
    }
}
