---
phase: 08-zapis-live-strima-v-mp4
plan: 02
subsystem: media
tags: [mediastore, mp4-recording, scoped-storage, is-pending, movies-yicamalt, hilt, redaction, rec-01]

# Dependency graph
requires:
  - phase: 08-01 recording engine
    provides: MediaMuxerSink seam taking a ParcelFileDescriptor (the coordinator passes
      RecordingTarget.descriptor into it); Mp4Recorder stop/split lifecycle that decides finalize vs abort
provides:
  - RecordingSpec pure storage rules: Movies/YiCamAlt, video/mp4, YiCamAlt_yyyyMMdd_HHmmss.mp4 naming
    (never camera data), per-API target (scoped+IS_PENDING on 29+, legacy permission on 26-28),
    50 MiB disk pre-flight rule
  - Two-phase RecordingStore port: open() / finalize(target) / abort(target) + RecordingTarget
    (uri + write descriptor + wall start) as the MediaMuxerSink input for plan 08-03
  - MediaStoreRecordingStore: IS_PENDING=1 row at open, IS_PENDING=0 flip at finalize (no-op on 26-28),
    delete-row-on-failure on open failure and in abort, legacy WRITE_EXTERNAL_STORAGE gate on 26-28
  - RecordingModule Hilt @Binds @Singleton binding (RecordingStore -> MediaStoreRecordingStore)
affects: [08-03 RecordingCoordinator + LiveViewModel, 08-04 LiveViewScreen, 08-05 device verification]

# Actuals (#2632) — pairs with the plan's estimate (38000 raw_tokens, tasks 2) to calibrate future estimates.
actuals:
  tokens: 4066    # chars/4 over the realized diff (342 added lines, ~16k chars)
  tasks: 2
  commits: 2      # MEASURED: git rev-list --count e1f19a8..687cb37
plan_head_before: e1f19a8d43ad1f30f9df6b5c4f986b3c3b8fa2e8
plan_head_after: 687cb37785e0d10a611f3519c863eb96f7663304

# Tech tracking
tech-stack:
  added: []   # zero new dependencies per STACK.md (platform MediaStore only)
  patterns:
    - two-phase MediaStore lifecycle (insert pending row + open fd at start; visibility flip at
      finalize; row delete on abort/failure) — the structural inversion of the single-phase
      SnapshotSaver designed in 08-PATTERNS.md section 2
    - byte counting deliberately NOT in the store (the muxer writes through the fd directly;
      stats live with the sink/recorder per the MODULE_CONTRACT divergence note)

key-files:
  created:
    - app/src/main/java/com/yicamalt/media/RecordingStore.kt
    - app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt
  modified: []

key-decisions:
  - "finalize() re-evaluates the usePending rule per Build.VERSION.SDK_INT (RecordingSpec.target) instead
    of carrying the flag on RecordingTarget — the plan's fixed RecordingTarget signature has no usePending
    field and SDK_INT cannot change at runtime."
  - "NotReady is declared on the port but never returned by the store impl — mirrors SnapshotSaver, where
    the VM layer owns the not-ready decision (plan 08-03's coordinator decides preconditions upstream)."
  - "All three store methods run on Dispatchers.IO like SnapshotSaver.save(); logs are value-free
    ([Media][recstore][BLOCK_REC_*]: result names, exception class names, sdk, rowDeleted)."

patterns-established:
  - "Two-phase MediaStore recording lifecycle: open (pending row + rw descriptor) -> muxer writes for
    minutes -> finalize (visibility flip) or abort (defensive descriptor close + row delete); a failed
    recording never leaves a partial or orphan row (D-04)."
  - "delete-row-on-failure + IS_PENDING as the T-8-03/T-8-04 mitigations; value-free log anchors
    [Media][recstore][BLOCK_REC_OPEN|FINALIZE|ABORT]."

requirements-completed: [REC-01]

# Coverage metadata (#1602) — one entry per shipped deliverable.
coverage:
  - id: D1
    description: "RecordingSpec pure storage rules: Movies/YiCamAlt path, video/mp4 mime, YiCamAlt_yyyyMMdd_HHmmss.mp4
      naming with no camera name/id, per-API target (scoped+IS_PENDING on 29+, legacy permission on 26-28),
      needsPreFlight boundary (fires strictly below 50 MiB free)"
    requirement: REC-01
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt#file name is local time with zero padding and mp4 extension"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt#file name never carries camera data - only the fixed prefix and digits vary"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt#api 29 and later use the scoped relative path with IS_PENDING"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt#api 26 to 28 need the legacy write permission and no relative path"
        status: pass
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt#disk pre flight fires below the free-bytes floor only"
        status: pass
    human_judgment: false
  - id: D2
    description: "Two-phase RecordingStore port + MediaStoreRecordingStore impl + RecordingModule Hilt binding compile
      and the lifecycle semantics are encoded (IS_PENDING=1 at open, IS_PENDING=0 at finalize, delete-row on open
      failure and in abort, descriptor owned by MuxerSink.close())"
    requirement: REC-01
    verification:
      - kind: other
        ref: "tools/gradle.ps1 :app:compileDebugKotlin (BUILD SUCCESSFUL; Hilt @Binds aggregation compiled)"
        status: pass
    human_judgment: true
    rationale: "The MediaStore runtime lifecycle (pending-row invisibility in the gallery, finalize visibility,
      row deletion, ENOSPC behavior) is device-verified in plan 08-05 by plan design (flagged_assumptions in
      the plan frontmatter); this plan proves compilation and the port contract only."
  - id: D3
    description: "No regression to the analog module: SnapshotSaverTest unchanged and green; full JVM suite 1127/0
      with the new module added"
    verification:
      - kind: unit
        ref: "tests/app/src/test/java/com/yicamalt/media/SnapshotSaverTest.kt (4 tests, 0 failures)"
        status: pass
      - kind: unit
        ref: "tools/gradle.ps1 :app:testDebugUnitTest (1127 tests, 0 failures)"
        status: pass
    human_judgment: false

# Metrics
duration: 10min
completed: 2026-11-29
status: complete
---

# Phase 8 Plan 02: Recording Store Summary

**RecordingStore: the two-phase MediaStore persistence port for MP4 recordings — pending Movies/YiCamAlt row + rw descriptor at open, IS_PENDING flip at finalize, delete-row-on-failure at abort — mirroring SnapshotSaver structure, Hilt-bound, JVM spec-vector proven (6 tests; full suite 1127/0).**

## Performance

- **Duration:** 10 min
- **Started:** 2026-11-29T09:23:30Z
- **Completed:** 2026-11-29T09:33:53Z
- **Tasks:** 2
- **Files modified:** 2 (both created)

## Accomplishments
- RecordingSpec pure rules: Movies/YiCamAlt + video/mp4, `YiCamAlt_yyyyMMdd_HHmmss.mp4` naming (redaction rule:
  never camera name or id), per-API target (scoped path + IS_PENDING on API 29+, legacy permission on 26-28 —
  same gate the snapshot flow already handles), and the D-05 disk pre-flight rule (`MIN_FREE_BYTES = 50 MiB`,
  `needsPreFlight` fires strictly below the floor).
- Two-phase port per the 08-PATTERNS structural inversion: `open()` / `finalize(target)` / `abort(target)`;
  `RecordingTarget.uri + descriptor + wallStartedMs` where the descriptor is exactly the `ParcelFileDescriptor`
  plan 08-03 passes into `MediaMuxerSink` (no interface drift from plan 08-01's seam contract).
- `MediaStoreRecordingStore`: pending row insert (`IS_PENDING=1`) + `openFileDescriptor(uri, "rw")` at open with
  delete-row-on-failure; finalize flips `IS_PENDING=0` (no-op success on 26-28) and never closes the descriptor
  (ownership stays with `MuxerSink.close()`); abort closes the descriptor defensively (idempotent) and deletes
  the row. Value-free logs only: `[Media][recstore][BLOCK_REC_OPEN|FINALIZE|ABORT]` with result names,
  exception class names, sdk, rowDeleted.
- Hilt binding `RecordingModule @Binds @Singleton RecordingStore -> MediaStoreRecordingStore` — same shape as
  SnapshotModule; app compiles green.
- 6 pure JVM spec-vector tests (JUnit Jupiter, zero android class loads); full suite 1127 tests / 0 failures.

## Task Commits

Each task was committed atomically:

1. **Task 1: RecordingSpec pure object + two-phase store port + JVM spec vectors (tracer)** - `07cc828` (feat)
2. **Task 2: MediaStoreRecordingStore two-phase impl + Hilt binding** - `687cb37` (feat)

**Plan metadata:** committed after this summary (docs commit).

## Files Created/Modified
- `app/src/main/java/com/yicamalt/media/RecordingStore.kt` - RecordingSpec (RELATIVE_PATH/MIME/MIN_FREE_BYTES/
  fileName/target/needsPreFlight), RecordingTarget, RecordingOpenResult, RecordingFinalResult, RecordingStore
  port, MediaStoreRecordingStore, RecordingModule — full GRACE markup, MODULE_CONTRACT ROLE=RUNTIME MAP_MODE=EXPORTS
- `app/src/test/java/com/yicamalt/media/RecordingStoreTest.kt` - 6 spec vectors (naming, redaction, per-API
  target, pre-flight boundary, constant pins); pure JUnit 5

## Decisions Made
- `finalize()` re-evaluates the `usePending` rule per `Build.VERSION.SDK_INT` instead of carrying the flag on
  `RecordingTarget`: the plan's fixed `RecordingTarget(uri, descriptor, wallStartedMs)` signature has no
  usePending field, and SDK_INT cannot change at runtime, so the recompute is exact and keeps the public type
  exactly as planned.
- `NotReady` stays declared on `RecordingOpenResult` but is never returned by the store impl — mirrors
  SnapshotSaver, where the VM layer owns the not-ready decision; plan 08-03's coordinator decides its own
  preconditions upstream.
- All three store methods run on `Dispatchers.IO` (SnapshotSaver.save() convention).
- Byte counting is deliberately absent (documented divergence in the MODULE_CONTRACT): the muxer writes through
  the descriptor directly, so bytes live with the sink/recorder stats.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 2 - Missing Critical] open() gained the API 26-28 legacy WRITE_EXTERNAL_STORAGE gate**
- **Found during:** Task 2 (implementation)
- **Issue:** the plan's open() action enumerated the insert/descriptor steps but did not spell out the legacy
  permission check, leaving the `RecordingOpenResult.PermissionDenied` outcome unreachable — while must_haves
  require "on API 26-28 behind the same legacy permission gate the snapshot flow already uses".
- **Fix:** added the ContextCompat.checkSelfPermission(WRITE_EXTERNAL_STORAGE) gate ahead of the insert,
  mirroring SnapshotSaver.save(); PermissionDenied is now returned when the legacy permission is missing.
- **Files modified:** app/src/main/java/com/yicamalt/media/RecordingStore.kt
- **Verification:** compileDebugKotlin green; both scoped suites green
- **Committed in:** 687cb37 (Task 2 commit)

---

**Total deviations:** 1 auto-fixed (1 missing critical).
**Impact on plan:** the fix closes the must_haves-required legacy permission path; no scope creep.

## Issues Encountered
- None blocking. The flagged residual risks are owned by plan 08-05 by design: REC-01 end-to-end MediaStore
  lifecycle (pending visibility, finalize visibility, row deletion) and REC-02 concurrency edges are
  device-verified there; a hard process kill can still leave an IS_PENDING=1 orphan row (T-8-04 residual,
  accepted by the plan's threat register).

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness
- RecordingStore ready for RecordingCoordinator (plan 08-03): `store.open()` returns
  `Opened(RecordingTarget)` whose `.descriptor` feeds `MediaMuxerSink` directly; after the recorder stops the
  coordinator calls `finalize(target)` on success or `abort(target)` on failure/split-abandon.
- `RecordingSpec.needsPreFlight` gives the coordinator (and the VM's freeBytes() plumbing) the D-05 start guard.
- Device-side truth (MediaStore pending/finalize visibility, row deletion, ENOSPC) stays with plan 08-05 as
  planned.

---
*Phase: 08-zapis-live-strima-v-mp4*
*Completed: 2026-11-29*

## Self-Check: PASSED

All 3 declared files exist on disk; all 3 plan commits (07cc828, 687cb37, f9dfbb2) are ancestors of HEAD;
evaluation-scope resolves 3 commits on this branch; scoped suites (RecordingStoreTest 6/0,
SnapshotSaverTest 4/0) and the full suite (1127 tests, 0 failures) green.
