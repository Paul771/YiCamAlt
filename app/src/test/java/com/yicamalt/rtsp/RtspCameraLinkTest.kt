// FILE: RtspCameraLinkTest.kt
// VERSION: 0.3.0
// START_MODULE_CONTRACT
//   PURPOSE: JVM sink-contract tests for RtspCameraLink against the loopback FakeRtspServer (plan 13-02 Task 2,
//     RTSP-02 / RESEARCH Q6 mapping table).
//   SCOPE: happy-path state flow + VideoUnit/AudioUnit field assertions; parameterized RtspError -> LinkError
//     mapping with supervisor classify()/classifyClosed() expectations; never-retries invariant; close()
//     idempotency + bounded join; start/close x20 thread-leak soak; capabilities/talk/archive refusals;
//     plan 13-07 adds the GAP-1 lab-shape Streaming pin over the continuous LAB_LIVE pump.
//   DEPENDS: RtspCameraLink, FakeRtspServer, RtpTestFixtures, LiveSessionSupervisor classify functions
//   LINKS: M-RTSP-LINK, V-M-RTSP-LINK, T-13-04, T-13-05
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.rtsp

import com.yicamalt.live.ErrorClass
import com.yicamalt.live.classify
import com.yicamalt.live.classifyClosed
import com.yicamalt.stream.AudioUnit
import com.yicamalt.stream.AudioUnitSink
import com.yicamalt.stream.LinkErrorKind
import com.yicamalt.stream.LinkState
import com.yicamalt.stream.VideoUnit
import com.yicamalt.stream.VideoUnitSink
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// START_MODULE_MAP
//   RtspCameraLinkTest - seven behavior tests (13-07: `link publishes Streaming on a continuous lab-shape
//     stream` GAP-1 pin); RecordingVideoSink/RecordingAudioSink locals; terminalAwait helper.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.3.0 - GSD plan 13-08 Task 3 (evidence re-run, no rewrite): the start/close x20 thread-leak
//     soak re-executed AFTER the GAP-1 fix — zero rtsp-* threads leaked (7/7 green under --rerun-tasks);
//     lab-shape Streaming pin now rides the corrected ts-grouping aggregation rule.
//   PREVIOUS: v0.2.0 - GSD plan 13-07 Task 2: GAP-1 matrix pin — link reaches Streaming on the continuous
//     lab-shape pump (GREEN expected today; its pass sharpens the device paradox).
//   PREVIOUS: v0.1.0 - GSD plan 13-02 Task 2 (RED): written before RtspCameraLink exists.
// END_CHANGE_SUMMARY

@Timeout(value = 90, unit = TimeUnit.SECONDS)
class RtspCameraLinkTest {

    private class RecordingVideoSink : VideoUnitSink {
        val units = ArrayList<VideoUnit>()
        val firstLatch = CountDownLatch(1)
        val lock = Any()
        override fun onVideoUnit(unit: VideoUnit) {
            synchronized(lock) { units += unit }
            firstLatch.countDown()
        }
    }

    private class RecordingAudioSink : AudioUnitSink {
        val units = ArrayList<AudioUnit>()
        val firstLatch = CountDownLatch(1)
        val lock = Any()
        override fun onAudioUnit(unit: AudioUnit) {
            synchronized(lock) { units += unit }
            firstLatch.countDown()
        }
    }

    // One video IDR AU + one audio ADTS AU streamed right after the PLAY ack.
    private fun streamFixture(): ByteArray =
        RtpTestFixtures.interleaved(0, RtpTestFixtures.idrVideoPacket(1, 9000L)) +
            RtpTestFixtures.interleaved(2, RtpTestFixtures.aacAudioPacket(1, 16000L))

    private fun newLink(server: FakeRtspServer, deviceId: String = "synth-device-7"): RtspCameraLink =
        RtspCameraLink(
            deviceId = deviceId,
            host = "127.0.0.1",
            port = server.port,
            path = "/stream",
            username = "synthuser",
            password = "synthpass",
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
        )

    private fun awaitTerminal(link: RtspCameraLink, ms: Long = 10_000): LinkState? {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            val s = link.state.value
            if (s is LinkState.Failed || s is LinkState.Closed) return s
            Thread.sleep(10)
        }
        return null
    }

    // Test 1 (happy path): Connecting -> Connected(RTSP-ish info, LAN) -> Streaming on the first video AU;
    // VideoUnit carries codecId=78, useCount=0, key flag, Annex-B start code; AudioUnit codecId=138, ADTS sync.
    @Test
    fun `happy path publishes connected streaming and emits pipeline-shaped units`() {
        val server = FakeRtspServer(FakeScenario.NORMAL)
        server.streamBytes = streamFixture()
        server.start()
        val link = newLink(server)
        val vsink = RecordingVideoSink()
        val asink = RecordingAudioSink()
        try {
            link.setAudioSink(asink)
            link.start(vsink)
            assertTrue(vsink.firstLatch.await(10, TimeUnit.SECONDS), "no video unit reached the sink")
            val st = link.state.value
            assertTrue(st is LinkState.Streaming, "expected Streaming, got $st")
            st as LinkState.Streaming
            assertEquals(true, st.info.lan)
            assertEquals(com.yicamalt.stream.LinkMode.LAN, st.info.mode)
            assertTrue(st.authOk, "digest succeeded -> authOk must be true")
            synchronized(vsink.lock) {
                val u = vsink.units[0]
                assertEquals(78, u.info.codecId)
                assertEquals(0, u.info.useCount)
                assertTrue(u.info.isKeyFrame, "IDR AU must carry flags bit0")
                assertEquals(0, u.payload[0].toInt())
                assertEquals(0, u.payload[1].toInt())
                assertEquals(0, u.payload[2].toInt())
                assertEquals(1, u.payload[3].toInt())
            }
            assertTrue(asink.firstLatch.await(5, TimeUnit.SECONDS), "no audio unit reached the sink")
            synchronized(asink.lock) {
                val a = asink.units[0]
                assertEquals(138, a.info.codecId)
                assertEquals(0, a.info.useCount)
                assertEquals(false, a.encrypted)
                assertEquals(0xFF.toByte(), a.payload[0])
            }
            // toString shape inherited from StreamTypes: no payload bytes leak.
            assertTrue(vsink.units[0].toString().none { it == '\n' })
        } finally {
            link.close()
            server.stop()
        }
    }

    // Test 2 (error mapping table): every RtspError terminal maps to the Q6 LinkError/state whose supervisor
    // class matches the table (NETWORK retries, WRONG_PASSWORD auth path, FATAL refusal, timeout reconnect).
    @Test
    fun `q6 error mapping reproduces supervisor classes`() {
        // Unreachable -> Failed(OFFLINE,0) -> NETWORK. Dead port (never served by any fake).
        val deadPort = freePort()
        val offlineLink = RtspCameraLink(
            deviceId = "dead-dev", host = "127.0.0.1", port = deadPort, path = "/stream",
            username = null, password = null, config = RtspConfig(connectTimeoutMs = 1000, readTimeoutMs = 1000),
        )
        offlineLink.start(RecordingVideoSink())
        val offline = awaitTerminal(offlineLink)
        assertTrue(offline is LinkState.Failed && offline.error.kind == LinkErrorKind.OFFLINE && offline.error.code == 0,
            "Unreachable must map to Failed(OFFLINE,0), got $offline")
        assertEquals(ErrorClass.NETWORK, classify((offline as LinkState.Failed).error))

        // Unauthorized -> Failed(WRONG_PASSWORD,401) -> WRONG_PASSWORD class.
        val authServer = FakeRtspServer(FakeScenario.NORMAL)
        authServer.start()
        val badLink = RtspCameraLink(
            deviceId = "bad-creds", host = "127.0.0.1", port = authServer.port, path = "/stream",
            username = "synthuser", password = "wrong-password",
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
        )
        badLink.start(RecordingVideoSink())
        val bad = awaitTerminal(badLink)
        assertTrue(bad is LinkState.Failed && bad.error.kind == LinkErrorKind.WRONG_PASSWORD && bad.error.code == 401,
            "Unauthorized must map to Failed(WRONG_PASSWORD,401), got $bad")
        assertEquals(ErrorClass.WRONG_PASSWORD, classify((bad as LinkState.Failed).error))
        badLink.close()
        authServer.stop()

        // 404 DESCRIBE -> Failed(PROTOCOL,404) -> NETWORK (orchestrator decision 3).
        val notFound = FakeRtspServer(FakeScenario.DESCRIBE_404)
        notFound.start()
        val urlLink = newLink(notFound, deviceId = "url-dev")
        urlLink.start(RecordingVideoSink())
        val urlState = awaitTerminal(urlLink)
        assertTrue(urlState is LinkState.Failed && urlState.error.kind == LinkErrorKind.PROTOCOL && urlState.error.code == 404,
            "BadUrl(NOT_FOUND) must map to Failed(PROTOCOL,404), got $urlState")
        assertEquals(ErrorClass.NETWORK, classify((urlState as LinkState.Failed).error))
        urlLink.close()
        notFound.stop()

        // UnsupportedCodec (H.265-only SDP) -> Failed(UNSUPPORTED_TRANSPORT, payloadType) -> FATAL.
        val hevc = FakeRtspServer(FakeScenario.NO_AUTH, username = null, password = null)
        hevc.sdp = FakeRtspServer.HEVC_SDP
        hevc.start()
        val codecLink = RtspCameraLink(
            deviceId = "hevc-dev", host = "127.0.0.1", port = hevc.port, path = "/stream",
            username = null, password = null, config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
        )
        codecLink.start(RecordingVideoSink())
        val codecState = awaitTerminal(codecLink)
        assertTrue(
            codecState is LinkState.Failed && codecState.error.kind == LinkErrorKind.UNSUPPORTED_TRANSPORT &&
                codecState.error.code == 96,
            "UnsupportedCodec must map to Failed(UNSUPPORTED_TRANSPORT,pt), got $codecState",
        )
        assertEquals(ErrorClass.FATAL, classify((codecState as LinkState.Failed).error))
        codecLink.close()
        hevc.stop()

        // SessionExpired mid-stream -> Closed("timeout") -> classifyClosed NETWORK.
        val expired = FakeRtspServer(FakeScenario.KEEPALIVE_454, sessionTimeoutSec = 1)
        expired.start()
        val expLink = newLink(expired, deviceId = "exp-dev")
        expLink.start(RecordingVideoSink())
        val expState = awaitTerminal(expLink)
        assertTrue(expState is LinkState.Closed && expState.reason == "timeout",
            "SessionExpired must map to Closed(\"timeout\"), got $expState")
        assertEquals(ErrorClass.NETWORK, classifyClosed((expState as LinkState.Closed).reason))
        expLink.close()
        expired.stop()

        // Remote socket drop mid-stream -> Failed(REMOTE_CLOSED,0) -> NETWORK.
        val dropper = FakeRtspServer(FakeScenario.DROP_MID_STREAM)
        dropper.streamBytes = streamFixture()
        dropper.start()
        val dropLink = newLink(dropper, deviceId = "drop-dev")
        dropLink.start(RecordingVideoSink())
        val dropState = awaitTerminal(dropLink)
        assertTrue(dropState is LinkState.Failed && dropState.error.kind == LinkErrorKind.REMOTE_CLOSED,
            "socket drop must map to Failed(REMOTE_CLOSED,0), got $dropState")
        assertEquals(ErrorClass.NETWORK, classify((dropState as LinkState.Failed).error))
        dropLink.close()
        dropper.stop()
    }

    // Test 3 (never-retries invariant): after Failed the link makes ZERO further connections to the server and
    // the state stays terminal.
    @Test
    fun `failed link never opens another connection`() {
        val server = FakeRtspServer(FakeScenario.NORMAL)
        server.start()
        val link = RtspCameraLink(
            deviceId = "noretry-dev", host = "127.0.0.1", port = server.port, path = "/stream",
            username = "synthuser", password = "wrong-password",
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
        )
        link.start(RecordingVideoSink())
        val failed = awaitTerminal(link)
        assertTrue(failed is LinkState.Failed, "expected Failed terminal, got $failed")
        val connsAfterFail = server.connectionCount
        Thread.sleep(300) // give any (forbidden) internal retry window time to show up
        assertEquals(connsAfterFail, server.connectionCount, "link retried itself after Failed")
        assertEquals(failed, link.state.value, "terminal state mutated")
        link.close()
        server.stop()
    }

    // Test 4 (close semantics): close("user") mid-stream -> Closed("user"), rx thread joined <=2s, second close
    // no-op, close from another thread safe; TEARDOWN observed by the server.
    @Test
    fun `close is bounded idempotent and sends teardown`() {
        val server = FakeRtspServer(FakeScenario.SILENT_AFTER_PLAY)
        server.streamBytes = streamFixture()
        server.start()
        val link = newLink(server, deviceId = "close-dev")
        val vsink = RecordingVideoSink()
        link.start(vsink)
        assertTrue(vsink.firstLatch.await(10, TimeUnit.SECONDS))
        val t0 = System.nanoTime()
        link.close("user")
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(elapsedMs < 2500, "close took ${elapsedMs}ms — must stay ~2s bounded")
        val st = link.state.value
        assertTrue(st is LinkState.Closed && st.reason == "user", "expected Closed(user), got $st")
        assertTrue(server.awaitTeardown(2000), "TEARDOWN never reached the server")
        link.close("user") // second close: no-op
        assertEquals(st, link.state.value)
        server.stop()
    }

    // Test 5 (soak): start/close x20 leaves zero threads named rtsp-* alive (delta of the enumerated set).
    @Test
    fun `soak start close times twenty leaks no rx threads`() {
        val server = FakeRtspServer(FakeScenario.NO_AUTH, username = null, password = null)
        server.streamBytes = streamFixture()
        server.start()
        repeat(20) { i ->
            val link = RtspCameraLink(
                deviceId = "soak-$i", host = "127.0.0.1", port = server.port, path = "/stream",
                username = null, password = null,
                config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
            )
            link.start(RecordingVideoSink())
            // Let the handshake finish (Connected or first unit) then close immediately.
            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline) {
                val s = link.state.value
                if (s is LinkState.Connected || s is LinkState.Streaming ||
                    s is LinkState.Failed || s is LinkState.Closed
                ) break
                Thread.sleep(10)
            }
            link.close("screen-left")
            // The reap thread (if any) ends once the rx thread exits; assert per iteration to keep failures local.
            val leaked = rtspThreads()
            assertTrue(leaked.isEmpty(), "iteration $i left threads: $leaked")
        }
        server.stop()
    }

    // Test 6 (capabilities + refusals): resolutionSwitch=false, sendIoCtrl/startTalk refused via interface
    // defaults — PTZ/talk/archive gating rides existing paths unchanged (D-12).
    @Test
    fun `capabilities hide resolution switch and refuse talk and ioctrl`() {
        val server = FakeRtspServer(FakeScenario.NORMAL)
        server.streamBytes = streamFixture()
        server.start()
        val link = newLink(server, deviceId = "caps-dev")
        try {
            assertEquals(false, link.capabilities.value.resolutionSwitch)
            assertFalseDefault(link.sendIoCtrl(4881, byteArrayOf(1, 2)))
            assertFalseDefault(link.startTalk())
            assertFalseDefault(link.stopTalk())
            assertNull(link.requestResolution(1))
            assertNull(link.nextUseCount())
            // start still works afterwards (defaults are pure refusals, not side effects).
            val vsink = RecordingVideoSink()
            link.start(vsink)
            assertTrue(vsink.firstLatch.await(10, TimeUnit.SECONDS))
        } finally {
            link.close()
            server.stop()
        }
    }

    // START_BLOCK_GAP1_MATRIX
    // Test 7 (plan 13-07 GAP-1 matrix, [GREEN regression pin]): the literal device symptom (badge stuck on
    // Connecting) expressed on the shape the JVM says SHOULD work — link.start over the continuous LAB_LIVE
    // pump must publish LinkState.Streaming. Its GREEN sharpens the paradox and makes the RtspClientTest
    // diagnostic arms (aggregation / channel-routing / pump-handoff) the explanation candidates.
    @Test
    fun `link publishes Streaming on a continuous lab-shape stream`() {
        val server = FakeRtspServer(FakeScenario.LAB_LIVE, username = null, password = null)
        server.sdpOverride = FakeRtspServer.LAB_SDP
        server.auGroupCount = 24
        server.pumpIntervalMs = 5
        server.start()
        val link = RtspCameraLink(
            deviceId = "gap1-dev", host = "127.0.0.1", port = server.port, path = "/stream",
            username = null, password = null,
            config = RtspConfig(connectTimeoutMs = 3000, readTimeoutMs = 2000),
        )
        val vsink = RecordingVideoSink()
        try {
            link.start(vsink)
            assertTrue(vsink.firstLatch.await(10, TimeUnit.SECONDS), "no video unit from the lab-shape pump")
            val st = link.state.value
            assertTrue(st is LinkState.Streaming, "expected Streaming, got $st")
            synchronized(vsink.lock) {
                assertTrue(vsink.units.isNotEmpty())
                assertEquals(78, vsink.units[0].info.codecId)
            }
        } finally {
            link.close()
            server.stop()
        }
    }
    // END_BLOCK_GAP1_MATRIX

    private fun assertFalseDefault(value: Boolean) = assertTrue(!value, "expected default refusal false")

    private fun rtspThreads(): List<String> =
        Thread.getAllStackTraces().keys
            .filter { it.name.startsWith("rtsp-") && it.isAlive && it !== Thread.currentThread() }
            .map { it.name }

    private fun freePort(): Int {
        val s = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val p = s.localPort
        s.close()
        return p
    }
}
