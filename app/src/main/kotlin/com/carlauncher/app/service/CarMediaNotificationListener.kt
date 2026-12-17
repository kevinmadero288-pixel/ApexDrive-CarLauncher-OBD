package com.carlauncher.app.service

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.service.notification.NotificationListenerService
import com.carlauncher.system.media.MediaSessionRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * Listener opcional de sesiones multimedia activas que alimenta MediaSessionRegistry
 * sin bloquear el funcionamiento offline ni SWC cuando el permiso no está otorgado.
 */
class CarMediaNotificationListener : NotificationListenerService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface MediaRegistryEntryPoint {
        fun mediaSessionRegistry(): MediaSessionRegistry
    }

    private var sessionManager: MediaSessionManager? = null

    private val activeSessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            registry().updateActiveControllers(controllers)
        }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val reg = registry()
        reg.onListenerConnectionChanged(true)

        try {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
            sessionManager = mgr
            val component = ComponentName(this, CarMediaNotificationListener::class.java)
            if (mgr != null) {
                val initial: List<MediaController> = mgr.getActiveSessions(component)
                reg.updateActiveControllers(initial)
                mgr.addOnActiveSessionsChangedListener(activeSessionsListener, component)
            }
        } catch (_: Throwable) {
        }
    }

    override fun onListenerDisconnected() {
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
        } catch (_: Throwable) {
        }
        registry().onListenerConnectionChanged(false)
        super.onListenerDisconnected()
    }

    private fun registry(): MediaSessionRegistry {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            MediaRegistryEntryPoint::class.java
        )
        return entryPoint.mediaSessionRegistry()
    }
}
