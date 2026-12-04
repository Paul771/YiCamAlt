# Phase 13: RTSP-источники (вариант A) - Context

**Gathered:** 2026-12-04
**Status:** Ready for planning

<domain>
## Phase Boundary

Пользователь добавляет внешнюю RTSP-камеру (или любой RTSP-поток) по URL и учётным данным; источник хранится локально (отдельная таблица Room `rtsp_sources`, неразрушающая Migration 3→4… актуальная схема v4→v5), появляется в едином списке камер рядом с Yi-камерами, открывается тем же live-конвейером (`CameraLink`-порт → `LiveSessionSupervisor`), поддерживает снапшоты и grid-плитки. Неподдерживаемые возможности (PTZ, облачный архив, talk-back) дают явный отказ вместо сломанного экрана.

В scope: RTSP-01, RTSP-02, RTSP-03, RTSP-04 (REQUIREMENTS.md). Бонус без новых требований: MP4-запись REC работает для RTSP даром через общий конвейер Phase 8 (если кадры идут в те же sink'и — проверить на этапе плана).

Вне scope: телефон как RTSP-сервер (Phase 14, optional), ONVIF-дисквери (v2+), talk-back/PTZ для RTSP (RTSP-TB-01 v1.2), offline-алерты RTSP (RTSP-OFFLINE-01 v1.2), rtsps/TLS-сертификатные тонкости сверх выбранной политики, запись из grid.

</domain>

<decisions>
## Implementation Decisions

### Точка входа и форма добавления (RTSP-01)
- **D-01:** Кнопка «+» в `CameraListScreen` (верхняя/плавающая), открывает экран-диалог добавления RTSP-источника. Вход через настройки НЕ делается.
- **D-02:** Поля формы ровно четыре: URL (`rtsp://…`), логин, пароль, имя камеры. Имя опционально — при пустом автогенерация (хост из URL или «RTSP N»). Расширенных полей (порт/транспорт/путь отдельно) на первом экране нет.
- **D-03:** Учётные данные вне URL: если пользователь вставил `rtsp://user:pass@host`, парсить и переносить в отдельные поля/хранение; сырой URL с учётками не логируется и не показывается в списке (RedactionScanner-конвенция).
- **D-04:** Хранение пароля — шифрование через существующий паттерн `P2pCredentialStore` (EncryptedSharedPreferences + Keystore). Сама запись источника (URL, имя, id) — в Room `rtsp_sources`; секрет — только в encrypted prefs. Никаких plaintext-паролей в Room.
- **D-05:** Перед сохранением — обязательная проверка доступности: пробное RTSP-подключение (DESCRIBE/OPTIONS + SETUP хотя бы video-трека). Ошибка → причина на форме (недоступен хост / 401 авторизация / неверный URL), источник НЕ сохраняется.

### Список и жизненный цикл источника (RTSP-01, RTSP-03)
- **D-06:** Единый список: RTSP-камеры идут рядом с Yi-камерами с бейджем/иконкой типа источника; облачные атрибуты (SD-архив, батарея) у них отсутствуют. Тап → тот же `LiveViewScreen`.
- **D-07:** Редактирование/удаление — контекстное меню по долгому тапу на плитке («Изменить / Удалить»), только для RTSP-источников. Отдельного экрана управления нет.
- **D-08:** Лимита количества источников нет; дубли URL допустимы. Grid остаётся 2×2 (4 плитки) как в Phase 10.
- **D-09:** RTSP-источники переживают cloud-refresh (отдельная таблица — уже решение Roadmap) И logout/login Yi-аккаунта: это локальные данные устройства, видны и кликабельны без облачной сессии.

### Live-поведение (RTSP-02, RTSP-04)
- **D-10:** Обрыв/недоступность потока ведёт себя как у P2P: авто-ретраи с backoff через `LiveSessionSupervisor`, тот же оверлей статусов (Connecting/Failed), ручное переподключение тапом. Новой UX-ветки ошибок нет.
- **D-11:** Ошибка авторизации (digest 401/454 после исчерпания ретраев) различается явно: подсказка «проверьте логин/пароль» + быстрый переход в редактирование источника (аналог WRONG_PASSWORD-пути P2P).
- **D-12:** Снапшот и grid-плитка работают для RTSP через общие механизмы (RTSP-04). PTZ / облачный архив / talk-back для RTSP недоступны и дают понятный отказ (скрытие или disabled + сообщение — формат на усмотрение planner, но НЕ сломанный экран).
- **D-13:** MP4-запись (REC Phase 8) для RTSP считается желательным бесплатным бонусом через общие frame-sink'и; скоуп-гарантия: если конвейер требует отдельной работы — откладывается, фаза не раздувается.

### Сетевая политика (cleartext)
- **D-14:** Глобальный cleartext для пользовательских хостов: `networkSecurityConfig` с `cleartextTrafficPermitted=true` (default-config), rtsp:// принимается как есть (подавляющее большинство домашних камер без TLS). В форме добавления — предупреждающая подпись при отсутствии шифрования (rtsp:// vs rtsps://). Yi-облачные запросы остаются на https и политикой не ослабляются содержательно.

### Claude's Discretion
- Выбор RTSP-клиента (rtsp-client-android no-decode vs in-house) — решает research-фаза (lite-спайк предписан ROADMAP).
- Детали layout формы/бейджа/диалога — в рамках существующих Compose-конвенций приложения.
- Формат отказа неподдерживаемых фич (disabled vs hidden vs toast) — planner выбирает конкретный паттерн из существующих (`ptzSupported` gating в LiveViewModel/LiveViewScreen — прецедент).
- Схема колонок `rtsp_sources` и код миграции v4→v5 — planner/researcher (принципы D-04/D-09 фиксированы).

### Folded Todos
None — pending todos отсутствуют (todo match-phase: пусто).

</decisions>

<canonical_refs>
## Canonical References

**Downstream agents MUST read these before planning or implementing.**

### Требования и план
- `.planning/ROADMAP.md` — Phase 13 entry: goal, depends (Phase 10), requirements RTSP-01…04, success criteria, lite-research заметка
- `.planning/REQUIREMENTS.md` §RTSP sources — точные формулировки RTSP-01…04; §Out of Scope — yi-hack/ONVIF-границы
- `.planning/STATE.md` — решение `[RTSP]` (отдельная таблица + Migration), `[Grid]` (coordinator/плитки), решения Phase 8 (convention one-file-per-generation)

### Milestone research (v1.1)
- `.planning/research/SUMMARY.md` — общая сводка, место Phase 13
- `.planning/research/ARCHITECTURE.md` — integration points конвейера (CameraLink, LiveSessionSupervisor, sinks)
- `.planning/research/PITFALLS.md` — threading-аддендум (Pitfall 9), back-pressure (Pitfall 1) — применимы к новому транспорту

### Код (порты и точки встраивания)
- `app/src/main/java/com/yicamalt/stream/CameraLink.kt` — транспортно-нейтральный порт CameraLink/CameraLinkFactory/LinkState/LinkError (+defaults archive/talkback); инвариант: links никогда не ретраят сами
- `app/src/main/java/com/yicamalt/p2p/TransportLinkFactory.kt` — диспатч фабрики по TransportType — место расширения RTSP-веткой
- `app/src/main/java/com/yicamalt/camera/P2pCredentials.kt` — enum TransportType (TNP/TUTK/LANGTAO/UNKNOWN) — вероятно нужна ветка RTSP
- `app/src/main/java/com/yicamalt/camera/P2pCredentialStore.kt` — паттерн EncryptedSharedPreferences для секретов (D-04)
- `app/src/main/java/com/yicamalt/database/YiDatabase.kt` — Room v4, fallbackToDestructiveMigration (cache-only!) — критично: rtsp_sources обязан НЕ подпасть под destructive fallback (D-09, RTSP-03)
- `app/src/main/java/com/yicamalt/live/LiveSessionSupervisor.kt` — ретраи/статусы live (D-10)
- `app/src/main/java/com/yicamalt/ui/camera/CameraListScreen.kt` — точка кнопки «+» и бейджей (D-01, D-06)
- `app/src/main/java/com/yicamalt/grid/GridCoordinator.kt` — N сессий в плитках (RTSP-04)
- `app/src/main/AndroidManifest.xml` — отсутствие networkSecurityConfig сейчас (D-14)

### GRACE-обязательства
- `docs/development-plan.xml`, `docs/knowledge-graph.xml`, `docs/verification-plan.xml`, `docs/PROJECT_STATUS.md` — новый модуль M-RTSP-* требует контракта, графа и verification-записи (AGENTS.md правила)

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- `CameraLink` / `CameraLinkFactory` ports: транспортно-нейтральный контракт сесии — RTSP-клиент реализуется как ещё один `CameraLink` (TnpCameraLink/TutkCameraLink — прецеденты), весь live/grid/rec/snapshot стек получает RTSP бесплатно
- `LiveSessionSupervisor`: lifecycle, ретраи с backoff, статусы — переиспользуется без изменений (D-10)
- `P2pCredentialStore` (EncryptedSharedPreferences + MasterKey): готовый паттерн шифрованного хранения секретов (D-04)
- `TransportLinkFactory.when(credentials.transport)`: единственная точка диспатча транспорта — расширяется RTSP-веткой
- `SnapshotSaver`, `RecordingTap`/`RecordingCoordinator`, `GridCoordinator`: потребители frame-sink'ов — RTSP-кадры должны приходить в те же интерфейсы
- `ptzSupported` capability gating (LiveViewModel/LiveViewScreen): прецедент явного отказа фичи (D-12)
- Test harness: `FakeYiApi`, `InMemoryRoom`, `FakeCameraStreamServer`, `TraceRecorder`, `RedactionScanner` — RedactionScanner проверит утечки URL/паролей в логах

### Established Patterns
- Sealed error hierarchy per module (`XxxError` machine-readable) — RTSP-модулю нужен свой `RtspError`/`RtspSourceError`
- Semantic blocks + structured logs `[Module][function][BLOCK_NAME]`, redaction секретов (серийники/пароли никогда не логируются)
- Port-pattern: ViewModel зависит от интерфейса; android-классы только через seams (JVM-тестируемость)
- Room миграции: текущие таблицы cache-only с destructive fallback; `rtsp_sources` — ПЕРВАЯ таблица с user-owned данными → требует явной Migration(4,5) и выхода из fallbackToDestructiveMigration (или excludeFromMigrations — уточнить в research)
- GRACE markup обязателен в новых файлах (MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY)

### Integration Points
- `CameraListScreen` + `CameraListViewModel`: слияние cloud-списка и локальных RTSP-источников в один Flow (сейчас список только из `CameraRegistry.getCameraList()`)
- `MainActivity`/AppShell navigation: новый экран/диалог добавления
- Hilt DI (`P2pLinkModule` — прецедент модуля транспорта): RtspLinkModule
- `AndroidManifest.xml` + новый `res/xml/network_security_config.xml` (D-14)
- `YiDatabase` version bump 4→5 + DAO/entity `RtspSource`

</code_context>

<specifics>
## Specific Ideas

- Поведение ошибки live сознательно зеркалит P2P-опыт (тот же оверлей), а не изобретает новый UX — пользователь прямо выбрал «как у P2P».
- Ветка авторизации вдохновлена P2P WRONG_PASSWORD-прецедентом: различимая ошибка + путь к исправлению учёток, а не generic Failed.
- Предупреждение о незашифрованном соединении в форме — осознанная замена строгой TLS-политики ради совместимости с домашними LAN-камерами.

</specifics>

<deferred>
## Deferred Ideas

- Запись из grid-плиток / несколько записей одновременно — вне фазы (наследие Phase 8 deferrals)
- Offline/battery-алерты для RTSP-источников — RTSP-OFFLINE-01, v1.2
- Talk-back для RTSP через ONVIF Profile T backchannel — RTSP-TB-01, v1.2
- ONVIF discovery локальных камер — RTSP-ONVIF-01, v2+
- Телефон как RTSP-сервер — Phase 14 (optional, решение после Phase 13)
- Экспорт/импорт списка RTSP-источников — не обсуждалось, новая возможность (вне boundary)

</deferred>

---

*Phase: 13-rtsp-a*
*Context gathered: 2026-12-04*
