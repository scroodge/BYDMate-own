package com.bydmate.app.data.autoservice

import androidx.test.core.app.ApplicationProvider
import com.bydmate.app.ui.widget.WidgetQuickCommandExecutor
import com.bydmate.app.ui.widget.WidgetQuickControl
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AdbOnDeviceClientTest {

    private fun newClient(fake: AdbProtocol): AdbOnDeviceClientImpl {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val keyStore = AdbKeyStore(ctx)
        val client = AdbOnDeviceClientImpl(ctx, keyStore)
        client.protocolFactory = { fake }
        return client
    }

    private class FakeProtocol(
        var connectResult: Boolean = true,
        var connectThrows: Throwable? = null,
        var execResponses: Map<String, String?> = emptyMap(),
        var execHandler: ((String) -> String?)? = null
    ) : AdbProtocol {
        var connectCalls = 0
        var disconnectCalls = 0
        var execCalls = mutableListOf<String>()
        private var connected = false

        override fun connect(): Boolean {
            connectCalls++
            connectThrows?.let { throw it }
            connected = connectResult
            return connectResult
        }
        override fun exec(cmd: String): String? {
            execCalls += cmd
            return execHandler?.invoke(cmd) ?: execResponses[cmd]
        }
        override fun isConnected(): Boolean = connected
        override fun disconnect() {
            disconnectCalls++
            connected = false
        }
    }

    @Test
    fun `execAutoserviceReads sends one marker-separated read-only command`() = runTest {
        val fake = FakeProtocol(execHandler = {
            "@vfas0\nResult: Parcel(00000000 0007f330   '....0...')\n" +
                "@vfas1\nResult: Parcel(00000000 42a80000   '.......B')"
        })
        val client = newClient(fake)
        client.connect()
        val result = client.execAutoserviceReads(listOf(
            AutoserviceRead(5, 1014, 1246765072),
            AutoserviceRead(7, 1013, -1807745016),
        ))
        assertEquals(listOf(0x7f330, 0x42a80000), result)
        assertEquals(1, fake.execCalls.size)
        assertEquals(
            "echo @vfas0;service call autoservice 5 i32 1014 i32 1246765072;" +
                "echo @vfas1;service call autoservice 7 i32 1013 i32 -1807745016",
            fake.execCalls.single(),
        )
    }

    @Test
    fun `execAutoserviceReads returns null on transport failure`() = runTest {
        val client = newClient(FakeProtocol(execHandler = { null }))
        client.connect()
        assertNull(client.execAutoserviceReads(listOf(AutoserviceRead(5, 1014, 1))))
    }

    @Test
    fun `AutoserviceRead refuses write transact codes`() {
        try {
            AutoserviceRead(6, 1014, 1145045032)
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("read-only"))
        }
    }

    @Test
    fun `parseBatchOutput keys by marker so a failed call does not shift later values`() {
        val out = "@vfas0\nService autoservice does not exist\n" +
            "@vfas1\nResult: Parcel(00000000 00000060   '....`...')\n" +
            "@vfas2\nResult: Parcel(00000000 ffffd8e5   '........')"
        assertEquals(listOf(null, 0x60, -10011), AdbOnDeviceClientImpl.parseBatchOutput(out, 3))
    }

    @Test
    fun `exec write command throws write barrier`() = runTest {
        val client = newClient(FakeProtocol())
        client.connect()
        try {
            // tx=6 is setInt — must be rejected at the boundary.
            client.exec("service call autoservice 6 i32 1014 i32 1145045032")
            fail("Expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("write barrier"))
        }
    }

    @Test
    fun `approved seat action writes its fixed fid and verifies read back`() = runTest {
        val action = AutoserviceActuation.PASSENGER_SEAT_HEAT_LEVEL_2
        val write = "service call autoservice 6 i32 1023 i32 1125122076 i32 3"
        val read = "service call autoservice 5 i32 1023 i32 1335885843"
        val client = newClient(FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000003   '........')",
        )))
        client.connect()

        val result = client.executeAutoserviceActuation(action)

        assertEquals(AutoserviceActuationResult(true, true, 3), result)
    }

    @Test
    fun `widget driver seat heat toggles and verifies only the driver`() = runTest {
        val driverWrite = "service call autoservice 6 i32 1023 i32 1125122068 i32 1"
        val driverRead = "service call autoservice 5 i32 1023 i32 1335885835"
        val fake = FakeProtocol(execResponses = mapOf(
            driverWrite to "Result: Parcel(00000001)",
            driverRead to "Result: Parcel(00000000 00000001   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.DRIVER_SEAT_HEAT, level = 0)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Подогрев водителя: выключено", verified = true), result)
        assertEquals(listOf(driverWrite, driverRead), fake.execCalls)
    }

    @Test
    fun `widget passenger seat heat level 2 writes value 3 and verifies read back`() = runTest {
        val passengerWrite = "service call autoservice 6 i32 1023 i32 1125122076 i32 3"
        val passengerRead = "service call autoservice 5 i32 1023 i32 1335885843"
        val fake = FakeProtocol(execResponses = mapOf(
            passengerWrite to "Result: Parcel(00000001)",
            passengerRead to "Result: Parcel(00000000 00000003   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.PASSENGER_SEAT_HEAT, level = 2)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Подогрев пассажира: уровень 2", verified = true), result)
        assertEquals(listOf(passengerWrite, passengerRead), fake.execCalls)
    }

    @Test
    fun `widget seat heat level 1 writes value 2 and verifies read back`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1125122068 i32 2"
        val read = "service call autoservice 5 i32 1023 i32 1335885835"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000002   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.DRIVER_SEAT_HEAT, level = 1)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Подогрев водителя: уровень 1", verified = true), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `widget retries a stale seat heat read without resending the command`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1125122068 i32 1"
        val read = "service call autoservice 5 i32 1023 i32 1335885835"
        val retryRead = "echo @vfas0;$read"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000003   '........')",
            retryRead to "@vfas0\nResult: Parcel(00000000 00000001   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.DRIVER_SEAT_HEAT, level = 0)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Подогрев водителя: выключено", verified = true), result)
        assertEquals(listOf(write, read, retryRead), fake.execCalls)
    }

    @Test
    fun `widget driver seat vent level 2 writes value 3 and verifies the driver`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1125122064 i32 3"
        val read = "service call autoservice 5 i32 1023 i32 1335885832"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000003   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.DRIVER_SEAT_VENT, level = 2)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Обдув водителя: уровень 2", verified = true), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `widget passenger seat vent off writes value 1 and verifies the passenger`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1125122072 i32 1"
        val read = "service call autoservice 5 i32 1023 i32 1335885840"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000001   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.PASSENGER_SEAT_VENT, level = 0)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Обдув пассажира: выключено", verified = true), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `widget DRL toggles fixed fid with read back`() = runTest {
        val writeOn = "service call autoservice 6 i32 1004 i32 1125122118 i32 1"
        val readOn = "service call autoservice 5 i32 1004 i32 985661476"
        val writeOff = "service call autoservice 6 i32 1004 i32 1125122118 i32 2"
        var reads = 0
        val fake = FakeProtocol(execHandler = { cmd ->
            when (cmd) {
                writeOn, writeOff -> "Result: Parcel(00000001)"
                readOn -> if (reads++ == 0) {
                    "Result: Parcel(00000000 00000001   '........')"
                } else {
                    "Result: Parcel(00000000 00000002   '........')"
                }
                else -> null
            }
        })
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        assertEquals(
            WidgetQuickCommandExecutor.Result.Sent("ДХО: включено", verified = true),
            widget.set(WidgetQuickControl.DRL, level = 1),
        )
        assertEquals(
            WidgetQuickCommandExecutor.Result.Sent("ДХО: выключено", verified = true),
            widget.set(WidgetQuickControl.DRL, level = 0),
        )
        assertEquals(listOf(writeOn, readOn, writeOff, readOn), fake.execCalls)
    }

    @Test
    fun `widget rear defrost toggles without read back`() = runTest {
        val writeOn = "service call autoservice 6 i32 1000 i32 501219357 i32 1"
        val writeOff = "service call autoservice 6 i32 1000 i32 501219357 i32 0"
        val fake = FakeProtocol(execResponses = mapOf(
            writeOn to "Result: Parcel(00000001)",
            writeOff to "Result: Parcel(00000001)",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val on = widget.set(WidgetQuickControl.REAR_DEFROST, level = 1)
        val off = widget.set(WidgetQuickControl.REAR_DEFROST, level = 0)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Заднее стекло: включено", verified = false), on)
        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Заднее стекло: выключено", verified = false), off)
        assertEquals(listOf(writeOn, writeOff), fake.execCalls)
    }

    @Test
    fun `quick control state read maps autoservice and brightness reads`() = runTest {
        val reads = "echo @vfas0;service call autoservice 5 i32 1023 i32 1335885835;" +
            "echo @vfas1;service call autoservice 5 i32 1023 i32 1335885843;" +
            "echo @vfas2;service call autoservice 5 i32 1023 i32 1335885832;" +
            "echo @vfas3;service call autoservice 5 i32 1023 i32 1335885840;" +
            "echo @vfas4;service call autoservice 5 i32 1000 i32 1077936148;" +
            "echo @vfas5;service call autoservice 5 i32 1000 i32 1077936146;" +
            "echo @vfas6;service call autoservice 5 i32 1023 i32 1196425244;" +
            "echo @vfas7;service call autoservice 5 i32 1004 i32 985661476"
        val fake = FakeProtocol(execResponses = mapOf(
            reads to "@vfas0\nResult: Parcel(00000000 00000001   '........')\n" +
                "@vfas1\nResult: Parcel(00000000 00000001   '........')\n" +
                "@vfas2\nResult: Parcel(00000000 0000ffff   '........')\n" +
                "@vfas3\nResult: Parcel(00000000 0000ffff   '........')\n" +
                "@vfas4\nResult: Parcel(00000000 00000001   '........')\n" +
                "@vfas5\nResult: Parcel(00000000 00000000   '........')\n" +
                "@vfas6\nResult: Parcel(00000000 00000002   '........')\n" +
                "@vfas7\nResult: Parcel(00000000 00000001   '........')",
            "settings get system screen_brightness" to "200\n",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val states = widget.readQuickControlStates()

        assertEquals(
            mapOf(
                WidgetQuickControl.DRIVER_SEAT_HEAT to 0,
                WidgetQuickControl.PASSENGER_SEAT_HEAT to 0,
                WidgetQuickControl.DRIVER_SEAT_VENT to null,
                WidgetQuickControl.PASSENGER_SEAT_VENT to null,
                WidgetQuickControl.RECIRCULATION to 1,
                WidgetQuickControl.AUTO_CLIMATE to 1,
                WidgetQuickControl.WIPER_SERVICE to 0,
                WidgetQuickControl.DRL to 1,
                WidgetQuickControl.BRIGHTNESS to 1,
            ),
            states,
        )
        assertNull(states[WidgetQuickControl.REAR_DEFROST])
    }

    @Test
    fun `widget brightness toggle writes fixed day brightness over shell`() = runTest {
        val fake = FakeProtocol(execResponses = mapOf(
            "settings put system screen_brightness_mode 0" to "",
            "settings put system screen_brightness 200" to "",
            "settings get system screen_brightness" to "200\n",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.set(WidgetQuickControl.BRIGHTNESS, level = 1)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Яркость планшета: день", verified = true), result)
        assertEquals(
            listOf(
                "settings put system screen_brightness_mode 0",
                "settings put system screen_brightness 200",
                "settings get system screen_brightness",
            ),
            fake.execCalls,
        )
    }

    @Test
    fun `two-finger fan gesture reads current level and writes next fixed level`() = runTest {
        val readAll = "echo @vfas0;service call autoservice 5 i32 1000 i32 1077936156"
        val write = "service call autoservice 6 i32 1000 i32 501219340 i32 4"
        val readBack = "service call autoservice 5 i32 1000 i32 1077936156"
        val fake = FakeProtocol(execResponses = mapOf(
            readAll to "@vfas0\nResult: Parcel(00000000 00000003   '........')",
            write to "Result: Parcel(00000001)",
            readBack to "Result: Parcel(00000000 00000004   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.adjustFanSpeed(+1)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Вентилятор: 4", verified = true), result)
        assertEquals(listOf(readAll, write, readBack), fake.execCalls)
    }

    @Test
    fun `two-finger temperature gesture reads current level and writes next fixed level`() = runTest {
        val readAll = "echo @vfas0;service call autoservice 5 i32 1000 i32 1077936168"
        val write = "service call autoservice 6 i32 1000 i32 501219368 i32 23"
        val readBack = "service call autoservice 5 i32 1000 i32 1077936168"
        val fake = FakeProtocol(execResponses = mapOf(
            readAll to "@vfas0\nResult: Parcel(00000000 00000018   '........')",
            write to "Result: Parcel(00000001)",
            readBack to "Result: Parcel(00000000 00000017   '........')",
        ))
        val widget = WidgetQuickCommandExecutor(newClient(fake))

        val result = widget.adjustTemperature(-1)

        assertEquals(WidgetQuickCommandExecutor.Result.Sent("Температура: 23°C", verified = true), result)
        assertEquals(listOf(readAll, write, readBack), fake.execCalls)
    }

    @Test
    fun `diagnostic AUTO write remains a fixed set fid with read back`() = runTest {
        val write = "service call autoservice 6 i32 1000 i32 501219352 i32 0"
        val read = "service call autoservice 5 i32 1000 i32 1077936146"
        val client = newClient(FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000000   '........')",
        )))
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.AC_AUTO)

        assertEquals(AutoserviceActuationResult(true, true, 0), result)
    }

    @Test
    fun `front defrost action writes fixed fid and verifies read back`() = runTest {
        val write = "service call autoservice 6 i32 1000 i32 501219362 i32 1"
        val read = "service call autoservice 5 i32 1000 i32 1077936150"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000001   '........')",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.AC_FRONT_DEFROST_ON)

        assertEquals(AutoserviceActuationResult(true, true, 1), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `wiper service action writes fixed fid and verifies read back`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1330642972 i32 1"
        val read = "service call autoservice 5 i32 1023 i32 1196425244"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000001   '........')",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.WIPER_SERVICE_ON)

        assertEquals(AutoserviceActuationResult(true, true, 1), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `wiper service off writes close value two and verifies read back two`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1330642972 i32 2"
        val read = "service call autoservice 5 i32 1023 i32 1196425244"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000002   '........')",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.WIPER_SERVICE_OFF)

        assertEquals(AutoserviceActuationResult(true, true, 2), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `rejected direct write never attempts read back`() = runTest {
        val fake = FakeProtocol(execResponses = mapOf(
            "service call autoservice 6 i32 1023 i32 1125122068 i32 1" to
                "Result: Parcel(ffffd8e5)",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.DRIVER_SEAT_HEAT_OFF)

        // The raw refusal reaches the diagnostics page so a tester can report the error code.
        assertEquals(AutoserviceActuationResult(false, false, refusedReply = "Result: Parcel(ffffd8e5)"), result)
        assertEquals(1, fake.execCalls.size)
    }

    @Test
    fun `drl write has fixed direct read back`() = runTest {
        val write = "service call autoservice 6 i32 1004 i32 1125122118 i32 1"
        val read = "service call autoservice 5 i32 1004 i32 985661476"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000001   '........')",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.DRL_ON)

        assertEquals(AutoserviceActuationResult(true, true, 1), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `interior light on writes fixed fid and reads cabin state back`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1330643002 i32 2"
        val read = "service call autoservice 5 i32 1023 i32 1121976365"
        val client = newClient(FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000002   '........')",
        )))
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.INTERIOR_LIGHT_ON)

        assertEquals(AutoserviceActuationResult(true, true, 2), result)
    }

    @Test
    fun `interior light state read refused is reported as unavailable read back`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1330643002 i32 1"
        val read = "service call autoservice 5 i32 1023 i32 1121976365"
        val client = newClient(FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(ffffd8e5    '........')",
        )))
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.INTERIOR_LIGHT_OFF)

        assertEquals(AutoserviceActuationResult(true, null), result)
    }

    @Test
    fun `interior light door mode candidate writes fixed fid and reads back`() = runTest {
        val write = "service call autoservice 6 i32 1023 i32 1330643000 i32 1"
        val read = "service call autoservice 5 i32 1023 i32 1121976363"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000001   '........')",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.INTERIOR_LIGHT_DOOR_1)

        assertEquals(AutoserviceActuationResult(true, true, 1), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `left middle inside light candidate writes light device fid and reads back`() = runTest {
        val write = "service call autoservice 6 i32 1004 i32 1082130450 i32 1"
        val read = "service call autoservice 5 i32 1004 i32 1005584392"
        val fake = FakeProtocol(execResponses = mapOf(
            write to "Result: Parcel(00000001)",
            read to "Result: Parcel(00000000 00000001   '........')",
        ))
        val client = newClient(fake)
        client.connect()

        val result = client.executeAutoserviceActuation(AutoserviceActuation.LEFT_MIDDLE_INSIDE_LIGHT_ON)

        assertEquals(AutoserviceActuationResult(true, true, 1), result)
        assertEquals(listOf(write, read), fake.execCalls)
    }

    @Test
    fun `system log clear and capture use fixed shell pipelines`() = runTest {
        val fake = FakeProtocol(execHandler = { cmd ->
            when {
                cmd == "logcat -b all -c" -> ""
                cmd.startsWith("logcat -d -b all -v time | grep -iE") ->
                    "12-25 09:00:00.000 D/BYDAutoSettingDevice: set featureID is 0x4f50003a value = 2"
                else -> null
            }
        })
        val client = newClient(fake)
        client.connect()

        assertTrue(client.clearSystemLogBuffers())
        val captured = client.captureBydSystemLog()

        assertEquals(
            "12-25 09:00:00.000 D/BYDAutoSettingDevice: set featureID is 0x4f50003a value = 2",
            captured,
        )
        assertEquals(2, fake.execCalls.size)
        assertEquals("logcat -b all -c", fake.execCalls[0])
        assertTrue(fake.execCalls[1].startsWith("logcat -d -b all -v time | grep -iE"))
    }

    @Test
    fun `exec disconnected returns null`() = runTest {
        val client = newClient(FakeProtocol(connectResult = false))
        // Note: not calling connect() — protocol field stays null.
        val result = client.exec("service call autoservice 5 i32 1014 i32 1145045032")
        assertNull(result)
    }

    @Test
    fun `connect protocol returns true returns success`() = runTest {
        val fake = FakeProtocol(connectResult = true)
        val client = newClient(fake)

        val result = client.connect()

        assertTrue(result.isSuccess)
        assertEquals(1, fake.connectCalls)
    }

    @Test
    fun `connect protocol returns false returns failure`() = runTest {
        val fake = FakeProtocol(connectResult = false)
        val client = newClient(fake)

        val result = client.connect()

        assertTrue(result.isFailure)
        assertNotNull(result.exceptionOrNull())
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `connect protocol throws returns failure does not crash`() = runTest {
        val fake = FakeProtocol(connectThrows = RuntimeException("kaboom"))
        val client = newClient(fake)

        val result = client.connect()

        assertTrue(result.isFailure)
        assertEquals("kaboom", result.exceptionOrNull()?.message)
    }

    @Test
    fun `shutdown idempotent does not crash when never connected`() = runTest {
        val client = newClient(FakeProtocol())
        // Never connected.
        client.shutdown()
        client.shutdown()
        // No exception → ok.
    }

    @Test
    fun `shutdown after connect disconnects protocol`() = runTest {
        val fake = FakeProtocol(connectResult = true)
        val client = newClient(fake)

        client.connect()
        client.shutdown()

        assertEquals(1, fake.disconnectCalls)
    }

    @Test
    fun `watchdog health is true only when shell prints ok`() = runTest {
        val fake = FakeProtocol(
            connectResult = true,
            execHandler = { cmd ->
                if (cmd.contains("voltflow_cmd_watchdog.pid")) "ok\n" else null
            }
        )
        val client = newClient(fake)

        client.connect()
        val healthy = client.isCommandDaemonWatchdogRunning()

        assertTrue(healthy)
        assertTrue(fake.execCalls.single().contains("start_voltflow_cmd.sh"))
    }

    @Test
    fun `watchdog health is false when lock is stale`() = runTest {
        val fake = FakeProtocol(
            connectResult = true,
            execHandler = { cmd ->
                if (cmd.contains("voltflow_cmd_watchdog.pid")) "" else null
            }
        )
        val client = newClient(fake)

        client.connect()
        val healthy = client.isCommandDaemonWatchdogRunning()

        assertEquals(false, healthy)
    }

    @Test
    fun `explicit disable creates sentinel before terminating daemon and watchdog`() = runTest {
        val fake = FakeProtocol(connectResult = true, execHandler = { "voltflow_cmd_control_ok\n" })
        val client = newClient(fake)

        assertTrue(client.setCommandDaemonEnabled(false))

        val command = fake.execCalls.single()
        assertTrue(command.contains("touch /data/local/tmp/voltflow_cmd_daemon.disabled"))
        assertTrue(command.indexOf("touch /data/local/tmp/voltflow_cmd_daemon.disabled") < command.indexOf("pidof voltflow_cmd_daemon"))
        assertTrue(command.contains("cat /data/local/tmp/voltflow_cmd_watchdog.pid"))
        assertEquals(false, command.contains("pkill -f"))
    }

    @Test
    fun `explicit enable only clears the daemon disabled sentinel`() = runTest {
        val fake = FakeProtocol(connectResult = true, execHandler = { "voltflow_cmd_control_ok\n" })
        val client = newClient(fake)

        assertTrue(client.setCommandDaemonEnabled(true))

        val command = fake.execCalls.single()
        assertTrue(command.contains("rm -f /data/local/tmp/voltflow_cmd_daemon.disabled"))
        assertEquals(false, command.contains("pkill"))
    }
}
