# Feature Research — v1.1 Features (PTZ, Talk-back, Recording, Grid, Notifications, Phone-as-Camera)

**Domain:** Alternative Android client for Yi Home / Yi Dome / Kami cameras + RTSP sources (brownfield; v1.0 shipped 2026-11-21)
**Researched:** 2026-11-28
**Confidence:** HIGH for UX patterns and competitor behavior (official support docs, product manuals, store listings, user forums — cross-referenced). HIGH for local APK facts (quoted from the v1.0 research, verified against Yi Home 6.9.8 DEX/resource dumps — re-greppable in `_apk/extracted/`). MEDIUM for vendor-channel feasibility (PTZ/talk-back wire formats are mitm-dependent, not yet captured in this project).

**Baseline (already built in v1.0, per `.planning/PROJECT.md`):** login + camera list, live-view LAN/remote/relay with auto-reconnect and SD-on-relay default, SD-card archive timeline with seek, events feed with clips/filters/offline cache, snapshots, pinch zoom, fullscreen. Vendor P2P via TNP (PPPP) and TUTK libs, H.264 hw-decode + sound. Model layer `M-CAMERA-CMD` already prepared.

**Local evidence carried over from the v1.0 research** (APK string/DEX dumps of `_apk/extracted/base.apk`, HIGH confidence):
- PTZ command family exists in DEX as `IOTYPE_USER_PTZ_*` — the wire vocabulary we must capture via mitm.
- Talk-back has a dedicated session type: `IOTYPE_USER_IPCAM_SPEAKERSTART` (speaker/uplink channel), sibling of `AUDIOSTART`.
- Camera audio codecs seen in DEX: `audio/g711-alaw`, `g711-mlaw`, `mp4a-latm` (AAC) — talk-back encode and MP4 audio-track decisions hinge on this.
- **`MediaMuxer` cannot mux G.711 into MP4** — recorded audio needs transcoding to AAC, or video-only first cut.
- Concurrent-viewer limits: `IOTYPE_WATCH_COUNT`, `IOTYPE_USER_TNP_IPCAM_KICK` — one client can kick another; directly relevant to grid multi-session risk.
- Notification anti-fact: we cannot receive Yi's FCM push (token belongs to Yi's Firebase project); `/v5/alert/push_prop` must never be called (could hijack/break the official app's notifications).

---

## Feature Landscape

### Table Stakes (Users Expect These)

Features users assume exist because every competitor app has them. Missing = product feels incomplete as a replacement for the official app.

#### PTZ control & camera settings

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| On-screen PTZ joystick on live view | Yi Home (Dome / 2K Outdoor PTZ: 355° pan / 105° tilt), Yi IoT, TinyCam Pro, Reolink, Yoosee all overlay a pan/tilt pad on live video; TinyCam auto-shows controls only when the camera supports PTZ | MEDIUM | UI is trivial; the risk is protocol reversal — move/stop commands ride the vendor P2P channel (`IOTYPE_USER_PTZ_*` in DEX; yi-hack precedent wraps the same move/stop verbs in PPPP packets; Palant's PPPP overview describes the transport). Tap-and-hold to move, release = stop is the dominant gesture |
| Auto-hide PTZ controls for fixed-lens cameras | Yi Home hides the joystick on non-Dome models; TinyCam keys off camera capability | LOW | Gate on camera model/capability flag from the existing device list |
| IR night-vision toggle (auto / on / off) | Yi Home: Settings → Night Vision IR Light (with "Always On" on some firmware); classic use case is turning IR off when filming through a window (glare) | MEDIUM | Same command channel as PTZ (mitm reversal); cheap follow-on once the channel exists |
| Status/indicator LED toggle | Yi Home and Reolink both expose a status-LED switch in camera settings | MEDIUM | Popular privacy ask; rides the same settings path |
| Motion detection sensitivity + enable toggle | Yi Home settings menu: Smart/Motion Detection sensitivity; Activity Zones on some models; Reolink/Wyze equivalent | MEDIUM | Sensitivity passthrough only — do NOT reimplement detection locally (see Anti-Features). Destructive settings (SD format, factory reset, OTA) stay out of scope per v1.0 research anti-features |

#### Talk-back (two-way audio)

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| Push-to-talk button on live view | Yi Home ("hold a conversation with a simple tap"), Wyze (mic button on live stream), Alfred, Reolink — universal | HIGH | Flagship feature and the highest-risk item: mic capture + encode (G.711 or AAC per DEX evidence) + uplink on the `SPEAKERSTART` channel. Push-to-talk (hold or toggle) is the standard half-duplex UX |
| Mic permission + visible talk/listen state | All competitor apps prompt for mic permission and show an active-talk indicator | LOW | Standard Android runtime permission flow |
| Speaker volume control | Reolink has speaker volume + sound test in Device Settings → Audio | LOW-MEDIUM | Client-side attenuation is trivial; camera-side volume command is mitm-dependent |

#### Live-stream recording (MP4)

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| Record button during live view → MP4 file | Wyze records clips from live view or playback; Yi Home records to phone during live view; TinyCam records video+audio to MP4; IP Webcam records MPEG4/MOV/MKV/WebM | MEDIUM | Best pattern confirmed by TinyCam's manual (H.264 direct to MP4, local storage): grab encoded NALUs before the decoder and feed `MediaMuxer`. Must start at an IDR/keyframe. Audio: G.711 cannot be muxed into MP4 (local evidence) — transcode to AAC or ship video-only first |
| Recording indicator while active | Universal (red dot / REC badge) | LOW | Trivial |
| File naming + save location visible to the user (gallery or app folder, share intent) | All competitors expose the produced file | LOW | MediaStore / app-scoped dir + share |

#### Multi-camera grid (2x2)

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| 2x2 grid of up to 4 live tiles | Wyze Monitoring tab: up to 4 live streams at once, landscape = 2x2, free tier includes it (multi-timeline is paid); TinyCam offers 19 layouts for unlimited cams — 4 tiles is the consumer baseline | MEDIUM | Tap tile → existing fullscreen live view. **Critical open risk: vendor-lib concurrent sessions.** `IOTYPE_WATCH_COUNT`/`TNP_IPCAM_KICK` prove the cameras enforce viewer limits; whether the libs hold 2–4 simultaneous client sessions on Mi 9 must be spike-tested before the grid UX is committed |
| Per-tile camera name + status, offline placeholder | TinyCam and Wyze tiles show name/status; disconnected cameras render a placeholder | LOW | Reuse existing camera-list state |
| Audio muted in grid (one stream at a time) | Universal constraint — grid tiles are video-only or single-audio; prevents audio chaos and saves bandwidth | LOW | Default muted; tap-to-open inherits normal live-view audio |
| PTZ not available on grid tiles | PTZ lives in the fullscreen single-cam view in every competitor | LOW | Grid tiles never PTZ (also a bandwidth/safety choice) |

#### Event notifications (local polling, no vendor push)

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| Notification on new event, with camera name (+ thumbnail when available) | Wyze pushes motion notifications with a thumbnail; Alfred pushes motion/battery/offline alerts; TinyCam generates notifications locally because **third-party apps cannot get camera-vendor push** (explicit in tinyCam FAQ) — this validates the planned local-polling design | MEDIUM | Foreground service / WorkManager polling the existing `/v2/alert/list` feed. Poll ≥5 min foreground, 15 min background (v1.0 rate-safety rule); expectation is "near-real-time", not instant. Never touch `/v5/alert/push_prop` |
| Tap notification → open that camera/event | Wyze notification thumbnail taps through to the event video (when it works — "thumbnail but no video" is a recurring Wyze complaint) | LOW | We already cache previews + clips locally, so tap-through should be more reliable than Wyze's |
| Per-camera notification toggles + master toggle | Wyze per-camera notification config; Reolink added per-camera notification sounds (v4.43); Alfred separates event/battery alert types | LOW-MEDIUM | Android notification channels + per-camera Room flag |
| Quiet hours / schedule | Standard in Reolink/Wyze-class apps; reduces alert fatigue | LOW | Cheap addition alongside channels |
| No duplicate spam (cooldown) | Wyze free tier itself uses up-to-10-min cooldown between alerts (v1.0 APK-string evidence) | LOW | The existing 5-minute event gate already provides the dedup basis |

#### Phone-as-camera (RTSP sources, Variant A)

| Feature | Why Expected | Complexity | Notes |
|---------|--------------|------------|-------|
| Add RTSP camera by URL + credentials | TinyCam: "Add IP camera" → generic vendor → manual RTSP URL (`rtsp://user:pass@ip:554/...`); ONVIF discovery is a convenience option, not the baseline | MEDIUM | New `CameraLink` type; ExoPlayer/Media3 or a lightweight RTSP client for H.264; reuses the live-view UI |
| RTSP cameras participate in grid + snapshot + recording | TinyCam mixes brands in one grid; snapshot/record work uniformly across source types | LOW-MEDIUM | Follows from a shared player abstraction |
| Offline/disconnect state for RTSP sources | Alfred fires battery-low and camera-offline alerts — proven valuable for old-phone deployments | LOW-MEDIUM | Connection-state watchdog once RTSP sources exist |

### Differentiators (Competitive Advantage)

| Feature | Value Proposition | Complexity | Notes |
|---------|-------------------|------------|-------|
| No-subscription feature parity with Yi Home | Core project value: PTZ + talk-back + notifications without Yi Cloud plans. Yi IoT (the other vendor app) is widely criticized for aggressive ads and stability issues — being ad-free and reliable is itself a differentiator | — (project thesis) | Table-stakes features executed without paywalls/ads are the selling point |
| Mixed-brand grid: Yi P2P cameras + RTSP phones/cams in one view | Yi Home can only show Yi cameras; TinyCam proves the mixed-brand dashboard is what multi-camera homes actually want | MEDIUM | Depends on RTSP source + concurrent-P2P spike |
| Notifications without vendor push, thumbnails from the local events cache | Alfred/Wyze depend on vendor cloud; TinyCam's local approach polls camera streams (battery-heavy) — polling the already-integrated cloud event feed is one job for all Yi cameras instead of N streams | LOW-MEDIUM | Builds entirely on shipped events feed |
| Event history beyond the cloud window | Local Room cache of alert metadata + thumbnails extends 24 h–7 d cloud retention indefinitely | LOW | Natural by-product of the existing cache (v1.0 research finding) |
| Recorded-clip retention management | TinyCam: per-camera storage quota (default 250 MB) + "keep ≥500 MB free" rule, oldest files deleted first — avoids filling the phone | MEDIUM | v1.1 can ship manual-record clips without retention; add quota once recording is validated |
| Talk-back for RTSP cameras via ONVIF Profile T audio backchannel | Rarely implemented in consumer apps; needs camera-side support negotiated in SDP (`a=rtpmap` backchannel) over the same RTSP session; community reports some brands (e.g. some Reolink models) lack a proper backchannel | HIGH | Defer to v1.2; vendor-cam talk-back first |
| Built-in "camera mode" turning an old phone into the source (Variant B) | Alfred/IP Webcam own this niche; integrating it (foreground service + RTSP server, e.g. pedroSG94/RTSP-Server) removes the need for a second app | HIGH | Explicitly optional phase per PROJECT.md; see Future Consideration |

### Anti-Features (Commonly Requested, Often Problematic)

| Feature | Why Requested | Why Problematic | Alternative |
|---------|---------------|-----------------|-------------|
| 24/7 background DVR recording of all cameras | TinyCam's flagship mode; "cheap NVR" appeal | Persistent P2P/RTSP sessions drain battery and data, hold viewer slots (kick risk via `IOTYPE_WATCH_COUNT`), battery-optimization battles on Xiaomi skins, heat; TinyCam itself needs quota management and constant tuning. Our Yi cameras already record to SD — duplicating on the phone buys nothing | Manual MP4 record of live view + existing SD archive with seek |
| Vendor push notifications / cloud dependency | "Just use FCM like Wyze" | Impossible without vendor cooperation (TinyCam FAQ confirms); Yi's FCM token belongs to Yi's Firebase project, and calling `/v5/alert/push_prop` could hijack or break the official app's notifications (v1.0 evidence) | Local polling of the already-integrated event feed; guide user to disable battery optimization |
| Full-duplex talk (simultaneous listen+talk) | "Sounds like a phone call" | Echo/feedback loops are the #1 two-way-audio complaint (AOSU, innotronik analyses); requires AEC tuning against unknown camera speaker behavior; enterprise VMS (Avigilon) still defaults to selectable half-duplex | Half-duplex push-to-talk with clear state indication — the consumer standard (Alarm.com, Wyze, Yi) |
| ONVIF discovery/auto-provisioning for RTSP cams | "Make adding cameras automatic" | Protocol-surface creep for v1.1; ONVIF implementations are notoriously partial; TinyCam users still commonly fall back to manual URLs | Manual RTSP URL + credentials form; ONVIF later if demand appears |
| On-device AI person/pet/vehicle detection | Wyze/Reolink smart-alert envy (official Yi gates it behind paid AI) | Heavy ML on-device, huge false-positive tuning surface; Yi cloud already classifies events in the feed we consume | Filter/tag existing cloud event types locally |
| PTZ auto-tracking / motion-tracking (camera follows subject) | Yi Dome advertises motion tracking | Firmware-driven feature; unknown command surface; interacts with presets/patrol state machine | Defer; manual PTZ + presets first |
| Simultaneous audio on all grid tiles | "Hear everything" | 4x bandwidth multiplication, decoder limits, unusable audio mix | Single-audio tap-through pattern (universal in competitors) |
| Aggressive polling / reconnect loops behind notifications | "Real-time" feel | Analogous Wyze ban case from v1.0 research (account banned after 500+ logins/day from a Homebridge plugin); Yi backend has similar anti-abuse | Reuse refresh tokens, poll ≥5/15 min, backoff with cap, single in-flight request per endpoint |
| Variant B as a separate "YiCamAlt Cam" app | Clean separation of roles | Two-app install/maintenance burden for an optional feature; Alfred already owns that UX if we fail | Single APK, optional foreground-service mode behind a settings toggle (if/when built) |
| Touching Yi payment/entitlement endpoints for "free cloud PTZ/notifications" | Unlock paid perks | ToS abuse, ban risk — unchanged from v1.0 anti-features | Local-only implementations of every v1.1 feature |

---

## Feature Dependencies

```
[Existing v1.0: live-view P2P session (TNP/TUTK)]
    └──requires-by──> [PTZ joystick]         (IOTYPE_USER_PTZ_* commands ride the same session — mitm reversal)
    └──requires-by──> [Camera settings: IR/LED/sensitivity]  (same command channel)
    └──requires-by──> [Talk-back]            (mic uplink on SPEAKERSTART channel + encode-format reversal)

[Existing v1.0: live-view decode pipeline (H.264 NALUs → hw decoder)]
    └──requires-by──> [MP4 recording]        (tap encoded stream pre-decode → MediaMuxer; start at keyframe;
                                              audio needs G.711→AAC transcode or video-only first cut)

[Existing v1.0: camera list + device model]
    └──requires-by──> [Grid 2x2]             (tiles = camera list entries; N concurrent sessions must be spike-verified)
    └──requires-by──> [RTSP CameraLink type] (new source kind in the same list)

[RTSP CameraLink] ──enables──> [Mixed-brand grid tiles]
[RTSP CameraLink] ──enables──> [Offline/battery alerts for phone cams]
[RTSP CameraLink] ──future──>  [Variant B camera mode]  (own RTSP server, separate optional phase)

[Existing v1.0: events feed /v2/alert/list + cached previews + clips]
    └──requires-by──> [Local event notifications]  (polling job + Android channels + per-camera toggles)

[PTZ joystick] ──enhances──> [Presets & patrol/cruise]       (same command vocabulary, new verbs)
[Talk-back] ──conflicts──> [MP4 recording]                   (mic capture while recording feeds echo into the file; serialize UI states)
[PTZ commands] ──conflicts──> [Grid]                         (PTZ only in fullscreen single-cam view)
```

### Dependency Notes

- **PTZ / talk-back / settings all share one critical path: the mitm reversal of the command channel.** Everything in that cluster rides the vendor P2P session; `M-CAMERA-CMD` model layer is ready, the transport is the unknown. Do the mitm capture once, then PTZ, IR/LED, and sensitivity fall out of the same vocabulary. yi-hack's local `motormove`/`stopmove` verbs and the DEX `IOTYPE_USER_PTZ_*` family give strong prior hypotheses for what to look for.
- **Talk-back additionally needs the encode format** (G.711 vs AAC per DEX evidence) and the `SPEAKERSTART` handshake. Highest single-feature complexity in v1.1 — schedule its UAT early on Mi 9.
- **MP4 recording requires the encoded stream, not decoded frames.** TinyCam's manual confirms H.264-direct-to-MP4 is the shipped pattern; muxing post-decode means re-encoding, which nobody does. The G.711 muxing limitation is locally verified — decide video-only-first vs. AAC transcode before planning.
- **Grid requires a concurrency spike, not just UI.** The cameras enforce viewer limits (`IOTYPE_WATCH_COUNT`, `TNP_IPCAM_KICK`); competitor UX is commodity but our transport is not. Verify 2–4 simultaneous sessions on Mi 9 before committing the phase.
- **Notifications require no new vendor work** — polling an already-integrated endpoint; the work is Android plumbing (foreground service/WorkManager, channels, battery-optimization guidance) plus rate-safety rules carried over from v1.0.
- **RTSP Variant A is the most independent feature** in v1.1: no vendor reversal, no P2P involvement. It unblocks the old-phone use case immediately and feeds the grid; Variant B builds on the same tech later.
- **Recording + talk-back conflict at the UI level:** competitors don't block the combination explicitly, but capturing the mic while recording live audio risks echo in the file; serialize the two modes.

---

## MVP Definition (v1.1 milestone)

### Launch With (v1.1)

- [ ] **PTZ joystick (tap-hold-move, release-stop) gated to PTZ-capable cameras** — flagship replacement-of-official-app feature; requires command-channel reversal
- [ ] **Camera settings: IR night vision (auto/on/off) + status LED** — cheap wins on the same reversed path; the through-a-window IR-off use case is the classic ask
- [ ] **Talk-back push-to-talk on vendor-cam live view** — table stakes everywhere; highest complexity/risk; UAT-heavy
- [ ] **Manual MP4 record of live view (button + indicator + saved file)** — pre-decode H.264 muxing; video-only acceptable for first cut
- [ ] **2x2 grid (up to 4 Yi cameras), tap-through to fullscreen, muted tiles** — contingent on the concurrent-P2P spike
- [ ] **Local event notifications: polling service, per-camera toggles, quiet hours, tap-to-open** — no vendor dependency; builds on shipped events feed
- [ ] **RTSP source (Variant A): add camera by URL/credentials, live view, snapshot, grid participation** — opens the old-phone use case without Variant B

### Add After Validation (v1.2+)

- [ ] **PTZ presets + patrol/cruise** — trigger: PTZ commands stable; standard extension (Yoosee/SCW pattern: presets visited in turn with a pause at each)
- [ ] **Audio track in MP4 recording** — trigger: G.711→AAC transcode pipeline proven
- [ ] **Talk-back via ONVIF backchannel for RTSP cameras** — trigger: RTSP sources validated; verify camera-side Profile T support first
- [ ] **Recording quota/retention management** — trigger: users accumulate clips (TinyCam pattern: per-camera quota + free-space floor + oldest-deleted)
- [ ] **Offline/battery alerts for RTSP phone cameras** — trigger: Variant A users report silent failures (Alfred pattern)
- [ ] **Sub-stream (low-res) tiles in grid** — trigger: bandwidth complaints on remote relay

### Future Consideration (v2+)

- [ ] **Variant B: built-in camera mode (RTSP server foreground service on the old phone)** — defer: independent service with its own engineering surface: continuous encode + charging heat (the known overheating failure mode for phone cams), battery-charge-limit mitigations, auto-start-on-boot, screen-off operation. Alfred/IP Webcam prove demand, but it competes head-on with Alfred and should only be attempted if Variant A leaves demand unmet
- [ ] **PTZ auto-tracking** — defer: firmware feature, unknown command surface
- [ ] **Local motion detection for RTSP cams feeding the event feed** — defer: TinyCam background-mode territory, battery cost
- [ ] **ONVIF discovery + Profile T feature negotiation** — defer: manual URLs suffice for a curated personal setup

---

## Feature Prioritization Matrix

| Feature | User Value | Implementation Cost | Priority |
|---------|------------|---------------------|----------|
| Local event notifications | HIGH | LOW-MEDIUM | P1 |
| PTZ joystick + stop | HIGH | MEDIUM (reversal risk) | P1 |
| Camera settings (IR/LED) | MEDIUM-HIGH | MEDIUM | P1 |
| MP4 manual recording | HIGH | MEDIUM | P1 |
| Grid 2x2 | HIGH | MEDIUM (session spike first) | P1 |
| Talk-back (vendor cams) | HIGH | HIGH | P1 (schedule early, UAT-heavy) |
| RTSP sources (Variant A) | MEDIUM-HIGH | MEDIUM | P1-P2 |
| PTZ presets/patrol | MEDIUM | LOW-MEDIUM (after PTZ) | P2 |
| Recording retention | MEDIUM | MEDIUM | P2 |
| Audio track in recording | MEDIUM | MEDIUM | P2 |
| ONVIF backchannel talk | LOW-MEDIUM | HIGH | P2 |
| Offline/battery alerts (RTSP) | MEDIUM | LOW-MEDIUM | P2 |
| Variant B camera mode | MEDIUM | HIGH | P3 |
| PTZ auto-tracking | LOW-MEDIUM | HIGH | P3 |

**Priority key:** P1 = must have for v1.1 · P2 = should have, next milestone · P3 = future consideration

---

## Competitor Feature Analysis

| Feature | Yi Home (official) | Yi IoT | TinyCam Pro | Alfred | IP Webcam | Wyze | Reolink | YiCamAlt plan |
|---------|--------------------|--------|-------------|--------|-----------|------|---------|---------------|
| PTZ | Joystick overlay on Dome/PTZ models, 360° pan, motion tracking | Pan/tilt incl. PC client | Auto-shown controls, presets, patrol | n/a (fixed phone cam) | n/a | Joystick on PTZ models, auto-track on some | Presets, auto-track (TrackMix) | Joystick + stop first; presets v1.2; no auto-tracking |
| Two-way talk | Tap-to-talk on live view | Yes | Yes | Yes (+ siren, cry alert) | Talk-back confirmed working with NVR clients (Agent DVR) | Mic button on live stream | Settings-enable, volume, sound test | PTT on vendor P2P (`SPEAKERSTART`); ONVIF backchannel later |
| Live recording | Record to phone in live view; SD playback | Cloud-centric + local | MP4 (H.264) local/FTP/cloud, motion-triggered, 24/7 DVR background mode | Continuous/motion recording | MPEG4/MOV/MKV/WebM | Clips from live view or playback (12s cloud events) | Clip-review layout, playback polish | Manual MP4 via pre-decode muxing; no 24/7 DVR |
| Multi-camera grid | Home list (no true grid) | Device list with pan control | 19 layouts, unlimited cams | Viewer sees multiple camera devices | n/a | Up to 4 streams, landscape 2x2; multi-timeline paid | Multi-cam view | 2x2 grid, mixed Yi + RTSP sources |
| Event notifications | Activity alerts via vendor cloud push (6s free clips, ≤10 min cooldown) | Vendor push + ads | Local background-mode polling (foreground service) — no vendor push possible | Push motion/battery/offline alerts | Local motion detection + upload hooks | Push with motion thumbnail, tap-to-play (flaky thumbnails reported) | Push, per-camera sounds (v4.43) | Local polling of existing feed, cached thumbnails, per-cam toggles + quiet hours |
| Phone-as-camera | n/a | n/a | Consumes RTSP/MJPEG from phones | Purpose-built: camera role + viewer role, 24/7, low-light filter | The reference: RTSP/MJPEG server, motion detect, multi-format recording | n/a | Consumes RTSP/ONVIF | Variant A now (RTSP source); Variant B optional later |

**Key takeaways:**
1. **Our notification approach matches the only viable precedent.** TinyCam explicitly documents that third-party apps cannot receive camera-vendor push and must generate notifications locally. Wyze's thumbnail-notification UX is the pattern to copy; its thumbnail-without-video failures are the failure mode to avoid — we already hold previews locally.
2. **Grid UX is commodity; grid transport is the risk.** Every competitor shows ≤4 tiles in 2x2 with tap-through and no simultaneous audio. Our unknown is vendor-lib session concurrency, not UI.
3. **Recording: everyone muxes H.264 direct to MP4** (TinyCam manual, IP Webcam's MPEG4 option). Post-decode re-encoding is an anti-pattern nobody ships.
4. **Talk-back is universally half-duplex push-to-talk** in consumer apps; full-duplex exists only in enterprise VMS with per-camera toggles. Echo complaints dominate its support threads — keep PTT and a clear state indicator.
5. **Phone-as-camera has two proven shapes:** a server app on the phone (IP Webcam) or a two-role system (Alfred). Variant A gives IP Webcam compatibility for free with any existing server app; Variant B competes head-on with Alfred and should wait.

---

## Sources

**Local (HIGH, re-greppable)**
- `E:/Dev/YiCamAlt/_apk/extracted/base.apk` (Yi Home 6.9.8): DEX string pool — `IOTYPE_USER_PTZ_*`, `IOTYPE_USER_IPCAM_SPEAKERSTART`, `audio/g711-alaw`, `g711-mlaw`, `mp4a-latm`, `IOTYPE_WATCH_COUNT`, `IOTYPE_USER_TNP_IPCAM_KICK`; resource strings — free-tier cooldown ("cool down period ... up to 10 minutes"). Carried over from the v1.0 research of 2026-10-10 (in git history).
- `E:/Dev/YiCamAlt/.planning/PROJECT.md` — milestone scope, existing-feature baseline, constraints.

**Yi ecosystem**
- YI feature pages: https://www.yitechnology.com/yihome · https://api.yitechnology.com/yi-home-camera-features
- Yi IoT vs Yi Home: https://www.reddit.com/r/SecurityCamera/comments/1i2p4l8/ · https://forum.yitechnology.com/t/2-versions-of-yi-pc-software-different-features/2938 · https://apps.apple.com/us/app/yi-iot/id1375812275
- Yi Home IR/status/motion settings: https://forum.yitechnology.com/t/cameras-recording-every-7-8-minutes-without-activity/1130 · https://forum.yitechnology.com/t/night-vision-always-on-option-missing/3295 · https://www.homecamcafe.com/using-a-yi-home-camera-through-a-window
- PPPP transport (PTZ command context): https://palant.info/2025/11/05/an-overview-of-the-pppp-protocol-for-iot-cameras · yi-hack PTZ precedent: https://github.com/roleoroleo/yi-hack-MStar/issues/71

**TinyCam Pro (closest generic reference)**
- Store (19 layouts, PTZ): https://play.google.com/store/apps/details/tinyCam_Monitor_PRO?id=com.alexvas.dvr.pro
- Manual — recording (H.264→MP4 local only), background mode (250 MB/cam quota, ≥500 MB free, oldest-deleted), motion detection, FAQ (no vendor push), settings: https://tinycammonitor.com/manual/app_recording.html · https://tinycammonitor.com/manual/background_mode.html · https://tinycammonitor.com/manual/camera_motion_detection.html · https://tinycammonitor.com/faq.html · https://tinycammonitor.com/manual/app_settings.html
- Adding RTSP/ONVIF cameras: https://ipcamtalk.com/threads/connect-tinycam-to-nvr-or-ipc.19900 · https://www.reddit.com/r/tinycam/comments/bkk9zs/which_camera_do_i_add_onvif_or_not

**Wyze**
- Multi-camera viewing: https://support.wyze.com/hc/en-us/articles/23790212838683-How-does-the-multi-camera-viewing-experience-work · https://www.wyze.com/blogs/smart-home/see-multiple-camera-feeds-all-at-once
- Notification UX pain points: https://forums.wyze.com/t/event-thumbnail-but-no-event-video/279240 · https://forums.wyze.com/t/v3-pro-notification-thumbnail-not-showing/251505 · https://forums.wyze.com/t/delay-after-motion-detection-for-image-notifications/228372

**Reolink**
- Two-way audio setup: https://support.reolink.com/articles/360015885113-How-to-Enable-Two-way-Audio-for-Reolink-Cameras · PTZ/TrackMix: https://www.vueville.com/home-security/cctv/ip-cameras/review-reolink-trackmix-wifi-4k-ptz-camera
- Per-camera notification sounds: https://www.facebook.com/ReolinkTech/posts/-reolink-app-v443-is-here-customize-notification-sounds-for-each-camera-enjoy-im/801982958628002

**AlfredCamera (phone-as-camera UX reference)**
- https://alfred.camera/features · https://support.alfred.camera/hc/en-us/articles/8293959780378-AlfredCamera-App-Notifications

**IP Webcam (phone-as-server reference)**
- https://play.google.com/store/apps/details/IP_Webcam?id=com.pas.webcam · talk-back with NVRs: https://www.reddit.com/r/ispyconnect/comments/13l6tr1/android_ip_webcam_2way_audio_with_agent_dvr

**Talk-back UX / audio**
- Half-duplex vs full-duplex, echo causes: https://www.aosulife.com/blogs/help-and-troubleshooting/security-camera-two-way-audio-echo-cut · https://www.innotronik.com/article/top-10-smart-indoor-cameras-with-two-way-audio · https://answers.alarm.com/Customer/Website_and_App/Video/Live_Video/Use_Two-Way_Audio_for_video_cameras · https://docs.avigilon.com/bundle/unity-video-client-8-9/page/live-monitoring/camera-device-control/using-linked-devices/audio.htm
- ONVIF audio backchannel (future RTSP talk): https://www.onvif.org/specs/stream/ONVIF-Streaming-Spec.pdf · https://www.happytimesoft.com/knowledge/audio-back-channel.html · https://github.com/blakeblackshear/frigate/discussions/19291

**PTZ UX**
- https://business.yoosee.com/blog/ptz-camera-remote-control-presets · https://www.getscw.com/knowledge-base/patrol-presets-functions · https://www.pantiltzoom.cam

**Phone-as-camera hardware reality**
- Heat/battery with continuous encoding: https://ipcamtalk.com/threads/any-known-ip-camera-app-that-doesnt-cause-camera-heating.70690 · https://www.reddit.com/r/AndroidQuestions/comments/5q2lp3/your_way_to_turn_your_old_android_phones_in_ip · RTSP server lib: https://github.com/pedroSG94/RTSP-Server

---
*Feature research for: YiCamAlt v1.1 milestone — camera control, media, and new source classes*
*Researched: 2026-11-28*
