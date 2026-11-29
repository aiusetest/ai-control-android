package com.example.aicontrol.agent

import android.os.Handler
import android.os.Looper

/** 全局事件总线：急停、捕获授权、需人工确认都由这里转发给运行中的引擎。 */
object AgentEvents {

    interface Listener {
        fun onStopRequested(reason: String) {}
        fun onAskUser(question: String) {}
        fun onCaptureReady() {}
        fun onCaptureConsentDenied(reason: String) {}
        fun onCaptureRevoked() {}
    }

    @Volatile
    private var listener: Listener? = null

    private val main = Handler(Looper.getMainLooper())

    fun setListener(l: Listener?) {
        listener = l
    }

    fun requestStop(reason: String = "stop") {
        main.post { listener?.onStopRequested(reason) }
    }

    fun askUser(question: String) {
        main.post { listener?.onAskUser(question) }
    }

    fun notifyCaptureReady() {
        main.post { listener?.onCaptureReady() }
    }

    fun notifyCaptureConsentDenied(reason: String) {
        main.post { listener?.onCaptureConsentDenied(reason) }
    }

    fun notifyCaptureRevoked() {
        main.post { listener?.onCaptureRevoked() }
    }
}
