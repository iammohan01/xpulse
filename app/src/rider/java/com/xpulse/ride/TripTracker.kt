package com.xpulse.ride

import android.content.Context

/**
 * Rider-flavor stub: GPS trip recording is a dev-flavor feature, so the
 * clean build carries neither the tracker nor the ACCESS_FINE_LOCATION
 * grant. Trip UI is gated behind BuildFlags.tripTools, so these no-ops
 * exist only to keep shared source compiling — they are never called in
 * the rider flavor and shrink away in release.
 */
object TripTracker {
    val points = mutableListOf<TrackPoint>()
    val running get() = false
    fun start(context: Context): Boolean = false
    fun stop() = Unit
    fun toGpx(name: String, points: List<TrackPoint>): String = ""
}

data class TrackPoint(
    val time: Long,
    val lat: Double,
    val lon: Double,
    val altitudeMeters: Double?,
    val speedKmh: Double,
    val accuracyMeters: Float,
)
