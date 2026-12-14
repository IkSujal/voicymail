package com.sujal.livevoicemail.service

import android.app.*
import android.content.*
import android.telecom.Call
import android.telecom.LocalVoicemailService
import android.util.Log
import android.widget.Toast
import com.sujal.livevoicemail.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

data class VoicemailSessionState(
    val name: String,
    val number: String,
    val greeting: Boolean = true,
    val partialText: String = "",
    val finalSegments: List<String> = emptyList(),
    val rmsLevel: Float = 0f,
    val elapsedSeconds: Int = 0
)

// Owned on the main looper by the two services. A late callback cannot end a newer call.
class Session(val telecomId: String, val disconnect: () -> Unit) {
    val id = UUID.randomUUID().toString()
    var job: Job? = null
    var audio: Job? = null
    var pickingUp = false
    val state = MutableStateFlow<VoicemailSessionState?>(null)
}

object CallControls {
    val active = MutableStateFlow<Session?>(null)

    fun stop(session: Session, hangUp: Boolean = false) {
        if (!active.compareAndSet(session, null)) return
        session.job?.cancel()
        if (hangUp) runCatching { session.disconnect() }
            .onFailure { Log.e("Voicemail", "Disconnect failed", it) }
    }

    fun send(context: Context, pickup: Session? = null) {
        if (pickup != null) {
            if (active.value !== pickup || pickup.pickingUp) return
            pickup.pickingUp = true
            // Cancel nonblocking TX/RX before Telecom starts answering. Keep the
            // timer and controls available until the ordered broadcast succeeds.
            pickup.audio?.cancel()
        }
        val intent = telecomIntent(if (pickup != null) ACTION_PICKUP_CALL else ACTION_SEND_NOW)
            .putExtra(CALL_ID, pickup?.telecomId)
        context.sendOrderedBroadcast(intent, null, controlOptions(), object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                Log.i("Voicemail", "${intent.action} accepted=${resultCode == Activity.RESULT_OK}")
                if (resultCode == Activity.RESULT_OK) {
                    if (pickup != null) stop(pickup)
                } else if (pickup == null || active.value === pickup) {
                    pickup?.pickingUp = false
                    Toast.makeText(context, "No eligible call. Check Vector and system scope.", Toast.LENGTH_LONG).show()
                }
            }
        }, null, Activity.RESULT_CANCELED, null, null)
    }
}

@androidx.annotation.RequiresApi(37)
class VoicemailService : LocalVoicemailService() {
    override fun onVoicemailRequested(details: Call.Details) {
        Log.i("Voicemail", "onVoicemailRequested")
        val number = details.handle?.schemeSpecificPart.orEmpty()
        val name = listOf(details.contactDisplayName, details.callerDisplayName, number)
            .firstOrNull { !it.isNullOrBlank() } ?: "Unknown caller"
        val session = Session(details.id) { disconnectCall() }
        if (!CallControls.active.compareAndSet(null, session)) return
        val intent = Intent(this, VoicemailSessionService::class.java)
            .putExtra(CALL_ID, session.id).putExtra("name", name).putExtra("number", number)
        try {
            startForegroundService(intent)
        } catch (e: Exception) {
            Log.e("Voicemail", "Could not start session", e)
            CallControls.stop(session, hangUp = true)
        }
    }

    override fun onVoicemailStopped(details: Call.Details) {
        Log.i("Voicemail", "onVoicemailStopped")
        CallControls.active.value?.takeIf { it.telecomId == details.id }?.let { CallControls.stop(it) }
    }
}
