package com.xpulse.ride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

/**
 * The frame encoder is the one piece that has to be right before the bike is
 * ever involved, so it is checked against the spec rather than against a guess.
 */
class ProtocolTest {

    private fun text(bytes: ByteArray) = String(bytes, Charsets.US_ASCII)

    @Test
    fun `battery buckets follow the five level ladder`() {
        // Verified against the raw Dalvik, not the (wrong) plain decompile.
        assertEquals('0', Protocol.batteryBucket(0))
        assertEquals('0', Protocol.batteryBucket(20))
        assertEquals('1', Protocol.batteryBucket(21))
        assertEquals('1', Protocol.batteryBucket(39))
        assertEquals('2', Protocol.batteryBucket(40))
        assertEquals('2', Protocol.batteryBucket(59))
        assertEquals('3', Protocol.batteryBucket(60))
        assertEquals('3', Protocol.batteryBucket(79))
        assertEquals('4', Protocol.batteryBucket(80))
        assertEquals('4', Protocol.batteryBucket(100))
    }

    @Test
    fun `battery frame carries bucket then signal then name`() {
        assertEquals("\n330\n", text(Protocol.battery(78)))
        assertEquals("\n344Apaar\n", text(Protocol.battery(92, '4', "Apaar")))
    }

    @Test
    fun `missed call count is padded to two digits`() {
        assertEquals("\n501\n", text(Protocol.missedCalls(1)))
        assertEquals("\n509\n", text(Protocol.missedCalls(9)))
        assertEquals("\n510\n", text(Protocol.missedCalls(10)))
    }

    @Test
    fun `sms opcode keeps its literal zero`() {
        assertEquals("\n602\n", text(Protocol.unreadSms(2)))
        assertEquals("\n6012\n", text(Protocol.unreadSms(12)))
    }

    @Test
    fun `incoming call strips punctuation and keeps spaces`() {
        assertEquals("\n291 98765 43210\n", text(Protocol.incomingCall("+91 98765 43210")))
    }

    @Test
    fun `caller text is cut at seventeen characters`() {
        val long = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        assertEquals(17, Protocol.sanitise(long).length)
    }

    @Test
    fun `console commands decode from byte two`() {
        assertEquals(Protocol.Console.LINK_READY, Protocol.decode(byteArrayOf(0, 0, 53)))
        assertEquals(Protocol.Console.PLAY_PAUSE, Protocol.decode(byteArrayOf(0, 0, 35)))
        assertEquals(Protocol.Console.ANSWER_CALL, Protocol.decode(byteArrayOf(0, 0, 10)))
    }

    @Test
    fun `the gap at twenty five stays unknown`() {
        // 20, 25 and 30 are missing from the Hero app's dispatch. If one of
        // these ever decodes, the probe found something.
        assertNull(Protocol.decode(byteArrayOf(0, 0, 20)))
        assertNull(Protocol.decode(byteArrayOf(0, 0, 25)))
        assertNull(Protocol.decode(byteArrayOf(0, 0, 30)))
    }

    @Test
    fun `short payloads do not crash the decoder`() {
        assertNull(Protocol.decode(byteArrayOf()))
        assertNull(Protocol.decode(byteArrayOf(10, 51)))
    }

    @Test
    fun `the UUIDs are the ones this cluster exposes`() {
        // Transcribed from serviceTypeValidation in the Hero app and confirmed
        // against a GATT dump of JAU02_78A4.
        assertEquals(UUID.fromString("E837D9A2-9C49-4493-9547-8E6918A59CA8"), Protocol.SERVICE)
        assertEquals(UUID.fromString("64AECB40-849A-44F1-934F-ADDC4B316423"), Protocol.DATA_RX)
        assertEquals(UUID.fromString("B792A4BB-DB87-436A-9066-DB63C5FB3F00"), Protocol.DATA_TX)
        assertEquals(UUID.fromString("F535DD6E-7975-4ABD-9719-491E38A81179"), Protocol.CREDITS_RX)
        assertEquals(UUID.fromString("36E8614B-2DED-45C1-9AD3-C9F59A01F21E"), Protocol.CREDITS_TX)
    }

    @Test
    fun `the four characteristics are distinct`() {
        val all = listOf(Protocol.DATA_RX, Protocol.DATA_TX, Protocol.CREDITS_RX, Protocol.CREDITS_TX)
        assertEquals("a role must not reuse another role's characteristic", 4, all.toSet().size)
    }

    @Test
    fun `the Telit set is not what this app targets`() {
        // Hero's app also speaks 0000FEFB. This one deliberately does not.
        assertNotEquals(UUID.fromString("0000FEFB-0000-1000-8000-00805F9B34FB"), Protocol.SERVICE)
    }

    @Test
    fun `printable shows newlines and hex is byte accurate`() {
        assertEquals("\\n330\\n", Protocol.printable(Protocol.battery(78)))
        assertEquals("0A 33 33 30 0A", Protocol.hex(Protocol.battery(78)))
    }

    // ----- music tier -------------------------------------------------------

    @Test
    fun `pad reproduces the off by one of the Hero app`() {
        // A field of 17 comes out 18 long, and 5 comes out 6.
        assertEquals(18, Protocol.pad("", 17).length)
        assertEquals(18, Protocol.pad("Apaar", 17).length)
        assertEquals(18, Protocol.pad("ABCDEFGHIJKLMNOPQ", 17).length)
        assertEquals("~~~~~~", Protocol.pad("~", 5))
        assertEquals("Apaar" + "~".repeat(13), Protocol.pad("Apaar", 17))
    }

    @Test
    fun `pad leaves text longer than the width alone`() {
        assertEquals("ABCDEFGHIJKLMNOPQR", Protocol.pad("ABCDEFGHIJKLMNOPQR", 17))
    }

    @Test
    fun `music battery pads the name and keeps the bucket and signal`() {
        assertEquals("\n340" + "~".repeat(18) + "\n", text(Protocol.musicBattery(94)))
        assertEquals("\n312Apaar" + "~".repeat(13) + "\n", text(Protocol.musicBattery(25, '2', "Apaar")))
    }

    @Test
    fun `music ringing frame has the state and three padded fields`() {
        val frame = text(Protocol.musicRinging("98765"))
        assertEquals("\n7" + "98765" + "~".repeat(13) + "1" + "~".repeat(18) + "0" + "~".repeat(6) + "d\n", frame)
    }

    @Test
    fun `music call cleared matches the Hero app's 48 byte frame`() {
        val frame = Protocol.musicCallCleared()
        assertEquals("\n7" + "~".repeat(18) + "0" + "~".repeat(18) + "0" + "~".repeat(6) + "d\n", text(frame))
        assertEquals(48, frame.size)
    }

    @Test
    fun `active call carries elapsed time as zero hour minute second`() {
        val name = "Mum" + "~".repeat(15)
        assertEquals("\n7" + name + "2" + name + "0" + "000125" + "d\n", text(Protocol.musicCallActive("Mum", 85)))
        assertEquals("\n7" + name + "2" + name + "0" + "010000" + "d\n", text(Protocol.musicCallActive("Mum", 3600)))
    }

    // ----- test screen helpers ---------------------------------------------

    @Test
    fun `escapes turn into the bytes they name`() {
        assertEquals("0A 36 30 31 0A", Protocol.hex(Protocol.parseEscaped("\\n601\\n")!!))
        assertEquals("41 00 32 65", Protocol.hex(Protocol.parseEscaped("A\\x002e")!!))
        assertEquals("5C", Protocol.hex(Protocol.parseEscaped("\\\\")!!))
    }

    @Test
    fun `bad escapes and non ASCII are refused`() {
        assertNull(Protocol.parseEscaped("\\"))
        assertNull(Protocol.parseEscaped("\\q"))
        assertNull(Protocol.parseEscaped("\\x4"))
        assertNull(Protocol.parseEscaped("\\xZZ"))
        assertNull(Protocol.parseEscaped("caf\u00e9"))
    }

    @Test
    fun `a repeated frame collapses into one entry with a count`() {
        var log = emptyList<LogEntry>()
        repeat(5) { log = FrameLog.append(log, it.toLong(), 1000L + it, Dir.IN, "Unknown frame (0x00)", "0A 41") }
        assertEquals(1, log.size)
        assertEquals(5, log[0].count)
        assertEquals(1004L, log[0].time)
    }

    @Test
    fun `a different frame in between breaks the run`() {
        var log = emptyList<LogEntry>()
        log = FrameLog.append(log, 1, 1, Dir.IN, "A", "x")
        log = FrameLog.append(log, 2, 2, Dir.OUT, "B", "y")
        log = FrameLog.append(log, 3, 3, Dir.IN, "A", "x")
        assertEquals(3, log.size)
    }

    @Test
    fun `the log keeps only the newest entries`() {
        var log = emptyList<LogEntry>()
        repeat(10) { log = FrameLog.append(log, it.toLong(), it.toLong(), Dir.NOTE, "n$it", "", max = 4) }
        assertEquals(listOf("n6", "n7", "n8", "n9"), log.map { it.title })
    }

    @Test
    fun `copied text carries direction, title, count and indented detail`() {
        val log = listOf(LogEntry(1, 0L, Dir.OUT, "Battery", "\\n340\\n\n0A 33 34 30 0A", count = 3))
        val text = FrameLog.format(log)
        assertEquals(true, text.contains("→ Battery ×3"))
        assertEquals(true, text.contains("    0A 33 34 30 0A"))
    }

    // ----- frames seen from the Xpulse 210 ----------------------------------

    private fun bytes(hex: String) = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    private val status = bytes("0A 41 00 32 65 0A")
    private val answer = bytes("0A 41 0A 00 00 0A")
    private val end = bytes("0A 41 0F 00 00 0A")

    @Test
    fun `the three captured frames decode to the commands they carry`() {
        assertEquals(Protocol.Console.STATUS, Protocol.decode(status))
        assertEquals(Protocol.Console.ANSWER_CALL, Protocol.decode(answer))
        assertEquals(Protocol.Console.END_CALL, Protocol.decode(end))
    }

    @Test
    fun `a captured frame splits into marker, command and two parameters`() {
        val f = Protocol.parse(status)!!
        assertEquals(0, f.command)
        assertEquals(listOf(0x32, 0x65), f.params)
        assertEquals(true, f.wellFormed)
        assertEquals(listOf(0, 0), Protocol.parse(answer)!!.params)
    }

    @Test
    fun `a frame of another shape is kept, flagged, and keeps its trailing bytes`() {
        val f = Protocol.parse(bytes("0A 42 23 01 02 03 04"))!!
        assertEquals(0x23, f.command)
        assertEquals(listOf(1, 2, 3, 4), f.params)
        assertEquals(false, f.wellFormed)
        assertNull(Protocol.parse(byteArrayOf(0x0A, 0x41)))
    }

    @Test
    fun `the log title shows parameters for the status frame and unknown commands only`() {
        assertEquals("Status frame (meaning unknown) (0x00) · 32 65", Protocol.describe(status))
        assertEquals("Answer call (0x0A)", Protocol.describe(answer))
        assertEquals("End call (0x0F)", Protocol.describe(end))
        assertEquals("Unknown frame (0x19) · 07 08", Protocol.describe(bytes("0A 41 19 07 08 0A")))
        assertEquals("Short frame (2 bytes)", Protocol.describe(byteArrayOf(1, 2)))
    }

    @Test
    fun `status is not mistaken for music volume up`() {
        // An earlier reading took the A at byte 1 for command 65. The command
        // is byte 2, and here it is 0.
        assertNotEquals(Protocol.Console.MUSIC_VOLUME_UP, Protocol.decode(status))
    }

    // ----- Hero navigation test frames -------------------------------------

    @Test
    fun `navigation base frame concatenates Hero fields and LF delimiters`() {
        val fields = Protocol.NavigationFields(
            direction = "J",
            distance = "00100",
            unit = "1",
            etaHour = "00",
            meridian = "A",
            etaMinute = "00",
            demeridian = "M",
            roundabout = "00",
            gpsLost = "0",
        )
        assertEquals("\n1J00100100A00M000\n", text(Protocol.navigation(fields)))
    }

    @Test
    fun `extended navigation frame appends route fields and pads road name`() {
        val fields = Protocol.NavigationFields(roadName = "TEST ROAD")
        val frame = text(Protocol.navigation(fields, extended = true))
        assertEquals(
            "\n1J00100100A00M000000001~~~~~04TEST ROAD~~~~~~~~~\n",
            frame,
        )
        assertEquals(18, Protocol.heroRoadName("TEST ROAD").length)
    }

    @Test
    fun `navigation road name follows the Hero long-name quirk and CP1252 encoding`() {
        assertEquals("ABCDEFGHIJKLMNOPQR~", Protocol.heroRoadName("ABCDEFGHIJKLMNOPQRST"))
        val fields = Protocol.NavigationFields(roadName = "Café")
        val bytes = Protocol.navigation(fields, extended = true)
        assertEquals(0xE9.toByte(), bytes.first { it == 0xE9.toByte() })
    }

    @Test
    fun `navigation summary records the frame shape for debugging`() {
        val summary = Protocol.navigationSummary(Protocol.NavigationFields(), extended = true)
        assertEquals(true, summary.contains("Hero-shaped test (not a captured route)"))
        assertEquals(true, summary.contains("body=48 chars, CP-1252"))
        assertEquals(true, summary.contains("remaining="))
    }

    @Test
    fun `music metadata has Hero's two padded fields and state tail`() {
        assertEquals(
            "\n9Song" + "~".repeat(16) + "Album" + "~".repeat(15) + "000dg\n",
            text(Protocol.musicMetadata("Song", "Album", playing = true, volumeCode = 'g')),
        )
    }

    @Test
    fun `music call active and outgoing pages carry state and six digit duration`() {
        val name = "Mum" + "~".repeat(15)
        assertEquals(
            "\n7${name}2${name}0000125d\n",
            text(Protocol.musicCallActive("Mum", elapsedSeconds = 85)),
        )
        assertEquals(
            "\n7${name}4${name}0000125d\n",
            text(Protocol.musicOutgoingCall("Mum", elapsedSeconds = 85)),
        )
    }
}
