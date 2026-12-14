package com.sujal.livevoicemail.audio

import org.junit.Assert.*
import org.junit.Test

class CallAudioTest {
    @Test fun duplicatesWholeLittleEndianSamplesAtOriginalDuration() {
        val mono = byteArrayOf(0, -128, -1, 127, 0, 0, -1, -1)
        assertArrayEquals(byteArrayOf(0, -128, 0, -128, -1, 127, -1, 127, 0, 0, 0, 0, -1, -1, -1, -1),
            GreetingPcm.stereo(mono))
        assertEquals(GreetingPcm.beep().size / 2, GreetingPcm.stereo(GreetingPcm.beep()).size / 4)
        assertThrows(IllegalArgumentException::class.java) { GreetingPcm.stereo(ByteArray(3)) }
    }

    @Test fun voiceCacheIncludesAllSpeechSettings() {
        val voice = VoiceSettings("hi-in-x-hia-local", 1f, 1f)
        val key = voice.cacheKey("test")
        assertNotEquals(key, voice.copy(beepMillis = 1000).cacheKey("test"))
        assertNotEquals(key, voice.copy(speed = 0.9f).cacheKey("test"))
        assertNotEquals(key, voice.copy(pitch = 1.1f).cacheKey("test"))
        assertNotEquals(key, voice.copy(voiceName = "hi-in-x-hic-local").cacheKey("test"))
        assertNotEquals(key, voice.cacheKey("other"))
    }

    @Test fun offlineFallbackReplacesGoogleResultsAndIgnoresLateCallbacks() {
        var display = ""
        val transcript = Transcript { segments, partial -> display = (segments + partial).joinToString(" ").trim() }
        transcript.google("hello", true)
        transcript.vosk("नमस्ते", true)
        transcript.vosk("जी", false)
        assertEquals("hello", display)
        transcript.fallback()
        transcript.google("late", true)
        assertEquals("नमस्ते जी", display)
        transcript.vosk("जी", true)
        transcript.finish()
        assertEquals("नमस्ते जी", display)
    }

    @Test fun completeGoogleSegmentsWinButPartialOnlyFallsBack() {
        for (final in listOf(false, true)) {
            var segments = emptyList<String>()
            val transcript = Transcript { words, _ -> segments = words }
            transcript.google("hello", final)
            transcript.vosk("नमस्ते", true)
            transcript.finish()
            assertEquals(listOf(if (final) "hello" else "नमस्ते"), segments)
        }
    }
}
