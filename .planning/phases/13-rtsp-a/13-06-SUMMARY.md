---
phase: 13-rtsp-a
plan: 06
subsystem: rtsp-docs-and-device-uat
tags: [rtsp, grace-sync, device-uat, mi9, dv-13, digest, tcp-interleaved, redaction, phase-close-out]

# Dependency graph
requires:
  - phase: 13-rtsp-a (13-01..13-05)
    provides: the RTSP protocol core, client/link, separate DB + encrypted prefs, add/probe flow and live/grid gating that this plan documents and verifies
  - phase: 13-rtsp-a (13-07..13-09)
    provides: GAP-1 diagnostic matrix, the GAP-1 fix and the device re-UAT sessions recorded in §2.6–§2.8 of the drill sheet
  - phase: 10-grid-2x2 / 12-talk-back
    provides: the mixed-source grid and the single-audio-tile rule that DV-13-05 exercises
provides:
  - GRACE docs currency for Phase 13 — M-RTSP-LINK / M-RTSP-SOURCES module records with THREADS + exports, 10 knowledge-graph CrossLinks, V-M-RTSP-LINK / V-M-RTSP-SOURCES verification entries, Gate-GSD-Phase-13 evidence line
  - .planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md — the DV-13-01…DV-13-10 Mi 9 drill sheet plus its recorded results (§2.5 partial run + GAP-1, §2.6 gap-closure re-UAT, §2.7 dome/finish, §2.8 stability/REC/redaction)
  - Phase 13 device verdict: DV-13-01…DV-13-08 and DV-13-10 PASS on hardware, DV-13-09 N/A (no H.265 source in the lab)
affects: Phase 14 (Variant B) — reuses the RTSP consumption path and this drill history; backlog triage of finding N3

tech-stack:
  added: []   # zero new dependencies across the whole phase (in-house client by design)
  patterns:
    - "Two-phase plan shape for transport phases: Task 1 syncs GRACE + runs the full gate + authors the drill sheet, Task 2 is the hardware checkpoint whose results land in the sheet before any close-out paperwork"
    - "Checkpoint closure by reference: the close-out SUMMARY indexes the drill sheet's recorded sections instead of re-narrating device evidence, so a single source of truth carries the verdicts"
    - "N/A is a first-class verdict: a drill without the required hardware stays N/A with its reason and points at the JVM coverage, never a silent PASS"

key-files:
  created:
    - .planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md
    - .planning/phases/13-rtsp-a/13-06-SUMMARY.md
  modified:
    - docs/development-plan.xml
    - docs/knowledge-graph.xml
    - docs/verification-plan.xml
    - docs/PROJECT_STATUS.md
    - .planning/ROADMAP.md
    - .planning/STATE.md

key-decisions:
  - "GAP-1 (RTSP live never reached Streaming) was closed gap-first rather than waived: 13-07 localized it, 13-08 fixed the AU-boundary/AAC/channel rules, and the device re-UAT proved the result — the root cause was split between a client defect and a lab-server wire-format defect, and both were fixed at their source"
  - "DV-13-09 stays N/A because no H.265 camera exists in the lab; the typed UnsupportedCodec refusal is covered by SdpParserTest instead of a claimed device pass"
  - "Finding N3 (REC armed on a muted live writes a video-only MP4) is recorded as a backlog UX item, not a phase blocker — the same contract was already present in §2.6 and unmuted arming yields the audio track normally"
  - "Logout/login survival for RTSP is evidenced at the DB/prefs layer by RtspPersistenceTest scenario_4 (on device only force-stop/restart was exercised); the row says so explicitly rather than implying a device logout run"

patterns-established:
  - "Drill sheet sections are append-only evidence: each re-run gets a dated §2.x block, and §3 итог aggregates them, so a later re-run never rewrites an earlier observation"
  - "Value-free device evidence: DV records carry tokens and counters (BLOCK_* markers, counts, backoff ladders) and never raw hosts, userinfo URLs, passwords or nonces"

requirements-completed: [RTSP-01, RTSP-02, RTSP-03, RTSP-04]

duration: Task 1 ~4h (2026-12-05) + Task 2 device checkpoint spanning 2026-12-05 → 2026-12-08 across the 13-07/13-08/13-09 gap-closure legs
completed: 2026-12-08
---

# Phase 13 Plan 6: GRACE Sync, Full Gate and Mi 9 Device UAT Summary

**Phase 13 ships an in-house RTSP transport — documented module records and verification entries, a green 1289-test gate, and a real Mi 9 proving add/probe/live/persistence/snapshot/grid/refusals/reconnect/REC against a digest-auth RTSP source, with every applicable drill passing and no production FAIL left open.**

## Performance

- **Duration:** Task 1 ≈ 4h on 2026-12-05; Task 2 is the hardware checkpoint and was executed across 2026-12-05 → 2026-12-08 (the first run exposed GAP-1, which 13-07/13-08/13-09 closed before the drill sheet reached PASS)
- **Started:** 2026-12-05
- **Completed:** 2026-12-08
- **Tasks:** 2 of 2 (Task 1 `auto`; Task 2 `checkpoint:human-verify`, satisfied under the owner's standing authorization for autonomous UAT and recorded in the drill sheet)
- **Files modified:** 5 tracked docs/planning files in Task 1, plus this SUMMARY, ROADMAP and STATE for the close-out

## Accomplishments

- **GRACE artifacts current and self-consistent (Task 1):** both RTSP modules are first-class graph citizens — `M-RTSP-LINK` / `M-RTSP-SOURCES` records in `development-plan.xml` (contracts, exports, THREADS, Q6 error table, the rejected third-party-library note), 10 CrossLinks in `knowledge-graph.xml` (factory dispatch, CameraLink/VideoUnitSink contract to `M-STREAM-CORE`, credentials port to `M-P2P-CREDS`, list/grid/live edges), and `V-M-RTSP-LINK` / `V-M-RTSP-SOURCES` entries in `verification-plan.xml` with copy-pasteable gradle checks, scenarios and `BLOCK_*` log markers.
- **Full JVM + APK gate green:** `:app:testDebugUnitTest :app:assembleDebug --rerun-tasks` → **BUILD SUCCESSFUL, 100 suites / 1289 tests / 0 failures / 0 errors / 2 skipped**; targeted RTSP run 290 tests / 0 failures. The single transient (`EventMediaFilesTest`, Windows `@TempDir` handle race) was re-run isolated ×3 and in the final forced full run — green.
- **Drill sheet authored and then fully executed:** `13-DEVICE-VERIFICATION.md` covers DV-13-01…DV-13-10 per the plan, and every applicable drill reached PASS on the Xiaomi Mi 9 against a real digest-auth RTSP source (LAN lab server mirroring a Dahua/Reolink-class device) — see the results table below.
- **GAP-1 turned into a permanent fix rather than a waiver:** the first device run (§2.5) found that RTSP live never published `Streaming`; 13-07 localized it, 13-08 fixed AU closure (marker-OR-ts-change with same-ts accumulation) and AAC header iteration, and the re-UAT (§2.6) showed `stage=playing` → `Live/GOOD`. §2.8 re-confirmed on ≥60 s of continuous streaming.

## Task Commits

Each task was committed atomically:

1. **Task 1: GRACE docs sync + full gate + drill sheet** — `8d51d3b` (docs) — `development-plan.xml`, `knowledge-graph.xml`, `verification-plan.xml`, `PROJECT_STATUS.md` §0.18
2. **Task 2: Physical Mi 9 UAT — DV-13 drills executed and recorded** — device results landed incrementally in the drill sheet across the gap-closure legs: `d1062e6` (§2.6 GAP-1 closed), `59a5b8c` (§2.7 partial), `eda766e` (§2.8 − 13-07/08/10 + §3 final), `6be76e6` (GRACE evidence sync); 13-07/13-08 produced the fix itself (`e1d56bf` et al.)
3. **Task 2 close-out (this commit):** SUMMARY + ROADMAP/STATE finalization — `docs(13-06): complete device UAT close-out`

**Plan metadata:** this commit (docs: complete plan)

_Note: Task 2 was a single human-verify checkpoint; it legitimately produced several evidence commits because the first run found a defect and the phase ran gap-closure plans before the checkpoint could be satisfied._

## Device UAT Results (compact — full evidence in the drill sheet)

| Drill | Verdict | Where the evidence lives |
|---|---|---|
| DV-13-01 add + probe gate (incl. wrong-password / dead host) | ✅ PASS | §2.5 (add/probe), §2.6 (digest add), §2.7 (UI wrong-password negative → «Проверьте логин/пароль…», source not saved) |
| DV-13-02 live through the same pipeline | ✅ PASS (GAP-1 closed) | §2.6 badge `Live(GOOD)`, `stage=playing ms=163`; §2.8 `vOut=1982` / `aOut=986`, 0 stall over ≥60 s |
| DV-13-03 survive cloud refresh + restart | ✅ PASS | §2.6 force-stop/restart with Keystore decrypt; logout/login cycle proven by `RtspPersistenceTest` scenario_4 (D-09) |
| DV-13-04 snapshot | ✅ PASS | §2.6 `BLOCK_SAVE_SNAPSHOT result=Saved`, JPEG in Pictures/YiCamAlt |
| DV-13-05 grid 2×2 mixed Yi + RTSP | ✅ PASS | §2.7 cloud-first order, single-active-audio switch, handoff without `ALREADY_OPEN` |
| DV-13-06 capability refusals | ✅ PASS | §2.7 PTZ/talk hidden, «Архив SD недоступен», settings toast on attempt |
| DV-13-07 reboot mid-stream + thread leaks | ✅ PASS | §2.8 backoff ladder 2/5/10/20 s → manual «Повторить» → Live; 0 leaked `rtsp-*` threads |
| DV-13-08 REC bonus (D-13) | ✅ PASS | §2.8 MP4 finalize `result=Saved`; ffprobe `h264 33.48 s` + `aac 44100 Hz 2 ch` |
| DV-13-09 H.265 refusal | ⚪ N/A | No H.265 source in the lab; typed `UnsupportedCodec` refusal covered by `SdpParserTest` (never claimed as a device pass) |
| DV-13-10 cleartext warning + redaction sweep | ✅ PASS | §2.5 warning label in the add form; §2.8 sweep of 980 app log lines → 0 creds / 0 userinfo / 0 IPv4 |

**Overall verdict:** PASS. All four ROADMAP success criteria for Phase 13 are evidenced on hardware plus JVM gates; the one N/A has a documented equipment reason.

## Files Created/Modified

- `.planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md` — Mi 9 drill sheet (build-gate header, APK path/size/sha256, DV-13-01…10, recorded §2.5–§2.8 runs, §3 итог)
- `docs/development-plan.xml` — `M-RTSP-LINK` / `M-RTSP-SOURCES` module records, `DF-RTSP-SOURCE` flow, Phase-4 steps, `TransportType.RTSP`
- `docs/knowledge-graph.xml` — both module nodes + 10 CrossLinks
- `docs/verification-plan.xml` — `V-M-RTSP-LINK` / `V-M-RTSP-SOURCES`, Gate-GSD-Phase-13 evidence line, gap-fix evidence rows from 13-09
- `docs/PROJECT_STATUS.md` — §0.18 Phase 13 status (now carries the device verdict), header status/gaps/next-step rows
- `.planning/ROADMAP.md`, `.planning/STATE.md` — progress row, position and decisions finalization

## Decisions Made

- The close-out does not re-narrate device evidence: the SUMMARY indexes the drill sheet sections. Duplicated verdicts drift; one evidence file does not.
- N3 is backlog, not blocker (see below) — the REC audio contract is pre-existing Phase 8 behaviour, unmuted arming behaves correctly, and nothing in the Phase 13 scope (RTSP-01..04) depends on it.
- The phase is closed on a real digest-auth RTSP source plus a dedicated test lab. That is a fair proxy for a Dahua/Reolink-class camera, but see the residual risks.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 — Bug] GAP-1: RTSP live never published `Streaming`**
- **Found during:** Task 2 (first device run, §2.5)
- **Issue:** OPTIONS/DESCRIBE/SETUP/PLAY succeeded and RTP packets flowed, but no Annex-B AU was emitted — the badge hung on Connecting forever and the supervisor never retried (the link had not failed).
- **Fix:** 13-07 built the diagnostic matrix; 13-08 changed the AU-boundary rule to marker-OR-payload-ts-change with same-ts accumulation and made AAC header iteration byte-aligned (RFC 3640 `sizelength=16` fully accepted). The lab server's RTP header was simultaneously found malformed (20-byte header instead of 12) and fixed at its source.
- **Files modified:** `RtpDepacketizer` (+ its tests), lab scripts (gitignored)
- **Verification:** §2.6 device re-UAT — `stage=playing ms=163` → `BLOCK_BADGE state=Live tone=GOOD`, `vOut` climbing; §2.8 soak 0 stall / 0 retries over ≥60 s.
- **Committed in:** `e1d56bf` (13-08 fix); evidence in `d1062e6`.

**2. [Rule 3 — Blocker] Lab server defects blocked three drills**
- **Found during:** §2.7/§2.8
- **Issue:** the lab sent raw AAC without MPEG4-GENERIC AU headers (aOut=0, silent MP4), and its recv-loop tore down slow-but-live connections by treating a client `socket.timeout` as death (`kind=stall` every ~20–30 s).
- **Fix:** AU headers `sl=16/il=3`; deadline-based silence detection (20 s); pump exit by `OSError` logged as a normal end-of-session.
- **Files modified:** `.rtsp-lab/rtsp_lab_server.py` (gitignored, never committed)
- **Verification:** §2.8 — `aOut` climbs to 986, soak stays connected >60 s, `soak_client.py` independent confirmation.
- **Committed in:** none (lab tooling deliberately untracked).

**3. [Rule 5 — Scope honesty] DV-13-03's logout/login cycle is JVM-only**
- **Issue:** the drill text asks for a device logout/login cycle; on device only force-stop/restart was run.
- **Fix:** the row cites `RtspPersistenceTest` scenario_4 as the logout proof instead of implying a device run.
- **Impact:** none — the risk lives exactly at the DB/prefs layer that the test exercises.

---

**Total deviations:** 3 (1 bug found by the checkpoint itself, 1 environment blocker, 1 scope-honesty correction).
**Impact on plan:** the checkpoint did its job — it found a real defect, the phase absorbed the fix through three gap-closure plans instead of waiving the drill, and the verdicts now rest on re-run evidence. No production scope was added; the plan's docs/gate/drill scope was delivered verbatim.

## Issues Encountered

- The device checkpoint could not be satisfied on the first run; closing it required 13-07/13-08/13-09 to exist first. This is the reason the plan's own metadata commit lands four days after Task 1.
- MIUI blocks `adb install` for ordinary APKs' test builds and automation quirks surfaced repeatedly (landscape «Повторить» unreachable under rotation lock, `KEYCODE_BACK` clearing the overlay first, keyboard shifting form coordinates). All are recorded in the sheet so the next device session does not rediscover them.
- The androidTest layer was broken before `3a091cc` (2026-12-05); every Phase 13 gate therefore rests on JVM suites plus manual device drills. Documented in `PROJECT_STATUS.md` §0.18 item 8 as a project-wide lesson.

## Backlog Items (not phase blockers)

- **N3 — REC armed on a muted live writes a video-only MP4.** `Mp4Recorder.openFile` opens the audio track only from frames already in `audioQueue`, and `RecordingAudioTap` is fed through `AudioPipeline`'s `muted` gate; live starts muted (D-05), so REC pressed right after opening the screen yields `armed audio=false` and a silent file with no user-visible hint (unmuted arming produces the audio track normally — §2.8 attempt D). Suggested resolution: decide the audio track from AAC presence in the stream (`aOut > 0` / `BLOCK_AUDIO_FIRST`) rather than from queue content at open, or surface the omission in the saved chip.
- **DV-13-09 needs hardware to ever leave N/A** — an H.265-only stream should be added to the lab or borrowed once a main-profile camera is available.
- **Real vendor camera still unverified.** Every device verdict came from the purpose-built lab server (digest MD5 `qop=auth`, TCP-interleaved H.264+AAC). Real Dahua/Reolink quirks (vendor-specific SDP, odd RTP stuffing, keepalive dialects) remain an untested surface — the first thing to try when such a camera is on the LAN.

## User Setup Required

None — no external service configuration. Lab tooling lives in the gitignored `.rtsp-lab/` directory and must be relaunched after a machine reboot (both port 8554 auth and 8555 anonymous instances).

## Next Phase Readiness

- **Phase 13 is functionally complete: 9/9 plans carry a SUMMARY and all four requirements (RTSP-01…RTSP-04) are marked Complete in `REQUIREMENTS.md`.** Nothing in the phase is blocked.
- Phase 14 (Variant B, optional) can start on the existing consumption path; before that, triage N3 into the backlog and decide the H.265 drill's fate.
- The RTSP transport is the phase's durable claim: a CameraLink that respects the existing pipeline, refuses unsupported capabilities clearly, survives refresh/logout by construction, and reconnects under supervisor discipline like P2P.

## Self-Check: PASSED

- SUMMARY frontmatter `requirements-completed` copies RTSP-01…RTSP-04 verbatim from the plan.
- Task 1 commit `8d51d3b` exists and touches exactly the four declared doc files; the drill sheet exists and contains DV-13-01…DV-13-10 with Status lines filled (PASS or documented N/A).
- `docs/knowledge-graph.xml` carries both module nodes and ≥4 CrossLinks; `development-plan.xml` carries both records with THREADS; `verification-plan.xml` carries V-M-RTSP-LINK / V-M-RTSP-SOURCES.
- ROADMAP Phase 13 row reads 9/9 Complete; STATE stopped_at reflects the close-out; all six `docs/*.xml` files still parse.
- Scope gate: no production source touched by the close-out — the diff is planning and documentation only. Tree clean except the untracked `tmp-nettest/`. Nothing pushed.

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-08*