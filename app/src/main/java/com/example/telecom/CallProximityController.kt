package com.example.telecom

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.PowerManager
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object CallProximityController : SensorEventListener {
    private const val TAG = "CallProximityCtrl"
    private const val WAKELOCK_TAG = "NillBook:CallProximityScreenOff"

    private var wakeLock: PowerManager.WakeLock? = null
    private var sensorManager: SensorManager? = null
    private var proximitySensor: Sensor? = null
    private var isListening = false

    private val _isNearEar = MutableStateFlow(false)
    val isNearEar: StateFlow<Boolean> = _isNearEar.asStateFlow()

    fun setProximityEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        if (enabled) {
            acquireProximityWakeLock(app)
            startProximitySensor(app)
        } else {
            stopProximitySensor()
            releaseProximityWakeLock()
            _isNearEar.value = false
        }
    }

    private fun acquireProximityWakeLock(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, WAKELOCK_TAG).apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(2 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to acquire proximity wake lock: ${e.message}")
        }
    }

    private fun releaseProximityWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to release proximity wake lock: ${e.message}")
        }
    }

    private fun startProximitySensor(context: Context) {
        if (isListening) return
        try {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
            val sensor = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return
            sensorManager = sm
            proximitySensor = sensor
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            isListening = true
        } catch (e: Exception) {
            Log.w(TAG, "Proximity sensor listener failed: ${e.message}")
        }
    }

    private fun stopProximitySensor() {
        if (!isListening) return
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Exception) {
        }
        isListening = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_PROXIMITY) return
        val maxRange = proximitySensor?.maximumRange ?: 5f
        val threshold = maxRange.coerceAtMost(5f)
        val distance = event.values.firstOrNull() ?: maxRange
        _isNearEar.value = distance < threshold
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

@Composable
fun ProximityScreenOffGuard(enabled: Boolean) {
    val context = LocalContext.current
    val nearEar by CallProximityController.isNearEar.collectAsState()

    DisposableEffect(enabled) {
        CallProximityController.setProximityEnabled(context, enabled)
        onDispose {
            CallProximityController.setProximityEnabled(context, false)
        }
    }

    if (enabled && nearEar) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent()
                        }
                    }
                }
        )
    }
}
