package org.ucsfdigitalhealth.wearableai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedWriter
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/** Explicitly enabled foreground capture; Android does not permit silent indefinite background GPS. */
class PassiveCaptureService : Service(), SensorEventListener, LocationListener {
    companion object {
        const val START = "wearable.phone.START"
        const val STOP = "wearable.phone.STOP"
        const val APP_STATE = "wearable.phone.APP_STATE"
        const val EVENT = "event"
        const val CHANNEL = "phone-sensors"
        val isRunning = MutableStateFlow(false)
    }

    private lateinit var sensorManager: SensorManager
    private lateinit var locationManager: LocationManager
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var folder: File
    private val writers = ConcurrentHashMap<String, BufferedWriter>()
    private val counters = ConcurrentHashMap<String, Int>()
    private var registered = false
    private var listeningLocation = false
    private var latestGyro: FloatArray? = null
    private var gyroTimestamp = 0L
    private var stepDay: LocalDate? = null
    private var stepBaseline = 0L
    private var previousStepCount = 0L
    private var stepsBeforeReset = 0L
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> "screen_on"
                Intent.ACTION_SCREEN_OFF -> "screen_off"
                Intent.ACTION_USER_PRESENT -> "unlocked"
                else -> "unknown"
            }
            val now = nowNs()
            write(PhoneStream.SCREEN, now, CsvCodec.phoneRow(now, state))
        }
    }

    override fun onCreate() {
        super.onCreate()
        folder = File(filesDir, "Exports")
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        thread = HandlerThread("passive-sensor-events").also { it.start() }
        handler = Handler(thread.looper)
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Phone sensor collection", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == APP_STATE) {
            val event = intent.getStringExtra(EVENT)
            if (registered && event in listOf("app_foreground", "app_background")) {
                val now = nowNs()
                write(PhoneStream.SCREEN, now, CsvCodec.phoneRow(now, event))
            }
            if (!registered) stopSelf()
            return START_NOT_STICKY
        }
        if (registered) return START_NOT_STICKY
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("WearableAI phone data")
            .setContentText("Location, motion and screen events are being recorded")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true).build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(87, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(87, notification)
            }
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)
        registered = true
        for (type in listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE)) {
            sensorManager.getDefaultSensor(type)?.let { sensor ->
                sensorManager.registerListener(this, sensor, 100_000, handler)
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED) {
            sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let { sensor ->
                sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
            }
        }
        try {
            val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val provider = if (fine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                LocationManager.GPS_PROVIDER
            } else if ((fine || coarse) && locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                LocationManager.NETWORK_PROVIDER
            } else null
            if (provider != null) {
                locationManager.requestLocationUpdates(provider, 10_000L, 5f, this, thread.looper)
                listeningLocation = true
            }
        } catch (_: SecurityException) { /* Permission revoked while starting. Motion may still run. */ }
        val now = nowNs()
        write(PhoneStream.SCREEN, now, CsvCodec.phoneRow(now, "collection_started"))
        isRunning.value = true
        return START_NOT_STICKY
    }

    override fun onSensorChanged(event: SensorEvent) {
        val unixNs = nowNs() + (event.timestamp - SystemClock.elapsedRealtimeNanos())
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> { latestGyro = event.values.clone(); gyroTimestamp = event.timestamp }
            Sensor.TYPE_ACCELEROMETER -> {
                val gyro = latestGyro?.takeIf { kotlin.math.abs(event.timestamp - gyroTimestamp) <= 250_000_000L }
                val gravity = SensorManager.GRAVITY_EARTH
                write(PhoneStream.MOTION, unixNs, CsvCodec.phoneRow(unixNs,
                    event.values[0] / gravity, event.values[1] / gravity, event.values[2] / gravity,
                    gyro?.get(0), gyro?.get(1), gyro?.get(2)))
            }
            Sensor.TYPE_STEP_COUNTER -> {
                val steps = stepsToday(unixNs, event.values[0].toLong())
                write(PhoneStream.ACTIVITY, unixNs, CsvCodec.phoneRow(unixNs, "unknown", 0, steps))
            }
        }
    }

    private fun stepsToday(timestamp: Long, current: Long): Long {
        val day = dayOf(timestamp)
        val settings = getSharedPreferences("step_counter", MODE_PRIVATE)
        if (day != stepDay) {
            stepDay = day
            val sameDay = settings.getString("day", null) == day.toString()
            stepBaseline = if (sameDay) settings.getLong("baseline", current) else current
            previousStepCount = if (sameDay) settings.getLong("last", current) else current
            stepsBeforeReset = if (sameDay) settings.getLong("before_reset", 0) else 0
        }
        if (current < previousStepCount) {
            stepsBeforeReset += (previousStepCount - stepBaseline).coerceAtLeast(0)
            stepBaseline = 0
        }
        previousStepCount = current
        settings.edit().putString("day", day.toString()).putLong("baseline", stepBaseline)
            .putLong("last", current).putLong("before_reset", stepsBeforeReset).apply()
        return stepsBeforeReset + (current - stepBaseline).coerceAtLeast(0)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onLocationChanged(location: Location) {
        val time = location.time * 1_000_000L
        write(PhoneStream.GPS, time, CsvCodec.phoneRow(time, location.latitude, location.longitude,
            location.altitude, location.accuracy, if (location.hasSpeed()) location.speed else -1f,
            if (location.hasBearing()) location.bearing else -1f))
    }

    @Synchronized
    private fun write(stream: PhoneStream, time: Long, row: String) {
        val day = dayOf(time).toString()
        val id = day + "/phone_" + stream.id
        try {
            val writer = writers.getOrPut(id) {
                val dayFolder = File(folder, day).also { it.mkdirs() }
                val file = File(dayFolder, "phone_${stream.id}_${day.replace("-", "")}.csv")
                stream.upgradeIfNeeded(file, File(filesDir, "LegacyPhoneData/$day"))
                val needsHeader = !file.exists() || file.length() == 0L
                val w = java.io.FileOutputStream(file, true).writer(Charsets.UTF_8).buffered(8192)
                if (needsHeader) w.appendLine(stream.header)
                w
            }
            writer.appendLine(row)
            val rows = (counters[id] ?: 0) + 1
            counters[id] = rows
            if (rows % 10 == 0) writer.flush()
        } catch (ex: Exception) {
            android.util.Log.e("WearableAI", "Passive CSV write failed", ex)
        }
    }

    override fun onDestroy() {
        if (registered) {
            runCatching { unregisterReceiver(screenReceiver) }
            sensorManager.unregisterListener(this)
            val now = nowNs()
            write(PhoneStream.SCREEN, now, CsvCodec.phoneRow(now, "collection_stopped"))
        }
        if (listeningLocation) runCatching { locationManager.removeUpdates(this) }
        synchronized(this) { writers.values.forEach { runCatching { it.flush(); it.close() } }; writers.clear() }
        thread.quitSafely()
        isRunning.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
    private fun nowNs(): Long = System.currentTimeMillis() * 1_000_000L
    private fun dayOf(timestamp: Long): LocalDate =
        Instant.ofEpochSecond(0L, timestamp).atZone(ZoneId.systemDefault()).toLocalDate()
}
