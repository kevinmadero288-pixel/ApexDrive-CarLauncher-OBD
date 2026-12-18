package com.carlauncher.launcher.ui.common

import android.os.Build
import android.view.View
import android.view.Window
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.contracts.obd.ObdError

object HmiUiFormatters {

    /**
     * QA-03: Activa modo inmersivo sticky protegiendo con try/catch defensivo
     * contra ROMs chinas API 28-29 que falsifican Build.VERSION.RELEASE.
     */
    fun enableStickyImmersiveMode(window: Window) {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } catch (_: Throwable) {
            try {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                    )
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Respeta WindowInsets (barra inferior fija de estéreos Android, barra superior y notch)
     * sumando el inset al padding original del layout sin sobrescribirlo ni duplicarlo.
     */
    fun applySafeSystemInsets(rootView: View) {
        val baseLeft = rootView.paddingLeft
        val baseTop = rootView.paddingTop
        val baseRight = rootView.paddingRight
        val baseBottom = rootView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    fun friendlyMediaSourceName(packageName: String?): String {
        if (packageName.isNullOrBlank()) return "Audio Cabina"
        val lower = packageName.lowercase()
        return when {
            "spotify" in lower -> "Spotify"
            "youtube.music" in lower || "youtubemusic" in lower -> "YouTube Music"
            "youtube" in lower -> "YouTube"
            "apple.android.music" in lower || "applemusic" in lower -> "Apple Music"
            "amazon.mp3" in lower -> "Amazon Music"
            "deezer" in lower -> "Deezer"
            "tidal" in lower -> "TIDAL"
            "poweramp" in lower || "maxmpz" in lower -> "Poweramp"
            "videolan.vlc" in lower -> "VLC"
            "aimp" in lower -> "AIMP"
            "musicolet" in lower -> "Musicolet"
            "bluetooth" in lower -> "Audio Bluetooth"
            "radio" in lower || "fm" in lower -> "Radio FM"
            else -> packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    fun slotDisplayTitle(slot: OemAppSlot): String = when (slot) {
        OemAppSlot.RADIO_FM -> "Radio FM"
        OemAppSlot.DSP_EQUALIZER -> "Ecualizador / DSP"
        OemAppSlot.OEM_BLUETOOTH_PHONE -> "Teléfono BT OEM"
        OemAppSlot.CANBUS_CAR_SETTINGS -> "Ajustes del Auto / CANBUS"
        OemAppSlot.PREFERRED_NAVIGATION -> "Navegación GPS"
        OemAppSlot.PREFERRED_MUSIC -> "Reproductor de Música"
    }

    fun describeObdError(error: ObdError): String = when (error) {
        ObdError.BluetoothDisabled ->
            "El Bluetooth del estéreo está apagado. Actívalo e intenta de nuevo."
        ObdError.PermissionMissing ->
            "Faltan permisos de Bluetooth cercanos (API ${Build.VERSION.SDK_INT}). Concédelos para conectar."
        ObdError.AdapterNotPairedInHeadUnit ->
            "El adaptador ELM327 aún no está vinculado. En estéreos chinos vincúlalo primero en la app Teléfono BT de fábrica (PIN 1234 o 0000)."
        ObdError.AdapterUnreachable ->
            "No se encontró el adaptador ELM327. Verifica que esté enchufado al puerto OBD-II y con LED encendido."
        ObdError.EcuNoResponse ->
            "El adaptador ELM327 respondió, pero la computadora del vehículo (ECU) no contestó. Gira la llave a ignición ON (sin necesidad de arrancar)."
        ObdError.ProtocolInitFailed ->
            "El adaptador no completó la negociación ELM327. Desconéctalo 5 segundos y vuelve a intentar."
        ObdError.ConnectionDropped ->
            "La comunicación con el adaptador se interrumpió durante la lectura."
        ObdError.ClearRejectedByEcu ->
            "La computadora del auto rechazó el borrado (Modo 04). Coloca ignición en ON con el MOTOR APAGADO e inténtalo nuevamente."
        is ObdError.Unexpected ->
            "Error inesperado de comunicación OBD: ${error.technicalMessage}"
    }

    fun describeObdErrorShort(error: ObdError): String = when (error) {
        ObdError.BluetoothDisabled -> "Bluetooth apagado"
        ObdError.PermissionMissing -> "Faltan permisos Bluetooth"
        ObdError.AdapterNotPairedInHeadUnit -> "Adaptador ELM327 sin vincular"
        ObdError.AdapterUnreachable -> "Adaptador ELM327 no accesible"
        ObdError.EcuNoResponse -> "Adaptador ELM327 OK • ECU sin respuesta"
        ObdError.ProtocolInitFailed -> "ELM327 no completó inicialización"
        ObdError.ConnectionDropped -> "Conexión OBD interrumpida"
        ObdError.ClearRejectedByEcu -> "ECU rechazó borrado (Modo 04)"
        is ObdError.Unexpected -> "Error inesperado OBD"
    }
}
