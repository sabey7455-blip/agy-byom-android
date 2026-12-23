package com.agybyom.android

import android.app.Application
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.agybyom.android.data.ApiType
import com.agybyom.android.data.AppSettings
import com.agybyom.android.data.AuthType
import com.agybyom.android.data.DiagnosticCheck
import com.agybyom.android.data.FetchModelsResult
import com.agybyom.android.data.GatewaySnapshot
import com.agybyom.android.data.ModelFilter
import com.agybyom.android.data.ModelProbeResult
import com.agybyom.android.data.ProviderClient
import com.agybyom.android.data.ProviderConfig
import com.agybyom.android.data.SecureVault
import com.agybyom.android.gateway.GatewayService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class MainUiState(
    val providers: List<ProviderConfig> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val diagnostics: List<DiagnosticCheck> = emptyList(),
    val probeResults: List<ModelProbeResult> = emptyList(),
    val statusBanner: String? = null,
    val isBusy: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val vault = SecureVault(application)
    val gatewayState: StateFlow<GatewaySnapshot> = GatewayService.state

    private val _uiState = MutableStateFlow(
        MainUiState(
            providers = vault.loadProviders(),
            settings = vault.loadSettings()
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        GatewayService.refreshModelCount(application)
        runDoctor()
    }

    fun clearBanner() {
        _uiState.value = _uiState.value.copy(statusBanner = null)
    }

    fun startGateway() {
        GatewayService.start(getApplication())
        _uiState.value = _uiState.value.copy(statusBanner = "Starting local gateway on 127.0.0.1:${_uiState.value.settings.port}...")
    }

    fun stopGateway() {
        GatewayService.stop(getApplication())
        _uiState.value = _uiState.value.copy(statusBanner = "Gateway stopped.")
    }

    fun setUnlockOrchestrator(enabled: Boolean) {
        val updated = _uiState.value.settings.copy(unlockOrchestrator = enabled)
        vault.saveSettings(updated)
        GatewayService.refreshModelCount(getApplication())
        _uiState.value = _uiState.value.copy(
            settings = updated,
            statusBanner = if (enabled) "Orchestrator alias unlocked (byom-orchestrator)" else "Orchestrator alias disabled"
        )
        runDoctor()
    }

    fun updateShortcutName(name: String) {
        val updated = _uiState.value.settings.copy(shortcutName = name)
        vault.saveSettings(updated)
        _uiState.value = _uiState.value.copy(settings = updated)
    }

    fun selectModel(modelId: String) {
        val updated = _uiState.value.settings.copy(selectedModel = modelId)
        vault.saveSettings(updated)
        _uiState.value = _uiState.value.copy(
            settings = updated,
            statusBanner = "Active model set to $modelId"
        )
    }

    fun updatePort(port: Int) {
        if (port !in 1024..65535) return
        val updated = _uiState.value.settings.copy(port = port)
        vault.saveSettings(updated)
        GatewayService.refreshModelCount(getApplication())
        _uiState.value = _uiState.value.copy(
            settings = updated,
            statusBanner = "Gateway port saved: $port (restart gateway to apply)"
        )
    }

    fun addOrUpdateProvider(
        id: String,
        name: String,
        baseUrl: String,
        apiType: ApiType,
        authType: AuthType,
        apiKey: String?,
        manualModels: String
    ) {
        val cleanId = id.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "-")
        if (cleanId.isEmpty() || baseUrl.isBlank()) {
            _uiState.value = _uiState.value.copy(statusBanner = "Provider ID and Base URL are required.")
            return
        }

        val existingKey = vault.getApiKey(cleanId)
        val effectiveKey = if (!apiKey.isNullOrBlank()) apiKey.trim() else existingKey
        val parsedModels = ModelFilter.filterChatModels(
            manualModels.split(",", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        )

        val saveAndRefresh: (List<String>, String) -> Unit = { models, banner ->
            val config = ProviderConfig(
                id = cleanId,
                name = name.trim().ifEmpty { cleanId },
                apiType = apiType,
                authType = authType,
                baseUrl = baseUrl.trim().trimEnd('/'),
                models = models,
                enabled = true,
                hasApiKey = !effectiveKey.isNullOrBlank(),
                apiKeyPreview = ModelFilter.maskKey(effectiveKey)
            )
            vault.upsertProvider(config, if (!apiKey.isNullOrBlank()) apiKey.trim() else null)
            GatewayService.refreshModelCount(getApplication())
            _uiState.value = _uiState.value.copy(
                providers = vault.loadProviders(),
                statusBanner = banner,
                isBusy = false
            )
            runDoctor()
        }

        if (parsedModels.isNotEmpty()) {
            saveAndRefresh(parsedModels, "Saved '${name.ifBlank { cleanId }}' with ${parsedModels.size} models.")
        } else {
            viewModelScope.launch {
                _uiState.value = _uiState.value.copy(isBusy = true, statusBanner = "Fetching /models from $baseUrl...")
                when (val result = ProviderClient.fetchModels(baseUrl, authType, effectiveKey)) {
                    is FetchModelsResult.Success -> {
                        saveAndRefresh(
                            result.models,
                            "Saved '${name.ifBlank { cleanId }}' (${result.models.size}/${result.rawCount} chat models, ${result.latencyMs}ms)."
                        )
                    }
                    is FetchModelsResult.Failure -> {
                        _uiState.value = _uiState.value.copy(
                            isBusy = false,
                            statusBanner = "Model fetch failed: ${result.message}"
                        )
                    }
                }
            }
        }
    }

    fun refreshProviderModels(provider: ProviderConfig) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true, statusBanner = "Refreshing ${provider.name} models...")
            val apiKey = vault.getApiKey(provider.id)
            when (val result = ProviderClient.fetchModels(provider.baseUrl, provider.authType, apiKey)) {
                is FetchModelsResult.Success -> {
                    vault.upsertProvider(provider.copy(models = result.models))
                    GatewayService.refreshModelCount(getApplication())
                    _uiState.value = _uiState.value.copy(
                        providers = vault.loadProviders(),
                        isBusy = false,
                        statusBanner = "${provider.name}: synced ${result.models.size} models (${result.latencyMs}ms)."
                    )
                    runDoctor()
                }
                is FetchModelsResult.Failure -> {
                    _uiState.value = _uiState.value.copy(
                        isBusy = false,
                        statusBanner = "${provider.name} refresh failed: ${result.message}"
                    )
                }
            }
        }
    }

    fun toggleProvider(providerId: String, enabled: Boolean) {
        vault.setProviderEnabled(providerId, enabled)
        GatewayService.refreshModelCount(getApplication())
        _uiState.value = _uiState.value.copy(providers = vault.loadProviders())
        runDoctor()
    }

    fun deleteProvider(providerId: String) {
        vault.removeProvider(providerId)
        GatewayService.refreshModelCount(getApplication())
        _uiState.value = _uiState.value.copy(
            providers = vault.loadProviders(),
            statusBanner = "Removed provider '$providerId'."
        )
        runDoctor()
    }

    fun testModel(provider: ProviderConfig, model: String) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isBusy = true, statusBanner = "Testing $model...")
            val apiKey = vault.getApiKey(provider.id)
            val result = ProviderClient.probeModel(provider, apiKey, model)
            val updated = listOf(result) + _uiState.value.probeResults.filterNot {
                it.providerId == result.providerId && it.model == result.model
            }
            _uiState.value = _uiState.value.copy(
                probeResults = updated,
                isBusy = false,
                statusBanner = if (result.passed) {
                    "PASS: $model (${result.latencyMs}ms)"
                } else {
                    "FAIL: $model — ${result.detail}"
                }
            )
        }
    }

    fun runDoctor() {
        val providers = vault.loadProviders()
        val settings = vault.loadSettings()
        val gw = gatewayState.value
        val enabled = providers.filter { it.enabled }
        val totalModels = vault.getAggregatedModels(settings.unlockOrchestrator).size
        val vaultOk = vault.isVaultHealthy()

        val checks = listOf(
            DiagnosticCheck(
                id = "vault",
                title = "Encrypted Vault",
                passed = vaultOk,
                detail = if (vaultOk) "Android Keystore AES-256 active" else "Keystore unavailable"
            ),
            DiagnosticCheck(
                id = "gateway",
                title = "Local Gateway",
                passed = gw.running,
                detail = if (gw.running) {
                    "Listening at ${gw.endpointUrl}"
                } else {
                    "Stopped — tap Start on Gateway tab"
                }
            ),
            DiagnosticCheck(
                id = "providers",
                title = "Enabled Providers",
                passed = enabled.isNotEmpty(),
                detail = "${enabled.size} enabled / ${providers.size} total"
            ),
            DiagnosticCheck(
                id = "models",
                title = "Model Catalog",
                passed = totalModels > 0,
                detail = "$totalModels models ready (max ${ModelFilter.MAX_MODELS} per provider, fusion excluded)"
            ),
            DiagnosticCheck(
                id = "orchestrator",
                title = "Orchestrator Mode",
                passed = true,
                detail = if (settings.unlockOrchestrator) {
                    "Unlocked (byom-orchestrator routed to lead model)"
                } else {
                    "Off (optional)"
                }
            )
        )
        _uiState.value = _uiState.value.copy(diagnostics = checks)
    }

    fun buildRedactedDoctorJson(): String {
        val gw = gatewayState.value
        val checks = JSONArray()
        _uiState.value.diagnostics.forEach { c ->
            checks.put(JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("passed", c.passed)
                put("detail", c.detail)
            })
        }
        return JSONObject().apply {
            put("app", "agy-byom-android")
            put("gateway", JSONObject().apply {
                put("running", gw.running)
                put("endpoint", gw.endpointUrl)
                put("requests", gw.requestCount)
                put("models", gw.activeModelCount)
            })
            put("checks", checks)
        }.toString(2)
    }

    fun pinHomeShortcut() {
        val ctx = getApplication<Application>()
        val label = _uiState.value.settings.shortcutName.trim().ifEmpty { "auto/coding:free" }
        val shortcutId = "byom_${label.lowercase().replace(Regex("[^a-z0-9]+"), "_")}"
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) {
            _uiState.value = _uiState.value.copy(statusBanner = "Launcher does not support pinned shortcuts.")
            return
        }
        val launchIntent = Intent(ctx, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra(EXTRA_START_GATEWAY, true)
            putExtra(EXTRA_SHORTCUT_LABEL, label)
        }
        val shortcut = ShortcutInfoCompat.Builder(ctx, shortcutId)
            .setShortLabel(label.take(18))
            .setLongLabel("AGY BYOM · $label")
            .setIcon(IconCompat.createWithResource(ctx, R.drawable.ic_launcher_foreground))
            .setIntent(launchIntent)
            .build()
        val ok = ShortcutManagerCompat.requestPinShortcut(ctx, shortcut, null)
        _uiState.value = _uiState.value.copy(
            statusBanner = if (ok) "Pinned shortcut request sent for '$label'." else "Could not pin shortcut."
        )
    }

    companion object {
        const val EXTRA_START_GATEWAY = "start_gateway"
        const val EXTRA_SHORTCUT_LABEL = "shortcut_label"
    }
}
