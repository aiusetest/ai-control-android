package com.example.aicontrol.capture

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.app.NotificationCompat
import com.example.aicontrol.R
import com.example.aicontrol.agent.AgentEvents
import com.example.aicontrol.core.Logger

/**
 * Android 10（API 29）的截图宿主：以前台服务 mediaProjection 类型持有 MediaProjection。
 *
 * 顺序铁律（顺序错会 IllegalStateException）：
 * startForegroundService -> startForeground(FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
 *   -> getMediaProjection -> registerCallback -> createVirtualDisplay
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var manager: MediaProjectionManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code == 0 || data == null) {
            AgentEvents.notifyCaptureConsentDenied("missing projection result")
            stopSelf()
            return START_NOT_STICKY
        }
        startProjection(code, data)
        return START_STICKY
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val stopIntent = Intent(this, ScreenCaptureService::class.java).setAction(ACTION_STOP)
        val pi = PendingIntent.getService(this, 2, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stop)
            .setContentTitle("AI 控屏：屏幕捕获")
            .setContentText("为 Android 10 提供屏幕捕获授权，可随时取消")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "取消", pi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun startProjection(code: Int, data: Intent) {
        val mgr = manager ?: run {
            AgentEvents.notifyCaptureConsentDenied("no projection manager")
            stopSelf()
            return
        }
        val mp = runCatching { mgr.getMediaProjection(code, data) }.getOrElse {
            Logger.e(TAG, "getMediaProjection failed: ${it.message}")
            AgentEvents.notifyCaptureConsentDenied(it.message ?: "getMediaProjection failed")
            stopSelf()
            return
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Logger.w(TAG, "projection onStop (consent revoked)")
                AgentEvents.notifyCaptureRevoked()
                CaptureCoordinator.clearMp()
                stopSelf()
            }
        }, null)
        CaptureCoordinator.mpProjection = mp
        CaptureCoordinator.mpSource = MediaProjectionSource(
            mp,
            getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager,
            getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        )
        AgentEvents.notifyCaptureReady()
        Logger.i(TAG, "projection ready")
    }

    override fun onDestroy() {
        CaptureCoordinator.clearMp()
        runCatching { projection?.stop() }
        projection = null
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "AI 控屏", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "AI 控屏运行状态"
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        private const val TAG = "cap-svc"
        private const val CHANNEL_ID = "ai_control_capture"
        private const val NOTIF_ID = 4201
        const val ACTION_STOP = "com.example.aicontrol.capture.STOP"
        const val ACTION_CONSENT = "com.example.aicontrol.capture.CONSENT"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_DATA = "data"

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            val i = Intent(ctx, ScreenCaptureService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            runCatching { androidx.core.content.ContextCompat.startForegroundService(ctx, i) }
                .onFailure { AgentEvents.notifyCaptureConsentDenied(it.message ?: "startForegroundService denied") }
        }

        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, ScreenCaptureService::class.java).setAction(ACTION_STOP)) }
        }
    }
}

/** 捕获协调者：全局可见的 MediaProjection 视图，仅 API 29 使用。 */
object CaptureCoordinator {
    private const val TAG = "cap-co"

    @Volatile
    var mpProjection: MediaProjection? = null

    @Volatile
    var mpSource: MediaProjectionSource? = null

    val needsConsent: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R

    fun clearMp() {
        mpSource?.release()
        mpSource = null
        mpProjection = null
    }

    fun hasSource(): Boolean = mpSource?.ready == true
}
