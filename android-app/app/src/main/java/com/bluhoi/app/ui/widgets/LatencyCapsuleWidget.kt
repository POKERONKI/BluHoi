package com.bluhoi.app.ui.widgets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluhoi.app.ui.BluHoiShapes
import com.bluhoi.app.ui.capsulePath

/**
 * Виджет телеметрии: капсула-«таблетка» с двумя контрастными круглыми бейджами —
 * задержка ввода (пакеты геймпадов, primary) и задержка аудиобуфера (surfaceContainerLowest).
 */
@Composable
fun LatencyCapsuleWidget(
    inputLatencyMs: Int,
    audioBufferMs: Int,
    live: Boolean,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val capsuleFill by animateColorAsState(
        targetValue = if (live) scheme.surfaceContainerHigh else scheme.surfaceContainerHighest,
        animationSpec = tween(420),
        label = "capsule-fill",
    )
    val badgeScale by animateFloatAsState(
        targetValue = if (live) 1f else 0.94f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "badge-scale",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(128.dp)
            .semantics {
                contentDescription = "Задержка ввода $inputLatencyMs мс, аудиобуфер $audioBufferMs мс"
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawPath(capsulePath(size.width, size.height), capsuleFill)
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MetricBadge(
                value = "${if (inputLatencyMs >= 0) inputLatencyMs else "—"}",
                unit = "ms",
                caption = "ввод",
                container = scheme.primary,
                content = scheme.onPrimary,
                scale = badgeScale,
            )
            Spacer(Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalAlignment = Alignment.Start,
            ) {
                Text(
                    text = if (live) "мост активен" else "ожидание",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (live) scheme.primary else scheme.onSurfaceVariant,
                )
                Text(
                    text = "TCP 19999 · эхо-пинг 1 Гц",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            MetricBadge(
                value = "$audioBufferMs",
                unit = "ms",
                caption = "аудио",
                container = scheme.surfaceContainerLowest,
                content = scheme.onSurface,
                scale = badgeScale,
            )
        }
    }
}

@Composable
private fun MetricBadge(
    value: String,
    unit: String,
    caption: String,
    container: Color,
    content: Color,
    scale: Float,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale }) {
                drawPath(BluHoiShapes.badgePath(size.width, size.height), container)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.headlineMedium,
                    color = content,
                )
                Text(
                    text = unit,
                    style = MaterialTheme.typography.labelSmall,
                    color = content.copy(alpha = 0.75f),
                )
            }
        }
        Text(
            text = caption,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
