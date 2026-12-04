package com.xpulse.ride

import java.time.LocalTime
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Parsed from the visible text of a Google Maps navigation notification.
 * This is not an official Maps API; the text layout varies by Maps/Android
 * version and locale.
 */
data class MapsNavigation(
    val instruction: String,
    val notificationText: String,
    val fields: Protocol.NavigationFields,
    val etaAvailable: Boolean,
    val parseNote: String,
    val receivedAtMillis: Long = System.currentTimeMillis(),
)

/** Latest Maps notification fields for an in-app preview, even if parsing fails. */
data class MapsNotificationPreview(
    val title: String?,
    val text: String?,
    val bigText: String?,
    val subText: String?,
    val receivedAtMillis: Long = System.currentTimeMillis(),
)

object MapsNavigationParser {
    private val distancePattern = Regex(
        """(?i)(?:\b(?:in|after|for)\s+)?(\d+(?:[.,]\d+)?)\s*(km|kilometers?|m|meters?|mi|miles?|ft|feet)\b"""
    )
    private val nextDistancePattern = Regex(
        // Maps styles the current step "500 m · Turn left" — the distance
        // comes FIRST, so "in/after" must not be required here. The bare
        // distancePattern is what every other caller falls back to anyway.
        """(?i)(?:\b(?:in|after|for)\s+)?(\d+(?:[.,]\d+)?)\s*(km|kilometers?|m|meters?|mi|miles?|ft|feet)\b"""
    )
    private val ordinalExitPattern = Regex("""(?i)\b(\d{1,2})(?:st|nd|rd|th)?\s+exit\b""")
    private val leftTurnPattern = Regex("""(?i)\b(?:turn|take|bear)\s+(?:the\s+)?left\b|\bleft turn\b""")
    private val rightTurnPattern = Regex("""(?i)\b(?:turn|take|bear)\s+(?:the\s+)?right\b|\bright turn\b""")
    private val explicitEtaPattern = Regex(
        """(?i)\b(?:eta|arrive(?:\s+at|\s+by)?|arrival(?:\s+time)?)\D{0,12}(\d{1,2}):(\d{2})\s*(am|pm)?\b"""
    )
    private val clockWithMeridianPattern = Regex("""(?i)\b(\d{1,2}):(\d{2})\s*(am|pm)\b""")
    private val durationPattern = Regex(
        """(?i)\b(?:(\d+)\s*(?:h|hr|hour|hours)\s*)?(\d+)\s*(?:min|mins|minute|minutes)\b"""
    )
    private val roadPattern = Regex("""(?i)\b(?:onto|toward|towards|on)\s+(.+?)(?:\s+(?:in|for)\s+\d.*|[,•].*)?$""")
    private val straightRoadPattern = Regex(
        // "Continue straight on Rajaji Salai" has no onto/toward/on cue for
        // roadPattern ("straight on" doesn't match \bon\b at the right
        // place), and a bare "continue straight" has no road cue at all.
        """(?i)\bcontinue\s+(?:straight\s+)?on\s+(.+?)(?:\s+(?:in|for)\s+\d.*|[,•·].*)?$"""
    )
    private val startPattern = Regex("""(?i)\b(?:head|continue|proceed)\b""")

    fun parse(
        title: String?,
        text: String?,
        bigText: String?,
        subText: String?,
        now: LocalTime = LocalTime.now(),
    ): MapsNavigation? {
        val parts = listOfNotNull(title, text, bigText, subText)
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
        if (parts.isEmpty()) return null

        val raw = parts.joinToString(" · ")
        val instruction = parts.firstOrNull { directionToken(it) != null } ?: raw
        val token = directionToken(instruction) ?: directionToken(raw) ?: return null
        val distanceMatches = distancePattern.findAll(raw).toList()
        val nextMatch = nextDistancePattern.find(raw) ?: distanceMatches.firstOrNull()
        val nextDistance = nextMatch?.let(::distanceField)
        val saysImmediate = Regex(
            """(?i)\b(immediately|now|at\s+the\s+next\s+street)\b"""
        ).containsMatchIn(raw)
        val eta = parseEta(raw, now)
        // A maneuver with an ETA but no distance is a real, sendable update:
        // Maps drops the step distance in the last stretch ("Turn right ·
        // Arrive 6:44 pm"). Zero distance beats holding the stale previous
        // maneuver. Only without BOTH distance and ETA do we refuse turns.
        if (nextDistance == null && !saysImmediate && token != "H" && token != "G" &&
            token != "B" && eta == null
        ) return null

        // The remaining-route distance is a distance mention that is not the
        // current step's. Next-step title ("500 m · Turn left") and ETA text
        // ("12 min · 5.1 km") live in different extras, so when they collide
        // in one string, position alone cannot tell them apart: pick the
        // largest mention — a route remainder always dwarfs a step distance.
        val remainingMatch = distanceMatches
            .filter { candidate -> nextMatch == null || candidate.range != nextMatch.range }
            .maxByOrNull { it.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0 }
        val remainingDistance = remainingMatch?.let(::distanceField)
        val roundaboutExit = ordinalExitPattern.find(raw)?.groupValues?.get(1)
            ?.padStart(2, '0') ?: "00"
        val roadName = (
            roadPattern.find(instruction)?.groupValues?.get(1)
                ?: straightRoadPattern.find(raw)?.groupValues?.get(1)
            )
            ?.let(Protocol::sanitiseRoadName)
            .orEmpty()

        val fields = Protocol.NavigationFields(
            direction = token,
            distance = nextDistance?.distance ?: "00000",
            unit = nextDistance?.unit ?: "1",
            etaHour = eta?.hour ?: "00",
            meridian = eta?.meridian ?: "A",
            etaMinute = eta?.minute ?: "00",
            demeridian = "M",
            roundabout = roundaboutExit,
            gpsLost = "0",
            remainingDistance = remainingDistance?.distance ?: "~~~~~",
            remainingUnit = remainingDistance?.unit ?: "~",
            remainingTime = "~~~~",
            nextDirection = "~",
            secondRoundabout = "04",
            roadName = roadName,
        )
        val note = when {
            token == "H" -> "destination/arrival cue"
            token == "B" -> "Maps is recalculating the route"
            eta == null -> "ETA not found in notification; frame will not be forwarded"
            nextDistance == null -> "no distance found (route start or straight section); using zero distance"
            else -> "parsed from Maps notification text; validate fields in app preview"
        }
        return MapsNavigation(
            instruction = instruction,
            notificationText = raw,
            fields = fields,
            // "G" (straight ahead / route start) is forwardable even without
            // an ETA: on long straight stretches Maps omits the clock, and
            // the cluster should still show the continue-straight cue. The
            // re-route banner likewise carries no clock by definition.
            etaAvailable = eta != null || token == "H" || token == "G" || token == "B",
            parseNote = note,
        )
    }

    /**
     * The output tokens below are Hero TFT symbols derived from Hero's bundled
     * Mappls maneuver IDs and NavigateFragment.setDirBinary(). Matching the
     * English Maps wording to those maneuvers is an interoperability inference,
     * and Xpulse rendering is still unconfirmed.
     */
    fun directionToken(text: String): String? {
        val s = text.lowercase(Locale.ROOT)
        return when {
            listOf("destination reached", "you have arrived", "arrived at your destination").any(s::contains) -> "H"
            // B renders "RE-ROUTE" on the cluster (photo-verified); Maps says
            // exactly this while recalculating.
            s.contains("rerouting") || s.contains("re-routing") || s.contains("recalculating") -> "B"
            // Token map verified on a live Xpulse 210 by probing every byte:
            // B renders as "RE-ROUTE" (not roundabout); N is the roundabout
            // symbol (exit side comes from the frame's exit-count field).
            s.contains("roundabout") || s.contains("rotary") ||
                (s.contains("exit") && ordinalExitPattern.containsMatchIn(s)) -> "N"
            // P is the RIGHT U-turn on the 210 (verified on the TFT); O is
            // the left one. Maps notification text never says which side,
            // but Indian U-turns across the right lane match P.
            s.contains("u-turn") || s.contains("u turn") -> "P"
            s.contains("sharp left") -> "E"
            s.contains("sharp right") -> "F"
            s.contains("slight left") -> "C"
            s.contains("slight right") -> "D"
            s.contains("keep left") || s.contains("bear left") -> "Q"
            s.contains("keep right") || s.contains("bear right") -> "R"
            s.contains("merge") -> "V"
            s.contains("ferry") -> "P"
            s.contains("ramp") && (s.contains("right") || s.contains("exit right")) -> "L"
            s.contains("ramp") -> "K"
            leftTurnPattern.containsMatchIn(s) -> "I"
            rightTurnPattern.containsMatchIn(s) -> "J"
            s.contains("continue straight") || s.contains("go straight") || s.contains("depart") ||
                startPattern.containsMatchIn(s) -> "G"
            else -> null
        }
    }

    private data class DistanceField(val distance: String, val unit: String)
    private data class EtaField(val hour: String, val meridian: String, val minute: String)

    private fun distanceField(match: MatchResult): DistanceField {
        val amount = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val kilometers = when {
            unit.startsWith("km") || unit.startsWith("kilometer") -> amount
            unit.startsWith("mi") -> amount * 1.609344
            unit.startsWith("ft") || unit.startsWith("feet") -> amount * 0.0003048
            else -> amount / 1000.0
        }
        val meters = when {
            unit.startsWith("km") || unit.startsWith("kilometer") -> amount * 1000.0
            unit.startsWith("mi") -> amount * 1609.344
            unit.startsWith("ft") || unit.startsWith("feet") -> amount * 0.3048
            else -> amount
        }
        return if (kilometers >= 1.0 || unit.startsWith("km") || unit.startsWith("kilometer") || unit.startsWith("mi")) {
            val rounded = if (kilometers % 1.0 == 0.0) {
                kilometers.roundToInt().toString()
            } else {
                "%.1f".format(Locale.US, kilometers)
            }
            DistanceField(rounded.padStart(5, '0').takeLast(5), "k")
        } else {
            DistanceField(meters.roundToInt().toString().padStart(5, '0').takeLast(5), "1")
        }
    }

    private fun parseEta(text: String, now: LocalTime): EtaField? {
        val explicit = explicitEtaPattern.find(text) ?: clockWithMeridianPattern.find(text)
        if (explicit != null) {
            val groups = explicit.groupValues
            val hourIndex = if (groups.size >= 4 && groups[1].isNotEmpty()) 1 else return null
            val hourValue = groups[hourIndex].toIntOrNull() ?: return null
            val minuteValue = groups[hourIndex + 1].toIntOrNull() ?: return null
            val suffix = groups.getOrNull(hourIndex + 2).orEmpty().uppercase(Locale.ROOT)
            val isPm = suffix == "PM"
            val hour12 = when {
                hourValue == 0 -> 12
                hourValue > 12 -> hourValue - 12
                else -> hourValue
            }
            val meridian = if (suffix.isNotEmpty()) {
                if (isPm) "P" else "A"
            } else if (hourValue >= 12) {
                "P"
            } else {
                "A"
            }
            return EtaField(hour12.toString().padStart(2, '0'), meridian, minuteValue.toString().padStart(2, '0'))
        }

        val duration = durationPattern.find(text) ?: return null
        val hours = duration.groupValues[1].toIntOrNull() ?: 0
        val minutes = duration.groupValues[2].toIntOrNull() ?: return null
        val arrival = now.plusHours(hours.toLong()).plusMinutes(minutes.toLong())
        val hour12 = when {
            arrival.hour % 12 == 0 -> 12
            else -> arrival.hour % 12
        }
        return EtaField(
            hour12.toString().padStart(2, '0'),
            if (arrival.hour >= 12) "P" else "A",
            arrival.minute.toString().padStart(2, '0'),
        )
    }
}
