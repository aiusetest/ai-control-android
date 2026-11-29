package com.example.aicontrol.agent

import com.example.aicontrol.a11y.A11yService
import com.example.aicontrol.action.ActionEnvelope
import com.example.aicontrol.action.ActionExecutor
import com.example.aicontrol.action.ExecResult
import com.example.aicontrol.core.Logger
import com.example.aicontrol.core.Trace
import com.example.aicontrol.data.Settings
import com.example.aicontrol.llm.ModelClient
import com.example.aicontrol.llm.PromptBuilder
import com.example.aicontrol.percept.Observation
import com.example.aicontrol.percept.ObservationImage
import com.example.aicontrol.percept.ObservationBuilder
import com.example.aicontrol.percept.ObservationOutcome
import com.example.aicontrol.percept.ObservationText

/** 引擎对外的回调（Compose UI / 悬浮窗观察）。 */
interface AgentListener {
    fun onState(state: RunState, step: Int, detail: String) {}
    fun onStep(step: Int, actionKey: String, ok: Boolean, detail: String) {}

    /**
     * 引擎需要人工确认时回调（高危拦截 / 模型 ask_user）。
     * UI 应展示问题并提供「确认继续 / 放弃」两个入口，分别调用
     * [AgentEngine.resumeFromUser] 与 [AgentEngine.requestStop]。
     */
    fun onAskUser(question: String) {}
    fun onStop(reason: StopReason, summary: String) {}
}

/**
 * 主循环引擎：Observe → Think → Act → Verify。
 * 与 docs/02 §11 完全对齐：预算检查、LoopGuard、idle 等待、上下文裁剪、trace。
 */
class AgentEngine(
    private val settings: () -> Settings,
    private val observationBuilder: () -> ObservationBuilder?,
    private val llm: () -> ModelClient?,
    private val executor: () -> ActionExecutor?,
    private val trace: Trace,
    private val listener: AgentListener? = null
) : AgentEvents.Listener {

    @Volatile
    var state: RunState = RunState.IDLE
        private set

    @Volatile
    private var running = false

    private val budget = Budget()
    private val loopGuard = LoopGuard(3)
    private val history = ArrayList<Observation>(MAX_HISTORY_STEPS)
    private val steps = ArrayList<StepRecord>(64)

    /** 停止请求（悬浮窗/通知栏/音量键都会调到）。 */
    @Volatile
    private var stopRequested: StopReason? = null

    @Volatile
    private var captureRevoked = false

    @Volatile
    private var userResumed = false

    /** 用户点「暂停」后置 true；循环在安全点停下来，直到 resume 或 stop。 */
    @Volatile
    private var pauseRequested = false

    /** 启动一次任务；结束原因同步经 [AgentListener.onStop] 回调。 */
    suspend fun run(goal: String, constraints: List<String>): StopReason {
        if (running) return StopReason.ERROR
        running = true
        AgentEvents.setListener(this)
        stopRequested = null
        captureRevoked = false
        userResumed = false
        pauseRequested = false
        history.clear()
        steps.clear()
        budget.reset(settings().maxSteps, settings().maxMinutes, settings().maxCostCny)
        budget.start(System.currentTimeMillis())
        loopGuard.reset()
        setState(RunState.PREPARING, 0, "准备")

        val builder = observationBuilder()
        if (builder == null) {
            running = false
            setState(RunState.DONE, 0, "观察者未就绪")
            return finish(StopReason.ERROR, "无障碍服务/截图源未就绪")
        }
        val executorLocal = executor()
        if (executorLocal == null) {
            running = false
            setState(RunState.DONE, 0, "执行器未就绪")
            return finish(StopReason.ERROR, "动作执行器未就绪")
        }
        val llmClient = llm()
        if (llmClient == null) {
            running = false
            setState(RunState.DONE, 0, "未配置模型")
            return finish(StopReason.NO_API_KEY, "未配置 API Key")
        }

        var stopReason: StopReason = StopReason.COMPLETED
        var summary = "完成"

        try {
            while (running) {
                // 1. 预算/停止检查
                val exceed = budget.exceedReason(System.currentTimeMillis())
                if (exceed != null) {
                    stopReason = exceed; summary = describe(exceed); break
                }
                val requested = stopRequested
                if (requested != null) {
                    stopReason = requested; summary = "用户停止"; break
                }
                if (captureRevoked) { stopReason = StopReason.ERROR; summary = "截图授权被撤销"; break }

                // 1.5 暂停检查：在安全点停住，不打断正在进行的动作
                if (pauseRequested) {
                    setState(RunState.PAUSED, budget.steps, "已暂停，等待继续")
                    while (pauseRequested && running && stopRequested == null) {
                        kotlinx.coroutines.delay(200)
                    }
                    val stopNow = stopRequested
                    if (stopNow != null) {
                        stopReason = stopNow; summary = "用户停止"; break
                    }
                    setState(RunState.RUNNING, budget.steps, "已继续")
                }

                // 2. Observe
                val outcome = builder.build(budget.steps + 1, goal, constraints, lastImages())
                val obs: Observation = when (outcome) {
                    is ObservationOutcome.Ok -> outcome.observation
                    is ObservationOutcome.Degraded -> {
                        when (outcome.code) {
                            CaptureCoordinatorCodes.NOT_READY,
                            CaptureCoordinatorCodes.CONSENT_DENIED,
                            CaptureCoordinatorCodes.REVOKED -> {
                                if (outcome.code == CaptureCoordinatorCodes.REVOKED) {
                                    stopReason = StopReason.ERROR; summary = "截图授权被撤销"; break
                                }
                                setState(RunState.WAITING_CAPTURE, budget.steps, outcome.reason)
                                poll(consentAwaitMs)
                                if (captureRevoked) { stopReason = StopReason.ERROR; summary = "截图授权被撤销"; break }
                                if (budget.exceedReason(System.currentTimeMillis()) != null) {
                                    stopReason = StopReason.ERROR; summary = "等待截图超时"; break
                                }
                                continue
                            }
                            else -> { stopReason = StopReason.ERROR; summary = "观察失败 code=${outcome.code}"; break }
                        }
                    }
                    is ObservationOutcome.Failed -> {
                        stopReason = StopReason.ERROR; summary = outcome.message; break
                    }
                }

                // 3. 高危拦截：命中黑名单/高危词时暂停等待人工
                if (isSensitive(obs)) {
                    setState(RunState.WAITING_USER, budget.steps, "疑似高危操作，等待确认")
                    listener?.onAskUser("当前界面疑似涉及支付/账号等高危操作，是否继续？")
                    val resumed = awaitUser(consentAwaitMs)
                    val req = stopRequested
                    if (req != null) {
                        stopReason = req; summary = "用户停止"; break
                    }
                    if (!resumed) {
                        stopReason = StopReason.ERROR; summary = "人工确认超时"; break
                    }
                }

                // 4. Think
                trace.log(
                    "observe",
                    mapOf(
                        "step" to budget.steps + 1,
                        "pkg" to obs.screen.pkg,
                        "pixels" to "${obs.screen.size.width}x${obs.screen.size.height}",
                        "capture_source" to obs.screen.captureSource,
                        "stale_ms" to obs.screen.staleMs,
                        "elements" to obs.screen.elements.size,
                        "ocr" to obs.screen.ocr.size
                    )
                )
                setState(RunState.RUNNING, budget.steps + 1, "请求模型")
                val started = System.currentTimeMillis()
                val reply = llmClient.chat(
                    systemPrompt(obs),
                    ObservationText.userContent(ObservationText.textPayload(obs, steps), obs.images),
                    settings().useTools
                )
                val latency = System.currentTimeMillis() - started
                var replyOk: ModelClient.Result.Success? = null
                val action: ActionEnvelope = when (reply) {
                    is ModelClient.Result.Success -> {
                        replyOk = reply
                        reply.action
                    }
                    is ModelClient.Result.Failure -> {
                        // 网络错误做一次重试，其他直接失败
                        if (reply.error is com.example.aicontrol.llm.LlmError.NoNetwork) {
                            poll(2_000)
                            val retry = llmClient.chat(
                                systemPrompt(obs),
                                ObservationText.userContent(ObservationText.textPayload(obs, steps), obs.images),
                                settings().useTools
                            )
                            if (retry is ModelClient.Result.Success) {
                                replyOk = retry
                                retry.action
                            } else {
                                stopReason = StopReason.ERROR
                                summary = "模型调用失败: ${(retry as? ModelClient.Result.Failure)?.error}"
                                trace.log("llm_failed", mapOf("err" to summary))
                                break
                            }
                        } else {
                            stopReason = StopReason.ERROR
                            summary = "模型调用失败: ${reply.error}"
                            trace.log("llm_failed", mapOf("err" to summary))
                            break
                        }
                    }
                }

                // 4.5 计入本次调用的花费（跨步累计，预算才能生效）
                val cost = replyOk?.let {
                    com.example.aicontrol.llm.PriceRate.DEEPSEEK_CHAT.costCny(it.usage)
                } ?: 0.0
                if (cost > 0.0) {
                    budget.onCost(cost)
                    trace.log(
                        "cost",
                        mapOf("step" to budget.steps + 1, "cny" to cost, "total_cny" to budget.costCny)
                    )
                }

                // 5. 模型侧的 ask_user / finish
                if (action is ActionEnvelope.AskUser) {
                    setState(RunState.WAITING_USER, budget.steps, action.question)
                    listener?.onAskUser(action.question)
                    val resumed = awaitUser(userAwaitMs)
                    val req2 = stopRequested
                    if (req2 != null) {
                        stopReason = req2; summary = "用户停止"; break
                    }
                    if (!resumed) {
                        stopReason = StopReason.COMPLETED; summary = "等待用户输入超时，已收尾"; break
                    }
                    budget.onStep(System.currentTimeMillis())
                    pushHistory(obs, action, true, latency)
                    continue
                }
                if (action is ActionEnvelope.Finish) {
                    stopReason = StopReason.COMPLETED; summary = action.reason; break
                }
                if (action is ActionEnvelope.Unknown) {
                    trace.log("action_unknown", mapOf("raw" to action.raw.take(120)))
                    budget.onStep(System.currentTimeMillis())
                    continue
                }

                // 6. Act
                setState(RunState.RUNNING, budget.steps + 1, "执行 ${ActionParserKey.of(action)}")
                val result: ExecResult = executorLocal.execute(action)
                listener?.onStep(budget.steps + 1, ActionParserKey.of(action), result.ok, result.detail)
                trace.log(
                    "act",
                    mapOf(
                        "step" to budget.steps + 1,
                        "action" to ActionParserKey.of(action),
                        "ok" to result.ok,
                        "code" to result.code,
                        "detail" to result.detail,
                        "latency_ms" to latency
                    )
                )

                // 7. 循环检测
                if (loopGuard.observe(ActionParserKey.of(action), fingerprint(obs), result.code)) {
                    stopReason = StopReason.LOOP; summary = "连续相同动作/屏幕"; break
                }
                if (!result.ok) {
                    trace.log("act_failed", mapOf("code" to result.code, "detail" to result.detail))
                }
                budget.onStep(System.currentTimeMillis())
                pushHistory(obs, action, result.ok, latency)
            }
        } catch (t: Throwable) {
            stopReason = StopReason.ERROR; summary = "引擎异常: ${t.message}"
            trace.log("engine_error", mapOf("err" to (t.message ?: t.javaClass.simpleName)))
            Logger.e(TAG, "引擎异常: ${t.message}")
        } finally {
            running = false
            budget.stop()
            AgentEvents.setListener(null)
        }
        setState(RunState.DONE, budget.steps, summary)
        return finish(stopReason, summary)
    }

    /** 外部（悬浮窗/通知栏/音量键）停止请求。 */
    fun requestStop(reason: StopReason = StopReason.USER_STOP) {
        pauseRequested = false
        stopRequested = reason
        userResumed = true // 唤醒可能正在等待的循环
    }

    /** 用户点「暂停」：在下一个安全点停下，不终止任务。 */
    fun requestPause() {
        pauseRequested = true
    }

    /** 用户点「继续」：从暂停点恢复。 */
    fun resumeRun() {
        pauseRequested = false
        userResumed = true
    }

    fun markCaptureReady() {
        userResumed = true
    }

    /** 用户在 WAITING_USER 弹窗点确认后调用。 */
    fun resumeFromUser() {
        userResumed = true
    }

    override fun onStopRequested(reason: String) {
        requestStop()
    }

    override fun onCaptureReady() {
        markCaptureReady()
    }

    override fun onCaptureRevoked() {
        captureRevoked = true
        userResumed = true
    }

    private fun finish(reason: StopReason, summary: String): StopReason {
        listener?.onStop(reason, summary)
        trace.log("stop", mapOf("reason" to reason.name, "summary" to summary, "steps" to budget.steps))
        Logger.i(TAG, "run finished reason=$reason steps=${budget.steps} summary=$summary")
        return reason
    }

    private fun systemPrompt(obs: Observation): String {
        val w = if (obs.screen.size.width > 0) obs.screen.size.width else 1080
        val h = if (obs.screen.size.height > 0) obs.screen.size.height else 2400
        return PromptBuilder.buildSystemPrompt(w, h, settings().useTools)
    }

    private fun isSensitive(obs: Observation): Boolean {
        val pkg = obs.screen.pkg
        val blocked = settings().blacklistPkgs.any { it.isNotBlank() && pkg.startsWith(it) }
        val textBlob = (obs.screen.elements.joinToString(" ") { (it.text ?: "") + (it.desc ?: "") } +
            obs.screen.ocr.joinToString(" ") { it.text })
        val keyword = SENSITIVE_KEYWORDS.any { textBlob.contains(it) }
        return blocked || keyword
    }

    private fun fingerprint(obs: Observation): String =
        obs.screen.pkg + "|" + obs.screen.size.width + "x" + obs.screen.size.height + "|" +
            obs.screen.elements.takeLast(20).joinToString(",") {
                "${it.id}:${it.left},${it.top}"
            }

    private fun pushHistory(obs: Observation, action: ActionEnvelope, ok: Boolean, latency: Long) {
        if (history.size >= MAX_HISTORY_STEPS) history.removeAt(0)
        history.add(obs)
        steps.add(StepRecord(budget.steps, action, ok, fingerprint(obs), latency))
        while (steps.size > MAX_STEP_RECORDS) steps.removeAt(0)
    }

    private fun lastImages(): List<ObservationImage> =
        history.takeLast(2).mapNotNull { it.images.firstOrNull() }

    /** 等 idle：400ms 静默或 1500ms 上限，由无障碍服务实现。 */
    private fun settle() {
        A11yService.waitIdle(400L, 1500L)
    }

    /** 等待/轮询间隔，用于暂停结束后的稳态。 */
    private fun poll(ms: Long) {
        Thread.sleep(ms.coerceIn(0, 5_000))
        settle()
    }

    private suspend fun awaitUser(timeoutMs: Long): Boolean {
        userResumed = false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (userResumed || stopRequested != null) return true
            kotlinx.coroutines.delay(200)
        }
        return false
    }

    private fun setState(s: RunState, step: Int, detail: String) {
        state = s
        listener?.onState(s, step, detail)
    }

    private fun describe(reason: StopReason): String = when (reason) {
        StopReason.STEP_LIMIT -> "步数达到上限 ${budget.maxSteps}"
        StopReason.TIME_LIMIT -> "时间达到上限 ${budget.maxMinutes} 分钟"
        StopReason.COST_LIMIT -> "花费达到上限 ¥${budget.maxCostCny}"
        StopReason.USER_STOP -> "用户停止"
        StopReason.LOOP -> "检测到循环"
        StopReason.NO_API_KEY -> "缺少 API Key"
        else -> "运行错误"
    }

    private object CaptureCoordinatorCodes {
        const val NOT_READY = 42
        const val CONSENT_DENIED = 44
        const val REVOKED = 45
    }

    private object ActionParserKey {
        fun of(action: ActionEnvelope): String = com.example.aicontrol.action.ActionParser.actionKey(action)
    }

    companion object {
        private const val TAG = "engine"
        const val MAX_HISTORY_STEPS = 6
        private const val MAX_STEP_RECORDS = 40
        private const val consentAwaitMs = 20_000L
        private const val userAwaitMs = 120_000L
        private val SENSITIVE_KEYWORDS = listOf(
            "支付", "转账", "确认支付", "请输入支付密码", "银行卡", "验证码", "卸载", "清除数据", "恢复出厂", "修改密码", "免密支付"
        )
    }
}