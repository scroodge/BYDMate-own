package com.bydmate.app.ui.widget

import com.bydmate.app.data.autoservice.AdbOnDeviceClient
import com.bydmate.app.data.autoservice.AutoserviceActuation
import com.bydmate.app.data.autoservice.AutoserviceRead
import com.bydmate.app.data.autoservice.FidRegistry
import com.bydmate.app.data.remote.CommandAllowlist
import com.bydmate.app.service.TrackingService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay

private const val READ_RETRIES = 3
private const val READ_RETRY_DELAY_MS = 250L
private const val FAN_MIN = 0
private const val FAN_MAX = 7
private const val TEMP_MIN = 17
private const val TEMP_MAX = 33
private const val BRIGHTNESS_DAY_MIN = 100

/** Local, explicit actions from the floating widget; they use direct autoservice writes only. */
@Singleton
class WidgetQuickCommandExecutor @Inject constructor(
    private val adbClient: AdbOnDeviceClient,
) {
    sealed interface Result {
        data class Sent(val message: String, val verified: Boolean, val changed: Boolean = true) : Result
        data class Rejected(val reason: String) : Result
        data object Failed : Result
    }

    /**
     * Current quick-control state read straight from autoservice (read fids verified on car `way`,
     * docs/AUTOSERVICE_ACTUATION.md). Brightness is the head-unit screen setting read over the
     * same on-device ADB shell. Rear-window defrost has no read-back fid and is intentionally
     * omitted because its actual state cannot be confirmed.
     */
    suspend fun readQuickControlStates(): Map<WidgetQuickControl, Int?> {
        if (!ensureAdb()) return emptyMap()
        val reads = listOf(
            AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FID_DRIVER_SEAT_HEAT),      // 0
            AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FID_PASSENGER_SEAT_HEAT),   // 1
            AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FID_DRIVER_SEAT_VENT),      // 2
            AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FID_PASSENGER_SEAT_VENT),   // 3
            AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_AC, FidRegistry.FID_AC_CYCLE_MODE),   // 4
            AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_AC, FidRegistry.FID_AC_CONTROL_MODE), // 5
            AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_SETTING, FidRegistry.FID_WIPER_SERVICE_STATE), // 6
            AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_DRL_STATE), // 7
        )
        val values = adbClient.execAutoserviceReads(reads) ?: return emptyMap()
        val brightness = runCatching { adbClient.readScreenBrightness() }.getOrNull()

        val states = mutableMapOf<WidgetQuickControl, Int?>()
        // Separate per-seat controls with distinct off / level 1 / level 2 states.
        states[WidgetQuickControl.DRIVER_SEAT_HEAT] = seatHeatLevel(values.getOrNull(0))
        states[WidgetQuickControl.PASSENGER_SEAT_HEAT] = seatHeatLevel(values.getOrNull(1))
        states[WidgetQuickControl.DRIVER_SEAT_VENT] = seatVentLevel(values.getOrNull(2))
        states[WidgetQuickControl.PASSENGER_SEAT_VENT] = seatVentLevel(values.getOrNull(3))
        states[WidgetQuickControl.RECIRCULATION] = recirculationInternal(values.getOrNull(4)).toLevel()
        states[WidgetQuickControl.AUTO_CLIMATE] = autoClimateActive(values.getOrNull(5)).toLevel()
        states[WidgetQuickControl.WIPER_SERVICE] = wiperServiceOn(values.getOrNull(6)).toLevel()
        states[WidgetQuickControl.DRL] = drlOn(values.getOrNull(7)).toLevel()
        if (brightness != null) {
            states[WidgetQuickControl.BRIGHTNESS] = brightnessDayActive(brightness).toLevel()
        }
        return states
    }

    /**
     * Sets one quick-panel control to [level]: seat heat and seat ventilation use
     * 0 = off, 1 = level 1, 2 = level 2; all other controls use 0 = off/night, 1 = on/day.
     */
    suspend fun set(control: WidgetQuickControl, level: Int): Result {
        val isSeatLevel = control == WidgetQuickControl.DRIVER_SEAT_HEAT ||
            control == WidgetQuickControl.PASSENGER_SEAT_HEAT ||
            control == WidgetQuickControl.DRIVER_SEAT_VENT ||
            control == WidgetQuickControl.PASSENGER_SEAT_VENT
        val maxLevel = if (isSeatLevel) 2 else 1
        if (level !in 0..maxLevel) return Result.Failed
        val enabled = level == 1
        val data = TrackingService.lastData.value
        if (control != WidgetQuickControl.BRIGHTNESS) {
            // Comfort controls are intentionally usable while driving (same rule as climate).
            // Wiper service mode moves the wipers, so it stays stationary-only like remote commands.
            if (control == WidgetQuickControl.WIPER_SERVICE) {
                CommandAllowlist.movementBlockReason("wiper_service", data)?.let {
                    return Result.Rejected(it)
                }
            }
            if (control == WidgetQuickControl.DRL) {
                CommandAllowlist.movementBlockReason("drl", data)?.let {
                    return Result.Rejected(it)
                }
            }
            CommandAllowlist.auxVoltageBlockReason(data)?.let { return Result.Rejected(it) }
        }
        if (!ensureAdb()) return Result.Failed

        return when (control) {
            // Separate per-seat seat heaters: 0 off / 1 level 1 / 2 level 2.
            WidgetQuickControl.DRIVER_SEAT_HEAT -> {
                val action = heatLevelAction(control, level) ?: return Result.Failed
                runVerifiedActions(listOf(action), "Подогрев водителя: ${levelLabel(level)}")
            }
            WidgetQuickControl.PASSENGER_SEAT_HEAT -> {
                val action = heatLevelAction(control, level) ?: return Result.Failed
                runVerifiedActions(listOf(action), "Подогрев пассажира: ${levelLabel(level)}")
            }
            // Separate per-seat ventilation: 0 off / 1 level 1 / 2 level 2.
            WidgetQuickControl.DRIVER_SEAT_VENT -> {
                val action = ventLevelAction(control, level) ?: return Result.Failed
                runVerifiedActions(listOf(action), "Обдув водителя: ${levelLabel(level)}")
            }
            WidgetQuickControl.PASSENGER_SEAT_VENT -> {
                val action = ventLevelAction(control, level) ?: return Result.Failed
                runVerifiedActions(listOf(action), "Обдув пассажира: ${levelLabel(level)}")
            }
            WidgetQuickControl.REAR_DEFROST -> {
                val action = if (enabled) AutoserviceActuation.AC_REAR_DEFROST_ON
                else AutoserviceActuation.AC_REAR_DEFROST_OFF
                runVerifiedActions(listOf(action), "Заднее стекло: ${if (enabled) "включено" else "выключено"}")
            }
            WidgetQuickControl.RECIRCULATION -> {
                val action = if (enabled) AutoserviceActuation.AC_RECIRCULATION_INTERNAL
                else AutoserviceActuation.AC_RECIRCULATION_FRESH
                runVerifiedActions(listOf(action), "Рециркуляция: ${if (enabled) "внутренний воздух" else "наружный воздух"}")
            }
            WidgetQuickControl.AUTO_CLIMATE -> {
                val action = if (enabled) AutoserviceActuation.AC_AUTO else AutoserviceActuation.AC_MANUAL
                runVerifiedActions(listOf(action), "Авто-обдув: ${if (enabled) "включено" else "выключено"}")
            }
            WidgetQuickControl.WIPER_SERVICE -> {
                val action = if (enabled) AutoserviceActuation.WIPER_SERVICE_ON
                else AutoserviceActuation.WIPER_SERVICE_OFF
                runVerifiedActions(listOf(action), "Сервис дворников: ${if (enabled) "включено" else "выключено"}")
            }
            WidgetQuickControl.DRL -> {
                val action = if (enabled) AutoserviceActuation.DRL_ON else AutoserviceActuation.DRL_OFF
                runVerifiedActions(listOf(action), "ДХО: ${if (enabled) "включено" else "выключено"}")
            }
            WidgetQuickControl.BRIGHTNESS -> {
                val day = level == 1
                val ok = runCatching { adbClient.setScreenBrightness(day = day) }.getOrDefault(false)
                if (ok) Result.Sent("Яркость планшета: ${if (day) "день" else "ночь"}", verified = true)
                else Result.Failed
            }
        }
    }

    /** Two-finger horizontal swipe on the compact widget: step fan speed 0..7 by [delta]. */
    suspend fun adjustFanSpeed(delta: Int): Result {
        val data = TrackingService.lastData.value
        CommandAllowlist.auxVoltageBlockReason(data)?.let { return Result.Rejected(it) }
        if (!ensureAdb()) return Result.Failed
        val current = adbClient.execAutoserviceReads(
            listOf(AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_AC, FidRegistry.FID_AC_WIND_LEVEL)),
        )?.firstOrNull() ?: return Result.Failed
        if (current !in FAN_MIN..FAN_MAX) return Result.Failed
        val next = (current + delta).coerceIn(FAN_MIN, FAN_MAX)
        if (next == current) return Result.Sent("Вентилятор: $next (предел)", verified = true, changed = false)
        val action = fanLevelAction(next) ?: return Result.Failed
        return runVerifiedActions(listOf(action), "Вентилятор: $next")
    }

    /** Two-finger vertical swipe on the compact widget: step cabin temperature 17..33 °C by [delta]. */
    suspend fun adjustTemperature(delta: Int): Result {
        val data = TrackingService.lastData.value
        CommandAllowlist.auxVoltageBlockReason(data)?.let { return Result.Rejected(it) }
        if (!ensureAdb()) return Result.Failed
        val current = adbClient.execAutoserviceReads(
            listOf(AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_AC, FidRegistry.FID_AC_TEMP_MAIN)),
        )?.firstOrNull() ?: return Result.Failed
        if (current !in TEMP_MIN..TEMP_MAX) return Result.Failed
        val next = (current + delta).coerceIn(TEMP_MIN, TEMP_MAX)
        if (next == current) return Result.Sent("Температура: $next°C (предел)", verified = true, changed = false)
        val action = temperatureAction(next) ?: return Result.Failed
        return runVerifiedActions(listOf(action), "Температура: $next°C")
    }

    private suspend fun ensureAdb(): Boolean {
        if (adbClient.isConnected()) return true
        return adbClient.connect().isSuccess
    }

    /**
     * Executes fixed actions one after another. Verified read-back is retried without resending
     * the write, because autoservice can acknowledge before the controller reports the new state.
     */
    private suspend fun runVerifiedActions(actions: List<AutoserviceActuation>, message: String): Result {
        var verified = true
        for (action in actions) {
            val outcome = adbClient.executeAutoserviceActuation(action) ?: return Result.Failed
            if (!outcome.accepted) return Result.Failed
            if (outcome.verified == true) continue
            if (outcome.verified == null) {
                verified = false // accepted, but no read-back fid
                continue
            }
            if (!waitForActionState(action)) return Result.Failed
        }
        return Result.Sent(message, verified)
    }

    private suspend fun waitForActionState(action: AutoserviceActuation): Boolean {
        val read = action.readBack ?: return true
        val expected = action.expectedReadBack ?: return false
        repeat(READ_RETRIES) {
            delay(READ_RETRY_DELAY_MS)
            val observed = adbClient.execAutoserviceReads(listOf(read))?.firstOrNull()
            if (observed == expected) return true
        }
        return false
    }
}

internal fun WidgetQuickCommandExecutor.Result.confirmedChange(): Boolean =
    this is WidgetQuickCommandExecutor.Result.Sent && verified && changed

internal fun WidgetQuickCommandExecutor.Result.displayMessage(): String = when (this) {
    is WidgetQuickCommandExecutor.Result.Sent ->
        if (verified) message else "Команда отправлена, состояние не подтверждено"
    is WidgetQuickCommandExecutor.Result.Rejected -> "Команда отклонена: $reason"
    WidgetQuickCommandExecutor.Result.Failed -> "Не удалось подтвердить команду"
}

// Read fids used by the widget's state refresh (verified on car `way`, docs/AUTOSERVICE_ACTUATION.md).
private const val FID_DRIVER_SEAT_HEAT = 1335885835
private const val FID_PASSENGER_SEAT_HEAT = 1335885843
private const val FID_DRIVER_SEAT_VENT = 1335885832
private const val FID_PASSENGER_SEAT_VENT = 1335885840

/** Seat-heat read value: 1 off, 2 level 1, 3 level 2 → 0 / 1 / 2; else unknown. */
internal fun seatHeatLevel(raw: Int?): Int? = when (raw) {
    1 -> 0
    2 -> 1
    3 -> 2
    else -> null
}

/** Seat-ventilation read value uses the same 1 off / 2 level 1 / 3 level 2 encoding. */
internal fun seatVentLevel(raw: Int?): Int? = when (raw) {
    1 -> 0
    2 -> 1
    3 -> 2
    else -> null
}

/** Backwards-compatible boolean view used by older tests/diagnostics. */
internal fun seatHeatOn(raw: Int?): Boolean? = seatHeatLevel(raw)?.let { it > 0 }

/** Backwards-compatible boolean view used by older tests/diagnostics. */
internal fun seatVentOn(raw: Int?): Boolean? = seatVentLevel(raw)?.let { it > 0 }

internal fun Boolean?.toLevel(): Int? = this?.let { if (it) 1 else 0 }

internal fun levelLabel(level: Int): String = when (level) {
    0 -> "выключено"
    1 -> "уровень 1"
    2 -> "уровень 2"
    else -> "?"
}

internal fun heatLevelAction(control: WidgetQuickControl, level: Int): AutoserviceActuation? = when (control) {
    WidgetQuickControl.DRIVER_SEAT_HEAT -> when (level) {
        0 -> AutoserviceActuation.DRIVER_SEAT_HEAT_OFF
        1 -> AutoserviceActuation.DRIVER_SEAT_HEAT_LEVEL_1
        2 -> AutoserviceActuation.DRIVER_SEAT_HEAT_LEVEL_2
        else -> null
    }
    WidgetQuickControl.PASSENGER_SEAT_HEAT -> when (level) {
        0 -> AutoserviceActuation.PASSENGER_SEAT_HEAT_OFF
        1 -> AutoserviceActuation.PASSENGER_SEAT_HEAT_LEVEL_1
        2 -> AutoserviceActuation.PASSENGER_SEAT_HEAT_LEVEL_2
        else -> null
    }
    else -> null
}

internal fun ventLevelAction(control: WidgetQuickControl, level: Int): AutoserviceActuation? = when (control) {
    WidgetQuickControl.DRIVER_SEAT_VENT -> when (level) {
        0 -> AutoserviceActuation.DRIVER_SEAT_VENT_SET_OFF
        1 -> AutoserviceActuation.DRIVER_SEAT_VENT_SET_LEVEL_1
        2 -> AutoserviceActuation.DRIVER_SEAT_VENT_SET_LEVEL_2
        else -> null
    }
    WidgetQuickControl.PASSENGER_SEAT_VENT -> when (level) {
        0 -> AutoserviceActuation.PASSENGER_SEAT_VENT_SET_OFF
        1 -> AutoserviceActuation.PASSENGER_SEAT_VENT_SET_LEVEL_1
        2 -> AutoserviceActuation.PASSENGER_SEAT_VENT_SET_LEVEL_2
        else -> null
    }
    else -> null
}

/** Recirculation read-back: 0 fresh air, 1 recirculated cabin air. */
internal fun recirculationInternal(raw: Int?): Boolean? = when (raw) {
    0 -> false
    1 -> true
    else -> null
}

/**
 * AC control mode on car `way` (visual acceptance 2026-11-14): write/read 0 lights the
 * A/C AUTO indicator; 1 is manual and clears it.
 */
internal fun autoClimateActive(raw: Int?): Boolean? = when (raw) {
    0 -> true
    1 -> false
    else -> null
}

/** Wiper service read-back: 1 open/service, 2 closed. Only 1 is an active service state. */
internal fun wiperServiceOn(raw: Int?): Boolean? = when (raw) {
    1 -> true
    2 -> false
    else -> null
}

/** Day mode is the bright half of the panel's fixed Day/Night brightness toggle. */
internal fun brightnessDayActive(raw: Int?): Boolean? = raw?.let { it >= BRIGHTNESS_DAY_MIN }

internal fun fanLevelAction(level: Int): AutoserviceActuation? = when (level) {
    0 -> AutoserviceActuation.AC_FAN_0
    1 -> AutoserviceActuation.AC_FAN_1
    2 -> AutoserviceActuation.AC_FAN_2
    3 -> AutoserviceActuation.AC_FAN_3
    4 -> AutoserviceActuation.AC_FAN_4
    5 -> AutoserviceActuation.AC_FAN_5
    6 -> AutoserviceActuation.AC_FAN_6
    7 -> AutoserviceActuation.AC_FAN_7
    else -> null
}

internal fun temperatureAction(tempC: Int): AutoserviceActuation? = when (tempC) {
    17 -> AutoserviceActuation.AC_TEMP_17
    18 -> AutoserviceActuation.AC_TEMP_18
    19 -> AutoserviceActuation.AC_TEMP_19
    20 -> AutoserviceActuation.AC_TEMP_20
    21 -> AutoserviceActuation.AC_TEMP_21
    22 -> AutoserviceActuation.AC_TEMP_22
    23 -> AutoserviceActuation.AC_TEMP_23
    24 -> AutoserviceActuation.AC_TEMP_24
    25 -> AutoserviceActuation.AC_TEMP_25
    26 -> AutoserviceActuation.AC_TEMP_26
    27 -> AutoserviceActuation.AC_TEMP_27
    28 -> AutoserviceActuation.AC_TEMP_28
    29 -> AutoserviceActuation.AC_TEMP_29
    30 -> AutoserviceActuation.AC_TEMP_30
    31 -> AutoserviceActuation.AC_TEMP_31
    32 -> AutoserviceActuation.AC_TEMP_32
    33 -> AutoserviceActuation.AC_TEMP_33
    else -> null
}

/** Direct DRL state compatibility helper (kept for existing test/tools). */
internal fun drlOn(raw: Int?): Boolean? = when (raw) {
    1 -> true
    2 -> false
    else -> null
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetQuickCommandEntryPoint {
    fun widgetQuickCommandExecutor(): WidgetQuickCommandExecutor
}
