package com.bluhoi.app.ui.widgets

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluhoi.app.ui.BluHoiShapes

/**
 * Тёмный энергосберегающий оверлей Game Mode: включается через 30 с бездействия,
 * когда подключён хотя бы один геймпад. Любое нажатие возвращает интерфейс.
 */
@Composable
fun GameModeOverlay(
    statusLine: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val fade = rememberInfiniteTransition(label = "idle-pulse")
    val progress by fade.animateFloat(
        initialValue = 0.25f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val tint by animateColorAsState(
        targetValue = Color(0xFF17131F).copy(alpha = 0.97f),
        animationSpec = tween(320),
        label = "tint",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tint)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            )
            .semantics { contentDescription = "Энергосберегающий режим: $statusLine. Нажмите, чтобы вернуться." },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(modifier = Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.35f + 0.65f * progress }) {
                    drawPath(
                        BluHoiShapes.blossomPath(size.width, size.height, progress),
                        scheme.primary.copy(alpha = 0.85f),
                    )
                }
                Text(
                    text = "●",
                    style = MaterialTheme.typography.headlineMedium,
                    color = scheme.onPrimary,
                )
            }
            Text(
                text = "Game Mode",
                style = MaterialTheme.typography.titleLarge,
                color = Color.White.copy(alpha = 0.55f + 0.45f * progress),
                modifier = Modifier.padding(top = 18.dp),
            )
            Text(
                text = statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.padding(top = 6.dp, start = 28.dp, end = 28.dp),
            )
        }
    }
}
