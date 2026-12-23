package com.agybyom.android.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray

/**
 * Stores provider definitions and API keys encrypted at rest via Android Keystore.
 * API keys are never written to logs or exported in diagnostic JSON.
 */
class SecureVault(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun isVaultHealthy(): Boolean = runCatching {
        prefs.all
        true
    }.getOrDefault(false)

    fun loadProviders(): List<ProviderConfig> {
        val raw = prefs.getString(KEY_PROVIDERS, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                if (id.isBlank()) continue
                val key = getApiKey(id)
                add(
                    ProviderConfig.fromJson(
                        obj = obj,
                        hasApiKey = !key.isNullOrBlank(),
                        apiKeyPreview = ModelFilter.maskKey(key)
                    )
                )
            }
        }
    }

    fun upsertProvider(provider: ProviderConfig, newApiKey: String? = null) {
        val existing = loadProviders().toMutableList()
        val idx = existing.indexOfFirst { it.id == provider.id }
        if (idx >= 0) {
            existing[idx] = provider
        } else {
            existing.add(provider)
        }
        saveProviders(existing)
        if (newApiKey != null) {
            setApiKey(provider.id, newApiKey)
        }
    }

    fun removeProvider(providerId: String) {
        val updated = loadProviders().filterNot { it.id == providerId }
        saveProviders(updated)
        prefs.edit().remove(apiKeyPrefName(providerId)).apply()
    }

    fun setProviderEnabled(providerId: String, enabled: Boolean) {
        val updated = loadProviders().map {
            if (it.id == providerId) it.copy(enabled = enabled) else it
        }
        saveProviders(updated)
    }

    fun getApiKey(providerId: String): String? {
        return prefs.getString(apiKeyPrefName(providerId), null)?.takeIf { it.isNotBlank() }
    }

    private fun setApiKey(providerId: String, apiKey: String) {
        val trimmed = apiKey.trim()
        val editor = prefs.edit()
        if (trimmed.isEmpty()) {
            editor.remove(apiKeyPrefName(providerId))
        } else {
            editor.putString(apiKeyPrefName(providerId), trimmed)
        }
        editor.apply()
    }

    private fun saveProviders(providers: List<ProviderConfig>) {
        val arr = JSONArray()
        providers.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_PROVIDERS, arr.toString()).apply()
    }

    fun loadSettings(): AppSettings = AppSettings(
        port = prefs.getInt(KEY_PORT, DEFAULT_PORT).coerceIn(1024, 65535),
        unlockOrchestrator = prefs.getBoolean(KEY_UNLOCK_ORCHESTRATOR, false),
        shortcutName = prefs.getString(KEY_SHORTCUT_NAME, "auto/coding:free") ?: "auto/coding:free",
        selectedModel = prefs.getString(KEY_SELECTED_MODEL, "") ?: ""
    )

    fun saveSettings(settings: AppSettings) {
        prefs.edit()
            .putInt(KEY_PORT, settings.port.coerceIn(1024, 65535))
            .putBoolean(KEY_UNLOCK_ORCHESTRATOR, settings.unlockOrchestrator)
            .putString(KEY_SHORTCUT_NAME, settings.shortcutName.trim().ifEmpty { "auto/coding:free" })
            .putString(KEY_SELECTED_MODEL, settings.selectedModel.trim())
            .apply()
    }

    fun findProviderForModel(modelId: String): ProviderConfig? {
        val enabled = loadProviders().filter { it.enabled }
        // Exact match first (also supports "<providerId>/<modelId>" routing)
        enabled.firstOrNull { provider ->
            provider.models.any { it == modelId || "${provider.id}/$it" == modelId }
        }?.let { return it }

        val prefix = modelId.substringBefore('/', "")
        if (prefix.isNotEmpty()) {
            enabled.firstOrNull { it.id == prefix }?.let { return it }
        }
        return enabled.firstOrNull { it.models.isNotEmpty() } ?: enabled.firstOrNull()
    }

    fun getAggregatedModels(includeOrchestrator: Boolean): List<Pair<ProviderConfig, String>> {
        val result = mutableListOf<Pair<ProviderConfig, String>>()
        val enabled = loadProviders().filter { it.enabled }
        for (provider in enabled) {
            for (model in provider.models) {
                result.add(provider to model)
            }
        }
        if (includeOrchestrator && result.isNotEmpty()) {
            val lead = result.first().first
            result.add(0, lead to "byom-orchestrator")
        }
        return result
    }

    private fun apiKeyPrefName(providerId: String) = "api_key_$providerId"

    companion object {
        private const val PREFS_NAME = "agy_byom_secure_vault"
        private const val KEY_PROVIDERS = "providers_json"
        private const val KEY_PORT = "gateway_port"
        private const val KEY_UNLOCK_ORCHESTRATOR = "unlock_orchestrator"
        private const val KEY_SHORTCUT_NAME = "shortcut_name"
        private const val KEY_SELECTED_MODEL = "selected_model"
        const val DEFAULT_PORT = 24180
    }
}
