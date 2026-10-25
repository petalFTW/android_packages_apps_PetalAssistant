package org.petalos.assistant

import android.content.*
import android.os.IBinder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.JNI
import org.petalos.assistant.voice.KokoroTtsEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuntimeWorkflowTest {
    private class Reply : IInferenceCallback.Stub() {
        val done = CountDownLatch(1)
        val first = CountDownLatch(1)
        val bytes = ByteArrayOutputStream()
        val start = SystemClock.elapsedRealtime()
        var firstMs = -1L
        var error: String? = null
        override fun onChunk(id: Long, data: ByteArray) { if (firstMs < 0) firstMs = SystemClock.elapsedRealtime() - start; bytes.write(data); first.countDown() }
        override fun onComplete(id: Long, elapsed: Long) { done.countDown() }
        override fun onError(id: Long, message: String) { error = message; done.countDown() }
        fun await(): String { assertTrue("Inference timed out", done.await(120, TimeUnit.SECONDS)); assertNull(error, error); return bytes.toString("UTF-8") }
    }
    @Test fun verifiedModelsHistoryToolsCancellationAndSyntheticVoice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            val prompts = PromptFiles(context)
            Reply().also {
                if (InstrumentationRegistry.getArguments().getString("backend") == "hexagon") service.loadAccelerated("model.gguf", 4096, BuildConfig.LLM_THREADS, it)
                else service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, it)
                it.await()
            }
            val chat = Reply()
            service.chat(1, Prompts.messages(listOf(Message("user", "My favourite colour is violet."), Message("assistant", "I'll remember that for this conversation."), Message("user", "What is my favourite colour? Answer in one sentence.")), prompts.forTurn(false)), 80, chat)
            val historyReply = chat.await()
            android.util.Log.i("PetalWorkflow", "history_ttft_ms=${chat.firstMs}")
            assertTrue("History reply: $historyReply", historyReply.contains("violet", true))
            android.util.Log.i("PetalWorkflow", "history_pass ttft_ms=${chat.firstMs}")
            val tool = Reply()
            service.chatWithTools(2, Prompts.messages(listOf(Message("user", "Read the battery level of this phone using the battery tool.")), prompts.forTurn(true)), 100, tool)
            val toolReply = tool.await().trim()
            val parsed = runCatching { ToolParser.parse(toolReply) }
            assertTrue("Tool reply: $toolReply", parsed.isSuccess)
            assertEquals(DeviceTool.Battery, parsed.getOrThrow())
            android.util.Log.i("PetalWorkflow", "tool_schema_pass ttft_ms=${tool.firstMs}")
            val cancelled = Reply()
            service.chat(3, Prompts.messages(listOf(Message("user", "Write a long story about a quiet garden.")), prompts.forTurn(false)), 512, cancelled)
            assertTrue(cancelled.first.await(60, TimeUnit.SECONDS))
            service.unloadIfIdle()
            Thread.sleep(100)
            assertNull("An inactive screen cancelled the active reply", cancelled.error)
            service.cancel()
            assertTrue(cancelled.done.await(10, TimeUnit.SECONDS)); assertEquals("Cancelled", cancelled.error)
            android.util.Log.i("PetalWorkflow", "cancellation_pass")
            val recovered = Reply()
            service.chat(4, Prompts.messages(listOf(Message("user", "What is two plus two? Answer with the number only.")), prompts.forTurn(false)), 32, recovered)
            val recoveredText = recovered.await()
            android.util.Log.i("PetalWorkflow", "recovery_reply=$recoveredText")
            assertTrue("recovery reply: $recoveredText", recoveredText.contains("4") || recoveredText.contains("four", true))
            for ((index, question) in listOf("Introduce yourself briefly.", "What can you do on this phone?", "What is petalOS?").withIndex()) {
                val reply = Reply()
                service.chat(10L + index, Prompts.messages(listOf(Message("user", question)), prompts.forTurn(false)), 128, reply)
                val text = reply.await()
                val words = text.lowercase().split(Regex("\\s+"))
                val phrases = words.windowed(12).map { it.joinToString(" ") }
                assertFalse("Repeated dialogue: $text", phrases.groupingBy { it }.eachCount().values.any { it >= 3 })
                android.util.Log.i("PetalWorkflow", "conversation_no_loop_pass case=$index")
            }
            if (InstrumentationRegistry.getArguments().getString("skipVoice") != "true") voice(context)
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun relaxedPersonaConversationProbe() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bound = CountDownLatch(1)
        var remote: IInferenceService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { remote = IInferenceService.Stub.asInterface(binder); bound.countDown() }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        assertTrue(context.bindService(Intent(context, InferenceService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            assertTrue(bound.await(10, TimeUnit.SECONDS))
            val service = remote!!
            Reply().also { if (BuildConfig.HAS_HEXAGON) service.loadAccelerated("model.gguf", 4096, BuildConfig.LLM_THREADS, it) else service.load("model.gguf", 4096, BuildConfig.LLM_THREADS, it); it.await() }
            val outputs = org.json.JSONArray()
            for ((i, question) in listOf("Hi Syn, how's it going?", "My app has crashed again and I'm fed up. What should I try first?", "Can you just have a normal chat with me for a bit?").withIndex()) {
                val result = Reply()
                service.chat(100L + i, Prompts.messages(listOf(Message("user", question)), PromptFiles(context).forTurn(false)), 128, result)
                val answer = result.await()
                assertTrue(answer.isNotBlank())
                assertFalse(answer.contains("As an AI language model", true))
                val phrases = answer.lowercase().split(Regex("\\s+")).windowed(12).map { it.joinToString(" ") }
                assertFalse(phrases.groupingBy { it }.eachCount().values.any { it >= 3 })
                outputs.put(org.json.JSONObject().put("question", question).put("answer", answer).put("ttft_ms", result.firstMs))
            }
            java.io.File(context.filesDir, "relaxed-persona-probe.json").writeText(outputs.toString(2))
        } finally { remote?.unload(); context.unbindService(connection) }
    }
    @Test fun syntheticVoiceAndContinuousPlayback() {
        voice(InstrumentationRegistry.getInstrumentation().targetContext)
    }
    @Test fun fastGeneratedReplyCanWaitForSpeech() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val player = org.petalos.assistant.voice.SpeechPlayer(context, {}, {})
        try {
            val token = player.begin()
            // A producer burst larger than the old twelve-part queue must fit
            // without cancelling speech just because playback has not caught up.
            repeat(128) { assertTrue("Speech text queue rejected fragment $it", player.enqueue(token, "This phrase is waiting to be spoken.") {}) }
            player.cancel()
            assertFalse(player.enqueue(token, "An interrupted reply must stay cancelled.") {})
        } finally { player.close() }
    }
    @Test fun mediumRecognitionLoadsAndTranscribes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ModelPacks(context).verify("moonshine.medium")
        val pcm = mutableListOf<FloatArray>(); var rate = 0
        KokoroTtsEngine(context).use { tts -> tts.load(); tts.synthesize("Please turn the torch on and set the volume to fifty percent.") { samples, hz -> pcm.add(samples); rate = hz } }
        val samples = FloatArray(pcm.sumOf { it.size }); var offset = 0
        pcm.forEach { it.copyInto(samples, offset); offset += it.size }
        val stt = Transcriber()
        try {
            val start = SystemClock.elapsedRealtime()
            stt.loadFromFiles(java.io.File(context.filesDir, "moonshine-medium").path, JNI.MOONSHINE_MODEL_ARCH_MEDIUM_STREAMING)
            val text = stt.transcribeWithoutStreaming(samples, rate).text()
            assertTrue("Medium transcript: $text", text.contains("torch", true) && text.contains("volume", true))
            android.util.Log.i("PetalWorkflow", "medium_stt_fixture_pass elapsed_ms=${SystemClock.elapsedRealtime() - start}")
        } finally { stt.close() }
    }
    @Test fun microphoneWrapperLoadsWithMediumAndKeyterms() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)
        val previous = prefs.getBoolean("stt_medium", false)
        var successful = false
        try {
            prefs.edit().putBoolean("stt_medium", true).commit()
            org.petalos.assistant.voice.MoonshineStt(context, {}, {}).use { it.load() }
            successful = true
            android.util.Log.i("PetalWorkflow", "medium_microphone_wrapper_load_pass")
        } finally {
            if (successful && InstrumentationRegistry.getArguments().getString("activate") == "true") {
                prefs.edit().putBoolean("stt_medium", true).putBoolean("npu", BuildConfig.HAS_HEXAGON).commit()
            } else prefs.edit().putBoolean("stt_medium", previous).commit()
        }
    }
    private fun voice(context: Context) {
            val arrays = mutableListOf<FloatArray>(); var rate = 0
            KokoroTtsEngine(context).use { tts ->
                tts.load(); tts.synthesize("The garden is quiet this morning.") { pcm, sampleRate -> arrays.add(pcm); rate = sampleRate }
                val pcm = FloatArray(arrays.sumOf { it.size }); var offset = 0
                arrays.forEach { it.copyInto(pcm, offset); offset += it.size }
                assertTrue(pcm.isNotEmpty()); assertTrue(rate > 0)
                ModelPacks(context).verify("moonshine")
                val stt = Transcriber()
                try {
                    stt.loadFromFiles(java.io.File(context.filesDir, "moonshine-tiny").path, JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING)
                    val transcript = stt.transcribeWithoutStreaming(pcm, rate).text()
                    assertTrue("Synthetic speech recognition failed", transcript.contains("garden", true))
                    android.util.Log.i("PetalWorkflow", "tts_stt_roundtrip_pass samples=${pcm.size} rate=$rate")
                } finally { stt.close() }
            }
            // Exercise real output with multiple phrases and a single continuous AudioTrack.
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.startActivitySync(Intent(context, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val playbackDone = CountDownLatch(1)
            var playbackError: String? = null
            val player = org.petalos.assistant.voice.SpeechPlayer(context, {}, { playbackError = it; playbackDone.countDown() })
            try {
                val token = player.begin()
                listOf("This is a short voice playback check.", "The next phrase should follow without a long pause.", "You can interrupt a reply using the Stop button.").forEach { phrase -> assertTrue(player.enqueue(token, phrase) {}) }
                player.finish(token) { playbackDone.countDown() }
                assertTrue("Playback timed out", playbackDone.await(45, TimeUnit.SECONDS))
                assertNull(playbackError, playbackError)
                android.util.Log.i("PetalWorkflow", "continuous_playback_pass")
            } finally { player.close() }
    }

}
