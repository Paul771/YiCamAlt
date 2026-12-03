---
phase: 11-komandnyj-kanal-ptz-nastrojki
verified: 2026-12-03T19:00:00Z
status: passed
score: 4/4 must-haves verified
---

# Phase 11: Командный канал (RE) + PTZ и настройки камеры — Verification Report

**Phase Goal:** Пользователь управляет поворотной камерой и настройками (IR-подсветка, LED) по реальному захваченному протоколу; временный эндпоинт `v8/device/control` подтверждается захватом или удаляется.  
**Verified:** 2026-12-03  
**Status:** `passed`

## Requirements Coverage

| Requirement | Status | Evidence |
|---|---|---|
| `CTRL-03` | PASS | `PtzJoystickOverlay` + `CameraControlCodec` (`16402`/`16403`) + `DeviceRecordParser.supportsPtzModel("5")`; physical pan & stop verified on Mi 9 («Спальня») |
| `CTRL-04` | PASS | `CameraSettingsSheet` IR 3-state (`Авто`/`Вкл`/`Выкл` -> `4897`/`4898` + `817[10]`) verified on Mi 9 (`ok=true`) |
| `CTRL-05` | PASS | `CameraSettingsSheet` Status LED switch (`4869`/`4877` + `817[49]`) verified on Mi 9 (`ok=true`) |
| `CTRL-06` | PASS | `YiCloudCommandApi.kt` (`v8/device/control`) deleted (0 occurrences in `app/src/main/java/com/yicamalt` and `base.apk`); all commands run over P2P `CommandLinkPort` |

## Automated & Device Gates
- `:app:testDebugUnitTest`: **89 suites, 1192 tests, 0 failures, 2 skipped**
- `:app:assembleDebug`: **BUILD SUCCESSFUL** (`vendor natives: OK (8 libs, manifest match)`)
- Xiaomi Mi 9 (`16cc09bd`) UAT: **4/4 drills PASS** (`11-DEVICE-VERIFICATION.md`), `diag_log.txt` redaction clean.
