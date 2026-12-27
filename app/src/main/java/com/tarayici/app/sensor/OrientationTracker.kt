package com.tarayici.app.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

/** Eğim (su terazisi), yükseklik katmanı ve çekilen yön dilimleri. */
class OrientationTracker(context: Context, private val onState: (State) -> Unit) : SensorEventListener {
    /** layer: 0 = alçak (~30°), 1 = yüksek (~60°), null = aralık dışı */
    data class Angle(val layer: Int?, val sector: Int)
    data class State(
        val elevation: Float, val roll: Float, val azimuth: Float,
        val stable: Boolean, val newAngle: Boolean,
        val done: List<BooleanArray>,
    )

    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val done = List(2) { BooleanArray(SECTORS) }
    private var angle: Angle? = null
    private var stillSince = 0L
    private var moving = false

    fun start() {
        listOf(Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GYROSCOPE).forEach { type ->
            manager.getDefaultSensor(type)?.let {
                manager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
            }
        }
    }

    fun stop() = manager.unregisterListener(this)
    fun current() = angle
    fun reset() = done.forEach { it.fill(false) }
    fun mark(a: Angle) {
        a.layer?.let { done[it][a.sector] = true }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            val (x, y, z) = e.values
            moving = sqrt(x * x + y * y + z * z) > 0.12f
            if (moving) stillSince = 0L
            return
        }
        val r = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(r, e.values)
        // Kameranın baktığı yön (dünya ekseninde) = telefonun -Z ekseni
        val elevation = deg(asin(r[8].coerceIn(-1f, 1f)))  // aşağı bakış açısı
        val roll = deg(asin(r[6].coerceIn(-1f, 1f)))       // sağa-sola yatıklık
        val azimuth = (deg(atan2(-r[5], -r[2])) + 360f) % 360f
        val layer = when {
            abs(elevation - 30f) <= 12f -> 0
            abs(elevation - 60f) <= 12f -> 1
            else -> null
        }
        val a = Angle(layer, (azimuth / (360f / SECTORS)).toInt() % SECTORS)
        angle = a
        val now = System.currentTimeMillis()
        if (!moving && stillSince == 0L) stillSince = now
        val stable = !moving && now - stillSince > 500
        val fresh = a.layer != null && !done[a.layer][a.sector]
        onState(State(elevation, roll, azimuth, stable, fresh, done))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun deg(rad: Float) = Math.toDegrees(rad.toDouble()).toFloat()

    companion object {
        const val SECTORS = 24
    }
}
