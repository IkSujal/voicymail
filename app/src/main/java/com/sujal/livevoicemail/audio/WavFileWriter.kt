package com.sujal.livevoicemail.audio

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlin.math.*

const val RATE = 16_000

class WavFileWriter(file: File) : Closeable {
    private val out = RandomAccessFile(file, "rw")
    init {
        out.setLength(0)
        out.write(ByteArray(44))
    }

    fun write(data: ByteArray, size: Int = data.size) = out.write(data, 0, size)

    override fun close() {
        out.use {
            val size = (it.length() - 44).toInt()
            val header = ByteBuffer.allocate(44).order(LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2)
                .putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
            it.seek(0)
            it.write(header.array())
        }
    }
}

object GreetingPcm {
    fun stereo(mono: ByteArray): ByteArray {
        require(mono.size % 2 == 0)
        val output = ByteArray(mono.size * 2)
        for (i in mono.indices step 2) {
            val offset = i * 2
            output[offset] = mono[i]
            output[offset + 1] = mono[i + 1]
            output[offset + 2] = mono[i]
            output[offset + 3] = mono[i + 1]
        }
        return output
    }

    fun tone(hz: Int, millis: Int): ByteArray {
        val count = RATE * millis / 1000
        val pcm = ByteBuffer.allocate(count * 2).order(LITTLE_ENDIAN)
        repeat(count) { i ->
            val ramp = minOf(i, count - 1 - i, RATE / 100) / (RATE / 100.0)
            pcm.putShort((8400 * ramp * sin(2 * PI * hz * i / RATE)).roundToInt().toShort())
        }
        return pcm.array()
    }

    const val MAX_BODY_SECONDS = 42

    fun beep(millis: Int = 2000) = tone(880, millis)
    fun fallback(millis: Int = 2000) = tone(440, 220) + tone(660, 220) + ByteArray(3200) + beep(millis)

    fun withoutLegacyBeep(pcm: ByteArray): ByteArray {
        val legacy = beep(350)
        val start = pcm.size - legacy.size
        return if (start > 0 && legacy.indices.all { pcm[start + it] == legacy[it] }) pcm.copyOf(start) else pcm
    }

    // TTS engines can emit extra RIFF chunks, stereo, and different sample rates.
    fun normalize(file: File): ByteArray {
        require(file.length() in 44..16_000_000)
        return normalize(file.readBytes())
    }

    internal fun normalize(bytes: ByteArray, limit: Int = 45): ByteArray {
        val input = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
        require(input.int == 0x46464952 && input.getInt(8) == 0x45564157)
        input.position(12)
        var channels = 0
        var rate = 0
        var bits = 0
        var format = 0
        while (input.remaining() >= 8) {
            val chunk = input.int
            val length = input.int
            require(length in 0..input.remaining())
            val start = input.position()
            when (chunk) {
                0x20746d66 -> {
                    require(length >= 16)
                    format = input.short.toInt()
                    channels = input.short.toInt()
                    rate = input.int
                    bits = input.getShort(start + 14).toInt()
                }
                0x61746164 -> {
                    require(rate in 8000..192000 && channels in 1..2)
                    require((format == 1 && bits in listOf(8, 16)) || (format == 3 && bits == 32))
                    input.limit(start + length)
                    return PcmConverter(rate, channels, bits, limit).apply { append(input) }.finish()
                }
            }
            input.position(start + length + (length and 1))
        }
        error("Missing WAV audio data")
    }
}

/** Maintain interpolation phase across codec buffers and bound memory by output duration. */
internal class PcmConverter(private val rate: Int, private val channels: Int, private val bits: Int, seconds: Int) {
    private val output = ByteBuffer.allocate(seconds * RATE * 2).order(LITTLE_ENDIAN)
    private var frames = 0
    private var previous = 0
    private var position = 0L
    val full get() = !output.hasRemaining()

    init {
        require(rate in 8000..192000 && channels in 1..8 && bits in listOf(8, 16, 32))
    }

    fun append(input: ByteBuffer) {
        input.order(LITTLE_ENDIAN)
        while (!full && input.remaining() >= channels * (bits / 8)) {
            var sum = 0
            repeat(channels) {
                sum += when (bits) {
                    8 -> ((input.get().toInt() and 255) - 128) * 256
                    16 -> input.short.toInt()
                    else -> (input.float.coerceIn(-1f, 1f) * 32767).toInt()
                }
            }
            val sample = sum / channels
            val end = frames.toLong() * RATE
            while (!full && position <= end) {
                val value = sample + (previous - sample) * (end - position).toDouble() / RATE
                output.putShort(value.roundToInt().toShort())
                position += rate
            }
            frames++
            previous = sample
        }
    }

    fun finish(): ByteArray {
        require(frames > 0)
        val size = minOf(output.capacity().toLong() / 2, frames.toLong() * RATE / rate).toInt() * 2
        require(size > 0)
        while (output.position() < size) output.putShort(previous.toShort())
        return output.array().copyOf(size)
    }
}
