---
gsd_state_version: "1.0"
milestone: v1.1
milestone_name: Управление камерой и медиа
current_phase: 8
current_phase_name: Запись live-стрима в MP4
status: executing
stopped_at: Phase 8 context gathered
last_updated: "2026-11-28T15:41:40.090Z"
last_activity: 2026-11-28
last_activity_desc: "создан roadmap v1.1: 7 фаз, 21/21 требований замаплены (coverage 100%)"
state_head: d40e2927628dd1c815cb85abffb74475350ffa20
progress:
  total_phases: 7
  completed_phases: 0
  total_plans: 5
  completed_plans: 0
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-11-28)

**Core value:** Открыть приложение → увидеть свои камеры → смотреть живое видео с любой из них, из любой сети, без подписки.
**Current focus:** Milestone v1.1 «Управление камерой и медиа» — Phase 8 «Запись live-стрима в MP4», ready to plan

## Current Position

Phase: 8 (Запись live-стрима в MP4) — READY TO EXECUTE
Plan: — (фаза ещё не запланирована)
Status: Ready to execute
Last activity: 2026-11-28 — создан roadmap v1.1: 7 фаз, 21/21 требований замаплены (coverage 100%)

Progress: [░░░░░░░░░░] 0%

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

Last session: 2026-11-28T14:07:16.432Z
Stopped at: Phase 8 context gathered
Resume file: .planning/phases/08-zapis-live-strima-v-mp4/08-CONTEXT.md

## Operator Next Steps

- `/gsd-plan-phase 8`
