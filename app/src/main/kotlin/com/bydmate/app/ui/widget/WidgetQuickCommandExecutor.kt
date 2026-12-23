package com.bydmate.app.ui.widget

import com.bydmate.app.data.autoservice.AdbOnDeviceClient
import com.bydmate.app.data.autoservice.AutoserviceActuation
import com.bydmate.app.data.remote.CommandAllowlist
import com.bydmate.app.service.TrackingService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay

private const val SEAT_HEAT_READ_RETRIES = 3
private const val SEAT_HEAT_READ_RETRY_DELAY_MS = 250L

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
     * docs/AUTOSERVICE_ACTUATION.md). This does not depend on Di+ or its cached telemetry.
     */
    suspend fun readQuickControlStates(): Map<WidgetQuickControl, Boolean?> {
        if (!adbClient.isConnected() && adbClient.connect().isFailure) return emptyMap()
        // Interior light has no read-back fid, so it is intentionally omitted here: WidgetController
        // merges this map into the current states and keeps the optimistic value from the last write.
        val reads = listOfNotNull(
            AutoserviceActuation.DRIVER_SEAT_HEAT_OFF.readBack,
            AutoserviceActuation.PASSENGER_SEAT_HEAT_OFF.readBack,
            AutoserviceActuation.DRL_ON.readBack,
        )
        val values = adbClient.execAutoserviceReads(reads) ?: return emptyMap()
        return mapOf(
            WidgetQuickControl.DRIVER_SEAT_HEAT to seatHeatOn(values.getOrNull(0)),
            WidgetQuickControl.PASSENGER_SEAT_HEAT to seatHeatOn(values.getOrNull(1)),
            WidgetQuickControl.DRL to drlOn(values.getOrNull(2)),
        )
    }

    suspend fun set(control: WidgetQuickControl, enabled: Boolean): Result {
        val (type, action, label) = when (control) {
            WidgetQuickControl.DRIVER_SEAT_HEAT -> Triple(
                "seat_heat_driver",
                if (enabled) AutoserviceActuation.DRIVER_SEAT_HEAT_LEVEL_2
                else AutoserviceActuation.DRIVER_SEAT_HEAT_OFF,
                "Подогрев водителя",
            )
            WidgetQuickControl.DRL -> Triple(
                "drl",
                if (enabled) AutoserviceActuation.DRL_ON else AutoserviceActuation.DRL_OFF,
                "ДХО",
            )
            WidgetQuickControl.PASSENGER_SEAT_HEAT -> Triple(
                "seat_heat_pass",
                if (enabled) AutoserviceActuation.PASSENGER_SEAT_HEAT_LEVEL_2
                else AutoserviceActuation.PASSENGER_SEAT_HEAT_OFF,
                "Подогрев пассажира",
            )
            WidgetQuickControl.INTERIOR_LIGHT -> Triple(
                "interior_light",
                if (enabled) AutoserviceActuation.INTERIOR_LIGHT_ON
                else AutoserviceActuation.INTERIOR_LIGHT_OFF,
                "Плафоны салона",
            )
        }
        val data = TrackingService.lastData.value
        // The widget is pressed by someone sitting in the car, so seat heat is a comfort toggle
        // like climate and must work while driving. Remote (web) seat heat stays parked-only via
        // CommandAllowlist; DRL keeps the movement gate here too.
        if (control == WidgetQuickControl.DRL) {
            CommandAllowlist.movementBlockReason(type, data)?.let { return Result.Rejected(it) }
        }
        CommandAllowlist.auxVoltageBlockReason(data)?.let { return Result.Rejected(it) }

        if (!adbClient.isConnected() && adbClient.connect().isFailure) return Result.Failed
        val outcome = adbClient.executeAutoserviceActuation(action) ?: return Result.Failed
        if (!outcome.accepted) return Result.Failed
        if (outcome.verified == false &&
            (control == WidgetQuickControl.DRL || !waitForSeatHeatState(action))
        ) {
            return Result.Failed
        }
        return Result.Sent("$label: ${if (enabled) "включено" else "выключено"}")
    }

    private suspend fun waitForSeatHeatState(action: AutoserviceActuation): Boolean {
        val read = action.readBack ?: return false
        val expected = action.expectedReadBack ?: return false
        val reads = listOf(read)
        // Autoservice can acknowledge the write before the seat controller reports its new level.
        repeat(SEAT_HEAT_READ_RETRIES) {
            delay(SEAT_HEAT_READ_RETRY_DELAY_MS)
            if (adbClient.execAutoserviceReads(reads)?.firstOrNull() == expected) return true
        }
        return false
    }
}

/** Seat-heat read value: 1 off, 2 level 1, 3 level 2; anything else is unknown. */
internal fun seatHeatOn(raw: Int?): Boolean? = when (raw) {
    1 -> false
    2, 3 -> true
    else -> null
}

/** Direct daytime-light state: 1 on, 2 off; any other answer is unknown. */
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
