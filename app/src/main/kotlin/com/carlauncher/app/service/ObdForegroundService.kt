package com.carlauncher.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.carlauncher.contracts.obd.ObdConnectionState
import com.carlauncher.contracts.obd.ObdSessionController
import com.carlauncher.launcher.ui.home.HomeActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Servicio en primer plano (connectedDevice) para mantener viva la sesión OBD-II
 * mientras el conductor navega con Google Maps o Waze en primer plano.
 */
@AndroidEntryPoint
class ObdForegroundService : Service() {

    @Inject
    lateinit var obdSessionController: ObdSessionController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        promoteToForeground("Sesión OBD-II lista")

        serviceScope.launch {
            obdSessionController.connectionState.collect { state ->
                val text = when (state) {
                    is ObdConnectionState.Connected ->
                        "Conectado a ${state.adapter.displayName} (${state.protocolName})"
                    is ObdConnectionState.Reconnecting ->
                        "Reconectando ${state.adapter.displayName} (${state.attempt}/${state.maxAttempts})"
                    ObdConnectionState.ConnectingAdapter -> "Conectando adaptador ELM327..."
                    ObdConnectionState.InitializingEcu -> "Inicializando protocolo ECU..."
                    ObdConnectionState.Disconnected -> "OBD-II en espera"
                    is ObdConnectionState.Error -> "OBD-II requiere atención"
                }
                updateNotification(text)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SERVICE) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground(statusText: String) {
        val notification = buildNotification(statusText)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private fun updateNotification(statusText: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(statusText)) }
    }

    private fun buildNotification(statusText: String): Notification {
        val openHomeIntent = Intent(this, HomeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(this, 0, openHomeIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.carlauncher.ui.R.drawable.ic_hmi_obd)
            .setContentTitle("ApexDrive OBD-II")
            .setContentText(statusText)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Conexión OBD-II del Vehículo",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "apexdrive_obd_session"
        private const val NOTIFICATION_ID = 4101
        const val ACTION_STOP_SERVICE = "com.carlauncher.app.action.STOP_OBD_SERVICE"
    }
}
