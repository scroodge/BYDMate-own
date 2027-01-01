package com.bydmate.app.ui.widget

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.bydmate.app.MainActivity
import com.bydmate.app.data.cloud.CloudLinkEvents
import com.bydmate.app.data.cloud.CloudLinkStatus
import com.bydmate.app.domain.calculator.AiRangeMonitor
import com.bydmate.app.domain.calculator.AiRangeState
import com.bydmate.app.domain.calculator.Trend
import com.bydmate.app.domain.calculator.TripRegenMeter
import com.bydmate.app.service.TrackingService
import com.bydmate.app.ui.overlay.OverlayLifecycleOwner
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Singleton controller that owns the floating-widget + trash-zone + quick-panel overlay
 * lifecycle. Called from TrackingService when the preference + permission allow, and from
 * ActivityLifecycleCallbacks to show/hide across fore/background.
 */
object WidgetController {

    private const val TAG = "WidgetController"

    // Compact widget dimensions in dp — matches FloatingWidgetView layout
    private const val WIDGET_WIDTH_DP = 260
    private const val WIDGET_HEIGHT_DP = 108
    private const val DRAG_THRESHOLD_DP = 8
    private const val TWO_FINGER_SWIPE_THRESHOLD_DP = 32
    private const val TRASH_RADIUS_DP = 48
    private const val LONG_PRESS_MS = 1500L
    private const val YANDEX_NAVI_PACKAGE = "ru.yandex.yandexnavi"
    private const val LEFT_TAP_FRACTION = 1f / 3f
    private const val QUICK_PANEL_MARGIN_DP = 8
    private const val QUICK_PANEL_GAP_DP = 8

    @Volatile private var appForegrounded: Boolean = false
    @Volatile private var previewMode: Boolean = false

    private var wm: WindowManager? = null
    private var widgetView: ComposeView? = null
    private var widgetLifecycle: OverlayLifecycleOwner? = null
    private var widgetParams: WindowManager.LayoutParams? = null

    // Current widget bounds in px after scale; touch listener reads these
    // to clamp drag positions correctly when the user resized the widget.
    @Volatile private var currentWidgetWpx: Int = 0
    @Volatile private var currentWidgetHpx: Int = 0

    private var trashView: ComposeView? = null
    private var trashLifecycle: OverlayLifecycleOwner? = null

    // Popup below the telemetry widget. Separate overlay because the compact widget has a raw
    // View touch listener for drag/long-press/two-finger gestures that would consume Compose taps.
    private var quickControlsView: ComposeView? = null
    private var quickControlsLifecycle: OverlayLifecycleOwner? = null
    private var quickControlsParams: WindowManager.LayoutParams? = null
    private var quickControlsVisible = false
    private var autoHideJob: Job? = null

    // Standalone large panel placed directly on the home screen, independent from tap-to-open.
    private var standalonePanelView: ComposeView? = null
    private var standalonePanelLifecycle: OverlayLifecycleOwner? = null
    private var standalonePanelParams: WindowManager.LayoutParams? = null

    private var commandScope: CoroutineScope? = null
    private val commandGate = WidgetCommandGate()
    /** Toggle state per quick control; read directly from autoservice when the panel opens. */
    private val quickStates = mutableStateOf<Map<WidgetQuickControl, Int?>>(emptyMap())
    // Last requested (not observed) level is only a toggle fallback for controls without read-back.
    private val requestedLevels = mutableMapOf<WidgetQuickControl, Int>()

    private var dataScope: CoroutineScope? = null
    private var dataJob: Job? = null
    private var configJob: Job? = null
    private var prefsFlowsStarted = false
    private lateinit var prefsAlphaFlow: Flow<Float>
    private lateinit var prefsScaleFlow: Flow<Float>
    private lateinit var prefsPanelConfigFlow: Flow<WidgetPanelConfig>

    // Compose state for the widget data
    private var socState = mutableStateOf<Int?>(null)
    private var socPreciseState = mutableStateOf<Double?>(null)
    private var regenKwhState = mutableStateOf<Double?>(null)
    private var aiRangeState = mutableStateOf<Double?>(null)
    private var aiConsumptionState = mutableStateOf<Double?>(null)
    private var aiTrendState = mutableStateOf(Trend.NONE)
    private var outsideTempState = mutableStateOf<Int?>(null)
    private var cloudState = mutableStateOf(CloudLinkEvents())
    private var sessionStartedAtState = mutableStateOf<Long?>(null)
    private var tripDistanceKmState = mutableStateOf<Double?>(null)
    private var insideTempState = mutableStateOf<Int?>(null)
    private var batTempState = mutableStateOf<Int?>(null)
    private var voltsState = mutableStateOf<Double?>(null)
    private var alphaState = mutableStateOf(1.0f)
    private var scaleState = mutableStateOf(1.0f)
    private var panelConfigState = mutableStateOf(WidgetPanelConfig())
    private var trashActive = mutableStateOf(false)

    @Synchronized
    fun attach(context: Context) {
        if (appForegrounded && !previewMode) return
        val appCtx = context.applicationContext
        val prefs = WidgetPreferences(appCtx)
        val widgetAllowed = prefs.isEnabled() &&
            !(prefs.isHiddenUntilAppLaunch() && !previewMode)
        val standaloneAllowed = prefs.isStandalonePanelEnabled()
        if (!widgetAllowed && !standaloneAllowed) return

        val windowManager = wm ?: run {
            val manager = appCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm = manager
            manager
        }
        val metrics = appCtx.resources.displayMetrics

        if (commandScope == null) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            commandScope = scope
            scope.launch {
                WidgetAutoOffTimers.events.collect { event ->
                    requestedLevels[event.control] = 0
                    quickStates.value = quickStates.value + (event.control to if (event.verified) 0 else null)
                }
            }
        }
        if (!prefsFlowsStarted) {
            prefsFlowsStarted = true
            prefsAlphaFlow = prefs.alphaFlow()
            prefsScaleFlow = prefs.scaleFlow()
            prefsPanelConfigFlow = prefs.panelConfigFlow()
            alphaState.value = prefs.getAlpha()
            scaleState.value = prefs.getScale()
            panelConfigState.value = prefs.getPanelConfig()
        }
        if (widgetAllowed && widgetView == null) {
            attachCompactWidget(appCtx, prefs, metrics, windowManager)
        }
        if (standaloneAllowed && standalonePanelView == null) {
            attachStandalonePanel(appCtx, prefs, metrics, windowManager)
        }
        if (dataJob == null) startDataSubscription()
    }

    private fun attachCompactWidget(
        appCtx: Context,
        prefs: WidgetPreferences,
        metrics: DisplayMetrics,
        windowManager: WindowManager,
    ) {
        val initialScale = prefs.getScale()
        scaleState.value = initialScale
        val widgetWpx = (dp(appCtx, WIDGET_WIDTH_DP) * initialScale).toInt()
        val widgetHpx = (dp(appCtx, WIDGET_HEIGHT_DP) * initialScale).toInt()
        currentWidgetWpx = widgetWpx
        currentWidgetHpx = widgetHpx
        val (startX, startY) = resolveStartPosition(prefs, metrics, widgetWpx, widgetHpx)

        val params = overlayLayoutParams(widgetWpx, widgetHpx).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }
        val lifecycleOwner = OverlayLifecycleOwner().also { it.onCreate() }
        val compose = ComposeView(appCtx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                FloatingWidgetView(
                    soc = socState.value,
                    socPrecise = socPreciseState.value,
                    aiRangeKm = aiRangeState.value,
                    aiConsumption = aiConsumptionState.value,
                    aiTrend = aiTrendState.value,
                    sessionStartedAt = sessionStartedAtState.value,
                    tripDistanceKm = tripDistanceKmState.value,
                    regenKwh = regenKwhState.value,
                    insideTemp = insideTempState.value,
                    outsideTemp = outsideTempState.value,
                    batTemp = batTempState.value,
                    voltage12v = voltsState.value,
                    cloud = cloudState.value,
                    showCabinTemp = com.bydmate.app.util.HeadUnitModel.hasCabinTemp(),
                    alpha = alphaState.value,
                    scaleFactor = scaleState.value,
                )
            }
            setOnTouchListener(WidgetTouchListener(appCtx, prefs, metrics))
        }
        widgetLifecycle = lifecycleOwner
        widgetParams = params
        widgetView = compose
        try {
            windowManager.addView(compose, params)
        } catch (e: Exception) {
            Log.e(TAG, "addView failed: ${e.message}")
            widgetView = null
            widgetParams = null
            widgetLifecycle = null
            lifecycleOwner.onDestroy()
        }
    }

    private fun attachStandalonePanel(
        appCtx: Context,
        prefs: WidgetPreferences,
        metrics: DisplayMetrics,
        windowManager: WindowManager,
    ) {
        val config = panelConfigState.value
        val (width, height) = panelSizePx(appCtx, config, includeHeader = true)
        val (startX, startY) = resolveStandalonePanelPosition(prefs, metrics, width, height)
        val params = overlayLayoutParams(width, height).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }
        val lifecycleOwner = OverlayLifecycleOwner().also { it.onCreate() }
        val compose = ComposeView(appCtx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                WidgetQuickControlsView(
                    alpha = alphaState.value,
                    config = panelConfigState.value,
                    isStandalone = true,
                    commandPending = commandGate.pending,
                    states = quickStates.value,
                    onToggle = { toggleQuickControl(it, fromPopup = false) },
                    onDragHeader = ::dragStandalonePanel,
                    onDragEnd = ::saveStandalonePanelPosition,
                )
            }
        }
        standalonePanelLifecycle = lifecycleOwner
        standalonePanelParams = params
        standalonePanelView = compose
        try {
            windowManager.addView(compose, params)
            refreshQuickControlStates(appCtx)
        } catch (e: Exception) {
            Log.w(TAG, "addView standalone panel: ${e.message}")
            standalonePanelView = null
            standalonePanelParams = null
            standalonePanelLifecycle = null
            lifecycleOwner.onDestroy()
        }
    }

    @Synchronized
    fun setAppForegrounded(foreground: Boolean) {
        appForegrounded = foreground
        if (foreground && !previewMode) detach()
    }

    /**
     * Settings UI calls this while user drags the alpha or size slider so the
     * widget pops over Settings, letting the user see the change live. Set to
     * false on screen leave (DisposableEffect.onDispose) to restore normal
     * foreground-detach behavior.
     */
    @Synchronized
    fun setPreviewMode(context: Context, active: Boolean) {
        previewMode = active
        val appCtx = context.applicationContext
        val prefs = WidgetPreferences(appCtx)
        if (active) {
            val shouldShow = prefs.isEnabled() || prefs.isStandalonePanelEnabled()
            if (shouldShow && android.provider.Settings.canDrawOverlays(appCtx)) {
                attach(appCtx)
            } else if (!shouldShow) {
                detach()
            }
        } else if (appForegrounded) {
            detach()
        }
    }

    @Synchronized
    fun detach() {
        dataJob?.cancel()
        dataJob = null
        configJob?.cancel()
        configJob = null
        autoHideJob?.cancel()
        autoHideJob = null
        dataScope?.cancel()
        dataScope = null
        commandScope?.cancel()
        commandScope = null
        commandGate.cancelScope()

        hideTrashZone()
        hideQuickControls()

        widgetView?.let { v ->
            try {
                wm?.removeView(v)
            } catch (e: Exception) {
                Log.w(TAG, "removeView widget: ${e.message}")
            }
        }
        widgetLifecycle?.onDestroy()
        widgetView = null
        widgetLifecycle = null
        widgetParams = null

        detachStandalonePanel()

        wm = null
        prefsFlowsStarted = false
    }

    private fun detachStandalonePanel() {
        standalonePanelView?.let { v ->
            try {
                wm?.removeView(v)
            } catch (e: Exception) {
                Log.w(TAG, "removeView standalone panel: ${e.message}")
            }
        }
        standalonePanelLifecycle?.onDestroy()
        standalonePanelView = null
        standalonePanelLifecycle = null
        standalonePanelParams = null
    }

    private fun startDataSubscription() {
        val scope = CoroutineScope(Dispatchers.Main)
        dataScope = scope
        // Stock combine(...) is typed only up to 5 flows — bundle AI range +
        // alpha + scale + cameraActive + regen into one UiBundle so we stay under the limit.
        val uiFlow = combine(
            AiRangeMonitor.state,
            prefsAlphaFlow,
            prefsScaleFlow,
            TrackingService.cameraActive,
            TripRegenMeter.regenKwh,
        ) { c, a, s, cam, regen -> UiBundle(c, a, s, cam, regen) }
        dataJob = scope.launch {
            combine(
                // Follows the "SOC from the car" switch: the car's whole-% SOC replaces Di+'s.
                TrackingService.lastData.combine(TrackingService.carSoc) { d, car ->
                    if (d != null && car != null) d.copy(soc = car, socPrecise = null) else d
                },
                CloudLinkStatus.events,
                TrackingService.sessionStartedAt,
                TrackingService.tripDistanceKm,
                uiFlow,
            ) { data, cloud, sessionStart, tripDist, bundled ->
                WidgetSnapshot(
                    data = data,
                    cloud = cloud,
                    sessionStartedAt = sessionStart,
                    tripDistanceKm = tripDist,
                    ai = bundled.ai,
                    alpha = bundled.alpha,
                    scale = bundled.scale,
                    cameraActive = bundled.cameraActive,
                    regenKwh = bundled.regenKwh,
                )
            }.collect { snap ->
                socState.value = snap.data?.soc
                socPreciseState.value = snap.data?.socPrecise
                regenKwhState.value = snap.regenKwh
                aiRangeState.value = snap.ai.rangeKm
                aiConsumptionState.value = snap.ai.consumptionKwh100km
                aiTrendState.value = snap.ai.trend
                insideTempState.value = snap.data?.insideTemp
                outsideTempState.value = snap.data?.exteriorTemp
                cloudState.value = snap.cloud
                batTempState.value = snap.data?.avgBatTemp
                voltsState.value = snap.data?.voltage12v
                sessionStartedAtState.value = snap.sessionStartedAt
                tripDistanceKmState.value = snap.tripDistanceKm
                alphaState.value = snap.alpha

                if (scaleState.value != snap.scale) {
                    scaleState.value = snap.scale
                    applyScaleChange(snap.scale)
                }

                // Hide overlays while the BYD camera surface is up (rear, front
                // auto-pop, 360°, parking app — all map to com.byd.avc).
                val hideForCamera = snap.cameraActive
                widgetView?.visibility = if (hideForCamera) View.GONE else View.VISIBLE
                standalonePanelView?.visibility = if (hideForCamera) View.GONE else View.VISIBLE
                if (hideForCamera) hideTrashZone()
                if (hideForCamera) hideQuickControls()
            }
        }
        configJob = scope.launch {
            prefsPanelConfigFlow.collect { config -> onPanelConfigChanged(config) }
        }
    }

    private fun onPanelConfigChanged(config: WidgetPanelConfig) {
        panelConfigState.value = config
        if (!config.standaloneEnabled) {
            detachStandalonePanel()
        } else {
            updateStandalonePanelLayout()
        }
        if (quickControlsVisible) {
            updateQuickControlsLayout()
            autoHideJob?.cancel()
            autoHideJob = null
            if (config.autoHideEnabled) {
                quickControlsView?.context?.let { restartQuickControlsAutoHide(it) }
            }
        }
    }

    @Synchronized
    private fun applyScaleChange(scale: Float) {
        val view = widgetView ?: return
        val params = widgetParams ?: return
        val windowManager = wm ?: return
        val ctx = view.context ?: return
        val metrics = ctx.resources.displayMetrics
        val widgetWpx = (dp(ctx, WIDGET_WIDTH_DP) * scale).toInt()
        val widgetHpx = (dp(ctx, WIDGET_HEIGHT_DP) * scale).toInt()
        currentWidgetWpx = widgetWpx
        currentWidgetHpx = widgetHpx
        params.width = widgetWpx
        params.height = widgetHpx
        val (clampedX, clampedY) = DragGestureLogic.clampToScreen(
            x = params.x,
            y = params.y,
            widgetWidth = widgetWpx,
            widgetHeight = widgetHpx,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
        )
        params.x = clampedX
        params.y = clampedY
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "updateViewLayout scale: ${e.message}")
        }
        updateQuickControlsLayout()
    }

    private data class WidgetSnapshot(
        val data: com.bydmate.app.data.remote.DiParsData?,
        val cloud: CloudLinkEvents,
        val sessionStartedAt: Long?,
        val tripDistanceKm: Double?,
        val ai: AiRangeState,
        val alpha: Float,
        val scale: Float,
        val cameraActive: Boolean,
        val regenKwh: Double?,
    )

    private data class UiBundle(
        val ai: AiRangeState,
        val alpha: Float,
        val scale: Float,
        val cameraActive: Boolean,
        val regenKwh: Double?,
    )

    // --- Trash zone ---

    internal fun showTrashZone(context: Context) {
        if (trashView != null) return
        val windowManager = wm ?: return

        val lifecycleOwner = OverlayLifecycleOwner().also { it.onCreate() }
        trashLifecycle = lifecycleOwner

        val params = overlayLayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
        ).apply {
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }

        val compose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                TrashZoneView(active = trashActive.value)
            }
        }
        trashView = compose

        try {
            windowManager.addView(compose, params)
        } catch (e: Exception) {
            Log.w(TAG, "addView trash: ${e.message}")
        }
    }

    internal fun hideTrashZone() {
        trashActive.value = false
        trashView?.let { v ->
            try { wm?.removeView(v) } catch (_: Exception) {}
        }
        trashLifecycle?.onDestroy()
        trashView = null
        trashLifecycle = null
    }

    internal fun setTrashActive(active: Boolean) {
        trashActive.value = active
    }

    // --- Quick controls popup ---

    private fun toggleQuickControls(context: Context) {
        if (quickControlsVisible) hideQuickControls() else showQuickControls(context)
    }

    private fun showQuickControls(context: Context) {
        if (quickControlsView != null) return
        val windowManager = wm ?: return
        val appCtx = context.applicationContext
        val config = panelConfigState.value
        val (width, height) = panelSizePx(appCtx, config, includeHeader = false)
        val metrics = appCtx.resources.displayMetrics
        val (x, y) = resolvePopupPosition(widgetParams, width, height, metrics)
        val params = overlayLayoutParams(width, height).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        val lifecycleOwner = OverlayLifecycleOwner().also { it.onCreate() }
        val compose = ComposeView(appCtx).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent {
                WidgetQuickControlsView(
                    alpha = alphaState.value,
                    config = panelConfigState.value,
                    isStandalone = false,
                    commandPending = commandGate.pending,
                    states = quickStates.value,
                    onToggle = { toggleQuickControl(it, fromPopup = true) },
                )
            }
        }
        quickControlsLifecycle = lifecycleOwner
        quickControlsParams = params
        quickControlsView = compose
        try {
            windowManager.addView(compose, params)
            quickControlsVisible = true
            refreshQuickControlStates(appCtx)
            restartQuickControlsAutoHide(appCtx)
        } catch (e: Exception) {
            Log.w(TAG, "addView quick controls: ${e.message}")
            hideQuickControls()
        }
    }

    private fun hideQuickControls() {
        autoHideJob?.cancel()
        autoHideJob = null
        // Visibility is unrelated to the lifetime of an in-flight command.
        quickControlsView?.let { view ->
            try { wm?.removeView(view) } catch (_: Exception) {}
        }
        quickControlsLifecycle?.onDestroy()
        quickControlsView = null
        quickControlsLifecycle = null
        quickControlsParams = null
        quickControlsVisible = false
    }

    /** Restarts the auto-hide countdown; called when the popup opens and on every tile press. */
    private fun restartQuickControlsAutoHide(context: Context) {
        if (!quickControlsVisible) return
        autoHideJob?.cancel()
        autoHideJob = null
        val prefs = WidgetPreferences(context.applicationContext)
        if (!prefs.isPanelAutoHideEnabled()) return
        val scope = commandScope ?: return
        val timeoutMs = prefs.getPanelAutoHideSeconds() * 1000L
        autoHideJob = scope.launch {
            delay(timeoutMs)
            autoHideJob = null
            if (quickControlsVisible) hideQuickControls()
        }
    }

    private fun updateQuickControlsLayout() {
        val view = quickControlsView ?: return
        val params = quickControlsParams ?: return
        val windowManager = wm ?: return
        val context = view.context ?: return
        val metrics = context.resources.displayMetrics
        val (width, height) = panelSizePx(context, panelConfigState.value, includeHeader = false)
        val (x, y) = resolvePopupPosition(widgetParams, width, height, metrics)
        params.width = width
        params.height = height
        params.x = x
        params.y = y
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "updateViewLayout quick controls: ${e.message}")
        }
    }

    private fun resolvePopupPosition(
        widgetLayout: WindowManager.LayoutParams?,
        panelWidth: Int,
        panelHeight: Int,
        metrics: DisplayMetrics,
    ): Pair<Int, Int> {
        val margin = dpFromMetrics(metrics, QUICK_PANEL_MARGIN_DP)
        val gap = dpFromMetrics(metrics, QUICK_PANEL_GAP_DP)
        val maxX = (metrics.widthPixels - panelWidth - margin).coerceAtLeast(margin)
        val maxY = (metrics.heightPixels - panelHeight - margin).coerceAtLeast(margin)
        if (widgetLayout == null) {
            return ((metrics.widthPixels - panelWidth) / 2).coerceIn(margin, maxX) to
                ((metrics.heightPixels - panelHeight) / 2).coerceIn(margin, maxY)
        }
        val x = (widgetLayout.x + (currentWidgetWpx - panelWidth) / 2).coerceIn(margin, maxX)
        val belowY = widgetLayout.y + currentWidgetHpx + gap
        val aboveY = widgetLayout.y - panelHeight - gap
        val y = when {
            belowY + panelHeight <= metrics.heightPixels - margin -> belowY
            aboveY >= margin -> aboveY
            else -> ((metrics.heightPixels - panelHeight) / 2).coerceIn(margin, maxY)
        }
        return x to y
    }

    private fun panelSizePx(
        context: Context,
        config: WidgetPanelConfig,
        includeHeader: Boolean,
    ): Pair<Int, Int> {
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val rawWidth = (QUICK_PANEL_BASE_WIDTH_DP * density * config.scale).roundToInt()
        val rawHeight = (quickPanelHeightDp(config, includeHeader) * density * config.scale).roundToInt()
        val margin = dp(context, QUICK_PANEL_MARGIN_DP)
        val maxWidth = (metrics.widthPixels - margin * 2).coerceAtLeast(1)
        val maxHeight = (metrics.heightPixels - margin * 2).coerceAtLeast(1)
        return rawWidth.coerceAtMost(maxWidth) to rawHeight.coerceAtMost(maxHeight)
    }

    // --- Standalone quick panel ---

    private fun dragStandalonePanel(dx: Float, dy: Float) {
        val view = standalonePanelView ?: return
        val params = standalonePanelParams ?: return
        val windowManager = wm ?: return
        val metrics = view.context.resources.displayMetrics
        val (x, y) = DragGestureLogic.clampToScreen(
            x = params.x + dx.toInt(),
            y = params.y + dy.toInt(),
            widgetWidth = params.width,
            widgetHeight = params.height,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
        )
        params.x = x
        params.y = y
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Exception) {}
    }

    private fun saveStandalonePanelPosition() {
        val params = standalonePanelParams ?: return
        val context = standalonePanelView?.context ?: return
        WidgetPreferences(context.applicationContext).savePanelPosition(params.x, params.y)
    }

    private fun updateStandalonePanelLayout() {
        val view = standalonePanelView ?: return
        val params = standalonePanelParams ?: return
        val windowManager = wm ?: return
        val context = view.context ?: return
        val metrics = context.resources.displayMetrics
        val config = panelConfigState.value
        val (width, height) = panelSizePx(context, config, includeHeader = true)
        params.width = width
        params.height = height
        val prefs = WidgetPreferences(context.applicationContext)
        val saved = prefs.getPanelX() != 0 || prefs.getPanelY() != 0
        if (saved) {
            val (x, y) = DragGestureLogic.clampToScreen(
                x = params.x,
                y = params.y,
                widgetWidth = width,
                widgetHeight = height,
                screenWidth = metrics.widthPixels,
                screenHeight = metrics.heightPixels,
            )
            params.x = x
            params.y = y
        } else {
            val (x, y) = resolveStandalonePanelPosition(prefs, metrics, width, height)
            params.x = x
            params.y = y
        }
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "updateViewLayout standalone panel: ${e.message}")
        }
    }

    private fun resolveStandalonePanelPosition(
        prefs: WidgetPreferences,
        metrics: DisplayMetrics,
        panelWidth: Int,
        panelHeight: Int,
    ): Pair<Int, Int> {
        val savedX = prefs.getPanelX()
        val savedY = prefs.getPanelY()
        val (x, y) = if (savedX == 0 && savedY == 0) {
            (metrics.widthPixels - panelWidth) / 2 to
                ((metrics.heightPixels - panelHeight) / 2 - dpFromMetrics(metrics, 48))
        } else {
            savedX to savedY
        }
        return DragGestureLogic.clampToScreen(
            x = x,
            y = y,
            widgetWidth = panelWidth,
            widgetHeight = panelHeight,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
        )
    }

    // --- Quick control commands ---

    private fun quickExecutor(context: Context): WidgetQuickCommandExecutor =
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            WidgetQuickCommandEntryPoint::class.java,
        ).widgetQuickCommandExecutor()

    private fun refreshQuickControlStates(context: Context) {
        val scope = commandScope ?: return
        val revision = commandGate.revision
        scope.launch {
            val read = try {
                quickExecutor(context).readQuickControlStates()
            } catch (e: Exception) {
                Log.w(TAG, "quick-control state read failed: ${e.message}")
                emptyMap()
            }
            if (!commandGate.canApplyRead(revision)) return@launch
            quickStates.value = WidgetQuickControl.values().associateWith { read[it] }
            read.filterValues { it != null }.keys.forEach { requestedLevels.remove(it) }
        }
    }

    private fun toggleQuickControl(control: WidgetQuickControl, fromPopup: Boolean) {
        val context = (quickControlsView ?: standalonePanelView ?: widgetView)?.context ?: return
        val appCtx = context.applicationContext
        restartQuickControlsAutoHide(appCtx)
        if (commandGate.pending) return
        val current = quickStates.value[control] ?: requestedLevels[control]
        val next = nextQuickControlLevel(control, current)
        sendQuickControl(appCtx, control, level = next, fromPopup = fromPopup)
    }

    private fun sendQuickControl(context: Context, control: WidgetQuickControl, level: Int, fromPopup: Boolean) {
        if (commandGate.pending) return
        val scope = commandScope ?: return
        val revision = commandGate.begin() ?: return
        val popupAtStart = if (fromPopup) quickControlsView else null
        scope.launch {
            val result = try {
                quickExecutor(context).set(control, level)
            } catch (e: Exception) {
                Log.e(TAG, "quick control failed: ${e.message}")
                WidgetQuickCommandExecutor.Result.Failed
            }
            if (!commandGate.finish(revision)) return@launch
            if (result is WidgetQuickCommandExecutor.Result.Sent) {
                requestedLevels[control] = level
                quickStates.value = quickStates.value + (control to if (result.verified) level else null)
                if (result.confirmedChange()) {
                    WidgetBeep.play()
                    if (popupAtStart != null && popupAtStart === quickControlsView &&
                        WidgetPreferences(context).isPanelCloseOnConfirmedAction()) {
                        hideQuickControls()
                    }
                }
                if (level > 0) {
                    // Levels 1→2 must not restart the same 15-minute window.
                    val deadline = WidgetPreferences(context).getTimerDeadline(control)
                    if (deadline <= System.currentTimeMillis()) {
                        WidgetAutoOffTimers.schedule(context, control)
                    }
                } else {
                    WidgetAutoOffTimers.cancel(context, control)
                }
            } else {
                quickStates.value = quickStates.value + (control to null)
                refreshQuickControlStates(context)
            }
            val message = result.displayMessage()
            try {
                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
        }
    }

    private fun handleTwoFingerGesture(context: Context, swipe: TwoFingerSwipe) {
        if (commandGate.pending) return
        val scope = commandScope ?: return
        val revision = commandGate.begin() ?: return
        val appCtx = context.applicationContext
        scope.launch {
            val result = try {
                val executor = quickExecutor(appCtx)
                when (swipe) {
                    TwoFingerSwipe.FAN_UP -> executor.adjustFanSpeed(+1)
                    TwoFingerSwipe.FAN_DOWN -> executor.adjustFanSpeed(-1)
                    TwoFingerSwipe.TEMP_UP -> executor.adjustTemperature(+1)
                    TwoFingerSwipe.TEMP_DOWN -> executor.adjustTemperature(-1)
                }
            } catch (e: Exception) {
                Log.e(TAG, "two-finger gesture failed: ${e.message}")
                WidgetQuickCommandExecutor.Result.Failed
            }
            if (!commandGate.finish(revision)) return@launch
            if (result.confirmedChange()) WidgetBeep.play()
            val message = result.displayMessage()
            try {
                android.widget.Toast.makeText(appCtx, message, android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {}
            if (quickControlsVisible) {
                // Keep a currently open popup visible while the user is interacting with the widget.
                restartQuickControlsAutoHide(appCtx)
            }
        }
    }

    // --- Helpers ---

    private fun overlayLayoutParams(width: Int, height: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            width,
            height,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        )

    private fun resolveStartPosition(
        prefs: WidgetPreferences,
        metrics: DisplayMetrics,
        widgetWpx: Int,
        widgetHpx: Int,
    ): Pair<Int, Int> {
        val savedX = prefs.getX()
        val savedY = prefs.getY()
        return if (savedX == 0 && savedY == 0) {
            val x = (metrics.widthPixels - widgetWpx) / 2
            val y = (metrics.heightPixels - widgetHpx) / 2
            DragGestureLogic.clampToScreen(
                x = x,
                y = y,
                widgetWidth = widgetWpx,
                widgetHeight = widgetHpx,
                screenWidth = metrics.widthPixels,
                screenHeight = metrics.heightPixels,
            )
        } else {
            DragGestureLogic.clampToScreen(
                x = savedX,
                y = savedY,
                widgetWidth = widgetWpx,
                widgetHeight = widgetHpx,
                screenWidth = metrics.widthPixels,
                screenHeight = metrics.heightPixels,
            )
        }
    }

    private fun dp(context: Context, dp: Int): Int =
        (dp * context.resources.displayMetrics.density).roundToInt()

    private fun dpFromMetrics(metrics: DisplayMetrics, dp: Int): Int =
        (dp * metrics.density).roundToInt()

    // --- Touch handling ---

    private class WidgetTouchListener(
        private val context: Context,
        private val prefs: WidgetPreferences,
        private val metrics: DisplayMetrics,
    ) : View.OnTouchListener {

        // Read from controller state on each gesture so resize-mid-session
        // (e.g. user moved the size slider in Settings) doesn't leave us
        // clamping with stale dimensions.
        private val widgetWpx: Int get() = currentWidgetWpx
        private val widgetHpx: Int get() = currentWidgetHpx

        private var downX = 0f
        private var downY = 0f
        private var initialParamX = 0
        private var initialParamY = 0
        private var dragging = false
        private var multiTouch = false
        private var gestureFired = false
        private var gestureStartCx = 0f
        private var gestureStartCy = 0f
        private val longPressHandler = android.os.Handler(android.os.Looper.getMainLooper())
        private var longPressRunnable: Runnable? = null

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val params = widgetParams ?: return false
            val windowManager = wm ?: return false
            val thresholdPx = dpFromMetrics(metrics, DRAG_THRESHOLD_DP)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    multiTouch = false
                    gestureFired = false
                    downX = event.rawX
                    downY = event.rawY
                    initialParamX = params.x
                    initialParamY = params.y
                    dragging = false
                    // Schedule long-press: if finger stays still for LONG_PRESS_MS,
                    // hide widget until user opens BYDMate. Canceled in ACTION_MOVE
                    // as soon as finger travels past drag threshold, and in ACTION_UP.
                    val runnable = Runnable {
                        if (dragging) return@Runnable
                        prefs.setHiddenUntilAppLaunch(true)
                        detach()
                        try {
                            android.widget.Toast.makeText(
                                context,
                                "Виджет скрыт. Откройте VoltFlow Mate — вернётся.",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        } catch (_: Exception) {}
                    }
                    longPressRunnable = runnable
                    longPressHandler.postDelayed(runnable, LONG_PRESS_MS)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    if (event.pointerCount >= 2) {
                        longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
                        longPressRunnable = null
                        if (dragging) {
                            dragging = false
                            hideTrashZone()
                        }
                        multiTouch = true
                        gestureFired = false
                        gestureStartCx = centroidX(event)
                        gestureStartCy = centroidY(event)
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (multiTouch) {
                        if (!gestureFired && event.pointerCount >= 2) {
                            val dx = centroidX(event) - gestureStartCx
                            val dy = centroidY(event) - gestureStartCy
                            val swipe = DragGestureLogic.classifyTwoFingerSwipe(
                                dx = dx,
                                dy = dy,
                                thresholdPx = dpFromMetrics(metrics, TWO_FINGER_SWIPE_THRESHOLD_DP),
                            )
                            if (swipe != null) {
                                gestureFired = true
                                handleTwoFingerGesture(context, swipe)
                            }
                        }
                        return true
                    }
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    val totalDistPx = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toInt()
                    if (!dragging && totalDistPx > thresholdPx) {
                        dragging = true
                        longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
                        longPressRunnable = null
                        showTrashZone(context)
                    }
                    if (dragging) {
                        val (clampedX, clampedY) = DragGestureLogic.clampToScreen(
                            x = initialParamX + dx,
                            y = initialParamY + dy,
                            widgetWidth = widgetWpx,
                            widgetHeight = widgetHpx,
                            screenWidth = metrics.widthPixels,
                            screenHeight = metrics.heightPixels,
                        )
                        params.x = clampedX
                        params.y = clampedY
                        try {
                            windowManager.updateViewLayout(v, params)
                        } catch (_: Exception) {}
                        updateQuickControlsLayout()

                        // Trash zone hit-test (center-to-center)
                        val widgetCx = clampedX + widgetWpx / 2
                        val widgetCy = clampedY + widgetHpx / 2
                        val trashCx = metrics.widthPixels / 2
                        val trashRadiusPx = dpFromMetrics(metrics, TRASH_RADIUS_DP)
                        val trashBottomMarginPx = dpFromMetrics(metrics, 24 + 36)
                        val trashCy = metrics.heightPixels - trashBottomMarginPx
                        val inside = DragGestureLogic.isInsideTrash(
                            widgetCx = widgetCx, widgetCy = widgetCy,
                            trashCx = trashCx, trashCy = trashCy,
                            radiusPx = trashRadiusPx,
                        )
                        setTrashActive(inside)
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // Keep swallowing events until the last finger lifts so a two-finger
                    // swipe never degrades into a drag/tap of the compact widget.
                    if (multiTouch) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { longPressHandler.removeCallbacks(it) }
                    longPressRunnable = null
                    if (multiTouch) {
                        multiTouch = false
                        gestureFired = false
                        dragging = false
                        return true
                    }
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    val wasTap = DragGestureLogic.isTap(0, 0, dx, dy, thresholdPx)

                    if (wasTap) {
                        if (prefs.isQuickControlsEnabled()) {
                            // Separate overlay, so buttons remain clickable despite this raw listener.
                            toggleQuickControls(context)
                        } else {
                            // Quick controls are deliberately opt-in. Preserve the established
                            // widget behaviour until the user enables them in Settings.
                            val width = v.width
                            val isLeftTap = prefs.isLeftTapNavigatorEnabled() &&
                                width > 0 && event.x < width * LEFT_TAP_FRACTION
                            try {
                                val intent: Intent? = if (isLeftTap) {
                                    context.packageManager.getLaunchIntentForPackage(YANDEX_NAVI_PACKAGE)
                                } else {
                                    Intent(context, MainActivity::class.java)
                                }
                                intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                intent?.let(context::startActivity)
                            } catch (e: Exception) {
                                Log.w(TAG, "tap launch failed: ${e.message}")
                            }
                        }
                    } else {
                        // End drag
                        if (trashActive.value) {
                            // Dropped into trash → hide + disable
                            prefs.setEnabled(false)
                            detach()
                            return true
                        } else {
                            prefs.savePosition(params.x, params.y)
                        }
                        hideTrashZone()
                    }
                    dragging = false
                    return true
                }
            }
            return false
        }

        private fun centroidX(event: MotionEvent): Float {
            if (event.pointerCount < 2) return event.rawX
            return (event.getRawX(0) + event.getRawX(1)) / 2f
        }

        private fun centroidY(event: MotionEvent): Float {
            if (event.pointerCount < 2) return event.rawY
            return (event.getRawY(0) + event.getRawY(1)) / 2f
        }
    }
}
