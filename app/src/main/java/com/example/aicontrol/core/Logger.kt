package com.example.aicontrol.core

import android.util.Log

/**
 * 统一日志入口，前缀固定为 AICTL 方便 `adb logcat -s AICTL` 过滤。
 * 不打印任何敏感内容（API Key、屏幕文本中的密码、用户指令原文）。
 */
object Logger {
    private const val PREFIX = "AICTL"

    fun d(tag: String, msg: String) {
        Log.d("$PREFIX/$tag", msg)
    }

    fun i(tag: String, msg: String) {
        Log.i("$PREFIX/$tag", msg)
    }

    fun w(tag: String, msg: String) {
        Log.w("$PREFIX/$tag", msg)
    }

    fun e(tag: String, msg: String, tr: Throwable? = null) {
        if (tr != null) Log.e("$PREFIX/$tag", msg, tr) else Log.e("$PREFIX/$tag", msg)
    }
}