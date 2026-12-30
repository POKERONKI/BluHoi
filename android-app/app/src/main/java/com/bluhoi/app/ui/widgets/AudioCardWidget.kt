package com.bluhoi.app.ui.widgets

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluhoi.app.audio.AudioUi
import com.bluhoi.app.core.Wire

private val BAND_GAINS = floatArrayOf(0.55f, 0.85f, 1f, 0.72f, 0.42f)

/** Карточка звука: переключатель приёма с ПК, имя активного Bluetooth-устройства, эквалайзер. */
@Composable
fun AudioCardWidget(
    audio: AudioUi,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    bufferLimitMs: Int = 65,
) {
    val scheme = MaterialTheme.colorScheme
    val live = audio.enabled && audio.connected

    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerHighest),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "Звук с ПК: ${if (audio.enabled) "включён" else "выключен"}, " +
                    "вывод ${audio.output}, буфер ${audio.bufferMs} мс, лимит $bufferLimitMs мс"
            },
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EqualizerBands(level = audio.level, active = live, modifier = Modifier.size(44.dp, 34.dp))
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Звук с ПК", style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
                    Text(
                        text = when {
                            !audio.enabled -> "приём выключен · $bufferLimitMs мс лимит"
                            audio.connecting -> "подключение ${Wire.HOST}:${Wire.AUDIO_PORT}… · $bufferLimitMs мс лимит"
                            audio.connected -> "${audio.output} · буфер ${audio.bufferMs} мс · $bufferLimitMs мс лимит"
                            else -> "ожидание аудиопотока · $bufferLimitMs мс лимит"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (live) scheme.primary else scheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = audio.enabled,
                    onCheckedChange = onToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = scheme.onPrimary,
                        checkedTrackColor = scheme.primary,
                        checkedBorderColor = Color.Transparent,
                        uncheckedThumbColor = scheme.surfaceContainerLowest,
                        uncheckedTrackColor = scheme.surfaceContainer,
                        uncheckedBorderColor = Color.Transparent,
                    ),
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val chipColor = if (audio.outputIsBluetooth) scheme.primaryContainer else scheme.surfaceContainer
                val chipText = if (audio.outputIsBluetooth) scheme.onPrimaryContainer else scheme.onSurfaceVariant
                Text(
                    text = if (audio.outputIsBluetooth) "Bluetooth" else "Локальный вывод",
                    style = MaterialTheme.typography.labelSmall,
                    color = chipText,
                    modifier = Modifier
                        .background(chipColor, RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
                Text(
                    text = audio.output,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = audio.error?.takeIf { it.isNotBlank() } ?: "48 кГц · 16 бит · стерео",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (audio.error == null) scheme.onSurfaceVariant else scheme.error,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Плавный анимированный эквалайзер входящего сигнала: 5 полос с разными коэффициентами. */
@Composable
private fun EqualizerBands(level: Float, active: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val fractions = BAND_GAINS.mapIndexed { index, gain ->
        val target = if (active) (level * gain * 1.35f).coerceIn(0.06f, 1f) else 0.06f
        animateFloatAsState(
            targetValue = target,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
                visibilityThreshold = 0.01f,
            ),
            label = "band-$index",
        ).value
    }
    val bandColor = if (active) scheme.primary else scheme.outlineVariant

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
            val bands = fractions.size
            val gap = size.width * 0.12f
            val bandWidth = (size.width - gap * (bands - 1)) / bands
            fractions.forEachIndexed { index, fraction ->
                val height = (size.height * (0.18f + 0.82f * fraction)).coerceIn(2f, size.height)
                val top = (size.height - height) / 2f
                val left = index * (bandWidth + gap)
                drawRoundRect(
                    color = bandColor,
                    topLeft = Offset(left, top),
                    size = Size(bandWidth, height),
                    cornerRadius = CornerRadius(bandWidth / 2f),
                )
            }
        }
    }
}
