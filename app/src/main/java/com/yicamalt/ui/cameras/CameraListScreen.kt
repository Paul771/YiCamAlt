// FILE: CameraListScreen.kt
// VERSION: 0.5.0
// START_MODULE_CONTRACT
//   PURPOSE: Compose screen listing the user's cameras (name, model, online/offline, transport, shared mark)
//     plus local RTSP sources with an RTSP badge, and hosts the «+» add / edit RTSP dialog (plan 13-04).
//   SCOPE: renders every CameraListUiState (loading / content + stale banner / empty / error) inside one LazyColumn
//     under a material3 1.2.0 pull-to-refresh container; retry buttons and the pull call CameraListViewModel.refresh;
//     an expired session offers a way back to login; a row tap calls onOpenCamera (live view), a long press calls
//     onLongPressCamera (debug probe) for Yi rows or opens the RTSP Изменить/Удалить menu for RTSP rows (D-07).
//     FloatingActionButton «+» opens AddRtspSourceDialog (D-01): four fields (URL/логин/пароль/имя), cleartext
//     warning under the URL for rtsp:// (D-14), probe-gated «Проверить и добавить». Never renders device id /
//     serial / DID or any password (SEC-01/T-13-10).
//   DEPENDS: M-UI-SHELL (host), M-CAMERA-LIST (via ViewModel), M-RTSP-SOURCES (via AddRtspSourceViewModel)
//   LINKS: M-UI-SHELL, M-CAMERA-LIST, V-M-UI-SHELL, M-UI-LIVEVIEW, M-UI-LIVE-PROBE, plan 13-04 Task 3
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.ui.cameras

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshContainer
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.yicamalt.camera.CameraInfo
import com.yicamalt.camera.TransportType
import com.yicamalt.rtsp.ProbeErrorText
import kotlinx.coroutines.flow.first

// START_MODULE_MAP
//   CameraListScreen - camera list UI: pull-to-refresh, loading / content + stale banner / empty / error, retry;
//     onSessionExpired is offered on UNAUTHORIZED (host routes it to logout -> login screen); onOpenCamera on row tap;
//     onLongPressCamera on Yi-row long press; RTSP rows long-press opens the Изменить/Удалить menu; FAB «+» and the
//     AddRtspSourceDialog host the add/edit flow (D-01/D-07).
//   AddRtspSourceDialog - four-field probe-gated dialog over AddRtspSourceViewModel (Russian strings live here).
//   probeErrorText - ProbeErrorText -> Russian form message.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.5.0 - GSD plan 13-04 Task 3 (RTSP-01): RTSP badge chip in the row subtitle, FAB «+» opening
//     AddRtspSourceDialog (inline composable — chosen over a sibling file: one dialog, no shared reuse yet),
//     long-press on an RTSP row opens Изменить/Удалить instead of the debug probe, delete confirmation dialog,
//     cleartext warning line under the URL field (D-14). Tap routing for RTSP rows is unchanged (same LiveViewScreen).
//   PREV_CHANGE: v0.4.0 - GSD plan 03-11: long-press opens the debug probe (onLongPressCamera); tap now opens the
//     live view (routing in AppShellScreen).
//   OLDER_CHANGE: v0.3.0 - GSD plan 02-09: row tap opens the debug live screen (onOpenCamera(CameraInfo)).
//   OLDER_CHANGE: v0.2.0 - CAM-01/04/05: pull-to-refresh (material3 1.2.0 PullToRefreshContainer), Empty/Error screens
//     with retry, stale banner, transport + shared in the row; device id removed from the UI (SEC-01);
//     UNAUTHORIZED offers "Войти снова" (onSessionExpired).
//   OLDER_CHANGE: v0.1.0 - loading / error / content, row subtitle showed the device id.
// END_CHANGE_SUMMARY

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraListScreen(
    viewModel: CameraListViewModel = hiltViewModel(),
    onSessionExpired: () -> Unit = {},
    onOpenCamera: (CameraInfo) -> Unit = {},
    onLongPressCamera: (CameraInfo) -> Unit = {},
) {
    // START_BLOCK_RENDER_CAMERA_LIST
    val state by viewModel.state.collectAsState()
    val ptr = rememberPullToRefreshState()
    var addOpen by remember { mutableStateOf(false) }
    var editSource by remember { mutableStateOf<String?>(null) }
    var menuCamera by remember { mutableStateOf<CameraInfo?>(null) }
    var confirmDelete by remember { mutableStateOf<CameraInfo?>(null) }
    // One pull = one refresh: start it, wait until the ViewModel reports "not refreshing", then end the indicator.
    if (ptr.isRefreshing) {
        LaunchedEffect(Unit) {
            viewModel.refresh()
            viewModel.state.first { st -> !st.isRefreshing() }
            ptr.endRefresh()
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(ptr.nestedScrollConnection)) {
        // Every state is rendered as LazyColumn items so the pull gesture works from every state.
        LazyColumn(Modifier.fillMaxSize()) {
            when (val s = state) {
                is CameraListUiState.Loading -> item {
                    Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                is CameraListUiState.Content -> {
                    val stale = s.staleError
                    if (stale != null) {
                        item {
                            StaleBanner(
                                kind = stale,
                                onRetry = { viewModel.refresh() },
                                onSessionExpired = onSessionExpired,
                            )
                        }
                    }
                    items(s.cameras, key = { it.deviceId }) { camera ->
                        CameraRow(
                            camera = camera,
                            onClick = onOpenCamera,
                            onLongClick = { c ->
                                if (c.transport == TransportType.RTSP) {
                                    // D-07: RTSP rows get Изменить/Удалить, never the Yi debug probe.
                                    menuCamera = c
                                } else {
                                    onLongPressCamera(c)
                                }
                            },
                        )
                    }
                }
                is CameraListUiState.Empty -> item {
                    CenteredMessage(Modifier.fillParentMaxSize()) {
                        Text("Камеры не найдены", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Yi-камеры добавляются в официальном приложении Yi Home. Потяните вниз, чтобы обновить. " +
                                "RTSP-камера — кнопка «+».",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { viewModel.refresh() }, enabled = !s.refreshing) { Text("Повторить") }
                    }
                }
                is CameraListUiState.Error -> item {
                    CenteredMessage(Modifier.fillParentMaxSize()) {
                        Text(s.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        if (s.kind == ErrorKind.UNAUTHORIZED) {
                            Button(onClick = onSessionExpired) { Text("Войти снова") }
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = { viewModel.refresh() }) { Text("Повторить") }
                        } else {
                            Button(onClick = { viewModel.refresh() }) { Text("Повторить") }
                        }
                    }
                }
            }
        }
        // D-01: floating «+» opens the RTSP add dialog (the only entry point; not in settings).
        FloatingActionButton(
            onClick = { editSource = null; addOpen = true },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Добавить RTSP-камеру")
        }
        PullToRefreshContainer(state = ptr, modifier = Modifier.align(Alignment.TopCenter))
    }

    // Long-press menu for RTSP rows (D-07).
    val menu = menuCamera
    if (menu != null) {
        val shown = remember { mutableStateOf(true) }
        // The DropdownMenu needs an anchor; a tiny invisible box at the top keeps it simple and stateless.
        Box(Modifier.size(0.dp)) {
            DropdownMenu(expanded = shown.value, onDismissRequest = { menuCamera = null }) {
                DropdownMenuItem(
                    text = { Text("Изменить") },
                    onClick = {
                        shown.value = false
                        menuCamera = null
                        editSource = menu.deviceId
                        addOpen = true
                    },
                )
                DropdownMenuItem(
                    text = { Text("Удалить") },
                    onClick = {
                        shown.value = false
                        menuCamera = null
                        confirmDelete = menu
                    },
                )
            }
        }
    }

    confirmDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Удалить источник?") },
            text = { Text((target.name.ifBlank { "RTSP-камера" }) + " будет удалена вместе с паролем.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteRtsp(target.deviceId.removePrefix("rtsp:"))
                    confirmDelete = null
                }) { Text("Удалить") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("Отмена") }
            },
        )
    }

    if (addOpen) {
        val editRow = editSource?.let { id -> (state as? CameraListUiState.Content)?.cameras?.firstOrNull { it.deviceId == id } }
        AddRtspSourceDialog(
            editId = editSource,
            editUrl = editRow?.streamUrl.orEmpty(),
            editName = editRow?.name.orEmpty(),
            onDismiss = { addOpen = false; editSource = null },
        )
    }
    // END_BLOCK_RENDER_CAMERA_LIST
}

@Composable
private fun CenteredMessage(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
private fun StaleBanner(kind: ErrorKind, onRetry: () -> Unit, onSessionExpired: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Не удалось обновить: ${kind.userMessage()}",
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            if (kind == ErrorKind.UNAUTHORIZED) {
                TextButton(onClick = onSessionExpired) { Text("Войти") }
            }
            TextButton(onClick = onRetry) { Text("Повторить") }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CameraRow(camera: CameraInfo, onClick: (CameraInfo) -> Unit, onLongClick: (CameraInfo) -> Unit) {
    val isRtsp = camera.transport == TransportType.RTSP
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .combinedClickable(onClick = { onClick(camera) }, onLongClick = { onLongClick(camera) }),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .background(if (camera.online) Color(0xFF4CAF50) else Color(0xFF9E9E9E), CircleShape),
            )
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(camera.name.ifBlank { "Камера" }, style = MaterialTheme.typography.titleMedium)
                Text(
                    // RTSP rows render no cloud-only attributes (D-06): no online-word, no shared mark.
                    if (isRtsp) {
                        listOfNotNull(
                            camera.model.takeIf { it.isNotBlank() },
                            camera.streamUrl?.hostTokenForList(),
                        ).joinToString(" · ")
                    } else {
                        listOfNotNull(
                            camera.model.takeIf { it.isNotBlank() },
                            if (camera.online) "онлайн" else "офлайн",
                            transportLabel(camera.transport),
                            "общая".takeIf { camera.shared },
                        ).joinToString(" · ")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // D-06 source badge.
            if (isRtsp) {
                AssistChip(onClick = {}, label = { Text("RTSP") })
            }
        }
    }
}

/** Host-shaped hint only — the display URL never carries userinfo (D-03); nothing secret rendered. */
private fun String.hostTokenForList(): String =
    removePrefix("rtsp://").removePrefix("rtsps://").substringBefore('/')

private fun transportLabel(t: TransportType): String = when (t) {
    TransportType.TNP -> "TNP"
    TransportType.TUTK -> "TUTK"
    TransportType.LANGTAO -> "Langtao"
    TransportType.RTSP -> "RTSP"
    TransportType.UNKNOWN -> "транспорт ?"
}

// START_CONTRACT: probeErrorText
//   PURPOSE: Russian form message per ProbeErrorText token (screen-layer strings, VM exposes enums only).
//   INPUTS: { error: ProbeErrorText }
//   OUTPUTS: { String - non-blank }
//   SIDE_EFFECTS: none
//   LINKS: D-05 reason set
// END_CONTRACT: probeErrorText
internal fun probeErrorText(error: ProbeErrorText): String = when (error) {
    ProbeErrorText.Unreachable -> "Хост недоступен. Проверьте адрес и сеть."
    ProbeErrorText.Unauthorized -> "Проверьте логин/пароль (камера отклонила авторизацию)."
    ProbeErrorText.BadUrl -> "Проверьте URL — ожидается rtsp://хост[:порт]/путь."
    is ProbeErrorText.UnsupportedCodec -> "Неподдерживаемый кодек (${error.codecName}). v1: H.264 + AAC."
    ProbeErrorText.Timeout -> "Камера не отвечает. Попробуйте ещё раз."
    ProbeErrorText.Protocol -> "Ошибка RTSP-протокола. Источник не сохранён."
}

// START_BLOCK_ADD_RTSP_DIALOG
/**
 * The «+» dialog (D-01/D-02): exactly four fields; URL paste with userinfo splits into login/password fields
 * (D-03); cleartext warning under the URL for rtsp:// (D-14); «Проверить и добавить» runs the mandatory probe
 * before anything persists (D-05). editId + prefill open the edit variant (D-07) — password starts blank = keep.
 */
@Composable
fun AddRtspSourceDialog(
    editId: String? = null,
    editUrl: String = "",
    editName: String = "",
    viewModel: AddRtspSourceViewModel = hiltViewModel(),
    onDismiss: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    var bootedFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(editId) {
        if (bootedFor != (editId ?: "add")) {
            bootedFor = editId ?: "add"
            viewModel.reset()
            if (editId != null) {
                // Prefill from the merged list row (display URL only — never a secret, D-03).
                viewModel.startEdit(editId, editUrl, editName)
            }
        }
    }
    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            if (event is AddRtspEvent.Saved) onDismiss()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editId == null) "Добавить RTSP-камеру" else "Изменить RTSP-камеру") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.url,
                    onValueChange = viewModel::setUrl,
                    label = { Text("URL (rtsp://…)") },
                    singleLine = true,
                    isError = state.fieldErrors.contains(FieldError.BAD_URL),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (state.fieldErrors.contains(FieldError.BAD_URL)) {
                    Text(probeErrorText(ProbeErrorText.BadUrl), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                // D-14 warning line under the URL field.
                if (state.showCleartextWarning) {
                    Text(
                        "Соединение не зашифровано (rtsp://)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                OutlinedTextField(
                    value = state.username,
                    onValueChange = viewModel::setUsername,
                    label = { Text("Логин") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.password,
                    onValueChange = viewModel::setPassword,
                    label = { Text(if (editId == null) "Пароль" else "Пароль (пусто = оставить)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.name,
                    onValueChange = viewModel::setName,
                    label = { Text("Имя (необязательно, авто)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                state.probeError?.let { err ->
                    Text(probeErrorText(err), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = viewModel::save, enabled = state.isValid && !state.probing) {
                if (state.probing) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text("Проверка…")
                } else {
                    Text(if (editId == null) "Проверить и добавить" else "Проверить и сохранить")
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
// END_BLOCK_ADD_RTSP_DIALOG
