// FILE: AddRtspSourceViewModel.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: The add/edit RTSP-source form model (RTSP-01, D-01..D-05): four fields, URL+userinfo parsing with
//     redaction, auto-naming, the MANDATORY availability probe before any write, save/update/delete across the
//     two stores, and the cleartext warning flag (D-14).
//   SCOPE: parseInput / setUrl / setUsername / setPassword / setName / startEdit / save / delete + events.
//     No Compose here; Russian display strings live in the screen layer — this file exposes enums only.
//   DEPENDS: M-RTSP-SOURCES (RtspSourcesRepository, RtspCredentialStore, parseRtspUrl), M-RTSP-CORE (RtspProbe),
//     an io dispatcher seam for JVM tests
//   LINKS: M-UI-CAMERALIST, V-M-RTSP-SOURCES, plan 13-04 Task 2, D-01..D-07, D-14, T-13-10
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   REDACTION (T-13-10): the raw pasted URL containing userinfo is dropped at parse time (only normalized parts
//     are kept); password never enters any toString()/log line; logs are [Rtsp][addflow][BLOCK_*] result tokens.
// END_MODULE_CONTRACT
package com.yicamalt.ui.cameras

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yicamalt.rtsp.ProbeErrorText
import com.yicamalt.rtsp.RtspCredentialStore
import com.yicamalt.rtsp.RtspError
import com.yicamalt.rtsp.RtspProbe
import com.yicamalt.rtsp.RtspSource
import com.yicamalt.rtsp.RtspSourcesRepository
import com.yicamalt.rtsp.RtspUrlParts
import com.yicamalt.rtsp.buildDisplayUrl
import com.yicamalt.rtsp.parseRtspUrl
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

// START_MODULE_MAP
//   AddRtspFormState - url/username/password/name + fieldErrors + probing + probeError + editId + parsed;
//     derived showCleartextWarning/displayUrl/autoName/isValid; password excluded from toString().
//   FieldError - BAD_URL (form-level).
//   AddRtspEvent - Saved(source) | Deleted(id) (probe failures surface as state.probeError, not events).
//   AddRtspSourceViewModel - HiltViewModel over repo/store/probe; parseInput/save/delete/startEdit.
//   rtspProbeErrorToText - RtspError -> ProbeErrorText mapping table (1:1, incl. UnsupportedCodec payload).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 2: created. Save = parse -> probe -> write (repo.add/update pair
//     row+secret internally; probe failure writes NOTHING). Double-tap guarded by `probing`. Edit mode keeps the
//     stored secret unless the user types one (null = keep per repository contract); an inline URL password in
//     edit mode still replaces via the repository's own userinfo parsing (documented edge).
// END_CHANGE_SUMMARY

enum class FieldError { BAD_URL }

/** Sealed probe outcome tokens for the form; Russian strings live in the screen layer (VM exposes the enum). */
sealed interface AddRtspEvent {
    data class Saved(val source: RtspSource) : AddRtspEvent
    data class Deleted(val id: String) : AddRtspEvent
}

data class AddRtspFormState(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val name: String = "",
    val fieldErrors: Set<FieldError> = emptySet(),
    val probing: Boolean = false,
    val probeError: ProbeErrorText? = null,
    val editId: String? = null,
    /** Parsed parts of the current input (host token feeds autoName; null until a valid parse). */
    val parsed: RtspUrlParts? = null,
) {
    /** Scheme is rtsp:// (not rtsps) -> show the cleartext warning under the URL field (D-14). */
    val showCleartextWarning: Boolean get() = parsed?.scheme == "rtsp"

    /** Display-safe URL without userinfo, for previews; null while the input is unusable. */
    val displayUrl: String?
        get() = parsed?.let { buildDisplayUrl(it.scheme, it.host, it.port, it.path) }

    /** First label of the host as the auto-name token (192.0.2.10 -> "192", synth-cam.example -> "synth-cam"). */
    private fun hostToken(host: String): String {
        val first = host.substringBefore('.')
        return if (first.isNotBlank()) first else host
    }

    fun autoName(existingCount: Int): String {
        val p = parsed
        if (p != null && p.host.isNotBlank()) return hostToken(p.host)
        return "RTSP ${existingCount + 1}"
    }

    /** Auto name when the name field is blank (D-02). */
    fun effectiveName(existingCount: Int): String =
        name.ifBlank { autoName(existingCount) }

    val isValid: Boolean get() = parsed != null && fieldErrors.isEmpty() && !probing

    // T-13-10: password NEVER rendered.
    override fun toString(): String =
        "AddRtspFormState(hasUrl=${url.isNotBlank()}, hasUser=${username.isNotBlank()}, hasPass=${password.isNotEmpty()}, " +
            "name=$name, probing=$probing, probeError=$probeError, editId=$editId)"
}

// START_CONTRACT: rtspProbeErrorToText
//   PURPOSE: 1:1 mapping of the probe vocabulary onto form tokens (plan AC: covers every RtspError variant).
//   INPUTS: { error: RtspError }
//   OUTPUTS: { ProbeErrorText }
//   SIDE_EFFECTS: none
//   LINKS: RtspTypes, AddRtspSourceScreen string table
// END_CONTRACT: rtspProbeErrorToText
internal fun rtspProbeErrorToText(error: RtspError): ProbeErrorText = when (error) {
    is RtspError.Unreachable -> ProbeErrorText.Unreachable
    is RtspError.Unauthorized -> ProbeErrorText.Unauthorized
    is RtspError.BadUrl -> ProbeErrorText.BadUrl
    is RtspError.UnsupportedCodec -> ProbeErrorText.UnsupportedCodec(error.encodingName)
    is RtspError.Timeout -> ProbeErrorText.Timeout
    is RtspError.SessionExpired -> ProbeErrorText.Protocol
    is RtspError.Protocol -> ProbeErrorText.Protocol
}

@HiltViewModel
class AddRtspSourceViewModel @Inject constructor(
    private val repo: RtspSourcesRepository,
    private val probe: RtspProbe,
    private val store: RtspCredentialStore,
    private val env: AddRtspEnvironment = AddRtspEnvironment(),
) : ViewModel() {

    /** Dispatcher seam (LiveEnvironment precedent) — JVM tests override to runTest's scheduler. */
    open class AddRtspEnvironment @Inject constructor() {
        open val io: CoroutineDispatcher get() = Dispatchers.IO
    }

    private val _state = MutableStateFlow(AddRtspFormState())
    val state: StateFlow<AddRtspFormState> = _state

    private val _events = MutableSharedFlow<AddRtspEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AddRtspEvent> = _events.asSharedFlow()

    /** Existing sources snapshot for autoName counting (loaded on startEdit/open; best-effort otherwise). */
    @Volatile
    private var existingCount: Int = 0

    init {
        viewModelScope.launch {
            repo.list().collect { rows -> existingCount = rows.size }
        }
    }

    // START_CONTRACT: parseInput
    //   PURPOSE: Pure parse of one raw URL string into parts + form errors (testable without coroutines).
    //   INPUTS: { raw: String - possibly with embedded userinfo (dropped immediately, D-03) }
    //   OUTPUTS: { Pair<RtspUrlParts?, Set<FieldError>> }
    //   SIDE_EFFECTS: none
    //   LINKS: parseRtspUrl (repository parser reused — single implementation)
    // END_CONTRACT: parseInput
    fun parseInput(raw: String): Pair<RtspUrlParts?, Set<FieldError>> {
        val parts = parseRtspUrl(
            raw,
            fallbackUser = _state.value.username.ifBlank { null },
            fallbackPass = _state.value.password.ifEmpty { null },
        )
        return parts to if (parts == null) setOf(FieldError.BAD_URL) else emptySet()
    }

    fun setUrl(raw: String) {
        // START_BLOCK_PARSE_INPUT
        val (parts, errors) = parseInput(raw)
        _state.update {
            it.copy(
                url = raw,
                parsed = parts,
                fieldErrors = errors,
                probeError = null,
                // Userinfo moves into the separate fields (D-03); blank fields stay untouched.
                username = parts?.username ?: it.username,
                password = parts?.password ?: it.password,
            )
        }
        Timber.d("[Rtsp][addflow][BLOCK_PARSE] result=%s", if (parts != null) "ok" else "bad-url")
        // T-13-10: a paste carrying userinfo is dropped immediately — state keeps only the normalized form.
        if (raw.contains('@') && parts != null) {
            _state.update { it.copy(url = buildDisplayUrl(parts.scheme, parts.host, parts.port, parts.path)) }
        }
        // END_BLOCK_PARSE_INPUT
    }

    fun setUsername(value: String) = _state.update { it.copy(username = value, probeError = null) }

    fun setPassword(value: String) = _state.update { it.copy(password = value, probeError = null) }

    fun setName(value: String) = _state.update { it.copy(name = value) }

    // START_CONTRACT: startEdit
    //   PURPOSE: Prefill the form for an existing source (long-press Изменить, D-07). Password starts BLANK =
    //     keep-the-stored-secret semantics (repository contract). The USERNAME field is NOT prefilled — the
    //     display URL carries no userinfo (D-03) and a blank field means "keep" at the repository boundary;
    //     typing a value replaces it.
    //   INPUTS: { source: RtspSource }
    //   OUTPUTS: { Unit }
    //   SIDE_EFFECTS: state replaced; no store reads beyond the passed domain value
    //   LINKS: CameraListScreen edit entry
    // END_CONTRACT: startEdit
    fun startEdit(source: RtspSource) {
        val parts = parseRtspUrl(source.url)
        _state.value = AddRtspFormState(
            url = source.url,
            username = "",
            password = "",
            name = source.name,
            parsed = parts,
            editId = source.id,
        )
    }

    /** Screen-layer variant (only the merged row is known): same keep-semantics prefill. */
    fun startEdit(id: String, url: String, name: String) {
        startEdit(
            RtspSource(
                id = id, name = name, url = url, scheme = "rtsp", host = "", port = 554,
                path = "/", username = null, createdAtMs = 0, updatedAtMs = 0,
            ).let { src ->
                // host/port/path come from parsing the display URL itself.
                val p = parseRtspUrl(url)
                if (p == null) src else src.copy(scheme = p.scheme, host = p.host, port = p.port, path = p.path)
            },
        )
    }

    fun reset() {
        _state.value = AddRtspFormState()
    }

    // START_CONTRACT: save
    //   PURPOSE: The probe-gated persist (D-05): parse -> PROBE -> write. Nothing is written on any failure.
    //   INPUTS: none (form state)
    //   OUTPUTS: { events Saved on success; state.probeError on failure }
    //   SIDE_EFFECTS: probe network dialog; on pass ONE repository add/update (row + encrypted secret inside)
    //   LINKS: RtspProbe.check, RtspSourcesRepository.add/update, D-05, T-13-10
    // END_CONTRACT: save
    fun save() {
        // START_BLOCK_PROBE_GATE
        val st = _state.value
        if (st.probing) return // double-tap guard (behavior test 5)
        val parts = st.parsed ?: run {
            _state.update { it.copy(fieldErrors = setOf(FieldError.BAD_URL)) }
            Timber.d("[Rtsp][addflow][BLOCK_PROBE] skipped=bad-url")
            return
        }
        val effectiveUser = parts.username ?: st.username.ifBlank { null }
        val effectivePass = parts.password ?: st.password.ifEmpty { null }
        _state.update { it.copy(probing = true, probeError = null, fieldErrors = emptySet()) }
        viewModelScope.launch(env.io) {
            val error = probe.check(parts.scheme, parts.host, parts.port, parts.path, effectiveUser, effectivePass)
            if (error != null) {
                Timber.d("[Rtsp][addflow][BLOCK_PROBE] result=fail kind=%s", error.javaClass.simpleName.lowercase())
                _state.update { it.copy(probing = false, probeError = rtspProbeErrorToText(error)) }
                return@launch
            }
            val name = st.effectiveName(existingCount)
            // Edit-mode KEEP: a blank password field means "keep the stored secret" (repository null semantics).
            // An inline URL userinfo password still replaces via the repository's own parse (documented edge).
            val keepPass = if (st.editId != null && st.password.isEmpty()) null else st.password.ifEmpty { null }
            val saved = if (st.editId == null) {
                repo.add(name = name, url = st.url, username = st.username.ifBlank { null }, password = st.password.ifEmpty { null })
                // The probe used the form fields; make sure the store gets exactly what was probed.
                    ?.also { source ->
                        val probedPass = parts.password ?: st.password.ifEmpty { null }
                        if (probedPass != null) store.putPassword(source.id, probedPass)
                    }
            } else {
                repo.update(
                    id = st.editId, name = name, url = st.url,
                    username = st.username.ifBlank { null },
                    password = keepPass,
                )
            }
            if (saved == null) {
                _state.update { it.copy(probing = false, probeError = ProbeErrorText.BadUrl) }
                return@launch
            }
            Timber.d("[Rtsp][addflow][BLOCK_SAVE] result=ok edit=%b", st.editId != null)
            _state.update { it.copy(probing = false) }
            _events.tryEmit(AddRtspEvent.Saved(saved))
        }
        // END_BLOCK_PROBE_GATE
    }

    // START_CONTRACT: delete
    //   PURPOSE: Long-press Удалить (D-07): wipe row + secret through the repository.
    //   INPUTS: { id: String }
    //   OUTPUTS: { events Deleted(id) }
    //   SIDE_EFFECTS: one Room delete + one per-key prefs remove
    //   LINKS: RtspSourcesRepository.delete, D-07
    // END_CONTRACT: delete
    fun delete(id: String) {
        viewModelScope.launch(env.io) {
            repo.delete(id)
            Timber.d("[Rtsp][addflow][BLOCK_DELETE] result=ok")
            _events.tryEmit(AddRtspEvent.Deleted(id))
        }
    }
}
