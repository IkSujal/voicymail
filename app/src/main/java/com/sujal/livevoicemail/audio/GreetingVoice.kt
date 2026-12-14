package com.sujal.livevoicemail.audio

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

data class VoiceSettings(val voiceName: String, val speed: Float, val pitch: Float, val beepMillis: Int = 2000) {
    fun speechKey(text: String) = "$voiceName|$speed|$pitch|$text"
    fun cacheKey(text: String) = "$beepMillis|${speechKey(text)}"
    val studio get() = GreetingVoice.studio.any { it.name == voiceName }
}

data class GreetingVoice(val name: String, val label: String, val local: Boolean = false) {
    companion object {
        private fun neural(name: String, description: String) =
            GreetingVoice(name, "Studio Neural • $description")

        val studio = listOf(
            neural("en-US-AvaMultilingualNeural", "Female • Ava · US multilingual · Expressive"),
            neural("en-US-AndrewMultilingualNeural", "Male • Andrew · US multilingual · Warm"),
            neural("en-US-EmmaMultilingualNeural", "Female • Emma · US multilingual · Conversational"),
            neural("en-US-BrianMultilingualNeural", "Male • Brian · US multilingual · Approachable"),
            neural("hi-IN-SwaraNeural", "Female • Swara · Hindi"),
            neural("hi-IN-MadhurNeural", "Male • Madhur · Hindi"),
            neural("en-IN-NeerjaExpressiveNeural", "Female • Neerja · Indian English · Expressive"),
            neural("en-IN-PrabhatNeural", "Male • Prabhat · Indian English"),
            neural("en-US-AriaNeural", "Female • Aria · US"),
            neural("en-US-JennyNeural", "Female • Jenny · US"),
            neural("en-US-GuyNeural", "Male • Guy · US"),
            neural("en-US-ChristopherNeural", "Male • Christopher · US"),
            neural("en-GB-SoniaNeural", "Female • Sonia · UK"),
            neural("en-GB-RyanNeural", "Male • Ryan · UK"),
            neural("en-AU-WilliamMultilingualNeural", "Male • William · AU multilingual"),
            neural("en-AU-NatashaNeural", "Female • Natasha · AU")
        )

        private val languages = listOf("en-IN", "hi-IN", "en-US", "en-GB", "en-AU")

        // Android Voice has no gender field. Keep the engine's distinct variant IDs.
        fun googleLabel(name: String, locale: Locale, network: Boolean): String {
            val type = if (network || name.endsWith("-network")) "Network" else "Local"
            val variant = name.substringAfter("-x-").removeSuffix("-local").removeSuffix("-network")
            return "Google $type • ${locale.getDisplayName(Locale.US)} · $variant"
        }

        private val Voice.network get() = isNetworkConnectionRequired || name.endsWith("-network")

        fun candidates(voices: Set<Voice>): List<GreetingVoice> = voices
            .filter { it.locale.toLanguageTag() in languages &&
                (it.network ||
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()) }
            .sortedWith(compareBy<Voice> { it.network }
                .thenBy { languages.indexOf(it.locale.toLanguageTag()) }
                .thenByDescending { it.quality }.thenBy { it.name })
            .map { GreetingVoice(it.name, googleLabel(it.name, it.locale, it.network), local = !it.network) }
    }
}
