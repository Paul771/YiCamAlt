---
phase: 09-lokalnye-uvedomleniya-o-sobytiyah
plan: 01
subsystem: push-and-event-storage
tags: [workmanager, hilt-work, notifications, room, debt-01]
requires:
  - M-EVENT (AlertSyncService)
  - M-LOCAL-DB (EventDao)
  - M-CONFIG (SettingsStore)
  - M-AUTH (AuthRepository, SessionSource)
  - M-CAMERA-LIST (CameraListPort)
provides:
  - WorkManager 2.9.1 + Hilt-Work 1.2.0 initialization in YiCamAltApp
  - EventPollWorker + EventPollScheduler + EventNotifier (NOTF-02)
  - EventDao.since(sinceMs) incremental watermark query
  - SettingsStore notification & poll status keys
  - EventMediaFiles.wipeAll(): Boolean + EventCacheCleaner failure reporting (DEBT-01)
affects:
  - 09-02 (NotificationPolicy, QuietHours, Settings UI, MainActivity deep-link)
  - 09-03 (MIUI onboarding & polling status UI)
tech-stack:
  added:
    - androidx.work:work-runtime-ktx:2.9.1
    - androidx.hilt:hilt-work:1.2.0
    - androidx.hilt:hilt-compiler:1.2.0 (ksp)
    - androidx.work:work-testing:2.9.1 (testImplementation)
  patterns:
    - Configuration.Provider with HiltWorkerFactory + WorkManagerInitializer removed from AndroidManifest
    - Value-free PendingIntent (open_tab=events) and count/boolean-only Timber logs
    - PollSchedulerPort interface in AuthRepository for logout cancellation without breaking unit tests
key-files:
  created:
    - app/src/main/java/com/yicamalt/push/EventNotifier.kt
    - app/src/main/java/com/yicamalt/push/EventPollWorker.kt
    - app/src/main/java/com/yicamalt/push/EventPollScheduler.kt
    - app/src/test/java/com/yicamalt/push/EventPollWorkerTest.kt
    - app/src/test/java/com/yicamalt/event/EventMediaFilesTest.kt
  modified:
    - app/build.gradle.kts
    - app/src/main/AndroidManifest.xml
    - app/src/main/java/com/yicamalt/YiCamAltApp.kt
    - app/src/main/java/com/yicamalt/database/EventDao.kt
    - app/src/main/java/com/yicamalt/config/SettingsStore.kt
    - app/src/main/java/com/yicamalt/auth/AuthRepository.kt
    - app/src/main/java/com/yicamalt/event/EventMediaFiles.kt
    - app/src/main/java/com/yicamalt/event/EventCacheCleaner.kt
    - app/src/test/java/com/yicamalt/test/FakeEventCache.kt
decisions:
  - Added PollSchedulerPort + NoPollSchedulerPort in AuthRepository.kt and bound EventPollScheduler in PushModule so AuthRepository.logout() cancels WorkManager polling while keeping existing AuthRepositoryTest constructor calls unchanged.
  - Added FakeEventDao.since(sinceMs) in FakeEventCache.kt to implement the new EventDao.since() abstract method.
metrics:
  tasks: 2
  completed_date: 2026-12-01
  commits: pending (git index.lock permission denied in subagent sandbox; parent commit required)
status: complete
---

# Phase 9 Plan 1: Local Event Polling Tracer & DEBT-01 Summary

**WorkManager 2.9.1 + Hilt-Work 1.2.0 background event polling pipeline (`EventPollWorker`, `EventPollScheduler`, `EventNotifier`, `EventDao.since()`) and verified media cache wipe (`DEBT-01`).**

## What Was Built

### Task 1: End-to-End Local Event Polling & Notification Slice (`NOTF-02`)
- **Gradle & Manifest (`app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`):** Added `work-runtime-ktx:2.9.1`, `hilt-work:1.2.0`, `ksp("androidx.hilt:hilt-compiler:1.2.0")`, and `work-testing:2.9.1` (no FCM or Firebase dependencies). Disabled default `androidx.work.WorkManagerInitializer` via `tools:node="remove"` under `InitializationProvider`.
- **Application (`YiCamAltApp.kt`):** Implemented `Configuration.Provider` using `@Inject lateinit var workerFactory: HiltWorkerFactory` and scheduled `eventPollScheduler.ensureScheduled()` after `super.onCreate()` when `sessionSource.currentSession() != null` and `settingsStore.isNotificationsEnabled()`.
- **Database & Settings (`EventDao.kt`, `SettingsStore.kt`):** Added `EventDao.since(sinceMs: Long): List<EventEntity>` ordered ascending by `time_ms`. Extended `SettingsStore`, `PrefsSettingsStore`, and `InMemorySettingsStore` with `isNotificationsEnabled`/`setNotificationsEnabled`, `getLastNotifiedMs`/`setLastNotifiedMs`, and `getLastPollMs`/`getLastPollResult`/`setLastPollStatus`.
- **Notifier (`EventNotifier.kt`):** `@Singleton` creating idempotent channel `yicamalt_events` (`IMPORTANCE_DEFAULT`), checking `POST_NOTIFICATIONS` on API 33+ and `NotificationManagerCompat.areNotificationsEnabled()`, resolving camera labels via `CameraListPort.cachedCameras()` (fallback `"Камера"`), building a value-free `PendingIntent` (`open_tab = "events"`), and logging counts/booleans only via `[Push][notify][BLOCK_SHOW_NOTIFICATION]`.
- **Worker, Scheduler & Logout (`EventPollWorker.kt`, `EventPollScheduler.kt`, `AuthRepository.kt`):** `@HiltWorker` `EventPollWorker` guards on session and notification toggle, initializes watermark on first run (`maxOf(nowMs, eventDao.newestTime() ?: 0L)`) to prevent historical spam, calls `AlertSyncService.refresh()`, queries `EventDao.since(watermarkMs)`, advances watermark, notifies via `EventNotifier`, and records poll status. `EventPollScheduler` enqueues 15-min `PeriodicWorkRequest` (`NetworkType.CONNECTED`, `ExistingPeriodicWorkPolicy.KEEP`), exposes `cancel()` and `observeWorkInfo()`, and is invoked from `AuthRepository.logout()` via `PollSchedulerPort`.

### Task 2: `DEBT-01` — Media Cache Wipe Verification
- **`EventMediaFiles.kt`:** Updated `wipeAll()` to return `Boolean` (`thumbsOk && clipsOk`), logging `Timber.w("[EventMedia][wipe][BLOCK_WIPE_ALL] wiped=false thumbsOk=%s clipsOk=%s", thumbsOk, clipsOk)` when either `deleteRecursively()` returns `false`.
- **`EventCacheCleaner.kt`:** Updated `wipeAll()` to check the `Boolean` returned by `files.wipeAll()` and log `files=ok` or `files=failed` in `[Event][wipe][BLOCK_WIPE_FILES]`.

## Deviations from Plan

### Auto-fixed Issues
1. **[Rule 3 - Blocking] Added `since()` to `FakeEventDao`**
   - **Found during:** Task 1 test compilation (`:app:compileDebugUnitTestKotlin`).
   - **Issue:** Adding abstract `since(sinceMs: Long)` to `EventDao` caused `FakeEventDao` in `app/src/test/java/com/yicamalt/test/FakeEventCache.kt` to fail compilation.
   - **Fix:** Implemented `override fun since(sinceMs: Long): List<EventEntity>` in `FakeEventDao`.
   - **Files modified:** `app/src/test/java/com/yicamalt/test/FakeEventCache.kt`

2. **[Rule 2 - Design] Introduced `PollSchedulerPort` in `AuthRepository.kt`**
   - **Found during:** Task 1 implementation.
   - **Issue:** Direct `EventPollScheduler` injection into `AuthRepository` would require Android `Context` in unit tests that construct `AuthRepository` directly.
   - **Fix:** Added `PollSchedulerPort` + `NoPollSchedulerPort` default in `AuthRepository.kt` and bound `EventPollScheduler` in `PushModule` (`EventPollScheduler.kt`).

## Verification Results

- `powershell -NoProfile -ExecutionPolicy Bypass -File tools/gradle.ps1 :app:testDebugUnitTest --tests "com.yicamalt.push.EventPollWorkerTest" --tests "com.yicamalt.event.EventMediaFilesTest" --tests "com.yicamalt.event.ForbiddenEndpointsTest" :app:assembleDebug` -> **BUILD SUCCESSFUL**
  - `EventPollWorkerTest`: **4 tests, 0 failures, 0 errors, 0 skipped**
  - `EventMediaFilesTest`: **3 tests, 0 failures, 0 errors, 0 skipped**
  - `ForbiddenEndpointsTest`: **3 tests, 0 failures, 0 errors, 0 skipped**
  - `:app:assembleDebug`: **PASSED** (`vendor natives: OK (8 libs, manifest match)`)
- Git commit: **Pending parent commit** (`git add` / `git commit` failed in subagent sandbox with `fatal: Unable to create 'E:/Dev/YiCamAlt/.git/index.lock': Permission denied`).

## Known Stubs

None.

## Self-Check: PASSED

All created and modified files exist on disk and all targeted tests and `:app:assembleDebug` passed after the final edit.
