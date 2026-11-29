---
phase: 08-zapis-live-strima-v-mp4
plan: 03
subsystem: media
tags: [recording-coordinator, live-session, media-store, rec-01, rec-02, d-02, d-03, d-04, d-05, jvm-tests, mockk]

# Dependency graph
requires:
  - phase: 08-01 recording engine
    provides: Mp4Recorder start(onVideoFrame/onAudioFrame/split/stop/stats) + MuxerSink seam
      (a fresh sink per file via a follow-up start() after a split), RecordingVideoTap /
      RecordingAudioTap with audioSeenAtMs (D-02)
  - phase: 08-02 recording store
    provides: two-phase RecordingStore open()/finalize()/abort() + RecordingTarget.descriptor
      (the MediaMuxerSink input), RecordingSpec.needsPreFlight (D-05), Opened/PermissionDenied/
      StoreFailed outcomes (NotReady stays VM/coordinator-owned)
provides:
  - RecordingCoordinator: session-scoped lifecycle port over the supervisor (RecordingState StateFlow:
    Idle/Recording/Saving/Failed + RecordingErrorKind NOT_READY/DISK/STORE/MUXER/INTERNAL),
    bindSignals(resetEvents, supervisorState), start / stop(userRequested) / stopAndAwait / close
  - REC-02 split path: resetEvents -> recorder.split("decoder-reset") + stats-completion poll
    (finalize on confirmed close, abort on StopFailed or on a no-file timeout) + fresh-target re-arm
    with a re-evaluated audio decision (one file per generation)
  - D-03 auto-stop trigger set (Waiting/Exhausted/AuthFailed/Kicked/Fatal/Stopped) + closeScreen
    close() with a finalize that survives the per-open scope cancellation (worker scope + Mutex gate)
  - D-04 saved outcome: onSaved(Uri) fires from EVERY finalize success including auto-stops; a
    FinalizeFailed never aborts the row (bytes stay on disk); NotOpen/StopFailed routes abort
  - Wired LiveViewModel: REC_* texts, LiveEvent.RecordingSaved(text, uri), LiveViewUi
    recActive/recSeconds on the 1 s TICK loop, session-side tap decorators at the
    DefaultMediaSession call site, LiveEnvironment recorder()/videoTap()/audioTap()/freeBytes()
affects: [08-04 LiveViewScreen, 08-05 device verification]

# Actuals (#2632) — pairs with the plan's estimate (62000 raw_tokens, tasks 2) to calibrate future estimates.
actuals:
  tokens: 11000   # chars/4 over the realized diff (893 added + 27 deleted lines, ~44k chars)
  tasks: 2
  commits: 2      # MEASURED: git rev-list --count 4b49217..2096992
plan_head_before: 4b49217ff69d648cec3e31d379450d7bfbfbb7c7
plan_head_after: 20969920a91827dc4a64c53df938015f53b9e167

# Tech tracking
tech-stack:
  added: []   # zero new dependencies (MockK was already on the test classpath)
  patterns:
    - port-over-supervisor session-scoped coordinator (SupervisorArchivePort analog) with the
      state machine on the coordinator, not the store (ARCHITECTURE Pattern 2)
    - coordinator-owned non-cancelled worker scope (SupervisorJob + io) + Mutex single-flight
      gate for begin/teardown orchestration — finalize survives closeScreen's scope cancel
      (supervisor closer precedent)
    - per-file audio decision = audioSeenAtMs != null (D-01/D-02: known-true once a frame was
      seen; the recorder opens the audio track only from frames queued at the video-track
      opening, so a stale timestamp is harmless)
    - split-completion detection via RecorderStats deltas (filesClosed/filesFailed) with a
      bounded poll; abort-on-timeout removes a never-opened pending row

key-files:
  created:
    - app/src/main/java/com/yicamalt/live/RecordingCoordinator.kt
  modified:
    - app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt
    - app/src/test/java/com/yicamalt/live/LiveFakes.kt
    - app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt (one-branch compile fix, see Deviations)

key-decisions:
  - "D-02 audio decision = audioTap.audioSeenAtMs != null (known-true once an AAC frame exists in the
    stream). The plan's 'within AUDIO_PROBE_MS of now' phrasing would have disabled audio for any
    recording started >6 s after the first frame and contradicted D-01/D-02's own 'next recording
    already has sound' rule; the parenthetical itself glosses 'audio availability effectively known-true'."
  - "D-03 auto-stop trigger set is the plan's enumerated states (Waiting/Exhausted/AuthFailed/Kicked/
    Fatal/Stopped): Waiting is included per the plan's explicit parenthetical (its reconnect anyway
    starts a new pipeline generation, so one file per generation closes at the first link failure);
    Connecting/NoNetwork/Idle are never triggers."
  - "Split completion has no result value in the engine (REC-02 contract), so the coordinator detects
    it via RecorderStats deltas (filesClosed + filesFailed over a bounded 1 s poll), routes
    FinalizeFailed as a kept row (bytes on disk, D-04) and takes a timeout as 'no file was open for
    this generation' -> abort removes the empty pending row."
  - "RecordingStore stays constructor-injected (like SnapshotStore); the plan's fixed coordinator
    constructor is honored and the saved outcome is exposed as the plan-approved callback form
    onSaved(Uri) so D-04 auto-stop events also carry the D-08 intent after closeScreen."

patterns-established:
  - "Busy-condition on the coordinator gate is target != null (or Saving): the state stays Recording
    between files by design, which is exactly when the REC-02 re-arm must be allowed to open."
  - "Recording fakes for final engine classes: MockK-backed Mp4Recorder wrapper (FakeMp4Recorder)
    records start/split/stop and exposes an activatable active flag; FakeRecordingStore counts
    open/finalize/abort with a fake target whose uri prints FAKE_REC_URI for the redaction scan."

requirements-completed: [REC-01, REC-02]  # copied from the plan frontmatter verbatim; REQUIREMENTS.md
# checkboxes stay unmarked — REC-01/REC-02 are shared with sibling plans 08-04/08-05 (shared-ID gate).

# Coverage metadata (#1602) — one entry per shipped deliverable.
coverage:
  - id: D1
    description: "RecordingCoordinator exists as a session-scoped port over the supervisor with
      RecordingState/RecordingErrorKind on a StateFlow and ordered idempotent teardown
      (recorder.stop -> finalize on closed / abort on StopFailed|NotOpen -> Idle or Failed),
      surviving closeScreen's scope cancellation"
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#toggleRecording stops and saves with the saved event"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#closeScreen auto stops and finalizes the recording"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#session death after retries auto stops and saves"
        status: pass
    human_judgment: false
  - id: D2
    description: "D-02 per-file audio decision: the file records instantly (never waits, never restarts
      the muxer); video-only while no AAC frame was seen, and a re-armed file after a split carries
      audio once a frame was seen"
    requirement: REC-01
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#toggleRecording starts recording with the per file audio decision"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#recording carries audio only after an aac frame was seen"
        status: pass
    human_judgment: false
  - id: D3
    description: "D-03 recording lives with the live session: auto-stop triggers are exactly the
      plan's supervisor-state set + close(); fullscreen/backgrounding add no coordinator stop hooks"
    requirement: REC-01
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#closeScreen auto stops and finalizes the recording"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#session death after retries auto stops and saves"
        status: pass
    human_judgment: false
  - id: D4
    description: "D-05 disk pre-flight before store.open(): below MIN_FREE_BYTES the start refuses
      with REC_STORAGE and never opens a MediaStore row"
    requirement: REC-01
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#disk pre-flight failure refuses start with the storage toast"
        status: pass
    human_judgment: false
  - id: D5
    description: "REC-02 decoder resetEvents -> recorder.split(\"decoder-reset\") with the audio decision
      re-evaluated for the next file, and a fresh store target re-armed for the next generation"
    requirement: REC-02
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#decoder reset splits the file and re arms the next one"
        status: pass
    human_judgment: false
  - id: D6
    description: "VM wiring surface: toggleRecording with the rendering guard (REC_NOT_READY),
      LiveEvent.RecordingSaved(REC_SAVED, uri), REC_* texts, LiveViewUi.recActive/recSeconds, and
      the redaction rule (no log line carries the saved uri; T-8-06)"
    requirement: REC-01
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#toggleRecording without rendering shows not ready and never opens storage"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt#recording logs never carry the saved uri"
        status: pass
      - kind: other
        ref: "tools/gradle.ps1 :app:testDebugUnitTest --tests com.yicamalt.ui.live.LiveViewModelTest (44 tests, 0 failures)"
        status: pass
    human_judgment: false
  - id: D7
    description: "Full JVM unit suite stays green with the coordinator + VM wiring added"
    verification:
      - kind: unit
        ref: "tools/gradle.ps1 :app:testDebugUnitTest (1136 tests, 0 failures/errors; baseline 1127 + 9 recording cases)"
        status: pass
    human_judgment: false
  - id: D8
    description: "Runtime behavior of the wired pipeline on a device: MediaStore pending->finalize
      visibility, muxer stop behavior of a split/HD<->SD switch, the on-device end-to-end
      (REC button -> file -> player, D-08 chip)"
    requirement: REC-02
    verification: []
    human_judgment: true
    rationale: "Device verification is plan 08-05 by plan design (the plan's own flagged_assumptions);
      this plan proves the app-layer orchestration JVM-side and the compilation of the wired app."

# Metrics
duration: 16 min
completed: 2026-11-29
status: complete
---

# Phase 8 Plan 03: Recording Coordinator + ViewModel Wiring Summary

**RecordingCoordinator session-scoped port (state machine, D-02..D-05 orchestration, REC-02 split + re-arm, D-04 save-anywhere teardown) + LiveViewModel wiring (toggle with rendering guard, recActive/recSeconds, RecordingSaved event, per-open tap decorators) — JVM-proven with 9 recording cases; full suite 1136/0.**

## Performance

- **Duration:** 16 min
- **Started:** 2026-11-29T13:56:27Z
- **Completed:** 2026-11-29T14:12:21Z
- **Tasks:** 2
- **Files modified:** 5 (1 created, 4 modified)

## Accomplishments
- RecordingCoordinator (M-LIVE-RECORD, registered in plan 08-05): sealed RecordingState
  (Idle/Recording/Saving/Failed) + RecordingErrorKind (NOT_READY/DISK/STORE/MUXER/INTERNAL) on a
  StateFlow; bindSignals wires REC-02 resetEvents splits and the D-03 supervisor auto-stop set;
  start/stop/stopAndAwait/close with ordered idempotent teardown routed through finalize vs abort
  (D-04: a recorded file is never lost; a never-filed pending row is removed; a FinalizeFailed keeps
  the row).
- Orchestration survives the per-open scope cancellation (worker scope on io + Mutex gate, the
  supervisor closer precedent) so the screen-left finalization always completes; every orchestration
  body is wrapped, so no exception crosses the coordinator boundary.
- LiveViewModel wiring at full plan fidelity: RecordingStore constructor-injected; LiveEnvironment
  recorder()/videoTap()/audioTap()/freeBytes() (D-05 probe, fail-closed); per-open tap decorators
  injected at the DefaultMediaSession call site (video tap inner = decoder output, audio tap inner =
  AudioSwitch; pipeline/session untouched); toggleRecording with the saveSnapshot rendering guard;
  REC_* texts; RecordingSaved event with the UI-only uri (never logged); recActive/recSeconds on the
  existing 1 s TICK loop; closeScreen closes the coordinator before sup.stop (D-03); onStop touches
  nothing (D-03).
- GRACE markup complete on the new file (MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY, 4 paired
  START_BLOCK_/END_BLOCK_ anchors, function contracts, value-free [LiveView][record][BLOCK_REC_*]
  anchors) and on all three modified files (CHANGE_SUMMARY entries, MODULE_MAP extensions).

## Task Commits

Each task was committed atomically:

1. **Task 1: RecordingCoordinator — session-scoped lifecycle port (tracer)** - `ec7fa31` (feat)
2. **Task 2: LiveViewModel wiring — toggle, UI state, saved event, per-open lifecycle** - `2096992` (feat)

**Plan metadata:** committed after this summary (docs commit).

## Files Created/Modified
- `app/src/main/java/com/yicamalt/live/RecordingCoordinator.kt` - RecordingState / RecordingErrorKind /
  RecordingCoordinator (bindSignals, start, stop, stopAndAwait, close)
- `app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt` - RecordingStore ctor param, LiveEnvironment
  recording factories, LiveEvent.RecordingSaved, REC_* texts, LiveViewUi.recActive/recSeconds,
  toggleRecording, onRecordingState, per-open coordinator creation in open(), closeScreen close-before-stop
- `app/src/test/java/com/yicamalt/live/LiveFakes.kt` - FakeRecordingStore, FakeMp4Recorder (MockK-backed),
  FAKE_REC_URI redaction literal
- `app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt` - 9 recording cases
  (START_BLOCK_RECORDING_TESTS), FakeLiveEnvironment recording factory overrides, tearDown scan extended
  with FAKE_REC_URI
- `app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt` - one-branch exhaustive-when compile fix
  for the new RecordingSaved event (UI wiring stays plan 08-04)

## Decisions Made
- D-02 audio decision implemented as `audioTap.audioSeenAtMs != null` (known-true once a frame was seen).
  Rationale: the literal "within AUDIO_PROBE_MS of now" reading would disable audio for every recording
  started more than ~6 s after the first AAC frame — contradicting D-01 (write audio when AAC frames are
  available) and D-02's own "the next recording already has sound" rule; the plan's parenthetical glosses
  the same rule as "audio availability effectively known-true". The probe-window semantics still govern
  the pre-first-frame unknown period, which the null rule covers.
- D-03 trigger set = the plan's enumerated states (Waiting/Exhausted/AuthFailed/Kicked/Fatal/Stopped):
  Waiting included per the plan's explicit parenthetical. On a transient failure the file closes
  immediately (its generation is over — a reconnect runs a new pipeline generation anyway) and the user
  re-presses REC; the file is saved with the D-04 auto-stop event.
- Split completion (which the engine reports without a result value) is detected via RecorderStats deltas
  (filesClosed + filesFailed) with a bounded 1 s poll: finalize on a confirmed close, abort on StopFailed,
  and a timeout treated as "no file was open for this generation" -> abort removes the empty pending row.
- The coordinator's busy-condition is `target != null || Saving` (not the state): the state stays
  Recording between files by design, which is exactly when the REC-02 re-arm must be allowed to open
  (found by the test suite, see Deviations).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 3 - Blocking] LiveViewScreen exhaustive when no longer compiled**
- **Found during:** Task 2 (scoped suite verification)
- **Issue:** LiveViewScreen.kt's event collector switches exhaustively over LiveEvent; the new
  LiveEvent.RecordingSaved variant made compilation fail (`add necessary 'is RecordingSaved' branch`),
  blocking the plan's verify command (the screen file belongs to plan 08-04).
- **Fix:** added the `is LiveEvent.RecordingSaved -> Unit` branch with a comment pointing at plan 08-04
  (D-08 toast + open intent wiring); no UI behavior changed in this plan.
- **Files modified:** app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt
- **Verification:** :app:compileDebugKotlin green afterwards; full suite green.
- **Committed in:** 2096992 (Task 2 commit)

**2. [Rule 1 - Bug] beginFile's busy guard blocked the REC-02 re-arm**
- **Found during:** Task 2 (test verification: 'decoder reset splits and re arms' / 'audio only after an
  aac frame was seen' failed)
- **Issue:** the guard refused beginFile while the state was Recording — but the state is session-level
  and stays Recording between files, so the re-arm never opened the next generation's target
  (store.openCalls stayed 1).
- **Fix:** busy condition moved to `target != null (or Saving)`: an open target or an in-progress
  teardown blocks a second begin; the target-null window after a split is exactly the re-arm window.
- **Files modified:** app/src/main/java/com/yicamalt/live/RecordingCoordinator.kt
- **Verification:** both split tests green; scoped suite 44/0; full suite 1136/0.
- **Committed in:** 2096992 (Task 2 commit)

---

**Total deviations:** 2 auto-fixed (1 blocking, 1 bug).
**Impact on plan:** both fixes were required for compilation / REC-02 correctness; no scope creep.

## Issues Encountered
- None blocking. The plan's two flagged assumptions stay flagged by design and are drilled in plan 08-05:
  REC-01's user-facing end-to-end (button -> file -> player) and REC-02's device-side split/HD<->SD
  behavior, plus the MediaStore pending->finalize visibility on the Mi 9.

## Known Stubs
- app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt — the `is LiveEvent.RecordingSaved -> Unit`
  event branch intentionally shows nothing: the D-08 saved-toast + open-intent UI is plan 08-04's
  deliverable ("REC IconButton, REC indicator chip, saved-recording clickable chip"). Resolvable only
  by plan 08-04; compile-critical branch added in 2096992 (Deviations #1).

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness
- Plan 08-04 (LiveViewScreen UI) can consume everything from the ViewModel layer: toggleRecording(),
  ui.recActive/recSeconds (REC dot + 00:00 counter, D-06/D-07), events Toast/RecordingSaved (D-08 saved
  toast + open intent), REC_NOT_READY / REC_STORAGE / REC_FAILED texts.
- Plan 08-05 (device verification) owns the on-device truth: REC-01 end-to-end, REC-02 split/HD<->SD
  behavior, MediaStore pending->finalize visibility, and the feedAvcc device probe; the coordinator's
  JVM-proven paths above are the contract it drills.
- Requirement note: REC-01/REC-02 stay unmarked in REQUIREMENTS.md by the shared-ID gate — sibling plans
  08-04 (REC-01) and 08-05 (REC-01, REC-02) declare them too; the LAST declaring plan to finish marks them.

---
*Phase: 08-zapis-live-strima-v-mp4*
*Completed: 2026-11-29*

## Self-Check: PASSED

All 5 declared files exist on disk; both plan commits (ec7fa31, 2096992) are ancestors of HEAD;
evaluation-scope resolves 2 commits on this branch (plan-subjects); scoped suite
(LiveViewModelTest 44/0 incl. the 9 recording cases) and the full JVM suite (1136 tests,
0 failures/errors) green. REC-01/REC-02 left unmarked in REQUIREMENTS.md by the shared-ID gate
(sibling plans 08-04/08-05 declare them); REQUIREMENTS checkboxes become completable when the
last declaring plan closes.
