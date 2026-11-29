# Phase 8 device verification (REC-01 / REC-02)

Status: **PENDING — rows resolve at end-of-phase (human checkpoint of plan 08-05).**
Prepared by plan 08-05 on 2026-11-29 (agent-side automation completed; the APK and the drills below are the human-check work harvested at end-of-phase).
Device: Xiaomi Mi 9 (physical, `16cc09bd` state=device at dispatch). No emulator exists on this host.
Build: `:app:assembleDebug` BUILD SUCCESSFUL (gradle exit=0); APK `app/build/outputs/apk/debug/app-debug.apk`, 20218654 bytes, sha256 `6a48424af220368c69ea65839fde38693c06fc7b292d10182cfa866ffdae5a83`; copy placed at `C:\Users\Pavel\Downloads\YiCamAlt-debug-phase8-10002.apk`.
Install attempt: `adb install -r` returned `INSTALL_FAILED_UPDATE_INCOMPATIBLE` (Package `com.yicamalt` signatures do not match the release-signed 1.0.2 on the phone) — the v1.0 precedent applies: the user installs the APK by hand after removing the release app (see the drill-prerequisites note below; do NOT run `pm clear` — it logs the user out).
Redaction: camera identified by the user's own label («Спальня», AAC-equipped) only; no serials, no URIs, no media paths in evidence rows.

## Probe prerequisite (Annex-B/AVCC, plan 08-05 Task 2)

After the debug APK is installed and the user is logged in: open live view on the user's TNP camera («Спальня»), start a recording from the REC button, record ~20 s, stop. Then the agent collects (or the row records) the value-free evidence:

1. `adb shell ls /sdcard/Movies/YiCamAlt` (or `adb shell content query --uri content://media/external/video/media --projection _display_name,relative_path`) — a `.mp4` row exists under `Movies/YiCamAlt`.
2. `adb pull` the file and check size > 0 (VLC/ffprobe on the PC when available; otherwise the on-device player check doubles as the playback proof).
3. `adb logcat -d | grep -E "MPEG4Writer|MediaMuxer"` for the probe session — no write/format error lines for this recording.

If MediaMuxer rejects Annex-B samples (write errors / zero-size track), the single `feedAvcc` constant in `Mp4Recorder.kt` is flipped to `true`, rebuilt, reinstalled, re-probed (exactly one switch, per 08-01); the outcome replaces the placeholder line in `docs/PROJECT_STATUS.md` §0.12 / item 6. Until the probe runs, that placeholder stays `TBD — resolved in Phase 8 device probe`.

## Criteria

Result vocabulary: `[pending]` -> `[pass]` / `[fail]` (a `[fail]` row becomes a follow-up before the phase closes). Evidence is value-free: adb file listings, counts, log excerpts (redacted), user confirmation.

| # | ID | Drill (user, on the Mi 9) | Result | Evidence slot |
|---|----|---------------------------|--------|----------------|
| 1 | REC-01 (+ D-07, D-08) | Tap REC on the live screen of «Спальня»: red dot + mm:ss counter appears; stop: «Запись сохранена» chip appears; tap the chip: the MP4 opens in the system player; (agent: file listed under Movies/YiCamAlt) | [pending] | (user confirmation + adb listing) |
| 2 | D-01 | Play the recorded file with sound: an AAC audio track is present and audible on the TNP AAC camera; if the recording started before any AAC frame arrived the file may be video-only (D-02) and the NEXT recording carries sound | [pending] | (user confirmation, file size ~scales with duration+sounds; optionally ffprobe codec list) |
| 3 | REC-02 | Start a recording, switch HD↔SD mid-recording: two files result, both playable, no corrupt MP4 left; (agent: logcat shows reason=format-change split, no muxer error) | [pending] | (adb listings x2 + log excerpt) |
| 4 | REC-02 | Trigger a decoder reset mid-recording (stream interruption / camera reconnect): the open file finalizes cleanly and recording continues into a new file; (agent: logcat reason=decoder-reset split) | [pending] | (log excerpt + two file rows) |
| 5 | REC-02 (Pitfall 2 kill drill) | Record, force-stop the app (or kill from recents), open the last file in VLC on the PC: it plays (finalized-file semantics; a killed app may leave an IS_PENDING=1 orphan row — accepted residual, note it) | [pending] | (VLC confirmation + file listing) |
| 6 | D-03 (+ D-04) | Start recording, background the app (session stays alive), return: recording continued (counter kept ticking); then leave the live screen: file saved automatically with the «Запись сохранена» chip | [pending] | (user confirmation + adb listing) |
| 7 | D-05 | Storage nearly full (or by observing the refusal): a start attempt below the 50 MiB floor is refused with the REC_STORAGE toast instead of a mid-write failure; no pending row left | [pending] | (user confirmation; app state REC_STORAGE) |
| 8 | REC-02 (pipeline) | 2-minute recording session: `adb logcat -d | grep -c "reason=queue-overflow"` returns 0 with recording ON and live playback shows no new stutter attributable to recording (compare with recording OFF) | [pending] | (logcat count + user stutter comparison) |

## Drill prerequisites (so nothing breaks)

- The release app `com.yicamalt` (1.0.2) is currently installed. The debug APK cannot overwrite it (different signature). The user removes the release app (uninstall — data is rebuildable; login required again), then installs `Downloads\YiCamAlt-debug-phase8-10002.apk` and logs in.
- Never run `adb shell pm clear com.yicamalt` — it logs the user out.
- The Annex-B/AVCC probe (above) is done first on «Спальня»; its outcome also decides whether `feedAvcc` flips before the drills run.
- If MIUI additionally blocks USB installs (INSTALL_FAILED_USER_RESTRICTED), install from a file manager.
- Any [fail] row becomes a follow-up before the phase closes; the phase cannot close with [pending] rows.

RESULT: PENDING (awaiting end-of-phase human drills)
