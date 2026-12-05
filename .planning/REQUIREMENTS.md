# Requirements: YiCamAlt — Milestone v1.1 «Управление камерой и медиа»

**Defined:** 2026-11-28
**Core Value:** Открыть приложение → увидеть свои камеры → смотреть живое видео с любой из них, из любой сети, без подписки.

## v1 Requirements

Requirements for milestone v1.1. Each maps to roadmap phases (Phase 8+).

### Control (PTZ и настройки камеры)

- [x] **CTRL-03**: User can pan/tilt a PTZ-capable camera with a tap-hold-move joystick overlay on live view; releasing the joystick stops the movement. Joystick скрыт для камер без PTZ
- [x] **CTRL-04**: User can switch IR night-vision mode (auto / on / off) from the live-view settings sheet
- [x] **CTRL-05**: User can toggle the camera status LED from the live-view settings sheet
- [x] **CTRL-06**: Команды PTZ/IR/LED идут по захваченному реальному каналу (in-session IOCTRL при подключении; захваченный cloud-эндпоинт удалённо). Временный эндпоинт `POST v8/device/control` подтверждается захватом или удаляется

### Talk-back (двусторонний звук)

- [x] **TB-01**: User can push-to-talk to the camera speaker from live view; downlink audio mutes while the talk button is held (half-duplex, echo-safe)
- [x] **TB-02**: App requests RECORD_AUDIO at first talk-back use and shows a clear denied-permission state with a retry path

### Recording (запись live)

- [x] **REC-01**: User can start and stop a manual recording of live view; a REC indicator is visible while recording; the MP4 lands in Movies/YiCamAlt via MediaStore
- [x] **REC-02**: A recording in progress finalizes cleanly (valid MP4, no corruption) on decoder reset or HD↔SD quality change (one file per generation)

### Grid (мультикамерный вид)

- [x] **GRID-01**: User can view up to 4 cameras simultaneously in a 2×2 grid; tiles are muted; tapping a tile opens fullscreen live view
- [x] **GRID-02**: Grid degrades gracefully per a device caps probe (fewer tiles / SD-only streams) instead of failing P2P sessions

### Notifications (уведомления о событиях)

- [x] **NOTF-02**: User receives a local notification when a new cloud event arrives (periodic local polling ≥15 min, no vendor push)
- [x] **NOTF-03**: User can toggle event notifications per camera and configure quiet hours
- [x] **NOTF-04**: Tapping a notification opens the app on the events feed
- [x] **NOTF-05**: First-run guidance explains the MIUI autostart/battery settings required for reliable background polling

### RTSP sources (телефон / внешние камеры — Variant A)

- [x] **RTSP-01**: User can add an RTSP camera by URL and credentials; credentials are stored encrypted
- [x] **RTSP-02**: An RTSP camera appears in the camera list and opens live view through the same video pipeline as P2P cameras
- [x] **RTSP-03**: RTSP sources persist across cloud camera refreshes in a separate Room table (explicit non-destructive migration)
- [x] **RTSP-04**: An RTSP camera supports snapshots and grid tiles; unsupported capabilities refuse with a clear message

### Phone-as-camera (Variant B — optional phase)

- [ ] **PHCAM-01**: An old phone running the app's built-in camera mode publishes its camera as an RTSP stream that another phone adds as a normal RTSP source (optional final phase, only if Variant A leaves demand unmet)

### Tech debt (попутно в фазах)

- [x] **DEBT-01**: EventMediaFiles.wipeAll validates deleteRecursively() results and reports failures instead of ignoring them
- [x] **DEBT-02**: Grid/ViewModel logic carries Robolectric unit tests to reduce device-only iteration cycles

## v2 Requirements

Deferred to future milestones. Tracked but not in the current roadmap.

### Control

- **CTRL-PRESET-01**: PTZ presets and patrol routes (v1.2)
- **CTRL-TRACK-01**: PTZ auto-tracking (v2+)

### Recording

- **REC-AUDIO-01**: Audio track inside MP4 recordings (v1.2 — requires upstream AAC decision)
- **REC-RETENTION-01**: Recording quota/retention policy (v1.2)

### Talk-back / RTSP

- **RTSP-TB-01**: Talk-back for RTSP cameras via ONVIF Profile T backchannel (v1.2)
- **RTSP-OFFLINE-01**: Offline/battery-low alerts for RTSP sources (v1.2)
- **RTSP-ONVIF-01**: ONVIF discovery of local cameras (v2+)

## Out of Scope

Explicitly excluded. Documented to prevent scope creep.

| Feature | Reason |
|---------|--------|
| Vendor push / FCM (`/v5/alert/push_prop`) | Токен принадлежит Firebase-проекту Yi; вызов может перехватить/сломать уведомления официального приложения — никогда не вызывать |
| Full-duplex talk-back | Стандарт индустрии — half-duplex PTT; full-duplex = источник жалоб на эхо |
| 24/7 DVR-запись | Анти-фича: износ SD/хранилища, не соответствует сценарию «посмотреть по требованию» |
| Одновременный звук в нескольких плитках grid | К decoder/HAL caps; одна активная аудио-плитка |
| Агрессивный polling (< 15 мин) | Прецедент блокировок аккаунтов у Wyze; минимум WorkManager 15 мин |
| On-device AI-детекция движения | v2+; локальный polling облачных событий достаточен |
| yi-hack прошивка / RTSP на Yi-камерах | Пользователь выбрал P2P с заводской прошивкой |
| Pairing/Wi-Fi provisioning новых Yi-камер | Делается в официальном приложении один раз (RTSP-камеры добавляются в самом приложении) |
| iOS / десктоп | Только Android |

## Traceability

Which phases cover which requirements. Updated during roadmap creation.

| Requirement | Phase | Status |
|-------------|-------|--------|
| REC-01 | Phase 8 | Pending |
| REC-02 | Phase 8 | Pending |
| NOTF-02 | Phase 9 | Pending |
| NOTF-03 | Phase 9 | Pending |
| NOTF-04 | Phase 9 | Pending |
| NOTF-05 | Phase 9 | Pending |
| DEBT-01 | Phase 9 | Pending |
| GRID-01 | Phase 10 | Pending |
| GRID-02 | Phase 10 | Pending |
| DEBT-02 | Phase 10 | Pending |
| CTRL-03 | Phase 11 | Pending |
| CTRL-04 | Phase 11 | Pending |
| CTRL-05 | Phase 11 | Pending |
| CTRL-06 | Phase 11 | Pending |
| TB-01 | Phase 12 | Pending |
| TB-02 | Phase 12 | Pending |
| RTSP-01 | Phase 13 | Complete |
| RTSP-02 | Phase 13 | Complete |
| RTSP-03 | Phase 13 | Complete |
| RTSP-04 | Phase 13 | Complete |
| PHCAM-01 | Phase 14 (optional) | Pending |

**Coverage:**
- v1 requirements: 21 total
- Mapped to phases: 21 (100%)
- Unmapped: 0 ✓

---
*Requirements defined: 2026-11-28*
*Last updated: 2026-11-28 — traceability заполнена roadmap'ом v1.1 (Phases 8-14)*
