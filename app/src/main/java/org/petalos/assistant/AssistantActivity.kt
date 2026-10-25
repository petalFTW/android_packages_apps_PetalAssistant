package org.petalos.assistant

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

class AssistantActivity : ComponentActivity() {
    private val model by viewModels<AssistantModel>()
    private var pendingMic = false
    private var pendingTorch: String? = null
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingMic) model.listen(); pendingMic = false
    }
    private val camera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val text = pendingTorch; pendingTorch = null; if (granted && text != null) model.send(text)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (routeAssist(intent)) return
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val scheme = if (dark) darkColorScheme(primary = Color(0xFFD8C3FF), background = Color(0xFF121018), surface = Color(0xFF1C1922), secondaryContainer = Color(0xFF30283F))
            else lightColorScheme(primary = Color(0xFF67508C), background = Color(0xFFFAF7FD), surface = Color(0xFFFAF7FD), secondaryContainer = Color(0xFFEAE0F4))
            MaterialTheme(colorScheme = scheme) {
                val state by model.state.collectAsState()
                PetalScreen(state, model, ::listen, ::send, ::defaultAssistant, { camera.launch(Manifest.permission.CAMERA) })
            }
        }
    }
    private fun routeAssist(request: Intent): Boolean {
        if (request.action != Intent.ACTION_ASSIST || !getSharedPreferences("assistant", MODE_PRIVATE).getBoolean("assistant_overlay", true)) return false
        val voice = AssistantVoiceService.active ?: return false
        voice.showSession(Bundle(), android.service.voice.VoiceInteractionSession.SHOW_SOURCE_APPLICATION)
        finish(); return true
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); routeAssist(intent) }
    private fun send(text: String) {
        if (ToolParser.fast(text) is DeviceTool.Torch && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { pendingTorch = text; camera.launch(Manifest.permission.CAMERA) }
        else model.send(text)
    }
    private fun listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) model.listen()
        else { pendingMic = true; microphone.launch(Manifest.permission.RECORD_AUDIO) }
    }
    private fun defaultAssistant() {
        if (android.os.Build.VERSION.SDK_INT < 29) { startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)); return }
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) startActivity(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
    }
    override fun onResume() { super.onResume(); model.refreshSettings(); model.refreshPermissions() }
    override fun onStop() { if (!isChangingConfigurations) model.stop(); super.onStop() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PetalScreen(state: AssistantState, model: AssistantModel, listen: () -> Unit, send: (String) -> Unit, role: () -> Unit, camera: () -> Unit) {
    var inbox by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf(emptyList<Message>()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val phoneLauncher = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.refreshPermissions() }
    val locationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.refreshPermissions() }
    val list = rememberLazyListState()
    val visibleMessages = state.messages.filterNot { it.isToolCall() || it.role == "tool" }
    // Follow the growing reply, and the spoken position, keeping the latest text on screen.
    LaunchedEffect(visibleMessages.size, visibleMessages.lastOrNull()?.text, state.spokenChars) {
        if (visibleMessages.isEmpty()) return@LaunchedEffect
        if (state.speaking) list.animateScrollToItem(visibleMessages.lastIndex, Int.MAX_VALUE)
        else list.scrollToItem(visibleMessages.lastIndex, Int.MAX_VALUE)
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_flower), null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text("Petal", fontSize = 25.sp, fontWeight = FontWeight.SemiBold)
                    Text(state.status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { inbox = true }) { Icon(painterResource(R.drawable.ic_chat), "Connected messages") }
                IconButton(onClick = { search = true }) { Icon(painterResource(R.drawable.ic_search), "Search local history") }
                IconButton(onClick = { settings = true }) { Icon(painterResource(R.drawable.ic_tune), "Settings") }
            }
            if (visibleMessages.isEmpty()) {
                Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.Center) {
                    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.secondaryContainer) { Icon(painterResource(R.drawable.ic_flower), null, Modifier.padding(22.dp).size(48.dp), tint = MaterialTheme.colorScheme.primary) }
                    Spacer(Modifier.height(22.dp))
                    Text("A little help,\nright here.", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.SemiBold)
                    Text("Ask a question, manage your phone, or talk it through. Your conversations stay on this device.", Modifier.padding(top = 12.dp, bottom = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    listOf("What's my battery?", "Set a timer for 5 minutes", "Help me plan my day").forEach { suggestion ->
                        OutlinedButton(onClick = { send(suggestion) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(16.dp)) { Text(suggestion, Modifier.weight(1f)); Icon(painterResource(R.drawable.ic_next), null, Modifier.size(18.dp)) }
                    }
                    if (!state.chatPack) TextButton(onClick = { settings = true }) { Text("Set up local chat & voice") }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    itemsIndexed(visibleMessages) { index, message ->
                        // While speaking the latest reply, reveal the text in step with the audio.
                        val text = if (index == visibleMessages.lastIndex && message.role == "assistant" && state.speaking && state.spokenChars in 1 until message.text.length)
                            Answers.revealUpTo(message.text, state.spokenChars) else message.text
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.role == "user") Arrangement.End else Arrangement.Start) {
                            if (message.role == "user") Spacer(Modifier.width(28.dp))
                            Surface(shape = RoundedCornerShape(22.dp), color = if (message.role == "user") MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer) {
                                Column(Modifier.padding(16.dp)) {
                                    Text(if (message.role == "user") "You" else "Petal", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.height(6.dp))
                                    SelectionContainer { Text(text.ifEmpty { "Thinking…" }, lineHeight = 24.sp) }
                                }
                            }
                        }
                    }
                }
            }
            state.error?.let { error ->
                Surface(Modifier.padding(horizontal = 16.dp), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) { Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); IconButton(onClick = model::dismissError) { Icon(painterResource(R.drawable.ic_close), "Dismiss message") } }
                }
            }
            state.review?.let { action ->
                Card(Modifier.padding(16.dp)) { Column(Modifier.padding(16.dp)) {
                    Text("Review action", style = MaterialTheme.typography.labelLarge); Text(action.title, Modifier.padding(vertical = 8.dp))
                    Row { TextButton(onClick = { model.reviewed(false) }) { Text("Cancel") }; Button(onClick = {
                        val launch = action.action as? ReviewAction.Launch
                        if (launch != null) {
                            var failure: String? = null
                            val success = runCatching {
                                check(!context.getSystemService(android.app.KeyguardManager::class.java).isDeviceLocked) { "Unlock your phone to open that." }
                                context.startActivity(launch.intent); true
                            }.getOrElse { failure = it.message ?: "That app could not be opened."; false }
                            model.reviewed(success, failure)
                        } else model.confirmReview()
                    }) { Text("Continue") } }
                } }
            }
            if (state.listening) Card(Modifier.padding(horizontal = 16.dp)) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) { Text("Listening • tap Review when you're finished", color = MaterialTheme.colorScheme.primary); Text(state.partial.ifBlank { "Go ahead…" }, Modifier.padding(vertical = 12.dp)); Row { TextButton(onClick = model::stop) { Text("Cancel") }; Button(onClick = model::finishListening) { Text("Review") } } }
            }
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = if (state.busy || state.listening) model::stop else listen, enabled = state.setup == null) { Icon(if (state.busy || state.listening) painterResource(R.drawable.ic_stop) else painterResource(R.drawable.ic_mic), if (state.busy || state.listening) "Stop reply" else "Start voice input", tint = MaterialTheme.colorScheme.primary) }
                OutlinedTextField(state.draft, model::draft, Modifier.weight(1f), placeholder = { Text("Ask Petal…") }, shape = RoundedCornerShape(24.dp), maxLines = 4, enabled = state.setup == null)
                IconButton(onClick = { send(state.draft) }, enabled = state.draft.isNotBlank() && state.setup == null) { Icon(painterResource(R.drawable.ic_send), "Send message", tint = MaterialTheme.colorScheme.primary) }
            }
            Row(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) { Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(12.dp)); Text("  Local AI · no cloud conversations", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    if (inbox) InboxSheet { inbox = false }
    if (settings) ModalBottomSheet(onDismissRequest = { settings = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp)) {
            Text("Make Petal yours", style = MaterialTheme.typography.headlineSmall)
            Text("Preview · Qwen chat, Moonshine listening, local speech", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall)
            SettingSwitch("Speak replies", "Voice requests are spoken automatically.", state.speak, model::setSpeak)
            SettingSwitch("Use Medium recognition", "Larger local listening model. Review the words before sending.", state.accurateListening, model::setAccurateListening)
            if (BuildConfig.HAS_HEXAGON) SettingSwitch("Experimental NPU", "Snapdragon Hexagon. CPU remains available if the service stops.", state.useNpu, model::setUseNpu)
            SettingSwitch("Save local history", "Up to 200 messages, stored only on this phone. Turning this off deletes saved history.", state.remember, model::setRemember)
            val voicePrefs = remember { context.getSharedPreferences("assistant", android.content.Context.MODE_PRIVATE) }
            var web by remember { mutableStateOf(voicePrefs.getBoolean("web_search", true)) }
            SettingSwitch("Allow web search", "Syn can look things up online. Only the search query leaves the phone, sent to DuckDuckGo and Wikipedia; everything else stays local.", web) {
                web = it; voicePrefs.edit().putBoolean("web_search", it).apply()
            }
            var overlay by remember { mutableStateOf(voicePrefs.getBoolean("assistant_overlay", true)) }
            SettingSwitch("Compact assistant", "The assistant button opens a voice panel over your current app. Voice requests send after a pause.", overlay) {
                overlay = it; voicePrefs.edit().putBoolean("assistant_overlay", it).apply()
            }
            var speed by remember { mutableFloatStateOf(voicePrefs.getFloat("voice_speed", 1f)) }
            Text("Voice", style = MaterialTheme.typography.titleMedium)
            val voices = listOf("kokoro" to "Fast · Kokoro", "zipvoice" to "Quality · ZipVoice") +
                (if (BuildConfig.HAS_SUPERTONIC) listOf("supertonic" to "Natural · Supertonic 3") else emptyList()) +
                (if (BuildConfig.HAS_CHATTERBOX) listOf("chatterbox" to "Expressive · Chatterbox Turbo") else emptyList()) +
                (if (BuildConfig.HAS_QWEN_TTS) listOf("qwen" to "High tier · Qwen3-TTS") else emptyList())
            for ((id, name) in voices) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = state.voiceEngine == id, onClick = { model.setVoiceEngine(id) })
                    TextButton(onClick = { model.setVoiceEngine(id) }) { Text(name) }
                }
            }
            Text(if (state.voiceEngine == "qwen") "Ryan · English male. Style-controlled 1.7B model; buffers speech for smooth playback. Slower than ZipVoice." else if (state.voiceEngine == "chatterbox") "Larger offline model. Buffers phrases before playback; expect several seconds to start." else if (state.voiceEngine == "supertonic") "Natural female · compact 100M model. Generates faster than real time; buffered for smooth playback." else if (state.voiceEngine == "zipvoice") "British female · clearer names and technical terms, buffered for smoother speech." else "Heart · faster offline speech.", style = MaterialTheme.typography.bodySmall)
            if (state.voiceEngine == "qwen") {
                var quickStart by remember { mutableStateOf(voicePrefs.getBoolean("qwen_quick_start", false)) }
                SettingSwitch("Quicker Qwen start", "Start after the first phrase. Longer replies may pause between sentences. Takes effect on the next reply.", quickStart) {
                    quickStart = it; voicePrefs.edit().putBoolean("qwen_quick_start", it).apply()
                }
            }
            if (state.voiceEngine == "zipvoice") {
                var bright by remember { mutableStateOf(voicePrefs.getBoolean("voice_bright", true)) }
                SettingSwitch("Brighter delivery", "A gentle lift in pitch and pace. Takes effect on the next reply.", bright) {
                    bright = it; voicePrefs.edit().putBoolean("voice_bright", it).apply()
                }
            }
            if (state.voiceEngine == "supertonic") {
                var preset by remember { mutableStateOf(org.petalos.assistant.voice.SupertonicTtsEngine.currentVoice(context)) }
                Text("Voice preset", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    org.petalos.assistant.voice.SupertonicTtsEngine.VOICES.forEach { id ->
                        FilterChip(selected = preset == id, onClick = { preset = id; model.setSupertonicVoice(id) }, label = { Text(id) }, modifier = Modifier.padding(end = 6.dp))
                    }
                }
                Text("Ten offline presets. F voices are female, M voices are male. The change applies on the next reply.", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (state.previewingVoice) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                Text(state.status, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = model::stop) { Text("Stop preview") }
            } else {
                TextButton(onClick = model::previewVoice, enabled = !state.busy && !state.listening && state.setup == null) { Text("Try this voice") }
            }
            Text("Speaking speed: %.2f×".format(speed), style = MaterialTheme.typography.bodySmall)
            Slider(speed, { speed = it }, valueRange = 0.85f..1.2f, onValueChangeFinished = { voicePrefs.edit().putFloat("voice_speed", speed).apply() })
            var level by remember { mutableFloatStateOf(voicePrefs.getFloat("voice_level", 1f)) }
            Text("Speech level", style = MaterialTheme.typography.titleMedium)
            Text("Clearer speech with automatic levelling. Your phone's media volume stays unchanged.", style = MaterialTheme.typography.bodySmall)
            Slider(level, { level = it }, valueRange = 0.65f..1.5f, onValueChangeFinished = { voicePrefs.edit().putFloat("voice_level", level).apply() })
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            Text("Model packs", style = MaterialTheme.typography.titleMedium)
            val installed = state.installed
            fun packState(pack: String) = if (installed.contains(pack)) "installed" else "not installed"
            Text("Chat: ${packState("chat")}\nCore listening: ${packState("moonshine")}\nMedium listening: ${packState("moonshine.medium")}\nKokoro: ${packState("kokoro")}\nZipVoice: ${packState("zipvoice")}\nSupertonic: ${packState("supertonic")}\nChatterbox: ${packState("chatterbox")}\nQwen3-TTS: ${packState("qwen.tts")}", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
            Text("Setup downloads models from Hugging Face and Moonshine, then verifies their checksums. Allow about 2 GB of free space. Chat and voice work offline afterwards.", style = MaterialTheme.typography.bodySmall)
            if (state.setup != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp)); Text(state.setup, Modifier.padding(vertical = 8.dp)); TextButton(onClick = model::cancelSetup) { Text("Cancel setup") }
            } else {
                Button(onClick = { model.setup(true) }, Modifier.fillMaxWidth().padding(top = 12.dp)) { Text("Download / verify chat & voice") }
                TextButton(onClick = { model.setup(false) }) { Text(if (installed.contains("chat")) "Chat pack · installed — verify" else "Chat pack only") }
                if (BuildConfig.HAS_SUPERTONIC) TextButton(onClick = { if (installed.contains("supertonic")) model.setVoiceEngine("supertonic") else model.setupSupertonicVoice() }) { Text(if (installed.contains("supertonic")) "Supertonic speech · installed — select" else "Download Supertonic speech (~390 MB)") }
                if (BuildConfig.HAS_CHATTERBOX) TextButton(onClick = { if (installed.contains("chatterbox")) model.setVoiceEngine("chatterbox") else model.setupExpressiveVoice() }) { Text(if (installed.contains("chatterbox")) "Expressive speech · installed — select" else "Download expressive speech (~960 MB)") }
                if (BuildConfig.HAS_QWEN_TTS) TextButton(onClick = { if (installed.contains("qwen.tts")) model.setVoiceEngine("qwen") else model.setupQwenVoice() }) { Text(if (installed.contains("qwen.tts")) "High-tier Qwen speech · installed — select" else "Download high-tier Qwen speech (~1.47 GB)") }
                TextButton(onClick = { if (installed.contains("zipvoice")) model.setVoiceEngine("zipvoice") else model.setupQualityVoice() }) { Text(if (installed.contains("zipvoice")) "ZipVoice speech · installed — select" else "Upgrade speech • ZipVoice (~281 MB)") }
                TextButton(onClick = { if (installed.contains("moonshine.medium")) model.setAccurateListening(true) else model.setupAccurateListening() }) { Text(if (installed.contains("moonshine.medium")) "Medium listening · installed — use" else "Upgrade listening • Medium (~270 MB)") }
            }
            HorizontalDivider(Modifier.padding(vertical = 16.dp))
            OutlinedButton(onClick = role, Modifier.fillMaxWidth()) { Text("Set as default assistant") }
            Text("Use your phone's assistant gesture or power-button setting to open Petal. No always-on microphone.", style = MaterialTheme.typography.bodySmall)
            Text(if (state.notificationGranted) "Notification access granted • choose apps in Connected messages" else "Notification access off • connect it from the message button", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = camera) { Text("Allow torch control") }
            OutlinedButton(onClick = { phoneLauncher.launch(PhonePermissions.ALL.toTypedArray()) }, Modifier.fillMaxWidth()) { Text(if (state.phoneAccess) "SMS, calls & contacts access granted" else "Allow SMS, calls & contacts") }
            Text(if (state.phoneAccess) "Syn can read your SMS and call log, look up contacts, send texts and place calls after a review card." else "Grant to let Syn read SMS and call log, look up contacts, send texts and place calls. Everything stays on the phone.", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) }, Modifier.fillMaxWidth()) { Text(if (state.locationGranted) "Location access granted" else "Allow location (for nearest / nearby)") }
            Text(if (state.locationGranted) "Syn can use your location to find the nearest place; only the place name and coordinates go to OpenStreetMap." else "Grant location so Syn can find the nearest shop, restaurant or hotel. Only the place name and coordinates are sent to OpenStreetMap.", Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { clear = true }) { Text("Clear conversation & saved history") }
            Text("Available: battery, torch, media volume, app launching, timers and alarms. With notification access, Syn can summarise all current notifications and reply to connected message notifications. With phone access, Syn can read SMS and the call log, look up contacts, send a text or place a call. Every text, call and launch shows a review card. Clock actions are completed in Clock.", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(20.dp))
        }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("Clear history?") }, text = { Text("This deletes the conversation stored on this phone.") }, confirmButton = { TextButton(onClick = { model.clear(); clear = false }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { clear = false }) { Text("Keep") } })
    if (search) ModalBottomSheet(onDismissRequest = { search = false }) {
        Column(Modifier.fillMaxWidth().padding(24.dp).verticalScroll(rememberScrollState())) {
            Text("Search this phone's history", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(query, { query = it; model.search(it) { result -> hits = result } }, Modifier.fillMaxWidth().padding(vertical = 16.dp), label = { Text("Search conversation") })
            if (query.isNotBlank() && hits.isEmpty()) Text("No saved messages found.")
            hits.forEach { Text(it.text.take(600), Modifier.padding(vertical = 12.dp)); HorizontalDivider() }
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun SettingSwitch(title: String, detail: String, value: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }; Switch(value, change) }
}
