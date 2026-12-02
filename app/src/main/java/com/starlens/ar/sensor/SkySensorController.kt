package com.starlens.ar.sensor

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import com.starlens.ar.astronomy.AstronomyEngine
import com.starlens.ar.astronomy.CameraAttitude
import com.starlens.ar.astronomy.ObserverLocation
import com.starlens.ar.astronomy.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages smartphone attitude sensors (Rotation Vector / Accel + Magnetometer) and GPS observer coordinates.
 * Uses SO(3) Gram-Schmidt vector smoothing so pointing through North (0/360°) or Zenith (+90°) never glitches.
 */
class SkySensorController(context: Context) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val _attitude = MutableStateFlow(AstronomyEngine.attitudeFromAzAlt(180.0, 42.0))
    val attitude: StateFlow<CameraAttitude> = _attitude.asStateFlow()

    private val _hasSensorHardware = MutableStateFlow(
        rotationSensor != null || (accelSensor != null && magSensor != null)
    )
    val hasSensorHardware: StateFlow<Boolean> = _hasSensorHardware.asStateFlow()

    private val _observerLocation = MutableStateFlow(
        ObserverLocation(39.9042, 116.4074, "北京 (默认经纬度)")
    )
    val observerLocation: StateFlow<ObserverLocation> = _observerLocation.asStateFlow()

    private val rotMatrix = FloatArray(9)
    private val accelValues = FloatArray(3)
    private val magValues = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    private var smoothedForward: Vec3? = null
    private var smoothedRight: Vec3? = null
    private val smoothingAlpha = 0.18 // Smooths compass jitter while keeping responsive AR tracking

    fun start() {
        if (rotationSensor != null) {
            sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
        } else if (accelSensor != null && magSensor != null) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME)
            sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    @SuppressLint("MissingPermission")
    fun refreshLocationIfPermitted() {
        try {
            val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            for (provider in providers) {
                val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
                if (loc != null) {
                    val latStr = if (loc.latitude >= 0) "%.2f°N".format(loc.latitude) else "%.2f°S".format(-loc.latitude)
                    val lonStr = if (loc.longitude >= 0) "%.2f°E".format(loc.longitude) else "%.2f°W".format(-loc.longitude)
                    _observerLocation.value = ObserverLocation(
                        latitudeDeg = loc.latitude,
                        longitudeDeg = loc.longitude,
                        label = "GPS 定位 ($latStr, $lonStr)"
                    )
                    break
                }
            }
        } catch (_: Exception) {
            // Keep default observer location if unavailable
        }
    }

    fun setCustomObserverLocation(location: ObserverLocation) {
        _observerLocation.value = location
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                updateSmoothedAttitude(rotMatrix)
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, accelValues, 0, 3)
                hasAccel = true
                if (hasMag && SensorManager.getRotationMatrix(rotMatrix, null, accelValues, magValues)) {
                    updateSmoothedAttitude(rotMatrix)
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, magValues, 0, 3)
                hasMag = true
                if (hasAccel && SensorManager.getRotationMatrix(rotMatrix, null, accelValues, magValues)) {
                    updateSmoothedAttitude(rotMatrix)
                }
            }
        }
    }

    private fun updateSmoothedAttitude(r: FloatArray) {
        val raw = AstronomyEngine.attitudeFromSensorMatrix(r)
        val prevF = smoothedForward
        val prevR = smoothedRight
        if (prevF == null || prevR == null) {
            smoothedForward = raw.forward
            smoothedRight = raw.right
            _attitude.value = raw
            return
        }

        // Exponential smoothing + Gram-Schmidt orthonormalization on SO(3)
        val f = (prevF * (1.0 - smoothingAlpha) + raw.forward * smoothingAlpha).normalized()
        val rBlended = prevR * (1.0 - smoothingAlpha) + raw.right * smoothingAlpha
        val rOrtho = (rBlended - f * rBlended.dot(f)).normalized()
        val uOrtho = rOrtho.cross(f).normalized()

        smoothedForward = f
        smoothedRight = rOrtho

        val (az, alt) = AstronomyEngine.enuToAzAlt(f)
        _attitude.value = CameraAttitude(
            forward = f,
            right = rOrtho,
            up = uOrtho,
            azimuthDeg = az,
            altitudeDeg = alt
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
