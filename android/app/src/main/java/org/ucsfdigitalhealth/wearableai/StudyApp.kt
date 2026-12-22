package org.ucsfdigitalhealth.wearableai

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal val StudyBlue = Color(0xFF1769E9)
private val Paper = Color(0xFFF0F0F6)
private val Ink = Color(0xFF191922)
private val TabItems = listOf("Home" to "⌂", "Trends" to "▥", "Insights" to "✦", "More" to "•••")
internal val dateTimeLabel: DateTimeFormatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

@Composable
internal fun StudyApp(
    store: RecordingStore,
    polar: PolarController,
    cloud: DropboxCloud,
    preferences: SharedPreferences,
    onScan: () -> Unit,
    onConnect: (String) -> Unit,
    onSave: (RecordingStore.ExportFile) -> Unit,
    onShare: (List<RecordingStore.ExportFile>) -> Unit,
    onConnectDropbox: () -> Unit,
    onUpload: (List<RecordingStore.ExportFile>, String) -> Unit,
    onStartPhone: () -> Unit,
    onStopPhone: () -> Unit
) {
    val files by store.files.collectAsState()
    val connected by polar.connected.collectAsState()
    val ready by polar.ready.collectAsState()
    val recording by polar.recording.collectAsState()
    val status by polar.status.collectAsState()
    val sync by polar.syncState.collectAsState()
    val busy by polar.busy.collectAsState()
    val battery by polar.battery.collectAsState()
    val firmware by polar.firmware.collectAsState()
    val devices by polar.devices.collectAsState()
    val phoneRunning by PassiveCaptureService.isRunning.collectAsState()
    val recordings = remember(files) { files.filter(store::isRecording).sortedByDescending(store::recordingStart) }
    val exports = remember(files, recordings) { files - recordings.toSet() }
    var tab by rememberSaveable { mutableStateOf("Home") }
    var route by rememberSaveable { mutableStateOf("") }
    var uploadBack by rememberSaveable { mutableStateOf("") }
    var detailStart by rememberSaveable { mutableStateOf("") }
    var onboarding by rememberSaveable { mutableStateOf(!preferences.getBoolean("onboarded", false)) }
    var participant by rememberSaveable { mutableStateOf(preferences.getString("participant", "P001") ?: "P001") }
    var study by rememberSaveable { mutableStateOf(preferences.getString("study", "RAPHE Study") ?: "RAPHE Study") }
    var streams by remember { mutableStateOf(SensorStream.entries.filter {
        it.id in preferences.getStringSet("streams", setOf("ppg", "acc")).orEmpty()
    }.toSet()) }
    var continuous by rememberSaveable { mutableStateOf(preferences.getBoolean("continuous", true)) }
    val screenState = rememberSaveableStateHolder()
    val goBack = {
        route = when (route) {
            "Recording" -> "Recordings"
            "Upload to Dropbox" -> uploadBack
            else -> ""
        }
    }
    fun open(name: String) { tab = "More"; route = name }
    fun openUpload() { uploadBack = route; open("Upload to Dropbox") }
    fun finishOnboarding() {
        preferences.edit().putBoolean("onboarded", true).apply()
        onboarding = false
        tab = "Home"
        route = ""
    }
    fun saveRecordingSettings(next: Set<SensorStream>, mode: Boolean) {
        streams = next; continuous = mode
        preferences.edit().putStringSet("streams", next.map { it.id }.toSet()).putBoolean("continuous", mode).apply()
    }
    BackHandler(enabled = !onboarding && route.isNotEmpty(), onBack = goBack)

    MaterialTheme(colorScheme = lightColorScheme(primary = StudyBlue, background = Paper, surface = Color.White,
        onSurface = Ink, onBackground = Ink, surfaceVariant = Color(0xFFE9E9EF))) {
        if (onboarding) {
            Onboarding(study, ::finishOnboarding, deviceStep = {
                Group {
                    DataRow("◉", "Polar Verity Sense", if (connected != null) "Connected · $connected" else status)
                    if (connected == null) {
                        ActionButton("Scan for devices", !busy, onScan)
                        devices.forEach { device ->
                            DividerLine()
                            DataRow("◉", device.name, "${device.id} · ${device.rssi} dBm") { onConnect(device.id) }
                        }
                    }
                }
            }, settingsStep = { RecordingSettings(streams, continuous, saveImmediately = true, save = ::saveRecordingSettings) })
        } else {
            val title = when {
                route == "Device" && connected != null -> "Device Connected"
                route == "Export to CSV" -> "Export Data"
                route.isNotEmpty() -> route
                tab == "Home" -> "Today"
                else -> tab
            }
            Scaffold(
                containerColor = Paper,
                topBar = { StudyBar(title, route.isNotEmpty(), when (route) {
                    "Recording" -> "Recordings"
                    "Upload to Dropbox" -> when (uploadBack) { "Export to CSV" -> "Export"; "Sync Recordings" -> "Sync"; else -> "More" }
                    else -> "More"
                }, goBack) },
                bottomBar = {
                    NavigationBar(containerColor = Paper, tonalElevation = 0.dp) {
                        TabItems.forEach { (label, glyph) ->
                            NavigationBarItem(selected = tab == label, onClick = { tab = label; route = "" },
                                icon = { Text(glyph, fontSize = 22.sp, fontWeight = FontWeight.Bold) },
                                label = { Text(label, fontSize = 11.sp) },
                                colors = NavigationBarItemDefaults.colors(indicatorColor = Color.Transparent,
                                    selectedIconColor = StudyBlue, selectedTextColor = StudyBlue,
                                    unselectedIconColor = Color(0xFF82828C), unselectedTextColor = Color(0xFF73737F)))
                        }
                    }
                }
            ) { padding ->
                screenState.SaveableStateProvider("$tab:$route") {
                    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        when (route) {
                            "Device" -> {
                                Group {
                                    DataRow("◉", "Polar Verity Sense", if (connected != null) listOfNotNull(connected, battery?.let { "$it% battery" }).joinToString(" · ") else status)
                                    if (connected != null) ActionButton("Sync Recordings", ready && !busy) { open("Sync Recordings") }
                                    else ActionButton("Scan for devices", !busy, onScan)
                                    if (connected == null) devices.forEach { device ->
                                        DividerLine()
                                        DataRow("◉", device.name, "${device.id} · ${device.rssi} dBm") { onConnect(device.id) }
                                    }
                                }
                                if (connected != null) {
                                    Group {
                                        DataRow("⚙", "Recording Configuration", action = { open("Recording Settings") })
                                        DividerLine()
                                        DataRow("▰", "Battery Status", battery?.let { "$it%" })
                                        DividerLine()
                                        DataRow("▦", "Firmware Version", firmware ?: "Unavailable")
                                    }
                                    Group {
                                        Text(status, style = MaterialTheme.typography.bodySmall)
                                        ActionButton(if (recording) "Stop recording" else "Start recording", ready && !busy) {
                                            if (recording) polar.stopOffline() else polar.startOffline(streams)
                                        }
                                        Hint("Record for at least 10 minutes before syncing so the sensor has time to start saving. Syncing stops the recording.")
                                        TextButton(onClick = polar::disconnect, enabled = !busy) { Text("Disconnect", color = MaterialTheme.colorScheme.error) }
                                    }
                                }
                            }
                            "Recording Settings" -> RecordingSettings(streams, continuous, save = ::saveRecordingSettings)
                            "Sync Recordings" -> SyncScreen(sync, ready, busy, polar::sync, ::openUpload)
                            "Export to CSV" -> ExportScreen(store, recordings, exports, onSave, onShare, ::openUpload)
                            "Upload to Dropbox" -> UploadScreen(cloud, exports, participant, onConnectDropbox, onUpload)
                            "Recordings" -> {
                                if (recordings.isEmpty()) Hint("No recordings yet. Sync from the Verity Sense to see them here.")
                                else Group {
                                    recordings.groupBy(store::recordingStart).entries.forEachIndexed { index, (start, group) ->
                                        if (index > 0) DividerLine()
                                        DataRow("▤", start?.format(dateTimeLabel) ?: group.first().day,
                                            group.map { it.stream.uppercase() }.distinct().joinToString(" · ")) {
                                            detailStart = start.toString(); route = "Recording"
                                        }
                                    }
                                }
                            }
                            "Recording" -> {
                                val group = recordings.filter { store.recordingStart(it).toString() == detailStart }
                                RecordingDetail(group, onSave, onShare)
                            }
                            "Live Data" -> LiveScreen(polar, connected, recording, ready, busy, streams)
                            "Phone Data" -> {
                                Group {
                                    ToggleRow("Collect phone data", phoneRunning) { if (it) onStartPhone() else onStopPhone() }
                                    DividerLine()
                                    DataRow("◌", "Status", if (phoneRunning) "Collecting" else "Off")
                                }
                                Hint("Android shows a notification while phone data collection is active.")
                                Group("Data collected") {
                                    listOf("Location (GPS)", "Phone accelerometer & gyroscope", "Activity & steps", "Screen & app state").forEachIndexed { i, label ->
                                        if (i > 0) DividerLine()
                                        DataRow(listOf("➤", "∿", "↗", "▯")[i], label)
                                    }
                                }
                            }
                            "Study & Settings" -> {
                                Group("Study") {
                                    OutlinedTextField(study, { study = it; preferences.edit().putString("study", it).apply() }, label = { Text("Study name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                    OutlinedTextField(participant, { participant = it; preferences.edit().putString("participant", it).apply() }, label = { Text("Participant ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                }
                                Group("Data source") { DataRow("◉", "Source", "Polar Verity Sense") }
                                Group("Stored data") {
                                    DataRow("▤", "Recordings", recordings.map(store::recordingStart).distinct().size.toString())
                                    DividerLine()
                                    DataRow("▧", "CSV files", exports.size.toString())
                                }
                                Group { DataRow("↻", "Show onboarding again") { route = ""; onboarding = true } }
                            }
                            else -> when (tab) {
                                "More" -> MoreScreen(::open)
                                "Home" -> {
                                    Group {
                                        DataRow("◉", "Polar Verity Sense", if (connected == null) "Disconnected" else battery?.let { "$it% battery" } ?: "Connected") { open("Device") }
                                        DividerLine()
                                        DataRow("↻", if (connected == null) "Connect to your sensor" else "Sync Recordings") { open(if (connected == null) "Device" else "Sync Recordings") }
                                    }
                                    HealthSummary("Home", exports)
                                }
                                else -> HealthSummary(tab, exports)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyBar(title: String, nested: Boolean, backLabel: String, onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().background(Paper).statusBarsPadding().height(52.dp)) {
        if (nested) TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) { Text("‹ $backLabel") }
        Text(title, Modifier.align(Alignment.Center).padding(horizontal = 90.dp), fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
internal fun Group(title: String? = null, body: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (title != null) Text(title.uppercase(), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(12.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), content = body)
        }
    }
}

@Composable
internal fun DataRow(icon: String, title: String, subtitle: String? = null, action: (() -> Unit)? = null) {
    val click = if (action != null) Modifier.clickable(onClick = action) else Modifier
    Row(Modifier.fillMaxWidth().then(click).heightIn(min = 47.dp).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(icon, color = StudyBlue, fontSize = 20.sp, modifier = Modifier.width(25.dp), textAlign = TextAlign.Center)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) Hint(subtitle)
        }
        if (action != null) Text("›", color = Color(0xFF73737F), fontSize = 20.sp)
    }
}

@Composable
internal fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.bodyMedium); if (subtitle != null) Hint(subtitle) }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable internal fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = Color(0xFF686875))
@Composable internal fun DividerLine() = HorizontalDivider(color = Color(0xFFE7E7ED))

@Composable
internal fun ActionButton(title: String, enabled: Boolean = true, action: () -> Unit) {
    Button(onClick = action, enabled = enabled, shape = RoundedCornerShape(9.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp).heightIn(min = 46.dp)) { Text(title) }
}

@Composable
private fun MoreScreen(open: (String) -> Unit) {
    val groups = listOf(
        "Device" to listOf("◉" to "Device", "∿" to "Recording Settings", "↻" to "Sync Recordings"),
        "Data" to listOf("▤" to "Recordings", "▦" to "Export to CSV", "⇧" to "Upload to Dropbox", "➤" to "Phone Data"),
        "Developer" to listOf("∿" to "Live Data")
    )
    for ((title, links) in groups) Group(title) {
        links.forEachIndexed { index, (icon, name) ->
            if (index > 0) DividerLine()
            DataRow(icon, if (name == "Phone Data") "Phone Data (GPS, motion)" else name) { open(name) }
        }
    }
    Group { DataRow("⚙", "Study & Settings") { open("Study & Settings") } }
}

@Composable
private fun Onboarding(study: String, finish: () -> Unit, deviceStep: @Composable () -> Unit, settingsStep: @Composable () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("Welcome!", "Wear the sensor", "Connect your device", "Recording settings")
    val instructions = listOf("Wear your Polar Verity Sense on your upper arm as shown.",
        "Wrap the strap snugly around your upper arm with the sensor against your skin.",
        "Turn on your Polar Verity Sense and allow Bluetooth access when prompted.",
        "Choose the streams to record before you start a session.")
    Column(Modifier.fillMaxSize().background(Paper).statusBarsPadding().navigationBarsPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { page-- }, enabled = page > 0) { Text("‹ Back") }
            Text(study, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { if (page == titles.lastIndex) finish() else page++ }) { Text("Next ›") }
        }
        if (page < 2) {
            Spacer(Modifier.weight(1f))
            Canvas(Modifier.size(154.dp)) {
                drawCircle(StudyBlue.copy(alpha = 0.12f))
                drawRoundRect(Color(0xFFEFC5A2), Offset(size.width * .31f, size.height * .05f),
                    Size(size.width * .38f, size.height * .9f), CornerRadius(size.width * .23f))
                drawRoundRect(Color(0xFF25252B), Offset(size.width * .29f, size.height * .43f),
                    Size(size.width * .42f, size.height * .14f), CornerRadius(size.width * .035f))
                drawCircle(Color(0xFF101018), size.width * .13f)
                drawCircle(Color(0xFF777782), size.width * .077f, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
            Spacer(Modifier.height(24.dp))
            Text(titles[page], fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Text(instructions[page], textAlign = TextAlign.Center, color = Color(0xFF686875))
            Spacer(Modifier.weight(1f))
        } else {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(titles[page], fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Hint(instructions[page])
                if (page == 2) deviceStep() else settingsStep()
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            titles.indices.forEach { index ->
                Box(Modifier.size(7.dp).background(if (page == index) StudyBlue else Color(0xFFCACAD5), RoundedCornerShape(100)))
            }
        }
        ActionButton(if (page == titles.lastIndex) "Get started" else "Next") { if (page == titles.lastIndex) finish() else page++ }
    }
}

@Composable
private fun RecordingSettings(initial: Set<SensorStream>, initialMode: Boolean, saveImmediately: Boolean = false,
    save: (Set<SensorStream>, Boolean) -> Unit) {
    var selected by remember(initial) { mutableStateOf(initial) }
    var continuous by remember(initialMode) { mutableStateOf(initialMode) }
    var saved by rememberSaveable { mutableStateOf(false) }
    fun change(next: Set<SensorStream>, mode: Boolean) {
        selected = next; continuous = mode; saved = false
        if (saveImmediately) save(next, mode)
    }
    Group("Sensors") {
        SensorStream.entries.filterNot { it == SensorStream.HR }.forEachIndexed { i, stream ->
            if (i > 0) DividerLine()
            ToggleRow("Record ${stream.title}", stream in selected, "${stream.rate} Hz") {
                change(if (it) selected + stream else selected - stream, continuous)
            }
        }
    }
    Hint("Heart rate and PPI are included when the sensor supports them.")
    Group("Recording Mode") {
        ChoiceRow("Continuous", continuous) { change(selected, true) }
        DividerLine()
        ChoiceRow("Scheduled (e.g., daytime only)", !continuous) { change(selected, false) }
    }
    if (!continuous) Hint("Scheduled mode is stored as a preference. Start recording from the Device screen.")
    if (!saveImmediately) ActionButton(if (saved) "Settings saved" else "Save Settings", selected != initial || continuous != initialMode) {
        save(selected, continuous); saved = true
    }
}

@Composable
internal fun ChoiceRow(title: String, selected: Boolean, subtitle: String? = null, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(onClick = action), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 12.dp))
        Column { Text(title, style = MaterialTheme.typography.bodyMedium); if (subtitle != null) Hint(subtitle) }
    }
}

@Composable
private fun SyncScreen(sync: PolarController.SyncState, ready: Boolean, busy: Boolean, start: () -> Unit, upload: () -> Unit) {
    Group {
        Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(144.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(progress = { sync.progress }, modifier = Modifier.fillMaxSize(), color = StudyBlue,
                    trackColor = StudyBlue.copy(alpha = .16f), strokeWidth = 10.dp)
                Text("${(sync.progress * 100).toInt()}%", fontSize = 31.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(12.dp))
            Hint(sync.message.ifEmpty { if (ready) "Ready to sync recordings" else "Connect to the Verity Sense first." })
        }
    }
    Group {
        PolarController.SyncStep.entries.forEachIndexed { i, item ->
            if (i > 0) DividerLine()
            val checked = sync.step?.let { it.ordinal > i || it == PolarController.SyncStep.COMPLETE } ?: false
            DataRow(if (checked) "✓" else if (sync.step == item) "◉" else "○", item.title)
        }
    }
    if (sync.step == PolarController.SyncStep.COMPLETE) {
        ActionButton("Upload to Dropbox", action = upload)
        TextButton(onClick = start, enabled = ready && !busy) { Text("Sync again") }
    } else ActionButton(if (busy) "Syncing…" else "Sync Recordings", ready && !busy, start)
}
