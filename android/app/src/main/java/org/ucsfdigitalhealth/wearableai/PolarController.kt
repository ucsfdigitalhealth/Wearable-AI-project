package org.ucsfdigitalhealth.wearableai

import android.content.Context
import android.os.SystemClock
import com.polar.androidcommunications.api.ble.model.DisInfo
import com.polar.sdk.api.PolarBleApi
import com.polar.sdk.api.PolarBleApiCallback
import com.polar.sdk.api.PolarBleApiDefaultImpl
import com.polar.sdk.api.PolarBleDisconnectInfo
import com.polar.sdk.api.model.PolarDeviceInfo
import com.polar.sdk.api.model.PolarHealthThermometerData
import com.polar.sdk.api.model.PolarOfflineRecordingData
import com.polar.sdk.api.model.PolarOfflineRecordingResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.util.UUID

/** Real BLE offline-recording sync, with no simulated success paths. */
class PolarController(context: Context, private val store: RecordingStore) {
    data class SensorDevice(val id: String, val name: String, val rssi: Int)
    enum class SyncStep(val title: String) {
        CONNECTING("Connecting to device"), DOWNLOADING("Downloading recordings"), CONVERTING("Converting to CSV"),
        SAVING("Saving to phone"), COMPLETE("Complete")
    }
    data class SyncState(val step: SyncStep? = null, val progress: Float = 0f, val message: String = "")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val api: PolarBleApi = PolarBleApiDefaultImpl.defaultImplementation(context, setOf(
        PolarBleApi.PolarBleSdkFeature.FEATURE_HR,
        PolarBleApi.PolarBleSdkFeature.FEATURE_DEVICE_INFO,
        PolarBleApi.PolarBleSdkFeature.FEATURE_BATTERY_INFO,
        PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING,
        PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_OFFLINE_RECORDING,
        PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_DEVICE_TIME_SETUP
    ))
    private var scanJob: Job? = null
    private var liveHrJob: Job? = null
    private var liveSensorJob: Job? = null
    private var deviceId: String? = null
    private var lastStop: Pair<String, Long>? = null
    private val _devices = MutableStateFlow<List<SensorDevice>>(emptyList())
    private val _connected = MutableStateFlow<String?>(null)
    private val _status = MutableStateFlow("Disconnected")
    private val _busy = MutableStateFlow(false)
    private val _sync = MutableStateFlow(SyncState())
    private val _ready = MutableStateFlow(false)
    private val onlineStreamsReady = MutableStateFlow(false)
    private val _battery = MutableStateFlow<Int?>(null)
    private val _firmware = MutableStateFlow<String?>(null)
    private val _recording = MutableStateFlow(false)
    private val _latestHr = MutableStateFlow<Int?>(null)
    private val _ppg = MutableStateFlow<List<Float>>(emptyList())
    private val _acc = MutableStateFlow<List<List<Float>>>(emptyList())

    val devices: StateFlow<List<SensorDevice>> = _devices
    val connected: StateFlow<String?> = _connected
    val status: StateFlow<String> = _status
    val busy: StateFlow<Boolean> = _busy
    val syncState: StateFlow<SyncState> = _sync
    val ready: StateFlow<Boolean> = _ready
    val battery: StateFlow<Int?> = _battery
    val firmware: StateFlow<String?> = _firmware
    val recording: StateFlow<Boolean> = _recording
    val latestHr: StateFlow<Int?> = _latestHr
    val ppg: StateFlow<List<Float>> = _ppg
    val acc: StateFlow<List<List<Float>>> = _acc

    init {
        api.setAutomaticReconnection(true)
        api.setApiCallback(object : PolarBleApiCallback() {
            override fun deviceConnecting(polarDeviceInfo: PolarDeviceInfo) {
                _status.value = "Connecting to " + polarDeviceInfo.name
            }
            override fun deviceConnected(polarDeviceInfo: PolarDeviceInfo) {
                deviceId = polarDeviceInfo.deviceId
                _connected.value = polarDeviceInfo.deviceId
                _status.value = "Connected: " + polarDeviceInfo.name
            }
            @Suppress("DEPRECATION")
            override fun deviceDisconnected(polarDeviceInfo: PolarDeviceInfo) {
                clearConnection(polarDeviceInfo)
            }
            override fun deviceDisconnected(polarDeviceInfo: PolarDeviceInfo, info: PolarBleDisconnectInfo) {
                clearConnection(polarDeviceInfo)
            }
            override fun bleSdkFeatureReady(identifier: String, feature: PolarBleApi.PolarBleSdkFeature) {
                if (identifier == _connected.value && feature == PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_ONLINE_STREAMING) {
                    onlineStreamsReady.value = true
                }
                if (identifier == _connected.value && feature == PolarBleApi.PolarBleSdkFeature.FEATURE_POLAR_OFFLINE_RECORDING) {
                    _ready.value = true
                    _status.value = "Ready to sync offline recordings"
                    scope.launch {
                        try {
                            val recording = api.getOfflineRecordingStatus(identifier).isNotEmpty()
                            if (_connected.value == identifier) _recording.value = recording
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) { /* The device may disconnect during the status check. */ }
                    }
                }
            }

            override fun batteryLevelReceived(identifier: String, level: Int) {
                if (identifier == deviceId) _battery.value = level
            }

            override fun disInformationReceived(identifier: String, uuid: UUID, value: String) {
                if (identifier == deviceId && uuid == firmwareRevision) _firmware.value = value
            }

            override fun disInformationReceived(identifier: String, disInfo: DisInfo) {
                if (identifier == deviceId && (disInfo.key == firmwareRevision.toString() || disInfo.key.contains("firmware", true))) {
                    _firmware.value = disInfo.value
                }
            }

            override fun htsNotificationReceived(identifier: String, data: PolarHealthThermometerData) = Unit
        })
    }

    private val firmwareRevision = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")

    private fun clearConnection(info: PolarDeviceInfo) {
        if (info.deviceId != _connected.value) return
        stopLive()
        _connected.value = null
        _ready.value = false
        onlineStreamsReady.value = false
        _recording.value = false
        _battery.value = null
        _firmware.value = null
        _status.value = "Disconnected: ${info.name}"
    }

    fun scan() {
        scanJob?.cancel()
        _devices.value = emptyList()
        _status.value = "Scanning for Polar sensors..."
        scanJob = scope.launch {
            try {
                withTimeoutOrNull(12_000) {
                    api.searchForDevice().collect { info ->
                        if (!info.name.contains("Verity", ignoreCase = true) &&
                            !info.name.contains("Polar", ignoreCase = true)) return@collect
                        val record = SensorDevice(info.deviceId, info.name, info.rssi)
                        _devices.value = (_devices.value.filterNot { it.id == record.id } + record)
                            .sortedByDescending { it.rssi }
                    }
                }
                _status.value = if (_devices.value.isEmpty()) "No Polar sensors found. Try scanning again."
                else "Scan complete. Select a sensor to connect."
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                _status.value = "Scan error: " + ex.message
            }
        }
    }

    fun connect(id: String) {
        scanJob?.cancel()
        deviceId = id
        runCatching { api.connectToDevice(id) }
            .onSuccess { _status.value = "Connecting to " + id + "..." }
            .onFailure { _status.value = "Connect failed: " + it.message }
    }

    fun disconnect() {
        stopLive()
        deviceId?.let { runCatching { api.disconnectFromDevice(it) } }
    }

    fun startLiveHr() {
        if (liveHrJob?.isActive == true) return
        val id = _connected.value ?: run { _status.value = "Connect first"; return }
        liveHrJob = scope.launch {
            try {
                api.startHrStreaming(id).collect { data ->
                    _latestHr.value = data.samples.lastOrNull()?.hr
                }
            } catch (ex: Exception) {
                if (ex !is kotlinx.coroutines.CancellationException) _status.value = "Live HR failed: " + ex.message
            }
        }
    }

    fun stopLiveHr() {
        liveHrJob?.cancel()
        liveHrJob = null
        _latestHr.value = null
    }

    fun startLive() {
        val id = _connected.value ?: return
        if (liveSensorJob?.isActive == true) return
        startLiveHr()
        liveSensorJob = scope.launch {
            onlineStreamsReady.first { it }
            launch {
                streamSensor {
                    val type = SensorStream.PPG.type
                    val settings = api.requestStreamSettings(id, type).maxSettings()
                    api.startPpgStreaming(id, settings).collect { batch ->
                        _ppg.value = (_ppg.value + batch.samples.mapNotNull { it.channelSamples.firstOrNull()?.toFloat() }).takeLast(300)
                    }
                }
            }
            launch {
                streamSensor {
                    val type = SensorStream.ACC.type
                    val settings = api.requestStreamSettings(id, type).maxSettings()
                    api.startAccStreaming(id, settings).collect { batch ->
                        _acc.value = (_acc.value + batch.samples.map { listOf(it.x.toFloat(), it.y.toFloat(), it.z.toFloat()) }).takeLast(300)
                    }
                }
            }
        }
    }

    private suspend fun streamSensor(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) { /* Offline recording or firmware can make a stream unavailable. */ }
    }

    fun stopLive() {
        stopLiveHr()
        liveSensorJob?.cancel()
        liveSensorJob = null
        _ppg.value = emptyList()
        _acc.value = emptyList()
    }

    /** Starts autonomous recording on the wearable (BLE may disconnect afterwards). */
    fun startOffline(streams: Set<SensorStream>) = launchBusy("Starting offline recording…") {
        val id = requireConnected()
        stopLive()
        val available = api.getAvailableOfflineRecordingDataTypes(id)
        val active = api.getOfflineRecordingStatus(id)
        val results = mutableListOf<String>()
        for (stream in streams + SensorStream.HR) {
            val type = stream.type
            if (type !in available) {
                results += type.name + " unavailable"
                continue
            }
            if (type in active) {
                results += type.name + " already recording"
                continue
            }
            try {
                val settings = if (stream == SensorStream.HR) null else api.requestOfflineRecordingSettings(id, type).maxSettings()
                api.startOfflineRecording(id, type, settings)
                _recording.value = true
                results += type.name + " started"
            } catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) { results += type.name + " failed: " + ex.message }
        }
        _status.value = results.joinToString("; ")
    }

    fun stopOffline() = launchBusy("Stopping offline recording...") {
        stopActiveRecordings(requireConnected())
        _status.value = "Recording stopped. Ready to sync."
    }

    private suspend fun stopActiveRecordings(id: String) {
        val active = api.getOfflineRecordingStatus(id)
        val failures = mutableListOf<String>()
        for (type in active) {
            try {
                api.stopOfflineRecording(id, type)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failures += type.name
            }
        }
        check(failures.isEmpty()) { "Couldn't stop ${failures.joinToString()} on the sensor." }
        if (active.isNotEmpty()) lastStop = id to SystemClock.elapsedRealtime()
        _recording.value = false
    }

    fun sync() = launchBusy("Syncing recordings…") {
        try {
            _sync.value = SyncState(SyncStep.CONNECTING, message = "Connecting to device…")
            val id = requireConnected()
            stopLive()
            stopActiveRecordings(id)
            val supported = SensorStream.entries.map { it.type }.toSet()
            val recentlyStopped = lastStop?.let { (device, time) ->
                device == id && SystemClock.elapsedRealtime() - time <= 15_000L
            } ?: false
            val pending = waitForPendingRecordings(recentlyStopped, listPending = {
                api.listOfflineRecordings(id).toList().filter { it.type in supported && !store.hasCopy(id, it) }
            }, pause = {
                _sync.value = SyncState(SyncStep.CONNECTING, message = "Waiting for the sensor to finish saving its recording…")
                delay(3_000)
            })
            val total = pending.sumOf { it.size.coerceAtLeast(1L) }.coerceAtLeast(1L)
            var completedBytes = 0L
            val saved = mutableSetOf<String>()
            val failures = mutableListOf<String>()
            for (entry in pending) {
                val size = entry.size.coerceAtLeast(1L)
                _sync.value = SyncState(SyncStep.DOWNLOADING, completedBytes.toFloat() / total, "Downloading from device…")
                try {
                    var raw: PolarOfflineRecordingData? = null
                    api.getOfflineRecordWithProgress(id, entry).collect { result ->
                        when (result) {
                            is PolarOfflineRecordingResult.Progress -> {
                                val part = result.progressPercent.coerceIn(0, 100) / 100f
                                _sync.value = SyncState(SyncStep.DOWNLOADING, (completedBytes + size * part) / total,
                                    "Downloading from device…")
                            }
                            is PolarOfflineRecordingResult.Complete -> raw = result.data
                        }
                    }
                    if (store.persist(id, entry, checkNotNull(raw))) saved += entry.path.substringBeforeLast('/')
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    failures += entry.type.name
                }
                completedBytes += size
            }
            if (saved.isEmpty() && failures.isNotEmpty()) error("Couldn't download ${failures.joinToString()}. Try syncing again.")
            _sync.value = SyncState(SyncStep.CONVERTING, 1f, "Converting to CSV…")
            store.exportDaily(SensorStream.entries.toSet())
            _sync.value = SyncState(SyncStep.SAVING, 1f, "Saving to phone…")
            val summary = if (saved.isEmpty()) "No new recordings to sync." else "${saved.size} recording${if (saved.size == 1) "" else "s"} synced."
            val message = if (failures.isEmpty()) summary else "$summary Couldn't download ${failures.joinToString()}."
            _sync.value = SyncState(SyncStep.COMPLETE, 1f, message)
            _status.value = message
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _sync.value = SyncState(message = error.message ?: "Sync failed. Try again.")
            throw error
        }
    }

    private fun requireConnected(): String = _connected.value
        ?: error("Connect to the Polar Verity Sense first")

    private fun launchBusy(startMessage: String, action: suspend () -> Unit) {
        if (_busy.value) return
        scope.launch {
            _busy.value = true
            _status.value = startMessage
            try { action() }
            catch (ex: CancellationException) { throw ex }
            catch (ex: Exception) {
                _status.value = "Operation failed: " + (ex.message ?: ex.javaClass.simpleName)
            } finally { _busy.value = false }
        }
    }

    fun close() {
        stopLive()
        scanJob?.cancel()
        scope.cancel()
        api.shutDown()
    }
}

/** Polar may take a few seconds to finalize a recording after it stops. */
internal suspend fun <T> waitForPendingRecordings(
    recentlyStopped: Boolean,
    listPending: suspend () -> List<T>,
    pause: suspend () -> Unit
): List<T> {
    var pending = listPending()
    if (recentlyStopped) {
        repeat(5) {
            if (pending.isNotEmpty()) return pending
            pause()
            pending = listPending()
        }
    }
    return pending
}
