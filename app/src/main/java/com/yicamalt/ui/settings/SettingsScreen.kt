// FILE: SettingsScreen.kt
// VERSION: 0.6.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose settings screen: edit runtime API base URL override, configure local event
//     notifications (global, per-camera, quiet hours, polling status, MIUI guidance, API 33+ permission),
//     and debug probes.
//   SCOPE: stateless rendering driven by SettingsViewModel; save + back callbacks; notification toggles,
//     POST_NOTIFICATIONS runtime request, MIUI onboarding dialog trigger & quiet-hours TimePicker dialogs;
//     probe lines (debug builds only).
//   DEPENDS: M-UI-SETTINGS (SettingsViewModel), M-CONFIG, M-ONBOARDING (MiuiOnboardingDialog)
//   LINKS: M-UI-SHELL (Phase-2 nav host), M-ONBOARDING, NOTF-03, NOTF-05, T-09-05
//   ROLE: UI
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.yicamalt.BuildConfig
import com.yicamalt.ui.onboarding.MiuiOnboardingDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.work.WorkInfo
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// START_MODULE_MAP
//   SettingsScreen - Compose surface for API base URL, event notification settings (global/per-camera/
//     quiet hours/polling status), and debug probes (BuildConfig.DEBUG only).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.6.0 - Phase 09-03 (NOTF-05): added API 33+ POST_NOTIFICATIONS runtime request when
//     enabling notifications and «Фоновая работа и MIUI» button to reopen MiuiOnboardingDialog.
//   PREV_CHANGE: v0.5.0 - Phase 09-02 (NOTF-03, NOTF-05): added «Уведомления о событиях» section with
//     global/per-camera switches, quiet hours TimePicker dialogs, and polling status line.
//   PREV_CHANGE: v0.4.0 - GSD plan 05-00: debug-only "Проба событий (debug)" button (AlertProbe, M-DEBUG-PROBE).
//   OLDER_CHANGE: v0.3.0 - GSD plan 02-03: debug-only "Проверить P2P" button (M-P2P-NATIVE check line).
//   OLDEST_CHANGE: v0.2.0 - Scrollable column (Arrangement.Top); sign-probe button replaced by the debug-only
//     "Проба эндпоинтов (debug)" button (M-DEBUG-PROBE), hidden in release builds.
// END_CHANGE_SUMMARY

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val baseUrl by viewModel.baseUrl.collectAsState()
    val probeResults by viewModel.probeResults.collectAsState()
    val probeRunning by viewModel.probeRunning.collectAsState()
    val nativeCheck by viewModel.nativeCheck.collectAsState()
    val nativeCheckRunning by viewModel.nativeCheckRunning.collectAsState()
    val alertProbeResults by viewModel.alertProbeResults.collectAsState()
    val alertProbeRunning by viewModel.alertProbeRunning.collectAsState()
    val notificationState by viewModel.notificationState.collectAsState()
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ -> }
    var text by remember { mutableStateOf(baseUrl) }
    var editingQuietStart by remember { mutableStateOf(false) }
    var editingQuietEnd by remember { mutableStateOf(false) }
    var showMiuiDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("API сервер (Yi Cloud)")
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("https://gw-us.xiaoyi.com/") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Text("Пусто = автоматический выбор сервера.")
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = { viewModel.saveBaseUrl(text) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Сохранить") }
            // START_BLOCK_NOTIFICATION_SETTINGS
            Spacer(Modifier.height(24.dp))
            HorizontalDivider()
            Spacer(Modifier.height(16.dp))
            Text(
                "Уведомления о событиях",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Уведомления о событиях")
                Switch(
                    checked = notificationState.notificationsEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            val granted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (!granted) {
                                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }
                        viewModel.setNotificationsEnabled(enabled)
                    },
                )
            }
            if (notificationState.cameras.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "По камерам",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
                notificationState.cameras.forEach { cam ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(cam.name)
                        Switch(
                            checked = cam.enabled,
                            enabled = notificationState.notificationsEnabled,
                            onCheckedChange = { viewModel.setCameraNotificationEnabled(cam.deviceId, it) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Тихие часы")
                Switch(
                    checked = notificationState.quietHoursEnabled,
                    enabled = notificationState.notificationsEnabled,
                    onCheckedChange = { viewModel.setQuietHoursEnabled(it) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { editingQuietStart = true },
                    enabled = notificationState.notificationsEnabled && notificationState.quietHoursEnabled,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Начало: ${formatMinutes(notificationState.quietStartMin)}")
                }
                OutlinedButton(
                    onClick = { editingQuietEnd = true },
                    enabled = notificationState.notificationsEnabled && notificationState.quietHoursEnabled,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Конец: ${formatMinutes(notificationState.quietEndMin)}")
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = formatPollingStatus(
                    workerState = notificationState.workerState,
                    lastPollMs = notificationState.lastPollMs,
                    lastPollResult = notificationState.lastPollResult,
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { showMiuiDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Фоновая работа и MIUI")
            }
            // END_BLOCK_NOTIFICATION_SETTINGS
            // START_BLOCK_DEBUG_PROBE_BUTTON
            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(20.dp))
                Text("Нажмите один раз после входа. Показываются только коды и имена полей.")
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.runEndpointProbe() },
                    enabled = !probeRunning,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (probeRunning) "Проба идёт…" else "Проба эндпоинтов (debug)") }
                probeResults?.forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            // END_BLOCK_DEBUG_PROBE_BUTTON
            // START_BLOCK_DEBUG_NATIVE_CHECK
            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = { viewModel.runNativeCheck() },
                    enabled = !nativeCheckRunning,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Проверить P2P") }
                nativeCheck?.let { line ->
                    SelectionContainer {
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
            // END_BLOCK_DEBUG_NATIVE_CHECK
            // START_BLOCK_DEBUG_ALERT_PROBE
            if (BuildConfig.DEBUG) {
                Spacer(Modifier.height(20.dp))
                Text("Один раз: запрос ленты событий, одно превью и один клип. Показывается только форма ответа.")
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.runAlertProbe() },
                    enabled = !alertProbeRunning,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (alertProbeRunning) "Проба идёт…" else "Проба событий (debug)") }
                alertProbeResults?.let { lines ->
                    SelectionContainer {
                        Column {
                            lines.forEach {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }
            // END_BLOCK_DEBUG_ALERT_PROBE
        }
    }

    if (editingQuietStart) {
        QuietHourPickerDialog(
            title = "Начало тихих часов",
            initialMinutes = notificationState.quietStartMin,
            onDismiss = { editingQuietStart = false },
            onConfirm = { hour, minute ->
                editingQuietStart = false
                viewModel.setQuietStart(hour, minute)
            },
        )
    }
    if (editingQuietEnd) {
        QuietHourPickerDialog(
            title = "Конец тихих часов",
            initialMinutes = notificationState.quietEndMin,
            onDismiss = { editingQuietEnd = false },
            onConfirm = { hour, minute ->
                editingQuietEnd = false
                viewModel.setQuietEnd(hour, minute)
            },
        )
    }
    if (showMiuiDialog) {
        MiuiOnboardingDialog(
            onDismiss = {
                showMiuiDialog = false
                viewModel.markMiuiOnboardingDone()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuietHourPickerDialog(
    title: String,
    initialMinutes: Int,
    onDismiss: () -> Unit,
    onConfirm: (hour: Int, minute: Int) -> Unit,
) {
    val state = rememberTimePickerState(
        initialHour = (initialMinutes / 60).coerceIn(0, 23),
        initialMinute = (initialMinutes % 60).coerceIn(0, 59),
        is24Hour = true,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { TimePicker(state = state) },
        confirmButton = {
            TextButton(onClick = { onConfirm(state.hour, state.minute) }) {
                Text("ОК")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        },
    )
}

private fun formatMinutes(totalMinutes: Int): String {
    val clamped = totalMinutes.coerceIn(0, 1439)
    return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
}

private fun formatPollingStatus(
    workerState: WorkInfo.State?,
    lastPollMs: Long?,
    lastPollResult: String?,
): String {
    val stateLabel = when (workerState) {
        WorkInfo.State.ENQUEUED -> "запланирован"
        WorkInfo.State.RUNNING -> "выполняется"
        WorkInfo.State.SUCCEEDED -> "выполнен"
        WorkInfo.State.FAILED -> "ошибка"
        WorkInfo.State.BLOCKED -> "ожидание сети"
        WorkInfo.State.CANCELLED -> "отключён"
        null -> "не запланирован"
    }
    val lastLabel = if (lastPollMs != null) {
        val timeText = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(lastPollMs))
        val resText = lastPollResult ?: "-"
        ", последний: $timeText ($resText)"
    } else {
        ""
    }
    return "Состояние опроса: $stateLabel$lastLabel"
}
