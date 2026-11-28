# Phase 8: Запись live-стрима в MP4 - Context

**Gathered:** 2026-11-28
**Status:** Ready for planning

<domain>
## Phase Boundary

Ручная MP4-запись текущего live-просмотра: пассивный tap (copy + drop-oldest) на существующем frame pipeline → `MediaMuxer` на собственном HandlerThread → файл в Movies/YiCamAlt через MediaStore. Кнопка REC + индикатор на live-экране, чистая финализация «один файл на генерацию» (REC-02). Общий threading-аддендум конвейера (Pitfall 9) входит в эту фазу и обязателен до кода остальных v1.1-фаз.

В scope: REC-01, REC-02 (см. REQUIREMENTS.md). Вне scope: аудио-поддержка для не-AAC кодеков (v1.2, REC-AUDIO-01), квоты/retention записей (v1.2), запись архива, 24/7 DVR, запись из grid (grid в Phase 10; участие плиток grid в записи — через те же координаторы позже).

</domain>

<decisions>
## Implementation Decisions

### Звук в записи
- **D-01:** Аудио-дорожка пишется, когда доступны готовые AAC-кадры (`AudioPipeline`/`AacFrameSink` отдают raw AAC AU + csd-0 — прямой вход в MediaMuxer AAC-трек). Камеры без AAC-аудио пишутся video-only. Полная аудио-поддержка (G.711→AAC transcode) — v1.2 (REC-AUDIO-01).
- **D-02:** Если в момент нажатия REC аудио ещё не определено (availability `null`, ~6 с после старта стрима) — запись стартует мгновенно без аудио-дорожки; этот файл остаётся без звука, следующая запись — уже со звуком. Ждать аудио или перезапускать muxer нельзя (MediaMuxer не принимает дорожки после `start()`).

### Остановка записи
- **D-03:** Запись живёт вместе с live-сессией: авто-стоп + финализация при закрытии live-экрана, смене камеры или смерти сессии после ретраев. Fullscreen и сворачивание приложения (пока сессия жива) запись НЕ прерывают. — **Reversibility:** reversible — правило уровня `RecordingCoordinator`, не затрагивает контракт конвейера.
- **D-04:** При любом авто-стопе файл сохраняется автоматически + пользователь получает уведомление (см. D-08). Спрашивать и терять файл нельзя.
- **D-05:** Лимит длительности записи — нет (до ручного стопа или смерти сессии). Единственная защита — disk pre-flight перед стартом (уже в плане research). Индикатор REC всегда виден пользователю.

### REC UI
- **D-06:** Кнопка записи — на live-overlay в ряду существующих кнопок (снапшот/звук/HD), видна и в portrait, и в fullscreen.
- **D-07:** Активная запись — красная точка REC + счётчик длительности (00:00) на live-экране, виден в обоих ориентациях.
- **D-08:** После сохранения — тост «Запись сохранена»; тап по тосту открывает файл в системном плеере.

### the agent's Discretion
- Именование файлов (например `YI_<камера>_<дата-время>.mp4`) — на усмотрение planner/executor, соответствует MediaStore-паттерну `SnapshotSaver`.
- Детали text/copy тостов и точная вёрстка индикатора — в рамках существующих UI-конвенций приложения.

</decisions>

<canonical_refs>
## Canonical References

**Downstream agents MUST read these before planning or implementing.**

### Milestone research (v1.1)
- `.planning/research/SUMMARY.md` — сводка; Phase 1 (→ Phase 8) обоснование, Gaps (Annex-B vs AVCC — device-probe одной дорожкой, `NalUtils.toAvcc` fallback)
- `.planning/research/ARCHITECTURE.md` — integration points: tee `DecodableFrameSink`/`AacFrameSink`, `RecordingTap`/`Mp4Recorder`/`RecordingCoordinator`/`RecordingStore`, MediaStore-порт `SnapshotSaver`
- `.planning/research/PITFALLS.md` — Pitfalls 1-2 (back-pressure → reset storm; порядок/timestamps MediaMuxer, one file per generation), 9 (threading-аддендум), 10 (packaging/ABI)
- `.planning/research/STACK.md` — MediaMuxer (платформенный), запреты (ffmpeg-kit retired, vendor mp4v2-рекордеры отклонены)

### Планирование и требования
- `.planning/ROADMAP.md` — Phase 8 entry (goal, depends, success criteria)
- `.planning/REQUIREMENTS.md` — REC-01, REC-02

### Кодовая база и статус
- `.planning/codebase/ARCHITECTURE.md` — паттерны портов/sealed errors/semantic blocks/редакция (карта датируется до v1.0-стриминга — факты конвейера брать из research-ARCHITECTURE, читавшей текущий код)
- `docs/PROJECT_STATUS.md` — статус реверса и стриминговых находок; сюда же пишутся новые конвейерные контракты
- `docs/verification-plan.xml`, `docs/knowledge-graph.xml` — GRACE-обязательства для нового модуля записи

</canonical_refs>

<code_context>
## Existing Code Insights

### Reusable Assets
- `AudioPipeline` + `AacFrameSink`: готовые AAC-кадры + csd-0 — прямая аудио-дорожка MediaMuxer (основа D-01)
- `DecodableFrameSink` / video frame sink: точка пассивного tee для H.264 NALU (pre-decode)
- `SnapshotSaver`: MediaStore-паттерн сохранения в Movies/YiCamAlt — переносится на MP4-файлы
- `LiveSessionSupervisor` / `DefaultMediaSession`: источник lifecycle-сигналов для «запись живёт с сессией» (D-03) и `expectGeneration`/format-change для one-file-per-generation (REC-02)
- `NalUtils`: готовый Annex-B/AVCC конвертер как fallback device-probe

### Established Patterns
- Sealed error hierarchy per module (`XxxError` с machine-readable `message`) — рекордеру нужен свой `RecordingError`
- Semantic blocks `START_BLOCK_*` + structured logs `[Module][function][BLOCK_NAME]` — обязательны для критических веток muxer'а
- Redaction + RedactionScanner: имена камер в именах файлов/логах — без серийников
- Port-паттерн: ViewModel зависит от интерфейса, не от рекордера

### Integration Points
- Live overlay (`ui/live`): кнопка REC в ряд существующих + состояние в `LiveViewModel`
- FramePipeline: только пассивный tap — emitter никогда не блокируется (JVM-тест из Pitfall 1)
- MediaStore (Movies/YiCamAlt): как у `SnapshotSaver`

</code_context>

<specifics>
## Specific Ideas

- Пользователь явно ориентировался на «классику видеоприложений»: точка REC + таймер, тост с открытием файла.
- TNP-камера пользователя («Спальня») имеет AAC-аудио — первая версия должна писать её со звуком без транскода.

</specifics>

<deferred>
## Deferred Ideas

- Аудио-дорожка для G.711/не-AAC камер (G.711→AAC transcode) — v1.2, REQ REC-AUDIO-01
- Квоты/retention записей — v1.2, REQ REC-RETENTION-01
- Запись из grid-плиток / параллельная запись нескольких камер — вне Phase 8 (grid в Phase 10; решается отдельной фазой при спросе)

None folded during discussion — scope stayed within the phase boundary.

</deferred>

---

*Phase: 8-Запись live-стрима в MP4*
*Context gathered: 2026-11-28*
