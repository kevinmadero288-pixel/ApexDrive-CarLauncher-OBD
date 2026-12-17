package com.carlauncher.launcher.ui.drawer

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.contracts.launcher.OemAppSlot
import com.carlauncher.launcher.ui.common.HmiUiFormatters

/**
 * Diálogo táctil de alto contraste para asignar o reasignar cualquier ranura OEM
 * (Radio FM, DSP/EQ, Teléfono BT OEM, CANBUS/Ajustes del Auto, Navegación, Música).
 */
object OemAppPickerDialog {

    fun show(
        context: Context,
        slot: OemAppSlot,
        installedApps: List<InstalledAppInfo>,
        onAppSelected: (InstalledAppInfo?) -> Unit
    ) {
        val sorted = installedApps.sortedWith(
            compareByDescending<InstalledAppInfo> { it.isSuggestedOemApp }
                .thenBy { it.label.lowercase() }
        )

        val labels = ArrayList<String>(sorted.size + 1)
        labels.add("Sin asignar (limpiar acceso)")
        for (app in sorted) {
            val prefix = if (app.isSuggestedOemApp) "[OEM] " else ""
            labels.add("$prefix${app.label} (${app.packageName})")
        }

        AlertDialog.Builder(context)
            .setTitle("Asignar ${HmiUiFormatters.slotDisplayTitle(slot)}")
            .setItems(labels.toTypedArray()) { dialog, which ->
                if (which == 0) {
                    onAppSelected(null)
                } else {
                    onAppSelected(sorted[which - 1])
                }
                dialog.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }
}
