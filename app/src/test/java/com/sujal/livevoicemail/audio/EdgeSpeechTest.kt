package com.sujal.livevoicemail.audio

import org.junit.Assert.*
import org.junit.Test

class EdgeSpeechTest {
    @Test fun v2TokenUsesFiveMinuteWindows() {
        val token = EdgeToken.generate(1700000000)
        assertEquals("2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2", token)
        assertEquals(token, EdgeToken.generate(1700000001))
        assertNotEquals(token, EdgeToken.generate(1700000300))
    }

    @Test fun escapesScriptAndAppliesProsody() {
        val voice = VoiceSettings("hi-IN-SwaraNeural", 0.9f, 1.2f)
        val xml = EdgeSpeech.ssml("Hello & <नमस्ते>", voice)
        assertTrue(xml.contains("Hello &amp; &lt;नमस्ते&gt;"))
        assertTrue(xml.contains("pitch='+20Hz' rate='-10%'"))
    }

    @Test fun catalogDistinguishesProvidersAndVariants() {
        val voices = GreetingVoice.studio
        assertEquals(16, voices.map { it.name }.distinct().size)
        for (locale in listOf("en-US", "en-GB", "en-IN", "hi-IN", "en-AU")) {
            for (gender in listOf("Male", "Female")) {
                assertTrue(voices.any { it.name.startsWith(locale) && it.label.contains(gender) })
            }
        }
        assertTrue(GreetingVoice.googleLabel("en-us-x-abc-network", java.util.Locale.US, false)
            .startsWith("Google Network"))
        assertTrue(GreetingVoice.googleLabel("custom", java.util.Locale.US, true).startsWith("Google Network"))
        assertTrue(GreetingVoice.googleLabel("en-us-x-abc-local", java.util.Locale.US, false)
            .startsWith("Google Local"))
    }
}
