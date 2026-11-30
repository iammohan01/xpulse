package com.xpulse.ride

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** OUT is phone to console, IN is console to phone, NOTE is everything else. */
enum class Dir(val glyph: String) { OUT("→"), IN("←"), NOTE("·") }

data class LogEntry(
    val id: Long,
    val time: Long,
    val dir: Dir,
    val title: String,
    val detail: String,
    val count: Int = 1,
)

/**
 * The in-app frame log, kept free of Android types so it can be tested on the
 * JVM. A run of identical entries collapses into one with a count: the Xpulse
 * repeats the same frame about twice a second, and without this it would push
 * everything else out of a bounded buffer in a minute.
 */
object FrameLog {

    const val MAX = 400

    private val clock = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault())

    fun stamp(time: Long): String = clock.format(Instant.ofEpochMilli(time))

    fun append(
        list: List<LogEntry>,
        id: Long,
        now: Long,
        dir: Dir,
        title: String,
        detail: String,
        max: Int = MAX,
    ): List<LogEntry> {
        val last = list.lastOrNull()
        if (last != null && last.dir == dir && last.title == title && last.detail == detail) {
            return list.dropLast(1) + last.copy(time = now, count = last.count + 1)
        }
        return (list + LogEntry(id, now, dir, title, detail)).takeLast(max)
    }

    /** Plain text for pasting into a bug report or back into a chat. */
    fun format(list: List<LogEntry>): String = list.joinToString("\n") { e ->
        val head = "${stamp(e.time)} ${e.dir.glyph} ${e.title}" + if (e.count > 1) " ×${e.count}" else ""
        if (e.detail.isBlank()) head
        else head + "\n" + e.detail.lines().joinToString("\n") { "    $it" }
    }
}
