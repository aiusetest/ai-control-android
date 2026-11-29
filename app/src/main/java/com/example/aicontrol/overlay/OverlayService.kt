package com.example.aicontrol.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.example.aicontrol.R
import com.example.aicontrol.a11y.A11yService
import com.example.aicontrol.agent.AgentListener
import com.example.aicontrol.agent.RunState
import com.example.aicontrol.core.Logger
import com.example.aicontrol.data.AppGraph
import com.example.aicontrol.ui.MainActivity

/**
 * 悬浮窗：全程可见的急停入口（docs/02 §8、§1.3）。
 * - 无障碍服务运行时使用 TYPE_ACCESSIBILITY_OVERLAY（HTTP 30+，无需弹窗权限）
 * - API 29 回落 TYPE_APPLICATION_OVERLAY + SYSTEM_ALERT_WINDOW
 */
class OverlayService : Service(), AgentListener {

    companion object {
        const val CHANNEL_ID = "ai_control_overlay"
        const val NOTIF_ID = 4301
        private const val TAG = "overlay"
        private const val PREFS = "overlay_pos"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"

        fun canDraw(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(context)
            } else {
                true
            }

        fun settingsIntent(context: Context): Intent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))
            } else {
                Intent()
            }

        fun start(context: Context) {
            context.startService(Intent(context, OverlayService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    private var windowManager: WindowManager? = null
    private var root: View? = null
    private var expanded = false
    private var pauseRequested = false
    private var lastState: RunState = RunState.IDLE

    private var tvStatus: TextView? = null
    private var tvLog: TextView? = null
    private var dot: View? = null
    private var panel: LinearLayout? = null
    private var btnStart: Button? = null
    private var btnStop: Button? = null
    private var btnPause: Button? = null
    private var etGoal: EditText? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        createChannel()
        startForegroundCompat()
        windowManager = getSystemService(WindowManager::class.java)
        addOverlay()
        AppGraph.addListener(this)
        Logger.i(TAG, "overlay created sdk=${Build.VERSION.SDK_INT}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            AppGraph.stopRun()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        AppGraph.removeListener(this)
        removeOverlay()
        super.onDestroy()
        Logger.i(TAG, "overlay destroyed")
    }

    // ---------- 前台通知 ----------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val ch = NotificationChannel(CHANNEL_ID, "AI 控屏控制悬浮窗", NotificationManager.IMPORTANCE_LOW)
            ch.description = "常驻悬浮窗与停止按钮"
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        val stopIntent = Intent(this, OverlayService::class.java).setAction("stop")
        val stop = PendingIntent.getService(this, 2, stopIntent, flags)
        val builder =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        return builder
            .setContentTitle("AI 控屏运行中")
            .setContentText("点按可打开主界面；停止按钮随时中止任务")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "停止",
                    stop
                ).build()
            )
            .build()
    }

    @SuppressLint("NewApi")
    private fun startForegroundCompat() {
        val n = buildNotification()
        val type = if (Build.VERSION.SDK_INT >= 34 && overlayTypeIsSpecialUse()) {
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        androidx.core.app.ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun overlayTypeIsSpecialUse(): Boolean {
        val cn = android.content.ComponentName(this, "com.example.aicontrol.overlay.OverlayService")
        return try {
            val svc = packageManager.getServiceInfo(cn, android.content.pm.PackageManager.GET_SERVICES)
            svc?.foregroundServiceType == android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } catch (e: Exception) {
            false
        }
    }

    // ---------- 悬浮窗 ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun addOverlay() {
        val wm = windowManager ?: return
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_control, null, false)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        prefs().let {
            lp.x = it.getInt(KEY_X, 0)
            lp.y = it.getInt(KEY_Y, 120)
        }
        runCatching { wm.addView(view, lp) }
        root = view
        bindViews(view, lp)
        bindGestures(view, lp)
    }

    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun bindViews(view: View, lp: WindowManager.LayoutParams) {
        dot = view.findViewById(R.id.dotState)
        tvStatus = view.findViewById(R.id.tvStatus)
        tvLog = view.findViewById(R.id.tvLog)
        panel = view.findViewById(R.id.panelExpanded)
        etGoal = view.findViewById(R.id.etGoal)
        btnStart = view.findViewById<Button>(R.id.btnStart)?.apply {
            setOnClickListener { startTask() }
        }
        btnStop = view.findViewById<Button>(R.id.btnStop)?.apply {
            setOnClickListener { AppGraph.stopRun() }
        }
        view.findViewById<Button>(R.id.btnClose)?.setOnClickListener { setExpanded(false, lp) }
        view.findViewById<Button>(R.id.btnSettings)?.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        btnPause = view.findViewById<Button>(R.id.btnPause)?.apply {
            setOnClickListener {
                pauseRequested = !pauseRequested
                text = if (pauseRequested) "继续" else "暂停"
                if (pauseRequested) AppGraph.engine.requestStop() else setExpanded(true, lp)
            }
        }
        updateUi(RunState.IDLE, 0, "待机")
    }

    private fun bindGestures(view: View, lp: WindowManager.LayoutParams) {
        val drag = view.findViewById<View>(R.id.rowCapsule)
        drag.setOnTouchListener(object : View.OnTouchListener {
            private var downX = 0f
            private var downY = 0f
            private var startX = 0
            private var startY = 0
            private var moved = false
            private var downAt = 0L

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX; downY = event.rawY
                        startX = lp.x; startY = lp.y
                        moved = false
                        downAt = android.os.SystemClock.uptimeMillis()
                        return false
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (!moved && (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8)) moved = true
                        if (moved) {
                            lp.x = startX + dx.toInt()
                            lp.y = startY + dy.toInt()
                            runCatching { windowManager?.updateViewLayout(root, lp) }
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            prefs().edit().putInt(KEY_X, lp.x).putInt(KEY_Y, lp.y).apply()
                        } else if (android.os.SystemClock.uptimeMillis() - downAt < 300) {
                            setExpanded(!expanded, lp)
                        }
                        return moved
                    }
                }
                return false
            }
        })
    }

    private fun setExpanded(value: Boolean, lp: WindowManager.LayoutParams) {
        expanded = value
        panel?.visibility = if (value) View.VISIBLE else View.GONE
        // 展开面板要能输入文字：去掉 FLAG_NOT_FOCUSABLE；收起则恢复
        val flags = if (value) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (flags != lp.flags) {
            lp.flags = flags
            runCatching { windowManager?.updateViewLayout(root, lp) }
        }
    }

    private fun removeOverlay() {
        val view = root ?: return
        runCatching { windowManager?.removeView(view) }
        root = null
    }

    private fun startTask() {
        val goal = etGoal?.text?.toString()?.trim().orEmpty()
        if (!A11yService.isConnected) {
            updateUi(RunState.IDLE, 0, "请先在系统设置开启无障碍")
            return
        }
        if (com.example.aicontrol.capture.CaptureCoordinator.needsConsent && !com.example.aicontrol.capture.CaptureCoordinator.hasSource()) {
            updateUi(RunState.WAITING_CAPTURE, 0, "请先授权屏幕捕获")
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        AppGraph.startRun(goal)
    }

    // ---------- AgentListener ----------

    /** 内部快捷更新入口（状态栏文案 + 日志）。 */
    private fun updateUi(state: RunState, step: Int, detail: String) {
        onState(state, step, detail)
    }

    override fun onState(state: RunState, step: Int, detail: String) {
        lastState = state
        val dotColor = when (state) {
            RunState.RUNNING -> 0xFF42A5F5.toInt()
            RunState.WAITING_CAPTURE -> 0xFFFFA726.toInt()
            RunState.WAITING_USER -> 0xFFEF5350.toInt()
            RunState.PAUSED -> 0xFFAB47B7.toInt()
            RunState.DONE -> 0xFF78909C.toInt()
            else -> 0xFF4CAF50.toInt()
        }
        dot?.backgroundTintList = android.content.res.ColorStateList.valueOf(dotColor)
        val label = when (state) {
            RunState.IDLE -> "待机"
            RunState.PREPARING -> "准备"
            RunState.WAITING_CAPTURE -> "等待截图授权"
            RunState.WAITING_USER -> "等待人工确认"
            RunState.RUNNING -> "运行中 #$step"
            RunState.PAUSED -> "已暂停"
            RunState.STOPPING -> "停止中"
            RunState.DONE -> "已结束"
        }
        tvStatus?.text = "$label $detail".trim()
        tvLog?.append("#$step $label $detail\n")
        if (tvLog?.lineCount ?: 0 > 8) tvLog?.text = ""
    }

    override fun onStep(step: Int, actionKey: String, ok: Boolean, detail: String) {
        tvLog?.append("  [$step] " + actionKey + " " + (if (ok) "ok" else "fail " + detail.take(40)) + "\n")
    }

    override fun onStop(reason: com.example.aicontrol.agent.StopReason, summary: String) {
        tvLog?.append(">> end " + reason.name + " " + summary + "\n")
    }
}