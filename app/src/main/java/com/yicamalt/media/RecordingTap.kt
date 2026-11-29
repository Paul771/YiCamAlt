// FILE: RecordingTap.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Passive recording tee over the existing frame/audio sinks (Pitfall 1): forward unconditionally to
//     the pipeline, then hand a deep copy to the recorder while it is active. The pipeline's fail-open invariant
//     is untouched - the tap never buffers and never adds locks beyond the recorder's own bounded queue.
//   SCOPE: RecordingVideoTap (DecodableFrameSink decorator) and RecordingAudioTap (AacFrameSink decorator that
//     also records the first AAC frame arrival for the coordinator's D-02 availability decision, plan 08-03).
//   THREADS: onFrame / onAacFrame run on the pipeline reader / audio threads. The only work beyond forwarding is
//     a @Volatile flag read plus the recorder's copy+offer, which never blocks and never throws across the module
//     boundary. Zero-cost off path is a volatile read.
//   DEPENDS: M-STREAM-CORE (DecodableFrame, DecodableFrameSink, AacConfig, AacFrameSink), M-MEDIA-RECORD (Mp4Recorder)
//   LINKS: M-MEDIA-RECORD, M-MEDIA-RENDER, M-STREAM-CORE
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.media

import com.yicamalt.stream.AacConfig
import com.yicamalt.stream.AacFrameSink
import com.yicamalt.stream.DecodableFrame
import com.yicamalt.stream.DecodableFrameSink

// START_MODULE_MAP
//   RecordingVideoTap - DecodableFrameSink: forwards to inner, then recorder.onVideoFrame while recorder.active.
//   RecordingAudioTap - AacFrameSink: forwards to inner, then recorder.onAudioFrame while recorder.active;
//     audioSeenAtMs records the first AAC frame wall-clock arrival (D-02; read by plan 08-03).
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 08-01: created (Pitfall 1 tee + D-02 audio availability timestamp).
//     INVARIANT: forwarding happens first and unconditionally; recording never changes the forwarded payload.
// END_CHANGE_SUMMARY

// START_CONTRACT: RecordingVideoTap
//   PURPOSE: Tee the DecodableFrameSink chain: the decoder path is forwarded first, a copied frame is offered to
//     the recorder second (passive observer, DefaultMediaSession key-frame tee + AudioSwitch precedents).
//   INPUTS: { inner: DecodableFrameSink? - the pipeline's next sink (nullable, @Volatile, swap-friendly);
//     recorder: Mp4Recorder - the engine behind the tap }
//   OUTPUTS: { RecordingVideoTap : DecodableFrameSink }
//   SIDE_EFFECTS: recorder.onVideoFrame copies the frame into the recorder's bounded queue while active;
//     onUnsupportedCodec forwards unchanged (recording tracks codec identity via frames only).
//   LINKS: M-MEDIA-RECORD, M-STREAM-CORE, M-MEDIA-RENDER
// END_CONTRACT: RecordingVideoTap
class RecordingVideoTap(
    @Volatile var inner: DecodableFrameSink?,
    private val recorder: Mp4Recorder,
) : DecodableFrameSink {

    // START_BLOCK_TAP_VIDEO
    override fun onFrame(frame: DecodableFrame) {
        inner?.onFrame(frame)
        if (recorder.active) recorder.onVideoFrame(frame)
    }
    // END_BLOCK_TAP_VIDEO

    override fun onUnsupportedCodec(codecId: Int) {
        inner?.onUnsupportedCodec(codecId)
    }
}

// START_CONTRACT: RecordingAudioTap
//   PURPOSE: Tee the AacFrameSink chain for recording (D-01: raw AAC AU + csd-0 is the direct MediaMuxer AAC
//     track input) and record the first AAC arrival for the D-02 availability decision.
//   INPUTS: { inner: AacFrameSink? - the pipeline's next audio sink; recorder: Mp4Recorder }
//   OUTPUTS: { RecordingAudioTap : AacFrameSink; audioSeenAtMs: Long? - first AAC frame wall-clock arrival, null
//     until the first frame }
//   SIDE_EFFECTS: recorder.onAudioFrame copies the frame into the recorder's bounded queue while active;
//     audioSeenAtMs is set once (first frame ever seen, regardless of recording state - it describes the stream).
//   LINKS: M-MEDIA-RECORD, M-STREAM-CORE, M-LIVE-RECORD (plan 08-03 reads audioSeenAtMs)
// END_CONTRACT: RecordingAudioTap
class RecordingAudioTap(
    @Volatile var inner: AacFrameSink?,
    private val recorder: Mp4Recorder,
) : AacFrameSink {

    @Volatile var audioSeenAtMs: Long? = null
        private set

    // START_BLOCK_TAP_AUDIO
    override fun onAacFrame(config: AacConfig, frame: ByteArray, ptsUs: Long) {
        if (audioSeenAtMs == null) audioSeenAtMs = System.currentTimeMillis()
        inner?.onAacFrame(config, frame, ptsUs)
        if (recorder.active) recorder.onAudioFrame(config, frame, ptsUs)
    }
    // END_BLOCK_TAP_AUDIO
}
