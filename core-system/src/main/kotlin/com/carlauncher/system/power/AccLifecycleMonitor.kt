package com.carlauncher.system.power

import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.carlauncher.contracts.launcher.AccPowerEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Monitor de ciclo de energía ACC especializado en Fake Sleep de MCU china.
 * Detecta apagado de pantalla y deriva entre elapsedRealtime y uptimeMillis.
 */
@Singleton
class AccLifecycleMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val _events = MutableSharedFlow<AccPowerEvent>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: Flow<AccPowerEvent> = _events.asSharedFlow()

    private val started = AtomicBoolean(false)
    private var lastSleepBaselineDriftMs: Long = currentDeepSleepDriftMs()
    private var screenOffTimestampElapsedMs: Long = 0L
    private var isInAccSleep: Boolean = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOffTimestampElapsedMs = SystemClock.elapsedRealtime()
                    lastSleepBaselineDriftMs = currentDeepSleepDriftMs()
                    isInAccSleep = true
                    _events.tryEmit(AccPowerEvent.EnteringSleep)
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val currentDrift = currentDeepSleepDriftMs()
                    val driftDelta = currentDrift - lastSleepBaselineDriftMs
                    val offDuration = if (screenOffTimestampElapsedMs > 0L) {
                        nowElapsed - screenOffTimestampElapsedMs
                    } else {
                        0L
                    }

                    if (isInAccSleep || driftDelta >= DEEP_SLEEP_DRIFT_THRESHOLD_MS || offDuration >= FAKE_SLEEP_MIN_OFF_MS) {
                        isInAccSleep = false
                        screenOffTimestampElapsedMs = 0L
                        lastSleepBaselineDriftMs = currentDrift
                        _events.tryEmit(AccPowerEvent.ResumedFromSleep)
                    }
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_ON && isInAccSleep) {
                        // Algunas MCU chinas reactivan Bluetooth al girar llave ACC antes de USER_PRESENT
                        isInAccSleep = false
                        lastSleepBaselineDriftMs = currentDeepSleepDriftMs()
                        _events.tryEmit(AccPowerEvent.ResumedFromSleep)
                    }
                }
            }
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }
        } catch (_: Throwable) {
            // Defensa contra ROMs chinas con SDK_INT alterado o firma rota en registerReceiver
            try {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            } catch (_: Throwable) {
                started.set(false)
            }
        }
    }

    fun notifyColdBootCompleted() {
        lastSleepBaselineDriftMs = currentDeepSleepDriftMs()
        isInAccSleep = false
        _events.tryEmit(AccPowerEvent.ColdBootCompleted)
    }

    private fun currentDeepSleepDriftMs(): Long =
        (SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()).coerceAtLeast(0L)

    companion object {
        private const val DEEP_SLEEP_DRIFT_THRESHOLD_MS = 1_000L
        private const val FAKE_SLEEP_MIN_OFF_MS = 1_500L
    }
}
