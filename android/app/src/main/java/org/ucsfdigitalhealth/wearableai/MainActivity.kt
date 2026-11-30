package org.ucsfdigitalhealth.wearableai

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A runnable Android counterpart of ios/Views/...; no fake device or Dropbox uploads. */
class MainActivity : ComponentActivity() {
    private lateinit var store: RecordingStore
    private lateinit var polar: PolarController
    private val cloud = DropboxCloud()
    private var csvToSave: File? = null
    private var pendingBleAction: (() -> Unit)? = null
    private lateinit var preferences: SharedPreferences

    private val saveCsv = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val source = csvToSave
        csvToSave = null
        if (uri != null && source != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
                        ?: error("Could not open the selected destination")
                }
                Toast.makeText(this@MainActivity, "Saved " + source.name, Toast.LENGTH_SHORT).show()
            } catch (error: Exception) {
                Toast.makeText(this@MainActivity, "Export failed: " + error.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private val blePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pendingBleAction
        pendingBleAction = null
        if (hasBlePermissions()) {
            action?.invoke()
        } else {
            Toast.makeText(this, "Bluetooth permissions are needed to scan and connect", Toast.LENGTH_LONG).show()
        }
    }
    private val phonePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val hasLocation = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        if (hasLocation) startPhoneCollection()
        else Toast.makeText(this, "Location permission is required for foreground GPS collection", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        preferences = getSharedPreferences("study", MODE_PRIVATE)
        store = RecordingStore(applicationContext)
        polar = PolarController(applicationContext, store)
        lifecycleScope.launch { store.upgradePhoneFiles() }
        setContent {
            StudyApp(
                store = store, polar = polar, cloud = cloud, preferences = preferences,
                onScan = { ensureBlePermissions { polar.scan() } },
                onConnect = { id -> ensureBlePermissions { polar.connect(id) } },
                onSave = { item -> csvToSave = item.file; saveCsv.launch(item.file.name) },
                onShare = ::shareCsv,
                onConnectDropbox = { cloud.connect(this) },
                onUpload = { files, participant -> lifecycleScope.launch {
                    try { cloud.upload(files, participant) }
                    catch (error: CancellationException) { throw error }
                    catch (error: Exception) { cloud.report(error) }
                } },
                onStartPhone = ::requestPhoneCollection,
                onStopPhone = { stopService(Intent(this, PassiveCaptureService::class.java)); store.refresh() }
            )
        }
    }

    private fun shareCsv(files: List<RecordingStore.ExportFile>) {
        val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(this, "$packageName.exports", it.file) })
        if (uris.isEmpty()) return
        val intent = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/csv"
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share CSV files"))
    }

    override fun onResume() {
        super.onResume()
        cloud.onResumeAfterAuth()
        if (::store.isInitialized) store.refresh()
    }

    override fun onStart() {
        super.onStart()
        logPhoneAppState("app_foreground")
    }

    override fun onStop() {
        logPhoneAppState("app_background")
        super.onStop()
    }

    private fun logPhoneAppState(event: String) {
        if (!PassiveCaptureService.isRunning.value) return
        val intent = Intent(this, PassiveCaptureService::class.java)
            .setAction(PassiveCaptureService.APP_STATE).putExtra(PassiveCaptureService.EVENT, event)
        runCatching { startService(intent) }
    }
    override fun onDestroy() {
        if (::polar.isInitialized) polar.close()
        super.onDestroy()
    }

    private fun ensureBlePermissions(onGranted: () -> Unit) {
        if (hasBlePermissions()) {
            onGranted()
        } else if (pendingBleAction == null) {
            pendingBleAction = onGranted
            blePermissions.launch(requiredBlePermissions)
        }
    }

    private val requiredBlePermissions = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

    private fun hasBlePermissions() = requiredBlePermissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPhoneCollection() {
        val required = arrayOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ACTIVITY_RECOGNITION
        )
        val granted = required.take(2).any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) phonePermissions.launch(required)
        else {
            val extras = required.drop(2).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (extras.isNotEmpty()) phonePermissions.launch(extras.toTypedArray())
            else startPhoneCollection()
        }
    }

    private fun startPhoneCollection() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, PassiveCaptureService::class.java).setAction(PassiveCaptureService.START))
        } catch (error: Exception) {
            Toast.makeText(this, "Could not start passive data collection: " + error.message, Toast.LENGTH_LONG).show()
        }
    }
}
