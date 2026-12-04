package com.xpulse.ride

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat

/** A single recorded GPS point for the trip's GPX track. */
data class TrackPoint(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val altitudeMeters: Double?,
    val speedKmh: Double,
    val accuracyMeters: Float,
)

/**
 * Phone-GPS trip tracker. The Xpulse cluster exposes no speed or odometer
 * over BLE, so the ride screen's speed and distance come from here. Points
 * are kept in memory for the duration of the trip and written to a GPX file
 * when it ends; nothing leaves the phone.
 */
@SuppressLint("MissingPermission")
object TripTracker : LocationListener {

    private var manager: LocationManager? = null
    private var last: Location? = null

    /** Points of the trip currently recording. Cleared on start and stop. */
    val points = mutableListOf<TrackPoint>()

    val running get() = manager != null

    fun start(context: Context): Boolean {
        val granted = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return false
        val lm = context.getSystemService(LocationManager::class.java) ?: return false
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        } ?: return false
        last = null
        points.clear()
        runCatching {
            lm.requestLocationUpdates(provider, 1_000L, 0f, this, Looper.getMainLooper())
        }.onFailure {
            Ride.note("Trip tracker failed", it.message ?: "location unavailable")
            return false
        }
        manager = lm
        return true
    }

    fun stop() {
        manager?.let { runCatching { it.removeUpdates(this) } }
        manager = null
        last = null
    }

    override fun onLocationChanged(location: Location) {
        if (!location.hasAccuracy() || location.accuracy > 25f) return
        val previous = last
        last = location
        val distance = previous?.distanceTo(location)?.toDouble() ?: 0.0
        // Ignore teleport-scale jumps between fixes.
        if (previous != null && distance > location.accuracy * 4 && distance > 200) return
        val speed = if (location.hasSpeed()) location.speed * 3.6 else 0.0
        points += TrackPoint(
            time = location.time,
            lat = location.latitude,
            lon = location.longitude,
            altitudeMeters = if (location.hasAltitude()) location.altitude else null,
            speedKmh = speed,
            accuracyMeters = location.accuracy,
        )
        Ride.onGpsFix(speed, distance)
    }

    /**
     * The recorded points as a GPX 1.1 document. The xpulse extension prefix
     * is declared on the root so strict parsers accept it, and speed is also
     * written as standard metres-per-second <speed> for tools that only read
     * core GPX fields.
     */
    fun toGpx(name: String, points: List<TrackPoint>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<gpx version="1.1" creator="Xpulse Ride" xmlns="http://www.topografix.com/GPX/1/1" xmlns:xpulse="https://xpulse.ride/gpx/1">""").append('\n')
        append("  <trk><name>").append(escapeXml(name)).append("</name><trkseg>\n")
        for (p in points) {
            append("""    <trkpt lat=""").append('"').append(p.lat).append('"')
                .append(""" lon=""").append('"').append(p.lon).append('"').append(">\n")
            p.altitudeMeters?.let { append("      <ele>").append(it).append("</ele>\n") }
            append("      <time>").append(isoTime(p.time)).append("</time>\n")
            append("      <extensions>")
            append("<speed>").append("%.2f".format(p.speedKmh / 3.6)).append("</speed>")
            append("<xpulse:speedKmh>").append("%.1f".format(p.speedKmh)).append("</xpulse:speedKmh>")
            append("<xpulse:accuracyM>").append("%.0f".format(p.accuracyMeters)).append("</xpulse:accuracyM>")
            append("</extensions>\n")
            append("    </trkpt>\n")
        }
        append("  </trkseg></trk>\n</gpx>\n")
    }

    private fun isoTime(epochMillis: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date(epochMillis))

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
