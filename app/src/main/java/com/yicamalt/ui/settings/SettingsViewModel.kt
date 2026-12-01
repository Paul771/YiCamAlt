// FILE: SettingsViewModel.kt
// VERSION: 0.7.0
// START_MODULE_CONTRACT
//   PURPOSE: Settings screen view-model: view/edit runtime API base URL override, local notification preferences
//     (global, per-camera, quiet hours), MIUI onboarding flag, polling status, plus debug probes.
//   SCOPE: read/write base URL override; manage NotificationUiState (global toggle, per-camera toggles,
//     quiet hours, WorkInfo + last poll status) and miuiOnboardingDone; run debug-only EndpointProbe, P2P check, and AlertProbe.
//   DEPENDS: M-CONFIG (ConfigModule, SettingsStore), M-HTTP, M-DEBUG-PROBE, M-P2P-NATIVE, M-MEDIA-RENDER,
//     M-CAMERA-LIST (CameraListPort), M-PUSH (EventPollScheduler)
//   LINKS: M-CONFIG, M-HTTP, M-DEBUG-PROBE, M-P2P-NATIVE, M-MEDIA-RENDER, M-PUSH, M-ONBOARDING, NOTF-03, NOTF-05, T-09-05
//   ROLE: UI
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.yicamalt.camera.CameraListPort
import com.yicamalt.config.ConfigModule
import com.yicamalt.config.SettingsStore
import com.yicamalt.debug.AlertProbe
import com.yicamalt.debug.EndpointProbe
import com.yicamalt.media.DecoderCatalog
import com.yicamalt.media.DecoderChoice
import com.yicamalt.network.HttpClientModule
import com.yicamalt.p2p.LoadState
import com.yicamalt.p2p.NativeLibs
import com.yicamalt.p2p.PpppRuntime
import com.yicamalt.p2p.RuntimeState
import com.yicamalt.push.EventPollScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

// START_MODULE_MAP
//   CameraNotificationItem - UI model for per-camera notification toggle (deviceId, name, enabled).
//   NotificationUiState - combined notification prefs, camera toggles, quiet hours, and polling status.
//   SettingsViewModel - exposes base URL, notification prefs/polling status, and debug probes.
//   formatNativeCheck - builds the single value-free P2P check line.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.7.0 - Phase 09-03 (NOTF-05): added miuiOnboardingDone StateFlow and markMiuiOnboardingDone().
//   PREV_CHANGE: v0.6.0 - Phase 09-02 (NOTF-03, NOTF-05): added NotificationUiState, per-camera/quiet-hours
//     actions, and EventPollScheduler WorkInfo observation.
//   OLDER_CHANGE: v0.5.0 - GSD plan 05-00: debug alert probe (runAlertProbe), once per press, ignored while running.
//   OLDER_CHANGE: v0.4.0 - GSD plan 02-03: debug P2P check (criterion 1/4). One line: libs, ABI, PPPP API hex,
//     init code, TUTK libs, avc/hevc decoder names with hw/sw. Native calls run on PpppRuntime's own thread.
//   OLDEST_CHANGE: v0.3.0 - CAM-02: saveBaseUrl stores a MANUAL server (ConfigModule.setManualBaseUrl).
// END_CHANGE_SUMMARY

data class CameraNotificationItem(
    val deviceId: String,
    val name: String,
    val enabled: Boolean,
)

data class NotificationUiState(
    val notificationsEnabled: Boolean = true,
    val cameras: List<CameraNotificationItem> = emptyList(),
    val quietHoursEnabled: Boolean = false,
    val quietStartMin: Int = 23 * 60,
    val quietEndMin: Int = 7 * 60,
    val lastPollMs: Long? = null,
    val lastPollResult: String? = null,
    val workerState: WorkInfo.State? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val config: ConfigModule,
    private val httpClient: HttpClientModule,
    private val endpointProbe: EndpointProbe,
    private val nativeLibs: NativeLibs,
    private val ppppRuntime: PpppRuntime,
    private val alertProbe: AlertProbe,
    private val settingsStore: SettingsStore,
    private val cameraListPort: CameraListPort,
    private val eventPollScheduler: EventPollScheduler,
) : ViewModel() {

    private val _notificationState = MutableStateFlow(
        NotificationUiState(
            notificationsEnabled = settingsStore.isNotificationsEnabled(),
            quietHoursEnabled = settingsStore.isQuietHoursEnabled(),
            quietStartMin = settingsStore.getQuietStartMinutes(),
            quietEndMin = settingsStore.getQuietEndMinutes(),
            lastPollMs = settingsStore.getLastPollMs(),
            lastPollResult = settingsStore.getLastPollResult(),
        ),
    )
    val notificationState: StateFlow<NotificationUiState> = _notificationState.asStateFlow()

    init {
        refreshCameras()
        viewModelScope.launch {
            runCatching {
                eventPollScheduler.observeWorkInfo().collect { infos ->
                    val state = infos.firstOrNull()?.state
                    _notificationState.update {
                        it.copy(
                            workerState = state,
                            lastPollMs = settingsStore.getLastPollMs(),
                            lastPollResult = settingsStore.getLastPollResult(),
                        )
                    }
                }
            }
        }
    }

    private val _alertProbeResults = MutableStateFlow<List<String>?>(null)
    val alertProbeResults: StateFlow<List<String>?> = _alertProbeResults.asStateFlow()

    private val _alertProbeRunning = MutableStateFlow(false)
    val alertProbeRunning: StateFlow<Boolean> = _alertProbeRunning.asStateFlow()

    private val _nativeCheck = MutableStateFlow<String?>(null)
    val nativeCheck: StateFlow<String?> = _nativeCheck.asStateFlow()

    private val _nativeCheckRunning = MutableStateFlow(false)
    val nativeCheckRunning: StateFlow<Boolean> = _nativeCheckRunning.asStateFlow()

    private val _baseUrl = MutableStateFlow(manualBaseUrlOrEmpty())
    val baseUrl: StateFlow<String> = _baseUrl.asStateFlow()

    private val _probeResults = MutableStateFlow<List<String>?>(null)
    val probeResults: StateFlow<List<String>?> = _probeResults.asStateFlow()

    private val _probeRunning = MutableStateFlow(false)
    val probeRunning: StateFlow<Boolean> = _probeRunning.asStateFlow()

    private val _miuiOnboardingDone = MutableStateFlow(settingsStore.isMiuiOnboardingDone())
    val miuiOnboardingDone: StateFlow<Boolean> = _miuiOnboardingDone.asStateFlow()

    // START_CONTRACT: markMiuiOnboardingDone
    //   PURPOSE: Persist completion of the first-run MIUI/background permissions onboarding dialog.
    //   INPUTS: none
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates SettingsStore.setMiuiOnboardingDone(true) and miuiOnboardingDone StateFlow
    //   LINKS: M-ONBOARDING, NOTF-05
    // END_CONTRACT: markMiuiOnboardingDone
    fun markMiuiOnboardingDone() {
        // START_BLOCK_MIUI_ONBOARDING
        settingsStore.setMiuiOnboardingDone(true)
        _miuiOnboardingDone.value = true
        Timber.d("[Settings][onboarding][BLOCK_MIUI_ONBOARDING] done=true")
        // END_BLOCK_MIUI_ONBOARDING
    }

    /** Persist a manual server (blank = automatic selection); M-HTTP resolves it on the very next request. */
    fun saveBaseUrl(url: String) {
        // START_BLOCK_SAVE_BASE_URL
        config.setManualBaseUrl(url)
        httpClient.rebuild()
        _baseUrl.value = manualBaseUrlOrEmpty()
        // END_BLOCK_SAVE_BASE_URL
    }

    // START_CONTRACT: setNotificationsEnabled
    //   PURPOSE: Toggle global local event notifications and schedule/cancel WorkManager polling.
    //   INPUTS: { enabled: Boolean }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates SettingsStore, calls EventPollScheduler.ensureScheduled() or cancel()
    //   LINKS: NOTF-03, EventPollScheduler
    // END_CONTRACT: setNotificationsEnabled
    fun setNotificationsEnabled(enabled: Boolean) {
        // START_BLOCK_TOGGLE_NOTIFICATIONS
        settingsStore.setNotificationsEnabled(enabled)
        if (enabled) eventPollScheduler.ensureScheduled() else eventPollScheduler.cancel()
        _notificationState.update { it.copy(notificationsEnabled = enabled) }
        Timber.d("[Settings][notifications][BLOCK_TOGGLE_NOTIFICATIONS] enabled=%s", enabled)
        // END_BLOCK_TOGGLE_NOTIFICATIONS
    }

    // START_CONTRACT: setCameraNotificationEnabled
    //   PURPOSE: Toggle local notifications for a specific camera.
    //   INPUTS: { deviceId: String, enabled: Boolean }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates SettingsStore disabled camera set and notificationState
    //   LINKS: NOTF-03, T-09-05
    // END_CONTRACT: setCameraNotificationEnabled
    fun setCameraNotificationEnabled(deviceId: String, enabled: Boolean) {
        // START_BLOCK_TOGGLE_CAMERA_NOTIFICATION
        settingsStore.setCameraNotificationEnabled(deviceId, enabled)
        _notificationState.update { state ->
            state.copy(
                cameras = state.cameras.map { cam ->
                    if (cam.deviceId == deviceId) cam.copy(enabled = enabled) else cam
                },
            )
        }
        Timber.d("[Settings][notifications][BLOCK_TOGGLE_CAMERA_NOTIFICATION] enabled=%s", enabled)
        // END_BLOCK_TOGGLE_CAMERA_NOTIFICATION
    }

    // START_CONTRACT: setQuietHoursEnabled
    //   PURPOSE: Enable or disable quiet hours suppression.
    //   INPUTS: { enabled: Boolean }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: updates SettingsStore and notificationState
    //   LINKS: NOTF-03
    // END_CONTRACT: setQuietHoursEnabled
    fun setQuietHoursEnabled(enabled: Boolean) {
        // START_BLOCK_TOGGLE_QUIET_HOURS
        settingsStore.setQuietHoursEnabled(enabled)
        _notificationState.update { it.copy(quietHoursEnabled = enabled) }
        Timber.d("[Settings][notifications][BLOCK_TOGGLE_QUIET_HOURS] enabled=%s", enabled)
        // END_BLOCK_TOGGLE_QUIET_HOURS
    }

    /** Update quiet hours start time (hour [0..23], minute [0..59]). */
    fun setQuietStart(hour: Int, minute: Int) {
        val startMin = hour.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)
        val endMin = _notificationState.value.quietEndMin
        settingsStore.setQuietHours(startMin, endMin)
        _notificationState.update {
            it.copy(
                quietStartMin = settingsStore.getQuietStartMinutes(),
                quietEndMin = settingsStore.getQuietEndMinutes(),
            )
        }
    }

    /** Update quiet hours end time (hour [0..23], minute [0..59]). */
    fun setQuietEnd(hour: Int, minute: Int) {
        val startMin = _notificationState.value.quietStartMin
        val endMin = hour.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)
        settingsStore.setQuietHours(startMin, endMin)
        _notificationState.update {
            it.copy(
                quietStartMin = settingsStore.getQuietStartMinutes(),
                quietEndMin = settingsStore.getQuietEndMinutes(),
            )
        }
    }

    /** Refresh cached camera list for per-camera notification toggles (safe when signed out). */
    fun refreshCameras() {
        viewModelScope.launch {
            val disabled = settingsStore.getDisabledNotificationCameras()
            val cams = runCatching { cameraListPort.cachedCameras() }
                .getOrDefault(emptyList())
                .map { cam ->
                    CameraNotificationItem(
                        deviceId = cam.deviceId,
                        name = cam.name.ifBlank { "Камера" },
                        enabled = cam.deviceId !in disabled,
                    )
                }
            _notificationState.update {
                it.copy(
                    cameras = cams,
                    lastPollMs = settingsStore.getLastPollMs(),
                    lastPollResult = settingsStore.getLastPollResult(),
                )
            }
        }
    }

    private fun manualBaseUrlOrEmpty(): String = if (config.isManualBaseUrl()) config.getApiBaseUrl() else ""

    /** Debug-only: run the endpoint/region probe matrix once and surface value-free lines. */
    fun runEndpointProbe() {
        if (_probeRunning.value) return
        _probeRunning.value = true
        _probeResults.value = null
        viewModelScope.launch {
            try {
                _probeResults.value = endpointProbe.runOnce()
            } finally {
                _probeRunning.value = false
            }
        }
    }

    // START_CONTRACT: runAlertProbe
    //   PURPOSE: Debug-only: run the one-shot alert feed probe once and surface its value-free lines.
    //   INPUTS: none (ignored while a probe is running)
    //   OUTPUTS: { alertProbeResults StateFlow - AlertProbe.runOnce lines }
    //   SIDE_EFFECTS: <=5 GET requests via AlertProbe (1 signed list, <=4 media incl. https retries)
    //   LINKS: M-DEBUG-PROBE
    // END_CONTRACT: runAlertProbe
    fun runAlertProbe() {
        // START_BLOCK_RUN_ALERT_PROBE
        if (_alertProbeRunning.value) return
        _alertProbeRunning.value = true
        _alertProbeResults.value = null
        viewModelScope.launch {
            try {
                _alertProbeResults.value = alertProbe.runOnce()
            } finally {
                _alertProbeRunning.value = false
            }
        }
        // END_BLOCK_RUN_ALERT_PROBE
    }

    // START_CONTRACT: runNativeCheck
    //   PURPOSE: Debug-only: answer "do the vendor libs load, what PPPP API version, which decoders" in one line.
    //   INPUTS: none (ignored while a check is running)
    //   OUTPUTS: { nativeCheck StateFlow - the formatNativeCheck line }
    //   SIDE_EFFECTS: loads vendor libs, initialises PPPP once per process (PpppRuntime thread), queries
    //     MediaCodecList; one BLOCK_NATIVE_CHECK log line. No secret is read or shown.
    //   LINKS: M-P2P-NATIVE, M-MEDIA-RENDER
    // END_CONTRACT: runNativeCheck
    fun runNativeCheck() {
        if (_nativeCheckRunning.value) return
        _nativeCheckRunning.value = true
        _nativeCheck.value = null
        viewModelScope.launch(Dispatchers.Default) {
            try {
                // START_BLOCK_NATIVE_CHECK
                val pppp = nativeLibs.loadPppp()
                val tutk = nativeLibs.loadTutk()
                val rt = ppppRuntime.ensureInitialized()
                val avc = DecoderCatalog.find(DecoderCatalog.AVC)
                val hevc = DecoderCatalog.find(DecoderCatalog.HEVC)
                val line = formatNativeCheck(pppp, nativeLibs.primaryAbi(), rt, tutk, avc, hevc)
                Timber.d("[Settings][nativeCheck][BLOCK_NATIVE_CHECK] %s", line)
                _nativeCheck.value = line
                // END_BLOCK_NATIVE_CHECK
            } finally {
                _nativeCheckRunning.value = false
            }
        }
    }
}

// START_CONTRACT: formatNativeCheck
//   PURPOSE: Single value-free line for the debug P2P check.
//   INPUTS: { pppp, tutk: LoadState; abi: String; rt: RuntimeState; avc, hevc: DecoderChoice }
//   OUTPUTS: { String - "libs=<OK|MISSING|ERROR> abi=<abi> ppppApi=<0xHEX|-> init=<code|-> tutkLibs=<OK|MISSING|ERROR>
//     avc=<name|none>(<hw|sw>) hevc=<name|none>(<hw|sw>)" plus " hevcNote=no-decoder" when hevc is none }
//   SIDE_EFFECTS: none
//   LINKS: M-P2P-NATIVE, M-MEDIA-RENDER
// END_CONTRACT: formatNativeCheck
internal fun formatNativeCheck(
    pppp: LoadState,
    abi: String,
    rt: RuntimeState,
    tutk: LoadState,
    avc: DecoderChoice,
    hevc: DecoderChoice,
): String {
    fun libs(s: LoadState) = NativeLibs.label(s, "skipped").uppercase()
    fun dec(d: DecoderChoice) = "${d.name ?: "none"}(${if (d.hardware) "hw" else "sw"})"
    val api = (rt as? RuntimeState.Ready)?.apiHex ?: "-"
    val init = when (rt) {
        is RuntimeState.Ready -> rt.initCode.toString()
        is RuntimeState.InitFailed -> rt.code.toString()
        else -> "-"
    }
    val base = "libs=${libs(pppp)} abi=$abi ppppApi=$api init=$init tutkLibs=${libs(tutk)} " +
        "avc=${dec(avc)} hevc=${dec(hevc)}"
    return if (hevc.name == null) "$base hevcNote=no-decoder" else base
}
