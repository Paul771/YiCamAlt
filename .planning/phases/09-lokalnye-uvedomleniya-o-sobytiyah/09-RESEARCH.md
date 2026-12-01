# Phase 9: Локальные уведомления о событиях - Research

**Researched:** 2026-12-01
**Domain:** Android background polling (WorkManager 2.9.1 + Hilt), local notifications (API 26–34), Compose deep-linking, per-camera & quiet-hours settings, MIUI/HyperOS autostart/battery onboarding, file deletion verification (`DEBT-01`)
**Confidence:** HIGH (codebase verified directly; WorkManager 2.9.1 / Hilt 1.2.0 / MIUI intent patterns verified against Android docs)

## Summary

Phase 9 delivers local event notifications without vendor push (no FCM, never `/v5/alert/push_prop`), per-camera notification toggles, quiet hours, notification deep-linking to the Events tab, MIUI autostart/battery onboarding with polling status visibility, and the `DEBT-01` fix for `EventMediaFiles.wipeAll()`.

The codebase already has almost all building blocks in place:
- `AlertSyncService.refresh()` (`M-EVENT`) already performs single-flight, 5-minute-gated (`RefreshGate`), account-safe incremental sync of `GET v2/alert/list` into Room `EventDao` (`YiDatabase` v3) and triggers preview prefetching.
- `AndroidManifest.xml` already declares `android.permission.POST_NOTIFICATIONS` (line 6), `compileSdk = 34`, `minSdk = 26`, `targetSdk = 34` (`app/build.gradle.kts:33-38`).
- `SettingsStore` (`PrefsSettingsStore` backed by `SharedPreferences` `"yicamalt_settings"`) and `AppMetaDao` (`app_meta` Room table) already exist, so no Room schema migration (v3 → v4) is required for notification preferences or polling watermarks/status.
- `AppShellScreen` (`ui/shell/AppShellScreen.kt`) manages the 3 tabs (`ShellTab.Cameras`, `ShellTab.Settings`, `ShellTab.Events`) via `selected: Int` state inside `MainActivity` (`@AndroidEntryPoint`), which currently has no `onNewIntent` / intent-extra handling for notification deep-links.

**Primary recommendation:** Re-scope `M-PUSH` (currently a `planned` FCM stub in `docs/development-plan.xml:588-623`) into a two-tier local polling & notification engine (`androidx.work:work-runtime-ktx:2.9.1` + `androidx.hilt:hilt-work:1.2.0` + `ksp("androidx.hilt:hilt-compiler:1.2.0")`) backed by `AlertSyncService.refresh()`, an `EventDao.since(sinceMs)` watermark query, a pure `NotificationPolicy` (per-camera filter + quiet-hours math), `EventNotifier` (`NotificationManagerCompat` + `PendingIntent` to `MainActivity` with `launchMode="singleTop"`), and `NotificationSettingsStore` extending `SettingsStore` / `SharedPreferences`.

<phase_requirements>
## Phase Requirements

| ID | Description | Research Support |
|----|-------------|------------------|
| NOTF-02 | User receives a local notification when a new cloud event arrives (periodic local polling ≥15 min, WorkManager 2.9.1, no vendor push) | `WorkManager 2.9.1` `PeriodicWorkRequest` (15-min minimum interval, `NetworkType.CONNECTED`) + `HiltWorker` calling `AlertSyncService.refresh()` and `EventDao.since(watermarkMs)` + `EventNotifier` (`NotificationChannel` + `POST_NOTIFICATIONS` check on API 33+). In-app tier via existing `EventsViewModel.onTabEntered()` / optional foreground poll. |
| NOTF-03 | User can toggle event notifications per camera and configure quiet hours | Persist `notifications_enabled`, per-camera disabled/enabled set, `quiet_hours_enabled`, `quiet_start_min`, `quiet_end_min` in `SettingsStore` (`SharedPreferences`); pure `QuietHours.isQuiet(localTime, startMin, endMin)` supporting overnight spans (e.g., 23:00–07:00); UI section in `SettingsScreen` + `SettingsViewModel` reading `CameraListPort.cachedCameras()`. |
| NOTF-04 | Tapping a notification opens the app on the events feed | `MainActivity` `android:launchMode="singleTop"` + `onNewIntent` + `Intent` extra (`EXTRA_OPEN_TAB = "events"`, value-free — no `deviceId` or `eventKey` in `Intent` extras or `Bundle` per SEC-01/SEC-04); `MainActivity` passes `initialTab` / `openEventsTrigger` into `AppShellScreen` to switch `selected` to `ShellTab.Events.ordinal` (2). |
| NOTF-05 | First-run guidance explains the MIUI autostart/battery settings required for reliable background polling | `M-ONBOARDING` (`MiuiOnboardingDialog` or first-run sheet when `loggedIn` and `!settings.isMiuiOnboardingDone()`), detecting `Build.MANUFACTURER.equals("xiaomi", ignoreCase = true)`, deep-linking to `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity` and `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with `try/catch` fallback to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`; polling status (`lastPollMs`, `lastPollResult`, `WorkInfo.State`) surfaced in `SettingsScreen`. |
| DEBT-01 | `EventMediaFiles.wipeAll` validates `deleteRecursively()` results and reports failures instead of ignoring them | `EventMediaFiles.wipeAll(): Boolean` checks both `thumbsRoot.deleteRecursively()` and `clipsRoot.deleteRecursively()`, logs explicit `[EventMedia][wipe][BLOCK_WIPE_ALL]` on failure (with failed dir names, never user paths/ids), and `EventCacheCleaner.wipeAll()` reflects the boolean in `[Event][wipe][BLOCK_WIPE_FILES]`. |
</phase_requirements>

## Architectural Responsibility Map

| Capability | Primary Tier | Secondary Tier | Rationale |
|------------|-------------|----------------|-----------|
| Periodic background polling | Background Worker (`EventPollWorker` via WorkManager 2.9.1) | Core Logic (`AlertSyncService.refresh()`) | WorkManager owns OS-scheduled 15-min execution with `NetworkType.CONNECTED`; `AlertSyncService` owns API signing, `RefreshGate`, and Room upsert. |
| Notification filtering & quiet hours | Domain Pure Logic (`NotificationPolicy` / `QuietHours`) | Data (`SettingsStore` / `SharedPreferences`) | Pure time/camera-toggle evaluation is 100% JVM-testable without Android `Context` or `Clock`. |
| Notification rendering & channel | Platform UI Bridge (`EventNotifier` / `NotificationManagerCompat`) | App Startup (`YiCamAltApp`) | Channel created idempotently; `POST_NOTIFICATIONS` permission checked before `notify()`; `PendingIntent` targets `MainActivity`. |
| Deep-link routing to Events tab | Presentation Shell (`MainActivity` + `AppShellScreen`) | — | `MainActivity` extracts value-free tab intent in `onCreate` and `onNewIntent`; `AppShellScreen` switches `selected` tab and clears overlays. |
| Per-camera & quiet hours & polling status UI | Presentation (`SettingsScreen` + `SettingsViewModel`) | Data (`SettingsStore`, `CameraListPort`, `WorkManager` `WorkInfo`) | `SettingsViewModel` observes cached cameras and `WorkManager.getWorkInfosForUniqueWorkFlow(...)` and persists toggles. |
| MIUI autostart/battery guidance | Presentation (`MiuiOnboardingSheet` / `M-ONBOARDING`) | Platform Intents (`IntentHelper`) | Shown once post-login (and re-accessible from Settings) with safe `try/catch` OEM intent launch. |
| Media cache wipe validation (`DEBT-01`) | Data / File Storage (`EventMediaFiles.wipeAll`) | Sync / Cleanup (`EventCacheCleaner.wipeAll`) | `EventMediaFiles` owns filesystem operations and boolean verification; `EventCacheCleaner` logs and coordinates with Room wipe. |

## Standard Stack

### Core
| Library | Version | Purpose | Why Standard |
|---------|---------|---------|--------------|
| `androidx.work:work-runtime-ktx` | `2.9.1` | Periodic background polling (`PeriodicWorkRequest`, `CoroutineWorker`) | Explicitly pinned in Phase 9 requirements; compatible with `compileSdk = 34` and `minSdk = 26`. [CITED: developer.android.com/jetpack/androidx/releases/work] |
| `androidx.hilt:hilt-work` | `1.2.0` | `@HiltWorker` + `HiltWorkerFactory` DI into `CoroutineWorker` | Matches existing `androidx.hilt:hilt-navigation-compose:1.2.0` in `app/build.gradle.kts:319`. [CITED: developer.android.com/training/dependency-injection/hilt-jetpack] |
| `androidx.hilt:hilt-compiler` | `1.2.0` | KSP annotation processor for `@HiltWorker` | Project uses `ksp(...)` (`app/build.gradle.kts:10,318,324`), NOT `kapt`. [VERIFIED: app/build.gradle.kts:10] |

### Supporting
| Library | Version | Purpose | When to Use |
|---------|---------|---------|-------------|
| `androidx.work:work-testing` | `2.9.1` | `TestListenableWorkerBuilder` / `WorkManagerTestInitHelper` | Unit/Robolectric testing of `EventPollWorker` and scheduling constraints. [CITED: developer.android.com/guide/background/testing/persistent/worker-testing] |
| `androidx.core:core-ktx` | `1.12.0` (already in `app/build.gradle.kts:299`) | `NotificationCompat`, `NotificationManagerCompat`, `PendingIntent` compat | Building notification channels, notifications, and `FLAG_IMMUTABLE` pending intents. [VERIFIED: app/build.gradle.kts:299] |

### Alternatives Considered
| Instead of | Could Use | Tradeoff |
|------------|-----------|----------|
| `SharedPreferences` (`SettingsStore`) | Jetpack DataStore (`datastore-preferences`) | Adding DataStore introduces a new dependency and async migration for 6 primitive keys; `PrefsSettingsStore` already wraps `SharedPreferences` (`yicamalt_settings`) with a test-friendly `InMemorySettingsStore` interface. Extend `SettingsStore` instead. |
| WorkManager `PeriodicWorkRequest` | `ForegroundService` with `AlarmManager` / coroutine loop | Explicitly forbidden by Phase 9 constraints (no foreground-service polling) and causes persistent status-bar notification + battery drain. |
| FCM (`/v5/alert/push_prop`) | Local periodic polling | Explicitly forbidden by `NOTF-02` ("no vendor push / never FCM `/v5/alert/push_prop`"). |

**Installation (in `app/build.gradle.kts`):**
> Note: This repository does **not** use `gradle/libs.versions.toml` (verified absent); all dependencies are declared directly in `app/build.gradle.kts`.

```kotlin
// WorkManager + Hilt Work (Phase 9)
implementation("androidx.work:work-runtime-ktx:2.9.1")
implementation("androidx.hilt:hilt-work:1.2.0")
ksp("androidx.hilt:hilt-compiler:1.2.0")

// Testing
testImplementation("androidx.work:work-testing:2.9.1")
```

## Package Legitimacy Audit

> Note: `gsd_run query package-legitimacy check` targets npm/PyPI/crates ecosystems. This project is an Android/Gradle (Maven Central / Google Maven) project using official `androidx.*` Jetpack artifacts (`androidx.work:work-runtime-ktx:2.9.1`, `androidx.work:work-testing:2.9.1`, `androidx.hilt:hilt-work:1.2.0`, `androidx.hilt:hilt-compiler:1.2.0`) hosted on Google's Maven repository (`dl.google.com`).

| Package | Registry | Age | Downloads | Source Repo | Verdict | Disposition |
|---------|----------|-----|-----------|-------------|---------|-------------|
| `androidx.work:work-runtime-ktx:2.9.1` | Google Maven | >6 yrs | Official Jetpack | `android.googlesource.com/platform/frameworks/support` | [CITED] | Approved |
| `androidx.work:work-testing:2.9.1` | Google Maven | >6 yrs | Official Jetpack | `android.googlesource.com/platform/frameworks/support` | [CITED] | Approved |
| `androidx.hilt:hilt-work:1.2.0` | Google Maven | >4 yrs | Official Jetpack | `android.googlesource.com/platform/frameworks/support` | [CITED] | Approved |
| `androidx.hilt:hilt-compiler:1.2.0` | Google Maven | >4 yrs | Official Jetpack | `android.googlesource.com/platform/frameworks/support` | [CITED] | Approved |

## Architecture Patterns

### System Architecture Diagram

```
[WorkManager 2.9.1 (≥15m, Connected)] ──┐
                                        ├──▶ [EventPollWorker / EventsViewModel]
[In-App Events Tab Entry / Pull] ───────┘              │
                                                       ▼
                                          [AlertSyncService.refresh()]
                                            (5-min RefreshGate + Mutex)
                                                       │
                                                       ▼
                                          [EventDao.since(watermarkMs)]
                                                       │
                          ┌────────────────────────────┴────────────────────────────┐
                          ▼ (no new events / no session)                            ▼ (new events found)
                   [Result.success()]                                      [NotificationPolicy.filter()]
                   (update poll status)                                      - global enabled?
                                                                             - per-camera enabled?
                                                                             - !QuietHours.isQuiet(now)?
                                                                                    │
                                                                    ┌───────────────┴───────────────┐
                                                                    ▼ (all suppressed)              ▼ (1+ events pass)
                                                           [Advance watermark]             [EventNotifier.notify()]
                                                                                           - POST_NOTIFICATIONS check
                                                                                           - PendingIntent -> MainActivity
                                                                                           - Advance watermark
                                                                                                    │
                                                                                                    ▼ (user taps)
                                                                                    [MainActivity.onNewIntent / onCreate]
                                                                                     (EXTRA_OPEN_TAB = "events")
                                                                                                    │
                                                                                                    ▼
                                                                                    [AppShellScreen(selected = Events)]
```

### Recommended Project Structure
```
app/src/main/java/com/yicamalt/
├── push/                        # M-PUSH (re-scoped from FCM to local polling & notifications)
│   ├── EventPollWorker.kt       # @HiltWorker CoroutineWorker calling AlertSyncService + EventNotifier
│   ├── EventPollScheduler.kt    # Enqueue/cancel PeriodicWorkRequest (UniqueWork) + observe WorkInfo
│   ├── NotificationPolicy.kt    # Pure per-camera filter + QuietHours math + watermark logic
│   └── EventNotifier.kt         # NotificationChannel + NotificationCompat + PendingIntent + permission check
├── config/
│   └── SettingsStore.kt         # Extended with notification prefs, per-camera toggles, quiet hours, MIUI flag, poll status
├── database/
│   └── EventDao.kt              # Add since(sinceMs: Long): List<EventEntity> (no schema version bump needed)
├── event/
│   ├── EventMediaFiles.kt       # DEBT-01: wipeAll(): Boolean checking deleteRecursively()
│   └── EventCacheCleaner.kt     # DEBT-01: log explicit failure if files.wipeAll() returns false
├── ui/
│   ├── onboarding/
│   │   └── MiuiOnboardingDialog.kt # M-ONBOARDING: MIUI autostart + battery optimization guidance
│   ├── settings/
│   │   ├── SettingsScreen.kt    # Notification toggles, per-camera list, quiet hours, MIUI button, poll status
│   │   └── SettingsViewModel.kt # State & actions for notification settings + WorkInfo status
│   └── shell/
│       └── AppShellScreen.kt    # Accept openEventsTrigger / initialTab to switch to ShellTab.Events
└── MainActivity.kt              # launchMode="singleTop", handle EXTRA_OPEN_TAB in onCreate & onNewIntent
```

### Pattern 1: Hilt + WorkManager 2.9.1 Initialization
**What:** Disable default `WorkManagerInitializer` in `AndroidManifest.xml` and implement `Configuration.Provider` on `YiCamAltApp` (`@HiltAndroidApp`).
**When to use:** Required whenever using `@HiltWorker`.
**Example:**
```xml
<!-- app/src/main/AndroidManifest.xml inside <application> -->
<provider
    android:name="androidx.startup.InitializationProvider"
    android:authorities="${applicationId}.androidx-startup"
    android:exported="false"
    tools:node="merge">
    <meta-data
        android:name="androidx.work.WorkManagerInitializer"
        android:value="androidx.startup"
        tools:node="remove" />
</provider>
```
```kotlin
// YiCamAltApp.kt
@HiltAndroidApp
class YiCamAltApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
```
*Note:* In WorkManager 2.9.0+, `Configuration.Provider` uses property `override val workManagerConfiguration: Configuration` (replacing `getWorkManagerConfiguration()`). [CITED: developer.android.com/training/dependency-injection/hilt-jetpack]

### Pattern 2: Watermark-Based New Event Detection (Avoiding Historical Spam & Duplicate Alerts)
**What:** Persist `last_notified_ms` in `SettingsStore` (or `AppMetaDao`). On first poll (when `last_notified_ms == null`), initialize it to `max(nowMs, eventDao.newestTime() ?: 0L)` and do **not** notify for older events. On subsequent polls:
1. Run `alertSyncService.refresh()`.
2. Query `eventDao.since(watermarkMs)` (all events with `time_ms > watermarkMs`).
3. Advance `watermarkMs` to `maxOf(watermarkMs, events.maxOf { it.timeMs })` even if notifications were suppressed by quiet hours or per-camera toggles (so quiet-hours events don't flood the user when quiet hours end).
4. Filter events via `NotificationPolicy` (global enabled, camera enabled, not in quiet hours) and notify via `EventNotifier`.
**Why:** `AlertSyncService.refresh()` may return `SyncResult.TooEarly` if the user opened the Events tab 2 minutes ago, or `SyncResult.Fetched(newCount = 5)` if new events arrived. Using `eventDao.since(watermarkMs)` decoupled from `newCount` guarantees no missed or duplicated notifications.

### Pattern 3: Value-Free Deep-Link Intent (SEC-01 / SEC-04 Compliance)
**What:** `PendingIntent` opens `MainActivity` with `Intent(context, MainActivity::class.java).apply { action = ACTION_OPEN_EVENTS; flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }`.
**Why:** Existing `AppShellScreen.kt` (`lines 86-93`) explicitly forbids placing `deviceId` or `eventKey` into `Bundle` / `rememberSaveable`. Passing only a constant action/tab extra (`"events"`) opens the Events tab safely without leaking camera UIDs or event keys into Android's Intent/Task history.

### Pattern 4: Logout & Startup Wipe Integration
**What:** `AuthRepository.logout()` (`AuthRepository.kt:383-397`) synchronously calls `LogoutCleanup.clearSignedOutData()` (`CameraRegistry`). `EventPollScheduler.cancel()` must also be called on logout (and `EventPollScheduler.ensureScheduled()` on login / app start when session != null and notifications enabled) so a signed-out app does not keep polling in the background.

### Anti-Patterns to Avoid
- **Logging camera names, `deviceId`, `eventKey`, or `time_ms` in `EventPollWorker` / `EventNotifier`:** `RedactionScanner` (`SEC-01`) flags raw serials/UIDs/10-digit epoch timestamps in logs. Log only counts, booleans, result codes, and `[Push][...][BLOCK_...]` markers (e.g., `newEvents=2 notified=1 suppressedQuiet=false`).
- **Returning `Result.retry()` on `SyncResult.TooEarly` or `SyncResult.NoSession`:** `PeriodicWorkRequest` with `Result.retry()` triggers exponential backoff retries every 10–30s. Return `Result.success()` for `Fetched`, `TooEarly`, `InProgress`, `NoSession`, `Unauthorized` (maybe stop polling on `Unauthorized`/`NoSession`), and use `Result.retry()` only for transient `Offline`/`Failed` (or even `Result.success()` since the next 15-min periodic tick will retry naturally without draining battery).
- **Hardcoding `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` without `try/catch` or Play-policy awareness:** Wrap all MIUI (`com.miui.securitycenter`) and battery intents in `try/catch (ActivityNotFoundException / SecurityException)` with fallback to `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`.

## Don't Hand-Roll

| Problem | Don't Build | Use Instead | Why |
|---------|-------------|-------------|-----|
| Periodic background scheduling | `AlarmManager` + `BroadcastReceiver` + `WakeLock` | `WorkManager 2.9.1` `PeriodicWorkRequest` (`ExistingPeriodicWorkPolicy.UPDATE` or `KEEP`) | Handles Doze mode, network constraints (`NetworkType.CONNECTED`), persistence across reboots, and API 26–34 background limits automatically. |
| Event feed HTTP sync & pagination | New Retrofit calls in Worker | `AlertSyncService.refresh()` | Already handles HMAC signing, 5-min `RefreshGate`, 10-page cap, `EventCacheCleaner` logout race guard, and thumbnail prefetching. |
| Notification channel & compat | Raw `Notification.Builder` | `NotificationCompat.Builder` + `NotificationManagerCompat` | Handles API 26+ channels and pre-API 33 vs API 33+ `areNotificationsEnabled()` cleanly. |
| Quiet hours overnight math | Ad-hoc `if (hour >= 23 || hour < 7)` | Pure `QuietHours.isQuiet(nowMinutes, startMinutes, endMinutes)` | Handles wrap-around midnight (`start > end`), same-day (`start < end`), and `start == end` edge cases deterministically in JVM unit tests. |

## Common Pitfalls

### Pitfall 1: `WorkManagerInitializer` Not Removed from `AndroidManifest.xml`
**What goes wrong:** App crashes on first `WorkManager.getInstance(context)` or worker execution with `NoSuchMethodException: EventPollWorker.<init>(Context, WorkerParameters)`.
**Why it happens:** Jetpack App Startup runs `WorkManagerInitializer` before `YiCamAltApp` injects `HiltWorkerFactory`, initializing WorkManager with the default `WorkerFactory`.
**How to avoid:** Add `<meta-data android:name="androidx.work.WorkManagerInitializer" android:value="androidx.startup" tools:node="remove" />` inside `InitializationProvider` in `AndroidManifest.xml`.
**Warning signs:** `Could not instantiate EventPollWorker` in logcat.

### Pitfall 2: `AndroidManifest.xml` Missing `android:launchMode="singleTop"` for Notification Tap (`NOTF-04`)
**What goes wrong:** Tapping a notification when the app is already open creates a second `MainActivity` instance on top of the back stack instead of delivering the intent to `onNewIntent()`.
**Why it happens:** Default `launchMode` is `"standard"`.
**How to avoid:** Set `android:launchMode="singleTop"` on `.MainActivity` in `AndroidManifest.xml` and override `onNewIntent(intent: Intent)` to update a Compose-observed state trigger.
**Warning signs:** Pressing Back after tapping a notification reveals a duplicate `MainActivity`.

### Pitfall 3: `EventMediaFiles.wipeAll()` Silent Failure (`DEBT-01`)
**What goes wrong:** `File.deleteRecursively()` returns `false` if any file cannot be deleted (e.g., open file descriptor or read-only dir), but `EventMediaFiles.wipeAll()` (`EventMediaFiles.kt:133-136`) returns `Unit` and discards both return values. `EventCacheCleaner.wipeAll()` (`EventCacheCleaner.kt:88-95`) wraps `files.wipeAll()` in `runCatching`, so it logs `files=ok` even when files remain on disk.
**How to avoid:** Change `EventMediaFiles.wipeAll(): Boolean` to capture `val thumbsOk = thumbsRoot.deleteRecursively()` and `val clipsOk = clipsRoot.deleteRecursively()`, log explicitly via `Timber.w` / `Timber.d` when `!thumbsOk || !clipsOk` (e.g., `[EventMedia][wipe][BLOCK_WIPE_ALL] thumbsOk=%s clipsOk=%s`), and return `thumbsOk && clipsOk`. In `EventCacheCleaner.wipeAll()`, log `files=failed` if `files.wipeAll()` returns `false`.
**Warning signs:** `EventMediaFiles.wipeAll()` returning `Unit` or ignoring `deleteRecursively()` booleans.

### Pitfall 4: `POST_NOTIFICATIONS` Runtime Permission on Android 13+ (API 33+)
**What goes wrong:** `AndroidManifest.xml` already declares `POST_NOTIFICATIONS`, but on Android 13+ (including Xiaomi Mi 9 if running Android 13+ ROM, or API 33+ devices), notifications are silently dropped unless runtime permission is granted.
**How to avoid:** Check `ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED` (for `Build.VERSION.SDK_INT >= 33`) in `EventNotifier`, and request it cleanly via `ActivityResultContracts.RequestPermission` during onboarding or when enabling notifications in `SettingsScreen`.

### Pitfall 5: `AlertSyncService` `RefreshGate` (5 min) vs WorkManager (15 min)
**What goes wrong:** Developer manually calls `AlertListApi` in `EventPollWorker` and bypasses `AlertSyncService.refresh()`, breaking `EVT-06` rate limits and `EventCacheCleaner` logout race protection.
**How to avoid:** Always call `alertSyncService.refresh()`. Because WorkManager's minimum periodic interval is 15 minutes (`PeriodicWorkRequest.MIN_PERIODIC_INTERVAL_MILLIS`), the 5-minute `RefreshGate` only triggers if the user *just* opened the Events tab in-app — in which case the events are already in Room and `EventDao.since(watermarkMs)` still sees them if needed!

## Code Examples

### DEBT-01: `EventMediaFiles.wipeAll()` Validation
```kotlin
// app/src/main/java/com/yicamalt/event/EventMediaFiles.kt
fun wipeAll(): Boolean {
    // START_BLOCK_WIPE_ALL
    val thumbsOk = thumbsRoot.deleteRecursively()
    val clipsOk = clipsRoot.deleteRecursively()
    if (!thumbsOk || !clipsOk) {
        Timber.w("[EventMedia][wipe][BLOCK_WIPE_ALL] wiped=false thumbsOk=%s clipsOk=%s", thumbsOk, clipsOk)
    }
    return thumbsOk && clipsOk
    // END_BLOCK_WIPE_ALL
}
```
*(Note: `Timber` is already a dependency in `app/build.gradle.kts:338` and used in `EventCacheCleaner.kt:17`.)*

### Quiet Hours Overnight Math (Pure JVM)
```kotlin
// In NotificationPolicy.kt
object QuietHours {
    /** Minutes since midnight [0, 1440). */
    fun isQuiet(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean {
        if (startMinutes == endMinutes) return false
        return if (startMinutes < endMinutes) {
            nowMinutes in startMinutes until endMinutes
        } else {
            // Overnight span, e.g. 23:00 (1380) .. 07:00 (420)
            nowMinutes >= startMinutes || nowMinutes < endMinutes
        }
    }
}
```

## State of the Art

| Old Approach | Current Approach | When Changed | Impact |
|--------------|------------------|--------------|--------|
| `Configuration.Provider.getWorkManagerConfiguration()` | `override val workManagerConfiguration: Configuration` | WorkManager 2.9.0 | Use property override in `YiCamAltApp` for WorkManager 2.9.1. |
| Planned FCM `M-PUSH` (`/v5/alert/push_prop`) in `docs/development-plan.xml` | Local WorkManager 2.9.1 polling (`NOTF-02`) | Phase 9 spec | Update `M-PUSH` in `docs/development-plan.xml`, `knowledge-graph.xml`, `verification-plan.xml` to reflect local polling. |

## Assumptions Log

| # | Claim | Section | Risk if Wrong |
|---|-------|---------|---------------|
| A1 | `AlertRecord.type` / `subType` integer codes map to motion/sound/human labels, or generic "Обнаружено событие" fallback is acceptable if unmapped | Notification rendering | Low — `AlertMapper` currently stores raw `Int` `type`/`subType` without an enum; using a safe fallback label ("Новое событие" / "Движение") avoids guessing unverified Yi cloud type codes. |
| A2 | `androidx.work:work-runtime-ktx:2.9.1` and `androidx.hilt:hilt-work:1.2.0` resolve cleanly against the local Gradle cache / Maven Central in this environment | Standard Stack | Low — both are standard Jetpack releases, verified compatible with `compileSdk = 34` and `hilt 2.51`. |

## Open Questions

1. **In-app polling tier behavior while app is in foreground**
   - What we know: `EventsViewModel.onTabEntered()` already calls `AlertSyncService.refresh()` on tab entry and pull-to-refresh.
   - What's unclear: Should a lightweight coroutine ticker also poll every ≥5 min while `AppShellScreen` is foregrounded on other tabs (Cameras/Settings), or is `EventsViewModel` + WorkManager 2.9.1 sufficient?
   - Recommendation: Keep `EventsViewModel` on-entry/pull refresh as the in-app tier (respecting `D-04` "no ticker" in `EventsViewModel.kt:8`), or at most trigger a single `AlertSyncService.refresh()` on `AppShellScreen` launch/resume; do not add background loops.

2. **MIUI / HyperOS version on the physical Xiaomi Mi 9**
   - What we know: Mi 9 is available via USB (`docs/PROJECT_STATUS.md:19`).
   - What's unclear: Whether `com.miui.permcenter.autostart.AutoStartManagementActivity` opens directly or falls back to `ACTION_APPLICATION_DETAILS_SETTINGS`.
   - Recommendation: Implement `try/catch` fallback chain (`AutoStartManagementActivity` -> `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` / `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` -> `ACTION_APPLICATION_DETAILS_SETTINGS`) and verify on Mi 9 during Phase 9 device UAT.

## Environment Availability

| Dependency | Required By | Available | Version | Fallback |
|------------|------------|-----------|---------|----------|
| JDK 17 / Gradle | JVM unit tests & `assembleDebug` | ✓ | Java 17 (`app/build.gradle.kts:80`) | — |
| Physical Xiaomi Mi 9 (USB) | MIUI autostart/battery & notification UAT | Device-dependent | MIUI / Android | JVM + Robolectric + `work-testing` cover all logic & UI state without device |

## Security Domain

### Applicable ASVS Categories

| ASVS Category | Applies | Standard Control |
|---------------|---------|-----------------|
| V2 Authentication | yes | `EventPollWorker` reads `SessionSource` (`AuthRepository`); stops/no-ops on `NoSession` or `Unauthorized`; logout cancels `WorkManager` unique work. |
| V3 Session Management | yes | No tokens or session secrets passed in `WorkManager` `Data` or `PendingIntent` extras. |
| V4 Access Control | yes | Notification `PendingIntent` only routes to `ShellTab.Events` when `loggedIn == true`; signed-out state shows `LoginScreen`. |
| V5 Input Validation | yes | Validate quiet-hours minutes `[0, 1439]`; validate `MainActivity` intent action/extra strictly against allowlist. |
| V6 Cryptography | no | Reuses existing `YiRequestSigner` and `EncryptedSharedPreferences` (`AuthStore`). |

### Known Threat Patterns for Android Local Notifications & WorkManager

| Pattern | STRIDE | Standard Mitigation |
|---------|--------|---------------------|
| Sensitive camera UID / event key leaked in `Intent` extras, `Bundle`, or logs (`SEC-01`, `SEC-04`) | Information Disclosure | Value-free `PendingIntent` (`EXTRA_OPEN_TAB = "events"` only); notification text uses user-configured camera label (fallback `"Камера"`), never `deviceId`/`serial`; logs emit counts/booleans only. |
| Background polling continues after user logs out | Elevation of Privilege / Privacy | `EventPollScheduler.cancel()` invoked on `AuthRepository.logout()` (`LogoutCleanup`); `EventPollWorker` checks `session.currentSession() != null` before any work. |
| Silent disk wipe failure leaving unencrypted/cached media after logout (`DEBT-01`) | Information Disclosure | `EventMediaFiles.wipeAll()` checks both `deleteRecursively()` booleans, logs explicit failure marker, and returns `Boolean` to `EventCacheCleaner`. |

## Recommended Plan Breakdown (Vertical Tracer-First Slicing)

1. **Plan 09-01: Gradle/Hilt-Work setup + `DEBT-01` (`EventMediaFiles.wipeAll`) + `EventDao.since` + `SettingsStore` notification preferences + `NotificationPolicy` (pure JVM)**
   - Add `work-runtime-ktx:2.9.1`, `hilt-work:1.2.0`, `ksp(hilt-compiler:1.2.0)`, `work-testing:2.9.1`.
   - Configure `YiCamAltApp` (`Configuration.Provider`) and `AndroidManifest.xml` (`WorkManagerInitializer` removal + `MainActivity` `singleTop`).
   - Fix `EventMediaFiles.wipeAll()` & `EventCacheCleaner.wipeAll()` (`DEBT-01`) with unit tests for failed deletion logging.
   - Add `EventDao.since(sinceMs)`, extend `SettingsStore`, implement `NotificationPolicy` + `QuietHours` with full JVM unit tests.

2. **Plan 09-02: `M-PUSH` Polling & Notification Engine (`EventNotifier`, `EventPollWorker`, `EventPollScheduler`) + `NOTF-04` Deep-Link (`MainActivity` + `AppShellScreen`)**
   - Implement `EventNotifier` (channel creation, `POST_NOTIFICATIONS` guard, value-free `PendingIntent` to `MainActivity`, user-friendly camera label).
   - Implement `EventPollWorker` (`@HiltWorker`) and `EventPollScheduler` (`PeriodicWorkRequest` ≥15 min, `NetworkType.CONNECTED`, poll status tracking, logout cancellation).
   - Wire `MainActivity` (`onCreate` + `onNewIntent`) → `AppShellScreen` `Events` tab deep-link (`NOTF-04`).
   - Unit/Robolectric tests with `TestListenableWorkerBuilder` / `WorkManagerTestInitHelper` + redaction verification.

3. **Plan 09-03: Settings UI (`NOTF-03`), MIUI Onboarding (`NOTF-05`), Polling Status UI, and GRACE Documentation Sync**
   - Extend `SettingsViewModel` & `SettingsScreen` with global toggle, per-camera toggles, quiet hours start/end pickers, polling status indicator, and MIUI settings shortcut.
   - Implement `MiuiOnboardingDialog` (`M-ONBOARDING`) with autostart + battery optimization intents + `try/catch` fallbacks + `POST_NOTIFICATIONS` permission prompt on API 33+.
   - Update GRACE docs (`docs/development-plan.xml`, `docs/knowledge-graph.xml`, `docs/verification-plan.xml`, `docs/PROJECT_STATUS.md`) to reflect local `M-PUSH` and `M-ONBOARDING`.

## Sources

### Primary (HIGH confidence)
- Repository files read directly: `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/java/com/yicamalt/YiCamAltApp.kt`, `MainActivity.kt`, `ui/shell/AppShellScreen.kt`, `ui/settings/SettingsScreen.kt`, `ui/settings/SettingsViewModel.kt`, `config/SettingsStore.kt`, `config/ConfigModule.kt`, `database/YiDatabase.kt`, `database/EventDao.kt`, `database/EventEntity.kt`, `database/AppMetaDao.kt`, `event/AlertSyncService.kt`, `event/AlertSync.kt`, `event/EventMediaFiles.kt`, `event/EventCacheCleaner.kt`, `auth/AuthRepository.kt`, `camera/CameraRegistry.kt`, `network/LogRedactor.kt`, `docs/development-plan.xml`, `docs/verification-plan.xml`, `docs/PROJECT_STATUS.md`, `.planning/ROADMAP.md`, `.planning/REQUIREMENTS.md`, `.planning/config.json`.

### Secondary (MEDIUM confidence)
- [Android Developers — WorkManager + Hilt](https://developer.android.com/training/dependency-injection/hilt-jetpack) — `Configuration.Provider`, `workManagerConfiguration`, `WorkManagerInitializer` removal.
- [Android Developers — WorkManager Releases](https://developer.android.com/jetpack/androidx/releases/work) — WorkManager 2.9.1 `compileSdk 34` alignment and `work-testing:2.9.1`.

### Tertiary (LOW confidence)
- MIUI `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity` explicit component intent — community-documented OEM behavior; requires `try/catch` fallback and physical Xiaomi Mi 9 verification.

## Metadata

**Confidence breakdown:**
- Standard stack: HIGH - `app/build.gradle.kts` verified directly; WorkManager 2.9.1 & Hilt 1.2.0 match existing Hilt 2.51 / KSP / compileSdk 34 setup.
- Architecture: HIGH - `AlertSyncService`, `EventDao`, `SettingsStore`, `MainActivity`, `AppShellScreen`, and `EventMediaFiles` all inspected directly.
- Pitfalls: HIGH - `WorkManagerInitializer`, `launchMode="singleTop"`, `deleteRecursively()` silent ignore, and `SEC-01`/`SEC-04` redaction rules all grounded in codebase.

**Research date:** 2026-12-01
**Valid until:** 2026-12-31 (stable Jetpack/AndroidX APIs)
