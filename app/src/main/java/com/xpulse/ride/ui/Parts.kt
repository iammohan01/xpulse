package com.xpulse.ride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SectionLabel(text: String, color: Color = Ink.Dim) {
    Text(
        text = text,
        color = color,
        fontFamily = Mono,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.4.sp,
    )
}

@Composable
fun StatusChip(label: String, color: Color, dot: Color = color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Box(Modifier.size(6.dp).background(dot, CircleShape))
        Text(label, color = color, fontFamily = Mono, fontSize = MonoSmall, fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)
    }
}

@Composable
fun AppBar(
    left: @Composable () -> Unit,
    right: @Composable () -> Unit = {},
) {
    Column {
        Row(
            // Fixed height, not padding-derived: every screen's bar must
            // measure identically or the divider jumps when navigating.
            modifier = Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { left() }
            right()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hair))
    }
}

/** The one loud control on any screen: solid accent red, near-black text. */
@Composable
fun Filled(text: String, enabled: Boolean = true, height: Int = 52, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (enabled) Ink.accent else Ink.Raised)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (enabled) Ink.onAccent else Ink.Faint,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Secondary actions: hairline box, quiet text. Never competes with Filled. */
@Composable
fun Outline(text: String, height: Int = 52, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height.dp)
            .border(1.dp, Ink.Edge, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Ink.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

/** Destructive without colour: same hairline, but the label reads as the warning. */
@Composable
fun Danger(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .border(1.dp, Ink.Line, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Ink.Dim, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

/**
 * A small, quiet action for inside cards: hairline pill, medium label. Never
 * fights the screen's one primary Filled button.
 */
@Composable
fun Pill(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(34.dp)
            .border(1.dp, if (enabled) Ink.Edge else Ink.Line, CircleShape)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (enabled) Ink.Text else Ink.Faint,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun ToggleRow(
    label: String,
    icon: ImageVector,
    checked: Boolean,
    divider: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Column {
        if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Hair))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled) { onChange(!checked) }
                .padding(start = 16.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Glyph(icon, if (enabled) Ink.Dim else Ink.Faint, size = 17.dp)
            Text(
                label,
                color = if (enabled) Ink.Text else Ink.Faint,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = checked, enabled = enabled)
        }
    }
}

/**
 * A drawn switch, not the Material one: a pill track with a white knob. On is
 * a lit track; off is a hairline ring. No colour, no checkbox checkmark.
 */
@Composable
fun Switch(checked: Boolean, enabled: Boolean) {
    val track = when {
        !enabled -> Ink.Hair
        checked -> Ink.accent
        else -> Ink.Raised
    }
    val knob = when {
        !enabled -> Ink.Faint
        checked -> Ink.onAccent
        else -> Ink.Dim
    }
    Box(
        modifier = Modifier
            .width(38.dp)
            .height(22.dp)
            .clip(CircleShape)
            .background(track)
            .then(if (!checked && enabled) Modifier.border(1.dp, Ink.Edge, CircleShape) else Modifier)
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(Modifier.size(16.dp).background(knob, CircleShape))
    }
}

@Composable
fun Panel(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Ink.Panel, RoundedCornerShape(16.dp))
            .border(1.dp, Ink.Line, RoundedCornerShape(16.dp))
    ) { content() }
}
