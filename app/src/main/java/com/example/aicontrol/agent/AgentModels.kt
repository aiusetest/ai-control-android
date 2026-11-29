package com.example.aicontrol.agent

import com.example.aicontrol.action.ActionEnvelope
import com.example.aicontrol.action.ActionParser

enum class StopReason {
    STEP_LIMIT, TIME_LIMIT, COST_LIMIT, USER_STOP, LOOP, ERROR, NO_API_KEY, COMPLETED
}

enum class RunState { IDLE, PREPARING, WAITING_CAPTURE, WAITING_USER, RUNNING, PAUSED, STOPPING, DONE }

/** 预算与花费计算（纯逻辑，便于单测）。 */
class Budget(
    var maxSteps: Int = 40,
    var maxMinutes: Int = 5,
    var maxCostCny: Double = 2.0
) {
    var steps: Int = 0
        private set
    var startedAtMs: Long = -1L
        private set
    var costCny: Double = 0.0
        private set
    var finished = false
        private set

    /** 复用同一 Budget 对象时，先按当前设置重置阈值。 */
    fun reset(maxSteps: Int, maxMinutes: Int, maxCostCny: Double) {
        require(maxSteps > 0 && maxMinutes > 0 && maxCostCny > 0.0) {
            "预算参数必须为正: $maxSteps/$maxMinutes/$maxCostCny"
        }
        this.maxSteps = maxSteps
        this.maxMinutes = maxMinutes
        this.maxCostCny = maxCostCny
        steps = 0
        startedAtMs = -1L
        costCny = 0.0
        finished = false
    }

    fun start(nowMs: Long) {
        steps = 0
        startedAtMs = nowMs
        costCny = 0.0
        finished = false
    }

    fun onStep(nowMs: Long) {
        steps++
    }

    fun onCost(cny: Double) {
        costCny += cny
    }

    fun exceedReason(nowMs: Long): StopReason? {
        if (finished) return StopReason.ERROR
        if (steps >= maxSteps) return StopReason.STEP_LIMIT
        if (startedAtMs >= 0 && (nowMs - startedAtMs) >= maxMinutes * 60_000L) return StopReason.TIME_LIMIT
        if (costCny >= maxCostCny) return StopReason.COST_LIMIT
        return null
    }

    fun stop() {
        finished = true
    }
}

/**
 * LoopGuard：同一动作 + 同一屏幕指纹 + 同一错误出现 N 次判定为死循环。
 */
class LoopGuard(private val limit: Int = 3) {
    private var lastActionKey: String? = null
    private var lastFingerprint: String? = null
    private var lastErrorCode: Int = 0
    private var hits = 0

    fun reset() {
        lastActionKey = null
        lastFingerprint = null
        lastErrorCode = 0
        hits = 0
    }

    /** @param actionKey 归一化动作键，如 tap_node:128
     *  @param fingerprint 屏幕指纹（pkg + 元素表签名）
     *  @param errorCode 动作错误码，0 表示无错误
     *  @return true 表示进入循环，应中止 */
    fun observe(actionKey: String, fingerprint: String, errorCode: Int): Boolean {
        val same = actionKey == lastActionKey &&
            fingerprint == lastFingerprint &&
            errorCode == lastErrorCode
        hits = if (same) hits + 1 else 1
        lastActionKey = actionKey
        lastFingerprint = fingerprint
        lastErrorCode = errorCode
        return hits >= limit
    }
}

/** 一步运行记录，仅保留少量历史。 */
data class StepRecord(
    val index: Int,
    val action: ActionEnvelope,
    val actionOutcomeOk: Boolean,
    val observationFingerprint: String,
    val durationMs: Long
) {
    /** 归一化动作键，供历史压缩与日志使用。 */
    val key: String get() = ActionParser.actionKey(action)
}
