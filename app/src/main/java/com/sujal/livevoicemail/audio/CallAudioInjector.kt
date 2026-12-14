package com.sujal.livevoicemail.audio

import android.media.*
import android.os.Build
import android.os.Process
import android.util.Log
import kotlinx.coroutines.*
import java.util.concurrent.Executors

const val CALL_AUDIO_BUSY = "Wait until ringing or the call ends, then run the audio self-test again."

fun AudioManager.telephonyOutput() = getDevices(AudioManager.GET_DEVICES_OUTPUTS)
    .firstOrNull { it.type == AudioDeviceInfo.TYPE_TELEPHONY }

class CallAudioInjector(private val audio: AudioManager) {
    private val holi = Build.BOARD == "holi"
    private val format = AudioFormat.Builder().setSampleRate(RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()

    // The Android 17 factory sets system usage 17, speech and PSTN redirection mode 1.
    // The equivalent builder redirection methods are hidden from the app process.
    private fun openTrack(): AudioTrack {
        val device = checkNotNull(audio.telephonyOutput()) { "No telephony TX device" }
        val assistant = AudioManager::class.java.getMethod("getCallUplinkInjectionAudioTrack",
            AudioFormat::class.java).invoke(audio, format) as AudioTrack
        val track = if (holi) {
            // On holi, stream 14 selects voice_tx. Preserve FLAG_CALL_REDIRECTION but
            // use voice communication so policy requests AUDIO_OUTPUT_FLAG_INCALL_MUSIC.
            val attributes = try {
                AudioAttributes.Builder(assistant.audioAttributes)
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
            } finally {
                assistant.release()
            }
            AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(maxOf(8192, AudioTrack.getMinBufferSize(RATE,
                    format.channelMask, format.encoding))).build()
        } else assistant
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED && track.channelCount == 2)
            check(track.setPreferredDevice(device)) { "Telephony TX route rejected" }
            return track
        } catch (error: Throwable) {
            track.release()
            throw error
        }
    }

    // Only the explicit, idle self-test owns a temporary mode request.
    suspend fun canInitializeUplink(): Result<String> = runCatching {
        if (audio.mode != AudioManager.MODE_NORMAL) return@runCatching CALL_AUDIO_BUSY
        try {
            audio.mode = AudioManager.MODE_CALL_REDIRECT
            stream(ByteArray(RATE / 2), probe = true)
        } finally {
            audio.mode = AudioManager.MODE_NORMAL
        }
    }

    suspend fun play(pcm: ByteArray) {
        Executors.newSingleThreadExecutor { task ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                    .onFailure { Log.w("Voicemail", "Urgent audio priority unavailable", it) }
                task.run()
            }, "Voicemail-TX")
        }.asCoroutineDispatcher().use { dispatcher ->
            withContext(dispatcher) { stream(pcm, probe = false) }
        }
    }

    private suspend fun stream(pcm: ByteArray, probe: Boolean): String {
        val stereo = GreetingPcm.stereo(pcm)
        withTimeout(2000) {
            while (audio.mode != AudioManager.MODE_CALL_REDIRECT) delay(20)
        }
        val track = openTrack()
        val enableMusic = holi && !probe
        try {
            currentCoroutineContext().ensureActive()
            if (enableMusic) audio.setParameters("incall_music_enabled=true")
            track.play()
            return withTimeout(4000L + pcm.size * 500L / RATE) {
                val device = withTimeout(1000) {
                    while (track.routedDevice == null) delay(10)
                    checkNotNull(track.routedDevice)
                }
                check(device.type == AudioDeviceInfo.TYPE_TELEPHONY) { "Unexpected TX route $device" }
                val route = "Stereo 16 kHz • telephony ${device.id} • session ${track.audioSessionId}"
                Log.i("Voicemail", "$route • $device • ${track.audioAttributes}")
                var offset = 0
                while (offset < stereo.size) {
                    ensureActive()
                    val n = track.write(stereo, offset, minOf(1280, stereo.size - offset),
                        AudioTrack.WRITE_NON_BLOCKING)
                    check(n >= 0) { "AudioTrack write error $n" }
                    if (n == 0) delay(5) else offset += n
                }
                while (track.playbackHeadPosition < stereo.size / 4) delay(5)
                route
            }
        } finally {
            runCatching { track.pause(); track.flush() }
            try {
                track.release()
            } finally {
                if (enableMusic) audio.setParameters("incall_music_enabled=false")
            }
        }
    }
}
