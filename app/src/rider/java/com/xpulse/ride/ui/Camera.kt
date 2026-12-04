package com.xpulse.ride.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Rider-flavor stub: the clean build carries no camera code and no CAMERA
 * permission. The dev screen is gated behind BuildFlags.devTools, so these
 * stubs exist only to keep shared source compiling — they are never called
 * in the rider flavor and shrink away in release.
 */
class ClusterCamera(@Suppress("UNUSED_PARAMETER") context: Context) {
    val stateTick = androidx.compose.runtime.mutableIntStateOf(0)

    @Volatile
    var shooting: Boolean = false
        private set

    val bound: Boolean get() = false

    fun bind(lifecycleOwner: androidx.lifecycle.LifecycleOwner) {
        // No-op: signature matches the dev flavor so shared code compiles.
        lifecycleOwner.hashCode()
    }

    fun attach(view: Any?) = Unit

    fun snap(label: String = "render", onSaved: (String?) -> Unit) = onSaved(null)

    fun unbind() = Unit
}

@Composable
fun ClusterCameraPreview(camera: ClusterCamera, modifier: Modifier = Modifier) {
    Box(modifier)
}
