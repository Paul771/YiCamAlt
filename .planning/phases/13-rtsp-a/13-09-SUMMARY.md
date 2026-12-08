---
phase: 13-rtsp-a
plan: 09
subsystem: rtsp-device-uat
tags: [rtsp, device-uat, adb, mi9, dv-13, rec, backoff, redaction, grace-sync, gap-closure]

# Dependency graph
requires:
  - phase: 13-rtsp-a (13-08)
    provides: GAP-1 production fix (AU closes on marker OR ts change, AAC byte-aligned RFC 3640 headers) + the evidence lines consumed by Task 4
  - phase: 13-rtsp-a (13-07)
    provides: lab-shape RTP pump fixtures and the elimination matrix naming the broken arms
  - phase: 13-rtsp-a (13-06)
    provides: the DV-13 drill sheet and the Phase 13 gate definition
provides:
  - DV-13-07 device close-out — live holds >=60 s with zero `kind=stall` and zero retry schedules; kill/restart of the lab server shows the supervisor backoff ladder 2/5/10/20 s then manual Повторить recovers to Live/GOOD; exactly one `rtsp-<suffix>-rx` during live and zero `rtsp-*` threads after leaving the screen
  - DV-13-08 device close-out — REC-from-RTSP MP4 finalizes `result=Saved` and ffprobe reports h264 + `aac 44100 Hz 2 ch` (audio track present, the expected effect of the lab AU-header fix)
  - DV-13-10 redaction sweep over the whole session log window — 0 hits for SYNTH creds / rtsp userinfo / IPv4 in the app's own 980 log lines
  - docs/verification-plan.xml V-M-RTSP-LINK — scenario-3b (AU-boundary marker-OR-ts rule), scenario-3c (AAC sl=16 byte-aligned lab shape), scenario-4b (channel-authority pair), scenario-7 device row flipped to passed, evidence-3..5; Gate-GSD-Phase-13 device gate closed
  - docs/development-plan.xml — export-RtpDepacketizer SCOPE rewritten to the AU-boundary semantics that match the fixed code
affects: 13-06 (phase close-out paperwork), Phase 14 (Variant B) — device UAT history and the new backlog item N3

tech-stack:
  added: []
  patterns:
    - "Lab-environment drill as code-agnostic truth: DVs are re-run with adb tap/screencap/logcat + ffprobe, never with a re-instrumented APK, so the shipped artifact is what gets verified"
    - "Negative evidence is admissible: an unreachable-server window is recorded as the backoff ladder rather than as a stall, keeping 'no auto-recovery without a server' out of the defect list"

key-files:
  created:
    - .planning/phases/13-rtsp-a/13-09-SUMMARY.md
  modified:
    - .planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md
    - docs/verification-plan.xml
    - docs/development-plan.xml

key-decisions:
  - "N3 recorded as a UX/backlog finding, not a phase blocker: REC armed while the live session is muted writes a video-only MP4 because Mp4Recorder opens the audio track only from frames already queued and RecordingAudioTap is fed through AudioPipeline's muted gate"
  - "DV-13-09 stays N/A (no H.265 source in the lab) with the typed-refusal coverage pointed at SdpParserTest instead of silently claiming a device pass"
  - "13-09 changes no production source; the rtsp suite was re-run at HEAD anyway (66/0, identical split to 13-08) so the verification plan cites current-run numbers, not inherited ones"

patterns-established:
  - "Drill close-out order: sheet section (§2.8) -> §3 итог -> task commit -> GRACE XML sync commit -> SUMMARY + STATE"

requirements-completed: [RTSP-01, RTSP-02, RTSP-03, RTSP-04]

duration: ~25m (resume leg; plan total spans 2026-12-06/07/08)
completed: 2026-12-08
---

# Phase 13 Plan 9: Device re-UAT Resume — Stability, REC and GRACE Sync Summary

**All applicable Phase 13 device drills now pass on Mi 9: live survives >60 s with zero stalls, the supervisor backoff ladder and manual retry recover a killed lab server, REC-from-RTSP finally yields an MP4 with a real AAC track, the redaction sweep is clean, and both GRACE XMLs carry the gap-fix evidence.**

## Performance

- **Duration:** ~25m for the resumed leg (the plan itself spans 2026-12-06 → 2026-12-08 across two paused runs)
- **Tasks:** Tasks 2–5 closed in this leg (Task 1 — lab prep + deploy — was done in earlier legs)
- **Files modified:** 3 tracked (drill sheet + 2 XML) + this SUMMARY

## Task Commits

1. **Task 3 (peripheral drills + redaction sweep + sheet fill)** — `eda766e` (docs)
2. **Task 4 (GRACE docs sync)** — `6be76e6` (docs)
3. **Task 5 (checkpoint: SUMMARY + roadmap progress + STATE)** — this commit (docs)

_Note: Tasks 1 and 2 were completed and recorded in the earlier legs of this plan (see §2.6/§2.7 of the drill sheet)._

## Drill Results (this leg, with evidence)

| Drill | Verdict | Evidence |
|---|---|---|
| DV-13-07 stability ≥60 s | PASS | `BLOCK_AU_EMIT` 1500→1980 unbroken, `BLOCK_DP_SNAP pkts=64815 vOut=1982 aOut=986 drop=996 resets=0 rtcp=0`, 0 `kind=stall`, keepalive ×3 at a steady 30 s |
| DV-13-07 kill mid-live | PASS | `kind=Protocol` → `cls=NETWORK kind=REMOTE_CLOSED` → `delayMs 2000/5000/10000/20000` (attempt 2→5), UI chip «Повтор (4/5)» → «(5/5)» → `Офлайн` + «Повторить» |
| DV-13-07 manual retry | PASS | `BLOCK_DRAIN result=terminal` → fresh `attempt=1` → digest `result=401` / `action=replay digest=true` → `stage=playing ms=163` → `state=Live tone=GOOD` |
| DV-13-07 threads | PASS | 1 × `rtsp-1c7045-rx` during live; 0 in the exhausted state; after `BLOCK_TERMINAL kind=screen-left` + `TEARDOWN sent=1` → 0 |
| DV-13-08 REC | PASS | final `BLOCK_REC_FINALIZE result=Saved`; MP4 21 102 646 B → ffprobe `h264 33.48 s` + `aac 44100 Hz 2 ch 10.64 s` |
| DV-13-09 H.265 | N/A | no H.265 source in the lab; typed refusal covered by `SdpParserTest` |
| DV-13-10 redaction | PASS | 980 app log lines: 0 SYNTH creds, 0 `rtsp://…:…@`, 0 IPv4; the 2 long-digit hits are system `MPEG4Writer` size-limit lines |

## Test Command Tallies

1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*" --rerun-tasks` → **BUILD SUCCESSFUL — 66 tests / 0 failures** (DigestAuth 7, SdpParser 7, RtpDepacketizer 15, RtspClient 14, RtspCameraLink 7, RtspLinkFactory 11, RtspPersistence 5 — identical split to 13-08). Log: `build/logs/gradle-68528.log`.
2. Redaction sweep: `Select-String` over the 980 app lines of the session log — 0 / 0 / 0 (+2 system false positives documented in the sheet).
3. XML parse gate: all six `docs/*.xml` files load into `System.Xml.XmlDocument` without error.

## Accomplishments

- Closed the two drills GAP-1's aftermath left open (DV-13-07 stability, DV-13-08 REC) against the corrected lab, which independently confirms the AU-header fix (aOut 986, audio track in the MP4).
- Produced a complete, value-free backoff/thread-leak record for the RTSP supervisor path — the first time the RTSP transport's resilience is evidenced on hardware rather than by JVM analogy to P2P.
- Synchronised `verification-plan.xml` (three new scenario rows + device row flipped to passed + three evidence lines + Phase 13 gate closed) and `development-plan.xml` (M-RTSP-LINK SCOPE now describes marker-OR-ts AU closure, ts-crossing abandon and SETUP-derived channel authority) so the docs match the shipped code.

## Findings (not phase blockers)

- **N3 — REC on a muted live writes a video-only MP4.** `Mp4Recorder.openFile` opens the audio track only from frames already in `audioQueue`, and `RecordingAudioTap` receives frames through `AudioPipeline`, which emits only when `muted == false`. Live starts muted (D-05), so REC pressed right after opening the screen yields `armed audio=false` and a silent file with no user-visible hint. Arming the recorder while unmuted produces the audio track normally (verified). Same contract as §2.6 — not a 13-09 regression; candidate for backlog (decide the audio track from stream AAC presence instead of queue content, or surface the omission in the saved chip).
- Lab servers did not survive the reboot; both required a restart (documented in the sheet). The `deadline-based recv` and AU-header fixes held throughout.
- MIUI automation quirk: in landscape the offline «Повторить» button is not reachable (system rotation lock); `KEYCODE_BACK` on the offline overlay clears the chip first, so leaving the screen takes a second BACK.

## Deviations from Plan

**1. [Rule 2 — environment] Lab servers had to be relaunched before any drill.**
- **Found during:** leg start (`Get-NetTCPConnection` showed no listeners although the brief said LISTENING).
- **Fix:** relaunched `:8554` with `--auth labuser labpass1` and `:8555` anonymous, `-B`, cwd `.rtsp-lab`; captured PIDs in the sheet.
- **Impact:** none on verdicts.

**2. [Rule 3 — measurement correction] An intermediate hypothesis was wrong and was not carried into the record.**
- **Found during:** DV-13-08 diagnostics — the first two REC attempts logged `audio=false` and a draft analysis blamed `aOut` as "AAC decoded but undeliverable".
- **Issue:** `aOut` is a *depacketizer* counter (AAC AUs emitted), not a decoder counter; the audio path was in fact healthy (`BLOCK_AUDIO_FIRST codecId=138 rate=44100 ch=2`).
- **Fix:** re-ran the drill under controlled mute states (A/B/C/D matrix in §2.8) and recorded the real cause (muted-gated tap feeding the recorder's queue), reclassifying it as UX finding N3 rather than a defect.
- **Impact:** no code or verdict change; the sheet records the corrected reasoning.

**3. [Rule 5 — verification-scope honesty] DV-13-03's logout/login cycle is JVM-only.**
- **Issue:** the plan says "logout/login cycle"; on device only force-stop/restart was exercised in §2.6.
- **Fix:** the row cites `RtspPersistenceTest scenario_4` explicitly as the proof for the logout path instead of implying a device run.
- **Impact:** none — persistence isolation is proven at the DB/prefs layer, which is exactly where the risk lives.

**Total deviations:** 3 (1 environment, 1 self-corrected measurement, 1 scope honesty). No production source touched.

## Issues Encountered

- The lab's `PUMP` cadence drifts from the stream declared 15 fps (`BLOCK_AU_EMIT` advances ~30 AUs per 2.2 s burst); it is a fixture characteristic, not a client defect, and did not affect any verdict.
- ffprobe on the recorded MP4 emits `Frame num change 0 to N` warnings — the known lab baseline fixture artifact already noted in §2.6.

## User Setup Required

None — the lab tooling is gitignored and already on disk; the APK on the device is the §2.6 build (versionCode 10002).

## Next Phase Readiness

- Phase 13 hardware verification is complete: DV-13-01…DV-13-08 and DV-13-10 PASS, DV-13-09 N/A with a documented reason. The remaining Phase 13 paperwork is 13-06's own close-out (SUMMARY + STATE/ROADMAP finalization), which per the plan is NOT re-planned here.
- N3 should be triaged into the backlog before Phase 14 work starts; it is the only user-visible gap found in this leg.

## Self-Check: PASSED

- Drill sheet §2.8 + §3 present and consistent; every applicable DV row carries Status + Observed; DV-13-09 marked `[ ] N/A` with its reason (no silent PASS).
- Commits exist: `eda766e` (sheet, "13-09" tagged), `6be76e6` (docs sync, "13-09" tagged), plus this metadata commit.
- Scope gate: `git diff --name-only 83d3562..HEAD` touches only `.planning/phases/13-rtsp-a/13-DEVICE-VERIFICATION.md`, `docs/verification-plan.xml`, `docs/development-plan.xml` and this SUMMARY — no production source.
- All six `docs/*.xml` files parse; `V-M-RTSP-LINK` and `M-RTSP-LINK` anchors intact.
- Tree clean except the untracked `tmp-nettest/` (never committed, per instruction); nothing pushed.

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-08*