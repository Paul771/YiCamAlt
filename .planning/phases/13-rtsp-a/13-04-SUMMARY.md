---
phase: 13-rtsp-a
plan: 04
subsystem: rtsp-integration-ui
tags: [rtsp, transport-factory, hilt-rebind, compose-dialog, probe-gate, cleartext-policy, camera-list]

# Dependency graph
requires:
  - phase: 13-rtsp-a (plan 13-02)
    provides: RtspClient/RtspCameraLink engine + Q6 error mapping consumed by RtspProbe/RtspLinkFactory
  - phase: 13-rtsp-a (plan 13-03)
    provides: RtspSourcesRepository + RtspCredentialStore + rtsp:<uuid> deviceId convention + TransportType.RTSP handoff
  - phase: 02-camera-list
    provides: CameraListPort/CameraRegistry delegate path and the merged list UI extended here
provides:
  - TransportType.RTSP enum member + TransportLinkFactory RTSP dispatch branch
  - RtspLinkFactory: one-session-per-deviceId registry with ALREADY_OPEN refusal (TNP shape), onClosed release
  - RtspCredentialsSource composition bound as THE P2pCredentialsSource (rtsp:<id> local / cloud -> CameraRegistry; refresh never networks for rtsp ids)
  - RtspProbe (D-05 gate): OPTIONS+DESCRIBE+SETUP(video)->TEARDOWN via RtspClient(probeMode) — no second digest impl
  - AddRtspSourceViewModel + AddRtspSourceDialog: four-field probe-gated add/edit form with userinfo redaction and auto-naming
  - Unified camera list: RTSP rows appended after cloud cameras with badge, survive replaceAll(empty)/logout/error states
  - network_security_config.xml (base-config cleartextTrafficPermitted=true) wired into AndroidManifest (D-14)
affects: 13-05 (live/grid capability gating reads this routing), 13-06 (device UAT + GRACE docs sync)

# Tech tracking
tech-stack:
  added: [] # zero new dependencies (T-13-SC accept) — Hilt rebind + Compose dialog only
  patterns:
    - delegating P2pCredentialsSource composition bound at the port with a CONCRETE CameraRegistry request (avoids the Dagger delegation cycle)
    - open-class seams for JVM fakes (CameraRegistry, RtspLinkFactory.open, RtspProbe.check, RtspSourcesRepository.list/delete) chosen over Robolectric bridging per the 13-03 Jupiter/Robolectric lesson
    - probe-before-write gate reusing the live client engine in probeMode instead of a parallel implementation

key-files:
  created:
    - app/src/main/java/com/yicamalt/rtsp/RtspLinkFactory.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspCredentialsSource.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspModule.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspProbe.kt
    - app/src/main/java/com/yicamalt/ui/cameras/AddRtspSourceViewModel.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspLinkFactoryTest.kt
    - app/src/test/java/com/yicamalt/ui/cameras/AddRtspSourceViewModelTest.kt
    - app/src/main/res/xml/network_security_config.xml
  modified:
    - app/src/main/java/com/yicamalt/camera/P2pCredentials.kt # TransportType.RTSP
    - app/src/main/java/com/yicamalt/camera/CameraModule.kt # old bindP2pCredentialsSource removed
    - app/src/main/java/com/yicamalt/camera/CameraRegistry.kt # open class + open port methods (test seam)
    - app/src/main/java/com/yicamalt/p2p/TransportLinkFactory.kt # RTSP dispatch branch
    - app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt # FailedLink public (shared refusal shape)
    - app/src/main/java/com/yicamalt/rtsp/RtspTypes.kt # ProbeErrorText vocabulary
    - app/src/main/java/com/yicamalt/rtsp/RtspClient.kt # probeMode flag
    - app/src/main/java/com/yicamalt/rtsp/RtspSourcesRepository.kt # open seams
    - app/src/main/java/com/yicamalt/rtsp/RtspCredentialStore.kt # InMemory storedIds test view
    - app/src/main/java/com/yicamalt/ui/cameras/CameraListViewModel.kt # merge + deleteRtsp
    - app/src/main/java/com/yicamalt/ui/cameras/CameraListScreen.kt # FAB/badge/menu/dialog
    - app/src/main/java/com/yicamalt/ui/shell/AppShellScreen.kt # comment-only (routing unchanged)
    - app/src/main/AndroidManifest.xml # networkSecurityConfig attribute
    - app/src/test/java/com/yicamalt/p2p/TransportLinkFactoryTest.kt # RTSP dispatch case
    - app/src/test/java/com/yicamalt/ui/cameras/CameraListViewModelTest.kt # 5 merge suites

key-decisions:
  - "P2pCredentialsSource rebound to RtspCredentialsSource whose delegate is requested as the CONCRETE CameraRegistry — binding the port to the wrapper while requesting the port itself is a Dagger delegation cycle (the plan's 'rebind' wording refined by the compiler)"
  - "Edit prefill leaves BOTH login and password fields blank = keep-at-store semantics (the display URL carries no userinfo by D-03, so there is nothing safe to show); typed values replace"
  - "RtspLinkFactory resolves host/path/user from the repository row and takes the store password first, credentials-carried password as fallback — anonymous sources stay openable"
  - "AddRtspSourceDialog lives inline in CameraListScreen.kt (executor choice per plan Task 3 step 3: single use site, no reuse yet)"
  - "CameraListViewModelTest runs its RTSP merge suites against an RtspSourcesRepository flow-double instead of Robolectric+Room — 13-03 proved Room cannot boot inside Jupiter methods, and DB survival is already covered by RtspPersistenceTest"

requirements-completed: [RTSP-01, RTSP-02, RTSP-03]

# Metrics
duration: 47min
completed: 2026-12-05
---

# Phase 13 Plan 04: RTSP User Flow + Transport Registration Summary

**RTSP cameras became a first-class transport and a shippable user feature: TransportType.RTSP dispatch through a one-session-per-deviceId RtspLinkFactory, a delegating RtspCredentialsSource rebound at the Hilt port, a mandatory OPTIONS+DESCRIBE+SETUP probe gate before any write, and a unified camera list with «+» dialog, badges and Изменить/Удалить — 1280 tests green including 35 new ones.**

## Performance

- **Duration:** ~47 min
- **Started:** 2026-12-05T11:42:59Z
- **Completed:** 2026-12-05T12:32Z
- **Tasks:** 3 (auto + tracer/tdd + auto)
- **Files:** 8 created, 15 modified

## Accomplishments
- Task 1: `TransportType.RTSP` landed (fromStorage untouched — old rows map unchanged); `RtspLinkFactory` enforces one session per camera with the TNP-shaped `compute()` swap + ALREADY_OPEN refusal and releases the slot via the link's `onClosed`; `TransportLinkFactory` gained the RTSP branch; `RtspCredentialsSource` composes CameraRegistry (concrete delegate) with local `rtsp:<uuid>` resolution and NEVER networks on refresh for RTSP ids (T-13-13 tested both ways); Hilt port rebound without a binding cycle.
- Task 2 (TDD RED→GREEN): `RtspProbe` implements the D-05 gate as ONE RtspClient dialog in new `probeMode` (stop after SETUP video → TEARDOWN, no PLAY/pump, no second digest impl, no OkHttp); `AddRtspSourceViewModel` parses pasted `rtsp://user:pass@host` into separate fields, drops the raw paste immediately, rebuilds a userinfo-free display URL, auto-names (host token / «RTSP N»), maps every `RtspError` onto `ProbeErrorText` 1:1, writes NOTHING on any probe failure, guards double-tap with an in-flight flag, and keeps the edit-mode blank-password = KEEP contract; 13 behavior tests.
- Task 3: `CameraListViewModel` merges RTSP rows after cloud cameras in every settled state (they survive `replaceAll(empty)` AND render as Content+staleError when the cloud half fails — D-09); `CameraListScreen` got the FAB «+», the RTSP AssistChip badge with cloud-only attributes suppressed, long-press Изменить/Удалить routed away from the debug probe with a confirm dialog, and the four-field probe-gated dialog with the «Соединение не зашифровано (rtsp://)» warning line (D-14); `network_security_config.xml` wired into `<application>` (raw sockets bypass it by design — HTTP-stack insurance, documented in the XML header).

## Task Commits

Each task was committed atomically:

1. **Task 1: Transport registration** - `0ce3929` (feat)
2. **Task 2: Add/Edit dialog VM (TDD)** - `aa64ebd` (test RED) → `94c5cf8` (feat GREEN)
3. **Task 3: List UI merge + dialog + cleartext config** - `b843e36` (feat)
4. **GRACE completeness** - `442d173` (docs: MODULE_MAP for RtspModule)

**Plan metadata:** this commit (docs: SUMMARY + STATE/ROADMAP)

## Files Created/Modified
- `app/src/main/java/com/yicamalt/rtsp/RtspLinkFactory.kt` - RTSP CameraLinkFactory + registry (new)
- `app/src/main/java/com/yicamalt/rtsp/RtspCredentialsSource.kt` - composing credentials port (new)
- `app/src/main/java/com/yicamalt/rtsp/RtspModule.kt` - Hilt rebind + config/provide module (new)
- `app/src/main/java/com/yicamalt/rtsp/RtspProbe.kt` - D-05 availability gate (new)
- `app/src/main/java/com/yicamalt/ui/cameras/AddRtspSourceViewModel.kt` - form state/probe orchestration (new)
- `app/src/test/java/com/yicamalt/rtsp/RtspLinkFactoryTest.kt` - 11 behaviors (new)
- `app/src/test/java/com/yicamalt/ui/cameras/AddRtspSourceViewModelTest.kt` - 13 behaviors (new)
- `app/src/main/res/xml/network_security_config.xml` - cleartext base-config (new)
- `app/src/main/java/com/yicamalt/camera/P2pCredentials.kt` - TransportType.RTSP member
- `app/src/main/java/com/yicamalt/camera/CameraModule.kt` - old credentials-source bind removed (rebound in RtspBindsModule)
- `app/src/main/java/com/yicamalt/camera/CameraRegistry.kt` - open class/methods (delegate stays production binding)
- `app/src/main/java/com/yicamalt/p2p/TransportLinkFactory.kt` - RTSP dispatch branch
- `app/src/main/java/com/yicamalt/p2p/tnp/TnpLinkFactory.kt` - FailedLink public
- `app/src/main/java/com/yicamalt/rtsp/{RtspTypes,RtspClient,RtspSourcesRepository,RtspCredentialStore}.kt` - ProbeErrorText / probeMode / open seams / test view
- `app/src/main/java/com/yicamalt/ui/cameras/{CameraListViewModel,CameraListScreen}.kt`, `AppShellScreen.kt`, `AndroidManifest.xml` - merge/UI/cleartext wiring
- `app/src/test/java/com/yicamalt/p2p/TransportLinkFactoryTest.kt`, `ui/cameras/CameraListViewModelTest.kt` - RTSP dispatch + 5 merge suites

## Decisions Made
- Front-door credentials routing kept exactly per RESEARCH Q6: `P2pCredentials(deviceId, p2pId="", transport=RTSP, password=<store>, initString/licenseKey=null, p2pEncrypt=false, transportVerified=true, ptzSupported=false)` — DefaultMediaSession fail-open gives snapshot/rec/grid for free (D-13 dependency confirmed at the type level).
- RTSP rows report `online = true` (neutral — unknown until stream; offline alerting deferred as RTSP-OFFLINE-01 per CONTEXT deferred list).
- rtsps:// probes answer `Protocol("rtsps-unsupported")` instead of a confusing connect error (TLS out of scope per ROADMAP).

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 4-lite - Architecture refinement] Credentials delegate requested concretely, not via the port**
- **Found during:** Task 1 (Hilt graph compile)
- **Issue:** The plan text binds P2pCredentialsSource → RtspCredentialsSource while RtspCredentialsSource injects the same port type for delegation — Dagger rejects that as a MissingBinding/delegation cycle (`hiltJavaCompileDebug` failed).
- **Fix:** `RtspCredentialsSource` requests the concrete `CameraRegistry` (its own class, no indirection through the rebound port); CameraRegistry made `open` with open port methods so the counting fake can subclass it (RtspPersistenceTest precedent).
- **Files modified:** rtsp/RtspCredentialsSource.kt, camera/CameraRegistry.kt
- **Verification:** `:app:hiltJavaCompileDebug` exit 0; all live/grid/supervisor regression suites green unmodified (T-13-13 gate).
- **Committed in:** 0ce3929

**2. [Rule 3 - Blocking] CoroutineDispatcher provider missing for RtspSourcesRepository under DI**
- **Found during:** Task 1 (first full build)
- **Issue:** The repository's injected `io: CoroutineDispatcher` parameter had no @Provides anywhere (default arg invisible to Dagger) — MissingBinding.
- **Fix:** `provideRtspIoDispatcher()` added to RtspConfigModule (Dispatchers.IO).
- **Files modified:** rtsp/RtspModule.kt
- **Verification:** Graph compiles; runtime path exercised by VM/factory tests.
- **Committed in:** 0ce3929

**3. [Rule 1 - Bug] Edit prefill showed the stored username where none should appear**
- **Found during:** Task 3 (merge-suite run surfaced the Task 2 RED assertion conflict)
- **Issue:** startEdit prefilled username from the domain value, but the screen layer only has the DISPLAY url (no userinfo, D-03) — inconsistent keep-semantics between the two entry paths.
- **Fix:** Both variants leave login/password blank = keep-at-store boundary; typed values replace (documented in the contract).
- **Files modified:** ui/cameras/AddRtspSourceViewModel.kt, AddRtspSourceViewModelTest.kt
- **Verification:** behavior test 4 green; repository null=KEEP contract honored.
- **Committed in:** b843e36

**4. [Rule 3 - Blocking] Robolectric-in-Jupiter attempt for the merge suites hung**
- **Found during:** Task 3 (CameraListViewModelTest conversion)
- **Issue:** Booting the Room sandbox lazily inside Jupiter methods reproduced the 13-03 finding (vintage-runner thread only) — UninitializedPropertyAccess/InvalidTestClassError cascades.
- **Fix:** Merge suites ride an `RtspSourcesRepository` flow-double (class/list/delete made `open`) instead of a real second DB; DB persistence is already proven by RtspPersistenceTest.
- **Files modified:** rtsp/RtspSourcesRepository.kt, ui/cameras/CameraListViewModelTest.kt
- **Verification:** 35 ui.cameras tests green; full suite green under `--rerun-tasks`.
- **Committed in:** b843e36

**5. [Rule 1 - Bug] One transient failure in EventMediaRepositoryTest purge test**
- **Found during:** Plan verification (full-suite run 1)
- **Issue:** `purge deletes thumbs older than 30 days` failed once in the first `--rerun-tasks` pass; unrelated package (Phase 9 event cache TTL vs wall clock), untouched by this plan.
- **Fix:** None needed — isolated rerun and the second forced full `--rerun-tasks` pass were both green (1280/1280); consistent with the known flaky/tooling trap noted in 13-02/13-03 summaries.
- **Files modified:** none
- **Verification:** final aggregate: 1280 tests, 0 failures, 2 skipped.
- **Committed in:** n/a (process note)

---

**Total deviations:** 5 (2 architectural/Dagger fixes, 2 test-harness adaptations, 1 flaky-noise confirmation)
**Impact on plan:** No new dependencies, no scope creep; the port rebinding works exactly as RESEARCH Q6 intended with the cycle-free concrete delegate. The dialog remains the single source of add-flow truth.

## Issues Encountered
- Two commits required mid-task visibility changes (`FailedLink` internal→public, several classes→open) — all recorded above; each is a documented seam, not a behavior change.
- Windows Gradle daemon staleness behaved again (results looked impossible once); every final verification used `--rerun-tasks`.

## Verification Evidence
1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.p2p.TransportLinkFactoryTest" --tests "com.yicamalt.rtsp.*"` → BUILD SUCCESSFUL (TransportLinkFactory 4, RtspLinkFactory 11, rtsp core 40+5)
2. `... :app:testDebugUnitTest --tests "com.yicamalt.ui.cameras.AddRtspSourceViewModelTest"` → 13/13 green incl. `--rerun-tasks`
3. `... :app:testDebugUnitTest --tests "com.yicamalt.ui.cameras.*" :app:assembleDebug` → BUILD SUCCESSFUL (35 tests)
4. Full gate `... :app:testDebugUnitTest :app:assembleDebug --rerun-tasks` → BUILD SUCCESSFUL, 1280 tests / 0 failures / 2 skipped, APK packaged
5. Grep gates: manifest contains `networkSecurityConfig="@xml/network_security_config"`; res/xml file contains `cleartextTrafficPermitted="true"`; CameraListScreen has FloatingActionButton(Icons.Filled.Add) + badge branch on `TransportType.RTSP` + long-press routes rtsp rows away from the probe; NO Timber call under ui/cameras or rtsp interpolates a password/userinfo variable (scripted scan across all lines incl. multiline calls); `git diff 3a091cc..HEAD -- app/build.gradle.kts libs.versions.toml gradle` empty (T-13-SC)
6. GRACE markup: MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY present in all new runtime files and both new test files; CameraListScreen/CameraListViewModel CHANGE_SUMMARY bumped

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 13-05 consumes the completed routing (AuthFailed→edit-source deep link now has a real edit entry point: AddRtspSourceDialog editId variant; linkErrorMessage RTSP cases; grid merged tiles read the same rows).
- knowledge-graph.xml sync deliberately deferred to 13-06 (plan `<output>` note).
- Device-UAT (13-06): real-camera probe UX (unreachable/401/bad-url texts), REC bonus D-13 end-to-end, MIUI cleartext sanity.
- No blockers.

## Self-Check: PASSED

- All 8 key-files.created exist on disk; working tree clean except untracked tmp-nettest/ (never committed).
- `git log --grep="13-04"` returns 5 task commits + this docs commit.
- TDD gate compliance: RED `aa64ebd` precedes GREEN `94c5cf8`.
- Acceptance criteria re-verified post-hoc (gates above); plan-level `<verification>` items 1 and 3 pass (item 2 optional device smoke belongs to 13-06).

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-05*
