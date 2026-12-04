package com.xpulse.ride.ui

import android.content.Context
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.xpulse.ride.Ride
import java.io.File

/**
 * In-app camera for the cluster render report. The preview lives inside the
 * dev screen; the shutter is fired from the maneuver rows themselves so the
 * photo lands the moment the rider taps the token's report button — while the
 * cluster still shows that token's frame.
 */
class ClusterCamera(private val context: Context) {

    private var provider: ProcessCameraProvider? = null
    private var capture: ImageCapture? = null
    private var previewView: PreviewView? = null

    /** Bumped when bind/unbind/pending state changes so Compose can recompose. */
    val stateTick = androidx.compose.runtime.mutableIntStateOf(0)

    /** True while a snap is in flight — the auto sweep waits for it. */
    @Volatile
    var shooting: Boolean = false
        private set

    val bound: Boolean get() = capture != null

    /** Binds preview + capture to the activity lifecycle; the view slots in later. */
    fun bind(lifecycleOwner: androidx.lifecycle.LifecycleOwner) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val p = future.get()
                p.unbindAll()
                val preview = Preview.Builder().build()
                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                p.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                )
                provider = p
                capture = imageCapture
                previewView?.let { preview.surfaceProvider = it.surfaceProvider }
                stateTick.intValue++
            }.onFailure {
                Ride.note("Cluster camera failed", it.message ?: "camera unavailable")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** The Compose-side preview surface; safe to call before [bind] finishes. */
    fun attach(view: PreviewView) {
        previewView = view
    }

    /** Photos go to filesDir/reports so they ride along with Share ride log. */
    fun snap(label: String = "render", onSaved: (String?) -> Unit) {
        val imageCapture = capture ?: run {
            Ride.note("Cluster camera", "not ready yet — is the preview visible?")
            onSaved(null)
            return
        }
        shooting = true
        stateTick.intValue++
        val dir = File(context.filesDir, "reports").apply { mkdirs() }
        // Sequence number first: the share sheet shows filenames, and a zero
        // padded counter plus the token keeps the photo↔maneuver mapping
        // obvious even before anyone opens the text summary.
        val seq = "%03d".format((dir.listFiles()?.size ?: 0) + 1)
        val safe = label.replace(Regex("[^A-Za-z0-9-]"), "_")
        val photo = File(dir, "$seq-$safe.jpg")
        val out = ImageCapture.OutputFileOptions.Builder(photo).build()
        imageCapture.takePicture(out, ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    shooting = false
                    stateTick.intValue++
                    onSaved(photo.name)
                }

                override fun onError(error: ImageCaptureException) {
                    shooting = false
                    stateTick.intValue++
                    Ride.note("Cluster camera shot failed", error.message ?: "capture error")
                    onSaved(null)
                }
            },
        )
    }

    fun unbind() {
        provider?.unbindAll()
        capture = null
        provider = null
        previewView = null
    }
}

@Composable
fun ClusterCameraPreview(camera: ClusterCamera, modifier: Modifier = Modifier) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(camera, lifecycleOwner) {
        camera.bind(lifecycleOwner)
        onDispose { }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Ink.Panel)
            .border(1.dp, Ink.Line, RoundedCornerShape(12.dp)),
    ) {
        AndroidView(
            factory = { ctx -> PreviewView(ctx).also(camera::attach) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
