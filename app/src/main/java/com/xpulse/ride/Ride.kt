package com.xpulse.ride

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

enum class LinkState { IDLE, CONNECTING, LINKED, DOWN }

data class Found(
    val name: String,
    val mac: String,
    val rssi: Int,
    /** Advertises the Terminal I/O service, or is named like a Hero cluster. */
    val isConsole: Boolean = false,
)

/** The Xpulse 210 is the music tier. There is no other tier in this app. */

data class Mirror(
    val battery: Boolean = true,
    val incomingCalls: Boolean = true,
    val missedCalls: Boolean = true,
    val unreadSms: Boolean = true,
    val music: Boolean = true,
)

/** A stored ride, kept small: one line of JSON per trip. */
data class TripRecord(
    val startedAt: Long,
    val endedAt: Long,
    val distanceMeters: Double,
    val maxSpeedKmh: Double,
    val avgSpeedKmh: Double,
)

/** Live trip state while one is recording. */
data class ActiveTrip(
    val startedAt: Long,
    val distanceMeters: Double = 0.0,
    val maxSpeedKmh: Double = 0.0,
    val speedKmh: Double = 0.0,
    val hasFix: Boolean = false,
) {
    val durationSeconds: Long get() = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L) / 1000L
}

/** What the link service does in response to console buttons and test actions. */
interface TestHooks {
    fun transmit(title: String, bytes: ByteArray)
    fun mapsNavigation(update: MapsNavigation)
    fun mapsNavigationEnded()
    fun phone(state: String, number: String?)
    fun sms()
    fun battery()
    fun resetCounts()
    fun grantCredits()
}

/**
 * Everything the UI watches. One process, one link, so a singleton is honest
 * here and saves wiring a dependency graph through a foreground service.
 */
object Ride {

    val link = MutableStateFlow(LinkState.IDLE)
    val console = MutableStateFlow<Found?>(null)

    val scanning = MutableStateFlow(false)
    val found = MutableStateFlow<List<Found>>(emptyList())
    val bluetoothOn = MutableStateFlow(true)

    /**
     * Whether the user wants the link up. Disconnect clears it, and nothing
     * reconnects until they ask.
     */
    val wanted = MutableStateFlow(true)
    val scanError = MutableStateFlow<String?>(null)
    val mirror = MutableStateFlow(Mirror())

    val mapsNotificationAccess = MutableStateFlow(false)
    val mapsNavigationEnabled = MutableStateFlow(false)
    val mapsNavigation = MutableStateFlow<MapsNavigation?>(null)
    val mapsNotificationPreview = MutableStateFlow<MapsNotificationPreview?>(null)

    // ----- health: the app must fail loudly, never silently -----------------
    //
    // The worst failure this app can have is looking fine while doing
    // nothing. Three timestamps + one latch turn each silent death into
    // something the UI can show and the log can timestamp. The watchdog in
    // LinkService owns the verdict; the listener just feeds it facts.

    /** Last time any inbound cluster frame arrived — proof the link carries. */
    val lastInboundAt = MutableStateFlow(0L)

    /** Last time any Google Maps posting reached the listener. */
    val lastMapsPostingAt = MutableStateFlow(0L)

    /** The last Maps posting that the listener actually saw arrive live. */
    @Volatile
    var lastMapsLivePostingAt: Long = 0L
        private set

    fun noteMapsLivePosting() {
        lastMapsLivePostingAt = System.currentTimeMillis()
    }

    /**
     * Set while the Maps notification listener is believed dead mid-route
     * (granted but unbound, or bound but silent through two straight Maps
     * refreshes). Cleared by the first live posting that arrives.
     */
    val listenerSuspect = MutableStateFlow(false)
    val contactsAccess = MutableStateFlow(false)
    val locationAccess = MutableStateFlow(false)
    val cameraAccess = MutableStateFlow(false)
    val devViewEnabled = MutableStateFlow(false)

    // ----- trip (dev flavor only; the rider build never touches these) ------

    val tripRecording = MutableStateFlow(false)
    val activeTrip = MutableStateFlow<ActiveTrip?>(null)
    val trips = MutableStateFlow<List<TripRecord>>(emptyList())

    // ----- log --------------------------------------------------------------

    val log = MutableStateFlow<List<LogEntry>>(emptyList())

    @Volatile
    var hooks: TestHooks? = null

    private const val TAG = "Xpulse"
    private val ids = AtomicLong()

    /**
     * All events are appended to filesDir/logs/xpulse.log, so a whole ride
     * survives in one file. The file is rotated when it grows past ~2 MB (the
     * tail is kept), so history persists across launches and stays debuggable.
     */
    @Volatile
    private var logFile: File? = null

    fun attachLogFile(context: Context) {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val file = File(dir, "xpulse.log")
        logFile = file
        // Rotate when large: move the current log aside and start fresh.
        runCatching {
            if (file.exists() && file.length() > 2_000_000L) {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                file.renameTo(File(dir, "xpulse-$stamp.log"))
                // Keep only the newest few rotated logs.
                dir.listFiles { f -> f.name.startsWith("xpulse-") && f.name.endsWith(".log") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(5)
                    ?.forEach { it.delete() }
            }
        }
    }

    fun logFilePath(): String? = logFile?.absolutePath

    /** All log files (current + rotated), newest first. */
    fun logFiles(): List<File> {
        val dir = logFile?.parentFile ?: return emptyList()
        return dir.listFiles { f -> f.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    private fun record(dir: Dir, title: String, detail: String) {
        val id = ids.incrementAndGet()
        val now = System.currentTimeMillis()
        val entry = LogEntry(id, now, dir, title, detail)
        log.update { FrameLog.append(it, id, now, dir, title, detail) }
        logFile?.let { file ->
            runCatching {
                file.appendText(
                    "${FrameLog.stamp(now)} ${dir.glyph} $title" +
                        (if (detail.isBlank()) "" else "\n" + detail.lines().joinToString("\n") { "    $it" }) + "\n"
                )
            }
        }
    }

    fun clearLog() {
        log.value = emptyList()
    }

    private fun both(bytes: ByteArray, status: String? = null) = buildString {
        append(Protocol.printable(bytes))
        append('\n').append(Protocol.hex(bytes))
        if (status != null) append('\n').append(status)
    }

    fun sent(title: String, bytes: ByteArray, status: String? = null) {
        val statusText = status?.let { " · $it" } ?: ""
        Log.d(TAG, "-> $title · ${Protocol.printable(bytes)} · HEX ${Protocol.hex(bytes)}$statusText")
        record(Dir.OUT, title, both(bytes, status))
    }

    fun received(command: Protocol.Console?, bytes: ByteArray) {
        val title = Protocol.describe(bytes)
        Log.d(TAG, "<- $title · ${Protocol.printable(bytes)}")
        lastInboundAt.value = System.currentTimeMillis()
        watchStatusFrame(bytes)
        archiveUniqueFrame(bytes)
        record(Dir.IN, title, both(bytes))
    }

    fun note(title: String, detail: String) {
        Log.d(TAG, "$title · $detail")
        record(Dir.NOTE, title, detail)
    }

    // ----- Maps notification dump --------------------------------------------
    //
    // Every Maps notification posting (even ones that never parse), appended
    // to filesDir/logs/maps-dump.log as it arrives. Like the unique-frame
    // archive this is append-only — never rotated, never trimmed — so a whole
    // route's wording survives until the app is uninstalled. The record is
    // what the parser saw (title/text/bigText/subText) plus the parse outcome,
    // which is exactly what a unit test needs to reproduce a real ride.

    /** One dumped Maps posting; [count] collapses identical back-to-back updates. */
    data class MapsDumpEntry(
        val at: Long,
        val title: String,
        val text: String,
        val bigText: String,
        val subText: String,
        val outcome: String,
        val count: Int = 1,
    ) {
        /** Single line: epochMillis ⇥ outcome ⇥ title ⇥ text ⇥ bigText ⇥ subText. */
        fun line(): String = listOf(at.toString(), outcome, title, text, bigText, subText)
            .joinToString("\t") { it.replace("\n", "\\n").replace("\r", "\\r").replace("\t", " ") }
    }

    /** Distinct Maps postings seen this session, newest last, for the dev screen. */
    val mapsDump = MutableStateFlow<List<MapsDumpEntry>>(emptyList())

    @Volatile
    private var mapsDumpFile: File? = null

    private fun attachMapsDump(context: Context) {
        mapsDumpFile = File(File(context.filesDir, "logs").apply { mkdirs() }, "maps-dump.log")
    }

    /** Where the dump is written; null until [load] has run. */
    fun mapsDumpPath(): String? = mapsDumpFile?.absolutePath

    // ----- cluster render report --------------------------------------------
    //
    // A parked-rider observation: which simulated token was on screen, and
    // what the cluster actually drew for it, typed in the rider's own words.
    // Accumulated in memory until the rider confirms; confirmRenderReport()
    // then dumps the whole batch into the ride log, so it rides along with
    // "Share ride log" without any new files or permissions.

    data class RenderObservation(
        val at: Long,
        val token: String,
        val label: String,
        val saw: String,
        val photo: String? = null,
        val frameHex: String? = null,
    )

    val renderObservations = MutableStateFlow<List<RenderObservation>>(emptyList())

    fun recordRenderObservation(token: String, label: String, saw: String, photo: String? = null, frameHex: String? = null) {
        val entry = RenderObservation(System.currentTimeMillis(), token, label, saw.trim(), photo, frameHex)
        renderObservations.update { it + entry }
    }

    /** Writes the accumulated observations into the log and clears the batch. */
    fun confirmRenderReport() {
        val batch = renderObservations.value
        if (batch.isEmpty()) {
            note("Cluster render report", "nothing observed yet")
            return
        }
        val body = batch.joinToString("\n") { o ->
            "    ${FrameLog.stamp(o.at)} · ${o.token} (${o.label}) → cluster showed: ${o.saw}" +
                (o.photo?.let { " · photo=$it" } ?: "")
        }
        note("Cluster render report · ${batch.size} observation${if (batch.size == 1) "" else "s"}", body)
        renderObservations.value = emptyList()
    }

    fun recordMapsDump(title: String?, text: String?, bigText: String?, subText: String?, outcome: String) {
        val entry = MapsDumpEntry(
            at = System.currentTimeMillis(),
            title = title.orEmpty(),
            text = text.orEmpty(),
            bigText = bigText.orEmpty(),
            subText = subText.orEmpty(),
            outcome = outcome,
        )
        // Maps re-posts the same wording every few hundred ms on a long
        // stretch; collapse identical runs so the dump stays one row per
        // distinct update. Count lives in memory; the file gets one line.
        val last = mapsDump.value.lastOrNull()
        if (last != null && last.title == entry.title && last.text == entry.text &&
            last.bigText == entry.bigText && last.subText == entry.subText &&
            last.outcome == entry.outcome
        ) {
            mapsDump.update { it.dropLast(1) + last.copy(at = entry.at, count = last.count + 1) }
            return
        }
        mapsDump.update { (it + entry).takeLast(200) }
        mapsDumpFile?.let { file ->
            runCatching { file.appendText(entry.line() + "\n") }
        }
    }

    // ----- status-frame watch ------------------------------------------------
    //
    // The cluster sends a six-byte frame (command 0) about every 0.6 s. In
    // every early capture it was identical (params 32 65), so its meaning is
    // unknown. The watch below keeps every distinct payload and reports when
    // it changes, so the next captures can be tied to what the bike was doing.

    /** Every distinct status-frame payload seen this session, in order. */
    val statusVariants = MutableStateFlow<List<String>>(emptyList())

    private var lastStatusHex: String? = null
    private var statusSeen = 0

    /** Called for every inbound frame; only command-0 frames are tracked. */
    fun watchStatusFrame(bytes: ByteArray) {
        val frame = Protocol.parse(bytes) ?: return
        if (frame.command != 0) return
        statusSeen++
        val hex = Protocol.hex(bytes)
        if (hex != lastStatusHex) {
            val before = lastStatusHex
            lastStatusHex = hex
            if (hex !in statusVariants.value) {
                statusVariants.value = statusVariants.value + hex
            }
            note(
                "Status frame changed",
                "${if (before == null) "first seen" else "was $before"} → now $hex · #$statusSeen this session",
            )
        }
    }

    // ----- unique frame archive ---------------------------------------------
    //
    // Every distinct inbound frame the cluster has ever sent, persisted to
    // filesDir/logs/unique-frames.log as it is seen. Unlike xpulse.log this is
    // append-only: never rotated, never trimmed, so the archive survives until
    // the app is uninstalled. The first sighting of each payload records the
    // raw hex; later sightings just bump a counter in memory.

    data class UniqueFrame(val hex: String, val firstSeenAt: Long, val label: String)

    /** All distinct inbound frames ever archived, loaded at startup. */
    val uniqueFrames = MutableStateFlow<List<UniqueFrame>>(emptyList())

    @Volatile
    private var uniqueFile: File? = null

    private fun attachUniqueArchive(context: Context) {
        val file = File(File(context.filesDir, "logs").apply { mkdirs() }, "unique-frames.log")
        uniqueFile = file
        if (!file.exists()) return
        runCatching {
            val loaded = file.readLines().mapNotNull { line ->
                // epochMillis \t hex \t label
                val parts = line.split('\t')
                if (parts.size >= 2) {
                    UniqueFrame(
                        hex = parts[1],
                        firstSeenAt = parts[0].toLongOrNull() ?: 0L,
                        label = parts.getOrElse(2) { "" },
                    )
                } else null
            }
            uniqueFrames.value = loaded
        }
    }

    /** Called for every inbound frame; archives payloads never seen before. */
    private fun archiveUniqueFrame(bytes: ByteArray) {
        val hex = Protocol.hex(bytes)
        if (uniqueFrames.value.any { it.hex == hex }) return
        val entry = UniqueFrame(hex, System.currentTimeMillis(), Protocol.describe(bytes))
        uniqueFrames.value = uniqueFrames.value + entry
        uniqueFile?.let { file ->
            runCatching {
                file.appendText("${entry.firstSeenAt}\t${entry.hex}\t${entry.label}\n")
            }
        }
        note("New unique frame archived", "$hex · ${entry.label} · #${uniqueFrames.value.size} in archive")
    }

    // ----- trip recording ---------------------------------------------------

    fun startTrip(context: Context): Boolean {
        if (!BuildFlags.tripTools) return false
        if (!TripTracker.start(context)) {
            note("Trip not started", "location permission or GPS is unavailable")
            return false
        }
        val active = ActiveTrip(startedAt = System.currentTimeMillis())
        tripRecording.value = true
        activeTrip.value = active
        note("Trip started", "GPS speed and distance recording")
        return true
    }

    fun stopTrip() {
        TripTracker.stop()
        val active = activeTrip.value ?: run { tripRecording.value = false; return }
        tripRecording.value = false
        activeTrip.value = null
        val ended = System.currentTimeMillis()
        val seconds = (ended - active.startedAt) / 1000.0
        val avg = if (seconds > 0) active.distanceMeters / seconds * 3.6 else 0.0
        val record = TripRecord(
            startedAt = active.startedAt,
            endedAt = ended,
            distanceMeters = active.distanceMeters,
            maxSpeedKmh = active.maxSpeedKmh,
            avgSpeedKmh = avg,
        )
        trips.update { listOf(record) + it }
        note(
            "Trip ended",
            "%.1f km · %02d:%02d · max %.0f km/h · avg %.0f km/h".format(
                record.distanceMeters / 1000.0,
                seconds.toLong() / 3600, (seconds.toLong() % 3600) / 60,
                record.maxSpeedKmh, record.avgSpeedKmh,
            ),
        )
        // Persist the GPX track captured during the trip, then clear the
        // in-memory points so the next trip starts clean.
        val recorded = TripTracker.points.toList()
        if (recorded.isNotEmpty()) {
            val file = writeTripGpx(record, recorded)
            if (file != null) {
                note("Trip GPX saved", "${recorded.size} points · ${file.name}")
            }
        }
        TripTracker.points.clear()
        saveTrips()
    }

    /** Writes a trip's GPX into filesDir/trips/; returns the file on success. */
    private fun writeTripGpx(record: TripRecord, points: List<TrackPoint>): File? {
        val context = appContext ?: return null
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(record.startedAt))
        val dir = File(context.filesDir, "trips").apply { mkdirs() }
        val file = File(dir, "trip-$stamp.gpx")
        return runCatching {
            file.writeText(TripTracker.toGpx("Xpulse trip $stamp", points))
            file
        }.onFailure {
            note("Trip GPX failed", it.message ?: "could not write file")
        }.getOrNull()
    }

    /** All saved trip GPX files, newest first. */
    fun tripGpxFiles(): List<File> {
        val dir = appContext?.let { File(it.filesDir, "trips") } ?: return emptyList()
        return dir.listFiles { f -> f.name.endsWith(".gpx") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun tripGpxFile(name: String): File? {
        val dir = appContext?.let { File(it.filesDir, "trips") } ?: return null
        val file = File(dir, name)
        return if (file.exists() && file.parentFile == dir) file else null
    }

    fun onGpsFix(speedKmh: Double, distanceMeters: Double) {
        val active = activeTrip.value ?: return
        activeTrip.value = active.copy(
            distanceMeters = active.distanceMeters + distanceMeters.coerceAtLeast(0.0),
            maxSpeedKmh = maxOf(active.maxSpeedKmh, speedKmh),
            speedKmh = speedKmh,
            hasFix = true,
        )
    }

    // ----- persistence ------------------------------------------------------

    private const val PREFS = "xpulse"

    private var appContext: Context? = null

    /** The rider's own name for the bike, shown instead of the raw cluster name. */
    val bikeName = MutableStateFlow("")

    /** The UI accent, one of the Xpulse 210 paint codes (or plain monochrome). */
    val accent = MutableStateFlow(com.xpulse.ride.ui.Accent.MONO)

    /** The cluster's advertised name, kept separately from the rider's label. */
    private var clusterName: String? = null

    fun load(context: Context) {
        appContext = context.applicationContext
        attachLogFile(context)
        attachUniqueArchive(context)
        attachMapsDump(context)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        mapsNavigationEnabled.value = p.getBoolean("mapsNavigation", false)
        devViewEnabled.value = p.getBoolean("devView", false)
        bikeName.value = p.getString("bikeName", "") ?: ""
        accent.value = com.xpulse.ride.ui.Accent.byId(p.getString("accent", null))
        mirror.value = Mirror(
            battery = p.getBoolean("battery", true),
            incomingCalls = p.getBoolean("incomingCalls", true),
            missedCalls = p.getBoolean("missedCalls", true),
            unreadSms = p.getBoolean("unreadSms", true),
            music = p.getBoolean("music", true),
        )
        val mac = p.getString("mac", null)
        if (mac != null) {
            val advertised = p.getString("name", mac) ?: mac
            clusterName = advertised
            val display = bikeName.value.ifBlank { advertised }
            console.value = Found(display, mac, 0)
        }
        trips.value = loadTrips()
    }

    fun remember(context: Context, device: Found) {
        clusterName = device.name
        val display = bikeName.value.ifBlank { device.name }
        console.value = device.copy(name = display)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("mac", device.mac)
            .putString("name", device.name)
            .apply()
    }

    /** Sets the rider's label for the bike; blank clears it back to the advertised name. */
    fun saveBikeName(context: Context, name: String) {
        val trimmed = name.trim()
        bikeName.value = trimmed
        val mac = console.value?.mac
        if (mac != null) {
            val advertised = clusterName ?: mac
            console.value = Found(trimmed.ifBlank { advertised }, mac, console.value?.rssi ?: 0)
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("bikeName", trimmed)
            .apply()
    }

    fun forget(context: Context) {
        console.value = null
        clusterName = null
        link.value = LinkState.IDLE
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("mac").remove("name").apply()
    }

    fun saveMirror(context: Context, value: Mirror) {
        mirror.value = value
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("battery", value.battery)
            .putBoolean("incomingCalls", value.incomingCalls)
            .putBoolean("missedCalls", value.missedCalls)
            .putBoolean("unreadSms", value.unreadSms)
            .putBoolean("music", value.music)
            .apply()
    }

    fun saveMapsNavigation(context: Context, enabled: Boolean) {
        mapsNavigationEnabled.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("mapsNavigation", enabled)
            .apply()
    }

    fun saveDevView(context: Context, enabled: Boolean) {
        devViewEnabled.value = enabled
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("devView", enabled)
            .apply()
    }

    fun saveAccent(context: Context, choice: com.xpulse.ride.ui.Accent) {
        accent.value = choice
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("accent", choice.id)
            .apply()
    }

    private fun tripsFile(): File? = appContext?.let { File(it.filesDir, "trips.json") }

    private fun saveTrips() {
        val file = tripsFile() ?: return
        val json = trips.value.take(100).joinToString("\n") { t ->
            """{"s":${t.startedAt},"e":${t.endedAt},"d":${"%.1f".format(t.distanceMeters)},"m":${"%.1f".format(t.maxSpeedKmh)},"a":${"%.1f".format(t.avgSpeedKmh)}}"""
        }
        runCatching { file.writeText(json + "\n") }
    }

    private fun loadTrips(): List<TripRecord> {
        val file = tripsFile() ?: return emptyList()
        if (!file.exists()) return emptyList()
        val number = Regex(""""([sdeam])":([0-9.]+)""")
        return runCatching {
            file.readLines().mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val values = number.findAll(line).associate { it.groupValues[1] to it.groupValues[2].toDouble() }
                TripRecord(
                    startedAt = values["s"]?.toLong() ?: return@mapNotNull null,
                    endedAt = values["e"]?.toLong() ?: 0L,
                    distanceMeters = values["d"] ?: 0.0,
                    maxSpeedKmh = values["m"] ?: 0.0,
                    avgSpeedKmh = values["a"] ?: 0.0,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun tripLabel(record: TripRecord): String {
        val start = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(record.startedAt))
        val seconds = (record.endedAt - record.startedAt) / 1000L
        return "%s · %.1f km · %02d:%02d · max %.0f km/h · avg %.0f km/h".format(
            start, record.distanceMeters / 1000.0, seconds / 3600, (seconds % 3600) / 60,
            record.maxSpeedKmh, record.avgSpeedKmh,
        )
    }

    /** Live count of GPS points captured so far in the active trip. */
    fun tripPointCount(): Int = TripTracker.points.size
}
