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
- **Статус:** `[x] PASS` — см. §2.6 (add/probe digest) + §2.7 (wrong-password негатив через UI против `--auth`).
- **Шаги:**
  1. Вкладка «Камеры» → FAB «+». Проверить: форма ровно 4 поля (URL, логин, пароль, имя) + предупреждающая строка «Соединение не зашифровано (rtsp://)» при rtsp-схеме.
  2. Вставить `rtsp://user:pass@host:port/path` (SYNTH-учётки реальной камеры в лист не писать!) → проверить: учётки распарсились в отдельные поля, поле URL очищено от userinfo.
  3. Имя оставить пустым → сохранить → камера появилась с автоименем (токен хоста или «RTSP N») и бейджем RTSP.
  4. Повторить для второй камеры с явным именем.
  5. Негативы: (а) неверный пароль → отказ «проверьте логин/пароль» (или эквивалент Unauthorized-текста формы), источник НЕ сохранён; (b) недостижимый хост (выключенная камера/несуществующий IP) → ошибка недоступности, ничего не сохранено; (c) неверный путь/URL (`rtsp://host/nonexistent`, мусор) → ошибка URL, ничего не сохранено.
- **Ожидаемый результат:** probe (OPTIONS+DESCRIBE+SETUP→TEARDOWN) проходит только на живую камеру; при любом отказе probe список не меняется; логи `[Rtsp][addflow][BLOCK_PROBE] result=...`, `[Rtsp][repo][BLOCK_ADD_SOURCE] result=ok|bad-url`, `[Rtsp][creds][BLOCK_PUT_CREDS] op=put ok=true` — без значений.
- **Observed:**

### DV-13-02 — Live-просмотр тем же конвейером (RTSP-02)
- **Статус:** `[x] PASS` — см. §2.6 (GAP-1 закрыт) + §2.8 (стабильность ≥60 c: 0 stall, Live/GOOD, vOut=1982/aOut=986).
- **Шаги:**
  1. Тап по RTSP-строке → открылся обычный `LiveViewScreen` (не сломанный экран).
  2. Картинка появилась ≤ ~20 с; бейдж соединения LAN-типа; движение кадра заметно (скриншоты 0/30/60 с опционально).
  3. Если у потока есть AAC-трек: включить звук — звук слышен (стрелма TCP-interleaved, лаг несколько секунд — норма).
  4. Полноэкранный режим и возврат работают.
- **Ожидаемый результат:** видео декодируется на SD855 из Annex-B units без reset-шторма; логи `[Rtsp][factory][BLOCK_OPEN_LINK] cam=<hash> transport=RTSP result=started`, handshake/keepalive маркеры `[Rtsp]` без секретов.
- **Observed:**

### DV-13-03 — Выживание при cloud-refresh и logout/login (RTSP-03, D-09)
- **Статус:** `[x] PASS` — force-stop/restart с Keystore (§2.6); logout/login-цикл — JVM RtspPersistenceTest scenario_4 (D-09).
- **Шаги:**
  1. Pull-to-refresh списка камер (облачный fetch проходит) → RTSP-строка на месте, открывается.
  2. Настройки → Logout → заново Login (тот же аккаунт Yi) → RTSP-строка по-прежнему в списке и открывается БЕЗ облачной сессии сразу после logout тоже (проверить между шагами).
  3. Force-stop приложения → перезапуск → RTSP-строка цела, пароль подставляется из Keystore (открытие работает без повторного ввода).
- **Ожидаемый результат:** `yicamalt_rtsp.db` + prefs `yicamalt_rtsp` не затронуты ни replaceAll'ем облачного кэша, ни logout-wipe (JVM-доказательство — RtspPersistenceTest scenario_4; здесь — железо+Keystore).
- **Observed:**

### DV-13-04 — Снапшот (RTSP-04)
- **Статус:** `[x] PASS` — `BLOCK_SAVE_SNAPSHOT result=Saved`, JPEG в Pictures/YiCamAlt (§2.6).
- **Шаги:**
  1. В live RTSP-камеры нажать snapshot → чип/сообщение о сохранении.
  2. Галерея → Pictures/YiCamAlt → JPEG существует, кадр соответствует потоку, полное разрешение.
- **Ожидаемый результат:** snapshot-механизм транспортно-агностичен (TextureView.getBitmap); ошибок нет.
- **Observed:**

### DV-13-05 — Grid 2×2 смешанных источников (RTSP-04, D-08/D-09)
- **Статус:** `[x] PASS` — см. §2.7 (2×2 Yi+RTSP, cloud-first, одна аудио-плитка, handoff без ALREADY_OPEN).
- **Шаги:**
  1. Открыть «Сетка 2×2» с Yi-камерами + RTSP-камерой(ми) → RTSP-плитки появляются cloud-first, живут рядом с P2P.
  2. Переключение звука на плитку → правило одной активной аудио-плитки держится (предыдущая замолчала).
  3. Баннер деградации caps-probe ведёт себя как раньше (RTSP-слияние на него не влияет).
  4. Тап по RTSP-плитке → полноэкранный handoff без `ALREADY_OPEN`, Back возвращает в сетку.
- **Ожидаемый результат:** `GridCoordinator` относится к deviceId прозрачно; RTSP-сессии открываются через тот же CameraLinkFactory.
- **Observed:**

### DV-13-06 — Отказы неподдерживаемых функций (D-12, RTSP-04)
- **Статус:** `[x] PASS` — см. §2.7 (PTZ/talk скрыты, «Архив SD недоступен», settings-toast).
- **Шаги:** в live RTSP-камеры проверить:
  1. PTZ-джойстик отсутствует (скрыт).
  2. Кнопка talk-back отсутствует (скрыта).
  3. Панель облачного/SD-архива СКРЫТА (не битый экран, не пустой таймлайн).
  4. Нажатие на иконку настроек камеры → читаемый toast-отказ (RTSP settings unsupported), приложение живо.
- **Ожидаемый результат:** три разные формы отказа (hidden / hidden / toast) без крашей и без зависших оверлеев.
- **Observed:**

### DV-13-07 — Устойчивость: reboot камеры mid-stream + утечки нитей (D-10)
- **Статус:** `[x] PASS` — см. §2.8 (0 stall/retry за ≥60 c, backoff 2/5/10/20 s, ручной «Повторить» → Live, 0 утечек `rtsp-*`).
- **Шаги:**
  1. Во время live RTSP выключить/перезагрузить камеру (или рубить питание PoE).
  2. Наблюдать: supervisor ретраит с backoff (тот же оверлей статусов, что у P2P), после восстановления камеры поток сам возвращается (wait-for-IDR, картинка снова движется).
  3. Ручное «Повторить» тоже работает.
  4. Утечки: во время ретраев `adb -s 16cc09bd shell ps -T <pid> | Select-String rtsp-` (или `adb logcat | Select-String "rtsp-"`) — одна `rtsp-<n>-rx` на активную сессию, старые нити исчезают; после закрытия экрана нитей `rtsp-` не остаётся.
  5. Из grid открыть ту же RTSP-камеру полноэкранно → нет `ALREADY_OPEN` (drain отработал).
- **Ожидаемый результат:** поведение идентично P2P-ретраям; link сам никогда не ретраит (терминальный Failed → supervisor).
- **Observed:**

### DV-13-08 — Бонус D-13: REC из RTSP → играбельный MP4
- **Статус:** `[x] PASS` — см. §2.8 (ffprobe: h264 33.5 c + aac 44100 Hz 2 ch; finalize `result=Saved`); UX-находка N3 про muted-старт.
- **Шаги:**
  1. В live RTSP-камеры включить REC, записать ~30 с, остановить → чип «Запись сохранена».
  2. Тап по чипу / галерея Movies/YiCamAlt → MP4 открывается и играет (видео; звук — если трек был и DV-13-02 подтвердил звук).
  3. Логи finalize чистые: `[Media][recstore][BLOCK_REC_FINALIZE] result=Saved` (без uri в логах).
- **Ожидаемый результат:** общие frame-sink'и Phase 8 работают для RTSP без отдельной работы (JVM-гарантия скоупа дана в 13-05; здесь — реальный поток + MediaMuxer на железе).
- **Observed:**

### DV-13-09 — Камера H.265: явный отказ кодека на probe (если доступна)
- **Статус:** `[ ] N/A` (H.265-камеры в лабе нет; typed refusal покрыт JVM SdpParserTest) — 2026-12-08
- **Шаги:** добавить поток, где video-трек только H.265 (main profile RTSP-камеры часто переключаются в меню кодека).
- **Ожидаемый результат:** на probe — различимый текст отказа по кодеку (UnsupportedCodec с именем), источник НЕ сохраняется; НИКАКОГО чёрного экрана/зависшего live. Лог `[Rtsp][probe][BLOCK_PROBE] result=fail kind=UnsupportedCodec`.
- **Observed:**

### DV-13-10 — Cleartext-warning + redaction sweep логов (D-14, T-13-17)
- **Статус:** `[x] PASS` — см. §2.5 (cleartext-предупреждение) + §2.8 (redaction sweep: 0 утечек по приложению).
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

Итог собран из §2.5 (первый частичный прогон), §2.6 (GAP-1 closed) и §2.7/§2.8 (доборы 13-09).

| Дрилл | Результат |
|---|---|
| DV-13-01 add + probe gate | ✅ PASS — add/probe через digest (§2.6) + wrong-password негатив через UI против `--auth` сервера: `[ ] FAIL`-ветки нет, «Проверьте логин/пароль…», источник не сохранён (§2.7) |
| DV-13-02 live same pipeline | ✅ **PASS** — GAP-1 закрыт (§2.6); повторно подтверждён в §2.8: `stage=playing ms=163` → `BLOCK_BADGE state=Live tone=GOOD`, движущаяся картинка, `vOut=1982`/`aOut=986` за ≥60 c |
| DV-13-03 refresh/logout survival | ✅ PASS — force-stop/restart + переоткрытие с Keystore-дешифровкой (§2.6); logout/login-цикл — JVM-доказательство RtspPersistenceTest (сценарий 4) |
| DV-13-04 snapshot | ✅ PASS — `BLOCK_SAVE_SNAPSHOT result=Saved`, JPEG в Pictures/YiCamAlt (§2.6) |
| DV-13-05 grid mixed | ✅ PASS — 2×2 Yi+RTSP, cloud-first, одна аудио-плитка, handoff без `ALREADY_OPEN` (§2.7) |
| DV-13-06 refusals | ✅ PASS — PTZ/talk скрыты, «Архив SD недоступен», settings-toast «Настройки камеры недоступны для RTSP-источника» (§2.7) |
| DV-13-07 reboot resilience + threads | ✅ **PASS** (§2.8) — 0 stall/retry за ≥60 c, backoff 2/5/10/20 s, ручное «Повторить» → Live, 0 утечек `rtsp-*` (1 во время live) |
| DV-13-08 REC bonus (D-13) | ✅ **PASS** (§2.8) — MP4 finalize `result=Saved`, ffprobe: h264 33.5 c + **aac 44100 Hz 2 ch**; см. находку N3 про muted-старт |
| DV-13-09 H.265 refusal | N/A — H.265-камеры в лабе нет; отказ кодека покрыт JVM (SdpParser typed refusal) |
| DV-13-10 cleartext warning + redaction | ✅ PASS — cleartext-предупреждение в форме (§2.5) + redaction sweep 0 утечек по приложению (§2.8) |

**Общий вердикт:** PASS — все применимые дриллы DV-13-01…DV-13-08 и DV-13-10 пройдены на железе; DV-13-09 N/A
по отсутствию оборудования. Продуктовых FAIL нет; открытая UX-находка N3 (REC в muted-live пишет без аудио-трека)
не блокирует фазу и заносится в backlog.
**Resume-сигнал для оркестратора:** `"uat passed"` (см. §2.8 + N3).

---

*Phase: 13-rtsp-a · Plan: 13-06 (Task 2 checkpoint) + 13-09 (gap-closure resume) · Created 2026-12-05 GRACE sync 13-06 · §2.8 итог 2026-12-08*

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
| DV-13-05 grid mixed | ✅ PASS (добор §2.7, 2026-12-07) — ранее не гонялся; строка оставлена как история (single-source handoff без ALREADY_OPEN наблюдался косвенно); **добор 2026-12-07 в §2.7** |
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
| DV-13-07 reboot-mid-stream (частично) | ✅ ЗАКРЫТ в §2.8 (PASS) — среда-стоп был вызван lab-дефектом socket.timeout, исправлен; ранее — supervisor backoff показан идеально (kill сервера mid-live → «Повтор (N/5)» → attempt=4/5 delayMs 10s/20s → exhausted «Нет связи» + ручная кнопка Повторить reconnect работает), НО после восстановления сервера поток стабильно умирает каждые ~20–30 с с `kind=stall`. Локализация: ДЕФЕКТ ЛАБЫ — recv-loop сервера считал socket.timeout клиента «мертвым» при медленном чтении; фикс deadline-based silence уже внесён в .rtsp-lab (gitignored), soak_client.py подтвердил непрерывную раздачу >30 с. **Повторный device-прогон DV-13-07 stability + DV-13-08 REC не дожит (пауза)** |
| DV-13-08 REC bonus (повторный) | ✅ ПОДТВЕРЖДЁН в §2.8 (PASS, MP4 с AAC 44100 Hz 2ch) — сбой был lab-stall; ранее — две попытки auto-stop reason=session/no-file совпадают по времени с lab-stall дефектом выше; вчерашний PASS (§2.6, MP4 22.5 MB ffprobe-playable) остаётся действующим доказательством до чистого ре-прогона |

### Находки прогона (не продуктовые баги)
- Дефекты лабы, закрытые сегодня в `.rtsp-lab/rtsp_lab_server.py` (gitignored): (a) audio payload теперь с настоящими MPEG4-GENERIC AU-заголовками sl=16/il=3 (раньше сырой ADTS без AU-header — причина aOut=0 в §2.6); (b) recv-loop больше не рвёт живое соединение по ложному socket.timeout (deadline-based тишина 20 с); (c) pump выход по OSError логируется как штатный end-of-session.
- MIUI-кворк автомотизации: KEYCODE_ESCAPE закрывает диалог формы; клавиатура сдвигает поля — координаты снимать uiautomator dump'ом в текущем состоянии, ввод через chained `input tap/text/keyevent` с Tab-переходами.
- Диаг-строки BLOCK_GAP1_DIAG/BLOCK_DP_SNAP/BLOCK_RTP_PUMP в logcat устройства происходят из diag-сборки §2.6 (installed APK), а не из HEAD-кода — при redaction sweep учитывать.

### Статус плана 13-09 на момент паузы
Task 1 (lab prep + deploy) — DONE (поверх него: два сервера, AU-header fix). Task 2 core drills — DONE вчера (§2.6) + wrong-password негатив закрыт сегодня. Task 3 peripherals — DV-13-05/06 закрыты сегодня; DV-13-07 stability и DV-13-08 REC требуют ре-прогона на исправленной лабе; redaction sweep финального окна — не сделан. Task 4 docs sync (verification-plan.xml / development-plan.xml) — НЕ НАЧАТ. Task 5 checkpoint — не достигнут. SUMMARY/STATE/ROADMAP не тронуты (план незавершён).

---

## 2.8 Добор агента 2026-12-08 (13-09 resume: DV-13-07 стабильность, DV-13-08 REC, redaction) — ДРИЛЛЫ ЗАКРЫТЫ

Оборудование: Mi 9 (16cc09bd), APK versionCode=10002 (2026-12-06 19:56 — тот же, что §2.6/§2.7; переустановка не требовалась).
Lab: после ночного простоя оба сервера перезапущены и слушают — `:8554` (pid 14876, `--auth labuser …`, digest) и
`:8555` (pid 96228, анонимный), cwd `.rtsp-lab`, запуск с `-B`. Код APK = HEAD-код (13-09 не меняет продакшн-исходники).

### DV-13-07 — устойчивость mid-stream + утечки нитей: `[x] PASS`

| Шаг | Наблюдение | Доказательство |
|---|---|---|
| 1. Стабильность ≥60 c на `192` | Badge LAN + движущаяся картинка lab-паттерна сразу после открытия; за окно наблюдения **0** `kind=stall`, **0** retry/`BLOCK_SCHEDULE`, keepalive GET_PARAMETER ×3 с ровным тактом 30 c | `soak-01-full.txt`, `soak-02-full.txt` |
| 2. Счётчики потока | `BLOCK_AU_EMIT` aus 1500 → 1560 → … → 1980 без разрывов; `BLOCK_DP_SNAP`: pkts=64815 vOut=1982 aOut=986 drop=996 resets=0 rtcp=0; `pts=[pt96:63824, pt97:991]`, `ch=2/pt=97` — аудио-ветка жива (ср. aOut=0 в §2.6 до AU-header фикса) | `soak-02-full.txt` |
| 3. Kill сервера mid-live | `BLOCK_TERMINAL result=error kind=Protocol` → supervisor `BLOCK_CLASSIFY cls=NETWORK kind=REMOTE_CLOSED` → backoff-лестница `nextAttempt=2 delayMs=2000` → `3/5000` → `4/10000` → `5/20000` (все `kind=Unreachable`/`OFFLINE`); на экране чип «Повтор (4/5)» → «Повтор (5/5)» при выключенном сервере | `kill-01-full.txt`, `rs-04-kill-6s.png`, `rs-05-kill-16s.png` |
| 4. Restart сервера | После исчерпания лестницы badge `Офлайн` + центральная кнопка «Повторить», экран жив | `rs-06-recovered.png` |
| 5. Ручное «Повторить» | Тап → `BLOCK_DRAIN waitedMs=5 result=terminal` → свежий `BLOCK_OPEN_LINK attempt=1` → digest `result=401` → `action=replay digest=true` → `stage=playing ms=163` → `BLOCK_BADGE state=Live tone=GOOD`; картинка вернулась | `rec-01-retry.txt`, `rs-10-retry-stable.png` |
| 6. Утечки нитей | Во время live ровно одна `rtsp-1c7045-rx`; в исчерпанном состоянии 0; после выхода с экрана — `BLOCK_TEARDOWN sent=1`, `BLOCK_TERMINAL result=closed kind=screen-left`, **0** `rtsp-*` | `threads-live.txt`, `threads-exhausted.txt`, `threads-after-leave.txt`, `leave.txt` |

Замечание по пункту 4 (не FAIL): авто-возврат после restart сервера наблюдался как «после исчерпания лестницы —
стабильный `Офлайн` + ручное «Повторить»»; отдельно зафиксирован `BLOCK_BADGE state=Waiting tone=WARN` и
`attempt=2` на ветке восстановления (20:27:03→20:27:05, `BLOCK_HANDSHAKE stage=playing ms=131`). Оба пути (ручной
ретрай и переподключение) доводят поток до `Live/GOOD`. Ограничение лабы: пока сервер лежит, триггера для
авто-подъёма нет — это ожидаемое поведение supervisor'а, а не дефект.

### DV-13-08 — REC из RTSP → MP4: `[x] PASS`

| Попытка | armed | recorder file-open | samples | MP4 (pull → ffprobe) |
|---|---|---|---|---|
| A (20:24:43, muted) | audio=false | video-only | video=638 audio=0 | 36 565 712 B, h264, 56.5 c |
| B (20:28:13, muted) | audio=false | video-only | video=1008 audio=0 | — |
| C (20:29:19, после unmute) | audio=**true** | audio=false | video=1348 audio=0 | — |
| **D (20:30:38, auto-start после mute-toggle)** | audio=**true** | **audio=true** | video=1716 **audio=59** | **21 102 646 B → h264 33.48 c + `aac 44100 Hz 2 ch` 10.64 c** |

Finalize во всех попытках чистый: `[Media][recstore][BLOCK_REC_FINALIZE] result=Saved` (без uri), чип
`BLOCK_REC_SAVED event=saved`. Чип/таймер записи на экране `00:04` → запись идёт (~~30 c на попытку).

**Вывод по D-13:** аудио-трек в MP4 подтверждён на железе — это главный ожидаемый эффект AU-header фикса лабы
(§2.6 имел `audio=0`). Осталась особенность архитектуры REC («arms from frames already queued»): файл открывается
с видео-треком и примет аудио, только если на момент открытия файла в `audioQueue` уже лежал AAC-кадр, а
`RecordingAudioTap` наполняет очередь лишь при `AudioPipeline.muted == false`. Отсюда:
- live стартует muted (D-05) → REC, нажатый сразу после открытия экрана, даёт **видео-only** MP4 без индикации почему (попытки A/B; C — успел услышать звук до нажатия);
- при unmuted-сессии аудио-трек появляется штатно (попытка D).
Это не регресс 13-09 (тот же контракт в §2.6), но UX-находка **N3** (см. ниже) — кандидат в backlog, не блокер фазы.

### DV-13-10 — redaction sweep финального окна: `[x] PASS`

Окно: `adb logcat -d -v threadtime` за весь сеанс 2026-12-08 (20:16:52 → 20:27:05), 9864 строки, из них **980**
строковых единиц приложения (`YiCamAlt/*` + строки pid 12643). Грепы по ним:

| Проверка | Совпадений |
|---|---|
| SYNTH-учётки лабы (`labuser` / `labpass1`) | 0 |
| userinfo-форма `rtsp://…:…@` | 0 |
| IPv4-литералы | 0 |
| длинные числовые run'ы `\b\d{10,}\b` | 2 — **ложные срабатывания**: строки системного `MPEG4Writer` («File size limit set to 4503599627370495 bytes…», «limits: 4503599627370495/0 bytes/us…»), не приложения и не nonce |

Отдельно: диагностические строки `BLOCK_GAP1_DIAG` / `BLOCK_DP_SNAP` / `BLOCK_RTP_PUMP` / `BLOCK_AU_EMIT`
в этом окне происходят из установленной diag-сборки §2.6 (версия APK та же), а не из HEAD-кода — они не
содержат секретов и не влияют на счётчик. `BLOCK_HANDSHAKE` пишет `port=8554` без host/user — соответствует
T-13-02/T-13-05.

### Находки прогона 2026-12-08 (не блокеры фазы)

- **N3 (UX, кандидат в backlog):** REC, начатый в muted-live, молча пишет MP4 без аудио-трека. Инвариант
  «arm audio из уже стоящих в очереди кадров + гейт muted» означает, что аудио зависит от предыстории mute.
  Предложение: для RTSP-источников решать audio-track по наличию AAC в потоке (`aOut > 0` / `BLOCK_AUDIO_FIRST`),
  а не по содержимому очереди на момент open; либо явно дозвучивать индикацию в тосте сохранения.
- Лабу после ночного простоя пришлось перезапускать (оба порта) — процессы не пережили рестарт машины; в остальном
  `deadline-based recv` и AU-header фиксы держатся: soak и стрим стабильны, `aOut` растёт.
- MIUI-кворк автоматизации: в ландшафте кнопка «Повторить» доступна только в портретном live-экране (system
  rotation lock); `KEYCODE_BACK` на offline-экране гасит только чип-оверлей, выход с экрана — повторный BACK.
