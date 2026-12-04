package com.xpulse.ride

import android.app.Notification
import android.content.ComponentName
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Opt-in bridge from Google Maps' ongoing navigation notification to Hero's
 * TIO navigation frame. Unrelated notifications are ignored and never logged.
 */
class MapsNotificationListener : NotificationListenerService() {

    companion object {
        const val MAPS_PACKAGE = "com.google.android.apps.maps"

        @Volatile
        private var activeListener: MapsNotificationListener? = null

        fun dispatchMediaControl(command: Protocol.Console) {
            activeListener?.controlMedia(command)
                ?: Ride.note("Media control unavailable", "enable Notification Access first")
        }

        fun republishActiveMedia() {
            activeListener?.let { listener ->
                listener.lastMusicFrame = null
                listener.activeNotifications
                    ?.filter { listener.isMediaNotification(it.notification) }
                    ?.forEach(listener::processMedia)
            }
        }

        /**
         * The health watchdog's probe: is a Maps navigation notification in
         * the shade right now, per the listener's own view? Null means the
         * listener is not connected, so it has no view at all.
         */
        fun mapsNotificationVisible(): Boolean? {
            val listener = activeListener ?: return null
            return runCatching {
                listener.activeNotifications?.any { it.packageName == MAPS_PACKAGE }
            }.getOrNull()
        }
    }

    private var lastMapsText: String? = null
    private var lastMusicFrame: String? = null
    private var mapsMissCount = 0

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeListener = this
        Ride.mapsNotificationAccess.value = true
        Ride.note("Notification access", "listener connected")
        // A reconnect after a suspected death is reported as a recovery; the
        // suspect latch itself only clears when a live Maps posting arrives.
        if (Ride.listenerSuspect.value) {
            Ride.note("Notification access recovered", "listener reconnected after a suspected death")
        }
        // If Maps was navigating while the listener was dead, it will not
        // re-post on its own (the wording is unchanged), so no callback is
        // coming. Pull the current shade contents ourselves and process the
        // Maps entry as if it had just posted.
        val maps = activeNotifications?.firstOrNull { it.packageName == MAPS_PACKAGE }
        if (maps != null && Ride.mapsNavigation.value == null) {
            Handler(Looper.getMainLooper()).post { processMaps(maps) }
        }
        activeNotifications?.forEach { sbn ->
            when {
                sbn.packageName == MAPS_PACKAGE -> processMaps(sbn)
                isMediaNotification(sbn.notification) -> processMedia(sbn)
            }
        }
    }

    override fun onListenerDisconnected() {
        if (activeListener === this) activeListener = null
        Ride.mapsNotificationAccess.value = false
        // Loud, not silent: a mid-route disconnect is exactly the failure the
        // rider otherwise only notices when a turn arrow never arrives.
        if (Ride.mapsNavigation.value != null) {
            Ride.listenerSuspect.value = true
            Ride.note(
                "Maps listener lost mid-route",
                "Android unbound the notification listener while navigation state was active; " +
                    "no Maps updates will arrive until it re-binds — toggle notification access if this persists",
            )
        } else {
            Ride.note("Notification access", "listener disconnected")
        }
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        when {
            sbn.packageName == MAPS_PACKAGE -> processMaps(sbn)
            isMediaNotification(sbn.notification) -> processMedia(sbn)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == MAPS_PACKAGE &&
            sbn.notification.category == Notification.CATEGORY_NAVIGATION
        ) {
            onNavigationEnded()
        }
    }

    /** Maps dismissed its navigation notification: the route is over. */
    private fun onNavigationEnded() {
        lastMapsText = null
        Ride.listenerSuspect.value = false
        Ride.mapsNavigation.value = null
        Ride.mapsNotificationPreview.value = null
        Ride.note("Navigation ended", "Maps closed the route; clearing the cluster")
        Ride.hooks?.mapsNavigationEnded()
    }

    private fun processMaps(sbn: StatusBarNotification) {
        // Any live Maps posting is proof the listener works: clear the
        // suspect latch the watchdog may have raised, and stamp the fact.
        Ride.lastMapsPostingAt.value = System.currentTimeMillis()
        Ride.noteMapsLivePosting()
        if (Ride.listenerSuspect.value) {
            Ride.listenerSuspect.value = false
            Ride.note("Maps listener recovered", "postings are arriving again")
        }
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val progress = if (extras.containsKey(Notification.EXTRA_PROGRESS)) {
            "${extras.getInt(Notification.EXTRA_PROGRESS)}/${extras.getInt(Notification.EXTRA_PROGRESS_MAX)}" +
                if (extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) " indeterminate" else ""
        } else {
            "none"
        }
        val raw = listOfNotNull(title, text, bigText, subText)
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .joinToString(" · ")
        Ride.note(
            "Maps notification diagnostics",
            "postedAt=${sbn.postTime} category=${sbn.notification.category ?: "none"} " +
                "progress=$progress forwarding=${Ride.mapsNavigationEnabled.value} link=${Ride.link.value}; " +
                listOfNotNull(
                    diagnosticField("title", title),
                    diagnosticField("text", text),
                    diagnosticField("bigText", bigText),
                    diagnosticField("subText", subText),
                ).joinToString(" "),
        )
        if (raw.isEmpty()) return
        Ride.mapsNotificationPreview.value = MapsNotificationPreview(
            title = title?.trim()?.takeIf(String::isNotEmpty),
            text = text?.trim()?.takeIf(String::isNotEmpty),
            bigText = bigText?.trim()?.takeIf(String::isNotEmpty),
            subText = subText?.trim()?.takeIf(String::isNotEmpty),
        )
        if (raw == lastMapsText) return
        lastMapsText = raw

        val update = MapsNavigationParser.parse(title, text, bigText, subText)
        // Dump every distinct posting before any gating: the point of the
        // dump is an exact record of what Maps showed, parseable or not.
        Ride.recordMapsDump(title, text, bigText, subText, outcome = dumpOutcome(update))
        if (update == null) {
            val candidate = listOfNotNull(title, text, bigText, subText).joinToString(" ")
            Ride.note(
                "Maps parse result",
                "not parsed; maneuver=${MapsNavigationParser.directionToken(candidate) ?: "none"}; " +
                    "raw=$raw",
            )
            val carried = Ride.mapsNavigation.value
            if (carried != null) {
                // An unparseable update mid-route — distance/ETA-only text is
                // typical on long straight stretches — is not a reason to drop
                // guidance. Clearing here used to hand the console back to the
                // battery page at the next heartbeat, which looked like the
                // navigation link had disconnected. Keep the last maneuver and
                // refresh its timestamp so the heartbeat keeps re-stating it;
                // a genuine route end still arrives via onNotificationRemoved.
                //
                // One exception: Maps' collapsed arrival title ("Arriving" /
                // "Arrived at Home") has no cue the parser accepts. The
                // wording check runs against the TITLE ONLY — every Maps
                // notification carries "Arrive 6:44 pm" in its subText, which
                // used to flip any unparseable mid-route update (notably
                // "Rerouting...") into a fake arrival. A near-zero distance
                // anywhere in the text remains the second tell.
                val titleSaysArrival = Regex("""(?i)\b(?:arriving?|arrived?|destination)\b""")
                    .containsMatchIn(title.orEmpty())
                // The distance fallback is title/text only: hazard alerts
                // ("Crash 0 m ahead") can share the shade with the nav
                // posting, and the subText always carries the ETA line, so
                // neither is allowed to flip the cluster to the flag.
                val arrivalDistance = titleSaysArrival ||
                    Regex("""(?i)\b0(?:[.,]\d)?\s*(?:km|kilometers?|m|meters?|mi|miles?|ft|feet)\b""")
                        .containsMatchIn(listOfNotNull(title, text, bigText).joinToString(" "))
                if (arrivalDistance) {
                    val arrival = carried.copy(
                        instruction = "Arrived at destination",
                        notificationText = raw,
                        fields = carried.fields.copy(
                            direction = "H",
                            distance = "00000",
                            unit = "1",
                        ),
                        receivedAtMillis = System.currentTimeMillis(),
                        parseNote = "arrival inferred from the notification wording in an unparseable update",
                    )
                    Ride.mapsNavigation.value = arrival
                    Ride.note("Maps arrival inferred", raw)
                    if (Ride.mapsNavigationEnabled.value) {
                        Ride.hooks?.mapsNavigation(arrival)
                    }
                    return
                }
                val refreshed = carried.copy(receivedAtMillis = System.currentTimeMillis())
                Ride.mapsNavigation.value = refreshed
                Ride.note(
                    "Maps state carried forward",
                    "unparseable update on an active route; keeping the last maneuver on the cluster",
                )
                if (Ride.mapsNavigationEnabled.value) {
                    Ride.hooks?.mapsNavigation(refreshed)
                }
                return
            }
            Ride.mapsNavigation.value = null
            if (mapsMissCount++ % 8 == 0) {
                Ride.note(
                    "Maps notification ignored",
                    "no supported English maneuver/distance pattern in this notification update",
                )
            }
            return
        }
        mapsMissCount = 0
        Ride.mapsNavigation.value = update
        Ride.note(
            "Maps maneuver parsed",
            "${update.instruction} · dir=${update.fields.direction} " +
                "dist=${update.fields.distance}${update.fields.unit} " +
                "route=${update.fields.remainingDistance}${update.fields.remainingUnit} " +
                "ETA=${if (update.etaAvailable) "${update.fields.etaHour}${update.fields.meridian}:${update.fields.etaMinute}" else "unknown"} " +
                "· ${update.parseNote} · forwarding=${Ride.mapsNavigationEnabled.value} " +
                "link=${Ride.link.value}",
        )
        if (!Ride.mapsNavigationEnabled.value) {
            Ride.note("Maps forwarding skipped", "forwarding is disabled")
            return
        }
        if (!update.etaAvailable && update.fields.direction !in setOf("H", "G", "B")) {
            Ride.note("Maps frame held", "ETA not found; not sending a placeholder ETA")
            return
        }
        val hooks = Ride.hooks
        if (hooks == null) {
            Ride.note("Maps frame waiting", "link service is unavailable")
        } else {
            Ride.note("Maps frame dispatch", "forwarding parsed maneuver to link service")
            hooks.mapsNavigation(update)
        }
    }

    /** One short machine-greppable verdict per dumped posting. */
    private fun dumpOutcome(update: MapsNavigation?): String = when {
        update == null -> "not-parsed"
        !update.etaAvailable -> "parsed-${update.fields.direction}-no-eta"
        else -> "parsed-${update.fields.direction}"
    }

    private fun diagnosticField(label: String, value: String?): String? {
        val content = value?.replace("\n", "\\n")?.replace("\r", "\\r")?.take(400)
            ?.takeIf(String::isNotBlank) ?: return null
        return "$label=\"$content\""
    }

    private fun isMediaNotification(notification: Notification): Boolean {
        if (notification.category == Notification.CATEGORY_TRANSPORT) return true
        return notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
    }

    private fun processMedia(sbn: StatusBarNotification) {
        if (!Ride.mirror.value.music) return
        val notification = sbn.notification
        val extras = notification.extras
        val controller = activeMediaController(sbn.packageName)
        val metadata = controller?.metadata
        val song = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        if (song.isBlank()) return
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM)
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            ?.takeIf(String::isNotBlank)
            ?: artist

        val actions = notification.actions.orEmpty()
            .mapNotNull { it.title?.toString()?.lowercase() }
        val playback = controller?.playbackState?.state
        val playing = when {
            playback == PlaybackState.STATE_PLAYING || playback == PlaybackState.STATE_BUFFERING -> true
            playback == PlaybackState.STATE_PAUSED || playback == PlaybackState.STATE_STOPPED -> false
            actions.any { "pause" in it } -> true
            actions.any { "play" in it } -> false
            else -> false
        }
        val audio = getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val percent = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        val volume = Protocol.musicVolumeCode(percent)
        val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.div(1000L)
        val frame = Protocol.musicMetadata(
            song,
            album,
            playing,
            durationCode = Protocol.musicDurationCode(duration),
            volumeCode = volume,
        )
        val signature = Protocol.hex(frame)
        if (signature == lastMusicFrame) return
        lastMusicFrame = signature
        if (Ride.link.value == LinkState.LINKED) {
            Ride.hooks?.transmit("Music metadata (${sbn.packageName})", frame)
        } else {
            Ride.note("Music metadata waiting", "console link is not ready")
        }
    }

    private fun activeMediaController(packageName: String): MediaController? {
        val manager = getSystemService(MediaSessionManager::class.java)
        return runCatching {
            manager.getActiveSessions(ComponentName(this, MapsNotificationListener::class.java))
                .firstOrNull { it.packageName == packageName }
        }.onFailure {
            Ride.note("Media session lookup failed", it.message ?: "unknown error")
        }.getOrNull()
    }

    private fun controlMedia(command: Protocol.Console) {
        val manager = getSystemService(MediaSessionManager::class.java)
        val controllers = runCatching {
            manager.getActiveSessions(ComponentName(this, MapsNotificationListener::class.java))
        }.getOrElse {
            Ride.note("Media control failed", it.message ?: "no active media session")
            return
        }
        val controller = controllers.firstOrNull()
        val controls = controller?.transportControls
        if (controls == null) {
            Ride.note("Media control unavailable", "no active media session")
            return
        }
        runCatching {
            when (command) {
                Protocol.Console.PLAY_PAUSE -> {
                    if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) controls.pause()
                    else controls.play()
                }
                Protocol.Console.NEXT_TRACK -> controls.skipToNext()
                Protocol.Console.PREV_TRACK -> controls.skipToPrevious()
                else -> return
            }
        }.onSuccess {
            Ride.note("Console media command", command.label)
        }.onFailure {
            Ride.note("Media command failed", it.message ?: command.label)
        }
    }
}
