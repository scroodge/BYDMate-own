package com.bydmate.app.domain.calculator

import com.bydmate.app.data.local.entity.TripEntity
import com.bydmate.app.data.remote.VehicleTelemetrySnapshot
import com.bydmate.app.domain.SocSource
import org.json.JSONObject

/**
 * Kotlin port of the cloud "AI Range" estimate —
 * EvAcChargeTimer `src/lib/voltflowmate/range-estimate.ts` (`estimateVehicleRangeKm`,
 * `estimateConsumptionKwh100Km`, `environmentConsumptionFactor`), plus the trip window
 * from `hero-drive-metrics.ts` (`selectTripsWithinDistanceWindow`) and the distance
 * sanitizer from `trip-distance-plausibility.ts`.
 *
 * FORMULA PARITY RULE (see CLAUDE.md "Formula parity with the cloud"): the cloud is the
 * source of truth. Any change to a weight, threshold, clamp, input or trip window lands in
 * both repos in the same change, together with docs/WEB_INTERFACE_FORMULAS.md.
 * AiRangeEstimatorTest mirrors the web's range-estimate.test.mjs fixtures to catch drift.
 *
 * Trip inputs: [TripInput.fromCloudTripJson] reads the exact block the app sends the
 * server for a client trip (TripRollupAccumulator.toJson), so `sample_count`,
 * `traction − regen` and the rounding are the cloud's own values. [TripInput.from] on a
 * local TripEntity is only the fallback for a car with cloud sync off (no rollups), and
 * keeps two substitutions: `sample_count >= 3` → `source == "live"`, and
 * `traction − regen` → `kwh_consumed`.
 */
object AiRangeEstimator {

    const val DEFAULT_CONSUMPTION_KWH_100KM = 18.5
    const val MIN_FORECAST_CONSUMPTION_KWH_100KM = 8.0
    const val MAX_FORECAST_CONSUMPTION_KWH_100KM = 60.0
    private const val MIN_PLAUSIBLE_BATTERY_KWH = 10.0
    private const val MAX_PLAUSIBLE_BATTERY_KWH = 200.0
    private const val MIN_TRIP_DISTANCE_KM = 1.0
    /** soc-discharge-window.ts SOC_DISCHARGE_WINDOW_KM — the trip window every web surface uses. */
    const val TRIP_WINDOW_KM = 50.0
    /** soc-discharge-window.ts MIN_SOC_DISCHARGE_DELTA_PERCENT. */
    const val MIN_SOC_DISCHARGE_DELTA_PERCENT = 1.0
    /** soc-discharge-window.ts MAX_PLAUSIBLE_PARKED_SOC_GAP_PERCENT. */
    const val MAX_PLAUSIBLE_PARKED_SOC_GAP_PERCENT = 10.0
    /** trip-distance-plausibility.ts MAX_PLAUSIBLE_TRIP_KM. */
    const val MAX_PLAUSIBLE_TRIP_KM = 1500.0

    data class Inputs(
        /**
         * Same SOC the telemetry payload sends: di+ `socPrecise` when SOC came from Di+, else
         * `snapshot.soc` (so `SocSource.AUTOSERVICE` is never overridden by Di+'s raw BMS SOC).
         */
        val soc: Double?,
        val sohPercent: Double? = null,
        val speedKmh: Double? = null,
        val powerKw: Double? = null,
        val outsideTempC: Double? = null,
        val batteryTempC: Double? = null,
        val acOn: Boolean = false,
        val tirePressuresKpa: List<Int?> = emptyList(),
        val currentTripConsumptionKwh100km: Double? = null,
        val currentTripDistanceKm: Double? = null,
    ) {
        companion object {
            fun from(snapshot: VehicleTelemetrySnapshot): Inputs {
                val di = snapshot.diPlusData
                // Mirror CloudTelemetryPayload.buildStandard: `socPrecise` is a Di+ raw-BMS value
                // and must not override the car's own (display-scale) SOC when the user selected
                // or fell back to autoservice — otherwise widget AI range uses Di+'s higher raw
                // SOC against a reserve configured on the cluster scale.
                val diPlusPrecise = di?.socPrecise
                    ?.takeIf { snapshot.socSource != SocSource.AUTOSERVICE }
                return Inputs(
                    soc = diPlusPrecise ?: snapshot.soc?.toDouble(),
                    sohPercent = snapshot.sohPercent,
                    speedKmh = snapshot.speedKmh,
                    powerKw = snapshot.powerKw,
                    outsideTempC = snapshot.outsideTempC,
                    // Web: telemetry.battery_temp_c ?? diplus.avg_battery_temp_c
                    batteryTempC = snapshot.batteryTempC ?: di?.avgBatTemp?.toDouble(),
                    acOn = di?.acStatus == 1,
                    tirePressuresKpa = listOf(
                        snapshot.tirePressFL, snapshot.tirePressFR,
                        snapshot.tirePressRL, snapshot.tirePressRR,
                    ),
                    currentTripConsumptionKwh100km = snapshot.currentTripConsumptionKwh100km,
                    currentTripDistanceKm = snapshot.currentTripDistanceKm,
                )
            }
        }
    }

    /** The cloud trip-row fields the estimator reads, in local terms. */
    data class TripInput(
        val avgConsumptionKwh100km: Double?,
        val distanceKm: Double?,
        val netConsumptionKwh100km: Double? = null,
        /** Stands in for the cloud's `sample_count >= 3`. */
        val wellSampled: Boolean = true,
        val socStart: Double? = null,
        val socEnd: Double? = null,
        val endedAt: String? = null,
    ) {
        companion object {
            /**
             * A client-trip block as sent to `bydmate_apply_client_trip`. Mirrors the cloud row:
             * `avg_consumption_kwh_100km`, `distance_km` (null when implausible, as
             * `sanitizeTripDistances` does), net = trip-metrics.ts `tripNetConsumptionKwh100`
             * (traction, else `distance × avg / 100`, minus regen), `sample_count >= 3`,
             * plus `soc_start`, `soc_end`, and `ended_at` for real SOC discharge accounting.
             */
            fun fromCloudTripJson(json: JSONObject): TripInput {
                val rawDistance = json.optFiniteDouble("distance_km")
                val distance = rawDistance?.takeIf { it <= MAX_PLAUSIBLE_TRIP_KM }
                val avg = json.optFiniteDouble("avg_consumption_kwh_100km")
                val regen = json.optFiniteDouble("regen_energy_kwh")
                val traction = json.optFiniteDouble("traction_energy_kwh")
                    ?: if (distance != null && distance > 0 && avg != null) distance * avg / 100.0 else null
                val net = if (traction != null && regen != null && distance != null && distance > 0) {
                    (traction - regen) / distance * 100.0
                } else {
                    null
                }
                val endedAt = if (json.has("ended_at") && !json.isNull("ended_at")) {
                    json.optString("ended_at", "").takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                return TripInput(
                    avgConsumptionKwh100km = avg,
                    distanceKm = distance,
                    netConsumptionKwh100km = net,
                    wellSampled = json.optInt("sample_count", 0) >= 3,
                    socStart = json.optFiniteDouble("soc_start"),
                    socEnd = json.optFiniteDouble("soc_end"),
                    endedAt = endedAt,
                )
            }

            private fun JSONObject.optFiniteDouble(name: String): Double? =
                if (has(name) && !isNull(name)) optDouble(name, Double.NaN).takeIf { it.isFinite() } else null

            fun from(trip: TripEntity): TripInput {
                val distance = trip.distanceKm
                val kwh = trip.kwhConsumed
                val net = if (kwh != null && distance != null && distance > 0) kwh / distance * 100.0 else null
                return TripInput(
                    avgConsumptionKwh100km = trip.kwhPer100km,
                    distanceKm = distance,
                    netConsumptionKwh100km = net,
                    wellSampled = trip.source == "live",
                    socStart = trip.socStart?.toDouble(),
                    socEnd = trip.socEnd?.toDouble(),
                    endedAt = trip.endTs?.toString(),
                )
            }
        }
    }

    data class SocDischargeWindow(
        val distanceKm: Double,
        val drivingSocDelta: Double,
        val parkedSocDelta: Double,
        val totalSocDelta: Double,
        val tripCount: Int,
    ) {
        companion object {
            val EMPTY = SocDischargeWindow(0.0, 0.0, 0.0, 0.0, 0)
        }
    }

    data class Estimate(val rangeKm: Double?, val consumptionKwh100km: Double?) {
        companion object {
            val NONE = Estimate(null, null)
        }
    }

    /**
     * @param reserveSocPercent cars.range_reserve_soc_percent from the cloud car profile;
     *   energy below it is excluded, exactly as `validReserveSoc` in range-estimate.ts.
     */
    fun estimate(
        inputs: Inputs,
        recentTrips: List<TripInput>,
        batteryCapacityKwh: Double?,
        reserveSocPercent: Double? = null,
    ): Estimate {
        val soc = valid(inputs.soc) ?: return Estimate.NONE
        val usableBatteryKwh = resolveUsableBatteryKwh(batteryCapacityKwh, inputs.sohPercent)
        if (usableBatteryKwh == null || usableBatteryKwh <= 0) return Estimate.NONE
        val reserve = valid(reserveSocPercent)?.coerceIn(0.0, 100.0) ?: 0.0
        val usableEnergyKwh = usableBatteryKwh * (maxOf(0.0, soc.coerceIn(0.0, 100.0) - reserve) / 100.0)
        val consumption = estimateConsumption(inputs, recentTrips, usableBatteryKwh)
        if (consumption <= 0) return Estimate.NONE
        return Estimate(rangeKm = usableEnergyKwh / consumption * 100.0, consumptionKwh100km = consumption)
    }

    /**
     * soc-discharge-window.ts `measureSocDischargeWindow`: measures real battery SOC spent across
     * the newest trips covering ~[windowKm] km, including inter-trip preheating/parked drain and
     * post-trip live SOC drop while ignoring charges, >10% offline gaps, and SOC-less drive gaps.
     */
    fun measureSocDischargeWindow(
        tripsNewestFirst: List<TripInput>,
        liveSoc: Double? = null,
        windowKm: Double = TRIP_WINDOW_KM,
    ): SocDischargeWindow {
        data class Included(
            val index: Int,
            val distance: Double,
            val socStart: Double,
            val socEnd: Double,
            val drivingDelta: Double,
        )

        val included = mutableListOf<Included>()
        var distanceKm = 0.0
        var drivingSocDelta = 0.0

        for (i in tripsNewestFirst.indices) {
            if (distanceKm >= windowKm) break
            val trip = tripsNewestFirst[i]
            val distance = valid(trip.distanceKm)
            val socStart = valid(trip.socStart)
            val isOpenCurrent = i == 0 && trip.endedAt == null
            val socEnd = if (isOpenCurrent) valid(liveSoc) ?: valid(trip.socEnd) else valid(trip.socEnd)
            val drivingDelta = if (socStart != null && socEnd != null) socStart - socEnd else null

            if (
                distance == null || distance <= 0.0 ||
                socStart == null || socEnd == null ||
                drivingDelta == null || drivingDelta <= 0.0
            ) {
                continue
            }

            included += Included(i, distance, socStart, socEnd, drivingDelta)
            distanceKm += distance
            drivingSocDelta += drivingDelta
        }

        if (included.isEmpty()) return SocDischargeWindow.EMPTY

        var parkedSocDelta = 0.0

        val first = included.first()
        val hasDrivingBeforeFirst = tripsNewestFirst.subList(0, first.index).any { (valid(it.distanceKm) ?: 0.0) > 0.0 }
        val validLiveSoc = valid(liveSoc)
        if (!hasDrivingBeforeFirst && tripsNewestFirst[first.index].endedAt != null && validLiveSoc != null) {
            val postGap = first.socEnd - validLiveSoc
            if (postGap > 0.0 && postGap <= MAX_PLAUSIBLE_PARKED_SOC_GAP_PERCENT) {
                parkedSocDelta += postGap
            }
        }

        for (m in 0 until included.size - 1) {
            val newer = included[m]
            val older = included[m + 1]

            var hasSoclessDrivingBetween = false
            for (k in (newer.index + 1) until older.index) {
                val between = tripsNewestFirst[k]
                val betweenDist = valid(between.distanceKm)
                if (betweenDist != null && betweenDist > 0.0 && valid(between.socEnd) == null) {
                    hasSoclessDrivingBetween = true
                    break
                }
            }
            if (hasSoclessDrivingBetween) continue

            val gap = older.socEnd - newer.socStart
            if (gap > 0.0 && gap <= MAX_PLAUSIBLE_PARKED_SOC_GAP_PERCENT) {
                parkedSocDelta += gap
            }
        }

        return SocDischargeWindow(
            distanceKm = distanceKm,
            drivingSocDelta = drivingSocDelta,
            parkedSocDelta = parkedSocDelta,
            totalSocDelta = drivingSocDelta + parkedSocDelta,
            tripCount = included.size,
        )
    }

    /**
     * hero-drive-metrics.ts `selectTripsWithinDistanceWindow`: trips newest first, taken until
     * their positive distances reach [windowKm]; a trip without distance still rides along.
     */
    fun selectTripsWithinDistanceWindow(
        tripsNewestFirst: List<TripInput>,
        windowKm: Double = TRIP_WINDOW_KM,
    ): List<TripInput> {
        val selected = mutableListOf<TripInput>()
        var total = 0.0
        for (trip in tripsNewestFirst) {
            if (total >= windowKm) break
            selected += trip
            val distance = valid(trip.distanceKm)
            if (distance != null && distance > 0) total += distance
        }
        return selected
    }

    fun resolveUsableBatteryKwh(batteryCapacityKwh: Double?, sohPercent: Double?): Double? {
        val capacity = valid(batteryCapacityKwh) ?: return null
        if (capacity < MIN_PLAUSIBLE_BATTERY_KWH || capacity > MAX_PLAUSIBLE_BATTERY_KWH) return null
        val soh = valid(sohPercent)
        return capacity * (if (soh != null) soh.coerceIn(70.0, 105.0) / 100.0 else 1.0)
    }

    fun estimateConsumption(
        inputs: Inputs,
        recentTrips: List<TripInput>,
        usableBatteryKwh: Double? = null,
    ): Double {
        val estimates = mutableListOf<Pair<Double, Double>>() // value to weight
        var reliableCount = 0

        val currentTrip = valid(inputs.currentTripConsumptionKwh100km)
        val currentTripDistance = valid(inputs.currentTripDistanceKm)
        if (currentTrip != null && inForecastBand(currentTrip)) {
            val weight = if (currentTripDistance != null) (currentTripDistance / 12.0).coerceIn(0.25, 1.8) else 0.7
            estimates += currentTrip to weight
            reliableCount++
        }

        val tripAverage = weightedAvgConsumption(recentTrips.filter(::isForecastTrip))
        if (tripAverage != null) {
            estimates += tripAverage to 1.2
            reliableCount++
        }

        val energyAverage = averageEnergyConsumption(recentTrips)
        if (energyAverage != null) {
            estimates += energyAverage.first to (energyAverage.second / 20.0).coerceIn(0.3, 2.0)
            reliableCount++
        }

        val validUsableBattery = valid(usableBatteryKwh)
        val socWindow = measureSocDischargeWindow(recentTrips, valid(inputs.soc))
        if (
            validUsableBattery != null &&
            validUsableBattery > 0.0 &&
            socWindow.distanceKm > 0.0 &&
            socWindow.drivingSocDelta >= MIN_SOC_DISCHARGE_DELTA_PERCENT
        ) {
            val socDrivingConsumption = (validUsableBattery * socWindow.drivingSocDelta) / socWindow.distanceKm
            if (inForecastBand(socDrivingConsumption)) {
                estimates += socDrivingConsumption to (socWindow.distanceKm / 20.0).coerceIn(0.4, 2.0)
                reliableCount++
            }
        }

        val speed = valid(inputs.speedKmh)
        val power = valid(inputs.powerKw)
        if (speed != null && speed >= 12 && power != null && power > 0) {
            val instant = (power / speed * 100.0)
                .coerceIn(MIN_FORECAST_CONSUMPTION_KWH_100KM, MAX_FORECAST_CONSUMPTION_KWH_100KM)
            estimates += instant to (if (speed >= 35) 0.9 else 0.45)
        }

        val fallbackWeight = when {
            reliableCount >= 2 -> 0.15
            reliableCount >= 1 -> 0.35
            else -> 0.8
        }
        estimates += userMedianConsumption(recentTrips) to fallbackWeight

        val weighted = estimates.sumOf { it.first * it.second } / estimates.sumOf { it.second }
        val parkedOverhead = if (
            validUsableBattery != null &&
            validUsableBattery > 0.0 &&
            socWindow.distanceKm > 0.0 &&
            socWindow.parkedSocDelta > 0.0
        ) {
            (validUsableBattery * socWindow.parkedSocDelta) / socWindow.distanceKm
        } else {
            0.0
        }

        return (weighted * environmentFactor(inputs) + parkedOverhead)
            .coerceIn(MIN_FORECAST_CONSUMPTION_KWH_100KM, MAX_FORECAST_CONSUMPTION_KWH_100KM)
    }

    fun environmentFactor(inputs: Inputs): Double {
        var factor = 1.0
        val outside = validTemp(inputs.outsideTempC)
        val battery = validTemp(inputs.batteryTempC)
        val speed = valid(inputs.speedKmh)

        if (outside != null) {
            when {
                outside < -10 -> factor += 0.28
                outside < 0 -> factor += 0.18
                outside < 8 -> factor += 0.08
                outside > 30 -> factor += 0.05
            }
        }
        if (battery != null) {
            when {
                battery < 5 -> factor += 0.12
                battery < 12 -> factor += 0.05
                battery > 42 -> factor += 0.04
            }
        }
        if (speed != null) {
            when {
                speed > 115 -> factor += 0.16
                speed > 95 -> factor += 0.08
                speed > 75 -> factor += 0.03
            }
        }
        if (inputs.acOn) {
            factor += if (outside != null && (outside < 8 || outside > 27)) 0.08 else 0.03
        }
        val tires = inputs.tirePressuresKpa.mapNotNull { it?.toDouble() }.filter { it > 100 }
        if (tires.isNotEmpty() && tires.average() < 220) factor += 0.05

        return factor.coerceIn(0.9, 1.45)
    }

    private fun isForecastTrip(trip: TripInput): Boolean {
        val consumption = valid(trip.avgConsumptionKwh100km) ?: return false
        val distance = valid(trip.distanceKm) ?: return false
        return inForecastBand(consumption) && distance >= MIN_TRIP_DISTANCE_KM && trip.wellSampled
    }

    /** trip-metrics.ts `weightedAvgConsumptionKwh100`: distance-weighted, positive only. */
    private fun weightedAvgConsumption(trips: List<TripInput>): Double? {
        var sum = 0.0
        var distanceSum = 0.0
        for (trip in trips) {
            val distance = valid(trip.distanceKm) ?: continue
            val consumption = valid(trip.avgConsumptionKwh100km) ?: continue
            if (distance < MIN_TRIP_DISTANCE_KM || consumption <= 0) continue
            sum += consumption * distance
            distanceSum += distance
        }
        return if (distanceSum > 0) sum / distanceSum else null
    }

    /** Returns (distance-weighted net consumption, total distance km). */
    private fun averageEnergyConsumption(trips: List<TripInput>): Pair<Double, Double>? {
        var sum = 0.0
        var distanceSum = 0.0
        for (trip in trips) {
            val distance = valid(trip.distanceKm) ?: continue
            if (distance < MIN_TRIP_DISTANCE_KM) continue
            val consumption = valid(trip.netConsumptionKwh100km) ?: continue
            if (consumption <= 0 || !inForecastBand(consumption)) continue
            sum += consumption * distance
            distanceSum += distance
        }
        return if (distanceSum > 0) (sum / distanceSum) to distanceSum else null
    }

    private fun userMedianConsumption(trips: List<TripInput>): Double {
        val sorted = trips.filter(::isForecastTrip).map { it.avgConsumptionKwh100km!! }.sorted()
        if (sorted.isEmpty()) return DEFAULT_CONSUMPTION_KWH_100KM
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }

    private fun inForecastBand(value: Double) =
        value >= MIN_FORECAST_CONSUMPTION_KWH_100KM && value <= MAX_FORECAST_CONSUMPTION_KWH_100KM

    private fun valid(value: Double?): Double? = value?.takeIf { it.isFinite() }

    private fun validTemp(value: Double?): Double? = valid(value)?.takeIf { it >= -50 && it <= 90 }
}
