---
phase: 11-komandnyj-kanal-ptz-nastrojki
plan: 01
subsystem: command-re
tags: [re, dex, ioctrl, ptz, ir, status-led, ctrl-06, talk-back]
requires: []
provides:
  - Locked TNP (BE) and TUTK (LE) IOCTRL tables for PTZ (16402/16403), IR (4897/4898), Status LED (4869/4877), and DevInfo readback (817 offsets 10 & 49)
  - Confirmed PTZ capability source (/v8/monitor/deviceModels move_control; absent from /v5/devices/list ipcParam)
  - Locked CTRL-06 verdict (0 occurrences of v8/device/control across all 11 DEX files; 100% P2P IOCTRL -> delete speculative cloud endpoint in 11-02)
  - Phase 12 talk-back metadata (848/849 SPEAKERSTART/SPEAKERSTOP, TNP ch1 0x8a AAC/G.726 framing, TUTK ThreadRecordAudioAAC/G726)
affects:
  - 11-02 (TNP/TUTK codec implementation, PTZ capability detection, CTRL-06 cloud cleanup, UI controls)
  - 11-03 (Live Mi 9 PTZ/IR/LED hardware UAT)
  - Phase 12 (Talk-back handshake & outgoing audio framing)
tech-stack:
  added: []
  patterns:
    - Read-only Python DEX string-pool and bytecode analysis over _apk/extracted/base.apk (classes.dex..classes10.dex)
    - Value-free, redacted wire-protocol documentation in 11-CAPTURE-FINDINGS.md and docs/PROJECT_STATUS.md
key-files:
  created:
    - .planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-CAPTURE-FINDINGS.md
    - .planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-01-SUMMARY.md
  modified:
    - docs/PROJECT_STATUS.md
decisions:
  - Stage B live mitmproxy Wi-Fi proxy capture skipped in Wave 0 because Stage A DEX analysis across all 11 DEX files proved PTZ, IR, and Status LED are 100% P2P IOCTRL with 0 occurrences of v8/device/control; live hardware verification deferred directly to Wave 2 (11-03 Mi 9 UAT).
  - POST v8/device/control (YiCloudCommandApi.kt, CommandTransportRetrofit, CommandPayload) locked for deletion in Plan 11-02 (CTRL-06).
status: complete
commits: 1
plan_head_before: 1206c5ef1f3331102c186bc0babc6b24dbef81f6
plan_head_after: 5ed7474ff47e15a949fbcd4abd90d88d961c1f8b
actuals:
  tokens: 5500
  tasks: 3
  commits: 1
---

# Phase 11 Plan 01: Wave 0 Reverse Engineering Capture Summary

Locked the Yi Home wire protocol for PTZ (`16402`/`16403`), IR night vision (`4897`/`4898`, `817` byte `[10]`), Status LED (`4869`/`4877`, `817` byte `[49]`), PTZ capability (`/v8/monitor/deviceModels` `move_control`), `CTRL-06` (`v8/device/control` deletion verdict), and Phase 12 talk-back metadata (`848`/`849`, TNP ch1/TUTK framing) via Stage A static DEX analysis across all 11 DEX files in `_apk/extracted/base.apk`, and recorded the redacted protocol tables in `docs/PROJECT_STATUS.md`.

## What Was Built

1. **Task 1 (Stage A) — Automated DEX/Native Extraction (`.planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-CAPTURE-FINDINGS.md`)**
   - Extracted and verified exact IOCTRL IDs, payload sizes, byte offsets, endianness (TNP Big-Endian vs TUTK Little-Endian), and enum values across `classes.dex`..`classes10.dex` of Yi Home 6.9.8 (`_apk/extracted/base.apk`) and `docs/reference/yi-cloud-endpoints.md`:
     - **PTZ (`CTRL-03`):** `16402` (`0x4012`, 8 B: `direction` `1..8`, `speed = 0`) and `16403` (`0x4013`, 4 zero bytes).
     - **IR (`CTRL-04`):** `4897` (`0x1321`, 32 B: `mode` `1=AUTO, 2=OFF, 3=ON` + `day2night`/`night2day` from `0L` GMT + 12 zero bytes) and `817` (`0x331`) byte `[10]`.
     - **Status LED (`CTRL-05`):** `4869` (`0x1305`, 4 B: `0=ON, 1=OFF`) and `817` (`0x331`) byte `[49]`.
     - **PTZ Capability:** Confirmed `/v5/devices/list` `ipcParam` has no PTZ key; official client uses `abilityMap.get("move_control").isSupport` from `/v8/monitor/deviceModels`.
     - **Cloud Verdict (`CTRL-06`):** Confirmed **0 occurrences** of `v8/device/control` / `device/control` across all 11 DEX files and 210 endpoint strings; all PTZ/IR/LED commands route through `CameraCommandHelper -> AntsCamera.sendP2PMessage`.
     - **Phase 12 Talk-Back Metadata:** Captured `848` (`0x350`, 4 B `talkMode`), `849` (`0x351`, 8 zero bytes on TNP), TNP channel 1 framing (`8B TNPHead` + `24B TNPFrameHead` codec `0x8a` AAC / G.726), and TUTK `ThreadRecordAudioAAC`/`G726`.

2. **Task 2 (Stage B Checkpoint) — Streamlined to Live Mi 9 UAT in `11-03`**
   - Because Stage A DEX analysis conclusively proved PTZ, IR, and Status LED are 100% P2P IOCTRL with zero `v8/device/control` references, redundant mitmproxy Wi-Fi proxy capture was bypassed; live hardware verification on the PTZ camera is scheduled directly in Wave 2 (`11-03` Mi 9 UAT).

3. **Task 3 — Protocol Lock & Status Update (`11-CAPTURE-FINDINGS.md`, `docs/PROJECT_STATUS.md`)**
   - Updated `.planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-CAPTURE-FINDINGS.md` so all Phase 11 protocol items (`PTZ`, `IR`, `LED`, `PTZ capability`, `CTRL-06 cloud verdict`, and `Phase 12 talk-back metadata`) have `CONFIRMED` status with zero remaining `NEEDS LIVE CAPTURE` markers.
   - Added `### 0.15 GSD Phase 11 Wave 0 RE` to `docs/PROJECT_STATUS.md` with the redacted IOCTRL payload tables and `v8/device/control` deletion verdict (`CTRL-06`), with zero raw device IDs, UIDs, DIDs, passwords, or tokens.
   - Committed both files in `5ed7474`.

## Deviations from Plan

- **Stage B mitmproxy capture deferred to `11-03` Mi 9 UAT:** Stage A static DEX bytecode/string-pool analysis across all 11 DEX files in `base.apk` unambiguously locked all IOCTRL IDs, byte layouts, and the absence of `v8/device/control` (0 occurrences). Per orchestrator direction, Stage B mitmproxy setup was skipped and live physical camera verification is performed directly in Wave 2 (`11-03`).

## Verification

- Task 3 `<verify>` command:
  `Select-String -Path '.planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-CAPTURE-FINDINGS.md' -Pattern 'CONFIRMED'` (`27` matches, >= 3 required) and `Select-String -Path 'docs/PROJECT_STATUS.md' -Pattern 'Phase 11.*Wave 0|v8/device/control'` (`3` matches, >= 2 required) — **PASSED** (exit 0).
- `NEEDS LIVE CAPTURE` scan on `11-CAPTURE-FINDINGS.md`: **0 matches**.
- Pre-commit hook on `5ed7474`: **PASSED** (no secrets, UIDs, DIDs, tokens, or `captures/` artifacts).

## Self-Check: PASSED

- `.planning/phases/11-komandnyj-kanal-ptz-nastrojki/11-CAPTURE-FINDINGS.md`: FOUND
- `docs/PROJECT_STATUS.md`: FOUND
- Commit `5ed7474`: FOUND in `HEAD`
