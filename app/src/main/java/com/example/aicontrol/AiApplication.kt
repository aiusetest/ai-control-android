package com.example.aicontrol

import android.app.Application
import com.example.aicontrol.core.Logger
import com.example.aicontrol.data.AppGraph

class AiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
        Logger.i("app", "AI 控屏启动完成")
    }
}
