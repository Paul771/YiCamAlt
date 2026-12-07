# Resume Handoff — Phase 13, план 13-09 (пауза 2026-12-07 ~22:00 MSK)

## Состояние
- HEAD `59a5b8c` == origin/master. Дерево чистое (кроме untracked `tmp-nettest/` — не коммитить).
- 13-07 ✅, 13-08 ✅ (GAP-1 закрыт на устройстве), 13-09 — **частично** (§2.6 + §2.7 частично), 13-06 — ждёт после 13-09.
- Лаб: `8554` (auth labuser/labpass1) pid 77660 и `8555` (anon) pid 848 − слушают, процессы могут не пережить ночь → перезапустить.

## Что уже сделано в 13-09 (см. §2.7 в 13-DEVICE-VERIFICATION.md)
DV-13-05 grid mixed 2×2 ✅, DV-13-06 settings-toast ✅, DV-13-01 wrong-password через UI ✅.
Дефекты лабы исправлены (gitignored): AAC с MPEG4-GENERIC AU-заголовками; recv-loop по deadline вместо ложного timeout.

## Что осталось (по порядку)
1. Перезапуск лабы:
   - `python rtsp_lab_server.py --port 8554 --sdp test.sdp --h264 v.h264 --aac a.aac --auth labuser labpass1`
   - `python rtsp_lab_server.py --port 8555 --sdp test.sdp --h264 v.h264 --aac a.aac`
   (cwd: `E:\Dev\YiCamAlt\.rtsp-lab`, запуск с `-B`, логи в server*.log)
2. **DV-13-07** — live 192 ≥60 c без `kind=stall`; kill/restart сервера mid-live → backoff/recovery; `ps -T | grep rtsp-` без утечек.
3. **DV-13-08** — REC 30 c на стабильном потоке → MP4 из Movies/YiCamAlt → ffprobe (audio должен стать >0 после фикса (a)).
4. Финал redaction sweep окна (учесть, что device-лог может содержать вчерашние diag-строки BLOCK_GAP1_DIAG/DP_SNAP — они вне HEAD-кода).
5. **Task 4 docs sync** (не начат): `docs/verification-plan.xml` V-M-RTSP-LINK evidence-lines (verbatim из 13-08-SUMMARY) + `docs/development-plan.xml` M-RTSP-LINK SCOPE delta.
6. **Task 5 checkpoint** → `13-09-SUMMARY.md` + `gsd-sdk query roadmap.update-plan-progress 13 13-09 complete` + metadata-коммит.
7. Затем 13-06 (SUMMARY/STATE) и финальная верификация фазы.

## Окружение
- Mi 9 (16cc09bd) подключён, com.yicamalt открыт на live-экране 192. Список камер: Спальня (TNP), YI Home (TUTK), «192» (:8554), Lab2 (:8555) — Lab2 нужен для grid-дриллов, удалять не обязательно.
- Градл: `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 <task>`; ловушка stale-классов → `--rerun-tasks`.