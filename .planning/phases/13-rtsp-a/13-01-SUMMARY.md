---
phase: 13-rtsp-a
plan: 01
subsystem: rtsp-protocol-core
tags: [rtsp, digest-auth, rfc-7616, sdp, rtp, h264, aac-adts, kotlin-jvm]

# Dependency graph
requires:
  - phase: 02-stream-core
    provides: VideoUnit/AudioUnit/FrameInfo sink shapes (StreamTypes.kt), NalUtils START_CODE convention
  - phase: 13-rtsp-a (context)
    provides: locked decisions D-01…D-14, RESEARCH Q2/Q3 protocol edge-case tables
provides:
  - RtspError sealed hierarchy + RtspConfig (shared vocabulary for plans 13-02/13-03)
  - DigestAuth: RFC 7616 MD5/MD5-sess/SHA-256/-sess, qop=auth + qop-less, bestChallenge, stale shouldRetry, Basic fallback
  - SdpParser: SDP -> RtspMediaPlan (H.264 first-track policy, sprop->Annex-B csd, AAC-hbr fmtp, typed Unsupported/Failed)
  - RtpDepacketizer: $-framing reader, H.264 single/STAP-A/FU-A -> Annex-B VideoAu, AAC-hbr -> ADTS AudioAu, reset/cap counters
affects: 13-02 (RtspClient + RtspCameraLink consume these exact types), 13-03 (probe flow reuses DigestAuth+SdpParser)

# Tech tracking
tech-stack:
  added: [] # zero new dependencies — pure JDK MessageDigest/Base64 + Kotlin stdlib (T-13-SC accept)
  patterns:
    - android-free protocol modules under com.yicamalt.rtsp (JVM-testable port pattern extended to RTSP)
    - TDD RED(test)→GREEN(feat) commit pairs per feature
    - value-free toString/logs enforced by RedactionScanner-safe fixtures (SYNTH hosts, RFC public vectors)

key-files:
  created:
    - app/src/main/java/com/yicamalt/rtsp/RtspTypes.kt
    - app/src/main/java/com/yicamalt/rtsp/DigestAuth.kt
    - app/src/main/java/com/yicamalt/rtsp/SdpParser.kt
    - app/src/main/java/com/yicamalt/rtsp/RtpDepacketizer.kt
    - app/src/test/java/com/yicamalt/rtsp/DigestAuthTest.kt
    - app/src/test/java/com/yicamalt/rtsp/SdpParserTest.kt
    - app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt
  modified: []

key-decisions:
  - "Digest uri= uses the request URI in HA2 and the sent header (RESEARCH Q2#2 practical-camera convention); both forms exercised via fixed inputs"
  - "MP4A-LATM audio = explicit UnsupportedCodec refusal (v1 scope decision 2); PCMU/unknown audio = ignored (audio=null) so live keeps working silent"
  - "New FU-A start / STAP-A / start-NAL arriving before the previous AU's marker ABANDONS the pending AU (pendingResets++) instead of emitting a truncated unit"
  - "Pending FU-A buffer capped at 1 MiB (T-13-01); over-cap abandons the AU with counters, never grows"
  - "SdpParser is total: any unexpected shape degrades to Failed(Protocol(...)) via a catch-all guard (T-13-03)"

patterns-established:
  - "RFC-vector-driven digest tests: published RFC 7616 §3.9.1 values verified byte-exact (8ca523f5... MD5, 753927fa... SHA-256)"
  - "Byte-at-a-time feed() framing tests prove split-tolerance without sockets"
  - "Synthetic RTP builders (rtp()/interleaved()) as reusable test helpers for plan 13-02's FakeRtspServer"

requirements-completed: [RTSP-02]

# Metrics
duration: 1h 43m
completed: 2026-12-04
---

# Phase 13 Plan 01: RTSP Protocol Core Summary

**Pure-Kotlin RTSP protocol core — RFC 7616 digest auth, total SDP parser, and TCP-interleaved RTP depacketizer producing Annex-B H.264 AUs and ADTS AAC frames — 22 JVM tests green against published RFC vectors and hand-built golden fixtures, zero new dependencies.**

## Performance

- **Duration:** 1h 43m
- **Started:** 2026-12-04T18:10:43Z
- **Completed:** 2026-12-04T22:54:05Z (local end; suite last green at 19:53Z UTC run)
- **Tasks:** 3 (tracer + 2 auto, all tdd="true")
- **Files created:** 7 (4 runtime, 3 test)

## Accomplishments
- `RtspTypes.kt`: seven-variant sealed `RtspError` (Unreachable/Unauthorized/BadUrl/UnsupportedCodec/Protocol/SessionExpired/Timeout) with value-free toString everywhere + `RtspConfig` defaults — the error vocabulary plan 13-02 maps onto `LinkErrorKind`
- `DigestAuth.kt`: parseChallenge (quoted/bare tokens, multi-header bestChallenge preference SHA-256 > MD5, qop > none), buildAuthorization (MD5/MD5-sess/SHA-256/SHA-256-sess × qop=auth/qop-less), stale shouldRetry signal, basicAuthorization — verified against the published RFC 7616 §3.9.1 vectors AND the RFC 2617 legacy vector (both qop forms)
- `SdpParser.kt`: SDP → `RtspMediaPlan` with first-H264-video-track policy (decision 5), sprop-parameter-sets → start-coded csd, packetization-mode tolerant default, AAC-hbr config/SizeLength/IndexLength, typed refusal for H.265/MJPEG/MP4A-LATM, total Failed path for malformed input
- `RtpDepacketizer.kt`: `$`-framing state machine (arbitrary chunk splits, control bytes separated on CRLFCRLF), RTP header parse, H.264 single-NAL/STAP-A/FU-A → Annex-B `VideoAu` (00 00 00 01 start codes, keyframe via NAL type 5, abandon-on-new-S boundary rule), AAC-hbr → complete ADTS `AudioAu` (header regenerated from AudioSpecificConfig), RTCP drop counter, `reset()` reconnect safety, 1 MiB pending cap
- Sink contract validated at unit level: VideoAu/AudioAu shapes map 1:1 onto `VideoUnit(FrameInfo(codecId=78, flags bit0=key))` / complete-ADTS `AudioUnit` that FramePipeline/AudioPipeline already consume

## Task Commits

Each task was committed atomically (TDD RED → GREEN):

1. **Task 1: Contract types + DigestAuth** - `2e10f6d` (test: failing RFC-vector suite) → `39087f3` (feat: RtspTypes + DigestAuth)
2. **Task 2: SdpParser** - `bc7b42d` (test: golden-fixture suite) → `cc36eda` (feat: SdpParser)
3. **Task 3: RtpDepacketizer** - `95e8922` (test: framing/aggregation/ADTS suite) → `226d64b` (feat: RtpDepacketizer)

**Plan metadata:** this commit (docs: SUMMARY + STATE/ROADMAP)

## Files Created/Modified
- `app/src/main/java/com/yicamalt/rtsp/RtspTypes.kt` - RtspError sealed hierarchy + BadUrlReason + RtspConfig (ROLE: TYPES)
- `app/src/main/java/com/yicamalt/rtsp/DigestAuth.kt` - challenge parsing + digest/basic header builder (stateless object)
- `app/src/main/java/com/yicamalt/rtsp/SdpParser.kt` - SdpResult/RtspMediaPlan/VideoTrack/AudioTrack + total parser
- `app/src/main/java/com/yicamalt/rtsp/RtpDepacketizer.kt` - framer + H.264 AU aggregator + AAC→ADTS rebuilder + stats
- `app/src/test/java/com/yicamalt/rtsp/DigestAuthTest.kt` - 7 tests (RFC vectors, qop-less, stale, preference, Basic)
- `app/src/test/java/com/yicamalt/rtsp/SdpParserTest.kt` - 7 tests (canonical/no-sprop/mode0/multi-track/refusals/malformed/sizeLength)
- `app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt` - 8 tests (framing splits, single/STAP-A/FU-A, ADTS, RTCP, reset, cap)

## Decisions Made
- Digest `uri=` field = request URI (HA2 too), per RESEARCH Q2#2 note that cameras check request-URI; kept deterministic via injected cnonceHex/nc params so RtspClient (13-02) owns nonce bookkeeping and DigestAuth stays stateless/pure.
- MP4A-LATM refuses (UnsupportedCodec) rather than ignoring: D-05 probe must show a clear unsupported-codec reason; PCMU ignores (silent live).
- Absent packetization-mode treated as mode 1 (tolerant default documented in contract; most cameras omit it while sending STAP-A/FU-A).
- No Timber import in rtsp modules: a private no-op log sink keeps the package android-free and RedactionScanner-safe; real logging wires at the 13-02 integration seam.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Test fixture used FU header 0xE5 (S+E both set)**
- **Found during:** Task 3 (RtpDepacketizer golden tests)
- **Issue:** The planned "3-fragment FU-A" fixture marked the S fragment with E=1, making it a self-contained AU — the implementation correctly emitted it, contradicting the test intent.
- **Fix:** S fragments now use 0x85 (S only), middle 0x05, end 0x25; also corrected the M fragment in the oversized test (0x65→0x05).
- **Files modified:** app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt
- **Verification:** fu-a test asserts partial AU does not emit until E/marker; passes.
- **Committed in:** 226d64b (part of Task 3 GREEN)

**2. [Rule 1 - Bug] Oversized-cap fixture produced packets exceeding the 16-bit interleaved length field**
- **Found during:** Task 3 (oversized pending buffer test)
- **Issue:** 64 KiB payloads overflowed the BE u16 length in `$`-framing (65550 > 65535), corrupting the frame stream before the cap could trigger.
- **Fix:** Fragments reduced to 60 KiB (still crosses the 1 MiB cap after ~17 fragments within 20 fed).
- **Files modified:** app/src/test/java/com/yicamalt/rtsp/RtpDepacketizerTest.kt
- **Verification:** pendingResets ≥ 1 asserted; passes deterministically across --rerun.
- **Committed in:** 226d64b (part of Task 3 GREEN)

**3. [Rule 3 - Blocking] Gradle incremental compilation served stale main classes to the test JVM**
- **Found during:** Tasks 2–3 (repeated identical failure messages after correct fixes)
- **Issue:** `:app:testDebugUnitTest` ran against an outdated `runtime_app_classes_jar` snapshot; edits to main sources were not reflected in test behavior, masquerading as logic bugs.
- **Fix:** Diagnosed via direct java-classpath harnesses (`tmp-spike` project + javap disassembly), then confirmed with `--rerun-tasks`; every subsequent verification run used forced recompilation. Spike directory removed afterwards (never committed).
- **Files modified:** none (build-invocation practice only)
- **Verification:** final `--tests "com.yicamalt.rtsp.*"` BUILD SUCCESSFUL, timestamps fresh in test XMLs.
- **Committed in:** n/a (process note)

---

**Total deviations:** 3 auto-fixed (2 test-fixture bugs, 1 build-tooling workaround)
**Impact on plan:** No production-code scope change; all fixes strengthened test fidelity. No dependency additions (verification gate 2 confirms `app/build.gradle.kts` / `libs.versions.toml` untouched).

## Issues Encountered
- The plan's "username=Mufcues..." line for the RFC 7616 vector was garbled; resolved by fetching the RFC text and using its published example verbatim (realm http-auth@example.org, user Mufasa, password "Circle of Life", response 8ca523f5e9506fed4657c9700eebdbec MD5 / 753927fa... SHA-256), plus the RFC 2617 §3.5 vector (6629fae4... qop / 670fd8c2... qop-less) computed independently via jshell before writing assertions.
- Verification commands must be run through `tools/gradle.ps1` (daemon-handle hygiene); plain gradlew.bat risks harness hangs on this machine.

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 13-02 (RtspClient + RtspCameraLink) can consume these types directly: `RtpDepacketizer.feed()` is the socket-pump entry point, `SdpParser.parse()` the DESCRIBE handler, `DigestAuth.buildAuthorization()` the 401-replay builder; `RtspError` variants already enumerated for the LinkErrorKind mapping table (Q6).
- Full-suite regression gate met: `:app:testDebugUnitTest --tests "com.yicamalt.rtsp.*"` = 22 tests, 0 failures, deterministic across reruns.
- No blockers. Device-only validation (real camera digest quirks, MERCURY one-shot-auth case) deferred to Phase 13 UAT per RESEARCH Validation ideas.

## Verification Evidence
1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*"` → BUILD SUCCESSFUL (DigestAuthTest 7/7, SdpParserTest 7/7, RtpDepacketizerTest 8/8; rerun with --rerun also green)
2. `git diff --stat <base>..HEAD -- app/build.gradle.kts libs.versions.toml` → empty (no dependency additions)
3. Grep gate: `^import android` count = 0 in all four rtsp source files
4. GRACE markup: MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY blocks present in all 4 runtime files and all 3 test files

## Self-Check: PASSED

- All 7 key-files.created exist on disk; working tree clean after metadata commit `341e387`.
- `git log --grep="13-01"` returns 7 commits (3 test RED + 3 feat GREEN + 1 docs).
- Acceptance criteria re-verified post-hoc: RFC 7616 §3.9.1 exact-vector assertion present in DigestAuthTest; seven RtspError variants grep PASS; `^import android` = 0 across rtsp dir; SdpParser H264/MP4A-LATM/ignoredVideoTracks greps PASS; RtpDepacketizer 0x24 / `and 0xE0` / ADTS sync greps PASS; reset() mid-stream test asserts pending discarded as dropped.
- Plan-level verification: full suite BUILD SUCCESSFUL twice (`--tests "com.yicamalt.rtsp.*"`, then `--rerun`), zero failures; dependency diff gate empty.

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-04*
