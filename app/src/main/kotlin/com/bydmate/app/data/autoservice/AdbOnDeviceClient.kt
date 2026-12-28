package com.bydmate.app.data.autoservice

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome of [AdbOnDeviceClient.ensureCommandDaemonRunning]. [launchAttempted] is
 * false when the daemon + watchdog were already alive (no relaunch needed) or when
 * the sequence stopped earlier (ADB unavailable / launcher deploy failed) — check
 * [adbConnected] and [daemonRunning]/[watchdogRunning] first to tell those apart.
 */
/** One read-only autoservice call: transact 5 = getInt, 7 = getFloat. */
data class AutoserviceRead(val tx: Int, val dev: Int, val fid: Int) {
    init {
        require(tx == FidRegistry.TX_GET_INT || tx == FidRegistry.TX_GET_FLOAT) { "read-only tx only: $tx" }
        require(dev >= 0) { "dev must be non-negative: $dev" }
    }

    fun command(): String = "service call autoservice $tx i32 $dev i32 $fid"
}

/**
 * The only direct writes the app may request through on-device ADB.
 *
 * This is deliberately an enum rather than `(dev, fid, value)` arguments: callers cannot turn
 * the ADB transport into a generic autoservice writer. Values below were individually verified
 * on car `way` on 2026-11-06; see docs/AUTOSERVICE_ACTUATION.md.
 */
enum class AutoserviceActuation(
    internal val dev: Int,
    internal val setFid: Int,
    internal val value: Int,
    internal val readBack: AutoserviceRead? = null,
    internal val expectedReadBack: Int? = null,
) {
    AC_POWER_OFF(
        dev = 1000, setFid = 501219364, value = 0,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_POWER_STATE), expectedReadBack = 0,
    ),
    AC_POWER_ON(
        dev = 1000, setFid = 501219364, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_POWER_STATE), expectedReadBack = 1,
    ),
    AC_MANUAL(
        // Visual acceptance on car `way` 2026-11-14: 1 clears the A/C AUTO indicator.
        dev = 1000, setFid = 501219352, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_CONTROL_MODE), expectedReadBack = 1,
    ),
    AC_AUTO(
        // Visual acceptance on car `way` 2026-11-14: 0 lights the A/C AUTO indicator.
        dev = 1000, setFid = 501219352, value = 0,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_CONTROL_MODE), expectedReadBack = 0,
    ),
    AC_RECIRCULATION_FRESH(
        dev = 1000, setFid = 501219355, value = 0,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_CYCLE_MODE), expectedReadBack = 0,
    ),
    AC_RECIRCULATION_INTERNAL(
        dev = 1000, setFid = 501219355, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_CYCLE_MODE), expectedReadBack = 1,
    ),
    /** Firmware candidate: no read-back fid and not yet visually verified on car `way`. */
    AC_REAR_DEFROST_OFF(dev = 1000, setFid = 501219357, value = 0),
    /** Firmware candidate: no read-back fid and not yet visually verified on car `way`. */
    AC_REAR_DEFROST_ON(dev = 1000, setFid = 501219357, value = 1),
    /** Verified on car `way` 2026-11-14; not yet verified on DLINK5. */
    AC_FRONT_DEFROST_OFF(
        dev = 1000, setFid = 501219362, value = 0,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_FRONT_DEFROST_STATE),
        expectedReadBack = 0,
    ),
    /** Verified on car `way` 2026-11-14; not yet verified on DLINK5. */
    AC_FRONT_DEFROST_ON(
        dev = 1000, setFid = 501219362, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_FRONT_DEFROST_STATE),
        expectedReadBack = 1,
    ),
    // Fan speed 0..7 (verified on car `way` 2026-11-06: read-back 3→4). Used by the
    // compact widget's two-finger horizontal swipe; values are enumerated so callers
    // still cannot submit an arbitrary fid/value pair.
    AC_FAN_0(
        dev = 1000, setFid = 501219340, value = 0,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 0,
    ),
    AC_FAN_1(
        dev = 1000, setFid = 501219340, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 1,
    ),
    AC_FAN_2(
        dev = 1000, setFid = 501219340, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 2,
    ),
    AC_FAN_3(
        dev = 1000, setFid = 501219340, value = 3,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 3,
    ),
    AC_FAN_4(
        dev = 1000, setFid = 501219340, value = 4,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 4,
    ),
    AC_FAN_5(
        dev = 1000, setFid = 501219340, value = 5,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 5,
    ),
    AC_FAN_6(
        dev = 1000, setFid = 501219340, value = 6,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 6,
    ),
    AC_FAN_7(
        dev = 1000, setFid = 501219340, value = 7,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_WIND_LEVEL), expectedReadBack = 7,
    ),
    // Driver climate temperature 17..33 °C (verified on car `way` 2026-11-06: 24→22→24).
    // Used by the compact widget's two-finger vertical swipe.
    AC_TEMP_17(
        dev = 1000, setFid = 501219368, value = 17,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 17,
    ),
    AC_TEMP_18(
        dev = 1000, setFid = 501219368, value = 18,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 18,
    ),
    AC_TEMP_19(
        dev = 1000, setFid = 501219368, value = 19,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 19,
    ),
    AC_TEMP_20(
        dev = 1000, setFid = 501219368, value = 20,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 20,
    ),
    AC_TEMP_21(
        dev = 1000, setFid = 501219368, value = 21,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 21,
    ),
    AC_TEMP_22(
        dev = 1000, setFid = 501219368, value = 22,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 22,
    ),
    AC_TEMP_23(
        dev = 1000, setFid = 501219368, value = 23,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 23,
    ),
    AC_TEMP_24(
        dev = 1000, setFid = 501219368, value = 24,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 24,
    ),
    AC_TEMP_25(
        dev = 1000, setFid = 501219368, value = 25,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 25,
    ),
    AC_TEMP_26(
        dev = 1000, setFid = 501219368, value = 26,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 26,
    ),
    AC_TEMP_27(
        dev = 1000, setFid = 501219368, value = 27,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 27,
    ),
    AC_TEMP_28(
        dev = 1000, setFid = 501219368, value = 28,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 28,
    ),
    AC_TEMP_29(
        dev = 1000, setFid = 501219368, value = 29,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 29,
    ),
    AC_TEMP_30(
        dev = 1000, setFid = 501219368, value = 30,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 30,
    ),
    AC_TEMP_31(
        dev = 1000, setFid = 501219368, value = 31,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 31,
    ),
    AC_TEMP_32(
        dev = 1000, setFid = 501219368, value = 32,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 32,
    ),
    AC_TEMP_33(
        dev = 1000, setFid = 501219368, value = 33,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1000, FidRegistry.FID_AC_TEMP_MAIN), expectedReadBack = 33,
    ),
    DRIVER_SEAT_HEAT_OFF(
        dev = 1023, setFid = 1125122068, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885835), expectedReadBack = 1,
    ),
    DRIVER_SEAT_HEAT_LEVEL_1(
        dev = 1023, setFid = 1125122068, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885835), expectedReadBack = 2,
    ),
    DRIVER_SEAT_HEAT_LEVEL_2(
        dev = 1023, setFid = 1125122068, value = 3,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885835), expectedReadBack = 3,
    ),
    PASSENGER_SEAT_HEAT_OFF(
        dev = 1023, setFid = 1125122076, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885843), expectedReadBack = 1,
    ),
    PASSENGER_SEAT_HEAT_LEVEL_1(
        dev = 1023, setFid = 1125122076, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885843), expectedReadBack = 2,
    ),
    PASSENGER_SEAT_HEAT_LEVEL_2(
        dev = 1023, setFid = 1125122076, value = 3,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885843), expectedReadBack = 3,
    ),
    /*
     * Seat ventilation, both front seats (separate widget tiles: driver + passenger).
     * `way` reads 0xFFFF (not fitted), but the owner confirmed 2026-12-23 that ventilation
     * works with these fields for each front seat on a ventilated car.
     *
     * SET_*: the real writers from the car's framework.jar `BYDAutoFeatureIds.<clinit>`:
     * `SET_DRIVER_SEAT_VENTILATING_STATE_SET = isCanFD ? 0x43100010 : isToyota ? 0x23200010 : 0x43100010`,
     * passenger 0x43100018 — the same block as the verified seat-heat writers (0x43100014 /
     * 0x4310001c). Values follow seat heat: 1 off · 2 level 1 · 3 level 2, confirmed working.
     */
    DRIVER_SEAT_VENT_SET_OFF(
        dev = 1023, setFid = 1125122064, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885832), expectedReadBack = 1,
    ),
    DRIVER_SEAT_VENT_SET_LEVEL_1(
        dev = 1023, setFid = 1125122064, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885832), expectedReadBack = 2,
    ),
    DRIVER_SEAT_VENT_SET_LEVEL_2(
        dev = 1023, setFid = 1125122064, value = 3,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885832), expectedReadBack = 3,
    ),
    PASSENGER_SEAT_VENT_SET_OFF(
        dev = 1023, setFid = 1125122072, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885840), expectedReadBack = 1,
    ),
    PASSENGER_SEAT_VENT_SET_LEVEL_1(
        dev = 1023, setFid = 1125122072, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885840), expectedReadBack = 2,
    ),
    PASSENGER_SEAT_VENT_SET_LEVEL_2(
        dev = 1023, setFid = 1125122072, value = 3,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885840), expectedReadBack = 3,
    ),
    /*
     * SHEET_*: the owner's test sheet verbatim. It writes the ventilation *read* fids
     * 1335885832 / 1335885840; on `way` a read fid always refused writes with -10011.
     * Kept so a test run shows which form a car accepts.
     */
    DRIVER_SEAT_VENT_SHEET_OFF(
        dev = 1023, setFid = 1335885832, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885832), expectedReadBack = 1,
    ),
    DRIVER_SEAT_VENT_SHEET_LEVEL_1(
        dev = 1023, setFid = 1335885832, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885832), expectedReadBack = 2,
    ),
    PASSENGER_SEAT_VENT_SHEET_OFF(
        dev = 1023, setFid = 1335885840, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885840), expectedReadBack = 1,
    ),
    PASSENGER_SEAT_VENT_SHEET_LEVEL_1(
        dev = 1023, setFid = 1335885840, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, 1335885840), expectedReadBack = 2,
    ),
    DRL_ON(
        dev = 1004, setFid = 1125122118, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_DRL_STATE),
        expectedReadBack = 1,
    ),
    DRL_OFF(
        dev = 1004, setFid = 1125122118, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_DRL_STATE),
        expectedReadBack = 2,
    ),
    /**
     * Cabin light — verified on `way` (DiLink 3) 2026-11-14. The state fid is read on
     * Leopard 5 (DiLink 5.1); `way` returns -10011, which is reported as read-back
     * unavailable. On Yuan Up DLINK5 (2026-12-24) both values are accepted but the
     * lamps do not light up, so this is not usable on DLINK5 yet.
     */
    INTERIOR_LIGHT_OFF(
        dev = 1023, setFid = 1330643002, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_INTERIOR_LIGHT_STATE),
        expectedReadBack = 1,
    ),
    /** Verified on car `way` 2026-11-14: 2 turns interior lights on, 1 off. Not effective on DLINK5 (2026-12-24). */
    INTERIOR_LIGHT_ON(
        dev = 1023, setFid = 1330643002, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_INTERIOR_LIGHT_STATE),
        expectedReadBack = 2,
    ),
    /*
     * DLINK5 interior-light candidates (test-only, fixed values). The signals table names
     * SET_INSIDE_LIGHT_DOOR_STATE_SET (door-triggered / "Auto Interior Lights" mode),
     * LIGHT_LEFT_MIDDLE_INSIDE_LIGHT_STATUS_SET and LIGHT_RIGHT_MIDDLE_INSIDE_LIGHT_STATUS_SET.
     * Their value semantics are not confirmed on Yuan Up, so the test page exposes the raw
     * values. None of these is wired into the widget until a candidate is proven.
     */
    INTERIOR_LIGHT_DOOR_0(
        dev = 1023, setFid = 1330643000, value = 0,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_INTERIOR_LIGHT_DOOR_STATE),
        expectedReadBack = 0,
    ),
    INTERIOR_LIGHT_DOOR_1(
        dev = 1023, setFid = 1330643000, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_INTERIOR_LIGHT_DOOR_STATE),
        expectedReadBack = 1,
    ),
    INTERIOR_LIGHT_DOOR_2(
        dev = 1023, setFid = 1330643000, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_INTERIOR_LIGHT_DOOR_STATE),
        expectedReadBack = 2,
    ),
    /** SETTING_INTERIOR_LIGHT_REQUEST_COMMAND_SET — value semantics unknown; two fixed probes. */
    INTERIOR_LIGHT_REQUEST_1(dev = 1023, setFid = 850436128, value = 1),
    INTERIOR_LIGHT_REQUEST_2(dev = 1023, setFid = 850436128, value = 2),
    LEFT_MIDDLE_INSIDE_LIGHT_OFF(
        dev = 1004, setFid = 1082130450, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_LEFT_MIDDLE_INSIDE_LIGHT_STATE),
        expectedReadBack = 2,
    ),
    LEFT_MIDDLE_INSIDE_LIGHT_ON(
        dev = 1004, setFid = 1082130450, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_LEFT_MIDDLE_INSIDE_LIGHT_STATE),
        expectedReadBack = 1,
    ),
    RIGHT_MIDDLE_INSIDE_LIGHT_OFF(
        dev = 1004, setFid = 1082130453, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_RIGHT_MIDDLE_INSIDE_LIGHT_STATE),
        expectedReadBack = 2,
    ),
    RIGHT_MIDDLE_INSIDE_LIGHT_ON(
        dev = 1004, setFid = 1082130453, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_RIGHT_MIDDLE_INSIDE_LIGHT_STATE),
        expectedReadBack = 1,
    ),
    /*
     * Front wiper overhaul/service position from
     * `BYDAutoSettingDevice.setWindscreenWiperOverhaulState(area, state)`:
     * SET_FRONT_WINDSCREEN_WIPER_OVERHAUL_STATE_SET = 0x4f50001c (1330642972),
     * SET_FRONT_WINDSCREEN_WIPER_OVERHAUL_STATE = 0x4750001c (1196425244).
     * The firmware accepts only 1 and 2 (WINDSCREEN_WIPER_OVERHAUL_OPEN = 1,
     * WINDSCREEN_WIPER_OVERHAUL_CLOSE = 2). On car `way` 2026-12-23 OPEN=1 was
     * accepted, read back 1 and confirmed physically; 0 was rejected (-10014).
     * CLOSE=2 is from the framework, pending on-car confirmation of the off direction.
     */
    WIPER_SERVICE_OFF(
        dev = 1023, setFid = 1330642972, value = 2,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_WIPER_SERVICE_STATE),
        expectedReadBack = 2,
    ),
    /** Verified on car `way` 2026-12-23 (read-back 1, confirmed physically); not yet tested on DLINK5. */
    WIPER_SERVICE_ON(
        dev = 1023, setFid = 1330642972, value = 1,
        readBack = AutoserviceRead(FidRegistry.TX_GET_INT, 1023, FidRegistry.FID_WIPER_SERVICE_STATE),
        expectedReadBack = 1,
    ),
}

data class AutoserviceActuationResult(
    val accepted: Boolean,
    /** `null` means the action has no reliable read fid (currently rear defrost and interior light). */
    val verified: Boolean?,
    val observedValue: Int? = null,
    /** Raw Binder reply of a refused write, e.g. `Parcel(ffffd8e5 …)` = -10011 (read-only fid). */
    val refusedReply: String? = null,
)

data class DaemonSupervisorResult(
    val adbConnected: Boolean,
    val daemonRunning: Boolean,
    val watchdogRunning: Boolean,
    val launchAttempted: Boolean,
    val launchOk: Boolean,
)

/**
 * Connects to the on-device ADB daemon at 127.0.0.1:5555 (DiLink has WiFi
 * ADB enabled in dev settings) using a persistent RSA keypair stored in
 * `filesDir/adb_keys/`. Once paired, exposes `exec(cmd)` for one-shot
 * shell commands.
 *
 * Why on-device ADB? `service call autoservice ...` requires either system
 * UID, hidden API access, or shell UID. BYDMate runs as a normal app —
 * ADB shell uid is the only path. See `reference_adb_on_device_pattern.md`.
 *
 * Implementation: hand-rolled binary ADB protocol in [AdbProtocolClient]
 * (no external deps, no `adblib`). Auth flow uses standard RSA pubkey on
 * port 5555 — no TLS pairing / 6-digit code, the user accepts the «Allow USB
 * debugging?» dialog directly on DiLink.
 */
interface AdbOnDeviceClient {
    /** Initiates the ADB handshake. Suspends until handshake completes or fails. */
    suspend fun connect(): Result<Unit>
    suspend fun isConnected(): Boolean
    /** Executes a one-shot shell command and returns stdout, or null on failure. */
    suspend fun exec(cmd: String): String?
    /**
     * Runs several read-only autoservice calls in ONE shell session — one ADB round trip
     * instead of one per fid (~28 ms each on the head unit). Returns the raw 32-bit results
     * in input order, null per call that produced no parcel, or null for the whole batch on
     * transport failure. Keep batches short: [AdbProtocolClient.exec] is synchronized, so a
     * long batch holds up every other autoservice read (e.g. the charging-gun poll).
     */
    suspend fun execAutoserviceReads(reads: List<AutoserviceRead>): List<Int?>? = null
    /**
     * Executes exactly one [AutoserviceActuation] as ADB shell UID. No arbitrary `(fid, value)`
     * path exists here; this is intentionally separate from the read-only [exec] boundary.
     */
    suspend fun executeAutoserviceActuation(action: AutoserviceActuation): AutoserviceActuationResult? = null
    /**
     * Diagnostic-only: clears system logcat buffers via the on-device ADB shell (fixed
     * `logcat -b all -c`) so a following capture contains only the native action under test.
     */
    suspend fun clearSystemLogBuffers(): Boolean = false
    /**
     * Diagnostic-only: returns fixed-filter lines from all logcat buffers containing BYD
     * framework feature/event logs (e.g. `AbsBYDAutoDevice: set featureID is ...`).
     * Always runs the same fixed shell pipeline; no caller input reaches it.
     */
    suspend fun captureBydSystemLog(): String? = null
    /**
     * Reads the head-unit `screen_brightness` setting (0..255) via the app's ADB shell.
     * Only the fixed brightness day/night toggle below writes this setting; no caller input
     * reaches the shell command.
     */
    suspend fun readScreenBrightness(): Int? = null
    /**
     * Sets the head-unit brightness to one of two fixed levels: DAY or NIGHT. The app already
     * uses shell UID for overlay permission and the command daemon; this is the single local
     * display setting written through it.
     */
    suspend fun setScreenBrightness(day: Boolean): Boolean = false
    /**
     * Grants PACKAGE_USAGE_STATS appop to our own package via shell uid. The
     * only non-autoservice write we permit through this client — needed so
     * UsageStatsManager.queryEvents returns data for camera-overlay detection.
     * No-op effect if already granted. Returns true on success.
     */
    suspend fun grantUsageStatsAppop(packageName: String): Boolean
    /**
     * Grants SYSTEM_ALERT_WINDOW appop to our own package via shell uid, for the
     * floating widget — DiLink's settings UI is gutted, so the stock "display over
     * other apps" screen may not exist. Returns true on success.
     */
    suspend fun grantOverlayAppop(packageName: String): Boolean = false
    /**
     * Starts D+ MainService directly via shell uid `am start-foreground-service`.
     * Used by the watchdog when D+ has gone silent — `startActivity` against
     * StartMainServiceActivity crashes on Android 12+ due to background-service
     * restrictions in cached/idle state, but the shell-uid path bypasses them.
     * Returns true when am succeeded.
     */
    suspend fun launchDiPlusService(): Boolean
    /**
     * Returns true if the shell-uid survival daemon (nice-name `voltflow_cmd_daemon`,
     * spawned by `start_voltflow_cmd.sh`) is currently alive. Uses `pidof` over shell uid.
     */
    suspend fun isCommandDaemonRunning(): Boolean
    /**
     * Returns true only when the launcher watchdog that respawns [CommandDaemon]
     * is alive. A daemon process without its watchdog is not sleep-safe.
     */
    suspend fun isCommandDaemonWatchdogRunning(): Boolean
    /**
     * (Re)starts the shell-uid survival daemon by launching its watchdog script
     * detached via `setsid` (so it outlives BYD's quickboot force-stop and this one-shot
     * ADB session). [scriptPath] is an app-controlled absolute path to the bundled
     * launcher in the app's external files dir — not user input. Returns true if the
     * launch command was issued.
     */
    suspend fun launchCommandDaemon(scriptPath: String): Boolean
    /**
     * Copies the bundled `start_voltflow_cmd.sh` launcher from assets to the app's
     * external files dir (app-writable, shell-readable) so it can be started under the
     * shell uid without a manual `adb push`. Returns the absolute path, or null on failure.
     */
    suspend fun deployDaemonLauncher(): String?
    /**
     * Full daemon-supervisor sequence: connect on-device ADB if needed, deploy the
     * bundled launcher, and (re)launch the daemon if it or its watchdog isn't already
     * running. Safe no-op on any failure (e.g. ADB not authorised) — see
     * [DaemonSupervisorResult].
     */
    suspend fun ensureCommandDaemonRunning(): DaemonSupervisorResult
    /**
     * Explicit user control for the shell-uid survival daemon. Disabling is deliberately
     * narrower than [exec]: it can only set/remove our fixed sentinel and terminate the
     * fixed daemon/watchdog processes. This is what makes Gateway "Stop" survive car-off.
     */
    suspend fun setCommandDaemonEnabled(enabled: Boolean): Boolean = false
    /** Closes any underlying socket. Idempotent. */
    suspend fun shutdown()
}

@Singleton
class AdbOnDeviceClientImpl @Inject constructor(
    @ApplicationContext context: Context,
    private val keyStore: AdbKeyStore,
) : AdbOnDeviceClient {

    /**
     * Test seam — UNIT TESTS ONLY. Lets the test layer swap the real
     * socket-backed protocol for a fake. Default factory creates the real
     * [AdbProtocolClient] with the persisted keypair.
     */
    @Suppress("unused")  // assigned via internal setter from tests
    internal var protocolFactory: () -> AdbProtocol = {
        AdbProtocolClient(keyStore.loadOrGenerate())
    }

    @Volatile private var protocol: AdbProtocol? = null

    @Suppress("unused")  // kept for future-proofing; AdbKeyStore already has Context.
    private val ctx = context

    override suspend fun connect(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val p = protocol ?: protocolFactory().also { protocol = it }
            val ok = p.connect()
            if (ok) Result.success(Unit) else Result.failure(IOException("ADB connect refused"))
        } catch (e: Exception) {
            Log.w(TAG, "connect failed: ${e.message}")
            Result.failure(e)
        }
    }

    override suspend fun isConnected(): Boolean = withContext(Dispatchers.IO) {
        protocol?.isConnected() ?: false
    }

    override suspend fun exec(cmd: String): String? = withContext(Dispatchers.IO) {
        // Structural barrier against accidental WRITE — only allow GETs to autoservice.
        require(cmd.matches(WRITE_BARRIER_REGEX)) {
            "AdbOnDeviceClient: refused command (write barrier): $cmd"
        }
        val p = protocol ?: return@withContext null
        try {
            // runInterruptible bridges coroutine cancellation to the blocking
            // ADB socket read: a parent withTimeout/withTimeoutOrNull will
            // post a Thread.interrupt(), which the socket implementation
            // raises as InterruptedIOException and unwinds out of p.exec.
            // Without this wrapper, withTimeoutOrNull(900ms) abandons the
            // coroutine but the socket read keeps blocking up to 5 s
            // (SOCKET_TIMEOUT_MS), pinning single-flight in TrackingService.
            kotlinx.coroutines.runInterruptible { p.exec(cmd) }
        } catch (e: Exception) {
            Log.w(TAG, "exec failed: ${e.message}")
            null
        }
    }

    override suspend fun execAutoserviceReads(reads: List<AutoserviceRead>): List<Int?>? = withContext(Dispatchers.IO) {
        if (reads.isEmpty()) return@withContext emptyList()
        // Every call still passes the single-call write barrier; the only glue added
        // between them is a fixed `echo @<index>` marker, built from an Int.
        val cmd = reads.mapIndexed { i, r ->
            val call = r.command()
            require(call.matches(WRITE_BARRIER_REGEX)) {
                "AdbOnDeviceClient: refused command (write barrier): $call"
            }
            "echo $BATCH_MARKER$i;$call"
        }.joinToString(";")
        val p = protocol ?: return@withContext null
        val out = try {
            kotlinx.coroutines.runInterruptible { p.exec(cmd) }
        } catch (e: Exception) {
            Log.w(TAG, "execAutoserviceReads failed: ${e.message}", e)
            null
        } ?: return@withContext null
        parseBatchOutput(out, reads.size)
    }

    override suspend fun executeAutoserviceActuation(
        action: AutoserviceActuation,
    ): AutoserviceActuationResult? = withContext(Dispatchers.IO) {
        val p = protocol ?: run {
            Log.w(TAG, "AUTOSERVICE_DIAG action=$action result=no-adb")
            return@withContext null
        }
        try {
            // All three fields are compile-time enum values. Never accept a caller-built shell
            // string or fid/value pair here: this is a deliberately tiny write capability.
            val write = p.exec(
                "service call autoservice 6 i32 ${action.dev} i32 ${action.setFid} i32 ${action.value}",
            ) ?: run {
                Log.w(TAG, "AUTOSERVICE_DIAG action=$action accepted=null write=no-response")
                return@withContext null
            }
            val accepted = SET_INT_ACCEPTED_REGEX.containsMatchIn(write)
            if (!accepted) {
                Log.i(TAG, "AUTOSERVICE_DIAG action=$action accepted=false write=${write.trim()}")
                return@withContext AutoserviceActuationResult(
                    accepted = false,
                    verified = false,
                    refusedReply = write.replace(Regex("\\s+"), " ").trim().take(80),
                )
            }

            val read = action.readBack ?: run {
                Log.i(TAG, "AUTOSERVICE_DIAG action=$action accepted=true verified=unavailable write=${write.trim()}")
                return@withContext AutoserviceActuationResult(accepted = true, verified = null)
            }
            val raw = p.exec(read.command()) ?: run {
                Log.w(
                    TAG,
                    "AUTOSERVICE_DIAG action=$action accepted=true verified=false read=no-response " +
                        "write=${write.trim()}",
                )
                return@withContext AutoserviceActuationResult(
                    accepted = true,
                    verified = false,
                )
            }
            val observed = PARCEL_INT_REGEX.find(raw)?.groupValues?.get(1)?.toLong(16)?.toInt()
            if (observed == null) {
                // The read fid answered with an exception parcel (e.g. -10011 on `way` for the
                // interior-light state): report "no read-back", not a write mismatch.
                Log.i(
                    TAG,
                    "AUTOSERVICE_DIAG action=$action accepted=true verified=unavailable " +
                        "expected=${action.expectedReadBack} write=${write.trim()} read=${raw.trim()}",
                )
                return@withContext AutoserviceActuationResult(accepted = true, verified = null)
            }
            val result = AutoserviceActuationResult(
                accepted = true,
                verified = observed == action.expectedReadBack,
                observedValue = observed,
            )
            Log.i(
                TAG,
                "AUTOSERVICE_DIAG action=$action accepted=true verified=${result.verified} " +
                    "expected=${action.expectedReadBack} observed=$observed write=${write.trim()} read=${raw.trim()}",
            )
            result
        } catch (e: Exception) {
            Log.w(TAG, "AUTOSERVICE_DIAG action=$action failed=${e.javaClass.simpleName}:${e.message}", e)
            null
        }
    }

    override suspend fun clearSystemLogBuffers(): Boolean = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext false
        try {
            p.exec(SYSTEM_LOG_CLEAR_CMD) != null
        } catch (e: Exception) {
            Log.w(TAG, "clearSystemLogBuffers failed: ${e.message}")
            false
        }
    }

    override suspend fun captureBydSystemLog(): String? = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext null
        try {
            p.exec(SYSTEM_LOG_CAPTURE_CMD)
        } catch (e: Exception) {
            Log.w(TAG, "captureBydSystemLog failed: ${e.message}")
            null
        }
    }

    override suspend fun readScreenBrightness(): Int? = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext null
        try {
            p.exec("settings get system screen_brightness")?.trim()?.toIntOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "readScreenBrightness failed: ${e.message}")
            null
        }
    }

    override suspend fun setScreenBrightness(day: Boolean): Boolean = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext false
        val target = if (day) DAY_SCREEN_BRIGHTNESS else NIGHT_SCREEN_BRIGHTNESS
        try {
            // Manual mode first so automatic brightness does not immediately override the value.
            p.exec("settings put system screen_brightness_mode 0")
            p.exec("settings put system screen_brightness $target") ?: return@withContext false
            p.exec("settings get system screen_brightness")?.trim()?.toIntOrNull() == target
        } catch (e: Exception) {
            Log.w(TAG, "setScreenBrightness failed: ${e.message}")
            false
        }
    }

    override suspend fun grantUsageStatsAppop(packageName: String): Boolean = withContext(Dispatchers.IO) {
        // Only permit our own package — never grant appops to anything else.
        require(packageName == ctx.packageName) {
            "grantUsageStatsAppop: refused package $packageName"
        }
        val cmd = "appops set $packageName GET_USAGE_STATS allow"
        val p = protocol ?: return@withContext false
        try {
            // appops prints nothing on success; null means transport error.
            // Treat any non-null output as failure (e.g. "Bad permission") too.
            val out = p.exec(cmd) ?: return@withContext false
            out.isBlank()
        } catch (e: Exception) {
            Log.w(TAG, "grantUsageStatsAppop failed: ${e.message}")
            false
        }
    }

    override suspend fun grantOverlayAppop(packageName: String): Boolean = withContext(Dispatchers.IO) {
        // Only permit our own package — never grant appops to anything else.
        require(packageName == ctx.packageName) {
            "grantOverlayAppop: refused package $packageName"
        }
        val p = protocol ?: return@withContext false
        try {
            val out = p.exec("appops set $packageName SYSTEM_ALERT_WINDOW allow") ?: return@withContext false
            out.isBlank()
        } catch (e: Exception) {
            Log.w(TAG, "grantOverlayAppop failed: ${e.message}")
            false
        }
    }

    override suspend fun launchDiPlusService(): Boolean = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext false
        try {
            // am start-foreground-service prints "Starting service: Intent { ... }"
            // on success and "Error: ..." on failure. Treat any output starting
            // with "Error" as a failure.
            val out = p.exec(LAUNCH_DIPLUS_CMD) ?: return@withContext false
            !out.trimStart().startsWith("Error")
        } catch (e: Exception) {
            Log.w(TAG, "launchDiPlusService failed: ${e.message}")
            false
        }
    }

    override suspend fun isCommandDaemonRunning(): Boolean = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext false
        try {
            // pidof prints the PID(s) when alive, nothing when dead.
            !p.exec("pidof $DAEMON_PROCESS_NAME").isNullOrBlank()
        } catch (e: Exception) {
            Log.w(TAG, "isCommandDaemonRunning failed: ${e.message}")
            false
        }
    }

    override suspend fun isCommandDaemonWatchdogRunning(): Boolean = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext false
        try {
            val out = p.exec(WATCHDOG_HEALTH_CMD) ?: return@withContext false
            out.trim() == "ok"
        } catch (e: Exception) {
            Log.w(TAG, "isCommandDaemonWatchdogRunning failed: ${e.message}")
            false
        }
    }

    override suspend fun launchCommandDaemon(scriptPath: String): Boolean = withContext(Dispatchers.IO) {
        val p = protocol ?: return@withContext false
        try {
            // setsid + detached redirect so the watchdog survives this exec session and
            // BYD's quickboot force-stop (shell uid). exec returns at EOF (immediately,
            // since stdout is redirected to /dev/null and the job is backgrounded).
            val out = p.exec("setsid sh $scriptPath >/dev/null 2>&1 &") ?: return@withContext false
            !out.trimStart().startsWith("Error") && !out.contains("not found")
        } catch (e: Exception) {
            Log.w(TAG, "launchCommandDaemon failed: ${e.message}")
            false
        }
    }

    override suspend fun deployDaemonLauncher(): String? = withContext(Dispatchers.IO) {
        try {
            val dir = ctx.getExternalFilesDir(null) ?: return@withContext null
            val script = java.io.File(dir, DAEMON_LAUNCHER_ASSET)
            ctx.assets.open(DAEMON_LAUNCHER_ASSET).use { input ->
                script.outputStream().use { output -> input.copyTo(output) }
            }
            script.setReadable(true, false)
            script.setExecutable(true, false)
            script.absolutePath
        } catch (e: Exception) {
            Log.w(TAG, "deployDaemonLauncher failed: ${e.message}")
            null
        }
    }

    override suspend fun ensureCommandDaemonRunning(): DaemonSupervisorResult {
        if (!isConnected() && connect().isFailure) {
            return DaemonSupervisorResult(
                adbConnected = false, daemonRunning = false, watchdogRunning = false,
                launchAttempted = false, launchOk = false,
            )
        }
        val launcher = deployDaemonLauncher() ?: return DaemonSupervisorResult(
            adbConnected = true, daemonRunning = false, watchdogRunning = false,
            launchAttempted = false, launchOk = false,
        )
        val daemonRunning = isCommandDaemonRunning()
        val watchdogRunning = isCommandDaemonWatchdogRunning()
        if (daemonRunning && watchdogRunning) {
            return DaemonSupervisorResult(
                adbConnected = true, daemonRunning = true, watchdogRunning = true,
                launchAttempted = false, launchOk = false,
            )
        }
        val ok = launchCommandDaemon(launcher)
        return DaemonSupervisorResult(
            adbConnected = true, daemonRunning = daemonRunning, watchdogRunning = watchdogRunning,
            launchAttempted = true, launchOk = ok,
        )
    }

    override suspend fun setCommandDaemonEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        if (!isConnected() && connect().isFailure) return@withContext false
        val p = protocol ?: return@withContext false
        val command = if (enabled) ENABLE_COMMAND_DAEMON_CMD else DISABLE_COMMAND_DAEMON_CMD
        try {
            // Intentionally does not go through exec(): that method is a read-only autoservice
            // boundary. These two fixed commands are the only shell writes exposed here.
            p.exec(command)?.trim() == COMMAND_DAEMON_CONTROL_OK
        } catch (e: Exception) {
            Log.w(TAG, "setCommandDaemonEnabled($enabled) failed: ${e.message}")
            false
        }
    }

    override suspend fun shutdown() {
        withContext(Dispatchers.IO) {
            try {
                protocol?.disconnect()
            } catch (_: Exception) { /* idempotent */ }
            protocol = null
        }
    }

    companion object {
        private const val TAG = "AdbOnDevice"

        // Block ANY write attempt at the boundary.
        // Allow only: service call autoservice <5|7|9> i32 <dev> i32 <fid>
        // Rejects tx=6 (setInt), tx=8 (setBuffer), and arbitrary shell.
        private val WRITE_BARRIER_REGEX = Regex("""^service call autoservice [579] i32 \d+ i32 -?\d+$""")

        private const val SYSTEM_LOG_CLEAR_CMD = "logcat -b all -c"
        /*
         * Fixed diagnostic filter for the native-UI light investigation. On DLINK5 the
         * framework logs feature writes as e.g. `AbsBYDAutoDevice: set featureID is ...`
         * and state events as `BYDAutoSettingDevice: postEvent device_type: ...`.
         * Our own app lines are excluded; the tail keeps the ADB shell reply small.
         */
        private const val SYSTEM_LOG_CAPTURE_CMD =
            "logcat -d -b all -v time | " +
                "grep -iE 'BYDAuto|featureID|featureId|InsideLight|inside_light|LightDevice|" +
                "CarProperty|CarSetting|DiCarServer|light|lamp|autoservice' | " +
                "grep -vE 'cloudevmate|scroodge|perflog' | tail -n 90"

        private const val BATCH_MARKER = "@vfas"
        private val BATCH_MARKER_REGEX = Regex("""^$BATCH_MARKER(\d+)$""")
        private val PARCEL_INT_REGEX = Regex("""Parcel\(00000000\s+([0-9a-fA-F]{8})""")
        private val SET_INT_ACCEPTED_REGEX = Regex("""Parcel\(00000001\b""")

        /**
         * Splits `echo @vfas<i>` / `Result: Parcel(00000000 xxxxxxxx ...)` output back into
         * per-call raw ints. Marker-keyed rather than positional, so one call that prints an
         * error instead of a parcel can't shift every value after it onto the wrong field.
         */
        internal fun parseBatchOutput(out: String, count: Int): List<Int?> {
            val result = arrayOfNulls<Int>(count)
            var current = -1
            for (line in out.lineSequence()) {
                val trimmed = line.trim()
                val marker = BATCH_MARKER_REGEX.find(trimmed)
                if (marker != null) {
                    current = marker.groupValues[1].toIntOrNull() ?: -1
                    continue
                }
                if (current !in 0 until count || result[current] != null) continue
                val m = PARCEL_INT_REGEX.find(trimmed) ?: continue
                result[current] = m.groupValues[1].toLong(16).toInt()
            }
            return result.toList()
        }

        // Hardcoded — no params, so no injection surface.
        private const val LAUNCH_DIPLUS_CMD =
            "am start-foreground-service -n com.van.diplus/com.van.diplus.service.MainService"

        // nice-name of the shell-uid survival daemon spawned by start_voltflow_cmd.sh.
        private const val DAEMON_PROCESS_NAME = "voltflow_cmd_daemon"
        private const val DAEMON_LAUNCHER_ASSET = "start_voltflow_cmd.sh"
        private const val WATCHDOG_HEALTH_CMD =
            "pid=\$(cat /data/local/tmp/voltflow_cmd_watchdog.pid 2>/dev/null); " +
                "if [ -n \"\$pid\" ] && kill -0 \"\$pid\" 2>/dev/null && " +
                "tr '\\0' ' ' < /proc/\"\$pid\"/cmdline 2>/dev/null | grep -q start_voltflow_cmd.sh; " +
                "then echo ok; fi"
        private const val COMMAND_DAEMON_SENTINEL = "/data/local/tmp/voltflow_cmd_daemon.disabled"
        private const val COMMAND_DAEMON_CONTROL_OK = "voltflow_cmd_control_ok"
        // Fixed commands only: no user input reaches this shell boundary. Touch the sentinel
        // first so a concurrently waking watchdog observes it before its processes are killed.
        // Do not use `pkill -f`: on some Android shells it matches this very adb-shell command
        // line and can terminate the control command before it removes the stale lock / replies.
        private const val DISABLE_COMMAND_DAEMON_CMD =
            "touch $COMMAND_DAEMON_SENTINEL; " +
                "for pid in \$(pidof voltflow_cmd_daemon 2>/dev/null); do kill \"\$pid\"; done; " +
                "watchdog=\$(cat /data/local/tmp/voltflow_cmd_watchdog.pid 2>/dev/null); " +
                "if [ -n \"\$watchdog\" ]; then kill \"\$watchdog\"; fi; " +
                "rm -f /data/local/tmp/voltflow_cmd_watchdog.pid; " +
                "echo $COMMAND_DAEMON_CONTROL_OK"
        private const val ENABLE_COMMAND_DAEMON_CMD =
            "rm -f $COMMAND_DAEMON_SENTINEL; echo $COMMAND_DAEMON_CONTROL_OK"

        // Fixed head-unit brightness levels (0..255) for the quick-panel Day/Night tile.
        private const val DAY_SCREEN_BRIGHTNESS = 200
        private const val NIGHT_SCREEN_BRIGHTNESS = 30
    }
}
