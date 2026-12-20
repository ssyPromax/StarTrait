package com.starlens.ar.sensor

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationListenerCompat
import kotlin.math.abs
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

    private val preferences = appContext.getSharedPreferences("observer", Context.MODE_PRIVATE)
    private val savedCity = ObserverPolicy.storedCity(
        preferences.getString("latitude", null), preferences.getString("longitude", null),
        preferences.getString("label", null)
    )
    private val fallback = ObserverLocation(39.9042, 116.4074, "北京 · 默认观测点")
    private val _observerLocation = MutableStateFlow(savedCity ?: fallback)
    val observerLocation = _observerLocation.asStateFlow()
    private val _isManualLocation = MutableStateFlow(savedCity != null)
    val isManualLocation = _isManualLocation.asStateFlow()
    private val _locationStatus = MutableStateFlow(if (savedCity != null) MANUAL else "等待定位")
    val locationStatus = _locationStatus.asStateFlow()
    private val _sensorStatus = MutableStateFlow("等待方向数据")
    val sensorStatus = _sensorStatus.asStateFlow()

    private val locations = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private var listener: LocationListenerCompat? = null
    private var requestId = 0L
    private var started = false
    private var north = trueNorthAt(_observerLocation.value)

    private val rotMatrix = FloatArray(9)
    private val accelValues = FloatArray(3)
    private val magValues = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    private var smoothedForward: Vec3? = null
    private var smoothedRight: Vec3? = null
    private val smoothingAlpha = 0.18 // Smooths compass jitter while keeping responsive AR tracking

    fun start() {
        started = true
        hasAccel = false
        hasMag = false
        smoothedForward = null
        smoothedRight = null
        north = trueNorthAt(_observerLocation.value)
        if (rotationSensor != null) {
            sensorManager.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_GAME)
        } else if (accelSensor != null && magSensor != null) {
            sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME)
            sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        started = false
        sensorManager.unregisterListener(this)
        cancelLocation()
    }

    private fun trueNorthAt(point: ObserverLocation): TrueNorth {
        val field = GeomagneticField(
            point.latitudeDeg.toFloat(), point.longitudeDeg.toFloat(), 0f, System.currentTimeMillis()
        )
        return TrueNorth(field.declination.toDouble())
    }

    private fun observeFrom(point: ObserverLocation, status: String) {
        if (_observerLocation.value != point) {
            north = trueNorthAt(point)
            smoothedForward = null
            smoothedRight = null
            _observerLocation.value = point
        }
        _locationStatus.value = status
    }

    private fun cancelLocation() {
        requestId++
        handler.removeCallbacksAndMessages(null)
        listener?.let { runCatching { locations.removeUpdates(it) } }
        listener = null
    }

    private fun acceptLocation(fix: Location, id: Long): Boolean {
        val age = SystemClock.elapsedRealtime() - fix.elapsedRealtimeNanos / 1_000_000L
        if (!ObserverPolicy.acceptsFix(_isManualLocation.value, id, requestId, age)) return false
        val lat = fix.latitude
        val lon = fix.longitude
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        val latitude = "%.2f°".format(abs(lat)) + if (lat >= 0) "N" else "S"
        val longitude = "%.2f°".format(abs(lon)) + if (lon >= 0) "E" else "W"
        cancelLocation()
        observeFrom(ObserverLocation(lat, lon, "自动定位 ($latitude, $longitude)"), "使用最近获取的设备位置")
        handler.postDelayed(::refreshLocationIfPermitted, ObserverPolicy.MAX_AGE_MS - age + 1000L)
        return true
    }

    @SuppressLint("MissingPermission")
    fun refreshLocationIfPermitted() {
        if (!started || _isManualLocation.value) return
        cancelLocation()
        val fine = appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && appContext.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            observeFrom(fallback, "未授权定位，可点自动定位重试或手动选择城市")
            return
        }
        val providers = buildList {
            if (fine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { runCatching { locations.isProviderEnabled(it) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            observeFrom(fallback, "定位服务不可用，请检查系统定位设置或手动选择城市")
            return
        }
        val id = requestId
        val recent = (providers + LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { locations.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.elapsedRealtimeNanos }
        if (recent != null && acceptLocation(recent, id)) return

        observeFrom(fallback, "正在获取位置，暂用北京观测点")
        val callback = object : LocationListenerCompat {
            override fun onLocationChanged(location: Location) {
                acceptLocation(location, id)
            }
        }
        listener = callback
        for (provider in providers) {
            runCatching { locations.requestLocationUpdates(provider, 1000L, 0f, callback, Looper.getMainLooper()) }
        }
        handler.postDelayed({
            if (requestId == id) {
                cancelLocation()
                _locationStatus.value = "暂未获得有效位置，可点自动定位重试或手动选择城市"
            }
        }, 20_000L)
    }

    fun setCustomObserverLocation(location: ObserverLocation) {
        cancelLocation()
        _isManualLocation.value = true
        preferences.edit()
            .putString("latitude", location.latitudeDeg.toString())
            .putString("longitude", location.longitudeDeg.toString())
            .putString("label", location.label)
            .apply()
        observeFrom(location, MANUAL)
    }

    fun useAutomaticLocation() {
        preferences.edit().clear().apply()
        _isManualLocation.value = false
        refreshLocationIfPermitted()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor == rotationSensor || event.sensor == magSensor) {
            val errorRad = if (event.sensor == rotationSensor) event.values.getOrNull(4) else null
            _sensorStatus.value = when {
                event.accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW -> "请画 8 字校准"
                errorRad != null && errorRad > 0.26f -> "方向误差较大"
                event.accuracy == SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> "真北 · 一般"
                else -> "真北 · 良好"
            }
        }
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
        val raw = north.correct(AstronomyEngine.attitudeFromSensorMatrix(r))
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

    // Use the accuracy attached to each event, including the heading error estimate.
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private companion object {
        const val MANUAL = "手动观测点已保存，可随时切换回自动定位"
    }
}
