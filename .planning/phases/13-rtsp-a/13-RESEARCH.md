# Phase 13 Research (lite): RTSP-источники — клиент, интеграция, миграция

**Question:** What do I need to know to PLAN Phase 13 well?
**Researched:** 2026-12-04 · **Depth:** lite (per ROADMAP §Phase 13) — decisive spike + RTP/SDP/digest edge cases + cleartext mechanics + Room trap.
**Confidence key:** HIGH = прочитано из исходников репозитория / официальный RFC-doc; MEDIUM = внешний источник, один-два перекрёстных; LOW = требует device-spike на Mi 9.

---

## RESEARCH COMPLETE

## Summary recommendation

**In-house минимальный RTSP-клиент, чистый Kotlin, без единой новой зависимости.** Спайк «rtsp-client-android no-decode vs in-house» решён в пользу in-house по четырём фактам:

1. **Единственный годный кандидат нарушает два стековых бана проекта.** `alexeyvasilyev/rtsp-client-android` жив и активно мейнтенируется (pushed 2026-12-02, релиз 6.x, Apache-2.0, raw-NAL callback есть — см. Q1), НО раздаётся только через **JitPack** (`com.github.alexeyvasilyev:...`) — в проект, где все зависимости идут с mavenCentral/google и собран строгий packaging-gate (Pitfall 10: «no new native dependencies unless packaging is part of the plan»), это первая внешняя Maven-репозиторная ветка. Плюс transitive-зависимости библиотеки тянут ExoPlayer/Media3, который **явно забанен на live/RTSP-пути** ([Stack v1.1] STATE.md).
2. **Контракт sink'ов уже задан, и он маленький.** RtspCameraLink должен эмитировать ровно `VideoUnit(channel, FrameInfo(codecId=78/81, isKeyFrame, useCount, seq, width, height, timestamp…), payload)` → тот же `FramePipeline`/`AudioPipeline` (`stream/CameraLink.kt:93`, `StreamTypes.kt:72`). Декодер принимает **Annex-B** (`media/VideoDecoder.kt:358 buffer.put(frame.annexB)`), аудио — **полные ADTS-фреймы** (`AudioPipeline` v0.1.2 deliver complete ADTS frames). Это значит: depacketizer обязан склеивать FU-A в один AU со start-code и оборачивать AAC AU обратно в ADTS — обе функции ~50–80 строк табличного кода, полностью JVM-тестируемые.
3. **RTSP-протокол мал.** OPTIONS/DESCRIBE/SETUP/PLAY/TEARDOWN поверх одного TCP-сокета + digest-auth + RTP over TCP interleaved (`$`-framing, RFC 2326 §10.12). Весь v1 может жить в одном TCP-соединении (transport-only-TCP — детерминированно, без UDP NAT/multicast проблем).
4. **JVM-тестируемость — определяющее свойство каждого протокольного модуля этого репо** (ARCHITECTURE.md «Recommended Project Structure»: `RtspClient.kt # pure Kotlin, JVM-testable`). Библиотечный клиент прячет state machine за своим listener API и Android-обвязкой; fake RTSP-сервер поверх `ServerSocket` в тесте (прецедент `FakeCameraStreamServer`) тестирует собственный клиент дословно, включая digest 401-replay и FU-A склейку.

Механика in-house клиента расписана в Q1–Q3 ниже; blueprint интеграции — отдельная секция.

---

## Q1. Выбор RTSP-клиента (детали кандидатов)

### Кандидат A: alexeyvasilyev/rtsp-client-android (он же «AlexeySychev» — тот же человек, аккаунт переименован; fork am3n/RTSP-Client-Android заброшен с 2024-09)

- **Актуальность: ВЫСОКАЯ** — репо pushed 2026-12-02, версия в master build.gradle 6.1.0, 72 релиза, 451★, open issues отвечают. [github api search](https://api.github.com/search/repositories?q=rtsp-client-android), [releases](https://github.com/alexeyvasilyev/rtsp-client-android/releases) — HIGH.
- **License: Apache-2.0** — совместима. — HIGH.
- **No-decode режим существует**: `RtspClient.RtspClientListener.onRtspVideoNalUnitReceived(data, offset, length, timestamp)` отдаёт **raw H.264/H.265 NAL units**, `onRtspAudioSampleReceived` — raw audio; заявлено «library without any decoding … for writing video stream into muxer». [README](https://github.com/alexeyvasilyev/rtsp-client-android) — HIGH.
- **Но:** (a) доставка только JitPack + transitive Media3 (бан); (b) API обвязан вокруг их `Uri`/socket-builder (`NetUtils.createSslSocketAndConnect`), не вокруг Room/P2pCredentials модели; (c) NAL-unit callback granularity: для H.264 mode-1 они отдают отдельные NAL, а наш pipeline хочет **access unit целиком** (keyframe gate `FrameAssembler` считает I-frame = один VideoUnit) — всё равно нужен свой AU-агрегатор; (d) `execute()` блокирующий, threading-модель своя.
- **Вердикт:** использовать как **референс-читалку** (SDP-parsing edge cases, RTP header parsing) при написании своего клиента, не как зависимость. Совпадает с рекомендацией v1.1 PITFALLS.md Pitfall 8 («use as a *reference* rather than a hard dependency»).

### Кандидат B: androidx.media3 `RtspMediaSource`

- **Формально не проходит бан даже как идея «may media3 RTSP bits be used»**: RTSP в media3 существует только как часть ExoPlayer-стека (`androidx.media3.exoplayer.rtsp.RtspMediaSource extends BaseMediaSource`, `@UnstableApi`). Samples доступны только через `CompositeSequenceableLoader`/renderer pipeline — публичного raw-sample tap нет; выход = декодированный Surface или `PixelCopy` с деградацией. [RtspMediaSource.java](https://github.com/androidx/media/blob/release/libraries/exoplayer_rtsp/src/main/java/androidx/media3/exoplayer/rtsp/RtspMediaSource.java) — HIGH.
- Жёсткие ограничения формата: H.264 требует **SPS/PPS в fmtp SDP** (in-band-only камеры не работают), AAC — только с ADTS bitstream; credentials — только `rtsp://user:pass@host` внутри URI (конфликт с D-03/D-04 redaction-моделью). [RTSP docs](https://developer.android.com/media/media3/exoplayer/rtsp) — HIGH.
- **Вердикт:** excluded. Бан [Stack v1.1] распространяется и на его RTSP-биты — «нет raw-sample tap» это ровно про них.

### Кандидат C (рекомендуемый): in-house `rtsp/` slice

Состав (чистый Kotlin, JDK-сокеты; OkHttp не участвует в потоковом пути):

```
rtsp/RtspClient.kt        # RTSP-диалог: OPTIONS/DESCRIBE/SETUP(video[audio])/PLAY/TEARDOWN,
                          # CSeq, Session header (+timeout), keepalive ticker, digest auth 401-replay
rtsp/SdpParser.kt         # m=/a=control/a=rtpmap/a=fmtp: sprop-parameter-sets, packetization-mode,
                          # mpeg4-generic mode=AAC-hbr config/SizeLength/IndexLength
rtsp/RtpDepacketizer.kt   # $-framing reader, RTP header, H.264 single-nal/stap-a/fu-a → Annex-B AU;
                          # AAC-hbr AU-headers → ADTS frame rebuild
rtsp/RtspCameraLink.kt    # CameraLink impl (blueprint ниже)
rtsp/RtspLinkFactory.kt   # CameraLinkFactory for TransportType.RTSP, one-session-per-deviceId registry
                          # (прецедент TnpLinkFactory registry + FailedLink(ALREADY_OPEN))
rtsp/RtspModule.kt        # Hilt wiring into TransportLinkFactory (прецедент P2pLinkModule)
```

TCP-interleaved-only для v1 — обоснование в Q3. Флаг политики: если device-UAT покажет камеру, требующую UDP, решение принимается планом follow-up, не раздуванием фазы.

---

## Q2. Digest authentication (RFC 7616 над RFC 2617 профилем RTSP)

Что нужно реализовать (HIGH, [RFC 7616](https://datatracker.ietf.org/doc/html/rfc7616)):

1. **Первый запрос без Authorization → ответ 401** с `WWW-Authenticate: Digest realm="…", nonce="…"[, qop="auth"[, algorithm=MD5|SHA-256…, stale=true|false]]`. Повторить ТОТ ЖЕ запрос с CSeq, incremented только после авторизованного ретрая (CSeq сервера сверяют строго; повтор с тем же CSeq некоторые камеры игнорируют).
2. `response = H(HA1:nonce:nc:cnonce:qop:HA2)` при `qop=auth`; legacy без qop: `H(HA1:nonce:HA2)`. `URI` в HA2 = **uri из challenge** (не из запроса!) по RFC 7616 §3.2.2.5 — многие камеры проверяют именно request-URI; практическая конвенция клиентов: слать `uri=` равным строке из challenge, если она совпадает с запросом, иначе — запроса. Держать оба варианта в тестах.
3. **Vendor-края** (MEDIUM): камеры массово шлют `qop="auth"` или вообще без qop; `algorithm=MD5-sess` встречается, SHA-256 редок — fallback-цепочка: preferred алгоритм из challenge, MD5 всегда поддерживаем. `stale=true` → обновить nonce и повторить **без** классификации WRONG_PASSWORD (это не ошибка пароля!). Прецедент бага-перевёртыша: MediaMTX/gortsplib игнорировали qop и получали вечный 401 ([issue #1074](https://github.com/bluenviron/gortsplib/issues/1074)); обратный случай — камера MERCURY, принимающая digest лишь однажды ([CVE-2026-35903](https://nefariousplan.com/posts/mercury-mipc252w-digest-as-handshake)) — то есть повторный SETUP в той же сессии может 401-ить корректный клиент: держить один авторизованный диалог на соединение.
4. **Basic** — дешёвый second support (~5 строк, Base64 header), некоторые старые камеры только его и объявляют.
5. **Redaction-правило:** 401-ответ содержит nonce/hex-строки ≥10 цифр — **никогда не логировать сырые заголовки WWW-Authenticate** (RedactionScanner убьёт тест; см. Pitfalls). Логировать только `result=unauthorized method=DESCRIBE`.
6. Классификация для supervisor: исчерпанный 401 после повтора → `LinkError(WRONG_PASSWORD, 401)` (см. Q6) — это единственный способ получить AuthFailed-путь D-11 бесплатно.

---

## Q3. RTP/SDP крайние случаи, которые ломают наивных клиентов (только релевантные для кормления нашего MediaCodec-пути)

| # | Случай | Что делать | Confidence |
|---|--------|-----------|------------|
| 1 | **TCP interleaved framing**: `$ <rtcp-over-tcp channel byte> <2-byte BE length>` перед каждым RTP/RTCP пакетом; пакеты приходят фрагментами по границам TCP-чтения | Байт-точный state machine: 4-байтный префикс → ровно len байт payload. Читать из одного InputStream последовательно; смешивание control-трафика (ASCII RTSP-ответы) и `$`-данных в одном потоке — главный источник багов. [RFC 2326 §10.12](https://www.rfc-editor.org/rfc/rfc2326) | HIGH |
| 2 | **Interleaved channel mismatch**: `Transport: RTP/AVP/TCP;unicast;interleaved=0-1` на SETUP video, `2-3` audio; RTCP-канал того же трека несёт compound-пакеты | Парсить пары каналов из SETUP-ответа, не хардкодить; RTCP молча дропать (SR/RR нам не нужны для live) | HIGH ([обзор](https://hannes-software.com/rtsp-inspector/blogs/rtsp-tcp-interleaved-channel-mismatch)) |
| 3 | **H.264 packetization modes** (`a=fmtp:96 packetization-mode=1;…`): mode 0 = single NAL only; mode 1 = single-nal + **STAP-A** (aggregation, type 24) + **FU-A** (fragmentation, type 28, S/E bits) | Поддержать все три. STAP-A: 16-битные длины NAL внутри. FU-A: восстанавливать header byte `(fu_header & 0xE0) | nal_type`, S-пакет начинает AU с start code. Маркер-bit RTP НЕ надёжен как граница AU — граница: новый S/start-NAL или marker. | HIGH ([RFC 6184](https://www.rfc-editor.org/info/rfc6184/), [mode-0/1 разбор](https://hannes-software.com/rtsp-inspector/blogs/h264-packetization-mode-0-1-rtsp-sdp)) |
| 4 | **sprop-parameter-sets vs in-band SPS/PPS**: SDP может содержать base64 SPS/PPS (`sprop-parameter-sets=Z0L…`) или не содержать вовсе (Google/Nest камеры — in-band в STAP-A перед IDR) | Оба источника поддержать: sprop декодировать в csd-кэш (base64→Annex-B NAL), in-band SPS/PPS (NAL types 7/8, HEVC 32/33/34) уже обрабатывает существующий `NalUtils.parameterSets` в `FramePipeline.forward` — достаточно класть их в payload AU вместе с IDR. Камеры бывают и с **отсутствующим PPS совсем** — тогда decode просто не стартует, это не crash ([пример](https://github.com/paxx12-snapmaker-u1/SnapmakerU1-Extended-Firmware/issues/644)) | HIGH |
| 5 | **AAC = mpeg4-generic, mode=AAC-hbr** (RFC 3640): payload = 16-бит AU-headers-length + N×(sizeLength=13/indexLength=3) заголовков + AU-блоки; `config=1408` в fmtp = AudioSpecificConfig (csd-0), часто sample rate в rtpmap (= clockRate) | Парсить SizeLength/IndexLength из fmtp (бывают 13/3 и другие!), вынимать каждый AU, **регенерировать ADTS-заголовок** из config+clockRate+размера AU — потому что `AudioPipeline.configFor`/`AdtsParser` и `AacDecoder` (KEY_IS_ADTS=0, csd-0 из ADTS) едят именно полные ADTS-фреймы. Альтернатива: некоторые камеры отдают `aac-latm` — вне v1 scope, явный unsupported. | HIGH ([go-audio-stream depacketizer](https://pkg.go.dev/github.com/tphakala/go-audio-stream@v0.6.0/depacket/aac), [libstreaming AACStream](https://raw.githubusercontent.com/fyhertz/libstreaming/master/src/net/majorkernelpanic/streaming/audio/AACStream.java)) |
| 6 | **Timestamps**: RTP 90 kHz (video)/8/16/44.1k (audio), 32-bit wraparound | Не конвертировать в ptsUs напрямую: `FramePipeline` сам строит ptsUs из nanoTime (`maxOf(lastPtsUs+1, elapsed)`, FramePipeline.kt:134) и это правильный путь для live. Использовать RTP ts только для (а) порядка склейки FU-A (seq numbers!) и (б) диагностики. Wraparound в seq — 16-bit u16-арифметика уже есть паттерн в `FrameAssembler`. | HIGH (код репо) |
| 7 | **useCount generation gate**: `FrameAssembler.offer` дропает юниты, у которых `info.useCount and 0xFF != gate` (gate ставится archive-сиками; live normally null) | Для RTSP ставить в `FrameInfo.useCount` **константу 0** и никогда не вызывать expectGeneration с ненулевым значением на RTSP-сессии… но PAUSED/live-return supervisor может оставить gate. Безопаснее: монотонный счётчик поколений самого линка (растёт на каждом PLAY/seek-подобном событии). Planner: проверить, что LiveViewModel не вызывает expectGeneration для non-archive путей. | MEDIUM (read of FrameAssembler.kt:74-95) |
| 8 | **Session timeout / keepalive**: SETUP-ответ `Session: xxx;timeout=60`. Молчание > timeout → сервер рвёт сессию, последующие запросы → **454 Session Not Found** | Тикер keepalive на интервале ≤ timeout/2. Метод: GET_PARAMETER если OPTIONS.Public его объявляет, иначе OPTIONS; **прецеденты камер, врущих в Public** (retina [#134](https://github.com/scottlamb/retina/issues/134): SET_PARAMETER ломает CSeq) → на любой 4xx/5xx keepalive просто переподключаться. При 454 — полный реконнект нового линка (Failed(TIMEOUT/REMOTE_CLOSED) → supervisor retry, инвариант «links never retry» соблюдён). | HIGH ([VLC live555 practice](https://code.videolan.org/videolan/vlc/-/commit/30dd905e51508e300e30adc06c5167a3b7a62f16), [rfc2326bis](https://ietf.org/archive/id/draft-ietf-mmusic-rfc2326bis-18.html)) |
| 9 | **UDP vs TCP** | v1: **только TCP interleaved**. Reasons: Wi-Fi power-save делает UDP RTP потерным (потери → green artifacts до следующего IDR); нет multicast/NAT- Complexity; детерминизм JVM-тестов через loopback ServerSocket. LIVE555-практика: часть камер отказывает `RTP/AVP/TCP` (461) — тогда явный `LinkError(PROTOCOL)` с подсказкой, UDP-ветка откладывается. | MEDIUM ([SO forcing interleaved](https://stackoverflow.com/questions/15288527/forcing-android-to-use-rtsp-avp-tcp-interleaved)) |
| 10 | **Потеря пакетов на TCP** невозможна per-packet, но AU может прийти разорванным по границе соединения при обрыве | Pending-AU буфер сбрасывать на reconnect; wait-for-IDR уже обеспечивает `FrameAssembler` keyframe gate — ничего нового. | HIGH (код репо) |

---

## Q4. Cleartext policy (D-14) — точная механика

- **Форма конфига** (HIGH, [security-config docs](https://developer.android.com/privacy-and-security/security-config?hl=en)): `app/src/main/res/xml/network_security_config.xml`:
  ```xml
  <?xml version="1.0" encoding="utf-8"?>
  <network-security-config>
      <base-config cleartextTrafficPermitted="true" />
  </network-security-config>
  ```
  + `android:networkSecurityConfig="@xml/network_security_config"` в `<application>` манифеста (сейчас атрибута нет — проверено в `AndroidManifest.xml`). `debug-overrides` не нужен: base-config действует и на debug, и на release. Никаких `domain-config` — D-14 глобальный.
- **targetSdk 34 gotchas:** нет новых — запрет cleartext по умолчанию включён с targetSdk 28 и конфиг снимает его целиком; pinning/user-CA правила не затронуты. Yi-облачные хосты содержательно не ослабляются (они и так https; политика — разрешение, не понуждение).
- **Что реально регулируется:** политика применяется HTTP-клиентским стекам (URLConnection/OkHttp/Cronet) и `NetworkSecurityPolicy.isCleartextTrafficPermitted()`-consumer'ам ([cleartext docs](https://developer.android.com/privacy-and-security/risks/cleartext-communications)). **Сырые `java.net.Socket` (наш будущий RTSP/TCP-клиент) политикой НЕ блокируются** — cleartext policy не interceptит произвольные сокетные соединения ([NetworkSecurityPolicy ref](https://developer.android.com/reference/android/security/NetworkSecurityPolicy)). Значит для rtsp:// потока конфиг формально не обязателен — он нужен **для probe-запросов D-05, если probe идёт через OkHttp**.
- **Где живёт probe (D-05):** рекомендуемая форма — probe тем же `RtspClient` (OPTIONS+DESCRIBE+SETUP video→TEARDOWN) поверх сокета, синхронно в `withContext(ioDispatcher)` из ViewModel добавления, ДО записи в Room/prefs. Так (а) не нужна вторая реализация digest, (б)cleartext-конфиг остаётся страховкой для будущих HTTP-хостов, (в) ошибка probe маппится те же `RtspProbeError{Unreachable, Unauthorized, BadUrl}` → текст на форме. Если planner предпочтёт HTTP-probe — он обязан идти через существующий OkHttp singleton и тогда network_security_config обязателен.
- **rtsps:// (TLS)**: вне scope (ROADMAP «TLS-тонкости сверх выбранной политики»); форма показывает предупреждающую подпись при rtsp:// (D-14), TLS-сокет-фабрика — заглушка/TODO в контракте.

---

## Q5. Room: как не потерять rtsp_sources (критично для RTSP-03/D-09)

Факты из кода (HIGH): `YiDatabase` version **4**, `exportSchema = true`, но **schema JSON в репо отсутствуют** (glob по `**/schemas/**` пуст — директория не настроена через room.schemaLocation KSP arg); `DatabaseModule` = `fallbackToDestructiveMigration()` без addMigrations.

Механика Room 2.6.1 (HIGH, [RoomDatabase.Builder ref](https://developer.android.com/reference/androidx/room/RoomDatabase.Builder)):

- `fallbackToDestructiveMigration()` срабатывает **только когда нет Migration-пути** для данной пары версий. Если добавить `Migration(4,5)` — он выполнится штатно, ничего не упадёт. Но: любая **следующая** bump (5→6) без миграции снова вызовет destructive wipe всей БД — включая rtsp_sources. Это ловушка «сейчас безопасно», которая стреляет в следующей фазе.
- **`excludeTables` НЕ существует в Room 2.6.1.** Проверено по официальным Kotlin-ref страницам Builder: единственные overload'ы — `fallbackToDestructiveMigration()`, `fallbackToDestructiveMigration(dropAllTables: Boolean)` (**Added in 2.7.0**, deprecated no-arg), `fallbackToDestructiveMigrationFrom(...)`, `fallbackToDestructiveMigrationOnDowngrade(...)`. Упоминание «excludeFromMigrations» в CONTEXT.md — неподтверждённая гипотеза, её нет ни в одной версии 2.x API.
- `dropAllTables=false` (2.7+) — closest analogue: destructive fallback дропает только managed-таблицы… но требует апгрейда Room 2.6.1→2.7+, чего фаза не планировала (stack-pin risk).

**Рекомендация (три слоя защиты, без смены версии Room):**

1. **Отдельная база для user-owned данных — самый сильный ход.** `RtspSourceDatabase` (version 1, entities=[RtspSourceEntity]) строится отдельным `Room.databaseBuilder(context, …, "yicamalt_rtsp.db")` **без** fallbackToDestructiveMigration вообще. Правила: (а) destructive fallback YiDatabase физически не может тронуть другую файл-БД; (б) будущие миграции rtsp-схемы — явные и обязательные (компилятор/рантайм сами сломаются при missing path — это desired behavior для user data); (в) cameras/events/app_meta остаются cache-only как есть, ноль изменений в YiDatabase, кроме отсутствия необходимости bump'а 4→5! Двойная проверка D-09: logout-wipe (`CameraRegistry.clearSignedOutData/purgeIfSignedOut` — проверено, wipe'ит cameraDao + credentialStore, ничего больше) вторую базу не трогает.
   - Цена: второй RoomDatabase instance + второй Hilt provider. Побочный плюс: RTSP список читается без облачной сессии (D-09 «видны без облачной сессии») — сейчас CameraListViewModel зависит от CameraRegistry, который purge'ится при logout.
2. Если planner принципиально хочет одну базу: `addMigrations(MIGRATION_4_5)` (CREATE TABLE rtsp_sources точно по схеме из экспортированного JSON) + **заменить** `fallbackToDestructiveMigration()` на `fallbackToDestructiveMigrationFrom(4)` —destructive разрешён только из v4 (старые установки), из 5+ падать громко. Менее надёжно: следующий bump потребует миграции каждый раз.
3. **В любом варианте включить room.schemaLocation** (KSP arg `room.generateKotlin` не нужен; нужен `ksp { arg("room.schemaLocation", "$projectDir/schemas") }`) и закоммитить v4+v5 JSON — иначе AutoMigration/миграционные тесты невозможны (docs требуют exportSchema-файлы; сейчас exportSchema=true, но файлы не пишутся — latent gap).
4. **Migration test** в JVM-наборе (Robolectric) либо instrumented: создать v4, вставить rtsp row, открыть v5, assert row цел. AGENTS.md требует verification-запись V-M-RTSP-* в verification-plan.xml.
5. Секреты: пароль RTSP — только в EncryptedSharedPreferences (паттерн `EncryptedP2pCredentialStore`, отдельный prefs-файл `yicamalt_rtsp` или общий с префиксом ключа — planner; важно: `replaceAll` общего файла **clear()ит весь файл** — если писать RTSP-секреты тем же store, replaceAll cloud-камер сотрёт RTSP пароли! Нужен отдельный store-экземпляр или per-key put/remove API). ← важный найденный подводный камень.

---

## Q6. Контракт RtspCameraLink ↔ supervisor (что эмитить)

Прочитано: `classify()` (LiveSessionSupervisor.kt:711) — NETWORK-класс ретраит с backoff 2/5/10/20s ×5; WRONG_PASSWORD → один рефреш-ретрай потом AuthFailed; FATAL сразу Fatal. `linkErrorMessage` (LiveProbeViewModel.kt:175) даёт русские тексты по kind.

Маппинг RTSP-событий (рекомендуемый, проверялся против TnpCameraLink failWith-паттернов):

| RTSP-событие | Эмит | Итоговое поведение UI |
|---|---|---|
| DNS fail / connect refused / socket timeout на DESCRIBE/SETUP | `Failed(OFFLINE, 0)` или `Failed(NETWORK, 0)` | Connecting→Waiting→retry (D-10) |
| 401 после digest-повтора (обе попытки) | `Failed(WRONG_PASSWORD, 401)` | один авто-ретрай → **AuthFailed** → бейдж AUTH + подсказка «проверьте логин/пароль» (D-11 путь готов в badge map LiveViewModel.kt:286) |
| 404 Not Found (неверный путь URL) | `Failed(PROTOCOL, 404)` | NETWORK-class ретраи → Exhausted; acceptable (камера с другим путью = временная недоступность). Альтернатива FATAL — planner, но тогда нет авто-восстановления после правки URL |
| 454 session not found mid-stream | `Closed("timeout")` → classifyClosed → NETWORK | реконнект нового линка |
| Обрыв сокета во время стрима | `Closed("error")` или `Failed(REMOTE_CLOSED,0)` | retry как P2P |
| Первый видеопакет получен | `Streaming(LinkInfo(RTSP, LinkMode.LAN, lan=true, connectMs), authOk=true)` | supervisor публикует Live, liveEpoch++ — всё остальное бесплатно |
| Session up (PLAY ack) до первого пакета | `Connected(info)` | переходный статус |
| SDP без video-трека / неподдерживаемый кодек (MPJPEG, aac-latm) | `Failed(PROTOCOL, codecId)` | FATAL? нет: PROTOCOL→NETWORK ретраит зря. Рекомендовать `Failed(UNSUPPORTED_TRANSPORT, …)` → FATAL с понятным текстом — но UNSUPPORTED_TRANSPORT уже зарезервирован; вариант: расширить linkErrorMessage кейсом. Planner's discretion. |

Обязательные инварианты (из CameraLink.kt contract): link **никогда сам не ретраит**; Failed/Closed терминальны; `close(reason)` идемпотентен и ≤~2s (TEARDOWN best-effort с коротким таймаутом, join reader-тредa с deadline); `start(sink)` non-blocking, спавнит свой `rtsp-reader` тред (threading-аддендум Pitfall 9: назвать треды в MODULE_CONTRACT); units идут в `sink.onVideoUnit` с payload=Annex-B AU, `info.codecId=78/81`, `isKeyFrame` по NAL type 5/IDR, `width/height` из SPS-парсинга или 0 (pipeline их логирует, decoder size берёт из csd — TNP тоже иногда шлёт 0?). Проверить: `VideoDecoder` конфигурируется из csd, width/height informational — подтвердить планом. `capabilities` flow: `resolutionSwitch=false` (HD/SD скрыт — QualityController onUnsupported precedent), PTZ/talkback/archive — дефолтные тела интерфейса (sendIoCtrl=false, startTalk=false) уже дают «понятный отказ» без нового кода (D-12 ✅ через существующий ptzSupported gating).

Factory/dispatch: добавить `TransportType.RTSP` в enum (fromStorage tolerant — старые записи не сломаются), ветку в `TransportLinkFactory.when`, и **credentials routing**: deviceId RTSP-источников = стабильный UUID из Room-строки; `P2pCredentialsSource`-биндинг сейчас CameraRegistry — нужен composition-implementation (`RtspCredentialsSource` merges registry + rtsp repo by deviceId prefix `rtsp:`), т.к. supervisor/grid/LiveViewModel берут credentials ONLY через этот порт (проверено: LiveViewModel.kt:377, GridCoordinator.kt:182). P2pCredentials для RTSP заполнить: `deviceId=<uuid>, p2pId="", transport=RTSP, password=<RTSP pass>, initString/licenseKey=null, p2pEncrypt=false, wakeup=false` — `DefaultMediaSession(creds…)` создаёт `FramePipeline(password, p2pEncrypt=false)` → decrypt skip (fail-open verified) → **recording/snapshot/grid работают даром (D-13/RTSP-04)**.

---

## Integration blueprint (сводка точек встраивания)

```
UI: CameraListScreen «+» (D-01) → AddRtspSourceDialog (Compose, 4 поля D-02,
    parse user:pass@host → fields D-03, cleartext-warning D-14)
    → RtspProbe (RtspClient DESCRIBE/SETUP, D-05) → save:
       Room rtsp_sources: id(uuid), name, host, port, path, username, createdAt   ← без пароля
       EncryptedPrefs (separate file): password by id                              ← D-04
Merge: CameraListViewModel state += local RtspSource rows → ListRow(yi|rtsp) badge (D-06),
    long-press Edit/Delete только rtsp (D-07) → edit updates both stores, delete wipes both.
Live: same AppShellScreen navigation → LiveViewModel.open(deviceId="rtsp:<id>")
    → RtspCredentialsSource.credentialsFor → P2pCredentials(transport=RTSP)
    → TransportLinkFactory → RtspLinkFactory → RtspCameraLink → existing pipeline.
Grid: GridCoordinator.open(cameras) — CameraInfo list уже принимает любые deviceId;
    caps-probe деградация общая (RTSP-04). Single-active-audio mutex не трогается.
Manifest: + networkSecurityConfig; permissions INTERNET уже есть.
GRACE: M-RTSP-LINK/M-RTSP-SOURCES contracts, knowledge-graph CrossLinks
    (TransportLinkFactory→RtspLinkFactory, CameraListViewModel→RtspSourcesRepo),
    verification-plan V-M-RTSP-* entries.
```

---

## Pitfalls специфичные для фазы

1. **Room destructive-fallback таймер** — см. Q5: одна правильная Migration(4,5) не спасает следующую версию; отдельная БД решает класс целиком. Плюс `EncryptedP2pCredentialStore.replaceAll()` clear'ит весь файл — RTSP-пароли в том же файле будут стираться каждым cloud-refresh (найденный реальным баго-предохранитель).
2. **RedactionScanner убьёт тесты RTSP-моделей** (проверено `test/RedactionScanner.kt`): паттерны ловят (а) IPv4 не-loopback — а хост камеры в логе/toString почти всегда `192.168.x.x`; (б) `\d{10,}` — nonce/таймстампы digest; (в) key-value `password=…`/`token=…`; (г) email-паттерн ложно срабатывает на `user@host` внутри userinfo URL. Правила с первого дня: `RtspSource.toString()` flag-only (прецедент P2pCredentials), логируют `host=██` или только scheme+port, никогда полный URL с учётками; в тестах использовать SYNTH-домены вместо реальных IP (loopback 127.x исключён сканером — fake-сервер безопасен).
3. **MIUI/device**: Wi-Fi power-save рвёт UDP RTP (почему TCP); камеры в другой подсети/AP-isolation → probe fail с ясной причиной; Mi 9 thermal при 4 concurrent RTSP decoders в grid — SD-forcing уже в GridCoordinator; adb-install заблокирован MIUI (релиз через Загрузки) — device-дрill планируется как ручная UAT-сессия.
4. **Invariant «links never retry»** легко нарушить реюзом keepalive-тики: keepalive — это liveness текущей сессии (допустимо), повтор DESCRIBE после обрыва — нет (терминальный Failed + supervisor).
5. **One-session-per-camera**: RtspLinkFactory обязан вести registry как TnpLinkFactory (FailedLink(ALREADY_OPEN)) — grid tile + fullscreen одновременно иначе дадут два TCP-соединения к камере (некоторые камеры кикают второе).
6. **Blocking `execute()`-стиль библиотек vs контракт `start()` non-blocking** — если всё же брать библиотеку, reader must run on its own thread with bounded close join ≤2s.
7. **Thread leak на fast screen-left**: close() идемпотентен, reader-тред прерывается сокет-close + interrupt; teardown soak start/stop ×20 (Pitfall 9 verification precedent).
8. **H.265-камеры**: wire-id 81 уже поддержан пайплайном; HEVC RTP (RFC 7798, PACI NAL) — дополнительный depacketizer; решить scope-линией плана (рекомендую v1 H.264+AAC, HEVC — опциональный task, если дёшев).

## Validation ideas

**JVM (основная масса):**
- RtpDepacketizer: golden tests FU-A multi-slice→AU, STAP-A split, out-of-order seq drop, marker/no-marker границы; AAC-hbr→ADTS rebuild (config=1408 fixtures).
- SdpParser: sprop present/absent, packetization-mode 0/1, mpeg4-generic SizeLength variants, multiple tracks order.
- Digest: RFC 7616 §3.9.1 векторы + qop-less + stale=true replay; 401→repeat same-request logic.
- RtspClient against in-test `FakeRtspServer` (loopback ServerSocket — scanner-safe): full handshake, interleaved framing across chunk boundaries, 454 after timeout simulation, TEARDOWN on close.
- RtspCameraLink → FakeVideoUnitSink asserts VideoUnit fields (codecId/keyflag/useCount); factory ALREADY_OPEN refusal.
- Room migration test (v4→v5 or second-DB creation) + RtspSourcesRepo CRUD + merge-list VM test (Robolectric, DEBT-02 precedent).
- Redaction sweep: scan all new BLOCK_* log lines via TraceRecorder (existing harness).

**Device-only (Mi 9):**
- Реальные камеры: Dahua/Xiaomi/Reolink-класс (digest qop-вариации), in-band-only SPS/PPS, reboot mid-stream → reconnect+wait-for-IDR, REC-бонус D-13 (MP4 из RTSP playable), grid 2×2 mixed Yi+RTSP, latency sanity (TCP interleaved), probe-UX ошибки (unreachable/401/bad url), rtsps warning label.

## Open questions for planner (minimal)

1. **Отдельная Room-база vs Migration(4,5)+strict-no-fallback** (Q5 рекомендует первую; влияет на success-criterion формулировку «неразрушающая миграция» — при второй базе миграция 4→5 вообще не нужна).
2. Scope H.265-over-RTSP (RFC 7798 depacketizer) — включать ли в фазу или явный unsupported с понятным отказом.
3. Судьба 404 (bad path): NETWORK-ретраи (таблица выше) vs FATAL-подсказка «проверьте URL» — UX-решение.
4. Хранить ли RTSP-секреты в новом prefs-файле (`yicamalt_rtsp`) — настоятельно да (см. pitfall replaceAll-clears-file), но требует нового Hilt binding.
5. Нужно ли в v1 поддерживать несколько video-треков SDP (substream main/sub) —建议 первый video track, остальные игнор.
6. Подтвердить, что `expectGeneration` не вызывается на live-пути для RTSP-линков (или выбрать constant-generation схему, Q3 #7).

## Sources

- Код репо (HIGH): CameraLink.kt, StreamTypes.kt, FramePipeline.kt, AudioPipeline.kt, FrameAssembler.kt, LiveSessionSupervisor.kt (classify/runLoop), TransportLinkFactory.kt, TnpLinkFactory.kt(FailedLink), TnpCameraLink.kt(failWith states), TutkCameraLink.kt, P2pCredentials.kt, P2pCredentialStore.kt(replaceAll clear!), CameraRegistry.kt(credentialsFor/clearSignedOutData), YiDatabase.kt, DatabaseModule.kt, GridCoordinator.kt(open/creds), LiveViewModel.kt(ptzSupported/AuthFailed/linkErrorMessage call sites), LiveViewScreen.kt(gating), DefaultMediaSession.kt, VideoDecoder.kt(Annex-B feed), AacDecoder.kt(csd-0/ADTS), app/build.gradle.kts(deps), AndroidManifest.xml, test/RedactionScanner.kt, test/FakeCameraStreamServer.kt
- [RTSP docs media3](https://developer.android.com/media/media3/exoplayer/rtsp) — H.264 fmtp SPS/PPS requirement, AAC ADTS-only, digest/basic via URI userinfo (HIGH)
- [RtspMediaSource.java @UnstableApi](https://github.com/androidx/media/blob/release/libraries/exoplayer_rtsp/src/main/java/androidx/media3/exoplayer/rtsp/RtspMediaSource.java) (HIGH)
- [alexeyvasilyev/rtsp-client-android README](https://github.com/alexeyvasilyev/rtsp-client-android) + [releases](https://github.com/alexeyvasilyev/rtsp-client-android/releases) + GitHub API repo metadata (pushed_at 2026-12-02, Apache-2.0, JitPack) (HIGH)
- [RoomDatabase.Builder reference](https://developer.android.com/reference/androidx/room/RoomDatabase.Builder) — fallbackToDestructiveMigration(dropAllTables) added 2.7.0; no excludeTables overload (HIGH)
- [Migrate Room database guide](https://developer.android.com/training/data-storage/room/migrating-db-versions) (HIGH)
- [RFC 7616 Digest](https://datatracker.ietf.org/doc/html/rfc7616), [gortsplib qop issue #1074](https://github.com/bluenviron/gortsplib/issues/1074), [MERCURY CVE-2026-35903](https://nefariousplan.com/posts/mercury-mipc252w-digest-as-handshake) (MEDIUM-HIGH)
- [RFC 2326 §10.12 interleaved](https://www.rfc-editor.org/rfc/rfc2326), [channel-mismatch writeup](https://hannes-software.com/rtsp-inspector/blogs/rtsp-tcp-interleaved-channel-mismatch), [packetization-mode 0/1](https://hannes-software.com/rtsp-inspector/blogs/h264-packetization-mode-0-1-rtsp-sdp), [RFC 6184](https://www.rfc-editor.org/info/rfc6184/) (HIGH)
- [AAC-hbr depacketization notes](https://pkg.go.dev/github.com/tphakala/go-audio-stream@v0.6.0/depacket/aac), [SO IP-cam SDP AAC example](https://stackoverflow.com/questions/69821876/how-to-decode-aac-network-audio-stream-using-ffmpeg), [libstreaming AACStream](https://raw.githubusercontent.com/fyhertz/libstreaming/master/src/net/majorkernelpanic/streaming/audio/AACStream.java) (MEDIUM-HIGH)
- [keepalive OPTIONS fallback VLC commit](https://code.videolan.org/videolan/vlc/-/commit/30dd905e51508e300e30adc06c5167a3b7a62f16), [rfc2326bis timeout semantics](https://ietf.org/archive/id/draft-ietf-mmusic-rfc2326bis-18.html), [retina #134 lying-Public camera](https://github.com/scottlamb/retina/issues/134) (MEDIUM-HIGH)
- [cleartext communications doc](https://developer.android.com/privacy-and-security/risks/cleartext-communications), [security-config](https://developer.android.com/privacy-and-security/security-config?hl=en), [NetworkSecurityPolicy ref](https://developer.android.com/reference/android/security/NetworkSecurityPolicy) — policy honored by HTTP clients; raw sockets unregulated (HIGH)

---
*Phase 13 lite research — YiCamAlt v1.1 · 2026-12-04*

## RESEARCH COMPLETE
