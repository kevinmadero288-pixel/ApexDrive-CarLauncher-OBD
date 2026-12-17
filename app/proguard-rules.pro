# Conservar método oculto de fallback RFCOMM canal 1 para Bluetooth de Head Units chinas
-keepclassmembers class android.bluetooth.BluetoothDevice {
    public android.bluetooth.BluetoothSocket createRfcommSocket(int);
}

# Conservar entidad Room offline del catálogo DTC
-keep class com.carlauncher.dtc.data.DtcEntity { *; }
