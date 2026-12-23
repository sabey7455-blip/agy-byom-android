package com.agybyom.android.gateway

import com.agybyom.android.data.ProviderClient
import com.agybyom.android.data.SecureVault
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, zero-dependency HTTP/1.1 gateway bound strictly to 127.0.0.1.
 * Mirrors agy-byom's local OpenAI-compatible proxy on port 24180.
 */
class LocalGatewayServer(
    private val vault: SecureVault,
    private val port: Int,
    private val onStatsChanged: (requestCount: Long, lastError: String?) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val requestCount = AtomicLong(0)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool: ExecutorService = Executors.newCachedThreadPool()

    val isRunning: Boolean get() = running.get()

    @Throws(IOException::class)
    fun start() {
        if (running.get()) return
        val bindAddr = InetAddress.getByName(HOST)
        val socket = ServerSocket(port, 32, bindAddr)
        serverSocket = socket
        running.set(true)
        onStatsChanged(requestCount.get(), null)

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    pool.execute { handleClient(client) }
                } catch (e: IOException) {
                    if (running.get()) {
                        onStatsChanged(requestCount.get(), e.message)
                    }
                }
            }
        }, "agy-byom-gateway-accept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        pool.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 60_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val headerBlock = readHeaders(input) ?: return
            val lines = headerBlock.split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                writeJson(output, 400, errorJson("Malformed HTTP request line"))
                return
            }

            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')
            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = if (contentLength > 0 && contentLength <= MAX_BODY_BYTES) {
                readExactly(input, contentLength)
            } else if (contentLength > MAX_BODY_BYTES) {
                writeJson(output, 413, errorJson("Request body too large"))
                return
            } else {
                ByteArray(0)
            }

            if (method == "OPTIONS") {
                writeResponse(output, 204, "application/json", ByteArray(0))
                return
            }

            when {
                method == "GET" && (rawPath == "/health" || rawPath == "/status") -> {
                    val settings = vault.loadSettings()
                    val providers = vault.loadProviders()
                    val aggregated = vault.getAggregatedModels(settings.unlockOrchestrator)
                    val json = JSONObject().apply {
                        put("status", "ok")
                        put("running", true)
                        put("host", HOST)
                        put("port", port)
                        put("requestCount", requestCount.get())
                        put("providerCount", providers.size)
                        put("enabledProviderCount", providers.count { it.enabled })
                        put("modelCount", aggregated.size)
                        put("unlockOrchestrator", settings.unlockOrchestrator)
                    }
                    writeJson(output, 200, json)
                }

                method == "GET" && (rawPath == "/v1/models" || rawPath == "/models") -> {
                    val settings = vault.loadSettings()
                    val aggregated = vault.getAggregatedModels(settings.unlockOrchestrator)
                    val data = JSONArray()
                    val nowSec = System.currentTimeMillis() / 1000L
                    for ((provider, modelId) in aggregated) {
                        data.put(JSONObject().apply {
                            put("id", modelId)
                            put("object", "model")
                            put("created", nowSec)
                            put("owned_by", provider.id)
                        })
                    }
                    val json = JSONObject().apply {
                        put("object", "list")
                        put("data", data)
                    }
                    writeJson(output, 200, json)
                }

                method == "POST" && (
                    rawPath == "/v1/chat/completions" ||
                        rawPath == "/chat/completions" ||
                        rawPath == "/v1/responses"
                    ) -> {
                    val targetPath = if (rawPath.endsWith("/responses")) "/responses" else "/chat/completions"
                    forwardRequest(output, targetPath, bodyBytes)
                }

                else -> {
                    writeJson(output, 404, errorJson("Route not found: $method $rawPath"))
                }
            }
        }
    }

    private fun forwardRequest(output: OutputStream, upstreamPath: String, bodyBytes: ByteArray) {
        val bodyStr = bodyBytes.toString(Charsets.UTF_8)
        val reqJson = runCatching { JSONObject(bodyStr) }.getOrNull()
        if (reqJson == null) {
            writeJson(output, 400, errorJson("Invalid JSON request body"))
            return
        }

        val requestedModel = reqJson.optString("model").trim()
        val provider = vault.findProviderForModel(requestedModel)
        if (provider == null) {
            writeJson(output, 503, errorJson("No enabled provider configured for model '$requestedModel'"))
            return
        }

        val apiKey = vault.getApiKey(provider.id)
        if (requestedModel == "byom-orchestrator" && provider.models.isNotEmpty()) {
            reqJson.put("model", provider.models.first())
        } else if (requestedModel.startsWith("${provider.id}/")) {
            reqJson.put("model", requestedModel.removePrefix("${provider.id}/"))
        }

        val upstreamUrl = "${provider.normalizedBaseUrl()}$upstreamPath"
        var conn: HttpURLConnection? = null
        try {
            val payloadBytes = reqJson.toString().toByteArray(Charsets.UTF_8)
            conn = (URL(upstreamUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 120_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json, text/event-stream")
                ProviderClient.applyAuth(this, provider.authType, apiKey)
            }

            conn.outputStream.use { it.write(payloadBytes) }
            val code = conn.responseCode
            val contentType = conn.contentType ?: "application/json"
            val isStreaming = contentType.contains("text/event-stream", ignoreCase = true)
            val count = requestCount.incrementAndGet()
            onStatsChanged(count, null)

            if (isStreaming && code in 200..299) {
                streamSseResponse(output, code, contentType, conn.inputStream)
            } else {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val respBytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                val safeBytes = if (code in 200..299) {
                    respBytes
                } else {
                    ProviderClient.sanitize(respBytes.toString(Charsets.UTF_8), apiKey)
                        .toByteArray(Charsets.UTF_8)
                }
                writeResponse(output, code, contentType, safeBytes)
            }
        } catch (e: Exception) {
            val msg = ProviderClient.sanitize("${e.javaClass.simpleName}: ${e.message}", apiKey)
            onStatsChanged(requestCount.get(), msg)
            writeJson(output, 502, errorJson("Upstream error: $msg"))
        } finally {
            conn?.disconnect()
        }
    }

    private fun streamSseResponse(
        output: OutputStream,
        status: Int,
        contentType: String,
        input: java.io.InputStream
    ) {
        val headers = buildString {
            append("HTTP/1.1 $status ${statusText(status)}\r\n")
            append("Content-Type: $contentType\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.US_ASCII))
        output.flush()
        val buf = ByteArray(4096)
        input.use { stream ->
            while (true) {
                val read = stream.read(buf)
                if (read <= 0) break
                output.write(buf, 0, read)
                output.flush()
            }
        }
    }

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject) {
        writeResponse(output, status, "application/json; charset=utf-8", json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 $status ${statusText(status)}\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Authorization, Content-Type, x-api-key\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun readHeaders(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            matched = when {
                b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                else -> 0
            }
            if (matched == 4) break
        }
        return out.toString(Charsets.US_ASCII.name()).trimEnd()
    }

    private fun readExactly(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun errorJson(message: String): JSONObject = JSONObject().apply {
        put("error", JSONObject().apply {
            put("message", message)
            put("type", "byom_gateway_error")
        })
    }

    private fun statusText(code: Int): String = when (code) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        413 -> "Payload Too Large"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> "Status $code"
    }

    companion object {
        const val HOST = "127.0.0.1"
        private const val MAX_HEADER_BYTES = 32 * 1024
        private const val MAX_BODY_BYTES = 8 * 1024 * 1024
    }
}
