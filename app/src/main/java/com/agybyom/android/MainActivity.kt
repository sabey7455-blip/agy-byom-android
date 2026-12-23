package com.agybyom.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.agybyom.android.ui.screens.DoctorScreen
import com.agybyom.android.ui.screens.GatewayScreen
import com.agybyom.android.ui.screens.ModelsScreen
import com.agybyom.android.ui.screens.ProvidersScreen
import com.agybyom.android.ui.theme.AgyByomTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional for Android 13+ foreground notification */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        handleShortcutIntent(intent)

        setContent {
            AgyByomTheme {
                val uiState by viewModel.uiState.collectAsState()
                val gwState by viewModel.gatewayState.collectAsState()
                var selectedTab by rememberSaveable { mutableIntStateOf(0) }
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(uiState.statusBanner) {
                    val msg = uiState.statusBanner ?: return@LaunchedEffect
                    snackbarHostState.showSnackbar(msg)
                    viewModel.clearBanner()
                }

                Scaffold(
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.Hub, contentDescription = "Gateway") },
                                label = { Text("Gateway") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Cloud, contentDescription = "Providers") },
                                label = { Text("Providers") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 2,
                                onClick = { selectedTab = 2 },
                                icon = { Icon(Icons.Default.Memory, contentDescription = "Models") },
                                label = { Text("Models") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 3,
                                onClick = {
                                    selectedTab = 3
                                    viewModel.runDoctor()
                                },
                                icon = { Icon(Icons.Default.HealthAndSafety, contentDescription = "Doctor") },
                                label = { Text("Doctor") }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding)) {
                        when (selectedTab) {
                            0 -> GatewayScreen(
                                gatewayState = gwState,
                                settings = uiState.settings,
                                providerCount = uiState.providers.count { it.enabled },
                                onStart = { viewModel.startGateway() },
                                onStop = { viewModel.stopGateway() },
                                onToggleOrchestrator = { viewModel.setUnlockOrchestrator(it) },
                                onShortcutNameChange = { viewModel.updateShortcutName(it) },
                                onPinShortcut = { viewModel.pinHomeShortcut() },
                                onPortSave = { viewModel.updatePort(it) }
                            )
                            1 -> ProvidersScreen(
                                providers = uiState.providers,
                                isBusy = uiState.isBusy,
                                onAddProvider = { id, name, baseUrl, api, auth, key, manualModels ->
                                    viewModel.addOrUpdateProvider(id, name, baseUrl, api, auth, key, manualModels)
                                },
                                onToggleProvider = { id, enabled -> viewModel.toggleProvider(id, enabled) },
                                onRefreshModels = { viewModel.refreshProviderModels(it) },
                                onDeleteProvider = { viewModel.deleteProvider(it) }
                            )
                            2 -> ModelsScreen(
                                providers = uiState.providers,
                                selectedModel = uiState.settings.selectedModel,
                                unlockOrchestrator = uiState.settings.unlockOrchestrator,
                                isBusy = uiState.isBusy,
                                onSelectModel = { viewModel.selectModel(it) },
                                onTestModel = { provider, model -> viewModel.testModel(provider, model) }
                            )
                            3 -> DoctorScreen(
                                checks = uiState.diagnostics,
                                probeResults = uiState.probeResults,
                                onRunDoctor = { viewModel.runDoctor() },
                                redactedJsonProvider = { viewModel.buildRedactedDoctorJson() }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShortcutIntent(intent)
    }

    private fun handleShortcutIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(MainViewModel.EXTRA_START_GATEWAY, false) == true) {
            viewModel.startGateway()
        }
    }
}
