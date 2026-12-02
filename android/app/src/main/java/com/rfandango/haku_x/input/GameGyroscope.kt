package com.rfandango.haku_x.input

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import com.rfandango.haku_x.data.GyroscopeMode
import kotlin.math.abs

/** Uses device motion as player one's stick input. */
internal class GameGyroscope(
  context: Context,
  private val rotation: () -> Int,
  private val output: (GyroscopeMode, Float, Float) -> Unit,
) : SensorEventListener {
  private val manager = context.getSystemService(SensorManager::class.java)
  private val sensor = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
  val available get() = sensor != null
  var mode = GyroscopeMode.OFF
  var sensitivity = 100
  var racingResponse = false
    set(value) {
      if (field == value) return
      val wasListening = listening
      setActive(false)
      field = value
      if (wasListening) setActive(true)
    }
  private var listening = false
  private var lastTimestamp = 0L
  private var lastRotation = -1
  private var steeringAngle = 0f

  fun setActive(active: Boolean) {
    val want = active && mode != GyroscopeMode.OFF && available
    if (listening == want) return
    listening = if (want) {
      val samplingPeriod = if (racingResponse) 10_000 else SensorManager.SENSOR_DELAY_GAME
      manager?.registerListener(this, sensor, samplingPeriod) == true
    } else {
      manager?.unregisterListener(this)
      false
    }
    recenter()
  }

  fun recenter() {
    lastTimestamp = 0L
    steeringAngle = 0f
    output(GyroscopeMode.OFF, 0f, 0f)
  }

  override fun onSensorChanged(event: SensorEvent) {
    if (!listening) return
    val orientation = rotation()
    if (orientation != lastRotation) {
      recenter()
      lastRotation = orientation
    }
    val gain = sensitivity / 100f
    val x = event.values[0]
    val y = event.values[1]
    val z = event.values[2]
    if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
      recenter()
      return
    }
    when (mode) {
      GyroscopeMode.STEERING -> {
        val elapsed = event.timestamp - lastTimestamp
        if (lastTimestamp != 0L && elapsed in 1L..100_000_000L && abs(z) > 0.015f) {
          steeringAngle = (steeringAngle - z * (elapsed * 1e-9f)).coerceIn(-3.14f, 3.14f)
        }
        lastTimestamp = event.timestamp
        output(mode, steeringAxis(steeringAngle, gain, racingResponse), 0f)
      }
      GyroscopeMode.AIMING -> {
        val (yaw, pitch) = when (orientation) {
          Surface.ROTATION_90 -> x to -y
          Surface.ROTATION_180 -> -y to -x
          Surface.ROTATION_270 -> -x to y
          else -> y to x
        }
        output(mode, axis(-yaw, 0.04f, gain / 1.5f), axis(-pitch, 0.04f, gain / 1.5f))
      }
      GyroscopeMode.OFF -> Unit
    }
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

  companion object {
    internal fun steeringAxis(angle: Float, gain: Float, racing: Boolean): Float =
      if (racing) axis(angle, 0.018f, gain / 0.33f)
      else axis(angle, 0.025f, gain / 0.6f)

    private fun axis(value: Float, deadZone: Float, scale: Float): Float =
      when {
        value > deadZone -> ((value - deadZone) * scale).coerceAtMost(1f)
        value < -deadZone -> ((value + deadZone) * scale).coerceAtLeast(-1f)
        else -> 0f
      }

    fun supported(context: Context): Boolean =
      context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
  }
}
