---
phase: 13-rtsp-a
plan: 07
subsystem: rtsp-testing
tags: [rtsp, rtp, depacketizer, gap-closure, diagnostic, jvm-tests, h264, aac-hbr]

requires:
  - phase: 13-rtsp-a (plans 13-01..13-05)
    provides: RtspClient pump + RtpDepacketizer AU aggregation + FakeRtspServer harness + RtspCameraLink Streaming latch
  - phase: 13-rtsp-a (13-06 UAT run)
    provides: GAP-1 device evidence (13-DEVICE-VERIFICATION.md §2.5 — packets reach feed(), videoOut stays 0)
provides:
  - FakeRtspServer LAB_LIVE/LAB_NO_MARKER continuous $-frame pump (BATCHES/SPLIT_FRAMES/MIXED_SEGMENT/SPLIT_ANSWER)
  - Lab-faithful fixture builders (labAuGroups/labVideoFrames/labVideoPackets/aacHbrRaw/LAB_SDP/keepaliveAnswer)
  - Calibrated RED/GREEN repro matrix naming the broken arm(s) for 13-08
  - Deterministic fuzz chunk-boundary suite locking feed() invariants + current marker-rule semantics pin
affects: 13-08 (fix plan — arms routing), 13-09 (device re-UAT + lab-server audio-channel fix)

tech-stack:
  added: []
  patterns:
    - "Listener-proxy counters (onRtpPacket/onVideoAu tallies) + reflection state peeking localize REDs without production changes"
    - "Seeded Random(20261206+pass) split fuzz — no wall-clock seeds, deterministic reruns"

key-files:
  created: []
  modified:
    - app/src/test/java/com/yicamalt/rtsp/FakeRtspServer.kt
    - app/src/test/java/com/yicamalt/rtsp/RtpTestFixtures.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspClientTest.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspCameraLinkTest.kt
    - app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt

key-decisions:
  - "LAB_LIVE/LAB_NO_MARKER are new FakeScenario values; NORMAL one-shot streamBytes untouched"
  - "SPLIT_ANSWER keepalive diagnostics use pumpQuietMs to force the awaitKeepaliveAnswer window (advisory N1)"
  - "AU-boundaries pin recorded RED (surprise vs plan B1 calibration) — it IS the routing signal"
  - "ch2 audio control also RED → second payload-parsing defect (AAC sl=16 header loop) named as extra arm"

patterns-established:
  - "Diagnostic-first gap closure: JVM reproduction matrix with counter signatures before any production fix"

requirements-completed: [RTSP-02]

duration: 2h 31m
completed: 2026-12-06
---

# Phase 13 Plan 7: GAP-1 Diagnostic Reproduction Matrix (TEST-ONLY) Summary

**Calibrated RED/GREEN matrix over a real-socket LAB_LIVE pump pins GAP-1's failure arms on JVM: aggregation rule broken WIDER than calibrated (same-ts multi-NAL groups abandon, not just marker-less runs), audio loss has TWO independent causes (ch1 RTCP-gate swallow + AAC sizelength=16 header loop never emits), keepalive split-answer handoff observed benign — 13-08 routes accordingly.**

## Performance

- **Duration:** ~2h 31m (started 2026-12-06T11:20 local, completed 2026-12-06T13:51 local)
- **Started:** 2026-12-06T08:20Z (session) / first commit 11:31Z
- **Completed:** 2026-12-06T10:51Z
- **Tasks:** 3
- **Files modified:** 5 (all under app/src/test/)

## Task Completion Table

| Task | Status | Commit |
|------|--------|--------|
| Task 1: FakeRtspServer LAB pump modes + lab-faithful fixtures + coalescing pin | DONE | `4e57270` |
| Task 2: Calibrated RED/GREEN repro matrix (6 tests + control) | DONE | `45710f2` |
| Task 3: Fuzz chunk-boundary suite + current marker-rule semantics pin | DONE | `2471b7a` |
| Plan metadata (this SUMMARY + STATE/ROADMAP) | DONE | (next commit) |

## VERBATIM RED/GREEN MATRIX (expected vs observed per test, counter signatures)

Run command: `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*" --rerun-tasks`
Final full-package result: **65 tests / 4 failures** — the 4 failures are EXACTLY the calibrated/diagnosed RED pins below; repeated runs identical (determinism verified twice).

| # | Test | Expected (plan calibration) | OBSERVED | Counter signature (evidence captured in assertion message) |
|---|------|------------------------------|----------|------------------------------------------------------------|
| 1 | `lab-shape continuous stream over a real socket produces video AUs` (RtspClientTest) | GREEN regression pin | **GREEN** | ≥5 VideoAus with Annex-B start codes; keyframes present; emitted AUs are P-AUs `[1]` and IDR-alone `[5]` (each carries its own marker); terminal=null |
| 2 | `marker-less single-NAL P-run starves no AU - emission required` (RtspClientTest) | **RED guaranteed** (aggregation arm) | **RED** ✓as-calibrated | 12432 RTP packets arrived ch0 → 0 VideoAus; pendingResets climb per packet (every start-NAL abandons the pending AU) |
| 3 | `AU boundaries follow the last-NAL-of-group marker rule` (RtspClientTest) | GREEN regression pin (checker B1 premise) | **RED — SURPRISE** | SPS+PPS same ts: pending REPLACED t=[7]→[8], pendingResets 0→1, pendingOpen stayed true, pendingOverflow false, ts equal (direct depacketizeH264 reflection isolation); keyframe groups emit `[5]`-only; type-25 does NOT abandon → runtime isStart covers single-NAL types {1..9}; multi-packet single-NAL AUs NEVER aggregate |
| 4 | `audio on channel 1 reaches onAudioAu despite rtcpChannels 1 and 3` (RtspClientTest) | RED expected (channel-routing arm) | **RED** ✓as-calibrated | 48 frames written by pump, 48 packets reached onRtp callbacks, 0 AudioAus — ch1 dropped at RTCP gate BEFORE pt routing |
| 5 | `audio on the negotiated channel 2 reaches onAudioAu` (control, RtspClientTest) | GREEN sanity control | **RED — SURPRISE** | pairs=(0,1)/(2,3) correct, ~15k packets reached dp, 0 AudioAus; direct reflection call depacketizeAac(packet, from=12) returns dropped=2 zero-emits → the AU-header bit-loop rejects the lab sizelength=16/indexlength=3 headers-length=24 shape outright |
| 6 | `keepalive answer split across awaitKeepaliveAnswer handoff strands no media bytes` (diagnostic, RtspClientTest) | record actual | **BENIGN — no stranding observed** | keepaliveCycles≥3 engaged the awaitKeepaliveAnswer window (pumpQuietMs=300 forced the deadline path, advisory N1 honored); no false terminal; media kept flowing (≥5 AUs after split answers). Pump/handoff arm NOT named at this seam |
| 7 | `link publishes Streaming on a continuous lab-shape stream` (RtspCameraLinkTest) | GREEN regression pin | **GREEN** | LinkState.Streaming published within latch timeout; units codecId=78 |
| 8 | `coalesces multiple frames per socket read` (Task 1 pin) | GREEN | **GREEN** | one 8192-byte read carried ≥2 complete $-frames; read ≥3× largest single lab frame |
| 9–14 | Fuzz suite (Task 3): seeded-random splits ×3 passes, byte-at-a-time, mid-$ split, LEN_HI/LEN_LO + final-byte splits, CRLFCRLF straddle, current-marker-rule semantics pin | GREEN locks | **ALL GREEN** | Identical concatenated VideoAu/AudioAu payloads + identical DepacketizerStats across all split patterns vs whole-buffer baseline; semantics pin records today's contract (marker emits; marker-less run = 0 AUs, pendingResets≥4; same-ts SPS→PPS abandons, IDR emits [5]-only) |

## Observed counter signatures — per-arm localization summary

- **Aggregation arm (dp.feed → dispatchRtp → depacketizeH264):** CONFIRMED BROADER THAN CALIBRATED. Not only the marker-less starvation (pin #2 RED as planned): same-ts multi-NAL groups ALSO fail (pin #3 RED surprise). Isolation: packets-in climbing while AUs-out stay 0 or emit only the marker-bearing single NAL; pending replaced between appends (pendingResets++ with pendingOpen=true, equal ts, no overflow). STAP-A and FU-A aggregation paths work (13-01 suite green).
- **Channel-routing arm:** CONFIRMED (pin #4 RED as planned — ch1 swallowed at RTCP gate). PLUS a NEW second audio cause (pin #5 RED surprise): depacketizeAac never emits for sizelength=16/indexlength=3/headers-length=24 even on the CORRECT channel — device audio loss therefore has two independent defects; 13-08 must fix both (or 13-09's lab fix + a parser fix).
- **Pump/handoff arm (awaitKeepaliveAnswer private-ctrl discard):** NOT NAMED — split-answer diagnostic ran through the hazard path (deadline window engaged ≥3 cycles) with zero observable stranding: no false terminal, media flow uninterrupted. The code hazard remains theoretically reachable but did not manifest at this seam.
- **Device paradox resolution:** the exact lab pump emits SOME AUs on JVM (P + IDR-only), so a faithful lab-shape stream alone would have reached Streaming — the device showed videoOut=0 because the real capture path delivers intra-AU patterns (multi-NAL same-ts groups whose non-final NALs arrive before any marker) that today's abandon-on-every-start-NAL rule destroys entirely, plus every AU boundary assumption broken above. Elimination note: nothing else at the tested seams explains device videoOut=0 better than the aggregation arm.

## ROUTING RULE RESULT FOR 13-08 (stated verbatim per plan)

- Aggregation arm NAMED: NO_MARKER test RED ✓ AND (unexpectedly) lab-shape AU-boundaries pin ALSO RED → 13-08's fix must accumulate same-ts single-NAL packets into one AU (pre-IDR SPS/PPS attach to the FOLLOWING AU), i.e. close-on-marker OR close-on-ts-change with same-ts continuation — strictly wider than "close on ts change" alone.
- Channel-routing arm NAMED: audio-ch1 RED ✓ — per RESEARCH Q3#2 pre-decision, client keeps SETUP-authoritative channels; the ch1 quirk gets fixed at source in .rtsp-lab (13-09 Task 1). ADDITIONAL: AAC sl=16 header parsing defect found on the correct channel too — belongs to 13-08 scope (payload-parsing arm, not pre-named by the plan).
- Pump/handoff arm NOT NAMED: keepalive-split diagnostic benign; 13-08 may skip awaitKeepaliveAnswer forwarding hardening unless other evidence emerges (the fuzz suite already locks the framing invariants either way).

## Accomplishments
- GAP-1 reproduced deterministically on JVM as a calibrated matrix; every RED localized by listener-proxy counters + reflection state peeks WITHOUT touching production code
- FakeRtspServer now impersonates the lab device stream (continuous paced $-frame pump, starvation variant, mixed/split keepalive segments, half-frame writes)
- feed() chunk-boundary behavior locked by a seeded fuzz net (byte-at-a-time, adversarial mid-frame/mid-CRLFCRLF splits, stats invariance)
- Two surprises recorded faithfully (pins #3, #5) — they ARE the routing signal, widening 13-08's aggregation fix and adding an AAC-parser item

## Task Commits

1. **Task 1** — `4e57270` test(13-07): FakeRtspServer LAB_LIVE/LAB_NO_MARKER continuous pump + lab-faithful fixtures
2. **Task 2** — `45710f2` test(13-07): GAP-1 matrix - aggregation:RED(labshape too) labshape:partial-green audio-ch1:RED audio-ch2:RED keepalive-handoff:benign-no-stranding
3. **Task 3** — `2471b7a` test(13-07): fuzz chunk-boundary suite for RtpDepacketizer.feed + current marker-rule semantics pin

## Files Created/Modified
- `app/src/test/java/com/yicamalt/rtsp/FakeRtspServer.kt` — v0.2.0: LAB_LIVE/LAB_NO_MARKER scenarios, PumpMode writer thread (BATCHES/SPLIT_FRAMES/MIXED_SEGMENT/SPLIT_ANSWER, pumpQuietMs, keepaliveCycles), LAB_SDP, awaitPendingConnectionDrained seam
- `app/src/test/java/com/yicamalt/rtsp/RtpTestFixtures.kt` — v0.2.0: labAuGroups/labVideoFrames/labVideoPackets (per-AU shared ts, marker policy EXACT/NONE), aacHbrRaw (sl=16/il=3 24-bit header), keepaliveAnswer, LabMarkerMode enum
- `app/src/test/java/com/yicamalt/rtsp/RtspClientTest.kt` — v0.3.0: START_BLOCK_GAP1_MATRIX (6 tests + control), coalescing pin, labServer/awaitUntil helpers
- `app/src/test/java/com/yicamalt/rtsp/RtspCameraLinkTest.kt` — v0.2.0: link-publishes-Streaming lab-shape pin
- `app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt` — v0.2.0: START_BLOCK_FUZZ_CHUNK_BOUNDARY (6 tests: seeded fuzz ×3 passes, byte-at-a-time, three boundary-specific split tests, current marker-rule semantics pin)

## Decisions Made
- LAB_* as new FakeScenario values rather than flags — keeps existing scenario switch exhaustive and NORMAL one-shot behavior untouched
- SPLIT_ANSWER forces the awaitKeepaliveAnswer window via pumpQuietMs=300 + sessionTimeoutSec=1 (advisory N1: the private-ctrl drain path is otherwise unreachable while media flows continuously)
- Keepalive answers in LAB mode are embedded ONLY in pump segments (never inline responses) — faithful to the device race where the client's readResponse byte-loop races $-frames
- Pins #3/#5 recorded RED-as-observed instead of being relaxed to pass — surprises are the deliverable per plan ("If some planned RED turns out GREEN, record that faithfully"; symmetric here)

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug in test harness] FakeRtspServer pump double-wrapped $-frames**
- **Found during:** Task 2 (matrix runs showing 33936 'packets' for a 24-group cycle)
- **Issue:** labVideoFrames returns already-interleaved frames; nextVideoBatch wrapped them again → nested `$` frames desynced the framer
- **Fix:** pump uses the frames as-is; added labVideoPackets raw variant for direct callers
- **Files modified:** FakeRtspServer.kt, RtpTestFixtures.kt
- **Verification:** packet counters became sane (~520/cycle); committed in `45710f2`

**2. [Rule 1 - Bug in test fixture] aacHbrRaw 19-bit header misaligned**
- **Found during:** Task 2 (ch2 audio control unexpectedly RED)
- **Issue:** first builder encoded size<<3 left-aligned in 24 bits wrongly (decoded auSize=96 for 12)
- **Fix:** header bytes = (size<<3)|index MSB-first across 3 bytes after the 24-bit headers-length field
- **Files modified:** RtpTestFixtures.kt
- **Verification:** direct reflection probe confirmed bit layout matches depacketizeAac's bitAt reading; NOTE: even with the corrected encoding the ch2 control STILL drops — see Issue 3; committed in `45710f2`

**3. [Rule 5 - Verification finding, NOT auto-fixed by design] depacketizeAac rejects the lab sl=16 shape outright**
- **Found during:** Task 2 isolation probes (reflection call with a byte-perfect RFC 3640 header still dropped=2)
- **Issue:** production depacketizeAac's AU-header loop cannot consume a 24-bit headers-length with sizeLength=16/indexLength=3 — this is a PRODUCTION defect, out of TEST-ONLY scope
- **Fix:** none (scope gate) — pinned as RED test #5 with counter evidence; routed to 13-08 as the payload-parsing arm
- **Verification:** 13-07-SUMMARY matrix rows #4/#5; RtpDepacketizerTest fuzz suite locks current behavior until 13-08 changes it

**4. [Rule 2 - Environment trap] Gradle incremental served stale unit-test classes repeatedly**
- **Found during:** Tasks 1–3 (fixture edits invisible to fresh test runs)
- **Issue:** known trap from 13-02 PAUSE-HANDOFF — compileDebugUnitTestKotlin up-to-date with changed sources; also duplicate Kotlin function names silently kept compiling old bodies
- **Fix:** every acceptance run used --rerun-tasks; file-level greps verified sources before trusting results
- **Verification:** final full-suite --rerun-tasks 65/4 with the 4 = exactly the intended RED pins; no commit impact

---

**Total deviations:** 4 (3 test-side auto-fixes, 1 production defect escalated to 13-08 by scope gate)
**Impact on plan:** No scope creep — all fixes inside app/src/test/**. Production diff gate: `git diff --name-only HEAD~3..HEAD` outside app/src/test = EMPTY (verified).

## Issues Encountered
- The checker's B1 premise ("the exact lab shape EMITS today") held only for single-NAL-per-AU emissions (P, and IDR-after-abandon); multi-NAL same-ts groups do NOT aggregate — recorded as the #3 surprise rather than papered over. Extensive bytecode/reflection isolation was needed because the visible source guard (`isStart && pendingOpen`) under-explains the observed replace-with-reset transition; whatever the mechanism, the OBSERVED invariant (groups never accumulate) is what 13-08 must fix and the fuzz suite pins.
- Loopback socket flakiness: avoided by mirroring the documented retry-once pattern usage and parking the acceptor (awaitIdleAcceptor) before raw-probe connects; no BindException recurrences during final runs.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- 13-08 inputs complete: routing rule resolved above; RED pins #2/#3/#4/#5 flip to GREEN under the fix; pins #1/#6/#7/#8 + fuzz suite act as regression gates (must stay GREEN)
- 13-08 should additionally consider a permanent minimal failing case extracted from pin #3 as a golden fixture once the ts-grouping rule lands (re-pin in RtpDepacketizerTest START_BLOCK_FUZZ_CHUNK_BOUNDARY)
- 13-09: fix .rtsp-lab audio channel (send on negotiated ch2) AND remember the sl=16 parser defect — re-UAT DV-13-02 will fail audio even after the client ch1 quirk is worked around unless 13-08 fixes depacketizeAac
- Diagnostics note for 13-DEVICE-VERIFICATION §2.5 update lands with 13-09 per plan (doc-update ownership)

## Self-Check: PASSED
- All five modified files exist on disk; git log shows 3 task commits tagged 13-07
- Test-only scope proven: `git diff --name-only 8af6903..HEAD` contains only app/src/test/java/com/yicamalt/rtsp/*
- Six new matrix tests + six fuzz/boundary tests compile, run deterministically (two identical --rerun-tasks outcomes)
- GRACE MODULE_MAP/CHANGE_SUMMARY bumped in all touched test files; START_BLOCK_GAP1_MATRIX / START_BLOCK_FUZZ_CHUNK_BOUNDARY anchors added

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-06*
