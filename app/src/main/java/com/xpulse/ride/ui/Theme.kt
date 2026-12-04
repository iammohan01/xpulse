package com.xpulse.ride.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/**
 * One dark palette, four accents: monochrome (Glacier White) plus the Xpulse
 * 210 paint codes — Wild Red, Azure Blue, and Alpine Silver. Meaning is
 * carried by the grey ramp; the accent only ever marks the active thing.
 *
 * The ramp is spaced so neighbours never sit side by side: Ground is the app,
 * Panel is a card on it, Line separates, Text speaks, Dim explains, Faint
 * whispers.
 */

/** The accents a rider can pick. [id] is what gets persisted; [alias] is the
 *  launcher activity-alias that carries the matching icon. */
enum class Accent(
    val id: String,
    val label: String,
    val color: Color,
    val onAccent: Color,
    val alias: String,
) {
    MONO("mono", "Glacier White", Color(0xFFE8E8E8), Color(0xFF0A0A0A), "com.xpulse.ride.LauncherMono"),
    RED("red", "Wild Red", Color(0xFFE5484D), Color(0xFF140505), "com.xpulse.ride.LauncherRed"),
    AZURE("azure", "Azure Blue", Color(0xFF5B8DEF), Color(0xFF050914), "com.xpulse.ride.LauncherAzure"),
    SILVER("silver", "Alpine Silver", Color(0xFFAEB6BF), Color(0xFF0B0D0F), "com.xpulse.ride.LauncherSilver");

    companion object {
        fun byId(id: String?): Accent = entries.firstOrNull { it.id == id } ?: MONO
    }
}

object Ink {
    val Ground = Color(0xFF000000)
    val Panel = Color(0xFF141417)
    val Raised = Color(0xFF1A1A1E)
    val Line = Color(0xFF26262B)
    val Hair = Color(0xFF1C1C21)
    val Edge = Color(0xFF2E2E35)
    val Text = Color(0xFFF4F4F5)
    val Dim = Color(0xFFA1A1AA)
    val Faint = Color(0xFF71717A)

    /** The active accent; swapped by Settings and read everywhere. */
    var accent: Color = Accent.MONO.color
        private set
    var onAccent: Color = Accent.MONO.onAccent
        private set

    /** Console-to-phone traffic: a step dimmer than phone-to-console. */
    val Inbound = Color(0xFF8F8F8F)

    /**
     * The one colour that is never an accent: alarm. Health warnings only —
     * the app fails loudly here so it never fails silently on the road.
     */
    val Warn = Color(0xFFF0B429)

    fun apply(choice: Accent) {
        accent = choice.color
        onAccent = choice.onAccent
    }
}

val Mono = FontFamily.Monospace

val LabelSize = 10.sp
val MonoSmall = 11.sp
