package com.bydmate.app.ui.widget

import com.bydmate.app.data.autoservice.AutoserviceActuation
import org.junit.Assert.assertEquals
import org.junit.Test

class SeatHeatStateTest {

    @Test
    fun `read value 1 is off`() = assertEquals(false, seatHeatOn(1))

    @Test
    fun `either heat level counts as on so a tap turns it off`() {
        assertEquals(true, seatHeatOn(2))
        assertEquals(true, seatHeatOn(3))
    }

    @Test
    fun `missing or unexpected value is unknown`() {
        assertEquals(null, seatHeatOn(null))
        assertEquals(null, seatHeatOn(0))
        assertEquals(null, seatHeatOn(4))
    }

    @Test
    fun `direct DRL state maps to the initial widget state`() {
        assertEquals(true, drlOn(1))
        assertEquals(false, drlOn(2))
        assertEquals(null, drlOn(null))
        assertEquals(null, drlOn(0))
        assertEquals(null, drlOn(3))
    }

    @Test
    fun `seat ventilation uses the same off level 1 level 2 encoding`() {
        assertEquals(false, seatVentOn(1))
        assertEquals(true, seatVentOn(2))
        assertEquals(true, seatVentOn(3))
        assertEquals(null, seatVentOn(65535))
        assertEquals(null, seatVentOn(null))
    }

    @Test
    fun `recirculation and auto climate read-backs map to tile state`() {
        assertEquals(true, recirculationInternal(1))
        assertEquals(false, recirculationInternal(0))
        assertEquals(null, recirculationInternal(2))
        assertEquals(true, autoClimateActive(0))
        assertEquals(false, autoClimateActive(1))
        assertEquals(null, autoClimateActive(null))
    }

    @Test
    fun `wiper service is active only for the open state`() {
        assertEquals(true, wiperServiceOn(1))
        assertEquals(false, wiperServiceOn(2))
        assertEquals(null, wiperServiceOn(0))
    }

    @Test
    fun `brightness day threshold separates fixed day and night levels`() {
        assertEquals(true, brightnessDayActive(200))
        assertEquals(false, brightnessDayActive(30))
        assertEquals(false, brightnessDayActive(99))
        assertEquals(null, brightnessDayActive(null))
    }

    @Test
    fun `auto off timers cover only seat heat rear defrost and recirculation`() {
        assertEquals(15, autoOffMinutes(WidgetQuickControl.DRIVER_SEAT_HEAT))
        assertEquals(15, autoOffMinutes(WidgetQuickControl.PASSENGER_SEAT_HEAT))
        assertEquals(10, autoOffMinutes(WidgetQuickControl.REAR_DEFROST))
        assertEquals(3, autoOffMinutes(WidgetQuickControl.RECIRCULATION))
        assertEquals(null, autoOffMinutes(WidgetQuickControl.DRIVER_SEAT_VENT))
        assertEquals(null, autoOffMinutes(WidgetQuickControl.PASSENGER_SEAT_VENT))
        assertEquals(null, autoOffMinutes(WidgetQuickControl.AUTO_CLIMATE))
        assertEquals(null, autoOffMinutes(WidgetQuickControl.WIPER_SERVICE))
        assertEquals(null, autoOffMinutes(WidgetQuickControl.DRL))
        assertEquals(null, autoOffMinutes(WidgetQuickControl.BRIGHTNESS))
    }

    @Test
    fun `fan and temperature actions stay within enumerated ranges`() {
        assertEquals(AutoserviceActuation.AC_FAN_0, fanLevelAction(0))
        assertEquals(AutoserviceActuation.AC_FAN_7, fanLevelAction(7))
        assertEquals(null, fanLevelAction(8))
        assertEquals(AutoserviceActuation.AC_TEMP_17, temperatureAction(17))
        assertEquals(AutoserviceActuation.AC_TEMP_33, temperatureAction(33))
        assertEquals(null, temperatureAction(16))
    }

}
