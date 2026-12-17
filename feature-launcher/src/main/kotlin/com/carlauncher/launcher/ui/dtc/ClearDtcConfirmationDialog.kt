package com.carlauncher.launcher.ui.dtc

import android.content.Context
import androidx.appcompat.app.AlertDialog

/**
 * Diálogo modal obligatorio con las 3 advertencias de seguridad antes de enviar Modo 04 (Clear DTC).
 */
object ClearDtcConfirmationDialog {

    fun show(
        context: Context,
        onConfirmClear: () -> Unit
    ) {
        val message = buildString {
            appendLine("Confirma las siguientes 3 advertencias antes de borrar la memoria de fallas (Modo 04):")
            appendLine()
            appendLine("1. Apagar la luz Check Engine NO repara la falla mecánica o eléctrica; si la avería sigue activa, el código volverá a encenderse.")
            appendLine()
            appendLine("2. Se borrarán los datos congelados (Freeze Frame) y se reiniciarán los monitores de emisiones (Readiness), lo que puede impedir aprobar la verificación vehicular hasta completar varios viajes.")
            appendLine()
            append("3. Ejecuta esta orden ÚNICAMENTE con el vehículo detenido, ignición en ON y MOTOR APAGADO (KOEO). Los códigos Permanentes (Modo 0A) no se borran por comando y desaparecen solos tras ciclos de manejo sanos.")
        }

        AlertDialog.Builder(context)
            .setCancelable(true)
            .setTitle("Confirmar Borrado OBD-II (Modo 04)")
            .setMessage(message)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Entendido, Borrar Códigos") { dialog, _ ->
                dialog.dismiss()
                onConfirmClear()
            }
            .show()
    }
}
