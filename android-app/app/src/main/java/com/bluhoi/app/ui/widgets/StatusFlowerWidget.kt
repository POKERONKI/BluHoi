package com.bluhoi.app.ui.widgets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluhoi.app.ui.BluHoiShapes

enum class LinkPhase { OFF, CONNECTING, USB }

/**
 * Виджет-«цветок» (scalloped circle из RoundedPolygon.star): верхняя подпись
 * `BluHoi · <пинг> ms` и крупный жирный статус `USB` / `OFF`. Тап включает/выключает мост.
 */
@Composable
fun StatusFlowerWidget(
    phase: LinkPhase,
    pingMs: Int,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier.size(184.dp),
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }

    val live = phase == LinkPhase.USB
    val breath = rememberInfiniteTransition(label = "blossom-breath")
    val morphProgress by breath.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (live) 2200 else 5200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "morph",
    )
    val tilt by breath.animateFloat(
        initialValue = -4f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Reverse),
        label = "tilt",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (phase == LinkPhase.CONNECTING) 0.96f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "press",
    )

    val petalColor by animateColorAsState(
        targetValue = when (phase) {
            LinkPhase.USB -> scheme.primary
            LinkPhase.CONNECTING -> scheme.secondaryContainer
            LinkPhase.OFF -> scheme.surfaceContainerHighest
        },
        animationSpec = tween(420),
        label = "petal",
    )
    val coreColor by animateColorAsState(
        targetValue = when (phase) {
            LinkPhase.USB -> scheme.onPrimary
            LinkPhase.CONNECTING -> scheme.primaryContainer
            LinkPhase.OFF -> scheme.surfaceContainerLowest
        },
        animationSpec = tween(420),
        label = "core",
    )
    val statusColor by animateColorAsState(
        targetValue = when (phase) {
            LinkPhase.USB -> scheme.onPrimary
            LinkPhase.CONNECTING -> scheme.onSecondaryContainer
            LinkPhase.OFF -> scheme.onSurfaceVariant
        },
        animationSpec = tween(420),
        label = "status-color",
    )

    val label = "BluHoi · ${if (pingMs >= 0) "$pingMs ms" else "—"}"
    Box(
        modifier = modifier
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onToggle,
            )
            .semantics {
                role = Role.Button
                contentDescription = "Статус моста: $label. Нажмите для переключения."
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = pressScale; scaleY = pressScale; rotationZ = tilt }) {
            val path = BluHoiShapes.blossomPath(size.width, size.height, morphProgress, inset = 2f)
            drawPath(path, petalColor)
            if (phase != LinkPhase.USB) {
                drawPath(
                    BluHoiShapes.blossomPath(size.width, size.height, morphProgress, inset = 10f),
                    coreColor,
                )
            } else {
                drawCircle(
                    color = coreColor.copy(alpha = 0.14f),
                    radius = size.minDimension * 0.33f,
                )
            }
            if (phase == LinkPhase.CONNECTING) {
                drawArc(
                    color = scheme.primary,
                    startAngle = 0f,
                    sweepAngle = 300f,
                    useCenter = false,
                    topLeft = Offset(size.width * 0.14f, size.height * 0.14f),
                    size = Size(size.width * 0.72f, size.height * 0.72f),
                    style = Stroke(width = 6f, cap = StrokeCap.Round),
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (phase == LinkPhase.USB) Color.White.copy(alpha = 0.86f) else scheme.onSurfaceVariant,
            )
            Text(
                text = when (phase) {
                    LinkPhase.USB -> "USB"
                    LinkPhase.CONNECTING -> "…"
                    LinkPhase.OFF -> "OFF"
                },
                style = MaterialTheme.typography.displayMedium,
                color = statusColor,
            )
        }
    }
}
