---
phase: 13-rtsp-a
plan: 02
subsystem: rtsp-protocol-core
tags: [rtsp, rtsp-client, camera-link, digest-auth, rtp-interleaved, keepalive, q6-error-mapping, kotlin-jvm]

# Dependency graph
requires:
  - phase: 13-rtsp-a (plan 13-01)
    provides: RtspError/RtspConfig vocabulary, DigestAuth, SdpParser track types, RtpDepacketizer $-framing + AU shapes
  - phase: 02-stream-core
    provides: CameraLink port + LinkState/LinkError kinds, VideoUnit/AudioUnit/FrameInfo sink contract
  - phase: 03-live-session
    provides: LiveSessionSupervisor classify()/classifyClosed() — the consumer of the Q6 mapping
provides:
  - RtspClient: blocking RTSP dialog engine over one TCP socket (OPTIONS→DESCRIBE→SETUP×2→PLAY→interleaved pump→TEARDOWN), digest/basic 401-replay with CSeq discipline, keepalive ticker ≤timeout/2 with CSeq-routed 4xx/5xx termination, 64 KiB header cap, threadName seam
  - RtspCameraLink: CameraLink implementation emitting pipeline-shaped VideoUnit(codecId=78)/AudioUnit(codecId=138) units with constant useCount=0 and the full Q6 RtspError→LinkError/state mapping
  - FakeRtspServer: loopback scriptable RTSP server (digest challenge, stale nonce, keepalive-454, silent/drop scenarios, per-connection auth state) reusable by plans 13-03+ (probe tests)
affects: 13-03 (factory/probe consume RtspClient+RtspCameraLink), 13-04 (linkErrorMessage hints for PROTOCOL(404)), device UAT
requirements-completed: [RTSP-02]

# Tech tracking
tech-stack:
  added: [] # zero new dependencies — JDK sockets + kotlinx.coroutines.flow (already in app) only
  patterns:
    - keepalive answer routing by CSeq on the mixed control/media stream (handleControl router, Q3#8 no-inline-retry)
    - link owns the client rx thread name (single observable rtsp-<suffix>-rx thread; soak gate)
    - terminal-once terminate() helper mirroring TnpCameraLink failWith + LOW-8 deferred registry release

key-files:
  created:
    - app/src/main/java/com/yicamalt/rtsp/RtspCameraLink.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspCameraLinkTest.kt
  modified:
    - app/src/main/java/com/yicamalt/rtsp/RtspClient.kt
    - app/src/test/java/com/yicamalt/rtsp/FakeRtspServer.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspClientTest.kt

key-decisions:
  - "Keepalive answers arriving during normal media reads are routed through handleControl by CSeq (the awaitKeepaliveAnswer private drain alone starved when frames flowed); unmatched 4xx/5xx while a session is live also terminates"
  - "Quiet-window re-send: if a keepanswer never arrives and the deadline has fully elapsed, the pump re-sends liveness rather than silently idling (server silence eventually kills the session via its own timeout)"
  - "close() uses compareAndSet on stopping (idempotent even under concurrent callers)"
  - "RtspCameraLink composes RtspClient directly and passes its own thread name (threadName constructor seam) so exactly one rtsp-<deviceId suffix>-rx thread exists per session; TransportType.RTSP injected as constructor param defaulting to UNKNOWN until plan 13-03 adds the enum member (scope gate forbids touching P2pCredentials.kt here)"
  - "width/height = 0 on all RTSP units (decoder sizes come from csd; SPS dimension parsing was not cheap to reuse — documented deviation from 'parse opportunistically')"

patterns-established:
  - "Mixed-stream control routing by CSeq correlation instead of dedicated reader phases"
  - "Soak test asserts Thread.getAllStackTraces delta of rtsp-* names == empty after start/close ×20"

duration: ~40min (resume segment; plan total incl. paused segment ~3h)
completed: 2026-12-05
---

# Phase 13 Plan 02: RTSP Client + Camera Link Tracer Slice Summary

**Blocking RTSP dialog engine (digest replay, interleaved framing, CSeq-routed keepalive/454 termination, bounded TEARDOWN) plus the RtspCameraLink CameraLink implementation feeding Annex-B H.264/ADTS AAC units with constant useCount=0 into the unmodified live-pipeline sinks — 35 JVM tests green against a loopback FakeRtspServer, Q6 error mapping reproducing P2P supervisor semantics exactly.**

## Performance

- **Duration:** resume segment ~40 min (initial paused segment ≈2.5 h across 93b74ab/2eb8405)
- **Started:** 2026-12-04 (RED commit 93b74ab); resumed 2026-12-05T09:57Z
- **Completed:** 2026-12-05T10:25Z (UTC)
- **Tasks:** 2 (tracer + auto, both tdd="true")
- **Files:** 2 created, 3 modified

## Accomplishments
- Task 1 finished: keepalive-454 bug fixed by routing mixed-stream ASCII responses through `handleControl` with CSeq correlation (`pendingKeepaliveCseq`) → `noteKeepaliveAnswer`; quiet-window re-send added; `close()` hardened to `compareAndSet`; all `[RtspDiag]` diagnostics stripped (grep gate = 0 matches); RtspClientTest 7/7 green across `--rerun` ×2 and `--rerun-tasks`
- Task 2 delivered: `RtspCameraLink` implements the CameraLink port — Connecting→Connected(LinkMode.LAN, lan=true, connectMs)→Streaming on first video AU; complete Q6 mapping table (Unreachable→OFFLINE, Unauthorized→WRONG_PASSWORD(401), BadUrl→PROTOCOL(404), SessionExpired→Closed("timeout"), drop→REMOTE_CLOSED, Timeout→TIMEOUT, UnsupportedCodec→UNSUPPORTED_TRANSPORT(pt)) verified end-to-end against `classify()`/`classifyClosed()`
- Sink contract proven: VideoUnit(codecId=78, flags bit0=key, useCount=0, payload starts 00 00 00 01) and AudioUnit(codecId=138, encrypted=false, ADTS 0xFF sync) reach recording sinks unchanged; capabilities resolutionSwitch=false; talk/ioctrl/resolution refusals ride interface defaults (D-12)
- Never-retry invariant tested (zero extra server connections after Failed) and close()-boundedness/idempotency + TEARDOWN observation tested; start/close ×20 soak leaves zero `rtsp-` threads alive (T-13-04)
- Full suite: 35 tests green (DigestAuth 7, SdpParser 7, RtpDepacketizer 8, RtspClient 7, RtspCameraLink 6); `com.yicamalt.live.*` regression 98/98 green

## Task Commits

1. **Task 1 RED** - `93b74ab` test(13-02): FakeRtspServer + RtpTestFixtures + RtspClientTest (paused segment)
2. **Task 1 wip** - `2eb8405` wip(13-02): RtspClient ~90% (paused segment, kept in history)
3. **Task 1 GREEN** - `d8ebe7c` feat(13-02): handshake/digest/framing/keepalive/teardown + diagnostics strip
4. **Task 2** - `3d3daf7` feat(13-02): RtspCameraLink + Q6 mapping + 6-test suite (incl. soak ×20)

**Plan metadata:** this commit (docs: SUMMARY + STATE/ROADMAP)

## Files Created/Modified
- `app/src/main/java/com/yicamalt/rtsp/RtspClient.kt` - dialog engine; keepalive CSeq router + quiet-window re-send; threadName seam; rxThreadForTest() integration accessor
- `app/src/main/java/com/yicamalt/rtsp/RtspCameraLink.kt` - CameraLink impl: Q6 mapError table, constant generation, bounded close join, onClosed release hook (13-03 factory seam)
- `app/src/test/java/com/yicamalt/rtsp/FakeRtspServer.kt` - HEVC_SDP fixture, awaitIdleAcceptor(); diagnostics removed
- `app/src/test/java/com/yicamalt/rtsp/RtspClientTest.kt` - probes removed, trace assertions cleaned
- `app/src/test/java/com/yicamalt/rtsp/RtspCameraLinkTest.kt` - 6 behavior tests (happy path, Q6 table vs classify, never-retry, close semantics, soak ×20, capabilities refusals)

## Decisions Made
- Keepalive-answer routing by CSeq (see frontmatter key-decisions) — the previous design drained answers only inside `awaitKeepaliveAnswer`, which lost them whenever media bytes arrived first.
- Unmatched 4xx/5xx async responses while the session is live terminate too (Q3#8 conservative reading).
- RtspCameraLink takes `transportType` as a constructor parameter (default `TransportType.UNKNOWN`) because adding the RTSP enum member belongs to plan 13-03's write scope; the Q6 contract row `LinkInfo(RTSP,…)` is satisfied the moment 13-03 passes `TransportType.RTSP`.
- width/height 0 on emitted units (documented in MODULE_CONTRACT; decoder configures from csd).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Keepalive 454 answer never reached noteKeepaliveAnswer (the paused red test)**
- **Found during:** Task 1 (resumed)
- **Issue:** The keepalive response was consumed by the normal pump read and merged into the depacketizer control buffer, whose callback only special-cased async 454 without CSeq correlation — the scripted 454 answer to our GET_PARAMETER was silently dropped, and the quiet-window drain never saw it.
- **Fix:** `handleControl` now parses CSeq from complete ASCII responses; a match with `pendingKeepaliveCseq` routes to `noteKeepaliveAnswer(status)`; unmatched 4xx/5xx while live also terminate. `awaitKeepaliveAnswer` drains reuse the same router. Added quiet-window re-send on deadline expiry without an answer.
- **Files modified:** app/src/main/java/com/yicamalt/rtsp/RtspClient.kt
- **Verification:** test 4 green; whole RtspClientTest green ×2 `--rerun` + `--rerun-tasks`
- **Committed in:** d8ebe7c

**2. [Rule 2 - Missing Critical] close() race could double-run teardown**
- **Found during:** Task 1 cleanup
- **Issue:** `if (stopping.get()) return; stopping.set(true)` — two concurrent close() callers could both proceed past the guard.
- **Fix:** `stopping.compareAndSet(false, true)`.
- **Files modified:** app/src/main/java/com/yicamalt/rtsp/RtspClient.kt
- **Verification:** test 5 double-close still green; suite reruns green
- **Committed in:** d8ebe7c

**3. [Rule 4-lite - Scope adaptation] TransportType.RTSP not added in this plan**
- **Found during:** Task 2
- **Issue:** The plan text says LinkInfo carries TransportType.RTSP, but the enum lives in `camera/P2pCredentials.kt`, outside this plan's files_modified and the grep scope gate ("touches nothing outside app/src/{main,test}/java/com/yicamalt/rtsp/"). RESEARCH assigns the enum addition to the factory/dispatch work (plan 13-03).
- **Fix:** `transportType` constructor parameter (default UNKNOWN) so 13-03 passes TransportType.RTSP when it adds the member; every other Q6 field (LAN mode, lan=true, connectMs) is exact.
- **Files modified:** app/src/main/java/com/yicamalt/rtsp/RtspCameraLink.kt
- **Verification:** happy-path test asserts mode==LAN && lan==true; scope gate clean
- **Committed in:** 3d3daf7

---

**Total deviations:** 3 (2 bugs auto-fixed, 1 scope-constrained adaptation)
**Impact on plan:** No dependency additions (diff gate empty). Fix 1 was the paused blocker; fix 2 hardens the close path the soak depends on; adaptation 3 keeps the plan-level grep scope gate intact — 13-03 completes the transport token.

## Issues Encountered
- Gradle incremental served stale results once mid-session; every final verification used `--rerun`/`--rerun-tasks` (known trap from PAUSE-HANDOFF, not re-investigated).
- Windows confined-JVM first-connect BindException quirk: kept the single silent same-target retry documented at BLOCK_CONNECT (test 6 asserts one connection ATTEMPT; FakeRtspServer records no extra accept).

## Verification Evidence
1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*"` → BUILD SUCCESSFUL, 35 tests / 0 failures; twice with `--rerun`, once with `--rerun-tasks` (full recompilation) — identical results
2. Regression `--tests "com.yicamalt.live.*"` → 98 tests / 0 failures (DefaultMediaSession 12, Supervisor 54, NetStateTracker 6, QualityController 18, ResumePolicy 8)
3. Grep gates: `RtspDiag` = 0 matches in app/src; `^import android` = 0 in all rtsp main files; `git diff --name-only 93b74ab^..HEAD` touches only `app/src/{main,test}/java/com/yicamalt/rtsp/` (+ the deliberate pause-handoff doc commit); `expectGeneration|requestResolution(` = 0 in RtspCameraLink.kt; `useCount = USE_COUNT_RTSP` (=0) present; `Closed("timeout")`, `LinkErrorKind.WRONG_PASSWORD`, `LinkErrorKind.UNSUPPORTED_TRANSPORT`, `rtsp-` thread prefix present; `Thread.sleep` absent around connect in RtspClient
4. Dependency gate: `git diff 87d9dd9..HEAD -- app/build.gradle.kts libs.versions.toml gradle` empty
5. GRACE markup: MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY + START_BLOCK_ anchors in both new files; contracts declare threads, never-retry, close ≤2s bound

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 13-03 (persistence + factory + probe) consumes: `RtspClient` directly for the D-05 probe (startAsync→onSdp/onTerminal, then close), `RtspCameraLink(host,port,path,user,pass,onClosed=registryRelease, transportType=TransportType.RTSP)` in the factory; FakeRtspServer scenarios (incl. HEVC_SDP refusal) extend to probe tests.
- Device-UAT notes: real-camera digest quirks (MERCURY one-shot, lying Public) remain covered by design decisions; TCP-only policy stands.
- `tmp-nettest/` left untracked as-is (pause-handoff said removable at executor's judgment; the JDK socket probes inside informed the BindException workaround, keeping them costs nothing and they were never committed).

## Self-Check: PASSED

- Both key-files.created exist on disk; working tree clean except untracked tmp-nettest/.
- `git log --grep="13-02"` returns 6 commits (test RED + wip + 2 feat + this docs; the pause-handoff docs commit also mentions the plan).
- Acceptance criteria re-verified post-hoc (gates above); plan-level `<verification>` items 1–3 all pass.

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-05*
