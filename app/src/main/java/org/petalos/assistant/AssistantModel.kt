package org.petalos.assistant

import android.app.Application
import android.content.*
import android.os.*
import android.app.KeyguardManager
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import org.petalos.assistant.voice.*

data class AssistantState(
    val messages: List<Message> = emptyList(), val draft: String = "", val status: String = "On your phone",
    val busy: Boolean = false, val speaking: Boolean = false, val listening: Boolean = false, val partial: String = "", val error: String? = null,
    val review: ProposedAction? = null, val setup: String? = null, val speak: Boolean = false,
    val remember: Boolean = true, val notificationGranted: Boolean = false, val chatPack: Boolean = false, val voicePacks: Boolean = false,
    val accurateListening: Boolean = false, val useNpu: Boolean = false, val qualityVoice: Boolean = false, val voiceEngine: String = "kokoro", val previewingVoice: Boolean = false,
    val installed: Set<String> = emptySet(), val phoneAccess: Boolean = false, val locationGranted: Boolean = false,
    val spokenChars: Int = 0
)

class AssistantModel(application: Application) : AndroidViewModel(application) {
    private val context = application
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val micWorker = Executors.newSingleThreadExecutor()
    private val history = History(context)
    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
    private val packs = ModelPacks(context)
    private val tools = DeviceTools(context)
    private val prompts = PromptFiles(context)
    private val mutable = MutableStateFlow(AssistantState(voiceEngine = prefs.getString("tts_engine", if (prefs.getBoolean("tts_quality", false)) "zipvoice" else "kokoro")!!, qualityVoice = prefs.getBoolean("tts_quality", false), remember = prefs.getBoolean("remember", true), speak = prefs.getBoolean("speak", false), accurateListening = prefs.getBoolean("stt_medium", false), useNpu = BuildConfig.HAS_HEXAGON && prefs.getBoolean("npu", false)))
    val state = mutable.asStateFlow()
    private companion object {
        /** Upper bound on tool calls chained within a single request. */
        const val MAX_TOOL_STEPS = 6

        /** Spoken answers stay short; tool routing only needs the JSON object. */
        const val CHAT_TOKENS = 360
        const val TOOL_TOKENS = 160
    }
    private fun update(block: (AssistantState) -> AssistantState) { mutable.value = block(mutable.value) }
    private var service: IInferenceService? = null
    private var loaded = false
    private var sequence = 0L
    private var current = 0L
    private var bytes = ByteArrayOutputStream()
    private var spoken = 0
    private var speechToken = 0L
    private var voiceTurn = false
    private var dictatedDraft = false
    private var allowTools = true
    private var toolDepth = 0
    private val usedSignatures = mutableSetOf<String>()
    private val usedToolNames = mutableListOf<String>()
    private var forceWebSearchRefine = false
    private var webRefineUsed = false
    private var announcedStart = false
    private var announcedLate = false
    private var emptyRetries = 0
    /** Headless/overlay mode: each request is a standalone task with no conversation history. */
    @Volatile private var stateless = false
    fun setStateless(value: Boolean) { stateless = value }
    private var busyRetries = 0
    private var modelReloadRetries = 0
    private var stt: MoonshineStt? = null
    @Volatile private var micEpoch = 0L
    private var listeningTranscript = ""
    private var finishingMic = false
    private var voiceEndpoint: Runnable? = null
    private var voiceDeadline: Runnable? = null
    private var ownsListeningService = false
    private val player = SpeechPlayer(
        context,
        { playing -> main.post { update { it.copy(speaking = playing, status = if (playing && it.busy) "Speaking…" else it.status) } } },
        { message -> main.post { fail(message) } },
        { chars -> main.post { if (chars > mutable.value.spokenChars) update { it.copy(spokenChars = chars) } } }
    )
    private val idle = Runnable {
        if (!state.value.busy && !state.value.listening) { runCatching { service?.unloadIfIdle() }; loaded = false; player.cancel(); player.releaseIdle(); micWorker.execute { stt?.close(); stt = null } }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) { service = IInferenceService.Stub.asInterface(binder) }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null; loaded = false
            if (state.value.useNpu) { prefs.edit().putBoolean("npu", false).apply(); update { it.copy(useNpu = false) } }
            fail("The inference service stopped. CPU is selected; please try again.")
        }
        override fun onBindingDied(name: ComponentName) { onServiceDisconnected(name); context.unbindService(this); bind() }
    }
    private val optionalPacks = listOf("chat", "moonshine", "moonshine.medium", "kokoro", "zipvoice", "chatterbox", "qwen.tts", "supertonic")
    private val baseGrammar by lazy { context.assets.open("prompts/tools.gbnf").bufferedReader().use { it.readText() } }
    private val toolGrammarRule = mapOf(
        "battery" to "battery", "notification_access" to "notifaccess", "notifications" to "notifications", "messages" to "messages",
        "dismiss_notifications" to "dismissnotifications", "read_sms" to "readsms", "send_message" to "sendmessage", "send_sms" to "sendsms",
        "read_call_log" to "readcalllog", "lookup_contact" to "lookupcontact", "web_search" to "websearch", "directions" to "directions", "call" to "call", "torch" to "torch",
        "volume" to "volume", "open_app" to "openapp", "close_app" to "closeapp", "timer" to "timer", "alarm" to "alarm"
    )
    init {
        bind()
        io.execute {
            val saved = if (state.value.remember) history.read() else emptyList()
            val chat = packs.present("chat"); val voice = packs.present("kokoro") && packs.present("moonshine")
            val installed = optionalPacks.filter { runCatching { packs.present(it) }.getOrDefault(false) }.toSet()
            main.post { update { it.copy(messages = saved, chatPack = chat, voicePacks = voice, installed = installed) } }
        }
    }
    private fun refreshInstalledAsync() {
        io.execute {
            val installed = optionalPacks.filter { runCatching { packs.present(it) }.getOrDefault(false) }.toSet()
            main.post { update { it.copy(installed = installed) } }
        }
    }
    private fun bind() { context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE) }
    fun refreshSettings() {
        val npu = BuildConfig.HAS_HEXAGON && prefs.getBoolean("npu", false)
        if (npu != state.value.useNpu) loaded = false
        update { it.copy(useNpu = npu, qualityVoice = prefs.getBoolean("tts_quality", false),
            voiceEngine = prefs.getString("tts_engine", "kokoro")!!, accurateListening = prefs.getBoolean("stt_medium", false),
            speak = prefs.getBoolean("speak", false), remember = prefs.getBoolean("remember", true)) }
        refreshInstalledAsync()
    }
    fun refreshPermissions() {
        val component = ComponentName(context, PetalNotificationService::class.java)
        val granted = context.getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(component)
        val phone = PhonePermissions.ALL.all { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        val location = context.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        update { it.copy(notificationGranted = granted, phoneAccess = phone, locationGranted = location, status = if (granted && !it.notificationGranted && !it.busy && !it.listening) "Notification access granted" else it.status) }
        main.postDelayed({ update { if (it.status == "Notification access granted") it.copy(status = "On your phone") else it } }, 5000)
        if (granted && PetalNotificationService.instance == null) runCatching { android.service.notification.NotificationListenerService.requestRebind(component) }
    }
    fun draft(text: String) { update { it.copy(draft = text.take(2000)) } }
    fun dismissError() { update { it.copy(error = null) } }
    fun setSpeak(value: Boolean) { prefs.edit().putBoolean("speak", value).apply(); update { it.copy(speak = value) }; if (!value) player.cancel() }
    fun setRemember(value: Boolean) { prefs.edit().putBoolean("remember", value).apply(); update { it.copy(remember = value) }; if (!value) io.execute { history.clear() } }
    fun clear() { stop(); dictatedDraft = false; update { it.copy(messages = emptyList(), draft = "", error = null) }; io.execute { history.clear() } }
    private fun append(message: Message) {
        update { it.copy(messages = (it.messages + message).takeLast(200)) }
        // Headless requests are standalone and never join the saved conversation.
        if (state.value.remember && !stateless) io.execute { history.append(message) }
    }
    fun send(text: String = state.value.draft, fromVoice: Boolean = false) {
        val clean = text.trim().take(2000)
        if (clean.isEmpty() || state.value.setup != null) return
        if (context.getSystemService(KeyguardManager::class.java).isDeviceLocked) { fail("Unlock your phone to use Petal."); return }
        stop(); main.removeCallbacks(idle)
        // Treat each headless request as a brand-new task: drop any earlier messages.
        if (stateless) update { it.copy(messages = emptyList()) }
        // Always offer the tools on the first pass so the model treats every request as a task it
        // may be able to act on; it returns the none sentinel (then a plain answer) when none apply.
        voiceTurn = fromVoice || dictatedDraft; dictatedDraft = false; allowTools = true; toolDepth = 0; usedSignatures.clear(); usedToolNames.clear(); forceWebSearchRefine = false; webRefineUsed = false; announcedStart = false; announcedLate = false; emptyRetries = 0; busyRetries = 0; modelReloadRetries = 0; current = ++sequence
        speechToken = player.begin(); spoken = 0
        if (state.value.voiceEngine == "qwen" && (state.value.speak || voiceTurn) && state.value.voicePacks) player.prepare(speechToken)
        append(Message("user", clean))
        update { it.copy(draft = "", error = null, review = null, busy = true, spokenChars = 0, status = "Thinking…") }
        val fast = ToolParser.fast(clean)
        if (fast != null) execute(fast, false) else generate()
    }
    private fun generate() {
        if (!state.value.chatPack) { fail("Download the chat pack in Settings first. Battery and device commands work without it."); return }
        val remote = service ?: run { fail("Petal is starting. Please try again in a moment."); return }
        val id = current
        if (!loaded) {
            update { it.copy(status = "Loading chat model…") }
            val loadModel = if (state.value.useNpu && BuildConfig.HAS_HEXAGON) remote::loadAccelerated else remote::load
            loadModel("model.gguf", 4096, BuildConfig.LLM_THREADS, object : IInferenceCallback.Stub() {
                override fun onChunk(requestId: Long, data: ByteArray) = Unit
                override fun onComplete(requestId: Long, elapsedMs: Long) { main.post { loaded = true; if (current == id && state.value.busy) generate() } }
                override fun onError(requestId: Long, message: String) { main.post { if (current == id) { if (!retryBusy(message, id)) fail(message) } } }
            }); return
        }
        bytes = ByteArrayOutputStream(); spoken = 0
        append(Message("assistant", ""))
        update { it.copy(status = "Thinking…") }
        // Tool routing is decided from the current request only; earlier turns are context for the
        // final wording, not for choosing a tool. This stops context bleed from a previous topic.
        val withoutPlaceholder = state.value.messages.dropLast(1)
        val lastUserIndex = withoutPlaceholder.indexOfLast { it.role == "user" }
        val currentTurn = if (lastUserIndex >= 0) withoutPlaceholder.drop(lastUserIndex) else withoutPlaceholder
        val promptHistory = if (allowTools) currentTurn else conversationForPrompt()
        val refine = forceWebSearchRefine; forceWebSearchRefine = false
        val directive = if (refine) "Output a different web_search now with a more specific query that includes the exact thing the user asked for (for example the word \"price\")." else ""
        val prompt = Prompts.messages(promptHistory, prompts.forTurn(allowTools, promptHistory.lastOrNull()?.role == "tool", usedToolNames, directive))
        val callback = object : IInferenceCallback.Stub() {
            override fun onChunk(requestId: Long, data: ByteArray) { main.post {
                if (requestId != current || !state.value.busy) return@post
                bytes.write(data)
                val text = bytes.toString("UTF-8").trimEnd('\uFFFD')
                if (!isTool(text)) {
                    update { it.copy(messages = it.messages.dropLast(1) + Message("assistant", text), status = "Replying…") }
                    queueSpeech(text, false)
                }
            } }
            override fun onComplete(requestId: Long, elapsedMs: Long) { main.post {
                if (requestId != current || !state.value.busy) return@post
                val text = bytes.toString("UTF-8").trim()
                if (isAction(text)) {
                    update { it.copy(messages = it.messages.dropLast(1)) }
                    if (allowTools && runCatching { val json = org.json.JSONObject(text); json.getString("tool") == "none" && json.getJSONObject("arguments").length() == 0 }.getOrDefault(false)) {
                        // One web search is rarely enough. If it tried to stop after a single search,
                        // force one more refined search before answering.
                        if (usedToolNames.count { it == "web_search" } == 1 && !webRefineUsed) {
                            webRefineUsed = true; forceWebSearchRefine = true
                            generate(); return@post
                        }
                        allowTools = false; generate(); return@post
                    }
                    if (!allowTools) {
                        if (fallbackToFindings()) return@post
                        fail("I couldn't complete that action. Please try a direct device command."); return@post
                    }
                    if (toolDepth >= MAX_TOOL_STEPS) { allowTools = false; generate(); return@post }
                    toolDepth++
                    runCatching { ToolParser.parse(text) }.onSuccess { tool ->
                        // Block only an identical repeat; a different web query is a new, useful step.
                        if (!usedSignatures.add(text.trim())) { allowTools = false; generate(); return@onSuccess }
                        Regex("\"tool\"\\s*:\\s*\"([a-z_]+)\"").find(text)?.groupValues?.get(1)?.let { if (it !in usedToolNames) usedToolNames.add(it) }
                        // Tell the user work is happening, but only at the start and once more on a
                        // long task, so progress lines do not become spam.
                        if (!announcedStart) { announcedStart = true; announce(fillerFor(tool, 1)) }
                        else if (toolDepth >= 4 && !announcedLate) { announcedLate = true; announce("Nearly there.") }
                        update { it.copy(messages = it.messages + Message("assistant", text)) }
                        execute(tool, true)
                    }.onFailure { fail("I couldn't validate that action. Nothing was changed.") }
                } else {
                    if (text.isBlank()) {
                        // The model can return nothing, especially after a long tool chain. Fall back
                        // to the gathered tool outcomes, then retry once, rather than losing the turn.
                        update { it.copy(messages = it.messages.dropLast(1)) }
                        if (fallbackToFindings()) return@post
                        if (emptyRetries++ < 2) { generate(); return@post }
                        fail("The model returned an empty reply. Please try again."); return@post
                    }
                    val answer = ensureRequestedValue(Answers.trimRepetition(text))
                    update { it.copy(messages = it.messages.dropLast(1) + Message("assistant", answer)) }
                    if (state.value.remember && !stateless) io.execute { history.append(Message("assistant", answer)) }
                    queueSpeech(answer, true); finish()
                }
            } }
            override fun onError(requestId: Long, message: String) { main.post { if (requestId == current) {
                if (message == "Load a verified model first") {
                    loaded = false
                    if (modelReloadRetries++ < 1) {
                        if (state.value.messages.lastOrNull()?.text == "") update { it.copy(messages = it.messages.dropLast(1)) }
                        generate(); return@post
                    }
                }
                if (message == "Inference busy" && state.value.messages.lastOrNull()?.text == "") update { it.copy(messages = it.messages.dropLast(1)) }
                if (!retryBusy(message, requestId)) { loaded = false; fail(message) }
            } } }
        }
        val grammar = if (refine) grammarOnly("websearch") else grammarForUsed(usedToolNames)
        if (allowTools) remote.chatWithGrammar(id, prompt, grammar, TOOL_TOKENS, callback) else remote.chat(id, prompt, CHAT_TOKENS, callback)
    }
    /**
     * Build the history for the model. Previous turns keep only the user request and Syn's final
     * answer; tool calls and tool results belong to the current turn. This stops a small model
     * answering an earlier request or a stale tool result instead of the latest message.
     */
    private fun conversationForPrompt(): List<Message> {
        val messages = state.value.messages.dropLast(1)
        val lastUser = messages.indexOfLast { it.role == "user" }
        if (stateless || lastUser <= 0) return messages
        val prior = messages.take(lastUser).filter { it.role == "user" || (it.role == "assistant" && !it.isToolCall()) }
        return prior + messages.drop(lastUser)
    }
    /** A grammar exposing exactly one tool, used to force a refined web search. */
    private fun grammarOnly(rule: String): String {
        val root = baseGrammar.lineSequence().firstOrNull { it.startsWith("root ::=") } ?: return baseGrammar
        val open = root.indexOf('('); val close = root.lastIndexOf(')')
        if (open < 0 || close <= open) return baseGrammar
        return baseGrammar.replace(root, root.substring(0, open + 1) + rule + root.substring(close))
    }
    /** Restrict the routing grammar to tools not yet used this turn so the model cannot loop. */
    private fun grammarForUsed(used: List<String>): String {
        // web_search stays available so the model can refine a query; other tools are offered once
        // per turn to prevent the greedy model looping. Identical calls are blocked by signature.
        val excluded = used.filter { it != "web_search" }.mapNotNull { toolGrammarRule[it] }.toSet()
        if (excluded.isEmpty()) return baseGrammar
        val root = baseGrammar.lineSequence().firstOrNull { it.startsWith("root ::=") } ?: return baseGrammar
        val open = root.indexOf('('); val close = root.lastIndexOf(')')
        if (open < 0 || close <= open) return baseGrammar
        val alternatives = root.substring(open + 1, close).split("|").map { it.trim() }.filter { it.isNotEmpty() && it !in excluded }
        val newRoot = root.substring(0, open + 1) + alternatives.joinToString(" | ") + root.substring(close)
        return baseGrammar.replace(root, newRoot)
    }
    private fun retryBusy(message: String, id: Long): Boolean {
        if (message != "Inference busy" || ++busyRetries > 30) return false
        main.postDelayed({ if (current == id && state.value.busy) generate() }, 150)
        return true
    }
    private fun isAction(text: String): Boolean = text.contains(Regex("\"tool\"\\s*:")) && (text.trimStart().startsWith("{") || text.trimStart().startsWith("```"))
    private fun isTool(text: String) = text.trimStart().startsWith("{") || text.trimStart().startsWith("```")
    /**
     * For a "nearest/near me" request, search with the user's own words so the app uses location,
     * even if the model dropped the word "nearest" from its query.
     */
    private fun nearbyAdjusted(tool: DeviceTool): DeviceTool {
        if (tool !is DeviceTool.WebSearch) return tool
        val lastUser = state.value.messages.lastOrNull { it.role == "user" }?.text.orEmpty()
        return if (Regex("\\b(nearest|closest|close by|close to me|near ?me|near here|near my|nearby|around me|around here|local|where can i find|where can i get)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lastUser))
            DeviceTool.WebSearch(lastUser.take(200)) else tool
    }
    private fun execute(rawTool: DeviceTool, fromModel: Boolean) {
        // UI side effects are executed here, never by the inference process.
        val tool = nearbyAdjusted(rawTool)
        if (tool is DeviceTool.WebSearch) {
            // The only network call; run it off the main thread and tell the user what is happening.
            update { it.copy(status = "Searching the web…") }
            io.execute {
                val outcome = runCatching { tools.execute(tool) }.getOrElse { ToolOutcome.Result(it.message ?: "The web search failed.") }
                main.post { handleOutcome(tool, outcome, fromModel) }
            }
            return
        }
        val outcome = runCatching { tools.execute(tool) }.getOrElse { fail(it.message ?: "That action couldn't be completed."); return }
        handleOutcome(tool, outcome, fromModel)
    }
    /** Short spoken/visible progress line so a multi-step task does not go silent. */
    private fun announce(text: String) {
        update { it.copy(messages = it.messages + Message("assistant", text)) }
        if ((state.value.speak || voiceTurn) && state.value.voicePacks) runCatching { player.enqueue(speechToken, SpeechText.prepare(text)) {} }
    }
    private fun fillerFor(tool: DeviceTool, step: Int): String = when {
        tool is DeviceTool.SendSms || tool is DeviceTool.SendMessage || tool is DeviceTool.Call -> "Right, one moment."
        tool is DeviceTool.WebSearch && step <= 1 -> "Let me look that up."
        tool is DeviceTool.WebSearch -> "Still digging — one more search."
        step <= 1 -> "Let me check."
        step == 2 -> "Hold on a sec."
        else -> "Nearly there."
    }
    private fun handleOutcome(tool: DeviceTool, outcome: ToolOutcome, fromModel: Boolean) {
        context.getSharedPreferences("action_audit", Context.MODE_PRIVATE).edit().putLong("last_${tool.javaClass.simpleName}", System.currentTimeMillis()).apply()
        when (outcome) {
            is ToolOutcome.Review -> { update { it.copy(review = outcome.action, busy = false, status = "Review action") }; armIdle() }
            is ToolOutcome.Result -> {
                if (fromModel) {
                    // Bound the result handed back so a long listing cannot anchor the model on one tool.
                    append(Message("tool", outcome.text.take(if (tool is DeviceTool.WebSearch) 900 else 600)))
                    // Continue the loop so the model can chain another tool or answer. The
                    // cap forces a plain-text answer once enough steps have run.
                    if (toolDepth >= MAX_TOOL_STEPS) allowTools = false
                    generate()
                } else { append(Message("assistant", outcome.text)); queueSpeech(outcome.text, true); finish() }
            }
        }
    }
    fun reviewed(success: Boolean, failure: String? = null) {
        val review = state.value.review ?: return
        update { it.copy(review = null) }
        val text = if (success) "Handed this request to the app: ${review.title}. Complete it there."
        else (failure ?: "Action was cancelled or could not be opened.")
        append(Message("assistant", text)); update { it.copy(status = "On your phone") }; armIdle()
    }
    fun confirmReview() {
        val review = state.value.review ?: return
        update { it.copy(review = null) }
        val text = runCatching {
            when (val action = review.action) {
                is ReviewAction.ReplyMessage -> PetalNotificationService.instance?.reply(action.key, action.text) ?: error("Notification access isn't connected.")
                is ReviewAction.SendSms -> tools.sendSms(action.address, action.text)
                is ReviewAction.Call -> tools.placeCall(action.number)
                is ReviewAction.Launch -> error("That action is opened by the app.")
            }
        }.getOrElse { it.message ?: "That action could not be completed." }
        append(Message("assistant", text))
        speechToken = player.begin(); spoken = 0
        if ((state.value.speak || voiceTurn) && state.value.voicePacks) { queueSpeech(text, true); finish() }
        else { update { it.copy(status = "On your phone") }; armIdle() }
    }
    /**
     * If the user asked for a price and the tool results contain one but the model left it out,
     * put the value in front. This keeps value questions on point even when the model wanders.
     */
    private fun ensureRequestedValue(text: String): String {
        val request = state.value.messages.lastOrNull { it.role == "user" }?.text ?: return text
        val findings = state.value.messages.asReversed().takeWhile { it.role == "tool" }.asReversed().joinToString(" ") { it.text }
        return Answers.ensureRequestedValue(request, findings, text)
    }
    /** Answer with the gathered tool outcomes when the model produces no usable final text. */
    private fun fallbackToFindings(): Boolean {
        val findings = state.value.messages.asReversed().takeWhile { it.role == "tool" }.asReversed()
        if (findings.isEmpty()) return false
        val fallback = findings.joinToString("\n") { it.text.trim() }
        append(Message("assistant", fallback))
        queueSpeech(fallback, true); finish()
        return true
    }
    private fun queueSpeech(text: String, complete: Boolean) {
        if (!(state.value.speak || voiceTurn) || !state.value.voicePacks || isTool(text)) return
        while (spoken < text.length) {
            val remaining = text.substring(spoken)
            val size = SpeechChunks.next(remaining, complete, if (state.value.qualityVoice) 24 else 12, if (state.value.qualityVoice) 320 else 180) ?: return
            val chunk = SpeechText.prepare(remaining.take(size))
            if (chunk.isNotBlank() && !player.enqueue(speechToken, chunk) {}) { player.cancel(); update { it.copy(error = "Speech fell behind. The full reply is available as text.") }; return }
            spoken += size
        }
    }
    private fun finish() {
        if ((state.value.speak || voiceTurn) && state.value.voicePacks) {
            val id = current
            update { it.copy(status = if (it.speaking) "Speaking…" else "Preparing speech…") }
            player.finish(speechToken) { main.post { if (current == id) { update { it.copy(busy = false, status = "On your phone") }; armIdle() } } }
        } else { update { it.copy(busy = false, status = "On your phone") }; armIdle() }
    }
    private fun armIdle() { main.removeCallbacks(idle); main.postDelayed(idle, 60000) }
    private fun fail(message: String) {
        if (ownsListeningService) { ListeningService.release(context, this); ownsListeningService = false }
        player.cancel(); update { it.copy(busy = false, speaking = false, previewingVoice = false, listening = false, error = message, spokenChars = 0, status = "On your phone") }; armIdle()
    }
    fun stop() {
        if (ownsListeningService) { ListeningService.release(context, this); ownsListeningService = false }
        voiceEndpoint?.let(main::removeCallbacks); voiceEndpoint = null
        voiceDeadline?.let(main::removeCallbacks); voiceDeadline = null
        finishingMic = false
        current = ++sequence; runCatching { service?.cancel() }; player.cancel()
        micEpoch++; micWorker.execute { runCatching { stt?.stop() } }
        update { it.copy(busy = false, speaking = false, previewingVoice = false, listening = false, partial = "", review = null, spokenChars = 0, status = "On your phone") }; armIdle()
    }
    fun listen(autoSend: Boolean = false) {
        if (state.value.setup != null) return
        if (!state.value.voicePacks) { fail("Download the voice packs in Settings first."); return }
        stop(); main.removeCallbacks(idle)
        try { ListeningService.acquire(context, this); ownsListeningService = true }
        catch (e: Exception) { fail("Microphone could not start. Open Petal and try again."); return }
        if (state.value.voiceEngine == "qwen") player.prepare(player.begin())
        val epoch = ++micEpoch; listeningTranscript = ""
        update { it.copy(listening = true, partial = "", status = "Starting microphone…", error = null) }
        micWorker.execute {
            try {
                stt?.close(); stt = null
                stt = MoonshineStt(context,
                    { text -> main.post { if (micEpoch == epoch && (state.value.listening || finishingMic)) {
                        if (text != listeningTranscript) { voiceEndpoint?.let(main::removeCallbacks); voiceEndpoint = null }
                        listeningTranscript = text; update { it.copy(partial = text) }
                    } } },
                    { text -> main.post {
                        // Only the summoned overlay sends automatically; the full app keeps review.
                        if (autoSend && micEpoch == epoch && state.value.listening && text.isNotBlank()) {
                            voiceEndpoint?.let(main::removeCallbacks)
                            voiceEndpoint = Runnable { if (micEpoch == epoch && state.value.listening) finishListening(true) }
                                .also { main.postDelayed(it, 1100) }
                        }
                    } },
                    { error -> main.post { if (micEpoch == epoch) { stop(); fail(error) } } }).also { it.load() }
                main.post { if (micEpoch == epoch && state.value.listening) {
                    update { it.copy(status = "Listening…") }
                    if (autoSend) voiceDeadline = Runnable { if (micEpoch == epoch && state.value.listening) finishListening(true) }
                        .also { main.postDelayed(it, 30000) }
                } }
                if (micEpoch == epoch) stt?.start()
            } catch (e: Exception) { main.post { if (micEpoch == epoch) fail(e.message ?: "Microphone failed") } }
        }
    }
    fun finishListening(sendImmediately: Boolean = false) {
        if (!state.value.listening) return
        voiceEndpoint?.let(main::removeCallbacks); voiceEndpoint = null
        voiceDeadline?.let(main::removeCallbacks); voiceDeadline = null
        val epoch = micEpoch
        finishingMic = true
        update { it.copy(listening = false, status = "Finishing transcription…") }
        micWorker.execute {
            runCatching { stt?.stop(); stt?.close(); stt = null }
            // Close joins the processing worker; callbacks are posted directly
            // from that worker, before this completion message.
            main.post {
                if (micEpoch != epoch || !finishingMic) return@post
                val text = listeningTranscript
                stop()
                if (text.isNotBlank() && sendImmediately) send(text, fromVoice = true)
                else if (text.isNotBlank()) { draft(text); dictatedDraft = true; update { it.copy(status = "Check the words, then tap Send") } }
                else fail("I didn't catch that. Please try again or type your request.")
            }
        }
    }
    fun setup(includeVoice: Boolean) {
        if (state.value.setup != null) return
        stop(); main.removeCallbacks(idle); update { it.copy(setup = "Checking model packs…", error = null) }
        io.execute {
            var error: String? = null
            try { packs.install(if (includeVoice) listOf("chat", "moonshine", "kokoro") else listOf("chat")) { progress -> main.post { update { it.copy(setup = progress) } } } }
            catch (e: Exception) { error = e.message ?: "Setup failed" }
            val chat = packs.present("chat"); val voice = packs.present("kokoro") && packs.present("moonshine")
            main.post { update { it.copy(setup = null, chatPack = chat, voicePacks = voice, error = error) }; refreshInstalledAsync(); armIdle() }
        }
    }
    fun cancelSetup() { packs.cancel() }
    fun setupAccurateListening() {
        if (state.value.setup != null) return
        stop(); main.removeCallbacks(idle); update { it.copy(setup = "Checking Medium listening model…", error = null) }
        io.execute {
            var error: String? = null
            try {
                packs.install(listOf("moonshine.medium")) { progress -> main.post { update { it.copy(setup = progress) } } }
                prefs.edit().putBoolean("stt_medium", true).apply()
            } catch (e: Exception) { error = e.message ?: "Listening model setup failed" }
            main.post { update { it.copy(setup = null, accurateListening = prefs.getBoolean("stt_medium", false), error = error, status = if (error == null) "Medium listening model ready" else "On your phone") }; refreshInstalledAsync(); armIdle() }
        }
    }
    fun setAccurateListening(enabled: Boolean) {
        if (enabled && !packs.present("moonshine.medium")) { fail("Download the Medium listening model first."); return }
        stop(); prefs.edit().putBoolean("stt_medium", enabled).apply()
        update { it.copy(accurateListening = enabled) }
    }
    fun setupQualityVoice() {
        if (state.value.setup != null) return
        stop(); player.releaseIdle(); main.removeCallbacks(idle)
        update { it.copy(setup = "Checking quality voice…", error = null) }
        io.execute {
            var error: String? = null
            try {
                packs.install(listOf("zipvoice")) { progress -> main.post { update { it.copy(setup = progress) } } }
                prefs.edit().putBoolean("tts_quality", true).putString("tts_engine", "zipvoice").apply()
            } catch (e: Exception) { error = e.message ?: "Voice setup failed" }
            main.post { update { it.copy(setup = null, qualityVoice = prefs.getBoolean("tts_quality", false), voiceEngine = prefs.getString("tts_engine", "kokoro")!!, error = error, status = if (error == null) "Quality voice ready" else "On your phone") }; refreshInstalledAsync(); armIdle() }
        }
    }
    fun setVoiceEngine(engine: String) {
        require(engine in listOf("kokoro", "zipvoice", "chatterbox", "qwen", "supertonic"))
        if (engine == "qwen" && !BuildConfig.HAS_QWEN_TTS) { fail("This APK does not include Qwen speech."); return }
        if (engine == "chatterbox" && !BuildConfig.HAS_CHATTERBOX) { fail("This APK does not include expressive speech."); return }
        if (engine == "supertonic" && !BuildConfig.HAS_SUPERTONIC) { fail("This APK does not include Supertonic speech."); return }
        if (!packs.present(if (engine == "qwen") "qwen.tts" else engine)) { fail("Download the selected speech model first."); return }
        stop(); player.releaseIdle()
        prefs.edit().putBoolean("tts_quality", engine != "kokoro").putString("tts_engine", engine).apply()
        update { it.copy(qualityVoice = engine != "kokoro", voiceEngine = engine) }
    }
    fun setupExpressiveVoice() {
        if (state.value.setup != null) return
        stop(); player.releaseIdle(); main.removeCallbacks(idle)
        update { it.copy(setup = "Checking expressive voice…", error = null) }
        io.execute {
            var error: String? = null
            try { packs.install(listOf("chatterbox")) { progress -> main.post { update { it.copy(setup = progress) } } } }
            catch (e: Exception) { error = e.message ?: "Expressive voice setup failed" }
            main.post { update { it.copy(setup = null, error = error, status = if (error == null) "Expressive voice ready • select it in Settings" else "On your phone") }; refreshInstalledAsync(); armIdle() }
        }
    }
    fun setupQwenVoice() {
        if (state.value.setup != null) return
        stop(); player.releaseIdle(); main.removeCallbacks(idle)
        update { it.copy(setup = "Checking Qwen high-tier voice…", error = null) }
        io.execute {
            var error: String? = null
            try { packs.install(listOf("qwen.tts")) { progress -> main.post { update { it.copy(setup = progress) } } } }
            catch (e: Exception) { error = e.message ?: "Qwen voice setup failed" }
            main.post { update { it.copy(setup = null, error = error, status = if (error == null) "Qwen high-tier voice ready • select it in Settings" else "On your phone") }; refreshInstalledAsync(); armIdle() }
        }
    }
    fun setupSupertonicVoice() {
        if (state.value.setup != null) return
        stop(); player.releaseIdle(); main.removeCallbacks(idle)
        update { it.copy(setup = "Checking Supertonic voice…", error = null) }
        io.execute {
            var error: String? = null
            try { packs.install(listOf("supertonic")) { progress -> main.post { update { it.copy(setup = progress) } } } }
            catch (e: Exception) { error = e.message ?: "Supertonic voice setup failed" }
            main.post { update { it.copy(setup = null, error = error, status = if (error == null) "Supertonic voice ready • select it in Settings" else "On your phone") }; refreshInstalledAsync(); armIdle() }
        }
    }
    fun setSupertonicVoice(voice: String) {
        require(voice in SupertonicTtsEngine.VOICES)
        stop()
        prefs.edit().putString("supertonic_voice", voice).apply()
    }
    fun previewVoice() {
        if (state.value.setup != null || state.value.busy || state.value.listening) return
        main.removeCallbacks(idle)
        val id = ++sequence
        current = id
        val token = player.begin()
        update { it.copy(busy = true, previewingVoice = true, error = null, status = if (it.voiceEngine == "chatterbox" || it.voiceEngine == "qwen") "Preparing expressive voice…" else "Preparing voice…") }
        if (!player.enqueue(token, "Really? Of course! Let's give it a go.", {})) { fail("Couldn't start the voice preview."); return }
        player.finish(token) { main.post {
            if (current == id) { update { it.copy(busy = false, speaking = false, previewingVoice = false, status = "On your phone") }; armIdle() }
        } }
    }
    fun setUseNpu(enabled: Boolean) {
        if (enabled && !BuildConfig.HAS_HEXAGON) { fail("This APK contains the CPU runtime only."); return }
        stop(); runCatching { service?.unload() }; loaded = false
        prefs.edit().putBoolean("npu", enabled).apply(); update { it.copy(useNpu = enabled) }
    }
    fun search(query: String, result: (List<Message>) -> Unit) { io.execute { val hits = if (query.isBlank()) emptyList() else history.search(query); main.post { result(hits) } } }
    override fun onCleared() {
        stop(); main.removeCallbacks(idle); packs.cancel(); player.close()
        micWorker.execute { stt?.close(); stt = null }; micWorker.shutdown()
        io.execute { history.close() }; io.shutdown()
        runCatching { context.unbindService(connection) }
        super.onCleared()
    }
}
