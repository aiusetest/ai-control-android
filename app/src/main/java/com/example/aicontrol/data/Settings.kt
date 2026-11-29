package com.example.aicontrol.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** 用户可配置的全部运行参数。说明见 docs/02-核心实现.md §13。 */
data class Settings(
    val baseUrl: String = "https://api.deepseek.com",
    val apiKey: String = "",
    val model: String = "deepseek-chat",
    val useTools: Boolean = true,
    val temperature: Double = 0.2,
    val maxSteps: Int = 40,
    val maxMinutes: Int = 5,
    val maxCostCny: Double = 2.0,
    val gestureDelayMs: Long = 0L,
    val minIntervalMs: Long = 350L,
    val imageMaxSide: Int = 1200,
    val clientSideOcr: Boolean = false,
    val blacklistPkgs: Set<String> = DEFAULT_BLACKLIST,
    /** 界面文字配色：system / light / dark / custom。见 ui/theme/Color.kt 的 TextMode。 */
    val textMode: String = "system",
    /** 自定义主文字色（ARGB 整数），仅 textMode=custom 时生效。 */
    val customTextColor: Long = 0xFF1A1C1EL
) {
    companion object {
        /** 默认黑名单：金融、支付等高危应用必须人工确认。见 docs/03 §5 安全规则。 */
        val DEFAULT_BLACKLIST: Set<String> = setOf(
            "com.eg.android.AlipayGphone",
            "com.icbc",
            "com.icbc.im",
            "com.chinamworld.main",
            "com.tencent.mm",        // 微信：涉及支付与转账，需人工确认
            "com.tencent.mm.plugin",
            "com.abchina.android",
            "com.bankcomm.Bankcomm",
            "com.cmbchina.ccd.pluto.cmbActivity"
        )

        fun parseBlacklist(raw: String): Set<String> =
            raw.split(',', ';', '\n', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
    }
}

/** 设置存储：普通项走 SharedPreferences，API Key 走 EncryptedSharedPreferences。 */
class SettingsStore(private val context: Context) {

    private val prefs: SharedPreferences by lazy {
        context.getSharedPreferences("ai_control_settings", Context.MODE_PRIVATE)
    }

    private val securePrefs: SharedPreferences? by lazy {
        runCatching {
            val masterKey = MasterKey.Builder(context, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                "ai_control_secure",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrNull()
    }

    fun load(): Settings {
        val key = apiKey
        return Settings(
            baseUrl = prefs.getString(KEY_BASE_URL, "https://api.deepseek.com") ?: "https://api.deepseek.com",
            apiKey = key,
            model = prefs.getString(KEY_MODEL, "deepseek-chat") ?: "deepseek-chat",
            useTools = prefs.getBoolean(KEY_USE_TOOLS, true),
            temperature = prefs.getFloat(KEY_TEMPERATURE, 0.2f).toDouble(),
            maxSteps = prefs.getInt(KEY_MAX_STEPS, 40),
            maxMinutes = prefs.getInt(KEY_MAX_MINUTES, 5),
            maxCostCny = prefs.getFloat(KEY_MAX_COST, 2.0f).toDouble(),
            gestureDelayMs = prefs.getLong(KEY_GESTURE_DELAY, 0L),
            minIntervalMs = prefs.getLong(KEY_MIN_INTERVAL, 350L),
            imageMaxSide = prefs.getInt(KEY_IMAGE_MAX_SIDE, 1200),
            clientSideOcr = prefs.getBoolean(KEY_CLIENT_OCR, false),
            blacklistPkgs = Settings.parseBlacklist(
                prefs.getString(KEY_BLACKLIST, Settings.DEFAULT_BLACKLIST.joinToString(",")) ?: ""
            ).ifEmpty { Settings.DEFAULT_BLACKLIST },
            textMode = prefs.getString(KEY_TEXT_MODE, "system") ?: "system",
            customTextColor = prefs.getLong(KEY_TEXT_COLOR, 0xFF1A1C1EL)
        )
    }

    fun save(s: Settings) {
        prefs.edit()
            .putString(KEY_BASE_URL, s.baseUrl)
            .putString(KEY_MODEL, s.model)
            .putBoolean(KEY_USE_TOOLS, s.useTools)
            .putFloat(KEY_TEMPERATURE, s.temperature.toFloat())
            .putInt(KEY_MAX_STEPS, s.maxSteps)
            .putInt(KEY_MAX_MINUTES, s.maxMinutes)
            .putFloat(KEY_MAX_COST, s.maxCostCny.toFloat())
            .putLong(KEY_GESTURE_DELAY, s.gestureDelayMs)
            .putLong(KEY_MIN_INTERVAL, s.minIntervalMs)
            .putInt(KEY_IMAGE_MAX_SIDE, s.imageMaxSide)
            .putBoolean(KEY_CLIENT_OCR, s.clientSideOcr)
            .putString(KEY_BLACKLIST, s.blacklistPkgs.joinToString(","))
            .putString(KEY_TEXT_MODE, s.textMode)
            .putLong(KEY_TEXT_COLOR, s.customTextColor)
            .apply()
        securePrefs?.edit()?.putString(KEY_API_KEY, s.apiKey)?.apply()
    }

    fun hasApiKey(): Boolean = apiKey.isNotBlank()

    /** API Key 读取（写入只通过 [save]，避免调用方绕过加密存储）。 */
    val apiKey: String
        get() = securePrefs?.getString(KEY_API_KEY, "") ?: ""

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_USE_TOOLS = "use_tools"
        private const val KEY_TEMPERATURE = "temperature"
        private const val KEY_MAX_STEPS = "max_steps"
        private const val KEY_MAX_MINUTES = "max_minutes"
        private const val KEY_MAX_COST = "max_cost"
        private const val KEY_GESTURE_DELAY = "gesture_delay"
        private const val KEY_MIN_INTERVAL = "min_interval"
        private const val KEY_IMAGE_MAX_SIDE = "image_max_side"
        private const val KEY_CLIENT_OCR = "client_ocr"
        private const val KEY_BLACKLIST = "blacklist"
        private const val KEY_TEXT_MODE = "text_mode"
        private const val KEY_TEXT_COLOR = "text_color"
    }
}