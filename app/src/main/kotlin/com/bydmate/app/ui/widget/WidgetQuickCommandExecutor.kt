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
        data class Sent(val message: String) : Result
        data class Rejected(val reason: String) : Result
        data object Failed : Result
    }

    /**
     * Current quick-control state read straight from autoservice (read fids verified on car `way`,
     * docs/AUTOSERVICE_ACTUATION.md). Brightness is the head-unit screen setting read over the
     * same on-device ADB shell. Rear-window defrost has no read-back fid and is intentionally
     * omitted so the controller's optimistic value survives a refresh.
     */
    suspend fun readQuickControlStates(): Map<WidgetQuickControl, Boolean?> {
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

        val states = mutableMapOf<WidgetQuickControl, Boolean?>()
        // Separate per-seat controls: one tile per front seat heater.
        states[WidgetQuickControl.DRIVER_SEAT_HEAT] = seatHeatOn(values.getOrNull(0))
        states[WidgetQuickControl.PASSENGER_SEAT_HEAT] = seatHeatOn(values.getOrNull(1))
        states[WidgetQuickControl.DRIVER_SEAT_VENT] = seatVentOn(values.getOrNull(2))
        states[WidgetQuickControl.PASSENGER_SEAT_VENT] = seatVentOn(values.getOrNull(3))
        states[WidgetQuickControl.RECIRCULATION] = recirculationInternal(values.getOrNull(4))
        states[WidgetQuickControl.AUTO_CLIMATE] = autoClimateActive(values.getOrNull(5))
        states[WidgetQuickControl.WIPER_SERVICE] = wiperServiceOn(values.getOrNull(6))
        states[WidgetQuickControl.DRL] = drlOn(values.getOrNull(7))
        if (brightness != null) {
            states[WidgetQuickControl.BRIGHTNESS] = brightnessDayActive(brightness)
        }
        return states
    }

    /**
     * Toggles one of the 9 large quick-panel tiles. `enabled` is the desired boolean state:
     * for BRIGHTNESS `true` means Day and `false` means Night.
     */
    suspend fun set(control: WidgetQuickControl, enabled: Boolean): Result {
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
            // Separate per-seat seat heaters: each tile drives and verifies one front seat.
            WidgetQuickControl.DRIVER_SEAT_HEAT -> {
                val action = if (enabled) AutoserviceActuation.DRIVER_SEAT_HEAT_LEVEL_2
                else AutoserviceActuation.DRIVER_SEAT_HEAT_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Подогрев водителя: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.PASSENGER_SEAT_HEAT -> {
                val action = if (enabled) AutoserviceActuation.PASSENGER_SEAT_HEAT_LEVEL_2
                else AutoserviceActuation.PASSENGER_SEAT_HEAT_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Подогрев пассажира: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            // Separate per-seat ventilation: each tile drives and verifies one front seat.
            WidgetQuickControl.DRIVER_SEAT_VENT -> {
                val action = if (enabled) AutoserviceActuation.DRIVER_SEAT_VENT_SET_LEVEL_2
                else AutoserviceActuation.DRIVER_SEAT_VENT_SET_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Обдув водителя: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.PASSENGER_SEAT_VENT -> {
                val action = if (enabled) AutoserviceActuation.PASSENGER_SEAT_VENT_SET_LEVEL_2
                else AutoserviceActuation.PASSENGER_SEAT_VENT_SET_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Обдув пассажира: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.REAR_DEFROST -> {
                val action = if (enabled) AutoserviceActuation.AC_REAR_DEFROST_ON
                else AutoserviceActuation.AC_REAR_DEFROST_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Заднее стекло: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.RECIRCULATION -> {
                val action = if (enabled) AutoserviceActuation.AC_RECIRCULATION_INTERNAL
                else AutoserviceActuation.AC_RECIRCULATION_FRESH
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Рециркуляция: ${if (enabled) "внутренний воздух" else "наружный воздух"}")
                } else Result.Failed
            }
            WidgetQuickControl.AUTO_CLIMATE -> {
                val action = if (enabled) AutoserviceActuation.AC_AUTO else AutoserviceActuation.AC_MANUAL
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Авто-обдув: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.WIPER_SERVICE -> {
                val action = if (enabled) AutoserviceActuation.WIPER_SERVICE_ON
                else AutoserviceActuation.WIPER_SERVICE_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("Сервис дворников: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.DRL -> {
                val action = if (enabled) AutoserviceActuation.DRL_ON else AutoserviceActuation.DRL_OFF
                if (runVerifiedActions(listOf(action))) {
                    Result.Sent("ДХО: ${if (enabled) "включено" else "выключено"}")
                } else Result.Failed
            }
            WidgetQuickControl.BRIGHTNESS -> {
                val ok = runCatching { adbClient.setScreenBrightness(day = enabled) }.getOrDefault(false)
                if (ok) Result.Sent("Яркость планшета: ${if (enabled) "день" else "ночь"}")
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
        if (next == current) return Result.Sent("Вентилятор: $next (предел)")
        val action = fanLevelAction(next) ?: return Result.Failed
        return if (runVerifiedActions(listOf(action))) {
            Result.Sent("Вентилятор: $next")
        } else Result.Failed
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
        if (next == current) return Result.Sent("Температура: $next°C (предел)")
        val action = temperatureAction(next) ?: return Result.Failed
        return if (runVerifiedActions(listOf(action))) {
            Result.Sent("Температура: $next°C")
        } else Result.Failed
    }

    private suspend fun ensureAdb(): Boolean {
        if (adbClient.isConnected()) return true
        return adbClient.connect().isSuccess
    }

    /**
     * Executes fixed actions one after another. Verified read-back is retried without resending
     * the write, because autoservice can acknowledge before the controller reports the new state.
     */
    private suspend fun runVerifiedActions(actions: List<AutoserviceActuation>): Boolean {
        for (action in actions) {
            val outcome = adbClient.executeAutoserviceActuation(action) ?: return false
            if (!outcome.accepted) return false
            if (outcome.verified == true) continue
            if (outcome.verified == null) continue  // action has no read-back fid
            if (!waitForActionState(action)) return false
        }
        return true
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

// Read fids used by the widget's state refresh (verified on car `way`, docs/AUTOSERVICE_ACTUATION.md).
private const val FID_DRIVER_SEAT_HEAT = 1335885835
private const val FID_PASSENGER_SEAT_HEAT = 1335885843
private const val FID_DRIVER_SEAT_VENT = 1335885832
private const val FID_PASSENGER_SEAT_VENT = 1335885840

/** Seat-heat read value: 1 off, 2 level 1, 3 level 2; anything else is unknown. */
internal fun seatHeatOn(raw: Int?): Boolean? = when (raw) {
    1 -> false
    2, 3 -> true
    else -> null
}

/** Seat-ventilation read value uses the same 1 off / 2 level 1 / 3 level 2 encoding. */
internal fun seatVentOn(raw: Int?): Boolean? = when (raw) {
    1 -> false
    2, 3 -> true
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
