package com.xpulse.ride

/**
 * Compile-time flavor switches, generated into BuildConfig by the two
 * flavors in app/build.gradle.kts: DEV_TOOLS gates the whole developer
 * surface (dev screen, token sweep, TCU scan, frame archives shown in UI),
 * CAMERA_TOOLS gates the in-app render-report camera. The rider flavor
 * ships both false and carries neither the code path nor the permission.
 */
object BuildFlags {
    val devTools: Boolean = BuildConfig.DEV_TOOLS
    val cameraTools: Boolean = BuildConfig.CAMERA_TOOLS

    /** GPS trip recording lives in the dev flavor only; rider drops the location grant with it. */
    val tripTools: Boolean = BuildConfig.TRIP_TOOLS
}
