package com.agybyom.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

sealed class FetchModelsResult {
    data class Success(val models: List<String>, val rawCount: Int, val latencyMs: Long) : FetchModelsResult()
    data class Failure(val message: String, val httpCode: Int = 0) : FetchModelsResult()
}

object ProviderClient {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000

    suspend fun fetchModels(
        baseUrl: String,
        authType: AuthType,
        apiKey: String?
    ): FetchModelsResult = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
            return@withContext FetchModelsResult.Failure("Base URL must start with http:// or https://")
        }

        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            conn = (URL("$cleanBase/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                applyAuth(this, authType, apiKey)
            }

            val code = conn.responseCode
            val latency = System.currentTimeMillis() - start
            if (code == 401 || code == 403) {
                return@withContext FetchModelsResult.Failure(
                    message = "API key rejected (HTTP $code). Verify your key and auth type.",
                    httpCode = code
                )
            }
            if (code !in 200..299) {
                val errBody = readStream(conn.errorStream).take(200)
                return@withContext FetchModelsResult.Failure(
                    message = "HTTP $code from /models${if (errBody.isNotBlank()) ": $errBody" else ""}",
                    httpCode = code
                )
            }

            val body = readStream(conn.inputStream)
            val json = JSONObject(body)
            val dataArr = json.optJSONArray("data") ?: json.optJSONArray("models") ?: JSONArray()
            val rawIds = buildList {
                for (i in 0 until dataArr.length()) {
                    val item = dataArr.opt(i)
                    when (item) {
                        is JSONObject -> {
                            val id = item.optString("id").ifBlank { item.optString("name") }
                            if (id.isNotBlank()) add(id)
                        }
                        is String -> if (item.isNotBlank()) add(item)
                    }
                }
            }
            val filtered = ModelFilter.filterChatModels(rawIds)
            FetchModelsResult.Success(models = filtered, rawCount = rawIds.size, latencyMs = latency)
        } catch (e: Exception) {
            FetchModelsResult.Failure("Unreachable: ${e.javaClass.simpleName}: ${e.message ?: "connection failed"}")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun probeModel(
        provider: ProviderConfig,
        apiKey: String?,
        model: String
    ): ModelProbeResult = withContext(Dispatchers.IO) {
        val cleanBase = provider.normalizedBaseUrl()
        val start = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject().apply {
                put("model", model)
                put("max_tokens", 16)
                put(
                    "messages",
                    JSONArray().put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", "Reply with OK.")
                        }
                    )
                )
            }

            conn = (URL("$cleanBase/chat/completions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                applyAuth(this, provider.authType, apiKey)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val latency = System.currentTimeMillis() - start
            val responseText = if (code in 200..299) {
                readStream(conn.inputStream)
            } else {
                readStream(conn.errorStream)
            }

            if (code in 200..299) {
                ModelProbeResult(
                    providerId = provider.id,
                    model = model,
                    passed = true,
                    httpCode = code,
                    latencyMs = latency,
                    detail = "OK (${latency}ms)"
                )
            } else {
                val snippet = sanitize(responseText, apiKey).take(160)
                ModelProbeResult(
                    providerId = provider.id,
                    model = model,
                    passed = false,
                    httpCode = code,
                    latencyMs = latency,
                    detail = "HTTP $code: $snippet"
                )
            }
        } catch (e: Exception) {
            ModelProbeResult(
                providerId = provider.id,
                model = model,
                passed = false,
                httpCode = 0,
                latencyMs = System.currentTimeMillis() - start,
                detail = sanitize("${e.javaClass.simpleName}: ${e.message}", apiKey)
            )
        } finally {
            conn?.disconnect()
        }
    }

    fun applyAuth(conn: HttpURLConnection, authType: AuthType, apiKey: String?) {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return
        when (authType) {
            AuthType.BEARER -> conn.setRequestProperty("Authorization", "Bearer $key")
            AuthType.X_API_KEY -> {
                conn.setRequestProperty("x-api-key", key)
                conn.setRequestProperty("anthropic-version", "2023-06-01")
            }
            AuthType.NONE -> Unit
        }
    }

    fun sanitize(text: String, secret: String?): String {
        if (secret.isNullOrBlank()) return text
        return text.replace(secret, "[REDACTED]")
    }

    private fun readStream(stream: java.io.InputStream?): String {
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
    }
}
