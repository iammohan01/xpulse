package com.xpulse.ride.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Line icons drawn as 24×24 stroke paths, tinted at draw time so they follow
 * the Ink ramp. One stroke weight everywhere; round caps and joins keep them
 * in step with the rounded panels. Paths are in the spirit of Lucide/Feather
 * but trimmed to what this app actually uses.
 */
object Glyphs {

    val Home = icon(
        "M3 10.5 12 3l9 7.5",
        "M5 9.6V20a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V9.6",
    )

    val Route = icon(
        "M6 22a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
        "M18 8a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
        "M12 19h4.5a3.5 3.5 0 0 0 0-7h-9a3.5 3.5 0 0 1 0-7H12",
    )

    val Sun = icon(
        "M12 16.2a4.2 4.2 0 1 0 0-8.4 4.2 4.2 0 0 0 0 8.4z",
        "M12 2.8v2.4M12 18.8v2.4M2.8 12h2.4M18.8 12h2.4",
        "M5.5 5.5l1.7 1.7M16.8 16.8l1.7 1.7M18.5 5.5l-1.7 1.7M7.2 16.8l-1.7 1.7",
    )

    val Wrench = icon(
        "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z",
    )

    val Bluetooth = icon("m7 7 10 10-5 5V2l5 5L7 17")

    val Nav = icon("M3 11 22 2l-9 19-2-8z")

    val Gauge = icon(
        "m12 15 4-4",
        "M3.3 19a10 10 0 1 1 17.4 0",
    )

    val Clock = icon(
        "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z",
        "M12 7v5l3.5 2",
    )

    val Pin = icon(
        "M20 10c0 6-8 12-8 12s-8-6-8-12a8 8 0 0 1 16 0z",
        "M12 13a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
    )

    val Phone = icon(
        "M22 16.9v3a2 2 0 0 1-2.2 2 19.8 19.8 0 0 1-8.6-3 19.5 19.5 0 0 1-6-6A19.8 19.8 0 0 1 2.1 4.2 2 2 0 0 1 4.1 2h3a2 2 0 0 1 2 1.7c.13.96.36 1.9.7 2.8a2 2 0 0 1-.45 2.1L8.1 9.9a16 16 0 0 0 6 6l1.3-1.3a2 2 0 0 1 2.1-.45c.9.34 1.85.57 2.8.7a2 2 0 0 1 1.7 2.05z",
    )

    val PhoneMissed = icon(
        "M10.7 13.3a16 16 0 0 0 3.4 2.6l1.3-1.3a2 2 0 0 1 2.1-.45c.9.34 1.85.57 2.8.7a2 2 0 0 1 1.7 2v3a2 2 0 0 1-2.2 2 19.8 19.8 0 0 1-8.6-3 19.4 19.4 0 0 1-3.3-2.7M5.2 12.2A19.8 19.8 0 0 1 2.1 4.2 2 2 0 0 1 4.1 2h3a2 2 0 0 1 2 1.7c.13.96.36 1.9.7 2.8a2 2 0 0 1-.45 2.1L8.1 9.9",
        "m22 2-6 6",
        "m16 2 6 6",
    )

    val Message = icon(
        "M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z",
    )

    val Music = icon(
        "M9 18V5l12-2v13",
        "M6 21a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
        "M18 19a3 3 0 1 0 0-6 3 3 0 0 0 0 6z",
    )

    val Battery = icon(
        "M4 7h12a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2z",
        "M22 11v2",
    )

    val Bell = icon(
        "M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9",
        "M10.3 21a1.94 1.94 0 0 0 3.4 0",
    )

    val Back = icon("m15 18-6-6 6-6")

    /**
     * The Xpulse X mark, from the app icon art. Filled (not stroked), so it
     * is built directly rather than through [icon]. 512-unit viewport matches
     * the source SVG; the X spans roughly x 78-434, y 158-354.
     */
    val Xpulse: ImageVector = ImageVector.Builder(
        name = "Xpulse",
        defaultWidth = 26.dp,
        defaultHeight = 26.dp,
        viewportWidth = 512f,
        viewportHeight = 512f,
    ).apply {
        addPath(
            pathData = addPathNodes(
                "M232,158 L276,214 L354,170 L434,162 L280,248 L276,344 L248,308 Z " +
                    "M314,196 L352,176 L396,169 L356,181 Z",
            ),
            fill = SolidColor(Color.White),
            fillAlpha = 1f,
        )
        addPath(
            pathData = addPathNodes(
                "M78,354 L106,322 L103,329 L236,244 L239,274 Z " +
                    "M114,328 L194,274 L196,278 L112,332 Z",
            ),
            fill = SolidColor(Color.White),
            fillAlpha = 1f,
        )
    }.build()

    val Share = icon(
        "M7 17 17 7",
        "M8 7h9v9",
    )

    val Play = icon("m6 4 14 8-14 8z")

    val Camera = icon(
        "M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z",
        "M12 17a4 4 0 1 0 0-8 4 4 0 0 0 0 8z",
    )

    private fun icon(vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = paths.first().take(12),
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            paths.forEach { d ->
                addPath(
                    pathData = addPathNodes(d),
                    fill = null,
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
}

@Composable
fun Glyph(icon: ImageVector, tint: Color, size: Dp = 18.dp, description: String? = null) {
    Image(
        imageVector = icon,
        contentDescription = description,
        modifier = Modifier.size(size),
        colorFilter = ColorFilter.tint(tint),
    )
}
