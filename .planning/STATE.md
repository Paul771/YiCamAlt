---
gsd_state_version: "1.0"
milestone: v1.1
milestone_name: Управление камерой и медиа
current_phase: 11
current_phase_name: Командный канал (RE) + PTZ и настройки камеры
status: ready
stopped_at: Completed 11-01-PLAN.md
last_updated: "2026-12-02T19:17:40.417Z"
last_activity: 2026-12-02
last_activity_desc: Phase 10 plan 10-03 (GRACE sync + Mi 9 UAT) completed
state_head: 5ed7474ff47e15a949fbcd4abd90d88d961c1f8b
progress:
  total_phases: 7
  completed_phases: 3
  total_plans: 15
  completed_plans: 13
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-11-28)

**Core value:** Открыть приложение → увидеть свои камеры → смотреть живое видео с любой из них, из любой сети, без подписки.
**Current focus:** Phase 11 — Командный канал (RE) + PTZ и настройки камеры

## Current Position

Phase: 11 (Командный канал (RE) + PTZ и настройки камеры) — READY TO PLAN (requires --research-phase)
Plan: 0 of TBD
Status: Phase 10 complete (1177/0 JVM + Mi 9 UAT passed); ready for Phase 11
Last activity: 2026-12-02 — plan 10-03 completed

Progress: [████░░░░░░] 43%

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

### Pending Todos

None yet.

### Blockers/Concerns

- Phases 11 и 12 требуют `/gsd-plan-phase --research-phase` — захват командного канала (mitm/pcap/dex) главный риск milestone
- Phase 13 — lite research (спайк клиента на входе в фазу); Phase 14 — research-phase, если запускается; Phases 8-10 — standard patterns, research не нужен
- Верификация только на физическом Mi 9 по USB (эмулятор недоступен) — device-итерации медленные
- MediaMuxer формат сэмплов (Annex-B vs AVCC) на Mi 9 не решён — первая device-задача Phase 8

## Deferred Items

Items acknowledged and deferred at milestone close, most recent first:

| Category | Item | Status | Deferred At | Milestone |
|----------|------|--------|-------------|-----------|
| deferred_items | EventMediaFiles.wipeAll игнорирует результат deleteRecursively() | promoted to v1.1 → DEBT-01 (Phase 9) | 2026-11-21 | v1.0 → v1.1 |

*Прочие caveats v1.0 (6 требований с оговорками) — в `.planning/milestones/v1.0-MILESTONE-AUDIT.md`; backlog 999.1/999.2 закрыт 2026-11-18/19.*

## Session Continuity

Last session: 2026-12-02T19:17:40.347Z
Stopped at: Completed 11-01-PLAN.md
Resume file: None

## Operator Next Steps

- `/gsd-plan-phase 8`
