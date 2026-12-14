package com.sujal.livevoicemail.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.Os
import android.system.OsConstants
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal class GoogleSpeech(private val transcript: Transcript) : RecognitionListener {
    companion object {
        private val service = ComponentName("com.google.android.tts",
            "com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService")

        fun available(context: Context) = Build.VERSION.SDK_INT == 37 && Build.BOARD == "holi" &&
            context.packageManager.resolveService(Intent("android.speech.RecognitionService")
                .setComponent(service), 0) != null
    }

    private val frames = Channel<ByteArray>(40)
    private val ended = CompletableDeferred<Unit>()
    private var closing = false

    fun offer(frame: ByteArray) {
        if (frames.trySend(frame).isFailure) fallback()
    }

    fun finish() { frames.close() }

    private fun fallback() {
        transcript.fallback()
        frames.cancel()
        ended.complete(Unit)
    }

    // The session releases AudioRecord before waiting for either recognizer to finish.
    suspend fun recognize(context: Context) = withContext(Dispatchers.Main.immediate) {
        var recognizer: SpeechRecognizer? = null
        try {
            val (read, write) = ParcelFileDescriptor.createPipe()
            read.use {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { output ->
                    val speech = SpeechRecognizer.createSpeechRecognizer(context, service)
                    recognizer = speech
                    speech.setRecognitionListener(this@GoogleSpeech)
                    speech.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                        putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    })
                    withContext(Dispatchers.IO) {
                        // A stalled service must never back up the downlink recorder.
                        Os.fcntlInt(write.fileDescriptor, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
                        for (frame in frames) output.write(frame)
                    }
                    closing = true
                }
                withTimeout(1500) { ended.await() }
            }
        } catch (error: Exception) {
            if (error !is CancellationException) Log.w("Voicemail", "Speech pipe unavailable", error)
            fallback()
        } finally {
            recognizer?.destroy()
        }
    }

    override fun onPartialResults(results: Bundle) = result(results, false)
    override fun onSegmentResults(results: Bundle) = result(results, true)
    private fun result(results: Bundle, final: Boolean) {
        val words = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!words.isNullOrBlank()) transcript.google(words, final)
    }

    override fun onEndOfSegmentedSession() {
        if (closing) ended.complete(Unit) else fallback()
    }

    override fun onResults(results: Bundle) = fallback()
    override fun onError(error: Int) {
        Log.w("Voicemail", "Google Speech error $error, using offline Hindi")
        fallback()
    }
    override fun onReadyForSpeech(params: Bundle) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onEvent(eventType: Int, params: Bundle) = Unit
}
