---
phase: 13-rtsp-a
plan: 05
subsystem: rtsp-live-grid-integration
tags: [rtsp, live-view, capability-gating, digest-401, edit-source-affordance, grid-merge, compose, kotlin-jvm]

# Dependency graph
requires:
  - phase: 13-rtsp-a (plan 13-02)
    provides: RtspCameraLink Q6 error mapping (WRONG_PASSWORD 401 / PROTOCOL 404 / UNSUPPORTED_TRANSPORT pt) consumed by linkErrorMessage RTSP branches
  - phase: 13-rtsp-a (plan 13-04)
    provides: TransportType.RTSP dispatch + RtspCredentialsSource port routing (isRtsp derivation) + AddRtspSourceDialog editId variant (EditSourceRequested target) + merged camera list rows
provides:
  - LiveViewModel RTSP gating: isRtsp from credentials transport; talkVisible hidden for RTSP; setIrMode/setStatusLed answer with RTSP_SETTINGS_UNSUPPORTED toast (commandPort defaults stay inert); PTZ rides existing ptzSupported=false default
  - LiveEvent.EditSourceRequested(deviceId) fired once per AuthFailed transition edge for RTSP only (BLOCK_RTSP_AUTH_EDGE), wired AppShellScreen -> AddRtspSourceDialog(editId) over the live overlay (D-11 repair path)
  - linkErrorMessage RTSP cases: UNSUPPORTED_TRANSPORT -> codec refusal, WRONG_PASSWORD -> «Проверьте логин/пароль источника», PROTOCOL(404) -> URL hint (orchestrator decision 3); P2P texts byte-identical
  - GridViewModel merges cachedCameras() + rtspRepo.list().first() cloud-first into coordinator.open (RTSP tiles ride GridCoordinator unchanged, D-09 offline usability)
  - Shared RtspSource.toCameraInfo() mapper in RtspSourcesRepository (camera list + grid single truth); repository test-seam constructors (nullable dao/store + no-arg) for JVM flow-doubles
affects: 13-06 (device UAT drill: REC bonus D-13 end-to-end, real-camera refusal UX), knowledge-graph sync (deferred to 13-06 per plan output)

# Tech tracking
tech-stack:
  added: [] # zero new dependencies (T-13-SC accept)
  patterns:
    - transport-derived UI gating (isRtsp from P2pCredentials.transport, never from deviceId string shape)
    - event-edge emission (wasAuthFailed latch) for one-shot navigation events per supervisor transition
    - open-class repository double via nullable-field seam constructors instead of Robolectric+Room (13-03/13-04 lesson)

key-files:
  created: []
  modified:
    - app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt
    - app/src/main/java/com/yicamalt/ui/live/LiveProbeViewModel.kt
    - app/src/main/java/com/yicamalt/ui/grid/GridViewModel.kt
    - app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspSourcesRepository.kt
    - app/src/main/java/com/yicamalt/ui/cameras/CameraListViewModel.kt
    - app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
    - app/src/test/java/com/yicamalt/ui/grid/GridViewModelTest.kt

key-decisions:
  - "Settings refusals are toast-on-attempt (icon stays, D-12 «понятный отказ»): hiding the whole sheet would remove snapshot-adjacent affordances; commandPort interface defaults already refuse every IOCTRL"
  - "PROTOCOL(404) keeps NETWORK-class retries (Q6 open-question 3 = plan's chosen reading): messageFor(Exhausted) carries the same URL hint, retry stays available; Fatal exercises the identical branch"
  - "EditSourceRequested fires on the entering-edge only (wasAuthFailed latch reset in open()); retry re-entering AuthFailed re-fires — one per edge, tested"
  - "AppShell hosts AddRtspSourceDialog over the still-mounted LiveViewScreen (plain remember editRtspId); dismissing returns to the live screen where Повторить reconnects after a probe-gated save"
  - "Grid merge reads rtspRepo.list().first() at openGrid time (one-shot local read, fail-safe to cloud-only); explicit override lists bypass the merge so existing callers/tests keep exact semantics"
  - "RtspSourcesRepository gained internal seam constructors (dao/store nullable + requireDao()/requireStore()) so JVM doubles subclass without Room; production @Inject binding unchanged"

requirements-completed: [RTSP-02, RTSP-04]

# Metrics
duration: ~35min
completed: 2026-12-05
---

# Phase 13 Plan 05: RTSP Live Experience + Grid Integration Summary

**RTSP cameras now feel first-class in the app: the live screen hides talk-back and refuses vendor settings with distinct Russian texts, a digest-401 AuthFailed shows «Проверьте логин/пароль источника» and opens the 13-04 edit dialog automatically, a bad-path 404 names the URL while retries keep working, codec refusals explain themselves — and grid tiles merge local RTSP rows cloud-first through the shared toCameraInfo mapper — 1289 tests green including 13 new ones.**

## Performance

- **Duration:** ~35 min
- **Started:** 2026-12-05T15:32Z (+03:00 session start)
- **Completed:** 2026-12-05T16:10Z approx (+03:00)
- **Tasks:** 2 (tracer/tdd + auto/tdd)
- **Files:** 9 modified, 0 created

## Accomplishments
- Task 1 (TDD RED→GREEN): `LiveViewModel` derives `isRtsp` from the credentials port transport; `talkVisible = live && !isRtsp && !inArchive`; `setIrMode`/`setStatusLed` emit `LiveEvent.Toast(RTSP_SETTINGS_UNSUPPORTED)` before touching the inert commandPort; new `LiveEvent.EditSourceRequested(deviceId)` fired exactly once per AuthFailed transition edge for RTSP sources only (cloud cams asserted silent); `messageFor` routes AuthFailed/Exhausted/Fatal through the extended `linkErrorMessage` — RTSP gets codec-refusal (UNSUPPORTED_TRANSPORT), login/password (WRONG_PASSWORD) and URL (PROTOCOL 404) texts while every P2P text stayed byte-identical. `LiveViewScreen` collects the event into `onEditRtspSource`; `AppShellScreen` hosts `AddRtspSourceDialog(editId)` over the live overlay (prefix stripped for the dialog contract, plain remember, cleared on close/tab-switch).
- Task 2 (TDD): `GridViewModel.openGrid` merges `cameraListPort.cachedCameras()` with `rtspRepo.list().first().map { it.toCameraInfo() }` (cloud-first, distinctBy deviceId downstream in GridCoordinator unchanged — verified its open()/session-factory path treats deviceIds opaquely); RTSP-only grids open when the cloud half is empty (D-09); degradation banner counts merged totals; audio mutex untouched. Shared `RtspSource.toCameraInfo()` extracted into the repository file; `CameraListViewModel` switched to it (single truth). New merge tests ride an open-class `RtspSourcesRepository` flow-double via the new seam constructors.
- Snapshot/REC confirmation (D-13 scope guarantee): code-read proof + a new JVM test — `saveSnapshot`/`toggleRecording` guard only on decoder Rendering and ride VideoUnit/AudioUnit taps; neither inspects transport. Device end-to-end belongs to 13-06 drill.

## Task Commits

Each task was committed atomically:

1. **Task 1 RED: behavior suite** - `b9e491b` (test(13-05)) — compile-fail RED on EditSourceRequested / RTSP texts, then 7 behaviors green after implementation
2. **Task 1 GREEN: live gating + repair path + error texts** - `11c2509` (feat(13-05)) — LiveViewModel/LiveViewScreen/LiveProbeViewModel/AppShellScreen
3. **Task 2: grid merge + shared mapper + repo seams** - `3ce74a1` (feat(13-05)) — GridViewModel(+test), RtspSourcesRepository, CameraListViewModel

**Plan metadata:** this commit (docs: SUMMARY + STATE/ROADMAP)

## Files Created/Modified
- `app/src/main/java/com/yicamalt/ui/live/LiveViewModel.kt` - v0.8.0: isRtsp gating, EditSourceRequested edge block, RTSP_* texts, open() contract updated
- `app/src/main/java/com/yicamalt/ui/live/LiveViewScreen.kt` - v0.7.0: onEditRtspSource param + event collector branch
- `app/src/main/java/com/yicamalt/ui/live/LiveProbeViewModel.kt` - v0.5.0: linkErrorMessage RTSP branches (contract documented)
- `app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt` - v0.8.0: edit-dialog overlay state + wiring
- `app/src/main/java/com/yicamalt/ui/grid/GridViewModel.kt` - v0.2.0: rtspRepo injection + BLOCK_RTSP_MERGE
- `app/src/main/java/com/yicamalt/rtsp/RtspSourcesRepository.kt` - v0.2.0: toCameraInfo mapper + seam constructors
- `app/src/main/java/com/yicamalt/ui/cameras/CameraListViewModel.kt` - reuse of the shared mapper
- `app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt` - START_BLOCK_RTSP_LIVE_TESTS (7 tests incl. snapshot/REC transport-agnostic proof)
- `app/src/test/java/com/yicamalt/ui/grid/GridViewModelTest.kt` - START_BLOCK_RTSP_GRID_TESTS (2 merge suites)

## Decisions Made
- Settings-sheet refusal format = toast-on-attempt (per plan action step 1 discretion), archive stays HIDDEN via the untouched ArchiveSupport, talk button hidden outright — three honest refusal shapes matched to affordance cost.
- 404 kept NETWORK-class (auto-recovery after URL repair remains possible; the Exhausted badge/message still names the URL).
- The edit dialog edits the row that was current at screen-open; after saving new credentials the user presses Повторить (supervisor re-reads the rebound credentials port — refresh never networks for rtsp ids, proven in 13-04).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] Test fixture ordering vs lateinit `links` and FakeCredentialsSource deviceId gate**
- **Found during:** Task 1 (RED→GREEN runs)
- **Issue:** The drafted helpers touched `links` before `newVm()` initialized it, and `FakeCredentialsSource.credentialsFor` answers only for `LIVE_DEVICE_ID` — a synthetic "rtsp:…" id resolved to null (Fatal NO_CREDENTIALS instead of AuthFailed).
- **Fix:** Helpers call `newVm()` first, then flip `creds.stored` (transport=RTSP copy under LIVE_DEVICE_ID — the VM gates on transport, not on the id prefix, which is the production-correct rule).
- **Files modified:** app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
- **Verification:** all 7 RTSP behaviors green; committed in b9e491b/11c2509.

**2. [Rule 3 - Blocking] GridViewModelTest could not build a repository double without Room types**
- **Found during:** Task 2 (RED compile)
- **Issue:** `RtspSourcesRepository`'s constructor required non-null `RtspSourceDao`/`RtspCredentialStore`; the 13-04 precedent passes fakes but the grid suite has no DB context (Robolectric-under-Jupiter trap explicitly avoided per environment notes).
- **Fix:** internal seam constructors (`()` and `(dao, store)`) with nullable fields + `requireDao()/requireStore()` accessors; production @Inject path unchanged; fake overrides `list()` only.
- **Files modified:** app/src/main/java/com/yicamalt/rtsp/RtspSourcesRepository.kt, GridViewModelTest.kt
- **Verification:** 8/8 grid tests green; full suite green; committed in 3ce74a1.

**3. [Rule 1 - Bug] Retry-after-Exhausted attempt accounting assertion**
- **Found during:** Task 1 test 3
- **Issue:** Expected 2 factory opens after retry past an exhausted NETWORK run; the supervisor consumes attempts 1..5 before Exhausted and the manual retry starts a fresh 5-attempt cycle (10 links observed within the advance window).
- **Fix:** Assertion corrected to `assertEquals(10, links.opens)` with a comment — behavior itself matches P2P semantics (the plan's intent).
- **Files modified:** app/src/test/java/com/yicamalt/ui/live/LiveViewModelTest.kt
- **Verification:** green; committed in 11c2509.

---

**Total deviations:** 3 auto-fixed (2 test-harness adaptations, 1 assertion correction)
**Impact on plan:** No production-behavior changes beyond the plan; the repository seam is additive and documented; no new dependencies (diff gate on gradle files empty).

## Issues Encountered
- None beyond the deviations above. Known Windows traps respected: final verification ran under `--rerun-tasks`.

## Verification Evidence
1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.ui.live.*" --tests "com.yicamalt.ui.grid.*"` → BUILD SUCCESSFUL (LiveViewModelTest 61, LiveProbeViewModelTest 26, GridViewModelTest 8)
2. Full gate `... :app:testDebugUnitTest --rerun-tasks` → BUILD SUCCESSFUL, **1289 tests / 0 failures / 0 errors / 2 skipped**
3. `... :app:assembleDebug` → BUILD SUCCESSFUL
4. Grep gates: LiveViewModel contains `TransportType.RTSP` gating + `EditSourceRequested` emitted only under `isRtsp` (BLOCK_RTSP_AUTH_EDGE); SdTypes `transports` STILL `setOf(TNP, TUTK)`; no credential values in any RTSP_* text constant; `git diff a8c6ab7..HEAD -- app/build.gradle.kts libs.versions.toml gradle` empty (T-13-SC)
5. TDD gate: RED `b9e491b` precedes GREEN `11c2509`; Task 2 test+impl in `3ce74a1`
6. GRACE markup: MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY present & bumped in all 9 modified files (versions 0.8.0/0.7.0/0.5.0/0.2.0/0.8.0/0.2.0 + tests)
7. Threat register: T-13-14 (event carries only internal "rtsp:<uuid>", logs value-free — RedactionScanner sweeps in every new test), T-13-15 (texts name classes/codes, no server payloads), T-13-16 (maxTiles cap unchanged — merge only feeds more candidates)

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 13-06 (device UAT + docs sync): Mi 9 drill must prove REC/Snapshot end-to-end over a real RTSP stream (D-13 JVM-level proof done here), real-camera digest-401 → edit dialog round-trip, codec-refusal text on an H.265 camera, grid 2×2 mixed Yi+RTSP latency sanity; knowledge-graph.xml + verification-plan.xml edges for live/grid RTSP integration land there (plan `<output>` note).
- Success criteria 2 and 4 are complete at application level.
- No blockers.

## Self-Check: PASSED

- Working tree clean except untracked tmp-nettest/ (never committed).
- `git log --grep="13-05"` returns 3 task commits + this docs commit.
- Acceptance criteria re-verified post-hoc (gates above); plan-level `<verification>` items 1–3 all pass.

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-05*
