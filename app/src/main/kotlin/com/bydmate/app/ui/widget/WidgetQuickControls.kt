package com.bydmate.app.ui.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bydmate.app.ui.theme.AccentGreen
import com.bydmate.app.ui.theme.CardSurface
import com.bydmate.app.ui.theme.TextMuted
import com.bydmate.app.ui.theme.TextPrimary

/** Commands exposed by the floating widget's quick-controls drawer. */
enum class WidgetQuickControl {
    DRIVER_SEAT_HEAT,
    PASSENGER_SEAT_HEAT,
    INTERIOR_LIGHT,
    DRL,
}

/**
 * A separate overlay directly below the read-only telemetry widget. It must remain separate:
 * the widget itself owns a raw touch listener for drag/long-press, which would consume Compose
 * button gestures if the controls lived in the same view.
 */
@Composable
internal fun WidgetQuickControlsView(
    alpha: Float,
    scaleFactor: Float,
    commandPending: Boolean,
    states: Map<WidgetQuickControl, Boolean?>,
    onToggle: (WidgetQuickControl) -> Unit,
) {
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density * scaleFactor,
        fontScale = baseDensity.fontScale,
    )
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }

    CompositionLocalProvider(LocalDensity provides scaledDensity) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + slideInVertically(initialOffsetY = { -it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { -it }),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(alpha.coerceIn(0.3f, 1.0f))
                    .background(CardSurface, RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp))
                    .padding(horizontal = 8.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text(
                    text = "БЫСТРЫЕ НАСТРОЙКИ",
                    color = TextMuted,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuickControlColumn(
                        modifier = Modifier.weight(1f),
                        title = "ВОДИТЕЛЬ",
                        subtitle = "Подогрев 2",
                        control = WidgetQuickControl.DRIVER_SEAT_HEAT,
                        enabled = states[WidgetQuickControl.DRIVER_SEAT_HEAT],
                        commandPending = commandPending,
                        onToggle = onToggle,
                    )
                    QuickControlColumn(
                        modifier = Modifier.weight(1f),
                        title = "ПАССАЖИР",
                        subtitle = "Подогрев 2",
                        control = WidgetQuickControl.PASSENGER_SEAT_HEAT,
                        enabled = states[WidgetQuickControl.PASSENGER_SEAT_HEAT],
                        commandPending = commandPending,
                        onToggle = onToggle,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    QuickControlColumn(
                        modifier = Modifier.weight(1f),
                        title = "ПЛАФОНЫ",
                        subtitle = "Свет салона",
                        control = WidgetQuickControl.INTERIOR_LIGHT,
                        enabled = states[WidgetQuickControl.INTERIOR_LIGHT],
                        commandPending = commandPending,
                        onToggle = onToggle,
                    )
                    QuickControlColumn(
                        modifier = Modifier.weight(1f),
                        title = "ДХО",
                        subtitle = "DRL",
                        control = WidgetQuickControl.DRL,
                        enabled = states[WidgetQuickControl.DRL],
                        commandPending = commandPending,
                        onToggle = onToggle,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickControlColumn(
    modifier: Modifier,
    title: String,
    subtitle: String,
    control: WidgetQuickControl,
    enabled: Boolean?,
    commandPending: Boolean,
    onToggle: (WidgetQuickControl) -> Unit,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
        Text(
            text = subtitle,
            color = TextPrimary,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
        QuickControlButton(
            modifier = Modifier.padding(top = 6.dp),
            label = when (enabled) {
                true -> "ВКЛ"
                false -> "ВЫКЛ"
                null -> "—"
            },
            active = enabled == true,
            enabled = !commandPending,
        ) { onToggle(control) }
    }
}

@Composable
private fun QuickControlButton(
    modifier: Modifier,
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val labelColor = if (active) CardSurface else Color.White
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) AccentGreen else TextMuted.copy(alpha = 0.45f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = labelColor.copy(alpha = if (enabled) 1f else 0.65f),
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
        )
    }
}
