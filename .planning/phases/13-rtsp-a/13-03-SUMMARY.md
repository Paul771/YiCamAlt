---
phase: 13-rtsp-a
plan: 03
subsystem: rtsp-persistence
tags: [room, encrypted-shared-preferences, hilt, robolectric, ksp-schema-export, logout-survival]

# Dependency graph
requires:
  - phase: 13-rtsp-a (plan 13-02)
    provides: RtspClient/RtspCameraLink (factory seam onClosed), deviceId convention consumed by 13-04/13-05
  - phase: 02-camera-list
    provides: CameraRegistry.clearSignedOutData — the real logout wipe scenario_4 runs against it
  - phase: 01-foundation
    provides: EncryptedP2pCredentialStore Keystore pattern mirrored (new file, per-key API)
provides:
  - RtspSourceDatabase (yicamalt_rtsp.db v1, zero destructive-migration calls) + RtspSourceEntity/Dao
  - RtspCredentialStore / EncryptedRtspCredentialStore (prefs file yicamalt_rtsp, rtsp: key prefix, per-key put/remove) + InMemoryRtspCredentialStore
  - RtspSourcesRepository facade (add/update/delete/list/credentialsFor, deviceId = rtsp:<uuid>, display URL without userinfo)
  - room.schemaLocation KSP config; committed schemas for RtspSourceDatabase v1 AND YiDatabase v4
  - RtspPersistenceTest: JVM proof that p2p replaceAll(emptyList()) and the real registry logout wipe cannot reach RTSP data
affects: 13-04 (add-flow VM consumes repository + TransportType.RTSP enum member lands there), 13-05 (credentialsFor merge)

# Tech tracking
tech-stack:
  added: [] # zero new dependencies — Room/security-crypto/Hilt already in the stack (T-13-SC accept)
  patterns:
    - second RoomDatabase instance for user-owned data, isolated from the cache DB's destructive fallback
    - dedicated encrypted prefs file per secret domain with per-key API (no bulk clear on write paths)
    - structural source-grep assertions inside tests (putPassword path contains no .clear())

key-files:
  created:
    - app/src/main/java/com/yicamalt/rtsp/RtspSourceEntity.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspSourceDao.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspSourceDatabase.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspCredentialStore.kt
    - app/src/main/java/com/yicamalt/rtsp/RtspSourcesRepository.kt
    - app/src/test/java/com/yicamalt/rtsp/RtspPersistenceTest.kt
    - app/schemas/com.yicamalt.rtsp.RtspSourceDatabase/1.json
    - app/schemas/com.yicamalt.database.YiDatabase/4.json
  modified:
    - app/build.gradle.kts # +9 lines only: top-level ksp { arg("room.schemaLocation", ...) } block

key-decisions:
  - "Separate DB file yicamalt_rtsp.db instead of Migration(4,5)+strict fallback (orchestrator decision 1): the YiDatabase destructive fallback physically cannot touch another file, and future cache bumps can never wipe user sources"
  - "update(password=null) = KEEP existing secret, password=\"\" = CLEAR — documented contract so the edit form can leave the field untouched vs deliberately empty"
  - "RtspPersistenceTest rides JUnit4 + RobolectricTestRunner (vintage engine) exactly like YiDatabaseTest — Robolectric 4.11.1 has no Jupiter sandbox support"
  - "parseRtspUrl normalizes default ports out of the display URL and percent-decodes userinfo; rtsps default 322 reserved value kept consistent with parse"

patterns-established:
  - "User-owned tables live ONLY in RtspSourceDatabase; adding a table there requires an explicit Migration + committed schema JSON (enforced by the missing destructive fallback)"
  - "Secret stores get their own prefs file + per-key API; any store whose writes go through replaceAll-style bulk clear is cloud-cache-only"

requirements-completed: [RTSP-01, RTSP-03]

# Metrics
duration: 21min
completed: 2026-12-05
---

# Phase 13 Plan 03: RTSP Persistence Layer Summary

**Second Room database (yicamalt_rtsp.db v1) with zero destructive-migration calls plus a dedicated per-key EncryptedSharedPreferences file (yicamalt_rtsp) behind an RtspSourcesRepository facade — proven at JVM level by running the real CameraRegistry logout wipe and a p2p replaceAll(emptyList()) against it while the RTSP row and secret stay readable.**

## Performance

- **Duration:** ~21 min (this executor segment; base 095eeed → metadata commit)
- **Started:** 2026-12-05T10:31Z (UTC)
- **Completed:** 2026-12-05T10:55Z (UTC)
- **Tasks:** 2 (Task 1 auto, Task 2 TDD RED→GREEN)
- **Files:** 8 created, 1 modified (build.gradle.kts +9 lines)

## Accomplishments
- `RtspSourceEntity`/`RtspSourceDao`/`RtspSourceDatabase`: rtsp_sources (id UUID PK, name, scheme, host, port, path, username, timestamps — NO password column, D-04/SEC-04); DAO has no bulk-wipe method by design; Hilt module builds the file WITHOUT any fallbackToDestructiveMigration-family call (T-13-08)
- `RtspCredentialStore`: interface + `EncryptedRtspCredentialStore` mirroring the P2pCredentialStore MasterKey/AES256_SIV/GCM setup into its OWN prefs file `yicamalt_rtsp` with `rtsp:` key prefix and strictly per-key put/remove — the RESEARCH Q5#5 replaceAll-clears-the-file trap is closed by construction (T-13-07); `InMemoryRtspCredentialStore` twin for JVM tests
- `RtspSourcesRepository`: URL parse/build without userinfo (D-03), add/update/delete pairing (row first, secret last), update password null=KEEP / ""=CLEAR semantics, `deviceId = rtsp:<uuid>` convention, `credentialsFor(deviceId)` helper for plan 13-05's source-of-truth merge
- Schema export fixed (RESEARCH Q5#3 latent gap): `ksp { arg("room.schemaLocation", "$projectDir/schemas") }`; committed `app/schemas/com.yicamalt.rtsp.RtspSourceDatabase/1.json` (contains `"tableName": "rtsp_sources"`) and the now-exported `YiDatabase/4.json` reference
- `RtspPersistenceTest` 5/5 green incl. scenario_4 which constructs the REAL `CameraRegistry` (FakeCameraDao + InMemoryP2pCredentialStore + FakeEventCache) and calls `clearSignedOutData()` — cameras/p2p/events wiped, RTSP row and secret untouched

## Task Commits

1. **Task 1: schema config + entity/DAO/database/module** - `916f0a0` (feat) + `4bfe371` (docs: grep-gate-clean comment wording)
2. **Task 2 RED: failing persistence suite** - `dbb50af` (test)
3. **Task 2 GREEN: credential store + repository, suite passes** - `41369a2` (feat)
4. **Schema reference commit** - `56ee6ca` (chore: YiDatabase v4 JSON exported as a side effect of the KSP fix)

**Plan metadata:** this commit (docs: SUMMARY + STATE/ROADMAP)

## Files Created/Modified
- `app/build.gradle.kts` - top-level ksp block enabling room.schemaLocation (+9 lines, minimal diff)
- `app/src/main/java/com/yicamalt/rtsp/RtspSourceEntity.kt` - rtsp_sources row, flag-only toString (host=██)
- `app/src/main/java/com/yicamalt/rtsp/RtspSourceDao.kt` - observeAll/getById/insert(ABORT)/update/deleteById
- `app/src/main/java/com/yicamalt/rtsp/RtspSourceDatabase.kt` - v1 DB + RtspDatabaseModule (no destructive fallback)
- `app/src/main/java/com/yicamalt/rtsp/RtspCredentialStore.kt` - encrypted per-key secret store, prefs file yicamalt_rtsp
- `app/src/main/java/com/yicamalt/rtsp/RtspSourcesRepository.kt` - CRUD facade + URL parse/build + credentialsFor
- `app/src/test/java/com/yicamalt/rtsp/RtspPersistenceTest.kt` - 5 survival scenarios (JUnit4 vintage + Robolectric)
- `app/schemas/com.yicamalt.rtsp.RtspSourceDatabase/1.json`, `app/schemas/com.yicamalt.database.YiDatabase/4.json` - exported schemas

## Decisions Made
- Separate DB over Migration(4,5) (plan's orchestrator decision 1 executed as written).
- update() password semantics null=keep / blank=clear, matching how an edit form distinguishes "didn't touch the field" from "removed the password".
- Test engine: JUnit4 annotations + `@RunWith(RobolectricTestRunner::class)` (the repo precedent for Room/Context tests; the Jupiter engine does not boot the Robolectric sandbox). Manual beforeTest bridging was tried first and reverted.
- Percent-decoded userinfo in parseRtspUrl (URL-encoded passwords are common in camera UIs); raw values never logged.

## Deviations from Plan

### Auto-fixed Issues

**1. [Rule 1 - Bug] ksp { arg(...) } placement failed script compilation when nested inside dependencies {}**
- **Found during:** Task 1 (schema export config)
- **Issue:** The plan text suggested "inside the existing ksp scope"; Gradle Kotlin DSL resolves top-level `ksp { arg(...) }` to the KspExtension only outside `dependencies {}` — the first two placements produced "Unresolved reference: arg".
- **Fix:** Placed the block at top level between BLOCK_VERIFY_RELEASE_SIGNING and dependencies; diff stays +9 lines.
- **Files modified:** app/build.gradle.kts
- **Verification:** :app:kspDebugKotlin BUILD SUCCESSFUL; both schema JSONs appear on disk.
- **Committed in:** 916f0a0

**2. [Rule 2 - Missing Critical] Committed YiDatabase v4 schema appeared after --rerun-tasks**
- **Found during:** Plan verification step 2
- **Issue:** Enabling room.schemaLocation also exports the pre-existing cache DB schema; the first run left it untracked (only the rtsp JSON had been staged).
- **Fix:** Committed app/schemas/com.yicamalt.database.YiDatabase/4.json explicitly — RESEARCH Q5#3 asks for the v4 reference too ("закоммитить v4+v5 JSON").
- **Files modified:** app/schemas/com.yicamalt.database.YiDatabase/4.json
- **Verification:** git ls-files shows both schema trees; working tree clean afterwards.
- **Committed in:** 56ee6ca

**3. [Rule 3 - Blocking] Robolectric did not boot under the Jupiter engine (RED tests errored "No instrumentation registered")**
- **Found during:** Task 2 GREEN
- **Issue:** Initial test used org.junit.jupiter annotations; Robolectric 4.11.1 only instruments classes run by its JUnit4 runner (repo precedent: YiDatabaseTest uses @RunWith(RobolectricTestRunner::class) + org.junit).
- **Fix:** Converted lifecycle/assertions to JUnit4/vintage (same as every other Room test in the repo).
- **Files modified:** app/src/test/java/com/yicamalt/rtsp/RtspPersistenceTest.kt
- **Verification:** 5/5 pass; full forced rerun green.
- **Committed in:** 41369a2

**4. [Rule 1 - Bug] Display-URL fixture expected the explicit default port**
- **Found during:** Task 2 GREEN (scenario_1)
- **Issue:** buildDisplayUrl normalizes :554 away for rtsp (intended behavior); the assertion demanded rtsp://host:554/path.
- **Fix:** Test expectation aligned to the canonical scheme://host/path form; non-default ports still render (covered by the parse/port logic and scenario_2 URLs).
- **Files modified:** app/src/test/java/com/yicamalt/rtsp/RtspPersistenceTest.kt
- **Verification:** scenario_1 green.
- **Committed in:** 41369a2

---

**Total deviations:** 4 auto-fixed (2 tooling/placement bugs, 1 missing artifact, 1 test-expectation alignment)
**Impact on plan:** No production-code scope change; YiDatabase/DatabaseModule untouched (diff gate empty). One extra committed schema file strengthens migration safety.

## Issues Encountered
- One `--rerun-tasks` execution of the combined three-package command failed in `:app:hiltJavaCompileDebugUnitTest` with no error detail; the identical task re-run immediately succeeded and the whole combined command re-ran fully green (36 tasks executed, 165 tests, 0 failures) — consistent with the known stale/flaky-build-tooling trap noted in 13-01/13-02 summaries; not re-investigated per instructions.
- The AC2b grep gate ("fallbackToDestructiveMigration ABSENT in that file") initially matched two explanatory comments; comments were rephrased (commit 4bfe371) so the literal token appears nowhere in RtspSourceDatabase.kt while the invariant stays documented. Verified Room 2.6.1 via javap: none of the three fallback methods carries @Deprecated (the docs page marks only the Java-side overload deprecated in 2.7+), so no API substitution was needed.

## Verification Evidence
1. `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.rtsp.*"` → BUILD SUCCESSFUL; `--rerun-tasks` full recompilation: DigestAuth 7, SdpParser 7, RtpDepacketizer 8, RtspClient 7, RtspCameraLink 6, **RtspPersistence 5** = 40 tests / 0 failures
2. Regression gates: `--tests "com.yicamalt.camera.*"` (111 tests incl. CameraRegistryCredentialsTest 24, CameraRegistryModuleTest 24) + `--tests "com.yicamalt.database.*"` (YiDatabaseTest 14) green, also under the combined `--rerun-tasks` run (exit 0)
3. `git diff 095eeed..HEAD -- app/src/main/java/com/yicamalt/database/` → empty (YiDatabase/DatabaseModule untouched)
4. Grep gates: `yicamalt_rtsp.db` present / destructive-fallback token absent in RtspSourceDatabase.kt; `"yicamalt_rtsp"` literal present and no `.clear()` inside the putPassword path in RtspCredentialStore.kt (asserted twice: shell + in-test structural read of the source file); entity has no password/pass/token field (PRAGMA column list asserted in scenario_1)
5. `app/schemas/com.yicamalt.rtsp.RtspSourceDatabase/1.json` committed with `"tableName": "rtsp_sources"`; dependency diff: build.gradle.kts +9 lines only, libs.versions.toml untouched, zero new packages (T-13-SC)
6. GRACE markup: MODULE_CONTRACT/MODULE_MAP/CHANGE_SUMMARY + START_BLOCK anchors in all 5 runtime files and the test file (6/6 files carry START_MODULE_CONTRACT)

## User Setup Required
None - no external service configuration required.

## Next Phase Readiness
- Plan 13-04 consumes: `RtspSourcesRepository.add/update/delete/list` behind the probe gate (D-05: probe BEFORE add()), `TransportType.RTSP` enum addition (its declared write scope — deliberately NOT touched here), and the `rtsp:<uuid>` deviceId convention.
- Plan 13-05 consumes `credentialsFor(deviceId)` for the P2pCredentialsSource composition merge (registry + rtsp repo by prefix).
- Device-UAT note: EncryptedSharedPreferences Keystore behavior is verified on-device (Phase 1 precedent); JVM covers the API shape and isolation only.
- No blockers.

## Self-Check: PASSED

- All 8 key-files.created exist on disk; `git status` clean except untracked tmp-nettest/ (left as instructed).
- `git log --grep="13-03"` returns 5 commits (2 feat + 1 docs + 1 test RED + 1 chore).
- TDD gate compliance: RED `dbb50af` precedes GREEN `41369a2`.
- Acceptance criteria re-verified post-hoc (gates above); plan-level `<verification>` items 1–3 all pass.

---
*Phase: 13-rtsp-a*
*Completed: 2026-12-05*
