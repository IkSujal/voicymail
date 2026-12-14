package com.sujal.livevoicemail.ui

import android.Manifest
import android.app.NotificationManager
import android.content.*
import android.content.pm.PackageManager
import android.media.*
import androidx.core.net.toUri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.*
import androidx.lifecycle.repeatOnLifecycle
import com.sujal.livevoicemail.*
import com.sujal.livevoicemail.audio.*
import com.sujal.livevoicemail.service.CallControls
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { VoicemailTheme { Home(application as VoicemailApp) } }
    }
}

@Composable
fun VoicemailTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun Home(app: VoicemailApp) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf("Inbox", "Greeting", "System")
    val icons = listOf(Icons.Default.Voicemail, Icons.Default.Mic, Icons.Default.Settings)
    val context = LocalContext.current
    val active by CallControls.active.collectAsStateWithLifecycle()
    Scaffold(bottomBar = {
        NavigationBar {
            titles.forEachIndexed { index, title ->
                NavigationBarItem(tab == index, { tab = index }, { Icon(icons[index], null) }, label = { Text(title) })
            }
        }
    }) { insets ->
        Column(Modifier.padding(insets).fillMaxSize().padding(horizontal = 20.dp)) {
            Text("Voicymail", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 20.dp))
            Text(titles[tab], style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 16.dp))
            if (active != null) {
                Button({ context.startActivity(Intent(context, LiveVoicemailOverlayActivity::class.java)) },
                    Modifier.fillMaxWidth()) { Text("Return to live call") }
            }
            when (tab) {
                0 -> {
                    LanguagePicker(app.model)
                    ContactsAccess(app)
                    Inbox(app)
                }
                1 -> Greeting(app)
                else -> SystemSettings(app)
            }
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, change)
    }
}

private fun Context.granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

@Composable
private fun LanguagePicker(model: OfflineModel) {
    val selected by model.language.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth()) {
            Text("Transcription • ${selected.label}", Modifier.weight(1f))
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            model.choices.forEach { choice ->
                DropdownMenuItem(text = {
                    Column {
                        Text(choice.label)
                        Text(if (choice == Transcription.HINGLISH) "Sends caller audio to Google • Hindi fallback"
                            else "Offline • Vosk", style = MaterialTheme.typography.bodySmall)
                    }
                }, onClick = { model.select(choice); expanded = false })
            }
        }
    }
    if (selected == Transcription.HINGLISH) {
        Text("Google Speech • online with offline Hindi fallback", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ContactsAccess(app: VoicemailApp, showStatus: Boolean = false) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(app.canReadContacts()) }
    var denied by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = app.canReadContacts() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        denied = !it
        if (it) app.scope.launch { app.repository.refresh() }
    }
    if (!allowed) {
        TextButton({
            if (denied) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                "package:$APP_ID".toUri()))
            else permission.launch(Manifest.permission.READ_CONTACTS)
        }) { Text(if (denied) "Contacts off • Open settings" else "Allow contacts to show saved names") }
    } else if (showStatus) Text("Contacts • Granted", style = MaterialTheme.typography.bodySmall)
}

private val scripts = linkedMapOf(
    "iOS" to "The person you are trying to call is not available right now. At the tone, please record your message.",
    "Hindi" to "आप जिनसे बात करना चाहते हैं, वे अभी उपलब्ध नहीं हैं। कृपया बीप के बाद अपना संदेश रिकॉर्ड करें।",
    "Hinglish" to "आप जिन्हें call कर रहे हैं, वो अभी available नहीं हैं। Beep के बाद अपना message record करें।"
)

@Composable
private fun VoicePicker(greeting: GreetingGenerator, stop: () -> Unit) {
    val choices by greeting.voices.collectAsStateWithLifecycle()
    val settings by greeting.voice.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    Text("Greeting voice", fontWeight = FontWeight.Medium)
    Text("Studio and Google Network send your script online when rendering. Calls use saved audio.",
        style = MaterialTheme.typography.bodySmall)
    Box {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth(), enabled = choices.isNotEmpty()) {
            Text(choices.find { it.name == settings.voiceName }?.label ?: "Choose a voice",
                Modifier.weight(1f))
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(text = { Text(choice.label) }, onClick = {
                    stop()
                    greeting.configure(settings.copy(voiceName = choice.name))
                    expanded = false
                })
            }
        }
    }
    Text("Speed  ${(settings.speed * 100).roundToLong()}%")
    Slider(settings.speed, { stop(); greeting.configure(settings.copy(speed = it)) },
        valueRange = 0.75f..1.25f, steps = 9)
    Text("Pitch  ${(settings.pitch * 100).roundToLong()}%")
    Slider(settings.pitch, { stop(); greeting.configure(settings.copy(pitch = it)) },
        valueRange = 0.8f..1.2f, steps = 7)
}

@Composable
private fun Greeting(app: VoicemailApp) {
    val greeting = app.greeting
    val scope = rememberCoroutineScope()
    val text by greeting.text.collectAsStateWithLifecycle()
    val custom by greeting.useCustom.collectAsStateWithLifecycle()
    val recording by greeting.recording.collectAsStateWithLifecycle()
    val settings by greeting.voice.collectAsStateWithLifecycle()
    val importing by greeting.importing.collectAsStateWithLifecycle()
    val rendering by greeting.rendering.collectAsStateWithLifecycle()
    val status by greeting.status.collectAsStateWithLifecycle()
    val player = rememberPlayer()
    val active by CallControls.active.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.scope.launch { greeting.importAudio(uri) }
    }
    fun preview(beepOnly: Boolean) {
        player.stop()
        scope.launch {
            if (!custom && !beepOnly) greeting.render()
            val file = greeting.preview(beepOnly)
            if (CallControls.active.value == null && !greeting.recording.value) player.toggle(file)
        }
    }
    fun startRecording() {
        player.stop()
        scope.launch { greeting.record() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startRecording() else greeting.status.value = "Allow microphone access to record"
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { greeting.recording.value = false }
    LaunchedEffect(active) { if (active != null) greeting.recording.value = false }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Panel("What callers hear") {
            Toggle("Use my own recording", custom) {
                player.stop()
                greeting.recording.value = false
                greeting.chooseCustom(it)
            }
            if (custom) {
                Text("Record up to 30 seconds or import the first 42 seconds of an audio file.")
                Button({
                    when {
                        recording -> greeting.recording.value = false
                        app.granted(Manifest.permission.RECORD_AUDIO) -> startRecording()
                        else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }, enabled = active == null && !importing) { Text(if (recording) "Stop and save" else "Record greeting") }
                OutlinedButton({
                    player.stop()
                    picker.launch(arrayOf("audio/*"))
                }, enabled = !recording && !importing && active == null) { Text("Choose Audio File") }
            } else {
                VoicePicker(greeting, player::stop)
                Text("Script presets", fontWeight = FontWeight.Medium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    scripts.forEach { (title, script) ->
                        FilterChip(text == script, { player.stop(); greeting.edit(script) }, { Text(title) })
                    }
                }
                OutlinedTextField(text, { if (it.length <= 400) { player.stop(); greeting.edit(it) } }, Modifier.fillMaxWidth(),
                    label = { Text("Greeting text") }, minLines = 3, supportingText = { Text("${text.length} / 400") })
                Button({ player.stop(); app.scope.launch { greeting.render() } },
                    enabled = text.isNotBlank() && !rendering) { Text("Pre-render Greeting") }
            }
            Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Panel("Beep duration") {
            Text("${settings.beepMillis / 1000} s")
            Slider(settings.beepMillis / 1000f, {
                player.stop()
                greeting.configure(settings.copy(beepMillis = it.roundToInt() * 1000))
            }, enabled = !recording && !importing, valueRange = 1f..3f, steps = 1)
            OutlinedButton({ preview(true) }, enabled = !recording && active == null) { Text("Preview Beep") }
        }
        OutlinedButton({
            if (player.playing) player.stop() else preview(false)
        }, Modifier.fillMaxWidth(), enabled = !recording && !rendering && !importing && active == null) {
            Text(if (player.playing) "Stop preview" else "Preview Greeting")
        }
        Text("If a greeting is unavailable, callers hear a short series of tones.",
            style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
    }
}

private const val DIAG_TAG = "LiveVoicemailDiag"
private val diagnosticPermissions = listOf(
    "android.permission.CAPTURE_AUDIO_OUTPUT", "android.permission.MODIFY_AUDIO_ROUTING",
    Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS
)

private fun <T> Result<T>.diagnostic(name: String): String = fold(
    onSuccess = { ((it as? String) ?: "Initialized").also { Log.i(DIAG_TAG, "$name • $it") } },
    onFailure = { error ->
        Log.e(DIAG_TAG, "$name • $error", error)
        (error.cause as? SecurityException ?: error).toString()
    }
)

@Composable
private fun SystemSettings(app: VoicemailApp) {
    val context = LocalContext.current
    val vector = app.settings
    val options by vector.options.collectAsStateWithLifecycle()
    val status by vector.status.collectAsStateWithLifecycle()
    val model by app.model.status.collectAsStateWithLifecycle()
    val active by CallControls.active.collectAsStateWithLifecycle()
    var seconds by remember(options.timeout) { mutableFloatStateOf(options.timeout.toFloat()) }
    var refresh by remember { mutableIntStateOf(0) }
    val audio = app.getSystemService(AudioManager::class.java)
    val recording by app.greeting.recording.collectAsStateWithLifecycle()
    val busy = active != null || recording
    fun hasOutput() = runCatching { audio.telephonyOutput() != null }.getOrDefault(false)
    var output by remember { mutableStateOf(hasOutput()) }
    val probes = remember { Mutex() }
    var downlink by remember { mutableStateOf("Checking") }
    var uplink by remember { mutableStateOf("Run self-test to check routing") }
    var requestTx by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var permissions by remember { mutableStateOf(diagnosticPermissions.associateWith(app::granted)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                permissions = diagnosticPermissions.associateWith(app::granted)
                delay(2000)
            }
        }
    }
    fun refreshDiagnostics() {
        permissions = diagnosticPermissions.associateWith(app::granted)
        output = hasOutput()
        vector.refresh()
        refresh++
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshDiagnostics()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshDiagnostics() }
    LaunchedEffect(status) { Log.i(DIAG_TAG, status) }
    LaunchedEffect(model) { Log.i(DIAG_TAG, "Vosk • $model") }
    DisposableEffect(audio) {
        val callback = object : AudioDeviceCallback() {
            private fun update() {
                output = hasOutput()
            }
            override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) = update()
            override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) = update()
        }
        audio.registerAudioDeviceCallback(callback, null)
        onDispose { audio.unregisterAudioDeviceCallback(callback) }
    }
    val missing = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        .filter { permissions[it] != true }
    val lifecycleState by lifecycle.currentStateAsState()
    LaunchedEffect(refresh, busy, output, permissions, lifecycleState) {
        if (lifecycleState != Lifecycle.State.RESUMED) return@LaunchedEffect
        val testUplink = requestTx
        requestTx = false
        if (busy || audio.mode != AudioManager.MODE_NORMAL) {
            downlink = "Skipped"
            uplink = if (recording) "Finish recording your greeting first." else CALL_AUDIO_BUSY
            Log.i(DIAG_TAG, "Audio self-test skipped • $uplink")
            return@LaunchedEffect
        }
        // A cancelled native constructor can still be releasing its audio device.
        probes.withLock {
            running = true
            downlink = "Checking"
            uplink = "Run self-test to check routing"
            try {
                Log.i(DIAG_TAG, "Audio self-test • ${vector.status.value} • TYPE_TELEPHONY=$output")
                Log.i(DIAG_TAG, "Vosk • $model")
                permissions.forEach { (name, granted) ->
                    Log.i(DIAG_TAG, "checkSelfPermission($name) • " + if (granted) "Granted" else "Missing")
                }
                downlink = withContext(Dispatchers.IO) {
                    CallAudioTranscriber.canInitializeDownlink().diagnostic("AudioRecord VOICE_DOWNLINK")
                }
                if (testUplink) {
                    uplink = withContext(Dispatchers.IO) {
                        CallAudioInjector(audio).canInitializeUplink()
                            .diagnostic("Stereo call redirection to telephony TX")
                    }
                }
            } finally {
                running = false
            }
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel("Transcription for new calls") {
            LanguagePicker(app.model)
            Text(model)
        }
        Panel("Incoming calls") {
            Toggle("Auto-voicemail", options.enabled) { vector.change(options.copy(enabled = it)) }
            Text("Ring for ${seconds.roundToLong()} seconds")
            Slider(seconds, { seconds = it }, valueRange = 5f..30f, steps = 24,
                onValueChangeFinished = { vector.change(options.copy(timeout = seconds.roundToLong())) })
            OutlinedButton({ CallControls.send(context) }, enabled = options.enabled && active == null) {
                Text("Send ringing call to voicemail")
            }
        }
        Panel("Vector / LSPosed") {
            Text(status)
            TextButton({ refreshDiagnostics() }, enabled = !running) { Text("Refresh diagnostics") }
        }
        Panel("Permissions") {
            ContactsAccess(app, showStatus = true)
            permissions.forEach { (name, granted) ->
                Text("${name.substringAfterLast('.')} • " + if (granted) "Granted" else "Missing",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (missing.isNotEmpty()) {
                Button({ request.launch(missing.toTypedArray()) }) { Text("Grant runtime permissions") }
                TextButton({ context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:$APP_ID".toUri())) }) { Text("App settings") }
            }
            if (!app.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) {
                TextButton({ context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    "package:$APP_ID".toUri())) }) { Text("Allow full-screen call alerts") }
            }
        }
        Panel("Call audio") {
            Text("Telephony output • " + if (output) "Available" else "Not detected")
            Text("AudioRecord VOICE_DOWNLINK • $downlink")
            Text("Call redirection • $uplink")
            Text("The test briefly requests call redirection and sends silence. Run it while idle.",
                style = MaterialTheme.typography.bodySmall)
            Button({ requestTx = true; refreshDiagnostics() }, enabled = !busy && !running) {
                Text(if (running) "Testing…" else "Run Audio Self-Test")
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
