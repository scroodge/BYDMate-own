package com.bydmate.app.ui.widget

import android.content.Context
import android.util.Log
import android.widget.Toast
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Auto-off minutes requested for the quick-panel controls:
 * seat heating 15 min (each front seat independently), rear window defrost 10 min,
 * cabin recirculation 3 min. Other controls have no timer.
 */
internal fun autoOffMinutes(control: WidgetQuickControl): Int? = when (control) {
    WidgetQuickControl.DRIVER_SEAT_HEAT,
    WidgetQuickControl.PASSENGER_SEAT_HEAT,
    -> 15
    WidgetQuickControl.REAR_DEFROST -> 10
    WidgetQuickControl.RECIRCULATION -> 3
    else -> null
}

/**
 * Process-wide auto-off scheduler for widget controls. Independent from the overlay
 * lifecycle: closing/focusing the app or detaching the widget must not cancel a 15-minute
 * seat-heat timer. Deadlines are persisted as epoch millis in `bydmate_widget.xml` and
 * restored when the process starts; a timer that expired during a restart is fired
 * immediately.
 */
object WidgetAutoOffTimers {
    private const val TAG = "WidgetAutoOffTimers"
    private const val RETRY_DELAY_MS = 15_000L
    private const val MAX_ATTEMPTS = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jobs = mutableMapOf<WidgetQuickControl, Job>()
    data class Event(val control: WidgetQuickControl, val verified: Boolean)
    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
    val events: SharedFlow<Event> = _events

    @Volatile private var appContext: Context? = null
    private var initialized = false

    @Synchronized
    fun initialize(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (initialized) return
        initialized = true
        WidgetPreferences(app).timerDeadlines().forEach { (control, deadline) ->
            startCountdown(app, control, deadline)
        }
    }

    @Synchronized
    fun schedule(context: Context, control: WidgetQuickControl) {
        val minutes = autoOffMinutes(control) ?: return
        val app = context.applicationContext
        initialize(app)
        val deadline = System.currentTimeMillis() + minutes * 60_000L
        WidgetPreferences(app).setTimerDeadline(control, deadline)
        startCountdown(app, control, deadline)
    }

    @Synchronized
    fun cancel(context: Context, control: WidgetQuickControl) {
        if (autoOffMinutes(control) == null) return
        val app = context.applicationContext
        WidgetPreferences(app).clearTimerDeadline(control)
        jobs.remove(control)?.cancel()
    }

    private fun startCountdown(context: Context, control: WidgetQuickControl, deadline: Long) {
        jobs.remove(control)?.cancel()
        jobs[control] = scope.launch {
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) break
                delay(remaining)
            }
            fire(context, control)
        }
    }

    private suspend fun fire(context: Context, control: WidgetQuickControl) {
        val executor = try {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                WidgetQuickCommandEntryPoint::class.java,
            ).widgetQuickCommandExecutor()
        } catch (e: Exception) {
            Log.w(TAG, "executor unavailable: ${e.message}")
            return
        }
        var result: WidgetQuickCommandExecutor.Result = WidgetQuickCommandExecutor.Result.Failed
        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            attempt++
            result = try {
                executor.set(control, level = 0)
            } catch (e: Exception) {
                Log.w(TAG, "auto-off ${control.name} attempt $attempt failed: ${e.message}")
                WidgetQuickCommandExecutor.Result.Failed
            }
            if (result is WidgetQuickCommandExecutor.Result.Sent) break
            if (attempt < MAX_ATTEMPTS) delay(RETRY_DELAY_MS)
        }

        val prefs = WidgetPreferences(context.applicationContext)
        prefs.clearTimerDeadline(control)
        jobs.remove(control)

        val minutes = autoOffMinutes(control) ?: 0
        if (result is WidgetQuickCommandExecutor.Result.Sent) {
            if (result.confirmedChange()) WidgetBeep.play()
            _events.tryEmit(Event(control, result.verified))
            val suffix = if (control == WidgetQuickControl.RECIRCULATION) {
                "переключено на наружный воздух"
            } else {
                "выключено"
            }
            toast(context, if (result.verified) "Таймер $minutes мин: ${autoOffName(control)} — $suffix"
                else "Таймер $minutes мин: команда отправлена, состояние не подтверждено")
        } else {
            val reason = (result as? WidgetQuickCommandExecutor.Result.Rejected)?.reason
                ?.let { " ($it)" } ?: ""
            toast(context, "Таймер $minutes мин: не удалось выключить ${autoOffName(control)}$reason")
        }
    }

    private fun autoOffName(control: WidgetQuickControl): String = when (control) {
        WidgetQuickControl.DRIVER_SEAT_HEAT -> "подогрев водителя"
        WidgetQuickControl.PASSENGER_SEAT_HEAT -> "подогрев пассажира"
        WidgetQuickControl.REAR_DEFROST -> "обогрев заднего стекла"
        WidgetQuickControl.RECIRCULATION -> "рециркуляция"
        else -> control.label().lowercase()
    }

    private fun toast(context: Context, message: String) {
        try {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
        }
    }
}
