---
phase: 08-zapis-live-strima-v-mp4
plan: 04
subsystem: ui
tags: [rec-ui, compose-overlay, rec-01, d-06, d-07, d-08, action-view, uri-grant, rec-button, saved-chip]

# Dependency graph
requires:
  - phase: 08-03 recording coordinator + view model wiring
    provides: LiveViewModel.toggleRecording() with the rendering / REC_* guard, LiveViewUi.recActive /
      recSeconds (1 s TICK refresh loop), LiveEvent.RecordingSaved(text, uri) (REC_SAVED text; uri
      UI-only, never logged per T-8-06), REC_NOT_READY / REC_FAILED / REC_STORAGE toasts
  - phase: 08-01 recording engine
    provides: the recorder tap wiring the REC button starts and stops through the coordinator
  - phase: 08-02 recording store
    provides: the content uri (Movies/YiCamAlt) that the D-08 chip opens in the system player
provides:
  - REC IconButton in the live-overlay controls row (sound / quality / REC / snapshot / fullscreen order,
    D-06): FiberManualRecord when idle, StopCircle while ui.recActive, one viewModel.toggleRecording()
    call for both states, visible in portrait and fullscreen via the row's existing visibility
  - REC indicator chip in the badge overlay while recording (D-07): red dot + mm:ss (HH:mm:ss at 1 h)
    duration over ui.recSeconds / recDurationText, archive-label-chip styling, always visible (D-05),
    both orientations (same overlay layer)
  - Saved-recording one-shot clickable chip (D-08): renders on LiveEvent.RecordingSaved in place of the
    plan 08-03 `-> Unit` stub, tap opens the MP4 via ACTION_VIEW + setDataAndType(uri, "video/mp4") +
    FLAG_GRANT_READ_URI_PERMISSION (openSavedRecording / BLOCK_SAVED_OPEN), auto-hide after ~4 s
    (REC_SAVED_AUTOHIDE_MS); failure / not-ready events stay plain Toasts
affects: [08-05 device verification (Mi 9 drills: button -> indicator -> chip tap-to-open)]

# Actuals (#2632) — pairs with the plan's estimate (32000 raw_tokens, tasks 2) to calibrate future estimates.
actuals:
  tokens: 3500    # chars/4 over the realized diff (14007 chars: 125 added + 11 deleted lines)
  tasks: 2
  commits: 2      # MEASURED: git rev-list --count b9b8fd5..62554ce
plan_head_before: b9b8fd5ecb9fd690ff61057fed0e9d2d93ff77f5
plan_head_after: 62554ce53627b6c9ab6c69dadf02f401e69d1022

# Tech tracking
tech-stack:
  added: []   # zero new dependencies (material-icons-extended was already on the classpath; no manifest change)
  patterns:
    - clickable overlay chip instead of a platform Toast for the saved event (a Toast view is not
      reliably tappable on API 30+); one-shot state + LaunchedEffect auto-hide keyed on the chip state
    - REC indicator reuses the badge-overlay chip conventions (OverlayBg + RoundedCornerShape(12.dp) +
      labelMedium) of the archive «Запись HH:mm:ss» label
    - pure duration formatter (recDurationText, string math, Locale.ROOT) — no wall-clock Instant
      formatting, so recordings past midnight or past 24 h never fold

key-files:
  created: []
  modified:
    - app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt

key-decisions:
  - "REC button lives after the fullscreen-archive conditional in the row and before the snapshot button:
    the row reads sound / quality / [archive pause / live] / REC / snapshot / fullscreen per D-06's
    'next to snapshot'; the row's existing visibility (controlsVisible || !fullscreen) is the only
    orientation gate (the plan forbids extra gating)."
  - "Tint conventions per the plan: idle icon FiberManualRecord carries the row's standard Color.White
    (like the snapshot button); the active-state icon StopCircle carries RecAccent (0xFFFF5252)."
  - "The D-08 chip text comes straight from the event (LiveViewTexts.REC_SAVED via the VM event) and tap
    both opens the file and clears the chip; a startActivity failure logs a value-free
    [LiveView][screen][BLOCK_SAVED_OPEN] result line only — the uri never appears in any log (T-8-08)."
  - "Duration formatting is pure string math (recDurationText), not a DateTimeFormatter over Instant:
    durations have no wall-clock fold hazards and honor D-05's no-duration-limit rule past 1 h."

patterns-established:
  - "One-shot clickable chip on a LiveEvent field state + LaunchedEffect auto-hide (~4 s) — the pattern for
    any future overlay event that needs a tap target (Toast replacement rule for tappable notifications)."
  - "Overlay layer ordering in the badge Column: connection badge / debug line / archive label / REC
    chip / saved chip — new record chips append after the archive label, preserving the existing reads."

requirements-completed: [REC-01]  # copied from the plan frontmatter verbatim; REQUIREMENTS.md checkbox
# stays unmarked — REC-01 is shared with sibling plan 08-05 (shared-ID gate; the plan's own flagged
# assumption routes the user-visible end-to-end there).

# Coverage metadata (#1602) — one entry per shipped deliverable.
coverage:
  - id: D1
    description: "REC IconButton in the existing overlay controls row (after the archive conditional, before
      snapshot; sound / quality / REC / snapshot / fullscreen order), FiberManualRecord idle / StopCircle
      while ui.recActive with RecAccent red, Russian contentDescription strings, one
      viewModel.toggleRecording() call, rendered by the row's existing portrait + fullscreen visibility (D-06)"
    requirement: REC-01
    verification:
      - kind: other
        ref: "tools/gradle.ps1 :app:compileDebugKotlin (BUILD SUCCESSFUL, exit 0 — after Task 1 and again after the amended Task 2)"
        status: pass
      - kind: other
        ref: "grep -c FiberManualRecord app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt = 3 (>= 1)"
        status: pass
      - kind: other
        ref: "grep -c toggleRecording app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt = 2 (button wired; VM API from 08-03)"
        status: pass
    human_judgment: false
  - id: D2
    description: "REC indicator chip in the badge overlay Column while ui.recActive: 10 dp RecAccent dot (CircleShape)
      + recDurationText(ui.recSeconds) mm:ss (HH:mm:ss at 1 h), archive-label-chip styling (OverlayBg +
      RoundedCornerShape(12.dp) + labelMedium), no new timer on the screen (rides the VM 1 s TICK loop),
      both orientations share the layer (D-07, D-05 always-visible privacy guard)"
    requirement: REC-01
    verification:
      - kind: other
        ref: "tools/gradle.ps1 :app:compileDebugKotlin (BUILD SUCCESSFUL; chip code placed inside the existing BLOCK_OVERLAYS Column)"
        status: pass
      - kind: unit
        ref: "tools/gradle.ps1 :app:testDebugUnitTest (1136 tests, 0 failures, 2 skipped — the 08-03 baseline; no regression)"
        status: pass
    human_judgment: false
  - id: D3
    description: "Saved-recording chip (D-08): the plan 08-03 `is LiveEvent.RecordingSaved -> Unit` stub is replaced by
      a one-shot clickable «Запись сохранена» chip in the badge overlay; tap starts ACTION_VIEW +
      setDataAndType(uri, \"video/mp4\") + FLAG_GRANT_READ_URI_PERMISSION via context.startActivity and
      clears the chip; auto-hide after ~4 s (REC_SAVED_AUTOHIDE_MS LaunchedEffect); REC_FAILED /
      REC_NOT_READY / REC_STORAGE keep the plain-Toast collector unchanged; the uri never appears in any
      Timber statement (source assertion)"
    requirement: REC-01
    verification:
      - kind: other
        ref: "grep -c RecordingSaved app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt = 4 (>= 1); stub grep 'is LiveEvent.RecordingSaved -> Unit' = 0"
        status: pass
      - kind: other
        ref: "grep -ci 'timber.*uri' app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt = 0 (all 8 Timber statements reviewed value-free)"
        status: pass
      - kind: other
        ref: "tools/gradle.ps1 :app:compileDebugKotlin (BUILD SUCCESSFUL, exit 0)"
        status: pass
    human_judgment: false
  - id: D4
    description: "On-device runtime behavior of the REC UI surface: button reachability in both orientations while
      the recording lives with the session, indicator readability over the live picture, chip tap-to-open
      into the system player on the Mi 9 (REC-01 user-visible end-to-end)"
    requirement: REC-01
    verification: []
    human_judgment: true
    rationale: "Device verification is plan 08-05 by plan design (the plan's own flagged_assumptions: 'the
      user-visible end-to-end closes in plan 08-05 device verification'); this plan proves the code-level
      chain — button wired, indicator bound to state, chip intent built with the grant flag — and the
      compile / test gates."

# Metrics
duration: 9 min
completed: 2026-11-29
status: complete
---

# Phase 8 Plan 04: REC UI Summary

**REC user interface on the live screen: record button in the overlay row (D-06), red-dot REC indicator with mm:ss duration (D-07) and the clickable «Запись сохранена» chip opening the MP4 in the system player (D-08) — the REC-01 app-side chain is code-complete; compile + full JVM suite green (1136 / 0).**

## Performance

- **Duration:** 9 min
- **Started:** 2026-11-29T14:20:18Z
- **Completed:** 2026-11-29T14:29:21Z
- **Tasks:** 2
- **Files modified:** 1 (LiveViewScreen.kt, +125 / -11)

## Accomplishments

- Task 1 (tracer): REC IconButton in the existing `controlsVisible || !fullscreen` controls Row, placed
  between the archive conditional and the snapshot button so the row reads sound / quality / [archive
  pause/«Живой»] / REC / snapshot / fullscreen (D-06). Idle: `Icons.Filled.FiberManualRecord` (row's
  White tint), active: `Icons.Filled.StopCircle` (RecAccent 0xFFFF5252); Russian contentDescription
  strings («Запись» / «Остановить запись»); onClick = one `viewModel.toggleRecording()` call for both
  states — no screen-side state, no other row button touched.
- Task 2: REC indicator chip (D-07) in the badge overlay Column while `ui.recActive` — 10 dp red dot
  (RecAccent, CircleShape) + `recDurationText(ui.recSeconds)` (mm:ss; HH:mm:ss at 1 h), the archive
  label chip's exact styling, no new timer (rides the VM's 1 s TICK loop), always visible for the whole
  recording (D-05) in both orientations.
- Saved-recording chip (D-08): the one-shot `LiveEvent.RecordingSaved` branch (which replaced the plan
  08-03 `-> Unit` compile stub) renders a clickable «Запись сохранена» chip in the same overlay layer;
  tap starts `ACTION_VIEW` + `setDataAndType(uri, "video/mp4")` + `FLAG_GRANT_READ_URI_PERMISSION`
  (openSavedRecording, BLOCK_SAVED_OPEN) and clears the chip; auto-hide after ~4 s
  (REC_SAVED_AUTOHIDE_MS). REC_FAILED / REC_NOT_READY / REC_STORAGE events keep the existing
  plain-Toast collector unchanged. The uri never appears in any Timber statement (T-8-08).
- GRACE: MODULE_CONTRACT SCOPE extended (REC UI sentence + uri redaction clause), MODULE_MAP extended,
  CHANGE_SUMMARY v0.4.0, function contracts for the two new helpers (recDurationText,
  openSavedRecording), paired START_BLOCK_SAVED_CHIP_STATE / START_BLOCK_SAVED_OPEN anchors, value-free
  log anchor [LiveView][screen][BLOCK_SAVED_OPEN].

## Task Commits

Each task was committed atomically:

1. **Task 1: REC button in the live-overlay buttons row (tracer)** - `0b9958d` (feat)
2. **Task 2: REC indicator chip + saved-recording chip with tap-to-open (D-07, D-08)** - `62554ce` (feat)

**Plan metadata:** committed after this summary (docs commit).

## Files Created/Modified

- `app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt` - REC IconButton (D-06), REC indicator chip +
  saved-recording chip in the badge overlay (D-07/D-08), recDurationText + openSavedRecording helpers,
  RecAccent/REC_SAVED_AUTOHIDE_MS constants; MODULE_CONTRACT / MODULE_MAP / CHANGE_SUMMARY updated

## Decisions Made

- REC button sits after the fullscreen-archive conditional and before the snapshot IconButton: D-06's
  "next to snapshot" is satisfied and the archive-conditioned pause / «Живой» buttons keep their slot;
  no extra orientation gating beyond the row's existing visibility (the plan forbids extra gating, so
  the button also shows in fullscreen-archive rows where toggleRecording can answer REC_NOT_READY).
- Tints follow the plan's words exactly: idle FiberManualRecord = row-standard Color.White; active
  StopCircle = RecAccent red (0xFFFF5252; the indicator dot shares the constant).
- The saved chip uses the event's text and a one-shot nullable state + LaunchedEffect auto-hide instead
  of a Toast: `Toast.makeText(...).show()` views are not reliably tappable on API 30+ (plan wording),
  so a Toast cannot deliver D-08's tap-to-open. Tap = open + clear; auto-hide = the same state nulled.
- Duration as pure string math (recDurationText) rather than DateTimeFormatter over an Instant: a
  duration must not fold at midnight or at 24 h (D-05 imposes no limit).

## Deviations from Plan

None - plan executed exactly as written. (The only source-level surprise — the plan 08-03
compile-critical `RecordingSaved -> Unit` stub — was a declared Task 2 deliverable, consumed as
planned: replaced by the real D-08 chip.)

## Issues Encountered

- None blocking. Two small comment-anchor inconsistencies inside Task 2's own commit (referencing
  non-existent BLOCK_SAVED_CHIP / BLOCK_SAVED_CHIP_HIDE names) were caught in the post-commit diff
  review and corrected before the docs commit by amending the unpushed Task 2 commit (62554ce) — every
  referenced anchor now exists and is paired.
- The plan's flagged assumptions stay flagged by design: the REC-01 user-visible end-to-end closes in
  plan 08-05 device verification; REC-02's device drills are 08-05's too.

## Known Stubs

- None. The plan 08-03 Known Stub (`is LiveEvent.RecordingSaved -> Unit` at LiveViewScreen.kt) is
  RESOLVED by Task 2 of this plan — the branch now sets the chip state and renders the D-08 chip.

## Threat Mitigations In This Plan

- T-8-07 (privacy during recording): the REC indicator chip is rendered in the badge overlay for the
  whole recording (D-05/D-07) in both orientations — recording state is never hidden from the user.
- T-8-08 (uri disclosure): the uri passes only from the event to the Intent; the sole failure log line
  is value-free ("player-start-failed"); source assertion: 0 Timber statements reference a uri.

## User Setup Required

None - no external service configuration required.

## Next Phase Readiness

- The REC-01 UI surface is code-complete: plan 08-05 (device verification) drills the whole chain on the
  Mi 9 — REC button -> recording -> indicator -> «Запись сохранена» chip -> system player — plus the
  Annex-B/AVCC feed probe, REC-02 split / HD<->SD drills and MediaStore pending->finalize visibility.
- 08-05 also owns the GRACE doc registrations (M-MEDIA-RECORD / M-LIVE-RECORD nodes, verification-plan
  entries, development-plan threading addendum modules, PROJECT_STATUS recording contracts).
- Requirement note: REC-01 stays unmarked in REQUIREMENTS.md by the shared-ID gate — sibling plan
  08-05 declares REC-01 too and has no SUMMARY yet; it marks the shared IDs when it closes.

---
*Phase: 08-zapis-live-strima-v-mp4*
*Completed: 2026-11-29*

## Self-Check: PASSED

All declared files exist (`app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt` modified on disk;
only file in the plan's scope); both plan commits (0b9958d, 62554ce) are ancestors of HEAD
(`git merge-base --is-ancestor` both FOUND); measured commits from the ledger = 2
(`git rev-list --count b9b8fd5..62554ce`); acceptance greps on the amended state: FiberManualRecord = 3
(>= 1), RecordingSaved = 4 (>= 1), `is LiveEvent.RecordingSaved -> Unit` stub = 0 (consumed), uri-in-log
scan = 0; `:app:compileDebugKotlin` green after Task 1, after Task 2 and after the anchor-comment amend
(62554ce); full JVM suite ran once: 1136 tests, 0 failures, 0 errors, 2 skipped — exactly the 08-03
baseline (no regression). REQ-01 (REC-01) not marked in REQUIREMENTS.md per the shared-ID gate
(sibling plan 08-05 declares REC-01).
