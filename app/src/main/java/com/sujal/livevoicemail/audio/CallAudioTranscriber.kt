package com.sujal.livevoicemail.audio

import android.content.Context
import android.media.*
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.vosk.Recognizer
import java.io.File
import kotlin.math.sqrt

class CallAudioTranscriber(private val context: Context, private val model: OfflineModel) {
    companion object {
        private const val MONO = AudioFormat.CHANNEL_IN_MONO
        private const val PCM = AudioFormat.ENCODING_PCM_16BIT

        private fun open(source: Int): AudioRecord {
            val buffer = maxOf(RATE, AudioRecord.getMinBufferSize(RATE, MONO, PCM) * 2)
            val record = try {
                AudioRecord(source, RATE, MONO, PCM, buffer)
            } catch (error: SecurityException) {
                throw IllegalStateException(error.message ?: "Call audio permission denied", error)
            }
            try {
                check(record.state == AudioRecord.STATE_INITIALIZED) {
                    "AudioRecord source=$source state=${record.state}"
                }
                return record
            } catch (error: Throwable) {
                record.release()
                throw error
            }
        }

        fun canInitializeDownlink(): Result<Unit> = runCatching {
            open(MediaRecorder.AudioSource.VOICE_DOWNLINK).release()
        }

        private fun start(source: Int): AudioRecord {
            val record = open(source)
            try {
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                return record
            } catch (e: Exception) {
                record.release()
                throw e
            }
        }

        private fun rms(bytes: ByteArray): Float {
            var energy = 0.0
            for (i in bytes.indices step 2) {
                val sample = (bytes[i].toInt() and 255) or (bytes[i+1].toInt() shl 8)
                energy += sample.toDouble() * sample
            }
            return (sqrt(2 * energy / bytes.size) / 32768).toFloat()
        }
    }

    suspend fun capture(file: File, language: Transcription, level: (Float) -> Unit,
                        text: (List<String>, String) -> Unit) =
        withContext(Dispatchers.IO) {
            val transcript = Transcript(text)
            val offline = model.load(language)
            // The session has a hard 90 s limit (~2.9 MB). A slow model must not block RX.
            val chunks = Channel<ByteArray>(Channel.UNLIMITED)
            // Keep recognition a child of this session. On cancellation finish only the
            // already captured frames, then let the parent persist the final result.
            launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable + Dispatchers.Default) decode@{
                    try {
                        val loaded = offline.await() ?: return@decode
                        Recognizer(loaded, RATE.toFloat()).use { recognizer ->
                            for (bytes in chunks) {
                                val final = recognizer.acceptWaveForm(bytes, bytes.size)
                                val json = if (final) recognizer.result else recognizer.partialResult
                                transcript.vosk(JSONObject(json).optString(if (final) "text" else "partial"), final)
                            }
                            transcript.vosk(JSONObject(recognizer.finalResult).optString("text"), true)
                        }
                    } catch (error: Throwable) {
                        Log.e("Voicemail", "Speech recognition failed", error)
                    } finally {
                        chunks.cancel()
                    }
                }
            }
            var google: GoogleSpeech? = null
            try {
                ensureActive()
                val record = try {
                    start(MediaRecorder.AudioSource.VOICE_DOWNLINK)
                } catch (error: Exception) {
                    Log.w("Voicemail", "Downlink unavailable, trying VOICE_CALL", error)
                    start(MediaRecorder.AudioSource.VOICE_CALL)
                }
                try {
                    if (language == Transcription.HINGLISH &&
                        record.audioSource == MediaRecorder.AudioSource.VOICE_DOWNLINK) {
                        val speech = GoogleSpeech(transcript)
                        google = speech
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            withContext(NonCancellable) {
                                speech.recognize(context)
                                transcript.finish()
                            }
                        }
                    }
                    WavFileWriter(file).use { wav ->
                        val buffer = ByteArray(1600)
                        while (isActive) {
                            val n = record.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                            check(n >= 0) { "RX read error $n" }
                            if (n == 0) {
                                delay(12)
                                continue
                            }
                            wav.write(buffer, n)
                            val frame = buffer.copyOf(n)
                            level(rms(frame))
                            chunks.trySend(frame)
                            google?.offer(frame)
                        }
                    }
                } finally {
                    record.release()
                }
            } finally {
                chunks.close()
                google?.finish()
            }
        }
}
