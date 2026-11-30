package org.ucsfdigitalhealth.wearableai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class DailyCsvTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun customRangeSelectsDaysAndIncludesAllSessionsForThoseDays() {
        val early = source("acc_20261106_091500_a1.csv", SensorStream.ACC, "row-early")
        val later = source("acc_20261106_110000_b2.csv", SensorStream.ACC, "row-late")
        val hr = source("hr_20261106_110000_cd.csv", SensorStream.HR, "row-hr")
        val otherDay = source("acc_20261107_111000_ef.csv", SensorStream.ACC, "row-other")
        val sources = listOf(later, early, otherDay, hr)
        val range = DailyCsv.selectedDays(sources, LocalDateTime.parse("2026-11-06T10:00"), LocalDateTime.parse("2026-11-06T12:00"))
        val exports = DailyCsv.write(folder.root, sources, range, setOf(SensorStream.ACC))
        assertEquals(setOf(LocalDate.parse("2026-11-06")), range)
        assertEquals(listOf("acc_20261106.csv"), exports.map(File::getName))
        assertEquals("${SensorStream.ACC.header}\nrow-early\nrow-late\n", exports.single().readText())
        assertEquals(exports, DailyCsv.write(folder.root, sources, range, setOf(SensorStream.ACC)))
        assertEquals(listOf(SensorStream.ACC.header, "row-early", "row-late"), exports.single().readLines())
    }

    @Test fun emptyRecordingDoesNotCreateAnExport() {
        val empty = source("ppg_20261106_091500_a1.csv", SensorStream.PPG)
        val exports = DailyCsv.write(folder.root, listOf(empty), setOf(empty.start.toLocalDate()), setOf(SensorStream.PPG))
        assertTrue(exports.isEmpty())
    }

    @Test fun hrFormatUsesIosHeaderAndPreservesPpiValues() {
        val polar = CsvCodec.polarTimestamp(1_793_984_400_000_000_000L)
        assertEquals(847_299_600_000_000_000L, polar)
        assertEquals("Phone timestamp;sensor timestamp [ns];HR [bpm];PPI [ms];contact", SensorStream.HR.header)
        assertTrue(CsvCodec.sensorRow(polar, 72, "824|831", true).endsWith(";72;824|831;true"))
    }

    @Test fun upgradingLegacyPhoneMotionPreservesTheOriginal() {
        val file = folder.newFile("phone_motion_20261106.csv")
        val original = "${PhoneStream.MOTION.legacyHeader}\n1,accelerometer,9.80665,0,0,m/s2\n2,magnetometer,1,2,3,uT\n"
        file.writeText(original)
        val backup = File(folder.root, "legacy")
        PhoneStream.MOTION.upgradeIfNeeded(file, backup)
        assertEquals(listOf(PhoneStream.MOTION.header, "1,1.0,0.0,0.0,,,"), file.readLines())
        assertEquals(original, File(backup, file.name).readText())
        PhoneStream.MOTION.upgradeIfNeeded(file, backup)
        assertEquals(2, file.readLines().size)
    }

    private fun source(name: String, stream: SensorStream, vararg rows: String): DailyCsv.Source {
        val file = folder.newFile(name)
        file.writeText((listOf(stream.header) + rows).joinToString("\n", postfix = "\n"))
        return checkNotNull(DailyCsv.source(file))
    }
}
