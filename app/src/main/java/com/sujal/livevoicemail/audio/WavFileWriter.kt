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

    val beep by lazy { tone(880, 350) }
    val fallback by lazy { tone(440, 220) + tone(660, 220) + ByteArray(3200) + beep }

    // TTS engines can emit extra RIFF chunks, stereo, and different sample rates.
    fun normalize(file: File): ByteArray {
        require(file.length() in 44..16_000_000)
        val input = ByteBuffer.wrap(file.readBytes()).order(LITTLE_ENDIAN)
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
                    val frames = length / (bits / 8) / channels
                    require(frames in 1..rate * 45)
                    val mono = IntArray(frames) {
                        var sum = 0
                        repeat(channels) {
                            sum += when (bits) {
                                8 -> ((input.get().toInt() and 255) - 128) * 256
                                16 -> input.short.toInt()
                                else -> (input.float.coerceIn(-1f, 1f) * 32767).toInt()
                            }
                        }
                        sum / channels
                    }
                    val count = (frames.toLong() * RATE / rate).toInt()
                    val output = ByteBuffer.allocate(count * 2).order(LITTLE_ENDIAN)
                    repeat(count) { i ->
                        val pos = i.toDouble() * rate / RATE
                        val left = pos.toInt()
                        val right = min(left + 1, frames - 1)
                        output.putShort((mono[left] + (mono[right] - mono[left]) * (pos - left)).roundToInt().toShort())
                    }
                    return output.array()
                }
            }
            input.position(start + length + (length and 1))
        }
        error("Missing WAV audio data")
    }
}
