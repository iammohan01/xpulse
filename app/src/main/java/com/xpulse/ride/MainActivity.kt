package com.xpulse.ride

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.xpulse.ride.ui.App
import com.xpulse.ride.ui.Host
import com.xpulse.ride.ui.UiNav

class MainActivity : ComponentActivity() {

    private lateinit var scanner: Scanner
    private val missing = mutableStateOf<List<String>>(emptyList())

    /**
     * Screens inside the app (Settings, Dev) live outside the system back
     * stack, so the platform would otherwise finish the activity when they
     * are open. Intercept back and let the UI close its screen first.
     */
    private val onBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            UiNav.back()
        }
    }

    private val askFor = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refresh()
        resumeWork()
    }

    private val askBluetooth = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshBluetooth()
        resumeWork()
    }

    /** Shares the current render-report batch: its photos + a summary text. */
    private fun shareRenderReports() {
        val dir = java.io.File(filesDir, "reports")
        val observations = Ride.renderObservations.value
        // Only photos referenced by the current batch: an earlier sweep's
        // leftovers in the directory must not leak into this share.
        val photos = observations.mapNotNull { o ->
            o.photo?.let { java.io.File(dir, it).takeIf(java.io.File::exists) }
        }
        if (photos.isEmpty() && observations.isEmpty()) {
            Ride.note("Cluster report", "no observations captured yet")
            return
        }
        // Filenames are seq-token-name.jpg, so the mapping photo ↔ maneuver
        // survives even outside the summary text.
        val text = buildString {
            appendLine("Xpulse cluster render report · ${observations.size} token${if (observations.size == 1) "" else "s"}, ${photos.size} photo${if (photos.size == 1) "" else "s"}")
            appendLine()
            observations.forEach { o ->
                appendLine("${o.photo ?: "no-photo"} · ${o.token} (${o.label}) → ${o.saw.ifBlank { "photo only" }}")
                o.frameHex?.let { appendLine("    frame: $it") }
            }
        }
        runCatching {
            val uris = ArrayList(photos.map {
                FileProvider.getUriForFile(this, "$packageName.logfile", it)
            })
            val share = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                putExtra(Intent.EXTRA_TEXT, text)
                putExtra(Intent.EXTRA_SUBJECT, "Xpulse cluster render report")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, "Share cluster report"))
        }
    }

    private val bluetoothWatcher = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshBluetooth()
            if (Ride.bluetoothOn.value) resumeWork()
            else {
                scanner.stop()
                Ride.scanning.value = false
            }
        }
    }

    private val host = object : Host {

        override fun link(device: Found) {
            setScanning(false)
            Ride.wanted.value = true
            Ride.remember(this@MainActivity, device)
            LinkService.start(this@MainActivity, device.mac)
        }

        override fun reconnect() {
            Ride.wanted.value = true
            Ride.console.value?.let { LinkService.start(this@MainActivity, it.mac) }
        }

        override fun disconnect() {
            Ride.wanted.value = false
            LinkService.stop(this@MainActivity)
        }

        override fun cancelConnecting() {
            // Dropping the link intent stops the in-flight attempt.
            Ride.wanted.value = false
            LinkService.stop(this@MainActivity)
        }

        override fun forget() {
            Ride.wanted.value = true
            LinkService.stop(this@MainActivity)
            Ride.console.value?.mac?.let { dropBond(it) }
            Ride.forget(this@MainActivity)
            setScanning(true)
        }

        override fun enableBluetooth() {
            askBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }

        override fun setMirror(mirror: Mirror) = Ride.saveMirror(this@MainActivity, mirror)

        override fun setScanning(on: Boolean) = this@MainActivity.setScanning(on)

        override fun openNotificationAccess() {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        override fun setMapsNavigation(enabled: Boolean) {
            Ride.saveMapsNavigation(this@MainActivity, enabled)
            if (enabled) {
                Ride.mapsNavigation.value?.let { Ride.hooks?.mapsNavigation(it) }
            }
        }

        override fun requestContactsAccess() {
            askFor.launch(arrayOf(Manifest.permission.READ_CONTACTS))
        }

        override fun requestLocationAccess() {
            askFor.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
        }

        override fun setBikeName(name: String) = Ride.saveBikeName(this@MainActivity, name)

        override fun setAccent(accent: com.xpulse.ride.ui.Accent) {
            Ride.saveAccent(this@MainActivity, accent)
            switchLauncherIcon(accent)
        }

        override fun setDevView(enabled: Boolean) = Ride.saveDevView(this@MainActivity, enabled)

        override fun startTrip() {
            if (!Ride.locationAccess.value) {
                requestLocationAccess()
                return
            }
            Ride.startTrip(this@MainActivity)
        }

        override fun stopTrip() = Ride.stopTrip()

        override fun shareLog() {
            val files = Ride.logFiles().filter { it.exists() }
            if (files.isEmpty()) {
                Ride.note("No log", "nothing recorded yet")
                return
            }
            // logFiles() includes the unique-frame archive (it lives in the
            // same directory), so the share bundle carries it automatically.
            runCatching {
                val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                // Merge current + rotated logs into one timestamped export.
                val combined = java.io.File(cacheDir, "xpulse-log-$stamp.txt")
                combined.bufferedWriter().use { out ->
                    files.sortedBy { it.lastModified() }.forEach { f ->
                        out.appendLine("===== ${f.name} =====")
                        f.forEachLine { out.appendLine(it) }
                        out.appendLine()
                    }
                }
                val uri = FileProvider.getUriForFile(
                    this@MainActivity, "$packageName.logfile", combined,
                )
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Xpulse log $stamp")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Share log"))
            }
        }

        override fun shareTripGpx(fileName: String) {
            val gpx = Ride.tripGpxFile(fileName) ?: run {
                Ride.note("No trip GPX", fileName)
                return
            }
            runCatching {
                val uri = FileProvider.getUriForFile(
                    this@MainActivity, "$packageName.logfile", gpx,
                )
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "application/gpx+xml"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Xpulse trip GPX")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Share trip GPX"))
            }
        }

        override fun openTripGpx(fileName: String) {
            val gpx = Ride.tripGpxFile(fileName) ?: run {
                Ride.note("No trip GPX", fileName)
                return
            }
            runCatching {
                val uri = FileProvider.getUriForFile(
                    this@MainActivity, "$packageName.logfile", gpx,
                )
                // ACTION_VIEW with a broad XML fallback: most GPX-capable map
                // apps register for gpx+xml, but some only claim generic XML.
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/gpx+xml")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val targets = packageManager.queryIntentActivities(view, 0)
                if (targets.isEmpty()) {
                    view.setDataAndType(uri, "text/xml")
                }
                startActivity(Intent.createChooser(view, "Open trip"))
            }.onFailure {
                Ride.note("No GPX viewer", "install a maps app that reads GPX (OsmAnd, GPX Viewer, …)")
            }
        }

        override fun simulateNavigation(direction: String, label: String) {
            val fields = Protocol.NavigationFields(
                direction = direction,
                distance = "00300",
                unit = "1",
                etaHour = "01",
                meridian = "P",
                etaMinute = "02",
                demeridian = "M",
                roundabout = if (direction in setOf("N", "T", "U")) "03" else "00",
                gpsLost = "0",
                remainingDistance = "005.2",
                remainingUnit = "k",
                remainingTime = "~~~~",
                nextDirection = "~",
                secondRoundabout = "04",
                roadName = "TEST ROAD",
            )
            val update = MapsNavigation(
                instruction = label,
                notificationText = "simulated from developer menu",
                fields = fields,
                etaAvailable = true,
                parseNote = "mock maneuver",
            )
            Ride.mapsNavigation.value = update
            Ride.hooks?.mapsNavigation(update)
                ?: Ride.note("Simulated nav", "link service unavailable; frame not sent")
        }

        override fun requestCameraAccess() {
            askFor.launch(arrayOf(Manifest.permission.CAMERA))
        }

        override fun shareRenderReports() = this@MainActivity.shareRenderReports()

        override fun scanForTcu() {
            Ride.note("TCU scan", "20 s scan for the Hero Connect service; ignition must be on")
            val seen = mutableSetOf<String>()
            // Any advertisement carrying the TCU service UUID settles the
            // question; a blank result after 20 s means no TCU is shouting.
            val started = scanner.start(
                onFound = { device ->
                    if (seen.add(device.mac)) {
                        val services = scanner.lastServices(device.mac)
                        val tcu = services.any {
                            it.toString().startsWith("0010676e", ignoreCase = true)
                        }
                        if (tcu) {
                            Ride.note("TCU FOUND", "${device.name} · ${device.mac}")
                        } else if (services.isNotEmpty()) {
                            Ride.note(
                                "Device seen",
                                "${device.name} · ${device.mac} · services=${services.joinToString { it.toString().take(8) }}",
                            )
                        }
                    }
                },
                onFailed = { reason -> Ride.note("TCU scan failed", reason) },
            )
            Ride.note("TCU scan running", "started=$started")
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                scanner.stop()
                Ride.scanning.value = false
                Ride.note(
                    "TCU scan done",
                    "${seen.size} device(s) heard; ${if (seen.isEmpty()) "nothing at all — is ignition on?" else "no TCU service among them"}",
                )
            }, 20_000L)
        }

        override fun askPermissions() = askFor.launch(required())

        override fun openAppSettings() {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                )
            )
        }

        override fun missingPermissions(): List<String> = missing.value
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scanner = Scanner(this)
        Ride.load(this)
        switchLauncherIcon(Ride.accent.value)
        refreshNotificationAccess()
        refresh()
        refreshBluetooth()
        onBackPressedDispatcher.addCallback(this, onBack)
        setContent { App(host) }
    }

    override fun onStart() {
        super.onStart()
        UiNav.onBackConsumed = { onBack.isEnabled = it }
    }

    override fun onStop() {
        super.onStop()
        UiNav.onBackConsumed = null
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            bluetoothWatcher,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        refresh()
        refreshNotificationAccess()
        refreshBluetooth()
        resumeWork()
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(bluetoothWatcher) }
        scanner.stop()
        Ride.scanning.value = false
    }

    /**
     * Swaps the launcher icon to match the chosen accent. Only one alias is
     * ever enabled; the old one is disabled after the new one so the launcher
     * never loses its entry point. DONT_KILL_APP keeps the current task alive
     * while the launcher redraws.
     */
    private fun switchLauncherIcon(choice: com.xpulse.ride.ui.Accent) {
        val pm = packageManager
        com.xpulse.ride.ui.Accent.entries.forEach { entry ->
            val component = ComponentName(this, entry.alias)
            val state = if (entry == choice) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            pm.setComponentEnabledSetting(
                component,
                state,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    /**
     * Drops the Android pairing as well as our own record. removeBond is an
     * unsupported method reachable by reflection; if the platform closes it the
     * app still forgets its own side.
     */
    private fun dropBond(mac: String) {
        val device: BluetoothDevice = scanner.device(mac) ?: return
        if (device.bondState == BluetoothDevice.BOND_NONE) return
        val removed = runCatching {
            device.javaClass.getMethod("removeBond").invoke(device) as? Boolean ?: false
        }.getOrDefault(false)
        Ride.note(
            if (removed) "Pairing removed" else "Pairing not removed",
            if (removed) mac else "unpair $mac in Bluetooth settings",
        )
    }

    /**
     * Scan when no console is remembered, otherwise hold the link. Called from
     * every point where the app becomes able to work.
     */
    private fun resumeWork() {
        if (missing.value.isNotEmpty() || !Ride.bluetoothOn.value) return
        val console = Ride.console.value
        if (console == null) {
            if (!Ride.scanning.value) beginScan()
        } else if (Ride.wanted.value && Ride.link.value != LinkState.LINKED) {
            LinkService.start(this, console.mac)
        }
    }

    private fun setScanning(on: Boolean) {
        if (on) beginScan() else {
            scanner.stop()
            Ride.scanning.value = false
        }
    }

    private fun beginScan() {
        refreshBluetooth()
        Ride.found.value = emptyList()
        val started = scanner.start(
            onFound = { device ->
                val current = Ride.found.value
                val existing = current.indexOfFirst { it.mac == device.mac }
                Ride.found.value = when {
                    existing < 0 -> current + device
                    else -> current.toMutableList().also {
                        val old = it[existing]
                        it[existing] = device.copy(isConsole = device.isConsole || old.isConsole)
                    }
                }
            },
            onFailed = { reason ->
                Ride.scanError.value = reason
                Ride.note("Scan problem", reason)
                Ride.scanning.value = false
            },
        )
        Ride.scanning.value = started
    }

    private fun refresh() {
        missing.value = required().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        Ride.contactsAccess.value =
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED
        Ride.locationAccess.value = BuildFlags.tripTools &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        Ride.cameraAccess.value = BuildFlags.cameraTools &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun refreshBluetooth() {
        Ride.bluetoothOn.value = scanner.bluetoothOn
    }

    private fun refreshNotificationAccess() {
        Ride.mapsNotificationAccess.value = getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(
                ComponentName(this, MapsNotificationListener::class.java)
            )
    }

    private fun required(): Array<String> = buildList {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        // GPS trip recording exists only in the dev flavor; the rider build
        // neither declares nor asks for location.
        if (BuildFlags.tripTools) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        add(Manifest.permission.READ_PHONE_STATE)
        add(Manifest.permission.READ_CALL_LOG)
        add(Manifest.permission.ANSWER_PHONE_CALLS)
        add(Manifest.permission.RECEIVE_SMS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()
}
