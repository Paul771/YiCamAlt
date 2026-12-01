// FILE: MiuiOnboardingDialog.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose dialog explaining MIUI autostart, battery optimization, and Android 13+ notification
//     permission required for reliable background event polling.
//   SCOPE: renders Russian guidance dialog with POST_NOTIFICATIONS launcher (API 33+), MIUI autostart
//     shortcut, battery optimization shortcut, and completion callback.
//   DEPENDS: M-ONBOARDING (MiuiIntentHelper)
//   LINKS: M-ONBOARDING, M-UI-SHELL, M-UI-SETTINGS, NOTF-05, T-09-08
//   ROLE: UI
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import timber.log.Timber

// START_MODULE_MAP
//   MiuiOnboardingDialog - Compose AlertDialog for first-run and on-demand MIUI/background permissions setup.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-03 (NOTF-05): created MiuiOnboardingDialog.
// END_CHANGE_SUMMARY

// START_CONTRACT: MiuiOnboardingDialog
//   PURPOSE: Show background polling setup guidance (MIUI autostart, battery no-restrictions, POST_NOTIFICATIONS).
//   INPUTS: { onDismiss: () -> Unit }
//   OUTPUTS: { Unit }
//   SIDE_EFFECTS: launches runtime permission prompt (API 33+) or system settings via MiuiIntentHelper
//   LINKS: M-ONBOARDING, NOTF-05, T-09-08
// END_CONTRACT: MiuiOnboardingDialog
@Composable
fun MiuiOnboardingDialog(
    onDismiss: () -> Unit,
) {
    // START_BLOCK_RENDER_MIUI_ONBOARDING
    val context = LocalContext.current
    val needsNotificationPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var notificationGranted by remember {
        mutableStateOf(
            !needsNotificationPermission ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationGranted = granted
        Timber.d("[Onboarding][permission][BLOCK_RENDER_MIUI_ONBOARDING] postNotificationsGranted=%s", granted)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Фоновая работа и уведомления") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (MiuiIntentHelper.isMiuiDevice()) {
                        "На устройствах Xiaomi / MIUI система может останавливать фоновую проверку событий камер. " +
                            "Для надёжных уведомлений включите Автозапуск и выберите для батареи режим «Без ограничений»."
                    } else {
                        "Для надёжной фоновой проверки событий камер разрешите уведомления и отключите ограничения " +
                            "энергосбережения (на MIUI также требуется «Автозапуск»)."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (needsNotificationPermission && !notificationGranted) {
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = {
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Разрешить уведомления")
                    }
                }
                OutlinedButton(
                    onClick = {
                        MiuiIntentHelper.launchWithFallback(
                            context = context,
                            primary = MiuiIntentHelper.autostartIntent(),
                            fallback = MiuiIntentHelper.appDetailsIntent(context.packageName),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Открыть автозапуск")
                }
                OutlinedButton(
                    onClick = {
                        MiuiIntentHelper.launchWithFallback(
                            context = context,
                            primary = MiuiIntentHelper.batteryOptimizationIntent(context.packageName),
                            fallback = MiuiIntentHelper.appDetailsIntent(context.packageName),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Настройки батареи")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Готово")
            }
        },
    )
    // END_BLOCK_RENDER_MIUI_ONBOARDING
}
