# YiCamAlt — Текущее состояние проекта

> Дата: 2026-11-14
> Формат: Markdown-снимок состояния для быстрой ориентации.
> Канонические GRACE-артефакты: `docs/*.xml` (requirements, technology, development-plan, verification-plan, knowledge-graph, operational-packets).

---

## 0. Текущий фокус (2026-11-15)

План и статус передаются на другую машину **только через Git**. Точка входа для агента на новом компьютере: `HANDOFF.md` (bootstrap, список загрузок, проверки окружения) + этот файл.

| Параметр | Значение |
|---|---|
| Репозиторий | `https://github.com/Paul771/YiCamAlt`, ветка `master`, Git LFS для `_apk/`; работа фазы 7 — ветка `gsd/phase-7-fixes` |
| Текущий статус | **GSD Phase 13 (RTSP-источники, вариант A: `RTSP-01..04`): COMPLETE (JVM 1289/0 + Mi 9 UAT PASS)** — in-house RTSP-клиент (digest RFC 7616, TCP-interleaved H.264/AAC), добавление через «+» с обязательным probe, шифрованное хранение в отдельном `yicamalt_rtsp.db` + prefs `yicamalt_rtsp`, live/grid/snapshot/REC через общий конвейер; результаты UAT: `.planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md` (планы 13-01..13-09 завершены, 13-06 — GRACE-sync + гэйт + закрытие UAT) |
| Планы GSD | Фаза 13 — `.planning/phases/13-rtsp-a/`; Фаза 12 — `.planning/phases/12-talk-back-dvustoronniy-zvuk/`; Фаза 11 — `.planning/phases/11-komandnyj-kanal-ptz-nastrojki/`; Фаза 10 — `.planning/phases/10-grid-2x2/`; Фаза 9 — `.planning/phases/09-lokalnye-uvedomleniya-o-sobytiyah/`; Фаза 8 — `08-zapis-live-strima-v-mp4/`; фаза 7 — `07-regression-fixes/`; фаза 6 — `06-release-build/`; фаза 5 — `05-events-feed/`; фаза 4 — `04-sd-archive/`; фаза 3 — `03-live-view/`; фаза 2 — `02-p2p/`; фаза 1 — `01-secrets-camera-list/` |
| Сборка релиза | Инструкция в `docs/RELEASE.md`. Ключ подписи хранится вне репозитория (в `%USERPROFILE%\.yicamalt\`), пароли в Git не попадают; резервная копия делается пользователем |
| Устройство | Физический телефон Xiaomi Mi 9 по USB; эмулятор не нужен |
| Закрытые гэпы | 1) Звук в live на TNP «Спальня» (H-R3: нативное декодирование ADTS); 2) Индекс архива SD на TUTK «YI Home Camera» (H-R9); 3) Плавность SD-архива при переходе из событий (H-R10: буфер 48 кадров); 4) Автопереход на начало интервала видео при выборе даты (H-R9); 5) Выбор любой прошедшей даты в календаре архива (H-R8/9); 6) LIVE-07: SD по умолчанию на Relay (H-R6); 7) REC-01/REC-02: запись live в MP4 (Phase 8); 8) `NOTF-02..05` & `DEBT-01`: локальные уведомления, тихие часы, deep-link, MIUI-онбординг и `EventMediaFiles.wipeAll()` (Phase 9); 9) `GRID-01`, `GRID-02`, `DEBT-02`: Сетка 2×2, caps-probe деградация, одна активная аудио-плитка, Robolectric `GridViewModelTest` (Phase 10); 10) `RTSP-01..04`: внешние RTSP-камеры (Phase 13, device-UAT PASS) |
| Следующий шаг | Phase 13 закрыта (9/9 планов, DV-13-01..08 и DV-13-10 PASS на Mi 9, DV-13-09 N/A — нет H.265-источника) → выбрать Phase 11 (`RE-захват` + PTZ/настройки) или Phase 12 (talk-back), либо Phase 14 (optional Variant B); перед Phase 14 — триаж backlog-находки N3 (REC в muted-live пишет MP4 без аудио-трека) |

### 0.18 GSD Phase 13 (v1.1): RTSP-источники, вариант A (`RTSP-01..04`) (2026-12-05)

Реализованы планы 13-01..13-05; GRACE-sync и полный гэйт — план 13-06. Модули: `M-RTSP-LINK`, `M-RTSP-SOURCES` (development-plan / knowledge-graph / verification-plan обновлены, flow `DF-RTSP-SOURCE`).

1. **Протокольное ядро (`M-RTSP-LINK`, 13-01, JVM):** `RtspTypes` (семь вариантов `RtspError`, value-free toString), `DigestAuth` (RFC 7616 MD5/-sess, SHA-256/-sess, qop=auth/qop-less, bestChallenge, stale-retry — байтово-точные векторы RFC §3.9.1), `SdpParser` (тотальный парсер: first-H264-track policy, sprop→Annex-B csd, AAC-hbr fmtp; H.265/MJPEG/MP4A-LATM — типизированный отказ), `RtpDepacketizer` ($-framing, single/STAP-A/FU-A→Annex-B, AAC→ADTS, cap 1 MiB). Zero новых зависимостей.
2. **Клиент и CameraLink (`M-RTSP-LINK`, 13-02, JVM против loopback `FakeRtspServer`):** `RtspClient` — блокирующий диалог на одном TCP-сокете (OPTIONS→DESCRIBE→SETUP→PLAY→interleaved pump→TEARDOWN), keepalive по deadline с маршрутизацией ответов по CSeq, любое 4xx/5xx терминация (Q3#8), header cap 64 KiB, никогда не ретраит сам; `RtspCameraLink` — единицы `VideoUnit(codecId=78, useCount=0)`/`AudioUnit(138, ADTS)` в неизменённый конвейер, полная таблица Q6 `RtspError`→`LinkErrorKind`, bounded close ~2 с, soak ×20 без утечки нитей.
3. **Хранение (`M-RTSP-SOURCES`, 13-03, JVM):** отдельный Room `yicamalt_rtsp.db` v1 БЕЗ destructive fallback (решение оркестратора: cloud-wipe физически не может достать в другой файл) + dedicated encrypted prefs `yicamalt_rtsp` с per-key API (ловушка `replaceAll().clear()` закрыта конструкцией); пароль никогда в Room (D-04); схема-JSON закоммичена; `RtspPersistenceTest` прогоняет РЕАЛЬНЫЙ `CameraRegistry.clearSignedOutData()` — RTSP строка и секрет выживают.
4. **Интеграция и UI (13-04, JVM):** `TransportType.RTSP` + dispatch в `TransportLinkFactory`; `RtspLinkFactory` (одна сессия на deviceId, ALREADY_OPEN refusal); `RtspCredentialsSource` перебинден на порту (делегат — конкретный `CameraRegistry`, refresh для rtsp не сетевается); `RtspProbe` = D-05 gate тем же клиентом в `probeMode`; форма «+» (URL+учётки+имя, userinfo распарсивается в поля, автоимя, предупреждение «Соединение не зашифровано (rtsp://)», probe-before-save, ничего не пишется при отказе); единый список с бейджем RTSP + Изменить/Удалить; `network_security_config.xml` cleartext (D-14).
5. **Live/grid UX (13-05, JVM):** гейтинг от транспорта учёток (`isRtsp`): talk скрыт, настройки — toast-отказ, архив скрыт (три формы отказа по стоимости аффорданса, D-12); digest-401 → «Проверьте логин/пароль источника» + однократный `EditSourceRequested` на ребре AuthFailed → диалог правки поверх live (D-11); 404 остаётся NETWORK-классом с URL-подсказкой; grid-плитки сливают RTSP-строки cloud-first через общий `toCameraInfo()`; snapshot/REC транспортно-агностичны (доказано тестом, D-13 scope-guarantee).
6. **Гэйт 13-06:** `:app:testDebugUnitTest :app:assembleDebug --rerun-tasks` — BUILD SUCCESSFUL, 100 suites / 1289 tests / 0 failures / 2 skipped; таргетный RTSP-прогон 290/0. Транзиент `EventMediaFilesTest` в первом прогоне — Windows @TempDir handle race (известное семейство флаков; изолированные прогоны зелёные ×3, финальный форсированный полный прогон зелёный).
7. **Device-UAT (закрыт 2026-12-08):** `.planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md` — DV-13-01..DV-13-08 и DV-13-10 PASS на Mi 9 против digest-auth RTSP-источника (§2.6 GAP-1 closed, §2.7 grid/refusals, §2.8 stability/REC/redaction); DV-13-09 (H.265) N/A — нет такого источника в лабе, типизированный отказ покрыт `SdpParserTest`. Инсталляция APK из Загрузок (MIUI блокирует adb-install).
8. **Риск/урок (зафиксирован при подготовке 13-06):** instrumented androidTest слой был сломан до 2026-12-05 (исправлен в 3a091cc) — заявленные ранее «instrumented coverage» прошлых фаз фактически не исполнялись; все гэнты опираются на JVM-сьюты + ручные device-дриллы. Для установки test-APK на MIUI требуется подтверждение всплывающего окна «Установка через USB» (галка «Запомнить выбор» + «Установить»), иначе `INSTALL_FAILED_USER_RESTRICTED`.
9. **Вне scope (осознанно):** rtsps/TLS, UDP-фолбэк, HEVC-декодирование, ONVIF discovery, RTSP talk-back/PTZ, offline-алерты RTSP, запись из плиток grid.

### 0.17 GSD Phase 12 (v1.1): Talk-Back — двусторонний звук (`TB-01`, `TB-02`) (2026-12-03)

1. **Кодек и P2P-транспорт (`M-STREAM-CORE`, `M-TNP-LINK`, `M-TUTK-LINK`, `M-LIVE-SESSION`, `12-01`):** `TalkbackCodec` кодирует `SPEAKERSTART` (`848`), `SPEAKERSTOP` (`849`), 7-байтные ADTS-заголовки (16 kHz mono AAC-LC), пакеты TNP ch=1 (`8 B TNPHead` + `24 B TNPFrameHead` `0x8a`) и TUTK `16 B FRAMEINFO_t`. `TnpCameraLink` и `TutkCameraLink` (`tutk-<n>-txa` + `AVAPIs.avServStart2` ch=4 / `avSendAudioData`) подключены через `TalkbackLinkPort` / `SupervisorTalkbackPort` с автоматическим `stopTalk()` при разрыве связи или `supervisor.stop()`.
2. **Медиа-движок и half-duplex mute (`M-MEDIA-TALKBACK`, `M-MEDIA-AUDIO`, `12-02`):** `TalkbackAudioEngine` захватывает 16 kHz mono PCM через `AudioRecord` и кодирует AAC-LC 32 kbps ADTS на выделенном `HandlerThread("media-talkback")` с детерминированным освобождением `AudioRecord` и `MediaCodec`. `AacDecoder.setMuted(Boolean)` глушит/восстанавливает `AudioTrack` без пересоздания декодера.
3. **UI, lifecycle и `RECORD_AUDIO` (`M-UI-LIVEVIEW`, `12-03`):** в `AndroidManifest.xml` добавлен `android.permission.RECORD_AUDIO`. `LiveViewModel` реализует `startTalk()` / `stopTalk()` с half-duplex подавлением даунлинка, сохранением ручного mute и гарантированной остановкой в `onStop()` / `closeScreen()` / `onCleared()`. В `LiveViewScreen` добавлена кнопка Push-to-Talk (`awaitEachGesture` + `DisposableEffect.onDispose`) и UX запроса/повтора/Настроек для `RECORD_AUDIO` (`TB-02`).
4. **Device UAT (Mi 9 PASS, 2026-12-03):** на Xiaomi Mi 9 (`16cc09bd`, «Спальня» TNP) подтверждены `RECORD_AUDIO` prompt + мгновенный PTT после выдачи разрешения (`TB-02`), 2 последовательных цикла удержания/отпускания (29 и 20 AAC-кадров), half-duplex mute/unmute (`BLOCK_AUDIO_MUTE`), голос слышен из динамика камеры и чистый аудит `diag_log.txt` — `.planning/phases/12-talk-back-dvustoronniy-zvuk/12-DEVICE-VERIFICATION.md`.

### 0.15 GSD Phase 11 Wave 0 RE: Командный канал (PTZ, IR, Status LED, CTRL-06) (2026-12-02)

Выполнен статический DEX/native анализ `_apk/extracted/base.apk` (Yi Home 6.9.8, `classes.dex`..`classes10.dex`) и `docs/reference/yi-cloud-endpoints.md` (`.planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-CAPTURE-FINDINGS.md`, все пункты `CONFIRMED`; живая проверка на PTZ-камере перенесена в Wave 2 `11-03` Mi 9 UAT без избыточного mitmproxy-захвата). Все идентификаторы устройств, UID, DID, пароли и токены отсутствуют.

1. **Подтверждённая таблица P2P IOCTRL (TNP = Big-Endian, TUTK = Little-Endian):**

| Команда | IOCTRL ID (Dec / Hex) | Размер и раскладка payload | Значения / Enum |
|---|---|---|---|
| **PTZ Direction Move** (`IOTYPE_USER_PTZ_DIRECTION_CTRL`) | `16402` / `0x4012` | **8 B** (`SMsgAVIoctrlPTZDireCTRL`): `[0..3]` `i32 direction`, `[4..7]` `i32 speed` (`0` в официальном приложении) | `UP=1`, `DOWN=2`, `LEFT=3`, `RIGHT=4`, `LEFT_UP=5`, `LEFT_DOWN=6`, `RIGHT_UP=7`, `RIGHT_DOWN=8` (`PanDirection`) |
| **PTZ Stop** (`IOTYPE_USER_PTZ_CTRL_STOP`) | `16403` / `0x4013` | **4 B**: `0x00 0x00 0x00 0x00` (`new byte[4]`) | N/A |
| **PTZ Home** (`IOTYPE_USER_PTZ_HOME`) | `16404` / `0x4014` | Справочно (не требуется для `CTRL-03`) | — |
| **Set IR / Day-Night** (`IOTYPE_USER_IPCAM_SET_DAYNIGHT_MODE`) | `4897` / `0x1321` | **32 B** (`SMsAVIoctrlDayNightMode`): `[0..3]` `i32 mode`, `[4..11]` `STimeDay day2night` (`0L` GMT), `[12..19]` `STimeDay night2day` (`0L` GMT), `[20..31]` `12` нулевых байт | `AUTO=1`, `OFF=2`, `ON=3` (ответ `4898` / `0x1322`) |
| **Set Status LED** (`IOTYPE_USER_IPCAM_CLOSE_LIGHT_REQ`) | `4869` / `0x1305` | **4 B** (`SMsgAVIoctrlDeviceSwitchReq`): `[0..3]` `i32 close_light` | `0 = LED ON`, `1 = LED OFF` (ответ `4877` / `0x130d`) |
| **Query IR / LED State** (`IOTYPE_USER_IPCAM_DEVINFO_REQ` / `RESP`) | `816` (`0x330`) / `817` (`0x331`) | Байты `SMsgAVIoctrlDeviceInfoResp`: `[10]` `u8 day_night_mode` (`v1`/`v2`), `[49]` `u8 close_light` | `[10]`: `1=AUTO`, `2=OFF`, `3=ON`; `[49]`: `!= 1` (`0`) = LED ON, `== 1` = LED OFF |
| **Phase 12 Talk-Back (metadata)** (`SPEAKERSTART` / `SPEAKERSTOP`) | `848` (`0x350`) / `849` (`0x351`) | `848`: **4 B** `i32 talkMode`; `849`: **8 B** нулей (TNP) / остановка `threadRecordAudio` (TUTK) | TNP ch1 `PPPP_Write`: `8B TNPHead` + `24B TNPFrameHead` (`0x8a` AAC / G.726); TUTK: `ThreadRecordAudioAAC` / `G726` |

2. **PTZ capability (`CTRL-03`):** в `/v5/devices/list` (`ipcParam`) нет флага PTZ (`p2p_encrypt`, `mac`, `ip`, `rssi`, `wakeup`). Официальный клиент проверяет `abilityMap.get("move_control").isSupport` из облачного каталога моделей `/v8/monitor/deviceModels`.
3. **Вердикт по облачному каналу (`CTRL-06` — `v8/device/control`):** across all 11 DEX files in `base.apk` и 210 эндпоинтов в `docs/reference/yi-cloud-endpoints.md` зафиксировано **0 вхождений** `v8/device/control` / `device/control`. PTZ, IR и Status LED работают на 100% через P2P IOCTRL (`CameraCommandHelper` -> `AntsCamera.sendP2PMessage`). Спекулятивный `POST v8/device/control` (`YiCloudCommandApi.kt`, `CommandTransportRetrofit`, `CommandPayload`) **зафиксирован к удалению** в плане `11-02`.

### 0.16 GSD Phase 11 Wave 1–2: реализация PTZ/IR/LED, CTRL-06 cleanup и Compose UI (2026-12-02)

1. **Кодек и транспорт (`M-CAMERA-CMD`, `M-LIVE-SESSION`, `11-02`):** `CameraControlCodec` формирует байтово-точные пакеты для TNP (Big-Endian) и TUTK (Little-Endian): PTZ Move (`16402`, 8 B), PTZ Stop (`16403`, 4 B), IR Mode (`4897`, 32 B, `AUTO=1/OFF=2/ON=3`), Status LED (`4869`, 4 B, `0=ON/1=OFF`), а также парсит `817` (байты `10` и `49`) и подтверждения `4898`/`4877`. `CommandLinkPort` / `SupervisorCommandPort` подключены в `LiveSessionSupervisor.commandPort(transport)`.
2. **Capability и БД (`M-CAMERA-LIST`, `M-LOCAL-DB`, `11-02`):** `DeviceRecordParser` извлекает `ptzSupported` (`move_control` + fallback по модели) в `CameraInfo`, `P2pCredentials` и `CameraEntity` (`YiDatabase` v4, колонка `ptz_supported`).
3. **CTRL-06 cleanup (`11-02`):** удалены `YiCloudCommandApi.kt` (`POST v8/device/control`), `CommandTransportRetrofit` и `CommandPayload`; `CameraCommandService` переведён на `CommandLinkPort` + `CameraControlCodec`.
4. **Compose UI (`M-UI-LIVEVIEW`, `11-03` Tasks 1–2):** реализованы `PtzJoystickOverlay` (в `BLOCK_OVERLAYS` поверх `BLOCK_GESTURES`, виден только при `ui.ptzSupported && ui.isLive && !archive.inArchive`, гарантированный `onRelease()` на up/cancel/dispose) и `CameraSettingsSheet` (`ModalBottomSheet` для IR `Авто`/`Вкл`/`Выкл` и `Switch` «Индикатор камеры»), подключённые в `LiveViewScreen` + `LiveViewModel.isLive`.
5. **Верификация и UAT (Mi 9 PASS, 2026-12-03):** `:app:testDebugUnitTest :app:assembleDebug` — **89 suites, 1192 tests, 0 failures, 2 skipped**, debug APK собран (`vendor natives: OK`). В ходе UAT на Xiaomi Mi 9 («Спальня» TNP) устранены 2 дефекта: (а) распознавание числовой модели Yi Dome `"5"` в `DeviceRecordParser.supportsPtzModel`, (б) обработка 344-байтового `SMsgAVIoctrlDeviceInfoResp` в `CameraControlCodec.parseAckSuccess` и `LiveViewModel.onCommandReply` для `4898`/`4877`. Все 4 дрилла (`CTRL-03..06`) подтверждены в `.planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-DEVICE-VERIFICATION.md`.

### 0.11 GSD Phase 7: регрессионные исправления и релиз 1.0.2 (2026-11-15)

Устранены дефекты и реализованы улучшения по результатам UAT-тестирования релиза 1.0.1 на Xiaomi Mi 9:
1. **Звук live на TNP («Спальня», H-R3 / LIVE-06):** в `AudioPipeline.kt` на sink передаются полные ADTS AAC фреймы (включая 7-байтный заголовок ADTS), а в `AacDecoder.kt` декодер `MediaCodec` сконфигурирован с `KEY_IS_ADTS = 1` без `csd-0`. Это устранило подмену звука тишиной (`isLongTimeZoreData`) декодером `c2.android.aac.decoder` в Android 10+.
2. **Автоматический переход к записи при выборе даты (H-R9 / SD-02):** в `ArchiveCoordinator.selectDay(day)` при выборе прошедшей даты (или сегодняшней в режиме архива) координатор автоматически выполняет `seekNow(segs.first().startMs)`, позиционируя линейку и курсор сразу на начало первого интервала записи за этот день.
3. **Плавность архива SD (H-R10 / EVT-04):** в `VideoDecoder.kt` и `DecoderPolicy.kt` емкость очереди `QUEUE_CAPACITY` увеличена с 8 до 48 кадров (`holdCapacity` до 96). Устранены ложные переполнения очереди при UDP-всплесках чтения SD-карты, приводящие к постоянному сбросу пайплайна и показу кадров «раз в 1-3 сек».
4. **Версия 1.0.2:** в `app/build.gradle.kts` установлены `versionCode = 10002` и `versionName = "1.0.2"`.

### 0.14 GSD Phase 10 (v1.1): Сетка камер 2×2 (Grid 2×2) и DEBT-02 (2026-12-02)

Реализована подсистема мультикамерного обзора 2×2 (планы 10-01..10-02):
1. **Аппаратный пробник кодеков (`DeviceCapsProbe`, `M-GRID-SESSION`):** `AndroidCodecCapsSource` опрашивает `MediaCodecList(REGULAR_CODECS).getCapabilitiesForType("video/avc").maxSupportedInstances` (с проверкой `isHardwareAccelerated` на API 29+ и fallback на `1` для программных декодеров). `DeviceCapsProbe.probe()` ограничивает `maxTiles` в `[1..4]`, использует fallback `2` при `null`/`<= 0`/исключении и принудительно включает `forceSd = true` при `maxTiles >= 2`, логируя `[Grid][caps][BLOCK_PROBE_CAPS]`.
2. **Координатор сетки (`GridCoordinator`, `M-GRID-SESSION`):** управляет до 4 независимыми слотами `LiveSessionSupervisor` с отдельными `LiveVideoOutput` (`VideoDecoder`), принудительным SD при `forceSd`, мьютексом одного активного звука (`GridAudioSwitch`, освобождает предыдущий `LiveAudioOutput` перед выделением нового), изоляцией сбоя декодера на плитку (`DecoderStatus.Failed` -> `DECODER_FAILED`), lifecycle `onStop()`/`onStart()` и чистым drain P2P-линков `prepareHandoff(slotIndex, timeoutMs)` с ожиданием терминального `LinkState` (`Closed`/`Idle`/`Failed`). В `LiveSessionSupervisor.stop()` исправлена публикация терминального `target.state` в `_linkState` для надёжного `prepareHandoff()`.
3. **UI 2×2 и навигация (`GridViewModel`, `GridScreen`, `AppShellScreen`, `M-UI-GRID`):** `GridScreen` рендерит сетку 2×2 на `Column` + `Row` с `key(tile.slotIndex)` и `AndroidView(TextureView)` + `Modifier.clipToBounds()`, все плитки по умолчанию без звука, опциональный баннер деградации (`maxTiles < cameras.size` или `forceSd`), переключение звука на одну плитку и переход в полноэкранный `LiveViewScreen` по тапу после `prepareHandoff()`. В `AppShellScreen` кнопка `GridView` добавлена в `TopAppBar` вкладки «Камеры», флаг `showGrid` хранится в обычном `remember` (не `rememberSaveable`).
4. **Тесты (`DEBT-02`):** `DeviceCapsProbeTest` (5 тестов), `GridCoordinatorTest` (7 тестов, включая 20× start/stop soak и `RedactionScanner`), а также Robolectric-набор `GridViewModelTest` (6 тестов, `@RunWith(RobolectricTestRunner::class)`, `@Config(application = Application::class, sdk = [33])`).
5. **Device UAT:** чек-лист спайка конкурентных P2P-сессий / VPU и UAT на Xiaomi Mi 9 — `.planning/phases/10-grid-2x2/10-DEVICE-VERIFICATION.md`.

### 0.13 GSD Phase 9 (v1.1): локальные уведомления о событиях и DEBT-01 (2026-12-01)

Реализована подсистема локальных уведомлений без облачного FCM и запрещённого `/v5/alert/push_prop` (планы 09-01..09-03):
1. **WorkManager 2.9.1 + Hilt-Work 1.2.0 (`M-PUSH`):** в `AndroidManifest.xml` отключён дефолтный `androidx.work.WorkManagerInitializer` (`tools:node="remove"`), `YiCamAltApp` реализует `Configuration.Provider` с `HiltWorkerFactory` и вызывает `eventPollScheduler.ensureScheduled()` при активной сессии и включённых уведомлениях. `EventPollWorker` запускает `AlertSyncService.refresh()`, запрашивает новые события через `EventDao.since(watermarkMs)` и обновляет `lastNotifiedMs` / `lastPollMs` / `lastPollResult`. `AuthRepository.logout()` отменяет периодическую задачу через `PollSchedulerPort`.
2. **Политика уведомлений и тихие часы (`NotificationPolicy`, `QuietHours`):** чистый JVM-фильтр подавляет уведомления при выключенном глобальном тумблере, в окне тихих часов (включая ночной переход через полночь `start > end`, настройки `SettingsStore` зажаты в `[0, 1439]`) и для отключённых камер (`getDisabledNotificationCameras()`), при этом watermark `lastNotifiedMs` всё равно продвигается, чтобы подавленные события не всплывали позже.
3. **Value-free deep-link (`NOTF-04`) и настройки (`SettingsScreen`):** `MainActivity` переведена на `android:launchMode="singleTop"`, обрабатывает `EXTRA_OPEN_TAB = "open_tab"` (`"events"`) в `onCreate` и `onNewIntent` (без `deviceId`/`eventKey` в `PendingIntent`), а `AppShellScreen` сбрасывает оверлеи и открывает `ShellTab.Events` только при `loggedIn == true`. В `SettingsScreen` добавлены глобальный/покамерные тумблеры, выбор тихих часов (`AlertDialog` + `TimePicker`), статус опроса `WorkInfo` и запрос `POST_NOTIFICATIONS` на API 33+.
4. **MIUI-онбординг (`M-ONBOARDING`, `NOTF-05`):** `MiuiOnboardingDialog` показывается один раз после первого входа (`miuiOnboardingDone`) и доступен из Настроек; `MiuiIntentHelper` безопасно открывает MIUI Автозапуск и настройки оптимизации батареи с fallback на `ACTION_APPLICATION_DETAILS_SETTINGS` (`ActivityNotFoundException` / `SecurityException`).
5. **Закрытие `DEBT-01`:** `EventMediaFiles.wipeAll()` возвращает `Boolean` (`thumbsOk && clipsOk`) и логирует `[EventMedia][wipe][BLOCK_WIPE_ALL]` при сбое удаления; `EventCacheCleaner.wipeAll()` отражает результат в `[Event][wipe][BLOCK_WIPE_FILES] files=ok|failed`.
6. **Device UAT:** чек-лист проверок на Xiaomi Mi 9 (Drills 1–5) — `.planning/phases/09-lokalnye-uvedomleniya-o-sobytiyah/09-DEVICE-VERIFICATION.md`.

### 0.12 GSD Phase 8 (v1.1): запись live-стрима в MP4 — контракты конвейера записи (2026-11-29)

Модули записи реализованы (GSD 08-01..08-04, JVM 1136/0): `media/RecordingTap.kt` (RecordingVideoTap / RecordingAudioTap), `media/Mp4Recorder.kt` (Mp4Recorder, MuxerSink / MediaMuxerSink, single-constant `feedAvcc`), `media/RecordingStore.kt` (RecordingSpec + two-phase store, Hilt-биндинг), `live/RecordingCoordinator.kt` + `ui/live/LiveViewModel.kt` (toggle, REC-индикатор, saved-чип в LiveViewScreen). Контракты конвейера записи (обязательны для последующих v1.1-фаз, см. ThreadingAddendum в `docs/development-plan.xml`):

1. **Tap пассивен (Pitfall 1):** tap копирует кадр (`copyOf`) в собственную bounded drop-oldest очередь и немедленно возвращается; emitter никогда не блокируется; muxing выполняется на собственной нити `media-recorder` (ни на `media-decoder`, ни на reader-потоках P2P). Дропнутые кадры — счётчик, не reset декодера.
2. **Один файл на генерацию (REC-02):** файл открывается на первом keyframe с непустым csd текущей генерации; на изменение идентичности (mime/размер/csd), decoder reset (`resetEvents`) или смену `expectGeneration` текущий файл закрывается (`runCatching` stop — крах stop на частичном файле ожидаем), и следующий файл открывается на первом keyframe новой генерации. HD↔SD в середине записи = два файла, а не один испорченный.
3. **PTS-ребейзинг на общий arrival-clock:** обе дорожки штампуются в момент постановки в очередь (единый clock рекордера); pts каждого файла начинается с 0 — arm-2 таймстемпы никогда не попадают в открытый файл (Pitfall 2, ARCHITECTURE F1 Risks).
4. **runCatching-stop + MediaStore-жизненный цикл (D-04):** сбой любой ветки teardown не теряет запись: finalize при подтверждённом закрытии, abort с удалением pending-строки, ошибки не выбрасываются за границу координатора (RecorderStopResult / RecordingFinalResult).
5. **Disk pre-flight перед стартом (D-05):** свободное место ниже `RecordingSpec.MIN_FREE_BYTES` (50 MiB) — старт отказывается состоянием REC_STORAGE, MediaStore-строка не открывается; лимит длительности записи отсутствует (D-05), REC-индикатор всегда виден (D-07).
6. **Формат подачи видео:** `Annex-B/AVCC feeding format: feedAvcc = false (Annex-B) CONFIRMED on Xiaomi Mi 9` (`OMX.qcom.video.decoder.avc` + `MediaMuxer` / `MPEG4Writer`). В ходе device-дриллов на Mi 9 исправлены: (а) `RecorderSelfSplit` / `selfSplits` в `Mp4Recorder v0.3.2` + `RecordingCoordinator v0.1.2` для автономного закрытия файла при HD↔SD, (б) `STOP_WAIT_MS = 10_000L` и `RecorderStopResult.TimedOut` (HD `moov` flush на флеш Mi 9 занимал ~1023 мс > 1 с). Все 8 критериев `08-DEVICE-VERIFICATION.md` закрыты (включая 28-минутную запись 464.5 МБ с 0 `queue-overflow`).

Модули в GRACE-артефактах: M-MEDIA-RECORD, M-LIVE-RECORD (знание-граф, dev-plan, verification-plan). Устройство: физические дриллы REC-01/REC-02 — `.planning/phases/08-zapis-live-strima-v-mp4/08-DEVICE-VERIFICATION.md` (план 08-05, конец фазы). Камеры в именах файлов/логах — только пользовательские метки, без серийников (redaction rule).

### 0.10 GSD Phase 7: регрессионные исправления и релиз 1.0.1 (2026-11-14)

Устранены 3 функциональных гэпа и сопутствующие замечания по результатам регрессии майлстоуна v1.0:
1. **Звук live на TNP («Спальня», H-R3 / LIVE-06):** в `AacDecoder.kt` тип содержимого `AudioTrack` изменён на `AudioAttributes.CONTENT_TYPE_MUSIC` (ранее `CONTENT_TYPE_SPEECH`), что обошло платформенный дефект MIUI на Xiaomi Mi 9, направлявший mono-звук в разговорный динамик earpiece. Добавлен учёт счётчиков `pcmBytesWritten` и `pcmBytesDropped`.
2. **Индекс архива SD на TUTK («YI Home Camera», H-R9 / SD-01):** в `TutkCameraLink.kt` размер буфера `IOCTRL_BUF_SIZE` увеличен с 1024 до 8192 байт. Ответы 793 с большим количеством 12-байтных интервалов больше не усекаются, исключена ошибка `AV_ER_BUFTOOSMALL` и сбой `LIST_FAILED`.
3. **Плавность архива из событий (H-R10 / EVT-04):** в `FrameAssembler.kt` реализован алгоритм `recoverGap()` (`GAP_TOLERANCE = 3`, `MAX_SKIP_GAP = 30`). При потере P-кадра в UDP-потоке сборщик больше не замирает на 3–5 секунд до ключевого кадра, а сразу пропускает потерянный кадр и выдаёт готовую цепочку кадров в декодер. В `PlaybackController.kt` добавлен сброс видеотракта `port.resetPipeline()` при перемотке и переходе по `openAt()`.
4. **Выбор даты в календаре (H-R8/9):** в `CalendarGrid.kt` свойство `DayCell.enabled` установлено в `!date.isAfter(today)`, в `ArchiveCoordinator.selectDay` разрешён выбор любой прошедшей даты до сегодняшней, что позволяет просматривать архивы за вчера и ранее даже при отсутствии предварительных точек.
5. **Relay SD default (LIVE-07):** подтверждено тестами и реализацией, что при подключении через Relay качество по умолчанию выбирается как SD.
6. **Версия 1.0.1:** в `app/build.gradle.kts` установлены `versionCode = 10001` и `versionName = "1.0.1"`.

### 0.9 GSD Phase 6: релизная сборка и финальная регрессия (2026-11-14)

Подписанный релизный APK 1.0.0 (versionCode 10000, ARM64/ARMv7, R8 выключен по D-02) собирается одной командой:
`powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:assembleRelease`.
Ключ PKCS#12 создаётся скриптом `tools/new-release-key.ps1` вне репозитория. Сборка валидируется чекером `tools/check-release-apk.ps1`
(v2/v3 схемы подписи, один signer, 8/8 вендорских библиотек, versionCode 10000) и собирается из чистого клона в TEMP скриптом `tools/clean-clone-build.ps1`.
Новый инструментальный модуль: **M-RELEASE-BUILD** (`tools/new-release-key.ps1`, `tools/check-release-apk.ps1`, `tools/clean-clone-build.ps1`, `docs/RELEASE.md`).

Релизная сборка установлена на Xiaomi Mi 9 (H-R1). Проведена финальная регрессия v1-сценариев H-R2..H-R14:
- Подтверждены: список камер (H-R2), live LAN TUTK со звуком (H-R4), аппаратные кодеки H.264 (H-R5), архив SD на TNP (H-R8), лента событий и клипы (H-R10), параллельный просмотр с официальным Yi Home (H-R11), фоновый режим и возврат (H-R12), 15+ минут непрерывного LAN-стрима (H-R13).
- Удалённый просмотр проверен через мобильную точку доступа (hotspot): обе камеры («Спальня» TNP и «YI Home Camera» TUTK) успешно показывают видеопоток через Relay (H-R6, H-R7).
- Logcat релизной сборки (7327 строк): 0 строк `[BLOCK_` (вызовы логирования отсутствуют); зафиксировано 1 системное предупреждение аудита SELinux на `ioctl` вендорной библиотеки TUTK (`iotc_sktaskmgr`).
- Зафиксированы гэпы H-R3 (звук TNP), H-R9 (индекс архива TUTK) и косметика календаря/плавности.


### 0.8 GSD Phase 4: архив SD-карты (2026-10-31)

Под видео на экране камеры: кнопка дня («Сегодня ▾»), диалог-календарь с точками на днях с записями, 24-часовая
линейка с отрезками записей, центральный курсор, pinch-масштаб (15 мин…24 ч) и перемотка отпусканием пальца;
пауза / «Продолжить» / «Живой» в той же P2P-сессии, без второго подключения. Состояния D-07: «Загрузка записей…»,
«Нет SD-карты», «SD-карта не готова», «Не удалось получить список» + «Повторить», «За этот день записей нет».
Звук выключается при входе в архив; после возврата из фона архив не стартует сам, показывает «Продолжить».

Новый модуль: **M-SD-ARCHIVE** (`archive/`: SdArchiveCodec, SdTime, SdTypes / ArchiveLinkPort, SdTimeline,
PlaybackCommands, SdIndexRepository, PlaybackController). Расширены: M-STREAM-CORE (archive-члены CameraLink,
LinkIoCtrlReply, StreamMode, FrameObservation, гейт поколения useCount в FrameAssembler / FramePipeline, каналы
записи TNP 4 / 5 / 7), M-TNP-LINK и M-TUTK-LINK (произвольный IOCTRL, ответы, общий useCount, режим потока),
M-LIVE-SESSION (режимы потока, окно остановки 35 с в архиве, liveEpoch, SupervisorArchivePort), M-UI-LIVEVIEW
(ArchiveCoordinator, ArchivePanel, TimelineRuler, TimelineMath, CalendarGrid), M-UI-LIVE-PROBE (отладочный SdProbe).
Порт ArchiveLinkPort получил два члена сверх исходного плана: `framesIn()` (таймаут старта считается только пока
приходят кадры любого поколения) и `linkHealthy()` (таймеры воспроизведения идут только при живой связи).

Проверено только на JVM (полный набор зелёный, `assembleDebug` собирается). Проба на устройстве 04-04
(`04-PROBE.md`): обмены 816/817 и 9031/9032 работают на реальной TNP-камере, но в ней **нет SD-карты** (tfstat=5,
список пуст); TUTK-камера была недоступна, поэтому архив на TUTK не проверен. Время на проводе (`WIRE_IS_UTC = true`)
и поведение на границе отрезков не проверены. Требования SD-01…SD-05 не отмечены выполненными до плана 04-09.

### 0.7 GSD Phase 3: экран живого видео (2026-10-23)

Тап по камере в списке открывает экран живого видео (`LiveViewScreen`, TextureView); долгое нажатие — прежний
отладочный экран (`LiveProbeScreen`). Сессию ведёт `LiveSessionSupervisor`: бейдж состояния, повторы 2/5/10/20 с
(не больше 5), один повтор после неверного пароля и один после kick, «Офлайн» без расхода попыток, переподключение
при смене сети и при остановке кадров на 10 с, остановка в фоне и одно автовозобновление в течение 5 минут.
Звук выключен по умолчанию (AAC через MediaCodec + AudioTrack), HD/SD через 4881 в текущей сессии, снимок в
`Pictures/YiCamAlt`, полноэкранный режим, жесты масштаба.

Новые модули: **M-LIVE-SESSION** (`live/`), **M-MEDIA-AUDIO** (`media/AacDecoder.kt`, `AudioFrameQueue.kt`),
**M-MEDIA-SNAPSHOT** (`media/SnapshotSaver.kt`), **M-UI-LIVEVIEW** (`ui/live/LiveViewModel.kt`, `LiveViewScreen.kt`,
`ZoomMath.kt`). Расширены: M-STREAM-CORE (AdtsParser, AudioPipeline, AudioUnit, LinkCapabilities), M-TNP-LINK и
M-TUTK-LINK (аудио, `requestResolution`), M-MEDIA-RENDER (`videoSize`), M-UI-SHELL (тап / долгое нажатие).

Проверено только на JVM: `:app:testDebugUnitTest :app:assembleDebug --rerun-tasks` три раза подряд зелёные (53 набора, 686 тестов, 0 падений, 1 пропуск — RealLogScanTest без файла лога). На телефоне ничего из фазы 3 ещё не проверено; требования
LIVE-04…LIVE-11 не отмечены выполненными до плана 03-13.

### 0.6 GSD Phase 2: живое видео по P2P (2026-10-16)

Нативные библиотеки производителя (PPPP и TUTK: `libPPPP_API.so`, `libIOTCAPIs.so`, `libAVAPIs.so`,
`libsCHL.so`, arm64-v8a и armeabi-v7a) извлекаются при сборке из локального APK пользователя и
сверяются с манифестом `app/vendor-natives.sha256`; в Git их нет, без APK JVM-тесты всё равно идут.
Свой JNI-шим с именами классов производителя; инициализация один раз на процесс. Правило транспорта
исправлено по клиенту производителя: решает DID из `/v4/tnp/device_info` (TNP), иначе регистр cloud uid;
тип из списка камер ничего не решает. Проверка 1 на телефоне: `TRANSPORTS: tnp=1 tutk=1 langtao=0 unknown=0`,
обе камеры подтверждены, поэтому сделаны оба адаптера (TNP и TUTK). Отладочный экран живого видео
открывается тапом по камере в списке и показывает строку статуса без значений (транспорт, режим, кодек,
декодер, fps, decryptOk). Полный набор тестов: 41 набор, 490 тестов, 0 ошибок; `assembleDebug` зелёный.

Проверка на телефоне: установить `app/build/outputs/apk/debug/app-debug.apk` вручную поверх текущего
(данные не очищать), закрыть официальное приложение Yi Home, открыть «Камеры», тапнуть камеру, нажать
«Подключить» и подождать до 20 с. Каждое подключение — только нажатием пользователя, без повторов подряд.
Сценарий и формат ответа — план `.planning/phases/02-p2p/02-12-PLAN.md`, Task 2.

### 0.4 Список камер: источник и регион (2026-10-11/12)

Зонд на устройстве (BRANCH A) показал: камеры приходят из подписанного `GET <gateway>/v5/devices/list`
(seq, userid, hmac); общие камеры — строки того же списка (`category` / `share`), отдельного пути нет;
код `20200` = «на этом сервере камер нет» (пустой список, не ошибка). Логин проходит на gw-us, gw-eu и
gw-sg, а камеры владельца лежат только на одном сервере (у пользователя — US), токены у каждого сервера свои.
Поэтому регион выбирает **только логин**: перескок по коду `20253`, затем проверка `/v5/devices/list`
на каждом регионе (US, EU, SG), остаётся первый регион с непустым списком; не больше 3 логинов и 3
проверок за одно нажатие. Сервер по умолчанию теперь `https://gw-us.xiaoyi.com/`. Реестр камер регион
не меняет. TNP-данные (DID, InitString, License) — из `GET /v4/tnp/device_info`; пароль камеры
расшифровывается из поля `password`. Все P2P-секреты лежат только в EncryptedSharedPreferences
(`yicamalt_p2p`), в Room их нет. Выход из аккаунта стирает кэш камер и хранилище P2P синхронно (fail-closed).
Значения (id пользователя, e-mail, идентификаторы камер) в документы не записываются.

### 0.5 Проверка на устройстве: команды

- **APK ставится вручную.** `adb install` на этом Xiaomi заблокирован (`INSTALL_FAILED_USER_RESTRICTED`),
  `pm clear` не используем. Пользователь сам копирует `app/build/outputs/apk/debug/app-debug.apk` на телефон.
- **Лог** теперь внутренний: `files/diag_log.txt` (+ ротированный `files/diag_log.txt.1`), во внешней
  памяти ничего не пишется. Старая инструкция «забрать `auth_log.txt` по USB MTP» больше не действует.
  Забирать двумя вызовами, без `sh -c` (его блокирует проверка безопасности), ротированный файл первым:

  ```bash
  ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
  mkdir -p E:/Dev/YiCamAlt/build/device-logs
  "$ADB" exec-out run-as com.yicamalt cat files/diag_log.txt.1 >  E:/Dev/YiCamAlt/build/device-logs/diag_log.txt
  "$ADB" exec-out run-as com.yicamalt cat files/diag_log.txt   >> E:/Dev/YiCamAlt/build/device-logs/diag_log.txt
  ```

  Если `.1` нет, первая команда просто вернёт ошибку `cat` — это нормально. Весь файл в чат не выводить,
  только grep по маркерам (`BLOCK_FETCH_CAMERA_LIST] devices=`, `BLOCK_RESOLVE_P2P_CREDENTIALS] stored=`,
  `BLOCK_LOAD_CAMERAS] source=cache`, `BLOCK_INIT_APP] diagLog=internal`).
- **Свип редакции** — обязательно с `--rerun-tasks`, иначе Gradle может отдать результат RealLogScanTest из кэша:

  ```powershell
  powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.test.RealLogScanTest" -PredactionLogFile=E:/Dev/YiCamAlt/build/device-logs/diag_log.txt --rerun-tasks
  ```

  В `app/build/test-results/testDebugUnitTest/TEST-com.yicamalt.test.RealLogScanTest.xml` должно быть
  `skipped="0"` и `failures="0"`. После свипа скачанный лог удалить.

### 0.1 Профиль машины (Windows 10 Pro 19045, x64, без прав администратора)

| Компонент | Путь / версия | Статус |
|---|---|---|
| Git | 2.56.0.windows.1 | OK |
| JDK 17 | `C:\Program Files\Microsoft\jdk-17…-hotspot\` (Microsoft OpenJDK 17.0.18, build 8; точное имя папки — `dir "C:\Program Files\Microsoft"`) | OK (в PATH по умолчанию отдаёт 1.8 — звать полным путём) |
| Android SDK | `C:\Users\Pavel\AppData\Local\Android\Sdk` | OK |
| ├ platform-tools / adb | `<SDK>\platform-tools\adb.exe` (37.0.0) | OK, полным путём |
| ├ platforms;android-34 | `<SDK>\platforms\android-34` | OK |
| ├ build-tools | 34.0.0 | OK |
| ├ emulator | 37.1.11 | установлен, **не запускается без VT-x** |
| └ system-images;android-34;google_apis;x86_64 | `<SDK>\system-images\android-34\google_apis\x86_64` | OK на диске |
| AVD | `yicap` | создан, запуск заблокирован VT-x |
| Python 3.11 | 3.11.15 (`py -V:Astral/CPython3.11.15`) | OK; системный 3.14 не использовать — ломает TLS |
| mitmproxy 11.0.2 | `%USERPROFILE%\venvs\mitm\Scripts\mitmdump.exe` | OK в отдельном venv (Python под uv, `pip install` в него запрещён) |
| Gradle | wrapper 8.5 в репозитории | OK, запуск только через `tools\gradle.ps1` |

Проверено (2026-10-12): `:app:testDebugUnitTest :app:assembleDebug` — **22 набора, 278 тестов, 1 пропущен (RealLogScanTest без лог-файла), 0 падений**, `app-debug.apk` собирается.
Порт 8080 свободен.

### 0.2 Виртуализация — блокер эмулятора

CPU (AMD Ryzen 5 5600) поддерживает VMX и SLAT, но:

- `Win32_Processor.VirtualizationFirmwareEnabled = False` — VT-x **выключен в BIOS**
- `Win32_ComputerSystem.HypervisorPresent = False` — гипервизор не запущен

Значит системный образ `x86_64` не заведётся. Действие — **аппаратное, требует пользователя**: включить
Intel VT-x / AMD SVM в UEFI, перезагрузиться. Альтернатива — физическое устройство с USB-отладкой
по `INSTRUCTIONS.md`. Программно обойти нельзя: `-accel off` даёт неработоспособную скорость.

### 0.3 Правила запуска Gradle с этой машины

`gradlew.bat` под AppLocker не запускается. Канон — `tools/gradle.ps1`:

```powershell
.\tools\gradle.ps1 :app:testDebugUnitTest
```

Скрипт существует по конкретной причине: Gradle-демон наследует stdout харнесса, из-за чего
вызов блокируется на десятки минут **после** `BUILD SUCCESSFUL`. Он вызывает
`java -cp gradle/wrapper/gradle-wrapper.jar` напрямую, перенаправляет вывод в файлы и имеет
жёсткий таймаут. Не запускать Gradle иначе из агентного harness.

Секреты: логин и пароль Yi-аккаунта вводятся пользователем вручную и не попадают в Git, логи и чат.

---

## 1. Что это за проект

**YiCamAlt** — альтернативный Android-клиент для камер Yi (Kami), работающий **без подписки**.
Цель — обойти платную подписку официального приложения, используя **реверсивно-инженеренные API** и открытые протоколы (без проприетарного Yi SDK).

- Платформа: **Android** (min SDK 26 / target 34)
- Стек: Kotlin 1.9+, Jetpack Compose, Material 3, Hilt DI, Retrofit/OkHttp, Room
- Хранилище токенов: Android Keystore (секреты не логируются)

---

## 2. Статус фаз (GRACE)

| Фаза | Статус | Примечание |
|------|--------|-----------|
| **Phase-1 (Auth / Login)** | ✅ `verified` | 40 unit-тестов / 0 падений; реальный логин подтверждён на устройстве |
| **Phase-2 (Camera Management)** | 🟡 `in-progress` | M-CAMERA-LIST/CMD + M-UI-SHELL/SETTINGS done (64 unit-тестов); discovery/setup deferred |
| **GSD Phase 1 (secrets-camera-list)** | 🟡 реализована, ждёт устройства | M-CONFIG (YiRegion), M-AUTH (поиск региона при логине, fail-closed logout), M-CAMERA-LIST (`/v5/devices/list`), новый M-P2P-CREDS, M-LOCAL-DB v2, M-UI-SHELL (состояния списка, pull-to-refresh); 278 JVM-тестов зелёные; V-M-CAMERA-LIST `in-progress` до проверки на телефоне |
| **Phase-3 (Streaming Core)** | 🟡 `in-progress` | **M-EVENT done** (23 unit-теста; suite 91/91 green). P2P-шаги 8-13 — GSD Phase 2; шаги 3, 14, 15, 16 — GSD Phase 3 |
| **GSD Phase 2 (02-p2p)** | 🟡 реализована, ждёт устройства | живое видео по P2P (TNP + TUTK), проверки H1-H7 в `02-HUMAN-UAT.md` открыты |
| **GSD Phase 3 (03-live-view)** | 🟡 implemented, device verification pending | M-LIVE-SESSION, M-MEDIA-AUDIO, M-MEDIA-SNAPSHOT, M-UI-LIVEVIEW; JVM-набор и `assembleDebug` зелёные; H-L1…H-L9 pending (`03-HUMAN-UAT.md`, план 03-13) |
| **GSD Phase 4 (04-sd-archive)** | 🟡 implemented, device verification pending | новый M-SD-ARCHIVE (шаг 17 GRACE Phase-3); JVM-набор и `assembleDebug` зелёные; H-SD1…H-SD10 pending (`04-HUMAN-UAT.md`, план 04-09); нужна microSD с записями |
| Phase-4 (Notifications & Polish) | ⏳ не начата | M-PUSH, M-MEDIA, M-ONBOARDING, M-UI-* polish |

**Evidence-3** (навигация Login → shell на эмуляторе) — **отложена** (нет эмулятора/устройства в окружении).

---

## 2b. Phase-3 / M-EVENT — реализовано 2026-09-28

**Что сделано:** `event/` — `EventServiceModule.kt` (сервис), `EventInfo.kt` (модель + tolerant-парсер),
`YiCloudEventApi.kt` (Retrofit + `EventPaths` + `EventSigner`), `EventModule.kt` (Hilt).

**Экспорты:** `getEventTimeline`, `getEventById`, `getPlaybackUrl`, `syncEventsToDb`,
`getLocalEventCount` + **добавлены** `getLocalTimeline` и порт `EventTimelinePort`.
Ошибки: `EVENT_FETCH_FAILED`, `EVENT_NO_RECORDING` + **добавлены** `EVENT_UNAUTHORIZED`, `EVENT_NOT_FOUND`.

**Отклонения от контракта (осознанные):**
- `getLocalTimeline`/`EventTimelinePort` — без них `syncEventsToDb`/`getLocalEventCount`
  были write-only: кэш без чтения не может обслуживать офлайн-таймлайн, заявленный в purpose.
- `Unauthorized`/`NotFound` — запрос подписывается hmac, значит есть ветка «нет сессии»,
  и одиночный поиск события требует случая промаха.

**Провальные допущения (не подтверждены живым захватом):**
- `EventPaths` = `v1/camera/event/list` и `v1/camera/event/playback` — **guess**. Плановое
  note-1 фиксирует `/v1/...`, но реверс-инжиниринг показал, что реальные пути Yi Cloud
  версионированы **без** префикса `/v1` (`/v4`, `/v5`, `/vas/v8`). Путь, вероятно, неверен.
- `EventSigner` (Base64(HMAC-SHA1)) **дублирует** схему, подтверждённую для `/v5/devices/list`
  в M-CAMERA-LIST. Для event-API не подтверждена. Обе копии должны схлопнуться в M-HTTP
  после захвата.
- Формат ответа проигрышного URL: проверен только путь парсинга, не сам эндпоинт.

Всё это изолировано в константах `EventPaths`/`EventSigner` — живой захват потребует правки
констант, а не рефакторинга.

**Побочная находка (дефект redaction):** `EventDao.insertEvent` логировал `event_id` и `device_id`
в `BLOCK_DB_WRITE`. Пойман `V-M-EVENT` scenario_6. Реальные серийники Yi — это 10+ цифр,
что триггерит правило RedactionScanner о длинных цифровых последовательностях. Лог-строка
сделана неидентифицирующей. **`CameraDao.insertCamera` логирует `device_id` — тот же класс
дефекта, ещё не исправлен** (вне периметра M-EVENT).

**Инвариант:** пустой ответ не трогает кэш (нет `BLOCK_SYNC_TO_DB`, нет `BLOCK_DB_WRITE`,
нет эвакуации ранее закэшированных событий) — проверено scenario_4/4b/4c.

### Рабочий вызов Gradle — ВАЖНО
```powershell
.\tools\gradle.ps1 :app:testDebugUnitTest
```
**Не запускайте `gradlew` напрямую из агентного/CI-харнесса.** Свежий Gradle-демон наследует
stdout/stdin клиента: `gradlew` завершается и печатает `BUILD SUCCESSFUL`, но pipe не получает
EOF, пока демон жив — вызов выглядит зависшим на десятки минут при уже завершившейся сборке.
`tools/gradle.ps1` перенаправляет вывод в файл, поэтому демон держит файловый handle, а не pipe.
Проверено: свежий демон + перенаправление = 8.9 с.

---

## 3. Коммиты (цепочка)

```
c99f97b  M-SCAFFOLD
5adf835  M-CONFIG
d0a9171  M-HTTP
5d546b3  M-LOCAL-DB
3e901ae  M-AUTH
8083399  M-UI-LOGIN
7de0f61  Phase-1 code (Option B)
6db0c5d  build fixes, gate green
c16eee1  Phase-1 verified in docs
64ac154  runtime-configurable base URL
fb0332e  knowledge-graph sync
```

---

## 4. Ключевые решения

- **Архитектура / порядок фаз / Option B** (код сейчас, верификация позже) — фактически перекрыто: верификация выполнена и зелёная.
- **Redaction — жёсткий гейт**; правило Trace-coverage; TestInfrastructure приватна для тестов.
- **RedactionScanner**: секретные слова флагаются только как key-value присваивания (`password=...`, `authorization=...`), не как отдельные метки; `<redacted>` и `██` (U+2588 от HttpLoggingInterceptor) исключены.
- **TraceRecorder.assertSequence**: считаются только маркеры с префиксом `BLOCK_`.
- **Robolectric SSL**: truststore JVM-аргументы на unit-test task + `gradle.properties` systemProps.
- **Runtime-configurable API base URL** (вместо жёсткого BuildConfig-плейсхолдера): `SettingsStore` (SharedPreferences) override + BuildConfig fallback; `HttpClientModule.rebuild()` пересоздаёт Retrofit; экран настроек доступен через gear-иконку с LoginScreen.
- **ConfigModule** сохраняет no-arg secondary constructor (чтобы существующие тесты компилировались без изменений).

---

## 5. Окружение и блокеры (AppLocker / Group Policy)

- **AppLocker блокирует ВСЕ `.bat`/`.cmd`** → Java-классы вызываются напрямую:
  `java -cp gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain <tasks>`
- **AppLocker блокирует нативные `.exe` в user-writable путях** → только `C:\Windows` и `C:\Windows\Temp`; `C:\Program Files` не writable (нет админа).
- **`C:\Windows\Temp` имеет жёсткие ACL** → ломает `toRealPath()` у javac; ACL нельзя менять.
- **Axiom JDK `cacerts` неполный** → весь Java HTTPS требует кастомный truststore (Kaspersky MITM CA в `$env:USERPROFILE/Android/Sdk/cacerts.jks`).
- **Симлинки требуют админа; junction — нет** → junction для редиректа директорий.
- **aapt2** должен физически лежать в `C:\Windows\Temp` (AppLocker) — берётся из Maven-артефакта AGP (Gradle cache), не из build-tools.
- **HttpLoggingInterceptor** редактирует Authorization-заголовок в `██` (U+2588), не `<redacted>`.

### Рабочий вызов Gradle
```bash
JAVA_HOME="C:/Program Files/Axiom/AxiomJDK-Pro-17-Full"
java -Djavax.net.ssl.trustStore=$USERPROFILE/Android/Sdk/cacerts.jks \
     -Djavax.net.ssl.trustStorePassword="$TRUSTSTORE_PASS" \
     -Djavax.net.ssl.trustStoreType=JKS \
     -cp "gradle/wrapper/gradle-wrapper.jar" \
     org.gradle.wrapper.GradleWrapperMain <tasks>
```
`GRADLE_USER_HOME=$USERPROFILE/.gradle`

### SDK layout
- Primary: `%USERPROFILE%\Android\Sdk` (platforms, platform-tools, cmdline-tools, licenses, cacerts.jks)
- `build-tools` junction → `C:\Windows\Temp\AndroidSdk\build-tools`
- aapt2 junction: `C:\Windows\Temp\gradle\caches\transforms-3\...\aapt2-8.2.2-10154469-windows` → `C:\Windows\Temp\aapt2dir`

---

## 6. BuildConfig

```kotlin
YI_API_BASE_URL = "https://gw-us.xiaoyi.com/"   // с плана 01-08; раньше был плейсхолдер api.yicamalt.local
LOCAL_RTSP_ENABLED = true (debug) / false (release)
```

> ⚠️ **Плейсхолдер `api.yicamalt.local` — корневая причина «Ошибка сети. Попробуй снова.»**
> Исправлено: base URL теперь runtime-configurable через экран настроек.
> План 01-08: дефолт — реальный шлюз US; при явном входе регион подбирается сам (US, EU, SG) по коду 20253 и по списку камер; сервер, введённый в настройках, не меняется автоматически.

---

## 7. Ошибка логина (баг-репорт пользователя)

**Симптом:** «Я указал логин и пароль — получаю ошибку "Ошибка сети. Попробуй снова."»

**Диагноз:** `BuildConfig.YI_API_BASE_URL=https://api.yicamalt.local/v1/` — несуществующий хост.

**Фикс (готов, закоммичен `64ac154`):** base URL настраивается в рантайме:
- `SettingsStore.kt` (interface + `PrefsSettingsStore` + `InMemorySettingsStore`)
- `ConfigModule` (`getApiBaseUrl()` override-preferred, `setApiBaseUrl()`, no-arg secondary constructor)
- `SettingsStoreModule` (`@Binds`)
- `HttpClientModule` (`private var` + `rebuild()`)
- `SettingsScreen.kt` + `SettingsViewModel.kt` (пакет `ui/settings/`)
- `MainActivity` state navigation; `LoginScreen` gear-иконка (`Icons.Filled.Settings`) → `onOpenSettings`

**Поток логина:** `LoginViewModel.submit()` → `AuthRepository.login()` → `YiCloudAuthApi.login()` (Retrofit).

**Что нужно пользователю:** ввести реальный endpoint в настройках (gear → «API сервер (Yi Cloud)» → реальный URL → «Сохранить» → повторить логин). Без реального endpoint логин будет падать (ожидаемо, а не баг).

---

## 8. Реверсивный инжиниринг официального приложения

### 8.1 Источник
- Play Store: `com.ants360.yicamera.international` (Yi Camera international)
- APK скачан с APKPure: XAPK 270MB → `com.ants360.yicamera.international.apk` (main, 8768 entries, **10 dex files**) + config splits (вкл. `config.arm64_v8a.apk`)
- Рабочие файлы: `/tmp/yiapk/` (yi.apk, full/, dex/, so/, enarsc/, jadx.log, jadx2.log)

### 8.2 Метод
- `strings` на dex → **ничего** (инструмент сломан)
- `resources.arsc` → ничего (UTF-8 и UTF-16)
- Нативные `.so` → ничего
- **Собственный Python-парсер dex string-pool** → **URL-ы ЕСТЬ в dex** (строки зашифрованы/обфусцированы, но читаемы через string pool)
- jadx-декомпиляция (85 973 классов / 514 505 методов / 14 870 149 инструкций) — **зависает/прерывается** в этом окружении (слишком тяжёлая)

### 8.3 Найденные хосты (реальная инфраструктура Yi Cloud)

| Роль | Хост | HTTP-статус |
|------|------|-------------|
| **Шлюз US** | `gw-us.xiaoyi.com` | ✅ 200 (Tomcat) |
| **Шлюз EU** | `gw-eu.xiaoyi.com` | ✅ 200 |
| **Шлюз SG** | `gw-sg.xiaoyi.com` | ✅ 200 |
| **API CN** | `api.xiaoyi.com` | ✅ 200 |
| **API EU** | `api.eu.xiaoyi.com` | ✅ 200 |
| **API US** | `api.us.xiaoyi.com` | ❌ 000 (нет ответа) |
| **OAuth US** | `api-oauth-us.xiaoyi.com` | ✅ 404 на root (сервер жив) |
| **OAuth Kami** | `kami-api-oauth-us.xiaoyi.com` | ✅ 404 на root |
| **LB US** | `us-lb.xiaoyi.com` | ✅ 403 (root) |
| **LB EU** | `eu-lb.xiaoyi.com` | ✅ 403 |
| **LB SG** | `sg-lb.xiaoyi.com` | ✅ 403 |
| **LB test** | `test-lb.xiaoyi.com` | ✅ 403 |
| **Touch US** | `touch-us.xiaoyi.com` | ✅ 404 |
| **Touch EU** | `touch-eu.xiaoyi.com` | ✅ 404 |
| **Touch SG** | `touch-sg.xiaoyi.com` | ✅ 404 |

### 8.4 Подтверждённые API-эндпоинты (живые)

**gw-us.xiaoyi.com** (POST, JSON):
- `/v5/app/bind` → 200 `{"code":"-10003"}` (API-ответ; -10003 = невалидный запрос/не хватает полей)
- `/v8/ai/alert/level/config` → 200

**ЛОГИН-ЭНДПОИНТЫ (найдены в classes2.dex, подтверждены на gw-us.xiaoyi.com):**
- `POST /v4/users/login` → 200 `{"code":"20203"}` — **email/password логин** (20203 = неверные учётные данные)
- `POST /v4/users/auth_token` → 200 `{"code":"20201"}` — получение токена
- `POST /v4/auth/login` → 200 `{"code":"20215"}` — auth-логин
- `POST /v8/users/mobile/login` → 200 `{"code":"-10003"}` — мобильный логин (не хватает полей)
- `POST /v8/auth/info` → 200 `{"code":"-10003"}`
- `POST /v4/users/register` → 405 (GET)
- `POST /v4/users/email/verify_code` → 405 (GET)
- `POST /v4/users/mobile/register` → 404

> Коды `20203`/`20201`/`20215` — это **API-коды ошибок аутентификации** (не 404/405), значит эндпоинты существуют и обрабатывают запросы. Формат ответа: `{"code":"<число>"}` (без message).

**api-oauth-us.xiaoyi.com** (OAuth2, Spring Security):
- `/oauth2/authorize` → 200
- `/oauth2/token` → 200

### 8.5 Пути API в dex (classes8.dex — cloud API, Retrofit)
```
/v5/app/bind
/v8/ai/alert/leftCredit
/v8/ai/alert/level/config
/v8/ai/alert/update/event
/v8/cloud/deviceList
/vas/v8/all/cloud/deviceList
/vas/v8/cloud/setBind
/vas/v8/cloud/images
/vas/v8/cloud/videos
/vas/v8/cloud/service
/vas/v8/e911/...
/vas/v8/search/...
/cms/v8/banner/all/list
/orderpay/v8/device/active
/orderpay/v8/stripe/...
/bs/v8/baby/...
/search/v8/ai/...
/users/address/add|delete|devices|query|update
```

### 8.5b Логин-пути в dex (classes2.dex — auth/users API)
```
/v4/users/login            ← email/password логин
/v4/users/auth_token       ← получение токена
/v4/users/register
/v4/users/mobile/register
/v4/users/email/verify_code
/v4/auth/login
/v5/auth/delete/
/v5/users/loginInfos/search
/v8/users/mobile/login
/v8/auth/info
/v8/echo/account/status
/auth/o2/token
/applinks/login
```

### 8.6 Классы логина (найдены в dex)
| Класс | Назначение |
|-------|-----------|
| `com.ants360.yicamera.activity.login.UserLoginActivity` | Экран логина |
| `com.ants360.yicamera.login.LoginInfo` | Данные авторизации |
| `LoginServer` (строка) | Выбор сервера по региону |
| `LoginAccount` (строка) | Учётная запись |
| `LoginPlatformInternationalActivity.kt` | Выбор платформы (email/Google/FB/Amazon/Xiaomi) |
| `ThirdPartyLoginViewModel.kt` | Third-party логин |
| `LoginAreaSelectActivity.kt` | Выбор региона → сервер |
| `com.xiaoyi.base.http.ServerInfo$ServerLocation` | Маппинг регион → хост |

### 8.7 OAuth2-константы (classes2.dex)
```
AUTHZ_HOST, EXCHANGE_HOST, CLIENT_ID, REDIRECT_URI, grant_type
authorization_code flow (Spring Security OAuth2 на сервере)
api-oauth-us.xiaoyi.com, kami-api-oauth-us.xiaoyi.com
```

### 8.8 Прочие хосты (поддержка/веб)
- `kamiapp.kamihome.com`, `kamicloud.kamihome.com`, `kamicloud-api.kamihome.com`
- `app.xiaoyi.com`, `h5.xiaoyi.com`, `www.yitechnology.com`, `www.xiaoyi.com`
- `log.xiaoyi.com`, `logus.xiaoyi.com`, `logeu.xiaoyi.com`, `logas.xiaoyi.com`
- `faq-kami-us.xiaoyi.com`, `faq.us.xiaoyi.com`, `faq.eu.xiaoyi.com`
- `api-sg.mentamob.com` (третья сторона — аналитика MentaMob, игнорировать)
- `shttp://local?secret=` — локальный стриминг/RTSP-контроль

---

## 9. Выводы по API base URL

1. **Реальный API-шлюз:** `https://gw-us.xiaoyi.com` (и `gw-eu`, `gw-sg` по региону) — **живой**, обрабатывает POST-запросы, отвечает JSON `{"code": ...}`.
2. **OAuth-сервер:** `https://api-oauth-us.xiaoyi.com` — `/oauth2/authorize` и `/oauth2/token` живы.
3. **Пути:** версионные `/v4/...`, `/v5/...`, `/v8/...`, `/vas/v8/...` — **без** префикса `/api/` или `/newapi/` (эти префиксы дают 404).
4. **✅ ЛОГИН-ЭНДПОИНТ НАЙДЕН:** `POST https://gw-us.xiaoyi.com/v4/users/login` — отвечает `{"code":"20203"}` (неверные учётные данные). Это реальный email/password логин.
5. **Логин, вероятно, OAuth2 authorization_code flow** через `api-oauth-us.xiaoyi.com` (Spring Security) для third-party (Google/FB/Amazon/Xiaomi), а email/password — через `gw-us.xiaoyi.com/v4/users/login`.

### Рекомендуемый endpoint для YiCamAlt
```
https://gw-us.xiaoyi.com
```
Логин-путь: `POST /v4/users/login` (поля: email + password).

> ⚠️ **Важно:** наш YiCamAlt использует `POST /v1/account/login` (из документации). Реальный путь — `POST /v4/users/login`. Нужно обновить `YiCloudAuthApi` в проекте, чтобы он вызывал `/v4/users/login` на `https://gw-us.xiaoyi.com`.

---

## 10. Следующие шаги

> **Актуально на 2026-10-12:** пункты ниже — исторические (логин давно работает). Текущий шаг — проверка
> списка камер на телефоне по плану 01-11 (Task 2/3), команды в разделе 0.5.

1. **✅ НАЙДЕН логин-эндпоинт:** `GET https://gw-us.xiaoyi.com/v4/users/login` (query params: `seq`, `account`, `password`, `dev_name`, `dev_type`, `dev_os_version`).
2. **✅ ОБНОВЛЁН `YiCloudAuthApi`** — заменён `POST /v1/account/login` на `GET /v4/users/login` + `POST /v4/users/auth_token` (refresh). Коммиты `7b6e456`, `58b77f2`, `afaf797`.
3. **✅ Формат ответа** — `code` десериализуется как `String`; отсутствие `data.access_token` → `InvalidCredentials` (код `40110`).
4. **Проверить OAuth2 flow** на `api-oauth-us.xiaoyi.com` (client_id, redirect_uri, grant_type) для third-party логина.
5. **Сообщить пользователю реальный endpoint** для ввода в настройки YiCamAlt (gear → «API сервер (Yi Cloud)» → `https://gw-us.xiaoyi.com`).
6. **Уточнить у пользователя**, против чего тестируется: реальный Yi Cloud API или локальный mock-сервер.
7. Если логин работает → **Phase-2 (Camera Management)**.

---

## 14. Аудит аутентификации (2026-09-04): лестница кодов /v4/users/login

Живое зондирование реальных серверов (gw-us / gw-eu / gw-sg) расшифровало валидационную лестницу:

| Шейп запроса | Код сервера | Интерпретация |
|---|---|---|
| Нераспознанное имя аккаунт-параметра (`login`, `email`, `user`, `username`, `user_name`, `name`, `phone`, `mobile`) | `20250` | аккаунт-параметр не распознан |
| `account` есть, пароля нет (или имя `pwd`) | `20260` | пароль отсутствует |
| `account` + `password` (GET query или POST JSON) | `20253` | шейп принят; отклонение на уровне учётных данных |
| GET без параметров | `20203` | ничего не передано (GET) |
| POST без тела | `-10003` | тело обязательно (POST) |

Дополнительные параметры (`os_type`, `app_version`, `lang`, `tz`, `client_id`, реалистичные `dev_*`) код `20253` не меняют.
Имена `dev_name`/`dev_type`/`dev_os_version`, `access_token`, `refresh_token` подтверждены строками classes2.dex оригинального APK (`/tmp/yiapk/dex`).

### Исправлено (v0.3.1)
- **Регресс:** беспочвенная замена `account` → `login` (сервер отвечал `20250` → маппилось в «Неверный email или пароль») откачена; тест `AuthRepositoryTest` ассертит `account`.
- **Диагностика:** лог отказа теперь содержит `code` + `message` сервера; `auth_log.txt` пишется и во внешнюю директорию `/sdcard/Android/data/com.yicamalt/files/` (доступна по USB MTP без root). **Устарело (план 01-02, SEC-02):** лог теперь только внутренний (`files/diag_log.txt`), забирать через `adb exec-out run-as com.yicamalt cat ...` (раздел 0.5).

### Исправлено (v0.3.2) — ПЕРВОПРИЧИНА НАЙДЕНА
- **Сервер ожидает HMAC-хэш пароля, а не открытый текст.** Код `20261` = «аккаунт найден, пароль неверен» (на plaintext ВСЕГДА 20261); `20253` = «аккаунт не найден». Аккаунт пользователя подтверждён на `gw-us` (его email + фейковый пароль → `20261`).
- **Официальное приложение хэширует пароль** (декомпилировано из dex: строитель запроса логина `Lva/h` → хэшер `Lmc/d2.a`):
  ```
  password_param = Base64(NO_WRAP, HMAC-SHA256(key="KXLiUdAsO81ycDyEJAeETC$KklXdz3AC", msg=password UTF-8))
  ```
- `AuthRepository.hmacPassword()` реализует формат; пин-тест добавлен (`AuthRepositoryTest`: 9 тестов).
- **Дыра редакции закрыта:** HttpLoggingInterceptor логировал URL с паролем открытым текстом — пароль пользователя утёк в `auth_log.txt` и чат. Лог-сток теперь маскирует `password=` и `account=` значениями `██`. ⚠️ Пользователю: сменить пароль Yi-аккаунта и удалить старый `auth_log.txt` с устройства.

### Статус (v0.4.2): АУТЕНТИФИКАЦИЯ VERIFIED НА РЕАЛЬНОМ УСТРОЙСТВЕ
- Подтверждено пользователем 2026-09-09: логин успешен, HomeScreen показывает «Вход выполнен» (id пользователя в документы не пишем).
- Итоговая цепочка: GET /v4/users/login + account/password(HMAC-SHA256→Base64) → code 20000 → token/token_secret/userid → сессия в EncryptedSharedPreferences → HomeScreen.
- Лог 2026-09-09: 4/4 логина успешны, refresh-дедлок устранён, редакция логов подтверждена (`Authorization: ██`).
- Полный shell с bottom-nav и списком камер — Phase-2 (следующий шаг).

### Известный незакрытый дефект (следующая волна)
- `HttpClientModule.rebuild()` пересоздаёт Retrofit, но `YiCloudAuthApi` — `@Singleton`, созданный из старого Retrofit: смена base URL в настройках действует **только после перезапуска приложения**. Временный обход: перезапустить приложение после смены сервера.

### Гипотеза по реальному аккаунту пользователя
> **Закрыто 2026-10-11:** аккаунт логинится на всех трёх серверах, камеры — на US; регион теперь выбирается автоматически при логине (раздел 0.4).

Реальные креды пользователя отклоняются на `gw-us` (как и фейковые) кодом уровня учётных данных. Официальное приложение имеет выбор региона (`LoginAreaSelectActivity`, `ServerInfo$ServerLocation`) — аккаунт пользователя может быть зарегистрирован на `gw-eu` или `gw-sg`. Доказательство: строка `rejected code=...` в `auth_log.txt` при попытке логина реальными кредами; затем попробовать в настройках `https://gw-eu.xiaoyi.com` и `https://gw-sg.xiaoyi.com` (с перезапуском приложения).

---

11. Как пользователю задать endpoint в YiCamAlt

1. Открыть приложение → экран логина
2. Нажать **gear-иконку** (шестерёнка, `Icons.Filled.Settings`)
3. Поле **«API сервер (Yi Cloud)»** → ввести реальный URL, например:
   - `https://gw-us.xiaoyi.com`
   - `https://api-oauth-us.xiaoyi.com`
4. Нажать **«Сохранить»** (клиент пересоздаёт Retrofit)
5. Вернуться и повторить логин
6. Пустое поле → возврат к BuildConfig-дефолту

---

## 12. Тесты

- `:app:testDebugUnitTest` — **278 тестов, 1 пропущен, 0 падений** (2026-10-12, 22 набора; GSD Phase 1)
- ранее: 91 тест / 0 падений (2026-09-28; базовая линия была 68, +23 M-EVENT)
- `:app:compileDebugKotlin` — green
- `:app:assembleDebug` → **app-debug.apk (17.2MB)**

---

## 13. Структура новых файлов (runtime-configurable base URL)

```
app/src/main/java/com/yicamalt/config/SettingsStore.kt
app/src/main/java/com/yicamalt/ui/settings/SettingsScreen.kt
app/src/main/java/com/yicamalt/ui/settings/SettingsViewModel.kt
```


### 2026-09-09: устройство возвращает камеры не через Bearer — облачный API подписывает запросы hmac
- /v5/devices/list с валидным Bearer => code 20201 (Bearer игнорируется). Реверс-инжиниринг dex: логин-ответ token/token_secret приложение хранит в префсах под ключами 'TOKEN'/'TOKEN_SECRET'; строка подписи = <TOKEN>&<TOKEN_SECRET>; параметры запроса seq='1' + userid; метод подписи 'hmac' (Lwa/d.m0/map+base, поле Lwa/d.b). Точный алгоритм m0 и формат передачи (query/header) ещё локализуются в dex.

### 2026-09-10: подпись device API решена (зонд), список камер ещё не найден
- **Подтверждено на устройстве:** `hmac = Base64(HMAC-SHA1(key="<token>&<token_secret>", msg="seq=1&userid=<uid>"))` → код `20200` на `/v5/devices/list`. `20201` = подписи нет, `20202` = подпись неверна. Bearer игнорируется.
- Сервер проверяет hmac по фиксированному набору (`seq`+`userid`) — лишние параметры не ломают подпись (list+token → 20200).
- Перебор эндпоинтов (5 раундов зонда): `/v5/devices/list` → 20200 пусто (len 16); `/v2/devices/list` → 20230; `/v5/devices/deviceinfo` → 20240; `relations`/`owners` → -10003 (нужны параметры); VAS → 40Б ошибка; `/v8/cloud/*` → 404.
- Вывод: домашний список камер Yi Home идёт через другой эндпоинт/параметры. Следующий шаг — захват реального запроса (эмулятор + mitmproxy + system-CA) либо продолжение перебора параметров.
- Debug-зонд остаётся в Настройках («Отладить подпись API»), логирует только коды/тела без секретов.
