package com.bydmate.app.ui.widget

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Snapshot of the quick-controls panel layout and content configured in Settings. */
data class WidgetPanelConfig(
    val scale: Float = 1.0f,
    val gridColumns: Int = WidgetPreferences.DEFAULT_GRID_COLUMNS,
    val buttonScale: Float = 1.0f,
    val iconScale: Float = 1.0f,
    val autoHideEnabled: Boolean = true,
    val closeOnConfirmedAction: Boolean = false,
    val autoHideSeconds: Int = WidgetPreferences.PANEL_AUTO_HIDE_SECONDS_DEFAULT,
    val controls: List<WidgetQuickControl> = WidgetQuickControl.defaultOrder,
    val standaloneEnabled: Boolean = false,
)

/**
 * Thin wrapper around the "bydmate_widget" SharedPreferences file.
 * Keeps the keys in one place and exposes a Flow so Settings UI can react
 * live to the drag-to-trash gesture flipping `enabled` off.
 */
class WidgetPreferences(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, false)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun getX(): Int = prefs.getInt(KEY_X, 0)
    fun getY(): Int = prefs.getInt(KEY_Y, 0)

    fun savePosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_X, x).putInt(KEY_Y, y).apply()
    }

    fun resetPosition() {
        prefs.edit().remove(KEY_X).remove(KEY_Y).apply()
    }

    fun enabledFlow(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == KEY_ENABLED) {
                trySend(isEnabled())
            }
        }
        trySend(isEnabled())
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun getAlpha(): Float = prefs.getFloat(KEY_ALPHA, 1.0f)

    fun setAlpha(alpha: Float) {
        val clamped = alpha.coerceIn(0.3f, 1.0f)
        prefs.edit().putFloat(KEY_ALPHA, clamped).apply()
    }

    fun alphaFlow(): Flow<Float> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == KEY_ALPHA) trySend(getAlpha())
        }
        trySend(getAlpha())
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /** Compact floating widget scale (independent from the quick panel scale). */
    fun getScale(): Float = prefs.getFloat(KEY_SCALE, 1.0f)

    fun setScale(scale: Float) {
        val clamped = scale.coerceIn(SCALE_MIN, SCALE_MAX)
        prefs.edit().putFloat(KEY_SCALE, clamped).apply()
    }

    fun scaleFlow(): Flow<Float> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == KEY_SCALE) trySend(getScale())
        }
        trySend(getScale())
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /**
     * Transient flag: when true, widget stays hidden until user opens MainActivity.
     * Triggered by long-press on the widget. Cleared in onActivityResumed.
     */
    fun isHiddenUntilAppLaunch(): Boolean = prefs.getBoolean(KEY_HIDDEN_UNTIL_LAUNCH, false)

    fun setHiddenUntilAppLaunch(hidden: Boolean) {
        prefs.edit().putBoolean(KEY_HIDDEN_UNTIL_LAUNCH, hidden).apply()
    }

    /**
     * When true, a short tap on the LEFT third of the widget launches Yandex
     * Navigator (if installed); the rest opens BYDMate. When false (default),
     * a tap anywhere on the widget opens BYDMate — the historical behaviour.
     */
    fun isLeftTapNavigatorEnabled(): Boolean =
        prefs.getBoolean(KEY_LEFT_TAP_NAVIGATOR, false)

    fun setLeftTapNavigatorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LEFT_TAP_NAVIGATOR, enabled).apply()
    }

    /**
     * Explicit opt-in for the quick-controls drawer. Off keeps the historical short-tap
     * behaviour (open BYDMate, or Navigator when that optional preference is enabled).
     */
    fun isQuickControlsEnabled(): Boolean = prefs.getBoolean(KEY_QUICK_CONTROLS_ENABLED, false)

    fun setQuickControlsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QUICK_CONTROLS_ENABLED, enabled).apply()
    }

    fun leftTapNavigatorFlow(): Flow<Boolean> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey == KEY_LEFT_TAP_NAVIGATOR) trySend(isLeftTapNavigatorEnabled())
        }
        trySend(isLeftTapNavigatorEnabled())
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    // --- Quick panel (popup + standalone) configuration ---

    fun getPanelScale(): Float =
        prefs.getFloat(KEY_PANEL_SCALE, 1.0f).coerceIn(PANEL_SCALE_MIN, PANEL_SCALE_MAX)

    fun setPanelScale(scale: Float) {
        prefs.edit().putFloat(KEY_PANEL_SCALE, scale.coerceIn(PANEL_SCALE_MIN, PANEL_SCALE_MAX)).apply()
    }

    fun getPanelGridColumns(): Int =
        prefs.getInt(KEY_PANEL_GRID_COLUMNS, DEFAULT_GRID_COLUMNS)
            .coerceIn(PANEL_GRID_COLUMNS_MIN, PANEL_GRID_COLUMNS_MAX)

    fun setPanelGridColumns(columns: Int) {
        prefs.edit().putInt(
            KEY_PANEL_GRID_COLUMNS,
            columns.coerceIn(PANEL_GRID_COLUMNS_MIN, PANEL_GRID_COLUMNS_MAX),
        ).apply()
    }

    fun getPanelButtonScale(): Float =
        prefs.getFloat(KEY_PANEL_BUTTON_SCALE, 1.0f)
            .coerceIn(PANEL_BUTTON_SCALE_MIN, PANEL_BUTTON_SCALE_MAX)

    fun setPanelButtonScale(scale: Float) {
        prefs.edit().putFloat(
            KEY_PANEL_BUTTON_SCALE,
            scale.coerceIn(PANEL_BUTTON_SCALE_MIN, PANEL_BUTTON_SCALE_MAX),
        ).apply()
    }

    /** Separate multiplier for quick-panel tile icons (on top of buttonScale). */
    fun getPanelIconScale(): Float =
        prefs.getFloat(KEY_PANEL_ICON_SCALE, 1.0f)
            .coerceIn(PANEL_ICON_SCALE_MIN, PANEL_ICON_SCALE_MAX)

    fun setPanelIconScale(scale: Float) {
        prefs.edit().putFloat(
            KEY_PANEL_ICON_SCALE,
            scale.coerceIn(PANEL_ICON_SCALE_MIN, PANEL_ICON_SCALE_MAX),
        ).apply()
    }

    fun isPanelAutoHideEnabled(): Boolean =
        prefs.getBoolean(KEY_PANEL_AUTO_HIDE_ENABLED, true)

    fun setPanelAutoHideEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PANEL_AUTO_HIDE_ENABLED, enabled).apply()
    }

    fun isPanelCloseOnConfirmedAction(): Boolean = prefs.getBoolean(KEY_PANEL_CLOSE_ON_CONFIRMED_ACTION, false)

    fun setPanelCloseOnConfirmedAction(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PANEL_CLOSE_ON_CONFIRMED_ACTION, enabled).apply()
    }

    fun getPanelAutoHideSeconds(): Int =
        prefs.getInt(KEY_PANEL_AUTO_HIDE_SECONDS, PANEL_AUTO_HIDE_SECONDS_DEFAULT)
            .coerceIn(PANEL_AUTO_HIDE_SECONDS_MIN, PANEL_AUTO_HIDE_SECONDS_MAX)

    fun setPanelAutoHideSeconds(seconds: Int) {
        prefs.edit().putInt(
            KEY_PANEL_AUTO_HIDE_SECONDS,
            seconds.coerceIn(PANEL_AUTO_HIDE_SECONDS_MIN, PANEL_AUTO_HIDE_SECONDS_MAX),
        ).apply()
    }

    /**
     * Ordered list of tiles shown in the quick panel. `null` storage key means the default
     * order of all controls; an explicitly empty string means "no controls selected".
     *
     * One-time migration: a custom order saved before the DRL tile existed gets DRL inserted
     * once (before brightness, or appended), so existing users actually see the restored
     * button. Once the marker is written, explicitly removing DRL in Settings sticks.
     */
    fun getPanelControls(): List<WidgetQuickControl> {
        val raw = prefs.getString(KEY_PANEL_CONTROLS, null) ?: return WidgetQuickControl.defaultOrder
        val parsed = parsePanelControls(raw)
        if (prefs.getBoolean(KEY_PANEL_DRL_MIGRATED, false)) return parsed
        val migrated = if (parsed.isEmpty() || WidgetQuickControl.DRL in parsed) {
            parsed
        } else {
            val list = parsed.toMutableList()
            val brightnessIndex = list.indexOf(WidgetQuickControl.BRIGHTNESS)
            if (brightnessIndex >= 0) list.add(brightnessIndex, WidgetQuickControl.DRL) else list.add(WidgetQuickControl.DRL)
            list
        }
        prefs.edit()
            .putBoolean(KEY_PANEL_DRL_MIGRATED, true)
            .putString(KEY_PANEL_CONTROLS, migrated.joinToString(",") { it.name })
            .apply()
        return migrated
    }

    fun setPanelControls(controls: List<WidgetQuickControl>) {
        val sanitized = controls.distinct()
        val raw = sanitized.joinToString(",") { it.name }
        prefs.edit()
            .putString(KEY_PANEL_CONTROLS, raw)
            .putBoolean(KEY_PANEL_DRL_MIGRATED, true)
            .apply()
    }

    fun isStandalonePanelEnabled(): Boolean =
        prefs.getBoolean(KEY_STANDALONE_PANEL_ENABLED, false)

    fun setStandalonePanelEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STANDALONE_PANEL_ENABLED, enabled).apply()
    }

    fun getPanelX(): Int = prefs.getInt(KEY_PANEL_X, 0)
    fun getPanelY(): Int = prefs.getInt(KEY_PANEL_Y, 0)

    fun savePanelPosition(x: Int, y: Int) {
        prefs.edit().putInt(KEY_PANEL_X, x).putInt(KEY_PANEL_Y, y).apply()
    }

    // --- Auto-off deadlines (epoch millis) for seat heat, rear defrost, recirculation ---

    fun getTimerDeadline(control: WidgetQuickControl): Long =
        prefs.getLong(timerKey(control), 0L)

    fun setTimerDeadline(control: WidgetQuickControl, deadlineMs: Long) {
        prefs.edit().putLong(timerKey(control), deadlineMs).apply()
    }

    fun clearTimerDeadline(control: WidgetQuickControl) {
        prefs.edit().remove(timerKey(control)).apply()
    }

    fun timerDeadlines(): Map<WidgetQuickControl, Long> =
        WidgetQuickControl.values().mapNotNull { c ->
            val deadline = getTimerDeadline(c)
            if (deadline > 0L) c to deadline else null
        }.toMap()

    fun getPanelConfig(): WidgetPanelConfig = WidgetPanelConfig(
        scale = getPanelScale(),
        gridColumns = getPanelGridColumns(),
        buttonScale = getPanelButtonScale(),
        iconScale = getPanelIconScale(),
        autoHideEnabled = isPanelAutoHideEnabled(),
        closeOnConfirmedAction = isPanelCloseOnConfirmedAction(),
        autoHideSeconds = getPanelAutoHideSeconds(),
        controls = getPanelControls(),
        standaloneEnabled = isStandalonePanelEnabled(),
    )

    fun panelConfigFlow(): Flow<WidgetPanelConfig> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changedKey ->
            if (changedKey in PANEL_KEYS) trySend(getPanelConfig())
        }
        trySend(getPanelConfig())
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    companion object {
        const val PREFS_NAME = "bydmate_widget"
        const val KEY_ENABLED = "floating_widget_enabled"
        const val KEY_X = "widget_x"
        const val KEY_Y = "widget_y"
        const val KEY_ALPHA = "widget_alpha"
        const val KEY_SCALE = "widget_scale"
        const val KEY_HIDDEN_UNTIL_LAUNCH = "widget_hidden_until_launch"
        const val KEY_LEFT_TAP_NAVIGATOR = "widget_left_tap_navigator"
        const val KEY_QUICK_CONTROLS_ENABLED = "widget_quick_controls_enabled"
        const val KEY_PANEL_SCALE = "widget_panel_scale"
        const val KEY_PANEL_GRID_COLUMNS = "widget_panel_grid_columns"
        const val KEY_PANEL_BUTTON_SCALE = "widget_panel_button_scale"
        const val KEY_PANEL_ICON_SCALE = "widget_panel_icon_scale"
        const val KEY_PANEL_AUTO_HIDE_ENABLED = "widget_panel_auto_hide_enabled"
        const val KEY_PANEL_CLOSE_ON_CONFIRMED_ACTION = "widget_panel_close_on_confirmed_action"
        const val KEY_PANEL_AUTO_HIDE_SECONDS = "widget_panel_auto_hide_seconds"
        const val KEY_PANEL_CONTROLS = "widget_panel_controls"
        const val KEY_PANEL_DRL_MIGRATED = "widget_panel_drl_migrated"
        const val KEY_STANDALONE_PANEL_ENABLED = "widget_standalone_panel_enabled"
        const val KEY_PANEL_X = "widget_panel_x"
        const val KEY_PANEL_Y = "widget_panel_y"
        const val KEY_TIMER_DEADLINE_PREFIX = "widget_timer_deadline_"

        internal fun timerKey(control: WidgetQuickControl): String =
            KEY_TIMER_DEADLINE_PREFIX + control.name

        const val SCALE_MIN = 0.7f
        const val SCALE_MAX = 2.0f

        const val PANEL_SCALE_MIN = 0.6f
        const val PANEL_SCALE_MAX = 1.6f
        const val PANEL_GRID_COLUMNS_MIN = 2
        const val PANEL_GRID_COLUMNS_MAX = 4
        const val DEFAULT_GRID_COLUMNS = 4
        const val PANEL_BUTTON_SCALE_MIN = 0.8f
        const val PANEL_BUTTON_SCALE_MAX = 1.4f
        const val PANEL_ICON_SCALE_MIN = 0.4f
        const val PANEL_ICON_SCALE_MAX = 1.5f
        const val PANEL_AUTO_HIDE_SECONDS_MIN = 2
        const val PANEL_AUTO_HIDE_SECONDS_MAX = 30
        const val PANEL_AUTO_HIDE_SECONDS_DEFAULT = 4

        private val PANEL_KEYS = setOf(
            KEY_PANEL_SCALE,
            KEY_PANEL_GRID_COLUMNS,
            KEY_PANEL_BUTTON_SCALE,
            KEY_PANEL_ICON_SCALE,
            KEY_PANEL_AUTO_HIDE_ENABLED,
            KEY_PANEL_CLOSE_ON_CONFIRMED_ACTION,
            KEY_PANEL_AUTO_HIDE_SECONDS,
            KEY_PANEL_CONTROLS,
            KEY_STANDALONE_PANEL_ENABLED,
        )

        /**
         * Unknown/removed control ids are dropped; duplicates collapse to first occurrence.
         * Legacy combined ids expand in place: `SEAT_HEAT` (one tile through 0.6.7) becomes
         * driver+passenger heat, and `SEAT_VENT` becomes driver+passenger ventilation.
         */
        internal fun parsePanelControls(raw: String): List<WidgetQuickControl> {
            if (raw.isBlank()) return emptyList()
            return raw.split(',').flatMap { id ->
                when (val name = id.trim()) {
                    "SEAT_HEAT" -> listOf(
                        WidgetQuickControl.DRIVER_SEAT_HEAT,
                        WidgetQuickControl.PASSENGER_SEAT_HEAT,
                    )
                    "SEAT_VENT" -> listOf(
                        WidgetQuickControl.DRIVER_SEAT_VENT,
                        WidgetQuickControl.PASSENGER_SEAT_VENT,
                    )
                    else -> listOfNotNull(
                        WidgetQuickControl.values().firstOrNull { it.name == name }
                    )
                }
            }.distinct()
        }
    }
}
