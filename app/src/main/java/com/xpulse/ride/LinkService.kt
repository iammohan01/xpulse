package com.xpulse.ride

import android.annotation.SuppressLint
import android.Manifest
import android.app.Notification
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.telephony.TelephonyManager
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import android.provider.ContactsContract

/**
 * Holds the GATT link for as long as the app is meant to be mirroring. The link
 * dies with the process otherwise, which is the whole reason this is a
 * foreground service rather than something the activity owns.
 */
@SuppressLint("MissingPermission")
class LinkService : Service(), TestHooks {

    companion object {
        const val ACTION_START = "com.xpulse.ride.START"
        const val ACTION_STOP = "com.xpulse.ride.STOP"
        const val ACTION_CONNECT = "com.xpulse.ride.CONNECT"
        const val EXTRA_MAC = "mac"

        /** How long a quiet Maps route still counts as active guidance. */
        private const val NAV_STALE_MS = 3 * 60_000L

        /**
         * How long the arrival cue gets the cluster to itself. Maps removes
         * its navigation notification almost immediately after arrival, so
         * this timer — not the heartbeat — is what puts the idle page back.
         */
        private const val ARRIVAL_HOLD_MS = 45_000L

        private const val CHANNEL = "link"
        private const val NOTIFICATION = 1

        fun start(context: Context, mac: String) {
            context.startForegroundService(
                Intent(context, LinkService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_MAC, mac)
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, LinkService::class.java).setAction(ACTION_STOP)
            )
        }

    }

    private val main = Handler(Looper.getMainLooper())

    /** Separate so cancelling the ring repeat never cancels a pending reconnect. */
    private val ring = Handler(Looper.getMainLooper())

    /** Call-page clock has a separate timer from incoming-ring retransmission. */
    private val callPage = Handler(Looper.getMainLooper())

    /** Also separate: the battery heartbeat outlives both of the above. */
    private val beat = Handler(Looper.getMainLooper())
    private lateinit var client: TioClient
    private lateinit var scanner: Scanner

    private var mac: String? = null
    private var attempt = 0
    private var stopping = false
    private var background = false

    /**
     * Bumped for every dial-out, so a watchdog posted by an older attempt can
     * tell it is stale and leave a newer one alone.
     */
    private var connectGeneration = 0

    private var lastBucket: Char? = null
    private var lastMapsFrame: String? = null

    /** Bumped per arrival, so a restore posted by an older arrival cannot fire late. */
    private var arrivalGeneration = 0
    private var missed = 0
    private var unread = 0
    private var ringingNumber: String? = null
    private var ringingCaller: String? = null
    private var answered = false
    private var activeCallStartedAt: Long? = null
    private var activeCallNumber = ""
    private var activeCallOutgoing = false
    private var activeCallTick: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scanner = Scanner(this)
        client = TioClient(this, ::onLinkState, ::onConsoleCommand, ::onClientLog)
        registerSources()
        Ride.hooks = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotice()
        when (intent?.action) {
            ACTION_START -> {
                stopping = false
                mac = intent.getStringExtra(EXTRA_MAC) ?: Ride.console.value?.mac
                attempt = 0
                background = false
                missed = 0
                unread = 0
                lastBucket = null
                lastMapsFrame = null
                connect()
            }

            ACTION_STOP -> {
                stopping = true
                background = false
                stopHeartbeat()
                stopActiveCallPage(sendClear = false)
                client.close()
                Ride.link.value = LinkState.IDLE
                stopSelf()
            }

            // The notification's Connect button: the only way a link is asked
            // for once the service has stopped dialling out on its own.
            ACTION_CONNECT -> {
                if (Ride.link.value == LinkState.LINKED) return START_STICKY
                attempt = 0
                background = false
                main.removeCallbacksAndMessages(null)
                Ride.note("Connect asked", "from the notification")
                connect()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (Ride.hooks === this) Ride.hooks = null
        main.removeCallbacksAndMessages(null)
        ring.removeCallbacksAndMessages(null)
        callPage.removeCallbacksAndMessages(null)
        beat.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(receiver) }
        client.close()
        scanner.stop()
        super.onDestroy()
    }

    // ----- link -------------------------------------------------------------

    private fun onClientLog(title: String, detail: String) = main.post {
        Ride.note(title, detail)
    }

    private fun connect() {
        val address = mac ?: return
        if (!scanner.bluetoothOn) {
            // Nothing can be attempted with the radio off. Nothing is armed
            // either: the Connect action on the notification is how a link is
            // asked for once the radio is back.
            Ride.note("Bluetooth off", "turn it on, then tap Connect")
            Ride.link.value = LinkState.DOWN
            refreshForegroundNotice()
            return
        }
        val device = scanner.device(address)
        if (device == null) {
            Ride.note("Cannot resolve device", "$address — tap Connect to try again")
            Ride.link.value = LinkState.DOWN
            refreshForegroundNotice()
            return
        }
        Ride.link.value = LinkState.CONNECTING

        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            client.connect(device)
            armConnectWatchdog()
            return
        }

        // The cluster shows a six digit passkey on the odometer line and
        // refuses unencrypted access, so an unbonded GATT connect can only
        // fail. Bond first and let the bond broadcast drive the connect.
        //
        // createBond returns false while the previous ACL is still tearing
        // down, which is exactly the state a reconnect arrives in. Connecting
        // anyway, as this used to, left the link stuck at CONNECTING forever.
        client.close()
        Ride.note("Pairing", "look for a six digit code on the console")
        if (!device.createBond()) {
            Ride.note("Pairing not accepted yet", "the previous link is still closing")
            scheduleReconnect()
            return
        }
        armConnectWatchdog()
    }

    /**
     * A direct GATT dial gives up after about thirty seconds and sometimes
     * says nothing at all. When that silence runs out, the link is declared
     * not available and the notification goes back to offering Connect.
     */
    private fun armConnectWatchdog() {
        val generation = ++connectGeneration
        main.postDelayed({
            if (generation != connectGeneration || stopping) return@postDelayed
            if (Ride.link.value != LinkState.CONNECTING) return@postDelayed
            Ride.note("Console not available", "no answer after thirty seconds — tap Connect to try again")
            client.close()
            Ride.link.value = LinkState.DOWN
            refreshForegroundNotice()
        }, 30_000L)
    }

    private fun onAdapterState(state: Int) {
        when (state) {
            BluetoothAdapter.STATE_ON -> {
                if (stopping || mac == null) return
                // Nothing auto-dials: the user taps Connect when ready.
                Ride.note("Bluetooth on", "tap Connect on the notification")
                refreshForegroundNotice()
            }

            BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                background = false
                main.removeCallbacksAndMessages(null)
                client.close()
                stopRinging()
                stopHeartbeat()
                Ride.link.value = LinkState.DOWN
                refreshForegroundNotice()
            }
        }
    }

    private fun onBondState(device: BluetoothDevice, state: Int) {
        if (!device.address.equals(mac, ignoreCase = true)) return
        when (state) {
            BluetoothDevice.BOND_BONDED -> {
                Ride.note("Paired", device.address)
                client.connect(device)
            }

            BluetoothDevice.BOND_NONE -> {
                Ride.note("Pairing failed", "wrong code, or the console gave up")
                Ride.link.value = LinkState.DOWN
                if (!stopping) scheduleReconnect()
            }
        }
    }

    private fun onLinkState(state: TioClient.State) = main.post {
        when (state) {
            TioClient.State.CONNECTING -> Ride.link.value = LinkState.CONNECTING

            TioClient.State.READY -> {
                attempt = 0
                connectGeneration++
                background = false
                Ride.link.value = LinkState.LINKED
                refreshForegroundNotice()
                lastBucket = null
                pushBattery()
                pushCounts()
                startHeartbeat()
                if (Ride.mapsNavigationEnabled.value) {
                    Ride.mapsNavigation.value?.let(::forwardMapsNavigation)
                }
                if (Ride.mirror.value.music) {
                    MapsNotificationListener.republishActiveMedia()
                }
            }

            TioClient.State.NO_SERVICE -> {
                Ride.note("No Terminal I/O service", "this device is not a console")
                Ride.link.value = LinkState.DOWN
            }

            TioClient.State.DISCONNECTED -> {
                connectGeneration++
                Ride.link.value = LinkState.DOWN
                refreshForegroundNotice()
                lastMapsFrame = null
                stopRinging()
                stopActiveCallPage(sendClear = false)
                stopHeartbeat()
                if (stopping) return@post
                scheduleReconnect()
            }
        }
    }

    /**
     * One quick direct retry for a momentary blip. If the console is not
     * there, that is it: nothing keeps dialling or polls the adapter. The
     * service waits idle with a Connect action on its notification, and the
     * link only comes up when the user taps it — or when the ignition was on
     * all along and the direct retry happens to catch it.
     */
    private fun scheduleReconnect() {
        attempt++
        if (attempt > 1) {
            armBackground()
            return
        }
        main.postDelayed({ if (!stopping) connect() }, 2_000L)
    }

    private fun armBackground() {
        val device = mac?.let { scanner.device(it) }
        background = false
        if (device == null) {
            // The adapter could not hand back a device, usually because it is
            // still coming up. The user retries from the notification.
            Ride.note("Console not reachable", "the adapter has no device for $mac — tap Connect to try again")
        } else {
            Ride.note("Console not reachable", "tap Connect on the notification to try again")
        }
        refreshForegroundNotice()
    }

    private fun onConsoleCommand(command: Protocol.Console?, bytes: ByteArray) = main.post {
        Ride.received(command, bytes)
        if (command != null) handleConsoleCommand(command)
    }

    @SuppressLint("MissingPermission")
    private fun handleConsoleCommand(command: Protocol.Console) {
        val audio = getSystemService(AudioManager::class.java)
        when (command) {
            Protocol.Console.ANSWER_CALL -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    runCatching { getSystemService(TelecomManager::class.java).acceptRingingCall() }
                        .onFailure { Ride.note("Answer call failed", it.message ?: "TelecomManager error") }
                } else {
                    Ride.note("Answer call ignored", "ANSWER_PHONE_CALLS permission is not granted")
                }
            }
            Protocol.Console.END_CALL -> {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ANSWER_PHONE_CALLS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    runCatching { getSystemService(TelecomManager::class.java).endCall() }
                        .onFailure { Ride.note("End call failed", it.message ?: "TelecomManager error") }
                } else {
                    Ride.note("End call ignored", "ANSWER_PHONE_CALLS permission is not granted")
                }
            }
            Protocol.Console.PLAY_PAUSE,
            Protocol.Console.NEXT_TRACK,
            Protocol.Console.PREV_TRACK -> MapsNotificationListener.dispatchMediaControl(command)

            Protocol.Console.MUTE ->
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)

            Protocol.Console.CALL_VOLUME_UP ->
                audio.adjustStreamVolume(AudioManager.STREAM_VOICE_CALL, AudioManager.ADJUST_RAISE, 0)

            Protocol.Console.CALL_VOLUME_DOWN ->
                audio.adjustStreamVolume(AudioManager.STREAM_VOICE_CALL, AudioManager.ADJUST_LOWER, 0)

            Protocol.Console.MUSIC_VOLUME_UP ->
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)

            Protocol.Console.MUSIC_VOLUME_DOWN ->
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)

            else -> Unit
        }
    }

    private fun send(title: String, bytes: ByteArray) {
        if (Ride.link.value != LinkState.LINKED) return
        val queued = client.send(bytes)
        Ride.sent(title, bytes, if (queued) "queued to GATT" else "not queued: no GATT client")
    }

    // ----- what gets mirrored ----------------------------------------------

    /**
     * Re-states the badges after a link comes up, for whatever is switched on.
     *
     * The cluster decides what to show from what it is sent after a fresh
     * link, and there is no frame that retracts something already on the dial.
     * That is why the toggles are only editable while disconnected: they take
     * effect here, on the next connect.
     */
    private fun pushCounts() {
        val mirror = Ride.mirror.value
        if (mirror.missedCalls && missed > 0) {
            send("$missed missed call${if (missed == 1) "" else "s"}", Protocol.missedCalls(missed))
        }
        if (mirror.unreadSms && unread > 0) {
            send("$unread unread message${if (unread == 1) "" else "s"}", Protocol.unreadSms(unread))
        }
    }

    /**
     * @param force sends even when the bucket has not moved.
     *
     * The bucket check exists so a battery that drifts 58 to 57 does not
     * chatter at the console. It also meant the level was stated exactly once
     * per link: the cluster shows one thing at a time, so the first call or
     * message alert replaced the battery and nothing ever put it back. The
     * heartbeat below is what forces it.
     */
    private fun pushBattery(force: Boolean = false) {
        if (!Ride.mirror.value.battery) return
        val percent = batteryPercent() ?: return
        val bucket = Protocol.batteryBucket(percent)
        if (!force && bucket == lastBucket) return
        lastBucket = bucket
        val frame = Protocol.musicBattery(percent)
        send("Battery level $percent% (music)", frame)
        // The Hero app states this frame twice, at 2 s and 5 s.
        main.postDelayed({ send("Battery level $percent% (music, 2s)", frame) }, 2_000L)
        main.postDelayed({ send("Battery level $percent% (music, 5s)", frame) }, 5_000L)
    }

    /**
     * Re-states the active page every half minute, so the dial comes back on
     * its own after an alert has had its turn. Skipped while a call is
     * ringing, which has its own once a second repeat and should not be
     * interrupted.
     *
     * The cluster shows one thing at a time, so any frame we send replaces
     * what is on screen. While a Maps route is fresh, that means the
     * heartbeat must re-state the navigation frame — pushing the battery
     * instead would blank the guidance on long straight stretches where Maps
     * goes quiet. Only after the route has been silent for [NAV_STALE_MS]
     * does the battery get its slot back.
     */
    private fun startHeartbeat() {
        stopHeartbeat()
        beat.postDelayed(object : Runnable {
            override fun run() {
                if (ringingNumber == null && activeCallTick == null) {
                    val nav = Ride.mapsNavigation.value
                    // Arrival and re-route are events, not states to hold:
                    // re-stating H every half minute would pin the flag
                    // forever, and re-stating B would leave a stalled
                    // recalculation showing RE-ROUTE for minutes. The
                    // heartbeat leaves both alone entirely.
                    val event = nav?.fields?.direction == "H" || nav?.fields?.direction == "B"
                    val fresh = nav != null &&
                        System.currentTimeMillis() - nav.receivedAtMillis <= NAV_STALE_MS
                    if (fresh && !event && Ride.mapsNavigationEnabled.value && nav != null) {
                        // Re-send even an identical frame: the point is to put
                        // the page back, not to deliver new information.
                        lastMapsFrame = null
                        forwardMapsNavigation(nav)
                    } else {
                        pushBattery(force = true)
                    }
                }
                beat.postDelayed(this, 30_000L)
            }
        }, 30_000L)
    }

    private fun stopHeartbeat() = beat.removeCallbacksAndMessages(null)

    private fun batteryPercent(): Int? {
        val status = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return level * 100 / scale
    }

    private fun startRinging(number: String) {
        ringingNumber = number
        ringingCaller = contactName(number) ?: number.ifBlank { "Unknown" }
        answered = false
        if (!Ride.mirror.value.incomingCalls) return
        val tick = object : Runnable {
            override fun run() {
                val current = ringingCaller ?: return
                send("Incoming call (music)", Protocol.musicRinging(current))
                ring.postDelayed(this, 1_000L)
            }
        }
        ring.post(tick)
    }

    private fun stopRinging(clearMusicPage: Boolean = true) {
        val wasRinging = ringingNumber != null
        ringingNumber = null
        ringingCaller = null
        ring.removeCallbacksAndMessages(null)
        // The music tier shows calls on a page that has to be cleared by hand.
        if (clearMusicPage && wasRinging) {
            send("Clear call page", Protocol.musicCallCleared())
        }
    }

    private fun startActiveCallPage(number: String, outgoing: Boolean) {
        stopActiveCallPage(sendClear = false)
        activeCallNumber = number.ifBlank { "Unknown" }
        activeCallOutgoing = outgoing
        activeCallStartedAt = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                val started = activeCallStartedAt ?: return
                if (Ride.link.value != LinkState.LINKED) return
                val elapsed = ((System.currentTimeMillis() - started) / 1000L)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                val audio = getSystemService(AudioManager::class.java)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).coerceAtLeast(1)
                val level = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) * 100 / max
                val frame = if (activeCallOutgoing) {
                    Protocol.musicOutgoingCall(activeCallNumber, elapsed, Protocol.musicVolumeCode(level))
                } else {
                    Protocol.musicCallActive(activeCallNumber, elapsed, Protocol.musicVolumeCode(level))
                }
                send(
                    if (activeCallOutgoing) "Outgoing call page (music)" else "Active call page (music)",
                    frame,
                )
                callPage.postDelayed(this, 1_000L)
            }
        }
        activeCallTick = tick
        callPage.post(tick)
    }

    private fun stopActiveCallPage(sendClear: Boolean) {
        val wasActive = activeCallTick != null
        activeCallTick?.let(callPage::removeCallbacks)
        activeCallTick = null
        activeCallStartedAt = null
        if (wasActive && sendClear) {
            send("Clear call page", Protocol.musicCallCleared())
        }
    }

    private fun contactName(number: String): String? {
        if (number.isBlank() ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return null

        val lookup = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(number),
        )
        return runCatching {
            contentResolver.query(
                lookup,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.trim()?.takeIf(String::isNotEmpty)
                else null
            }
        }.onFailure {
            Ride.note("Caller name lookup failed", it.message ?: "contacts unavailable")
        }.getOrNull()
    }

    private fun onPhoneState(state: String?, number: String?) {
        when (state) {
            TelephonyManager.EXTRA_STATE_RINGING ->
                if (ringingNumber == null) startRinging(number.orEmpty())

            TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                val wasRinging = ringingNumber != null
                val activeNumber = ringingCaller ?: ringingNumber ?: number.orEmpty()
                answered = true
                stopRinging(clearMusicPage = false)
                if (Ride.mirror.value.incomingCalls) {
                    startActiveCallPage(activeNumber, outgoing = !wasRinging)
                }
            }

            TelephonyManager.EXTRA_STATE_IDLE -> {
                val wasRinging = ringingNumber != null
                stopRinging()
                stopActiveCallPage(sendClear = true)
                if (wasRinging && !answered && Ride.mirror.value.missedCalls) {
                    missed++
                    send("$missed missed call${if (missed == 1) "" else "s"}", Protocol.missedCalls(missed))
                }
                answered = false
            }
        }
    }

    private fun onSms() {
        if (!Ride.mirror.value.unreadSms) return
        unread++
        send("$unread unread message${if (unread == 1) "" else "s"}", Protocol.unreadSms(unread))
    }

    // ----- test screen ------------------------------------------------------

    override fun transmit(title: String, bytes: ByteArray) {
        main.post {
            // Not gated on LINKED: the point is to try frames while the link is
            // still settling, and to see the write rejected if there is no link.
            val queued = client.send(bytes)
            Ride.sent(
                title,
                bytes,
                if (queued) "queued to GATT; console display unconfirmed"
                else "not queued: no GATT client",
            )
        }
    }

    override fun mapsNavigation(update: MapsNavigation) {
        main.post {
            Ride.mapsNavigation.value = update
            when {
                !Ride.mapsNavigationEnabled.value ->
                    Ride.note("Maps navigation held", "forwarding is disabled")
                !update.etaAvailable && update.fields.direction !in setOf("H", "G", "B") ->
                    Ride.note("Maps navigation not sent", "Maps notification did not expose an ETA")
                Ride.link.value != LinkState.LINKED ->
                    Ride.note("Maps navigation waiting", "TIO link is not ready")
                else -> forwardMapsNavigation(update)
            }
        }
    }

    override fun mapsNavigationEnded() {
        main.post {
            lastMapsFrame = null
            // The arrival cue is the one page that survives Maps dismissing
            // its notification; its own hold timer restores the cluster.
            if (Ride.mapsNavigation.value?.fields?.direction == "H") {
                Ride.note("Navigation ended", "arrival cue is holding the cluster")
                return@post
            }
            arrivalGeneration++
            if (Ride.link.value != LinkState.LINKED) return@post
            // The cluster holds the last navigation page; re-stating the battery
            // is the known way to take it back to its idle display.
            pushBattery(force = true)
            Ride.note("Cluster restored", "battery re-stated after navigation ended")
        }
    }

    private fun forwardMapsNavigation(update: MapsNavigation) {
        if (!Ride.mapsNavigationEnabled.value || Ride.link.value != LinkState.LINKED) return
        // A re-stated frame older than two minutes is stale guidance — unless
        // it is the arrival cue, which is triggered by the arrival event
        // itself rather than by Maps notification freshness.
        if (update.fields.direction != "H" &&
            System.currentTimeMillis() - update.receivedAtMillis > 120_000L
        ) {
            Ride.note("Maps navigation not sent", "last Maps notification is older than two minutes")
            return
        }
        if (!update.etaAvailable && update.fields.direction !in setOf("H", "G", "B")) {
            Ride.note("Maps navigation not sent", "Maps notification did not expose an ETA")
            return
        }
        val bytes = Protocol.navigation(update.fields, extended = true)
        val signature = Protocol.hex(bytes)
        if (signature == lastMapsFrame) return
        lastMapsFrame = signature
        Ride.note(
            "Maps maneuver",
            "${update.instruction} · ${update.parseNote} · extended Hero frame",
        )
        send("Google Maps navigation", bytes)
        if (update.fields.direction == "H") holdArrivalPage()
    }

    /**
     * Maps dismisses its navigation notification within a second or two of
     * arrival, and [mapsNavigationEnded] would otherwise restore the idle
     * page before the rider ever sees the cue. Hold the arrival page for
     * [ARRIVAL_HOLD_MS], then put the cluster back; a maneuver that arrives
     * in between (Maps can auto-start the next leg) cancels the hold.
     */
    private fun holdArrivalPage() {
        val generation = ++arrivalGeneration
        main.postDelayed({
            if (generation != arrivalGeneration || stopping) return@postDelayed
            lastMapsFrame = null
            Ride.mapsNavigation.value = null
            if (Ride.link.value == LinkState.LINKED) {
                pushBattery(force = true)
            }
            Ride.note("Arrival hold ended", "cluster restored after the arrival cue")
        }, ARRIVAL_HOLD_MS)
    }

    override fun phone(state: String, number: String?) {
        main.post { onPhoneState(state, number) }
    }

    override fun sms() {
        main.post { onSms() }
    }

    override fun battery() {
        main.post { pushBattery(force = true) }
    }

    override fun resetCounts() {
        main.post {
            missed = 0
            unread = 0
            Ride.note("Counters reset", "missed calls and messages are back to zero")
        }
    }

    override fun grantCredits() {
        main.post { client.regrant() }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> pushBattery()

                TelephonyManager.ACTION_PHONE_STATE_CHANGED -> onPhoneState(
                    intent.getStringExtra(TelephonyManager.EXTRA_STATE),
                    @Suppress("DEPRECATION")
                    intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER),
                )

                "android.provider.Telephony.SMS_RECEIVED" -> onSms()

                "com.xpulse.ride.DEBUG_SEND" -> {
                    val text = intent.getStringExtra("text").orEmpty().replace("\\n", "\n")
                    send("probe", text.toByteArray(Charsets.US_ASCII))
                }

                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    onAdapterState(intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1))

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = IntentCompat.getParcelableExtra(
                        intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java
                    )
                    if (device != null) {
                        onBondState(device, intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1))
                    }
                }
            }
        }
    }

    private fun registerSources() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction("com.xpulse.ride.DEBUG_SEND")
            addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED)
            addAction("android.provider.Telephony.SMS_RECEIVED")
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    // ----- the badge that keeps us alive ------------------------------------

    private fun startForegroundNotice() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Console link", NotificationManager.IMPORTANCE_LOW)
                    .apply { setShowBadge(false) }
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION, buildNotice(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } else {
            startForeground(NOTIFICATION, buildNotice())
        }
    }

    /** Keeps the ongoing notice in step with the bike name and link state. */
    private fun refreshForegroundNotice() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, buildNotice())
    }

    private fun buildNotice(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val state = when (Ride.link.value) {
            LinkState.LINKED -> "Connected"
            LinkState.CONNECTING -> "Connecting…"
            LinkState.DOWN -> "Not available"
            else -> "Not connected"
        }
        val bike = Ride.console.value?.name
        val builder = Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(if (bike != null) "$bike · $state" else state)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(open)
            .setOngoing(true)

        // The service never dials out on its own beyond one blip retry, so a
        // dead link is dead until this button is tapped.
        if (Ride.link.value != LinkState.LINKED && Ride.link.value != LinkState.CONNECTING) {
            val connectIntent = PendingIntent.getService(
                this, 1,
                Intent(this, LinkService::class.java).setAction(ACTION_CONNECT),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(
                Notification.Action.Builder(null, "Connect", connectIntent).build()
            )
        }
        return builder.build()
    }
}
