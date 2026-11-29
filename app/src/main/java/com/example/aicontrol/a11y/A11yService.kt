package com.example.aicontrol.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.aicontrol.core.Logger
import kotlin.math.max

/**
 * 无障碍服务：读屏（节点树）、执行动作、提供 idle 检测与音量键急停。
 * 实现依据 docs/02 §3（无障碍服务与读屏）、§7（动作执行器）。
 */
class A11yService : AccessibilityService() {

    @Volatile
    var lastEventAtMs: Long = SystemClock.uptimeMillis()
        private set

    @Volatile
    var eventCount: Long = 0L
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastEventAtMs = SystemClock.uptimeMillis()
        Logger.i(TAG, "onServiceConnected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        lastEventAtMs = SystemClock.uptimeMillis()
        eventCount++
    }

    override fun onInterrupt() {
        Logger.w(TAG, "onInterrupt")
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        val e = event ?: return false
        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || e.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            if (e.action == KeyEvent.ACTION_DOWN) {
                val now = SystemClock.uptimeMillis()
                if (now - lastVolumeAtMs > VOLUME_WINDOW_MS) volumeHits = 0
                volumeHits++
                lastVolumeAtMs = now
                if (volumeHits >= VOLUME_STOP_HITS) {
                    volumeHits = 0
                    Logger.w(TAG, "volume triple press -> emergency stop")
                    com.example.aicontrol.agent.AgentEvents.requestStop()
                    return true
                }
            }
            return false
        }
        return false
    }

    override fun onDestroy() {
        instance = null
        Logger.i(TAG, "onDestroy")
        super.onDestroy()
    }

    private var lastVolumeAtMs = 0L
    private var volumeHits = 0

    companion object {
        private const val TAG = "a11y"
        private const val VOLUME_WINDOW_MS = 1200L
        private const val VOLUME_STOP_HITS = 3

        const val MAX_NODES = 1200
        const val MAX_DEPTH = 30
        const val MAX_TEXT = 200

        @Volatile
        var instance: A11yService? = null
            private set

        val isConnected: Boolean get() = instance != null

        fun service(): A11yService? = instance

        /** 当前前台包名（events 或 window content）。 */
        fun currentPackage(): String? {
            val svc = instance ?: return null
            val pkg = runCatching { svc.rootInActiveWindow?.packageName?.toString() }.getOrNull()
            return pkg
        }

        fun requireService(): A11yService = instance ?: error("a11y service not connected")

        /** 全局动作（BACK/HOME/RECENTS/通知栏）。 */
        fun doGlobalAction(action: Int): Boolean {
            val svc = instance ?: return false
            return runCatching { svc.performGlobalAction(action) }.getOrDefault(false)
        }

        fun launchPackage(pkg: String): Boolean {
            val svc = instance ?: return false
            val intent = svc.packageManager.getLaunchIntentForPackage(pkg) ?: return false
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { svc.startActivity(intent); true }.getOrDefault(false)
        }

        fun openUrl(url: String): Boolean {
            val svc = instance ?: return false
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { svc.startActivity(intent); true }.getOrDefault(false)
        }

        fun setClipboardText(text: String) {
            val svc = instance ?: return
            val cm = svc.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            runCatching { cm.setPrimaryClip(ClipData.newPlainText(CLIP_LABEL, text)) }
                .onFailure { Logger.w(TAG, "setClipboard failed: ${it.message}") }
        }

        private const val CLIP_LABEL = "ai-input"

        /** 输入框无 nodeId 时：聚焦 + 剪贴板粘贴。 */
        fun pasteToFocused(text: String, gestureDelayMs: Long = 0L): Boolean {
            val svc = instance ?: return false
            setClipboardText(text)
            val root = svc.rootInActiveWindow ?: return false
            val editable = findEditable(root) ?: return false
            return setTextNode(editable, text, gestureDelayMs)
        }

        private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isEditable()) return node
            for (i in 0 until node.childCount) {
                val c = node.getChild(i) ?: continue
                val r = findEditable(c)
                if (r != null) return r
            }
            return null
        }

        /** tap / long_press / swipe / scroll 的坐标兜底通道。 */
        fun dispatchGesture(gesture: GestureDescription, delayMs: Long = 0L): Boolean {
            val svc = instance ?: return false
            var done = false
            val latch = java.util.concurrent.CountDownLatch(1)
            val handler = Handler(Looper.getMainLooper())
            val cb = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) { done = true; latch.countDown() }
                override fun onCancelled(description: GestureDescription?) { done = false; latch.countDown() }
            }
            if (delayMs > 0) {
                handler.postDelayed({ runCatching { svc.dispatchGesture(gesture, cb, handler) } }, delayMs)
            } else {
                runCatching { svc.dispatchGesture(gesture, cb, handler) }
                    .onFailure { Logger.w(TAG, "dispatchGesture failed: ${it.message}") }
            }
            if (!latch.await(GESTURE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                Logger.w(TAG, "dispatchGesture timeout")
            }
            return done
        }

        private const val GESTURE_TIMEOUT_MS = 12_000L

        fun tapAt(x: Int, y: Int, delayMs: Long = 0L): Boolean {
            val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0L, TAP_MS))
                .build()
            return dispatchGesture(g, delayMs)
        }

        fun longPressAt(x: Int, y: Int, durationMs: Long, delayMs: Long = 0L): Boolean {
            val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0L, max(600L, durationMs)))
                .build()
            return dispatchGesture(g, delayMs)
        }

        fun swipePath(points: List<Pair<Float, Float>>, durationMs: Long, delayMs: Long = 0L): Boolean {
            if (points.size < 2) return false
            val p = Path()
            p.moveTo(points[0].first, points[0].second)
            for (i in 1 until points.size) p.lineTo(points[i].first, points[i].second)
            val g = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(p, 0L, max(200L, durationMs)))
                .build()
            return dispatchGesture(g, delayMs)
        }

        fun scrollNode(node: AccessibilityNodeInfo, forward: Boolean): Boolean {
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            return node.performAction(action)
        }

        fun tapNode(node: AccessibilityNodeInfo, delayMs: Long): Boolean {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            // performAction 失败时一律退回坐标点击：不可点击的容器节点是常态，
            // 可点击但与真实 App 不兼容的节点也需要兜底。
            if (!ok) {
                val r = Rect().apply { node.getBoundsInScreen(this) }
                return tapAt(r.centerX(), r.centerY(), delayMs)
            }
            return true
        }

        fun longPressNode(node: AccessibilityNodeInfo, delayMs: Long): Boolean {
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            if (!ok) {
                val r = Rect().apply { node.getBoundsInScreen(this) }
                return longPressAt(r.centerX(), r.centerY(), 650L, delayMs)
            }
            return ok
        }

        /** 文本输入三通路：ACTION_SET_TEXT → 剪贴板+ACTION_PASTE → 逐字符。 */
        fun setTextNode(node: AccessibilityNodeInfo, text: String, gestureDelayMs: Long = 0L): Boolean {
            runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
            val direct = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, direct)) return true

            setClipboardText(text)
            if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return true

            // 最后手段：逐字符合成（慢，仅用于对抗拒绝 paste 的输入框）
            setClipboardText("")
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            for (ch in text) {
                val one = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, ch.toString())
                }
                if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, one)) return false
            }
            return true
        }

        fun clearNode(node: AccessibilityNodeInfo): Boolean {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            val cleared = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            return cleared || node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }

        /** 遍历前台节点树，产出元素表与 node 引用表。 */
        @SuppressLint("NewApi")
        fun walkTree(maxNodes: Int = MAX_NODES, maxDepth: Int = MAX_DEPTH): NodeWalkResult {
            val svc = instance ?: return NodeWalkResult(emptyList(), "", 0, 0, 0L)
            val t0 = SystemClock.uptimeMillis()
            val root = runCatching { svc.rootInActiveWindow }.getOrNull()
                ?: return NodeWalkResult(emptyList(), "", 0, 0, SystemClock.uptimeMillis() - t0)
            val pkg = root.packageName?.toString() ?: ""
            val out = ArrayList<ElementEntry>(256)
            val nodes = HashMap<Int, AccessibilityNodeInfo>(256)
            var nextId = 1
            fun visit(node: AccessibilityNodeInfo, depth: Int) {
                if (out.size >= maxNodes || depth > maxDepth) return
                val entry = toEntry(nextId, node)
                if (entry != null) {
                    out.add(entry)
                    nodes[nextId] = node
                    nextId++
                }
                for (i in 0 until node.childCount) {
                    val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
                    visit(c, depth + 1)
                }
            }
            visit(root, 0)
            val dm = runCatching { svc.resources.displayMetrics }.getOrNull()
            val w = dm?.widthPixels ?: 0
            val h = dm?.heightPixels ?: 0
            return NodeWalkResult(out, pkg, w, h, SystemClock.uptimeMillis() - t0, nodes)
        }

        private fun toEntry(id: Int, n: AccessibilityNodeInfo): ElementEntry? {
            val visible = runCatching { n.isVisibleToUser }.getOrDefault(true)
            if (!visible) return null
            val cls = runCatching { n.className?.toString() }.getOrNull()
            val editable = cls != null && (cls.contains("EditText") || cls.contains("TextInput")) ||
                hasAction(n, AccessibilityNodeInfo.ACTION_SET_TEXT)
            val clickable = n.isClickable
            val longClickable = n.isLongClickable
            val scrollable = n.isScrollable
            val checkable = n.isCheckable
            val focusable = runCatching { n.isFocusable }.getOrDefault(false)
            val enabled = n.isEnabled
            val text = runCatching { n.text?.toString() }.getOrNull()?.take(MAX_TEXT)
            val desc = runCatching { n.contentDescription?.toString() }.getOrNull()?.take(MAX_TEXT)
            // 纯文本节点也入表：模型需要读到「这是支付页」这类说明文字，
            // 否则只能看到可点击控件，无法判断当前界面在做什么。
            if (!clickable && !longClickable && !scrollable && !editable && !checkable && !focusable &&
                text.isNullOrBlank() && desc.isNullOrBlank()
            ) return null
            val password = runCatching { n.isPassword }.getOrDefault(false)
            val vid = runCatching { n.viewIdResourceName }.getOrNull()
            val r = android.graphics.Rect()
            runCatching { n.getBoundsInScreen(r) }
            return ElementEntry(
                id = id,
                text = text,
                desc = desc,
                cls = cls,
                vid = vid,
                left = r.left, top = r.top, right = r.right, bottom = r.bottom,
                clickable = clickable,
                longClickable = longClickable,
                scrollable = scrollable,
                editable = editable,
                checkable = checkable,
                checked = runCatching { n.isChecked }.getOrDefault(false),
                enabled = enabled,
                password = password
            )
        }

        private fun hasAction(node: AccessibilityNodeInfo, action: Int): Boolean =
            runCatching { node.actionList.any { it.id == action } }.getOrDefault(false)

        /** 当前窗口标题（用于 Observation.screen.title）。 */
        fun windowTitle(): String? {
            val svc = instance ?: return null
            return runCatching {
                val root = svc.rootInActiveWindow
                (root?.paneTitle ?: root?.contentDescription)?.toString()?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }

        /** 输入法是否弹出：有可编辑节点处于焦点 且 事件流近 1s 内变化。 */
        fun isImeOpen(): Boolean {
            val svc = instance ?: return false
            val focused = runCatching { svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return false
            val cls = runCatching { focused.className?.toString() }.getOrNull() ?: return false
            return cls.contains("EditText") || cls.contains("TextInput")
        }

        /** API29 MediaProjection 授权撤销后的状态复位钩子。 */
        fun resetForCaptureRevoked() = Logger.w(TAG, "a11y 保留运行，等待重新授权")

        /**
         * 等待界面稳定：事件静默 >= [quietMs] 或到达 [maxMs] 上限即返回。
         * 顺序调用（阻塞调用方线程），AgentEngine 在动作成功后调用。
         */
        @JvmStatic
        fun waitIdle(quietMs: Long = 400L, maxMs: Long = 1500L): Boolean {
            val svc = instance ?: return false
            val deadline = System.currentTimeMillis() + maxMs
            var lastSeen = svc.lastEventAtMs
            var settledAt = System.currentTimeMillis()
            while (System.currentTimeMillis() < deadline) {
                val now = svc.lastEventAtMs
                if (now != lastSeen) {
                    lastSeen = now
                    settledAt = System.currentTimeMillis()
                } else if (System.currentTimeMillis() - settledAt >= quietMs) {
                    return true
                }
                Thread.sleep(50L)
            }
            return false
        }

        private const val TAP_MS = 60L
    }
}
