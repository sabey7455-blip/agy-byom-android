package com.agybyom.android.data

import org.json.JSONArray
import org.json.JSONObject

enum class ApiType(val wireValue: String, val label: String) {
    OPENAI_COMPATIBLE("openai-compatible", "OpenAI-Compatible"),
    ANTHROPIC("anthropic", "Anthropic Messages"),
    GEMINI("gemini", "Google Gemini"),
    OLLAMA("ollama", "Ollama Local");

    companion object {
        fun fromWire(value: String): ApiType =
            entries.firstOrNull { it.wireValue == value } ?: OPENAI_COMPATIBLE
    }
}

enum class AuthType(val wireValue: String, val label: String) {
    BEARER("bearer", "Bearer Token"),
    X_API_KEY("x-api-key", "x-api-key Header"),
    NONE("none", "No Auth");

    companion object {
        fun fromWire(value: String): AuthType =
            entries.firstOrNull { it.wireValue == value } ?: BEARER
    }
}

data class ProviderConfig(
    val id: String,
    val name: String,
    val apiType: ApiType = ApiType.OPENAI_COMPATIBLE,
    val authType: AuthType = AuthType.BEARER,
    val baseUrl: String,
    val models: List<String> = emptyList(),
    val enabled: Boolean = true,
    val hasApiKey: Boolean = false,
    val apiKeyPreview: String = ""
) {
    fun normalizedBaseUrl(): String = baseUrl.trim().trimEnd('/')

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("api", apiType.wireValue)
        put("auth", authType.wireValue)
        put("baseUrl", normalizedBaseUrl())
        put("models", JSONArray(models))
        put("enabled", enabled)
    }

    companion object {
        fun fromJson(obj: JSONObject, hasApiKey: Boolean, apiKeyPreview: String): ProviderConfig {
            val modelsArr = obj.optJSONArray("models") ?: JSONArray()
            val models = buildList {
                for (i in 0 until modelsArr.length()) {
                    val m = modelsArr.optString(i).trim()
                    if (m.isNotEmpty()) add(m)
                }
            }
            return ProviderConfig(
                id = obj.optString("id"),
                name = obj.optString("name"),
                apiType = ApiType.fromWire(obj.optString("api")),
                authType = AuthType.fromWire(obj.optString("auth")),
                baseUrl = obj.optString("baseUrl"),
                models = models,
                enabled = obj.optBoolean("enabled", true),
                hasApiKey = hasApiKey,
                apiKeyPreview = apiKeyPreview
            )
        }
    }
}

data class ProviderPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiType: ApiType,
    val authType: AuthType,
    val defaultShortcut: String = "auto/coding:free"
)

object ProviderPresets {
    val ALL = listOf(
        ProviderPreset(
            id = "freeai",
            name = "FreeAI",
            baseUrl = "https://www.freeai.com/api/v1",
            apiType = ApiType.OPENAI_COMPATIBLE,
            authType = AuthType.BEARER,
            defaultShortcut = "auto/coding:free"
        ),
        ProviderPreset(
            id = "openrouter",
            name = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            apiType = ApiType.OPENAI_COMPATIBLE,
            authType = AuthType.BEARER
        ),
        ProviderPreset(
            id = "deepseek",
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com/v1",
            apiType = ApiType.OPENAI_COMPATIBLE,
            authType = AuthType.BEARER
        ),
        ProviderPreset(
            id = "openai",
            name = "OpenAI",
            baseUrl = "https://api.openai.com/v1",
            apiType = ApiType.OPENAI_COMPATIBLE,
            authType = AuthType.BEARER
        ),
        ProviderPreset(
            id = "anthropic",
            name = "Anthropic",
            baseUrl = "https://api.anthropic.com/v1",
            apiType = ApiType.ANTHROPIC,
            authType = AuthType.X_API_KEY
        ),
        ProviderPreset(
            id = "ollama",
            name = "Ollama (Local)",
            baseUrl = "http://127.0.0.1:11434/v1",
            apiType = ApiType.OLLAMA,
            authType = AuthType.NONE
        )
    )
}

object ModelFilter {
    private val EXCLUDED_KEYWORDS = listOf(
        "embedding",
        "embed",
        "whisper",
        "tts",
        "text-to-speech",
        "speech",
        "audio",
        "image",
        "dall-e",
        "dalle",
        "flux",
        "sdxl",
        "stable-diffusion",
        "midjourney",
        "moderation",
        "rerank",
        "bge-",
        "clip",
        "fusion"
    )

    const val MAX_MODELS = 150

    fun filterChatModels(rawModels: List<String>): List<String> {
        val seen = LinkedHashSet<String>()
        for (raw in rawModels) {
            val id = raw.trim()
            if (id.isEmpty()) continue
            val lower = id.lowercase()
            if (EXCLUDED_KEYWORDS.any { lower.contains(it) }) continue
            seen.add(id)
            if (seen.size >= MAX_MODELS) break
        }
        return seen.toList()
    }

    fun maskKey(key: String?): String {
        if (key.isNullOrBlank()) return "none"
        return if (key.length <= 8) "••••" else "${key.take(4)}••••${key.takeLast(4)}"
    }
}

data class DiagnosticCheck(
    val id: String,
    val title: String,
    val passed: Boolean,
    val detail: String
)

data class ModelProbeResult(
    val providerId: String,
    val model: String,
    val passed: Boolean,
    val httpCode: Int,
    val latencyMs: Long,
    val detail: String
)

data class GatewaySnapshot(
    val running: Boolean = false,
    val host: String = "127.0.0.1",
    val port: Int = 24180,
    val requestCount: Long = 0,
    val activeModelCount: Int = 0,
    val startedAtMs: Long? = null,
    val lastError: String? = null
) {
    val endpointUrl: String get() = "http://$host:$port"
    val openAiBaseUrl: String get() = "http://$host:$port/v1"
}

data class AppSettings(
    val port: Int = 24180,
    val unlockOrchestrator: Boolean = false,
    val shortcutName: String = "auto/coding:free",
    val selectedModel: String = ""
)
