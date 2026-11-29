package com.example.aicontrol.llm

import com.example.aicontrol.core.JsonLite
import com.example.aicontrol.core.Logger
import com.example.aicontrol.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OpenAI 兼容网关客户端：/v1/chat/completions + tools(function execute_action)。
 * 无 tools 时走 JSON 模式（响应格式约束写在系统提示词里）。
 */
class ModelClient(private val settingsProvider: () -> Settings) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun chat(
        systemPrompt: String,
        userContent: List<Map<String, Any?>>,
        useTools: Boolean
    ): Result {
        val s = settingsProvider()
        if (s.apiKey.isBlank()) return Result.Failure(LlmError.AuthFailed)
        val base = s.baseUrl.trim().trimEnd('/')
        val url = if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
        val messages = listOf(
            mapOf("role" to "system", "content" to systemPrompt),
            mapOf("role" to "user", "content" to userContent)
        )
        val body = LinkedHashMap<String, Any?>().apply {
            put("model", s.model)
            put("messages", messages)
            put("temperature", s.temperature)
            put("stream", false)
            if (useTools) {
                put("tools", listOf(ToolSchemas.executeActionTool()))
                put("tool_choice", "auto")
            } else {
                put("response_format", mapOf("type" to "json_object"))
            }
            put("max_tokens", 800)
        }
        val json = JsonLite.stringify(body)
        Logger.d(TAG, "request url=$url tools=$useTools bytes=${json.length}")
        return withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            try {
                val req = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "Bearer ${s.apiKey}")
                    .addHeader("Content-Type", "application/json")
                    .post(json.toRequestBody(JSON))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    val latency = System.currentTimeMillis() - started
                    if (!resp.isSuccessful) {
                        Logger.w(TAG, "http ${resp.code}: ${text.take(300)}")
                        return@withContext when (resp.code) {
                            401, 403 -> Result.Failure(LlmError.AuthFailed)
                            429 -> Result.Failure(LlmError.RateLimited)
                            else -> Result.Failure(LlmError.Http(resp.code, text.take(500)))
                        }
                    }
                    val map = JsonLite.parseObject(text)
                    when (val r = ProtocolParser.parseResponse(map)) {
                        is ProtocolParser.Result.Ok -> {
                            Result.Success(
                                action = r.action,
                                usage = r.usage,
                                rawText = r.raw.take(500),
                                latencyMs = latency
                            )
                        }
                        is ProtocolParser.Result.Err -> Result.Failure(
                            LlmError.Parse(r.detail)
                        )
                    }
                }
            } catch (e: IOException) {
                Logger.e(TAG, "io error: ${e.message}")
                Result.Failure(LlmError.NoNetwork)
            } catch (e: Throwable) {
                Logger.e(TAG, "unexpected: ${e.javaClass.simpleName} ${e.message}")
                Result.Failure(LlmError.Unknown(e.message ?: e.javaClass.simpleName))
            }
        }
    }

    sealed class Result {
        data class Success(
            val action: com.example.aicontrol.action.ActionEnvelope,
            val usage: ChatUsage,
            val rawText: String,
            val latencyMs: Long
        ) : Result()

        data class Failure(val error: LlmError) : Result()
    }

    companion object {
        private const val TAG = "llm"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
