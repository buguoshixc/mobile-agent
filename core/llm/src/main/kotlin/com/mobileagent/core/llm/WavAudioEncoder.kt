package com.mobileagent.core.llm

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object WavAudioEncoder {
    fun encodePcm16ToWav(
        pcmBytes: ByteArray,
        sampleRate: Int = 16_000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val blockAlign = channels * bitsPerSample / 8
        val byteRate = sampleRate * blockAlign
        val dataSize = pcmBytes.size
        val buffer = ByteBuffer.allocate(WAV_HEADER_SIZE + dataSize)
            .order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1)
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(byteRate)
        buffer.putShort(blockAlign.toShort())
        buffer.putShort(bitsPerSample.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)
        buffer.put(pcmBytes)
        return buffer.array()
    }

    fun calculateNormalizedAmplitude(
        pcmBytes: ByteArray,
        length: Int = pcmBytes.size,
    ): Float {
        val effectiveLength = length.coerceIn(0, pcmBytes.size)
        val sampleCount = effectiveLength / 2
        if (sampleCount <= 0) return 0f

        var sumSquares = 0.0
        for (sampleIndex in 0 until sampleCount) {
            val byteIndex = sampleIndex * 2
            val lowByte = pcmBytes[byteIndex].toInt() and 0xFF
            val highByte = pcmBytes[byteIndex + 1].toInt() and 0xFF
            val sample = ((highByte shl 8) or lowByte).toShort().toDouble()
            sumSquares += sample * sample
        }
        val rms = sqrt(sumSquares / sampleCount)
        return (rms / PCM16_MAX_AMPLITUDE).toFloat().coerceIn(0f, 1f)
    }

    private const val WAV_HEADER_SIZE = 44
    private const val PCM16_MAX_AMPLITUDE = 32768.0
}
