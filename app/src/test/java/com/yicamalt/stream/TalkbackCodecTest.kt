// FILE: TalkbackCodecTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Unit tests for TalkbackCodec wire framing: SPEAKERSTART/STOP, ADTS header, TNP ch=1 + AES-ECB, TUTK SFrameInfo.
//   SCOPE: IOCTRL 848/849 BE & LE, tutkAvStream(4), wrapAdts 16 kHz mono AAC-LC, encodeTnpAudioPacket (v1/v2+cipher), encodeTutkFrameInfo.
//   DEPENDS: M-STREAM-CORE (TalkbackCodec, TnpCodec, AudioCodec)
//   LINKS: V-M-STREAM-CORE
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.stream

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

// START_MODULE_MAP
//   TalkbackCodecTest - unit tests for TNP/TUTK talk-back IOCTRL payloads, ADTS framing, AES-ECB block encryption, and SFrameInfo.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - GSD plan 12-01 Task 1: initial TalkbackCodecTest covering all 4 protocol vectors.
// END_CHANGE_SUMMARY

class TalkbackCodecTest {

    // START_BLOCK_TEST_IOCTRL_PAYLOADS
    @Test
    fun `speakerStart and speakerStop and tutkAvStream match wire layouts`() {
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x01),
            TalkbackCodec.speakerStart(bigEndian = true),
        )
        assertArrayEquals(
            byteArrayOf(0x01, 0x00, 0x00, 0x00),
            TalkbackCodec.speakerStart(bigEndian = false),
        )
        assertArrayEquals(
            ByteArray(8),
            TalkbackCodec.speakerStop(),
        )
        assertArrayEquals(
            byteArrayOf(0x04, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            TalkbackCodec.tutkAvStream(channel = 4),
        )
    }
    // END_BLOCK_TEST_IOCTRL_PAYLOADS

    // START_BLOCK_TEST_ADTS_WRAP
    @Test
    fun `wrapAdts prepends 7-byte 16kHz mono AAC-LC header and preserves payload`() {
        val raw = byteArrayOf(0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C)
        val adts = TalkbackCodec.wrapAdts(raw, freqIndex = 8, channels = 1)
        val expectedLen = 7 + raw.size // 13

        assertEquals(expectedLen, adts.size)
        assertEquals(0xFF.toByte(), adts[0])
        assertEquals(0xF1.toByte(), adts[1])
        // profileIdx=1 (AAC-LC) -> 01, freqIndex=8 -> 1000, ch>>2=0 -> 01_1000_0_0 = 0x60
        assertEquals(0x60.toByte(), adts[2])
        // ch&3=1 -> 01, frameLen>>11=0 -> 01_000000 = 0x40
        assertEquals(0x40.toByte(), adts[3])
        // (13 >> 3) & 0xFF = 1
        assertEquals(0x01.toByte(), adts[4])
        // ((13 & 7) << 5) | 0x1F = (5 << 5) | 0x1F = 0xBF
        assertEquals(0xBF.toByte(), adts[5])
        assertEquals(0xFC.toByte(), adts[6])
        assertArrayEquals(raw, adts.copyOfRange(7, adts.size))
    }
    // END_BLOCK_TEST_ADTS_WRAP

    // START_BLOCK_TEST_TNP_AUDIO_PACKET
    @Test
    fun `encodeTnpAudioPacket builds 32B header and encrypts full 16B blocks only when headerVersion ge 2`() {
        val adtsFrame = ByteArray(20) { (it + 1).toByte() } // 16 full + 4 tail
        val password15 = "123456789012345" // + "0" = 16 ASCII bytes
        val encCipher = TalkbackCodec.buildAudioEncryptCipher(password15)
        assertNotNull(encCipher)
        assertNull(TalkbackCodec.buildAudioEncryptCipher("short"))
        assertNull(TalkbackCodec.buildAudioEncryptCipher(null))

        // headerVersion = 2 with cipher -> first 16B encrypted, last 4B plain
        val v2Packet = TalkbackCodec.encodeTnpAudioPacket(
            headerVersion = 2,
            timestampMs = 0x01020304,
            adtsFrame = adtsFrame,
            cipher = encCipher,
        )
        assertEquals(32 + adtsFrame.size, v2Packet.size)
        assertEquals(2.toByte(), v2Packet[0])
        assertEquals(TnpCodec.IOTYPE_AUDIO.toByte(), v2Packet[1])
        val bbV2 = ByteBuffer.wrap(v2Packet).order(ByteOrder.BIG_ENDIAN)
        assertEquals(adtsFrame.size + 24, bbV2.getInt(4))
        assertEquals(138.toShort(), bbV2.getShort(8))
        assertEquals(2.toByte(), v2Packet[10])
        assertEquals(0x01020304, bbV2.getInt(20))

        // Tail bytes [48..51] remain unencrypted
        assertArrayEquals(adtsFrame.copyOfRange(16, 20), v2Packet.copyOfRange(48, 52))

        // Decrypting first 16B block recovers original payload[0..15]
        val decCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec((password15 + "0").toByteArray(Charsets.US_ASCII), "AES"))
        }
        val decryptedFirst16 = decCipher.doFinal(v2Packet, 32, 16)
        assertArrayEquals(adtsFrame.copyOfRange(0, 16), decryptedFirst16)

        // headerVersion = 1 -> payload unencrypted even if cipher != null
        val v1Packet = TalkbackCodec.encodeTnpAudioPacket(
            headerVersion = 1,
            timestampMs = 42,
            adtsFrame = adtsFrame,
            cipher = encCipher,
        )
        assertEquals(1.toByte(), v1Packet[0])
        assertArrayEquals(adtsFrame, v1Packet.copyOfRange(32, v1Packet.size))
    }
    // END_BLOCK_TEST_TNP_AUDIO_PACKET

    // START_BLOCK_TEST_TUTK_FRAME_INFO
    @Test
    fun `encodeTutkFrameInfo builds 16-byte LE SFrameInfo`() {
        val info = TalkbackCodec.encodeTutkFrameInfo(timestampMs = 0x11223344)
        assertEquals(16, info.size)
        val bb = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(138.toShort(), bb.getShort(0))
        assertEquals(2.toByte(), info[2])
        assertEquals(0x11223344, bb.getInt(12))
    }
    // END_BLOCK_TEST_TUTK_FRAME_INFO
}
