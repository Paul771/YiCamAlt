// FILE: CameraSettingsSheet.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose ModalBottomSheet for per-camera IR night-vision mode (auto/on/off) and Status LED toggle.
//   SCOPE: renders 3-state IR selector (CTRL-04) and Status LED Switch (CTRL-05) with busy-state disabling and
//     value-free [LiveView][ctrl][BLOCK_CAMERA_SETTINGS_SHEET] logs.
//   DEPENDS: M-CAMERA-CMD (IrMode)
//   LINKS: M-UI-LIVEVIEW, V-M-UI-LIVEVIEW, M-CAMERA-CMD, T-11-09
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.live

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yicamalt.camera.IrMode
import timber.log.Timber

// START_MODULE_MAP
//   CameraSettingsSheet - ModalBottomSheet exposing IR mode (Авто/Вкл/Выкл) and Status LED Switch.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 11-03: created CameraSettingsSheet for CTRL-04 (IR) and CTRL-05 (Status LED).
// END_CHANGE_SUMMARY

// START_CONTRACT: CameraSettingsSheet
//   PURPOSE: Render ModalBottomSheet for camera IR night-vision mode and Status LED toggle.
//   INPUTS: { irMode: IrMode, statusLedEnabled: Boolean, settingsBusy: Boolean, onSelectIrMode: (IrMode) -> Unit,
//     onToggleLed: (Boolean) -> Unit, onDismiss: () -> Unit }
//   OUTPUTS: { Unit }
//   SIDE_EFFECTS: invokes onSelectIrMode / onToggleLed / onDismiss; emits value-free BLOCK_CAMERA_SETTINGS_SHEET logs
//   LINKS: LiveViewScreen, LiveViewModel.setIrMode, LiveViewModel.setStatusLed, T-11-09
// END_CONTRACT: CameraSettingsSheet
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraSettingsSheet(
    irMode: IrMode,
    statusLedEnabled: Boolean,
    settingsBusy: Boolean,
    onSelectIrMode: (IrMode) -> Unit,
    onToggleLed: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    // START_BLOCK_CAMERA_SETTINGS_SHEET
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Настройки камеры",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "ИК-подсветка",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IrOptionChip(
                    label = "Авто",
                    selected = irMode == IrMode.AUTO,
                    enabled = !settingsBusy,
                    onClick = {
                        Timber.d("[LiveView][ctrl][BLOCK_CAMERA_SETTINGS_SHEET] action=ir mode=AUTO")
                        onSelectIrMode(IrMode.AUTO)
                    },
                    modifier = Modifier.weight(1f),
                )
                IrOptionChip(
                    label = "Вкл",
                    selected = irMode == IrMode.ON,
                    enabled = !settingsBusy,
                    onClick = {
                        Timber.d("[LiveView][ctrl][BLOCK_CAMERA_SETTINGS_SHEET] action=ir mode=ON")
                        onSelectIrMode(IrMode.ON)
                    },
                    modifier = Modifier.weight(1f),
                )
                IrOptionChip(
                    label = "Выкл",
                    selected = irMode == IrMode.OFF,
                    enabled = !settingsBusy,
                    onClick = {
                        Timber.d("[LiveView][ctrl][BLOCK_CAMERA_SETTINGS_SHEET] action=ir mode=OFF")
                        onSelectIrMode(IrMode.OFF)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Индикатор камеры",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = statusLedEnabled,
                    onCheckedChange = { enabled ->
                        Timber.d("[LiveView][ctrl][BLOCK_CAMERA_SETTINGS_SHEET] action=led enabled=%b", enabled)
                        onToggleLed(enabled)
                    },
                    enabled = !settingsBusy,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
    // END_BLOCK_CAMERA_SETTINGS_SHEET
}

@Composable
private fun IrOptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        modifier = modifier,
    )
}
