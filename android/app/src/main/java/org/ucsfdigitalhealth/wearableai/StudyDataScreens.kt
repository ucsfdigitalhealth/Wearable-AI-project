package org.ucsfdigitalhealth.wearableai

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.roundToInt

@Composable
internal fun ExportScreen(
    store: RecordingStore,
    recordings: List<RecordingStore.ExportFile>,
    availableExports: List<RecordingStore.ExportFile>,
    save: (RecordingStore.ExportFile) -> Unit,
    share: (List<RecordingStore.ExportFile>) -> Unit,
    upload: () -> Unit
) {
    var streamIds by rememberSaveable { mutableStateOf(ArrayList(SensorStream.entries.map { it.id })) }
    var custom by rememberSaveable { mutableStateOf(false) }
    var fromText by rememberSaveable { mutableStateOf(LocalDateTime.now().minusDays(7).toString()) }
    var toText by rememberSaveable { mutableStateOf(LocalDateTime.now().toString()) }
    val from = LocalDateTime.parse(fromText)
    val to = LocalDateTime.parse(toText)
    val starts = remember(recordings) { recordings.mapNotNull(store::recordingStart).sorted() }
    val inRange = if (custom) starts.any { it >= from && it <= to } else starts.isNotEmpty()
    val rangeLabel = starts.takeIf { it.isNotEmpty() }?.let { "${it.first().format(dateTimeLabel)} – ${it.last().format(dateTimeLabel)}" }
    var exportPaths by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val exports = availableExports.filter { it.file.path in exportPaths }
    var message by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Group {
        SensorStream.entries.forEachIndexed { index, stream ->
            if (index > 0) DividerLine()
            CheckRow("${stream.title} (${stream.rate} Hz)", stream.id in streamIds) { enabled ->
                streamIds = ArrayList(if (enabled) streamIds + stream.id else streamIds - stream.id)
            }
        }
    }
    Group("Time Range") {
        ChoiceRow("Full recording", !custom, rangeLabel) { custom = false }
        DividerLine()
        ChoiceRow("Custom range", custom) { custom = true }
        if (custom) {
            DividerLine()
            DateTimeRow("From", from) { fromText = it.toString() }
            DividerLine()
            DateTimeRow("To", to) { toText = it.toString() }
        }
    }
    Group("File Format") { ChoiceRow("CSV (.csv)", true) {} }
    ActionButton(if (exporting) "Exporting…" else "Export to CSV", streamIds.isNotEmpty() && inRange && !exporting) {
        scope.launch {
            exporting = true
            message = null
            exportPaths = arrayListOf()
            try {
                val streams = SensorStream.entries.filter { it.id in streamIds }.toSet()
                val written = store.exportDaily(streams, from.takeIf { custom }, to.takeIf { custom })
                exportPaths = ArrayList(written.map { it.file.path })
                if (written.isEmpty()) message = "There are no samples for the selected streams."
                else share(written)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message = "Export failed: ${error.message}"
            } finally { exporting = false }
        }
    }
    Hint(message ?: if (inRange) "Files are saved on this phone. Use Share files to save a copy in Android Files or send them."
        else "No recordings in this range.")
    if (exports.isNotEmpty()) {
        val context = LocalContext.current
        Group("Exported (${exports.size} files)") {
            exports.forEachIndexed { i, item ->
                if (i > 0) DividerLine()
                DataRow("▤", item.file.name, Formatter.formatShortFileSize(context, item.bytes)) { save(item) }
            }
        }
        ActionButton("Share files") { share(exports) }
        ActionButton("Upload to Dropbox", action = upload)
    }
}

@Composable
private fun DateTimeRow(title: String, value: LocalDateTime, select: (LocalDateTime) -> Unit) {
    val context = LocalContext.current
    DataRow("▦", title, value.format(dateTimeLabel)) {
        DatePickerDialog(context, { _, year, month, day ->
            val date = LocalDate.of(year, month + 1, day)
            TimePickerDialog(context, { _, hour, minute -> select(date.atTime(hour, minute)) },
                value.hour, value.minute, android.text.format.DateFormat.is24HourFormat(context)).show()
        }, value.year, value.monthValue - 1, value.dayOfMonth).show()
    }
}

@Composable
private fun CheckRow(title: String, checked: Boolean, subtitle: String? = null, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 45.dp).clickable { toggle(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
        Column { Text(title, style = MaterialTheme.typography.bodyMedium); if (subtitle != null) Hint(subtitle) }
    }
}

@Composable
internal fun UploadScreen(cloud: DropboxCloud, files: List<RecordingStore.ExportFile>, participant: String, connect: () -> Unit,
    upload: (List<RecordingStore.ExportFile>, String) -> Unit) {
    val status by cloud.status.collectAsState()
    val uploading by cloud.uploading.collectAsState()
    var omitted by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val selected = files.filterNot { it.file.path in omitted }
    val context = LocalContext.current
    Group {
        Text("▣", color = StudyBlue, modifier = Modifier.align(Alignment.CenterHorizontally).padding(20.dp),
            style = MaterialTheme.typography.displaySmall)
    }
    Hint("Files go to /VeritySense_Study/$participant/<date>/ in Dropbox.")
    if (!cloud.isConfigured) Hint("This build needs the study’s Dropbox app key to connect.")
    else if (!cloud.isLinked) ActionButton("Connect Dropbox", action = connect)
    Hint(status)
    Group("Selected files (${selected.size})") {
        if (files.isEmpty()) Hint("Sync or export recordings to see files here.")
        val displayed = if (showAll) files else files.take(4)
        displayed.forEachIndexed { i, item ->
            if (i > 0) DividerLine()
            CheckRow(item.file.name, item.file.path !in omitted, Formatter.formatShortFileSize(context, item.bytes)) { checked ->
                omitted = ArrayList(if (checked) omitted - item.file.path else omitted + item.file.path)
            }
        }
        if (files.size > 4) TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "Show fewer files" else "Show older files (${files.size - 4})") }
    }
    ActionButton(if (uploading) "Uploading…" else "Upload to Dropbox",
        selected.isNotEmpty() && cloud.isLinked && participant.matches(Regex("[A-Za-z0-9_-]{1,40}")) && !uploading) {
        upload(selected, participant)
    }
}

@Composable
internal fun RecordingDetail(files: List<RecordingStore.ExportFile>, save: (RecordingStore.ExportFile) -> Unit,
    share: (List<RecordingStore.ExportFile>) -> Unit) {
    if (files.isEmpty()) { Hint("Recording is unavailable."); return }
    val context = LocalContext.current
    Group("Streams") {
        files.forEachIndexed { i, file ->
            if (i > 0) DividerLine()
            DataRow("▤", file.file.name, Formatter.formatShortFileSize(context, file.bytes)) { save(file) }
        }
    }
    files.forEach { item ->
        val values by produceState(emptyList<Float>(), item.file, item.bytes) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    item.file.useLines { rows -> rows.drop(1).take(300).mapNotNull { it.split(';').getOrNull(2)?.toFloatOrNull() }.toList() }
                }.getOrDefault(emptyList())
            }
        }
        val stream = SensorStream.entries.firstOrNull { it.id == item.stream }
        if (values.size > 1 && stream != null) Group(stream.title) { SignalChart(listOf(values), listOf(StudyBlue)) }
    }
    ActionButton("Share files") { share(files) }
}

@Composable
internal fun LiveScreen(polar: PolarController, connected: String?, recording: Boolean, ready: Boolean, busy: Boolean,
    streams: Set<SensorStream>) {
    val heart by polar.latestHr.collectAsState()
    val ppg by polar.ppg.collectAsState()
    val acc by polar.acc.collectAsState()
    DisposableEffect(connected, recording, busy) {
        if (connected != null && !recording && !busy) polar.startLive()
        onDispose { polar.stopLive() }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { Group { DataRow("♥", "Heart rate", heart?.let { "$it bpm" } ?: "—") } }
        Box(Modifier.weight(1f)) { Group { DataRow("↗", "Activity", "—") } }
    }
    Group {
        DataRow("●", if (recording) "Recording on sensor" else "Not recording")
        ActionButton(if (recording) "Stop recording" else "Record", ready && !busy) {
            if (recording) polar.stopOffline() else polar.startOffline(streams)
        }
    }
    Group("PPG (raw)") {
        if (ppg.size < 2) Hint(if (recording) "Live PPG is paused while the sensor records." else "Waiting for PPG samples.")
        else SignalChart(listOf(ppg), listOf(Color(0xFFFF4053)))
    }
    Group("Accelerometer (mG)") {
        if (acc.size < 2) Hint(if (recording) "Live accelerometer is paused while the sensor records." else "Waiting for accelerometer samples.")
        else SignalChart((0..2).map { axis -> acc.map { it[axis] } }, listOf(StudyBlue, Color(0xFF28B66E), Color(0xFFFF9740)))
    }
}

private data class DayHealth(val day: LocalDate, val heart: Int?, val steps: Long?)

@Composable
internal fun HealthSummary(screen: String, files: List<RecordingStore.ExportFile>) {
    val days by produceState(emptyList<DayHealth>(), files) {
        value = withContext(Dispatchers.IO) {
            files.filter { it.stream == "hr" || it.file.name.startsWith("phone_activity_") }.groupBy { it.day }.mapNotNull { (date, group) ->
                val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return@mapNotNull null
                val heart = group.firstOrNull { it.stream == "hr" }?.let { item -> runCatching {
                    var total = 0L
                    var count = 0
                    item.file.useLines { rows -> rows.drop(1).forEach { row ->
                        row.split(';').getOrNull(2)?.toIntOrNull()?.takeIf { it > 0 }?.let { total += it; count++ }
                    } }
                    if (count == 0) null else (total.toDouble() / count).roundToInt()
                }.getOrNull() }
                val steps = group.firstOrNull { it.file.name.startsWith("phone_activity_") }?.let { item -> runCatching {
                    item.file.useLines { rows -> rows.drop(1).mapNotNull { it.split(',').getOrNull(3)?.toLongOrNull() }.maxOrNull() }
                }.getOrNull() }
                DayHealth(day, heart, steps)
            }.sortedBy { it.day }
        }
    }
    val today = LocalDate.now()
    var range by rememberSaveable { mutableStateOf(if (screen == "Trends") "Week" else "Day") }
    val count = when (range) { "Month" -> 30; "Week" -> 7; else -> 1 }
    val period = days.filter { it.day in today.minusDays(count - 1L)..today }
    val previous = days.filter { it.day in today.minusDays(2L * count - 1)..today.minusDays(count.toLong()) }
    val recent = period.mapNotNull { it.heart }
    val earlier = previous.mapNotNull { it.heart }
    if (screen != "Home") {
        val periods = if (screen == "Trends") listOf("Week", "Month") else listOf("Day", "Week", "Month")
        Group {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                periods.forEach { period -> TextButton(onClick = { range = period }) {
                    Text(period, fontWeight = if (range == period) FontWeight.Bold else FontWeight.Normal)
                } }
            }
        }
    }
    val mean = recent.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    val prior = earlier.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    val recordedSteps = period.mapNotNull { it.steps }
    val meanSteps = recordedSteps.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
    val previousSteps = previous.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.average()
    val stepLabel = when {
        screen == "Home" && meanSteps != null -> "%,d recorded".format(meanSteps)
        screen == "Insights" && meanSteps != null && previousSteps != null && previousSteps > 0 -> {
            val percent = ((meanSteps / previousSteps - 1) * 100).roundToInt()
            when {
                percent > 0 -> "Recorded steps were $percent% higher per day."
                percent < 0 -> "Recorded steps were ${-percent}% lower per day."
                else -> "Recorded steps per day were unchanged."
            }
        }
        meanSteps != null -> "%,d recorded per day".format(meanSteps)
        else -> "No phone step data for this period."
    }
    val heart = when {
        screen == "Insights" && mean != null && prior != null -> when {
            mean == prior -> "Average was unchanged at $mean bpm."
            mean > prior -> "Average was ${mean - prior} bpm higher than the previous period."
            else -> "Average was ${prior - mean} bpm lower than the previous period."
        }
        mean != null -> "$mean bpm average"
        else -> "No synced heart-rate data for this period."
    }
    if (screen == "Trends") {
        Group("Steps") {
            Text(stepLabel, Modifier.padding(vertical = 9.dp), fontWeight = FontWeight.SemiBold)
            if (recordedSteps.isNotEmpty()) StepChart(recordedSteps, Color(0xFF28B66E))
        }
        Group("Heart rate") {
            Text(heart, Modifier.padding(vertical = 9.dp), fontWeight = FontWeight.SemiBold)
            if (recent.size > 1) SignalChart(listOf(recent.map(Int::toFloat)), listOf(Color(0xFFFF4053)))
        }
        Group("Sleep") { Hint("No summary available") }
        Group("Activity") { Hint("No active-minutes summary available") }
    } else Group {
        DataRow("↗", if (screen == "Home") "Steps" else "Activity", stepLabel)
        DividerLine()
        DataRow("♥", "Heart Rate", heart)
        DividerLine()
        DataRow("☾", "Sleep", "No summary available")
        DividerLine()
        DataRow("☀", "Stress (PPG)", "No summary available")
    }
}

@Composable
private fun StepChart(values: List<Long>, color: Color) {
    val max = values.max().coerceAtLeast(1L)
    Canvas(Modifier.fillMaxWidth().height(112.dp).padding(vertical = 8.dp)) {
        val slot = size.width / values.size
        values.forEachIndexed { index, value ->
            val height = size.height * value / max
            drawRect(color, Offset(slot * (index + .2f), size.height - height), androidx.compose.ui.geometry.Size(slot * .6f, height))
        }
    }
}

@Composable
private fun SignalChart(traces: List<List<Float>>, colors: List<Color>) {
    val values = traces.flatten().filter(Float::isFinite)
    if (values.isEmpty()) return
    val min = values.min()
    val span = (values.max() - min).coerceAtLeast(1f)
    Canvas(Modifier.fillMaxWidth().height(132.dp).padding(vertical = 8.dp)) {
        for (i in 0..4) {
            val y = size.height * i / 4
            drawLine(Color(0xFFE7E7ED), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        traces.forEachIndexed { i, trace ->
            val path = Path()
            var started = false
            trace.forEachIndexed { index, point ->
                if (point.isFinite()) {
                    val x = size.width * index / (trace.size - 1).coerceAtLeast(1)
                    val y = size.height * (.9f - .8f * (point - min) / span)
                    if (started) path.lineTo(x, y) else { path.moveTo(x, y); started = true }
                } else started = false
            }
            drawPath(path, colors[i], style = Stroke(1.4.dp.toPx()))
        }
    }
}
