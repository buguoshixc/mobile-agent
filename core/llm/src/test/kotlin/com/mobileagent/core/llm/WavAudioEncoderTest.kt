package com.mobileagent.core.llm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavAudioEncoderTest {

    @Test
    fun encodePcm16ToWavWritesValidRiffWaveHeaderAndPayload() {
        val pcm = byteArrayOf(
            0x00.toByte(), 0x00.toByte(),
            0xE8.toByte(), 0x03.toByte(),
            0x18.toByte(), 0xFC.toByte(),
            0xFF.toByte(), 0x7F.toByte(),
        )

        val wav = WavAudioEncoder.encodePcm16ToWav(pcm)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val header = ByteBuffer.wrap(wav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, header.getInt(4))
        assertEquals(16, header.getInt(16))
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(28))
        assertEquals(2, header.getShort(32).toInt())
        assertEquals(16, header.getShort(34).toInt())
        assertEquals(pcm.size, header.getInt(40))

        val payload = wav.copyOfRange(44, wav.size)
        assertArrayEquals(pcm, payload)
    }

    @Test
    fun encodePcm16ToWavSupportsCustomSampleRateChannelsAndEmptyData() {
        val pcm = ByteArray(12) { it.toByte() }
        val stereoWav = WavAudioEncoder.encodePcm16ToWav(
            pcmBytes = pcm,
            sampleRate = 44_100,
            channels = 2,
            bitsPerSample = 16,
        )
        val header = ByteBuffer.wrap(stereoWav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, header.getShort(22).toInt())
        assertEquals(44_100, header.getInt(24))
        assertEquals(44_100 * 2 * 2, header.getInt(28))
        assertEquals(4, header.getShort(32).toInt())
        assertEquals(pcm.size, header.getInt(40))
        assertEquals(44 + pcm.size, stereoWav.size)

        val emptyWav = WavAudioEncoder.encodePcm16ToWav(ByteArray(0))
        assertEquals(44, emptyWav.size)
        val emptyHeader = ByteBuffer.wrap(emptyWav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36, emptyHeader.getInt(4))
        assertEquals(0, emptyHeader.getInt(40))
    }

    @Test
    fun calculateNormalizedAmplitudeMeasuresRmsAndRespectsLength() {
        assertEquals(0f, WavAudioEncoder.calculateNormalizedAmplitude(ByteArray(0)), 0f)
        assertEquals(0f, WavAudioEncoder.calculateNormalizedAmplitude(ByteArray(2)), 0f)
        assertEquals(0f, WavAudioEncoder.calculateNormalizedAmplitude(byteArrayOf(0x00)), 0f)

        // A single -32768 sample hits the full-scale ceiling.
        val fullScale = byteArrayOf(0x00, 0x80.toByte())
        assertEquals(1f, WavAudioEncoder.calculateNormalizedAmplitude(fullScale), 1e-4f)

        // +32767 is also near full scale.
        val maxPositive = byteArrayOf(0xFF.toByte(), 0x7F)
        assertTrue(WavAudioEncoder.calculateNormalizedAmplitude(maxPositive) > 0.999f)

        // 16384 / 32768 = 0.5.
        val halfScale = byteArrayOf(0x00, 0x40)
        assertEquals(0.5f, WavAudioEncoder.calculateNormalizedAmplitude(halfScale), 1e-4f)

        val silenceThenLoud = byteArrayOf(
            0x00, 0x00,
            0x00, 0x00,
            0x00, 0x80.toByte(),
        )
        assertEquals(0f, WavAudioEncoder.calculateNormalizedAmplitude(silenceThenLoud, length = 4), 0f)
        assertEquals(0f, WavAudioEncoder.calculateNormalizedAmplitude(silenceThenLoud, length = -3), 0f)
        assertEquals(
            WavAudioEncoder.calculateNormalizedAmplitude(silenceThenLoud),
            WavAudioEncoder.calculateNormalizedAmplitude(silenceThenLoud, length = 100),
            1e-6f,
        )
    }
}
