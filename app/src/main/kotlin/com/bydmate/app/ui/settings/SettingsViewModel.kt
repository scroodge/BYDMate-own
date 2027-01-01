package com.bydmate.app.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bydmate.app.diagnostics.DiagnosticsBundle
import com.bydmate.app.diagnostics.DiagnosticsReporter
import com.bydmate.app.data.autoservice.AdbOnDeviceClient
import com.bydmate.app.data.autoservice.AutoserviceActuation
import com.bydmate.app.data.autoservice.AutoserviceRead
import com.bydmate.app.data.autoservice.FidRegistry
import com.bydmate.app.util.LogRecorder
import com.bydmate.app.data.cloud.CloudTelemetryAckParser
import com.bydmate.app.data.cloud.CloudTelemetrySender
import com.bydmate.app.data.cloud.VoltflowLinkClient
import com.bydmate.app.data.cloud.VoltflowLinkResult
import com.bydmate.app.data.local.EnergyDataReader
import com.bydmate.app.data.local.HistoryImporter
import com.bydmate.app.data.local.dao.IdleDrainDao
import com.bydmate.app.data.remote.DiParsClient
import com.bydmate.app.data.remote.OpenRouterModel
import com.bydmate.app.data.remote.VehicleTelemetrySnapshot
import com.bydmate.app.data.repository.ChargeRepository
import com.bydmate.app.data.repository.SettingsRepository
import com.bydmate.app.data.repository.TripRepository
import com.bydmate.app.domain.CloudSocPreference
import com.bydmate.app.domain.battery.BatteryStateRepository
import com.bydmate.app.service.UpdateChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.withContext
import com.bydmate.app.service.BootReceiver
import com.bydmate.app.service.TrackingService
import com.bydmate.app.ui.widget.WidgetQuickControl
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

private const val DIAG_TAG = "AutoserviceDiag"

/** DLINK5 autoservice read-back can lag ~1–2 s behind the accepted write; poll without resending. */
private const val DIAG_READ_RETRY_ATTEMPTS = 4
private const val DIAG_READ_RETRY_DELAY_MS = 300L

/**
 * Represents the runtime status of the autoservice data channel.
 *
 * - [NotEnabled] — the toggle is OFF; render no status block.
 * - [Disconnected] — toggle ON, but [BatteryStateRepository.refresh] returned
 *   `autoserviceAvailable = false` (ADB not connected or service unreachable).
 * - [Connected] — toggle ON and at least one real value was returned.
 *   Individual fields are nullable because partial sentinel responses occur.
 * - [AllSentinel] — see KDoc on the object itself.
 */
sealed class AutoserviceStatus {
    object NotEnabled : AutoserviceStatus()
    object Disconnected : AutoserviceStatus()
    data class Connected(
        val socNow: Float?,
        val lifetimeKm: Float?,
        val lifetimeKwh: Float?,
        val sohPercent: Float?
    ) : AutoserviceStatus()

    /**
     * Toggle ON, autoservice connected, but the battery-trio (SoC, lifetime km,
     * lifetime kWh) all came back as sentinel/null. Typically happens when the
     * car is in deep standby — DiLink BMS bus quiet, only 12V + cached SoH
     * still readable. UI should show "сейчас машина не отвечает" rather than
     * empty cards.
     */
    object AllSentinel : AutoserviceStatus()
}

/**
 * On-device ADB (127.0.0.1:5555) connection state for the advanced-features
 * wizard. UNKNOWN = not checked yet / never attempted; CONNECTING = handshake in
 * flight (the «Allow USB debugging?» dialog is up on screen); CONNECTED = paired;
 * FAILED = handshake refused (wireless ADB not enabled in the engineering menu,
 * or the user dismissed the dialog).
 */
enum class AdbStatus { UNKNOWN, CONNECTING, CONNECTED, FAILED }

/**
 * Shell-uid survival daemon (CommandDaemon + its watchdog) liveness, checked on
 * demand over on-device ADB — mirrors [AdbStatus] but adds RUNNING_NO_WATCHDOG,
 * since a daemon alone won't respawn after a quickboot force-stop.
 */
enum class DaemonStatus { UNKNOWN, CHECKING, RUNNING, RUNNING_NO_WATCHDOG, NOT_RUNNING, INSTALLING, INSTALL_FAILED }

/**
 * UI state for the Settings screen.
 * Contains current setting values and export operation status.
 */
data class SettingsUiState(
    val batteryCapacity: String = SettingsRepository.DEFAULT_BATTERY_CAPACITY,
    val homeTariff: String = SettingsRepository.DEFAULT_HOME_TARIFF,
    val dcTariff: String = SettingsRepository.DEFAULT_DC_TARIFF,
    val units: String = SettingsRepository.DEFAULT_UNITS,
    val currency: String = SettingsRepository.DEFAULT_CURRENCY,
    val currencySymbol: String = "BYN",
    val exportStatus: String? = null,
    val importStatus: String? = null,
    val appVersion: String = "0.0.0",
    val updateStatus: String? = null,
    val updateDialogState: UpdateState = UpdateState.Idle,
    val showUpdateDialog: Boolean = false,
    val diagnosticLog: String? = null,
    val logSaveStatus: String? = null,
    val isRecordingLogs: Boolean = false,
    val tripCostTariff: String = "home",
    val consumptionGood: String = SettingsRepository.DEFAULT_CONSUMPTION_GOOD,
    val consumptionBad: String = SettingsRepository.DEFAULT_CONSUMPTION_BAD,
    val lastBootInfo: String? = null,
    val chainLog: String? = null,
    val openRouterApiKey: String = "",
    val openRouterModel: String = "",
    val openRouterModelName: String = "",
    val showModelPicker: Boolean = false,
    val availableModels: List<OpenRouterModel> = emptyList(),
    val modelsLoading: Boolean = false,
    val aiSaveStatus: String? = null,
    val tariffSaveStatus: String? = null,
    val recalcStatus: String? = null,
    val showRecalcConfirm: Boolean = false,
    // Hidden Smart Home settings (unlocked by tapping version 7 times)
    val devModeUnlocked: Boolean = false,
    val aliceEndpoint: String = "",
    val aliceApiKey: String = "",
    val aliceEnabled: Boolean = false,
    val aliceSaveStatus: String? = null,
    val autoCheckUpdates: Boolean = true,
    val dataSource: String = "ENERGYDATA",
    val dataSourceStatus: String? = null,
    val autoserviceEnabled: Boolean = false,
    val autoserviceStatus: AutoserviceStatus = AutoserviceStatus.NotEnabled,
    val adbStatus: AdbStatus = AdbStatus.UNKNOWN,
    /** Floating widget preference (off by default; shown only while the app is in background). */
    val floatingWidgetEnabled: Boolean = false,
    /** Enabled, but the overlay permission is still missing — the widget cannot draw. */
    val floatingWidgetNeedsPermission: Boolean = false,
    /** Proportional widget size, 0.7–2.0 (see WidgetPreferences.SCALE_MIN/MAX). */
    val floatingWidgetScale: Float = 1.0f,
    /** Explicit opt-in for the widget's vehicle quick-controls panel. */
    val floatingWidgetQuickControlsEnabled: Boolean = false,
    val floatingWidgetPanelScale: Float = 1.0f,
    val floatingWidgetGridColumns: Int = com.bydmate.app.ui.widget.WidgetPreferences.DEFAULT_GRID_COLUMNS,
    val floatingWidgetButtonScale: Float = 1.0f,
    val floatingWidgetIconScale: Float = 1.0f,
    val floatingWidgetAutoHideEnabled: Boolean = true,
    val floatingWidgetCloseOnConfirmedAction: Boolean = false,
    val floatingWidgetAutoHideSeconds: Int = com.bydmate.app.ui.widget.WidgetPreferences.PANEL_AUTO_HIDE_SECONDS_DEFAULT,
    val floatingWidgetControls: List<WidgetQuickControl> = WidgetQuickControl.defaultOrder,
    /** Standalone large button panel placed on the home screen without tapping the compact widget. */
    val floatingWidgetStandalonePanelEnabled: Boolean = false,
    val daemonStatus: DaemonStatus = DaemonStatus.UNKNOWN,
    val cloudSyncEnabled: Boolean = true,
    val cloudSyncUrl: String = SettingsRepository.DEFAULT_CLOUD_SYNC_URL,
    val cloudSyncApiKey: String = "",
    val cloudSyncVehicleId: String = "",
    val cloudSyncWifiOnly: Boolean = false,
    val cloudSyncOmitGps: Boolean = false,
    val cloudSyncKeepWifiAwake: Boolean = false,
    /** Cloud payload carries the car's own SOC instead of Di+'s. */
    val cloudSocFromCar: Boolean = false,
    /** Telemetry source: true = the car directly (autoservice), false = di+. */
    val carTelemetrySource: Boolean = false,
    val cloudSyncStatus: String? = null,
    val cloudSyncStatusIsError: Boolean = false,
    val lastCloudSyncTs: Long = 0L,
    val lastCloudSyncOk: Boolean = false,
    val cloudSyncLinkCode: String = "",
    val cloudSyncAdvancedOpen: Boolean = false,
    val cloudSyncLinking: Boolean = false,
    val appLanguage: String = SettingsRepository.DEFAULT_APP_LANGUAGE,
    /** Last fixed direct-autoservice probes run from the temporary on-device diagnostics page. */
    val autoserviceDiagnosticLog: List<String> = emptyList(),
    val autoserviceDiagnosticRunning: Boolean = false,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settingsRepository: SettingsRepository,
    private val tripRepository: TripRepository,
    private val chargeRepository: ChargeRepository,
    private val updateChecker: UpdateChecker,
    private val historyImporter: HistoryImporter,
    private val energyDataReader: EnergyDataReader,
    private val diParsClient: DiParsClient,
    private val idleDrainDao: IdleDrainDao,
    private val adbOnDeviceClient: AdbOnDeviceClient,
    private val batteryStateRepository: BatteryStateRepository,
    private val cloudTelemetrySender: CloudTelemetrySender? = null,
    private val voltflowLinkClient: VoltflowLinkClient,
    private val diagnosticsReporter: DiagnosticsReporter? = null,
) : ViewModel() {

    private val _diagnosticsSending = MutableStateFlow(false)
    /** True while «Отправить диагностику» is collecting/uploading (up to ~20 s waiting on the daemon). */
    val diagnosticsSending: StateFlow<Boolean> = _diagnosticsSending.asStateFlow()

    fun sendDiagnostics(comment: String, onResult: (DiagnosticsBundle.Outcome) -> Unit) {
        val reporter = diagnosticsReporter ?: return onResult(DiagnosticsBundle.Outcome.FAILED)
        if (!_diagnosticsSending.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                onResult(reporter.send(comment))
            } finally {
                _diagnosticsSending.value = false
            }
        }
    }

    private val _uiState = MutableStateFlow(SettingsUiState(
        appVersion = getVersion(),
        autoCheckUpdates = UpdateChecker.isAutoCheckEnabled(appContext)
    ))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private fun getVersion(): String = try {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    init {
        loadSettings()
        observeLastCloudSync()
    }

    /**
     * B-2: keep the "last synced" indicator live while the screen is open. The cloud
     * sender writes KEY_CLOUD_SYNC_LAST_TS after every attempt; observing it (Room
     * Flow) refreshes the timestamp without reopening the screen. Kept separate from
     * cloudSyncStatus so a background sync never clobbers the manual-test status.
     */
    private fun observeLastCloudSync() {
        viewModelScope.launch {
            settingsRepository.observeString(SettingsRepository.KEY_CLOUD_SYNC_LAST_TS).collect {
                val ts = it?.toLongOrNull() ?: 0L
                val ok = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_LAST_OK, "false") == "true"
                _uiState.update { s -> s.copy(lastCloudSyncTs = ts, lastCloudSyncOk = ok) }
            }
        }
    }

    /** Load all settings from the repository on init. */
    private fun loadSettings() {
        viewModelScope.launch {
            val capacity = settingsRepository.getString(
                SettingsRepository.KEY_BATTERY_CAPACITY,
                SettingsRepository.DEFAULT_BATTERY_CAPACITY
            )
            val homeTariff = settingsRepository.getString(
                SettingsRepository.KEY_HOME_TARIFF,
                SettingsRepository.DEFAULT_HOME_TARIFF
            )
            val dcTariff = settingsRepository.getString(
                SettingsRepository.KEY_DC_TARIFF,
                SettingsRepository.DEFAULT_DC_TARIFF
            )
            val units = settingsRepository.getString(
                SettingsRepository.KEY_UNITS,
                SettingsRepository.DEFAULT_UNITS
            )
            val currency = settingsRepository.getCurrency()
            val tripCostTariff = settingsRepository.getTripCostTariffKey()
            val consumptionGood = settingsRepository.getString(
                SettingsRepository.KEY_CONSUMPTION_GOOD,
                SettingsRepository.DEFAULT_CONSUMPTION_GOOD
            )
            val consumptionBad = settingsRepository.getString(
                SettingsRepository.KEY_CONSUMPTION_BAD,
                SettingsRepository.DEFAULT_CONSUMPTION_BAD
            )

            // Read boot log from SharedPreferences
            val bootInfo = readBootInfo()
            val chainLog = readChainLog()

            // AI settings
            val apiKey = settingsRepository.getString(SettingsRepository.KEY_OPENROUTER_API_KEY, "")
            val modelId = settingsRepository.getString(SettingsRepository.KEY_OPENROUTER_MODEL, "")

            // Smart Home settings
            val aliceEndpoint = settingsRepository.getString(SettingsRepository.KEY_ALICE_ENDPOINT, "")
            val aliceApiKey = settingsRepository.getString(SettingsRepository.KEY_ALICE_API_KEY, "")
            val aliceEnabled = settingsRepository.getString(SettingsRepository.KEY_ALICE_ENABLED, "false") == "true"

            val dataSource = settingsRepository.getDataSource().name

            val autoserviceEnabled = settingsRepository.isAutoserviceEnabled()

            val cloudSyncEnabled = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_ENABLED, SettingsRepository.DEFAULT_CLOUD_SYNC_ENABLED) == "true"
            val cloudSyncUrl = settingsRepository.getString(
                SettingsRepository.KEY_CLOUD_SYNC_URL,
                SettingsRepository.DEFAULT_CLOUD_SYNC_URL
            ).ifBlank { SettingsRepository.DEFAULT_CLOUD_SYNC_URL }
            val cloudSyncApiKey = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_API_KEY, "")
            val cloudSyncVehicleId = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_VEHICLE_ID, "")
            val cloudSyncWifiOnly = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_WIFI_ONLY, "false") == "true"
            val cloudSyncOmitGps = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_OMIT_GPS, "false") == "true"
            val cloudSyncKeepWifiAwake = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_KEEP_WIFI_AWAKE, "false") == "true"
            val cloudSocFromCar = settingsRepository.getCloudSocPreference() == CloudSocPreference.AUTOSERVICE_FIRST
            val carTelemetrySource = settingsRepository.isCarTelemetrySource()
            val cloudSyncStatusPair = formatCloudSyncStatus()
            val appLanguage = settingsRepository.getString(
                SettingsRepository.KEY_APP_LANGUAGE,
                SettingsRepository.DEFAULT_APP_LANGUAGE,
            ).takeIf {
                it == SettingsRepository.LANGUAGE_BE ||
                    it == SettingsRepository.LANGUAGE_RU ||
                    it == SettingsRepository.LANGUAGE_EN
            }
                ?: SettingsRepository.DEFAULT_APP_LANGUAGE

            _uiState.update {
                it.copy(
                    batteryCapacity = capacity,
                    homeTariff = homeTariff,
                    dcTariff = dcTariff,
                    units = units,
                    currency = currency.code,
                    currencySymbol = currency.symbol,
                    tripCostTariff = tripCostTariff,
                    consumptionGood = consumptionGood,
                    consumptionBad = consumptionBad,
                    lastBootInfo = bootInfo,
                    chainLog = chainLog,
                    openRouterApiKey = apiKey,
                    openRouterModel = modelId,
                    openRouterModelName = modelId.substringAfterLast("/").substringBefore(":"),
                    aliceEndpoint = aliceEndpoint,
                    aliceApiKey = aliceApiKey,
                    aliceEnabled = aliceEnabled,
                    dataSource = dataSource,
                    autoserviceEnabled = autoserviceEnabled,
                    cloudSyncEnabled = cloudSyncEnabled,
                    cloudSyncUrl = cloudSyncUrl,
                    cloudSyncApiKey = cloudSyncApiKey,
                    cloudSyncVehicleId = cloudSyncVehicleId,
                    cloudSyncWifiOnly = cloudSyncWifiOnly,
                    cloudSyncOmitGps = cloudSyncOmitGps,
                    cloudSyncKeepWifiAwake = cloudSyncKeepWifiAwake,
                    cloudSocFromCar = cloudSocFromCar,
                    carTelemetrySource = carTelemetrySource,
                    cloudSyncStatus = cloudSyncStatusPair?.first,
                    cloudSyncStatusIsError = cloudSyncStatusPair?.second ?: false,
                    appLanguage = appLanguage,
                )
            }

            loadAutoserviceState()
        }
    }

    internal suspend fun loadAutoserviceState() {
        val status = if (!settingsRepository.isAutoserviceEnabled()) {
            AutoserviceStatus.NotEnabled
        } else {
            val state = batteryStateRepository.refresh()
            when {
                !state.autoserviceAvailable -> AutoserviceStatus.Disconnected
                state.socNow == null && state.lifetimeKm == null && state.lifetimeKwh == null ->
                    AutoserviceStatus.AllSentinel
                else -> AutoserviceStatus.Connected(
                    socNow = state.socNow,
                    lifetimeKm = state.lifetimeKm,
                    lifetimeKwh = state.lifetimeKwh,
                    sohPercent = state.sohPercent
                )
            }
        }
        _uiState.update { it.copy(autoserviceStatus = status) }
    }

    /**
     * Re-reads the live on-device ADB connection state. Cheap; safe to call when
     * the advanced-features card appears or resumes. Never downgrades a CONNECTING
     * status (the handshake may still be in flight with the dialog on screen).
     */
    fun refreshAdbStatus() {
        viewModelScope.launch {
            val connected = runCatching { adbOnDeviceClient.isConnected() }.getOrDefault(false)
            _uiState.update { s ->
                when {
                    connected -> s.copy(adbStatus = AdbStatus.CONNECTED)
                    s.adbStatus == AdbStatus.CONNECTING -> s
                    s.adbStatus == AdbStatus.CONNECTED -> s.copy(adbStatus = AdbStatus.UNKNOWN)
                    else -> s
                }
            }
        }
    }

    fun refreshFloatingWidget() {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        val enabled = prefs.isEnabled()
        val canDraw = android.provider.Settings.canDrawOverlays(appContext)
        _uiState.update {
            it.copy(
                floatingWidgetEnabled = enabled,
                floatingWidgetNeedsPermission = enabled && !canDraw,
                floatingWidgetScale = prefs.getScale(),
                floatingWidgetQuickControlsEnabled = prefs.isQuickControlsEnabled(),
                floatingWidgetPanelScale = prefs.getPanelScale(),
                floatingWidgetGridColumns = prefs.getPanelGridColumns(),
                floatingWidgetButtonScale = prefs.getPanelButtonScale(),
                floatingWidgetIconScale = prefs.getPanelIconScale(),
                floatingWidgetAutoHideEnabled = prefs.isPanelAutoHideEnabled(),
                floatingWidgetCloseOnConfirmedAction = prefs.isPanelCloseOnConfirmedAction(),
                floatingWidgetAutoHideSeconds = prefs.getPanelAutoHideSeconds(),
                floatingWidgetControls = prefs.getPanelControls(),
                floatingWidgetStandalonePanelEnabled = prefs.isStandalonePanelEnabled(),
            )
        }
    }

    /** Called live as the user drags the size slider in Settings — see FloatingWidgetCard. */
    fun setFloatingWidgetScale(scale: Float) {
        com.bydmate.app.ui.widget.WidgetPreferences(appContext).setScale(scale)
        _uiState.update { it.copy(floatingWidgetScale = scale.coerceIn(
            com.bydmate.app.ui.widget.WidgetPreferences.SCALE_MIN,
            com.bydmate.app.ui.widget.WidgetPreferences.SCALE_MAX,
        )) }
    }

    fun setFloatingWidgetQuickControlsEnabled(enabled: Boolean) {
        com.bydmate.app.ui.widget.WidgetPreferences(appContext).setQuickControlsEnabled(enabled)
        _uiState.update { it.copy(floatingWidgetQuickControlsEnabled = enabled) }
    }

    fun setFloatingWidgetPanelScale(scale: Float) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelScale(scale)
        _uiState.update { it.copy(floatingWidgetPanelScale = prefs.getPanelScale()) }
    }

    fun setFloatingWidgetGridColumns(columns: Int) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelGridColumns(columns)
        _uiState.update { it.copy(floatingWidgetGridColumns = prefs.getPanelGridColumns()) }
    }

    fun setFloatingWidgetButtonScale(scale: Float) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelButtonScale(scale)
        _uiState.update { it.copy(floatingWidgetButtonScale = prefs.getPanelButtonScale()) }
    }

    fun setFloatingWidgetIconScale(scale: Float) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelIconScale(scale)
        _uiState.update { it.copy(floatingWidgetIconScale = prefs.getPanelIconScale()) }
    }

    fun setFloatingWidgetAutoHideEnabled(enabled: Boolean) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelAutoHideEnabled(enabled)
        _uiState.update { it.copy(floatingWidgetAutoHideEnabled = prefs.isPanelAutoHideEnabled()) }
    }

    fun setFloatingWidgetCloseOnConfirmedAction(enabled: Boolean) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelCloseOnConfirmedAction(enabled)
        _uiState.update { it.copy(floatingWidgetCloseOnConfirmedAction = prefs.isPanelCloseOnConfirmedAction()) }
    }

    fun setFloatingWidgetAutoHideSeconds(seconds: Int) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelAutoHideSeconds(seconds)
        _uiState.update { it.copy(floatingWidgetAutoHideSeconds = prefs.getPanelAutoHideSeconds()) }
    }

    fun setFloatingWidgetControls(controls: List<WidgetQuickControl>) {
        val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
        prefs.setPanelControls(controls)
        _uiState.update { it.copy(floatingWidgetControls = prefs.getPanelControls()) }
    }

    fun setFloatingWidgetStandalonePanelEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
            if (enabled && !android.provider.Settings.canDrawOverlays(appContext)) {
                val adbGranted = runCatching {
                    adbOnDeviceClient.isConnected() && adbOnDeviceClient.grantOverlayAppop(appContext.packageName)
                }.getOrDefault(false)
                if (!adbGranted) {
                    runCatching {
                        appContext.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${appContext.packageName}"),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
            prefs.setStandalonePanelEnabled(enabled)
            _uiState.update { it.copy(floatingWidgetStandalonePanelEnabled = enabled) }
        }
    }

    /**
     * Turns the floating widget on/off. The overlay permission is granted over on-device
     * ADB first (DiLink may have no "display over other apps" screen); the stock settings
     * screen is only a fallback. The widget itself appears when the app goes to background.
     */
    fun setFloatingWidgetEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val prefs = com.bydmate.app.ui.widget.WidgetPreferences(appContext)
            if (!enabled) {
                prefs.setEnabled(false)
                com.bydmate.app.ui.widget.WidgetController.detach()
                Log.i("FloatingWidget", "disabled by user")
                refreshFloatingWidget()
                return@launch
            }
            var via = "already"
            if (!android.provider.Settings.canDrawOverlays(appContext)) {
                val adbGranted = runCatching {
                    adbOnDeviceClient.isConnected() && adbOnDeviceClient.grantOverlayAppop(appContext.packageName)
                }.getOrDefault(false)
                via = if (adbGranted) "adb" else "settings"
                if (!adbGranted) {
                    runCatching {
                        appContext.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${appContext.packageName}"),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure { via = "none (${it.javaClass.simpleName})" }
                }
            }
            prefs.setHiddenUntilAppLaunch(false)
            prefs.setEnabled(true)
            Log.i("FloatingWidget", "enabled by user; overlay via=$via, " +
                "canDraw=${android.provider.Settings.canDrawOverlays(appContext)}")
            refreshFloatingWidget()
        }
    }

    /**
     * Triggers the on-device ADB handshake — this is what raises the system
     * «Allow USB debugging?» dialog on the head unit (no computer needed). On
     * success the app gains shell-uid abilities (SoH/autoservice reads, D+
     * relaunch, survival-daemon supervision). Failure means wireless ADB is not
     * enabled in the engineering menu, or the dialog was dismissed.
     */
    fun connectAdb() {
        if (_uiState.value.adbStatus == AdbStatus.CONNECTING) return
        _uiState.update { it.copy(adbStatus = AdbStatus.CONNECTING) }
        viewModelScope.launch {
            val ok = runCatching { adbOnDeviceClient.connect().isSuccess }.getOrDefault(false)
            _uiState.update { it.copy(adbStatus = if (ok) AdbStatus.CONNECTED else AdbStatus.FAILED) }
        }
    }

    /**
     * Executes one compile-time fixed autoservice action for the temporary car-side test page.
     * There is no free-form fid, value, or shell-command route here. Every result is kept in the
     * visible report and emitted under the `AutoserviceDiag`/`AdbOnDevice` tags as
     * `AUTOSERVICE_DIAG`. The log capture starts automatically on the first test action so the
     * resulting file can be saved from the same card.
     */
    fun runAutoserviceDiagnostic(action: AutoserviceActuation) {
        if (_uiState.value.autoserviceDiagnosticRunning) return
        _uiState.update { it.copy(autoserviceDiagnosticRunning = true) }
        viewModelScope.launch {
            ensureDiagnosticLogRecording()
            Log.i(DIAG_TAG, diagnosticEnvironmentLine())
            val connected = ensureDiagnosticAdb()
            Log.i(DIAG_TAG, diagnosticMotionLine(connected))
            val line = executeDiagnosticAction(action, connected)
            Log.i(DIAG_TAG, line)
            _uiState.update { state ->
                state.copy(
                    adbStatus = if (connected) AdbStatus.CONNECTED else state.adbStatus,
                    autoserviceDiagnosticRunning = false,
                    autoserviceDiagnosticLog = (listOf(line) + state.autoserviceDiagnosticLog).take(64),
                )
            }
        }
    }

    /**
     * One-button test scenario: front wipers into service/overhaul position plus front
     * windshield defrost. The two fixed actions remain independent; this only chains them so the
     * test mirrors the requested widget button. Off order is defrost first, then wipers.
     */
    fun runWiperDefrostScenario(enabled: Boolean) {
        if (_uiState.value.autoserviceDiagnosticRunning) return
        _uiState.update { it.copy(autoserviceDiagnosticRunning = true) }
        viewModelScope.launch {
            ensureDiagnosticLogRecording()
            Log.i(DIAG_TAG, diagnosticEnvironmentLine())
            val connected = ensureDiagnosticAdb()
            val actions = if (enabled) {
                listOf(AutoserviceActuation.WIPER_SERVICE_ON, AutoserviceActuation.AC_FRONT_DEFROST_ON)
            } else {
                listOf(AutoserviceActuation.AC_FRONT_DEFROST_OFF, AutoserviceActuation.WIPER_SERVICE_OFF)
            }
            val parts = actions.map { action ->
                Log.i(DIAG_TAG, diagnosticMotionLine(connected))
                executeDiagnosticAction(action, connected).also { Log.i(DIAG_TAG, it) }
            }
            Log.i(DIAG_TAG, diagnosticMotionLine(connected))
            val line = "СЦЕНАРИЙ ${if (enabled) "ВКЛ" else "ВЫКЛ"}: " + parts.joinToString(" | ")
            Log.i(DIAG_TAG, line)
            _uiState.update { state ->
                state.copy(
                    adbStatus = if (connected) AdbStatus.CONNECTED else state.adbStatus,
                    autoserviceDiagnosticRunning = false,
                    autoserviceDiagnosticLog = (listOf(line) + state.autoserviceDiagnosticLog).take(64),
                )
            }
        }
    }

    /**
     * Read-only check for the DLINK5 test build: current front-defrost and wiper-service states,
     * the wiper-overhaul feature flag, and live gear/speed so a motion test is recorded in the log.
     */
    fun runAutoserviceStateCheck() {
        if (_uiState.value.autoserviceDiagnosticRunning) return
        _uiState.update { it.copy(autoserviceDiagnosticRunning = true) }
        viewModelScope.launch {
            ensureDiagnosticLogRecording()
            Log.i(DIAG_TAG, diagnosticEnvironmentLine())
            val connected = ensureDiagnosticAdb()
            val line = if (!connected) {
                "ПРОВЕРКА СОСТОЯНИЯ: ADB не подключён"
            } else {
                val reads = listOf(
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_AC, FidRegistry.FID_AC_FRONT_DEFROST_STATE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_SETTING, FidRegistry.FID_WIPER_SERVICE_STATE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_SETTING, FidRegistry.FID_HAS_WIPER_SERVICE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_GEARBOX, FidRegistry.FID_GEAR),
                    AutoserviceRead(FidRegistry.TX_GET_FLOAT, FidRegistry.DEV_SPEED, FidRegistry.FID_SPEED),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_SETTING, FidRegistry.FID_INTERIOR_LIGHT_STATE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_SETTING, FidRegistry.FID_INTERIOR_LIGHT_DOOR_STATE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_LEFT_MIDDLE_INSIDE_LIGHT_STATE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_RIGHT_MIDDLE_INSIDE_LIGHT_STATE),
                    AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_LIGHT, FidRegistry.FID_MIDDLE_INSIDE_LIGHT_FLAG),
                )
                val values = runCatching { adbOnDeviceClient.execAutoserviceReads(reads) }.getOrNull()
                if (values == null) {
                    "ПРОВЕРКА СОСТОЯНИЯ: нет ответа autoservice"
                } else {
                    fun raw(index: Int): String = values.getOrNull(index)?.toString() ?: "null"
                    "ПРОВЕРКА СОСТОЯНИЯ: обдув_лобового=${raw(0)} сервис_дворников=${raw(1)} " +
                        "wiper_feature=${raw(2)} передача=${raw(3)} скорость_кмч=${formatSpeed(values.getOrNull(4))} " +
                        "свет_салона=${raw(5)} свет_двери=${raw(6)} левый_плафон=${raw(7)} " +
                        "правый_плафон=${raw(8)} флаг_плафона=${raw(9)}"
                }
            }
            Log.i(DIAG_TAG, line)
            _uiState.update { state ->
                state.copy(
                    adbStatus = if (connected) AdbStatus.CONNECTED else state.adbStatus,
                    autoserviceDiagnosticRunning = false,
                    autoserviceDiagnosticLog = (listOf(line) + state.autoserviceDiagnosticLog).take(64),
                )
            }
        }
    }

    /**
     * Native-UI light investigation: clears all logcat buffers through the shell-uid ADB so
     * the next capture contains only the action performed in BYD's own tablet UI.
     */
    fun clearSystemLogForNativeLight() {
        if (_uiState.value.autoserviceDiagnosticRunning) return
        _uiState.update { it.copy(autoserviceDiagnosticRunning = true) }
        viewModelScope.launch {
            ensureDiagnosticLogRecording()
            val connected = ensureDiagnosticAdb()
            val ok = connected && runCatching { adbOnDeviceClient.clearSystemLogBuffers() }.getOrDefault(false)
            val line = when {
                !connected -> "SYSLOG: ADB не подключён"
                ok -> "SYSLOG: очищено; нажмите кнопку плафонов в штатном планшете, затем «СНЯТЬ ЛОГ»"
                else -> "SYSLOG: не удалось очистить системный лог"
            }
            Log.i(DIAG_TAG, line)
            _uiState.update { state ->
                state.copy(
                    adbStatus = if (connected) AdbStatus.CONNECTED else state.adbStatus,
                    autoserviceDiagnosticRunning = false,
                    autoserviceDiagnosticLog = (listOf(line) + state.autoserviceDiagnosticLog).take(160),
                )
            }
        }
    }

    /**
     * Native-UI light investigation: grabs BYD framework log lines (featureID/events) written
     * since the last clear, so the fid used by the tablet's own lamp control can be identified.
     */
    fun captureSystemLogForNativeLight() {
        if (_uiState.value.autoserviceDiagnosticRunning) return
        _uiState.update { it.copy(autoserviceDiagnosticRunning = true) }
        viewModelScope.launch {
            ensureDiagnosticLogRecording()
            val connected = ensureDiagnosticAdb()
            val raw = if (connected) {
                runCatching { adbOnDeviceClient.captureBydSystemLog() }.getOrNull()
            } else {
                null
            }
            val lines = raw.orEmpty().lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(90)
                .toList()
            val header = when {
                !connected -> "SYSLOG: ADB не подключён"
                raw == null -> "SYSLOG: нет ответа ADB"
                else -> "SYSLOG: строк BYD=${lines.size}"
            }
            Log.i(DIAG_TAG, header)
            lines.forEachIndexed { index, text ->
                Log.i(DIAG_TAG, "BYDLOG[${index + 1}] ${text.take(400)}")
            }
            val entry = listOf(header) +
                lines.mapIndexed { index, text -> "BYDLOG[${index + 1}] ${text.take(400)}" }
            _uiState.update { state ->
                state.copy(
                    adbStatus = if (connected) AdbStatus.CONNECTED else state.adbStatus,
                    autoserviceDiagnosticRunning = false,
                    autoserviceDiagnosticLog = (entry + state.autoserviceDiagnosticLog).take(160),
                )
            }
        }
    }

    fun clearAutoserviceDiagnosticLog() {
        _uiState.update { it.copy(autoserviceDiagnosticLog = emptyList()) }
    }

    private suspend fun ensureDiagnosticAdb(): Boolean = runCatching {
        adbOnDeviceClient.isConnected() || adbOnDeviceClient.connect().isSuccess
    }.getOrDefault(false)

    private suspend fun ensureDiagnosticLogRecording() {
        if (LogRecorder.isRecording.value) return
        val started = runCatching {
            withContext(Dispatchers.IO) { LogRecorder.start(appContext) }
        }.getOrDefault(false)
        if (started) {
            // Give `logcat -f` a moment to open the file before the first action logs its lines.
            delay(200)
            Log.i(DIAG_TAG, "LOG recording started")
        } else {
            Log.w(DIAG_TAG, "LOG recording failed to start")
        }
    }

    private suspend fun diagnosticEnvironmentLine(): String = withContext(Dispatchers.IO) {
        fun prop(name: String): String = runCatching {
            val proc = ProcessBuilder("getprop", name).redirectErrorStream(true).start()
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            text.trim()
        }.getOrDefault("").ifBlank { "?" }

        "ENV app=${getVersion()} product=${Build.PRODUCT} device=${Build.DEVICE} " +
            "model=${Build.MODEL} android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} " +
            "carType=${prop("persist.sys.car.type")} protocol=${prop("sys.car.protocol")}"
    }

    /**
     * Records gear and speed at the moment of a test action so the saved log shows whether a
     * command was sent while parked or in motion. Read-only; never blocks the action itself.
     */
    private suspend fun diagnosticMotionLine(connected: Boolean): String {
        if (!connected) return "MOTION unavailable=no-adb"
        val reads = listOf(
            AutoserviceRead(FidRegistry.TX_GET_INT, FidRegistry.DEV_GEARBOX, FidRegistry.FID_GEAR),
            AutoserviceRead(FidRegistry.TX_GET_FLOAT, FidRegistry.DEV_SPEED, FidRegistry.FID_SPEED),
        )
        val values = runCatching { adbOnDeviceClient.execAutoserviceReads(reads) }.getOrNull()
            ?: return "MOTION unavailable=no-response"
        return "MOTION gear=${values.getOrNull(0) ?: "null"} " +
            "speed_kmh=${formatSpeed(values.getOrNull(1))}"
    }

    private fun formatSpeed(bits: Int?): String =
        bits?.let { String.format(Locale.US, "%.1f", Float.fromBits(it)) } ?: "null"

    private suspend fun executeDiagnosticAction(
        action: AutoserviceActuation,
        connected: Boolean,
    ): String {
        val result = if (connected) {
            runCatching { adbOnDeviceClient.executeAutoserviceActuation(action) }.getOrNull()
        } else {
            null
        }
        if (connected && result != null && result.accepted && result.verified == false) {
            val read = action.readBack
            val expected = action.expectedReadBack
            if (read != null && expected != null) {
                var observed = result.observedValue
                repeat(DIAG_READ_RETRY_ATTEMPTS) { attempt ->
                    delay(DIAG_READ_RETRY_DELAY_MS)
                    val fresh = runCatching {
                        adbOnDeviceClient.execAutoserviceReads(listOf(read))
                    }.getOrNull()?.firstOrNull()
                    if (fresh != null) observed = fresh
                    if (fresh == expected) {
                        return "${action.name}: OK, read-back=$fresh (после задержки " +
                            "${(attempt + 1) * DIAG_READ_RETRY_DELAY_MS} мс)"
                    }
                }
                return "${action.name}: запись принята, read-back=$observed — НЕ СОВПАЛ (после повторов)"
            }
        }
        return when {
            !connected -> "${action.name}: ADB не подключён"
            result == null -> "${action.name}: нет ответа autoservice"
            !result.accepted -> "${action.name}: Binder отклонил запись — ${result.refusedReply ?: "нет ответа"}"
            result.verified == true -> "${action.name}: OK, read-back=${result.observedValue}"
            result.verified == false -> "${action.name}: запись принята, read-back=${result.observedValue} — НЕ СОВПАЛ"
            else -> "${action.name}: запись принята; read-back отсутствует (недоступен или не задан)"
        }
    }

    /**
     * Re-checks the shell-uid survival daemon + its watchdog over on-device ADB.
     * No-op (stays as-is) if ADB isn't connected yet — there is nothing to check.
     */
    fun refreshDaemonStatus() {
        _uiState.update { it.copy(daemonStatus = DaemonStatus.CHECKING) }
        viewModelScope.launch {
            if (!runCatching { adbOnDeviceClient.isConnected() }.getOrDefault(false)) {
                _uiState.update { it.copy(daemonStatus = DaemonStatus.UNKNOWN) }
                return@launch
            }
            val running = runCatching { adbOnDeviceClient.isCommandDaemonRunning() }.getOrDefault(false)
            val watchdog = runCatching { adbOnDeviceClient.isCommandDaemonWatchdogRunning() }.getOrDefault(false)
            _uiState.update {
                it.copy(
                    daemonStatus = when {
                        running && watchdog -> DaemonStatus.RUNNING
                        running -> DaemonStatus.RUNNING_NO_WATCHDOG
                        else -> DaemonStatus.NOT_RUNNING
                    },
                )
            }
        }
    }

    /**
     * Manual "install / run daemon" button: connects on-device ADB if needed,
     * deploys the bundled launcher, and (re)launches the daemon + watchdog — the
     * same sequence TrackingService runs automatically on every service start,
     * exposed here so the user can retrigger it without a service restart (e.g.
     * right after enabling wireless ADB debugging for the first time, or after
     * the daemon was killed and never came back).
     */
    fun installDaemon() {
        if (_uiState.value.daemonStatus == DaemonStatus.INSTALLING) return
        _uiState.update { it.copy(daemonStatus = DaemonStatus.INSTALLING) }
        viewModelScope.launch {
            val result = runCatching { adbOnDeviceClient.ensureCommandDaemonRunning() }.getOrNull()
            if (result == null || !result.adbConnected) {
                _uiState.update { it.copy(daemonStatus = DaemonStatus.INSTALL_FAILED) }
                return@launch
            }
            _uiState.update { it.copy(adbStatus = AdbStatus.CONNECTED) }
            if (result.launchAttempted) {
                // setsid detaches the launcher immediately; give it a moment to fork
                // the daemon before re-checking pidof.
                kotlinx.coroutines.delay(1500)
            }
            val running = runCatching { adbOnDeviceClient.isCommandDaemonRunning() }
                .getOrDefault(result.daemonRunning)
            val watchdog = runCatching { adbOnDeviceClient.isCommandDaemonWatchdogRunning() }
                .getOrDefault(result.watchdogRunning)
            _uiState.update {
                it.copy(
                    daemonStatus = when {
                        running && watchdog -> DaemonStatus.RUNNING
                        running -> DaemonStatus.RUNNING_NO_WATCHDOG
                        else -> DaemonStatus.INSTALL_FAILED
                    },
                )
            }
        }
    }

    /** Hide the storage diagnostics report. */
    fun clearDiagnosticLog() {
        _uiState.update { it.copy(diagnosticLog = null) }
    }

    /** Run full diagnostics: BYD storage, our DB, DiPlus API, permissions. */
    fun runDiagnostics() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(diagnosticLog = "Диагностика...") }

            val sb = StringBuilder()
            val sdf = SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US)

            // 1. Permissions
            sb.appendLine("=== Разрешения ===")
            val perms = listOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            )
            for (perm in perms) {
                val granted = ContextCompat.checkSelfPermission(appContext, perm) ==
                    PackageManager.PERMISSION_GRANTED
                val name = perm.substringAfterLast(".")
                sb.appendLine("$name: ${if (granted) "✓" else "✗"}")
            }

            // 2. BYD energydata
            try {
                val bydReport = energyDataReader.diagnose()
                sb.appendLine()
                sb.append(bydReport)
            } catch (e: Exception) {
                sb.appendLine("\nОШИБКА BYD: ${e.message}")
            }

            // 3. Our database
            sb.appendLine("\n=== Наша база данных ===")
            try {
                val trips = tripRepository.getAllTrips().first()
                val charges = chargeRepository.getAllCharges().first()
                val drainCount = idleDrainDao.getCount()
                val drainKwh = idleDrainDao.getTotalKwh()
                sb.appendLine("Поездок: ${trips.size}")
                sb.appendLine("Зарядок: ${charges.size}")
                sb.appendLine("Стоянок (idle drain): $drainCount (%.2f кВт·ч)".format(drainKwh))

                if (trips.isNotEmpty()) {
                    sb.appendLine("\nПоследние 5 поездок:")
                    trips.take(5).forEach { t ->
                        val startFmt = sdf.format(Date(t.startTs))
                        val endFmt = t.endTs?.let { sdf.format(Date(it)) } ?: "null"
                        sb.appendLine("#${t.id}: $startFmt – $endFmt")
                        sb.appendLine("  km=${t.distanceKm ?: "-"}, kwh=${t.kwhConsumed ?: "-"}, " +
                            "soc=${t.socStart ?: "-"}→${t.socEnd ?: "-"}, " +
                            "speed=${t.avgSpeedKmh?.let { "%.0f".format(it) } ?: "-"}")
                        sb.appendLine("  raw: start=${t.startTs}, end=${t.endTs ?: "null"}")
                    }
                }
            } catch (e: Exception) {
                sb.appendLine("ОШИБКА: ${e.message}")
            }

            // 4. DiPlus API
            sb.appendLine("\n=== DiPlus API ===")
            try {
                val testTemplate = "SOC:{电量百分比}|Speed:{车速}|Mileage:{里程}"
                val httpUrl = okhttp3.HttpUrl.Builder()
                    .scheme("http").host("127.0.0.1").port(8988)
                    .addPathSegments("api/getDiPars")
                    .addQueryParameter("text", testTemplate)
                    .build()
                val testClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val resp = testClient.newCall(
                    okhttp3.Request.Builder().url(httpUrl).build()
                ).execute()
                val body = resp.body?.string() ?: "(пустое тело)"
                sb.appendLine("HTTP ${resp.code}: $body")
            } catch (e: java.net.ConnectException) {
                sb.appendLine("Соединение отклонено — DiPlus не запущен")
            } catch (e: java.net.SocketTimeoutException) {
                sb.appendLine("Таймаут соединения")
            } catch (e: Exception) {
                sb.appendLine("${e.javaClass.simpleName}: ${e.message}")
            }

            _uiState.update { it.copy(diagnosticLog = sb.toString()) }
        }
    }

    private fun readBootInfo(): String? {
        return try {
            val prefs = appContext.getSharedPreferences(BootReceiver.PREFS_NAME, Context.MODE_PRIVATE)
            val ts = prefs.getLong(BootReceiver.KEY_LAST_BOOT_TS, 0L)
            if (ts == 0L) return null
            val method = prefs.getString(BootReceiver.KEY_LAST_BOOT_METHOD, "?") ?: "?"
            val sdf = SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US)
            "${sdf.format(Date(ts))} ($method)"
        } catch (_: Exception) { null }
    }

    private fun readChainLog(): String? {
        return try {
            val prefs = appContext.getSharedPreferences(BootReceiver.PREFS_NAME, Context.MODE_PRIVATE)
            val log = prefs.getString(BootReceiver.KEY_CHAIN_LOG, null)
            if (log.isNullOrBlank()) null else log
        } catch (_: Exception) { null }
    }

    fun toggleCloudSync(enabled: Boolean) {
        _uiState.update { it.copy(cloudSyncEnabled = enabled) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_ENABLED, enabled.toString())
        }
    }

    fun updateCloudSyncUrl(value: String) {
        _uiState.update { it.copy(cloudSyncUrl = value) }
    }

    fun updateCloudSyncApiKey(value: String) {
        _uiState.update { it.copy(cloudSyncApiKey = value) }
    }

    fun updateCloudSyncLinkCode(value: String) {
        _uiState.update { it.copy(cloudSyncLinkCode = value.filter { ch -> ch.isDigit() }.take(6)) }
    }

    fun toggleCloudSyncAdvanced() {
        _uiState.update { it.copy(cloudSyncAdvancedOpen = !it.cloudSyncAdvancedOpen) }
    }

    fun redeemVoltflowLinkCode() {
        val state = _uiState.value
        if (state.cloudSyncLinkCode.length != 6) {
            _uiState.update {
                it.copy(
                    cloudSyncStatus = cloudText(
                        "Введите 6-значный код из VoltFlow",
                        "Увядзіце 6-значны код з VoltFlow",
                        "Enter the 6-digit code from VoltFlow",
                    ),
                    cloudSyncStatusIsError = true,
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    cloudSyncLinking = true,
                    cloudSyncStatus = cloudText(
                        "Подключение к VoltFlow…",
                        "Падключэнне да VoltFlow…",
                        "Connecting to VoltFlow…",
                    ),
                    cloudSyncStatusIsError = false,
                )
            }

            val telemetryUrl = state.cloudSyncUrl.trim().ifBlank { SettingsRepository.DEFAULT_CLOUD_SYNC_URL }
            when (val result = voltflowLinkClient.redeem(telemetryUrl, state.cloudSyncLinkCode)) {
                is VoltflowLinkResult.Success -> {
                    settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_API_KEY, result.apiKey)
                    settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_URL, result.endpointUrl)
                    _uiState.update {
                        it.copy(
                            cloudSyncApiKey = result.apiKey,
                            cloudSyncUrl = result.endpointUrl,
                            cloudSyncLinkCode = "",
                            cloudSyncLinking = false,
                            cloudSyncStatus = cloudText(
                                "VoltFlow подключен. Сохраните настройки или отправьте тест.",
                                "VoltFlow падключаны. Захавайце налады або адправіць тэст.",
                                "VoltFlow linked. Save settings or send a test.",
                            ),
                            cloudSyncStatusIsError = false,
                        )
                    }
                    if (state.cloudSyncVehicleId.trim().isNotBlank()) {
                        sendCloudTestPayload()
                    }
                }
                is VoltflowLinkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            cloudSyncLinking = false,
                            cloudSyncStatus = cloudText(
                                "Ошибка подключения: ${result.message}",
                                "Памылка падключэння: ${result.message}",
                                "Link failed: ${result.message}",
                            ),
                            cloudSyncStatusIsError = true,
                        )
                    }
                }
            }
        }
    }

    fun updateCloudSyncVehicleId(value: String) {
        _uiState.update { it.copy(cloudSyncVehicleId = value) }
    }

    fun updateAppLanguage(value: String) {
        val language = when (value) {
            SettingsRepository.LANGUAGE_RU -> SettingsRepository.LANGUAGE_RU
            SettingsRepository.LANGUAGE_EN -> SettingsRepository.LANGUAGE_EN
            else -> SettingsRepository.LANGUAGE_BE
        }
        _uiState.update { it.copy(appLanguage = language) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_APP_LANGUAGE, language)
        }
    }

    fun toggleCloudSyncWifiOnly(enabled: Boolean) {
        _uiState.update { it.copy(cloudSyncWifiOnly = enabled) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_WIFI_ONLY, enabled.toString())
        }
    }

    fun toggleCloudSyncOmitGps(enabled: Boolean) {
        _uiState.update { it.copy(cloudSyncOmitGps = enabled) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_OMIT_GPS, enabled.toString())
        }
    }

    fun toggleCloudSocFromCar(fromCar: Boolean) {
        _uiState.update { it.copy(cloudSocFromCar = fromCar) }
        viewModelScope.launch {
            val preference = if (fromCar) CloudSocPreference.AUTOSERVICE_FIRST else CloudSocPreference.DIPLUS_FIRST
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SOC_SOURCE, preference.wireName)
        }
    }

    /** One of two: true = data from the car directly (autoservice), false = from di+. */
    fun setCarTelemetrySource(fromCar: Boolean) {
        _uiState.update { it.copy(carTelemetrySource = fromCar) }
        viewModelScope.launch {
            settingsRepository.setCarTelemetrySource(fromCar)
        }
    }

    fun toggleCloudSyncKeepWifiAwake(enabled: Boolean) {
        _uiState.update { it.copy(cloudSyncKeepWifiAwake = enabled) }
        viewModelScope.launch {
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_KEEP_WIFI_AWAKE, enabled.toString())
        }
    }

    fun saveCloudSyncSettings() {
        val state = _uiState.value
        viewModelScope.launch {
            val url = state.cloudSyncUrl.trim().ifBlank { SettingsRepository.DEFAULT_CLOUD_SYNC_URL }
            val vehicleId = state.cloudSyncVehicleId.trim()
            val enabled = state.cloudSyncEnabled &&
                url.startsWith("https://", ignoreCase = true) &&
                vehicleId.isNotBlank()
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_URL, url)
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_API_KEY, state.cloudSyncApiKey)
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_VEHICLE_ID, vehicleId)
            settingsRepository.setString(
                SettingsRepository.KEY_CLOUD_SYNC_INTERVAL_SEC,
                SettingsRepository.DEFAULT_CLOUD_SYNC_INTERVAL_SEC,
            )
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_WIFI_ONLY, state.cloudSyncWifiOnly.toString())
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_OMIT_GPS, state.cloudSyncOmitGps.toString())
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_KEEP_WIFI_AWAKE, state.cloudSyncKeepWifiAwake.toString())
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_ENABLED, enabled.toString())
            val statusIsError = url.isBlank() ||
                !url.startsWith("https://", ignoreCase = true) ||
                vehicleId.isBlank()
            val status = if (url.isBlank()) {
                cloudText("Endpoint URL пустой", "Endpoint URL пусты", "Endpoint URL is empty")
            } else if (!url.startsWith("https://", ignoreCase = true)) {
                cloudText("Endpoint должен начинаться с https://", "Endpoint мусіць пачынацца з https://", "Endpoint must start with https://")
            } else if (vehicleId.isBlank()) {
                cloudText("Укажите имя авто", "Увядзіце імя аўто", "Enter the car name")
            } else {
                cloudText("Сохранено", "Захавана", "Saved")
            }
            _uiState.update {
                it.copy(
                    cloudSyncEnabled = enabled,
                    cloudSyncUrl = url,
                    cloudSyncStatus = status,
                    cloudSyncStatusIsError = statusIsError,
                )
            }
        }
    }

    fun sendCloudTestPayload() {
        val state = _uiState.value
        viewModelScope.launch {
            val url = state.cloudSyncUrl.trim().ifBlank { SettingsRepository.DEFAULT_CLOUD_SYNC_URL }
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_URL, url)
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_API_KEY, state.cloudSyncApiKey)
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_VEHICLE_ID, state.cloudSyncVehicleId.trim())
            settingsRepository.setString(
                SettingsRepository.KEY_CLOUD_SYNC_INTERVAL_SEC,
                SettingsRepository.DEFAULT_CLOUD_SYNC_INTERVAL_SEC,
            )
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_WIFI_ONLY, state.cloudSyncWifiOnly.toString())
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_OMIT_GPS, state.cloudSyncOmitGps.toString())
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_KEEP_WIFI_AWAKE, state.cloudSyncKeepWifiAwake.toString())
            val canEnableLiveSync = url.startsWith("https://", ignoreCase = true) &&
                state.cloudSyncVehicleId.trim().isNotBlank()
            settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_ENABLED, canEnableLiveSync.toString())
            val snapshot = VehicleTelemetrySnapshot.from(
                data = TrackingService.lastData.value,
                battery = null,
                charging = null,
                enginePowerKw = null,
                capturedAtMs = System.currentTimeMillis(),
                rangeEstKm = TrackingService.lastRangeKm.value,
                currentTripDistanceKm = TrackingService.tripDistanceKm.value,
                currentTripConsumptionKwh100km = null,
                location = if (hasFineLocationPermission()) TrackingService.lastLocation.value else null,
                socPreference = settingsRepository.getCloudSocPreference(),
            )
            _uiState.update { it.copy(cloudSyncStatus = cloudText("Отправка теста...", "Адпраўка тэсту...", "Sending test..."), cloudSyncStatusIsError = false) }
            val result = cloudTelemetrySender?.sendTest(snapshot)
                ?: Result.failure(IllegalStateException(cloudText("Cloud sender недоступен", "Cloud sender недаступны", "Cloud sender is unavailable")))
            if (result.isFailure && !state.cloudSyncEnabled) {
                settingsRepository.setString(SettingsRepository.KEY_CLOUD_SYNC_ENABLED, "false")
            }
            _uiState.update {
                it.copy(
                    cloudSyncEnabled = result.isSuccess && canEnableLiveSync,
                    cloudSyncStatusIsError = result.isFailure,
                    cloudSyncUrl = url,
                    cloudSyncStatus = result.fold(
                        onSuccess = {
                            val diagnostics = cloudTestDiagnostics(snapshot)
                            val backend = backendAckDiagnostics(it)
                            cloudText(
                                "Тест OK: ${formatTs(System.currentTimeMillis())}; live sync включен; sent: $diagnostics; backend: $backend",
                                "Тэст OK: ${formatTs(System.currentTimeMillis())}; live sync уключаны; sent: $diagnostics; backend: $backend",
                                "Test OK: ${formatTs(System.currentTimeMillis())}; live sync enabled; sent: $diagnostics; backend: $backend",
                            )
                        },
                        onFailure = { e ->
                            cloudText(
                                "Ошибка синхронизации: ${e.message ?: "ошибка"}",
                                "Памылка сінхранізацыі: ${e.message ?: "памылка"}",
                                "Sync failed: ${e.message ?: "error"}",
                            )
                        },
                    )
                )
            }
        }
    }

    private fun cloudTestDiagnostics(snapshot: VehicleTelemetrySnapshot): String {
        val data = snapshot.diPlusData
        val hasDiPlus = data != null
        val hasCells = snapshot.cellVoltageMinV != null &&
            snapshot.cellVoltageMaxV != null &&
            snapshot.cellDeltaV != null
        val hasTpms = listOf(
            data?.tirePressFL,
            data?.tirePressFR,
            data?.tirePressRL,
            data?.tirePressRR,
        ).any { it != null }
        val hasDoorsWindows = listOf(
            data?.doorFL,
            data?.doorFR,
            data?.doorRL,
            data?.doorRR,
            data?.windowFL,
            data?.windowFR,
            data?.windowRL,
            data?.windowRR,
            data?.trunk,
            data?.hood,
        ).any { it != null }
        val hasClimate = listOf(
            data?.insideTemp,
            data?.acStatus,
            data?.acTemp,
            data?.fanLevel,
            data?.acCirc,
            data?.exteriorTemp,
        ).any { it != null }
        val hasLocation = snapshot.location != null
        val hasCore = snapshot.soc != null || snapshot.speedKmh != null || snapshot.odometerKm != null
        val cellText = if (hasCells) {
            "cells ${"%.3f".format(snapshot.cellDeltaV ?: 0.0)}V"
        } else {
            "cells missing"
        }
        return listOf(
            "core ${if (hasCore) "OK" else "missing"}",
            "diplus ${if (hasDiPlus) "OK" else "missing"}",
            cellText,
            "tpms ${if (hasTpms) "OK" else "missing"}",
            "doors/windows ${if (hasDoorsWindows) "OK" else "missing"}",
            "climate ${if (hasClimate) "OK" else "missing"}",
            "gps ${if (hasLocation) "OK" else "missing"}",
        ).joinToString(", ")
    }

    private fun backendAckDiagnostics(responseBody: String?): String {
        val ack = CloudTelemetryAckParser.parse(responseBody, sentCount = 1)
        val delivery = ack.formatDiagnostics()
        val body = responseBody?.trim().orEmpty()
        if (body.isBlank()) return "empty ack"
        return runCatching {
            val json = JSONObject(body)
            val ok = json.optBoolean("ok", json.optBoolean("success", true))
            val persisted = json.optJSONObject("persisted")
                ?: json.optJSONObject("saved")
                ?: json.optJSONObject("sample")
                ?: json.optJSONObject("data")
                ?: json
            val hasDiPlus = findNonEmptyObject(persisted, "diplus")
            val hasCellDelta = findNonNull(persisted, "diplus_cell_delta_v") ||
                findNonNull(persisted, "cell_delta_v")
            val hasCellMin = findNonNull(persisted, "diplus_min_cell_voltage_v") ||
                findNonNull(persisted, "cell_voltage_min_v") ||
                findNonNull(persisted, "min_cell_voltage_v")
            val hasCellMax = findNonNull(persisted, "diplus_max_cell_voltage_v") ||
                findNonNull(persisted, "cell_voltage_max_v") ||
                findNonNull(persisted, "max_cell_voltage_v")
            "delivery $delivery; ok=$ok, db diplus ${if (hasDiPlus) "OK" else "missing"}, db cells ${if (hasCellMin && hasCellMax && hasCellDelta) "OK" else "missing"}"
        }.getOrElse {
            "delivery $delivery; raw ${body.take(160)}"
        }
    }

    private fun findNonNull(value: Any?, key: String): Boolean {
        return when (value) {
            is JSONObject -> {
                if (value.has(key) && !value.isNull(key)) {
                    true
                } else {
                    value.keys().asSequence().any { findNonNull(value.opt(it), key) }
                }
            }
            is JSONArray -> (0 until value.length()).any { findNonNull(value.opt(it), key) }
            else -> false
        }
    }

    private fun findNonEmptyObject(value: Any?, key: String): Boolean {
        return when (value) {
            is JSONObject -> {
                val direct = value.opt(key)
                if (direct is JSONObject && direct.length() > 0) {
                    true
                } else {
                    value.keys().asSequence().any { findNonEmptyObject(value.opt(it), key) }
                }
            }
            is JSONArray -> (0 until value.length()).any { findNonEmptyObject(value.opt(it), key) }
            else -> false
        }
    }

    private suspend fun formatCloudSyncStatus(): Pair<String, Boolean>? {
        val ts = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_LAST_TS, "0").toLongOrNull() ?: 0L
        if (ts <= 0L) return null
        val ok = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_LAST_OK, "false") == "true"
        val message = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_LAST_ERROR, "")
        val ack = settingsRepository.getString(SettingsRepository.KEY_CLOUD_SYNC_LAST_ACK, "")
        val language = settingsRepository.getString(
            SettingsRepository.KEY_APP_LANGUAGE,
            SettingsRepository.DEFAULT_APP_LANGUAGE,
        )
        val prefix = when (language) {
            SettingsRepository.LANGUAGE_RU -> if (ok) "Синхронизация OK" else "Ошибка синхронизации"
            SettingsRepository.LANGUAGE_EN -> if (ok) "Sync OK" else "Sync failed"
            else -> if (ok) "Сінхранізацыя OK" else "Памылка сінхранізацыі"
        }
        val text = buildString {
            append("$prefix: ${formatTs(ts)}")
            if (ack.isNotBlank()) append("; $ack")
            if (!ok && message.isNotBlank()) append(" ($message)")
        }
        return text to !ok
    }

    private fun cloudText(ru: String, be: String, en: String): String =
        when (_uiState.value.appLanguage) {
            SettingsRepository.LANGUAGE_RU -> ru
            SettingsRepository.LANGUAGE_EN -> en
            else -> be
        }

    private fun formatTs(ts: Long): String =
        SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US).format(Date(ts))

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
}
