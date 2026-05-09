package com.example.myapplication

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlin.random.Random

private const val UpDownPeakThreshold = 1.7f
private const val UpDownStillThreshold = 0.38f
private const val SettleDelayMs = 420L
private const val AlternationWindowMs = 360L
private const val SwingResetMs = 700L
private const val GravityLowPass = 0.9f

@Composable
fun D20ShakeScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var lastRoll by remember { mutableIntStateOf(0) }
    var rollCount by remember { mutableIntStateOf(0) }
    var isShaking by remember { mutableStateOf(false) }
    val impulseAccumulator = remember { mutableFloatStateOf(0f) }
    val settleLandPending = remember { mutableStateOf(false) }

    DisposableEffect(context) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val linearAcceleration = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val accel = linearAcceleration ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel == null) {
            return@DisposableEffect onDispose { }
        }

        val mainHandler = Handler(Looper.getMainLooper())
        var settleRunnable: Runnable? = null

        var gravityY = 0f
        var hasGravitySeed = false
        var shakeArmed = false
        var swingCount = 0
        var lastPeakSign = 0
        var lastPeakMs = 0L

        fun cancelSettle() {
            settleRunnable?.let { mainHandler.removeCallbacks(it) }
            settleRunnable = null
        }

        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

            override fun onSensorChanged(event: SensorEvent) {
                val nowMs = event.timestamp / 1_000_000L
                val rawY = event.values[1]
                val upDown = if (linearAcceleration != null) {
                    rawY
                } else {
                    if (!hasGravitySeed) {
                        gravityY = rawY
                        hasGravitySeed = true
                    } else {
                        gravityY = GravityLowPass * gravityY + (1f - GravityLowPass) * rawY
                    }
                    rawY - gravityY
                }
                val absUpDown = kotlin.math.abs(upDown)

                when {
                    absUpDown > UpDownPeakThreshold -> {
                        val sign = if (upDown >= 0f) 1 else -1
                        val dtFromLastPeak = nowMs - lastPeakMs
                        val alternated = sign != lastPeakSign &&
                            lastPeakSign != 0 &&
                            dtFromLastPeak in 20L..AlternationWindowMs

                        if (alternated) {
                            swingCount += 1
                            impulseAccumulator.floatValue = kotlin.math.min(
                                120f,
                                impulseAccumulator.floatValue + absUpDown * 1.8f
                            )
                        } else if (dtFromLastPeak > SwingResetMs) {
                            swingCount = 1
                        }

                        lastPeakSign = sign
                        lastPeakMs = nowMs

                        if (swingCount >= 2) {
                            cancelSettle()
                            shakeArmed = true
                            isShaking = true
                        }
                    }

                    absUpDown < UpDownStillThreshold && shakeArmed -> {
                        if (settleRunnable == null) {
                            val run = Runnable {
                                settleRunnable = null
                                lastRoll = Random.nextInt(1, 21)
                                rollCount += 1
                                settleLandPending.value = true
                                isShaking = false
                                shakeArmed = false
                                swingCount = 0
                                lastPeakSign = 0
                            }
                            settleRunnable = run
                            mainHandler.postDelayed(run, SettleDelayMs)
                        }
                    }
                }
            }
        }

        sensorManager.registerListener(
            listener,
            accel,
            SensorManager.SENSOR_DELAY_GAME,
            mainHandler
        )

        onDispose {
            cancelSettle()
            sensorManager.unregisterListener(listener)
        }
    }

    Surface(modifier = modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            AnimatedD20(
                isShaking = isShaking,
                lastRoll = lastRoll,
                rollCount = rollCount,
                impulseAccumulator = impulseAccumulator,
                settleLandPending = settleLandPending,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
