package com.agybyom.android.gateway

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.agybyom.android.MainActivity
import com.agybyom.android.R
import com.agybyom.android.data.GatewaySnapshot
import com.agybyom.android.data.SecureVault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Foreground Android Service keeping the local 127.0.0.1:24180 BYOM gateway alive.
 */
class GatewayService : Service() {

    private var server: LocalGatewayServer? = null
    private lateinit var vault: SecureVault

    override fun onCreate() {
        super.onCreate()
        vault = SecureVault(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopGateway()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startGateway()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopGateway()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startGateway() {
        val settings = vault.loadSettings()
        val modelCount = vault.getAggregatedModels(settings.unlockOrchestrator).size
        startForeground(NOTIFICATION_ID, buildNotification(settings.port, modelCount, true))

        if (server?.isRunning == true) return
        val newServer = LocalGatewayServer(
            vault = vault,
            port = settings.port,
            onStatsChanged = { count, err ->
                val current = _state.value
                _state.value = current.copy(
                    requestCount = count,
                    lastError = err,
                    activeModelCount = vault.getAggregatedModels(vault.loadSettings().unlockOrchestrator).size
                )
            }
        )

        runCatching {
            newServer.start()
            server = newServer
            _state.value = GatewaySnapshot(
                running = true,
                host = LocalGatewayServer.HOST,
                port = settings.port,
                requestCount = 0,
                activeModelCount = modelCount,
                startedAtMs = System.currentTimeMillis(),
                lastError = null
            )
        }.onFailure { err ->
            _state.value = GatewaySnapshot(
                running = false,
                host = LocalGatewayServer.HOST,
                port = settings.port,
                activeModelCount = modelCount,
                lastError = "Failed to bind port ${settings.port}: ${err.message}"
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopGateway() {
        server?.stop()
        server = null
        val settings = vault.loadSettings()
        _state.value = _state.value.copy(
            running = false,
            port = settings.port,
            startedAtMs = null,
            activeModelCount = vault.getAggregatedModels(settings.unlockOrchestrator).size
        )
    }

    private fun buildNotification(port: Int, modelCount: Int, running: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, GatewayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = if (running) {
            "Listening on 127.0.0.1:$port · $modelCount models"
        } else {
            "Stopped"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("AGY BYOM Gateway")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.gateway_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.gateway_channel_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_START = "com.agybyom.android.action.START_GATEWAY"
        const val ACTION_STOP = "com.agybyom.android.action.STOP_GATEWAY"
        private const val CHANNEL_ID = "agy_byom_gateway"
        private const val NOTIFICATION_ID = 24180

        private val _state = MutableStateFlow(GatewaySnapshot())
        val state: StateFlow<GatewaySnapshot> = _state.asStateFlow()

        fun refreshModelCount(context: Context) {
            val vault = SecureVault(context)
            val settings = vault.loadSettings()
            _state.value = _state.value.copy(
                port = settings.port,
                activeModelCount = vault.getAggregatedModels(settings.unlockOrchestrator).size
            )
        }

        fun start(context: Context) {
            val intent = Intent(context, GatewayService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, GatewayService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }
    }
}
