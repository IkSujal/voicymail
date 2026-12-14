package com.sujal.livevoicemail.service

import android.app.*
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import com.sujal.livevoicemail.*
import com.sujal.livevoicemail.audio.*
import com.sujal.livevoicemail.ui.LiveVoicemailOverlayActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update

class VoicemailSessionService : Service() {
    private val app get() = application as VoicemailApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override fun onBind(intent: Intent) = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        val session = CallControls.active.value
        if (session == null || session.id != intent.getStringExtra(CALL_ID)) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (session.job != null) return START_NOT_STICKY
        val name = intent.getStringExtra("name").orEmpty()
        val number = intent.getStringExtra("number").orEmpty()
        session.state.value = VoicemailSessionState(name, number)
        try {
            foreground()
            session.job = scope.launch { record(session, startId, name, number) }
        } catch (e: Exception) {
            Log.e("Voicemail", "Foreground service unavailable", e)
            CallControls.stop(session, true)
            stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    private fun foreground() {
        val notifications = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel("calls", "Live calls", NotificationManager.IMPORTANCE_HIGH)
        notifications.createNotificationChannel(channel)
        val screen = Intent(this, LiveVoicemailOverlayActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open = PendingIntent.getActivity(this, 0, screen, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, channel.id)
            .setSmallIcon(R.drawable.ic_voicemail).setContentTitle("Voicymail")
            .setContentText("Tap to follow the message or pick up")
            .setContentIntent(open).setFullScreenIntent(open, true)
            .setOngoing(true).setCategory(Notification.CATEGORY_CALL)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE).build()
        startForeground(41, notification)
    }

    private suspend fun record(session: Session, startId: Int, name: String, number: String) {
        val created = System.currentTimeMillis()
        val state = session.state
        val file = app.repository.audio(session.id)
        try {
            coroutineScope {
                val start = SystemClock.elapsedRealtime()
                launch {
                    while (isActive) {
                        val elapsed = ((SystemClock.elapsedRealtime() - start) / 1000).toInt()
                        state.update { it?.copy(elapsedSeconds = elapsed) }
                        if (elapsed >= 90) {
                            CallControls.stop(session, true)
                            break
                        }
                        delay(250)
                    }
                }
                launch(Dispatchers.IO) {
                    val contact = contactName(number)
                    if (!contact.isNullOrBlank()) state.update { it?.copy(name = contact) }
                }
                val language = app.model.language.value
                session.audio = launch {
                    val greeting = withContext(Dispatchers.IO) { app.greeting.forCall() }
                    try {
                        CallAudioInjector(getSystemService(AudioManager::class.java)).play(greeting)
                    } catch (error: Exception) {
                        ensureActive()
                        Log.e("Voicemail", "Greeting failed, continuing downlink", error)
                    }
                    state.update { it?.copy(greeting = false) }
                    CallAudioTranscriber(applicationContext, app.model).capture(file, language, { level ->
                        state.update { it?.copy(rmsLevel = level) }
                    }, { segments, partial ->
                        state.update { it?.copy(finalSegments = segments, partialText = partial) }
                    })
                }
            }
        } catch (error: Exception) {
            if (currentCoroutineContext().isActive) {
                Log.e("Voicemail", "Audio session failed", error)
                CallControls.stop(session, true)
            }
        } finally {
            CallControls.stop(session)
            // Return to Main inside NonCancellable so pickup cannot skip stopSelfResult.
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        if (file.length() > 44) {
                            val transcript = state.value?.finalSegments.orEmpty().joinToString("\n")
                            app.repository.save(Voicemail(session.id, state.value?.name ?: name, number, created, transcript, file))
                        } else file.delete()
                    }.onFailure { Log.e("Voicemail", "Could not save voicemail", it) }
                }
                stopSelfResult(startId)
            }
        }
    }

    override fun onDestroy() {
        CallControls.active.value?.takeIf { it.job != null }?.let { CallControls.stop(it, true) }
        scope.cancel()
        super.onDestroy()
    }
}
