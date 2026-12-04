package com.xpulse.ride

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapsNavigationParserTest {

    @Test
    fun `turn notification extracts direction next distance eta and route remainder`() {
        val nav = MapsNavigationParser.parse(
            title = "Turn left",
            text = "in 300 m · 12 min · 5.1 km · ETA 3:45 PM",
            bigText = null,
            subText = null,
            now = LocalTime.of(15, 0),
        )

        assertNotNull(nav)
        nav!!
        assertEquals("I", nav.fields.direction)
        assertEquals("00300", nav.fields.distance)
        assertEquals("1", nav.fields.unit)
        assertEquals("03", nav.fields.etaHour)
        assertEquals("P", nav.fields.meridian)
        assertEquals("45", nav.fields.etaMinute)
        assertEquals("005.1", nav.fields.remainingDistance)
        assertEquals("k", nav.fields.remainingUnit)
        assertTrue(nav.etaAvailable)
    }

    @Test
    fun `roundabout notification captures ordinal exit and derived arrival time`() {
        val nav = MapsNavigationParser.parse(
            title = "At the roundabout, take the 3rd exit",
            text = "in 50 m · 8 min",
            bigText = null,
            subText = null,
            now = LocalTime.of(23, 55),
        )

        assertNotNull(nav)
        nav!!
        assertEquals("N", nav.fields.direction)
        assertEquals("03", nav.fields.roundabout)
        assertEquals("00050", nav.fields.distance)
        assertEquals("12", nav.fields.etaHour)
        assertEquals("A", nav.fields.meridian)
        assertEquals("03", nav.fields.etaMinute)
        assertEquals("~~~~~", nav.fields.remainingDistance)
        assertEquals("~", nav.fields.remainingUnit)
    }

    @Test
    fun `notification without eta is parsed for preview but marked not forwardable`() {
        val nav = MapsNavigationParser.parse(
            title = "Turn right onto Main Street",
            text = "in 200 m",
            bigText = null,
            subText = null,
        )

        assertNotNull(nav)
        nav!!
        assertEquals("J", nav.fields.direction)
        assertEquals("Main Street", nav.fields.roadName)
        assertEquals(false, nav.etaAvailable)
    }

    @Test
    fun `route start and toward road names are forwardable`() {
        val start = MapsNavigationParser.parse(
            title = "Head north on Rajaji St",
            text = null,
            bigText = null,
            subText = "Arrive 10:26 pm",
        )
        assertNotNull(start)
        assertEquals("G", start!!.fields.direction)
        assertEquals("Rajaji St", start.fields.roadName)
        assertTrue(start.etaAvailable)

        val toward = MapsNavigationParser.parse(
            title = "220 m · Turn left toward Ramadoss St",
            text = null,
            bigText = null,
            subText = "Arrive 10:26 pm",
        )
        assertEquals("Ramadoss St", toward!!.fields.roadName)
    }

    @Test
    fun `straight ahead without eta is still forwardable`() {
        val straight = MapsNavigationParser.parse(
            title = "Continue straight onto Ramadoss St",
            text = null,
            bigText = null,
            subText = null,
        )
        assertNotNull(straight)
        assertEquals("G", straight!!.fields.direction)
        assertEquals("Ramadoss St", straight.fields.roadName)
        assertTrue(straight.etaAvailable)
    }

    @Test
    fun `straight ahead with distance first is parsed like a turn`() {
        // How Maps actually styles a straight step: distance in the title,
        // no "in/after/for" prefix. This used to fail the distance gate in
        // parse() and the cluster kept the old "start navigation" frame.
        val straight = MapsNavigationParser.parse(
            title = "2.5 km · Continue straight",
            text = "12 min · 8.3 km",
            bigText = null,
            subText = null,
            now = LocalTime.of(15, 0),
        )
        assertNotNull(straight)
        straight!!
        assertEquals("G", straight.fields.direction)
        assertEquals("002.5", straight.fields.distance)
        assertEquals("k", straight.fields.unit)
        // The route remainder is the larger of the two distance mentions.
        assertEquals("008.3", straight.fields.remainingDistance)
        assertEquals("k", straight.fields.remainingUnit)
        assertTrue(straight.etaAvailable)
    }

    @Test
    fun `continue straight on a road names the road`() {
        val straight = MapsNavigationParser.parse(
            title = "Continue straight on Rajaji Salai",
            text = "for 1.2 km",
            bigText = null,
            subText = null,
        )
        assertNotNull(straight)
        straight!!
        assertEquals("G", straight.fields.direction)
        assertEquals("Rajaji Salai", straight.fields.roadName)
    }

    @Test
    fun `unrecognized notification is ignored`() {
        assertNull(
            MapsNavigationParser.parse(
                title = "Traffic nearby",
                text = "There is a delay",
                bigText = null,
                subText = null,
            )
        )
    }

    // ----- cases harvested from the ride's maps-dump.log ----------------------

    @Test
    fun `bare turn with eta but no distance parses with zero distance`() {
        // Maps drops the step distance in the last stretch: title "Turn
        // right", subText "Arrive 6:44 pm". Used to return null; the fake
        // arrival heuristic then flipped it. Now it is a real maneuver.
        val nav = MapsNavigationParser.parse(
            title = "Turn right",
            text = null,
            bigText = null,
            subText = "Arrive 6:44 pm",
        )
        assertNotNull(nav)
        nav!!
        assertEquals("J", nav.fields.direction)
        assertEquals("00000", nav.fields.distance)
        assertEquals("06", nav.fields.etaHour)
        assertEquals("P", nav.fields.meridian)
        assertEquals("44", nav.fields.etaMinute)
        assertTrue(nav.etaAvailable)
    }

    @Test
    fun `u-turn with eta but no distance parses with zero distance`() {
        val nav = MapsNavigationParser.parse(
            title = "Make a U-turn at Balaji St",
            text = null,
            bigText = null,
            subText = "Arrive 10:18 pm",
        )
        assertNotNull(nav)
        nav!!
        // P is the right U-turn on the Xpulse 210 TFT (photo-verified).
        assertEquals("P", nav.fields.direction)
        assertEquals("00000", nav.fields.distance)
        assertTrue(nav.etaAvailable)
    }

    @Test
    fun `rerouting maps to the re-route banner without an eta`() {
        val nav = MapsNavigationParser.parse(
            title = "Rerouting...",
            text = null,
            bigText = null,
            subText = "Arrive ",
        )
        assertNotNull(nav)
        nav!!
        assertEquals("B", nav.fields.direction)
        assertTrue(nav.etaAvailable)
    }

    @Test
    fun `bare turn without distance or eta is still refused`() {
        assertNull(
            MapsNavigationParser.parse(
                title = "Turn left",
                text = null,
                bigText = null,
                subText = null,
            )
        )
    }
}
