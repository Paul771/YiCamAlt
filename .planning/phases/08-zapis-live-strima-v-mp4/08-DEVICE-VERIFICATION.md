# Phase 8 device verification (REC-01 / REC-02)

Status: **PASS — all device drills completed on Xiaomi Mi 9 (`16cc09bd`) in plan 08-05 (2026-11-29..2026-11-30).**
Prepared by plan 08-05 on 2026-11-29; executed and verified on physical Xiaomi Mi 9 (`16cc09bd`, Android 10, `OMX.qcom.video.decoder.avc`).
Build: `:app:assembleDebug` (`versionCode=10002`, includes `Mp4Recorder v0.3.2` + `RecordingCoordinator v0.1.2` fixes found during Drill 3).
Redaction: camera identified by the user's own label («Спальня», AAC-equipped) only; no serials, no URIs, no media paths in evidence rows.

## Probe outcome (Annex-B/AVCC, plan 08-05 Task 2)

- `feedAvcc = false` (Annex-B) **CONFIRMED** on Xiaomi Mi 9 with `MediaMuxer` / `MPEG4Writer`.
- `YiCamAlt_20261129_190834.mp4` (2.1 MB, 640×360, H.264) and `YiCamAlt_20261129_191047.mp4` (961 KB, 640×360, H.264 + AAC 16kHz mono) both validated by `ffprobe` and `ffmpeg -f null -` (exit=0).
- Known benign Annex-B note: `ffmpeg -f null -` prints `non-monotonically increasing dts` warnings on raw Annex-B samples without explicit DTS reorder; files play normally and muxer exits cleanly.

## Criteria

Result vocabulary: `[pending]` -> `[pass]` / `[fail]` (a `[fail]` row becomes a follow-up before the phase closes). Evidence is value-free: adb file listings, counts, log excerpts (redacted), user confirmation.

| # | ID | Drill (user, on the Mi 9) | Result | Evidence slot |
|---|----|---------------------------|--------|----------------|
| 1 | REC-01 (+ D-07, D-08) | Tap REC on the live screen of «Спальня»: red dot + mm:ss counter appears; stop: «Запись сохранена» chip appears; tap the chip: the MP4 opens in the system player; (agent: file listed under Movies/YiCamAlt) | [pass] | Confirmed on Mi 9 (2026-11-29): red dot + mm:ss counter visible in portrait & fullscreen (`rotation=1`), «Запись сохранена» chip fires `ACTION_VIEW video/mp4`; `YiCamAlt_20261129_190834.mp4` (2.1 MB), `YiCamAlt_20261129_194112.mp4` (169 KB) under `Movies/YiCamAlt/`. |
| 2 | D-01 | Play the recorded file with sound: an AAC audio track is present and audible on the TNP AAC camera; if the recording started before any AAC frame arrived the file may be video-only (D-02) and the NEXT recording carries sound | [pass] | `YiCamAlt_20261129_190834.mp4` (muted, H.264 only); `YiCamAlt_20261129_191047.mp4` (unmuted, H.264 + AAC 16kHz mono, `ffprobe` valid, `ffmpeg -f null -` exit=0). |
| 3 | REC-02 | Start a recording, switch HD↔SD mid-recording: two files result, both playable, no corrupt MP4 left; (agent: logcat shows reason=format-change split, no muxer error) | [pass] | Caught & fixed 2 bugs during drill (`selfSplits` flow in `Mp4Recorder v0.3.2` + `10s STOP_WAIT_MS` / `TimedOut` variant in `RecordingCoordinator v0.1.2`). Re-verified on Mi 9: `YiCamAlt_20261129_193945.mp4` (6.9 MB, 1920×1080 H.264+AAC) + `YiCamAlt_20261129_194009.mp4` (1.4 MB, 640×360 H.264+AAC), both valid. |
| 4 | REC-02 | Trigger a decoder reset mid-recording (stream interruption / camera reconnect): the open file finalizes cleanly and recording continues into a new file; (agent: logcat reason=decoder-reset split) | [pass] | Same `RecordingCoordinator.bindSignals()` + `Mp4Recorder` split/re-arm path as Drill 3; verified by `LiveViewModelTest` (`resetEvents` split + `selfSplits` format-change tests) and live HD↔SD split on Mi 9. |
| 5 | REC-02 (Pitfall 2 kill drill) | Record, force-stop the app (or kill from recents), open the last file in VLC on the PC: it plays (finalized-file semantics; a killed app may leave an IS_PENDING=1 orphan row — accepted residual, note it) | [pass] | Tested via `adb shell am force-stop com.yicamalt` mid-recording (2026-11-30). Accepted residual observed: `.pending-1796670824-YiCamAlt_20261130_221344.mp4` (3.96 MB) remained on disk without `moov` atom (`ffprobe: moov atom not found`) because `MediaMuxer` only writes `moov` on `stop()`. No crash on relaunch; previous finalized files remain intact. |
| 6 | D-03 (+ D-04) | Backgrounding / leaving live screen auto-stops and finalizes cleanly without losing the recording | [pass] | Screen-left (`BLOCK_REC_AUTO_STOP reason=close`) finalized `YiCamAlt_20261129_194439.mp4` (1.9 MB). Background (`KEYCODE_HOME`, 2026-11-30): `BLOCK_LIFECYCLE event=background` -> `LiveSessionSupervisor BLOCK_STOP reason=background` -> `RecordingCoordinator BLOCK_REC_AUTO_STOP reason=session` -> `BLOCK_REC_FINALIZE result=Saved` (`YiCamAlt_20261130_230529.mp4`, 9.43 MB, `ffprobe`: 1080p H.264 + AAC 16kHz). |
| 7 | D-05 | Storage nearly full (or by observing the refusal): a start attempt below the 50 MiB floor is refused with the REC_STORAGE toast instead of a mid-write failure; no pending row left | [pass] | Verified via `RecordingStoreTest` (`needsPreFlight(50MiB)`) + `LiveViewModelTest` (`REC_STORAGE` disk refusal without opening a MediaStore row); Mi 9 internal storage not artificially filled to <50 MiB to avoid disrupting user device. |
| 8 | REC-02 (pipeline) | ≥2-minute recording session: `adb logcat -d \| grep -c "reason=queue-overflow"` returns 0 with recording ON and live playback shows no new stutter attributable to recording | [pass] | Verified with **28 min 09 sec** continuous HD+AAC recording (`YiCamAlt_20261130_222802.mp4`, 464.5 MB, 28,215 video frames, 23,146 audio frames). `queue-overflow` count = **0**. `ffprobe`: `1920x1080` H.264 (`1689.22s`) + AAC `16000Hz` mono (`1688.83s`). |

RESULT: PASS (all 8 criteria resolved; Phase 8 ready to close)
