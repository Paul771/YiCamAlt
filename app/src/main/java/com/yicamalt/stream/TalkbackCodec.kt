// FILE: TalkbackCodec.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Byte-exact TNP/TUTK talk-back IOCTRL payloads, 7-byte ADTS header wrapper, TNP ch=1 audio packetizer
//     with AES-ECB encryption, and TUTK 16-byte SFrameInfo builder.
//   SCOPE: Constants (IOCTRL_SPEAKER_START, IOCTRL_SPEAKER_STOP, TALK_MODE_HALF_DUPLEX, TUTK_TALK_CHANNEL,
//     AUDIO_CODEC_AAC, TNP_FRAME_FLAGS, ADTS_HEADER_SIZE, TUTK_FRAME_INFO_SIZE), speakerStart, speakerStop,
//     tutkAvStream, wrapAdts, buildAudioEncryptCipher, encodeTnpAudioPacket, encodeTutkFrameInfo.
//   DEPENDS: M-STREAM-CORE (TnpCodec, AudioCodec)
//   LINKS: M-STREAM-CORE, V-M-STREAM-CORE, M-TNP-LINK, M-TUTK-LINK
//   ROLE: RUNTIME
//   MAP_MODE: EXPORTS
// END_MODULE_CONTRACT
package com.yicamalt.stream

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

// START_MODULE_MAP
//   TalkbackCodec - object: constants and pure byte-encoding helpers for TNP/TUTK half-duplex talk-back.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-01 Task 1: created TalkbackCodec for Phase 12 talk-back protocol.
//     INVARIANT: nothing here logs; password key material is zero-filled immediately after SecretKeySpec creation.
// END_CHANGE_SUMMARY

object TalkbackCodec {
    const val IOCTRL_SPEAKER_START = 848
    const val IOCTRL_SPEAKER_STOP = 849
    const val TALK_MODE_HALF_DUPLEX = 1
    const val TUTK_TALK_CHANNEL = 4
    const val AUDIO_CODEC_AAC = 138
    const val TNP_FRAME_FLAGS = 2
    const val ADTS_HEADER_SIZE = 7
    const val TUTK_FRAME_INFO_SIZE = 16

    private const val AES_BLOCK_SIZE = 16
    private const val AES_TRANSFORMATION = "AES/ECB/NoPadding"

    // START_CONTRACT: speakerStart
    //   PURPOSE: Encode 4-byte SPEAKERSTART (848) payload with talkMode = 1 in transport byte order.
    //   INPUTS: { bigEndian: Boolean - true for TNP, false for TUTK }
    //   OUTPUTS: { ByteArray - 4-byte encoded talkMode }
    //   SIDE_EFFECTS: none
    //   LINKS: M-STREAM-CORE, M-TNP-LINK, M-TUTK-LINK
    // END_CONTRACT: speakerStart
    fun speakerStart(bigEndian: Boolean): ByteArray {
        // START_BLOCK_SPEAKER_START
        val order = if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        return ByteBuffer.allocate(4).order(order).putInt(TALK_MODE_HALF_DUPLEX).array()
        // END_BLOCK_SPEAKER_START
    }

    // START_CONTRACT: speakerStop
    //   PURPOSE: Encode 8-byte zero payload for SPEAKERSTOP (849).
    //   INPUTS: {}
    //   OUTPUTS: { ByteArray - 8 zero bytes }
    //   SIDE_EFFECTS: none
    //   LINKS: M-STREAM-CORE, M-TNP-LINK, M-TUTK-LINK
    // END_CONTRACT: speakerStop
    fun speakerStop(): ByteArray = ByteArray(8)

    // START_CONTRACT: tutkAvStream
    //   PURPOSE: Encode 8-byte LE SMsgAVIoctrlAVStream payload for TUTK IOCTRL 848 channel open.
    //   INPUTS: { channel: Int = TUTK_TALK_CHANNEL }
    //   OUTPUTS: { ByteArray - 8 bytes LE (i32 channel + 4 zero bytes) }
    //   SIDE_EFFECTS: none
    //   LINKS: M-STREAM-CORE, M-TUTK-LINK
    // END_CONTRACT: tutkAvStream
    fun tutkAvStream(channel: Int = TUTK_TALK_CHANNEL): ByteArray {
        // START_BLOCK_TUTK_AV_STREAM
        return ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(channel).array()
        // END_BLOCK_TUTK_AV_STREAM
    }

    // START_CONTRACT: wrapAdts
    //   PURPOSE: Prepend a 7-byte ADTS header (MPEG-4, AAC-LC) to a raw AAC access unit.
    //   INPUTS: { rawAac: ByteArray, freqIndex: Int = 8, channels: Int = 1 }
    //   OUTPUTS: { ByteArray - 7-byte ADTS header + rawAac }
    //   SIDE_EFFECTS: none
    //   LINKS: M-STREAM-CORE
    // END_CONTRACT: wrapAdts
    fun wrapAdts(rawAac: ByteArray, freqIndex: Int = 8, channels: Int = 1): ByteArray {
        // START_BLOCK_WRAP_ADTS
        val frameLen = rawAac.size + ADTS_HEADER_SIZE
        val out = ByteArray(frameLen)
        val profileIdx = 1 // AAC-LC = 2 - 1
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte() // MPEG-4, Layer 0, no CRC
        out[2] = ((profileIdx shl 6) or ((freqIndex and 0x0F) shl 2) or ((channels shr 2) and 0x01)).toByte()
        out[3] = (((channels and 0x03) shl 6) or ((frameLen shr 11) and 0x03)).toByte()
        out[4] = ((frameLen shr 3) and 0xFF).toByte()
        out[5] = (((frameLen and 0x07) shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
        System.arraycopy(rawAac, 0, out, ADTS_HEADER_SIZE, rawAac.size)
        return out
        // END_BLOCK_WRAP_ADTS
    }

    // START_CONTRACT: buildAudioEncryptCipher
    //   PURPOSE: Build AES/ECB/NoPadding ENCRYPT_MODE cipher from ASCII(password + "0") if key length is 16/24/32.
    //   INPUTS: { password: String? }
    //   OUTPUTS: { Cipher? - initialized cipher or null (fail-open) }
    //   SIDE_EFFECTS: zero-fills temporary key material byte array
    //   LINKS: M-STREAM-CORE, M-TNP-LINK
    // END_CONTRACT: buildAudioEncryptCipher
    fun buildAudioEncryptCipher(password: String?): Cipher? {
        // START_BLOCK_BUILD_ENCRYPT_CIPHER
        if (password == null) return null
        val material = (password + "0").toByteArray(Charsets.US_ASCII)
        try {
            if (material.size != 16 && material.size != 24 && material.size != 32) return null
            return Cipher.getInstance(AES_TRANSFORMATION).apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(material, "AES"))
            }
        } finally {
            material.fill(0)
        }
        // END_BLOCK_BUILD_ENCRYPT_CIPHER
    }

    // START_CONTRACT: encodeTnpAudioPacket
    //   PURPOSE: Build 8B TNPHead + 24B TNPFrameHead (0x8a) + ADTS payload (AES-ECB 16B blocks if headerVersion >= 2).
    //   INPUTS: { headerVersion: Int, timestampMs: Int, adtsFrame: ByteArray, cipher: Cipher? }
    //   OUTPUTS: { ByteArray - 32 + adtsFrame.size bytes ready for PPPP_Write on CH_AUDIO }
    //   SIDE_EFFECTS: none
    //   LINKS: M-STREAM-CORE, M-TNP-LINK
    // END_CONTRACT: encodeTnpAudioPacket
    fun encodeTnpAudioPacket(
        headerVersion: Int,
        timestampMs: Int,
        adtsFrame: ByteArray,
        cipher: Cipher?,
    ): ByteArray {
        // START_BLOCK_ENCODE_TNP_AUDIO
        val dataLen = adtsFrame.size
        val out = ByteArray(TnpCodec.HEAD_SIZE + TnpCodec.FRAME_HEAD_SIZE + dataLen)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        // TNPHead (8B)
        out[0] = headerVersion.toByte()
        out[1] = TnpCodec.IOTYPE_AUDIO.toByte()
        bb.putInt(4, dataLen + TnpCodec.FRAME_HEAD_SIZE)
        // TNPFrameHead (24B at offset 8)
        bb.putShort(8, AUDIO_CODEC_AAC.toShort())
        out[10] = TNP_FRAME_FLAGS.toByte()
        bb.putInt(20, timestampMs)
        // Payload at offset 32
        System.arraycopy(adtsFrame, 0, out, 32, dataLen)
        if (headerVersion >= 2 && cipher != null) {
            val full = (dataLen / AES_BLOCK_SIZE) * AES_BLOCK_SIZE
            if (full > 0) {
                cipher.doFinal(out, 32, full, out, 32)
            }
        }
        return out
        // END_BLOCK_ENCODE_TNP_AUDIO
    }

    // START_CONTRACT: encodeTutkFrameInfo
    //   PURPOSE: Build 16-byte Little-Endian SFrameInfo for TUTK avSendAudioData.
    //   INPUTS: { timestampMs: Int }
    //   OUTPUTS: { ByteArray - 16 bytes LE }
    //   SIDE_EFFECTS: none
    //   LINKS: M-STREAM-CORE, M-TUTK-LINK
    // END_CONTRACT: encodeTutkFrameInfo
    fun encodeTutkFrameInfo(timestampMs: Int): ByteArray {
        // START_BLOCK_ENCODE_TUTK_FRAME_INFO
        val out = ByteArray(TUTK_FRAME_INFO_SIZE)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0, AUDIO_CODEC_AAC.toShort())
        out[2] = TNP_FRAME_FLAGS.toByte()
        bb.putInt(12, timestampMs)
        return out
        // END_BLOCK_ENCODE_TUTK_FRAME_INFO
    }
}
