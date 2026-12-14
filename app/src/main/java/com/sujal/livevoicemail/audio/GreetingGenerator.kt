package com.sujal.livevoicemail.audio

import android.content.Context
import android.media.*
import android.net.Uri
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
    private val rawCustom = File(dir, "custom.pcm")
    private val rawSpeech = File(dir, "speech.pcm")
    private val prefs = context.getSharedPreferences("greetings", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    val text = MutableStateFlow(prefs.getString("text", null) ?: "Hi, I can't take your call right now. Please leave a message after the tone.")
    val useCustom = MutableStateFlow(prefs.getBoolean("custom", false))
    val voices = MutableStateFlow(GreetingVoice.studio)
    val voice = MutableStateFlow(VoiceSettings(prefs.getString("voiceName", "").orEmpty(),
        prefs.getFloat("speed", 1f), prefs.getFloat("pitch", 1f), prefs.getInt("beepMillis", 2000)))
    private var pending: Job? = null
    val status = MutableStateFlow(if (selected() != null) "Greeting ready" else if (useCustom.value) "Record a greeting" else "Greeting needs rendering")
    val importing = MutableStateFlow(false)
    private val microphone = Mutex()
    val recording = MutableStateFlow(false)
    val rendering = MutableStateFlow(false)

    private fun ready() = tts.isFile && prefs.getString("rendered", null) == voice.value.cacheKey(text.value)
    private fun selected() = if (useCustom.value) {
        custom.takeIf { it.isFile && prefs.getInt("customBeep", 0) == voice.value.beepMillis }
    } else tts.takeIf { ready() }

    fun configure(settings: VoiceSettings) {
        if (settings == voice.value) return
        val beepOnly = voice.value.beepMillis != settings.beepMillis
        saveVoice(settings)
        status.value = "Updating greeting…"
        pending?.cancel()
        pending = scope.launch {
            if (!beepOnly) delay(450)
            render(cachedOnly = beepOnly)
        }
    }

    private fun saveVoice(settings: VoiceSettings) {
        voice.value = settings
        prefs.edit().putString("voiceName", settings.voiceName)
            .putFloat("speed", settings.speed).putFloat("pitch", settings.pitch)
            .putInt("beepMillis", settings.beepMillis).apply()
    }

    fun edit(value: String) {
        pending?.cancel()
        text.value = value
        prefs.edit().putString("text", value).apply()
        status.value = if (ready()) "Greeting ready" else "Pre-render to apply changes"
    }

    fun chooseCustom(value: Boolean) {
        pending?.cancel()
        useCustom.value = value
        prefs.edit().putBoolean("custom", value).apply()
        status.value = if (selected() != null) "Greeting ready" else if (value) "Record a greeting" else "Pre-render to apply changes"
        if (selected() == null) scope.launch { render(cachedOnly = true) }
    }

    suspend fun preview(beepOnly: Boolean = false): File = withContext(Dispatchers.IO) {
        if (!beepOnly) selected()?.let { return@withContext it }
        val millis = voice.value.beepMillis
        val type = if (beepOnly) "beep" else "fallback"
        File(dir, "$type-$millis.wav").also {
            if (!it.exists()) save(it, if (beepOnly) GreetingPcm.beep(millis) else GreetingPcm.fallback(millis))
        }
    }

    fun forCall(): ByteArray = runCatching {
        selected()?.let(GreetingPcm::normalize)
    }.onFailure { Log.e("Greeting", "Read failed", it) }.getOrNull() ?: GreetingPcm.fallback(voice.value.beepMillis)

    private fun save(file: File, pcm: ByteArray) {
        val temp = File.createTempFile("greeting", ".tmp", dir)
        try {
            WavFileWriter(temp).use { it.write(pcm) }
            check(temp.renameTo(file))
        } finally {
            temp.delete()
        }
    }

    private fun store(file: File, pcm: ByteArray) {
        val temp = File(dir, file.name + ".tmp")
        temp.writeBytes(pcm)
        check(temp.renameTo(file))
    }

    private fun saveCustom(pcm: ByteArray) {
        store(rawCustom, pcm)
        customGreeting(pcm)
        if (useCustom.value) status.value = "Greeting ready"
    }

    private fun customGreeting(pcm: ByteArray) {
        val millis = voice.value.beepMillis
        save(custom, pcm + GreetingPcm.beep(millis))
        prefs.edit().putInt("customBeep", millis).apply()
    }

    private fun refreshCustom() {
        if (!rawCustom.exists() && custom.exists()) {
            store(rawCustom, GreetingPcm.withoutLegacyBeep(GreetingPcm.normalize(custom)))
        }
        if (rawCustom.exists() && (!custom.exists() || prefs.getInt("customBeep", 0) != voice.value.beepMillis)) {
            customGreeting(rawCustom.readBytes())
        }
    }

    suspend fun importAudio(uri: Uri) = withContext(Dispatchers.IO) {
        if (!importing.compareAndSet(false, true)) return@withContext
        try {
            status.value = "Importing audio…"
            val pcm = GreetingDecoder.fromUri(context, uri)
            mutex.withLock { saveCustom(pcm) }
        } catch (error: Exception) {
            ensureActive()
            status.value = "Could not import audio. Try another file."
        } finally {
            importing.value = false
        }
    }

    private suspend fun <T> google(block: suspend (TextToSpeech) -> T): T {
        val init = CompletableDeferred<Int>()
        val engine = TextToSpeech(context, { init.complete(it) }, "com.google.android.tts")
        try {
            check(withTimeout(10_000) { init.await() } == TextToSpeech.SUCCESS)
            return block(engine)
        } finally {
            engine.shutdown()
        }
    }

    suspend fun initialize() {
        val choices = runCatching { google { GreetingVoice.candidates(it.voices.orEmpty()) } }
            .getOrDefault(emptyList())
        withContext(Dispatchers.Main.immediate) {
            voices.value = GreetingVoice.studio + choices
            if (voice.value.voiceName.isEmpty() && choices.isNotEmpty()) {
                saveVoice(voice.value.copy(voiceName = choices.first().name))
            }
        }
        val selected = choices.find { it.name == voice.value.voiceName }
        render(cachedOnly = selected?.local != true)
    }

    private suspend fun synthesize(request: String, settings: VoiceSettings): ByteArray {
        val source = File(dir, if (settings.studio) "speech.mp3" else "speech.wav")
        try {
            if (settings.studio) {
                source.writeBytes(EdgeSpeech.synthesize(request, settings))
                return GreetingDecoder.speech(source)
            }
            google { speech ->
                val chosen = speech.voices.first { it.name == settings.voiceName }
                val done = CompletableDeferred<Boolean>()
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
            }
            return GreetingPcm.normalize(source)
        } finally {
            source.delete()
        }
    }

    suspend fun render(cachedOnly: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            rendering.value = true
            try {
                refreshCustom()
                if (useCustom.value || ready()) {
                    status.value = if (selected() != null) "Greeting ready" else "Record or choose audio"
                    return@withLock
                }
                val request = text.value
                val settings = voice.value
                if (request.isBlank() || settings.voiceName.isEmpty()) {
                    status.value = if (request.isBlank()) "Enter greeting text" else "Choose a voice"
                    return@withLock
                }
                val key = settings.speechKey(request)
                val pcm = when {
                    rawSpeech.exists() && prefs.getString("speech", null) == key -> rawSpeech.readBytes()
                    tts.exists() && prefs.getString("rendered", null) == key ->
                        GreetingPcm.withoutLegacyBeep(GreetingPcm.normalize(tts))
                    cachedOnly -> {
                        status.value = "Pre-render to apply changes"
                        return@withLock
                    }
                    else -> {
                        status.value = "Rendering speech…"
                        synthesize(request, settings)
                    }
                }
                if (settings != voice.value || request != text.value || useCustom.value) return@withLock
                if (pcm.size > GreetingPcm.MAX_BODY_SECONDS * RATE * 2) {
                    status.value = "Shorten your greeting to 42 seconds"
                    return@withLock
                }
                store(rawSpeech, pcm)
                prefs.edit().putString("speech", key).apply()
                save(tts, pcm + GreetingPcm.beep(settings.beepMillis))
                prefs.edit().putString("rendered", settings.cacheKey(request)).apply()
                status.value = "Greeting ready"
            } catch (error: Exception) {
                ensureActive()
                Log.e("Greeting", "Greeting render failed", error)
                status.value = if (selected() != null) "Greeting ready" else "Greeting unavailable • using tones"
            } finally {
                rendering.value = false
            }
        }
    }

    suspend fun record() = withContext(Dispatchers.IO) {
        if (!microphone.tryLock()) return@withContext
        recording.value = true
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
                val pcm = java.io.ByteArrayOutputStream()
                while (recording.value && bytes < RATE * 2 * 30) {
                    ensureActive()
                    val count = mic.read(buffer, 0, buffer.size)
                    check(count > 0)
                    pcm.write(buffer, 0, count)
                    bytes += count
                    status.value = "Recording • ${bytes / (RATE * 2)} / 30 s"
                }
                require(bytes >= RATE) { "Record at least half a second" }
                mutex.withLock { saveCustom(pcm.toByteArray()) }
            } finally {
                mic.release()
            }
        } catch (error: Exception) {
            if (!isActive) throw error
            status.value = error.message ?: "Microphone unavailable"
        } finally {
            recording.value = false
            microphone.unlock()
        }
    }
}
