// FILE: RtspProbe.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: The D-05 availability gate — one probe RTSP dialog (OPTIONS + DESCRIBE + SETUP video -> TEARDOWN)
//     against the parsed URL parts BEFORE anything is persisted by the add/edit flow (RESEARCH Q4 recommended
//     form: same RtspClient, no second digest implementation, no OkHttp).
//   SCOPE: check(scheme, host, port, path, username, password): RtspError? - null = source usable; the first
//     typed RtspError wins. rtsps:// has no TLS socket factory this phase -> Protocol("rtsps-unsupported").
//     No writes, no state beyond the one client instance; synchronous on Dispatchers.IO.
//   THREADS: RtspClient owns exactly one daemon dialog thread per call (default name rtsp-client-rx); close()
//     joins it bounded. Probe mode never sends PLAY, so the pump/keepalive loop never starts.
//   INVARIANTS: never retries (one connect attempt per call); a hang cannot outlive
//     connectTimeoutMs + readTimeoutMs + grace — then Timeout.
//   DEPENDS: RtspClient (probeMode flag added by this plan), RtspTypes, SdpParser (Ok plan = supported video track)
//   LINKS: M-RTSP-CORE, V-M-RTSP-SOURCES, plan 13-04 Task 2, D-05, T-13-11
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
//   REDACTION (T-13-10): logs carry result tokens only — never host/user/pass/URL.
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

// START_MODULE_MAP
//   RtspProbe - @Singleton: suspend check(parts..., username, password): RtspError? via one RtspClient dialog.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 13-04 Task 2: created. Pass condition = SDP Ok AND the SETUP(video[,audio])
//     channel pair resolved, with NO error terminal — PLAY is never sent (probeMode). Audio SETUP failure
//     inside the client degrades to silent-live and does not fail the probe.
// END_CHANGE_SUMMARY

@Singleton
open class RtspProbe(
    private val config: RtspConfig = RtspConfig(),
) {

    // START_CONTRACT: check
    //   PURPOSE: Probe one candidate source for the add/edit form.
    //   INPUTS: { scheme: String ("rtsp" today); host, port, path: URL parts (already parsed, no userinfo);
    //     username / password: String? - separate form fields }
    //   OUTPUTS: { RtspError? - null when OPTIONS+DESCRIBE+SETUP(video) all succeed; the terminal error otherwise }
    //   SIDE_EFFECTS: ONE TCP connect attempt + TEARDOWN (best-effort via client.close); one value-free
    //     [Rtsp][probe][BLOCK_PROBE] log line (result token only)
    //   LINKS: RtspClient(probeMode=true), plan 13-04 AddRtspSourceViewModel.save
    // END_CONTRACT: check
    open suspend fun check(
        scheme: String,
        host: String,
        port: Int,
        path: String,
        username: String?,
        password: String?,
    ): RtspError? {
        // START_BLOCK_PROBE
        if (!scheme.equals("rtsp", ignoreCase = true)) {
            // rtsps/TLS is out of scope this phase (ROADMAP); say so instead of a confusing connect error.
            Timber.d("[Rtsp][probe][BLOCK_PROBE] result=scheme-unsupported")
            return RtspError.Protocol("rtsps-unsupported")
        }
        return withContext(Dispatchers.IO) {
            val setupDone = AtomicBoolean(false)
            val sdpOk = AtomicBoolean(false)
            val done = CountDownLatch(1)
            val result = arrayOfNulls<RtspError>(1)
            val client = RtspClient(
                host = host,
                port = port,
                path = path,
                username = username,
                password = password,
                config = config,
                probeMode = true,
                listener = object : RtspClientListener {
                    override fun onSdp(result: SdpResult) {
                        sdpOk.set(result is SdpResult.Ok)
                    }

                    override fun onConnected(connectMs: Int) = Unit // never in probe mode

                    override fun onRtpChannelPair(video: Pair<Int, Int>, audio: Pair<Int, Int>?) {
                        // Reached right after SETUP(video) OK (+ optional audio SETUP): stop the dialog here.
                        setupDone.set(true)
                        done.countDown()
                    }

                    override fun onVideoAu(au: VideoAu) = Unit
                    override fun onAudioAu(au: AudioAu) = Unit
                    override fun onRtpPacket(channel: Int, size: Int) = Unit

                    override fun onTerminal(error: RtspError?, closedReason: String?) {
                        if (error != null && result[0] == null) result[0] = error
                        done.countDown()
                    }
                },
            )
            client.startAsync()
            val awaited = done.await(
                (config.readTimeoutMs + config.connectTimeoutMs).toLong() + 2_000L,
                TimeUnit.MILLISECONDS,
            )
            client.close("probe-done")
            val outcome: RtspError? = when {
                !awaited -> RtspError.Timeout
                result[0] != null -> result[0]
                setupDone.get() && sdpOk.get() -> null
                else -> RtspError.Protocol("probe_incomplete")
            }
            Timber.d(
                "[Rtsp][probe][BLOCK_PROBE] result=%s",
                if (outcome == null) "ok" else outcome.javaClass.simpleName.lowercase(),
            )
            outcome
        }
        // END_BLOCK_PROBE
    }
}
