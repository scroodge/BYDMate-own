package com.bydmate.app.domain.calculator

import com.bydmate.app.data.autoservice.BatteryReading
import com.bydmate.app.data.local.entity.TripEntity
import com.bydmate.app.data.remote.DiParsData
import com.bydmate.app.data.remote.VehicleTelemetrySnapshot
import com.bydmate.app.domain.CloudSocPreference
import com.bydmate.app.domain.calculator.AiRangeEstimator.Estimate
import com.bydmate.app.domain.calculator.AiRangeEstimator.Inputs
import com.bydmate.app.domain.calculator.AiRangeEstimator.TripInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden values come from running the web's own
 * EvAcChargeTimer/src/lib/voltflowmate/range-estimate.ts (`estimateVehicleRangeKm`)
 * on identical inputs. If the web formula changes, regenerate them there — a
 * mismatch here means the widget and voltflow.life now disagree.
 */
class AiRangeEstimatorTest {

    private fun assertEstimate(expectedRange: Double, expectedConsumption: Double, actual: Estimate) {
        assertEquals(expectedRange, actual.rangeKm!!, 1e-6)
        assertEquals(expectedConsumption, actual.consumptionKwh100km!!, 1e-6)
    }

    @Test fun `web fixture - current trip plus one trip`() {
        val estimate = AiRangeEstimator.estimate(
            Inputs(soc = 100.0, speedKmh = 0.0, currentTripConsumptionKwh100km = 14.3702, currentTripDistanceKm = 12.0),
            listOf(TripInput(avgConsumptionKwh100km = 14.3702, distanceKm = 50.0)),
            batteryCapacityKwh = 45.1,
        )
        assertEstimate(313.84392701562956, 14.3702, estimate)
    }

    @Test fun `web fixture - car profile capacity`() {
        val estimate = AiRangeEstimator.estimate(
            Inputs(soc = 82.0, speedKmh = 0.0),
            listOf(TripInput(avgConsumptionKwh100km = 16.87, distanceKm = 26.9)),
            batteryCapacityKwh = 45.0,
        )
        assertEstimate(218.73147599288677, 16.87, estimate)
    }

    @Test fun `no trips falls back to the 18_5 default`() {
        val estimate = AiRangeEstimator.estimate(Inputs(soc = 50.0), emptyList(), batteryCapacityKwh = 60.48)
        assertEstimate(163.45945945945945, 18.5, estimate)
    }

    @Test fun `cold highway with climate and soft tires`() {
        val estimate = AiRangeEstimator.estimate(
            Inputs(
                soc = 63.4, sohPercent = 96.0, speedKmh = 104.0, powerKw = 21.5,
                outsideTempC = -5.0, batteryTempC = 9.0, acOn = true,
                tirePressuresKpa = listOf(210, 212, 215, 214),
                currentTripConsumptionKwh100km = 19.2, currentTripDistanceKm = 30.0,
            ),
            listOf(TripInput(avgConsumptionKwh100km = 17.1, distanceKm = 22.0, netConsumptionKwh100km = 3.8 / 22.0 * 100.0)),
            batteryCapacityKwh = 60.48,
        )
        assertEstimate(138.21288065511283, 26.63322479462285, estimate)
    }

    @Test fun `slow city with instant power term`() {
        val estimate = AiRangeEstimator.estimate(
            Inputs(
                soc = 30.0, speedKmh = 20.0, powerKw = 3.0, outsideTempC = 20.0,
                currentTripConsumptionKwh100km = 13.0, currentTripDistanceKm = 2.0,
            ),
            listOf(TripInput(avgConsumptionKwh100km = 15.0, distanceKm = 8.0, netConsumptionKwh100km = 15.0)),
            batteryCapacityKwh = 45.0,
        )
        assertEstimate(91.24137931034484, 14.795918367346937, estimate)
    }

    @Test fun `missing or implausible capacity omits the estimate`() {
        assertEquals(Estimate.NONE, AiRangeEstimator.estimate(Inputs(soc = 100.0), emptyList(), null))
        assertEquals(Estimate.NONE, AiRangeEstimator.estimate(Inputs(soc = 100.0), emptyList(), 500.0))
    }

    @Test fun `missing SOC omits the estimate`() {
        assertEquals(Estimate.NONE, AiRangeEstimator.estimate(Inputs(soc = null), emptyList(), 60.0))
    }

    @Test fun `environment factor is clamped to 1_45`() {
        val factor = AiRangeEstimator.environmentFactor(
            Inputs(
                soc = 50.0, speedKmh = 130.0, outsideTempC = -20.0, batteryTempC = 0.0, acOn = true,
                tirePressuresKpa = listOf(200, 200, 200, 200),
            ),
        )
        assertEquals(1.45, factor, 1e-9)
    }

    @Test fun `local trip maps kwh_consumed to net and live source to well-sampled`() {
        val live = TripInput.from(
            TripEntity(startTs = 0L, distanceKm = 20.0, kwhConsumed = 3.4, kwhPer100km = 17.0, source = "live"),
        )
        assertEquals(17.0, live.netConsumptionKwh100km!!, 1e-9)
        assertTrue(live.wellSampled)

        val imported = TripInput.from(
            TripEntity(startTs = 0L, distanceKm = null, kwhConsumed = 3.4, kwhPer100km = 17.0, source = "energydata"),
        )
        assertNull(imported.netConsumptionKwh100km)
        assertFalse(imported.wellSampled)
    }

    // --- Mirrors of range-estimate.test.mjs "reserve" cases ---

    private val reserveTrips = listOf(TripInput(avgConsumptionKwh100km = 15.0, distanceKm = 50.0))

    @Test fun `web - reserve SOC scales the estimate by the usable SOC window`() {
        val inputs = Inputs(soc = 100.0, speedKmh = 0.0)
        val full = AiRangeEstimator.estimate(inputs, reserveTrips, 45.0)
        val reserved = AiRangeEstimator.estimate(inputs, reserveTrips, 45.0, reserveSocPercent = 20.0)
        assertEquals(full.rangeKm!! * 0.8, reserved.rangeKm!!, 1e-9)
    }

    @Test fun `web - reserve at or above current SOC yields zero range, never negative`() {
        val estimate = AiRangeEstimator.estimate(Inputs(soc = 12.0, speedKmh = 0.0), reserveTrips, 45.0, 20.0)
        assertEquals(0.0, estimate.rangeKm!!, 0.0)
    }

    @Test fun `web - missing or invalid reserve keeps the drain-to-empty estimate`() {
        val inputs = Inputs(soc = 60.0, speedKmh = 0.0)
        val baseline = AiRangeEstimator.estimate(inputs, reserveTrips, 45.0)
        assertEquals(baseline, AiRangeEstimator.estimate(inputs, reserveTrips, 45.0, null))
        assertEquals(baseline, AiRangeEstimator.estimate(inputs, reserveTrips, 45.0, Double.NaN))
    }

    // --- Mirror of hero-drive-metrics.test.mjs selectTripsWithinDistanceWindow ---

    @Test fun `web - window stops once covered and keeps a distance-less trip along the way`() {
        val t3 = TripInput(avgConsumptionKwh100km = 16.0, distanceKm = 20.0)
        val junk = TripInput(avgConsumptionKwh100km = 16.0, distanceKm = 0.0)
        val t2 = TripInput(avgConsumptionKwh100km = 16.0, distanceKm = 35.0)
        val t1 = TripInput(avgConsumptionKwh100km = 16.0, distanceKm = 100.0)
        val selected = AiRangeEstimator.selectTripsWithinDistanceWindow(listOf(t3, junk, t2, t1), 50.0)
        assertEquals(listOf(t3, junk, t2), selected)
    }

    // --- Cloud trip block → the same fields the web reads from bydmate_trips ---

    @Test fun `cloud trip block maps to the web trip row`() {
        val trip = TripInput.fromCloudTripJson(
            org.json.JSONObject(
                """{"sample_count":120,"distance_km":20.0,"avg_consumption_kwh_100km":17.0,""" +
                    """"traction_energy_kwh":4.0,"regen_energy_kwh":0.6}""",
            ),
        )
        assertEquals(17.0, trip.avgConsumptionKwh100km!!, 1e-9)
        assertEquals(20.0, trip.distanceKm!!, 1e-9)
        // trip-metrics.ts tripNetConsumptionKwh100: (4.0 − 0.6) / 20 × 100
        assertEquals(17.0, trip.netConsumptionKwh100km!!, 1e-9)
        assertTrue(trip.wellSampled)
    }

    @Test fun `cloud trip block - traction fallback, implausible distance, thin samples`() {
        val noTraction = TripInput.fromCloudTripJson(
            org.json.JSONObject("""{"sample_count":2,"distance_km":10.0,"avg_consumption_kwh_100km":15.0,"regen_energy_kwh":0.5}"""),
        )
        // traction falls back to 10 × 15 / 100 = 1.5 kWh → (1.5 − 0.5) / 10 × 100
        assertEquals(10.0, noTraction.netConsumptionKwh100km!!, 1e-9)
        assertFalse(noTraction.wellSampled)

        val odometerScale = TripInput.fromCloudTripJson(
            org.json.JSONObject("""{"sample_count":50,"distance_km":48210.0,"avg_consumption_kwh_100km":15.0}"""),
        )
        assertNull(odometerScale.distanceKm)
    }

    // --- Mirrors of soc-discharge-window.ts / range-estimate.test.mjs parked & preheat SOC overhead ---

    @Test fun `cloud trip block preserves soc_start, soc_end, and ended_at`() {
        val trip = TripInput.fromCloudTripJson(
            org.json.JSONObject(
                """{"sample_count":100,"distance_km":10.8,"avg_consumption_kwh_100km":26.0,""" +
                    """"soc_start":93.1,"soc_end":90.0,"ended_at":"2026-12-16T04:37:19Z"}""",
            ),
        )
        assertEquals(93.1, trip.socStart!!, 1e-9)
        assertEquals(90.0, trip.socEnd!!, 1e-9)
        assertEquals("2026-12-16T04:37:19Z", trip.endedAt)
    }

    @Test fun `web - winter preheating and parked SOC drain between trips lowers AI range`() {
        val withParked = listOf(
            TripInput(avgConsumptionKwh100km = 20.0, distanceKm = 25.0, socStart = 71.0, socEnd = 60.0, endedAt = "2026-12-16T08:00:00Z"),
            TripInput(avgConsumptionKwh100km = 20.0, distanceKm = 25.0, socStart = 90.0, socEnd = 79.0, endedAt = "2026-12-15T18:00:00Z"),
        )
        val estimate = AiRangeEstimator.estimate(
            Inputs(soc = 60.0, speedKmh = 0.0, outsideTempC = 20.0),
            withParked,
            batteryCapacityKwh = 45.0,
        )
        assertEstimate(99.70238095238096, 27.08059701492537, estimate)
    }

    @Test fun `web - winter short trips with heavy preheating exceed the old 42 kWh per 100 km cap`() {
        val winterTrips = listOf(
            TripInput(avgConsumptionKwh100km = 32.0, distanceKm = 25.0, socStart = 62.0, socEnd = 42.0, endedAt = "2026-12-16T08:00:00Z"),
            TripInput(avgConsumptionKwh100km = 32.0, distanceKm = 25.0, socStart = 90.0, socEnd = 70.0, endedAt = "2026-12-15T18:00:00Z"),
        )
        val estimate = AiRangeEstimator.estimate(
            Inputs(soc = 42.0, speedKmh = 0.0, outsideTempC = -5.0),
            winterTrips,
            batteryCapacityKwh = 45.1,
        )
        assertEstimate(39.58598463864892, 47.850268656716416, estimate)
    }

    @Test fun `web - measureSocDischargeWindow breaks at charges and ignores over 10 pct offline gaps`() {
        val trips = listOf(
            TripInput(avgConsumptionKwh100km = 26.0, distanceKm = 5.0, socStart = 93.1, socEnd = 90.0, endedAt = "2026-12-16T04:37:00Z"),
            TripInput(avgConsumptionKwh100km = 26.0, distanceKm = 5.4, socStart = 98.2, socEnd = 94.9, endedAt = "2026-12-15T13:56:00Z"),
            TripInput(avgConsumptionKwh100km = 31.0, distanceKm = 40.0, socStart = 60.0, socEnd = 28.7, endedAt = "2026-12-15T04:36:00Z"),
        )
        val window = AiRangeEstimator.measureSocDischargeWindow(trips, liveSoc = 88.5)
        assertEquals(50.4, window.distanceKm, 1e-9)
        assertEquals(3.1 + 3.3 + 31.3, window.drivingSocDelta, 1e-9)
        // Post-trip 1.5% + inter-trip 1.8% (charge between t1 and t2 yields negative gap -> 0).
        assertEquals(3.3, window.parkedSocDelta, 1e-9)
        assertEquals(41.0, window.totalSocDelta, 1e-9)
    }

    // --- Inputs.from(snapshot) SOC source parity with CloudTelemetryPayload ---

    @Test fun `autoservice SOC is not overridden by di+ socPrecise so reserve zeroes at cluster SOC`() {
        val snapshot = snapshotWithSoc(
            diPlusSoc = 16,
            diPlusSocPrecise = 15.8,
            carSocPercent = 12f,
            preference = CloudSocPreference.AUTOSERVICE_FIRST,
        )
        val inputs = Inputs.from(snapshot)
        assertEquals(12.0, inputs.soc!!, 1e-9)

        val estimate = AiRangeEstimator.estimate(inputs, reserveTrips, batteryCapacityKwh = 45.1, reserveSocPercent = 15.0)
        assertEquals(0.0, estimate.rangeKm!!, 0.0)
    }

    @Test fun `di+ SOC keeps socPrecise decimal precision when di+ is the active source`() {
        val snapshot = snapshotWithSoc(
            diPlusSoc = 16,
            diPlusSocPrecise = 15.8,
            carSocPercent = 12f,
            preference = CloudSocPreference.DIPLUS_FIRST,
        )
        val inputs = Inputs.from(snapshot)
        assertEquals(15.8, inputs.soc!!, 1e-9)
    }

    @Test fun `di+ fallback to autoservice does not let stale di+ socPrecise leak back in`() {
        val snapshot = snapshotWithSoc(
            diPlusSoc = null,
            diPlusSocPrecise = 15.8,
            carSocPercent = 12f,
            preference = CloudSocPreference.DIPLUS_FIRST,
        )
        val inputs = Inputs.from(snapshot)
        assertEquals(12.0, inputs.soc!!, 1e-9)
    }

    private fun snapshotWithSoc(
        diPlusSoc: Int?,
        diPlusSocPrecise: Double?,
        carSocPercent: Float?,
        preference: CloudSocPreference,
    ): VehicleTelemetrySnapshot = VehicleTelemetrySnapshot.from(
        data = DiParsData(
            soc = diPlusSoc, speed = 0, mileage = null, power = null, chargeGunState = null,
            maxBatTemp = null, avgBatTemp = null, minBatTemp = null, chargingStatus = null,
            batteryCapacityKwh = null, totalElecConsumption = null, voltage12v = null,
            maxCellVoltage = null, minCellVoltage = null, exteriorTemp = null,
            gear = null, powerState = null, insideTemp = null, acStatus = null, acTemp = null,
            fanLevel = null, acCirc = null, doorFL = null, doorFR = null, doorRL = null,
            doorRR = null, windowFL = null, windowFR = null, windowRL = null, windowRR = null,
            sunroof = null, trunk = null, hood = null, seatbeltFL = null, lockFL = null,
            tirePressFL = null, tirePressFR = null, tirePressRL = null, tirePressRR = null,
            driveMode = null, workMode = null, autoPark = null, rain = null, lightLow = null,
            drl = null, sunshade = null, sentryState = null, remoteLockState = null,
            socPrecise = diPlusSocPrecise,
        ),
        battery = carSocPercent?.let {
            BatteryReading(
                sohPercent = null, socPercent = it, lifetimeKwh = null,
                lifetimeMileageKm = null, voltage12v = null, readAtMs = 1_700_000_000_000L,
            )
        },
        charging = null,
        enginePowerKw = null,
        capturedAtMs = 1_700_000_000_000L,
        rangeEstKm = null,
        currentTripDistanceKm = null,
        currentTripConsumptionKwh100km = null,
        location = null,
        socPreference = preference,
    )
}
