---
gsd_state_version: 1.0
milestone: v1.1
milestone_name: Управление камерой и медиа
status: milestone_complete
stopped_at: Completed 13-06-PLAN.md (phase 13 close-out)
last_updated: "2026-12-08T17:44:53.506Z"
last_activity: 2026-12-08
progress:
  total_phases: 7
  completed_phases: 6
  total_plans: 27
  completed_plans: 27
  percent: 86
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-11-28)

**Core value:** Открыть приложение → увидеть свои камеры → смотреть живое видео с любой из них, из любой сети, без подписки.
**Current focus:** milestone v1.1 closed — next: define v1.2 — COMPLETE (next: Phase 11 / Phase 12 / optional Phase 14 decision)

## Current Position

Phase: 13 (rtsp-a) — COMPLETE (RTSP transport delivered, GAP-1 closed, Mi 9 UAT PASS)
Plan: 9 of 9
Status: Phase closed — 13-06 close-out committed (SUMMARY + ROADMAP/STATE finalization)
Last activity: 2026-12-08

Progress: [██████████] 100%

## Performance Metrics

**Velocity:**

- Total plans completed: 0 (v1.1 старт; счётчики сброшены на границе milestone)
- Average duration: -
- Total execution time: -

**By Phase:**

| Phase | Plans | Total | Avg/Plan |
|-------|-------|-------|----------|
| 8-14 (v1.1) | 0 | - | - |

**Recent Trend:**

- Last 5 plans: -
- Trend: -

*История v1.0 (62 плана за ~1 месяц, пофазные разметки) — в `.planning/milestones/v1.0-*`. Updated after each plan completion.*
**Per-Plan Metrics:**

| Plan | Duration | Tasks | Files |
|------|----------|-------|-------|
| Phase 08 P01 | 42 min | 3 tasks | 6 files |
| Phase 08 P02 | 10min | 2 tasks | 2 files |
| Phase 08 P03 | 16 min | 2 tasks | 4 files |
| Phase 08 P04 | 9 min | 2 tasks | 1 file |
| Phase 11 P01 | 5 min | 3 tasks | 3 files |
| Phase 13 P01 | 1h 43m | 3 tasks | 7 files |
| Phase 13 P02 | 40min | 2 tasks | 5 files |
| Phase 13 P03 | 21min | 2 tasks | 9 files |
| Phase 13 PP04 | 47min | 3 tasks | 23 files |
| Phase 13 P05 | 35min | 2 tasks | 9 files |
| Phase 13 P07 | 2h 31m | 3 tasks | 5 files |
| Phase 13 P08 | 3h 15m | 3 tasks | 6 files |
| Phase 13 P09 | ~25m (resume leg) | 4 tasks | 3 files |
| Phase 13 P06 | 4h + 4d device | 2 tasks | 7 files |

## Accumulated Context

### Decisions

Decisions are logged in PROJECT.md Key Decisions table.
Recent decisions affecting current work:

- [Roadmap v1.1]: Порядок фаз продиктован неизвестными, а не ценностью: zero-RE первыми (8 запись, 9 уведомления, 10 grid), capture-зависимые после (11 PTZ, 12 talk-back), транспорт (13 RTSP) и optional Variant B (14) последними
- [Roadmap v1.1]: Один общий mitm/pcap/dex-захват закрывает PTZ + IR/LED + talk-back handshake: Phase 11 отдаёт захват, Phase 12 потребляет (не дублировать setup)
- [Stack v1.1]: WorkManager строго 2.9.1 (compileSdk 34); ffmpeg-kit запрещён (retired 2025-04); media3 не на live/RTSP-пути (нет raw-sample tap); никогда FCM (`/v5/alert/push_prop`)
- [Recording]: tap — пассивный drop-oldest tee позади конвейера; muxing на своём HandlerThread; один файл на генерацию (reset декодера / HD↔SD → clean finalize)
- [RTSP]: пользовательские источники в отдельной таблице `rtsp_sources` + явная Migration(3,4) — таблица `cameras` затирается каждым cloud-refresh'ем
- [Grid]: caps-probe до commitment UX; один coordinator владеет N сессиями; TextureView-плитки; одна активная аудио-плитка; спайк concurrent-сессий на Mi 9 (кики `IOTYPE_WATCH_COUNT`) внутри Phase 10
- [Notifications]: двухуровневая схема (WorkManager + in-app polling), MIUI-онбординг — v1 scope; никакого foreground-service polling
- [Процесс]: GRACE продолжается поверх GSD (контракты модулей, `docs/*.xml`); верификация только на физическом Mi 9 по USB (эмулятор недоступен); adb-install на Mi 9 блокируется MIUI — релиз ставится пользователем из Загрузок (решение Phase 06)
- [Phase 08]: One MuxerSink per file: after split/format-change the coordinator supplies the next file's sink via a follow-up start() call; frames between files are counted dropped
- [Phase 08]: stop() leaves the recorder reusable (worker persists until release()) — single long-lived worker + worker-confined file state makes concurrent stop/release close at most one file
- [Phase 08]: RecorderPoster seam confines android.os.HandlerThread to HandlerRecorderPoster; JVM tests inject a JDK-thread poster (android classes only via seams)
- [Phase 08]: MediaMuxerSink starts the muxer lazily at first write; recorder file-start discipline guarantees no track opens after any write
- [Phase 08]: RecordingStore: two-phase MediaStore lifecycle - pending Movies/YiCamAlt row + rw descriptor at open, IS_PENDING flip at finalize (no-op on 26-28), delete-row-on-failure at abort; descriptor ownership stays with MuxerSink.close()
- [Phase 08]: RecordingSpec never puts camera data in file names (YiCamAlt_yyyyMMdd_HHmmss.mp4); needsPreFlight(50MiB) is the D-05 disk guard; store logs are value-free [Media][recstore][BLOCK_REC_*]
- [Phase 08]: finalize() recomputes usePending per SDK_INT (RecordingTarget carries no usePending flag per plan signature); NotReady stays VM/coordinator-owned, store impl never returns it (SnapshotSaver convention)
- [Phase 08]: D-02 audio decision = audioSeenAtMs != null (known-true once an AAC frame exists; the AUDIO_PROBE_MS window governs only the pre-first-frame unknown period)
- [Phase 08]: D-03 auto-stop trigger set = plan-enumerated supervisor states (Waiting/Exhausted/AuthFailed/Kicked/Fatal/Stopped); Connecting/NoNetwork/Idle never stop a recording
- [Phase 08]: REC-02 split completion detected via RecorderStats deltas with a bounded poll; timeout = no file for this generation -> abort the empty row; FinalizeFailed keeps the row (D-04 never lose the file)
- [Phase 08]: Coordinator busy-guard is target != null (state stays Recording between files; target-null after a split is the re-arm window); orchestration runs on a coordinator-owned non-cancelled worker scope (supervisor closer precedent)
- [Phase 08]: D-08 saved chip вместо platform Toast (на API 30+ Toast ненадёжно тапается): one-shot clickable Overlay-чип «Запись сохранена» в badge overlay + auto-hide ~4 с; тап = ACTION_VIEW + setDataAndType(uri, video/mp4) + FLAG_GRANT_READ_URI_PERMISSION; uri никогда не логируется (T-8-08)
- [Phase 08]: REC кнопка в ряду оверлея между archive-кнопками и snapshot (sound / quality / REC / snapshot / fullscreen, D-06); ориентационных ворот кроме существующей видимости ряда нет; idle FiberManualRecord = белый, active StopCircle = RecAccent (0xFFFF5252)
- [Phase 13]: Digest uri= uses the request URI (RFC 7616 Q2#2 camera convention); DigestAuth stays stateless, RtspClient owns nc/nonce bookkeeping
- [Phase 13]: Keepalive answers on the mixed stream routed by CSeq through handleControl→noteKeepaliveAnswer; unmatched async 4xx/5xx while live also terminate (Q3#8 conservative)
- [Phase 13]: RtspCameraLink emits constant useCount=0 units with width/height=0 (decoder sizes from csd); transportType injected until plan 13-03 adds TransportType.RTSP

MP4A-LATM audio = explicit UnsupportedCodec refusal; PCMU/unknown audio ignored (silent live keeps working)
New FU-A start before previous AU marker abandons the pending AU (pendingResets), never emits truncated units
Pending FU-A cap 1 MiB (T-13-01); SdpParser total via catch-all Failed guard (T-13-03)

- [Phase 13]: Separate Room DB yicamalt_rtsp.db (no destructive fallback) + dedicated encrypted prefs yicamalt_rtsp isolate RTSP sources from every cloud-refresh replaceAll and the real logout wipe — proven by JVM tests running CameraRegistry.clearSignedOutData against the second DB. — Separate Room DB yicamalt_rtsp.db (no destructive fallback) + dedicated encrypted prefs yicamalt_rtsp isolate RTSP sources from every cloud-refresh replaceAll and the real logout wipe — proven by JVM tests running CameraRegistry.clearSignedOutData against the second DB.
- [Phase 13]: RtspCredentialsSource binds the P2pCredentialsSource port with a CONCRETE CameraRegistry delegate (port-to-wrapper while requesting the port is a Dagger cycle); refresh on an rtsp:<id> never networks — proven by subclass-counting tests.

Edit-form prefill leaves login AND password blank = keep-at-store semantics (display URL carries no userinfo per D-03); typed values replace.
D-05 probe runs the same RtspClient in new probeMode (stop after SETUP video, TEARDOWN, no PLAY) — no second digest implementation; rtsps:// answers Protocol(rtsps-unsupported).
CameraListViewModelTest merge suites ride an open-class repository flow-double instead of Robolectric+Room (DB survival already proven by RtspPersistenceTest).

- [Phase 13]: RTSP live UX gates derive from the credentials port transport (isRtsp), never from the deviceId string shape; AuthFailed emits EditSourceRequested once per transition edge (RTSP only) and AppShell hosts the 13-04 edit dialog over the live screen (D-11 repair path).
- [Phase 13]: PROTOCOL(404) stays NETWORK-class retries with the URL hint riding Exhausted/Fatal messages (Q6 open-question 3 closed); settings refusals are toast-on-attempt, talk hidden, archive HIDDEN via untouched ArchiveSupport - three refusal shapes by affordance cost (D-12).
- [Phase 13]: [Phase 13]: 13-07 GAP-1 matrix (TEST-ONLY): aggregation arm confirmed WIDER than plan calibration — same-ts multi-NAL single-packet groups abandon too (not only marker-less runs), so 13-08 must accumulate same-ts packets into one AU; audio loss has TWO causes (ch1 RTCP-gate swallow + depacketizeAac rejects sizelength=16 headers outright); awaitKeepaliveAnswer split-answer observed benign at this seam.
- [Phase 13]: 13-08 GAP-1 fix (GREEN inversion of the 13-07 matrix): AU-boundary rule is now marker OR payload-ts-change close with same-ts accumulation (pre-IDR SPS/PPS attach forward; abandon only for same-ts FU-A restarts / incomplete chains crossing ts); depacketizeAac byte-aligned RFC 3640 header iteration accepts lab sl=16/il=3; audio-ch1 row re-pinned as SETUP-channel-authority drop+count (no pt-first reorder, lab quirk fixed at source in 13-09). — 13-08 GAP-1 fix (GREEN inversion of the 13-07 matrix): AU-boundary rule is now marker OR payload-ts-change close with same-ts accumulation (pre-IDR SPS/PPS attach forward; abandon only for same-ts FU-A restarts / incomplete chains crossing ts); depacketizeAac byte-aligned RFC 3640 header iteration accepts lab sl=16/il=3; audio-ch1 row re-pinned as SETUP-channel-authority drop+count (no pt-first reorder, lab quirk fixed at source in 13-09).

- [Phase 13]: 13-06 close-out — Phase 13 accepted on lab-device evidence: GRACE docs current (M-RTSP-LINK/M-RTSP-SOURCES + 10 CrossLinks + V-M-RTSP-*), full gate 100 suites / 1289 tests / 0 failures, DV-13-01..08 + DV-13-10 PASS on Mi 9, DV-13-09 N/A (no H.265 source). Deliverable is the RTSP transport itself: in-house client, encrypted add flow, separate DB/prefs survival, live/grid/snapshot/REC through the unchanged pipeline, clear refusal shapes.
- [Phase 13]: Backlog N3 (not a blocker) — REC armed on a muted live writes a video-only MP4 (Mp4Recorder opens the audio track from frames already queued; RecordingAudioTap is muted-gated; live starts muted per D-05). Decide the audio track from stream AAC presence (aOut>0 / BLOCK_AUDIO_FIRST) or surface the omission in the saved chip.

- [Lab] `.rtsp-lab/` (gitignored, never committed): two servers — :8554 digest MD5 qop=auth (`--auth labuser …`) and :8555 anonymous; launch `python -B rtsp_lab_server.py` from `.rtsp-lab/`. Processes do NOT survive a machine reboot — relaunch both ports before any device session. Wire format must be RFC 3640 (12-byte RTP header + AU headers sl=16/il=3); the deadline-based recv loop is load-bearing for soak stability. MIUI automation notes (portal rotation lock, KEYCODE_BACK, keyboard offset) live in 13-DEVICE-VERIFICATION.md §2.7/§2.8.

### Pending Todos

- N3 backlog: REC-on-muted-live audio-track decision (see Decisions, Phase 13 close-out row)
- Optional: add an H.265-only stream to the lab so DV-13-09 can leave N/A; first real Dahua/Reolink camera on the LAN should re-run DV-13-01/02/07 against vendor quirks

### Blockers/Concerns

- Phases 11 и 12 требуют `/gsd-plan-phase --research-phase` — захват командного канала (mitm/pcap/dex) главный риск milestone
- Phase 13 device-риск снят: транспорт подтверждён на Mi 9; остаточный риск — все device-вердикты получены на purpose-built лабе (digest MD5 qop=auth, TCP-interleaved H.264+AAC), реальная вендорская камера (Dahua/Reolink) ещё не пробовалась
- Phase 14 (optional) — research-phase, если запускается; решение пользователя после Phase 13
- Верификация только на физическом Mi 9 по USB (эмулятор недоступен) — device-итерации медленные
- MediaMuxer формат сэмплов (Annex-B vs AVCC) на Mi 9 не решён — первая device-задача Phase 8

## Deferred Items

Items acknowledged and deferred at milestone close, most recent first:

| Category | Item | Status | Deferred At | Milestone |
|----------|------|--------|-------------|-----------|
| deferred_items | EventMediaFiles.wipeAll игнорирует результат deleteRecursively() | promoted to v1.1 → DEBT-01 (Phase 9) | 2026-11-21 | v1.0 → v1.1 |

*Прочие caveats v1.0 (6 требований с оговорками) — в `.planning/milestones/v1.0-MILESTONE-AUDIT.md`; backlog 999.1/999.2 закрыт 2026-11-18/19.*

## Session Continuity

Last session: 2026-12-08T17:44:48.291Z
Stopped at: Completed 13-06-PLAN.md (phase 13 close-out)
Resume file: None

## Operator Next Steps

- Phase 13 закрыта — выбрать следующее: `/gsd-plan-phase 11` (PTZ/настройки, нужен RE-захват), `/gsd-plan-phase 12` (talk-back, потребляет захват 11) или решение по optional Phase 14
- Триаж N3 в backlog до старта Phase 14
