package com.xpulse.ride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xpulse.ride.ActiveTrip
import com.xpulse.ride.Found
import com.xpulse.ride.FrameLog
import com.xpulse.ride.Ride
import com.xpulse.ride.LinkState
import com.xpulse.ride.MapsNavigation
import com.xpulse.ride.Mirror
import com.xpulse.ride.Protocol
import com.xpulse.ride.TripRecord

/**
 * Back-stack bridge between the Compose UI and the activity. The UI reports
 * how many overlay screens (Settings, Dev) are open; MainActivity enables its
 * back handler while the count is above zero and calls [back] to pop one.
 */
object UiNav {
    var onBackConsumed: ((Boolean) -> Unit)? = null
    private var closeTop: (() -> Unit)? = null

    fun register(depth: Int, closeTop: () -> Unit) {
        this.closeTop = if (depth > 0) closeTop else null
        onBackConsumed?.invoke(depth > 0)
    }

    fun back() {
        closeTop?.invoke()
    }
}

interface Host {
    fun link(device: Found)
    fun reconnect()
    fun disconnect()
    fun forget()
    fun cancelConnecting()
    fun enableBluetooth()
    fun setMirror(mirror: Mirror)
    fun setScanning(on: Boolean)
    fun openNotificationAccess()
    fun setMapsNavigation(enabled: Boolean)
    fun requestContactsAccess()
    fun requestLocationAccess()
    fun setBikeName(name: String)
    fun setAccent(accent: Accent)
    fun setDevView(enabled: Boolean)
    fun startTrip()
    fun stopTrip()
    fun shareLog()
    fun shareTripGpx(fileName: String)
    fun openTripGpx(fileName: String)
    fun simulateNavigation(direction: String, label: String)
    fun scanForTcu()
    fun askPermissions()
    fun openAppSettings()
    fun missingPermissions(): List<String>
}

private enum class Screen { CONNECT, RIDE }

@Composable
fun App(host: Host) {
    val accent by Ride.accent.collectAsState()
    Ink.apply(accent)
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = accent.color,
            background = Ink.Ground,
            surface = Ink.Ground,
            onSurface = Ink.Text,
        )
    ) {
        Surface(color = Ink.Ground, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                Router(host)
            }
        }
    }
}

@Composable
private fun Router(host: Host) {
    val console by Ride.console.collectAsState()
    val link by Ride.link.collectAsState()
    val bluetoothOn by Ride.bluetoothOn.collectAsState()
    val missing = host.missingPermissions()

    if (missing.isNotEmpty()) {
        PermissionsScreen(host)
        return
    }
    if (!bluetoothOn) {
        BluetoothOffScreen(host)
        return
    }

    // Once a console is remembered, the ride screen is home. CONNECT covers
    // first run and after Forget.
    if (console == null) ConnectScreen(host) else RideScreen(host)
}

// ----- setup ----------------------------------------------------------------

@Composable
private fun BluetoothOffScreen(host: Host) {
    Column(Modifier.fillMaxSize()) {
        AppBar(
            left = { Brand() },
            right = { StatusChip("BLUETOOTH OFF", Ink.Dim, dot = Ink.Dim) },
        )
        Column(
            modifier = Modifier.weight(1f).padding(start = 20.dp, end = 20.dp, top = 48.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Glyph(Glyphs.Bluetooth, Ink.Faint, size = 40.dp)
            Text("Bluetooth is off", color = Ink.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Xpulse Ride reaches the cluster over Bluetooth. Turn it on to carry on.",
                color = Ink.Dim, fontSize = 14.sp, lineHeight = 20.sp,
            )
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 22.dp)) {
            Filled("Turn on Bluetooth") { host.enableBluetooth() }
        }
    }
}

private data class PermRow(val permission: String, val title: String, val why: String, val constant: String)

@Composable
private fun PermissionsScreen(host: Host) {
    val missing = host.missingPermissions()
    val rows = permissionRows()

    Column(Modifier.fillMaxSize()) {
        AppBar(left = { Brand() })
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text("Permissions", color = Ink.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            Panel {
                rows.forEachIndexed { index, row ->
                    if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hair))
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(row.title, color = Ink.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(row.why, color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp)
                            Text(row.constant, color = Ink.Faint, fontFamily = Mono, fontSize = LabelSize)
                        }
                        val granted = row.permission !in missing
                        Text(
                            text = if (granted) "GRANTED" else "NEEDED",
                            color = if (granted) Ink.Text else Ink.Faint,
                            fontFamily = Mono, fontSize = LabelSize, letterSpacing = 1.sp,
                            modifier = Modifier.padding(start = 12.dp),
                        )
                    }
                }
            }
        }
        Column(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Filled("Continue") { host.askPermissions() }
            Outline("Open app settings") { host.openAppSettings() }
        }
    }
}

@Composable
private fun permissionRows(): List<PermRow> = buildList {
    add(PermRow(android.Manifest.permission.BLUETOOTH_SCAN, "Nearby devices", "Scan for the cluster and keep the connection open", "BLUETOOTH_SCAN · BLUETOOTH_CONNECT"))
    add(PermRow(android.Manifest.permission.ACCESS_FINE_LOCATION, "Location", "Trip speed and distance from GPS. Never uploaded.", "ACCESS_FINE_LOCATION"))
    add(PermRow(android.Manifest.permission.READ_PHONE_STATE, "Phone", "Detect when a call rings, is answered or ends", "READ_PHONE_STATE"))
    add(PermRow(android.Manifest.permission.READ_CALL_LOG, "Call logs", "Required for the caller's number. Android withholds it otherwise.", "READ_CALL_LOG"))
    add(PermRow(android.Manifest.permission.ANSWER_PHONE_CALLS, "Answer calls", "Lets the cluster's answer/end controls act on calls.", "ANSWER_PHONE_CALLS"))
    add(PermRow(android.Manifest.permission.RECEIVE_SMS, "SMS", "Counts arrivals. Message content is not read.", "RECEIVE_SMS"))
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
        add(PermRow(android.Manifest.permission.POST_NOTIFICATIONS, "Notifications", "Keeps the link service running in the background", "POST_NOTIFICATIONS"))
    }
}

@Composable
private fun ConnectScreen(host: Host) {
    val scanning by Ride.scanning.collectAsState()
    val found by Ride.found.collectAsState()
    val error by Ride.scanError.collectAsState()
    val consoles = found.filter { it.isConsole }

    Column(Modifier.fillMaxSize()) {
        AppBar(
            left = { Brand() },
            right = {
                if (scanning) StatusChip("SCANNING", Ink.accent)
                else StatusChip("STOPPED", Ink.Faint, dot = Ink.Edge)
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("Find your Xpulse", color = Ink.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Turn the ignition on. The cluster appears below as MDL01…",
                    color = Ink.Dim, fontSize = 13.sp, lineHeight = 20.sp,
                )
            }

            error?.let { Text(it, color = Ink.Dim, fontFamily = Mono, fontSize = MonoSmall) }

            consoles.forEach { device -> ConsoleCard(device, console = null) { host.link(device) } }

            if (consoles.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (scanning) {
                        androidx.compose.material3.CircularProgressIndicator(
                            color = Ink.Dim, trackColor = Ink.Hair, strokeWidth = 2.dp,
                            modifier = Modifier.size(40.dp),
                        )
                    } else {
                        Text(
                            "NOTHING YET", color = Ink.Faint, fontFamily = Mono,
                            fontSize = MonoSmall, letterSpacing = 1.8.sp,
                        )
                    }
                }
            }
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 22.dp)) {
            if (scanning) Outline("Stop scanning") { host.setScanning(false) }
            else Filled("Start scanning") { host.setScanning(true) }
        }
    }
}

@Composable
private fun ConsoleCard(device: Found, console: Found?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink.Raised, RoundedCornerShape(12.dp))
            .border(1.dp, Ink.Line, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Glyph(Glyphs.Bluetooth, Ink.Dim, size = 22.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(device.name, color = Ink.Text, fontFamily = Mono, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(device.mac, color = Ink.Faint, fontFamily = Mono, fontSize = MonoSmall)
        }
        Text("${device.rssi} dBm", color = Ink.Text, fontFamily = Mono, fontSize = MonoSmall)
    }
}

// ----- the ride screen ------------------------------------------------------

private enum class Tab { HOME, TRIPS }

/**
 * Every maneuver token the cluster knows, as a button on the dev screen.
 * Tapping one runs the real pipeline: build fields → forward → cluster frame.
 */
/**
 * Sweep of single-character direction tokens. The symbol map is only partly
 * confirmed on a live cluster (B renders as RE-ROUTE, not a roundabout), so
 * the dev screen offers every plausible byte; each row notes what a real
 * Xpulse 210 showed for it.
 */
private data class MockManeuver(val token: String, val label: String, val note: String)

private val MOCK_MANEUVERS: List<MockManeuver> = listOf(
    MockManeuver("I", "I · Turn left", "verified: left arrow"),
    MockManeuver("J", "J · Turn right", "verified: right arrow"),
    MockManeuver("G", "G · Straight ahead", "verified: up arrow"),
    MockManeuver("C", "C · Slight left", "as mapped in Hero app"),
    MockManeuver("D", "D · Slight right", "as mapped in Hero app"),
    MockManeuver("E", "E · Sharp left", "as mapped in Hero app"),
    MockManeuver("F", "F · Sharp right", "as mapped in Hero app"),
    MockManeuver("N", "N · Roundabout", "verified: roundabout symbol"),
    MockManeuver("O", "O · U-turn", "verified: U-turn arrow"),
    MockManeuver("Q", "Q · Keep left", "verified: fork left"),
    MockManeuver("R", "R · Keep right", "verified: fork right"),
    MockManeuver("T", "T · Roundabout left", "verified: roundabout, exit left"),
    MockManeuver("U", "U · Roundabout back", "verified: roundabout, exit back"),
    MockManeuver("Y", "Y · Ferry", "verified: ferry pictogram"),
    MockManeuver("V", "V · Merge", "as mapped in Hero app"),
    MockManeuver("K", "K · Ramp", "as mapped in Hero app"),
    MockManeuver("L", "L · Ramp right", "as mapped in Hero app"),
    MockManeuver("H", "H · Arrived", "verified: arrival tick"),
    MockManeuver("B", "B · Re-route", "verified: RE-ROUTE banner"),
    MockManeuver("P", "P · Vehicle pictogram", "verified: car icon"),
    MockManeuver("A", "A · probe", "no response on cluster"),
    MockManeuver("M", "M · probe", "no response on cluster"),
    MockManeuver("S", "S · probe", "no response on cluster"),
    MockManeuver("W", "W · probe", "no response on cluster"),
)

@Composable
private fun RideScreen(host: Host) {
    var settingsOpen by remember { mutableStateOf(false) }
    var devOpen by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(Tab.HOME) }

    // Report overlay depth so the activity's back handler pops Settings/Dev
    // instead of finishing the app. Runs again whenever a screen opens/closes.
    LaunchedEffect(settingsOpen, devOpen) {
        UiNav.register(if (devOpen) 2 else if (settingsOpen) 1 else 0) {
            if (devOpen) devOpen = false else settingsOpen = false
        }
    }

    when {
        devOpen -> DevScreen(host) { devOpen = false }
        settingsOpen -> SettingsScreen(host, onBack = { settingsOpen = false }, onDev = {
            settingsOpen = false
            devOpen = true
        })
        else -> {
            Column(Modifier.fillMaxSize()) {
                RideBar(onSettings = { settingsOpen = true })
                Box(Modifier.weight(1f)) {
                    when (tab) {
                        Tab.HOME -> RideHome(host)
                        Tab.TRIPS -> TripsScreen(host)
                    }
                }
                BottomBar(tab) { tab = it }
            }
        }
    }
}

/**
 * One header for both tabs, so switching never re-lays it out. The right side
 * always carries the link chip and the settings gear; both have fixed slots.
 */
@Composable
private fun RideBar(onSettings: () -> Unit) {
    val link by Ride.link.collectAsState()
    AppBar(
        left = { Brand() },
        right = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                // The Cluster card owns link state; the header only shows a
                // dot. Its slot is fixed at 20 dp so the row never re-measures
                // when the dot appears, disappears or changes colour.
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(7.dp).background(
                            if (link == LinkState.LINKED) Ink.accent else Ink.Edge,
                            CircleShape,
                        )
                    )
                }
                Box(Modifier.size(20.dp).clickable(onClick = onSettings)) {
                    Glyph(Glyphs.Wrench, Ink.Dim, size = 20.dp, description = "Settings")
                }
            }
        },
    )
}

@Composable
private fun BottomBar(current: Tab, onSelect: (Tab) -> Unit) {
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
        Row(Modifier.fillMaxWidth()) {
            TabItem("HOME", Glyphs.Home, current == Tab.HOME, Modifier.weight(1f)) { onSelect(Tab.HOME) }
            TabItem("TRIPS", Glyphs.Route, current == Tab.TRIPS, Modifier.weight(1f)) { onSelect(Tab.TRIPS) }
        }
    }
}

@Composable
private fun TabItem(label: String, icon: ImageVector, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier = modifier.clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Glyph(icon, if (selected) Ink.accent else Ink.Faint, size = 20.dp)
        Text(label, color = if (selected) Ink.accent else Ink.Faint, fontFamily = Mono, fontSize = LabelSize, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)
    }
}

@Composable
private fun RideHome(host: Host) {
    val console by Ride.console.collectAsState()
    val link by Ride.link.collectAsState()
    val nav by Ride.mapsNavigation.collectAsState()
    val navPreview by Ride.mapsNotificationPreview.collectAsState()
    val mapsEnabled by Ride.mapsNavigationEnabled.collectAsState()
    val mapsAccess by Ride.mapsNotificationAccess.collectAsState()
    val trip by Ride.activeTrip.collectAsState()
    val recording by Ride.tripRecording.collectAsState()
    val locationAccess by Ride.locationAccess.collectAsState()

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // The bike is the prerequisite for everything: it leads.
            ClusterCard(console?.name, link, host)

            TripCard(trip, recording, locationAccess, host)

            NavCard(nav, navPreview?.title, mapsEnabled, mapsAccess, host)
        }
    }
}

/**
 * The bike's own card: name, live link state, and the connect control as a
 * quiet pill so the screen keeps a single primary CTA (the trip button).
 */
@Composable
private fun ClusterCard(name: String?, link: LinkState, host: Host) {
    Panel {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(Glyphs.Bluetooth, Ink.Dim, size = 14.dp)
                SectionLabel("CLUSTER")
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        name ?: "Xpulse cluster",
                        color = Ink.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        when (link) {
                            LinkState.LINKED -> "Connected"
                            LinkState.CONNECTING -> "Connecting…"
                            LinkState.DOWN -> "Link dropped — retries when the console powers up"
                            else -> "Not connected"
                        },
                        color = if (link == LinkState.LINKED) Ink.Dim else Ink.Faint,
                        fontSize = 13.sp, lineHeight = 18.sp,
                    )
                }
                when (link) {
                    LinkState.LINKED -> Pill("Disconnect") { host.disconnect() }
                    LinkState.CONNECTING -> Pill("Cancel") { host.cancelConnecting() }
                    else -> Pill("Connect") { host.reconnect() }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(host: Host, onBack: () -> Unit, onDev: () -> Unit) {
    val contactsAccess by Ride.contactsAccess.collectAsState()
    val mapsEnabled by Ride.mapsNavigationEnabled.collectAsState()
    val mapsAccess by Ride.mapsNotificationAccess.collectAsState()
    val locationAccess by Ride.locationAccess.collectAsState()
    val mirror by Ride.mirror.collectAsState()
    val console by Ride.console.collectAsState()
    val bikeName by Ride.bikeName.collectAsState()
    val accent by Ride.accent.collectAsState()
    val devView by Ride.devViewEnabled.collectAsState()
    var editingName by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize()) {
        AppBar(
            left = { BackChip(onBack) },
            right = { Text("SETTINGS", color = Ink.Faint, fontFamily = Mono, fontSize = MonoSmall, letterSpacing = 2.sp) },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("SHOW ON THE CLUSTER")
                Panel {
                    ToggleRow("Battery level", Glyphs.Battery, mirror.battery, false) { host.setMirror(mirror.copy(battery = it)) }
                    ToggleRow("Incoming calls", Glyphs.Phone, mirror.incomingCalls, true) { host.setMirror(mirror.copy(incomingCalls = it)) }
                    ToggleRow("Missed calls", Glyphs.PhoneMissed, mirror.missedCalls, true) { host.setMirror(mirror.copy(missedCalls = it)) }
                    ToggleRow("Unread messages", Glyphs.Message, mirror.unreadSms, true) { host.setMirror(mirror.copy(unreadSms = it)) }
                    ToggleRow("Music metadata", Glyphs.Music, mirror.music, true) { host.setMirror(mirror.copy(music = it)) }
                    ToggleRow("Turn-by-turn navigation", Glyphs.Nav, mapsEnabled, true) { host.setMapsNavigation(it) }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("BIKE")
                Panel {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    nameDraft = bikeName
                                    editingName = true
                                }
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Bike name", color = Ink.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(
                                    bikeName.ifBlank { console?.name ?: "Not set" },
                                    color = Ink.Dim, fontSize = 13.sp,
                                )
                            }
                            Text(
                                if (bikeName.isBlank()) "ADD" else "EDIT",
                                color = Ink.accent, fontFamily = Mono, fontSize = LabelSize, letterSpacing = 1.sp,
                            )
                        }
                        if (editingName) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hair))
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                NameField(
                                    value = nameDraft,
                                    onChange = { nameDraft = it.take(24) },
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(Modifier.weight(1f)) {
                                        Filled("Save", height = 44) {
                                            host.setBikeName(nameDraft)
                                            editingName = false
                                        }
                                    }
                                    Box(Modifier.weight(1f)) {
                                        Outline("Cancel", height = 44) { editingName = false }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("THEME")
                Panel {
                    Accent.entries.forEachIndexed { index, choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { host.setAccent(choice) }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(14.dp).background(choice.color, CircleShape))
                            Text(
                                choice.label,
                                color = Ink.Text, fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                            if (accent == choice) {
                                Text("ON", color = Ink.accent, fontFamily = Mono, fontSize = LabelSize, letterSpacing = 1.sp)
                            }
                        }
                        if (index < Accent.entries.size - 1) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hair))
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("PERMISSIONS & ACCESS")
                if (!mapsAccess) {
                    Outline("Enable notification access (Maps)", height = 46) { host.openNotificationAccess() }
                }
                if (!contactsAccess) {
                    Outline("Caller names from Contacts", height = 46) { host.requestContactsAccess() }
                }
                if (!locationAccess) {
                    Outline("Allow location for trips", height = 46) { host.requestLocationAccess() }
                }
                if (mapsAccess && contactsAccess && locationAccess) {
                    Text(
                        "All optional access granted.",
                        color = Ink.Faint, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("DEVELOPER")
                Panel {
                    ToggleRow("Developer view (Maps → cluster)", Glyphs.Share, devView, false) { host.setDevView(it) }
                }
                if (devView) {
                    Outline("Open developer view", height = 46) { onDev() }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel("DATA & DEVICE")
                Outline("Share ride log", height = 46) { host.shareLog() }
                Danger("Forget this cluster") { host.forget() }
            }
        }
    }
}

@Composable
private fun DevScreen(host: Host, onBack: () -> Unit) {
    val nav by Ride.mapsNavigation.collectAsState()
    val preview by Ride.mapsNotificationPreview.collectAsState()
    val log by Ride.log.collectAsState()
    val link by Ride.link.collectAsState()
    val statusVariants by Ride.statusVariants.collectAsState()
    val uniqueFrames by Ride.uniqueFrames.collectAsState()

    Column(Modifier.fillMaxSize()) {
        AppBar(
            left = { BackChip(onBack) },
            right = {
                if (link == LinkState.LINKED) StatusChip("LINKED", Ink.accent)
                else StatusChip("NOT LINKED", Ink.Faint, dot = Ink.Edge)
            },
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionLabel("UNIQUE FRAMES · ${uniqueFrames.size} ARCHIVED")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Every distinct frame the cluster has ever sent, kept in a permanent on-device archive (survives app restarts; only an uninstall clears it). New payloads are added the first time they appear.",
                        color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                    uniqueFrames.takeLast(20).reversed().forEach { f ->
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(f.hex, color = Ink.Text, fontFamily = Mono, fontSize = MonoSmall)
                            Text(
                                "${FrameLog.stamp(f.firstSeenAt)} · ${f.label}",
                                color = Ink.Faint, fontSize = 11.sp,
                            )
                        }
                    }
                    if (uniqueFrames.size > 20) {
                        Text(
                            "…and ${uniqueFrames.size - 20} older. Full archive: share the ride log.",
                            color = Ink.Faint, fontSize = 11.sp,
                        )
                    }
                }
            }

            SectionLabel("STATUS FRAME · ${statusVariants.size} VARIANT${if (statusVariants.size == 1) "" else "S"}")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "The cluster's 0.6 s keep-alive, command 0. A change here is the clue to what it means: ride, press buttons, switch screens, kill the engine — a new variant is logged the moment it appears.",
                        color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                    statusVariants.forEach { hex ->
                        Text(hex, color = Ink.Text, fontFamily = Mono, fontSize = MonoSmall)
                    }
                }
            }

            SectionLabel("TCU SCAN")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Live bike telemetry (speed, fuel) would come from the Hero Connect TCU — a separate BLE peripheral from the cluster, present only on bikes with the hardware. Scans 20 s for its service UUID.",
                        color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                    Filled("Scan for TCU (20 s)", height = 42) { host.scanForTcu() }
                }
            }

            SectionLabel("SIMULATE A MANEUVER")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Sends a fake Maps maneuver through the real pipeline, as if it came from the notification.",
                        color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                    MOCK_MANEUVERS.forEach { m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { host.simulateNavigation(m.token, m.label) }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(m.label, color = Ink.Text, fontFamily = Mono, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(m.note, color = Ink.Faint, fontSize = 11.sp)
                            }
                            Text("SEND", color = Ink.accent, fontFamily = Mono, fontSize = LabelSize, letterSpacing = 1.sp)
                        }
                    }
                }
            }

            SectionLabel("CAPTURED FROM MAPS")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (nav == null && preview == null) {
                        Text("No Maps navigation captured yet.", color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    nav?.let {
                        DevLine("instruction", it.instruction)
                        DevLine("direction", it.fields.direction)
                        DevLine("distance", it.fields.distance + it.fields.unit)
                        DevLine("eta", "${it.fields.etaHour}${it.fields.meridian}:${it.fields.etaMinute}")
                        DevLine("road", it.fields.roadName)
                        DevLine("eta ok", it.etaAvailable.toString())
                        DevLine("note", it.parseNote)
                    }
                    preview?.let {
                        DevLine("title", it.title ?: "–")
                        DevLine("text", it.text ?: "–")
                        DevLine("bigText", it.bigText ?: "–")
                        DevLine("subText", it.subText ?: "–")
                    }
                }
            }

            SectionLabel("SENT TO CLUSTER")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val frame = nav?.let { Protocol.navigation(it.fields, extended = true) }
                    if (frame == null) {
                        Text("No frame (no parsed navigation).", color = Ink.Dim, fontSize = 12.sp)
                    } else {
                        DevLine("frame", Protocol.printable(frame))
                        DevLine("hex", Protocol.hex(frame))
                        DevLine("bytes", frame.size.toString())
                    }
                }
            }

            SectionLabel("LOG · ${log.size}")
            Panel {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (log.isEmpty()) {
                        Text("Empty.", color = Ink.Dim, fontSize = 12.sp)
                    }
                    log.takeLast(30).forEach { e ->
                        Text(
                            "${FrameLog.stamp(e.time)} ${e.dir.glyph} ${e.title}${if (e.count > 1) " ×${e.count}" else ""}${if (e.detail.isNotBlank()) " · ${e.detail}" else ""}",
                            color = when (e.dir) {
                                com.xpulse.ride.Dir.OUT -> Ink.Text
                                com.xpulse.ride.Dir.IN -> Ink.Inbound
                                com.xpulse.ride.Dir.NOTE -> Ink.Faint
                            },
                            fontFamily = Mono, fontSize = MonoSmall, lineHeight = 15.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DevLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, color = Ink.Faint, fontFamily = Mono, fontSize = LabelSize, modifier = Modifier.size(width = 78.dp, height = 16.dp))
        Text(value, color = Ink.Text, fontFamily = Mono, fontSize = 11.sp, lineHeight = 15.sp)
    }
}

@Composable
private fun NavCard(
    nav: MapsNavigation?,
    previewTitle: String?,
    mapsEnabled: Boolean,
    mapsAccess: Boolean,
    host: Host,
) {
    Panel {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(Glyphs.Nav, Ink.Faint, size = 14.dp)
                SectionLabel("NAVIGATION")
            }
            when {
                nav != null -> {
                    val (arrow, label) = navigationArrow(nav.fields.direction) ?: ("↑" to "Continue")
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(arrow, color = Ink.accent, fontSize = 56.sp, fontWeight = FontWeight.Normal)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (nav.fields.distance != "00000") {
                                Text(
                                    formatDistance(nav.fields.distance, nav.fields.unit),
                                    color = Ink.Text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(label, color = Ink.Dim, fontSize = 13.sp)
                            if (nav.fields.roadName.isNotBlank() && !nav.fields.roadName.all { it == '~' }) {
                                Text(nav.fields.roadName, color = Ink.Faint, fontSize = 13.sp)
                            }
                        }
                    }
                    if (nav.etaAvailable) {
                        Text(
                            "Arrive ${nav.fields.etaHour}:${nav.fields.etaMinute} ${if (nav.fields.meridian == "P") "PM" else "AM"}",
                            color = Ink.Faint, fontFamily = Mono, fontSize = MonoSmall,
                        )
                    }
                }
                previewTitle != null -> {
                    Text(previewTitle, color = Ink.Text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Maps update received. Waiting for a turn instruction.",
                        color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
                    )
                }
                else -> {
                    Text(
                        "Start turn-by-turn in Google Maps and the arrow appears here and on the cluster.",
                        color = Ink.Dim, fontSize = 13.sp, lineHeight = 19.sp,
                    )
                    if (!mapsAccess) {
                        Text(
                            "Notification access is required to read Maps guidance.",
                            color = Ink.Faint, fontSize = 12.sp, lineHeight = 17.sp,
                        )
                        Outline("Enable notification access", height = 46) { host.openNotificationAccess() }
                    } else if (!mapsEnabled) {
                        Outline("Enable turn-by-turn forwarding", height = 46) { host.setMapsNavigation(true) }
                    }
                }
            }
        }
    }
}

@Composable
private fun TripCard(
    trip: ActiveTrip?,
    recording: Boolean,
    locationAccess: Boolean,
    host: Host,
) {
    Panel {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Glyph(Glyphs.Route, Ink.Faint, size = 14.dp)
                    SectionLabel("TRIP")
                }
                if (recording) StatusChip("REC", Ink.accent)
            }
            // Live telemetry even before a trip starts: dimmed zeros make it
            // a dashboard, not an empty instruction box.
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TripStat(
                    "SPEED",
                    if (trip != null && trip.hasFix) "%.0f".format(trip.speedKmh) else "0",
                    "km/h", Modifier.weight(1f), dimmed = trip == null,
                )
                TripStat(
                    "DISTANCE",
                    if (trip != null) "%.1f".format(trip.distanceMeters / 1000.0) else "0.0",
                    "km", Modifier.weight(1f), dimmed = trip == null,
                )
                TripStat(
                    "TIME",
                    if (trip != null) formatDuration(trip.durationSeconds) else "0:00",
                    "", Modifier.weight(1f), dimmed = trip == null,
                )
            }
            if (trip != null) {
                Text(
                    "Max %.0f km/h · %d GPS points · GPS from the phone, not the bike".format(
                        trip.maxSpeedKmh, Ride.tripPointCount(),
                    ),
                    color = Ink.Faint, fontSize = 12.sp,
                )
                Danger("End trip") { host.stopTrip() }
            } else {
                if (!locationAccess) {
                    Outline("Allow location for trips", height = 46) { host.requestLocationAccess() }
                } else {
                    Filled("Start trip", height = 46) { host.startTrip() }
                }
            }
        }
    }
}

@Composable
private fun TripsScreen(host: Host) {
    val trips by Ride.trips.collectAsState()
    var gpxFiles by remember { mutableStateOf(Ride.tripGpxFiles()) }
    var selected by remember { mutableStateOf<java.io.File?>(null) }

    LaunchedEffect(trips.size) { gpxFiles = Ride.tripGpxFiles() }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (gpxFiles.isEmpty()) {
                Text(
                    "No rides yet. Start a trip on the Home tab and its GPX track appears here.",
                    color = Ink.Dim, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
            gpxFiles.forEach { file ->
                Panel {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clickable { selected = if (selected == file) null else file }
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Glyph(Glyphs.Pin, Ink.Faint, size = 15.dp)
                            Text(file.name.removeSuffix(".gpx"), color = Ink.Text, fontFamily = Mono, fontSize = 13.sp)
                        }
                        Text(
                            gpxSummary(file),
                            color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
                        )
                        if (selected == file) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.weight(1f)) { Filled("Open with…", height = 42) { host.openTripGpx(file.name) } }
                                Box(Modifier.weight(1f)) { Outline("Share GPX", height = 42) { host.shareTripGpx(file.name) } }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun gpxSummary(file: java.io.File): String {
    val points = runCatching {
        Regex("<trkpt ").findAll(file.readText()).count()
    }.getOrDefault(0)
    val sizeKb = file.length() / 1024
    val modified = java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(file.lastModified()))
    return "$points points · ${sizeKb} KB · $modified"
}

@Composable
private fun NameField(value: String, onChange: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Ink.Panel, RoundedCornerShape(10.dp))
            .border(1.dp, Ink.Line, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Name", color = Ink.Faint, fontSize = 13.sp, modifier = Modifier.padding(end = 12.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = Ink.Text, fontFamily = Mono, fontSize = 15.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Ink.accent),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TripStat(label: String, value: String, unit: String, modifier: Modifier = Modifier, dimmed: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = Ink.Faint, fontFamily = Mono, fontSize = LabelSize, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                value,
                color = if (dimmed) Ink.Faint else Ink.Text,
                fontSize = 30.sp, fontWeight = FontWeight.SemiBold,
            )
            if (unit.isNotEmpty()) {
                Text(" $unit", color = Ink.Faint, fontSize = 13.sp, modifier = Modifier.padding(bottom = 3.dp))
            }
        }
    }
}

@Composable
private fun ConnectCard(name: String?, link: LinkState, host: Host) {
    Panel {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionLabel("CLUSTER")
            Text(name ?: "Xpulse cluster", color = Ink.Text, fontFamily = Mono, fontSize = 15.sp)
            Text(
                when (link) {
                    LinkState.CONNECTING -> "Connecting… the cluster asks for a six-digit code the first time."
                    LinkState.DOWN -> "The link dropped. It reconnects when the console powers up."
                    else -> "Not connected."
                },
                color = Ink.Dim, fontSize = 12.sp, lineHeight = 17.sp,
            )
        }
    }
}

// ----- parts ----------------------------------------------------------------

@Composable
private fun BackChip(onBack: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.clickable(onClick = onBack),
    ) {
        Glyph(Glyphs.Back, Ink.Faint, size = 16.dp)
        Text("BACK", color = Ink.Faint, fontFamily = Mono, fontSize = MonoSmall, fontWeight = FontWeight.Medium, letterSpacing = 2.sp)
    }
}

@Composable
private fun Brand() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Glyph(Glyphs.Xpulse, Ink.accent, size = 20.dp, description = "Xpulse")
        Text(
            "XPULSE",
            color = Ink.Text, fontFamily = Mono, fontSize = 12.sp,
            letterSpacing = 2.sp, fontWeight = FontWeight.Bold,
        )
    }
}

private fun formatDistance(value: String, unit: String): String {
    val amount = value.trimStart('0').ifEmpty { "0" }
    return when (unit) {
        "k" -> "$amount km"
        "1" -> "$amount m"
        else -> amount
    }
}

private fun formatDuration(seconds: Long): String =
    "%d:%02d".format(seconds / 60, seconds % 60)

private fun navigationArrow(token: String?): Pair<String, String>? = when (token) {
    "H" -> "✓" to "Arrived"
    "N" -> "⟳" to "Roundabout"
    "T" -> "⟲" to "Roundabout, exit left"
    "U" -> "⟳" to "Roundabout, exit back"
    "O" -> "↶" to "U-turn"
    "B" -> "!" to "Re-route"
    "E" -> "↙" to "Sharp left"
    "F" -> "↘" to "Sharp right"
    "C" -> "↖" to "Slight left"
    "D" -> "↗" to "Slight right"
    "Q" -> "↖" to "Keep left"
    "R" -> "↗" to "Keep right"
    "V" -> "⇢" to "Merge"
    "K" -> "↑" to "Ramp"
    "L" -> "↗" to "Ramp right"
    "P" -> "⛴" to "Ferry"
    "Y" -> "⛴" to "Ferry"
    "I" -> "←" to "Turn left"
    "J" -> "→" to "Turn right"
    "G" -> "↑" to "Straight ahead"
    else -> null
}
