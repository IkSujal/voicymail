package com.sujal.livevoicemail.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.junit.Assert.*
import org.junit.Test

class GreetingPcmTest {
    @Test fun headerAndBeep() {
        val temp = File.createTempFile("beep", ".wav")
        try {
            val beep = GreetingPcm.beep()
            WavFileWriter(temp).use { it.write(beep) }
            val bytes = ByteBuffer.wrap(temp.readBytes()).order(LITTLE_ENDIAN)
            assertEquals(64000, beep.size)
            assertEquals(64036, bytes.getInt(4))
            assertEquals(1, bytes.getShort(22).toInt())
            assertEquals(16000, bytes.getInt(24))
            assertEquals(16, bytes.getShort(34).toInt())
            assertEquals(64000, bytes.getInt(40))
            assertArrayEquals(beep, GreetingPcm.normalize(temp))
            val samples = ShortArray(beep.size / 2)
            ByteBuffer.wrap(beep).order(LITTLE_ENDIAN).asShortBuffer().get(samples)
            assertEquals(0, samples.first().toInt())
            assertEquals(0, samples.last().toInt())
            assertEquals(1760, (1 until samples.size).count { samples[it-1] <= 0 && samples[it] > 0 })
            assertArrayEquals(beep, GreetingPcm.fallback().takeLast(beep.size).toByteArray())
        } finally { temp.delete() }
    }

    @Test fun convertStereoWithPaddedChunkAndResample() {
        val temp = File.createTempFile("stereo", ".wav")
        try {
            val wav = ByteBuffer.allocate(62).order(LITTLE_ENDIAN)
                .put("RIFF".toByteArray()).putInt(54).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(2).putInt(8000).putInt(32000).putShort(4).putShort(16)
                .put("JUNK".toByteArray()).putInt(1).putShort(0)
                .put("data".toByteArray()).putInt(8)
                .putShort(100).putShort(200).putShort(300).putShort(400)
            temp.writeBytes(wav.array())
            val converted = GreetingPcm.normalize(temp)
            assertEquals(8, converted.size)
            val samples = ShortArray(4)
            ByteBuffer.wrap(converted).order(LITTLE_ENDIAN).asShortBuffer().get(samples)
            assertArrayEquals(shortArrayOf(150, 250, 350, 350), samples)
        } finally { temp.delete() }
    }

    @Test fun replacesOnlyKnownLegacyBeep() {
        val speech = GreetingPcm.tone(440, 500)
        assertArrayEquals(speech, GreetingPcm.withoutLegacyBeep(speech + GreetingPcm.beep(350)))
        assertArrayEquals(speech, GreetingPcm.withoutLegacyBeep(speech))
        for (seconds in 1..3) {
            val beep = GreetingPcm.beep(seconds * 1000)
            assertEquals(seconds * RATE * 2, beep.size)
            val fallback = GreetingPcm.fallback(seconds * 1000)
            assertArrayEquals(beep, fallback.copyOfRange(fallback.size - beep.size, fallback.size))
        }
    }

    @Test fun streamConversionPreservesPhaseAndCapsDuration() {
        val source = GreetingPcm.tone(440, 2000)
        val whole = PcmConverter(24000, 1, 16, 1)
        whole.append(ByteBuffer.wrap(source))
        val split = PcmConverter(24000, 1, 16, 1)
        split.append(ByteBuffer.wrap(source, 0, 514))
        split.append(ByteBuffer.wrap(source, 514, source.size - 514))
        assertEquals(RATE * 2, split.finish().size)
        assertArrayEquals(whole.finish(), split.finish())
    }
}
