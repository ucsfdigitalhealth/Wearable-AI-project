package org.ucsfdigitalhealth.wearableai

import com.polar.sdk.api.PolarBleApi.PolarDeviceDataType
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class SensorStream(val id: String, val title: String, val rate: Int, val type: PolarDeviceDataType, columns: String) {
    PPG("ppg", "PPG", 55, PolarDeviceDataType.PPG, "channel 0;channel 1;channel 2;ambient"),
    ACC("acc", "Accelerometer", 52, PolarDeviceDataType.ACC, "X [mg];Y [mg];Z [mg]"),
    GYRO("gyro", "Gyroscope", 52, PolarDeviceDataType.GYRO, "X [dps];Y [dps];Z [dps]"),
    MAG("mag", "Magnetometer", 50, PolarDeviceDataType.MAGNETOMETER, "X [gauss];Y [gauss];Z [gauss]"),
    HR("hr", "HR & PPI", 1, PolarDeviceDataType.HR, "HR [bpm];PPI [ms];contact");

    val header = "Phone timestamp;sensor timestamp [ns];$columns"
}

internal object DailyCsv {
    private val recordingTime = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss", Locale.ROOT)
    private val sourceName = Regex("(ppg|acc|gyro|mag|hr)_(\\d{8}_\\d{6})_[0-9a-f]+\\.csv")

    data class Source(val file: File, val start: LocalDateTime, val stream: SensorStream)

    fun source(file: File): Source? {
        val match = sourceName.matchEntire(file.name) ?: return null
        val (stream, timestamp) = match.destructured
        val start = runCatching { LocalDateTime.parse(timestamp, recordingTime) }.getOrNull() ?: return null
        return Source(file, start, SensorStream.entries.first { it.id == stream })
    }

    fun selectedDays(sources: List<Source>, from: LocalDateTime?, to: LocalDateTime?): Set<LocalDate> =
        sources.asSequence().map { it.start }
            .filter { (from == null || it >= from) && (to == null || it <= to) }
            .map { it.toLocalDate() }.toSet()

    fun write(root: File, sources: List<Source>, days: Set<LocalDate>, streams: Set<SensorStream>): List<File> {
        val groups = sources.filter { it.start.toLocalDate() in days && it.stream in streams }
            .groupBy { it.start.toLocalDate() to it.stream }
        return groups.entries.sortedWith(compareByDescending<Map.Entry<Pair<LocalDate, SensorStream>, List<Source>>> { it.key.first }
            .thenByDescending { it.key.second.id }).mapNotNull { (key, entries) ->
            val (day, stream) = key
            val folder = File(root, day.toString())
            check(folder.isDirectory || folder.mkdirs()) { "Could not create ${folder.name}" }
            val target = File(folder, "${stream.id}_${day.format(DateTimeFormatter.BASIC_ISO_DATE)}.csv")
            val temp = File.createTempFile(target.name, ".partial", folder)
            try {
                var hasRows = false
                temp.bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write("${stream.header}\n")
                    for (source in entries.sortedWith(compareBy<Source> { it.start }.thenBy { it.file.name })) {
                        source.file.bufferedReader(Charsets.UTF_8).use { reader ->
                            check(reader.readLine() == stream.header) { "Unexpected CSV header in ${source.file.name}" }
                            reader.forEachLine { row ->
                                writer.write(row)
                                writer.write("\n")
                                hasRows = true
                            }
                        }
                    }
                }
                if (hasRows) {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    target
                } else null
            } finally {
                temp.delete()
            }
        }
    }
}
