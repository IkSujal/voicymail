package com.sujal.livevoicemail.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sujal.livevoicemail.service.*
import kotlin.math.sqrt

class LiveVoicemailOverlayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            VoicemailTheme {
                val session by CallControls.active.collectAsStateWithLifecycle()
                LaunchedEffect(session) { if (session == null) finishAndRemoveTask() }
                session?.let { current ->
                    val info by current.state.collectAsStateWithLifecycle()
                    info?.let { CallScreen(current, it) }
                }
            }
        }
    }
}

@Composable
private fun CallScreen(session: Session, state: VoicemailSessionState) {
    val context = LocalContext.current
    val compact = LocalConfiguration.current.screenHeightDp < 560
    val pulse by rememberInfiniteTransition(label = "Speech").animateFloat(
        0.45f, 1f, infiniteRepeatable(tween(750), RepeatMode.Reverse), label = "Partial")
    val level by animateFloatAsState(sqrt(state.rmsLevel).coerceIn(0f, 1f), tween(90), label = "Voice level")
    val scroll = rememberScrollState()
    LaunchedEffect(scroll.maxValue) { scroll.animateScrollTo(scroll.maxValue) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(if (compact) 8.dp else 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 14.dp)) {
            Text("VOICYMAIL  •  ${state.elapsedSeconds / 60}:${(state.elapsedSeconds % 60).toString().padStart(2, '0')}",
                style = MaterialTheme.typography.labelLarge)
            if (!compact) Avatar(state.name, Modifier.size(76.dp))
            Text(state.name, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center, maxLines = if (compact) 1 else 2)
            if (state.number.isNotEmpty() && state.name != state.number) Text(state.number)
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(if (state.greeting) "Playing Greeting…" else "Listening & Transcribing",
                    Modifier.padding(horizontal = 18.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge)
            }
            if (state.greeting) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
            Card(Modifier.fillMaxWidth().weight(1f)) {
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.finalSegments.forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    Text(state.partialText.ifBlank { if (state.greeting) "Transcript will appear here" else "Listening…" },
                        Modifier.alpha(pulse), color = MaterialTheme.colorScheme.primary)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button({ CallControls.send(context, session) }, Modifier.weight(1f).heightIn(min = 58.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF087443), contentColor = Color.White),
                    contentPadding = PaddingValues(8.dp)) {
                    Icon(Icons.Default.Call, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Pick Up Call")
                }
                Button({ CallControls.stop(session, true) }, Modifier.weight(1f).heightIn(min = 58.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError), contentPadding = PaddingValues(8.dp)) {
                    Icon(Icons.Default.CallEnd, null)
                    Spacer(Modifier.width(6.dp))
                    Text("End Call")
                }
            }
        }
    }
}
