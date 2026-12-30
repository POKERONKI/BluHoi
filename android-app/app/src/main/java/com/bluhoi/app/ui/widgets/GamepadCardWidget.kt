package com.bluhoi.app.ui.widgets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluhoi.app.core.PadSnapshot

/** Карточка геймпадов: 4 слота в стиле чек-листа Pixel с подсветкой нажатых кнопок. */
@Composable
fun GamepadCardWidget(
    pads: List<PadSnapshot>,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val attached = pads.count { it.attached }

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHighest),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Геймпады", style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
                Text(
                    text = "$attached / 4 слота",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (attached > 0) scheme.primary else scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            pads.forEach { pad -> PadSlotRow(pad) }
        }
    }
}

@Composable
private fun PadSlotRow(pad: PadSnapshot) {
    val scheme = MaterialTheme.colorScheme
    val pressed = pad.attached && pad.buttons != 0
    val highlight by animateColorAsState(
        targetValue = if (pressed) scheme.primary.copy(alpha = 0.12f) else Color.Transparent,
        animationSpec = tween(140),
        label = "slot-highlight",
    )
    val interaction = remember { MutableInteractionSource() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(highlight, RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = { /* слот выбирается автоматически; тап только подсвечивает карточку */ },
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .semantics {
                contentDescription = if (pad.attached) {
                    "Слот ${pad.slot + 1}: ${pad.name}"
                } else {
                    "Слот ${pad.slot + 1}: свободно"
                }
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SlotIndicator(active = pad.attached, pressed = pressed)
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (pad.attached) pad.name else "Слот ${pad.slot + 1} · ожидание",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (pad.attached) scheme.onSurface else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Text(
                    text = if (pad.attached) {
                        if (pad.pressedLabels.isEmpty()) "готов · deviceId ${pad.deviceId}"
                        else pad.pressedLabels.joinToString(" ")
                    } else {
                        "подключи Bluetooth- или USB-геймпад"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (pressed) scheme.primary else scheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (pad.attached) {
                StickPreview(pad)
            }
        }
        if (pad.attached && (pad.lt > 0.01f || pad.rt > 0.01f)) {
            Spacer(Modifier.height(8.dp))
            TriggerBars(left = pad.lt, right = pad.rt)
        }
    }
}

@Composable
private fun SlotIndicator(active: Boolean, pressed: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val fill by animateColorAsState(
        targetValue = when {
            pressed -> scheme.primary
            active -> scheme.primaryContainer
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "slot-dot",
    )
    Box(modifier = Modifier.size(26.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2f - 2f
            if (active) {
                drawCircle(color = fill, radius = radius)
            } else {
                drawCircle(
                    color = scheme.outlineVariant,
                    radius = radius,
                    style = Stroke(width = 3f),
                )
            }
        }
        if (active) {
            Text(
                text = if (pressed) "●" else "✓",
                style = MaterialTheme.typography.labelSmall,
                color = if (pressed) scheme.onPrimary else scheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun StickPreview(pad: PadSnapshot) {
    val scheme = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        MiniStick(pad.lx, pad.ly, scheme.surfaceContainer, scheme.primary)
        MiniStick(pad.rx, pad.ry, scheme.surfaceContainer, scheme.secondary)
    }
}

@Composable
private fun MiniStick(x: Float, y: Float, track: Color, dot: Color) {
    Box(modifier = Modifier.size(34.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f - 1.5f
            drawCircle(color = track, radius = r)
            drawCircle(color = dot.copy(alpha = 0.25f), radius = r, style = Stroke(width = 3f))
            val offset = Offset(
                x = center.x + x * r * 0.62f,
                y = center.y + y * r * 0.62f,
            )
            drawCircle(color = dot, radius = 6f, center = offset)
        }
    }
}

@Composable
private fun TriggerBars(left: Float, right: Float) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("LT", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        TriggerTrack(value = left, color = scheme.primary, modifier = Modifier.weight(1f))
        Text("RT", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
        TriggerTrack(value = right, color = scheme.secondary, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TriggerTrack(value: Float, color: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier.height(6.dp)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = CornerRadius(size.height / 2f)
            drawRoundRect(color = color.copy(alpha = 0.16f), cornerRadius = radius)
            val fraction = value.coerceIn(0f, 1f)
            if (fraction > 0.01f) {
                val width = size.width * fraction
                drawRoundRect(
                    color = color,
                    cornerRadius = CornerRadius(minOf(radius.x, width / 2f)),
                    size = Size(width, size.height),
                )
            }
        }
    }
}
