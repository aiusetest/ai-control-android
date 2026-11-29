package com.example.aicontrol.core

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * trace.jsonl 追踪器：一行一条 JSON，超过 [maxBytes] 自动轮转到 trace.1.jsonl。
 * 只记录运行事实（步骤、动作、耗时、错误），不记录截图/完整响应体。
 */
class Trace(
    val dir: File,
    private val maxBytes: Long = 5L * 1024 * 1024
) {
    private val file: File get() = File(dir, "trace.jsonl")

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    init {
        runCatching { dir.mkdirs() }
    }

    /** Map 版本：AgentEngine 里以 mapOf(...) 记录，转 JSONObject。 */
    @Synchronized
    fun log(kind: String, payload: Map<String, Any?>) {
        log(kind, JSONObject(payload))
    }

    @Synchronized
    fun log(kind: String, payload: JSONObject) {
        val line = JSONObject().apply {
            put("ts", fmt.format(Date()))
            put("kind", kind)
            put("data", payload)
        }.toString()
        writeLine(line)
    }

    @Synchronized
    fun logText(kind: String, text: String) {
        val line = JSONObject().apply {
            put("ts", fmt.format(Date()))
            put("kind", kind)
            put("data", text)
        }.toString()
        writeLine(line)
    }

    private fun writeLine(line: String) {
        val target = runCatching {
            val f = File(dir, "trace.jsonl")
            if (f.exists() && f.length() > maxBytes) {
                runCatching { File(dir, "trace.1.jsonl").delete() }
                runCatching { f.renameTo(File(dir, "trace.1.jsonl")) }
            }
            File(dir, "trace.jsonl")
        }.getOrNull() ?: return
        runCatching {
            FileOutputStream(target, true).use { out ->
                out.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
            }
        }
    }
}