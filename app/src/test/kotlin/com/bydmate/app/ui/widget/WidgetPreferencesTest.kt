package com.bydmate.app.ui.widget

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WidgetPreferencesTest {

    private lateinit var store: MutableMap<String, Any?>
    private lateinit var prefs: WidgetPreferences

    @Before
    fun setUp() {
        store = mutableMapOf()
        prefs = WidgetPreferences(fakeSharedPrefs(store))
    }

    @Test
    fun `close after confirmed action is opt in independent of auto hide`() {
        assertFalse(prefs.isPanelCloseOnConfirmedAction())
        prefs.setPanelAutoHideEnabled(false)
        prefs.setPanelCloseOnConfirmedAction(true)
        assertTrue(prefs.isPanelCloseOnConfirmedAction())
        assertFalse(prefs.isPanelAutoHideEnabled())
        assertTrue(prefs.getPanelConfig().closeOnConfirmedAction)
    }

    @Test
    fun `enabled defaults to false`() {
        assertFalse(prefs.isEnabled())
    }

    @Test
    fun `setEnabled true stores true`() {
        prefs.setEnabled(true)
        assertTrue(prefs.isEnabled())
    }

    @Test
    fun `setEnabled toggles and can be read back`() {
        prefs.setEnabled(true)
        prefs.setEnabled(false)
        assertFalse(prefs.isEnabled())
    }

    @Test
    fun `quick controls default to disabled and persist when enabled`() {
        assertFalse(prefs.isQuickControlsEnabled())
        prefs.setQuickControlsEnabled(true)
        assertTrue(prefs.isQuickControlsEnabled())
    }

    @Test
    fun `position defaults are 0 0 when unset`() {
        assertEquals(0, prefs.getX())
        assertEquals(0, prefs.getY())
    }

    @Test
    fun `savePosition stores both coordinates`() {
        prefs.savePosition(100, 250)
        assertEquals(100, prefs.getX())
        assertEquals(250, prefs.getY())
    }

    @Test
    fun `savePosition overwrites previous values`() {
        prefs.savePosition(10, 20)
        prefs.savePosition(300, 400)
        assertEquals(300, prefs.getX())
        assertEquals(400, prefs.getY())
    }

    @Test
    fun `resetPosition clears to zero`() {
        prefs.savePosition(100, 200)
        prefs.resetPosition()
        assertEquals(0, prefs.getX())
        assertEquals(0, prefs.getY())
    }

    @Test fun `alpha defaults to 1 0`() {
        assertEquals(1.0f, prefs.getAlpha(), 0.001f)
    }

    @Test fun `setAlpha clamps to 0 3 minimum`() {
        prefs.setAlpha(0.1f)
        assertEquals(0.3f, prefs.getAlpha(), 0.001f)
    }

    @Test fun `setAlpha clamps to 1 0 maximum`() {
        prefs.setAlpha(1.5f)
        assertEquals(1.0f, prefs.getAlpha(), 0.001f)
    }

    @Test fun `setAlpha stores mid-range value as-is`() {
        prefs.setAlpha(0.65f)
        assertEquals(0.65f, prefs.getAlpha(), 0.001f)
    }

    @Test fun `hiddenUntilAppLaunch defaults to false`() {
        assertFalse(prefs.isHiddenUntilAppLaunch())
    }

    @Test fun `setHiddenUntilAppLaunch true is persisted`() {
        prefs.setHiddenUntilAppLaunch(true)
        assertTrue(prefs.isHiddenUntilAppLaunch())
    }

    @Test fun `setHiddenUntilAppLaunch toggles back to false`() {
        prefs.setHiddenUntilAppLaunch(true)
        prefs.setHiddenUntilAppLaunch(false)
        assertFalse(prefs.isHiddenUntilAppLaunch())
    }

    // --- Quick panel configuration (v0.7) ---

    @Test fun `panel scale defaults to 1 and clamps to range`() {
        assertEquals(1.0f, prefs.getPanelScale(), 0.001f)
        prefs.setPanelScale(9f)
        assertEquals(com.bydmate.app.ui.widget.WidgetPreferences.PANEL_SCALE_MAX, prefs.getPanelScale(), 0.001f)
        prefs.setPanelScale(0.1f)
        assertEquals(com.bydmate.app.ui.widget.WidgetPreferences.PANEL_SCALE_MIN, prefs.getPanelScale(), 0.001f)
    }

    @Test fun `panel grid columns default to 4 and clamp to 2 through 4`() {
        assertEquals(4, prefs.getPanelGridColumns())
        prefs.setPanelGridColumns(1)
        assertEquals(2, prefs.getPanelGridColumns())
        prefs.setPanelGridColumns(9)
        assertEquals(4, prefs.getPanelGridColumns())
        prefs.setPanelGridColumns(3)
        assertEquals(3, prefs.getPanelGridColumns())
    }

    @Test fun `panel button scale clamps to range`() {
        assertEquals(1.0f, prefs.getPanelButtonScale(), 0.001f)
        prefs.setPanelButtonScale(5f)
        assertEquals(com.bydmate.app.ui.widget.WidgetPreferences.PANEL_BUTTON_SCALE_MAX, prefs.getPanelButtonScale(), 0.001f)
        prefs.setPanelButtonScale(0.1f)
        assertEquals(com.bydmate.app.ui.widget.WidgetPreferences.PANEL_BUTTON_SCALE_MIN, prefs.getPanelButtonScale(), 0.001f)
    }

    @Test fun `panel icon scale defaults to 1 and clamps to 40 through 150 percent`() {
        assertEquals(1.0f, prefs.getPanelIconScale(), 0.001f)
        prefs.setPanelIconScale(0.1f)
        assertEquals(
            com.bydmate.app.ui.widget.WidgetPreferences.PANEL_ICON_SCALE_MIN,
            prefs.getPanelIconScale(),
            0.001f,
        )
        prefs.setPanelIconScale(5f)
        assertEquals(
            com.bydmate.app.ui.widget.WidgetPreferences.PANEL_ICON_SCALE_MAX,
            prefs.getPanelIconScale(),
            0.001f,
        )
        prefs.setPanelIconScale(0.6f)
        assertEquals(0.6f, prefs.getPanelConfig().iconScale, 0.001f)
    }

    @Test fun `timer deadlines persist per control and are cleared`() {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(fakeSharedPrefs(store))
        assertTrue(prefs.timerDeadlines().isEmpty())
        prefs.setTimerDeadline(WidgetQuickControl.DRIVER_SEAT_HEAT, 1_000_000L)
        prefs.setTimerDeadline(WidgetQuickControl.RECIRCULATION, 2_000_000L)
        assertEquals(1_000_000L, prefs.getTimerDeadline(WidgetQuickControl.DRIVER_SEAT_HEAT))
        assertEquals(
            mapOf(
                WidgetQuickControl.DRIVER_SEAT_HEAT to 1_000_000L,
                WidgetQuickControl.RECIRCULATION to 2_000_000L,
            ),
            prefs.timerDeadlines(),
        )
        prefs.clearTimerDeadline(WidgetQuickControl.DRIVER_SEAT_HEAT)
        assertEquals(0L, prefs.getTimerDeadline(WidgetQuickControl.DRIVER_SEAT_HEAT))
        assertEquals(
            mapOf(WidgetQuickControl.RECIRCULATION to 2_000_000L),
            prefs.timerDeadlines(),
        )
    }

    @Test fun `panel auto-hide is enabled by default and persists when toggled`() {
        assertTrue(prefs.isPanelAutoHideEnabled())
        prefs.setPanelAutoHideEnabled(false)
        assertFalse(prefs.isPanelAutoHideEnabled())
        assertFalse(prefs.getPanelConfig().autoHideEnabled)
        prefs.setPanelAutoHideEnabled(true)
        assertTrue(prefs.isPanelAutoHideEnabled())
        assertTrue(prefs.getPanelConfig().autoHideEnabled)
    }

    @Test fun `panel auto-hide defaults to 4 seconds and clamps`() {
        assertEquals(4, prefs.getPanelAutoHideSeconds())
        prefs.setPanelAutoHideSeconds(1)
        assertEquals(2, prefs.getPanelAutoHideSeconds())
        prefs.setPanelAutoHideSeconds(99)
        assertEquals(30, prefs.getPanelAutoHideSeconds())
    }

    @Test fun `panel controls default to all 10 in declared order`() {
        assertEquals(WidgetQuickControl.defaultOrder, prefs.getPanelControls())
        assertEquals(10, prefs.getPanelControls().size)
        assertEquals(
            listOf(
                WidgetQuickControl.DRIVER_SEAT_HEAT,
                WidgetQuickControl.PASSENGER_SEAT_HEAT,
                WidgetQuickControl.DRIVER_SEAT_VENT,
                WidgetQuickControl.PASSENGER_SEAT_VENT,
                WidgetQuickControl.REAR_DEFROST,
                WidgetQuickControl.RECIRCULATION,
                WidgetQuickControl.AUTO_CLIMATE,
                WidgetQuickControl.WIPER_SERVICE,
                WidgetQuickControl.DRL,
                WidgetQuickControl.BRIGHTNESS,
            ),
            prefs.getPanelControls(),
        )
    }

    @Test fun `legacy custom order without DRL gets DRL added once before brightness`() {
        store["widget_panel_controls"] = "DRIVER_SEAT_HEAT,REAR_DEFROST,BRIGHTNESS"
        assertEquals(
            listOf(
                WidgetQuickControl.DRIVER_SEAT_HEAT,
                WidgetQuickControl.REAR_DEFROST,
                WidgetQuickControl.DRL,
                WidgetQuickControl.BRIGHTNESS,
            ),
            prefs.getPanelControls(),
        )
        // User can remove DRL afterwards and it must not be re-added.
        prefs.setPanelControls(listOf(WidgetQuickControl.DRIVER_SEAT_HEAT, WidgetQuickControl.BRIGHTNESS))
        assertEquals(
            listOf(WidgetQuickControl.DRIVER_SEAT_HEAT, WidgetQuickControl.BRIGHTNESS),
            prefs.getPanelControls(),
        )
    }

    @Test fun `panel controls persist custom order selection and empty list`() {
        val custom = listOf(
            WidgetQuickControl.BRIGHTNESS,
            WidgetQuickControl.DRIVER_SEAT_HEAT,
            WidgetQuickControl.PASSENGER_SEAT_HEAT,
            WidgetQuickControl.DRIVER_SEAT_VENT,
            WidgetQuickControl.PASSENGER_SEAT_VENT,
            WidgetQuickControl.WIPER_SERVICE,
        )
        prefs.setPanelControls(custom)
        assertEquals(custom, prefs.getPanelControls())

        prefs.setPanelControls(emptyList())
        assertEquals(emptyList<WidgetQuickControl>(), prefs.getPanelControls())
    }

    @Test fun `parsePanelControls drops unknown ids and duplicates`() {
        val raw = "DRIVER_SEAT_HEAT,UNKNOWN,BRIGHTNESS,DRIVER_SEAT_HEAT,REAR_DEFROST"
        assertEquals(
            listOf(
                WidgetQuickControl.DRIVER_SEAT_HEAT,
                WidgetQuickControl.BRIGHTNESS,
                WidgetQuickControl.REAR_DEFROST,
            ),
            WidgetPreferences.parsePanelControls(raw),
        )
    }

    @Test fun `parsePanelControls migrates legacy combined seat controls in place`() {
        val raw = "SEAT_VENT,SEAT_HEAT,BRIGHTNESS"
        assertEquals(
            listOf(
                WidgetQuickControl.DRIVER_SEAT_VENT,
                WidgetQuickControl.PASSENGER_SEAT_VENT,
                WidgetQuickControl.DRIVER_SEAT_HEAT,
                WidgetQuickControl.PASSENGER_SEAT_HEAT,
                WidgetQuickControl.BRIGHTNESS,
            ),
            WidgetPreferences.parsePanelControls(raw),
        )
    }

    @Test fun `standalone panel is off by default and persists`() {
        assertFalse(prefs.isStandalonePanelEnabled())
        prefs.setStandalonePanelEnabled(true)
        assertTrue(prefs.isStandalonePanelEnabled())
        assertEquals(true, prefs.getPanelConfig().standaloneEnabled)
    }

    @Test fun `panel position persists separately from widget position`() {
        prefs.savePosition(10, 20)
        prefs.savePanelPosition(300, 400)
        assertEquals(10, prefs.getX())
        assertEquals(20, prefs.getY())
        assertEquals(300, prefs.getPanelX())
        assertEquals(400, prefs.getPanelY())
    }

    // --- Minimal fake of SharedPreferences used by WidgetPreferences ---
    private fun fakeSharedPrefs(backing: MutableMap<String, Any?>): SharedPreferences {
        return object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = backing.toMutableMap()
            override fun getString(key: String, defValue: String?): String? = backing[key] as? String ?: defValue
            override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
                @Suppress("UNCHECKED_CAST") (backing[key] as? MutableSet<String>) ?: defValues
            override fun getInt(key: String, defValue: Int): Int = backing[key] as? Int ?: defValue
            override fun getLong(key: String, defValue: Long): Long = backing[key] as? Long ?: defValue
            override fun getFloat(key: String, defValue: Float): Float = backing[key] as? Float ?: defValue
            override fun getBoolean(key: String, defValue: Boolean): Boolean = backing[key] as? Boolean ?: defValue
            override fun contains(key: String): Boolean = backing.containsKey(key)
            override fun edit(): SharedPreferences.Editor = FakeEditor(backing)
            override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
            override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        }
    }

    private class FakeEditor(
        private val backing: MutableMap<String, Any?>,
    ) : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clear = false
        override fun putString(key: String, value: String?): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor { pending[key] = values; return this }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending[key] = value; return this }
        override fun remove(key: String): SharedPreferences.Editor { removals.add(key); return this }
        override fun clear(): SharedPreferences.Editor { clear = true; return this }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            if (clear) backing.clear()
            removals.forEach { backing.remove(it) }
            pending.forEach { (k, v) -> backing[k] = v }
            pending.clear(); removals.clear(); clear = false
        }
    }
}
