package com.example.aicontrol.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.example.aicontrol.action.ActionExecutor
import com.example.aicontrol.agent.AgentEngine
import com.example.aicontrol.agent.AgentListener
import com.example.aicontrol.capture.CaptureHub
import com.example.aicontrol.core.Logger
import com.example.aicontrol.core.Trace
import com.example.aicontrol.llm.ModelClient
import com.example.aicontrol.percept.ObservationBuilder
import com.example.aicontrol.percept.OcrRecognizer

/**
 * 同进程单例依赖图（docs/02 §1.4）。
 * 全程只用 applicationContext，避免泄漏 Activity。
 */
object AppGraph {

    const val TAG = "graph"

    @Volatile
    private var initialised = false

    lateinit var settingsStore: SettingsStore
        private set

    lateinit var trace: Trace
        private set

    lateinit var hub: CaptureHub
        private set

    private var ocr: OcrRecognizer? = null

    lateinit var observationBuilder: ObservationBuilder
        private set

    lateinit var modelClient: ModelClient
        private set

    lateinit var executor: ActionExecutor
        private set

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<AgentListener>()

    private val engineListener = object : AgentListener {
        override fun onState(state: com.example.aicontrol.agent.RunState, step: Int, detail: String) {
            listeners.forEach { runCatching { it.onState(state, step, detail) } }
        }

        override fun onStep(step: Int, actionKey: String, ok: Boolean, detail: String) {
            listeners.forEach { runCatching { it.onStep(step, actionKey, ok, detail) } }
        }

        override fun onStop(reason: com.example.aicontrol.agent.StopReason, summary: String) {
            listeners.forEach { runCatching { it.onStop(reason, summary) } }
        }
    }

    /** 串行协程 Domain：与运行时绑定，一次只跑一个任务。 */
    private val engineDomain = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val engine: AgentEngine by lazy {
        AgentEngine(
            { settingsStore.load() },
            { observationBuilder },
            { modelClient },
            { executor },
            trace,
            engineListener
        )
    }

    fun init(app: Context) {
        if (initialised) return
        synchronized(this) {
            if (initialised) return
            val ctx = app.applicationContext
            settingsStore = SettingsStore(ctx)
            trace = Trace(java.io.File(ctx.filesDir, "trace"))
            hub = CaptureHub(minIntervalMs = 350, maxStaleMs = 1500)
            observationBuilder = ObservationBuilder(hub, { getOcr(ctx) }, { settingsStore.load() })
            modelClient = ModelClient({ settingsStore.load() })
            executor = ActionExecutor({ settingsStore.load() }, { hub })
            initialised = true
            Logger.i(TAG, "AppGraph init ok (minSdk=${android.os.Build.VERSION.SDK_INT})")
        }
    }

    fun getOcr(context: Context): OcrRecognizer {
        synchronized(this) {
            var o = ocr
            if (o == null) {
                o = OcrRecognizer()
                o.warmUp { ok -> Logger.i(TAG, "ocr warmup=$ok err=${o.lastError}") }
                ocr = o
            }
            return o
        }
    }

    fun addListener(l: AgentListener) {
        listeners.removeAll { it === l }
        listeners.add(l)
    }

    fun removeListener(l: AgentListener) {
        listeners.remove(l)
    }

    fun settings(): Settings = settingsStore.load()

    /** 启动任务；已运行则忽略。goal 为空时用默认任务描述。 */
    fun startRun(goal: String, constraints: List<String> = emptyList()) {
        if (::observationBuilder.isInitialized.not()) return
        if (engine.state == com.example.aicontrol.agent.RunState.RUNNING ||
            engine.state == com.example.aicontrol.agent.RunState.PREPARING ||
            engine.state == com.example.aicontrol.agent.RunState.WAITING_CAPTURE
        ) return
        val finalGoal = goal.ifBlank { "完成当前界面上的主要任务" }
        engineDomain.launch(Dispatchers.Default) {
            Logger.i(TAG, "start run goal=$finalGoal")
            engine.run(finalGoal, constraints)
        }
    }

    fun stopRun() {
        engine.requestStop()
    }
}
