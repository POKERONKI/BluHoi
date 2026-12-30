package com.bluhoi.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluhoi.app.audio.AudioUi
import com.bluhoi.app.core.LinkUi
import com.bluhoi.app.core.Wire
import com.bluhoi.app.ui.settings.PixelIcons
import com.bluhoi.app.ui.settings.RoundIconButton
import com.bluhoi.app.ui.theme.AppPrefs
import com.bluhoi.app.ui.widgets.AudioCardWidget
import com.bluhoi.app.ui.widgets.GamepadCardWidget
import com.bluhoi.app.ui.widgets.LatencyCapsuleWidget
import com.bluhoi.app.ui.widgets.LinkPhase
import com.bluhoi.app.ui.widgets.StatusFlowerWidget

/**
 * Dashboard из фигурных виджетов: «цветок» статуса, капсула телеметрии,
 * карточка геймпадов и карточка звука.
 */
@Composable
fun BluHoiDashboard(
    link: LinkUi,
    audio: AudioUi,
    onToggleLink: () -> Unit,
    onToggleAudio: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val bufferLimitMs by AppPrefs.audioBufferMs.collectAsState()
    val phase = when {
        !link.enabled -> LinkPhase.OFF
        link.connected -> LinkPhase.USB
        else -> LinkPhase.CONNECTING
    }

    Box(modifier = modifier.fillMaxSize().background(scheme.background)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            HeaderRow(gameMode = link.gameMode, onOpenSettings = onOpenSettings)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                StatusFlowerWidget(phase = phase, pingMs = link.pingMs, onToggle = onToggleLink)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FactTile("Порт", "${Wire.HOST}:${Wire.GAMEPAD_PORT}")
                    FactTile("Протокол", "13 байт")
                    FactTile("Пинг", if (link.pingMs >= 0) "${link.pingMs} ms" else "—")
                    FactTile(
                        "Статус",
                        link.error?.takeIf { it.isNotBlank() } ?: when {
                            link.connected -> "USB-мост активен"
                            link.enabled -> "поиск ПК…"
                            else -> "мост выключен"
                        },
                        accent = link.connected,
                    )
                }
            }

            LatencyCapsuleWidget(
                inputLatencyMs = link.pingMs,
                audioBufferMs = audio.bufferMs,
                live = link.connected && audio.connected,
            )

            LinkErrorBanner(
                error = link.error,
                enabled = link.enabled,
                onReconnect = onToggleLink,
            )

            GamepadCardWidget(pads = link.pads)

            AudioCardWidget(
                audio = audio,
                onToggle = onToggleAudio,
                bufferLimitMs = bufferLimitMs,
            )

            Text(
                text = "Game Mode держит экран включённым, пока подключён геймпад; " +
                    "через 30 с бездействия включается энергосберегающий оверлей.",
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )        }
    }
}

@Composable
private fun LinkErrorBanner(
    error: String?,
    enabled: Boolean,
    onReconnect: () -> Unit,
) {
    val message = error?.takeIf { it.isNotBlank() } ?: return
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.errorContainer, RoundedCornerShape(22.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (enabled) "Нет связи с ПК" else "Мост выключен",
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onErrorContainer,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onErrorContainer.copy(alpha = 0.85f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = if (enabled) "Переподключить" else "Включить",
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onErrorContainer,
            modifier = Modifier
                .background(scheme.error.copy(alpha = 0.18f), RoundedCornerShape(50))
                .clickable(role = Role.Button, onClick = onReconnect)
                .padding(horizontal = 14.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun HeaderRow(gameMode: Boolean, onOpenSettings: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .background(scheme.primaryContainer, RoundedCornerShape(34)),
            contentAlignment = Alignment.Center,
        ) {
            Text("B", style = MaterialTheme.typography.headlineMedium, color = scheme.onPrimaryContainer)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text("BluHoi", style = MaterialTheme.typography.titleLarge, color = scheme.onSurface)
            Text(
                text = if (gameMode) "Game Mode · экран активен" else "Низколатентный мост с ПК",
                style = MaterialTheme.typography.bodySmall,
                color = if (gameMode) scheme.primary else scheme.onSurfaceVariant,
            )
        }
        RoundIconButton(
            icon = PixelIcons.Gear,
            contentDescription = "Настройки",
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun FactTile(label: String, value: String, accent: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainerLowest, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = if (accent) scheme.primary else scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
