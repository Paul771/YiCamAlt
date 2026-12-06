---
phase: 13-rtsp-a
plan: 08
subsystem: rtsp-depacketizer
tags: [rtsp, rtp, h264, aac-hbr, gap-closure, aggregation, channel-authority, jvm-tests]

requires:
  - phase: 13-rtsp-a (13-07)
    provides: calibrated RED/GREEN matrix naming the broken arms (aggregation WIDER, AAC sl=16 parser, ch1 routing), LAB pump fixtures, fuzz suite
  - phase: 13-rtsp-a (plans 13-01..13-05)
    provides: RtpDepacketizer + RtspClient + FakeRtspServer harness under test
provides:
  - GAP-1 production fix: AU closes on marker OR payload-ts change; same-ts packets accumulate into one AU with forward-attach of pre-IDR SPS/PPS
  - depacketizeAac byte-aligned RFC 3640 header iteration (sl=16/il=3 lab shape emits)
  - channel-authority re-pin of the audio-ch1 matrix row (SETUP channels authoritative per RESEARCH Q3#2)
  - fixture correction: aacHbrRaw left-aligns the 19-bit AU header into the 24-bit region
  - full rtsp package green (66/0) + live regression green (98/0) + full gate 1304 tests / 100 suites / APK
affects: 13-09 (device re-UAT DV-13-02, .rtsp-lab audio-channel fix, docs sync consumes the Evidence lines below)

tech-stack:
  added: []
  patterns:
    - "RED-pin inversion without assertion weakening: pins flipped GREEN by fixing production semantics; policy-pinned drops re-expressed as drop+count invariants instead of deleted"
    - "Test-side reflection seam (depacketizerForTest reads DepacketizerStats) to prove internal counters without production API growth"

key-files:
  created: []
  modified:
    - app/src/main/java/com/yicamalt/rtsp/RtpDepacketizer.kt
    - app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspClientTest.kt
    - app/src/test/java/com/yicamalt/rtsp/RtpTestFixtures.kt
    - app/src/test/java/com/yicamalt/rtsp/FakeRtspServer.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspCameraLinkTest.kt

key-decisions:
  - "Aggregation rule = close-on-marker OR close-on-ts-change with same-ts accumulation; abandon survives ONLY for same-ts FU-A restarts and incomplete chains crossing ts (fuChainOpen flag)"
  - "Audio loss had TWO causes (13-07 pins #4/#5): ch1 gate stays authoritative (no pt-first reorder); depacketizeAac rewritten to byte-aligned header walk — BOTH fixed"
  - "13-07 fixture discovery: aacHbrRaw encoded the 19-bit header RIGHT-aligned (size decoded 0 under any correct parser); corrected to left-aligned per RFC 3640 — pin #5's 'byte-perfect header' claim was itself wrong"
  - "Pump/handoff arm SKIPPED per 13-07 elimination evidence (SPLIT_ANSWER benign); awaitKeepaliveAnswer untouched"

patterns-established:
  - "Channel-authority scenario pair: quirky server (audioChannel=1 default) documents drop+count behavior; correct server (audioChannel=2) proves delivery — real-world quirk fixed at source in .rtsp-lab (13-09 Task 1)"

requirements-completed: [RTSP-02]

duration: ~3h 15m
completed: 2026-12-06
---

# Phase 13 Plan 8: GAP-1 Fix — Aggregation Rewrite + AAC Parser + Channel Policy Summary

**AU-boundary rule widened to marker-OR-ts-change close with same-ts accumulation (pre-IDR SPS/PPS attach forward), depacketizeAac rebuilt on byte-aligned RFC 3640 headers so the lab sl=16 shape emits, audio-ch1 pin re-expressed as a SETUP-channel-authority drop+count invariant — all four 13-07 RED pins inverted to GREEN, 66/66 rtsp + 98/98 live + 1304-test full gate green.**

## Performance

- **Duration:** ~3h 15m (started 2026-12-06T15:08 local, completed 2026-12-06T18:3x local)
- **Tasks:** 3 (+ 1 conditional sub-arm skipped on evidence)
- **Files modified:** 6 (1 main, 5 test)

## Task Completion Table

| Task | Status | Commit(s) |
|------|--------|-----------|
| Task 1: AU-close rule rewrite + AAC sl=16 parser fix (aggregation arm NAMED+WIDER) | DONE | `1a87b9c` (test RED re-pin) → `08851d4` (feat GREEN, incl. fixture left-align fix) |
| Task 2: Pump/handoff arm SKIPPED (13-07 elimination: benign) + channel-policy re-pin PRE-DECIDED | DONE | `fb17886` (test re-pin + FakeRtspServer anchors) |
| Task 3: Full gate + soak re-run + evidence staging | DONE | `ff443da` (soak evidence) + `be86553` (contract SCOPE wording delta) |
| Plan metadata (this SUMMARY + STATE/ROADMAP) | DONE | `1843e5a` / `23c8123` (SUMMARY) + `11e0a39` (STATE/ROADMAP) |

## Arms Applied / Skipped (per 13-07 evidence routing)

- **Aggregation arm — APPLIED, WIDER than plan calibration.** Same-ts multi-NAL single-NAL groups now ACCUMULATE into one AU (`isStart && pendingOpen && ts != pendingTs` → emit; equal ts → append). Abandon preserved exactly where the never-emit-truncated invariant demands it: fresh FU-A S over an open same-ts chain, and incomplete FU chain crossing a ts boundary (`fuChainOpen` flag cleared on E/abandon). Pins #2 (NO_MARKER starvation) and #3 ([SPS,PPS,IDR] group) flipped GREEN without touching their assertions.
- **Payload-parsing arm (AAC sl=16) — APPLIED.** `depacketizeAac` loop rewritten from bit-cursor-vs-headersBits bound (which rejected the first 19-bit header outright) to byte-aligned iteration over the declared headers region (`headerBytes = ceil((sizeLength+indexLength)/8)`). Pin #5 additionally required a FIXTURE correction (see Deviations #1).
- **Channel-routing arm — NO PRODUCTION CHANGE (policy pre-decided).** dispatchRtp keeps the rtcpChannels gate BEFORE pt routing (channel-authority invariant pinned by grep: gate block unchanged). The audio-ch1 matrix row re-pinned as drop+count (`rtcpDropped >= 1`, `audioAus == 0`, video emission uncorrupted); the correct-server counterpart (ch2) went GREEN via the parser fix. Real-world anomaly ownership rides 13-09 Task 1 (.rtsp-lab sends audio on negotiated channel).
- **Pump/handoff arm — SKIPPED with elimination evidence.** 13-07 pin #6 observed the awaitKeepaliveAnswer private-ctrl window engaged ≥3 cycles with zero stranding/false terminal; per plan minimum-scope rule the code hazard stays documented-but-unfixed. No GREEN pin demanded the change.

## Final Test Tallies (exact commands)

1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*" --rerun-tasks` → **BUILD SUCCESSFUL — 66 tests / 0 failures** (DigestAuth 7, SdpParser 7, RtpDepacketizer 15, RtspClient 14, RtspCameraLink 7, RtspLinkFactory 11, RtspPersistence 5). Previously-RED rows #2/#3/#4(re-pinned)/#5 all pass; fuzz suite + coalescing + keepalive diagnostics stay GREEN. Run twice (--rerun-tasks) with identical results (flake confidence).
2. `... :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*" --tests "com.yicamalt.live.*" --rerun-tasks` → **BUILD SUCCESSFUL** — live regression 98/0 (DefaultMediaSession 12, Supervisor 54, NetStateTracker 6, QualityController 18, ResumePolicy 8).
3. `... :app:testDebugUnitTest :app:assembleDebug --rerun-tasks` → **BUILD SUCCESSFUL — 100 suites, 1304 tests, 0 failures, 0 errors**; `app\build\outputs\apk\debug\app-debug.apk` produced. Soak start/close ×20 leaves zero rtsp-* threads (re-run post-fix, not rewritten).

## RED→GREEN Matrix Inversion (13-07 rows)

| # | 13-07 verdict | 13-08 result | Mechanism |
|---|---------------|--------------|-----------|
| 2 | RED (starvation) | **GREEN** | ts-change close emits each marker-less ts group |
| 3 | RED (surprise: no same-ts aggregation) | **GREEN** | same-ts accumulation, keyframe group emits [7,8,5] |
| 4 | RED (ch1 swallow) | **GREEN as re-pinned invariant** | channel authority: drop+count rtcpDropped, video uncorrupted (policy per RESEARCH Q3#2) |
| 5 | RED (surprise: sl=16 parser) | **GREEN** | byte-aligned header loop + fixture left-align correction |
| 1/6/7/8 + fuzz | GREEN pins | **stay GREEN** | regression gates unmodified |

## Files Created/Modified
- `app/src/main/java/com/yicamalt/rtsp/RtpDepacketizer.kt` — v0.2.0: boundary block rewrite (ts-close + fuChainOpen + abandon() helper), depacketizeAac byte-aligned rewrite, MODULE_CONTRACT SCOPE + CHANGE_SUMMARY bumped
- `app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt` — v0.3.0: START_BLOCK_FUZZ_CHUNK_BOUNDARY semantics pin re-pinned to new rule (incl. d3/d4 truncation-safety cases), new `aac-hbr sizelength 16 lab shape rebuilds adts frames` golden test
- `app/src/test/java/com/yicamalt/rtsp/RtspClientTest.kt` — v0.4.0: audio-ch1 row re-pinned to channel-authority drop+count (depaketizerForTest reflection seam), matrix comments updated
- `app/src/test/java/com/yicamalt/rtsp/RtpTestFixtures.kt` — v0.3.0: aacHbrRaw 19-bit header LEFT-aligned into the 24-bit region
- `app/src/test/java/com/yicamalt/rtsp/FakeRtspServer.kt` — v0.3.0: audioChannel knob documented as correct-vs-quirky scenario switch
- `app/src/test/java/com/yicamalt/rtsp/RtspCameraLinkTest.kt` — v0.3.0: soak re-run evidence anchor

## Decisions Made
- Same-ts start-NAL overlap is NO LONGER an abandon — only same-ts FU-A S-over-open-chain and incomplete-chain ts-crossing abandon (keeps pendingResets semantics meaningful: every counted reset is a genuinely lost AU).
- Marker-less tail AU stays un-emitted until its boundary (no synthetic flush) — matches the matrix pin expectations and avoids emitting possibly-incomplete units at stream end.
- Index field parsed-and-skipped (byte-aligned advance) rather than validated — indexdelta tracking out of scope, ADTS rebuild needs only auSize.

## Evidence lines for verification-plan.xml (handoff → 13-09 Task 4, verbatim-ready)

Insert into `V-M-RTSP-LINK` scenarios (extend scenario-3 text or add scenario-3b/3c), update scenario counts:

- `RtpDepacketizerTest (15): $-framing byte-at-a-time split tolerance, control bytes separated on CRLFCRLF, single-NAL / STAP-A / FU-A golden AUs, AAC-hbr -> complete ADTS rebuild (sl=13 AND lab sl=16/il=3 byte-aligned headers), RTCP drop counter, reset() mid-stream safety, 1 MiB pending cap counts pendingResets; GAP-1 ts-grouping rule pin: marker-less run emits per ts group, same-ts [SPS,PPS,IDR] accumulates to ONE AU [7,8,5], same-ts FU-A restart abandons (pendingResets++), incomplete chain crossing ts abandons — never emits truncated; seeded fuzz chunk-boundary suite locks feed() invariants across all split patterns`
- `RtspClientTest (14) against loopback FakeRtspServer: full handshake digest 401-replay with CSeq discipline, stale-nonce retry, keepalive-454 routed by CSeq terminates, silent-server re-send, bounded TEARDOWN, 64 KiB header cap, connectionAttempts == 1 after failure (never-retry); GAP-1 matrix over the real-socket LAB pump: lab-shape continuous stream produces >=5 Annex-B AUs, marker-less P-run emits (starvation closed), AU boundaries follow last-NAL-of-group marker rule ([7,8,5] keyframe group), audio on channel 1 counts rtcpDropped under SETUP-authoritative channels (correct-vs-quirky scenario pair, T-13-21), audio on negotiated channel 2 reaches onAudioAu in the lab sl=16 shape, keepalive split-answer handoff strands no media bytes`
- Counts line for gate-evidence: `2026-12-06 plan 13-08 full gate (:app:testDebugUnitTest :app:assembleDebug --rerun-tasks): 100 suites / 1304 tests / 0 failures; rtsp package 66 (DigestAuth 7, SdpParser 7, RtpDepacketizer 15, RtspClient 14, RtspCameraLink 7, RtspLinkFactory 11, RtspPersistence 5); live regression 98 unmodified; soak x20 zero leaked rtsp-* threads`

## development-plan.xml M-RTSP-LINK SCOPE delta (handoff → 13-09 Task 4)

Current `export-RtpDepacketizer PURPOSE` (line ~1841) says:
> `H.264 single-NAL/STAP-A(24)/FU-A(28) -> Annex-B VideoAu (marker OR new start-NAL ends an AU; abandon-on-new-S rule), AAC-hbr -> complete ADTS AudioAu`

Replace the parenthetical + AAC clause with (matches the code-level MODULE_CONTRACT bumped in commit `be86553`):
> `H.264 single-NAL/STAP-A(24)/FU-A(28) -> Annex-B VideoAu (AU closes on RTP marker OR payload-timestamp change; same-ts packets accumulate into one AU with forward-attach of pre-IDR SPS/PPS; abandon only for same-ts FU-A restarts and incomplete chains crossing ts — never emits truncated units), AAC-hbr byte-aligned AU-header iteration (any sizelength/indexlength incl. sizelength=16/indexlength=3) -> complete ADTS AudioAu`

Also worth syncing while in the file: `docs/knowledge-graph.xml` needs NO edge change (same exports); `13-DEVICE-VERIFICATION.md` §2.5 advisory notes (N1 keepalive windows, N2 VideoTrack.csd unused) + GAP-1 resolution note land with 13-09 doc-update ownership per 13-07 handoff.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug in test fixture] aacHbrRaw header value was right-aligned, not left-aligned**
- **Found during:** Task 1 GREEN run (pin #5 stayed RED after the correct production parser fix)
- **Issue:** 13-07's builder wrote `(size<<3)|index` into the LOW bits of the 24-bit region; RFC 3640 headers are MSB-left-aligned inside their slot, so even a perfect parser decoded auSize=0. The 13-07 "byte-perfect header" isolation claim was itself part of the defect.
- **Fix:** `hdrBits = ((auSize shl 3) or 0) shl (24 - 19)` — value left-aligned into the 24-bit region; two-header test encoding corrected identically
- **Files modified:** RtpTestFixtures.kt (v0.3.0), RtpDepacketizerTest.kt
- **Verification:** direct probe parses auSize=12 and emits AudioAu(19 bytes); pin #5 GREEN
- **Committed in:** `08851d4`

**2. [Rule 5 - Verification-driven pin adjustment] audio-ch1 matrix row asserted delivery that the PRE-DECIDED policy forbids**
- **Found during:** Task 2 (full-package run)
- **Issue:** the 13-07 pin asserted `audioAus > 0` despite rtcpChannels={1,3} — but the checker's W4 pre-decision (kept per orchestrator instruction) makes SETUP channels authoritative, i.e. ch1 MUST drop. The plan anticipated exactly this ("on the quirky shape it counts rtcpDropped without corrupting video emission").
- **Fix:** row renamed/re-pinned as the channel-authority invariant (drop+count via dp stats reflection seam, video uncorrupted); no production change, no pt-first reorder
- **Files modified:** RtspClientTest.kt (v0.4.0), FakeRtspServer.kt (v0.3.0 knob docs)
- **Verification:** 66/66 rtsp green; gate #4 (channel-authority grep) passes — rtcpChannels gate block unchanged in diff
- **Committed in:** `fb17886`, `e1d56bf`

**3. [Rule 2 - Environment trap] Gradle daemon served stale transformed classes during iterative debugging**
- **Found during:** Task 1 (production edits invisible to test runs; extensive bytecode forensics)
- **Issue:** known 13-02 stale-class trap aggravated by the ASM transform cache; some runs executed pre-edit bytecode
- **Fix:** daemon stop + purge of kotlin-classes/jar intermediates, then --rerun-tasks on EVERY acceptance run (final tallies above all ran forced-fresh)
- **Verification:** final three gated runs consistent (66/0, 98/0, 1304/0)
- **Committed in:** n/a (process hygiene)

---

**Total deviations:** 3 auto-fixed (1 fixture bug, 1 policy-consistent pin re-expression anticipated by the plan, 1 environment trap)
**Impact on plan:** No scope creep — diff confined to app/src/{main,test}/java/com/yicamalt/rtsp/** (grep gate verified empty outside). Production change smaller than worst-case calibration (RtspClient.kt untouched — pump/handoff arm eliminated by evidence).

## Issues Encountered
- The 13-07 SUMMARY claimed pin #5's header was "byte-perfect RFC 3640"; it was not (right-aligned). Isolation probes initially misdirected toward a phantom parser bug beyond the loop bound; resolved by probing the compiled class directly. Recorded faithfully because the same mistake could bite 13-09's device re-UAT if anyone re-derives payloads from the old fixture comment.
- Loopback socket BindException quirk: not re-investigated per instruction; existing retry-once pattern in RtspClient BLOCK_CONNECT absorbed everything.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness (13-09)
- JVM side of GAP-1 CLOSED: all four previously-RED rows green (one as the policy-correct invariant), fuzz + lab-shape + link pins green, full gate + APK green.
- 13-09 Task 1: fix `.rtsp-lab/rtsp_lab_server.py` to send audio on its negotiated channel (the client intentionally does NOT compensate — see channel-authority pin).
- 13-09 Task 4: consume BOTH doc deltas above (verification-plan.xml evidence lines + development-plan.xml M-RTSP-LINK SCOPE wording) plus the §2.5 advisory-notes update, then device re-UAT DV-13-02…10. Audio should now survive re-UAT: both loss causes (parser + lab channel) are addressed on their respective sides.
- Residual known limitation (documented, not blocking): a trailing marker-less AU at stream end emits only when the next ts boundary arrives — fine for live streams, irrelevant to the Streaming latch.

Plan metadata: `1843e5a` + `23c8123` (docs)

Plan metadata: `1843e5a` / `23c8123` / `46e2beb` (docs)

Plan metadata: `1843e5a` / `23c8123` / `46e2beb` / `c02a668` (docs, final)

## Self-Check: PASSED
- All six modified files exist on disk; every commit from b6dad44..HEAD is tagged 13-08 (test→feat→test→test→docs→metadata sequence); tree clean except untracked tmp-nettest/ (never committed, per instruction)
- Scope gate: `git diff --name-only b6dad44..HEAD` contains only app/src/{main,test}/java/com/yicamalt/rtsp/* (verified empty otherwise)
- Acceptance criteria re-ran: Task 1 (zero video REDs, golden suites green, fuzz double-run identical), Task 2 (full rtsp+live green, no pt-first reorder — gate block unchanged in diff), Task 3 (full gate + APK, counts recorded, evidence listed verbatim)
- GRACE anchors: VERSION + CHANGE_SUMMARY bumped in all touched files; START_BLOCK_H264_AGGREGATION / START_BLOCK_AAC_ADTS / START_BLOCK_GAP1_MATRIX / START_BLOCK_FUZZ_CHUNK_BOUNDARY pairs intact; tmp-nettest/ scratch never committed (git status clean except untracked tmp-nettest/)

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-06*
