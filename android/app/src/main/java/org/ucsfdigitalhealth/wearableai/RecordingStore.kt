package org.ucsfdigitalhealth.wearableai

import android.content.Context
import com.polar.sdk.api.model.PolarOfflineRecordingData
import com.polar.sdk.api.model.PolarOfflineRecordingEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Stores individual recording files and builds shareable daily CSVs from them. */
class RecordingStore(context: Context) {
    data class ExportFile(val file: File, val day: String, val stream: String, val bytes: Long)
    val root: File = File(context.filesDir, "Exports")
    private val _files = MutableStateFlow<List<ExportFile>>(emptyList())
    val files: StateFlow<List<ExportFile>> = _files
    private val exportLock = Mutex()

    init { root.mkdirs(); refresh() }

    fun refresh() {
        _files.value = root.walkTopDown().filter { it.isFile && it.extension == "csv" }
            .map(::describe)
            .sortedWith(compareByDescending<ExportFile> { it.day }.thenByDescending { it.file.name })
            .toList()
    }

    fun isRecording(file: ExportFile): Boolean = DailyCsv.source(file.file) != null

    fun recordingStart(file: ExportFile): LocalDateTime? = DailyCsv.source(file.file)?.start

    suspend fun exportDaily(
        streams: Set<SensorStream>,
        from: LocalDateTime? = null,
        to: LocalDateTime? = null
    ): List<ExportFile> = withContext(Dispatchers.IO) {
        exportLock.withLock {
            val sources = root.walkTopDown().filter(File::isFile).mapNotNull(DailyCsv::source).toList()
            try {
                DailyCsv.write(root, sources, DailyCsv.selectedDays(sources, from, to), streams).map(::describe)
            } finally {
                refresh()
            }
        }
    }

    private fun describe(file: File) = ExportFile(file, file.parentFile?.name.orEmpty(), file.name.substringBefore('_'), file.length())

    suspend fun upgradePhoneFiles() = withContext(Dispatchers.IO) {
        root.walkTopDown().filter { it.isFile && it.name.startsWith("phone_") && it.extension == "csv" }.forEach { file ->
            val stream = PhoneStream.entries.firstOrNull { file.name.startsWith("phone_${it.id}_") } ?: return@forEach
            runCatching { stream.upgradeIfNeeded(file, File(root.parentFile, "LegacyPhoneData/${file.parentFile?.name}")) }
                .onFailure { android.util.Log.w("WearableAI", "Could not update ${file.name}", it) }
        }
        refresh()
    }

    fun hasCopy(deviceId: String, entry: PolarOfflineRecordingEntry): Boolean =
        destination(deviceId, entry).exists()

    /** Returns false if this precise sensor file was already downloaded; never deletes source. */
    suspend fun persist(deviceId: String, entry: PolarOfflineRecordingEntry, data: PolarOfflineRecordingData): Boolean =
        withContext(Dispatchers.IO) {
            val target = destination(deviceId, entry)
            if (target.exists()) return@withContext false
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".partial")
            try {
                FileOutputStream(temp).use { output ->
                    output.bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                        val stream = SensorStream.entries.first { it.type == entry.type }
                        writer.appendLine(stream.header)
                        when (data) {
                            is PolarOfflineRecordingData.PpgOfflineRecording -> {
                                for (sample in data.data.samples) {
                                    val c = sample.channelSamples
                                    if (c.size >= 4) writer.appendLine(sensorRow(sample.timeStamp, c[0], c[1], c[2], c[3]))
                                }
                            }
                            is PolarOfflineRecordingData.AccOfflineRecording -> {
                                for (s in data.data.samples) writer.appendLine(sensorRow(s.timeStamp, s.x, s.y, s.z))
                            }
                            is PolarOfflineRecordingData.GyroOfflineRecording -> {
                                for (s in data.data.samples) writer.appendLine(sensorRow(s.timeStamp, s.x, s.y, s.z))
                            }
                            is PolarOfflineRecordingData.MagOfflineRecording -> {
                                for (s in data.data.samples) writer.appendLine(sensorRow(s.timeStamp, s.x, s.y, s.z))
                            }
                            is PolarOfflineRecordingData.HrOfflineRecording -> {
                                val start = data.startTime.atZone(ZoneId.systemDefault()).toEpochSecond()
                                data.data.samples.forEachIndexed { offset, sample ->
                                    val unixNs = (start + offset) * 1_000_000_000L
                                    writer.appendLine(CsvCodec.sensorRow(unixNs - CsvCodec.POLAR_UNIX_OFFSET_NS,
                                        sample.hr, sample.rrsMs.joinToString("|"), sample.contactStatus))
                                }
                            }
                            else -> throw IllegalArgumentException("Offline recording type not yet implemented: ${entry.type}")
                        }
                    }
                }
                check(temp.renameTo(target)) { "Failed to finalize ${target.name}" }
            } catch (t: Throwable) {
                temp.delete()
                throw t
            }
            refresh()
            true
        }

    private fun sensorRow(timestamp: Long, vararg values: Any) =
        CsvCodec.sensorRow(CsvCodec.polarTimestamp(timestamp), *values)

    private fun destination(deviceId: String, entry: PolarOfflineRecordingEntry): File {
        val day = entry.date.toLocalDate().toString()
        val time = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US).format(entry.date)
        val hash = MessageDigest.getInstance("SHA-256")
            .digest((deviceId + ":" + entry.path).toByteArray(StandardCharsets.UTF_8))
            .take(6).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val stream = entry.type.name.lowercase(Locale.US).replace("magnetometer", "mag")
        return File(File(root, day), "${stream}_${time}_${hash}.csv")
    }
}
