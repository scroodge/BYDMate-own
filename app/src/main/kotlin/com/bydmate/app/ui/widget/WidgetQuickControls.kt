package com.bydmate.app.ui.widget

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bydmate.app.R
import com.bydmate.app.ui.theme.AccentGreen
import com.bydmate.app.ui.theme.CardBorder
import com.bydmate.app.ui.theme.CardSurface
import com.bydmate.app.ui.theme.TextMuted
import com.bydmate.app.ui.theme.TextSecondary

/** Commands exposed by the floating widget's quick-controls panel. */
enum class WidgetQuickControl {
    DRIVER_SEAT_HEAT,
    PASSENGER_SEAT_HEAT,
    DRIVER_SEAT_VENT,
    PASSENGER_SEAT_VENT,
    REAR_DEFROST,
    RECIRCULATION,
    AUTO_CLIMATE,
    WIPER_SERVICE,
    DRL,
    BRIGHTNESS,
    ;

    companion object {
        /** Default composition/order of the large quick-panel tiles (seat heat/vent are per seat). */
        val defaultOrder: List<WidgetQuickControl> = values().toList()
    }
}

internal const val QUICK_PANEL_BASE_WIDTH_DP = 560
internal const val QUICK_PANEL_TILE_HEIGHT_DP = 78
internal const val QUICK_PANEL_PADDING_H_DP = 14
internal const val QUICK_PANEL_PADDING_V_DP = 12
internal const val QUICK_PANEL_HEADER_HEIGHT_DP = 30
internal const val QUICK_PANEL_HEADER_GAP_DP = 10
internal const val QUICK_PANEL_GRID_GAP_DP = 10

internal fun quickPanelRows(controlCount: Int, columns: Int): Int =
    if (controlCount <= 0 || columns <= 0) 0 else (controlCount + columns - 1) / columns

/**
 * Panel height in base dp at [WidgetPanelConfig.buttonScale] = 1, before panel scale.
 * The popup has no title header; only the draggable standalone panel shows one.
 */
internal fun quickPanelHeightDp(config: WidgetPanelConfig, includeHeader: Boolean = true): Int {
    val rows = quickPanelRows(config.controls.size, config.gridColumns)
    val tileHeight = (QUICK_PANEL_TILE_HEIGHT_DP * config.buttonScale).toInt()
    var height = QUICK_PANEL_PADDING_V_DP * 2
    if (includeHeader) height += QUICK_PANEL_HEADER_HEIGHT_DP
    if (rows > 0) {
        if (includeHeader) height += QUICK_PANEL_HEADER_GAP_DP
        height += rows * tileHeight + (rows - 1) * QUICK_PANEL_GRID_GAP_DP
    } else if (!includeHeader) {
        height = maxOf(height, 72)  // room for the "choose buttons" hint
    }
    return height
}

internal fun nextQuickControlLevel(control: WidgetQuickControl, current: Int?): Int =
    when (control) {
        WidgetQuickControl.DRIVER_SEAT_HEAT,
        WidgetQuickControl.PASSENGER_SEAT_HEAT,
        WidgetQuickControl.DRIVER_SEAT_VENT,
        WidgetQuickControl.PASSENGER_SEAT_VENT,
        -> ((current ?: 0) + 1) % 3
        else -> if (current == 1) 0 else 1
    }

internal fun WidgetQuickControl.label(): String = when (this) {
    WidgetQuickControl.DRIVER_SEAT_HEAT -> "ПОДОГРЕВ ВОДИТЕЛЯ"
    WidgetQuickControl.PASSENGER_SEAT_HEAT -> "ПОДОГРЕВ ПАССАЖИРА"
    WidgetQuickControl.DRIVER_SEAT_VENT -> "ОБДУВ ВОДИТЕЛЯ"
    WidgetQuickControl.PASSENGER_SEAT_VENT -> "ОБДУВ ПАССАЖИРА"
    WidgetQuickControl.REAR_DEFROST -> "ЗАДНЕЕ СТЕКЛО"
    WidgetQuickControl.RECIRCULATION -> "РЕЦИРКУЛЯЦИЯ"
    WidgetQuickControl.AUTO_CLIMATE -> "АВТО ОБДУВ"
    WidgetQuickControl.WIPER_SERVICE -> "СЕРВИС ДВОРНИКОВ"
    WidgetQuickControl.DRL -> "ДХО"
    WidgetQuickControl.BRIGHTNESS -> "ЯРКОСТЬ ДЕНЬ / НОЧЬ"
}

/**
 * Neon line-art icon raster extracted from the owner's reference sheets. The level is:
 * 0/null = off, 1 = level 1 (or single on state), 2 = level 2 for seat heat/vent.
 * Brightness uses 1 = day (sun), 0 = night (moon), null = combined sun+moon.
 */
internal fun WidgetQuickControl.iconRes(level: Int?): Int = when (this) {
    WidgetQuickControl.DRIVER_SEAT_HEAT -> when (level) {
        1 -> R.drawable.qc_heat_driver_l1
        2 -> R.drawable.qc_heat_driver_l2
        else -> R.drawable.qc_heat_driver_off
    }
    WidgetQuickControl.PASSENGER_SEAT_HEAT -> when (level) {
        1 -> R.drawable.qc_heat_passenger_l1
        2 -> R.drawable.qc_heat_passenger_l2
        else -> R.drawable.qc_heat_passenger_off
    }
    WidgetQuickControl.DRIVER_SEAT_VENT -> when (level) {
        1 -> R.drawable.qc_vent_driver_l1
        2 -> R.drawable.qc_vent_driver_l2
        else -> R.drawable.qc_vent_driver_off
    }
    WidgetQuickControl.PASSENGER_SEAT_VENT -> when (level) {
        1 -> R.drawable.qc_vent_passenger_l1
        2 -> R.drawable.qc_vent_passenger_l2
        else -> R.drawable.qc_vent_passenger_off
    }
    WidgetQuickControl.REAR_DEFROST ->
        if (level == 1) R.drawable.qc_defrost_on else R.drawable.qc_defrost_off
    WidgetQuickControl.RECIRCULATION ->
        if (level == 1) R.drawable.qc_recirc_on else R.drawable.qc_recirc_off
    WidgetQuickControl.AUTO_CLIMATE ->
        if (level == 1) R.drawable.qc_auto_on else R.drawable.qc_auto_off
    WidgetQuickControl.WIPER_SERVICE ->
        if (level == 1) R.drawable.qc_wiper_on else R.drawable.qc_wiper_off
    WidgetQuickControl.DRL ->
        if (level == 1) R.drawable.qc_drl_on else R.drawable.qc_drl_off
    WidgetQuickControl.BRIGHTNESS -> when (level) {
        1 -> R.drawable.qc_brightness_day_on
        0 -> R.drawable.qc_brightness_moon_on
        else -> R.drawable.qc_brightness_unknown
    }
}

/** Accent used for an active tile's border, background and glow; matches the neon art. */
internal fun WidgetQuickControl.activeColor(): Color = when (this) {
    WidgetQuickControl.DRIVER_SEAT_HEAT -> Color(0xFFFACC15)
    WidgetQuickControl.PASSENGER_SEAT_HEAT -> Color(0xFFFACC15)
    WidgetQuickControl.DRIVER_SEAT_VENT -> AccentGreen
    WidgetQuickControl.PASSENGER_SEAT_VENT -> AccentGreen
    WidgetQuickControl.REAR_DEFROST -> Color(0xFFFACC15)
    WidgetQuickControl.RECIRCULATION -> Color(0xFFFACC15)
    WidgetQuickControl.AUTO_CLIMATE -> AccentGreen
    WidgetQuickControl.WIPER_SERVICE -> Color(0xFF7DD3FC)
    WidgetQuickControl.DRL -> AccentGreen
    WidgetQuickControl.BRIGHTNESS -> Color(0xFFFACC15)
}

/** Level-aware accent: seat heat L1 yellow / L2 red; seat vent L1 green / L2 blue. */
internal fun WidgetQuickControl.accentColor(level: Int?): Color = when (this) {
    WidgetQuickControl.DRIVER_SEAT_HEAT,
    WidgetQuickControl.PASSENGER_SEAT_HEAT,
    -> if (level == 2) Color(0xFFFF5A5A) else Color(0xFFFACC15)
    WidgetQuickControl.DRIVER_SEAT_VENT,
    WidgetQuickControl.PASSENGER_SEAT_VENT,
    -> if (level == 2) Color(0xFF38BDF8) else AccentGreen
    else -> activeColor()
}

/**
 * Wide quick-controls overlay. Used both as the popup below the compact widget
 * (tap the widget) and as the standalone large panel placed on the home screen.
 * It is a separate overlay window because the compact widget owns a raw touch
 * listener that would swallow Compose clicks/two-finger gestures.
 */
@Composable
internal fun WidgetQuickControlsView(
    alpha: Float,
    config: WidgetPanelConfig,
    isStandalone: Boolean,
    commandPending: Boolean,
    states: Map<WidgetQuickControl, Int?>,
    onToggle: (WidgetQuickControl) -> Unit,
    onDragHeader: ((Float, Float) -> Unit)? = null,
    onDragEnd: (() -> Unit)? = null,
) {
    val baseDensity = LocalDensity.current
    val scaledDensity = Density(
        density = baseDensity.density * config.scale,
        fontScale = baseDensity.fontScale,
    )

    CompositionLocalProvider(LocalDensity provides scaledDensity) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .alpha(alpha.coerceIn(0.3f, 1.0f))
                .background(CardSurface, RoundedCornerShape(18.dp))
                .border(1.dp, CardBorder, RoundedCornerShape(18.dp))
                .padding(horizontal = QUICK_PANEL_PADDING_H_DP.dp, vertical = QUICK_PANEL_PADDING_V_DP.dp),
            verticalArrangement = Arrangement.spacedBy(QUICK_PANEL_GRID_GAP_DP.dp),
        ) {
            if (isStandalone) {
                val headerDrag = if (onDragHeader != null) {
                    Modifier.pointerInput(onDragHeader, onDragEnd) {
                        detectDragGestures(
                            onDragEnd = { onDragEnd?.invoke() },
                            onDragCancel = { onDragEnd?.invoke() },
                        ) { change, dragAmount ->
                            change.consume()
                            onDragHeader(dragAmount.x, dragAmount.y)
                        }
                    }
                } else {
                    Modifier
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(QUICK_PANEL_HEADER_HEIGHT_DP.dp)
                        .then(headerDrag),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "КЛИМАТ И ФУНКЦИИ",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = "≡ перетащить",
                        color = TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }

            val controls = config.controls
            if (controls.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Выберите кнопки в настройках виджета",
                        color = TextMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(QUICK_PANEL_GRID_GAP_DP.dp)) {
                    val columns = config.gridColumns.coerceAtLeast(1)
                    controls.chunked(columns).forEach { rowControls ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(QUICK_PANEL_GRID_GAP_DP.dp),
                        ) {
                            rowControls.forEach { control ->
                                QuickControlTile(
                                    modifier = Modifier.weight(1f),
                                    control = control,
                                    level = states[control],
                                    commandPending = commandPending,
                                    buttonScale = config.buttonScale,
                                    iconScale = config.iconScale,
                                    onClick = { onToggle(control) },
                                )
                            }
                            repeat(columns - rowControls.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickControlTile(
    modifier: Modifier,
    control: WidgetQuickControl,
    level: Int?,
    commandPending: Boolean,
    buttonScale: Float,
    iconScale: Float,
    onClick: () -> Unit,
) {
    val accent = control.accentColor(level)
    val isActive = (level ?: 0) > 0
    val shape = RoundedCornerShape(12.dp)
    val background = if (isActive) accent.copy(alpha = 0.24f) else Color(0xFF16243A)
    val borderColor = if (isActive) accent else CardBorder
    val tileHeight = (QUICK_PANEL_TILE_HEIGHT_DP * buttonScale).dp

    val tileModifier = modifier
        .height(tileHeight)
        .then(
            if (isActive) {
                Modifier.shadow(10.dp, shape, clip = false, ambientColor = accent, spotColor = accent)
            } else {
                Modifier
            }
        )
        .background(background, shape)
        .border(if (isActive) 2.dp else 1.dp, borderColor, shape)
        .clip(shape)
        .clickable(enabled = !commandPending, role = Role.Button, onClick = onClick)
        .alpha(if (commandPending) 0.65f else 1f)

    BoxWithConstraints(
        modifier = tileModifier.padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        val maxSide = minOf(maxWidth.value, maxHeight.value)
        val iconSide = (52f * buttonScale * iconScale).coerceAtMost(maxSide)
        Image(
            painter = painterResource(id = control.iconRes(level)),
            contentDescription = control.label() + if (level == null) " — состояние неизвестно" else "",
            modifier = Modifier.size(iconSide.dp),
        )
        if (level == null) {
            Text("?", color = TextMuted, fontSize = 12.sp, modifier = Modifier.align(Alignment.TopEnd))
        }
    }
}
