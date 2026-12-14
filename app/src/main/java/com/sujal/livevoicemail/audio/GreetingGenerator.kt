package com.sujal.livevoicemail.audio

import android.content.Context
import android.media.*
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

class GreetingGenerator(private val context: Context, private val scope: CoroutineScope) {
    private val dir = File(context.filesDir, "greetings").apply { mkdirs() }
    private val tts = File(dir, "tts_greeting.wav")
    private val custom = File(dir, "custom_greeting.wav")
    private val prefs = context.getSharedPreferences("greetings", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    val text = MutableStateFlow(prefs.getString("text", null) ?: "Hi, I can't take your call right now. Please leave a message after the tone.")
    val useCustom = MutableStateFlow(prefs.getBoolean("custom", false))
    val voices = MutableStateFlow<List<GreetingVoice>>(emptyList())
    val voice = MutableStateFlow(VoiceSettings(prefs.getString("voiceName", "").orEmpty(),
        prefs.getFloat("speed", 1f), prefs.getFloat("pitch", 1f)))
    private var pending: Job? = null
    val status = MutableStateFlow(if (selected() != null) "Greeting ready" else if (useCustom.value) "Record a greeting" else "Greeting needs rendering")
    private val microphone = Mutex()
    val recording = MutableStateFlow(false)
    val rendering = MutableStateFlow(false)

    private fun ready() = tts.isFile && prefs.getString("rendered", null) == voice.value.cacheKey(text.value)
    private fun selected() = if (useCustom.value) custom.takeIf { it.isFile } else tts.takeIf { ready() }

    fun configure(settings: VoiceSettings) {
        if (settings == voice.value) return
        saveVoice(settings)
        status.value = "Updating greeting…"
        pending?.cancel()
        pending = scope.launch {
            delay(450)
            render()
        }
    }

    private fun saveVoice(settings: VoiceSettings) {
        voice.value = settings
        prefs.edit().putString("voiceName", settings.voiceName)
            .putFloat("speed", settings.speed).putFloat("pitch", settings.pitch).apply()
    }

    fun edit(value: String) {
        text.value = value
        prefs.edit().putString("text", value).apply()
        status.value = if (ready()) "Greeting ready" else "Pre-render to apply changes"
    }

    fun chooseCustom(value: Boolean) {
        useCustom.value = value
        prefs.edit().putBoolean("custom", value).apply()
        status.value = if (selected() != null) "Greeting ready" else if (value) "Record a greeting" else "Pre-render to apply changes"
    }

    fun preview(): File = selected() ?: File(dir, "fallback.wav").also {
        if (!it.exists()) save(it, GreetingPcm.fallback)
    }

    fun forCall(): ByteArray = runCatching {
        selected()?.let(GreetingPcm::normalize)
    }.onFailure { Log.e("Greeting", "Read failed", it) }.getOrNull() ?: GreetingPcm.fallback

    private fun save(file: File, pcm: ByteArray) {
        val temp = File(dir, file.name + ".tmp")
        WavFileWriter(temp).use { it.write(pcm) }
        check(temp.renameTo(file))
    }

    suspend fun render() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (voices.value.isNotEmpty() && (ready() || useCustom.value || text.value.isBlank())) return@withLock
            rendering.value = true
            if (!useCustom.value) status.value = "Loading voices…"
            val source = File(dir, "speech.wav")
            val init = CompletableDeferred<Int>()
            val done = CompletableDeferred<Boolean>()
            var engine: TextToSpeech? = null
            try {
                val speech = TextToSpeech(context, { init.complete(it) }, "com.google.android.tts")
                engine = speech
                check(withTimeout(10_000) { init.await() } == TextToSpeech.SUCCESS)
                val installed = speech.voices.orEmpty()
                val choices = GreetingVoice.candidates(installed)
                withContext(Dispatchers.Main.immediate) {
                    voices.value = choices
                    if (choices.isNotEmpty() && choices.none { it.name == voice.value.voiceName }) {
                        saveVoice(voice.value.copy(voiceName = choices.first().name))
                    }
                }
                if (useCustom.value) return@withLock
                if (ready() || text.value.isBlank()) {
                    status.value = if (ready()) "Greeting ready" else "Enter greeting text"
                    return@withLock
                }
                val request = text.value
                val settings = voice.value
                val chosen = installed.firstOrNull { it.name == settings.voiceName }
                if (chosen == null || choices.none { it.name == chosen.name }) {
                    status.value = "Install Google speech voices or record your own greeting"
                    return@withLock
                }
                status.value = "Rendering speech…"
                withTimeout(25_000) {
                    check(speech.setVoice(chosen) == TextToSpeech.SUCCESS)
                    check(speech.setSpeechRate(settings.speed) == TextToSpeech.SUCCESS)
                    check(speech.setPitch(settings.pitch) == TextToSpeech.SUCCESS)
                    speech.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String) = Unit
                        override fun onDone(id: String) { done.complete(true) }
                        @Deprecated("TTS callback")
                        override fun onError(id: String) { done.complete(false) }
                    })
                    check(speech.synthesizeToFile(request, Bundle(), source, "greeting") == TextToSpeech.SUCCESS)
                    check(done.await())
                }
                val pcm = GreetingPcm.normalize(source)
                require(pcm.size <= (45 * RATE * 2) - GreetingPcm.beep.size)
                if (!useCustom.value && settings == voice.value && request == text.value) {
                    save(tts, pcm + GreetingPcm.beep)
                    prefs.edit().putString("rendered", settings.cacheKey(request)).apply()
                    status.value = if (ready()) "Greeting ready" else "Pre-render to apply changes"
                }
            } catch (error: Exception) {
                if (!isActive) throw error
                Log.e("Greeting", "Speech synthesis failed", error)
                if (!useCustom.value) status.value = if (ready()) "Greeting ready" else "Speech unavailable • using tones"
            } finally {
                engine?.shutdown()
                source.delete()
                rendering.value = false
            }
        }
    }

    suspend fun record() = withContext(Dispatchers.IO) {
        if (!microphone.tryLock()) return@withContext
        recording.value = true
        val temp = File(dir, "microphone.wav")
        try {
            if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
                status.value = "Allow microphone access to record"
                return@withContext
            }
            val mic = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(8192, AudioRecord.getMinBufferSize(
                    RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)))
            try {
                mic.startRecording()
                check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val buffer = ByteArray(1600)
                var bytes = 0
                WavFileWriter(temp).use { wav ->
                    while (recording.value && bytes < RATE * 2 * 30) {
                        ensureActive()
                        val count = mic.read(buffer, 0, buffer.size)
                        check(count > 0)
                        wav.write(buffer, count)
                        bytes += count
                        status.value = "Recording • ${bytes / (RATE * 2)} / 30 s"
                    }
                    require(bytes >= RATE) { "Record at least half a second" }
                    wav.write(GreetingPcm.beep)
                }
                check(temp.renameTo(custom))
                if (useCustom.value) status.value = "Greeting ready"
            } finally {
                mic.release()
            }
        } catch (error: Exception) {
            if (!isActive) throw error
            status.value = error.message ?: "Microphone unavailable"
        } finally {
            temp.delete()
            recording.value = false
            microphone.unlock()
        }
    }
}
