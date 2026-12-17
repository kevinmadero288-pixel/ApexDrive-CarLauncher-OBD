package com.carlauncher.obd.transport

import com.carlauncher.contracts.obd.ObdTransport
import com.carlauncher.contracts.obd.ObdTransportType
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

fun interface ObdTransportFactory {
    fun create(type: ObdTransportType): ObdTransport
}

@Singleton
class DefaultObdTransportFactory @Inject constructor(
    private val btClassicProvider: Provider<BluetoothClassicObdTransport>,
    private val bleProvider: Provider<BleObdTransport>,
    private val wifiProvider: Provider<WifiTcpObdTransport>
) : ObdTransportFactory {

    override fun create(type: ObdTransportType): ObdTransport = when (type) {
        ObdTransportType.BLUETOOTH_CLASSIC -> btClassicProvider.get()
        ObdTransportType.BLE -> bleProvider.get()
        ObdTransportType.WIFI_TCP -> wifiProvider.get()
    }
}
