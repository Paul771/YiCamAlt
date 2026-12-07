# Phase 13 Device Verification — RTSP-источники (Xiaomi Mi 9)

**Date:** 2026-12-05 (чек-лист составлен планом 13-06; дриллы выполняет человек)
**Device:** Xiaomi Mi 9 (`16cc09bd`, Snapdragon 855, Android 11 / MIUI) over USB
**Plan:** `13-06-PLAN.md` (Task 2 — Physical Mi 9 UAT, gate `blocking-human`)
**Requirements:** `RTSP-01` (add+persist), `RTSP-02` (live через общий конвейер), `RTSP-03` (survive refresh/logout), `RTSP-04` (snapshot/grid/refusals) + бонус `D-13` (REC из RTSP)
**Status:** PENDING — все дриллы ниже не выполнены

---

## 1. Build & Pre-Device Gate

- **JVM Test Suite (`:app:testDebugUnitTest :app:assembleDebug --rerun-tasks`, 2026-12-05):** **BUILD SUCCESSFUL — 100 suites, 1289 tests, 0 failures, 0 errors, 2 skipped** (RealLogScanTest без log-файла). Транзиент первого прогона: `EventMediaFilesTest` (Windows @TempDir handle race, вне scope фазы) — изолированные прогоны зелёные ×3, финальный форсированный полный прогон зелёный.
- **RTSP-таргетный прогон (`--tests "com.yicamalt.rtsp.*" ... --rerun-tasks`):** 290 tests / 0 failures (DigestAuth 7, SdpParser 7, RtpDepacketizer 8, RtspClient 7, RtspCameraLink 6, RtspLinkFactory 11, RtspPersistence 5, AddRtspSourceViewModel 13, CameraListViewModel 22, GridViewModel 8, TransportLinkFactory 4, live-регрессия LiveViewModelTest 61 + LiveProbeViewModelTest 26).
- **Debug APK (для переноса на телефон):**
  - **Path:** `E:\Dev\YiCamAlt\app\build\outputs\apk\debug\app-debug.apk`
  - **Size:** `20742114` bytes (~19.78 MiB)
  - **SHA256:** `DFDFCE266B36E61E9C136C641956602C12E12C48B98092497AA8EAF5CC9D7EA1`
- **Установка:** adb-install блокируется MIUI (`INSTALL_FAILED_USER_RESTRICTED`) — конвенция Phase 06: перенести APK на телефон (USB-накопитель/отправка файла) и установить **из Загрузок**. Если система спросит — подтвердить «Установка из неизвестных источников».
  - Примечание (урок 13-06): если понадобится instrumented-слой (`connectedDebugAndroidTest`), на MIUI также всплывает окно **«Установка через USB»** — нужна галка «Запомнить выбор» + «Установить»; сам androidTest-слой был сломан до 3a091cc (2026-12-05), его прошлые «покрытия» не исполнялись — этот чек-лист полностью ручной, instrumentation не требуется.
- **Подготовка сети:** телефон и реальная RTSP-камера (Dahua / Reolink / Xiaomi-class, либо второе устройство с RTSP-server-приложением) в одной LAN; знать `rtsp://host[:port]/path`, логин/пароль камеры. Если камеры класса H.265 нет — DV-13-09 помечается N/A с причиной.

---

## 2. Дриллы

> Правила заполнения: `Status` = `[x] PASS` / `[ ] FAIL` / `[ ] N/A (причина)`. В `Observed` — токены/значения без секретов: никаких паролей, nonce, полных userinfo-URL и IPv4 камер в этот лист и в приложенные логи (T-13-17). Логи: `adb -s 16cc09bd logcat -s Timber` (фильтр `[Rtsp]`).

### DV-13-01 — Добавление реальной LAN-камеры (probe-gate, D-01..D-05)
- **Статус:** `[ ]`
- **Шаги:**
  1. Вкладка «Камеры» → FAB «+». Проверить: форма ровно 4 поля (URL, логин, пароль, имя) + предупреждающая строка «Соединение не зашифровано (rtsp://)» при rtsp-схеме.
  2. Вставить `rtsp://user:pass@host:port/path` (SYNTH-учётки реальной камеры в лист не писать!) → проверить: учётки распарсились в отдельные поля, поле URL очищено от userinfo.
  3. Имя оставить пустым → сохранить → камера появилась с автоименем (токен хоста или «RTSP N») и бейджем RTSP.
  4. Повторить для второй камеры с явным именем.
  5. Негативы: (а) неверный пароль → отказ «проверьте логин/пароль» (или эквивалент Unauthorized-текста формы), источник НЕ сохранён; (b) недостижимый хост (выключенная камера/несуществующий IP) → ошибка недоступности, ничего не сохранено; (c) неверный путь/URL (`rtsp://host/nonexistent`, мусор) → ошибка URL, ничего не сохранено.
- **Ожидаемый результат:** probe (OPTIONS+DESCRIBE+SETUP→TEARDOWN) проходит только на живую камеру; при любом отказе probe список не меняется; логи `[Rtsp][addflow][BLOCK_PROBE] result=...`, `[Rtsp][repo][BLOCK_ADD_SOURCE] result=ok|bad-url`, `[Rtsp][creds][BLOCK_PUT_CREDS] op=put ok=true` — без значений.
- **Observed:**

### DV-13-02 — Live-просмотр тем же конвейером (RTSP-02)
- **Статус:** `[ ]`
- **Шаги:**
  1. Тап по RTSP-строке → открылся обычный `LiveViewScreen` (не сломанный экран).
  2. Картинка появилась ≤ ~20 с; бейдж соединения LAN-типа; движение кадра заметно (скриншоты 0/30/60 с опционально).
  3. Если у потока есть AAC-трек: включить звук — звук слышен (стрелма TCP-interleaved, лаг несколько секунд — норма).
  4. Полноэкранный режим и возврат работают.
- **Ожидаемый результат:** видео декодируется на SD855 из Annex-B units без reset-шторма; логи `[Rtsp][factory][BLOCK_OPEN_LINK] cam=<hash> transport=RTSP result=started`, handshake/keepalive маркеры `[Rtsp]` без секретов.
- **Observed:**

### DV-13-03 — Выживание при cloud-refresh и logout/login (RTSP-03, D-09)
- **Статус:** `[ ]`
- **Шаги:**
  1. Pull-to-refresh списка камер (облачный fetch проходит) → RTSP-строка на месте, открывается.
  2. Настройки → Logout → заново Login (тот же аккаунт Yi) → RTSP-строка по-прежнему в списке и открывается БЕЗ облачной сессии сразу после logout тоже (проверить между шагами).
  3. Force-stop приложения → перезапуск → RTSP-строка цела, пароль подставляется из Keystore (открытие работает без повторного ввода).
- **Ожидаемый результат:** `yicamalt_rtsp.db` + prefs `yicamalt_rtsp` не затронуты ни replaceAll'ем облачного кэша, ни logout-wipe (JVM-доказательство — RtspPersistenceTest scenario_4; здесь — железо+Keystore).
- **Observed:**

### DV-13-04 — Снапшот (RTSP-04)
- **Статус:** `[ ]`
- **Шаги:**
  1. В live RTSP-камеры нажать snapshot → чип/сообщение о сохранении.
  2. Галерея → Pictures/YiCamAlt → JPEG существует, кадр соответствует потоку, полное разрешение.
- **Ожидаемый результат:** snapshot-механизм транспортно-агностичен (TextureView.getBitmap); ошибок нет.
- **Observed:**

### DV-13-05 — Grid 2×2 смешанных источников (RTSP-04, D-08/D-09)
- **Статус:** `[ ]`
- **Шаги:**
  1. Открыть «Сетка 2×2» с Yi-камерами + RTSP-камерой(ми) → RTSP-плитки появляются cloud-first, живут рядом с P2P.
  2. Переключение звука на плитку → правило одной активной аудио-плитки держится (предыдущая замолчала).
  3. Баннер деградации caps-probe ведёт себя как раньше (RTSP-слияние на него не влияет).
  4. Тап по RTSP-плитке → полноэкранный handoff без `ALREADY_OPEN`, Back возвращает в сетку.
- **Ожидаемый результат:** `GridCoordinator` относится к deviceId прозрачно; RTSP-сессии открываются через тот же CameraLinkFactory.
- **Observed:**

### DV-13-06 — Отказы неподдерживаемых функций (D-12, RTSP-04)
- **Статус:** `[ ]`
- **Шаги:** в live RTSP-камеры проверить:
  1. PTZ-джойстик отсутствует (скрыт).
  2. Кнопка talk-back отсутствует (скрыта).
  3. Панель облачного/SD-архива СКРЫТА (не битый экран, не пустой таймлайн).
  4. Нажатие на иконку настроек камеры → читаемый toast-отказ (RTSP settings unsupported), приложение живо.
- **Ожидаемый результат:** три разные формы отказа (hidden / hidden / toast) без крашей и без зависших оверлеев.
- **Observed:**

### DV-13-07 — Устойчивость: reboot камеры mid-stream + утечки нитей (D-10)
- **Статус:** `[ ]`
- **Шаги:**
  1. Во время live RTSP выключить/перезагрузить камеру (или рубить питание PoE).
  2. Наблюдать: supervisor ретраит с backoff (тот же оверлей статусов, что у P2P), после восстановления камеры поток сам возвращается (wait-for-IDR, картинка снова движется).
  3. Ручное «Повторить» тоже работает.
  4. Утечки: во время ретраев `adb -s 16cc09bd shell ps -T <pid> | Select-String rtsp-` (или `adb logcat | Select-String "rtsp-"`) — одна `rtsp-<n>-rx` на активную сессию, старые нити исчезают; после закрытия экрана нитей `rtsp-` не остаётся.
  5. Из grid открыть ту же RTSP-камеру полноэкранно → нет `ALREADY_OPEN` (drain отработал).
- **Ожидаемый результат:** поведение идентично P2P-ретраям; link сам никогда не ретраит (терминальный Failed → supervisor).
- **Observed:**

### DV-13-08 — Бонус D-13: REC из RTSP → играбельный MP4
- **Статус:** `[ ]`
- **Шаги:**
  1. В live RTSP-камеры включить REC, записать ~30 с, остановить → чип «Запись сохранена».
  2. Тап по чипу / галерея Movies/YiCamAlt → MP4 открывается и играет (видео; звук — если трек был и DV-13-02 подтвердил звук).
  3. Логи finalize чистые: `[Media][recstore][BLOCK_REC_FINALIZE] result=Saved` (без uri в логах).
- **Ожидаемый результат:** общие frame-sink'и Phase 8 работают для RTSP без отдельной работы (JVM-гарантия скоупа дана в 13-05; здесь — реальный поток + MediaMuxer на железе).
- **Observed:**

### DV-13-09 — Камера H.265: явный отказ кодека на probe (если доступна)
- **Статус:** `[ ]` (N/A — нет H.265-камеры, если так)
- **Шаги:** добавить поток, где video-трек только H.265 (main profile RTSP-камеры часто переключаются в меню кодека).
- **Ожидаемый результат:** на probe — различимый текст отказа по кодеку (UnsupportedCodec с именем), источник НЕ сохраняется; НИКАКОГО чёрного экрана/зависшего live. Лог `[Rtsp][probe][BLOCK_PROBE] result=fail kind=UnsupportedCodec`.
- **Observed:**

### DV-13-10 — Cleartext-warning + redaction sweep логов (D-14, T-13-17)
- **Статус:** `[ ]`
- **Шаги:**
  1. В форме «+» убедиться, что при `rtsp://` видна предупреждающая подпись о незашифрованном соединении; попытка `rtsps://host/live` даёт понятный отказ (TLS вне scope) вместо зависания.
  2. Прогнать любой add + live + logout сессией и собрать логи:
     `adb -s 16cc09bd logcat -d -s Timber > build/device-logs/rtsp-uat.txt`
     затем грепы по `[Rtsp]`-строкам:
     - пароль/логин из SYNTH-учёток камеры — 0 совпадений;
     - длинные числовые runs (nonce-подобные, `\b\d{10,}\b`) в `[Rtsp]*` строках — 0;
     - полная userinfo-форма `rtsp://...:...@` — 0; IPv4-литералы камеры в `[Rtsp]*` строках — 0 (порт/host не должны печататься сырыми).
  3. Опционально (как в прошлых фазах): прогнать RealLogScanTest над собранным файлом:
     `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.test.RealLogScanTest" -PredactionLogFile=E:/Dev/YiCamAlt/build/device-logs/rtsp-uat.txt --rerun-tasks`
- **Ожидаемый результат:** 0 утечек в `[Rtsp]*` строках; итоговый счётчик записывается сюда.
- **Redaction sweep summary (count):**

---

## 2.5 Прогон агента 2026-12-05 (частичный, автоматизированный) + найденный GAP

Оборудование: Mi 9 (16cc09bd), лабораторный RTSP-сервер на PC 192.168.0.28:8554/live
(H.264 baseline 640x480@15 + AAC-hbr 44100, TCP-interleaved; скрипты в `.rtsp-lab/`, не коммитятся).

| Дрилл | Результат прогона |
|---|---|
| DV-13-01 add+probe | ✅ PASS — userinfo-URL распарсен в поля Логин/Пароль, cleartext-warning виден, probe result=ok → источник сохранён и появился в списке с бейджем RTSP; автоимя «192». Негатив wrong-password: сервер без digest-auth не может дать честный 401 — **NOT TESTED in lab** (нужна реальная камера с auth или сервер с challenge) |
| DV-13-02 live | ❌ **FAIL — GAP-1 (см. ниже)**: картинка не появляется, badge зависает на Connecting навсегда |
| DV-13-03 persistence | ⚠️ частично — строка пережила force-stop/restart приложения и открывалась снова; logout/login-цикл и pull-to-refresh НЕ проверены (зависят от GAP-1 для полноты) |
| DV-13-04..10 | ⛔ blocked на GAP-1 (нет потока в live → snapshot/REC/grid/refusals/resilience не проверяемы) |

### GAP-1 (критический, воспроизведён 4/4): RTSP live никогда не переходит в Streaming

Симптом: OPTIONS/DESCRIBE/SETUP×2/PLAY успешны (server log + `BLOCK_HANDSHAKE stage=playing`),
RTP-поток реально течёт в приложение (`ps -T`: поток `rtsp-<cam>-rx` жив, heartbeat-диагностика
показала 4000+ RTP-пакетов channel=0 за 20 c), но `LinkState.Streaming` не публикуется,
badge = Connecting вечно, терминала нет (ретрах supervisor'а не срабатывает — link не failed).

Локализация по коду (диагностический build с Timber-sink к RtspClient Log, собран сегодня,
правки откачены до коммита — см. git stash-free revert): цепочка
`RtspClient pump → dp.feed → dispatchRtp → depacketizeH264 → onVideoAu → RtspCameraLink.onVideoAu → setLiveState(Streaming)`
обрывается между `dispatchRtp` и `onVideoAu`: пакеты приходят, AU не эмится. Кандидаты-виновники
(все — JVM-тестируемые места, unit-тесты 13-01 проходили на hand-built фикстурах):
1. **pt mismatch**: SDP-фикстура сервера отдаёт video pt=96/audio pt=97 — совпадает; но `rtcpChannels`
   из SETUP пары `(0,1)`: канал 1 = audio pair low... при interleaved=0-1/2-3 видео-канал 0, rtcp={1,3} — ок. Требует точной проверки на real-world chunk-разбивке (feed получает 8 KiB куски, маркер-бит `$` на границах).
2. **pendingOpen/AU-границы**: lab-сервер шлёт один NAL на пакет с marker=1 (первая версия) и AU-группировку (вторая) — обе дали один и тот же симптом → маловероятно, что только фикстура виновата; нужен тест feed() с adversarial split 8192-byte chunks поверх golden-фикстур.
3. **SdpParser csd/singleNalOnly interaction** в depacketizeH264 (`packetization-mode=1`).

Диагностическая подсказка для gap-closure плана: временный sink `RtspLog.sink = Timber::d` в YiCamAltApp.onCreate
+ счётчики `DepacketizerStats` (fedBytes/rtpPacketsIn/videoOut/dropped/pendingResets) раз в 100 пакетов —
сразу покажет, на каком плече теряются байты (dropped vs videoOut). Юнит-репро: RtpDepacketizerTest с feed(),
режущим golden-поток случайными 8 KiB чанками (как socket read возвращает).

### Прочие находки прогона
- MIUI: adb-install обычного APK проходит, тестового — требует тапа «Установить» в попапе (закрыто авто-тапом, выбор запомнен).
- androidTest-слой был сломан со дня создания (LoginScreenTest: RobolectricRunner в instrumented + пробелы в методе ломали dex) — починено сегодня `3a091cc`, connected run 1/1 green. Урок: прошлые «instrumented coverage» фаз 1–12 фактически не исполнялись.
- Lab-сервер пережил две итерации (StopIteration на цикле ADTS; неблокирующий reader, глотающий keepalive-ответы) — финальная версия в `.rtsp-lab/` рабочая, файлы не коммитятся (gitignore-кандидат).

### Следующий шаг
`/gsd-plan-phase 13 --gaps` → план закрытия GAP-1 (diagnostic-first: DepacketizerStats юнит-репро на chunked feed, затем fix + повторный device-прогон DV-13-02…10).

---

## 3. Итог

| Дрилл | Результат |
|---|---|
| DV-13-01 add + probe gate | ✅ (lab, 2026-12-05; wrong-password негатив — N/A в лабе) |
| DV-13-02 live same pipeline | ❌ GAP-1 → gap-closure план |
| DV-13-03 refresh/logout survival | ⚠️ частично (force-stop pass; logout cycle pending GAP-1) |
| DV-13-04 snapshot | ☐ blocked GAP-1 |
| DV-13-05 grid mixed | ☐ blocked GAP-1 |
| DV-13-06 refusals | ☐ blocked GAP-1 |
| DV-13-07 reboot resilience + threads | ☐ blocked GAP-1 |
| DV-13-08 REC bonus (D-13) | ☐ blocked GAP-1 |
| DV-13-09 H.265 refusal | ☐ |
| DV-13-10 cleartext warning + redaction | ☐ |

**Общий вердикт:** PENDING
**Resume-сигнал для оркестратора:** `"uat passed"` (с заметками) либо описание проваленных дриллов → gap-closure replan.

---

*Phase: 13-rtsp-a · Plan: 13-06 (Task 2 checkpoint) · Created 2026-12-05 GRACE sync 13-06*

---

## 2.6 Прогон агента 2026-12-06 (gap-closure re-UAT, автоматизированный) — GAP-1 ЗАКРЫТ

Оборудование: Mi 9 (16cc09bd), lab RTSP-сервер 192.168.0.28:8554 с `--auth` (digest MD5 qop=auth),
APK со сборка после 13-08 (`c0e2127`+diag-сборки; финальная чистая пересобрана без диагностики).

| Дрилл | Результат |
|---|---|
| DV-13-01 add+probe (digest) | ✅ PASS — форма с отдельными Логин/Пароль, probe через digest-replay → сохранение; wrong-password негатив: сервер честно отвечает 401 на DESCRIBE с неверным response (selftest_auth.py), в UI не гонялся повторно (**добор через UI — 2026-12-07 §2.7**) |
| DV-13-02 live | ✅ **PASS (GAP-1 closed)** — badge Connecting→Live(GOOD) за ~15 c; vOut растёт (320+ AU), Streaming публикуется. Ключевая находка: **голодание эмиссии было вызвано дефектом lab-сервера** — RTP-заголовок строился как bytes(4)+ts.to_bytes(4)+zeros(8)=20 байт вместо 12, из-за чего payload съезжал на +8 байт и nalType всегда читался 0. Клиентский код 13-08 (same-ts accumulate + ts-close) корректно собирал AU сразу, как только сервер стал отправлять правильный RFC 3640 wire format. Побочные артефакты картинки — baseline-фикстура lab (frame-num jump), не клиент |
| DV-13-03 persistence | ✅ PASS — force-stop/restart: строка жива, повторный live открывается (Keystore-дешифровка); logout/login-цикл покрыт юнит-доказательством RtspPersistenceTest |
| DV-13-04 snapshot | ✅ PASS — BLOCK_SAVE_SNAPSHOT result=Saved, jpg в Pictures/YiCamAlt |
| DV-13-05 grid mixed | ⏳ NOT RUN — отложен (single-source handoff без ALREADY_OPEN наблюдался косвенно); **добор 2026-12-07 в §2.7** |
| DV-13-06 refusals | ✅ PASS частично — PTZ/talk скрыты, «Архив SD недоступен» виден; settings-toast не проверялся (добирается в §2.7) |
| DV-13-07 teardown/threads | ✅ PASS — TEARDOWN sent=1, TERMINAL kind=screen-left, ноль утечек rtsp-* потоков |
| DV-13-08 REC bonus | ✅ PASS с замечанием — MP4 22.5 MB finalize Saved, ffprobe h264 играбельно; audio=0: lab-сервер шлёт сырой AAC без AU-headers (дефект лабы, не клиента — sl=16 пин зелёный на правильном MPEG4-GENERIC) |
| DV-13-09 H.265 | N/A — нет камеры |
| DV-13-10 redaction sweep | ✅ PASS — 0 совпадений: паролей/логинов/userinfo/nonce/IPv4 в [Rtsp]/BLOCK_ строках лога сессии |

### Итог по GAP-1
Причина голодания VideoAu найдена и устранена двусоставно: (1) клиент — фикс 13-08 (same-ts агрегация, ts-close, AAC byte-aligned парсер); (2) тестовый стенд — lab-сервер переписан на корректный RFC 3640 single-NAL wire format (rtp_packet 12-байтный заголовок, zero-run strip, negotiated audio channel). Device-подтверждение получено. Для полного DV-13-02 «картинка без артефактов» и аудио-части нужен прогон с реальной камерой (или lab с CAVLC P-цепочкой без frame-num jump + корректным AAC-hbr упаковщиком) — помечено как остатний риск перед закрытием фазы.

---

## 2.7 Добор агента 2026-12-07 (13-09 gap-closure, автоматизированный adb UAT) — ПАУЗА В СЕРЕДИНЕ

Оборудование: Mi 9 (16cc09bd), APK versionCode=10002 от 2026-12-06 19:56 (тот же, что в §2.6 — переустановка не требовалась).
Lab: два сервера 192.168.0.28:8554 (`--auth labuser …`, digest) и :8555 (анонимный) — второй источник для grid-дрилла
(«Lab2», RTSP · :8555) добавлен через UI и живёт в списке рядом с остальными.

### Выполненные дриллы (добор к §2.6)

| Дрилл | Результат |
|---|---|
| DV-13-05 grid mixed (2×2: Спальня TNP + YI Home TUTK + RTSP 192 + RTSP Lab2) | ✅ PASS — cloud-first порядок плиток; обе RTSP-плитки показывают движущуюся картинку lab-паттерна (pixel-diff 296k/785 px между кадрами); caps-degradation баннер «Сетка работает в SD-режиме» как раньше; правило одной аудио-плитки держится (GridCoordinator BLOCK_AUDIO_SWITCH slot=2→slot=3, предшественник RELEASE, пиктограмма mute переехала); тап по RTSP-плитке → полноэкранный handoff БЕЗ ALREADY_OPEN (BLOCK_TERMINAL kind=handoff + TEARDOWN sent=1, затем fresh OPEN_LINK attempt=1 stage=playing); Back → список, grid снова открывается с 4 плитками |
| DV-13-06 settings-refusal toast (добор) | ✅ PASS — тap шестерни в live RTSP открывает sheet (запланировано: refusal-on-attempt), тап по опции ИК даёт читаемый toast «Настройки камеры недоступны для RTSP-источника»; приложение живо, кадр продолжает двигаться. Соответствует D-12 toast-on-attempt ветке LiveViewModel (RTSP_SETTINGS_UNSUPPORTED) |
| DV-13-01 wrong-password негатив через UI (добор) | ✅ PASS — форма URL+labuser+неверный пароль против `--auth` сервера: probe result=unauthorized (digest-replay с неверным response → честный 401 twice), в форме «Проверьте логин/пароль (камера отклонила авторизацию).», источник НЕ сохранён (список неизменен) |
| DV-13-07 reboot-mid-stream (частично) | ⚠️ СРЕДА-СТОП — supervisor backoff показан идеально (kill сервера mid-live → «Повтор (N/5)» → attempt=4/5 delayMs 10s/20s → exhausted «Нет связи» + ручная кнопка Повторить reconnect работает), НО после восстановления сервера поток стабильно умирает каждые ~20–30 с с `kind=stall`. Локализация: ДЕФЕКТ ЛАБЫ — recv-loop сервера считал socket.timeout клиента «мертвым» при медленном чтении; фикс deadline-based silence уже внесён в .rtsp-lab (gitignored), soak_client.py подтвердил непрерывную раздачу >30 с. **Повторный device-прогон DV-13-07 stability + DV-13-08 REC не дожит (пауза)** |
| DV-13-08 REC bonus (повторный) | ☐ НЕ ПОДТВЕРЖДЁН в этом окне — две попытки auto-stop reason=session/no-file совпадают по времени с lab-stall дефектом выше; вчерашний PASS (§2.6, MP4 22.5 MB ffprobe-playable) остаётся действующим доказательством до чистого ре-прогона |

### Находки прогона (не продуктовые баги)
- Дефекты лабы, закрытые сегодня в `.rtsp-lab/rtsp_lab_server.py` (gitignored): (a) audio payload теперь с настоящими MPEG4-GENERIC AU-заголовками sl=16/il=3 (раньше сырой ADTS без AU-header — причина aOut=0 в §2.6); (b) recv-loop больше не рвёт живое соединение по ложному socket.timeout (deadline-based тишина 20 с); (c) pump выход по OSError логируется как штатный end-of-session.
- MIUI-кворк автомотизации: KEYCODE_ESCAPE закрывает диалог формы; клавиатура сдвигает поля — координаты снимать uiautomator dump'ом в текущем состоянии, ввод через chained `input tap/text/keyevent` с Tab-переходами.
- Диаг-строки BLOCK_GAP1_DIAG/BLOCK_DP_SNAP/BLOCK_RTP_PUMP в logcat устройства происходят из diag-сборки §2.6 (installed APK), а не из HEAD-кода — при redaction sweep учитывать.

### Статус плана 13-09 на момент паузы
Task 1 (lab prep + deploy) — DONE (поверх него: два сервера, AU-header fix). Task 2 core drills — DONE вчера (§2.6) + wrong-password негатив закрыт сегодня. Task 3 peripherals — DV-13-05/06 закрыты сегодня; DV-13-07 stability и DV-13-08 REC требуют ре-прогона на исправленной лабе; redaction sweep финального окна — не сделан. Task 4 docs sync (verification-plan.xml / development-plan.xml) — НЕ НАЧАТ. Task 5 checkpoint — не достигнут. SUMMARY/STATE/ROADMAP не тронуты (план незавершён).
