package com.xpulse.ride

import java.nio.charset.Charset
import java.util.UUID

/**
 * The Xpulse 210 cluster speaks Telit Terminal I/O over BLE, carrying ASCII
 * frames of the shape `\n` + opcode + fields + `\n`.
 *
 * Everything here is reverse-engineered from the Hero app and validated on a
 * live Xpulse 210 (cluster MDL01...).
 */
object Protocol {

    private fun uuid(text: String) = UUID.fromString(text)

    /**
     * The Terminal I/O service the Xpulse 210 exposes, confirmed by a GATT
     * inventory of the cluster. Hero's app also carries a Telit-assigned set on
     * 0000FEFB; this app deliberately supports only the set below.
     */
    val SERVICE: UUID = uuid("E837D9A2-9C49-4493-9547-8E6918A59CA8")

    /** Phone writes app-to-console bytes here. */
    val DATA_RX: UUID = uuid("64AECB40-849A-44F1-934F-ADDC4B316423")

    /** Console notifies console-to-phone bytes here. */
    val DATA_TX: UUID = uuid("B792A4BB-DB87-436A-9066-DB63C5FB3F00")

    /** Phone writes the credits it grants the console. */
    val CREDITS_RX: UUID = uuid("F535DD6E-7975-4ABD-9719-491E38A81179")

    /** Console indicates the credits it grants the phone. */
    val CREDITS_TX: UUID = uuid("36E8614B-2DED-45C1-9AD3-C9F59A01F21E")

    val CCCD: UUID = uuid("00002902-0000-1000-8000-00805f9b34fb")

    const val MTU = 65
    const val CREDITS = 10

    /**
     * Five levels, not a percentage. Verified against the raw Dalvik of
     * SendDataToCluster.sendBatteryNetworkData; the plain decompile of that
     * method is wrong because jadx duplicates its blocks.
     */
    fun batteryBucket(percent: Int): Char = when {
        percent <= 20 -> '0'
        percent < 40 -> '1'
        percent < 60 -> '2'
        percent < 80 -> '3'
        else -> '4'
    }

    private val UNSAFE = Regex("[^A-Za-z0-9 ]")

    /** The console accepts letters, digits and spaces only. */
    fun sanitise(text: String, max: Int = 17): String = UNSAFE.replace(text, "").take(max)

    // ----- phone to console -------------------------------------------------

    /** op 3. Battery bucket, signal level, rider name. */
    fun battery(percent: Int, signal: Char = '0', name: String = ""): ByteArray =
        frame("3${batteryBucket(percent)}$signal${sanitise(name, 15)}")

    /** op 2. Resend once a second for as long as the phone is ringing. */
    fun incomingCall(number: String): ByteArray = frame("2${sanitise(number)}")

    /** op 5. Count is zero padded to two digits. */
    fun missedCalls(count: Int): ByteArray =
        frame("5" + if (count > 9) count.toString() else "0$count")

    /** op 6. Note the literal zero after the opcode. */
    fun unreadSms(count: Int): ByteArray = frame("60$count")

    // ----- music tier (the Xpulse 210) --------------------------------------
    //
    // Frames the Hero app builds for clusters on its "Music" list, which
    // includes MDL01. Transcribed from SendDataToCluster and confirmed to be
    // accepted by a live Xpulse 210.

    /**
     * Reproduces the Hero app's padString exactly: it appends `~` until its
     * counter reaches [width], and runs once more before stopping, so a field
     * of 17 comes out 18 long. Text already longer than [width] is untouched.
     */
    fun pad(text: String, width: Int = 17): String {
        if (text.length > width) return text
        return text + "~".repeat(width - text.length + 1)
    }

    /** op 3, music tier: the name is padded, and the app sends the frame twice. */
    fun musicBattery(percent: Int, signal: Char = '0', name: String = ""): ByteArray =
        frame("3${batteryBucket(percent)}$signal${pad(sanitise(name, 15))}")

    /** op 7, state 1. Resend once a second while the phone rings. */
    fun musicRinging(caller: String): ByteArray =
        frame("7${pad(sanitise(caller))}1${pad("~")}0${pad("~", 5)}d")

    /** op 7, state 2 (active) or 4 (outgoing); Hero duration is 0+h+mm+ss. */
    fun musicCallPage(
        caller: String,
        state: Char,
        elapsedSeconds: Int,
        volume: Char = 'd',
    ): ByteArray {
        require(state == '2' || state == '4')
        val name = pad(sanitise(caller))
        val hours = (elapsedSeconds.coerceAtLeast(0)) / 3600
        val minutes = (elapsedSeconds.coerceAtLeast(0) / 60) % 60
        val seconds = elapsedSeconds.coerceAtLeast(0) % 60
        val duration = "0%d%02d%02d".format(hours, minutes, seconds)
        return frame("7${name}${state}${name}0${duration}${volume}")
    }

    fun musicCallActive(caller: String, elapsedSeconds: Int, volume: Char = 'd'): ByteArray =
        musicCallPage(caller, '2', elapsedSeconds, volume)

    fun musicOutgoingCall(caller: String, elapsedSeconds: Int, volume: Char = 'd'): ByteArray =
        musicCallPage(caller, '4', elapsedSeconds, volume)

    /** op 7 with nothing in it. Clears the call page once a call is over. */
    fun musicCallCleared(): ByteArray =
        frame("7${pad("~")}0${pad("~")}0${pad("~", 5)}d")

    private val MUSIC_UNSAFE = Regex("[^A-Za-z0-9 +\\-._]")

    /** Hero op 9: two 20-character metadata fields followed by state/duration/volume. */
    fun musicMetadata(
        song: String,
        album: String,
        playing: Boolean,
        durationCode: Char = 'd',
        volumeCode: Char = 'd',
    ): ByteArray {
        val safeSong = MUSIC_UNSAFE.replace(song.ifBlank { "Unknown" }, "").take(20)
        val safeAlbum = MUSIC_UNSAFE.replace(album.ifBlank { "Unknown" }, "").take(20)
        val song20 = safeSong.padEnd(20, '~')
        val album20 = safeAlbum.padEnd(20, '~')
        // Hero sends 0 while active and 1 when inactive; its teardown path uses
        // a different two-byte literal before this state field.
        return frame("9${song20}${album20}00${if (playing) '0' else '1'}$durationCode$volumeCode")
    }

    fun musicDurationCode(durationSeconds: Long?): Char =
        if (durationSeconds == null || durationSeconds <= 31L || durationSeconds !in 32L..Char.MAX_VALUE.code.toLong()) {
            'd'
        } else {
            durationSeconds.toInt().toChar()
        }

    /** Hero's one-character music/call volume category. */
    fun musicVolumeCode(percent: Int): Char = when (percent.coerceIn(0, 100)) {
        in 0..5 -> 'd'
        in 6..10 -> 'e'
        in 11..15 -> 'f'
        in 16..40 -> 'g'
        in 41..50 -> 'h'
        in 51..60 -> 'i'
        in 61..70 -> 'j'
        in 71..80 -> 'k'
        in 81..90 -> 'l'
        in 91..95 -> 'm'
        else -> 'n'
    }

    fun sanitiseRoadName(text: String): String =
        text.filter { it.isAsciiAlphanumeric() || it == ' ' || it in ".,'-" }.take(80)

    private fun keepMusicAscii(text: String): String =
        text.filter { it.isAsciiAlphanumeric() || it in " +-._" }

    private fun Char.isAsciiAlphanumeric(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

    /**
     * Editable fields for a Hero-shaped navigation frame. Every token below
     * is now photo-verified on a live Xpulse 210 TFT (sweep report, Dec 4):
     * I left, J right, G straight, C/D slight, E/F sharp, N roundabout
     * (exit count inside), U roundabout back, O LEFT U-turn, P RIGHT
     * U-turn, Q/R keep-left/right forks, K/L ramp exit left/right, V merge,
     * Y ferry, T car-on-ramp pictogram, B "RE-ROUTE" banner, H chequered
     * flag (arrival). A/M/S/W draw nothing.
     */
    data class NavigationFields(
        val direction: String = "J",
        val distance: String = "00100",
        val unit: String = "1",
        val etaHour: String = "00",
        val meridian: String = "A",
        val etaMinute: String = "00",
        val demeridian: String = "M",
        val roundabout: String = "00",
        val gpsLost: String = "0",
        val remainingDistance: String = "00000",
        val remainingUnit: String = "1",
        val remainingTime: String = "~~~~",
        val nextDirection: String = "~",
        val secondRoundabout: String = "04",
        val roadName: String = "TEST ROAD",
    )

    /** Hero concatenates the fields without separators and wraps them in LF. */
    fun navigationBody(fields: NavigationFields, extended: Boolean = false): String = buildString {
        append('1')
        append(fields.direction)
        append(fields.distance)
        append(fields.unit)
        append(fields.etaHour)
        append(fields.meridian)
        append(fields.etaMinute)
        append(fields.demeridian)
        append(fields.roundabout)
        append(fields.gpsLost)
        if (extended) {
            append(fields.remainingDistance)
            append(fields.remainingUnit)
            append(fields.remainingTime)
            append(fields.nextDirection)
            append(fields.secondRoundabout)
            append(heroRoadName(fields.roadName))
        }
    }

    /** Hero's NavigateFragment uses the CP-1252 (Windows-1252) character set. */
    fun navigation(fields: NavigationFields, extended: Boolean = false): ByteArray =
        "\n${navigationBody(fields, extended)}\n".toByteArray(Charset.forName("windows-1252"))

    /**
     * Matches NavigateFragment.getRoadName(): pad to 18, or truncate to 18
     * and append one extra '~' for names longer than 18.
     */
    fun heroRoadName(name: String): String = when {
        name.length > 18 -> name.take(18) + "~"
        name.length < 18 -> name.padEnd(18, '~')
        else -> name
    }

    fun navigationSummary(fields: NavigationFields, extended: Boolean): String {
        val body = navigationBody(fields, extended)
        val extras = if (extended) {
            " · remaining=${fields.remainingDistance}${fields.remainingUnit}" +
                " · remainTime=${fields.remainingTime} · next=${fields.nextDirection}" +
                " · nextExit=${fields.secondRoundabout} · road=${heroRoadName(fields.roadName)}"
        } else {
            " · optional fields omitted"
        }
        return "Hero-shaped test (not a captured route) · id=1 · dir=${fields.direction}" +
            " · distance=${fields.distance}${fields.unit} · ETA=${fields.etaHour}" +
            "${fields.meridian}${fields.etaMinute}${fields.demeridian}" +
            " · exit=${fields.roundabout} · gpsLost=${fields.gpsLost}$extras" +
            " · body=${body.length} chars, CP-1252"
    }

    /**
     * Turns text typed on the test screen into bytes: backslash-n, backslash-r, a double backslash and backslash-x plus two hex digits
     * are escapes, everything else is taken as typed. Anything that is not
     * valid ASCII after that is rejected by returning null, because the
     * console only understands ASCII.
     */
    fun parseEscaped(text: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c != '\\') {
                if (c.code > 0x7F) return null
                out.write(c.code)
                i++
                continue
            }
            if (i + 1 >= text.length) return null
            when (text[i + 1]) {
                'n' -> { out.write(0x0A); i += 2 }
                'r' -> { out.write(0x0D); i += 2 }
                '\\' -> { out.write('\\'.code); i += 2 }
                'x' -> {
                    val hex = text.substring(i + 2, minOf(i + 4, text.length))
                    if (hex.length < 2) return null
                    if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
                    out.write(hex.toInt(16))
                    i += 4
                }
                else -> return null
            }
        }
        return out.toByteArray()
    }

    private fun frame(body: String): ByteArray = "\n$body\n".toByteArray(Charsets.US_ASCII)

    // ----- console to phone -------------------------------------------------
    //
    // Every frame the console notifies on DATA_TX has the same six byte shape:
    //
    //     0A  41  <cmd>  <p1>  <p2>  0A
    //      |   |    |      |     |    '- newline, end of frame
    //      |   |    |      '-----'------ two parameter bytes
    //      |   |    '------------------- command code, byte index 2
    //      |   '------------------------ 'A', the same on every frame seen
    //      '---------------------------- newline, start of frame
    //
    // Seen on an Xpulse 210 (cluster name MDL0100000046596), 151 copies of the
    // status frame across two captures plus one each of answer and end:
    //
    //     0A 41 00 32 65 0A   command 0   params 32 65   about every 0.6 s
    //     0A 41 0A 00 00 0A   command 10  params 00 00   answer call
    //     0A 41 0F 00 00 0A   command 15  params 00 00   end call
    //
    // The command sits at byte 2, which is where the Hero app reads it, so the
    // decoder below is right for this cluster. Answer and end match the Hero
    // app's table. Command 0 does not appear in that table at all.
    //
    // Command 0, the status frame:
    //   Observed: identical in every copy; unchanged by battery, call, message
    //   or call-page frames sent to the console; unchanged by answer or end;
    //   sent before any credits are granted; the console never sends credits or
    //   command 53 alongside it.
    //   Not known: whether 0x32 0x65 are numbers (50, 101), text ('2', 'e', or
    //   the hex text "2e"), or two bytes of a counter, version or state. A
    //   constant value cannot tell these apart. Whether it is a keep-alive, a
    //   waiting-for-phone ping or a state report is also open. It would show
    //   itself by changing with ignition, buttons, screen or movement, or by
    //   stopping after some write.
    //   An earlier reading that this was "music volume up" was wrong: that
    //   code is 65 and sits at byte 2, and here byte 2 is 0. The 'A' at byte 1
    //   is a fixed marker, not a command.

    /** The console puts its command code in byte 2 of the notification payload. */
    fun decode(payload: ByteArray): Console? {
        if (payload.size < 3) return null
        return Console.of(payload[2].toInt() and 0xFF)
    }

    /**
     * A console frame split into its parts. [wellFormed] is true for the six
     * byte shape above. Anything else still gets a command and whatever bytes
     * follow it in [params], so odd frames are kept rather than dropped.
     */
    data class Frame(val command: Int, val params: List<Int>, val wellFormed: Boolean)

    fun parse(payload: ByteArray): Frame? {
        if (payload.size < 3) return null
        val wellFormed = payload.size == 6 &&
            payload[0] == 0x0A.toByte() && payload[1] == 0x41.toByte() && payload[5] == 0x0A.toByte()
        val params = if (wellFormed) {
            listOf(payload[3].toInt() and 0xFF, payload[4].toInt() and 0xFF)
        } else {
            payload.drop(3).map { it.toInt() and 0xFF }
        }
        return Frame(payload[2].toInt() and 0xFF, params, wellFormed)
    }

    /**
     * The title the frame log shows. Parameters are included only where they
     * carry information: the status frame, and anything not recognised. Answer
     * and end always send 00 00, which would just be noise.
     */
    fun describe(payload: ByteArray): String {
        val frame = parse(payload) ?: return "Short frame (${payload.size} bytes)"
        val known = Console.of(frame.command)
        val label = known?.label ?: "Unknown frame"
        val head = "%s (0x%02X)".format(label, frame.command)
        val showParams = known == null || known == Console.STATUS
        return if (showParams && frame.params.isNotEmpty()) {
            head + " · " + frame.params.joinToString(" ") { "%02X".format(it) }
        } else head
    }

    enum class Console(val code: Int, val label: String) {
        /**
         * Sent about every 0.6 s by the Xpulse 210 cluster, never by the 125R
         * as far as we know. Not in the Hero app's dispatch table. The label
         * says what is known, not what it is for.
         */
        STATUS(0, "Status frame (meaning unknown)"),
        ANSWER_CALL(10, "Answer call"),
        END_CALL(15, "End call"),
        PLAY_PAUSE(35, "Play or pause pressed"),
        NEXT_TRACK(40, "Next track"),
        PREV_TRACK(45, "Previous track"),
        MUTE(50, "Mute"),
        LINK_READY(53, "Console ready"),
        CALL_VOLUME_UP(55, "Call volume up"),
        CALL_VOLUME_DOWN(60, "Call volume down"),
        MUSIC_VOLUME_UP(65, "Music volume up"),
        MUSIC_VOLUME_DOWN(70, "Music volume down");

        companion object {
            fun of(code: Int): Console? = entries.firstOrNull { it.code == code }
        }
    }

    /** Renders a frame the way the log shows it, with newlines made visible. */
    fun printable(bytes: ByteArray): String = buildString {
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            when {
                c == 0x0A -> append("\\n")
                c in 0x20..0x7E -> append(c.toChar())
                else -> append("\\x%02X".format(c))
            }
        }
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }
}
