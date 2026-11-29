---
phase: 08-zapis-live-strima-v-mp4
plan: 01
subsystem: media
tags: [mediamuxer, mp4-recording, handlerthread, nal-utils, avcc, annexb, drop-oldest-queue, rec-02]

# Dependency graph
requires:
  - phase: v1.0 live pipeline (Phases 2-4)
    provides: FramePipeline DecodableFrame emission (Annex-B access units + csd), AudioPipeline AacFrameSink
      (raw AAC AU + csd-0), VideoDecoder thread/teardown patterns (ensureThread, idempotent release, never-throw
      teardown), NalUtils framing helpers
provides:
  - Mp4Recorder engine: bounded drop-oldest queues (96/96), dedicated "media-recorder" worker, one shared
    arrival clock with per-file pts re-baseline, file-start discipline per D-01/D-02
  - MuxerSink seam + MediaMuxerSink production implementation (lazy MediaFormat/MediaMuxer, lazy start at first
    write, per-track monotonic guard, runCatching teardown)
  - RecordingVideoTap / RecordingAudioTap passive tees (audioSeenAtMs for the D-02 availability decision)
  - REC-02 lifecycle: split(reason, audioEnabled), identity self-split (reason=format-change), race-safe
    stop/release closing at most one file, stop-crash tolerance via RecorderStopResult.Closed(StopFailed)
  - NalUtils.toAvcc feeding fallback + single feedAvcc device-probe constant (plan 08-05 flips at most this)
affects: [08-02 RecordingStore, 08-03 RecordingCoordinator + LiveViewModel, 08-04 LiveViewScreen, 08-05 device verification]

# Actuals (#2632) — pairs with the plan's estimate (72000 raw_tokens, tasks 3) to calibrate future estimates.
actuals:
  tokens: 16000   # chars/4 over the realized diff (1394 added lines, ~63k chars)
  tasks: 3
  commits: 5

# Tech tracking
tech-stack:
  added: []   # zero new dependencies per STACK.md (platform MediaMuxer only)
  patterns:
    - RecorderPoster worker seam (android.os.HandlerThread confined to HandlerRecorderPoster; JVM tests inject
      a JDK-thread poster — "android classes only via seams")
    - one MuxerSink per FILE; the coordinator supplies the next file's sink with a follow-up start() after a
      split (a MediaMuxerSink owns exactly one descriptor)
    - pump discipline: video-only drain before the file opens (audio stays queued for the track decision),
      arrival-stamp-ordered interleaving once a file is open
    - copy-then-return tap hand-off with per-file pts re-baseline from one injectable clock

key-files:
  created:
    - app/src/main/java/com/yicamalt/media/Mp4Recorder.kt
    - app/src/main/java/com/yicamalt/media/RecordingTap.kt
    - app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt
  modified:
    - app/src/main/java/com/yicamalt/stream/NalUtils.kt (+toAvcc)
    - app/src/test/java/com/yicamalt/stream/NalUtilsTest.kt (+toAvcc round-trip vectors)
    - .planning/config.json (git.allow_default_branch_commits override)

key-decisions:
  - "One MuxerSink per file: after split / format-change the next file requires a fresh sink supplied by the
    coordinator via a follow-up start() call; frames arriving between files are counted dropped (a MediaMuxerSink
    owns exactly one MediaMuxer + descriptor per the plan's own MediaMuxerSink spec)."
  - "stop() leaves the recorder reusable for the next recording (D-02) and does NOT quit the worker; release()
    performs the VideoDecoder.release-shaped permanent teardown. Single long-lived worker + worker-confined file
    state is what makes concurrent stop/release close at most one file."
  - "RecorderPoster seam isolates android.os.HandlerThread/Handler into HandlerRecorderPoster so the JVM test
    suite stays pure (the plan's own 'android classes only via seams' test contract)."
  - "MediaMuxerSink starts the muxer lazily at the FIRST WRITE (no start() on the seam): the recorder opens all
    tracks before any write, so MediaMuxer's no-tracks-after-start rule is honored by construction."
  - "git.allow_default_branch_commits=true encoded in config.json as the #3819-sanctioned override for the
    orchestrator's sequential master execution (branching_strategy none; all v1.0 phases commit to master)."

patterns-established:
  - "RecordingTap tee shape: forward unconditionally first, then copy into the recorder while active; zero-cost
    off path is a volatile read (DefaultMediaSession key-frame tee + AudioSwitch precedents)"
  - "Value-free recorder log anchors [Media][recorder][BLOCK_RECORDER_*]: reasons, counts, booleans, mime names,
    sizes — never frame bytes, URI, path or camera name"
  - "Worker-confined mutable file state + @Volatile cross-thread flags, with the isolation contract named in the
    MODULE_CONTRACT THREADS section (Pitfall 9 addendum style)"

requirements-completed: [REC-02]

# Coverage metadata (#1602) — one entry per shipped deliverable.
coverage:
  - id: D1
    description: "End-to-end recording path: tap -> recorder -> muxer seam stamps every sample on ONE shared
      arrival clock, per-file baseline 0 with the true cross-track arrival offset preserved (video pts 0, audio
      pts = true gap), track-open ordering per D-01/D-02"
    requirement: REC-02
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#end to end tap to muxer seam stamps on one shared clock and re-baselines per file"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#file opens video only when no audio was queued and late audio is counted dropped"
        status: pass
    human_judgment: false
  - id: D2
    description: "Pitfall 1 mandatory invariant: the emitting thread never blocks with a full bounded queue and a
      blocked consumer; overflow increments the dropped counter (tap passivity, no decoder-reset regression)"
    requirement: REC-02
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#emitter never blocks when the queue is full and the consumer is blocked on a latch"
        status: pass
    human_judgment: false
  - id: D3
    description: "REC-02 one file per generation: split closes exactly once and the next file re-baselines on its
      first key frame; key-frame identity change self-splits with reason=format-change before the new format is
      written; concurrent stop+release closes at most one file without throwing; sink close failure surfaces as
      RecorderStopResult.Closed(StopFailed) instead of an exception"
    requirement: REC-02
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#split mid stream closes the file once and the next file re-baselines on its first key frame"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#identity change closes the file before the new format is written"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#concurrent stop and release close the open file exactly once"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#stop returns a failure result instead of throwing when the sink close fails"
        status: pass
    human_judgment: false
  - id: D4
    description: "Passive recording taps: forward unconditionally to the pipeline, feed the recorder only while
      active; RecordingAudioTap records audioSeenAtMs for the D-02 decision"
    requirement: REC-02
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt#taps forward unconditionally and feed the recorder only while active"
        status: pass
    human_judgment: false
  - id: D5
    description: "NalUtils.toAvcc feeding fallback: exact inverse of toAnnexB, same instance for already-AVCC or
      unknown input; round-trip identity for single-NAL, multi-NAL, H.265 and SYNTH_I264-shaped units"
    requirement: REC-02
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/stream/NalUtilsTest.kt#toAvcc rewrites Annex-B start codes into length prefixes and keeps already-AVCC as is"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/stream/NalUtilsTest.kt#toAvcc and toAnnexB round trip is identity for single, multi and synthetic units"
        status: pass
    human_judgment: false
  - id: D6
    description: "MediaMuxerSink production implementation (one MediaMuxer + ParcelFileDescriptor per instance,
      csd-0/csd-1 from the normalized Annex-B list, lazy start, monotonic guard, runCatching teardown) and the
      feedAvcc device-probe constant"
    requirement: REC-02
    verification:
      - kind: other
        ref: "tools/gradle.ps1 :app:testDebugUnitTest (compiles the class as part of compileDebugKotlin; full suite 1121/0)"
        status: pass
    human_judgment: true
    rationale: "Runtime behavior of MediaMuxer (Annex-B sample acceptance, stop-crash behavior on the Mi 9) is
      device-verified in plan 08-05 by plan design; this plan only proves compilation and the seam contract."
  - id: D7
    description: "Full JVM unit suite stays green with the recording engine added (regression guard for the
      FramePipeline/decoder invariants the tap rides on)"
    verification:
      - kind: unit
        ref: "tools/gradle.ps1 :app:testDebugUnitTest (1121 tests, 0 failures)"
        status: pass
    human_judgment: false

# Metrics
duration: 42min
completed: 2026-11-29
status: complete
---

# Phase 8 Plan 01: Recording Engine Summary

**Mp4Recorder + RecordingTap + MuxerSink/MediaMuxerSink + NalUtils.toAvcc: the REC-02 recording engine with one shared arrival clock, per-file re-baseline, never-blocking emitter and one-file-per-generation lifecycle, JVM-proven (8 recorder scenarios + round-trip vectors; full suite 1121/0).**

## Performance

- **Duration:** 42 min
- **Started:** 2026-11-29T08:34:37Z
- **Completed:** 2026-11-29T09:16:58Z
- **Tasks:** 3
- **Files modified:** 6 (5 source/test + 1 config)

## Accomplishments
- Recording engine complete: Mp4Recorder (bounded drop-oldest queues, dedicated "media-recorder" worker, injectable
  arrival clock, per-file pts re-baseline, D-01/D-02 audio-track discipline), MuxerSink seam + MediaMuxerSink
  production impl, RecordingVideoTap/RecordingAudioTap passive tees.
- REC-02 lifecycle proven: split(reason, audioEnabled), key-frame identity self-split (reason=format-change),
  race-safe stop/split/release closing at most one file, stop-crash tolerance surfacing StopFailed without throwing.
- NalUtils.toAvcc fallback (exact inverse of toAnnexB) behind the single feedAvcc device-probe constant; csd always
  normalized through toAnnexB before openVideoTrack.
- Pitfall 1 mandatory emitter-never-blocks test green (full queue + blocked consumer + dropped counter).
- GRACE markup on all new/modified files: MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY, per-function contracts, paired
  START_BLOCK_/END_BLOCK_ anchors, value-free log anchors [Media][recorder][BLOCK_RECORDER_*].

## Task Commits

Each task was committed atomically:

1. **Task 1: End-to-end recording path — tap → recorder → muxer seam, JVM-proven (tracer)** - `4dcdf78` (feat)
2. **Task 2: One file per generation — split semantics, failure tolerance, concurrency idempotence (REC-02)** - `546fda4` (feat)
3. **Task 3: NalUtils.toAvcc + recorder format switch (device-probe fallback per CONTEXT gap)** - `63f109e` (feat)

**Additional commits:** `319b269` (chore: branch-policy override for sequential master execution), `2520780`
(fix: MediaMuxerSink production impl, Rule 2 deviation below)

## Files Created/Modified
- `app/src/main/java/com/yicamalt/media/Mp4Recorder.kt` - recording engine: Mp4Recorder, MuxerSink, MediaMuxerSink,
  MuxerCloseResult, RecorderStopResult, RecorderStats, RecorderPoster + HandlerRecorderPoster
- `app/src/main/java/com/yicamalt/media/RecordingTap.kt` - RecordingVideoTap / RecordingAudioTap passive tees
- `app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt` - 8 scenarios incl. TestMuxerSink + TestPoster seams
- `app/src/main/java/com/yicamalt/stream/NalUtils.kt` - +toAvcc (START_CONTRACT, pure)
- `app/src/test/java/com/yicamalt/stream/NalUtilsTest.kt` - +toAvcc round-trip vectors
- `.planning/config.json` - git.allow_default_branch_commits override (see Deviations)

## Decisions Made
- One MuxerSink per file; after a split / format-change the coordinator supplies the next file's sink with a
  follow-up start() (frames between files are counted dropped). Consequence of the plan's own MediaMuxerSink spec
  (exactly one descriptor per instance); documented in the Mp4Recorder MODULE_CONTRACT for plan 08-03.
- stop() keeps the recorder reusable (thread persists); release() performs the VideoDecoder-shaped permanent
  teardown. Single long-lived worker + worker-confined file state is the concurrency-safety foundation.
- MediaMuxerSink starts the muxer lazily at the first write (the seam has no start(); the recorder's file-start
  discipline guarantees no track is opened after any write).
- Pump discipline: video-only drain before the file opens (audio frames stay queued for the track decision), then
  arrival-stamp-ordered interleaving so neither track starves the other.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Pump drained the audio entry before the file-start audio-track decision could see it**
- **Found during:** Task 1 (test verification)
- **Issue:** pump() polled both queues per iteration, so the first queued AAC frame left the queue before
  openFile()'s "audio frames already queued" peek ran — the audio track never opened for pre-key audio
  (test failures: audioOpens empty, audioSamples 0 in two scenarios).
- **Fix:** pump drains video-only until the file opens (audio stays queued), then interleaves entries by arrival
  stamp; deterministic tests use the blocked-worker pattern.
- **Files modified:** app/src/main/java/com/yicamalt/media/Mp4Recorder.kt, app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt
- **Verification:** Mp4RecorderTest green across 3 consecutive runs (1s up-to-date reruns after the first pass)
- **Committed in:** 4dcdf78 (Task 1 commit)

**2. [Rule 3 - Blocking] JVM tests could not run the production HandlerThread worker**
- **Found during:** Task 1 (implementation)
- **Issue:** android.os.HandlerThread/Handler cannot run under JVM unit tests; the plan's test contract requires
  "android classes only via seams" while the engine needs a dedicated worker thread.
- **Fix:** RecorderPoster seam with HandlerRecorderPoster as the production impl (VideoDecoder.ensureThread shape,
  "media-recorder" literal preserved); tests inject a JDK-thread TestPoster.
- **Files modified:** app/src/main/java/com/yicamalt/media/Mp4Recorder.kt, app/src/test/java/com/yicamalt/media/Mp4RecorderTest.kt
- **Verification:** full engine path exercised on the seam; acceptance grep "media-recorder" = 8 occurrences
- **Committed in:** 4dcdf78 (Task 1 commit)

**3. [Rule 2 - Missing Critical] MediaMuxerSink production implementation was missing from the Task 1 write**
- **Found during:** final acceptance-criteria sweep (after Task 3)
- **Issue:** the class from the plan's declared artifact list was omitted; the suites stayed green because JVM
  tests never load MediaMuxer — the gap was caught by the criterion check, not by a failing test.
- **Fix:** added MediaMuxerSink (lazy MediaMuxer at first track open, lazy start at first write, csd-0/csd-1 keys
  from the normalized Annex-B list, per-track monotonic guard, runCatching stop → release → descriptor close,
  idempotent never-throw close) with its contract and semantic blocks.
- **Files modified:** app/src/main/java/com/yicamalt/media/Mp4Recorder.kt
- **Verification:** compileDebugKotlin + both scoped suites green after the addition
- **Committed in:** 2520780

**4. [Process - Config] Branch-policy override for sequential master execution**
- **Found during:** Step 0 commit guard
- **Issue:** the #3819 guard marks master protected; the orchestrator explicitly dispatched sequential execution on
  the main working tree (project branching_strategy is "none"; all v1.0 phases commit to master).
- **Fix:** set git.allow_default_branch_commits=true in .planning/config.json — the guard's own sanctioned override
  mechanism, encoding the orchestrator's dispatch decision.
- **Files modified:** .planning/config.json
- **Verification:** git.base-branch --is-protected master now returns false; hooks ran on every commit
- **Committed in:** 319b269

---

**Total deviations:** 4 auto-fixed (1 bug, 1 blocking, 1 missing critical, 1 process/config).
**Impact on plan:** all fixes required for correctness or for the mandated execution mode; no scope creep. Two
interpretations (one-sink-per-file restart flow; stop() leaving the worker alive) are documented in the
MODULE_CONTRACT and are consumed by plan 08-03 as designed.

## Issues Encountered
- The plan-level estimate (72000 tokens) ran over ~4.5x conservatively: the realized diff is ~16k tokens. No
  actions needed — recorded in actuals for future calibration.
- None blocking. The flagged REC-02 concurrency edge has its authored JVM criterion (concurrent stop/release
  exactly-one-close) and remains flagged for the plan 08-05 device drills per the plan's own disposition.

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness
- Recording engine ready for RecordingCoordinator (plan 08-03) without further media-module changes: the
  coordinator supplies per-file sinks via start(), drives split() on resetEvents with the audio decision captured
  at split time, and reads RecordingTap.audioSeenAtMs for the D-02 availability decision.
- RecordingStore (plan 08-02) provides the descriptors that become MediaMuxerSink inputs (open → finalize/abort
  two-phase lifecycle per the PATTERNS structural inversion).
- Device-side truth (MediaMuxer Annex-B acceptance, HD↔SD split, VLC-after-kill, disk-full) stays with plan 08-05
  as planned; the feedAvcc constant is the single switch the probe may flip.

---
*Phase: 08-zapis-live-strima-v-mp4*
*Completed: 2026-11-29*

## Self-Check: PASSED

All 5 declared files exist on disk; all 5 plan commits are ancestors of HEAD; scoped JVM suites
(Mp4RecorderTest 8 scenarios, NalUtilsTest round-trip vectors) and the full suite (1121 tests,
0 failures) green; SUMMARY committed before narration per the sequential close-out order.
