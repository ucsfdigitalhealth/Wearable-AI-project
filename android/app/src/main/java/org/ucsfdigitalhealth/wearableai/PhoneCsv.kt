package org.ucsfdigitalhealth.wearableai

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class PhoneStream(val id: String, val header: String, val legacyHeader: String? = null) {
    GPS("gps", "timestamp_ns,lat,lon,altitude_m,h_accuracy_m,speed_mps,course_deg",
        "timestamp_ns,latitude,longitude,altitude_m,accuracy_m,speed_mps,bearing_deg"),
    MOTION("motion", "timestamp_ns,acc_x_g,acc_y_g,acc_z_g,gyro_x_rps,gyro_y_rps,gyro_z_rps",
        "timestamp_ns,sensor,x,y,z,units"),
    ACTIVITY("activity", "timestamp_ns,activity,confidence,steps_total", "timestamp_ns,step_counter_since_boot"),
    SCREEN("screen", "timestamp_ns,event");

    @Synchronized
    fun upgradeIfNeeded(file: File, legacyDirectory: File) {
        if (!file.isFile || file.length() == 0L) return
        val current = file.bufferedReader().use { it.readLine() }
        if (current == header) return
        check(current == legacyHeader) { "Unknown header in ${file.name}" }
        check(legacyDirectory.isDirectory || legacyDirectory.mkdirs()) { "Could not back up ${file.name}" }
        val backup = File(legacyDirectory, file.name)
        if (!backup.exists()) replaceFile(backup) { target -> file.copyTo(target, overwrite = true) }
        replaceFile(file) { target ->
            target.bufferedWriter().use { out ->
                out.appendLine(header)
                var firstCount: Long? = null
                file.useLines { lines ->
                    lines.drop(1).forEach { row ->
                        val values = row.split(',')
                        val converted = when (this) {
                            GPS -> row
                            MOTION -> if (values.size < 6) null else when (values[1]) {
                                "accelerometer" -> CsvCodec.phoneRow(values[0], *values.subList(2, 5).map { it.toDoubleOrNull()?.div(9.80665) }.toTypedArray(), null, null, null)
                                "gyroscope" -> CsvCodec.phoneRow(values[0], null, null, null, values[2], values[3], values[4])
                                else -> null
                            }
                            ACTIVITY -> {
                                val count = values.getOrNull(1)?.toLongOrNull()
                                if (firstCount == null) firstCount = count
                                count?.let { CsvCodec.phoneRow(values[0], "unknown", 0, (it - (firstCount ?: it)).coerceAtLeast(0L)) }
                            }
                            SCREEN -> row
                        }
                        if (converted != null) out.appendLine(converted)
                    }
                }
            }
        }
    }

    private fun replaceFile(target: File, write: (File) -> Unit) {
        val temp = File.createTempFile(target.name, ".partial", target.parentFile)
        try {
            write(temp)
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
    }
}
