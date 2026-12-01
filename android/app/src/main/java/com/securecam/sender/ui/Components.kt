package com.securecam.sender.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.securecam.sender.Phase
import com.securecam.sender.Preset
import com.securecam.sender.Route
import com.securecam.sender.StreamState
import com.securecam.sender.formatKbps

/** Translucent floating surface used for the status pill and control bar. */
fun Modifier.glass(shape: Shape): Modifier =
    this.clip(shape).background(Brand.Glass).border(1.dp, Brand.GlassBorder, shape)

// ------------------------------------------------------------------ buttons
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    container: Color = Brand.Cyan,
    content: Color = Brand.OnCyan,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "primary-scale")
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = src,
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = Brand.Stroke,
            disabledContentColor = Brand.TextLo,
        ),
        modifier = modifier.height(54.dp).graphicsLayer { scaleX = scale; scaleY = scale },
    ) { Text(text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
}

@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Brand.TextHi,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "ghost-scale")
    OutlinedButton(
        onClick = onClick,
        interactionSource = src,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Brand.Stroke),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        modifier = modifier.height(54.dp).graphicsLayer { scaleX = scale; scaleY = scale },
    ) { Text(text, fontWeight = FontWeight.Medium, fontSize = 16.sp) }
}

/** Round translucent icon button (top bar). */
@Composable
fun RoundIconButton(
    @DrawableRes icon: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "round-scale")
    val bg by animateColorAsState(
        if (danger) Brand.Red.copy(alpha = if (pressed) 1f else 0.85f) else Brand.Glass,
        label = "round-bg",
    )
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(46.dp)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, Brand.GlassBorder, CircleShape)
            .clickable(interactionSource = src, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = description, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

/** Icon + caption button for the floating control bar. */
@Composable
fun ControlButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    activeColor: Color = Brand.Cyan,
    activeContent: Color = Brand.OnCyan,
) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "control-scale")
    val bg by animateColorAsState(
        when {
            !enabled -> Color(0x14FFFFFF)
            active -> activeColor
            else -> Color(0x29FFFFFF)
        },
        label = "control-bg",
    )
    val fg = when {
        !enabled -> Color(0x66FFFFFF)
        active -> activeContent
        else -> Color.White
    }
    Column(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(18.dp))
            .clickable(interactionSource = src, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(52.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = label, tint = fg, modifier = Modifier.size(24.dp))
        }
        Text(label, color = if (enabled) Color.White else Color(0x66FFFFFF), fontSize = 11.sp, maxLines = 1)
    }
}

// ------------------------------------------------------------------ status
@Composable
fun BatteryGlyph(level: Int, charging: Boolean, modifier: Modifier = Modifier) {
    val color = when {
        charging -> Brand.Emerald
        level in 0..15 -> Brand.Red
        else -> Color.White
    }
    Canvas(modifier.size(width = 22.dp, height = 11.dp)) {
        val bodyW = size.width - 3.dp.toPx()
        val bodyH = size.height
        drawRoundRect(
            color = color.copy(alpha = 0.9f),
            topLeft = Offset.Zero,
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(1.2.dp.toPx()),
        )
        val pad = 2.dp.toPx()
        val fillW = (bodyW - 2 * pad) * (level.coerceIn(0, 100) / 100f)
        if (level >= 0 && fillW > 0f) {
            drawRoundRect(
                color = color,
                topLeft = Offset(pad, pad),
                size = Size(fillW, bodyH - 2 * pad),
                cornerRadius = CornerRadius(1.5.dp.toPx()),
            )
        }
        drawRoundRect(
            color = color.copy(alpha = 0.9f),
            topLeft = Offset(bodyW + 0.5.dp.toPx(), bodyH * 0.3f),
            size = Size(2.dp.toPx(), bodyH * 0.4f),
            cornerRadius = CornerRadius(1.dp.toPx()),
        )
    }
}

/** Floating pill: "Connected (LAN|WAN)" plus live latency, bitrate and battery. */
@Composable
fun StatusPill(st: StreamState, modifier: Modifier = Modifier) {
    val streaming = st.phase == Phase.STREAMING
    val dot by animateColorAsState(
        when {
            streaming -> Brand.Emerald
            st.phase == Phase.ENDED -> Brand.Red
            else -> Brand.Amber
        },
        label = "pill-dot",
    )
    val title = if (streaming) {
        when (st.route) {
            Route.LAN -> "Connected (LAN)"
            Route.WAN, Route.RELAY -> "Connected (WAN)"
            Route.UNKNOWN -> "Connected"
        }
    } else {
        st.message.ifBlank { "Starting…" }
    }
    Column(modifier.glass(RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(dot, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 2)
        }
        if (streaming) {
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val latencyColor = when {
                    st.latencyMs < 0 -> Brand.TextLo
                    st.latencyMs < 60 -> Brand.Emerald
                    st.latencyMs < 150 -> Brand.Amber
                    else -> Brand.Red
                }
                Text(
                    if (st.latencyMs >= 0) "${st.latencyMs} ms" else "– ms",
                    color = latencyColor, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                )
                Text(formatKbps(st.bitrateKbps), color = Brand.TextHi, fontSize = 12.sp, maxLines = 1)
                if (st.batteryLevel >= 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        BatteryGlyph(st.batteryLevel, st.charging)
                        Text("${st.batteryLevel}%", color = Brand.TextHi, fontSize = 12.sp, maxLines = 1)
                    }
                }
                if (st.route == Route.RELAY) {
                    Text("relay", color = Brand.Amber, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ sheet building blocks
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        color = Brand.TextLo,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 1.sp,
        modifier = modifier,
    )
}

@Composable
fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Brand.Bg)
            .clickable(role = Role.Switch) { onChecked(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Brand.TextHi, fontWeight = FontWeight.Medium, fontSize = 15.sp)
            Text(subtitle, color = Brand.TextLo, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onChecked,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Brand.OnCyan,
                checkedTrackColor = Brand.Cyan,
                uncheckedThumbColor = Brand.TextLo,
                uncheckedTrackColor = Brand.Bg,
                uncheckedBorderColor = Brand.Stroke,
            ),
        )
    }
}

/** Segmented picker for the three video presets. */
@Composable
fun QualityChips(selected: Preset, onSelect: (Preset) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Brand.Bg)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Preset.values().forEach { p ->
            val sel = p == selected
            val bg by animateColorAsState(if (sel) Brand.Cyan else Color.Transparent, label = "chip-bg")
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(bg)
                    .clickable(role = Role.RadioButton) { onSelect(p) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    p.label,
                    color = if (sel) Brand.OnCyan else Brand.TextHi,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}
