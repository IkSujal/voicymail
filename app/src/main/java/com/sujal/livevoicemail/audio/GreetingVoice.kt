package com.sujal.livevoicemail.audio

import android.speech.tts.TextToSpeech
import android.speech.tts.Voice

data class VoiceSettings(val voiceName: String, val speed: Float, val pitch: Float) {
    fun cacheKey(text: String) = "$voiceName|$speed|$pitch|$text"
}

data class GreetingVoice(val name: String, val label: String) {
    companion object {
        // Google supplies no gender field. Limit the picker to sampled local voices.
        private val names = linkedMapOf(
            "en-in-x-ena-local" to "Indian English 1",
            "en-in-x-enc-local" to "Indian English 2",
            "hi-in-x-hia-local" to "Hindi 1",
            "hi-in-x-hic-local" to "Hindi 2",
            "en-us-x-iog-local" to "US English 1",
            "en-us-x-iob-local" to "US English 2",
            "en-gb-x-gba-local" to "UK English 1",
            "en-gb-x-gbc-local" to "UK English 2"
        )

        fun candidates(voices: Set<Voice>): List<GreetingVoice> = voices
            .filter { voice ->
                voice.name in names && !voice.isNetworkConnectionRequired &&
                    voice.quality >= Voice.QUALITY_HIGH &&
                    voice.name.startsWith(voice.locale.toLanguageTag(), ignoreCase = true) &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty()
            }
            .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { names.keys.indexOf(it.name) })
            .map { GreetingVoice(it.name, names.getValue(it.name)) }
    }
}
