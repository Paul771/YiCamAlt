# Roadmap: YiCamAlt

## Overview

Milestone v1.1 «Управление камерой и медиа» (закрыт 2026-12-08, релиз 1.1.0) доводит YiCamAlt до полноценной замены официального приложения: запись live-стрима в MP4, локальные уведомления о событиях, сетка 2×2, PTZ-джойстик и настройки камеры (IR/LED) по реальному захваченному протоколу, двусторонний звук (talk-back) и новый класс источников — RTSP-камеры (старый телефон / внешние камеры), с опциональным встроенным режимом «камера» на старом телефоне. Порядок фаз продиктован неизвестными, а не ценностью фич: zero-RE фазы (запись, уведомления, grid) идут первыми и держат темп релиза, capture-зависимые (PTZ/настройки, talk-back) — после одного общего mitm/pcap/dex-захвата, независимый транспорт (RTSP) и опциональный вариант B — последними. Обоснование формы — `.planning/research/SUMMARY.md` (Implications for Roadmap, Research Flags, Pitfalls).

## Milestones

- ✅ **v1.0 MVP** — Phases 1-7 (shipped 2026-11-21): 75 plans, UAT на Xiaomi Mi 9, подписанный релиз 1.0.2. Архив: `.planning/milestones/` (`v1.0-ROADMAP.md`, `v1.0-REQUIREMENTS.md`, `v1.0-phases/`, `v1.0-MILESTONE-AUDIT.md`); итоги — `.planning/MILESTONES.md`. Backlog 999.1/999.2 закрыт 2026-11-18/19.
- ✅ **v1.1 Управление камерой и медиа** — Phases 8-13 (shipped 2026-12-08): 27 plans, релиз 1.1.0, Mi 9 UAT PASS. Архив: .planning/milestones/ (1.1-ROADMAP.md, 1.1-REQUIREMENTS.md). Phase 14 «Телефон как камера» отложена в backlog (PHCAM-01).

## Phases

**Phase Numbering:**

- Integer phases (8, 9, 10, ...): плановая работа v1.1 — нумерация продолжается после v1.0, закончившейся на Phase 7
- Decimal phases (N.1, N.2): срочные вставки через `/gsd-phase --insert`, между соседними integer-фазами

- [x] **Phase 8: Запись live-стрима в MP4** - Кнопка/индикатор REC, MediaMuxer, файл в Movies/YiCamAlt, один файл на генерацию; threading-аддендум конвейера (completed 2026-11-30)
- [x] **Phase 9: Локальные уведомления о событиях** - WorkManager 2.9.1 polling ≥15 мин, per-camera тумблеры и тихие часы, MIUI-онбординг; техдолг EventMediaFiles.wipeAll (completed 2026-12-02)
- [x] **Phase 10: Grid 2×2 (мультикамерный обзор)** - До 4 камер одновременно, caps-probe деградация, одна активная аудио-плитка; Robolectric-тесты ViewModel (completed 2026-12-02)
- [x] **Phase 11: Командный канал (RE) + PTZ и настройки камеры** - Один mitm/pcap/dex-захват → PTZ-джойстик и IR/LED по реальному протоколу; `v8/device/control` подтверждается или удаляется
- [x] **Phase 12: Talk-back (двусторонний звук)** - Push-to-talk half-duplex с приглушением downlink, RECORD_AUDIO flow; потребляет захват Phase 11
- [x] **Phase 13: RTSP-источники (вариант A)** - RTSP-камеры как новый CameraLink: отдельная таблица rtsp_sources + Migration(3,4), live/снапшот/плитки grid; Mi 9 UAT PASS (completed 2026-12-08)
- [ ] **Phase 14: Телефон как камера (вариант B, optional)** — ⏸ deferred в backlog (2026-12-08): варианта A достаточно, спрос не подтверждён - Встроенный режим «камера» на старом телефоне публикует RTSP, потребляемый Phase 13; запускается только если спрос остался

## Phase Details

### Phase 8: Запись live-стрима в MP4

**Goal**: Пользователь записывает текущий live-просмотр в MP4 одним нажатием — без риска сломать видеоконвейер и без порчи файлов при смене качества.
**Depends on**: Nothing (первая фаза v1.1, строится на конвейере v1.0); общий threading-аддендум конвейера входит в эту фазу и обязателен до кода остальных v1.1-фаз (Pitfall 9)
**Requirements**: REC-01, REC-02
**Success Criteria** (what must be TRUE):

  1. Пользователь нажимает запись на live-экране — появляется индикатор REC; после остановки MP4 лежит в Movies/YiCamAlt через MediaStore и сразу открывается в плеере
  2. Запись переживает reset декодера и переключение HD↔SD в середине: одна генерация = один валидный воспроизводимый файл, испорченных MP4 не остаётся
  3. Включённая запись не влияет на live: видео и звук не замирают и не деградируют — tap пассивный (drop-oldest), muxing не блокирует конвейер и потоки P2P-чтения

**Plans**: 5/5 plans executed (completed 2026-11-30)

Plans:
**Wave 1**

- [x] 08-01-PLAN.md — Recording engine: RecordingTap (passive drop-oldest tee) + Mp4Recorder (media-recorder thread, MuxerSink seam) + NalUtils.toAvcc; one-file-per-generation JVM contract (REC-02)
- [x] 08-02-PLAN.md — RecordingStore: two-phase MediaStore port (Movies/YiCamAlt, IS_PENDING/finalize/abort) + RecordingSpec (REC-01 storage)

**Wave 2** *(blocked on Wave 1 completion)*

- [x] 08-03-PLAN.md — RecordingCoordinator (session-scoped lifecycle, D-02..D-05) + LiveViewModel wiring (toggle, UI state, saved event)

**Wave 3** *(blocked on Wave 2 completion)*

- [x] 08-04-PLAN.md — REC UI: кнопка в ряду оверлея, красная точка + счётчик, тост с открытием в плеере (D-06/D-07/D-08)

**Wave 4** *(blocked on Wave 3 completion)*

- [x] 08-05-PLAN.md — GRACE-доки (threading addendum, граф, верификация, PROJECT_STATUS) + Mi 9: Annex-B/AVCC probe и device-дриллы REC-01/REC-02

### Phase 9: Локальные уведомления о событиях

**Goal**: Пользователь узнаёт о новых событиях камеры без открытия приложения — локальным опросом облачной ленты (без vendor push), с управлением на каждую камеру и тихими часами.
**Depends on**: Нет жёсткой зависимости от Phase 8; порядок исполнения 8 → 9
**Requirements**: NOTF-02, NOTF-03, NOTF-04, NOTF-05, DEBT-01
**Success Criteria** (what must be TRUE):

  1. Новое облачное событие приносит локальное уведомление в пределах очередного цикла опроса (периодический опрос ≥15 мин, WorkManager, без vendor push)
  2. На экране настроек уведомлений пользователь включает/выключает события по каждой камере и задаёт тихие часы; в тихие часы уведомления не приходят
  3. Тап по уведомлению открывает приложение сразу на ленте событий
  4. Первый запуск ведёт пользователя по настройкам MIUI (автозапуск/батарея), а состояние фонового опроса видно в приложении
  5. Очистка медиа-кэша событий проверяет результат deleteRecursively() и явным логом сообщает о неудачных удалениях вместо молчаливого игнора (видно в diag-логе)

**Plans**: 4/4 plans executed (completed 2026-12-02)

Plans:
**Wave 1**

- [x] 09-01-PLAN.md — Vertical tracer slice: WorkManager 2.9.1 + Hilt-Work + EventPollWorker + EventNotifier + EventDao.since + DEBT-01 (EventMediaFiles.wipeAll)

**Wave 2** *(blocked on Wave 1 completion)*

- [x] 09-02-PLAN.md — NotificationPolicy (per-camera + quiet hours), value-free deep-link (NOTF-04), and Settings UI (NOTF-03)

**Wave 3** *(blocked on Wave 2 completion)*

- [x] 09-03-PLAN.md — MIUI autostart/battery onboarding + POST_NOTIFICATIONS runtime permission (NOTF-05)

**Wave 4** *(blocked on Wave 3 completion)*

- [x] 09-04-PLAN.md — GRACE docs sync (knowledge-graph, development-plan, verification-plan, PROJECT_STATUS) + Mi 9 device verification (09-DEVICE-VERIFICATION.md)

**UI hint**: yes

### Phase 10: Grid 2×2 (мультикамерный обзор)

**Goal**: Пользователь видит до 4 камер одновременно в сетке 2×2 и открывает любую на весь экран; слабое устройство деградирует предсказуемо (меньше плиток / SD-потоки), а не роняет P2P-сессии.
**Depends on**: Технически строится на supervisor-стеках v1.0; порядок исполнения 10 после 8-9; caps-probe и спайк concurrent-сессий на Mi 9 (вендорские кики `IOTYPE_WATCH_COUNT`) — внутри фазы, до commitment UX
**Requirements**: GRID-01, GRID-02, DEBT-02
**Success Criteria** (what must be TRUE):

  1. Пользователь открывает сетку и видит до 4 камер одновременно в 2×2, все плитки без звука; тап по плитке открывает полноэкранный live той камеры
  2. На устройстве, где 4 сессии превышают лимиты (инстансы декодера / вендор-сессии), сетка показывает меньше плиток или SD-only потоки с явным состоянием — вместо сломанных/чёрных плиток
  3. Звук в сетке — одна активная плитка: включение звука на одной плитке глушит остальные (без одновременного аудио)
  4. Логика grid/ViewModel покрыта Robolectric-тестами, зелёными в JVM-наборе без устройства

**Plans**: 3/3 plans executed (completed 2026-12-02)

Plans:
**Wave 1**

- [x] 10-01-PLAN.md — Vertical tracer slice + engine: DeviceCapsProbe (MediaCodecList maxInstances + fallback 2) & GridCoordinator (0..4 LiveSessionSupervisors, SD forcing, single-active-audio mutex, handoff drain) + JVM tests (GRID-01, GRID-02)

**Wave 2** *(blocked on Wave 1 completion)*

- [x] 10-02-PLAN.md — GridViewModel + GridScreen (2×2 TextureView tiles, muted default, single-audio toggle, degradation banner) + AppShellScreen wiring + DEBT-02 Robolectric GridViewModelTest (GRID-01, GRID-02, DEBT-02)

**Wave 3** *(blocked on Wave 2 completion)*

- [x] 10-03-PLAN.md — GRACE docs sync (development-plan, knowledge-graph, verification-plan, PROJECT_STATUS) + full :app:testDebugUnitTest :app:assembleDebug + Mi 9 concurrent-session/VPU spike & UAT (10-DEVICE-VERIFICATION.md)

**UI hint**: yes

### Phase 11: Командный канал (RE) + PTZ и настройки камеры

**Goal**: Пользователь управляет поворотной камерой и настройками (IR-подсветка, LED) по реальному захваченному протоколу; выдуманный эндпоинт `v8/device/control` подтверждается захватом или удаляется.
**Depends on**: Порядок исполнения после 8-10; RE-тулчейн v1.0 (mitmproxy/apk-mitm/jadx); захват можно готовить параллельно с Phases 8-10
**Requirements**: CTRL-03, CTRL-04, CTRL-05, CTRL-06
**Research**: `--research-phase` — план захвата (mitm/pcap/dex) и есть главный результат планирования; payload-таблицы IOCTRL фиксируются в `docs/PROJECT_STATUS.md`
**Success Criteria** (what must be TRUE):

  1. На PTZ-камере пользователь держит и ведёт джойстик на live-экране — камера физически поворачивается; при отпускании движение прекращается; на камерах без PTZ джойстик отсутствует
  2. Из settings-sheet на live-экране пользователь переключает IR-режим auto/on/off — камера видимо меняет ночной режим
  3. Пользователь переключает статусный LED — диод на камере физически отражает выбранное состояние
  4. Все команды идут по захваченному реальному каналу: джойстик — in-session IOCTRL, редкие тумблеры — захваченный cloud-эндпоинт, проверенный удалённо на устройстве; временный `POST v8/device/control` подтверждён захватом или удалён из кода

**Plans**: 3/3 plans executed (completed 2026-12-03)

Plans:
**Wave 0** *(RE Capture Gate)*

- [x] 11-01-PLAN.md — RE Capture (Stage A DEX/native scan + Stage B mitmproxy/Mi 9 verification): lock PTZ, IR (`auto`/`on`/`off`), Status LED, PTZ capability, `v8/device/control` verdict (`CTRL-06`), and Phase 12 talk-back metadata in `11-CAPTURE-FINDINGS.md` & `docs/PROJECT_STATUS.md`

**Wave 1** *(blocked on Wave 0 completion)*

- [x] 11-02-PLAN.md — Command codecs & session wiring: `CameraControlCodec` (TNP BE / TUTK LE), `CommandLinkPort` / `SupervisorCommandPort`, `ptzSupported` capability (`DeviceRecordParser` / `CameraEntity` v4), `CTRL-06` `v8/device/control` cleanup/update, `LiveViewModel` PTZ/IR/LED & JVM tests

**Wave 2** *(blocked on Wave 1 completion)*

- [x] 11-03-PLAN.md — UI & Verification: `PtzJoystickOverlay` + `CameraSettingsSheet` in `LiveViewScreen`, GRACE docs sync, `:app:testDebugUnitTest :app:assembleDebug`, and Xiaomi Mi 9 UAT (`11-DEVICE-VERIFICATION.md`)

**UI hint**: yes

### Phase 12: Talk-back (двусторонний звук)

**Goal**: Пользователь говорит в камеру с live-экрана — half-duplex push-to-talk с приглушением нижнего канала (echo-safe).
**Depends on**: Phase 11 (жёсткая — потребляет захваченный speaker-start IOCTRL и исходящий кодек per-transport)
**Requirements**: TB-01, TB-02
**Research**: `--research-phase` — byte-exact захват backchannel-фреймов per-transport (TNP/TUTK); выбор кодека (G.726/AAC/PCM) и решение по вендор-библиотеке (`vendor-natives.sha256` re-pin) следуют из захвата
**Success Criteria** (what must be TRUE):

  1. Пользователь держит кнопку push-to-talk на live-экране — голос слышен из динамика камеры; нижний (downlink) звук приглушён, пока кнопка зажата, и возвращается при отпускании
  2. Отпускание кнопки чисто завершает speak-сессию; повторные циклы «нажал-держал-отпустил» продолжают работать без вендорских киков и зависших сессий
  3. Первое использование talk-back запрашивает RECORD_AUDIO; при отказе видно понятное состояние с путём повторного запроса; после выдачи разрешения talk-back работает без перезапуска приложения

**Plans**: 3/3 plans executed (completed 2026-12-03)

Plans:
**Wave 1**

- [x] 12-01-PLAN.md — Protocol, native & transport layer: `TalkbackCodec`, `TalkbackCodecTest`, `AVAPIs`/`TutkNative`/`AndroidTutkNative`, `CameraLink`/`TnpCameraLink`/`TutkCameraLink` (`tutk-<n>-txa` in `IO_THREADS`), `TalkbackLinkPort`/`SupervisorTalkbackPort`, and `LiveSessionSupervisor` (TB-01)

**Wave 2** *(blocked on Wave 1 completion)*

- [x] 12-02-PLAN.md — Media & supervisor integration: `TalkbackAudioEngine` (`media-talkback`) + `TalkbackAudioEngineTest`, `AacDecoder.setMuted` + `LiveAudioOutput.setMuted` + `AacDecoderMuteTest`, and `LiveSessionSupervisorTest` + `RedactionScanner` sweep (TB-01)

**Wave 3** *(blocked on Wave 2 completion)*

- [x] 12-03-PLAN.md — UI, GRACE docs sync & Mi 9 UAT: `AndroidManifest` `RECORD_AUDIO`, `LiveViewModel` PTT + `LiveViewModelTest`, `LiveViewScreen` PTT + denied recovery, GRACE docs sync, `:app:testDebugUnitTest :app:assembleDebug`, and `12-DEVICE-VERIFICATION.md` (TB-01, TB-02)

**UI hint**: yes

### Phase 13: RTSP-источники (вариант A)

**Goal**: Пользователь добавляет внешнюю RTSP-камеру (или старый телефон) по URL и учётным данным и смотрит её в том же приложении: список, live, снапшот, плитка grid.
**Depends on**: Phase 10 — RTSP-плитки встраиваются в grid и его деградацию; порядок исполнения 12 → 13
**Requirements**: RTSP-01, RTSP-02, RTSP-03, RTSP-04
**Research**: lite — спайк «библиотека (rtsp-client-android no-decode) vs in-house клиент» на входе в фазу; RTP/SDP/digest-auth крайние случаи; cleartext policy для пользовательских хостов
**Success Criteria** (what must be TRUE):

  1. Пользователь добавляет RTSP-камеру по URL и учётным данным; учётные данные хранятся зашифрованно
  2. RTSP-камера появляется в списке рядом с Yi-камерами, и её live воспроизводится тем же плеером/конвейером, что и у P2P-камер
  3. RTSP-источники переживают refresh облачных камер и logout/login — отдельная таблица Room, неразрушающая миграция
  4. RTSP-камера делает снапшоты и участвует в grid; неподдерживаемые для неё возможности (PTZ, архив, talk-back) дают понятный отказ вместо сломанного экрана

**Plans**: 9/9 plans complete (2026-12-08; gap-closure 13-07..13-09 closed GAP-1 before the UAT checkpoint)

Plans:
**Wave 1**

- [x] 13-01-PLAN.md — Pure-Kotlin RTSP protocol core: `RtspTypes`, `DigestAuth` (RFC 7616), `SdpParser` (first-video-track, H.265/MJPEG → UnsupportedCodec), `RtpDepacketizer` ($-framing, FU-A/STAP-A→Annex-B, AAC-hbr→ADTS) + JVM fixtures (RTSP-02 tracer foundation)

**Wave 2** *(blocked on Wave 1 completion)*

- [x] 13-02-PLAN.md — Tracer slice completion: `RtspClient` (OPTIONS/DESCRIBE/SETUP/PLAY/TEARDOWN, digest replay, keepalive/454) vs loopback `FakeRtspServer` + `RtspCameraLink` with Q6 error mapping, constant generation (RTSP-02)

**Wave 3** *(blocked on Wave 2 completion)*

- [x] 13-03-PLAN.md — Persistence: separate DB `yicamalt_rtsp.db` v1 (no destructive fallback), per-key encrypted prefs `yicamalt_rtsp`, repository + schema export, logout/cloud-refresh survival tests (RTSP-01, RTSP-03)

**Wave 4** *(blocked on Wave 3 completion)*

- [x] 13-04-PLAN.md — Transport registration + add/manage flow: `TransportType.RTSP` dispatch, `RtspLinkFactory`, credentials rebind, probe-gated add/edit dialog VM, merged camera list UI/badges, `network_security_config` cleartext (RTSP-01, RTSP-02, RTSP-03)

**Wave 5** *(blocked on Wave 4 completion)*

- [x] 13-05-PLAN.md — Live/grid integration: RTSP capability gating (talk/archive/settings refusals), AuthFailed/404 repair path → edit-source, linkErrorMessage RTSP cases, grid merged tiles, snapshot/REC confirmation (RTSP-02, RTSP-04)

**Wave 6** *(blocked on Wave 5 completion; blocking device checkpoint)*

- [x] 13-06-PLAN.md — GRACE docs sync (M-RTSP-LINK/M-RTSP-SOURCES, V-M-RTSP-*) + full :app:testDebugUnitTest :app:assembleDebug gate + `13-DEVICE-VERIFICATION.md` DV-13-01…10 Mi 9 UAT (RTSP-01…04)

**Wave 7** *(gap closure — GAP-1 from 13-DEVICE-VERIFICATION.md §2.5)*

- [x] 13-07-PLAN.md — GAP-1 diagnostic-first repro: FakeRtspServer lab-style continuous $-frame pump, end-to-end socket AU-emission + Streaming tests, RtpDepacketizer fuzz chunk-boundary suite (expected RED localizing the root cause)

**Wave 8** *(blocked on 13-07)*

- [x] 13-08-PLAN.md — GAP-1 fix: AU-close rule (ts-change closes marker-less AUs, truncation invariant kept), channel/RTCP routing + keepalive-handoff corrections per 13-07 evidence; full rtsp+live gate green

**Wave 9** *(blocked on 13-08; device checkpoint)*

- [x] 13-09-PLAN.md — Device re-UAT: lab server digest-auth mode (wrong-password negative), rebuild/deploy APK, DV-13-01…08 drills via adb filled into 13-DEVICE-VERIFICATION.md, verification-plan.xml gap-fix evidence, human sign-off checkpoint

**UI hint**: yes

### Phase 14: Телефон как камера (вариант B, optional)

**Goal**: Старый телефон с приложением в режиме «камера» отдаёт RTSP-поток, который другое устройство добавляет как обычный RTSP-источник — end-to-end «телефон как камера» без нового клиентского кода.
**Depends on**: Phase 13 (жёсткая — путь потребления Variant A уже готов); OPTIONAL — запускается только если после Phase 13 спрос остался непокрытым
**Requirements**: PHCAM-01
**Research**: `--research-phase`, если фаза запускается — координаты RTSP-сервер-артефакта (StreamPack/RootEncoder/in-house), правила FGS/target-34, ограничения телефона-донора (MIUI, батарея)
**Success Criteria** (what must be TRUE):

  1. На телефоне-доноре пользователь включает режим «камера» (только при видимом приложении — FGS/target-34) и видит превью и RTSP-адрес для ввода на другом устройстве
  2. Другой телефон с YiCamAlt добавляет этот поток как обычный RTSP-источник и смотрит live с донора — end-to-end, без изменений клиентского кода
  3. Пока приложение донора видно, поток стабильно публикуется; выключение режима чисто завершает RTSP-сервер и поток

**Plans**: 0/TBD (Not started — optional, решение после Phase 13)

Plans:
*(планы не создаются, пока фаза не запущена; строки ниже были артефактом копирования блока Phase 10 и удалены при планировании Phase 13)*

**UI hint**: no

## Progress

**Execution Order:** 8 → 9 → 10 → 11 → 12 → 13 → 14 (Phase 14 optional — решение пользователя после Phase 13)

| Phase | Milestone | Plans Complete | Status | Completed |
|-------|-----------|----------------|--------|-----------|
| 8. Запись live-стрима в MP4 | v1.1 | 5/5 | Complete | 2026-11-30 |
| 9. Локальные уведомления о событиях | v1.1 | 4/4 | Complete | 2026-12-02 |
| 10. Grid 2×2 (мультикамерный обзор) | v1.1 | 3/3 | Complete | 2026-12-02 |
| 11. Командный канал (RE) + PTZ и настройки камеры | v1.1 | 3/3 | Complete | 2026-12-03 |
| 12. Talk-back (двусторонний звук) | v1.1 | 3/3 | Complete | 2026-12-03 |
| 13. RTSP-источники (вариант A) | v1.1 | 9/9 | Complete | 2026-12-08 |
| 14. Телефон как камера (вариант B, optional) | v1.1 | 0/0 | Deferred (backlog) | - |

## Coverage

21/21 требований v1.1 замаплены, каждое ровно в одну фазу:

- REC-01, REC-02 → Phase 8
- NOTF-02, NOTF-03, NOTF-04, NOTF-05, DEBT-01 → Phase 9
- GRID-01, GRID-02, DEBT-02 → Phase 10
- CTRL-03, CTRL-04, CTRL-05, CTRL-06 → Phase 11
- TB-01, TB-02 → Phase 12
- RTSP-01, RTSP-02, RTSP-03, RTSP-04 → Phase 13
- PHCAM-01 → Phase 14 (optional)

Полная трассировка со статусами — `.planning/REQUIREMENTS.md` (Traceability).

---
*Roadmap v1.1 created: 2026-11-28 — Phases 8-14, numbering continues after v1.0 (ended at Phase 7); shape follows `.planning/research/SUMMARY.md` (granularity config is coarse, но 7 фаз оправданы разбросом 21 требования и границей capture-зависимости)*
